package com.dimension.codeassistant.gateway;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.dimension.codeassistant.memory.UserMemoryRepository;
import com.dimension.codeassistant.memory.UserMemorySettingsRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password="
})
@AutoConfigureMockMvc
class MemoryControllerIT {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserMemoryRepository memoryRepository;

    @Autowired
    private UserMemorySettingsRepository settingsRepository;

    @BeforeEach
    void reset() {
        memoryRepository.deleteAll();
        settingsRepository.deleteAll();
    }

    @Test
    void settings_and_manual_crud_http_contract() throws Exception {
        mockMvc.perform(get("/api/memory/settings").param("userId", "u1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.autoEnabled").value(true));

        mockMvc.perform(patch("/api/memory/settings")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("userId", "u1", "autoEnabled", false))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.autoEnabled").value(false));

        MvcResult created = mockMvc.perform(post("/api/memory/items")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("userId", "u1", "category", "PREFERENCE",
                                "name", "回复语言", "content", "中文"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.source").value("MANUAL"))
                .andExpect(jsonPath("$.createdAt").exists())
                .andReturn();
        String memoryId = objectMapper.readTree(created.getResponse().getContentAsString())
                .get("memoryId").asText();

        mockMvc.perform(get("/api/memory/items").param("userId", "u1")
                        .param("category", "PREFERENCE").param("keyword", "中文"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].memoryId").value(memoryId));

        mockMvc.perform(patch("/api/memory/items/{memoryId}", memoryId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("userId", "u1", "category", "CONVENTION",
                                "name", "交流约定", "content", "简洁中文"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.category").value("CONVENTION"))
                .andExpect(jsonPath("$.source").value("MANUAL"));

        mockMvc.perform(delete("/api/memory/items/{memoryId}", memoryId).param("userId", "u1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deleted").value(true));
    }

    @Test
    void http_rejects_invalid_conflicting_and_foreign_items() throws Exception {
        mockMvc.perform(post("/api/memory/items")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("userId", "u1", "category", "FACT",
                                "name", " ", "content", "内容"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason", containsString("名称")));

        mockMvc.perform(post("/api/memory/items")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("userId", "u1", "category", "UNKNOWN",
                                "name", "名称", "content", "内容"))))
                .andExpect(status().isBadRequest());

        String body = json(Map.of("userId", "u1", "category", "FACT", "name", "同名", "content", "内容"));
        MvcResult created = mockMvc.perform(post("/api/memory/items")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andReturn();
        String memoryId = objectMapper.readTree(created.getResponse().getContentAsString())
                .get("memoryId").asText();

        mockMvc.perform(post("/api/memory/items").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("MEMORY_CONFLICT"));

        mockMvc.perform(patch("/api/memory/items/{memoryId}", memoryId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("userId", "u2", "category", "FACT",
                                "name", "同名", "content", "越权"))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("MEMORY_NOT_FOUND"));

        mockMvc.perform(delete("/api/memory/items/{memoryId}", memoryId).param("userId", "u2"))
                .andExpect(status().isNotFound());
    }

    private String json(Object value) throws Exception {
        return objectMapper.writeValueAsString(value);
    }
}
