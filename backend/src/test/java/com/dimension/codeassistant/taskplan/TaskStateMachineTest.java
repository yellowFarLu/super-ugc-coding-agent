package com.dimension.codeassistant.taskplan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class TaskStateMachineTest {

    @Test
    void legal_edges_are_followed() {
        assertThat(TaskStateMachine.transition(TaskState.PENDING, TaskEvent.START)).isEqualTo(TaskState.RUNNING);
        assertThat(TaskStateMachine.transition(TaskState.RUNNING, TaskEvent.CLARIFY))
                .isEqualTo(TaskState.WAITING_CONFIRM);
        assertThat(TaskStateMachine.transition(TaskState.WAITING_CONFIRM, TaskEvent.CONFIRM))
                .isEqualTo(TaskState.RUNNING);
        assertThat(TaskStateMachine.transition(TaskState.RUNNING, TaskEvent.SUSPEND)).isEqualTo(TaskState.SUSPENDED);
        assertThat(TaskStateMachine.transition(TaskState.SUSPENDED, TaskEvent.RESUME)).isEqualTo(TaskState.RUNNING);
        assertThat(TaskStateMachine.transition(TaskState.RUNNING, TaskEvent.COMPLETE)).isEqualTo(TaskState.COMPLETED);
        assertThat(TaskStateMachine.transition(TaskState.RUNNING, TaskEvent.FAIL)).isEqualTo(TaskState.FAILED);
        assertThat(TaskStateMachine.transition(TaskState.RUNNING, TaskEvent.CANCEL)).isEqualTo(TaskState.CANCELLED);
    }

    @Test
    void illegal_edges_are_rejected() {
        assertThatThrownBy(() -> TaskStateMachine.transition(TaskState.PENDING, TaskEvent.COMPLETE))
                .isInstanceOf(IllegalStateTransitionException.class);
        assertThatThrownBy(() -> TaskStateMachine.transition(TaskState.COMPLETED, TaskEvent.START))
                .isInstanceOf(IllegalStateTransitionException.class);
        assertThatThrownBy(() -> TaskStateMachine.transition(TaskState.WAITING_CONFIRM, TaskEvent.RESUME))
                .isInstanceOf(IllegalStateTransitionException.class);
    }

    @Test
    void terminal_states_have_no_outgoing_edges() {
        assertThat(TaskStateMachine.isTerminal(TaskState.COMPLETED)).isTrue();
        assertThat(TaskStateMachine.isTerminal(TaskState.FAILED)).isTrue();
        assertThat(TaskStateMachine.isTerminal(TaskState.CANCELLED)).isTrue();
        assertThat(TaskStateMachine.allowedEvents(TaskState.COMPLETED)).isEmpty();
    }

    @Test
    void repeated_confirm_and_terminal_resume_are_rejected() {
        TaskState running = TaskStateMachine.transition(
                TaskStateMachine.transition(TaskState.RUNNING, TaskEvent.CLARIFY), TaskEvent.CONFIRM);

        assertThat(running).isEqualTo(TaskState.RUNNING);
        assertThatThrownBy(() -> TaskStateMachine.transition(running, TaskEvent.CONFIRM))
                .isInstanceOf(IllegalStateTransitionException.class);
        assertThatThrownBy(() -> TaskStateMachine.transition(TaskState.COMPLETED, TaskEvent.RESUME))
                .isInstanceOf(IllegalStateTransitionException.class);
        assertThatThrownBy(() -> TaskStateMachine.transition(TaskState.FAILED, TaskEvent.RESUME))
                .isInstanceOf(IllegalStateTransitionException.class);
        assertThatThrownBy(() -> TaskStateMachine.transition(TaskState.CANCELLED, TaskEvent.RESUME))
                .isInstanceOf(IllegalStateTransitionException.class);
    }
}
