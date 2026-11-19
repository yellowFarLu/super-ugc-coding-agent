package com.dimension.codeassistant.psd;

import java.util.List;
import java.util.Map;

/**
 * profiling 结果：五阶段真实耗时（微秒）与图层数。
 */
public record ProfileReport(
        int width,
        int height,
        int depth,
        int layerCount,
        Map<String, Long> stageMicros) {

    public static final List<String> STAGES = List.of("upload", "parse", "decode", "classify", "slice");

    public ProfileReport {
        stageMicros = Map.copyOf(stageMicros);
    }

    public long totalMicros() {
        return stageMicros.values().stream().mapToLong(Long::longValue).sum();
    }

    public long micros(String stage) {
        return stageMicros.getOrDefault(stage, 0L);
    }
}
