package com.dimension.codeassistant.agent.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.dimension.codeassistant.agent.task.AgentTaskEvent;
import com.dimension.codeassistant.agent.task.AgentTaskStore;
import com.dimension.codeassistant.agent.task.ProductDocumentService;
import com.dimension.codeassistant.tool.ToolDefinition;
import com.dimension.codeassistant.tool.ToolPermission;
import com.dimension.codeassistant.tool.ToolPolicy;
import com.dimension.codeassistant.tool.ToolRegistry;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ToolGatewayTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    private ToolRegistry registry;
    private AgentTaskStore taskStore;
    private ProductDocumentService documents;
    private ToolGateway gateway;

    @BeforeEach
    void setUp() {
        registry = new ToolRegistry(new ToolPolicy());
        taskStore = mock(AgentTaskStore.class);
        documents = mock(ProductDocumentService.class);
        gateway = new ToolGateway(registry, taskStore, objectMapper, List.of(), documents);
    }

    @Test
    void invalid_json_arguments_do_not_invoke_business_tool() {
        TestTool tool = register(new TestTool("read_context", ToolPermission.READ, Duration.ofSeconds(1),
                (command, context) -> ok()));

        ToolResult result = execute(tool, TextNode.valueOf("{not-json"));

        assertThat(result.status()).isEqualTo(ToolResult.Status.FAILED);
        assertThat(result.errorCode()).isEqualTo("INVALID_ARGUMENTS");
        assertThat(tool.calls()).hasValue(0);
    }

    @Test
    void unknown_arguments_are_rejected_before_business_execution() {
        TestTool tool = register(new TestTool("read_context", ToolPermission.READ, Duration.ofSeconds(1),
                (command, context) -> ok()));
        JsonNode arguments = objectMapper.createObjectNode().put("value", "ok").put("extra", true);

        ToolResult result = execute(tool, arguments);

        assertThat(result.status()).isEqualTo(ToolResult.Status.FAILED);
        assertThat(result.errorCode()).isEqualTo("INVALID_ARGUMENTS");
        assertThat(tool.calls()).hasValue(0);
    }

    @Test
    void write_default_ask_becomes_waiting_without_execution() {
        TestTool tool = register(new TestTool("apply_patch", ToolPermission.WRITE, Duration.ofSeconds(1),
                (command, context) -> ok()));

        ToolResult result = execute(tool, validArguments());

        assertThat(result.status()).isEqualTo(ToolResult.Status.WAITING);
        assertThat(result.errorCode()).isEqualTo("PERMISSION_REQUIRED");
        assertThat(tool.calls()).hasValue(0);
    }

    @Test
    void denied_tool_does_not_execute() {
        TestTool tool = new TestTool("read_context", ToolPermission.READ, Duration.ofSeconds(1),
                (command, context) -> ok());
        registry.register(ToolDefinition.of(tool.name(), tool.permission()).denyFor("user-1"));

        ToolResult result = execute(tool, validArguments());

        assertThat(result.status()).isEqualTo(ToolResult.Status.DENIED);
        assertThat(result.errorCode()).isEqualTo("PERMISSION_DENIED");
        assertThat(tool.calls()).hasValue(0);
    }

    @Test
    void read_default_allow_executes_business_tool() {
        TestTool tool = register(new TestTool("read_context", ToolPermission.READ, Duration.ofSeconds(1),
                (command, context) -> ok()));

        ToolResult result = execute(tool, validArguments());

        assertThat(result.status()).isEqualTo(ToolResult.Status.OK);
        assertThat(result.content()).isEqualTo("done");
        assertThat(tool.calls()).hasValue(1);
    }

    @Test
    void audit_failure_does_not_change_tool_result() {
        TestTool tool = register(new TestTool("read_context", ToolPermission.READ, Duration.ofSeconds(1),
                (command, context) -> ok()));
        doThrow(new IllegalStateException("audit unavailable"))
                .when(taskStore).appendEvent(any(AgentTaskEvent.class));
        AtomicReference<ToolResult> returned = new AtomicReference<>();

        assertThatCode(() -> returned.set(execute(tool, validArguments()))).doesNotThrowAnyException();

        assertThat(returned.get().status()).isEqualTo(ToolResult.Status.OK);
        assertThat(returned.get().content()).isEqualTo("done");
        assertThat(tool.calls()).hasValue(1);
    }

    @Test
    void timeout_returns_failed() {
        TestTool tool = register(new TestTool("slow_read", ToolPermission.READ, Duration.ofMillis(30),
                (command, context) -> {
                    try {
                        Thread.sleep(2_000);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                    return ok();
                }));

        ToolResult result = execute(tool, validArguments());

        assertThat(result.status()).isEqualTo(ToolResult.Status.FAILED);
        assertThat(result.errorCode()).isEqualTo("TOOL_TIMEOUT");
    }

    @Test
    void non_cooperative_timeout_is_bounded_and_does_not_claim_worker_stopped() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        AtomicReference<Thread> worker = new AtomicReference<>();
        AtomicBoolean sideEffect = new AtomicBoolean();
        TestTool tool = register(new TestTool("uncooperative_read", ToolPermission.READ, Duration.ofMillis(30),
                (command, context) -> {
                    worker.set(Thread.currentThread());
                    try {
                        boolean released = false;
                        while (!released) {
                            try {
                                release.await();
                                released = true;
                            } catch (InterruptedException ex) {
                                // Deliberately violate the cooperative cancellation contract.
                            }
                        }
                        sideEffect.set(true);
                        return ok();
                    } finally {
                        finished.countDown();
                    }
                }));

        long startedAt = System.nanoTime();
        ToolResult result;
        long elapsedMs;
        try {
            result = execute(tool, validArguments());
            elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);

            assertThat(result.status()).isEqualTo(ToolResult.Status.FAILED);
            assertThat(result.errorCode()).isEqualTo("TOOL_TIMEOUT");
            assertThat(result.content()).contains("completion unknown", "must not be retried");
            assertThat(elapsedMs).isBetween(100L, 2_000L);
            assertThat(worker.get().isDaemon()).isTrue();
            assertThat(worker.get().isAlive()).isTrue();
            assertThat(sideEffect).isFalse();
            assertThat(tool.calls()).hasValue(1);
        } finally {
            release.countDown();
        }

        assertThat(finished.await(1, TimeUnit.SECONDS)).isTrue();
        assertThat(sideEffect).isTrue();
        assertThat(tool.calls()).hasValue(1);
    }

    @Test
    void tool_call_event_contains_result_but_not_sensitive_payload() {
        TestTool tool = register(new TestTool("read_context", ToolPermission.READ, Duration.ofSeconds(1),
                (command, context) -> ok()));

        ToolResult result = execute(tool, validArguments());

        ArgumentCaptor<AgentTaskEvent> captor = ArgumentCaptor.forClass(AgentTaskEvent.class);
        verify(taskStore).appendEvent(captor.capture());
        AgentTaskEvent event = captor.getValue();
        assertThat(event.taskId()).isEqualTo("task-1");
        assertThat(event.stepId()).isEqualTo("step-1");
        assertThat(event.documentVersion()).isEqualTo(7);
        assertThat(event.type()).isEqualTo("TOOL_CALL");
        assertThat(event.status()).isEqualTo(result.status().name());
        assertThat(event.errorCode()).isEqualTo(result.errorCode());
        assertThat(event.durationMs()).isNotNegative();
        assertThat(event.metadata().path("tool").asText()).isEqualTo("read_context");
        assertThat(event.metadata().has("arguments")).isFalse();
        assertThat(event.metadata().has("content")).isFalse();
    }

    @Test
    void lists_unified_tool_schemas() {
        TestTool tool = new TestTool("read_context", ToolPermission.READ, Duration.ofSeconds(1),
                (command, context) -> ok());
        gateway = new ToolGateway(registry, taskStore, objectMapper, List.of(tool), documents);

        List<ToolSchema> schemas = gateway.listSchemas();

        assertThat(schemas).singleElement().satisfies(schema -> {
            assertThat(schema.name()).isEqualTo("read_context");
            assertThat(schema.description()).isEqualTo("read_context description");
            assertThat(schema.inputSchema()).isEqualTo(tool.inputSchema());
        });
    }

    @Test
    void write_without_confirmed_document_is_rejected_before_permission_policy() {
        TestTool tool = register(new TestTool("apply_patch", ToolPermission.WRITE, Duration.ofSeconds(1),
                (command, context) -> ok()));

        ToolResult result = execute(tool, validArguments(),
                new ToolExecutionContext("user-1", "session-1", null, false));

        assertThat(result.status()).isEqualTo(ToolResult.Status.FAILED);
        assertThat(result.errorCode()).isEqualTo("DOCUMENT_CONFIRMATION_REQUIRED");
        assertThat(tool.calls()).hasValue(0);
    }

    @Test
    void unconfirmed_or_superseded_document_blocks_write_even_after_permission_allow() {
        TestTool tool = register(new TestTool("apply_patch", ToolPermission.WRITE, Duration.ofSeconds(1),
                (command, context) -> ok()));
        registry.register(ToolDefinition.of(tool.name(), ToolPermission.WRITE).allowFor("user-1"));
        doThrow(new ProductDocumentService.DocumentNotConfirmedException("DOCUMENT_CONFIRMATION_REQUIRED"))
                .when(documents).requireConfirmed("task-1", 7);

        ToolResult result = execute(tool, validArguments());

        assertThat(result.status()).isEqualTo(ToolResult.Status.FAILED);
        assertThat(result.errorCode()).isEqualTo("DOCUMENT_CONFIRMATION_REQUIRED");
        assertThat(tool.calls()).hasValue(0);
    }

    @Test
    void read_tool_never_requires_a_confirmed_document() {
        TestTool tool = register(new TestTool("read_context", ToolPermission.READ, Duration.ofSeconds(1),
                (command, context) -> ok()));

        ToolResult result = execute(tool, validArguments(),
                new ToolExecutionContext("user-1", "session-1", null, false));

        assertThat(result.status()).isEqualTo(ToolResult.Status.OK);
        assertThat(tool.calls()).hasValue(1);
    }

    @Test
    void direct_user_action_write_is_not_gated_by_the_agent_document_gate() {
        TestTool tool = register(new TestTool("apply_patch", ToolPermission.WRITE, Duration.ofSeconds(1),
                (command, context) -> ok()));
        registry.register(ToolDefinition.of(tool.name(), ToolPermission.WRITE).allowFor("user-1"));

        ToolResult result = execute(tool, validArguments(),
                new ToolExecutionContext("user-1", "session-1", null, true));

        assertThat(result.status()).isEqualTo(ToolResult.Status.OK);
        assertThat(tool.calls()).hasValue(1);
        verify(documents, never()).requireConfirmed(anyString(), anyInt());
    }

    @Test
    void confirmed_document_does_not_replace_the_permission_gate() {
        TestTool tool = register(new TestTool("apply_patch", ToolPermission.WRITE, Duration.ofSeconds(1),
                (command, context) -> ok()));

        ToolResult result = execute(tool, validArguments());

        assertThat(result.status()).isEqualTo(ToolResult.Status.WAITING);
        assertThat(result.errorCode()).isEqualTo("PERMISSION_REQUIRED");
        assertThat(tool.calls()).hasValue(0);
    }

    @Test
    void danger_tool_is_still_denied_after_document_confirmation() {
        TestTool tool = register(new TestTool("drop_project", ToolPermission.DANGER, Duration.ofSeconds(1),
                (command, context) -> ok()));

        ToolResult result = execute(tool, validArguments());

        assertThat(result.status()).isEqualTo(ToolResult.Status.DENIED);
        assertThat(result.errorCode()).isEqualTo("PERMISSION_DENIED");
        assertThat(tool.calls()).hasValue(0);
    }

    @Test
    void approved_write_bypasses_only_the_ask_decision_but_keeps_document_and_argument_guards() {
        TestTool tool = register(new TestTool("apply_patch", ToolPermission.WRITE, Duration.ofSeconds(1),
                (command, context) -> ok()));

        ToolResult withoutDocument = gateway.executeApproved(tool,
                new ToolCommand("task-1", "step-1", validArguments()),
                new ToolExecutionContext("user-1", "session-1", null, false));
        assertThat(withoutDocument.errorCode()).isEqualTo("DOCUMENT_CONFIRMATION_REQUIRED");

        ToolResult approved = gateway.executeApproved(tool,
                new ToolCommand("task-1", "step-1", validArguments()),
                new ToolExecutionContext("user-1", "session-1", 7, false));
        assertThat(approved.status()).isEqualTo(ToolResult.Status.OK);
        assertThat(tool.calls()).hasValue(1);
    }

    private TestTool register(TestTool tool) {
        registry.register(ToolDefinition.of(tool.name(), tool.permission()));
        return tool;
    }

    private ToolResult execute(TestTool tool, JsonNode arguments) {
        return execute(tool, arguments, new ToolExecutionContext("user-1", "session-1", 7, false));
    }

    private ToolResult execute(TestTool tool, JsonNode arguments, ToolExecutionContext context) {
        return gateway.execute(tool, new ToolCommand("task-1", "step-1", arguments), context);
    }

    private JsonNode validArguments() {
        return objectMapper.createObjectNode().put("value", "ok");
    }

    private static ToolResult ok() {
        return new ToolResult(ToolResult.Status.OK, "done", null, null);
    }

    @FunctionalInterface
    private interface Invocation {
        ToolResult execute(ToolCommand command, ToolExecutionContext context);
    }

    private static final class TestTool implements AgentTool {

        private final String name;
        private final ToolPermission permission;
        private final JsonNode inputSchema;
        private final Duration timeout;
        private final Invocation invocation;
        private final AtomicInteger calls = new AtomicInteger();

        private TestTool(String name, ToolPermission permission, Duration timeout, Invocation invocation) {
            this.name = name;
            this.permission = permission;
            this.inputSchema = new ObjectMapper().createObjectNode()
                    .put("type", "object")
                    .<com.fasterxml.jackson.databind.node.ObjectNode>set("properties",
                            new ObjectMapper().createObjectNode().set("value",
                                    new ObjectMapper().createObjectNode().put("type", "string")))
                    .put("additionalProperties", false)
                    .<com.fasterxml.jackson.databind.node.ObjectNode>set("required",
                            new ObjectMapper().createArrayNode().add("value"));
            this.timeout = timeout;
            this.invocation = invocation;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public String description() {
            return name + " description";
        }

        @Override
        public ToolPermission permission() {
            return permission;
        }

        @Override
        public JsonNode inputSchema() {
            return inputSchema;
        }

        @Override
        public Duration timeout() {
            return timeout;
        }

        @Override
        public ToolResult execute(ToolCommand command, ToolExecutionContext context) {
            calls.incrementAndGet();
            return invocation.execute(command, context);
        }

        private AtomicInteger calls() {
            return calls;
        }
    }
}
