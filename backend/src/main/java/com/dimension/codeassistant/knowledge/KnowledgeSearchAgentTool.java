package com.dimension.codeassistant.knowledge;

import com.dimension.codeassistant.agent.tool.AgentTool;
import com.dimension.codeassistant.agent.tool.ToolCommand;
import com.dimension.codeassistant.agent.tool.ToolExecutionContext;
import com.dimension.codeassistant.agent.tool.ToolResult;
import com.dimension.codeassistant.tool.ToolPermission;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import org.springframework.stereotype.Component;

@Component
public class KnowledgeSearchAgentTool implements AgentTool {

    private static final String DESCRIPTION =
            "检索次元平台知识库（API/玩法模板/设计规范/示例代码），返回片段与来源。只读。";

    private final KnowledgeToolProvider provider;
    private final ObjectMapper objectMapper;
    private final JsonNode inputSchema;

    public KnowledgeSearchAgentTool(KnowledgeToolProvider provider, ObjectMapper objectMapper) {
        this.provider = provider;
        this.objectMapper = objectMapper;
        try {
            this.inputSchema = objectMapper.readTree(provider.parameterSchema())
                    .path("function").path("parameters");
        } catch (Exception ex) {
            throw new IllegalStateException("Cannot parse knowledge_search input schema", ex);
        }
    }

    @Override
    public String name() {
        return provider.toolName();
    }

    @Override
    public String description() {
        return DESCRIPTION;
    }

    @Override
    public ToolPermission permission() {
        return ToolPermission.READ;
    }

    @Override
    public JsonNode inputSchema() {
        return inputSchema;
    }

    /**
     * RestKnowledgeClient enforces its own HTTP request timeout and restores interrupt status
     * when cancellation interrupts the blocking request.
     */
    @Override
    public Duration timeout() {
        return Duration.ofSeconds(30);
    }

    @Override
    public ToolResult execute(ToolCommand command, ToolExecutionContext context) {
        JsonNode arguments = command.arguments();
        KnowledgeResult result = provider.search(new KnowledgeQuery(
                text(arguments, "query"),
                text(arguments, "version"),
                text(arguments, "domain"),
                arguments.path("topK").isNumber() ? arguments.path("topK").asInt() : null));
        JsonNode structuredData = objectMapper.valueToTree(result);
        if (result.isDegraded()) {
            return new ToolResult(ToolResult.Status.FAILED, result.context(), structuredData,
                    "KNOWLEDGE_DEGRADED");
        }
        return new ToolResult(ToolResult.Status.OK, result.context(), structuredData, null);
    }

    private static String text(JsonNode arguments, String field) {
        JsonNode value = arguments.path(field);
        return value.isMissingNode() || value.isNull() ? null : value.asText();
    }
}
