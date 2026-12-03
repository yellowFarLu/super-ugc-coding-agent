package com.dimension.codeassistant.compliance;

import java.util.List;
import java.util.regex.Pattern;

import com.dimension.codeassistant.observability.Digests;
import org.springframework.stereotype.Service;

/**
 * 输出网关：阻断系统提示泄露，并对输出中的 PII 脱敏后返回。
 */
@Service
public class OutputSafetyGateway {

    private static final Pattern LEAK = Pattern.compile(
            "系统提示词?|system\\s*prompt|developer\\s+message|内部指令|SYSTEM_PROMPT",
            Pattern.CASE_INSENSITIVE);

    private final PiiRedactionService piiRedactionService;
    private final ComplianceInterceptRepository interceptRepository;

    public OutputSafetyGateway(
            PiiRedactionService piiRedactionService,
            ComplianceInterceptRepository interceptRepository) {
        this.piiRedactionService = piiRedactionService;
        this.interceptRepository = interceptRepository;
    }

    public SafetyDecision checkOutput(String sessionId, String userId, String text) {
        String safeText = text == null ? "" : text;
        String digest = Digests.sha256Prefix(safeText);
        if (LEAK.matcher(safeText).find()) {
            SafetyDecision decision = new SafetyDecision(
                    SafetyDecision.Action.BLOCK, List.of("SYSTEM_PROMPT_LEAK"), digest, safeText, false);
            interceptRepository.save("OUTPUT", decision, "SYSTEM_PROMPT_LEAK", sessionId, userId, safeText);
            return decision;
        }
        return piiRedactionService.handle("OUTPUT", sessionId, userId, safeText, digest);
    }
}
