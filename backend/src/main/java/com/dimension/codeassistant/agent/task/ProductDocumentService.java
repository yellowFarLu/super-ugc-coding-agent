package com.dimension.codeassistant.agent.task;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.dimension.codeassistant.taskplan.CheckpointStore;
import com.dimension.codeassistant.taskplan.TaskCheckpoint;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 产品文档生命周期：按实质内容哈希递增版本，保存真实检索来源与待确认假设，并作为副作用工具的服务端确认门。
 */
@Service
public class ProductDocumentService {

    public static final String DOCUMENT_CONFIRMATION_REQUIRED = "DOCUMENT_CONFIRMATION_REQUIRED";

    private static final List<List<String>> REQUIRED_SECTIONS = List.of(
            List.of("需求背景", "背景与目标"),
            List.of("原始需求", "澄清结论"),
            List.of("功能范围", "非目标"),
            List.of("关键代码", "API", "平台版本"),
            List.of("历史背景", "可复用方案"),
            List.of("交互", "边界条件"),
            List.of("实施步骤", "影响范围"),
            List.of("验收标准"),
            List.of("来源"),
            List.of("假设", "检索失败", "缺失信息"));
    private static final TypeReference<List<DocumentSource>> SOURCES_TYPE = new TypeReference<>() {
    };
    private static final TypeReference<List<String>> ASSUMPTIONS_TYPE = new TypeReference<>() {
    };
    private static final String DOCUMENT_COLUMNS = """
            task_id, document_version, markdown, sources_json, assumptions_json,
            content_hash, confirmed_by, confirmed_at, created_at
            """;

