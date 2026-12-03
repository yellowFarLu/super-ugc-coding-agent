package com.dimension.codeassistant.agent.model;

import com.dimension.codeassistant.agent.tool.ToolSchema;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

public class AgentActionParser {

    private final ObjectMapper objectMapper;

    public AgentActionParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public List<AgentAction> parse(JsonNode message, List<ToolSchema> tools) {
        if (message == null || !message.isObject()) {
            throw new ParseException("Model message must be an object");
        }
        JsonNode toolCalls = message.path("tool_calls");
        if (toolCalls.isArray() && toolCalls.size() > 0) {
            Set<String> businessTools = tools == null ? Set.of() : tools.stream()
                    .map(ToolSchema::name)
                    .collect(Collectors.toSet());
            List<AgentAction> actions = new ArrayList<>();
            for (JsonNode toolCall : toolCalls) {
                actions.add(parseToolCall(toolCall, businessTools));
            }
            return List.copyOf(actions);
        }
        if ((toolCalls.isMissingNode() || toolCalls.isNull() || toolCalls.isArray() && toolCalls.isEmpty())
                && message.path("content").isTextual()) {
            return List.of(new AgentAction(AgentAction.Type.FINAL_RESPONSE,
                    null, null, message.path("content").textValue()));
        }
        throw new ParseException("Model message contains neither tool calls nor text content");
    }

    private AgentAction parseToolCall(JsonNode toolCall, Set<String> businessTools) {
        if (!toolCall.isObject() || !"function".equals(toolCall.path("type").asText())
                || !toolCall.path("function").isObject()) {
            throw new ParseException("Only OpenAI function tool calls are supported");
        }
        JsonNode function = toolCall.path("function");
        if (!function.path("name").isTextual() || function.path("name").textValue().isBlank()) {
            throw new ParseException("Tool call function name is required");
        }
        String toolName = function.path("name").textValue();
        JsonNode arguments = readArguments(function.path("arguments"), toolName);
        return switch (toolName) {
            case "ask_user" -> new AgentAction(AgentAction.Type.ASK_USER, toolName, arguments,
                    requiredText(arguments, "question", toolName));
            case "knowledge_search" -> new AgentAction(AgentAction.Type.KNOWLEDGE_SEARCH,
                    toolName, arguments, null);
            case "present_product_document" -> {
                requiredText(arguments, "markdown", toolName);
                yield new AgentAction(AgentAction.Type.PRESENT_PRODUCT_DOCUMENT, toolName, arguments, null);
            }
            default -> {
                if (!businessTools.contains(toolName)) {
                    throw new ParseException("Unknown agent action: " + toolName);
                }
                yield new AgentAction(AgentAction.Type.TOOL_CALL, toolName, arguments, null);
            }
        };
    }

    private JsonNode readArguments(JsonNode argumentsNode, String toolName) {
        if (!argumentsNode.isTextual()) {
            throw new ParseException("Tool arguments must be a JSON string: " + toolName);
        }
        JsonNode arguments;
        try {
            arguments = objectMapper.reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(argumentsNode.textValue());
        } catch (Exception ex) {
            throw new ParseException("Tool arguments contain invalid JSON: " + toolName, ex);
        }
        if (arguments == null || !arguments.isObject() || arguments.isEmpty()) {
            throw new ParseException("Tool arguments must be a non-empty object: " + toolName);
        }
        return arguments;
    }

    private String requiredText(JsonNode arguments, String field, String toolName) {
        JsonNode value = arguments.path(field);
        if (!value.isTextual()) {
            throw new ParseException("Tool argument " + field + " must be text: " + toolName);
        }
        return value.textValue();
    }

    public static class ParseException extends IllegalArgumentException {

        private ParseException(String message) {
            super(message);
        }

        private ParseException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
