package com.dimension.codeassistant.gateway;

import java.util.List;
import java.util.Map;

import com.dimension.codeassistant.compliance.ComplianceIntercept;
import com.dimension.codeassistant.compliance.ComplianceInterceptRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * O3 管理端：安全拦截留痕只读查询，支持按方向（INPUT/OUTPUT）过滤。
 */
@RestController
@RequestMapping("/admin/compliance")
public class ComplianceAdminController {

    private final ComplianceInterceptRepository repository;

    public ComplianceAdminController(ComplianceInterceptRepository repository) {
        this.repository = repository;
    }

    @GetMapping("/intercepts")
    public Map<String, Object> intercepts(
            @RequestParam(required = false) String direction,
            @RequestParam(defaultValue = "50") int limit) {
        List<ComplianceIntercept> items = repository.list(direction, limit);
        return Map.of("items", items, "total", repository.count(direction));
    }
}
