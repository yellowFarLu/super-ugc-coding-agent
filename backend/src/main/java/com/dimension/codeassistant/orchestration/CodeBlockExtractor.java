package com.dimension.codeassistant.orchestration;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 从模型输出中提取围栏代码块（```lang ... ```）。
 */
public final class CodeBlockExtractor {

    private static final Pattern FENCED = Pattern.compile("```[a-zA-Z0-9_+-]*\\s*\\R([\\s\\S]*?)```");

    private CodeBlockExtractor() {
    }

    public static List<String> extract(String content) {
        List<String> blocks = new ArrayList<>();
        if (content == null || content.isBlank()) {
            return blocks;
        }
        Matcher matcher = FENCED.matcher(content);
        while (matcher.find()) {
            String block = matcher.group(1);
            if (!block.isBlank()) {
                blocks.add(block);
            }
        }
        return blocks;
    }
}
