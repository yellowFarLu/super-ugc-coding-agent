package com.dimension.codeassistant.agent.runtime;

import com.dimension.codeassistant.agent.task.AgentTask;
import com.dimension.codeassistant.agent.task.AgentTaskEvent;
import com.dimension.codeassistant.agent.task.AgentTaskStore;
import com.dimension.codeassistant.agent.task.AgentTaskView;
import com.dimension.codeassistant.agent.tool.AgentTool;
import com.dimension.codeassistant.agent.tool.ToolCommand;
import com.dimension.codeassistant.agent.tool.ToolExecutionContext;
import com.dimension.codeassistant.agent.tool.ToolGateway;
import com.dimension.codeassistant.agent.tool.ToolResult;
import com.dimension.codeassistant.observability.Digests;
import com.dimension.codeassistant.observability.TraceContext;
import com.dimension.codeassistant.session.SessionService;
import com.dimension.codeassistant.taskplan.TaskEvent;
import com.dimension.codeassistant.taskplan.TaskStateMachine;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * 已有页面明确提交的统一入口：把一次可见的结构化用户动作（PSD 生成、模板装配、apply、运行、编辑器动作）
 * 转换为同一任务/工具执行。任务与工具调用进入统一任务事件流，但业务语义仍绑定页面当前展示的参数与版本：
 * 旧 {@code confirmed}、冲突检测、权限、审计与快照继续由原 Service 负责，这里不复制 Agent Loop，
 * 也不新增第二套副作用编排。
 *
 * <p>任务记录使用独立的 {@code direct:<tool>:<key>} 会话键，避免占用聊天会话的活动任务槽位；
 * 工具执行上下文仍使用页面提交的业务 sessionId，审计、ApplyRecord 与快照归属保持不变。
 * 带 turnId 的直接写入使用稳定任务 ID（业务 session + 工具 + stepId + 规范化参数），
 * 重试/双击时重放已保存的工具结果，执行中的同一请求返回明确的 {@code DIRECT_ACTION_IN_PROGRESS}。</p>
 */
@Service
public class DirectUserActionAdapter {

    /** 一次直接用户动作的任务结果与底层工具结果；控制器用后者投影旧响应。 */
    public record DirectActionResult(TaskResult taskResult, ToolResult toolResult, boolean replayed) {
    }

    /** 同一稳定幂等键的直接动作尚未完成或没有可重放结果。 */
    public static class DirectActionInProgressException extends RuntimeException {

        public static final String CODE = "DIRECT_ACTION_IN_PROGRESS";

        public DirectActionInProgressException(String message) {
            super(message);
        }
    }

    private static final String DIRECT_STEP = "direct";
    private static final int MAX_SESSION_KEY_LENGTH = 64;

    private final AgentTaskStore taskStore;
    private final ToolGateway toolGateway;
    private final SessionService sessionService;
    private final List<AgentTool> tools;
    private final ObjectMapper objectMapper;

    public DirectUserActionAdapter(AgentTaskStore taskStore, ToolGateway toolGateway,
                                   SessionService sessionService, List<AgentTool> tools,
                                   ObjectMapper objectMapper) {
        this.taskStore = taskStore;
        this.toolGateway = toolGateway;
        this.sessionService = sessionService;
        this.tools = List.copyOf(tools);
        this.objectMapper = objectMapper;
    }

    public TaskResult execute(StartTask task, ToolCommand command, ResponseSink sink) {
        return executeWithResult(task, command, sink).taskResult();
    }

