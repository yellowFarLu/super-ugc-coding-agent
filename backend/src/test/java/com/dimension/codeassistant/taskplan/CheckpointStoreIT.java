package com.dimension.codeassistant.taskplan;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * 真实 MySQL 验证 checkpoint 幂等与恢复位置。
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/ugc_assistant_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&characterEncoding=utf8",
        "spring.datasource.username=root",
        "spring.datasource.password="
})
class CheckpointStoreIT {

    @Autowired
    private CheckpointStore store;

    @BeforeEach
    void reset() {
        store.deleteAll();
    }

    @Test
    void resume_returns_last_step_and_completed_steps_are_idempotent() {
        String taskId = "task-1";

        assertThat(store.saveStepIfAbsent(taskId, 0, TaskState.RUNNING, "{\"step\":\"ask\"}")).isTrue();
        assertThat(store.saveStepIfAbsent(taskId, 1, TaskState.RUNNING, "{\"step\":\"apply\"}")).isTrue();
        assertThat(store.saveStepIfAbsent(taskId, 1, TaskState.RUNNING, "{\"step\":\"apply\"}")).isFalse();

        assertThat(store.resume(taskId)).get()
                .extracting(TaskCheckpoint::stepIndex, TaskCheckpoint::state)
                .containsExactly(1, TaskState.RUNNING);
        assertThat(store.completedSteps(taskId)).containsExactly(0, 1);
    }

    @Test
    void save_updates_existing_step_state() {
        store.save("task-2", 0, TaskState.RUNNING, null);
        store.save("task-2", 0, TaskState.FAILED, "{\"error\":\"boom\"}");

        assertThat(store.resume("task-2")).get()
                .extracting(TaskCheckpoint::state, TaskCheckpoint::payloadJson)
                .containsExactly(TaskState.FAILED, "{\"error\":\"boom\"}");
        assertThat(store.list("task-2")).hasSize(1);
    }

    @Test
    void unknown_task_has_no_checkpoint() {
        assertThat(store.resume("missing-task")).isEmpty();
        assertThat(store.completedSteps("missing-task")).isEmpty();
    }
}
