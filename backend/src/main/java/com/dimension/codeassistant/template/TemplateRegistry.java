package com.dimension.codeassistant.template;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 模板注册表：启动时从 classpath 加载 catalog.json，未知模板返回 empty。
 */
@Component
public class TemplateRegistry {

    private static final String CATALOG_RESOURCE = "/templates/catalog.json";

    private final Map<String, TemplateDefinition> templates;

    @Autowired
    public TemplateRegistry(ObjectMapper objectMapper) {
        this(loadClasspath(objectMapper));
    }

    TemplateRegistry(List<TemplateDefinition> definitions) {
        Map<String, TemplateDefinition> map = new LinkedHashMap<>();
        for (TemplateDefinition definition : definitions) {
            if (map.put(definition.id(), definition) != null) {
                throw new IllegalStateException("duplicate template id: " + definition.id());
            }
        }
        this.templates = Collections.unmodifiableMap(map);
    }

    /**
     * 从 JSON 文本构造注册表，供测试与自定义目录使用。
     */
    public static TemplateRegistry fromJson(String json, ObjectMapper objectMapper) {
        try {
            Catalog catalog = objectMapper.readValue(json, Catalog.class);
            return new TemplateRegistry(catalog.templates());
        } catch (IOException ex) {
            throw new UncheckedIOException("cannot parse template catalog", ex);
        }
    }

    public List<TemplateDefinition> list() {
        return List.copyOf(templates.values());
    }

    public Optional<TemplateDefinition> find(String id) {
        return Optional.ofNullable(templates.get(id));
    }

    private static List<TemplateDefinition> loadClasspath(ObjectMapper objectMapper) {
        try (InputStream input = TemplateRegistry.class.getResourceAsStream(CATALOG_RESOURCE)) {
            if (input == null) {
                throw new IllegalStateException("template catalog not found: " + CATALOG_RESOURCE);
            }
            return objectMapper.readValue(input, Catalog.class).templates();
        } catch (IOException ex) {
            throw new UncheckedIOException("cannot load template catalog", ex);
        }
    }

    private record Catalog(List<TemplateDefinition> templates) {
        private Catalog {
            templates = templates == null ? List.of() : List.copyOf(templates);
        }
    }
}
