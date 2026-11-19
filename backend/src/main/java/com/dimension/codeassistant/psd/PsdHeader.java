package com.dimension.codeassistant.psd;

public record PsdHeader(int width, int height, int channels, int depth, int colorMode) {

    public long pixels() {
        return (long) width * height;
    }
}