    public DirectActionResult executeWithResult(StartTask task, ToolCommand command, ResponseSink sink) {
        if (task == null || task.sessionId() == null || task.sessionId().isBlank()) {
            throw new IllegalArgumentException("sessionId is required for direct user action");
        }
        AgentTool tool = requireTool(task.source());
        String userId = actor(task);
        String stepId = command == null || command.stepId() == null ? DIRECT_STEP : command.stepId();
        boolean idempotent = command != null && command.stepId() != null && !DIRECT_STEP.equals(command.stepId());
        String stableKey = idempotent
                ? sha256(task.sessionId() + '\n' + tool.name() + '\n' + stepId + '\n'
                        + canonical(command.arguments()))
                : null;
        String taskId = idempotent ? "direct-" + stableKey.substring(0, 40) : newId();
        String taskSessionId = taskSession(tool.name(), idempotent ? stableKey.substring(0, 32) : newId());

        if (idempotent) {
            AgentTask existing = taskStore.getOwned(taskId, taskSessionId);
            if (existing != null) {
                return replay(existing, taskId, sink);
            }
        }
        try {
            taskStore.create(taskId, taskSessionId, userId, tool.name(), message(task));
        } catch (RuntimeException ex) {
            if (idempotent) {
                AgentTask existing = taskStore.getOwned(taskId, taskSessionId);
                if (existing != null) {
                    return replay(existing, taskId, sink);
                }
            }
            throw new IllegalStateException("直接用户动作任务创建失败: " + tool.name(), ex);
        }
        taskStore.transition(taskId, TaskEvent.START, null, 0);
        appendEvent(taskId, "ASK", "OK", null);

        ToolResult result = toolGateway.executeApproved(tool,
                new ToolCommand(taskId, stepId, command == null ? null : command.arguments()),
                new ToolExecutionContext(userId, task.sessionId(), null, true));

        AgentTask finished;
        try {
            if (result.status() == ToolResult.Status.OK) {
                finished = taskStore.transition(taskId, TaskEvent.COMPLETE, null, 0);
                appendResultEvent(taskId, "COMPLETE", "OK", result, idempotent);
            } else {
                finished = taskStore.transition(taskId, TaskEvent.FAIL, null, 0);
                appendResultEvent(taskId, "FAIL", "ERROR", result, idempotent);
            }
        } catch (RuntimeException ex) {
            throw new IllegalStateException("直接用户动作任务状态持久化失败: " + taskId, ex);
        }

        TaskResult taskResult = new TaskResult(taskId, null, finished.state(), null, result.content(),
                List.of(), null, new AgentTaskView(finished, null, taskStore.events(taskId)));
        if (sink != null) {
            sink.emit("task", taskResult.taskView());
            sink.emit("done", taskResult);
        }
        return new DirectActionResult(taskResult, result, false);
    }

    /**
     * 稳定幂等键的已完成任务原样重放已保存的工具结果；仍在执行或没有结果时明确拒绝，绝不重复副作用。
     */
    private DirectActionResult replay(AgentTask existing, String taskId, ResponseSink sink) {
        if (!TaskStateMachine.isTerminal(existing.state())) {
            throw new DirectActionInProgressException(
                    "直接用户动作仍在执行，禁止重复提交: " + taskId);
        }
        ToolResult stored = storedResult(taskStore.events(taskId));
        if (stored == null) {
            throw new DirectActionInProgressException(
                    "直接用户动作没有可重放的结果，禁止重复执行: " + taskId);
        }
        TaskResult taskResult = new TaskResult(taskId, null, existing.state(), existing.waitReason(),
                stored.content(), List.of(), null,
                new AgentTaskView(existing, null, taskStore.events(taskId)));
        if (sink != null) {
            sink.emit("task", taskResult.taskView());
            sink.emit("done", taskResult);
        }
        return new DirectActionResult(taskResult, stored, true);
    }

    private ToolResult storedResult(List<AgentTaskEvent> events) {
        for (int index = events.size() - 1; index >= 0; index--) {
            JsonNode metadata = events.get(index).metadata();
            if (metadata == null || !metadata.hasNonNull("resultStatus")) {
                continue;
            }
            ToolResult.Status status;
            try {
                status = ToolResult.Status.valueOf(metadata.path("resultStatus").asText());
            } catch (IllegalArgumentException ex) {
                continue;
            }
            JsonNode structuredData = metadata.has("structuredData")
                    && !metadata.get("structuredData").isNull() ? metadata.get("structuredData") : null;
            return new ToolResult(status, textValue(metadata, "content"), structuredData,
                    textValue(metadata, "errorCode"));
        }
        return null;
    }

