package com.dimension.codeassistant.template;

import java.time.Instant;
import java.util.List;

/**
 * 个人模板：归属于某个用户，带可见范围与版本号。编辑后 version 递增。
 */
public record PersonalTemplate(
        String id,
        String ownerUserId,
        String name,
        String description,
        String targetFile,
        String body,
        List<TemplateParamSchema> params,
        List<VariableDeclaration> declaredVariables,
        String visibility,
        int version,
        Instant createdAt,
        Instant updatedAt) {

    public static final String VISIBILITY_PRIVATE = "PRIVATE";
    public static final String VISIBILITY_PUBLIC = "PUBLIC";

    public PersonalTemplate {
        params = List.copyOf(params == null ? List.of() : params);
        declaredVariables = List.copyOf(declaredVariables == null ? List.of() : declaredVariables);
    }

    public boolean visibleTo(String userId) {
        return ownerUserId.equals(userId) || VISIBILITY_PUBLIC.equals(visibility);
    }

    public TemplateDefinition toDefinition() {
        return new TemplateDefinition(id, name, description, targetFile, body, params, declaredVariables);
    }
}
