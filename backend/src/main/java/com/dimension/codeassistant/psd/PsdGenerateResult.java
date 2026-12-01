package com.dimension.codeassistant.psd;

import java.util.List;

/**
 * PSD 转 UI 端到端结果：解析信息 + 导出切图 + 生成代码 + 是否回写编辑器。
 */
public record PsdGenerateResult(
        int width,
        int height,
        int layerCount,
        boolean degraded,
        String degradedReason,
        List<PsdSlice> slices,
        String generatedCode,
        boolean inserted,
        String insertError,
        int insertLine,
        int insertCharacter,
        boolean registered,
        String registrationError,
        String uiName) {

    public PsdGenerateResult {
        slices = List.copyOf(slices == null ? List.of() : slices);
    }
}
