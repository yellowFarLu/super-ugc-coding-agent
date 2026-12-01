package com.dimension.codeassistant.psd;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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

        List<GroupScope> owners = new ArrayList<>(layerCount);
        List<Integer> depths = new ArrayList<>(layerCount);
        Deque<GroupScope> groups = new ArrayDeque<>();
        for (int i = 0; i < metas.size(); i++) {
            LayerMeta meta = metas.get(i);
            if (meta.sectionDivider() == 3) {
                groups.addFirst(new GroupScope());
                owners.add(null);
                depths.add(0);
            } else if (meta.sectionDivider() == 1 || meta.sectionDivider() == 2) {
                GroupScope group = groups.pollFirst();
                if (group != null) {
                    group.index = i;
                }
                owners.add(groups.peekFirst());
                depths.add(groups.size());
            } else {
                owners.add(groups.peekFirst());
                depths.add(groups.size());
            }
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
            if (meta.sectionDivider() != 3) {
                GroupScope owner = owners.get(i);
                layers.add(new RawLayer(i, meta.name(), meta.top(), meta.left(), meta.bottom(), meta.right(), channels,
                        meta.kind(), owner == null ? null : owner.index, depths.get(i), meta.visible(), meta.opacity(),
                        meta.blendMode(), meta.clipping(), meta.maskData(), meta.additionalData(), meta.text()));
            }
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
        readAscii(buffer, 4);
        String blendMode = readAscii(buffer, 4);
        int opacity = Byte.toUnsignedInt(buffer.get());
        boolean clipping = buffer.get() != 0;
        int flags = Byte.toUnsignedInt(buffer.get());
        boolean visible = (flags & 2) == 0;
        skip(buffer, 1);
        int extraLength = buffer.getInt();
        require(buffer, extraLength);
        int extraEnd = buffer.position() + extraLength;
        int maskLength = buffer.getInt();
        require(buffer, maskLength);
        byte[] maskData = new byte[maskLength];
        buffer.get(maskData);
        int blendingRangesLength = buffer.getInt();
        skip(buffer, blendingRangesLength);
        int nameLength = Byte.toUnsignedInt(buffer.get());
        require(buffer, nameLength);
        byte[] nameBytes = new byte[nameLength];
        buffer.get(nameBytes);
        int consumed = 1 + nameLength;
        int padding = (4 - (consumed % 4)) % 4;
        skip(buffer, padding);
        String name = new String(nameBytes, StandardCharsets.UTF_8);
        int sectionDivider = 0;
        Map<String, byte[]> additionalData = new LinkedHashMap<>();
        while (buffer.position() + 12 <= extraEnd) {
            String signature = readAscii(buffer, 4);
            String key = readAscii(buffer, 4);
            int length = buffer.getInt();
            require(buffer, length);
            byte[] data = new byte[length];
            buffer.get(data);
            if ("8BIM".equals(signature) || "8B64".equals(signature)) {
                additionalData.put(key, data);
                ByteBuffer block = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN);
                if ("luni".equals(key) && length >= 4) {
                    int codeUnits = block.getInt();
                    if (codeUnits >= 0 && codeUnits * 2 <= block.remaining()) {
                        byte[] unicodeBytes = new byte[codeUnits * 2];
                        block.get(unicodeBytes);
                        name = new String(unicodeBytes, StandardCharsets.UTF_16BE);
                    }
                } else if (("lsct".equals(key) || "lsdk".equals(key)) && length >= 4) {
                    sectionDivider = block.getInt();
                }
            }
            if ((length & 1) != 0 && buffer.position() < extraEnd) {
                skip(buffer, 1);
            }
        }
        buffer.position(extraEnd);
        String kind = determineKind(sectionDivider, additionalData);
        PsdTextParser.TextInfo text = additionalData.containsKey("TySh")
                ? PsdTextParser.parse(additionalData.get("TySh"))
                : null;
        return new LayerMeta(top, left, bottom, right, channelIds, channelLengths, name, sectionDivider,
                kind, visible, opacity, blendMode, clipping, maskData, additionalData, text);
    }

    private static String determineKind(int sectionDivider, Map<String, byte[]> additionalData) {
        if (sectionDivider == 1 || sectionDivider == 2) {
            return "GROUP";
        }
        if (additionalData.containsKey("TySh")) {
            return "TEXT";
        }
        if (additionalData.containsKey("SoLd") || additionalData.containsKey("PlLd")) {
            return "SMART_OBJECT";
        }
        if (additionalData.containsKey("vmsk") || additionalData.containsKey("vsms")) {
            return "SHAPE";
        }
        List<String> adjustmentKeys = List.of(
                "brit", "levl", "curv", "expA", "vibA", "hue2", "blwh", "phfl", "mixr", "clrL",
                "nvrt", "post", "thrs", "grdm", "selc");
        if (adjustmentKeys.stream().anyMatch(additionalData::containsKey)) {
            return "ADJUSTMENT";
        }
        return "PIXEL";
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
            String name,
            int sectionDivider,
            String kind,
            boolean visible,
            int opacity,
            String blendMode,
            boolean clipping,
            byte[] maskData,
            Map<String, byte[]> additionalData,
            PsdTextParser.TextInfo text) {
    }

    private static final class GroupScope {
        private Integer index;
    }
}
