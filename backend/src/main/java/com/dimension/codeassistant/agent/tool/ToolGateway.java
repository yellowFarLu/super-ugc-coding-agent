package com.dimension.codeassistant.agent.tool;

import com.dimension.codeassistant.agent.task.AgentTaskEvent;
import com.dimension.codeassistant.agent.task.AgentTaskStore;
import com.dimension.codeassistant.agent.task.ProductDocumentService;
import com.dimension.codeassistant.observability.TraceContext;
import com.dimension.codeassistant.tool.ToolDecision;
import com.dimension.codeassistant.tool.ToolPermission;
import com.dimension.codeassistant.tool.ToolRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class ToolGateway {

    private static final Logger log = LoggerFactory.getLogger(ToolGateway.class);

    public static final String INVALID_ARGUMENTS = "INVALID_ARGUMENTS";
    public static final String DOCUMENT_CONFIRMATION_REQUIRED = "DOCUMENT_CONFIRMATION_REQUIRED";
    public static final String PERMISSION_REQUIRED = "PERMISSION_REQUIRED";
    public static final String PERMISSION_DENIED = "PERMISSION_DENIED";
    /** 旧 /assistant/apply 与 /assistant/templates/assemble 的用户确认错误码，直接动作投影继续沿用。 */
    public static final String CONFIRMATION_REQUIRED = "CONFIRMATION_REQUIRED";
    public static final String TOOL_TIMEOUT = "TOOL_TIMEOUT";
    public static final String TOOL_FAILED = "TOOL_FAILED";

    private static final long CANCELLATION_GRACE_MILLIS = 100;
    private static final JsonSchemaFactory SCHEMA_FACTORY =
            JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012);

    private final ToolRegistry registry;
    private final AgentTaskStore taskStore;
    private final ObjectMapper objectMapper;
    private final List<AgentTool> tools;
    private final ProductDocumentService documents;

    public ToolGateway(ToolRegistry registry, AgentTaskStore taskStore,
                       ObjectMapper objectMapper, List<AgentTool> tools,
                       ProductDocumentService documents) {
        this.registry = registry;
        this.taskStore = taskStore;
        this.objectMapper = objectMapper;
        this.tools = List.copyOf(tools);
        this.documents = documents;
    }

    public List<ToolSchema> listSchemas() {
        return tools.stream()
                .map(tool -> new ToolSchema(tool.name(), tool.description(), tool.inputSchema()))
                .toList();
    }

    public ToolResult execute(AgentTool tool, ToolCommand command, ToolExecutionContext context) {
        long startNanos = System.nanoTime();
        ToolResult result = doExecute(tool, command, context, false);
        return audit(tool, command, context, result, elapsedMillis(startNanos));
    }

    /**
     * 用户已确认本次权限等待后的执行入口：只跳过 ASK 决策，参数、文档确认门与 DENY 仍然生效。
     */
    public ToolResult executeApproved(AgentTool tool, ToolCommand command, ToolExecutionContext context) {
        long startNanos = System.nanoTime();
        ToolResult result = doExecute(tool, command, context, true);
        return audit(tool, command, context, result, elapsedMillis(startNanos));
    }

    private ToolResult audit(AgentTool tool, ToolCommand command, ToolExecutionContext context,
                             ToolResult result, long durationMs) {
        try {
            taskStore.appendEvent(new AgentTaskEvent(
                    UUID.randomUUID().toString(),
                    command.taskId(),
                    command.stepId(),
                    context.confirmedDocumentVersion(),
                    TraceContext.traceId(),
                    null,
                    "TOOL_CALL",
                    durationMs,
                    result.status().name(),
                    result.errorCode(),
                    objectMapper.createObjectNode().put("tool", tool.name()),
                    Instant.now()));
        } catch (RuntimeException ex) {
            log.warn("agent tool audit append failed tool={} taskId={} stepId={} error={}",
                    tool.name(), command.taskId(), command.stepId(), ex.toString());
        }
        return result;
    }

    private static long elapsedMillis(long startNanos) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    }

    private ToolResult doExecute(AgentTool tool, ToolCommand command, ToolExecutionContext context,
                                 boolean approved) {
        ToolResult invalid = validateArguments(tool, command.arguments());
        if (invalid != null) {
            return invalid;
        }

        ToolResult documentMissing = requireConfirmedDocument(tool, command, context);
        if (documentMissing != null) {
            return documentMissing;
        }

        ToolDecision decision = registry.decide(context.userId(), tool.name());
        if (decision.decision() == ToolDecision.Decision.ASK && !approved) {
            return new ToolResult(ToolResult.Status.WAITING, decision.reason(), null, PERMISSION_REQUIRED);
        }
        if (decision.decision() == ToolDecision.Decision.DENY) {
            return new ToolResult(ToolResult.Status.DENIED, decision.reason(), null, PERMISSION_DENIED);
        }
        return invoke(tool, command, context);
    }

    private ToolResult requireConfirmedDocument(AgentTool tool, ToolCommand command, ToolExecutionContext context) {
        if (tool.permission() == ToolPermission.READ || context.directUserAction()) {
            return null;
        }
        Integer version = context.confirmedDocumentVersion();
        if (version == null) {
            return new ToolResult(ToolResult.Status.FAILED,
                    "执行写入前必须确认当前产品文档版本", null, DOCUMENT_CONFIRMATION_REQUIRED);
        }
        try {
            documents.requireConfirmed(command.taskId(), version);
            return null;
        } catch (ProductDocumentService.DocumentNotConfirmedException ex) {
            return new ToolResult(ToolResult.Status.FAILED, ex.getMessage(), null, DOCUMENT_CONFIRMATION_REQUIRED);
        }
    }

    private ToolResult validateArguments(AgentTool tool, JsonNode arguments) {
        if (arguments == null) {
            return invalidArguments("Tool arguments are required");
        }
        JsonSchema schema = SCHEMA_FACTORY.getSchema(tool.inputSchema());
        Set<ValidationMessage> violations = schema.validate(arguments);
        if (violations.isEmpty()) {
            return null;
        }
        String message = violations.stream()
                .map(ValidationMessage::getMessage)
                .sorted()
                .collect(Collectors.joining("; "));
        return invalidArguments(message);
    }

    private ToolResult invalidArguments(String message) {
        return new ToolResult(ToolResult.Status.FAILED, message, null, INVALID_ARGUMENTS);
    }

    private ToolResult invoke(AgentTool tool, ToolCommand command, ToolExecutionContext context) {
        ExecutorService executor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "agent-tool-" + tool.name());
            thread.setDaemon(true);
            return thread;
        });
        Future<ToolResult> future = executor.submit(() -> tool.execute(command, context));
        try {
            return future.get(tool.timeout().toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException ex) {
            future.cancel(true);
            return new ToolResult(ToolResult.Status.FAILED,
                    "Tool execution timed out; completion unknown, tool call must not be retried automatically",
                    null, TOOL_TIMEOUT);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new ToolResult(ToolResult.Status.FAILED, "Tool execution interrupted", null, TOOL_FAILED);
        } catch (ExecutionException ex) {
            return new ToolResult(ToolResult.Status.FAILED, "Tool execution failed", null, TOOL_FAILED);
        } finally {
            executor.shutdownNow();
            try {
                if (!executor.awaitTermination(CANCELLATION_GRACE_MILLIS, TimeUnit.MILLISECONDS)) {
                    log.warn("agent tool worker did not stop after cancellation tool={} taskId={} stepId={}; "
                            + "completion remains unknown", tool.name(), command.taskId(), command.stepId());
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
