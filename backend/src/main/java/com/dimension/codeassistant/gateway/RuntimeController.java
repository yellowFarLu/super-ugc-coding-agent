package com.dimension.codeassistant.gateway;

import java.util.Map;

import com.dimension.codeassistant.agent.runtime.DirectUserActionAdapter;
import com.dimension.codeassistant.agent.runtime.StartTask;
import com.dimension.codeassistant.agent.tool.RuntimeAgentTool;
import com.dimension.codeassistant.agent.tool.ToolCommand;
import com.dimension.codeassistant.agent.tool.ToolGateway;
import com.dimension.codeassistant.agent.tool.ToolResult;
import com.dimension.codeassistant.runtime.ScriptRunResult;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 真实运行时入口：把编辑器（或请求体）中的代码丢进对应沙箱真正执行一遍，
 * Lua 走 LuaJ、JavaScript 走 GraalJS，返回 stdout 与真实语法/运行时错误，
 * 供前端展示并一键回灌给助手修复。language 字段如实标注实际使用的运行器。
 * 业务全部在 {@link RuntimeAgentTool} 内，控制器只做参数校验、异常投影与适配器调用。
 */
@RestController
public class RuntimeController {

    private static final String DIRECT_SESSION = "direct-runtime";

    private final DirectUserActionAdapter adapter;
    private final ObjectMapper objectMapper;

    public RuntimeController(DirectUserActionAdapter adapter, ObjectMapper objectMapper) {
        this.adapter = adapter;
        this.objectMapper = objectMapper;
    }

    public record RunRequest(String sessionId, String code, String scope, Integer timeoutMs, String language) {
    }

    @PostMapping("/api/editor/run")
    public ResponseEntity<?> run(@RequestBody(required = false) RunRequest request)
            throws JsonProcessingException {
        RunRequest payload = request == null ? new RunRequest(null, null, null, null, null) : request;
        ObjectNode arguments = objectMapper.createObjectNode();
        if (payload.code() != null) {
            arguments.put("code", payload.code());
        }
        if (payload.language() != null) {
            arguments.put("language", payload.language());
        }
        if (payload.timeoutMs() != null) {
            arguments.put("timeoutMs", payload.timeoutMs());
        }
        if (payload.scope() != null) {
            arguments.put("scope", payload.scope());
        }
        String session = payload.sessionId() == null || payload.sessionId().isBlank()
                ? DIRECT_SESSION : payload.sessionId();
        ToolResult tool = adapter.executeWithResult(
                new StartTask(session, RuntimeAgentTool.NAME, "直接提交沙箱运行", payload.scope(), null, null, null, null),
                new ToolCommand(null, "direct", arguments),
                (event, payload2) -> true).toolResult();
        if (tool.status() == ToolResult.Status.OK) {
            return ResponseEntity.ok(objectMapper.treeToValue(tool.structuredData(), ScriptRunResult.class));
        }
        if (ToolGateway.INVALID_ARGUMENTS.equals(tool.errorCode())) {
            return ResponseEntity.badRequest()
                    .body(Map.of("error", "INVALID_ARGUMENTS", "reason", text(tool.content())));
        }
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("error", tool.errorCode() == null ? "RUNTIME_FAILED" : tool.errorCode(),
                        "reason", text(tool.content())));
    }

    private static String text(String value) {
        return value == null ? "" : value;
    }

    /** language 可显式指定 lua / js；缺省按代码特征判定。判定规则与 Agent 的 runtime_run 工具共用。 */
    static String resolveLanguage(String requested, String code) {
        return RuntimeAgentTool.resolveLanguage(requested, code);
    }
}
