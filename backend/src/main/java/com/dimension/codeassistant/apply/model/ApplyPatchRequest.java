package com.dimension.codeassistant.apply.model;

public record ApplyPatchRequest(String userId, String sessionId, String turnId, CodePatch patch, boolean confirmed) {
}
