package com.dimension.codeassistant.clarify;

import java.util.List;

/**
 * 返回给前端/客户端的澄清卡片。fallback=true 表示已达到澄清上限，转为兜底处理。
 */
public record ClarifyCard(
        String sessionId,
        String turnId,
        List<String> questions,
        List<String> missingElements,
        boolean fallback) {

    public ClarifyCard {
        questions = List.copyOf(questions == null ? List.of() : questions);
        missingElements = List.copyOf(missingElements == null ? List.of() : missingElements);
    }
}
