package com.dimension.codeassistant.agent.tool;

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
import com.dimension.codeassistant.tool.ToolDefinition;
import com.dimension.codeassistant.tool.ToolPermission;
import com.dimension.codeassistant.tool.ToolRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 沙箱运行工具：只包装 {@link JsRuntimeService} 与 {@link LuaRuntimeService}，
 * 不重写 Lua/JS 运行时、超时或桩注入逻辑；运行编辑器全文时仍记录运行快照。
 */
@Component
public class RuntimeAgentTool implements AgentTool {

    public static final String NAME = "runtime_run";

    /** JS 特征：console.*、箭头函数、let/const/var 声明、花括号函数体。Lua 代码不会命中。 */
    private static final Pattern JS_HINT = Pattern.compile(
            "console\\s*\\.|=>|\\b(let|const|var)\\s+[A-Za-z_$]|function\\s*[A-Za-z_$0-9]*\\s*\\([^)]*\\)\\s*\\{");

    private static final String DESCRIPTION =
            "在真实 Lua/JS 沙箱中试运行代码并返回 stdout 与语法/运行时错误；代码缺省时运行编辑器全文。只读。";
    private static final String SCHEMA = """
            {"type":"object","additionalProperties":false,
             "properties":{
               "code":{"type":"string"},
               "language":{"type":"string","enum":["lua","js"]},
               "timeoutMs":{"type":"integer","minimum":1},
               "scope":{"type":"string"}
             }}
            """;

    private final LuaRuntimeService luaRuntimeService;
    private final JsRuntimeService jsRuntimeService;
    private final EditorBridge editorBridge;
    private final ProjectContextService projectContextService;
    private final RunSnapshotStore runSnapshotStore;
    private final ObjectMapper objectMapper;
    private final JsonNode inputSchema;

    public RuntimeAgentTool(LuaRuntimeService luaRuntimeService, JsRuntimeService jsRuntimeService,
                            EditorBridge editorBridge, ProjectContextService projectContextService,
                            RunSnapshotStore runSnapshotStore, ToolRegistry toolRegistry,
                            ObjectMapper objectMapper) {
        this.luaRuntimeService = luaRuntimeService;
        this.jsRuntimeService = jsRuntimeService;
        this.editorBridge = editorBridge;
        this.projectContextService = projectContextService;
        this.runSnapshotStore = runSnapshotStore;
        this.objectMapper = objectMapper;
        this.inputSchema = PsdAgentTool.parse(objectMapper, SCHEMA);
        toolRegistry.register(ToolDefinition.of(NAME, ToolPermission.READ));
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public String description() {
        return DESCRIPTION;
    }

    @Override
    public ToolPermission permission() {
        return ToolPermission.READ;
    }

    @Override
    public JsonNode inputSchema() {
        return inputSchema;
    }

    @Override
    public Duration timeout() {
        return Duration.ofSeconds(30);
    }

    @Override
    public ToolResult execute(ToolCommand command, ToolExecutionContext context) {
        JsonNode arguments = command.arguments();
        String code = PsdAgentTool.text(arguments, "code");
        boolean fromEditor = code == null;
        if (fromEditor) {
            try {
                code = editorBridge.getDocument();
            } catch (EditorBridgeException ex) {
                return editorUnavailable(ex);
            }
        }
        try {
            ProjectContext projectContext = projectContextService.assembleSafely(
                    context.sessionId(), PsdAgentTool.text(arguments, "scope"));
            List<ProjectSymbol> symbols = projectContext == null ? List.of() : projectContext.symbols();
            String language = resolveLanguage(PsdAgentTool.text(arguments, "language"), code);
            Integer timeoutMs = arguments.path("timeoutMs").isNumber() ? arguments.path("timeoutMs").asInt() : null;
            LuaRunResult result = "js".equals(language)
                    ? jsRuntimeService.run(code, symbols, timeoutMs)
                    : luaRuntimeService.run(code, symbols, timeoutMs);
            if (fromEditor) {
                // 只有「运行编辑器全文」才记录快照，显式传入的临时代码不影响后续插入落点。
                runSnapshotStore.record(code, result.ok());
            }
            ScriptRunResult projected = ScriptRunResult.of(language, result);
            String content = "脚本运行（" + language + "）：" + (result.ok() ? "成功" : "失败")
                    + "，耗时 " + result.durationMs() + "ms"
                    + (result.error() == null ? "" : "，错误 " + result.error().kind());
            return new ToolResult(ToolResult.Status.OK, content,
                    objectMapper.valueToTree(projected), null);
        } catch (IllegalArgumentException ex) {
            return new ToolResult(ToolResult.Status.FAILED, ex.getMessage(), null, ToolGateway.INVALID_ARGUMENTS);
        } catch (RuntimeException ex) {
            return new ToolResult(ToolResult.Status.FAILED, PsdAgentTool.message(ex), null, "RUNTIME_FAILED");
        }
    }

    /** language 可显式指定 lua / js；缺省按代码特征判定（含 console.*、let/const、箭头函数等判 JS）。 */
    public static String resolveLanguage(String requested, String code) {
        if (requested != null && !requested.isBlank()) {
            String normalized = requested.trim().toLowerCase();
            if (!normalized.equals("lua") && !normalized.equals("js")) {
                throw new IllegalArgumentException("unsupported language: " + requested);
            }
            return normalized;
        }
        return JS_HINT.matcher(code == null ? "" : code).find() ? "js" : "lua";
    }

    private ToolResult editorUnavailable(EditorBridgeException ex) {
        ScriptRunResult result = new ScriptRunResult("unknown", false, "",
                new LuaRunError("editor_unavailable", "无法读取编辑器内容：" + ex.getMessage(), null),
                0L, false, List.of());
        return new ToolResult(ToolResult.Status.OK, "无法读取编辑器内容：" + ex.getMessage(),
                objectMapper.valueToTree(result), null);
    }
}
