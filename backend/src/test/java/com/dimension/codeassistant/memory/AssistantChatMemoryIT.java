package com.dimension.codeassistant.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import com.dimension.codeassistant.agent.model.AgentAction;
import com.dimension.codeassistant.agent.model.AgentModelRequest;
import com.dimension.codeassistant.agent.model.AgentModelResponse;
import com.dimension.codeassistant.clarify.ClarifyAttemptRepository;
import com.dimension.codeassistant.gateway.SseSender;
import com.dimension.codeassistant.orchestration.AssistantChatService;
import com.dimension.codeassistant.orchestration.ChatRequest;
import com.dimension.codeassistant.orchestration.ChatResponse;
import com.dimension.codeassistant.orchestration.ModelClient;
import com.dimension.codeassistant.orchestration.ModelUnavailableException;
import com.dimension.codeassistant.observability.TraceContext;
import com.dimension.codeassistant.session.MessageRepository;
import com.dimension.codeassistant.session.SessionRecord;
import com.dimension.codeassistant.session.SessionRepository;
import com.dimension.codeassistant.session.SessionService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password="
})
class AssistantChatMemoryIT {

    @Autowired
    private AssistantChatService chatService;

    @Autowired
    private SessionService sessionService;

    @Autowired
    private SessionRepository sessionRepository;

    @Autowired
    private MessageRepository messageRepository;

    @Autowired
    private UserMemoryService memoryService;

    @Autowired
    private UserMemoryRepository memoryRepository;

    @Autowired
    private UserMemorySettingsRepository settingsRepository;

    @Autowired
    private MemoryExtractionJobRepository jobRepository;

    @Autowired
    private ClarifyAttemptRepository clarifyAttemptRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ControllableModelClient modelClient;

    @BeforeEach
    void reset() {
        jobRepository.deleteAll();
        memoryRepository.deleteAll();
        settingsRepository.deleteAll();
        clarifyAttemptRepository.deleteAll();
        messageRepository.deleteAll();
        sessionRepository.deleteAll();
        modelClient.reset();
        TraceContext.bind("memory-test", null);
    }

    @AfterEach
    void clearTrace() {
        TraceContext.clear();
    }

    @Test
    void synchronous_chat_injects_memory_and_enqueues_after_saving_reply() {
        SessionRecord session = sessionService.create("u1", "同步会话");
        memoryService.create("u1", MemoryCategory.PREFERENCE, "回复语言", "使用中文");

        ChatResponse response = chatService.handle(request(session.sessionId(), normalMessage()));

        assertThat(response.content()).isEqualTo("确定回复");
        assertThat(modelClient.lastPrompt()).contains("user_global_memory", "回复语言", "使用中文");
        assertThat(messageRepository.listBySession(session.sessionId()))
                .extracting(message -> message.role() + ":" + message.content())
                .containsExactly("USER:" + normalMessage(), "ASSISTANT:确定回复");
        assertThat(jobCount(session.sessionId())).isEqualTo(1);
        MemoryExtractionJob job = onlyJob(session.sessionId());
        assertThat(job.turnId()).isEqualTo(response.turnId());
        assertThat(job.status()).isEqualTo("PENDING");
        assertThat(job.userMessage()).isEqualTo(normalMessage());
        assertThat(job.assistantMessage()).isEqualTo("确定回复");
    }

    @Test
    void streaming_chat_injects_memory_and_enqueues_complete_reply() {
        SessionRecord session = sessionService.create("u1", "流式会话");
        memoryService.create("u1", MemoryCategory.CONVENTION, "工作约定", "先写测试");
        RecordingSender sender = new RecordingSender(false);

        chatService.stream(request(session.sessionId(), normalMessage()), sender);

        assertThat(modelClient.lastPrompt()).contains("user_global_memory", "工作约定", "先写测试");
        assertThat(sender.events).containsExactly("meta", "delta", "done");
        assertThat(jobCount(session.sessionId())).isEqualTo(1);
        assertThat(onlyJob(session.sessionId()).assistantMessage()).isEqualTo("确定回复");
    }

