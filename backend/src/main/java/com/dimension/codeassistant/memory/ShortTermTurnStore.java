package com.dimension.codeassistant.memory;

import java.util.List;

public interface ShortTermTurnStore {

    void appendTurn(String userId, String sessionId, ShortTermTurn turn);

    List<ShortTermTurn> loadTurns(String userId, String sessionId);

    void clear(String userId, String sessionId);
}
