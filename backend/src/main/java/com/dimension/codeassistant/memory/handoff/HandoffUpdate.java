package com.dimension.codeassistant.memory.handoff;

public record HandoffUpdate(HandoffSnapshot snapshot, int checkpointStep) {
}
