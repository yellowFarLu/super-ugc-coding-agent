package com.dimension.codeassistant.memory.history;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.dimension.codeassistant.memory.MemoryFacade;
import com.dimension.codeassistant.memory.MemoryQuery;
import com.dimension.codeassistant.memory.MemorySnapshot;
import com.dimension.codeassistant.memory.ShortTermTurnStore;
import com.dimension.codeassistant.memory.handoff.HandoffStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.milvus.v2.client.ConnectConfig;
import io.milvus.v2.client.MilvusClientV2;
import io.milvus.v2.service.collection.request.DropCollectionReq;
import io.milvus.v2.service.collection.request.HasCollectionReq;
import io.milvus.v2.service.vector.request.DeleteReq;
import io.milvus.v2.service.vector.request.QueryReq;
import io.milvus.v2.service.vector.response.QueryResp;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 真实 MySQL + Milvus 验证；不使用 Assumption、@Disabled 或 JVM 向量替身。
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password=",
        "assistant.memory.history.milvus.uri=http://127.0.0.1:19530",
        "assistant.memory.history.milvus.database=default",
        "assistant.memory.history.milvus.collection=ugc_agent_history",
        "assistant.memory.history.embedding.dimension=1024"
})
class HistoricalEventStoreIT {

    private static final String MILVUS_URI = "http://127.0.0.1:19530";
    private static final String COLLECTION = "ugc_agent_history";
    private static final int DIMENSION = 1024;
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final String RUN_ID = UUID.randomUUID().toString().substring(0, 8);

    private static MilvusClientV2 inspectionClient;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private HttpServer embeddingServer;
    private MilvusHistoricalEventStore store;
    private JdbcHistoricalEventMetadataStore metadataStore;

    @BeforeAll
    static void connectRealMilvus() {
        inspectionClient = new MilvusClientV2(ConnectConfig.builder()
                .uri(MILVUS_URI)
                .dbName("default")
                .build());
    }

    @AfterAll
    static void closeRealMilvus() {
        if (inspectionClient != null) {
            inspectionClient.close();
        }
    }

    @BeforeEach
    void setUp() throws IOException {
        jdbcTemplate.update("DELETE FROM historical_event WHERE event_id LIKE 'history-it-%'");
        jdbcTemplate.update("DELETE FROM agent_task WHERE task_id LIKE 'history-it-%'");
        deleteTestVectors();
        embeddingServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        embeddingServer.createContext("/embeddings", this::embeddingResponse);
        embeddingServer.start();
        EmbeddingClient embeddingClient = new OpenAiCompatibleEmbeddingClient(
                OBJECT_MAPPER,
                "http://127.0.0.1:" + embeddingServer.getAddress().getPort(),
                "test-key", "history-embedding", 2);
        metadataStore = new JdbcHistoricalEventMetadataStore(jdbcTemplate, OBJECT_MAPPER);
        store = new MilvusHistoricalEventStore(
                metadataStore, embeddingClient, MILVUS_URI, "default", COLLECTION, DIMENSION);
    }

    @AfterEach
    void tearDown() {
        if (store != null) {
            store.close();
        }
        if (embeddingServer != null) {
            embeddingServer.stop(0);
        }
        deleteTestVectors();
    }

