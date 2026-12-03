package com.dimension.codeassistant.agent.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.dimension.codeassistant.taskplan.CheckpointStore;
import com.dimension.codeassistant.taskplan.TaskState;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password="
})
class ProductDocumentServiceTest {

    private static final String TASK = "doc-task";
    private static final String SESSION = "doc-session";
    private static final String USER = "doc-user";

    @Autowired
    private ProductDocumentService documentService;

    @Autowired
    private AgentTaskStore taskStore;

    @Autowired
    private CheckpointStore checkpointStore;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @BeforeEach
    void reset() {
        for (String table : List.of("agent_handoff_node", "agent_handoff_data_ref", "agent_handoff_abandoned_path",
                "agent_handoff", "task_checkpoint", "agent_task_event", "agent_task_document",
                "agent_task", "agent_session_lock")) {
            jdbcTemplate.update("DELETE FROM " + table);
        }
        taskStore.create(TASK, SESSION, USER, "CHAT", "生成产品文档");
    }

    @Test
    void present_keeps_ten_sections_real_sources_and_assumptions_and_versions_by_hash() {
        knowledgeResults("doc-1", "doc-2");

        ProductDocument first = documentService.present(TASK, markdown("标题"), List.of(
                new DocumentSource("doc-1", "api.pdf", 2, 3, "变量注册"),
                new DocumentSource("doc-2", "event.pdf", 2, 4, "事件绑定")), List.of("待确认假设：事件命名沿用旧规则"));

        assertThat(first.version()).isEqualTo(1);
        assertThat(first.sources()).extracting(DocumentSource::docId).containsExactly("doc-1", "doc-2");
        assertThat(first.assumptions()).contains("待确认假设：事件命名沿用旧规则");
        assertThat(first.contentHash()).isNotBlank();
        assertThat(first.confirmedAt()).isNull();
        for (String section : requiredSections()) {
            assertThat(first.markdown()).contains(section);
        }
        assertThat(currentVersion()).isEqualTo(1);

        ProductDocument repeated = documentService.present(TASK, markdown("标题"), List.of(
                new DocumentSource("doc-1", "api.pdf", 2, 3, "变量注册"),
                new DocumentSource("doc-2", "event.pdf", 2, 4, "事件绑定")), List.of("待确认假设：事件命名沿用旧规则"));

        assertThat(repeated.version()).isEqualTo(1);
        assertThat(documentCount()).isEqualTo(1);

        ProductDocument revised = documentService.present(TASK, markdown("新标题"), List.of(
                new DocumentSource("doc-1", "api.pdf", 2, 3, "变量注册")), List.of());

        assertThat(revised.version()).isEqualTo(2);
        assertThat(revised.contentHash()).isNotEqualTo(first.contentHash());
        assertThat(documentCount()).isEqualTo(2);
        assertThat(currentVersion()).isEqualTo(2);
    }

    @Test
    void present_rejects_document_without_required_sections() {
        knowledgeResults();

        assertThatThrownBy(() -> documentService.present(TASK, "# 只有标题\n没有章节", List.of(), List.of()))
                .isInstanceOf(ProductDocumentService.IncompleteDocumentException.class)
                .hasMessageContaining("需求背景");

        assertThat(documentCount()).isZero();
        assertThat(currentVersion()).isNull();
    }

    @Test
    void unverified_sources_and_zero_or_failed_retrieval_are_explicitly_labeled() {
        knowledgeResults("doc-1");

        ProductDocument partial = documentService.present(TASK, markdown("部分"), List.of(
                new DocumentSource("doc-1", "api.pdf", 2, 3, "变量注册"),
                new DocumentSource("doc-999", "fake.pdf", 2, 1, "伪造来源")), List.of());

        assertThat(partial.sources()).extracting(DocumentSource::docId).containsExactly("doc-1");
        assertThat(partial.assumptions()).anySatisfy(assumption ->
                assertThat(assumption).contains("doc-999").contains("待确认假设"));

        ProductDocument uncited = documentService.present(TASK, markdown("未引用"), List.of(), List.of());

        assertThat(uncited.sources()).isEmpty();
        assertThat(uncited.assumptions()).anySatisfy(assumption ->
                assertThat(assumption).contains("未引用任何已验证来源"));
        assertThat(uncited.assumptions()).noneSatisfy(assumption ->
                assertThat(assumption).contains("0 篇"));

        jdbcTemplate.update("DELETE FROM task_checkpoint WHERE task_id = ?", TASK);
        ProductDocument empty = documentService.present(TASK, markdown("零篇"), List.of(), List.of());

        assertThat(empty.sources()).isEmpty();
        assertThat(empty.assumptions()).anySatisfy(assumption -> assertThat(assumption).contains("0 篇"));
        assertThat(empty.markdown()).contains("未返回任何");

        jdbcTemplate.update("DELETE FROM task_checkpoint WHERE task_id = ?", TASK);
        degradedKnowledgeResults();
        ProductDocument failed = documentService.present(TASK, markdown("检索失败"), List.of(), List.of());

        assertThat(failed.assumptions()).anySatisfy(assumption ->
                assertThat(assumption).contains("检索失败").contains("KNOWLEDGE_DEGRADED"));
    }

