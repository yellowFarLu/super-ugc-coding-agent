package com.dimension.codeassistant.agent.runtime;

import com.dimension.codeassistant.agent.model.AgentAction;
import com.dimension.codeassistant.agent.model.AgentActionParser;
import com.dimension.codeassistant.agent.model.AgentModelRequest;
import com.dimension.codeassistant.agent.model.AgentModelResponse;
import com.dimension.codeassistant.agent.task.DocumentSource;
import com.dimension.codeassistant.agent.tool.AgentTool;
import com.dimension.codeassistant.agent.tool.ToolCommand;
import com.dimension.codeassistant.agent.tool.ToolExecutionContext;
import com.dimension.codeassistant.agent.tool.ToolResult;
import com.dimension.codeassistant.knowledge.KnowledgeResult;
import com.dimension.codeassistant.knowledge.KnowledgeSource;
import com.dimension.codeassistant.memory.history.HistoricalEvent;
import com.dimension.codeassistant.memory.history.HistoricalEventQuery;
import com.dimension.codeassistant.memory.history.HistoricalEventStore;
import com.dimension.codeassistant.orchestration.ModelClient;
import com.dimension.codeassistant.session.SessionRecord;
import com.dimension.codeassistant.tool.ToolPermission;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * Task 14 共享测试支撑：脚本化模型、写入工具、历史事件存储与 SSE 录制，
 * 供 AgentObservabilityIT / AgentFailureIT 复用，镜像现有 IT 的注解与依赖注入方式。
 */
final class AgentRuntimeHarness {

    private AgentRuntimeHarness() {
    }

    @TestConfiguration
    static class HarnessConfig {

        @Bean
        @Primary
        ScriptedModelClient scriptedModelClient() {
            return new ScriptedModelClient();
        }

        @Bean
        RecordingWriteTool recordingWriteTool(ObjectMapper objectMapper) {
            return new RecordingWriteTool(objectMapper);
        }

        @Bean
        @Primary
        InMemoryHistoricalEventStore inMemoryHistoricalEventStore() {
            return new InMemoryHistoricalEventStore();
        }
    }

    static StartTask start(SessionRecord session, String message, String projectId) {
        return new StartTask(session.sessionId(), "CHAT", message, "script", null, projectId);
    }

    static AgentModelResponse ask(String question) {
        return new AgentModelResponse(List.of(new AgentAction(AgentAction.Type.ASK_USER, "ask_user",
                JsonNodeFactory.instance.objectNode().put("question", question), question)), null);
    }

    static AgentModelResponse finalResponse(String content) {
        return new AgentModelResponse(List.of(new AgentAction(AgentAction.Type.FINAL_RESPONSE,
                null, null, content)), null);
    }

    static AgentModelResponse tool(String name, String value) {
        return new AgentModelResponse(List.of(new AgentAction(AgentAction.Type.TOOL_CALL, name,
                JsonNodeFactory.instance.objectNode().put("value", value), null)), null);
    }

    static AgentModelResponse knowledgeAction(String query) {
        return new AgentModelResponse(List.of(new AgentAction(AgentAction.Type.KNOWLEDGE_SEARCH, "knowledge_search",
                JsonNodeFactory.instance.objectNode().put("query", query).put("version", "2.0"), null)), null);
    }

    static AgentModelResponse presentResponse(String markdown, List<DocumentSource> sources,
                                              List<String> assumptions) {
        ObjectNode arguments = JsonNodeFactory.instance.objectNode();
        arguments.put("markdown", markdown);
        var sourceNodes = arguments.putArray("sources");
        for (DocumentSource source : sources) {
            sourceNodes.addObject()
                    .put("docId", source.docId())
                    .put("filename", source.filename())
                    .put("versionNo", source.versionNo())
                    .put("pageNo", source.pageNo())
                    .put("snippet", source.snippet());
        }
        var assumptionNodes = arguments.putArray("assumptions");
        assumptions.forEach(assumptionNodes::add);
        return new AgentModelResponse(List.of(new AgentAction(AgentAction.Type.PRESENT_PRODUCT_DOCUMENT,
                "present_product_document", arguments, null)), null);
    }

    static KnowledgeResult knowledgeResult(String context, String docId) {
        return new KnowledgeResult(List.of(new KnowledgeSource(1, docId, 2, 1, context,
                "artifact-" + docId, 1.0, docId + ".pdf")), context, false, KnowledgeResult.HIGH);
    }

    static DocumentSource source(String docId) {
        return new DocumentSource(docId, docId + ".pdf", 2, 1, "片段");
    }

    static String markdown(String title) {
        return """
                # 需求产品文档：%s
                ## 1. 需求背景与目标
                背景说明。
                ## 2. 用户原始需求与澄清结论
                原始需求说明。
                ## 3. 功能范围与非目标
                范围说明。
                ## 4. 关键代码、API、平台版本和使用约束
                API 说明。
                ## 5. 历史背景与可复用方案
                历史说明。
                ## 6. 交互、数据和边界条件
                边界说明。
                ## 7. 实施步骤与影响范围
                步骤说明。
                ## 8. 验收标准
                验收说明。
                ## 9. wiki-Agent 来源列表
                来源说明。
                ## 10. 未验证假设、检索失败或缺失信息
                假设说明。
                """.formatted(title);
    }

    static RuntimeException invalidProtocol() {
        try {
            new AgentActionParser(new ObjectMapper()).parse(JsonNodeFactory.instance.objectNode(), List.of());
            throw new AssertionError("invalid protocol unexpectedly parsed");
        } catch (AgentActionParser.ParseException ex) {
            return ex;
        }
    }

