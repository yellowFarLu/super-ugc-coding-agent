package com.dimension.codeassistant.psd;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 测试夹具：写出结构合法、未压缩/RLE 混合的真实 PSD 字节流，供解析器验证。
 */
public final class PsdFixtures {

    private PsdFixtures() {
    }

    public record LayerSpec(String name, boolean rle) {
    }

    public static byte[] writeRgb(int width, int height, List<LayerSpec> layers) {
        try {
            List<byte[][]> channels = new ArrayList<>();
            for (int i = 0; i < layers.size(); i++) {
                LayerSpec spec = layers.get(i);
                byte value = (byte) (10 + i);
                channels.add(new byte[][]{
                        encodeChannel(width, height, spec.rle(), value),
                        encodeChannel(width, height, spec.rle(), value),
                        encodeChannel(width, height, spec.rle(), value)});
            }

            byte[] section = layerSection(width, height, layers, channels);

            ByteArrayOutputStream file = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(file);
            out.write("8BPS".getBytes(StandardCharsets.US_ASCII));
            out.writeShort(1);
            out.write(new byte[6]);
            out.writeShort(3);
            out.writeInt(height);
            out.writeInt(width);
            out.writeShort(8);
            out.writeShort(3);
            out.writeInt(0);
            out.writeInt(0);
            out.writeInt(section.length);
            out.write(section);
            out.writeShort(0);
            out.write(new byte[width * height * 3]);
            out.flush();
            return file.toByteArray();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static byte[] layerSection(int width, int height, List<LayerSpec> specs, List<byte[][]> channels)
            throws IOException {
        ByteArrayOutputStream infoBytes = new ByteArrayOutputStream();
        DataOutputStream info = new DataOutputStream(infoBytes);
        info.writeShort(specs.size());
        for (int i = 0; i < specs.size(); i++) {
            info.write(layerRecord(width, height, specs.get(i), channels.get(i)));
        }
        for (byte[][] layerChannels : channels) {
            for (byte[] channel : layerChannels) {
                info.write(channel);
            }
        }
        info.flush();

        ByteArrayOutputStream sectionBytes = new ByteArrayOutputStream();
        DataOutputStream section = new DataOutputStream(sectionBytes);
        section.writeInt(infoBytes.size());
        section.write(infoBytes.toByteArray());
        section.writeInt(0);
        section.flush();
        return sectionBytes.toByteArray();
    }

    private static byte[] layerRecord(int width, int height, LayerSpec spec, byte[][] channels)
            throws IOException {
        byte[] name = spec.name().getBytes(StandardCharsets.UTF_8);
        int nameTotal = 1 + name.length;
        int padding = (4 - (nameTotal % 4)) % 4;
        int extraLength = 4 + 4 + nameTotal + padding;

        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(buffer);
        out.writeInt(0);
        out.writeInt(0);
        out.writeInt(height);
        out.writeInt(width);
        out.writeShort(3);
        for (int channel = 0; channel < 3; channel++) {
            out.writeShort(channel);
            out.writeInt(channels[channel].length);
        }
        out.write("8BIM".getBytes(StandardCharsets.US_ASCII));
        out.write("norm".getBytes(StandardCharsets.US_ASCII));
        out.writeByte(255);
        out.writeByte(0);
        out.writeByte(0);
        out.writeByte(0);
        out.writeInt(extraLength);
        out.writeInt(0);
        out.writeInt(0);
        out.writeByte(name.length);
        out.write(name);
        for (int i = 0; i < padding; i++) {
            out.writeByte(0);
        }
        out.flush();
        return buffer.toByteArray();
    }

    private static byte[] encodeChannel(int width, int height, boolean rle, byte value) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(buffer);
        out.writeShort(rle ? 1 : 0);
        if (!rle) {
            for (int i = 0; i < width * height; i++) {
                out.writeByte(value);
            }
        } else {
            List<byte[]> rows = new ArrayList<>();
            for (int y = 0; y < height; y++) {
                rows.add(packRow(width, value));
            }
            for (byte[] row : rows) {
                out.writeShort(row.length);
            }
            for (byte[] row : rows) {
                out.write(row);
            }
        }
        out.flush();
        return buffer.toByteArray();
    }

    private static byte[] packRow(int width, byte value) {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        int remaining = width;
        while (remaining > 0) {
            int chunk = Math.min(128, remaining);
            buffer.write(chunk - 1);
            for (int i = 0; i < chunk; i++) {
                buffer.write(value);
            }
            remaining -= chunk;
        }
        return buffer.toByteArray();
    }
}
