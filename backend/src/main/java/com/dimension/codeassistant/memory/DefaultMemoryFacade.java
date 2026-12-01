package com.dimension.codeassistant.memory;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import com.dimension.codeassistant.memory.handoff.HandoffService;
import com.dimension.codeassistant.memory.historical.HistoricalEventService;
import com.dimension.codeassistant.session.SessionRecord;
import com.dimension.codeassistant.session.SessionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 记忆统一入口实现（设计稿 4.4.6 / 4.4.7）。
 *
 * <p>聚合 4 类来源，逐源 try/catch 降级并记录来源，任一源失败不影响其余源。用户身份由服务端
 * 据 sessionId 解析（{@link SessionRepository}），不信任客户端声明。
 */
@Component
public class DefaultMemoryFacade implements MemoryFacade {

    private static final Logger log = LoggerFactory.getLogger(DefaultMemoryFacade.class);
    private static final String TRUNC_MARKER = "（已截断）";

    static final String SRC_SHORT_TERM = "SHORT_TERM";
    static final String SRC_USER_PROFILE = "USER_PROFILE";
    static final String SRC_HANDOFF = "HANDOFF";
    static final String SRC_HISTORICAL = "HISTORICAL_EVENTS";

    private final MemoryService memoryService;
    private final UserMemoryService userMemoryService;
    private final HandoffService handoffService;
    private final HistoricalEventService historicalEventService;
    private final SessionRepository sessionRepository;

    public DefaultMemoryFacade(MemoryService memoryService,
                               UserMemoryService userMemoryService,
                               HandoffService handoffService,
                               HistoricalEventService historicalEventService,
                               SessionRepository sessionRepository) {
        this.memoryService = memoryService;
        this.userMemoryService = userMemoryService;
        this.handoffService = handoffService;
        this.historicalEventService = historicalEventService;
        this.sessionRepository = sessionRepository;
    }

    @Override
    public MemorySnapshot snapshot(String sessionId, String taskId, String intent, String context) {
        Set<String> degraded = new LinkedHashSet<>();
        List<String> shortTerm = loadShortTerm(sessionId, degraded);
        String profile = loadProfile(sessionId, degraded);
        String handoff = loadHandoff(sessionId, taskId, degraded);
        String historical = loadHistorical(sessionId, intent, context, degraded);

        boolean truncated = anyTruncated(shortTerm, profile, handoff, historical);
        int hits = hitCount(shortTerm, profile, handoff, historical);
        String version = versionOf(shortTerm, profile, handoff, historical);
        return new MemorySnapshot(shortTerm, profile, handoff, historical, version, hits, truncated, degraded);
    }

    private List<String> loadShortTerm(String sessionId, Set<String> degraded) {
        if (memoryService == null || sessionId == null || sessionId.isBlank()) {
            return List.of();
        }
        try {
            MemoryBundle bundle = memoryService.load(MemoryContext.session(sessionId));
            return bundle == null || bundle.shortTerm() == null ? List.of() : new ArrayList<>(bundle.shortTerm());
        } catch (Exception ex) {
            log.warn("short-term memory degraded: {}", ex.getMessage());
            degraded.add(SRC_SHORT_TERM);
            return List.of();
        }
    }

    private String loadProfile(String sessionId, Set<String> degraded) {
        if (userMemoryService == null || sessionId == null || sessionId.isBlank()) {
            return "";
        }
        try {
            String value = userMemoryService.promptFragment(sessionId);
            return value == null ? "" : value;
        } catch (Exception ex) {
            log.warn("user profile memory degraded: {}", ex.getMessage());
            degraded.add(SRC_USER_PROFILE);
            return "";
        }
    }

    private String loadHandoff(String sessionId, String taskId, Set<String> degraded) {
        if (handoffService == null) {
            return "";
        }
        try {
            if (taskId != null && !taskId.isBlank()) {
                return nullToEmpty(handoffService.renderFragment(taskId));
            }
            return nullToEmpty(handoffService.renderFragmentForSession(sessionId));
        } catch (Exception ex) {
            log.warn("handoff memory degraded: {}", ex.getMessage());
            degraded.add(SRC_HANDOFF);
            return "";
        }
    }

    private String loadHistorical(String sessionId, String intent, String context, Set<String> degraded) {
        if (historicalEventService == null || sessionRepository == null
                || sessionId == null || sessionId.isBlank()) {
            return "";
        }
        try {
            String userId = resolveUserId(sessionId);
            if (userId == null || userId.isBlank()) {
                return "";
            }
            return nullToEmpty(historicalEventService.retrieve(userId, sessionId, intent, context));
        } catch (Exception ex) {
            log.warn("historical event memory degraded: {}", ex.getMessage());
            degraded.add(SRC_HISTORICAL);
            return "";
        }
    }

    private String resolveUserId(String sessionId) {
        Optional<SessionRecord> session = sessionRepository.find(sessionId);
        return session.map(SessionRecord::userId).orElse(null);
    }

    private static int hitCount(List<String> turns, String profile, String handoff, String historical) {
        int n = turns == null ? 0 : turns.size();
        if (profile != null && !profile.isBlank()) {
            n++;
        }
        if (handoff != null && !handoff.isBlank()) {
            n++;
        }
        if (historical != null && !historical.isBlank()) {
            n++;
        }
        return n;
    }

    private static boolean anyTruncated(List<String> turns, String profile, String handoff, String historical) {
        if (turns != null) {
            for (String turn : turns) {
                if (turn != null && turn.contains(TRUNC_MARKER)) {
                    return true;
                }
            }
        }
        return containsMarker(profile) || containsMarker(handoff) || containsMarker(historical);
    }

    private static boolean containsMarker(String value) {
        return value != null && value.contains(TRUNC_MARKER);
    }

    private static String versionOf(List<String> turns, String profile, String handoff, String historical) {
        return Integer.toHexString(Objects.hash(turns, profile, handoff, historical));
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
