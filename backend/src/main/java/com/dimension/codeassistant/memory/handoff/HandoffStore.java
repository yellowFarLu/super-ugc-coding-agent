package com.dimension.codeassistant.memory.handoff;

import java.util.Optional;

public interface HandoffStore {

    void synchronize(HandoffUpdate update);

    Optional<HandoffSnapshot> loadForPrompt(String userId, String sessionId, String taskId);

    HandoffSnapshot requireRecoverable(String taskId);
}
