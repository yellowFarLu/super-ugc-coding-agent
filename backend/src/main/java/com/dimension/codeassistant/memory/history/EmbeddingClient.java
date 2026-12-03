package com.dimension.codeassistant.memory.history;

public interface EmbeddingClient {

    float[] embed(String text);
}
