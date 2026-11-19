package com.dimension.codeassistant.taskplan;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

class TaskPlannerTest {

    private final TaskPlanner planner = new TaskPlanner();

    @Test
    void multi_step_request_is_split_and_requires_confirmation() {
        List<TaskStep> steps = planner.plan("先给背包加一个道具，然后修改对话界面的按钮");

        assertThat(steps).hasSize(2);
        assertThat(steps).extracting(TaskStep::order).containsExactly(1, 2);
        assertThat(steps.get(0).description()).isEqualTo("先给背包加一个道具");
        assertThat(steps.get(1).description()).isEqualTo("修改对话界面的按钮");
        assertThat(steps).allMatch(TaskStep::requiresConfirmation);
        assertThat(planner.requiresConfirmation(steps)).isTrue();
    }

    @Test
    void semicolon_separator_is_supported() {
        List<TaskStep> steps = planner.plan("新增背包面板；修改战斗数值");

        assertThat(steps).hasSize(2);
        assertThat(planner.requiresConfirmation(steps)).isTrue();
    }

    @Test
    void single_step_does_not_require_confirmation() {
        List<TaskStep> steps = planner.plan("修改战斗界面的按钮颜色");

        assertThat(steps).hasSize(1);
        assertThat(steps.get(0).requiresConfirmation()).isFalse();
        assertThat(planner.requiresConfirmation(steps)).isFalse();
    }

    @Test
    void blank_message_has_no_steps() {
        assertThat(planner.plan("  ")).isEmpty();
        assertThat(planner.plan(null)).isEmpty();
    }
}
