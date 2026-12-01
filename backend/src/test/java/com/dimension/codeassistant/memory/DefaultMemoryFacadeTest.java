package com.dimension.codeassistant.memory;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import com.dimension.codeassistant.memory.handoff.HandoffService;
import com.dimension.codeassistant.memory.historical.HistoricalEventService;
import com.dimension.codeassistant.session.SessionRecord;
import com.dimension.codeassistant.session.SessionRepository;
import org.junit.jupiter.api.Test;

/**
 * MemoryFacade 单元测试（设计稿 4.4.6 / 4.4.7）：4 源聚合、逐源独立降级、服务端取身份、
 * 显式 taskId 优先 / 缺省回退会话最近可恢复任务、截断标记与版本稳定性。
 * 用子类化真实 Service 的 fake，不引入 mock 框架。
 */
class DefaultMemoryFacadeTest {

    private static final String TRUNC_MARKER = "（已截断）";

    @Test
    void snapshot_aggregates_all_four_sources_when_available() {
        MemoryFacade facade = new DefaultMemoryFacade(
                memoryReturning(List.of("turn-a", "turn-b")),
                profileReturning("用户偏好"),
                handoffForSessionReturning("交接内容"),
                historicalReturning("历史事件"),
                sessionRepo("user-1"));

        MemorySnapshot snap = facade.snapshot("sess-1", null, "意图", "上下文");

        assertThat(snap.shortTermTurns()).containsExactly("turn-a", "turn-b");
        assertThat(snap.userProfile()).isEqualTo("用户偏好");
        assertThat(snap.handoff()).isEqualTo("交接内容");
        assertThat(snap.historicalEvents()).isEqualTo("历史事件");
        assertThat(snap.hitCount()).isEqualTo(5); // 短期 2 轮 + 档案/交接/历史各 1
        assertThat(snap.degradedSources()).isEmpty();
        assertThat(snap.truncated()).isFalse();
        assertThat(snap.version()).isNotBlank();
    }

    @Test
    void snapshot_degrades_one_source_without_affecting_others() {
        HandoffService failing = new HandoffService(null, null) {
            @Override
            public String renderFragmentForSession(String sessionId) {
                throw new IllegalStateException("db down");
            }
        };
        MemoryFacade facade = new DefaultMemoryFacade(
                memoryReturning(List.of("turn")),
                profileReturning("偏好"),
                failing,
                historicalReturning("历史"),
                sessionRepo("user-1"));

        MemorySnapshot snap = facade.snapshot("sess-1", null, "q", "ctx");

        assertThat(snap.handoff()).isEmpty();
        assertThat(snap.shortTermTurns()).containsExactly("turn");
        assertThat(snap.userProfile()).isEqualTo("偏好");
        assertThat(snap.historicalEvents()).isEqualTo("历史");
        assertThat(snap.degradedSources()).containsExactly("HANDOFF");
        assertThat(snap.hitCount()).isEqualTo(3);
    }

    @Test
    void snapshot_resolves_userId_server_side_not_trusting_client() {
        AtomicReference<String> captured = new AtomicReference<>();
        HistoricalEventService historical = new HistoricalEventService(null, null, null, null) {
            @Override
            public String retrieve(String userId, String sessionId, String intent, String context) {
                captured.set(userId);
                return "";
            }
        };
        MemoryFacade facade = new DefaultMemoryFacade(
                memoryEmpty(), profileEmpty(), handoffEmpty(), historical, sessionRepo("resolved-user-42"));

        facade.snapshot("sess-1", null, "q", "ctx");

        // 4.4.7：服务端据 session 取身份，不信任客户端声明
        assertThat(captured.get()).isEqualTo("resolved-user-42");
    }

    @Test
    void snapshot_uses_explicit_taskId_when_provided() {
        AtomicReference<String> renderedTask = new AtomicReference<>();
        HandoffService handoff = new HandoffService(null, null) {
            @Override
            public String renderFragment(String taskId) {
                renderedTask.set(taskId);
                return "handoff-for-" + taskId;
            }
        };
        MemoryFacade facade = new DefaultMemoryFacade(
                memoryEmpty(), profileEmpty(), handoff, historicalEmpty(), sessionRepo("u1"));

        MemorySnapshot snap = facade.snapshot("sess-1", "task-99", "q", "ctx");

        assertThat(renderedTask.get()).isEqualTo("task-99");
        assertThat(snap.handoff()).isEqualTo("handoff-for-task-99");
    }

