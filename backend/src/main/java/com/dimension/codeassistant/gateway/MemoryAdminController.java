package com.dimension.codeassistant.gateway;

import java.util.Map;

import com.dimension.codeassistant.memory.MemoryPolicy;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 记忆合规开关只读查询：跨会话/跨工程能力未获批时，页面必须显示禁用状态。
 */
@RestController
@RequestMapping("/admin/memory")
public class MemoryAdminController {

    private final MemoryPolicy memoryPolicy;

    public MemoryAdminController(MemoryPolicy memoryPolicy) {
        this.memoryPolicy = memoryPolicy;
    }

    @GetMapping("/policy")
    public Map<String, Object> policy() {
        boolean crossSession = memoryPolicy.crossSessionEnabled();
        boolean crossProject = memoryPolicy.crossProjectEnabled();
        return Map.of(
                "crossSessionEnabled", crossSession,
                "crossProjectEnabled", crossProject,
                "crossSessionState", crossSession ? "ENABLED" : "DISABLED",
                "crossProjectState", crossProject ? "ENABLED" : "DISABLED",
                "note", "跨会话/跨工程记忆默认关闭，需合规审批后由服务端配置显式开启");
    }
}
