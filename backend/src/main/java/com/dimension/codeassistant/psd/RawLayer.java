package com.dimension.codeassistant.psd;

import java.util.List;

/**
 * 解析后的图层元数据与未解码通道数据（含 2 字节压缩标记）。
 */
public record RawLayer(
        int index,
        String name,
        int top,
        int left,
        int bottom,
        int right,
        List<RawChannel> channels) {

    public RawLayer {
        channels = List.copyOf(channels);
    }

    public int width() {
        return right - left;
    }

    public int height() {
        return bottom - top;
    }

    public record RawChannel(int id, byte[] data) {
    }
}
