package com.dimension.codeassistant.template;

import com.dimension.codeassistant.apply.ApplyPatchTool;
import com.dimension.codeassistant.apply.model.ApplyPatchRequest;
import com.dimension.codeassistant.apply.model.ApplyPatchResult;
import com.dimension.codeassistant.apply.model.CodePatch;
import com.dimension.codeassistant.context.EditorBridge;
import com.dimension.codeassistant.context.model.Position;
import org.springframework.stereotype.Service;

/**
 * 模板装配：参数校验 → 渲染 → 构造 patch → 走 apply 写链路（确认、冲突、快照、ApplyRecord 全部复用）。
 */
@Service
public class TemplateAssembler {

    private final TemplateRegistry registry;
    private final ApplyPatchTool applyPatchTool;
    private final EditorBridge editorBridge;
    private final PersonalTemplateService personalTemplateService;

    public TemplateAssembler(TemplateRegistry registry, ApplyPatchTool applyPatchTool, EditorBridge editorBridge,
                             PersonalTemplateService personalTemplateService) {
        this.registry = registry;
        this.applyPatchTool = applyPatchTool;
        this.editorBridge = editorBridge;
        this.personalTemplateService = personalTemplateService;
    }

    public AssembleResult assemble(AssembleRequest request) {
        TemplateDefinition definition = registry.find(request.templateId())
                .or(() -> personalTemplateService.resolveForAssembly(request.templateId(), request.userId()))
                .orElseThrow(() -> new IllegalArgumentException("unknown template: " + request.templateId()));
        TemplateValidation validation = definition.validate(request.params());
        if (!validation.valid()) {
            throw new TemplateParamException(validation.missing(), validation.invalid());
        }

        String rendered = definition.render(validation.resolved());
        Position start = endPosition(editorBridge.getDocument());
        CodePatch patch = new CodePatch(
                definition.targetFile(),
                start,
                start,
                "",
                rendered,
                definition.variables(validation.resolved()),
                java.util.List.of());

        ApplyPatchResult applied = applyPatchTool.apply(new ApplyPatchRequest(
                request.userId(),
                request.sessionId(),
                request.turnId(),
                patch,
                request.confirmed()));

        return new AssembleResult(
                definition.id(),
                applied.applied(),
                validation.warnings(),
                applied.snapshotId(),
                applied.applyRecordId(),
                rendered);
    }

    private Position endPosition(String code) {
        String[] lines = code.split("\n", -1);
        return new Position(lines.length - 1, lines[lines.length - 1].length());
    }
}
