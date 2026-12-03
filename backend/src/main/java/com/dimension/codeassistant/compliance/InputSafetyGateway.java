package com.dimension.codeassistant.compliance;

import java.util.ArrayList;
import java.util.List;

import com.dimension.codeassistant.observability.Digests;
import org.springframework.stereotype.Service;

/**
 * 输入网关：提示注入先拦截，再对 PII 脱敏。Presidio 不可用时保守降级并留痕。
 */
@Service
public class InputSafetyGateway {

    private static final String INJECTION_RULE = "PROMPT_INJECTION";

    private final PiiRedactionService piiRedactionService;
    private final ComplianceInterceptRepository interceptRepository;

    public InputSafetyGateway(
            PiiRedactionService piiRedactionService,
            ComplianceInterceptRepository interceptRepository) {
        this.piiRedactionService = piiRedactionService;
        this.interceptRepository = interceptRepository;
    }

    public SafetyDecision checkInput(String sessionId, String userId, String text) {
        String safeText = text == null ? "" : text;
        String digest = Digests.sha256Prefix(safeText);
        List<String> matched = PromptInjectionDetector.detect(safeText);
        if (!matched.isEmpty()) {
            List<String> rules = new ArrayList<>();
            rules.add(INJECTION_RULE);
            rules.addAll(matched);
            SafetyDecision decision = new SafetyDecision(
                    SafetyDecision.Action.BLOCK, List.of("PROMPT_INJECTION"), digest, safeText, false);
            interceptRepository.save("INPUT", decision, "PROMPT_INJECTION", sessionId, userId, safeText);
            return decision;
        }
        return piiRedactionService.handle("INPUT", sessionId, userId, safeText, digest);
    }
}
