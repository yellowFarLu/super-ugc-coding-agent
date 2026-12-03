package com.dimension.codeassistant.gateway;

import com.dimension.codeassistant.context.EditorBridge;
import com.dimension.codeassistant.context.EditorBridgeException;
import com.dimension.codeassistant.context.model.CursorContext;
import com.dimension.codeassistant.context.model.InsertResult;
import com.dimension.codeassistant.context.model.Position;
import com.dimension.codeassistant.orchestration.EditorActionService;
import com.dimension.codeassistant.orchestration.ModelUnavailableException;
import com.dimension.codeassistant.runtime.RunSnapshotStore;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Map;

/**
 * 编辑器选区动作入口：分析 / 优化 / 纠错。作用于当前选中代码，无选区则作用于当前文档全文。
 */
@RestController
public class EditorActionController {

    private final EditorActionService editorActionService;
    private final EditorBridge editorBridge;
    private final SseStreams sseStreams;
    private final RunSnapshotStore runSnapshotStore;

    public EditorActionController(EditorActionService editorActionService, EditorBridge editorBridge,
                                  SseStreams sseStreams, RunSnapshotStore runSnapshotStore) {
        this.editorActionService = editorActionService;
        this.editorBridge = editorBridge;
        this.sseStreams = sseStreams;
        this.runSnapshotStore = runSnapshotStore;
    }

    public record EditorActionRequest(@NotBlank String sessionId, String scope) {
    }

    public record EditorActionResponse(String content) {
    }

    @PostMapping("/api/editor/analyze")
    public ResponseEntity<EditorActionResponse> analyze(@Valid @RequestBody EditorActionRequest request) {
        return ResponseEntity.ok(new EditorActionResponse(editorActionService.analyze(request.sessionId(), request.scope())));
    }

    @PostMapping("/api/editor/optimize")
    public ResponseEntity<EditorActionResponse> optimize(@Valid @RequestBody EditorActionRequest request) {
        return ResponseEntity.ok(new EditorActionResponse(editorActionService.optimize(request.sessionId(), request.scope())));
    }

    @PostMapping("/api/editor/correct")
    public ResponseEntity<EditorActionResponse> correct(@Valid @RequestBody EditorActionRequest request) {
        return ResponseEntity.ok(new EditorActionResponse(editorActionService.correct(request.sessionId(), request.scope())));
    }

    /** 流式版本：meta → delta* → done / error。 */
    @PostMapping(value = "/api/editor/analyze/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter analyzeStream(@Valid @RequestBody EditorActionRequest request) {
        return sseStreams.start(sender ->
                editorActionService.stream(request.sessionId(), request.scope(), "analyze", sender));
    }

    @PostMapping(value = "/api/editor/optimize/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter optimizeStream(@Valid @RequestBody EditorActionRequest request) {
        return sseStreams.start(sender ->
                editorActionService.stream(request.sessionId(), request.scope(), "optimize", sender));
    }

    @PostMapping(value = "/api/editor/correct/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter correctStream(@Valid @RequestBody EditorActionRequest request) {
        return sseStreams.start(sender ->
                editorActionService.stream(request.sessionId(), request.scope(), "correct", sender));
    }

    public record InsertRequest(@NotBlank String code, Boolean replaceFailedRun) {
    }

    public record InsertResponse(boolean inserted, boolean replaced, Integer line, Integer character, String error) {
    }

    /**
     * 把聊天回复中的代码块写入编辑器：默认插入当前光标处；
     * replaceFailedRun 为 true 且「上次运行失败 + 文档仍与那次运行的代码一致」时，整段替换那次运行的代码，
     * 避免修复代码追加在问题代码后面导致重复。
     */
    @PostMapping("/api/editor/insert")
    public ResponseEntity<InsertResponse> insert(@Valid @RequestBody InsertRequest request) {
        try {
            String document = editorBridge.getDocument();
            CursorContext cursor = editorBridge.getCursorContext();
            Position raw = cursor != null && cursor.position() != null ? cursor.position() : new Position(0, 0);
            Position position = clampToDocument(document, raw);
            boolean replaced = Boolean.TRUE.equals(request.replaceFailedRun()) && shouldReplaceLastRun(document);
            InsertResult result = replaced
                    ? editorBridge.replaceRange(new Position(0, 0), endPosition(document), request.code())
                    : editorBridge.insertAt(position, request.code());
            Position newPosition = result.newPosition();
            return ResponseEntity.ok(new InsertResponse(
                    result.applied(),
                    replaced,
                    newPosition == null ? null : newPosition.line(),
                    newPosition == null ? null : newPosition.character(),
                    null));
        } catch (EditorBridgeException ex) {
            return ResponseEntity.ok(new InsertResponse(false, false, null, null, ex.getMessage()));
        }
    }

    /** 仅当上次运行失败、且编辑器内容仍与那次运行的代码一致时才替换，文档已改动则退回插入光标处。 */
    private boolean shouldReplaceLastRun(String document) {
        RunSnapshotStore.Snapshot snapshot = runSnapshotStore.get();
        return snapshot != null && !snapshot.ok() && normalize(document).equals(normalize(snapshot.code()));
    }

    private static String normalize(String code) {
        return code == null ? "" : code.replace("\r\n", "\n").strip();
    }

    private static Position endPosition(String code) {
        String[] lines = code.split("\n", -1);
        return new Position(lines.length - 1, lines[lines.length - 1].length());
    }

    /** 光标可能来自旧文件（行号已越界），插入前收敛到当前文档范围内。 */
    private static Position clampToDocument(String document, Position position) {
        String[] lines = (document == null ? "" : document).split("\n", -1);
        int line = Math.max(0, Math.min(position.line(), lines.length - 1));
        int character = Math.max(0, Math.min(position.character(), lines[line].length()));
        return new Position(line, character);
    }

    public record ScopeRequest(String scope) {
    }

    @GetMapping("/api/editor/scope")
    public ResponseEntity<Map<String, String>> getScope() {
        return ResponseEntity.ok(Map.of("scope", editorActionService.getScope()));
    }

    @PutMapping("/api/editor/scope")
    public ResponseEntity<Map<String, String>> setScope(@RequestBody ScopeRequest request) {
        editorActionService.setScope(request.scope());
        return ResponseEntity.ok(Map.of("scope", editorActionService.getScope()));
    }

    @ExceptionHandler(ModelUnavailableException.class)
    public ResponseEntity<Map<String, String>> handleModelUnavailable(ModelUnavailableException ex) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of("error", ex.errorCode()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> handleIllegalArgument(IllegalArgumentException ex) {
        return ResponseEntity.badRequest().body(Map.of("error", "INVALID_REQUEST", "message", ex.getMessage()));
    }
}
