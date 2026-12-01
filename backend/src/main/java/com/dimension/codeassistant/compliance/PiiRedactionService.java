package com.dimension.codeassistant.compliance;

import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Service;

/**
 * PII 脱敏：优先真实 Presidio；不可用时走正则生产降级并标记 degraded，且统一留痕。
 */
@Service
public class PiiRedactionService {

    private final PresidioPiiClient presidioPiiClient;
    private final ComplianceInterceptRepository interceptRepository;

    public PiiRedactionService(
            PresidioPiiClient presidioPiiClient,
            ComplianceInterceptRepository interceptRepository) {
        this.presidioPiiClient = presidioPiiClient;
        this.interceptRepository = interceptRepository;
    }

    public SafetyDecision handle(String direction, String sessionId, String userId, String text, String digest) {
        Optional<String> anonymized = presidioPiiClient.anonymize(text);
        boolean degraded = false;
        String redacted;
        List<String> rules;
        if (anonymized.isPresent()) {
            redacted = anonymized.get();
            rules = redacted.equals(text) ? List.of() : List.of("PII");
        } else {
            RegexPiiRedactor.Result fallback = RegexPiiRedactor.redact(text);
            redacted = fallback.text();
            rules = fallback.rules();
            degraded = true;
        }

        if (!redacted.equals(text)) {
            SafetyDecision decision = new SafetyDecision(
                    SafetyDecision.Action.REDACT, rules, digest, redacted, degraded);
            interceptRepository.save(direction, decision, String.join(",", rules), sessionId, userId, text);
            return decision;
        }
        return new SafetyDecision(SafetyDecision.Action.ALLOW, List.of(), digest, text, degraded);
    }
}
