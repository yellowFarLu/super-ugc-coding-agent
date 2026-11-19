package com.dimension.codeassistant.cost;

import java.util.ArrayList;
import java.util.List;

/**
 * 提示词布局：静态前缀在前，动态内容在后，便于命中前缀缓存。
 */
public final class PromptLayout {

    private PromptLayout() {
    }

    public static List<String> staticPrefixFirst(List<String> staticPrefix, List<String> dynamic) {
        List<String> layout = new ArrayList<>();
        if (staticPrefix != null) {
            layout.addAll(staticPrefix);
        }
        if (dynamic != null) {
            layout.addAll(dynamic);
        }
        return List.copyOf(layout);
    }
}
