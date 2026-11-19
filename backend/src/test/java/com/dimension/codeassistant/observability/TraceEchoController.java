package com.dimension.codeassistant.observability;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 测试专用回显端点：验证 filter 在请求线程内正确绑定 trace/session。
 */
@RestController
class TraceEchoController {

    @GetMapping("/_test/trace-echo")
    Map<String, String> echo() {
        Map<String, String> body = new LinkedHashMap<>();
        body.put("traceId", TraceContext.traceId());
        body.put("sessionId", TraceContext.sessionId());
        return body;
    }
}
