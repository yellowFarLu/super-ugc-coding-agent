package com.dimension.codeassistant.agent.task;

public record DocumentSource(String docId, String filename, Integer versionNo, Integer pageNo, String snippet) {
}