    /**
     * 已有页面请求体声明的操作者优先（保持旧权限/审计口径）；否则以服务端会话为准；
     * 都没有时退化为稳定匿名身份，绝不信任请求中的其他身份字段。
     */
    private String actor(StartTask task) {
        if (task.userId() != null && !task.userId().isBlank()) {
            return task.userId();
        }
        String fromSession = sessionService.userId(task.sessionId());
        if (fromSession != null && !fromSession.isBlank()) {
            return fromSession;
        }
        return anonymousUserId(task.sessionId());
    }

    private AgentTool requireTool(String name) {
        return tools.stream()
                .filter(tool -> tool.name().equals(name))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("unknown direct action tool: " + name));
    }

    private static String message(StartTask task) {
        return task.message() == null || task.message().isBlank() ? "直接用户动作" : task.message();
    }

    private void appendEvent(String taskId, String type, String status, String errorCode) {
        taskStore.appendEvent(new AgentTaskEvent(newId(), taskId, "step-0", null, TraceContext.traceId(), null,
                type, 0L, status, errorCode, objectMapper.createObjectNode().put("step", 0), Instant.now()));
    }

    private void appendResultEvent(String taskId, String type, String status, ToolResult result,
                                   boolean replayable) {
        ObjectNode metadata = objectMapper.createObjectNode().put("step", 0);
        if (replayable) {
            metadata.put("resultStatus", result.status().name());
            if (result.content() != null) {
                metadata.put("content", result.content());
            }
            if (result.structuredData() != null) {
                metadata.set("structuredData", result.structuredData());
            }
            if (result.errorCode() != null) {
                metadata.put("errorCode", result.errorCode());
            }
        }
        taskStore.appendEvent(new AgentTaskEvent(newId(), taskId, "step-0", null, TraceContext.traceId(), null,
                type, 0L, status, result.errorCode(), metadata, Instant.now()));
    }

    static String anonymousUserId(String sessionId) {
        String digest = Digests.sha256Prefix(sessionId);
        String prefix = sessionId.length() > 45 ? sessionId.substring(0, 45) : sessionId;
        return "anonymous-" + prefix + "-" + digest.substring(0, 8);
    }

    private static String taskSession(String toolName, String key) {
        String session = "direct:" + toolName + ":" + key;
        return session.length() <= MAX_SESSION_KEY_LENGTH
                ? session : session.substring(0, MAX_SESSION_KEY_LENGTH);
    }

    private static String textValue(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.path(field);
        return value == null || value.isMissingNode() || value.isNull() ? null : value.asText();
    }

    /** 参数按字段名排序后序列化，保证同一请求的幂等键稳定。 */
    private static String canonical(JsonNode node) {
        StringBuilder builder = new StringBuilder();
        appendCanonical(node, builder);
        return builder.toString();
    }

    private static void appendCanonical(JsonNode node, StringBuilder builder) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            builder.append("null");
        } else if (node.isObject()) {
            List<String> names = new ArrayList<>();
            node.fieldNames().forEachRemaining(names::add);
            names.sort(String::compareTo);
            builder.append('{');
            for (int index = 0; index < names.size(); index++) {
                if (index > 0) {
                    builder.append(',');
                }
                builder.append('"').append(escape(names.get(index))).append("\":");
                appendCanonical(node.get(names.get(index)), builder);
            }
            builder.append('}');
        } else if (node.isArray()) {
            builder.append('[');
            for (int index = 0; index < node.size(); index++) {
                if (index > 0) {
                    builder.append(',');
                }
                appendCanonical(node.get(index), builder);
            }
            builder.append(']');
        } else {
            builder.append(node);
        }
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String sha256(String value) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static String newId() {
        return UUID.randomUUID().toString().replace("-", "");
    }
}