    @Test
    void snapshot_null_taskId_falls_back_to_session_latest_resumable() {
        AtomicReference<String> sessionQueried = new AtomicReference<>();
        HandoffService handoff = new HandoffService(null, null) {
            @Override
            public String renderFragmentForSession(String sessionId) {
                sessionQueried.set(sessionId);
                return "session-handoff";
            }
        };
        MemoryFacade facade = new DefaultMemoryFacade(
                memoryEmpty(), profileEmpty(), handoff, historicalEmpty(), sessionRepo("u1"));

        MemorySnapshot snap = facade.snapshot("sess-x", null, "q", "ctx");

        assertThat(sessionQueried.get()).isEqualTo("sess-x");
        assertThat(snap.handoff()).isEqualTo("session-handoff");
    }

    @Test
    void snapshot_marks_truncated_when_any_fragment_carries_marker() {
        MemoryFacade facade = new DefaultMemoryFacade(
                memoryEmpty(), profileReturning("abc" + TRUNC_MARKER),
                handoffEmpty(), historicalEmpty(), sessionRepo("u1"));

        MemorySnapshot snap = facade.snapshot("s1", null, "q", "c");

        assertThat(snap.truncated()).isTrue();
    }

    @Test
    void snapshot_version_is_stable_for_identical_content() {
        MemoryFacade facade = new DefaultMemoryFacade(
                memoryReturning(List.of("t1")), profileReturning("p"),
                handoffForSessionReturning("h"), historicalReturning("e"), sessionRepo("u1"));

        MemorySnapshot a = facade.snapshot("s1", null, "q", "c");
        MemorySnapshot b = facade.snapshot("s1", null, "q", "c");

        assertThat(a.version()).isEqualTo(b.version());
    }

    @Test
    void snapshot_swallows_session_lookup_failure_and_still_returns_empty_sources() {
        SessionRepository failing = new SessionRepository(null) {
            @Override
            public Optional<SessionRecord> find(String sessionId) {
                throw new IllegalStateException("db down");
            }
        };
        MemoryFacade facade = new DefaultMemoryFacade(
                memoryReturning(List.of("turn")), profileReturning("p"),
                handoffForSessionReturning("h"), historicalEmpty(), failing);

        MemorySnapshot snap = facade.snapshot("s1", null, "q", "c");

        // userId 解析失败不应抛出；历史事件降级为空，其余源仍可正常返回
        assertThat(snap.historicalEvents()).isEmpty();
        assertThat(snap.shortTermTurns()).containsExactly("turn");
        assertThat(snap.degradedSources()).contains("HISTORICAL_EVENTS");
    }

    // ---- fakes ----

    private static MemoryService memoryReturning(List<String> turns) {
        return new MemoryService(null, null) {
            @Override
            public MemoryBundle load(MemoryContext context) {
                return new MemoryBundle(turns, List.of());
            }
        };
    }

    private static MemoryService memoryEmpty() {
        return memoryReturning(List.of());
    }

    private static UserMemoryService profileReturning(String value) {
        return new UserMemoryService(null, null, null) {
            @Override
            public String promptFragment(String sessionId) {
                return value;
            }
        };
    }

    private static UserMemoryService profileEmpty() {
        return profileReturning("");
    }

    private static HandoffService handoffForSessionReturning(String value) {
        return new HandoffService(null, null) {
            @Override
            public String renderFragmentForSession(String sessionId) {
                return value;
            }
        };
    }

    private static HandoffService handoffEmpty() {
        return handoffForSessionReturning("");
    }

    private static HistoricalEventService historicalReturning(String value) {
        return new HistoricalEventService(null, null, null, null) {
            @Override
            public String retrieve(String userId, String sessionId, String intent, String context) {
                return value;
            }
        };
    }

    private static HistoricalEventService historicalEmpty() {
        return historicalReturning("");
    }

    private static SessionRepository sessionRepo(String userId) {
        return new SessionRepository(null) {
            @Override
            public Optional<SessionRecord> find(String sessionId) {
                return Optional.of(new SessionRecord(sessionId, userId, "t", "ACTIVE",
                        Instant.now(), Instant.now()));
            }
        };
    }
}
