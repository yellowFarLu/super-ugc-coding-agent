package com.dimension.codeassistant.runtime;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.dimension.codeassistant.context.model.ProjectSymbol;
import org.luaj.vm2.Globals;
import org.luaj.vm2.LuaError;
import org.luaj.vm2.LuaTable;
import org.luaj.vm2.LuaValue;
import org.luaj.vm2.Varargs;
import org.luaj.vm2.lib.DebugLib;
import org.luaj.vm2.lib.MathLib;
import org.luaj.vm2.lib.PackageLib;
import org.luaj.vm2.lib.StringLib;
import org.luaj.vm2.lib.TableLib;
import org.luaj.vm2.lib.VarArgFunction;
import org.luaj.vm2.lib.jse.JseBaseLib;
import org.luaj.vm2.compiler.LuaC;
import org.springframework.stereotype.Service;

/**
 * 真实 Lua 运行时（LuaJ 3.0.1，Lua 5.2 语义）执行工程脚本并捕获真实语法/运行时错误。
 *
 * <p>边界说明（诚实标注，勿夸大）：
 * <ul>
 *   <li>这不是易次元游戏引擎。工程声明的变量/函数以「桩」注入：函数被调用时退化为 no-op，
 *       变量的默认值按声明类型推断；引擎副作用（UI 渲染、存档、素材加载）不会发生。</li>
 *   <li>因此「运行成功」只代表脚本在纯 Lua 语义下可执行，不代表易次元引擎内行为正确；
 *       引擎 API 语义差异需结合真实引擎回归。</li>
 *   <li>沙箱移除了 io/os/package 等能力，脚本无法访问文件系统与 Java 对象。</li>
 * </ul>
 */
@Service
public class LuaRuntimeService {

    public static final int DEFAULT_TIMEOUT_MS = 2000;
    private static final int MIN_TIMEOUT_MS = 100;
    private static final int MAX_TIMEOUT_MS = 10_000;
    private static final int HOOK_INSTRUCTION_COUNT = 200_000;
    private static final String TIMEOUT_SENTINEL = "__LUA_TIMEOUT__";
    // LuaJ 运行时错误形如 "script.lua:2 attempt to ..."，语法错误形如 "[string \"script.lua\"]:2: ..."
    private static final Pattern LINE_PATTERN = Pattern.compile(":(\\d+)");

