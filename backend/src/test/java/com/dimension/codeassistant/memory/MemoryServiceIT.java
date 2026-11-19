package com.dimension.codeassistant.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * 真实 Redis 验证短期记忆读写与合规开关默认关闭。
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password="
})
class MemoryServiceIT {

    @Autowired
    private MemoryService memoryService;

    @Autowired
    private ShortTermMemory shortTermMemory;

    @BeforeEach
    void reset() {
        shortTermMemory.clear("mem-session");
    }

    @Test
    void short_term_memory_round_trips_in_order() {
        memoryService.append("mem-session", MemoryType.SHORT_TERM, "第一轮：角色属性");
        memoryService.append("mem-session", MemoryType.SHORT_TERM, "第二轮：背包道具");

        MemoryBundle bundle = memoryService.load(MemoryContext.session("mem-session"));

        assertThat(bundle.shortTerm()).containsExactly("第一轮：角色属性", "第二轮：背包道具");
        assertThat(bundle.profile()).isEmpty();
    }

    @Test
    void cross_session_memory_is_denied_by_default() {
        assertThatThrownBy(() -> memoryService.load(new MemoryContext("mem-session", "u1", true, false)))
                .isInstanceOf(MemoryAccessDeniedException.class)
                .hasMessageContaining("cross-session");
    }

    @Test
    void user_profile_write_is_denied_by_default() {
        assertThatThrownBy(() -> memoryService.append("mem-session", MemoryType.USER_PROFILE, "profile"))
                .isInstanceOf(MemoryAccessDeniedException.class)
                .hasMessageContaining("cross-project");
    }
}
