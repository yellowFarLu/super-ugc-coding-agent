package com.dimension.codeassistant.gateway;

import java.util.Map;

import com.dimension.codeassistant.eval.EvalCaseImporter;
import com.dimension.codeassistant.eval.EvalCaseValidationException;
import com.dimension.codeassistant.eval.EvalStatusService;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class EvalAdminController {

    private final EvalCaseImporter importer;
    private final EvalStatusService evalStatusService;

    public EvalAdminController(EvalCaseImporter importer, EvalStatusService evalStatusService) {
        this.importer = importer;
        this.evalStatusService = evalStatusService;
    }

    @GetMapping("/admin/eval/status")
    public EvalStatusService.EvalStatus status() {
        return evalStatusService.status();
    }

    @PostMapping(value = "/admin/eval/cases:import", consumes = MediaType.TEXT_PLAIN_VALUE)
    public EvalCaseImporter.ImportResult importJsonl(@RequestBody String jsonl) {
        return importer.importJsonl(jsonl);
    }

    @ExceptionHandler(EvalCaseValidationException.class)
    public ResponseEntity<Map<String, String>> handleValidation(EvalCaseValidationException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Map.of("error", "INVALID_EVAL_CASE", "message", ex.getMessage()));
    }
}
