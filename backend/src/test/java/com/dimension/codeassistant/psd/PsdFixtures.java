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

    public record LayerSpec(
            String name,
            boolean rle,
            int opacity,
            boolean visible,
            String blendMode,
            int clipping,
            int sectionDivider,
            byte[] maskData,
            List<AdditionalBlock> additionalBlocks) {

        public LayerSpec(String name, boolean rle) {
            this(name, rle, 255, true, "norm", 0, 0, null, List.of());
        }
    }

    public record AdditionalBlock(String key, byte[] data) {
    }

    public static byte[] writeRgb(int width, int height, List<LayerSpec> layers) {
        return writeRgb(width, height, layers, false);
    }

    public static byte[] writeRgbWithUnicodeNames(int width, int height, List<LayerSpec> layers) {
        return writeRgb(width, height, layers, true);
    }

    private static byte[] writeRgb(int width, int height, List<LayerSpec> layers, boolean unicodeNames) {
        try {
            List<byte[][]> channels = new ArrayList<>();
            for (int i = 0; i < layers.size(); i++) {
                LayerSpec spec = layers.get(i);
                byte value = (byte) (10 + i);
                channels.add(spec.sectionDivider() == 0 ? (spec.maskData() == null ? new byte[][]{
                        encodeChannel(width, height, spec.rle(), value),
                        encodeChannel(width, height, spec.rle(), value),
                        encodeChannel(width, height, spec.rle(), value)} : new byte[][]{
                        encodeChannel(width, height, spec.rle(), value),
                        encodeChannel(width, height, spec.rle(), value),
                        encodeChannel(width, height, spec.rle(), value),
                        encodeChannel(width, height, spec.rle(), (byte) 128)}) : new byte[0][]);
            }

            byte[] section = layerSection(width, height, layers, channels, unicodeNames);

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

    private static byte[] layerSection(int width, int height, List<LayerSpec> specs, List<byte[][]> channels,
                                       boolean unicodeNames) throws IOException {
        ByteArrayOutputStream infoBytes = new ByteArrayOutputStream();
        DataOutputStream info = new DataOutputStream(infoBytes);
        info.writeShort(specs.size());
        for (int i = 0; i < specs.size(); i++) {
            info.write(layerRecord(width, height, specs.get(i), channels.get(i), unicodeNames));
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

    private static byte[] layerRecord(int width, int height, LayerSpec spec, byte[][] channels,
                                      boolean unicodeName) throws IOException {
        byte[] name = spec.name().getBytes(unicodeName ? java.nio.charset.Charset.forName("GBK") : StandardCharsets.UTF_8);
        int nameTotal = 1 + name.length;
        int padding = (4 - (nameTotal % 4)) % 4;
        byte[] maskData = spec.maskData() == null ? new byte[0] : spec.maskData();
        byte[] unicodeBlock = unicodeName ? unicodeNameBlock(spec.name()) : new byte[0];
        byte[] sectionBlock = spec.sectionDivider() == 0 ? new byte[0] : sectionDividerBlock(spec.sectionDivider());
        int additionalLength = unicodeBlock.length + sectionBlock.length;
        for (AdditionalBlock block : spec.additionalBlocks()) {
            additionalLength += additionalBlock(block.key(), block.data()).length;
        }
        int extraLength = 4 + maskData.length + 4 + nameTotal + padding + additionalLength;

        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(buffer);
        boolean groupBoundary = spec.sectionDivider() == 3;
        out.writeInt(0);
        out.writeInt(0);
        out.writeInt(groupBoundary ? 0 : height);
        out.writeInt(groupBoundary ? 0 : width);
        out.writeShort(channels.length);
        for (int channel = 0; channel < channels.length; channel++) {
            out.writeShort(channel == 3 ? -2 : channel);
            out.writeInt(channels[channel].length);
        }
        out.write("8BIM".getBytes(StandardCharsets.US_ASCII));
        out.write(spec.blendMode().getBytes(StandardCharsets.US_ASCII));
        out.writeByte(spec.opacity());
        out.writeByte(spec.clipping());
        out.writeByte(spec.visible() ? 0 : 2);
        out.writeByte(0);
        out.writeInt(extraLength);
        out.writeInt(maskData.length);
        out.write(maskData);
        out.writeInt(0);
        out.writeByte(name.length);
        out.write(name);
        for (int i = 0; i < padding; i++) {
            out.writeByte(0);
        }
        out.write(unicodeBlock);
        out.write(sectionBlock);
        for (AdditionalBlock block : spec.additionalBlocks()) {
            out.write(additionalBlock(block.key(), block.data()));
        }
        out.flush();
        return buffer.toByteArray();
    }

    private static byte[] sectionDividerBlock(int type) throws IOException {
        java.io.ByteArrayOutputStream data = new java.io.ByteArrayOutputStream();
        new DataOutputStream(data).writeInt(type);
        return additionalBlock("lsct", data.toByteArray());
    }

    private static byte[] additionalBlock(String key, byte[] data) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(buffer);
        out.write("8BIM".getBytes(StandardCharsets.US_ASCII));
        out.write(key.getBytes(StandardCharsets.US_ASCII));
        out.writeInt(data.length);
        out.write(data);
        if (data.length % 2 != 0) {
            out.writeByte(0);
        }
        out.flush();
        return buffer.toByteArray();
    }

    private static byte[] unicodeNameBlock(String name) throws IOException {
        byte[] encoded = name.getBytes(StandardCharsets.UTF_16BE);
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(buffer);
        out.write("8BIM".getBytes(StandardCharsets.US_ASCII));
        out.write("luni".getBytes(StandardCharsets.US_ASCII));
        out.writeInt(4 + encoded.length);
        out.writeInt(name.length());
        out.write(encoded);
        if ((4 + encoded.length) % 2 != 0) {
            out.writeByte(0);
        }
        out.flush();
        return buffer.toByteArray();
    }

    public static byte[] textBlock(String text, String fontName, double fontSize, double tx, double ty) throws IOException {
        byte[] textValue = text.getBytes(StandardCharsets.UTF_16BE);
        byte[] fontValue = fontName.getBytes(StandardCharsets.UTF_16BE);
        ByteArrayOutputStream engineBytes = new ByteArrayOutputStream();
        DataOutputStream engine = new DataOutputStream(engineBytes);
        engine.write("<< /EngineDict << /Editor << /Text (".getBytes(StandardCharsets.US_ASCII));
        engine.writeShort(0xFEFF);
        engine.write(textValue);
        engine.write(") >> >> /ResourceDict << /FontSet [ << /Name (".getBytes(StandardCharsets.US_ASCII));
        engine.writeShort(0xFEFF);
        engine.write(fontValue);
        engine.write(") >> ] >> /DocumentResources << /FontSize ".getBytes(StandardCharsets.US_ASCII));
        engine.write(Double.toString(fontSize).getBytes(StandardCharsets.US_ASCII));
        engine.write(" >> >>".getBytes(StandardCharsets.US_ASCII));
        engine.flush();

        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(buffer);
        out.writeShort(1);
        out.writeDouble(1);
        out.writeDouble(0);
        out.writeDouble(0);
        out.writeDouble(1);
        out.writeDouble(tx);
        out.writeDouble(ty);
        out.writeShort(50);
        out.writeInt(16);
        out.writeInt(0);
        out.writeInt(4);
        out.write("TxLr".getBytes(StandardCharsets.US_ASCII));
        out.writeInt(1);
        out.writeInt(10);
        out.write("EngineData".getBytes(StandardCharsets.US_ASCII));
        out.write("tdta".getBytes(StandardCharsets.US_ASCII));
        out.writeInt(engineBytes.size());
        out.write(engineBytes.toByteArray());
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
