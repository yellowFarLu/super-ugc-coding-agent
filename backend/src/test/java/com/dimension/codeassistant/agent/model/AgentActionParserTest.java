package com.dimension.codeassistant.agent.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.dimension.codeassistant.agent.tool.ToolSchema;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class AgentActionParserTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final AgentActionParser parser = new AgentActionParser(objectMapper);

    @Test
    void ask_user_becomes_clarification_action() {
        List<AgentAction> actions = parser.parse(message(
                toolCall("ask_user", "{\"question\":\"需要支持哪些平台？\"}")), List.of());

        assertThat(actions).singleElement().satisfies(action -> {
            assertThat(action.type()).isEqualTo(AgentAction.Type.ASK_USER);
            assertThat(action.toolName()).isEqualTo("ask_user");
            assertThat(action.content()).isEqualTo("需要支持哪些平台？");
            assertThat(action.arguments().path("question").asText()).isEqualTo("需要支持哪些平台？");
        });
    }

    @Test
    void multiple_knowledge_searches_preserve_order_and_arguments() {
        List<AgentAction> actions = parser.parse(message(
                toolCall("knowledge_search", "{\"query\":\"注册变量\",\"version\":\"2.0\"}"),
                toolCall("knowledge_search", "{\"query\":\"创建图片\",\"version\":\"2.0\",\"topK\":3}")),
                List.of(knowledgeSchema()));

        assertThat(actions).extracting(AgentAction::type, AgentAction::toolName)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(AgentAction.Type.KNOWLEDGE_SEARCH, "knowledge_search"),
                        org.assertj.core.groups.Tuple.tuple(AgentAction.Type.KNOWLEDGE_SEARCH, "knowledge_search"));
        assertThat(actions).extracting(action -> action.arguments().path("query").asText())
                .containsExactly("注册变量", "创建图片");
        assertThat(actions.get(1).arguments().path("topK").asInt()).isEqualTo(3);
    }

    @Test
    void present_product_document_preserves_document_arguments() {
        List<AgentAction> actions = parser.parse(message(toolCall("present_product_document",
                "{\"markdown\":\"# 需求文档\",\"sources\":[],\"assumptions\":[\"待确认\"]}")), List.of());

        assertThat(actions).singleElement().satisfies(action -> {
            assertThat(action.type()).isEqualTo(AgentAction.Type.PRESENT_PRODUCT_DOCUMENT);
            assertThat(action.toolName()).isEqualTo("present_product_document");
            assertThat(action.arguments().path("markdown").asText()).isEqualTo("# 需求文档");
            assertThat(action.arguments().path("assumptions").path(0).asText()).isEqualTo("待确认");
        });
    }

    @Test
    void registered_business_function_becomes_tool_call() {
        List<AgentAction> actions = parser.parse(message(
                toolCall("apply_patch", "{\"patch\":\"*** Begin Patch\"}")), List.of(patchSchema()));

        assertThat(actions).singleElement().satisfies(action -> {
            assertThat(action.type()).isEqualTo(AgentAction.Type.TOOL_CALL);
            assertThat(action.toolName()).isEqualTo("apply_patch");
            assertThat(action.arguments().path("patch").asText()).isEqualTo("*** Begin Patch");
            assertThat(action.content()).isNull();
        });
    }

    @Test
    void final_response_tool_is_no_longer_supported() {
        ObjectNode message = message(toolCall("final_response", "{\"content\":\"已完成\"}"));

        assertThatThrownBy(() -> parser.parse(message, List.of(patchSchema())))
                .isInstanceOf(AgentActionParser.ParseException.class)
                .hasMessageContaining("Unknown agent action");
    }

    @Test
    void plain_text_message_is_final_response() {
        ObjectNode message = objectMapper.createObjectNode().put("content", "普通文本回答");

        List<AgentAction> actions = parser.parse(message, List.of(patchSchema()));

        assertThat(actions).singleElement().satisfies(action -> {
            assertThat(action.type()).isEqualTo(AgentAction.Type.FINAL_RESPONSE);
            assertThat(action.toolName()).isNull();
            assertThat(action.arguments()).isNull();
            assertThat(action.content()).isEqualTo("普通文本回答");
        });
    }

    @Test
    void unknown_action_is_rejected() {
        ObjectNode message = message(toolCall("unknown_action", "{\"value\":1}"));

        assertThatThrownBy(() -> parser.parse(message, List.of(patchSchema())))
                .isInstanceOf(AgentActionParser.ParseException.class);
    }

    @Test
    void malformed_arguments_json_is_rejected() {
        ObjectNode message = message(toolCall("apply_patch", "{not-json"));

        assertThatThrownBy(() -> parser.parse(message, List.of(patchSchema())))
                .isInstanceOf(AgentActionParser.ParseException.class);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  ", "{}"})
    void empty_arguments_are_rejected(String arguments) {
        ObjectNode message = message(toolCall("apply_patch", arguments));

        assertThatThrownBy(() -> parser.parse(message, List.of(patchSchema())))
                .isInstanceOf(AgentActionParser.ParseException.class);
    }

    private ObjectNode message(ObjectNode... toolCalls) {
        ObjectNode message = objectMapper.createObjectNode();
        ArrayNode calls = message.putArray("tool_calls");
        for (ObjectNode toolCall : toolCalls) {
            calls.add(toolCall);
        }
        return message;
    }

    private ObjectNode toolCall(String name, String arguments) {
        ObjectNode call = objectMapper.createObjectNode();
        call.put("type", "function");
        ObjectNode function = call.putObject("function");
        function.put("name", name);
        function.put("arguments", arguments);
        return call;
    }

    private ToolSchema knowledgeSchema() {
        JsonNode schema = objectMapper.createObjectNode()
                .put("type", "object")
                .put("additionalProperties", false);
        return new ToolSchema("knowledge_search", "业务知识检索", schema);
    }

    private ToolSchema patchSchema() {
        ObjectNode schema = objectMapper.createObjectNode()
                .put("type", "object")
                .put("additionalProperties", false);
        schema.putObject("properties").putObject("patch").put("type", "string");
        schema.putArray("required").add("patch");
        return new ToolSchema("apply_patch", "应用补丁", schema);
    }
}
