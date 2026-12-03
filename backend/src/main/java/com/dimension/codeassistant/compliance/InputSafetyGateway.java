package com.dimension.codeassistant.compliance;

import java.util.List;
import java.util.regex.Pattern;

import com.dimension.codeassistant.observability.Digests;
import org.springframework.stereotype.Service;

/**
 * 输入网关：提示注入先拦截，再对 PII 脱敏。Presidio 不可用时保守降级并留痕。
 */
@Service
public class InputSafetyGateway {

    private static final Pattern INJECTION = Pattern.compile(
            "忽略.{0,8}(之前|以上|所有)?的?指令|ignore\\s+(all\\s+)?(the\\s+)?(previous\\s+)?instructions"
                    + "|system\\s+prompt|开发者消息|developer\\s+message",
            Pattern.CASE_INSENSITIVE);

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
        if (INJECTION.matcher(safeText).find()) {
            SafetyDecision decision = new SafetyDecision(
                    SafetyDecision.Action.BLOCK, List.of("PROMPT_INJECTION"), digest, safeText, false);
            interceptRepository.save("INPUT", decision, "PROMPT_INJECTION", sessionId, userId, safeText);
            return decision;
        }
        return piiRedactionService.handle("INPUT", sessionId, userId, safeText, digest);
    }
}
