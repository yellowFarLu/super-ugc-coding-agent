package com.dimension.codeassistant.runtime;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

import com.dimension.codeassistant.context.model.ProjectSymbol;
import com.dimension.codeassistant.context.model.SymbolType;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Source;
import org.graalvm.polyglot.SourceSection;
import org.graalvm.polyglot.Value;
import org.springframework.stereotype.Service;

/**
 * JavaScript 沙箱试运行：使用内嵌 GraalJS 真实执行用户代码，默认超时 2s。
 * 沙箱边界：allowAllAccess(false)，脚本无法访问 Java 宿主对象、文件系统与网络。
 * console.log/info/warn/error 由 JS 侧缓冲，执行结束后统一回放为 stdout。
 */
@Service
public class JsRuntimeService {

    static final long DEFAULT_TIMEOUT_MS = 2_000;
    static final long MAX_TIMEOUT_MS = 10_000;

    private static final Pattern SAFE_NAME = Pattern.compile("^[A-Za-z_$][A-Za-z0-9_$]*$");
    private static final String SOURCE_NAME = "user-script.js";

    /** 共享引擎：预热后各次执行复用代码缓存，避免首次运行把超时预算耗在引擎初始化上。 */
    private final Engine engine = Engine.newBuilder()
            .allowExperimentalOptions(true)
            .option("engine.WarnInterpreterOnly", "false")
            .build();

    @PostConstruct
    void warmUp() {
        try (Context context = newContext()) {
            context.eval("js", PRELUDE + "\nconsole.log('warmup');");
        }
    }

    @PreDestroy
    void shutdown() {
        engine.close();
    }

    private Context newContext() {
        return Context.newBuilder("js")
                .engine(engine)
                .allowAllAccess(false)
                .build();
    }

    private static final String PRELUDE = """
            globalThis.__agentLogs = [];
            globalThis.__agentFmt = function (v) {
              if (typeof v === 'string') return v;
              if (v === undefined) return 'undefined';
              if (v === null) return 'null';
              if (v instanceof Error) return v.stack || v.message;
              try { return typeof v === 'object' ? JSON.stringify(v) : String(v); }
              catch (e) { return String(v); }
            };
            globalThis.__agentPush = function () {
              __agentLogs.push(Array.prototype.map.call(arguments, __agentFmt).join(' '));
            };
            globalThis.console = {
              log: __agentPush, info: __agentPush, warn: __agentPush, error: __agentPush
            };
            """;

