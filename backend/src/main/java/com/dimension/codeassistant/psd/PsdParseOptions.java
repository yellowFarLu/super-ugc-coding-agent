package com.dimension.codeassistant.psd;

/**
 * 并发解析参数。线程数、图层数与像素数均有上限，避免超大文件拖垮进程。
 */
public record PsdParseOptions(
        int maxThreads, int maxLayers, long maxPixels, long maxDecodedBytes, long timeoutMs) {

    private static final long DEFAULT_MAX_DECODED_BYTES = 256_000_000L;
    public static final PsdParseOptions DEFAULT = new PsdParseOptions(
            4, 200, 40_000_000L, DEFAULT_MAX_DECODED_BYTES, 30_000L);

    public PsdParseOptions(int maxThreads, int maxLayers, long maxPixels, long timeoutMs) {
        this(maxThreads, maxLayers, maxPixels, DEFAULT_MAX_DECODED_BYTES, timeoutMs);
    }

    public PsdParseOptions {
        if (maxThreads <= 0) {
            throw new IllegalArgumentException("maxThreads must be > 0");
        }
        if (maxLayers <= 0) {
            throw new IllegalArgumentException("maxLayers must be > 0");
        }
        if (maxPixels <= 0) {
            throw new IllegalArgumentException("maxPixels must be > 0");
        }
        if (timeoutMs <= 0) {
            throw new IllegalArgumentException("timeoutMs must be > 0");
        }
    }
}
