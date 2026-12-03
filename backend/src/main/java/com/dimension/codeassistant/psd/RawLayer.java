package com.dimension.codeassistant.psd;

import java.util.List;
import java.util.Map;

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
        List<RawChannel> channels,
        String kind,
        Integer parentIndex,
        int depth,
        boolean visible,
        int opacity,
        String blendMode,
        boolean clipping,
        byte[] maskData,
        Map<String, byte[]> additionalData,
        PsdTextParser.TextInfo text) {

    public RawLayer {
        long width = (long) right - left;
        long height = (long) bottom - top;
        if (width < 0 || height < 0 || width > Integer.MAX_VALUE || height > Integer.MAX_VALUE) {
            throw new PsdParseException("invalid layer dimensions: " + width + "x" + height);
        }
        channels = List.copyOf(channels);
        additionalData = Map.copyOf(additionalData);
    }

    public List<String> additionalKeys() {
        return List.copyOf(additionalData.keySet());
    }

    public int width() {
        return right - left;
    }

    public int height() {
        return bottom - top;
    }

    public long pixelCount() {
        return (long) width() * height();
    }

    public record RawChannel(int id, byte[] data) {
    }
}
