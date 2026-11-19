package com.dimension.codeassistant.psd;

import java.util.List;

/**
 * 解析结果。degraded=true 表示因图层/像素/超时限制只返回了部分结果，调用方必须显式提示。
 */
public record PsdResult(
        int width,
        int height,
        int layerCount,
        List<PsdLayerResult> layers,
        boolean degraded,
        String degradedReason,
        int parallelism,
        long elapsedMs) {

    public PsdResult {
        layers = List.copyOf(layers == null ? List.of() : layers);
    }
}
