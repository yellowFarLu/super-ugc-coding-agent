package com.dimension.codeassistant.gateway;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.dimension.codeassistant.taskplan.CheckpointStore;
import com.dimension.codeassistant.taskplan.TaskCheckpoint;
import com.dimension.codeassistant.taskplan.TaskState;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 长任务列表与进度：只读聚合 task_checkpoint。进度按 COMPLETED 步骤占比计算。
 */
@RestController
@RequestMapping("/admin/tasks")
public class TaskAdminController {

    private final CheckpointStore checkpointStore;

    public TaskAdminController(CheckpointStore checkpointStore) {
        this.checkpointStore = checkpointStore;
    }

    @GetMapping
    public List<TaskSummary> list() {
        Map<String, List<TaskCheckpoint>> grouped = new LinkedHashMap<>();
        for (TaskCheckpoint checkpoint : checkpointStore.listAll()) {
            grouped.computeIfAbsent(checkpoint.taskId(), key -> new ArrayList<>()).add(checkpoint);
        }
        List<TaskSummary> summaries = new ArrayList<>();
        for (Map.Entry<String, List<TaskCheckpoint>> entry : grouped.entrySet()) {
            List<TaskCheckpoint> steps = entry.getValue();
            long completed = steps.stream()
                    .filter(step -> step.state() == TaskState.COMPLETED)
                    .count();
            TaskCheckpoint latest = steps.get(steps.size() - 1);
            int progress = steps.isEmpty() ? 0 : (int) Math.round(completed * 100.0 / steps.size());
            summaries.add(new TaskSummary(entry.getKey(), steps.size(), (int) completed,
                    latest.state().name(), latest.updatedAt(), progress));
        }
        return summaries;
    }

    @GetMapping("/{taskId}")
    public ResponseEntity<?> detail(@PathVariable String taskId) {
        List<TaskCheckpoint> steps = checkpointStore.list(taskId);
        if (steps.isEmpty()) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("error", "TASK_NOT_FOUND", "taskId", taskId));
        }
        return ResponseEntity.ok(new TaskDetail(taskId, steps));
    }

    public record TaskSummary(
            String taskId,
            int steps,
            int completedSteps,
            String currentState,
            Instant updatedAt,
            int progressPercent) {
    }

    public record TaskDetail(String taskId, List<TaskCheckpoint> steps) {
    }
}