    @Test
    void real_mysql_and_milvus_save_parent_with_children_and_recall_parent() {
        String userId = user("roundtrip");
        HistoricalEvent parent = parent("history-it-roundtrip-parent", userId, "project-a", "session-a");
        HistoricalEvent first = child(parent, "history-it-roundtrip-child-1", "提炼摘要：先确认版本");
        HistoricalEvent second = child(parent, "history-it-roundtrip-child-2", "提炼摘要：保留决策与反思");

        store.saveParentWithChildren(parent, List.of(first, second), List.of(vector(0.4f), vector(1.0f)));
        List<HistoricalEvent> recalled = store.search(query(userId, "project-a", "session-a", false, false, 0));

        assertThat(recalled).extracting(HistoricalEvent::eventId).containsExactly(parent.eventId());
        assertThat(recalled.get(0).goal()).isEqualTo("目标-" + parent.eventId());
        assertThat(recalled.get(0).decisions()).isEqualTo("决策-" + parent.eventId());
        assertThat(recalled.get(0).sources().path(0).path("artifactId").asText()).isEqualTo("artifact-1");
        assertThat(recalled.get(0).indexStatus()).isEqualTo("INDEXED");
        assertThat(countRows("historical_event", "event_id", parent.eventId())).isEqualTo(1);
        assertThat(countRows("historical_event", "parent_id", parent.eventId())).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT execution_summary FROM historical_event WHERE event_id = 'history-it-roundtrip-child-2'",
                String.class)).isEqualTo("提炼摘要：保留决策与反思");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM information_schema.tables
                WHERE table_schema = DATABASE() AND table_name = 'historical_event_job'
                """, Integer.class)).isEqualTo(1);
    }

    @Test
    void real_milvus_ranks_by_relevance_limits_default_to_five_and_isolates_scope() {
        String userId = user("ranking");
        for (int i = 0; i < 6; i++) {
            HistoricalEvent parent = parent("history-it-ranking-" + i, userId, "project-a", "session-a");
            store.saveParentWithChildren(parent, List.of(child(parent, parent.eventId() + "-child", "相关摘要-" + i)),
                    List.of(vector(0.99f - i * 0.01f)));
        }
        saveVectorOnlyDistractor("history-it-other-user", user("other"), "project-a", "session-a");
        saveVectorOnlyDistractor("history-it-other-project", userId, "project-b", "session-a");
        saveVectorOnlyDistractor("history-it-other-session", userId, "project-a", "session-b");

        List<HistoricalEvent> recalled = store.search(query(userId, "project-a", "session-a", false, false, 0));

        assertThat(recalled).hasSize(5);
        assertThat(recalled).extracting(HistoricalEvent::eventId).containsExactly(
                "history-it-ranking-0", "history-it-ranking-1", "history-it-ranking-2",
                "history-it-ranking-3", "history-it-ranking-4");
    }

    @Test
    void real_milvus_cross_scope_flags_expand_only_the_requested_scope() {
        String userId = user("scope");
        saveOne("history-it-scope-p1-s1", userId, "project-a", "session-a", 1.0f);
        saveOne("history-it-scope-p1-s2", userId, "project-a", "session-b", 0.9f);
        saveOne("history-it-scope-p2-s1", userId, "project-b", "session-a", 0.8f);
        saveOne("history-it-scope-other-user", user("scope-other"), "project-a", "session-a", 1.0f);

        assertThat(store.search(query(userId, "project-a", "session-a", false, false, 10)))
                .extracting(HistoricalEvent::eventId).containsExactly("history-it-scope-p1-s1");
        assertThat(store.search(query(userId, "project-a", "session-a", true, false, 10)))
                .extracting(HistoricalEvent::eventId)
                .containsExactlyInAnyOrder("history-it-scope-p1-s1", "history-it-scope-p1-s2");
        assertThat(store.search(query(userId, "project-a", "session-a", false, true, 10)))
                .extracting(HistoricalEvent::eventId)
                .containsExactlyInAnyOrder("history-it-scope-p1-s1", "history-it-scope-p2-s1");
        assertThat(store.search(query(userId, "project-a", "session-a", true, true, 10)))
                .extracting(HistoricalEvent::eventId)
                .containsExactlyInAnyOrder("history-it-scope-p1-s1", "history-it-scope-p1-s2",
                        "history-it-scope-p2-s1");
    }

    @Test
    void soft_delete_marks_mysql_and_milvus_inactive_and_hides_parent() {
        String userId = user("delete");
        HistoricalEvent parent = parent("history-it-delete-parent", userId, "project-a", "session-a");
        HistoricalEvent child = child(parent, "history-it-delete-child", "可删除摘要");
        store.saveParentWithChildren(parent, List.of(child), List.of(vector(1.0f)));

        assertThat(store.deactivate(parent.eventId(), "attacker-" + userId)).isFalse();
        assertThat(store.search(query(userId, "project-a", "session-a", false, false, 0))).hasSize(1);
        assertThat(store.deactivate(parent.eventId(), userId)).isTrue();

        assertThat(store.search(query(userId, "project-a", "session-a", false, false, 0))).isEmpty();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM historical_event WHERE event_id IN (?, ?) AND is_active = TRUE",
                Integer.class, parent.eventId(), child.eventId())).isZero();
        QueryResp vectorRow = inspectionClient.query(QueryReq.builder()
                .collectionName(COLLECTION)
                .filter("event_id == \"" + child.eventId() + "\"")
                .outputFields(List.of("is_active"))
                .build());
        assertThat(vectorRow.getQueryResults()).singleElement().satisfies(
                row -> assertThat(row.getEntity().get("is_active")).isEqualTo(false));
    }

    @Test
    void soft_delete_failure_remains_pending_and_same_public_operation_retries_compensation() {
        String userId = user("delete-retry");
        HistoricalEvent parent = parent("history-it-delete-retry-parent", userId, "project-a", "session-a");
        HistoricalEvent child = child(parent, "history-it-delete-retry-child", "补偿摘要");
        store.saveParentWithChildren(parent, List.of(child), List.of(vector(1.0f)));
        inspectionClient.dropCollection(DropCollectionReq.builder().collectionName(COLLECTION).build());

        assertThat(store.deactivate(parent.eventId(), userId)).isTrue();
        assertThat(indexStatus(parent.eventId())).isEqualTo("DEACTIVATION_PENDING");

        store.close();
        assertThat(store.deactivate(parent.eventId(), userId)).isTrue();
        assertThat(indexStatus(parent.eventId())).isEqualTo("DEACTIVATED");
        assertThat(inspectionClient.hasCollection(
                HasCollectionReq.builder().collectionName(COLLECTION).build())).isTrue();
    }

    @Test
    void real_milvus_parent_grouping_returns_enough_parents_when_fifty_children_fill_old_topk() {
        String userId = user("parent-grouping");
        HistoricalEvent dense = parent("history-it-grouping-dense", userId, "project-a", "session-a");
        List<HistoricalEvent> children = new ArrayList<>();
        List<float[]> vectors = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            children.add(child(dense, dense.eventId() + "-child-" + i, "同父摘要-" + i));
            vectors.add(vector(1.0f));
        }
        store.saveParentWithChildren(dense, children, vectors);
        HistoricalEvent second = parent("history-it-grouping-second", userId, "project-a", "session-a");
        store.saveParentWithChildren(second,
                List.of(child(second, second.eventId() + "-child", "第二父事件")), List.of(vector(0.99f)));

        List<HistoricalEvent> recalled = store.search(query(userId, "project-a", "session-a", false, false, 2));

        assertThat(recalled).extracting(HistoricalEvent::eventId)
                .containsExactly(dense.eventId(), second.eventId());
    }

    @Test
    void child_rows_discard_non_summary_payload_and_keep_only_association_metadata() {
        String userId = user("child-mapping");
        HistoricalEvent parent = parent("history-it-child-mapping-parent", userId, "project-a", "session-a");
        HistoricalEvent child = childWithIdentity(parent, "history-it-child-mapping-child", parent.eventId(),
                parent.userId(), parent.projectId(), parent.sessionId(), parent.taskId());
        child = new HistoricalEvent(child.eventId(), child.parentId(), child.userId(), child.sessionId(), child.taskId(),
                child.projectId(), child.intent(), "原始目标", "原始决策", "仅保留提炼摘要", "完整工具结果",
                "原始反思", child.version(),
                OBJECT_MAPPER.createArrayNode().add(OBJECT_MAPPER.createObjectNode().put("secret", "raw-input")),
                true, "PENDING", child.createdAt());

        store.saveParentWithChildren(parent, List.of(child), List.of(vector(1.0f)));

        Map<String, Object> row = jdbcTemplate.queryForMap("""
                SELECT parent_id, user_id, project_id, session_id, task_id, execution_summary,
                       goal, decisions, outcome, reflection, JSON_LENGTH(sources_json) AS source_count
                FROM historical_event WHERE event_id = ?
                """, child.eventId());
        assertThat(row.get("execution_summary")).isEqualTo("仅保留提炼摘要");
        assertThat(row.get("parent_id")).isEqualTo(parent.eventId());
        assertThat(row.get("goal")).isNull();
        assertThat(row.get("decisions")).isNull();
        assertThat(row.get("outcome")).isNull();
        assertThat(row.get("reflection")).isNull();
        assertThat(((Number) row.get("source_count")).intValue()).isZero();
    }

    @Test
    void wrong_parent_id_is_rejected_before_any_mysql_write() {
        HistoricalEvent parent = parent("history-it-invalid-parent", user("invalid-parent"), "project-a", "session-a");
        HistoricalEvent child = childWithIdentity(parent, "history-it-invalid-parent-child", "history-it-other-parent",
                parent.userId(), parent.projectId(), parent.sessionId(), parent.taskId());
        assertInvalidFamilyDoesNotWrite(parent, child);
    }

    @Test
    void cross_user_child_is_rejected_before_any_mysql_write() {
        HistoricalEvent parent = parent("history-it-invalid-user", user("invalid-user"), "project-a", "session-a");
        HistoricalEvent child = childWithIdentity(parent, "history-it-invalid-user-child", parent.eventId(),
                "history-it-attacker", parent.projectId(), parent.sessionId(), parent.taskId());
        assertInvalidFamilyDoesNotWrite(parent, child);
    }

    @Test
    void cross_project_child_is_rejected_before_any_mysql_write() {
        HistoricalEvent parent = parent("history-it-invalid-project", user("invalid-project"), "project-a", "session-a");
        HistoricalEvent child = childWithIdentity(parent, "history-it-invalid-project-child", parent.eventId(),
                parent.userId(), "project-b", parent.sessionId(), parent.taskId());
        assertInvalidFamilyDoesNotWrite(parent, child);
    }

    @Test
    void cross_session_child_is_rejected_before_any_mysql_write() {
        HistoricalEvent parent = parent("history-it-invalid-session", user("invalid-session"), "project-a", "session-a");
        HistoricalEvent child = childWithIdentity(parent, "history-it-invalid-session-child", parent.eventId(),
                parent.userId(), parent.projectId(), "session-b", parent.taskId());
        assertInvalidFamilyDoesNotWrite(parent, child);
    }

    @Test
    void cross_task_child_is_rejected_before_any_mysql_write() {
        HistoricalEvent parent = parent("history-it-invalid-task", user("invalid-task"), "project-a", "session-a");
        HistoricalEvent child = childWithIdentity(parent, "history-it-invalid-task-child", parent.eventId(),
                parent.userId(), parent.projectId(), parent.sessionId(), "history-it-other-task");
        assertInvalidFamilyDoesNotWrite(parent, child);
    }

    @Test
    void parent_child_id_conflict_is_rejected_before_any_mysql_write() {
        HistoricalEvent parent = parent("history-it-id-conflict", user("id-conflict"), "project-a", "session-a");
        HistoricalEvent child = childWithIdentity(parent, parent.eventId(), parent.eventId(),
                parent.userId(), parent.projectId(), parent.sessionId(), parent.taskId());
        assertInvalidFamilyDoesNotWrite(parent, child);
    }

    @Test
    void unavailable_milvus_only_degrades_and_does_not_change_terminal_task_state() {
        String userId = user("degraded");
        String taskId = "history-it-degraded-task";
        jdbcTemplate.update("""
                INSERT INTO agent_task (task_id, session_id, user_id, source, original_request, state)
                VALUES (?, 'session-a', ?, 'TEST', '原始需求', 'COMPLETED')
                """, taskId, userId);
        EmbeddingClient embeddingClient = new OpenAiCompatibleEmbeddingClient(OBJECT_MAPPER,
                "http://127.0.0.1:" + embeddingServer.getAddress().getPort(), "test-key", "history-embedding", 2);
        MilvusHistoricalEventStore unavailable = new MilvusHistoricalEventStore(
                metadataStore, embeddingClient, "http://127.0.0.1:1", "default", COLLECTION, DIMENSION);
        HistoricalEvent parent = withTaskId(
                parent("history-it-degraded-parent", userId, "project-a", "session-a"), taskId);
        HistoricalEvent child = withTaskId(child(parent, "history-it-degraded-child", "失败只降级"), taskId);
        try {
            assertThatCode(() -> unavailable.saveParentWithChildren(parent, List.of(child), List.of(vector(1.0f))))
                    .doesNotThrowAnyException();

            assertThat(unavailable.search(query(userId, "project-a", "session-a", false, false, 0))).isEmpty();
            assertThatThrownBy(() -> unavailable.searchForPrompt(
                    query(userId, "project-a", "session-a", false, false, 0)))
                    .isInstanceOf(Exception.class);
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT index_status FROM historical_event WHERE event_id = ?", String.class, parent.eventId()))
                    .isEqualTo("INDEX_FAILED");
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT state FROM agent_task WHERE task_id = ?", String.class, taskId)).isEqualTo("COMPLETED");
        } finally {
            unavailable.close();
        }
    }

    @Test
    void dimension_mismatch_degrades_prompt_path_and_legacy_search_returns_empty() {
        String userId = user("dimension-mismatch");
        EmbeddingClient embeddingClient = new OpenAiCompatibleEmbeddingClient(OBJECT_MAPPER,
                "http://127.0.0.1:" + embeddingServer.getAddress().getPort(), "test-key", "history-embedding", 2);
        MilvusHistoricalEventStore mismatched = new MilvusHistoricalEventStore(
                metadataStore, embeddingClient, MILVUS_URI, "default", COLLECTION, DIMENSION + 1);
        try {
            ShortTermTurnStore shortTermTurnStore = mock(ShortTermTurnStore.class);
            HandoffStore handoffStore = mock(HandoffStore.class);
            when(shortTermTurnStore.loadTurns(any(), any())).thenReturn(List.of());
            when(handoffStore.loadForPrompt(any(), any(), any())).thenReturn(Optional.empty());
            MemoryFacade facade = new MemoryFacade(shortTermTurnStore, ignored -> "", handoffStore, mismatched);

            MemorySnapshot snapshot = facade.load(
                    new MemoryQuery(userId, "session-a", null, "历史目标", "project-a", false, false));

            assertThat(snapshot.historicalEvents()).isEmpty();
            assertThat(snapshot.diagnostics().degradedReasons()).containsKey("HISTORICAL_EVENTS");
            assertThat(snapshot.diagnostics().degradedReasons().get("HISTORICAL_EVENTS"))
                    .contains("MEMORY_DEGRADED", "IllegalStateException");
            assertThat(mismatched.search(query(userId, "project-a", "session-a", false, false, 0))).isEmpty();
        } finally {
            mismatched.close();
        }
    }

    private void assertInvalidFamilyDoesNotWrite(HistoricalEvent parent, HistoricalEvent child) {
        assertThatThrownBy(() -> store.saveParentWithChildren(parent, List.of(child), List.of(vector(1.0f))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(countRows("historical_event", "event_id", parent.eventId())).isZero();
        assertThat(countRows("historical_event", "event_id", child.eventId())).isZero();
    }

    private String indexStatus(String eventId) {
        return jdbcTemplate.queryForObject(
                "SELECT index_status FROM historical_event WHERE event_id = ?", String.class, eventId);
    }

    private HistoricalEvent childWithIdentity(HistoricalEvent parent, String eventId, String parentId,
                                              String userId, String projectId, String sessionId, String taskId) {
        return new HistoricalEvent(eventId, parentId, userId, sessionId, taskId, projectId, parent.intent(),
                null, null, "关联摘要", null, null, parent.version(), OBJECT_MAPPER.createArrayNode(),
                true, "PENDING", parent.createdAt());
    }

    private void saveVectorOnlyDistractor(String eventId, String userId, String projectId, String sessionId) {
        saveOne(eventId, userId, projectId, sessionId, 1.0f);
    }

    private void saveOne(String eventId, String userId, String projectId, String sessionId, float score) {
        HistoricalEvent parent = parent(eventId, userId, projectId, sessionId);
        store.saveParentWithChildren(parent, List.of(child(parent, eventId + "-child", "范围摘要")),
                List.of(vector(score)));
    }

    private HistoricalEventQuery query(String userId, String projectId, String sessionId,
                                       boolean crossSession, boolean crossProject, int limit) {
        return new HistoricalEventQuery(userId, "relevant-history", projectId, sessionId,
                crossSession, crossProject, limit);
    }

    private HistoricalEvent parent(String eventId, String userId, String projectId, String sessionId) {
        return new HistoricalEvent(eventId, null, userId, sessionId, "task-" + eventId, projectId,
                "agent", "目标-" + eventId, "决策-" + eventId, "执行摘要-" + eventId,
                "成功原因-" + eventId, "反思-" + eventId, 3L,
                OBJECT_MAPPER.createArrayNode().add(OBJECT_MAPPER.createObjectNode().put("artifactId", "artifact-1")),
                true, "PENDING", Instant.parse("2026-11-27T08:00:00Z"));
    }

    private HistoricalEvent child(HistoricalEvent parent, String eventId, String summary) {
        return new HistoricalEvent(eventId, parent.eventId(), parent.userId(), parent.sessionId(), parent.taskId(),
                parent.projectId(), parent.intent(), null, null, summary, null, null, parent.version(),
                OBJECT_MAPPER.createArrayNode(), true, "PENDING", parent.createdAt());
    }

    private HistoricalEvent withTaskId(HistoricalEvent event, String taskId) {
        return new HistoricalEvent(event.eventId(), event.parentId(), event.userId(), event.sessionId(), taskId,
                event.projectId(), event.intent(), event.goal(), event.decisions(), event.executionSummary(),
                event.outcome(), event.reflection(), event.version(), event.sources(), event.active(),
                event.indexStatus(), event.createdAt());
    }

    private float[] vector(float cosine) {
        float[] vector = new float[DIMENSION];
        vector[0] = cosine;
        vector[1] = (float) Math.sqrt(1.0 - cosine * cosine);
        return vector;
    }

    private String user(String scenario) {
        return "history-it-" + scenario + "-" + RUN_ID;
    }

    private int countRows(String table, String column, String value) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + table + " WHERE " + column + " = ?", Integer.class, value);
        return count == null ? 0 : count;
    }

    private void embeddingResponse(HttpExchange exchange) throws IOException {
        try {
            byte[] body = OBJECT_MAPPER.writeValueAsString(Map.of(
                            "data", List.of(Map.of("embedding", vector(1.0f)))))
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        } finally {
            exchange.close();
        }
    }

    private static void deleteTestVectors() {
        if (inspectionClient.hasCollection(HasCollectionReq.builder().collectionName(COLLECTION).build())) {
            inspectionClient.delete(DeleteReq.builder()
                    .collectionName(COLLECTION)
                    .filter("user_id like \"history-it-%\"")
                    .build());
        }
    }
}
