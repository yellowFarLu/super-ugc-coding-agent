package com.dimension.codeassistant.gateway;

import java.util.List;
import java.util.Map;

import com.dimension.codeassistant.context.EditorBridgeException;
import com.dimension.codeassistant.snapshot.OptimisticLockException;
import com.dimension.codeassistant.snapshot.Snapshot;
import com.dimension.codeassistant.snapshot.SnapshotService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 版本列表、相邻 diff 与回滚入口。回滚本身是非破坏式的（由 SnapshotService 保证）。
 */
@RestController
@RequestMapping("/assistant")
public class SnapshotController {

    private final SnapshotService snapshotService;

    public SnapshotController(SnapshotService snapshotService) {
        this.snapshotService = snapshotService;
    }

    @GetMapping("/snapshots")
    public List<Snapshot> list(@RequestParam String projectId) {
        return snapshotService.list(projectId);
    }

    @GetMapping("/snapshots/diff")
    public Map<String, String> diff(@RequestParam String from, @RequestParam String to) {
        return Map.of("diff", snapshotService.diff(from, to));
    }

    @PostMapping("/rollback")
    public ResponseEntity<?> rollback(@RequestBody RollbackRequest request) {
        if (request == null || request.snapshotId() == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "INVALID_REQUEST"));
        }
        try {
            return ResponseEntity.ok(snapshotService.rollback(request.snapshotId()));
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("error", "SNAPSHOT_NOT_FOUND", "reason", ex.getMessage()));
        } catch (OptimisticLockException ex) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", "VERSION_CONFLICT", "reason", ex.getMessage()));
        } catch (EditorBridgeException ex) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", ex.code(), "reason", ex.getMessage()));
        }
    }

    @PostMapping("/commit")
    public ResponseEntity<?> commit(@RequestBody CommitRequest request) {
        if (request == null || request.projectId() == null || request.projectId().isBlank()
                || request.sessionId() == null || request.sessionId().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "INVALID_REQUEST"));
        }
        try {
            return ResponseEntity.ok(snapshotService.commitCurrent(request.projectId(), request.sessionId()));
        } catch (OptimisticLockException ex) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(Map.of("error", "VERSION_CONFLICT", "reason", ex.getMessage()));
        } catch (EditorBridgeException ex) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", ex.code(), "reason", ex.getMessage()));
        }
    }

    public record CommitRequest(String projectId, String sessionId) {
    }

    public record RollbackRequest(String snapshotId) {
    }
}
