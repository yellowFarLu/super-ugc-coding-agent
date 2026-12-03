package com.dimension.codeassistant.snapshot;

import java.util.List;
import java.util.UUID;

import com.dimension.codeassistant.apply.PatchDiffer;
import com.dimension.codeassistant.context.EditorBridge;
import com.dimension.codeassistant.context.model.Position;
import com.dimension.codeassistant.observability.TraceContext;
import org.springframework.stereotype.Service;

/**
 * 快照服务：快照只增不改；回滚先记录当前状态为新快照，再恢复目标版本代码（非破坏式）。
 */
@Service
public class SnapshotService {

    private final SnapshotRepository repository;
    private final EditorBridge editorBridge;

    public SnapshotService(SnapshotRepository repository, EditorBridge editorBridge) {
        this.repository = repository;
        this.editorBridge = editorBridge;
    }

    public Snapshot create(SnapshotDraft draft) {
        long currentVersion = repository.currentVersion(draft.projectId());
        if (draft.expectedVersion() != null && draft.expectedVersion() != currentVersion) {
            throw new OptimisticLockException("expected version " + draft.expectedVersion()
                    + " but current is " + currentVersion + " for project " + draft.projectId());
        }
        Snapshot snapshot = new Snapshot(
                UUID.randomUUID().toString(),
                draft.projectId(),
                currentVersion + 1,
                draft.beforeCode(),
                draft.afterCode(),
                draft.variablesJson(),
                draft.assetsJson(),
                draft.sourceSessionId(),
                draft.traceId(),
                draft.revertedFrom(),
                java.time.Instant.now());
        repository.insert(snapshot);
        return snapshot;
    }

    public List<Snapshot> list(String projectId) {
        return repository.list(projectId);
    }

    public String diff(String snapshotIdA, String snapshotIdB) {
        Snapshot a = repository.get(snapshotIdA);
        Snapshot b = repository.get(snapshotIdB);
        return PatchDiffer.diff(a.afterCode(), b.afterCode());
    }

    public Snapshot commitCurrent(String projectId, String sessionId) {
        List<Snapshot> existing = list(projectId);
        Snapshot previous = existing.isEmpty() ? null : existing.get(existing.size() - 1);
        String currentCode = editorBridge.getDocument();
        return create(new SnapshotDraft(
                projectId,
                previous == null ? "" : previous.afterCode(),
                currentCode,
                previous == null ? null : previous.variablesJson(),
                previous == null ? null : previous.assetsJson(),
                sessionId,
                null,
                previous == null ? 0L : previous.version(),
                null));
    }

    public RollbackResult rollback(String snapshotId) {
        Snapshot target = repository.get(snapshotId);
        String currentCode = editorBridge.getDocument();

        Snapshot recorded = create(new SnapshotDraft(
                target.projectId(),
                currentCode,
                target.beforeCode(),
                target.variablesJson(),
                target.assetsJson(),
                TraceContext.sessionId(),
                TraceContext.traceId(),
                null,
                target.snapshotId()));

        editorBridge.replaceRange(new Position(0, 0), endPosition(currentCode), target.beforeCode());
        return new RollbackResult(recorded.snapshotId(), recorded.version(), true);
    }

    private Position endPosition(String code) {
        String[] lines = code.split("\n", -1);
        return new Position(lines.length - 1, lines[lines.length - 1].length());
    }

    public record RollbackResult(String snapshotId, long version, boolean applied) {
    }
}
