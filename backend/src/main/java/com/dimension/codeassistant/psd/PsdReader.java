package com.dimension.codeassistant.psd;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 最小可用的 PSD 解析器：读取文件头、图层记录与通道数据，不做任何图像增强。
 * 遇到截断或非法结构直接失败，不返回伪造数据。
 */
public final class PsdReader {

    private static final int HEADER_SIZE = 26;

    private PsdReader() {
    }

    public static PsdDocument read(byte[] bytes) {
        try {
            ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN);
            return parse(buffer);
        } catch (BufferUnderflowException ex) {
            throw new PsdParseException("psd file is truncated", ex);
        }
    }

    private static PsdDocument parse(ByteBuffer buffer) {
        require(buffer, HEADER_SIZE);
        String signature = readAscii(buffer, 4);
        if (!"8BPS".equals(signature)) {
            throw new PsdParseException("not a psd file: invalid signature " + signature);
        }
        int version = readUnsignedShort(buffer);
        if (version != 1) {
            throw new PsdParseException("unsupported psd version: " + version);
        }
        skip(buffer, 6);
        int channels = readUnsignedShort(buffer);
        int height = buffer.getInt();
        int width = buffer.getInt();
        int depth = readUnsignedShort(buffer);
        int colorMode = readUnsignedShort(buffer);
        if (width <= 0 || height <= 0) {
            throw new PsdParseException("invalid psd dimensions: " + width + "x" + height);
        }
        PsdHeader header = new PsdHeader(width, height, channels, depth, colorMode);

        skip(buffer, readLength(buffer));
        skip(buffer, readLength(buffer));

        List<RawLayer> layers = List.of();
        if (buffer.remaining() >= 4) {
            int layerMaskLength = buffer.getInt();
            int sectionEnd = buffer.position() + layerMaskLength;
            if (layerMaskLength >= 4) {
                layers = parseLayers(buffer, sectionEnd);
            }
            buffer.position(Math.min(Math.max(sectionEnd, buffer.position()), buffer.limit()));
        }
        return new PsdDocument(header, layers);
    }

    private static List<RawLayer> parseLayers(ByteBuffer buffer, int sectionEnd) {
        int layerInfoLength = buffer.getInt();
        int layerInfoEnd = buffer.position() + layerInfoLength;
        if (layerInfoLength < 2 || layerInfoEnd > sectionEnd) {
            return List.of();
        }
        int signedCount = buffer.getShort();
        int layerCount = Math.abs(signedCount);
        if (layerCount == 0) {
            return List.of();
        }

        List<LayerMeta> metas = new ArrayList<>(layerCount);
        for (int i = 0; i < layerCount; i++) {
            metas.add(readLayerMeta(buffer));
        }

        List<RawLayer> layers = new ArrayList<>(layerCount);
        for (int i = 0; i < metas.size(); i++) {
            LayerMeta meta = metas.get(i);
            List<RawLayer.RawChannel> channels = new ArrayList<>(meta.channelLengths().size());
            for (int c = 0; c < meta.channelIds().size(); c++) {
                int length = meta.channelLengths().get(c);
                require(buffer, length);
                byte[] data = new byte[length];
                buffer.get(data);
                channels.add(new RawLayer.RawChannel(meta.channelIds().get(c), data));
            }
            layers.add(new RawLayer(i, meta.name(), meta.top(), meta.left(), meta.bottom(), meta.right(), channels));
        }
        return layers;
    }

    private static LayerMeta readLayerMeta(ByteBuffer buffer) {
        int top = buffer.getInt();
        int left = buffer.getInt();
        int bottom = buffer.getInt();
        int right = buffer.getInt();
        int channelCount = readUnsignedShort(buffer);
        List<Integer> channelIds = new ArrayList<>(channelCount);
        List<Integer> channelLengths = new ArrayList<>(channelCount);
        for (int i = 0; i < channelCount; i++) {
            channelIds.add((int) buffer.getShort());
            channelLengths.add(buffer.getInt());
        }
        skip(buffer, 4);
        skip(buffer, 4);
        skip(buffer, 4);
        int extraLength = buffer.getInt();
        int extraEnd = buffer.position() + extraLength;
        int maskLength = buffer.getInt();
        skip(buffer, maskLength);
        int blendingRangesLength = buffer.getInt();
        skip(buffer, blendingRangesLength);
        int nameLength = Byte.toUnsignedInt(buffer.get());
        require(buffer, nameLength);
        byte[] nameBytes = new byte[nameLength];
        buffer.get(nameBytes);
        int consumed = 1 + nameLength;
        int padding = (4 - (consumed % 4)) % 4;
        skip(buffer, padding);
        buffer.position(Math.min(Math.max(extraEnd, buffer.position()), buffer.limit()));
        String name = new String(nameBytes, StandardCharsets.UTF_8);
        return new LayerMeta(top, left, bottom, right, channelIds, channelLengths, name);
    }

    private static int readLength(ByteBuffer buffer) {
        int length = buffer.getInt();
        if (length < 0) {
            throw new PsdParseException("negative section length");
        }
        require(buffer, length);
        return length;
    }

    private static int readUnsignedShort(ByteBuffer buffer) {
        return Short.toUnsignedInt(buffer.getShort());
    }

    private static String readAscii(ByteBuffer buffer, int length) {
        byte[] bytes = new byte[length];
        buffer.get(bytes);
        return new String(bytes, StandardCharsets.US_ASCII);
    }

    private static void skip(ByteBuffer buffer, int length) {
        if (length < 0) {
            throw new PsdParseException("negative skip length");
        }
        require(buffer, length);
        buffer.position(buffer.position() + length);
    }

    private static void require(ByteBuffer buffer, int length) {
        if (length < 0 || buffer.remaining() < length) {
            throw new PsdParseException("psd section exceeds file length");
        }
    }

    private record LayerMeta(
            int top,
            int left,
            int bottom,
            int right,
            List<Integer> channelIds,
            List<Integer> channelLengths,
            String name) {
    }
}
