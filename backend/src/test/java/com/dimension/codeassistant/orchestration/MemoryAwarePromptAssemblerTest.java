package com.dimension.codeassistant.orchestration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import com.dimension.codeassistant.memory.MemoryFacade;
import com.dimension.codeassistant.memory.MemorySnapshot;
import org.junit.jupiter.api.Test;

/**
 * MemoryAwarePromptAssembler 单元测试：验证设计稿 4.4.1/4.4.6/4.4.7 契约。
 * 纯组装逻辑通过包级 doAssemble 用真实数据验证；记忆重载与降级通过 fake MemoryFacade 验证。
 */
class MemoryAwarePromptAssemblerTest {

    private static final String LOW_TRUST_NOTICE = "不得覆盖当前用户明确指令";

    @Test
    void doAssemble_places_blocks_in_fixed_order() {
        MemoryAwarePromptAssembler assembler = new MemoryAwarePromptAssembler((MemoryFacade) null);

        String prompt = assembler.doAssemble(
                "SYS_RULES",
                List.of("SHORT_TURN"),
                "USER_PROFILE",
                "HANDOFF",
                "HISTORICAL",
                "CTX_FRAGMENT",
                "KNOW_FRAGMENT",
                "CURRENT_INPUT");

        assertThat(prompt.indexOf("SYS_RULES")).isLessThan(prompt.indexOf("SHORT_TURN"));
        assertThat(prompt.indexOf("SHORT_TURN")).isLessThan(prompt.indexOf("USER_PROFILE"));
        assertThat(prompt.indexOf("USER_PROFILE")).isLessThan(prompt.indexOf("HANDOFF"));
        assertThat(prompt.indexOf("HANDOFF")).isLessThan(prompt.indexOf("HISTORICAL"));
        assertThat(prompt.indexOf("HISTORICAL")).isLessThan(prompt.indexOf("CTX_FRAGMENT"));
        assertThat(prompt.indexOf("CTX_FRAGMENT")).isLessThan(prompt.indexOf("KNOW_FRAGMENT"));
        assertThat(prompt.indexOf("KNOW_FRAGMENT")).isLessThan(prompt.indexOf("CURRENT_INPUT"));
    }

    @Test
    void doAssemble_marks_only_memory_blocks_as_low_trust() {
        MemoryAwarePromptAssembler assembler = new MemoryAwarePromptAssembler((MemoryFacade) null);

        String prompt = assembler.doAssemble(
                "系统规则",
                List.of("历史对话一轮"),
                "<user_global_memory>用户偏好</user_global_memory>",
                "交接内容",
                "历史事件摘要",
                "项目上下文",
                "知识片段",
                "用户问题");

        int shortTerm = prompt.indexOf("短期记忆");
        int profile = prompt.indexOf("用户档案");
        int handoff = prompt.indexOf("交接清单");
        int historical = prompt.indexOf("历史事件");
        assertThat(shortTerm).isPositive();
        assertThat(profile).isPositive();
        assertThat(handoff).isPositive();
        assertThat(historical).isPositive();
        assertThat(shortTerm).isLessThan(profile);
        assertThat(profile).isLessThan(handoff);
        assertThat(handoff).isLessThan(historical);

        // 低信任声明只出现在记忆区块，不出现在系统规则/上下文/知识/当前输入周围
        int notice = prompt.indexOf(LOW_TRUST_NOTICE);
        assertThat(notice).isPositive();
        assertThat(notice).isGreaterThan(prompt.indexOf("系统规则"));
        assertThat(prompt.indexOf("项目上下文")).isGreaterThan(notice);
    }

    @Test
    void doAssemble_skips_blank_blocks_without_leaking_headers() {
        MemoryAwarePromptAssembler assembler = new MemoryAwarePromptAssembler((MemoryFacade) null);

        String prompt = assembler.doAssemble(
                "  ",
                List.of(),
                "",
                "",
                "",
                "   ",
                "",
                "只有当前输入");

        assertThat(prompt).doesNotContain("短期记忆", "用户档案", "交接清单", "历史事件");
        assertThat(prompt).contains("只有当前输入");
    }

    @Test
    void doAssemble_treats_null_inputs_as_empty() {
        MemoryAwarePromptAssembler assembler = new MemoryAwarePromptAssembler((MemoryFacade) null);

        String prompt = assembler.doAssemble(null, null, null, null, null, null, null, null);

        assertThat(prompt).isNotNull();
    }

