package com.dimension.codeassistant.gateway;

import com.dimension.codeassistant.observability.BaselineMetrics;
import com.dimension.codeassistant.observability.EventRepository;
import com.dimension.codeassistant.observability.MetricsCalculator;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class MetricsController {

    private final EventRepository repository;

    public MetricsController(EventRepository repository) {
        this.repository = repository;
    }

    @GetMapping("/admin/metrics/baseline")
    public BaselineMetrics baseline() {
        return MetricsCalculator.calculate(repository.findAll());
    }
}
