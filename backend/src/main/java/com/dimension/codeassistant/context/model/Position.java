package com.dimension.codeassistant.context.model;

public record Position(int line, int character) {

    public Position {
        if (line < 0 || character < 0) {
            throw new IllegalArgumentException("position must be non-negative");
        }
    }
}