    @Test
    void disabled_memory_is_not_injected_or_enqueued() {
        SessionRecord session = sessionService.create("u1", "关闭记忆");
        memoryService.create("u1", MemoryCategory.PREFERENCE, "回复语言", "使用中文");
        memoryService.setAutoEnabled("u1", false);

        chatService.handle(request(session.sessionId(), normalMessage()));

        assertThat(modelClient.lastPrompt()).doesNotContain("user_global_memory", "使用中文");
        assertThat(jobCount(session.sessionId())).isZero();
    }

    @Test
    void clarification_refusal_and_model_failure_do_not_enqueue() {
        SessionRecord clarify = sessionService.create("u1", "澄清");
        chatService.handle(request(clarify.sessionId(), "新增"));

        SessionRecord refusal = sessionService.create("u1", "拒答");
        chatService.handle(request(refusal.sessionId(), "今天天气怎么样"));

        SessionRecord failure = sessionService.create("u1", "失败");
        modelClient.fail = true;
        assertThatThrownBy(() -> chatService.handle(request(failure.sessionId(), normalMessage())))
                .isInstanceOf(ModelUnavailableException.class);

        assertThat(jobCount(clarify.sessionId())).isZero();
        assertThat(jobCount(refusal.sessionId())).isZero();
        assertThat(jobCount(failure.sessionId())).isZero();
    }

    @Test
    void disconnected_stream_does_not_save_partial_reply_or_enqueue() {
        SessionRecord session = sessionService.create("u1", "断连");
        RecordingSender sender = new RecordingSender(true);

        chatService.stream(request(session.sessionId(), normalMessage()), sender);

        assertThat(sender.events).containsExactly("meta", "delta");
        assertThat(messageRepository.listBySession(session.sessionId()))
                .extracting(message -> message.role()).containsExactly("USER");
        assertThat(jobCount(session.sessionId())).isZero();
    }

    private ChatRequest request(String sessionId, String message) {
        return new ChatRequest(sessionId, message, null, null);
    }

    private String normalMessage() {
        return "请用 2.0 版本在对话界面写一段代码";
    }

    private long jobCount(String sessionId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM memory_extraction_job WHERE session_id = ?", Long.class, sessionId);
        return count == null ? 0 : count;
    }

    private MemoryExtractionJob onlyJob(String sessionId) {
        String jobId = jdbcTemplate.queryForObject(
                "SELECT job_id FROM memory_extraction_job WHERE session_id = ?", String.class, sessionId);
        return jobRepository.find(jobId).orElseThrow();
    }

    @TestConfiguration
    static class ModelConfiguration {
        @Bean
        @Primary
        ControllableModelClient controllableModelClient() {
            return new ControllableModelClient();
        }
    }

    static class ControllableModelClient implements ModelClient {
        private final List<String> prompts = new CopyOnWriteArrayList<>();
        private volatile boolean fail;

        @Override
        public Completion complete(String prompt) {
            // 仅用于范围守卫的模型判定；聊天决策走 completeActions。
            return new Completion("IN_SCOPE", null);
        }

        @Override
        public AgentModelResponse completeActions(AgentModelRequest request) {
            prompts.add(request.prompt());
            if (fail) {
                throw new ModelUnavailableException("TEST_MODEL_FAILURE");
            }
            if (request.prompt().contains("【原始需求】\n新增")) {
                return new AgentModelResponse(List.of(new AgentAction(AgentAction.Type.ASK_USER,
                        "ask_user", com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode()
                        .put("question", "请补充目标平台版本"), "请补充目标平台版本")), null);
            }
            return new AgentModelResponse(List.of(new AgentAction(AgentAction.Type.FINAL_RESPONSE,
                    null, null, "确定回复")), null);
        }

        String lastPrompt() {
            return prompts.getLast();
        }

        void reset() {
            prompts.clear();
            fail = false;
        }
    }

    static class RecordingSender extends SseSender {
        private final boolean disconnectOnDelta;
        private final List<String> events = new CopyOnWriteArrayList<>();

        RecordingSender(boolean disconnectOnDelta) {
            super(new SseEmitter());
            this.disconnectOnDelta = disconnectOnDelta;
        }

        @Override
        public boolean send(String event, Object data) {
            events.add(event);
            return !(disconnectOnDelta && "delta".equals(event));
        }
    }
}
