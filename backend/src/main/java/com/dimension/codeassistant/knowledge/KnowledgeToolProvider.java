package com.dimension.codeassistant.knowledge;

import com.dimension.codeassistant.tool.ToolDefinition;
import com.dimension.codeassistant.tool.ToolPermission;
import com.dimension.codeassistant.tool.ToolRegistry;
import jakarta.annotation.PostConstruct;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Task 2：把 wiki-Agent 知识检索暴露为助手的只读工具 {@code knowledge_search}。
 * <p>
 * - 在 {@link ToolRegistry} 注册为 {@code READ}（默认放行，走 deny>ask>allow 权限门）。
 * - 声明 OpenAI 兼容 function-calling schema，供编排层作为工具提供给模型。
 * - 实际调用委托 {@link RestKnowledgeClient}，失败降级为 DEGRADED，不阻断 Agent。
 * <p>
 * 绝不暴露 ingest/delete/冲突裁决等危险操作（仅管理端 REST）。
 * <p>
 * Task 3 增强：{@code version} 必填（缺失抛 {@link KnowledgeValidationException}，不降级）；
 * 在客户端对返回来源做版本过滤 + 精确签名优先重排（wiki-Agent 暂无 api_signature 列，
 * 以 snippet 大小写不敏感包含 query 作为精确命中判据；version 字符串 "2.0"→2、"1.0"→1）。
 */
@Component
public class KnowledgeToolProvider {

    public static final String TOOL_NAME = "knowledge_search";

    private static final String SCHEMA = """
            {"type":"function","function":{"name":"knowledge_search","description":\
            "检索次元平台知识库（API/玩法模板/设计规范/示例代码），返回片段与来源。只读。",\
            "parameters":{"type":"object","properties":{\
            "query":{"type":"string","description":"自然语言查询，如'如何注册变量'"},\
            "version":{"type":"string","description":"平台版本，1.0 或 2.0"},\
            "domain":{"type":"string","description":"业务域过滤，如 dimension"},\
            "topK":{"type":"integer","description":"返回片段数量上限"}},\
            "additionalProperties":false,"required":["query","version"]}}}""";

    private final RestKnowledgeClient client;
    private final ToolRegistry registry;

    public KnowledgeToolProvider(RestKnowledgeClient client, ToolRegistry registry) {
        this.client = client;
        this.registry = registry;
    }

    @PostConstruct
    void register() {
        registry.register(ToolDefinition.of(TOOL_NAME, ToolPermission.READ));
    }

    public String toolName() {
        return TOOL_NAME;
    }

    public String parameterSchema() {
        return SCHEMA;
    }

    public KnowledgeResult search(KnowledgeQuery query) {
        int version = requireVersion(query);
        KnowledgeResult raw = client.search(query);
        if (raw.isDegraded()) {
            return raw;
        }
        List<KnowledgeSource> filtered = filterAndRerank(raw.sources(), query.query(), version);
        if (filtered.isEmpty()) {
            return new KnowledgeResult(List.of(), raw.context(), raw.conflict(), KnowledgeResult.LOW);
        }
        return new KnowledgeResult(filtered, raw.context(), raw.conflict(), raw.confidence());
    }

    /**
     * 版本必填：null/空白/无法解析主版本号都抛校验异常（不降级，强制调用方修正入参）。
     * "2.0"→2、"1.0"→1、"2"→2。
     */
    private static int requireVersion(KnowledgeQuery query) {
        if (query == null || query.version() == null || query.version().isBlank()) {
            throw new KnowledgeValidationException("knowledge_search requires non-blank version");
        }
        String major = query.version().trim();
        int dot = major.indexOf('.');
        if (dot >= 0) {
            major = major.substring(0, dot).trim();
        }
        if (major.isEmpty()) {
            throw new KnowledgeValidationException("knowledge_search version unparseable: " + query.version());
        }
        try {
            return Integer.parseInt(major);
        } catch (NumberFormatException ex) {
            throw new KnowledgeValidationException("knowledge_search version unparseable: " + query.version());
        }
    }

    /**
     * 先按版本过滤（只保留 versionNo == 请求主版本），再把 snippet 大小写不敏感包含 query 的
     * 精确命中来源提到前面（稳定排序，其余保持原序）。
     */
    private static List<KnowledgeSource> filterAndRerank(
            List<KnowledgeSource> sources, String query, int version) {
        String needle = query == null ? "" : query.toLowerCase();
        List<KnowledgeSource> matched = new ArrayList<>();
        List<KnowledgeSource> rest = new ArrayList<>();
        for (KnowledgeSource s : sources) {
            if (s.versionNo() != version) {
                continue;
            }
            boolean exact = !needle.isEmpty()
                    && s.snippet() != null
                    && s.snippet().toLowerCase().contains(needle);
            (exact ? matched : rest).add(s);
        }
        List<KnowledgeSource> result = new ArrayList<>(matched.size() + rest.size());
        result.addAll(matched);
        result.addAll(rest);
        return result;
    }
}
