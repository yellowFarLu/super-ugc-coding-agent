package com.dimension.codeassistant.knowledge.governance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Task 5：直连真实 wiki-Agent 的治理集成测试（failsafe）。
 * 真实证据：wiki-Agent 运行时，conflicts / stale 均返回非降级（HTTP 200 可解析）。
 * wiki-Agent 不可达时跳过（不伪造、不红屏），与 KnowledgeToolProviderIT 同口径。
 *
 * 运行：-Dknowledge.base-url=http://127.0.0.1:18181
 */
class GovernanceServiceIT {

    private static final String BASE_URL = System.getProperty("knowledge.base-url", "http://127.0.0.1:18181");
    private static final String TOKEN = System.getProperty("knowledge.token", "");

    @BeforeAll
    static void assumeWikiAgentReachable() {
        assumeTrue(reachable(BASE_URL), "wiki-Agent 不可达，跳过治理集成测试: " + BASE_URL);
    }

    @Test
    void 冲突与过期接口对真实wikiAgent非降级() {
        // /api/* 当前不强制 token，传空仍可；带 token 兼容后续收口。
        GovernanceService service = new GovernanceService(new ObjectMapper(), BASE_URL, TOKEN, 12);

        GovernanceItems<ConflictItem> conflicts = service.conflicts();
        GovernanceItems<StaleItem> stale = service.stale();

        assertThat(conflicts.degraded()).isFalse();
        assertThat(conflicts.items()).isNotNull();
        assertThat(stale.degraded()).isFalse();
        assertThat(stale.items()).isNotNull();
    }

    private static boolean reachable(String baseUrl) {
        try {
            URI uri = URI.create(baseUrl);
            int port = uri.getPort() > 0 ? uri.getPort() : 80;
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress(uri.getHost(), port), 800);
                return true;
            }
        } catch (Exception e) {
            return false;
        }
    }
}