    static void awaitRelease(CountDownLatch release) {
        try {
            if (!release.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("timed out waiting to release test hook");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted while waiting for test hook", ex);
        }
    }

    static class ScriptedModelClient implements ModelClient {
        private final Queue<Object> actionResponses = new ArrayDeque<>();
        private final Queue<String> textResponses = new ArrayDeque<>();
        private final List<String> prompts = new ArrayList<>();
        private volatile CountDownLatch actionEntered;
        private volatile CountDownLatch actionRelease;

        void actions(AgentModelResponse response) {
            actionResponses.add(response);
        }

        void failures(RuntimeException... failures) {
            actionResponses.addAll(List.of(failures));
        }

        void text(String text) {
            textResponses.add(text);
        }

        void blockNextAction(CountDownLatch entered, CountDownLatch release) {
            actionEntered = entered;
            actionRelease = release;
        }

        void reset() {
            actionResponses.clear();
            textResponses.clear();
            prompts.clear();
            actionEntered = null;
            actionRelease = null;
        }

        /** 返回运行时发给模型的完整 Prompt 文本列表（按调用顺序），供断言记忆裁剪使用。 */
        List<String> recordedPrompts() {
            return prompts;
        }

        @Override
        public AgentModelResponse completeActions(AgentModelRequest request) {
            prompts.add(request.prompt());
            Object response = actionResponses.poll();
            CountDownLatch entered = actionEntered;
            CountDownLatch release = actionRelease;
            actionEntered = null;
            actionRelease = null;
            if (entered != null) {
                entered.countDown();
                awaitRelease(release);
            }
            if (response == null) {
                throw new AssertionError("no scripted action response");
            }
            if (response instanceof RuntimeException failure) {
                throw failure;
            }
            return (AgentModelResponse) response;
        }

        @Override
        public Completion complete(String prompt, String imageDataUrl) {
            String content = textResponses.isEmpty() ? "{\"memories\":[]}" : textResponses.poll();
            return new Completion(content, new Usage(1L, 1L, 2L, BigDecimal.ZERO));
        }

        @Override
        public Completion complete(String prompt) {
            return complete(prompt, null);
        }
    }

    static class RecordingWriteTool implements AgentTool {
        private final ObjectMapper objectMapper;
        final List<String> values = new ArrayList<>();
        final List<String> stepIds = new ArrayList<>();
        private volatile long sleepMs;
        private volatile Duration timeout = Duration.ofSeconds(5);

        RecordingWriteTool(ObjectMapper objectMapper) {
            this.objectMapper = objectMapper;
        }

        void reset() {
            values.clear();
            stepIds.clear();
            sleepMs = 0L;
            timeout = Duration.ofSeconds(5);
        }

        void slow(long sleepMs, Duration timeout) {
            this.sleepMs = sleepMs;
            this.timeout = timeout;
        }

        @Override
        public String name() {
            return "recording_write";
        }

        @Override
        public ToolPermission permission() {
            return ToolPermission.WRITE;
        }

        @Override
        public JsonNode inputSchema() {
            return objectMapper.createObjectNode()
                    .put("type", "object")
                    .set("properties", objectMapper.createObjectNode()
                            .set("value", objectMapper.createObjectNode().put("type", "string")));
        }

        @Override
        public Duration timeout() {
            return timeout;
        }

        @Override
        public ToolResult execute(ToolCommand command, ToolExecutionContext context) {
            if (sleepMs > 0) {
                try {
                    Thread.sleep(sleepMs);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
            String value = command.arguments().path("value").asText();
            values.add(value);
            stepIds.add(command.stepId());
            return new ToolResult(ToolResult.Status.OK, "recorded:" + value,
                    objectMapper.createObjectNode().put("value", value), null);
        }
    }

    static class InMemoryHistoricalEventStore implements HistoricalEventStore {
        private final List<HistoricalEvent> savedParents = new ArrayList<>();
        private volatile boolean failSearch;

        void reset() {
            savedParents.clear();
            failSearch = false;
        }

        void failSearch() {
            this.failSearch = true;
        }

        @Override
        public void saveParentWithChildren(HistoricalEvent parent, List<HistoricalEvent> children,
                                           List<float[]> childVectors) {
            savedParents.add(parent);
        }

        @Override
        public List<HistoricalEvent> search(HistoricalEventQuery query) {
            if (failSearch) {
                throw new IllegalStateException("milvus unavailable");
            }
            return List.of();
        }

        @Override
        public boolean deactivate(String eventId, String userId) {
            return false;
        }
    }

    static class RecordingSink implements ResponseSink {
        private final boolean disconnectOnDelta;
        private final List<String> names = new ArrayList<>();
        private final List<Object> payloads = new ArrayList<>();
        private volatile String taskId;

        RecordingSink() {
            this(false);
        }

        RecordingSink(boolean disconnectOnDelta) {
            this.disconnectOnDelta = disconnectOnDelta;
        }

        @Override
        public boolean emit(String eventName, Object payload) {
            names.add(eventName);
            payloads.add(payload);
            if ("meta".equals(eventName) && payload instanceof Map<?, ?> values) {
                taskId = (String) values.get("taskId");
            }
            if ("delta".equals(eventName) && disconnectOnDelta) {
                return false;
            }
            return true;
        }

        String taskId() {
            return taskId;
        }

        List<String> names() {
            return names;
        }

        @SuppressWarnings("unchecked")
        Map<String, Object> payload(String name) {
            for (int index = names.size() - 1; index >= 0; index--) {
                if (names.get(index).equals(name) && payloads.get(index) instanceof Map<?, ?> map) {
                    return (Map<String, Object>) map;
                }
            }
            return Map.of();
        }
    }
}
