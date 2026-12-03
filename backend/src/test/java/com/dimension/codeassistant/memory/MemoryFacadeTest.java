package com.dimension.codeassistant.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import com.dimension.codeassistant.memory.handoff.HandoffSnapshot;
import com.dimension.codeassistant.memory.handoff.HandoffStore;
import com.dimension.codeassistant.memory.history.HistoricalEvent;
import com.dimension.codeassistant.memory.history.HistoricalEventQuery;
import com.dimension.codeassistant.memory.history.HistoricalEventStore;
import com.dimension.codeassistant.session.SessionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class MemoryFacadeTest {

    private ShortTermTurnStore shortTermStore;
    private UserProfileProvider profileProvider;
    private HandoffStore handoffStore;
    private HistoricalEventStore historicalEventStore;
    private MemoryFacade facade;

    @BeforeEach
    void setUp() {
        shortTermStore = mock(ShortTermTurnStore.class);
        profileProvider = mock(UserProfileProvider.class);
        handoffStore = mock(HandoffStore.class);
        historicalEventStore = mock(HistoricalEventStore.class);
        when(shortTermStore.loadTurns(any(), any())).thenReturn(List.of());
        when(profileProvider.load(any())).thenReturn("");
        when(handoffStore.loadForPrompt(any(), any(), any())).thenReturn(Optional.empty());
        when(historicalEventStore.searchForPrompt(any())).thenReturn(List.of());
        facade = new MemoryFacade(shortTermStore, profileProvider, handoffStore, historicalEventStore);
    }

    @Test
    void every_load_creates_a_new_snapshot_and_preserves_relevance_order() {
        HistoricalEvent mostRelevant = event("most-relevant", 7);
        HistoricalEvent next = event("next", 3);
        when(shortTermStore.loadTurns("u1", "s1")).thenReturn(List.of(turn("old"), turn("new")));
        when(profileProvider.load("u1")).thenReturn("profile");
        when(handoffStore.loadForPrompt("u1", "s1", "t1")).thenReturn(Optional.of(handoff()));
        when(historicalEventStore.searchForPrompt(any())).thenReturn(List.of(mostRelevant, next));

        MemorySnapshot first = facade.load(query(false, false));
        MemorySnapshot second = facade.load(query(false, false));

        assertThat(first).isNotSameAs(second);
        assertThat(first.shortTermTurns()).extracting(ShortTermTurn::turnId).containsExactly("old", "new");
        assertThat(first.userProfile()).isEqualTo("profile");
        assertThat(first.handoff()).isNotNull();
        assertThat(first.historicalEvents()).containsExactly(mostRelevant, next);
        assertThat(first.diagnostics().hitCounts())
                .containsEntry("SHORT_TERM", 2)
                .containsEntry("HANDOFF", 1)
                .containsEntry("HISTORICAL_EVENTS", 2);
        assertThat(first.diagnostics().versions())
                .containsEntry("HANDOFF", "11")
                .containsEntry("HISTORICAL_EVENTS", "most-relevant:7,next:3");
        assertThat(first.diagnostics().recoveryAllowed()).isTrue();
    }

    @Test
    void redis_failure_degrades_only_short_term_memory_without_leaking_exception_body() {
        when(shortTermStore.loadTurns(any(), any()))
                .thenThrow(new IllegalStateException("secret redis payload"));
        when(profileProvider.load("u1")).thenReturn("profile remains");
        when(handoffStore.loadForPrompt(any(), any(), any())).thenReturn(Optional.of(handoff()));

        MemorySnapshot snapshot = facade.load(query(true, true));

        assertThat(snapshot.shortTermTurns()).isEmpty();
        assertThat(snapshot.userProfile()).isEqualTo("profile remains");
        assertThat(snapshot.handoff()).isNotNull();
        assertThat(snapshot.diagnostics().degradedReasons()).containsKey("SHORT_TERM");
        assertThat(snapshot.diagnostics().degradedReasons().get("SHORT_TERM"))
                .contains("MEMORY_DEGRADED")
                .doesNotContain("secret redis payload");
        assertThat(snapshot.diagnostics().recoveryAllowed()).isTrue();
    }

    @Test
    void profile_failure_degrades_only_profile() {
        when(profileProvider.load(any())).thenThrow(new IllegalStateException("private profile body"));
        when(shortTermStore.loadTurns(any(), any())).thenReturn(List.of(turn("turn")));

        MemorySnapshot snapshot = facade.load(query(true, true));

        assertThat(snapshot.userProfile()).isEmpty();
        assertThat(snapshot.shortTermTurns()).hasSize(1);
        assertThat(snapshot.diagnostics().degradedReasons()).containsKey("USER_PROFILE");
        assertThat(snapshot.diagnostics().degradedReasons().toString()).doesNotContain("private profile body");
        assertThat(snapshot.diagnostics().recoveryAllowed()).isTrue();
    }

    @Test
    void milvus_failure_degrades_only_history() {
        when(historicalEventStore.searchForPrompt(any())).thenThrow(new IllegalStateException("private history body"));
        when(profileProvider.load("u1")).thenReturn("profile remains");

        MemorySnapshot snapshot = facade.load(query(true, true));

        assertThat(snapshot.historicalEvents()).isEmpty();
        assertThat(snapshot.userProfile()).isEqualTo("profile remains");
        assertThat(snapshot.diagnostics().degradedReasons()).containsKey("HISTORICAL_EVENTS");
        assertThat(snapshot.diagnostics().degradedReasons().toString()).doesNotContain("private history body");
        assertThat(snapshot.diagnostics().recoveryAllowed()).isTrue();
    }

    @Test
    void handoff_failure_allows_new_question_but_forbids_recovery() {
        when(handoffStore.loadForPrompt(any(), any(), any()))
                .thenThrow(new IllegalStateException("private handoff body"));
        when(profileProvider.load("u1")).thenReturn("profile remains");

        MemorySnapshot snapshot = facade.load(query(true, true));

        assertThat(snapshot.handoff()).isNull();
        assertThat(snapshot.userProfile()).isEqualTo("profile remains");
        assertThat(snapshot.diagnostics().degradedReasons()).containsKey("HANDOFF");
        assertThat(snapshot.diagnostics().degradedReasons().toString()).doesNotContain("private handoff body");
        assertThat(snapshot.diagnostics().recoveryAllowed()).isFalse();
    }

    @Test
    void closed_cross_scope_flags_are_forwarded_without_reading_unauthorized_ranges() {
        facade.load(query(false, false));

        ArgumentCaptor<HistoricalEventQuery> captor = ArgumentCaptor.forClass(HistoricalEventQuery.class);
        verify(historicalEventStore).searchForPrompt(captor.capture());
        assertThat(captor.getValue()).isEqualTo(new HistoricalEventQuery(
                "u1", "current intent", "p1", "s1", false, false, 5));
    }

    @Test
    void disabled_auto_memory_does_not_read_profile_rows() {
        UserMemorySettingsRepository settings = mock(UserMemorySettingsRepository.class);
        UserMemoryRepository memories = mock(UserMemoryRepository.class);
        when(settings.isAutoEnabled("u1")).thenReturn(false);
        UserMemoryService service = new UserMemoryService(settings, memories, mock(SessionRepository.class));
        UserProfileProvider provider = new DefaultUserProfileProvider(service);

        assertThat(provider.load("u1")).isEmpty();

        verify(memories, never()).listForPrompt(any(), anyInt());
    }

    private MemoryQuery query(boolean crossSession, boolean crossProject) {
        return new MemoryQuery("u1", "s1", "t1", "current intent", "p1", crossSession, crossProject);
    }

    private ShortTermTurn turn(String id) {
        return new ShortTermTurn(id, "t1", "user-" + id, "assistant-" + id,
                Instant.parse("2026-11-27T00:00:00Z"), 1, List.of());
    }

    private HandoffSnapshot handoff() {
        return new HandoffSnapshot("t1", "u1", "s1", "original", "current", 2,
                List.of(), List.of(), "waiting", List.of(), List.of(), 11);
    }

    private HistoricalEvent event(String id, long version) {
        return new HistoricalEvent(id, null, "u1", "s1", "t1", "p1", "intent", "goal-" + id,
                "decision", "execution", "outcome", "reflection", version, null, true,
                "INDEXED", Instant.parse("2026-11-27T00:00:00Z"));
    }
}
