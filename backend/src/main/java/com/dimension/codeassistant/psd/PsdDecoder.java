package com.dimension.codeassistant.psd;

import java.util.ArrayList;
import java.util.List;

/**
 * 通道解码：支持 raw(0) 与 PackBits RLE(1)，其余压缩方式明确失败。
 */
final class PsdDecoder {

    private PsdDecoder() {
    }

    static DecodedLayer decode(RawLayer layer) {
        int width = layer.width();
        int height = layer.height();
        List<byte[]> decoded = new ArrayList<>(layer.channels().size());
        for (RawLayer.RawChannel channel : layer.channels()) {
            decoded.add(decodeChannel(channel.data(), width, height));
        }
        return new DecodedLayer(layer.index(), layer.name(), width, height, decoded);
    }

    private static byte[] decodeChannel(byte[] data, int width, int height) {
        if (data.length < 2) {
            throw new PsdParseException("layer channel data is truncated");
        }
        int compression = ((data[0] & 0xFF) << 8) | (data[1] & 0xFF);
        byte[] pixels = new byte[width * height];
        switch (compression) {
            case 0 -> decodeRaw(data, pixels);
            case 1 -> decodeRle(data, pixels, width, height);
            default -> throw new PsdParseException("unsupported psd channel compression: " + compression);
        }
        return pixels;
    }

    private static void decodeRaw(byte[] data, byte[] pixels) {
        int available = data.length - 2;
        if (available < pixels.length) {
            throw new PsdParseException("raw channel shorter than expected");
        }
        System.arraycopy(data, 2, pixels, 0, pixels.length);
    }

    private static void decodeRle(byte[] data, byte[] pixels, int width, int height) {
        int rowCountsOffset = 2;
        int packedOffset = rowCountsOffset + height * 2;
        int out = 0;
        for (int row = 0; row < height; row++) {
            int rowBytes = ((data[rowCountsOffset + row * 2] & 0xFF) << 8)
                    | (data[rowCountsOffset + row * 2 + 1] & 0xFF);
            int rowStart = packedOffset;
            int rowEnd = Math.min(rowStart + rowBytes, data.length);
            int produced = unpackRow(data, rowStart, rowEnd, pixels, out, width);
            if (produced != width) {
                throw new PsdParseException("rle row produced " + produced + " bytes, expected " + width);
            }
            packedOffset += rowBytes;
            out += width;
        }
    }

    private static int unpackRow(byte[] data, int start, int end, byte[] out, int outOffset, int width) {
        int in = start;
        int produced = 0;
        while (in < end && produced < width) {
            int control = data[in++];
            if (control >= 0) {
                int count = control + 1;
                for (int i = 0; i < count && produced < width; i++) {
                    if (in >= end) {
                        throw new PsdParseException("rle literal run exceeds row data");
                    }
                    out[outOffset + produced++] = data[in++];
                }
            } else if (control != -128) {
                int count = 1 - control;
                if (in >= end) {
                    throw new PsdParseException("rle repeat run missing value");
                }
                byte value = data[in++];
                for (int i = 0; i < count && produced < width; i++) {
                    out[outOffset + produced++] = value;
                }
            }
        }
        return produced;
    }

    record DecodedLayer(int index, String name, int width, int height, List<byte[]> channels) {
        long totalBytes() {
            return channels.stream().mapToLong(bytes -> bytes.length).sum();
        }
    }
}