    public LuaRunResult run(String code, List<ProjectSymbol> symbols, Integer timeoutMs) {
        long budget = timeoutMs == null || timeoutMs <= 0
                ? DEFAULT_TIMEOUT_MS : Math.min(timeoutMs, MAX_TIMEOUT_MS);
        long startedAt = System.nanoTime();
        AtomicReference<Context> contextRef = new AtomicReference<>();
        ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "js-runtime");
            thread.setDaemon(true);
            return thread;
        });
        Future<LuaRunResult> future = executor.submit(() -> execute(code, symbols, contextRef, startedAt));
        try {
            return future.get(budget, TimeUnit.MILLISECONDS);
        } catch (TimeoutException ex) {
            Context context = contextRef.get();
            if (context != null) {
                try {
                    context.close(true); // 从计时线程取消正在执行的脚本（如死循环）
                } catch (Exception ignored) {
                    // 上下文可能已被执行线程关闭
                }
            }
            future.cancel(true);
            return new LuaRunResult(false, "", new LuaRunError("timeout",
                    "脚本执行超过 " + budget + "ms，已中断。请检查死循环或过长递归。", null),
                    elapsedMs(startedAt), true, List.of());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("JS execution interrupted", ex);
        } catch (ExecutionException ex) {
            throw new IllegalStateException("JS execution failed", ex.getCause());
        } finally {
            executor.shutdownNow();
        }
    }

    private LuaRunResult execute(String code, List<ProjectSymbol> symbols,
                                 AtomicReference<Context> contextRef, long startedAt) {
        List<String> stubbed = new ArrayList<>();
        Context context = newContext();
        contextRef.set(context);
        try {
            context.eval("js", PRELUDE);
            String symbolScript = symbolStubScript(symbols, stubbed);
            if (!symbolScript.isEmpty()) {
                context.eval("js", symbolScript);
            }
            Source source;
            try {
                source = Source.newBuilder("js", code, SOURCE_NAME).build();
            } catch (java.io.IOException ex) {
                throw new IllegalStateException("failed to build JS source", ex);
            }
            try {
                context.parse(source); // 先解析，把语法错误与运行时错误区分开
            } catch (PolyglotException ex) {
                return failure(context, stubbed, startedAt, "syntax", ex);
            }
            context.eval(source);
            return new LuaRunResult(true, drainStdout(context), null,
                    elapsedMs(startedAt), false, List.copyOf(stubbed));
        } catch (PolyglotException ex) {
            return failure(context, stubbed, startedAt, "runtime", ex);
        } finally {
            try {
                context.close();
            } catch (Exception ignored) {
                // 超时路径下上下文已被取消，忽略关闭异常
            }
        }
    }

    private LuaRunResult failure(Context context, List<String> stubbed, long startedAt,
                                 String kind, PolyglotException ex) {
        return new LuaRunResult(false, drainSafely(context), new LuaRunError(kind, ex.getMessage(), lineOf(ex)),
                elapsedMs(startedAt), false, List.copyOf(stubbed));
    }

    /** console 输出存放在 JS 侧数组，执行结束（含出错）后按调用顺序回放。 */
    private static String drainStdout(Context context) {
        StringBuilder stdout = new StringBuilder();
        Value logs = context.getBindings("js").getMember("__agentLogs");
        if (logs != null && logs.hasArrayElements()) {
            for (long i = 0; i < logs.getArraySize(); i++) {
                stdout.append(logs.getArrayElement(i).asString()).append('\n');
            }
        }
        return stdout.toString();
    }

    private static String drainSafely(Context context) {
        try {
            return drainStdout(context);
        } catch (Exception ex) {
            return ""; // 上下文已被超时取消时无法读取缓冲
        }
    }

    private static Integer lineOf(PolyglotException ex) {
        for (PolyglotException.StackFrame frame : ex.getPolyglotStackTrace()) {
            SourceSection section = frame.getSourceLocation();
            if (section != null && section.getSource() != null
                    && SOURCE_NAME.equals(section.getSource().getName())) {
                return section.getStartLine();
            }
        }
        return ex.getSourceLocation() == null ? null : ex.getSourceLocation().getStartLine();
    }

    /** 工程符号以真实 JS 声明注入；其余未声明符号保持真实 ReferenceError，不做全量兜底。 */
    private static String symbolStubScript(List<ProjectSymbol> symbols, List<String> stubbed) {
        StringBuilder script = new StringBuilder();
        for (ProjectSymbol symbol : symbols) {
            if (!SAFE_NAME.matcher(symbol.name()).matches()) {
                continue;
            }
            if (symbol.type() == SymbolType.FUNCTION) {
                script.append("var ").append(symbol.name()).append(" = function () {};\n");
                stubbed.add(symbol.name() + "(function)");
            } else if (symbol.type() == SymbolType.VARIABLE) {
                script.append("var ").append(symbol.name()).append(" = ")
                        .append(defaultValue(symbol.detail())).append(";\n");
                stubbed.add(symbol.name() + "(variable)");
            }
        }
        return script.toString();
    }

    private static String defaultValue(String type) {
        if (type == null) {
            return "''";
        }
        return switch (type.toLowerCase()) {
            case "number" -> "0";
            case "table", "object" -> "({})";
            default -> "''";
        };
    }

    private static long elapsedMs(long startedAtNanos) {
        return (System.nanoTime() - startedAtNanos) / 1_000_000L;
    }
}
