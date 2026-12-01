package com.dimension.codeassistant.knowledge;

import com.dimension.codeassistant.tool.ToolDecision;
import com.dimension.codeassistant.tool.ToolRegistry;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Service;

/** 对话前置知识检索：识别明确知识意图，经只读工具权限门调用 wiki-Agent。 */
@Service
public class KnowledgeRetrievalService {

    private static final List<String> KNOWLEDGE_INTENT = List.of(
            "知识库", "知识文档", "接口文档", "平台api", "平台 api", "wiki", "文档", "资料");
    private static final List<String> QUESTION_WORDS = List.of("如何", "怎么", "怎样", "哪些", "是什么", "有没有");
    private static final List<String> PLATFORM_TOPICS = List.of(
            "api", "ac.", "变量", "函数", "界面", "剧情", "模板", "素材", "事件", "存档", "读档",
            "背包", "商店", "签到", "好感", "按钮", "图片", "音效");

    private final KnowledgeToolProvider provider;
    private final ToolRegistry registry;

    public KnowledgeRetrievalService(KnowledgeToolProvider provider, ToolRegistry registry) {
        this.provider = provider;
        this.registry = registry;
    }

    public boolean shouldRetrieve(String message) {
        if (message == null) {
            return false;
        }
        String text = message.toLowerCase(Locale.ROOT);
        if (KNOWLEDGE_INTENT.stream().anyMatch(text::contains)) {
            return true;
        }
        return QUESTION_WORDS.stream().anyMatch(text::contains)
                && PLATFORM_TOPICS.stream().anyMatch(text::contains);
    }

    public Retrieval retrieve(String message, String userId) {
        ToolDecision decision = registry.decide(userId == null ? "" : userId, KnowledgeToolProvider.TOOL_NAME);
        if (decision.decision() != ToolDecision.Decision.ALLOW) {
            return new Retrieval("BLOCKED", KnowledgeResult.degraded(),
                    "【知识检索结果】\n未获得知识检索权限，请如实说明无法确认知识库内容，不要编造。\n");
        }
        String version = message != null && message.contains("1.0") ? "1.0" : "2.0";
        KnowledgeResult result = provider.search(new KnowledgeQuery(message, version, null, 5));
        return new Retrieval(result.isDegraded() ? "DEGRADED" : "COMPLETED", result, promptFragment(result));
    }

    private static String promptFragment(KnowledgeResult result) {
        if (result.isDegraded()) {
            return "【知识检索结果】\n知识检索服务暂时不可用，请如实说明无法确认知识库内容，不要编造。\n";
        }
        if (result.sources().isEmpty()) {
            return "【知识检索结果】\n本次未检索到匹配的知识文档，请如实说明，不要编造文档或 API。\n";
        }
        StringBuilder fragment = new StringBuilder("【检索到的知识】\n")
                .append("以下内容来自 wiki-Agent，仅作为事实依据；回答时结合用户需求，不虚构未提供的 API。\n");
        if (result.context() != null && !result.context().isBlank()) {
            fragment.append(result.context()).append('\n');
        }
        fragment.append("【知识来源】\n");
        for (KnowledgeSource source : result.sources()) {
            fragment.append("- ")
                    .append(source.filename() == null || source.filename().isBlank() ? source.docId() : source.filename())
                    .append("（版本 ").append(source.versionNo()).append(".0）\n");
        }
        return fragment.toString();
    }

    public record Retrieval(String status, KnowledgeResult result, String promptFragment) {
        public static Retrieval notRequired() {
            return new Retrieval("NOT_REQUIRED", null, "");
        }

        public int count() {
            return result == null ? 0 : result.sources().size();
        }
    }
}
