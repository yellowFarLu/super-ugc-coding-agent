package com.dimension.codeassistant.gateway;

import java.util.Map;

import com.dimension.codeassistant.observability.ExecutionTrace;
import com.dimension.codeassistant.observability.TraceQueryService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端执行回放：按会话返回真实执行路径与工具调用链。
 */
@RestController
@RequestMapping("/admin/traces")
public class TraceController {

    private final TraceQueryService traceQueryService;

    public TraceController(TraceQueryService traceQueryService) {
        this.traceQueryService = traceQueryService;
    }

    @GetMapping("/{sessionId}")
    public ResponseEntity<?> trace(@PathVariable String sessionId) {
        ExecutionTrace trace = traceQueryService.query(sessionId);
        if (trace.steps().isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("error", "TRACE_NOT_FOUND", "sessionId", sessionId));
        }
        return ResponseEntity.ok(trace);
    }
}
