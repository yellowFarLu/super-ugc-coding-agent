package com.dimension.codeassistant.memory.historical;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import com.dimension.codeassistant.memory.MemoryPolicy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 历史事件召回（长期记忆三，设计稿 4.4.5）。
 *
 * <p>流程：合规开关校验 → 向量化当前意图+上下文 → Milvus 按 user_id 检索 → 回表 MySQL
 * → 过滤软删除(is_active)与同会话 → 取 top5 → 格式化为片段，预算 6000 字符。
 *
 * <p>任一环节失败都降级为空片段，不阻断当前问答（设计稿 4.4.7）。
 */
@Service
public class HistoricalEventService {

    private static final Logger log = LoggerFactory.getLogger(HistoricalEventService.class);

    static final int DEFAULT_BUDGET_CHARS = 6000;
    private static final int MAX_EVENTS = 5;
    private static final int SEARCH_OVERFETCH = 10;
    private static final String TRUNCATED_MARKER = "\n...（已截断）";

    private final HistoricalEventRepository repository;
    private final MilvusEventStore eventStore;
    private final EmbeddingProvider embeddingProvider;
    private final MemoryPolicy memoryPolicy;

    public HistoricalEventService(HistoricalEventRepository repository,
                                  MilvusEventStore eventStore,
                                  EmbeddingProvider embeddingProvider,
                                  MemoryPolicy memoryPolicy) {
        this.repository = repository;
        this.eventStore = eventStore;
        this.embeddingProvider = embeddingProvider;
        this.memoryPolicy = memoryPolicy;
    }

    /**
     * 召回与当前意图/上下文相关的历史事件片段；降级时返回空串。
     */
    public String retrieve(String userId, String sessionId, String intent, String context) {
        if (userId == null || userId.isBlank()) {
            return "";
        }
        if (!memoryPolicy.crossSessionEnabled()) {
            return "";
        }
        try {
            String queryText = nullToEmpty(intent) + "\n" + nullToEmpty(context);
            if (queryText.isBlank()) {
                return "";
            }
            Optional<float[]> vector = embeddingProvider.embed(queryText);
            if (vector.isEmpty()) {
                return "";
            }
            if (!eventStore.isAvailable()) {
                return "";
            }
            List<String> rankedEventIds = eventStore.search(userId, vector.get(), SEARCH_OVERFETCH);
            if (rankedEventIds.isEmpty()) {
                return "";
            }
            List<HistoricalEvent> events = repository.findByEventIds(rankedEventIds);
            Map<String, HistoricalEvent> byId = new HashMap<>();
            for (HistoricalEvent e : events) {
                byId.put(e.eventId(), e);
            }
            List<String> summaries = new ArrayList<>();
            for (String eventId : rankedEventIds) {
                HistoricalEvent event = byId.get(eventId);
                if (event == null || !event.active()) {
                    continue;
                }
                if (Objects.equals(sessionId, event.sessionId())) {
                    continue;
                }
                summaries.add(event.summary());
                if (summaries.size() >= MAX_EVENTS) {
                    break;
                }
            }
            if (summaries.isEmpty()) {
                return "";
            }
            String fragment = String.join("\n", summaries.stream().map(s -> "- " + s).toList());
            return truncate(fragment);
        } catch (Exception ex) {
            log.warn("historical event retrieval degraded for user {}: {}", userId, ex.getMessage());
            return "";
        }
    }

    private String truncate(String fragment) {
        if (fragment.length() <= DEFAULT_BUDGET_CHARS) {
            return fragment;
        }
        return fragment.substring(0, DEFAULT_BUDGET_CHARS) + TRUNCATED_MARKER;
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
