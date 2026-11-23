package com.dimension.codeassistant.template;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;

/**
 * 个人模板：从内置模板另存或直接创建，编辑后版本号递增；装配时按归属/公开可见性解析。
 */
@Service
public class PersonalTemplateService {

    private final PersonalTemplateRepository repository;
    private final TemplateRegistry registry;

    public PersonalTemplateService(PersonalTemplateRepository repository, TemplateRegistry registry) {
        this.repository = repository;
        this.registry = registry;
    }

    public PersonalTemplate create(String userId, CreateCommand command) {
        requireText(userId, "userId");
        TemplateDefinition base = null;
        if (command.baseTemplateId() != null && !command.baseTemplateId().isBlank()) {
            base = registry.find(command.baseTemplateId())
                    .orElseThrow(() -> new IllegalArgumentException(
                            "unknown base template: " + command.baseTemplateId()));
        }

        String name = firstNonBlank(command.name(),
                base == null ? null : base.name() + " 副本", "未命名模板");
        String description = firstNonBlank(command.description(),
                base == null ? "" : base.description(), "");
        String targetFile = firstNonBlank(command.targetFile(),
                base == null ? null : base.targetFile(), "script.lua");
        String body = command.body() != null && !command.body().isBlank()
                ? command.body()
                : (base == null ? "" : base.body());
        List<TemplateParamSchema> params = command.params() != null
                ? command.params()
                : (base == null ? List.of() : base.params());
        List<VariableDeclaration> variables = command.declaredVariables() != null
                ? command.declaredVariables()
                : (base == null ? List.of() : base.declaredVariables());

        TemplateDefinition definition = new TemplateDefinition(
                "personal-preview", name, description, targetFile, body, params, variables);
        validateRenderable(definition);

        PersonalTemplate template = new PersonalTemplate(
                newId(), userId, name, description, targetFile, body, params, variables,
                normalizeVisibility(command.visibility()), 1, null, null);
        repository.insert(template);
        return repository.find(template.id()).orElse(template);
    }

    public PersonalTemplate update(String id, String userId, UpdateCommand command) {
        requireText(userId, "userId");
        PersonalTemplate current = repository.find(id)
                .filter(template -> template.ownerUserId().equals(userId))
                .orElseThrow(() -> new IllegalArgumentException("personal template not found or not owned: " + id));
        String name = firstNonBlank(command.name(), current.name(), current.name());
        String description = command.description() == null ? current.description() : command.description();
        String body = command.body() != null && !command.body().isBlank() ? command.body() : current.body();
        String visibility = command.visibility() == null
                ? current.visibility() : normalizeVisibility(command.visibility());

        TemplateDefinition definition = new TemplateDefinition(
                id, name, description, current.targetFile(), body,
                current.params(), current.declaredVariables());
        validateRenderable(definition);

        if (!repository.update(id, userId, name, description, body, visibility)) {
            throw new IllegalArgumentException("personal template not found or not owned: " + id);
        }
        return repository.find(id)
                .orElseThrow(() -> new IllegalArgumentException("personal template not found: " + id));
    }

    public List<PersonalTemplate> listVisible(String userId) {
        requireText(userId, "userId");
        return repository.listVisible(userId);
    }

    /**
     * 装配解析：内置模板未命中时，按本人或公开可见的个人模板解析。
     */
    public Optional<TemplateDefinition> resolveForAssembly(String templateId, String userId) {
        if (userId == null || userId.isBlank()) {
            return Optional.empty();
        }
        return repository.find(templateId)
                .filter(template -> template.visibleTo(userId))
                .map(PersonalTemplate::toDefinition);
    }

    private void validateRenderable(TemplateDefinition definition) {
        if (definition.body() == null || definition.body().isBlank()) {
            throw new IllegalArgumentException("template body must not be blank");
        }
        Map<String, String> probe = new LinkedHashMap<>();
        for (TemplateParamSchema param : definition.params()) {
            probe.put(param.name(), sampleValue(param));
        }
        try {
            definition.render(probe);
        } catch (IllegalStateException ex) {
            throw new IllegalArgumentException("模板存在未声明的占位符，请补齐参数声明");
        }
    }

    private String sampleValue(TemplateParamSchema param) {
        if (param.defaultValue() != null && !param.defaultValue().isBlank()) {
            return param.defaultValue();
        }
        return switch (param.type()) {
            case NUMBER -> "1";
            case BOOLEAN -> "true";
            case VARIABLE -> "sampleVar";
            case STRING -> "sample";
        };
    }

    private String normalizeVisibility(String visibility) {
        String value = visibility == null ? "" : visibility.trim().toUpperCase();
        return PersonalTemplate.VISIBILITY_PUBLIC.equals(value)
                ? PersonalTemplate.VISIBILITY_PUBLIC
                : PersonalTemplate.VISIBILITY_PRIVATE;
    }

    static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }

    private static String newId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    public record CreateCommand(
            String baseTemplateId,
            String name,
            String description,
            String targetFile,
            String body,
            List<TemplateParamSchema> params,
            List<VariableDeclaration> declaredVariables,
            String visibility) {
    }

    public record UpdateCommand(String name, String description, String body, String visibility) {
    }
}
