package com.dimension.codeassistant.memory.historical;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.dimension.codeassistant.memory.MemoryPolicy;
import org.junit.jupiter.api.Test;

/**
 * HistoricalEventService 纯单测：用 fake 的 EmbeddingProvider / MilvusEventStore /
 * HistoricalEventRepository 覆盖召回、过滤、合规降级与预算截断。
 */
class HistoricalEventServiceTest {

    private static final String SESSION = "sess-current";

    @Test
    void retrieves_top5_and_formats_under_budget() {
        HistoricalEventService service = service(
                embedding(vec(1, 0, 0, 0)),
                storeReturns(List.of("e1", "e2", "e3", "e4", "e5", "e6")),
                repoOf(
                        event("e1", "user-1", "other-s", "总结一"),
                        event("e2", "user-1", "other-s", "总结二"),
                        event("e3", "user-1", "other-s", "总结三"),
                        event("e4", "user-1", "other-s", "总结四"),
                        event("e5", "user-1", "other-s", "总结五"),
                        event("e6", "user-1", "other-s", "总结六")));

        String fragment = service.retrieve("user-1", SESSION, "改登录页", "上下文");

        assertThat(fragment).contains("总结一", "总结二", "总结三", "总结四", "总结五");
        assertThat(fragment).doesNotContain("总结六");
        assertThat(fragment).startsWith("- 总结一");
        assertThat(fragment.length()).isLessThanOrEqualTo(HistoricalEventService.DEFAULT_BUDGET_CHARS);
    }

    @Test
    void excludes_same_session_and_inactive_events() {
        HistoricalEventService service = service(
                embedding(vec(1, 0, 0, 0)),
                storeReturns(List.of("same", "inactive", "kept")),
                repoOf(
                        event("same", "user-1", SESSION, "同会话事件"),
                        event("inactive", "user-1", "other-s", "已删除事件", false),
                        event("kept", "user-1", "other-s", "保留事件")));

        String fragment = service.retrieve("user-1", SESSION, "改登录页", "上下文");

        assertThat(fragment).contains("保留事件");
        assertThat(fragment).doesNotContain("同会话事件", "已删除事件");
    }

    @Test
    void degrades_when_cross_session_disabled() {
        HistoricalEventService service = new HistoricalEventService(
                fakeRepo(Map.of()), fakeStore(List.of()), embedding(vec(1, 0, 0, 0)),
                new MemoryPolicy(false, false));

        assertThat(service.retrieve("user-1", SESSION, "改登录页", "上下文")).isEmpty();
    }

    @Test
    void degrades_when_embedding_unavailable() {
        HistoricalEventService service = service(
                embeddingEmpty(),
                storeReturns(List.of("e1")),
                repoOf(event("e1", "user-1", "other-s", "总结一")));

        assertThat(service.retrieve("user-1", SESSION, "改登录页", "上下文")).isEmpty();
    }

    @Test
    void degrades_when_store_unavailable() {
        HistoricalEventService service = service(
                embedding(vec(1, 0, 0, 0)),
                throwingStore(),
                repoOf(event("e1", "user-1", "other-s", "总结一")));

        assertThat(service.retrieve("user-1", SESSION, "改登录页", "上下文")).isEmpty();
    }

    @Test
    void truncates_to_budget_and_marks() {
        String huge = "重要结论" + "x".repeat(7000);
        HistoricalEventService service = service(
                embedding(vec(1, 0, 0, 0)),
                storeReturns(List.of("big")),
                repoOf(event("big", "user-1", "other-s", huge)));

        String fragment = service.retrieve("user-1", SESSION, "改登录页", "上下文");

        assertThat(fragment).contains("重要结论");
        assertThat(fragment).contains("已截断");
        assertThat(fragment.length())
                .isLessThanOrEqualTo(HistoricalEventService.DEFAULT_BUDGET_CHARS + 16);
    }

    // ---- helpers ----

    private HistoricalEventService service(EmbeddingProvider embed, MilvusEventStore store,
                                           HistoricalEventRepository repo) {
        return new HistoricalEventService(repo, store, embed, new MemoryPolicy(true, false));
    }

    private EmbeddingProvider embedding(float[] v) {
        return new EmbeddingProvider() {
            public boolean isAvailable() { return true; }
            public Optional<float[]> embed(String text) { return Optional.of(v); }
        };
    }

    private EmbeddingProvider embeddingEmpty() {
        return new EmbeddingProvider() {
            public boolean isAvailable() { return false; }
            public Optional<float[]> embed(String text) { return Optional.empty(); }
        };
    }

    private MilvusEventStore storeReturns(List<String> eventIds) {
        return new MilvusEventStore() {
            public boolean isAvailable() { return true; }
            public void ensureCollection() { }
            public long insert(String eventId, String userId, float[] vector) { return 1L; }
            public List<String> search(String userId, float[] vector, int topK) { return eventIds; }
        };
    }

    private MilvusEventStore throwingStore() {
        return new MilvusEventStore() {
            public boolean isAvailable() { return true; }
            public void ensureCollection() { }
            public long insert(String eventId, String userId, float[] vector) { throw new RuntimeException("milvus down"); }
            public List<String> search(String userId, float[] vector, int topK) { throw new RuntimeException("milvus down"); }
        };
    }

    private MilvusEventStore fakeStore(List<String> eventIds) { return storeReturns(eventIds); }

    private HistoricalEventRepository repoOf(HistoricalEvent... events) {
        Map<String, HistoricalEvent> byId = java.util.Arrays.stream(events)
                .collect(Collectors.toMap(HistoricalEvent::eventId, Function.identity()));
        return fakeRepo(byId);
    }

    private HistoricalEventRepository fakeRepo(Map<String, HistoricalEvent> byId) {
        return new HistoricalEventRepository() {
            public void insert(HistoricalEvent event) { byId.put(event.eventId(), event); }
            public List<HistoricalEvent> findByEventIds(List<String> eventIds) {
                return eventIds.stream().map(byId::get).filter(java.util.Objects::nonNull).toList();
            }
            public Optional<HistoricalEvent> findByEventId(String eventId) {
                return Optional.ofNullable(byId.get(eventId));
            }
            public void deactivate(String eventId) {
                HistoricalEvent e = byId.get(eventId);
                if (e != null) {
                    byId.put(eventId, new HistoricalEvent(e.eventId(), e.userId(), e.sessionId(),
                            e.taskId(), e.intent(), e.summary(), e.eventType(), e.milvusId(),
                            e.embeddingModel(), false, e.createdAt(), e.updatedAt()));
                }
            }
            public Set<String> findExistingTaskIds(Set<String> taskIds) { return Set.of(); }
        };
    }

    private HistoricalEvent event(String id, String userId, String sessionId, String summary) {
        return event(id, userId, sessionId, summary, true);
    }

    private HistoricalEvent event(String id, String userId, String sessionId, String summary, boolean active) {
        return new HistoricalEvent(id, userId, sessionId, "task-1", "改登录页", summary,
                "SUCCESS", 1L, "fake", active, Instant.now(), Instant.now());
    }

    private static float[] vec(float... v) { return v; }
}
