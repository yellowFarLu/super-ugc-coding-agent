package com.dimension.codeassistant.gateway;

import java.util.List;
import java.util.Map;

import com.dimension.codeassistant.memory.MemoryCategory;
import com.dimension.codeassistant.memory.UserMemory;
import com.dimension.codeassistant.memory.UserMemoryService;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/memory")
public class MemoryController {

    private final UserMemoryService memoryService;

    public MemoryController(UserMemoryService memoryService) {
        this.memoryService = memoryService;
    }

    @GetMapping("/settings")
    public ResponseEntity<?> settings(@RequestParam String userId) {
        try {
            return ResponseEntity.ok(memoryService.settings(userId));
        } catch (IllegalArgumentException ex) {
            return badRequest(ex);
        }
    }

    @PatchMapping("/settings")
    public ResponseEntity<?> updateSettings(@RequestBody SettingsRequest request) {
        if (request == null || request.autoEnabled() == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "INVALID_REQUEST", "reason", "自动记忆设置不能为空"));
        }
        try {
            return ResponseEntity.ok(memoryService.setAutoEnabled(request.userId(), request.autoEnabled()));
        } catch (IllegalArgumentException ex) {
            return badRequest(ex);
        }
    }

    @GetMapping("/items")
    public ResponseEntity<?> list(@RequestParam String userId,
                                  @RequestParam(required = false) String category,
                                  @RequestParam(required = false) String keyword) {
        try {
            List<UserMemory> result = memoryService.list(userId, parseCategory(category), keyword);
            return ResponseEntity.ok(result);
        } catch (IllegalArgumentException ex) {
            return badRequest(ex);
        }
    }

    @PostMapping("/items")
    public ResponseEntity<?> create(@RequestBody ItemRequest request) {
        if (request == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "INVALID_REQUEST"));
        }
        try {
            return ResponseEntity.ok(memoryService.create(request.userId(), parseCategory(request.category()),
                    request.name(), request.content()));
        } catch (DuplicateKeyException ex) {
            return conflict();
        } catch (IllegalArgumentException ex) {
            return badRequest(ex);
        }
    }

    @PatchMapping("/items/{memoryId}")
    public ResponseEntity<?> update(@PathVariable String memoryId, @RequestBody ItemRequest request) {
        if (request == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "INVALID_REQUEST"));
        }
        try {
            return ResponseEntity.ok(memoryService.update(memoryId, request.userId(),
                    parseCategory(request.category()), request.name(), request.content()));
        } catch (UserMemoryService.MemoryNotFoundException ex) {
            return notFound(ex);
        } catch (DuplicateKeyException ex) {
            return conflict();
        } catch (IllegalArgumentException ex) {
            return badRequest(ex);
        }
    }

    @DeleteMapping("/items/{memoryId}")
    public ResponseEntity<?> delete(@PathVariable String memoryId, @RequestParam String userId) {
        try {
            memoryService.delete(memoryId, userId);
            return ResponseEntity.ok(Map.of("deleted", true));
        } catch (UserMemoryService.MemoryNotFoundException ex) {
            return notFound(ex);
        } catch (IllegalArgumentException ex) {
            return badRequest(ex);
        }
    }

    private MemoryCategory parseCategory(String category) {
        if (category == null || category.isBlank()) {
            return null;
        }
        try {
            return MemoryCategory.valueOf(category);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("记忆分类非法");
        }
    }

    private ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException ex) {
        return ResponseEntity.badRequest().body(Map.of("error", "INVALID_MEMORY", "reason", ex.getMessage()));
    }

    private ResponseEntity<Map<String, String>> notFound(Exception ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(Map.of("error", "MEMORY_NOT_FOUND", "reason", ex.getMessage()));
    }

    private ResponseEntity<Map<String, String>> conflict() {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(Map.of("error", "MEMORY_CONFLICT", "reason", "同分类下已存在同名记忆"));
    }

    public record SettingsRequest(String userId, Boolean autoEnabled) {
    }

    public record ItemRequest(String userId, String category, String name, String content) {
    }
}