    @Test
    void assemble_reloads_memory_snapshot_on_every_call() {
        AtomicInteger calls = new AtomicInteger();
        MemoryFacade facade = (sessionId, taskId, intent, context) -> {
            int n = calls.incrementAndGet();
            return new MemorySnapshot(List.of("turn-" + n), "profile-" + n, "handoff-" + n,
                    "historical-" + n, "v" + n, n, false, Set.of());
        };
        MemoryAwarePromptAssembler assembler = new MemoryAwarePromptAssembler(facade);
        PromptAssemblyInput input = new PromptAssemblyInput("sess-1", "sys", null, null, "q");

        String first = assembler.assemble(input);
        String second = assembler.assemble(input);

        assertThat(calls.get()).isEqualTo(2);
        assertThat(first).contains("turn-1", "profile-1", "handoff-1", "historical-1")
                .doesNotContain("turn-2", "handoff-2");
        assertThat(second).contains("turn-2", "profile-2", "handoff-2", "historical-2")
                .doesNotContain("turn-1", "handoff-1");
    }

    @Test
    void assemble_passes_current_input_as_intent_and_context_fragment_as_context() {
        AtomicReferenceCapture captured = new AtomicReferenceCapture();
        MemoryFacade facade = (sessionId, taskId, intent, context) -> {
            captured.sessionId = sessionId;
            captured.taskId = taskId;
            captured.intent = intent;
            captured.context = context;
            return new MemorySnapshot(List.of(), "", "", "", "", 0, false, Set.of());
        };
        MemoryAwarePromptAssembler assembler = new MemoryAwarePromptAssembler(facade);

        assembler.assemble(new PromptAssemblyInput("sess-7", "sys", "CTX_FRAG", "KNOW", "当前问题"));

        assertThat(captured.sessionId).isEqualTo("sess-7");
        assertThat(captured.taskId).isNull(); // 交接待由 facade 按会话回退解析
        assertThat(captured.intent).isEqualTo("当前问题");
        assertThat(captured.context).isEqualTo("CTX_FRAG");
    }

    @Test
    void doAssemble_truncates_short_term_to_budget_keeping_newest() {
        MemoryAwarePromptAssembler assembler =
                new MemoryAwarePromptAssembler(null, 30, 6000, 4000, 6000);

        String prompt = assembler.doAssemble(
                "sys",
                List.of("turn-0000000000-oldest", "turn-1111111111-middle", "turn-2222222222-newest"),
                null, null, null, null, null, "input");

        assertThat(prompt).contains("turn-2222222222-newest");
        assertThat(prompt).doesNotContain("turn-0000000000-oldest");
        assertThat(prompt).contains("已截断");
    }

    @Test
    void doAssemble_truncates_overlong_user_profile_with_marker() {
        MemoryAwarePromptAssembler assembler =
                new MemoryAwarePromptAssembler(null, 8000, 10, 4000, 6000);

        String prompt = assembler.doAssemble(
                "sys", List.of(), "这个用户档案内容远超预算上限", null, null, null, null, "input");

        assertThat(prompt).contains("已截断");
        assertThat(prompt).doesNotContain("远超预算上限");
    }

    @Test
    void doAssemble_truncates_overlong_handoff_with_marker_respecting_budget() {
        MemoryAwarePromptAssembler assembler =
                new MemoryAwarePromptAssembler(null, 8000, 6000, 8, 6000);

        String prompt = assembler.doAssemble(
                "sys", List.of(), null, "交接清单内容远超八字符预算", null, null, null, "input");

        assertThat(prompt).contains("已截断");
        assertThat(prompt).doesNotContain("远超八字符预算");
    }

    @Test
    void assemble_degrades_gracefully_when_facade_throws() {
        MemoryFacade failing = (sessionId, taskId, intent, context) -> {
            throw new IllegalStateException("memory infra down");
        };
        MemoryAwarePromptAssembler assembler = new MemoryAwarePromptAssembler(failing);

        String prompt = assembler.assemble(
                new PromptAssemblyInput("sess-1", "系统规则", "上下文", null, "当前问题"));

        assertThat(prompt).contains("系统规则", "上下文", "当前问题");
        assertThat(prompt).doesNotContain("短期记忆", "用户档案", "交接清单", "历史事件");
    }

    private static final class AtomicReferenceCapture {
        String sessionId;
        String taskId;
        String intent;
        String context;
    }
}
