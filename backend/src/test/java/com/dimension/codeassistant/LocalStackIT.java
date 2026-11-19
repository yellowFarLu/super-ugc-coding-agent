package com.dimension.codeassistant;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 使用本机真实 MySQL/Redis 的集成测试（禁止 Mock / 内嵌数据库）。
 * 运行前需启动本地真实依赖：
 *   mysqld（127.0.0.1:3306）+ redis-server（127.0.0.1:6379），并存在 ugc_assistant_test 库。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password="
})
class LocalStackIT {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void healthz_up_with_real_dependencies() {
        ResponseEntity<Map> response = restTemplate.getForEntity("/healthz", Map.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().get("status")).isEqualTo("UP");

        @SuppressWarnings("unchecked")
        Map<String, String> components = (Map<String, String>) response.getBody().get("components");
        assertThat(components).containsEntry("database", "UP").containsEntry("redis", "UP");
    }

    @Test
    void flyway_baseline_applied_on_real_mysql() {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = 'assistant_metadata'",
                Integer.class);
        assertThat(count).isEqualTo(1);
    }
}
