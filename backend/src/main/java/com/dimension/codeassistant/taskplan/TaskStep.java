package com.dimension.codeassistant.taskplan;

public record TaskStep(int order, String description, boolean requiresConfirmation) {
}
