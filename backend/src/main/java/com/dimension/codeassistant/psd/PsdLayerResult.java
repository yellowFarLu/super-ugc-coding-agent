package com.dimension.codeassistant.psd;

public record PsdLayerResult(
        int index,
        String name,
        String classification,
        SliceRect bounds,
        long decodedBytes,
        boolean decoded) {

    public record SliceRect(int x, int y, int width, int height) {
    }
}
