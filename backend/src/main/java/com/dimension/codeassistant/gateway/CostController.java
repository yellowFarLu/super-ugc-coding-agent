package com.dimension.codeassistant.gateway;

import com.dimension.codeassistant.cost.CostMetricsService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端成本指标：平均步骤、P95 时延、缓存命中率；token/成本无样本时返回 missing。
 */
@RestController
@RequestMapping("/admin/cost")
public class CostController {

    private final CostMetricsService costMetricsService;

    public CostController(CostMetricsService costMetricsService) {
        this.costMetricsService = costMetricsService;
    }

    @GetMapping("/metrics")
    public CostMetricsService.CostMetrics metrics() {
        return costMetricsService.metrics();
    }
}
