package com.dimension.codeassistant.gateway;

import java.util.List;
import java.util.regex.Pattern;

import com.dimension.codeassistant.context.EditorBridge;
import com.dimension.codeassistant.context.EditorBridgeException;
import com.dimension.codeassistant.context.ProjectContext;
import com.dimension.codeassistant.context.ProjectContextService;
import com.dimension.codeassistant.context.model.ProjectSymbol;
import com.dimension.codeassistant.runtime.JsRuntimeService;
import com.dimension.codeassistant.runtime.LuaRunError;
import com.dimension.codeassistant.runtime.LuaRunResult;
import com.dimension.codeassistant.runtime.LuaRuntimeService;
import com.dimension.codeassistant.runtime.RunSnapshotStore;
import com.dimension.codeassistant.runtime.ScriptRunResult;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 真实运行时入口：把编辑器（或请求体）中的代码丢进对应沙箱真正执行一遍，
 * Lua 走 LuaJ、JavaScript 走 GraalJS，返回 stdout 与真实语法/运行时错误，
 * 供前端展示并一键回灌给助手修复。language 字段如实标注实际使用的运行器。
 */
@RestController
public class RuntimeController {

    /** JS 特征：console.*、箭头函数、let/const/var 声明、花括号函数体。Lua 代码不会命中。 */
    private static final Pattern JS_HINT = Pattern.compile(
            "console\\s*\\.|=>|\\b(let|const|var)\\s+[A-Za-z_$]|function\\s*[A-Za-z_$0-9]*\\s*\\([^)]*\\)\\s*\\{");

    private final LuaRuntimeService luaRuntimeService;
    private final JsRuntimeService jsRuntimeService;
    private final EditorBridge editorBridge;
    private final ProjectContextService projectContextService;
    private final RunSnapshotStore runSnapshotStore;

    public RuntimeController(LuaRuntimeService luaRuntimeService, JsRuntimeService jsRuntimeService,
                             EditorBridge editorBridge, ProjectContextService projectContextService,
                             RunSnapshotStore runSnapshotStore) {
        this.luaRuntimeService = luaRuntimeService;
        this.jsRuntimeService = jsRuntimeService;
        this.editorBridge = editorBridge;
        this.projectContextService = projectContextService;
        this.runSnapshotStore = runSnapshotStore;
    }

    public record RunRequest(String sessionId, String code, String scope, Integer timeoutMs, String language) {
    }

    @PostMapping("/api/editor/run")
    public ResponseEntity<ScriptRunResult> run(@RequestBody(required = false) RunRequest request) {
        RunRequest payload = request == null ? new RunRequest(null, null, null, null, null) : request;

        String code = payload.code();
        boolean fromEditor = code == null || code.isBlank();
        if (fromEditor) {
            try {
                code = editorBridge.getDocument();
            } catch (EditorBridgeException ex) {
                return ResponseEntity.ok(new ScriptRunResult("unknown", false, "",
                        new LuaRunError("editor_unavailable", "无法读取编辑器内容：" + ex.getMessage(), null),
                        0L, false, List.of()));
            }
        }

        ProjectContext context = projectContextService.assembleSafely(payload.sessionId(), payload.scope());
        List<ProjectSymbol> symbols = context == null ? List.of() : context.symbols();
        String language = resolveLanguage(payload.language(), code);
        LuaRunResult result = "js".equals(language)
                ? jsRuntimeService.run(code, symbols, payload.timeoutMs())
                : luaRuntimeService.run(code, symbols, payload.timeoutMs());
        if (fromEditor) {
            // 只有「运行编辑器全文」才记录快照：显式传入的临时代码不应影响后续插入落点
            runSnapshotStore.record(code, result.ok());
        }
        return ResponseEntity.ok(ScriptRunResult.of(language, result));
    }

    /** language 可显式指定 lua / js；缺省按代码特征判定（含 console.*、let/const、箭头函数等判 JS）。 */
    static String resolveLanguage(String requested, String code) {
        if (requested != null && !requested.isBlank()) {
            String normalized = requested.trim().toLowerCase();
            if (!normalized.equals("lua") && !normalized.equals("js")) {
                throw new IllegalArgumentException("unsupported language: " + requested);
            }
            return normalized;
        }
        return JS_HINT.matcher(code).find() ? "js" : "lua";
    }
}
