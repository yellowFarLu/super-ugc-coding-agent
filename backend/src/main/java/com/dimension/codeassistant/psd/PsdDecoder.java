package com.dimension.codeassistant.psd;

import java.util.ArrayList;
import java.util.List;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * 通道解码：支持 raw(0)、PackBits RLE(1)、ZIP(2) 与 ZIP 预测(3)，其余压缩方式明确失败。
 */
final class PsdDecoder {

    private PsdDecoder() {
    }

    static DecodedLayer decode(RawLayer layer) {
        return decode(layer, PsdParseOptions.DEFAULT.maxDecodedBytes());
    }

    static DecodedLayer decode(RawLayer layer, long maxDecodedBytes) {
        long pixelCount = layer.pixelCount();
        if (pixelCount > PsdParseOptions.DEFAULT.maxPixels()) {
            throw new PsdParseException("layer pixel limit exceeded: " + pixelCount
                    + " > " + PsdParseOptions.DEFAULT.maxPixels());
        }
        long decodedBytes = decodedByteCount(layer);
        if (decodedBytes > maxDecodedBytes) {
            throw new PsdParseException("decoded byte limit exceeded: " + decodedBytes + " > " + maxDecodedBytes);
        }
        int width = layer.width();
        int height = layer.height();
        List<DecodedChannel> decoded = new ArrayList<>(layer.channels().size());
        for (RawLayer.RawChannel channel : layer.channels()) {
            decoded.add(new DecodedChannel(channel.id(), decodeChannel(channel.data(), width, height)));
        }
        return new DecodedLayer(layer.index(), layer.name(), width, height, decoded);
    }

    static long decodedByteCount(RawLayer layer) {
        int channelCount = layer.channels().size();
        long pixelCount = layer.pixelCount();
        if (channelCount > 0 && pixelCount > Long.MAX_VALUE / channelCount) {
            return Long.MAX_VALUE;
        }
        return pixelCount * channelCount;
    }

    private static byte[] decodeChannel(byte[] data, int width, int height) {
        if (data.length < 2) {
            throw new PsdParseException("layer channel data is truncated");
        }
        int compression = ((data[0] & 0xFF) << 8) | (data[1] & 0xFF);
        long pixelCount = (long) width * height;
        if (pixelCount > PsdParseOptions.DEFAULT.maxPixels()) {
            throw new PsdParseException("layer pixel limit exceeded: " + pixelCount
                    + " > " + PsdParseOptions.DEFAULT.maxPixels());
        }
        byte[] pixels = new byte[Math.toIntExact(pixelCount)];
        switch (compression) {
            case 0 -> decodeRaw(data, pixels);
            case 1 -> decodeRle(data, pixels, width, height);
            case 2 -> decodeZip(data, pixels);
            case 3 -> {
                decodeZip(data, pixels);
                undoZipPrediction(pixels, width, height);
            }
            default -> throw new PsdParseException("unsupported psd channel compression: " + compression);
        }
        return pixels;
    }

    private static void decodeZip(byte[] data, byte[] pixels) {
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(data, 2, data.length - 2);
            byte[] output = new byte[pixels.length + 1];
            int offset = 0;
            while (!inflater.finished()) {
                if (inflater.needsDictionary()) {
                    throw new PsdParseException("zip channel requires an unsupported dictionary");
                }
                if (inflater.needsInput()) {
                    throw new PsdParseException("zip channel is truncated");
                }
                int count = inflater.inflate(output, offset, output.length - offset);
                if (count > 0) {
                    offset += count;
                } else if (inflater.finished()) {
                    break;
                } else if (offset == output.length) {
                    throw new PsdParseException("zip channel produced more than " + pixels.length + " bytes");
                } else {
                    throw new PsdParseException("invalid zip channel data: inflater made no progress");
                }
            }
            if (offset != pixels.length) {
                throw new PsdParseException(
                        "zip channel produced " + offset + " bytes, expected " + pixels.length);
            }
            System.arraycopy(output, 0, pixels, 0, pixels.length);
        } catch (DataFormatException ex) {
            throw new PsdParseException("invalid zip channel data", ex);
        } finally {
            inflater.end();
        }
    }

    private static void undoZipPrediction(byte[] pixels, int width, int height) {
        for (int y = 0; y < height; y++) {
            int row = y * width;
            for (int x = 1; x < width; x++) {
                pixels[row + x] = (byte) ((pixels[row + x] & 0xFF) + (pixels[row + x - 1] & 0xFF));
            }
        }
    }

    private static void decodeRaw(byte[] data, byte[] pixels) {
        int available = data.length - 2;
        if (available < pixels.length) {
            throw new PsdParseException("raw channel shorter than expected");
        }
        System.arraycopy(data, 2, pixels, 0, pixels.length);
    }

    private static void decodeRle(byte[] data, byte[] pixels, int width, int height) {
        if (height > (data.length - 2) / 2) {
            throw new PsdParseException("rle row table is truncated");
        }
        int rowCountsOffset = 2;
        int packedOffset = rowCountsOffset + height * 2;
        int out = 0;
        for (int row = 0; row < height; row++) {
            int rowBytes = ((data[rowCountsOffset + row * 2] & 0xFF) << 8)
                    | (data[rowCountsOffset + row * 2 + 1] & 0xFF);
            int rowStart = packedOffset;
            if (rowStart > data.length || rowBytes > data.length - rowStart) {
                throw new PsdParseException("rle row " + row + " is truncated");
            }
            int rowEnd = rowStart + rowBytes;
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

    record DecodedLayer(int index, String name, int width, int height, List<DecodedChannel> channels) {
        long totalBytes() {
            return channels.stream().mapToLong(c -> c.pixels().length).sum();
        }
    }

    record DecodedChannel(int id, byte[] pixels) {
    }
}