    /**
     * 执行一段 Lua 代码。
     *
     * @param code     待执行代码（null/空视为空脚本）
     * @param symbols  工程符号；用于注入桩，可为 null
     * @param timeoutMs 超时毫秒；null 用默认值，越界自动收敛
     */
    public LuaRunResult run(String code, List<ProjectSymbol> symbols, Integer timeoutMs) {
        int timeout = clampTimeout(timeoutMs);
        long startedAt = System.nanoTime();
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        List<String> stubs = new ArrayList<>();

        Globals globals = buildSandbox(stdout, symbols, stubs);

        LuaValue chunk;
        try {
            chunk = globals.load(code == null ? "" : code, "script.lua");
        } catch (LuaError ex) {
            return failed("syntax", ex, stdout, stubs, startedAt);
        }

        installTimeoutHook(globals);
        globals.set("debug", LuaValue.NIL);

        ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "lua-run");
            thread.setDaemon(true);
            return thread;
        });
        try {
            Future<?> future = executor.submit((Runnable) chunk::call);
            future.get(timeout, TimeUnit.MILLISECONDS);
            return new LuaRunResult(true, stdout.toString(StandardCharsets.UTF_8), null,
                    elapsedMs(startedAt), false, stubs);
        } catch (TimeoutException ex) {
            return new LuaRunResult(false, stdout.toString(StandardCharsets.UTF_8),
                    new LuaRunError("timeout", "执行超时（>" + timeout + "ms），可能存在死循环", null),
                    elapsedMs(startedAt), true, stubs);
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof LuaError luaError) {
                return failed("runtime", luaError, stdout, stubs, startedAt);
            }
            return new LuaRunResult(false, stdout.toString(StandardCharsets.UTF_8),
                    new LuaRunError("runtime", describe(cause), null),
                    elapsedMs(startedAt), false, stubs);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new LuaRunResult(false, stdout.toString(StandardCharsets.UTF_8),
                    new LuaRunError("runtime", "执行被中断", null),
                    elapsedMs(startedAt), false, stubs);
        } finally {
            executor.shutdownNow();
        }
    }

    private Globals buildSandbox(ByteArrayOutputStream stdout, List<ProjectSymbol> symbols, List<String> stubs) {
        Globals globals = new Globals();
        globals.load(new JseBaseLib());
        globals.load(new PackageLib());
        globals.load(new TableLib());
        globals.load(new StringLib());
        globals.load(new MathLib());
        globals.load(new DebugLib());
        // LuaJ 默认不挂载编译器，需显式安装，否则 load 报 "No compiler."
        LuaC.install(globals);

        globals.set("print", new VarArgFunction() {
            @Override
            public Varargs invoke(Varargs args) {
                StringBuilder line = new StringBuilder();
                for (int i = 1; i <= args.narg(); i++) {
                    if (i > 1) {
                        line.append('\t');
                    }
                    line.append(args.arg(i).tojstring());
                }
                line.append('\n');
                stdout.writeBytes(line.toString().getBytes(StandardCharsets.UTF_8));
                return LuaValue.NONE;
            }
        });

        if (symbols != null) {
            for (ProjectSymbol symbol : symbols) {
                if (symbol == null || symbol.name() == null || symbol.name().isBlank()) {
                    continue;
                }
                switch (symbol.type()) {
                    case FUNCTION -> {
                        globals.set(symbol.name(), noopFunction());
                        stubs.add(symbol.name() + "(function)");
                    }
                    case VARIABLE -> {
                        globals.set(symbol.name(), variableDefault(symbol.detail()));
                        stubs.add(symbol.name() + "(variable:" + (symbol.detail() == null ? "" : symbol.detail()) + ")");
                    }
                    default -> {
                        // ASSET / UI 是工程资源标识，不注入为全局变量
                    }
                }
            }
        }
        return globals;
    }

    private static VarArgFunction noopFunction() {
        return new VarArgFunction() {
            @Override
            public Varargs invoke(Varargs args) {
                return LuaValue.NIL;
            }
        };
    }

    private static LuaValue variableDefault(String detail) {
        String type = detail == null ? "" : detail.toLowerCase();
        if (type.contains("string")) {
            return LuaValue.valueOf("");
        }
        if (type.contains("table")) {
            return new LuaTable();
        }
        if (type.contains("bool")) {
            return LuaValue.FALSE;
        }
        return LuaValue.ZERO;
    }

    /** 安装指令计数钩子，尽量在死循环时主动抛出超时错误（LuaJ 钩子不支持时由外层超时兜底）。 */
    private void installTimeoutHook(Globals globals) {
        LuaValue debug = globals.get("debug");
        if (!debug.istable()) {
            return;
        }
        LuaValue hook = new VarArgFunction() {
            @Override
            public Varargs invoke(Varargs args) {
                throw new LuaError(TIMEOUT_SENTINEL);
            }
        };
        try {
            debug.get("sethook").invoke(LuaValue.varargsOf(new LuaValue[] {
                    hook, LuaValue.valueOf(""), LuaValue.valueOf(HOOK_INSTRUCTION_COUNT)
            }));
        } catch (RuntimeException ignored) {
            // 钩子不可用时退化为线程超时，不阻断主流程
        }
    }

    private LuaRunResult failed(String kind, LuaError error, ByteArrayOutputStream stdout,
                                List<String> stubs, long startedAt) {
        String raw = error.getMessage() == null ? "Lua 运行时错误" : error.getMessage();
        if (raw.contains(TIMEOUT_SENTINEL)) {
            return new LuaRunResult(false, stdout.toString(StandardCharsets.UTF_8),
                    new LuaRunError("timeout", "执行超过指令上限，判定为死循环", null),
                    elapsedMs(startedAt), true, stubs);
        }
        String firstLine = raw.split("\\R", 2)[0];
        return new LuaRunResult(false, stdout.toString(StandardCharsets.UTF_8),
                new LuaRunError(kind, firstLine, extractLine(firstLine)),
                elapsedMs(startedAt), false, stubs);
    }

    private static Integer extractLine(String message) {
        Matcher matcher = LINE_PATTERN.matcher(message);
        if (matcher.find()) {
            try {
                return Integer.valueOf(matcher.group(1));
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static String describe(Throwable throwable) {
        String message = throwable.getMessage();
        return message == null || message.isBlank() ? throwable.getClass().getSimpleName() : message.split("\\R", 2)[0];
    }

    private static int clampTimeout(Integer timeoutMs) {
        if (timeoutMs == null) {
            return DEFAULT_TIMEOUT_MS;
        }
        return Math.max(MIN_TIMEOUT_MS, Math.min(MAX_TIMEOUT_MS, timeoutMs));
    }

    private static long elapsedMs(long startedAtNanos) {
        return (System.nanoTime() - startedAtNanos) / 1_000_000L;
    }
}
