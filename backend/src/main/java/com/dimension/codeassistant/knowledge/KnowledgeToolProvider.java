package com.dimension.codeassistant.knowledge;

import com.dimension.codeassistant.tool.ToolDefinition;
import com.dimension.codeassistant.tool.ToolPermission;
import com.dimension.codeassistant.tool.ToolRegistry;
import jakarta.annotation.PostConstruct;
import org.springframework.stereotype.Component;

/**
 * Task 2：把 wiki-Agent 知识检索暴露为助手的只读工具 {@code knowledge_search}。
 * <p>
 * - 在 {@link ToolRegistry} 注册为 {@code READ}（默认放行，走 deny>ask>allow 权限门）。
 * - 声明 OpenAI 兼容 function-calling schema，供编排层作为工具提供给模型。
 * - 实际调用委托 {@link RestKnowledgeClient}，失败降级为 DEGRADED，不阻断 Agent。
 * <p>
 * 绝不暴露 ingest/delete/冲突裁决等危险操作（仅管理端 REST）。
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
            "required":["query","version"]}}}""";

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
        return client.search(query);
    }
}
