package com.dimension.codeassistant.apply;

import java.util.ArrayList;
import java.util.List;

import com.dimension.codeassistant.apply.model.ApplyPatchRequest;
import com.dimension.codeassistant.apply.model.ApplyPatchResult;
import com.dimension.codeassistant.apply.model.CodePatch;
import com.dimension.codeassistant.context.EditorBridge;
import com.dimension.codeassistant.context.ProjectContext;
import com.dimension.codeassistant.context.ProjectContextService;
import com.dimension.codeassistant.context.model.Position;
import com.dimension.codeassistant.context.model.VariableSpec;
import com.dimension.codeassistant.observability.TraceContext;
import com.dimension.codeassistant.snapshot.Snapshot;
import com.dimension.codeassistant.snapshot.SnapshotDraft;
import com.dimension.codeassistant.snapshot.SnapshotService;
import com.dimension.codeassistant.tool.ToolDecision;
import com.dimension.codeassistant.tool.ToolDefinition;
import com.dimension.codeassistant.tool.ToolPermission;
import com.dimension.codeassistant.tool.ToolRegistry;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 写链路：权限门 → 冲突检测 → 插入/替换 → 注册变量 → 快照 → ApplyRecord。
 * 任一步失败都会撤销已执行的写入，并留下 FAILED 记录；检测到冲突时不产生任何写入与记录。
 */
@Service
public class ApplyPatchTool {

    public static final String TOOL_NAME = "apply_patch";

    private static final Logger log = LoggerFactory.getLogger(ApplyPatchTool.class);

    private final ToolRegistry toolRegistry;
    private final ProjectContextService projectContextService;
    private final ConflictDetector conflictDetector;
    private final EditorBridge editorBridge;
    private final SnapshotService snapshotService;
    private final ApplyRecordRepository applyRecordRepository;
    private final ObjectMapper objectMapper;
    private final String projectId;

    public ApplyPatchTool(ToolRegistry toolRegistry,
                          ProjectContextService projectContextService,
                          ConflictDetector conflictDetector,
                          EditorBridge editorBridge,
                          SnapshotService snapshotService,
                          ApplyRecordRepository applyRecordRepository,
                          ObjectMapper objectMapper,
                          @Value("${assistant.project-id:default-project}") String projectId) {
        this.toolRegistry = toolRegistry;
        this.projectContextService = projectContextService;
        this.conflictDetector = conflictDetector;
        this.editorBridge = editorBridge;
        this.snapshotService = snapshotService;
        this.applyRecordRepository = applyRecordRepository;
        this.objectMapper = objectMapper;
        this.projectId = projectId;
    }

    @PostConstruct
    void registerTool() {
        toolRegistry.register(ToolDefinition.of(TOOL_NAME, ToolPermission.WRITE));
    }

    public ApplyPatchResult apply(ApplyPatchRequest request) {
        if (request == null || request.patch() == null) {
            throw new IllegalArgumentException("apply patch request and patch are required");
        }
        CodePatch patch = request.patch();

        ToolDecision decision = toolRegistry.decide(request.userId(), TOOL_NAME);
        if (decision.decision() == ToolDecision.Decision.DENY) {
            throw new PermissionDeniedException(decision.reason());
        }
        if (decision.decision() == ToolDecision.Decision.ASK && !request.confirmed()) {
            throw new ConfirmationRequiredException(decision.reason());
        }

        ProjectContext context = projectContextService.assemble(request.sessionId());
        ConflictReport report = conflictDetector.detect(patch, context);
        if (report.blocked()) {
            throw new ConflictException(report);
        }

        String beforeCode = editorBridge.getDocument();
        boolean documentWritten = false;
        List<String> registeredVariables = new ArrayList<>();
        try {
            if (patch.oldCode() == null || patch.oldCode().isEmpty()) {
                editorBridge.insertAt(patch.start(), patch.newCode());
            } else {
                editorBridge.replaceRange(patch.start(), patch.end(), patch.newCode());
            }
            documentWritten = true;

            for (VariableSpec spec : patch.declaredVariables()) {
                editorBridge.registerVariable(spec);
                registeredVariables.add(spec.name());
            }

            String afterCode = editorBridge.getDocument();
            Snapshot snapshot = snapshotService.create(new SnapshotDraft(
                    projectId,
                    beforeCode,
                    afterCode,
                    variablesJson(patch.declaredVariables()),
                    "[]",
                    request.sessionId(),
                    TraceContext.traceId(),
                    null,
                    null));

            String applyRecordId = applyRecordRepository.insert(
                    request.userId(), request.sessionId(), request.turnId(), projectId,
                    patch.targetFile(), "APPLIED", null, snapshot.snapshotId());
            return new ApplyPatchResult(true, snapshot.snapshotId(), applyRecordId, List.of());
        } catch (RuntimeException ex) {
            compensate(documentWritten, beforeCode, registeredVariables);
            applyRecordRepository.insert(
                    request.userId(), request.sessionId(), request.turnId(), projectId,
                    patch.targetFile(), "FAILED", errorJson(ex), null);
            throw ex;
        }
    }

    private void compensate(boolean documentWritten, String beforeCode, List<String> registeredVariables) {
        for (String name : registeredVariables) {
            try {
                editorBridge.unregisterVariable(name);
            } catch (RuntimeException ex) {
                log.warn("failed to unregister variable {} during compensation", name, ex);
            }
        }
        if (documentWritten) {
            try {
                String current = editorBridge.getDocument();
                editorBridge.replaceRange(new Position(0, 0), endPosition(current), beforeCode);
            } catch (RuntimeException ex) {
                log.error("failed to restore document during compensation", ex);
            }
        }
    }

    private String variablesJson(List<VariableSpec> variables) {
        try {
            return objectMapper.writeValueAsString(variables);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("cannot serialize declared variables", ex);
        }
    }

    private String errorJson(RuntimeException ex) {
        return "{\"error\":\"" + ex.getClass().getSimpleName() + "\",\"message\":"
                + escape(ex.getMessage()) + "}";
    }

    private String escape(String value) {
        if (value == null) {
            return "null";
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            return "\"\"";
        }
    }

    private Position endPosition(String code) {
        String[] lines = code.split("\n", -1);
        return new Position(lines.length - 1, lines[lines.length - 1].length());
    }
}
