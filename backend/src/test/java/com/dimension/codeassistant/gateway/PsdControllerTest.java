package com.dimension.codeassistant.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

import com.dimension.codeassistant.agent.runtime.DirectUserActionAdapter;
import com.dimension.codeassistant.agent.task.AgentTask;
import com.dimension.codeassistant.agent.task.AgentTaskEvent;
import com.dimension.codeassistant.agent.task.AgentTaskStore;
import com.dimension.codeassistant.agent.task.AgentTaskView;
import com.dimension.codeassistant.agent.task.WaitReason;
import com.dimension.codeassistant.agent.tool.AgentTool;
import com.dimension.codeassistant.agent.tool.PsdAgentTool;
import com.dimension.codeassistant.agent.tool.ToolGateway;
import com.dimension.codeassistant.psd.PsdGenerateResult;
import com.dimension.codeassistant.psd.PsdParseException;
import com.dimension.codeassistant.psd.PsdPipeline;
import com.dimension.codeassistant.psd.PsdUiService;
import com.dimension.codeassistant.session.SessionService;
import com.dimension.codeassistant.taskplan.TaskEvent;
import com.dimension.codeassistant.taskplan.TaskState;
import com.dimension.codeassistant.tool.ToolPolicy;
import com.dimension.codeassistant.tool.ToolRegistry;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;

class PsdControllerTest {

    @TempDir
    Path tempDir;

    @Test
    void generate_ui_passes_empty_exclusions_named_directory_and_type_overrides() throws IOException {
        CapturingPsdUiService service = new CapturingPsdUiService(tempDir);
        PsdController controller = controller(service);
        MockMultipartFile file = new MockMultipartFile("file", "ui.psd", "application/octet-stream", new byte[]{1});

        controller.generateUi(file, "", "assets/shop_ui", "{\"0\":\"BUTTON\",\"2\":\"TEXT\"}", "session-1");

        assertThat(service.indices).isEmpty();
        assertThat(service.assetDirectory).isEqualTo("assets/shop_ui");
        assertThat(service.typeOverrides).containsExactlyInAnyOrderEntriesOf(Map.of(0, "BUTTON", 2, "TEXT"));
    }

    @Test
    void generate_ui_rejects_malformed_type_overrides() {
        CapturingPsdUiService service = new CapturingPsdUiService(tempDir);
        PsdController controller = controller(service);
        MockMultipartFile file = new MockMultipartFile("file", "ui.psd", "application/octet-stream", new byte[]{1});

        assertThatThrownBy(() -> controller.generateUi(file, null, "assets/shop_ui", "not-json", "session-1"))
                .isInstanceOf(PsdParseException.class)
                .hasMessageContaining("Invalid type overrides");
        assertThat(service.assetDirectory).isNull();
    }

    private static PsdController controller(PsdUiService service) {
        ObjectMapper mapper = new ObjectMapper();
        ToolRegistry registry = new ToolRegistry(new ToolPolicy());
        AgentTaskStore store = new InMemoryTaskStore();
        List<AgentTool> tools = List.of(new PsdAgentTool(service, registry, mapper));
        ToolGateway gateway = new ToolGateway(registry, store, mapper, tools, null);
        DirectUserActionAdapter adapter = new DirectUserActionAdapter(
                store, gateway, mock(SessionService.class), tools, mapper);
        return new PsdController(adapter, null, null, mapper);
    }

    private static final class InMemoryTaskStore implements AgentTaskStore {

        private final List<AgentTaskEvent> events = new ArrayList<>();

        @Override
        public AgentTask create(String taskId, String sessionId, String userId, String source, String originalRequest) {
            Instant now = Instant.now();
            return new AgentTask(taskId, sessionId, userId, source, TaskState.PENDING, null, 0, null,
                    true, now, now, null);
        }

        @Override
        public AgentTask getOwned(String taskId, String sessionId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<AgentTask> findActive(String sessionId) {
            return Optional.empty();
        }

        @Override
        public <T> T withSessionLock(String sessionId, Supplier<T> action) {
            return action.get();
        }

        @Override
        public AgentTask transition(String taskId, TaskEvent event, WaitReason reason, int currentStep) {
            Instant now = Instant.now();
            TaskState state = event == TaskEvent.FAIL ? TaskState.FAILED : TaskState.COMPLETED;
            return new AgentTask(taskId, "session-1", "u1", "psd_generate_ui", state, reason, currentStep, null,
                    false, now, now, now);
        }

        @Override
        public void appendEvent(AgentTaskEvent event) {
            events.add(event);
        }

        @Override
        public List<AgentTaskEvent> events(String taskId) {
            return List.copyOf(events);
        }

        @Override
        public Optional<AgentTaskView> currentView(String sessionId) {
            return Optional.empty();
        }
    }

    private static final class CapturingPsdUiService extends PsdUiService {
        private List<Integer> indices;
        private String assetDirectory;
        private Map<Integer, String> typeOverrides;

        private CapturingPsdUiService(Path tempDir) {
            super(new PsdPipeline(), null, tempDir.resolve("project").toString());
        }

        @Override
        public PsdGenerateResult generate(Path psd, List<Integer> selectedIndices, String assetDirectory,
                                          Map<Integer, String> typeOverrides) {
            this.indices = selectedIndices;
            this.assetDirectory = assetDirectory;
            this.typeOverrides = typeOverrides;
            return new PsdGenerateResult(0, 0, 0, false, null, List.of(), "", false, null, -1, -1,
                    false, null, "shop_ui");
        }
    }
}
