package com.dimension.codeassistant.taskplan;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;

/**
 * 多步需求拆解：按显式连接词拆分，多步计划一律要求用户确认后执行。
 */
@Service
public class TaskPlanner {

    private static final Pattern SEPARATOR = Pattern.compile("[；;]|然后|并且|之后|，再|,再");
    private static final Pattern TRAILING = Pattern.compile("[，,。.\\s]+$");

    public List<TaskStep> plan(String message) {
        String text = message == null ? "" : message.trim();
        if (text.isEmpty()) {
            return List.of();
        }
        List<String> parts = new ArrayList<>();
        for (String part : SEPARATOR.split(text)) {
            String cleaned = TRAILING.matcher(part.trim()).replaceAll("");
            if (cleaned.length() >= 2) {
                parts.add(cleaned);
            }
        }
        if (parts.isEmpty()) {
            parts.add(text);
        }
        boolean multiStep = parts.size() > 1;
        List<TaskStep> steps = new ArrayList<>();
        for (int i = 0; i < parts.size(); i++) {
            steps.add(new TaskStep(i + 1, parts.get(i), multiStep));
        }
        return steps;
    }

    public boolean requiresConfirmation(List<TaskStep> steps) {
        return steps.size() > 1;
    }
}
