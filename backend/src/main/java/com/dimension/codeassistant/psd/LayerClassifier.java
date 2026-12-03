package com.dimension.codeassistant.psd;

import java.util.Locale;

/**
 * 图层分类：按命名与边界做确定性归类，不依赖模型。
 */
final class LayerClassifier {

    private LayerClassifier() {
    }

    static String classify(RawLayer layer, int documentWidth, int documentHeight) {
        String name = layer.name() == null ? "" : layer.name().toLowerCase(Locale.ROOT);
        if (name.contains("背景") || name.contains("background") || name.contains("bg")) {
            return "BACKGROUND";
        }
        if (name.contains("按钮") || name.contains("button") || name.contains("btn")
                || name.matches(".*(开始|继续|读取|退出|返回|确定|取消|确认|保存|教程|关闭|购买).*")) {
            return "BUTTON";
        }
        if (name.contains("文字") || name.contains("标题") || name.contains("text") || name.contains("title")) {
            return "TEXT";
        }
        if (layer.width() == documentWidth && layer.height() == documentHeight) {
            return "IMAGE";
        }
        return "UNKNOWN";
    }
}
