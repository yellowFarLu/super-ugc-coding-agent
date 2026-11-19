package com.dimension.codeassistant.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.dimension.codeassistant.tool.ToolPolicy;
import com.dimension.codeassistant.tool.ToolRegistry;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Task 2：直连真实 wiki-Agent 的集成测试（failsafe）。
 * 真实证据：wiki-Agent 运行时，有效 token 可解析返回、无效 token 走降级（401）。
 * wiki-Agent 不可达时本测试跳过（不伪造、不红屏），与 LiveChatIT 无密钥时的处理同口径。
 *
 * 运行：-Dknowledge.base-url=http://127.0.0.1:18181 -Dknowledge.token=<wikiagent.knowledge.api-token>
 */
class KnowledgeToolProviderIT {

    private static final String BASE_URL = System.getProperty("knowledge.base-url", "http://127.0.0.1:18181");
    private static final String TOKEN = System.getProperty("knowledge.token", "");

    @BeforeAll
    static void assumeWikiAgentReachable() {
        assumeTrue(reachable(BASE_URL), "wiki-Agent 不可达，跳过知识集成测试: " + BASE_URL);
        assumeTrue(TOKEN != null && !TOKEN.isBlank(), "未配置 knowledge.token，跳过");
    }

    @Test
    void 有效token可解析且非降级() {
        // 放宽到 25s 以容纳 wiki-Agent 首次触发的 Milvus 冷启动（冷却后秒回）。
        RestKnowledgeClient client = new RestKnowledgeClient(new ObjectMapper(), BASE_URL, TOKEN, 25, 4000);
        KnowledgeToolProvider provider = new KnowledgeToolProvider(client, new ToolRegistry(new ToolPolicy()));

        KnowledgeResult result = provider.search(new KnowledgeQuery("如何注册变量", "2.0", "dimension", 3));

        assertThat(result.isDegraded()).isFalse();
        assertThat(result.confidence()).isIn("HIGH", "LOW", "CONFLICT");
        assertThat(result.sources()).isNotNull();
    }

    @Test
    void 无效token走降级() {
        RestKnowledgeClient client = new RestKnowledgeClient(new ObjectMapper(), BASE_URL, "wrong-token", 8, 4000);
        KnowledgeToolProvider provider = new KnowledgeToolProvider(client, new ToolRegistry(new ToolPolicy()));

        KnowledgeResult result = provider.search(new KnowledgeQuery("x", "2.0", null, null));

        assertThat(result.isDegraded()).isTrue();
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
