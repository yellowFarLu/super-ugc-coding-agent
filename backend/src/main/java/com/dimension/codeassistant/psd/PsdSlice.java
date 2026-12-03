package com.dimension.codeassistant.psd;

/**
 * 单个图层导出的切图结果：分类 + 边界 + 写入 assets 目录的相对路径。
 */
public record PsdSlice(
        int index,
        String name,
        String classification,
        int x,
        int y,
        int width,
        int height,
        String path,
        long bytes) {
}
