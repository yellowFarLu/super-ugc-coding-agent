package com.dimension.codeassistant.memory.history;

import java.util.List;

public interface HistoricalEventStore {

    void saveParentWithChildren(HistoricalEvent parent, List<HistoricalEvent> children, List<float[]> childVectors);

    List<HistoricalEvent> search(HistoricalEventQuery query);

    default List<HistoricalEvent> searchForPrompt(HistoricalEventQuery query) {
        return search(query);
    }

    boolean deactivate(String eventId, String userId);
}