    @Test
    void sources_are_rebuilt_from_real_tool_results_not_model_fields() {
        knowledgeResults("doc-1");

        ProductDocument document = documentService.present(TASK, markdown("重建来源"), List.of(
                new DocumentSource("doc-1", "forged.pdf", 9, 9, "伪造片段")), List.of());

        assertThat(document.sources()).singleElement().satisfies(source -> {
            assertThat(source.docId()).isEqualTo("doc-1");
            assertThat(source.filename()).isEqualTo("doc-1.pdf");
            assertThat(source.snippet()).isEqualTo("片段");
            assertThat(source.versionNo()).isEqualTo(2);
            assertThat(source.pageNo()).isEqualTo(1);
        });
    }

    @Test
    void non_knowledge_tool_failure_does_not_add_retrieval_failure_note() {
        ObjectNode root = objectMapper.createObjectNode();
        ArrayNode results = root.putArray("toolResults");
        ObjectNode knowledge = results.addObject();
        knowledge.put("status", "OK");
        ObjectNode knowledgeData = knowledge.putObject("structuredData");
        knowledgeData.put("confidence", "HIGH");
        knowledgeData.putArray("sources").addObject().put("docId", "doc-1").put("filename", "doc-1.pdf")
                .put("versionNo", 2).put("pageNo", 1).put("snippet", "片段");
        ObjectNode toolFailure = results.addObject();
        toolFailure.put("status", "FAILED");
        toolFailure.put("errorCode", "TOOL_FAILED");
        toolFailure.putObject("structuredData").put("tool", "apply_patch");
        checkpointStore.save(TASK, 1, TaskState.RUNNING, root.toString());

        ProductDocument document = documentService.present(TASK, markdown("非知识失败"), List.of(
                new DocumentSource("doc-1", "forged.pdf", 9, 9, "伪造片段")), List.of());

        assertThat(document.assumptions()).noneSatisfy(assumption ->
                assertThat(assumption).contains("检索失败"));
        assertThat(document.sources()).extracting(DocumentSource::docId).containsExactly("doc-1");
    }

    @Test
    void confirmation_is_owned_versioned_and_idempotent() {
        knowledgeResults("doc-1");
        ProductDocument v1 = documentService.present(TASK, markdown("一"), List.of(
                new DocumentSource("doc-1", "api.pdf", 2, 3, "变量注册")), List.of());
        ProductDocument v2 = documentService.present(TASK, markdown("二"), List.of(
                new DocumentSource("doc-1", "api.pdf", 2, 3, "变量注册")), List.of());
        assertThat(v2.version()).isEqualTo(2);

        assertThatThrownBy(() -> documentService.confirm(TASK, SESSION, v1.version()))
                .isInstanceOf(ProductDocumentService.DocumentVersionConflictException.class);
        assertThatThrownBy(() -> documentService.confirm(TASK, "other-session", v2.version()))
                .isInstanceOf(ProductDocumentService.TaskNotOwnedException.class);
        assertThat(agentTaskStep()).isZero();

        ProductDocument confirmed = documentService.confirm(TASK, SESSION, v2.version());
        assertThat(confirmed.confirmedBy()).isEqualTo(USER);
        assertThat(confirmed.confirmedAt()).isNotNull();
        assertThat(agentTaskStep()).isZero();

        Instant firstConfirmedAt = confirmed.confirmedAt();
        ProductDocument repeated = documentService.confirm(TASK, SESSION, v2.version());
        assertThat(repeated.confirmedAt()).isEqualTo(firstConfirmedAt);
        assertThat(agentTaskStep()).isZero();

        documentService.invalidate(TASK);
        assertThatThrownBy(() -> documentService.requireConfirmed(TASK, v2.version()))
                .isInstanceOf(ProductDocumentService.DocumentNotConfirmedException.class);
        ProductDocument reconfirmed = documentService.confirm(TASK, SESSION, v2.version());
        assertThat(reconfirmed.confirmedAt()).isAfterOrEqualTo(firstConfirmedAt);

        documentService.present(TASK, markdown("三"), List.of(
                new DocumentSource("doc-1", "api.pdf", 2, 3, "变量注册")), List.of());
        assertThatThrownBy(() -> documentService.requireConfirmed(TASK, v2.version()))
                .isInstanceOf(ProductDocumentService.DocumentNotConfirmedException.class);
        assertThatThrownBy(() -> documentService.confirm(TASK, SESSION, v2.version()))
                .isInstanceOf(ProductDocumentService.DocumentVersionConflictException.class);
    }

