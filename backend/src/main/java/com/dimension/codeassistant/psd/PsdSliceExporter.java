package com.dimension.codeassistant.psd;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import javax.imageio.ImageIO;

/**
 * 切图导出：按选中图层索引，把解码后的通道合成为 ARGB PNG，写入 assets 目录。
 * 通道 ID 遵循 PSD 规范：-1=alpha，0/1/2=R/G/B（RGB 模式）；单通道视为灰度。
 */
public final class PsdSliceExporter {

    private PsdSliceExporter() {
    }

    public static List<PsdSlice> export(Path psd, Set<Integer> selectedIndices, Path outputDir) throws IOException {
        return export(psd, selectedIndices, outputDir, "assets", Map.of());
    }

    public static List<PsdSlice> export(Path psd, Set<Integer> selectedIndices, Path outputDir,
                                        String pathPrefix, Map<Integer, String> typeOverrides) throws IOException {
        byte[] bytes = Files.readAllBytes(psd);
        PsdDocument document = PsdReader.read(bytes);
        PsdHeader header = document.header();
        Files.createDirectories(outputDir);

        List<PsdSlice> out = new ArrayList<>();
        for (RawLayer layer : document.layers()) {
            if (selectedIndices != null && !selectedIndices.isEmpty() && !selectedIndices.contains(layer.index())) {
                continue;
            }
            if ("GROUP".equals(layer.kind()) || layer.width() <= 0 || layer.height() <= 0) {
                continue;
            }
            String classification = typeOverrides.getOrDefault(
                    layer.index(), LayerClassifier.classify(layer, header.width(), header.height()));
            PsdDecoder.DecodedLayer decoded = PsdDecoder.decode(layer);
            BufferedImage image = composite(decoded, layer.opacity(), layer.maskData());

            String fileName = "slice_" + layer.index() + "_" + sanitize(layer.name()) + ".png";
            Path target = outputDir.resolve(fileName);
            ImageIO.write(image, "png", target.toFile());

            out.add(new PsdSlice(layer.index(), layer.name(), classification,
                    layer.left(), layer.top(), layer.width(), layer.height(),
                    pathPrefix + "/" + fileName, Files.size(target)));
        }
        return out;
    }

    private static BufferedImage composite(PsdDecoder.DecodedLayer decoded, int opacity, byte[] maskData) {
        int w = decoded.width();
        int h = decoded.height();
        Map<Integer, byte[]> byId = new HashMap<>();
        for (PsdDecoder.DecodedChannel channel : decoded.channels()) {
            byId.put(channel.id(), channel.pixels());
        }
        byte[] r = byId.get(0);
        byte[] g = byId.get(1);
        byte[] b = byId.get(2);
        byte[] gray = byId.get(0);
        byte[] a = byId.get(-1);
        byte[] mask = byId.get(-2);
        if (maskData.length >= 18 && (maskData[17] & 2) != 0) {
            mask = null;
        }
        boolean hasRgb = r != null && g != null && b != null;

        BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int idx = y * w + x;
                int rv;
                int gv;
                int bv;
                if (hasRgb) {
                    rv = r[idx] & 0xFF;
                    gv = g[idx] & 0xFF;
                    bv = b[idx] & 0xFF;
                } else if (gray != null) {
                    rv = gv = bv = gray[idx] & 0xFF;
                } else {
                    rv = gv = bv = 0;
                }
                int av = a != null ? (a[idx] & 0xFF) : 255;
                if (mask != null) {
                    av = (av * (mask[idx] & 0xFF) + 127) / 255;
                }
                av = (av * opacity + 127) / 255;
                int argb = (av << 24) | (rv << 16) | (gv << 8) | bv;
                image.setRGB(x, y, argb);
            }
        }
        return image;
    }

    private static String sanitize(String name) {
        if (name == null || name.isBlank()) {
            return "layer";
        }
        String cleaned = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_");
        cleaned = cleaned.replaceAll("^_+|_+$", "");
        if (cleaned.isEmpty()) {
            cleaned = "layer";
        }
        return cleaned.length() > 24 ? cleaned.substring(0, 24) : cleaned;
    }
}