    private final AgentTaskStore taskStore;
    private final CheckpointStore checkpointStore;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public ProductDocumentService(AgentTaskStore taskStore, CheckpointStore checkpointStore,
                                  JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.taskStore = taskStore;
        this.checkpointStore = checkpointStore;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    public ProductDocument present(String taskId, String markdown, List<DocumentSource> sources,
                                   List<String> assumptions) {
        if (markdown == null || markdown.isBlank()) {
            throw new IncompleteDocumentException("PRODUCT_DOCUMENT_INCOMPLETE: 文档内容不能为空");
        }
        List<String> missing = missingSections(markdown);
        if (!missing.isEmpty()) {
            throw new IncompleteDocumentException("PRODUCT_DOCUMENT_INCOMPLETE: 缺少章节 " + String.join("、", missing));
        }
        String sessionId = requireSession(taskId);
        return taskStore.withSessionLock(sessionId, () -> {
            Prepared prepared = prepare(taskId, markdown, sources, assumptions);
            ProductDocument latest = latestDocument(taskId);
            if (latest != null && latest.contentHash().equals(prepared.contentHash())) {
                return latest;
            }
            int version = (latest == null ? 0 : latest.version()) + 1;
            jdbcTemplate.update("""
                    INSERT INTO agent_task_document
                        (task_id, document_version, markdown, sources_json, assumptions_json, content_hash)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """, taskId, version, prepared.markdown(), writeJson(prepared.sources()),
                    writeJson(prepared.assumptions()), prepared.contentHash());
            jdbcTemplate.update("UPDATE agent_task SET current_document_version = ? WHERE task_id = ?",
                    version, taskId);
            return new ProductDocument(taskId, version, prepared.markdown(), prepared.sources(),
                    prepared.assumptions(), prepared.contentHash(), null, null, Instant.now());
        });
    }

    public ProductDocument confirm(String taskId, String sessionId, int version) {
        AgentTask owned = taskStore.getOwned(taskId, sessionId);
        if (owned == null) {
            throw new TaskNotOwnedException("任务不存在或不属于当前会话: " + taskId);
        }
        Integer ownedVersion = owned.currentDocumentVersion();
        if (ownedVersion == null || ownedVersion != version) {
            throw new DocumentVersionConflictException("DOCUMENT_VERSION_CONFLICT: 当前版本为 "
                    + ownedVersion + "，确认版本为 " + version);
        }
        ProductDocument[] confirmed = new ProductDocument[1];
        boolean[] conflict = new boolean[1];
        taskStore.withSessionLock(sessionId, () -> {
            AgentTask task = taskStore.getOwned(taskId, sessionId);
            Integer currentVersion = task == null ? null : task.currentDocumentVersion();
            ProductDocument document = currentVersion != null && currentVersion == version
                    ? findDocument(taskId, version) : null;
            if (task == null || document == null || currentVersion != version) {
                conflict[0] = true;
                return null;
            }
            if (document.confirmedBy() == null) {
                jdbcTemplate.update("""
                        UPDATE agent_task_document
                        SET confirmed_by = ?, confirmed_at = CURRENT_TIMESTAMP(6)
                        WHERE task_id = ? AND document_version = ?
                        """, task.userId(), taskId, version);
            }
            confirmed[0] = findDocument(taskId, version);
            return null;
        });
        if (conflict[0] || confirmed[0] == null) {
            throw new DocumentVersionConflictException("DOCUMENT_VERSION_CONFLICT: 文档版本已变更 " + version);
        }
        return confirmed[0];
    }

    public ProductDocument requireConfirmed(String taskId, int version) {
        List<Integer> versions = jdbcTemplate.queryForList(
                "SELECT current_document_version FROM agent_task WHERE task_id = ?", Integer.class, taskId);
        if (versions.isEmpty()) {
            throw new DocumentNotConfirmedException(DOCUMENT_CONFIRMATION_REQUIRED + ": 任务不存在 " + taskId);
        }
        Integer currentVersion = versions.get(0);
        if (currentVersion == null || currentVersion != version) {
            throw new DocumentNotConfirmedException(DOCUMENT_CONFIRMATION_REQUIRED
                    + ": 确认版本不是当前文档版本 " + version);
        }
        ProductDocument document = findDocument(taskId, version);
        if (document == null || document.confirmedBy() == null) {
            throw new DocumentNotConfirmedException(DOCUMENT_CONFIRMATION_REQUIRED
                    + ": 当前文档版本尚未确认 " + version);
        }
        return document;
    }

    public void invalidate(String taskId) {
        List<String> sessions = jdbcTemplate.queryForList(
                "SELECT session_id FROM agent_task WHERE task_id = ?", String.class, taskId);
        if (sessions.isEmpty()) {
            return;
        }
        taskStore.withSessionLock(sessions.get(0), () -> {
            Integer version = currentVersion(taskId);
            if (version != null) {
                jdbcTemplate.update("""
                        UPDATE agent_task_document
                        SET confirmed_by = NULL, confirmed_at = NULL
                        WHERE task_id = ? AND document_version = ?
                        """, taskId, version);
            }
            return null;
        });
    }

    public ProductDocument current(String taskId) {
        List<ProductDocument> rows = jdbcTemplate.query("""
                SELECT d.task_id, d.document_version, d.markdown, d.sources_json, d.assumptions_json,
                       d.content_hash, d.confirmed_by, d.confirmed_at, d.created_at
                FROM agent_task_document d
                JOIN agent_task t ON t.task_id = d.task_id
                WHERE d.task_id = ? AND d.document_version = t.current_document_version
                """, (rs, rowNum) -> mapDocument(rs), taskId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private Prepared prepare(String taskId, String markdown, List<DocumentSource> sources,
                             List<String> assumptions) {
        Map<String, DocumentSource> verified = verifiedSources(taskId);
        String retrievalFailure = retrievalFailure(taskId);
        List<DocumentSource> kept = new ArrayList<>();
        List<String> notes = new ArrayList<>(assumptions == null ? List.of() : assumptions);
        String body = markdown;
        for (DocumentSource source : sources == null ? List.<DocumentSource>of() : sources) {
            if (source == null) {
                continue;
            }
            DocumentSource real = source.docId() == null ? null : verified.get(source.docId());
            if (real != null) {
                kept.add(real);
            } else {
                notes.add("来源 " + source.docId()
                        + " 未在真实知识检索结果中找到，已转为待确认假设，不作为事实。");
            }
        }
        if (verified.isEmpty()) {
            notes.add("知识检索未返回任何可验证来源（0 篇），文档内容未经检索验证。");
            if (!body.contains("未返回任何")) {
                body = body + "\n\n> 知识检索未返回任何来源（0 篇），以上内容未经检索验证。\n";
            }
        } else if (kept.isEmpty()) {
            notes.add("模型未引用任何已验证来源，文档内容未经引用来源验证。");
            if (!body.contains("未引用任何已验证来源")) {
                body = body + "\n\n> 模型未引用任何已验证来源，以上内容未经引用来源验证。\n";
            }
        }
        if (retrievalFailure != null) {
            notes.add("知识检索失败（" + retrievalFailure + "），未能获得可验证来源，不得据此伪造事实。");
        }
        List<String> uniqueAssumptions = dedupe(notes);
        List<DocumentSource> uniqueSources = dedupeSources(kept);
        return new Prepared(body, uniqueSources, uniqueAssumptions,
                contentHash(body, uniqueSources, uniqueAssumptions));
    }

    private Map<String, DocumentSource> verifiedSources(String taskId) {
        Map<String, DocumentSource> sources = new LinkedHashMap<>();
        for (JsonNode result : toolResults(taskId)) {
            if (!"OK".equals(result.path("status").asText())) {
                continue;
            }
            for (JsonNode source : result.path("structuredData").path("sources")) {
                String docId = source.path("docId").asText(null);
                if (docId == null || docId.isBlank()) {
                    continue;
                }
                sources.putIfAbsent(docId, new DocumentSource(
                        docId,
                        source.path("filename").isTextual() ? source.path("filename").asText() : null,
                        source.path("versionNo").isNumber() ? source.path("versionNo").asInt() : null,
                        source.path("pageNo").isNumber() ? source.path("pageNo").asInt() : null,
                        source.path("snippet").isTextual() ? source.path("snippet").asText() : null));
            }
        }
        return sources;
    }

    private String retrievalFailure(String taskId) {
        for (JsonNode result : toolResults(taskId)) {
            JsonNode structured = result.path("structuredData");
            // 只认知识检索形状的结果（KnowledgeResult 含 confidence），避免把其他工具失败误报为检索失败。
            if (!structured.isObject() || !structured.has("confidence")) {
                continue;
            }
            boolean failed = !"OK".equals(result.path("status").asText());
            boolean degraded = "DEGRADED".equals(structured.path("confidence").asText());
            if (failed || degraded) {
                String code = result.path("errorCode").asText("");
                return code.isBlank() ? "KNOWLEDGE_DEGRADED" : code;
            }
        }
        return null;
    }

    private List<JsonNode> toolResults(String taskId) {
        TaskCheckpoint checkpoint = checkpointStore.resume(taskId).orElse(null);
        if (checkpoint == null) {
            return List.of();
        }
        try {
            JsonNode root = objectMapper.readTree(checkpoint.payloadJson());
            List<JsonNode> results = new ArrayList<>();
            root.path("toolResults").forEach(results::add);
            return results;
        } catch (Exception ex) {
            throw new IllegalStateException("任务检查点不可读，无法校验文档来源: " + taskId, ex);
        }
    }

    private List<String> missingSections(String markdown) {
        List<String> missing = new ArrayList<>();
        for (List<String> section : REQUIRED_SECTIONS) {
            if (section.stream().noneMatch(markdown::contains)) {
                missing.add(section.get(0));
            }
        }
        return missing;
    }

    private String contentHash(String markdown, List<DocumentSource> sources, List<String> assumptions) {
        StringBuilder material = new StringBuilder(markdown).append("\n--sources--\n");
        for (DocumentSource source : sources) {
            material.append(source.docId()).append('|').append(source.filename()).append('|')
                    .append(source.versionNo()).append('|').append(source.pageNo()).append('|')
                    .append(source.snippet()).append('\n');
        }
        material.append("--assumptions--\n").append(String.join("\n", assumptions));
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(material.toString().getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte value : digest) {
                hex.append(String.format("%02x", value));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private String requireSession(String taskId) {
        List<String> sessions = jdbcTemplate.queryForList(
                "SELECT session_id FROM agent_task WHERE task_id = ?", String.class, taskId);
        if (sessions.isEmpty()) {
            throw new IllegalArgumentException("unknown agent task: " + taskId);
        }
        return sessions.get(0);
    }

    private Integer currentVersion(String taskId) {
        List<Integer> versions = jdbcTemplate.queryForList(
                "SELECT current_document_version FROM agent_task WHERE task_id = ?", Integer.class, taskId);
        return versions.isEmpty() ? null : versions.get(0);
    }

    private ProductDocument latestDocument(String taskId) {
        List<ProductDocument> rows = jdbcTemplate.query("SELECT " + DOCUMENT_COLUMNS + """
                FROM agent_task_document WHERE task_id = ?
                ORDER BY document_version DESC LIMIT 1
                """, (rs, rowNum) -> mapDocument(rs), taskId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private ProductDocument findDocument(String taskId, int version) {
        List<ProductDocument> rows = jdbcTemplate.query("SELECT " + DOCUMENT_COLUMNS + """
                FROM agent_task_document WHERE task_id = ? AND document_version = ?
                """, (rs, rowNum) -> mapDocument(rs), taskId, version);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private ProductDocument mapDocument(ResultSet rs) throws SQLException {
        Timestamp confirmedAt = rs.getTimestamp("confirmed_at");
        return new ProductDocument(
                rs.getString("task_id"),
                rs.getInt("document_version"),
                rs.getString("markdown"),
                readJson(rs.getString("sources_json"), SOURCES_TYPE),
                readJson(rs.getString("assumptions_json"), ASSUMPTIONS_TYPE),
                rs.getString("content_hash"),
                rs.getString("confirmed_by"),
                confirmedAt == null ? null : confirmedAt.toInstant(),
                rs.getTimestamp("created_at").toInstant());
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception ex) {
            throw new IllegalStateException("cannot serialize product document JSON", ex);
        }
    }

    private <T> T readJson(String json, TypeReference<T> type) {
        try {
            return objectMapper.readValue(json == null ? "[]" : json, type);
        } catch (Exception ex) {
            throw new IllegalStateException("cannot parse product document JSON", ex);
        }
    }

    private static List<String> dedupe(List<String> values) {
        return List.copyOf(new LinkedHashSet<>(values));
    }

    private static List<DocumentSource> dedupeSources(List<DocumentSource> sources) {
        return List.copyOf(new LinkedHashSet<>(sources));
    }

    private record Prepared(String markdown, List<DocumentSource> sources, List<String> assumptions,
                            String contentHash) {
    }

    public static class IncompleteDocumentException extends IllegalArgumentException {
        public IncompleteDocumentException(String message) {
            super(message);
        }
    }

    public static class TaskNotOwnedException extends IllegalArgumentException {
        public TaskNotOwnedException(String message) {
            super(message);
        }
    }

    public static class DocumentVersionConflictException extends IllegalStateException {
        public DocumentVersionConflictException(String message) {
            super(message);
        }
    }

    public static class DocumentNotConfirmedException extends IllegalStateException {
        public DocumentNotConfirmedException(String message) {
            super(message);
        }
    }
}
