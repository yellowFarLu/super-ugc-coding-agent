package com.dimension.codeassistant.clarify;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;

/**
 * 需求要素识别与澄清中断。单任务最多澄清 MAX_ATTEMPTS 次，超限返回兜底，避免反复打断。
 */
@Service
public class ClarifyService {

    public static final int MAX_ATTEMPTS = 2;

    private static final Pattern VERSION = Pattern.compile("\\b[12]\\.0\\b|版本\\s*[12]");
    private static final List<String> TARGET_KEYWORDS = List.of(
            "界面", "面板", "对话", "剧情", "背包", "战斗", "道具", "角色", "商店", "UI", "ui", "场景", "任务");
    private static final List<String> INTENT_KEYWORDS = List.of(
            "改", "新增", "添加", "加个", "加一个", "做成", "实现", "写", "生成", "创建", "调整", "替换");

    private final ClarifyAttemptRepository repository;

    public ClarifyService(ClarifyAttemptRepository repository) {
        this.repository = repository;
    }

    public ClarifyDecision detect(String sessionId, String message) {
        String pending = repository.pendingMessage(sessionId);
        String resolvedMessage = pending == null || pending.isBlank()
                ? message
                : pending + "\n补充说明：" + message;
        List<String> missing = missingElements(resolvedMessage);
        if (missing.isEmpty()) {
            repository.reset(sessionId);
            return new ClarifyDecision(false, false, List.of(), List.of(), 0, resolvedMessage);
        }
        int attempts = repository.current(sessionId);
        if (attempts >= MAX_ATTEMPTS) {
            repository.reset(sessionId);
            return new ClarifyDecision(false, true, questions(missing), missing, attempts, resolvedMessage);
        }
        repository.savePending(sessionId, resolvedMessage);
        int attempt = repository.current(sessionId);
        return new ClarifyDecision(true, false, questions(missing), missing, attempt, resolvedMessage);
    }

    /**
     * 纯规则识别：只有包含改动意图的请求才进入澄清，普通问答不受影响。
     */
    public static List<String> missingElements(String message) {
        String text = message == null ? "" : message;
        if (!hasIntent(text)) {
            return List.of();
        }
        List<String> missing = new ArrayList<>();
        if (!VERSION.matcher(text).find()) {
            missing.add("version");
        }
        if (TARGET_KEYWORDS.stream().noneMatch(text::contains)) {
            missing.add("target");
        }
        return missing;
    }

    private static boolean hasIntent(String text) {
        return INTENT_KEYWORDS.stream().anyMatch(text::contains);
    }

    private static List<String> questions(List<String> missing) {
        List<String> questions = new ArrayList<>();
        for (String element : missing) {
            if ("version".equals(element)) {
                questions.add("请确认目标 API 版本（1.0 还是 2.0）？");
            } else if ("target".equals(element)) {
                questions.add("请说明要改动的界面或模块（如对话、背包、战斗）？");
            }
        }
        return questions;
    }
}
