package com.dimension.codeassistant.agent.runtime;

public record AnswerQuestion(String taskId, String sessionId, String answer, String projectContext) {

    public AnswerQuestion(String taskId, String sessionId, String answer) {
        this(taskId, sessionId, answer, null);
    }
}
