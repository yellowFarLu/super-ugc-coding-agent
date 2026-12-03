package com.dimension.codeassistant.memory;

import java.util.List;

import com.dimension.codeassistant.memory.handoff.HandoffSnapshot;
import com.dimension.codeassistant.memory.history.HistoricalEvent;

public record MemorySnapshot(
        List<ShortTermTurn> shortTermTurns,
        String userProfile,
        HandoffSnapshot handoff,
        List<HistoricalEvent> historicalEvents,
        MemoryDiagnostics diagnostics) {

    public MemorySnapshot {
        shortTermTurns = List.copyOf(shortTermTurns);
        historicalEvents = List.copyOf(historicalEvents);
    }
}
