package com.dimension.codeassistant.memory.historical;

import java.util.List;
import java.util.Optional;

/**
 * 历史事件元数据存取（MySQL，表 historical_event / Flyway V18）。
 */
public interface HistoricalEventRepository {

    void insert(HistoricalEvent event);

    List<HistoricalEvent> findByEventIds(List<String> eventIds);

    Optional<HistoricalEvent> findByEventId(String eventId);

    /** 软删除：is_active=false。 */
    void deactivate(String eventId);
}
