package com.dimension.codeassistant.psd;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** 将确认的 PSD 图层和真实切图转换为可由本地 ac 适配层执行的 JavaScript。 */
public final class PsdUiGenerator {

    private PsdUiGenerator() {
    }

    public static String generate(PsdResult result, List<PsdSlice> slices) {
        return generate(result, slices, "psd_ui");
    }

    public static String generate(PsdResult result, List<PsdSlice> slices, String uiName) {
        Map<Integer, PsdLayerResult> layers = result.layers().stream()
                .collect(Collectors.toMap(PsdLayerResult::index, Function.identity()));
        StringBuilder sb = new StringBuilder();
        sb.append("// ===== PSD 转 UI：自动生成 JavaScript =====\n");
        sb.append("// 画布: ").append(result.width()).append(" x ").append(result.height())
                .append("，元素数: ").append(slices.size()).append("\n");
        for (PsdSlice slice : slices) {
            String resource = "psdResource" + slice.index();
            String name = slice.name() == null || slice.name().isBlank() ? "layer_" + slice.index() : slice.name();
            PsdLayerResult layer = layers.get(slice.index());
            String content = layer != null && layer.text() != null && !layer.text().isBlank() ? layer.text() : name;
            sb.append("const ").append(resource).append(" = \"").append(escape(slice.path())).append("\";\n");
            if ("BUTTON".equals(slice.classification())) {
                sb.append("await ac.createOption({\n")
                        .append("  name: \"").append(escape(name)).append("\",\n")
                        .append("  content: \"").append(escape(content)).append("\",\n")
                        .append("  index: ").append(slice.index()).append(",\n")
                        .append("  inlayer: \"").append(escape(uiName)).append("\",\n")
                        .append("  nResId: ").append(resource).append(",\n")
                        .append("  sResId: ").append(resource).append(",\n")
                        .append("  pos: { x: ").append(slice.x()).append(", y: ").append(slice.y()).append(" },\n")
                        .append("  anchor: { x: 0, y: 0 },\n")
                        .append("  opacity: ").append(layer == null ? 255 : layer.opacity()).append(",\n")
                        .append("  visible: ").append(layer == null || layer.visible()).append("\n")
                        .append("});\n");
            } else {
                sb.append("await ac.createImage({\n")
                        .append("  name: \"").append(escape(name)).append("\",\n")
                        .append("  index: ").append(slice.index()).append(",\n")
                        .append("  inlayer: \"").append(escape(uiName)).append("\",\n")
                        .append("  resId: ").append(resource).append(",\n")
                        .append("  pos: { x: ").append(slice.x()).append(", y: ").append(slice.y()).append(" },\n")
                        .append("  size: { width: ").append(slice.width()).append(", height: ").append(slice.height())
                        .append(" },\n")
                        .append("  anchor: { x: 0, y: 0 },\n")
                        .append("  opacity: ").append(layer == null ? 255 : layer.opacity()).append(",\n")
                        .append("  visible: ").append(layer == null || layer.visible()).append("\n")
                        .append("});\n");
            }
        }
        return sb.toString();
    }

    private static String escape(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\r", "\\r").replace("\n", "\\n");
    }
}
