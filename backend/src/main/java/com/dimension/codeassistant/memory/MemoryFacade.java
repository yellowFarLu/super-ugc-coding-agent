package com.dimension.codeassistant.memory;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import com.dimension.codeassistant.memory.handoff.HandoffSnapshot;
import com.dimension.codeassistant.memory.handoff.HandoffStore;
import com.dimension.codeassistant.memory.history.HistoricalEvent;
import com.dimension.codeassistant.memory.history.HistoricalEventQuery;
import com.dimension.codeassistant.memory.history.HistoricalEventStore;
import org.springframework.stereotype.Component;

@Component
public class MemoryFacade {

    static final String SHORT_TERM = "SHORT_TERM";
    static final String USER_PROFILE = "USER_PROFILE";
    static final String HANDOFF = "HANDOFF";
    static final String HISTORICAL_EVENTS = "HISTORICAL_EVENTS";

    private final ShortTermTurnStore shortTermTurnStore;
    private final UserProfileProvider userProfileProvider;
    private final HandoffStore handoffStore;
    private final HistoricalEventStore historicalEventStore;

    public MemoryFacade(ShortTermTurnStore shortTermTurnStore,
                        UserProfileProvider userProfileProvider,
                        HandoffStore handoffStore,
                        HistoricalEventStore historicalEventStore) {
        this.shortTermTurnStore = shortTermTurnStore;
        this.userProfileProvider = userProfileProvider;
        this.handoffStore = handoffStore;
        this.historicalEventStore = historicalEventStore;
    }

    public MemorySnapshot load(MemoryQuery query) {
        Map<String, Integer> hitCounts = new LinkedHashMap<>();
        Map<String, Boolean> truncated = new LinkedHashMap<>();
        Map<String, String> degradedReasons = new LinkedHashMap<>();
        Map<String, String> versions = new LinkedHashMap<>();

        List<ShortTermTurn> turns = loadShortTerm(query, hitCounts, degradedReasons);
        String profile = loadProfile(query, hitCounts, degradedReasons);
        HandoffSnapshot handoff = loadHandoff(query, hitCounts, degradedReasons, versions);
        List<HistoricalEvent> events = loadHistory(query, hitCounts, degradedReasons, versions);
        truncated.put(SHORT_TERM, false);
        truncated.put(USER_PROFILE, false);
        truncated.put(HANDOFF, false);
        truncated.put(HISTORICAL_EVENTS, false);
        boolean recoveryAllowed = !degradedReasons.containsKey(HANDOFF)
                && !degradedReasons.containsKey("CHECKPOINT");
        return new MemorySnapshot(turns, profile, handoff, events,
                new MemoryDiagnostics(hitCounts, truncated, degradedReasons, versions, recoveryAllowed));
    }

    private List<ShortTermTurn> loadShortTerm(MemoryQuery query, Map<String, Integer> hitCounts,
                                               Map<String, String> degradedReasons) {
        try {
            List<ShortTermTurn> turns = shortTermTurnStore.loadTurns(query.userId(), query.sessionId());
            hitCounts.put(SHORT_TERM, turns.size());
            return List.copyOf(turns);
        } catch (Exception ex) {
            degrade(SHORT_TERM, ex, hitCounts, degradedReasons);
            return List.of();
        }
    }

    private String loadProfile(MemoryQuery query, Map<String, Integer> hitCounts,
                               Map<String, String> degradedReasons) {
        try {
            String profile = userProfileProvider.load(query.userId());
            String value = profile == null ? "" : profile;
            hitCounts.put(USER_PROFILE, value.isBlank() ? 0 : 1);
            return value;
        } catch (Exception ex) {
            degrade(USER_PROFILE, ex, hitCounts, degradedReasons);
            return "";
        }
    }

    private HandoffSnapshot loadHandoff(MemoryQuery query, Map<String, Integer> hitCounts,
                                        Map<String, String> degradedReasons, Map<String, String> versions) {
        try {
            Optional<HandoffSnapshot> loaded = handoffStore.loadForPrompt(
                    query.userId(), query.sessionId(), query.taskId());
            HandoffSnapshot handoff = loaded.orElse(null);
            hitCounts.put(HANDOFF, handoff == null ? 0 : 1);
            if (handoff != null) {
                versions.put(HANDOFF, Long.toString(handoff.version()));
            }
            return handoff;
        } catch (Exception ex) {
            degrade(HANDOFF, ex, hitCounts, degradedReasons);
            return null;
        }
    }

    private List<HistoricalEvent> loadHistory(MemoryQuery query, Map<String, Integer> hitCounts,
                                               Map<String, String> degradedReasons,
                                               Map<String, String> versions) {
        try {
            List<HistoricalEvent> events = historicalEventStore.searchForPrompt(new HistoricalEventQuery(
                    query.userId(), query.intent(), query.projectId(), query.sessionId(),
                    query.crossSession(), query.crossProject(), 5));
            hitCounts.put(HISTORICAL_EVENTS, events.size());
            if (!events.isEmpty()) {
                versions.put(HISTORICAL_EVENTS, events.stream()
                        .map(event -> event.eventId() + ":" + event.version())
                        .collect(Collectors.joining(",")));
            }
            return List.copyOf(events);
        } catch (Exception ex) {
            degrade(HISTORICAL_EVENTS, ex, hitCounts, degradedReasons);
            return List.of();
        }
    }

    private void degrade(String key, Exception ex, Map<String, Integer> hitCounts,
                         Map<String, String> degradedReasons) {
        hitCounts.put(key, 0);
        // @Repository 异常翻译会把真实异常（如 IllegalStateException）包成 Spring 的
        // InvalidDataAccessApiUsageException；取根因类名，保证降级原因指向真实故障且只含类名（无正文）。
        Throwable root = ex;
        while (root.getCause() != null) {
            root = root.getCause();
        }
        degradedReasons.put(key, "MEMORY_DEGRADED:" + root.getClass().getSimpleName());
    }
}
