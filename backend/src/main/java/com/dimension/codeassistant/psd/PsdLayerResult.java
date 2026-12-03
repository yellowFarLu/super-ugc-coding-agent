package com.dimension.codeassistant.psd;

import java.util.List;

public record PsdLayerResult(
        int index,
        String name,
        String classification,
        SliceRect bounds,
        long decodedBytes,
        boolean decoded,
        String kind,
        Integer parentIndex,
        int depth,
        boolean visible,
        int opacity,
        String blendMode,
        boolean clipping,
        boolean hasMask,
        List<String> additionalKeys,
        String text,
        List<String> fontNames,
        Double fontSize,
        List<Double> transform,
        List<String> parseWarnings) {

    public PsdLayerResult {
        additionalKeys = List.copyOf(additionalKeys == null ? List.of() : additionalKeys);
        fontNames = List.copyOf(fontNames == null ? List.of() : fontNames);
        transform = List.copyOf(transform == null ? List.of() : transform);
        parseWarnings = List.copyOf(parseWarnings == null ? List.of() : parseWarnings);
    }

    public record SliceRect(int x, int y, int width, int height) {
    }
}