    @Test
    void require_confirmed_rejects_missing_and_unconfirmed_documents() {
        assertThatThrownBy(() -> documentService.requireConfirmed(TASK, 1))
                .isInstanceOf(ProductDocumentService.DocumentNotConfirmedException.class);

        knowledgeResults("doc-1");
        ProductDocument document = documentService.present(TASK, markdown("未确认"), List.of(
                new DocumentSource("doc-1", "api.pdf", 2, 3, "变量注册")), List.of());

        assertThatThrownBy(() -> documentService.requireConfirmed(TASK, document.version()))
                .isInstanceOf(ProductDocumentService.DocumentNotConfirmedException.class)
                .hasMessageContaining(ProductDocumentService.DOCUMENT_CONFIRMATION_REQUIRED);
    }

    private void knowledgeResults(String... docIds) {
        ObjectNode root = objectMapper.createObjectNode();
        ArrayNode results = root.putArray("toolResults");
        ObjectNode result = results.addObject();
        result.put("status", "OK");
        ArrayNode sources = result.putObject("structuredData").putArray("sources");
        for (String docId : docIds) {
            ObjectNode source = sources.addObject();
            source.put("docId", docId);
            source.put("filename", docId + ".pdf");
            source.put("versionNo", 2);
            source.put("pageNo", 1);
            source.put("snippet", "片段");
        }
        checkpointStore.save(TASK, 1, TaskState.RUNNING, root.toString());
    }

    private void degradedKnowledgeResults() {
        ObjectNode root = objectMapper.createObjectNode();
        ArrayNode results = root.putArray("toolResults");
        ObjectNode result = results.addObject();
        result.put("status", "FAILED");
        result.put("errorCode", "KNOWLEDGE_DEGRADED");
        result.putObject("structuredData").put("confidence", "DEGRADED");
        checkpointStore.save(TASK, 1, TaskState.RUNNING, root.toString());
    }

    private Integer currentVersion() {
        return jdbcTemplate.queryForObject(
                "SELECT current_document_version FROM agent_task WHERE task_id = ?", Integer.class, TASK);
    }

    private int documentCount() {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM agent_task_document WHERE task_id = ?", Integer.class, TASK);
        return count == null ? 0 : count;
    }

    private int agentTaskStep() {
        return jdbcTemplate.queryForObject(
                "SELECT current_step FROM agent_task WHERE task_id = ?", Integer.class, TASK);
    }

    private static List<String> requiredSections() {
        return List.of("需求背景", "原始需求", "功能范围", "API", "历史背景",
                "边界条件", "实施步骤", "验收标准", "来源", "假设");
    }

    private static String markdown(String title) {
        return """
                # 需求产品文档：%s
                ## 1. 需求背景与目标
                背景说明。
                ## 2. 用户原始需求与澄清结论
                原始需求说明。
                ## 3. 功能范围与非目标
                范围说明。
                ## 4. 关键代码、API、平台版本和使用约束
                API 说明。
                ## 5. 历史背景与可复用方案
                历史说明。
                ## 6. 交互、数据和边界条件
                边界说明。
                ## 7. 实施步骤与影响范围
                步骤说明。
                ## 8. 验收标准
                验收说明。
                ## 9. wiki-Agent 来源列表
                来源说明。
                ## 10. 未验证假设、检索失败或缺失信息
                假设说明。
                """.formatted(title);
    }
}
