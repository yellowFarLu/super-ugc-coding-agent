package com.dimension.codeassistant.knowledge;

/**
 * Task 2：知识检索来源（对齐 wiki-Agent RetrievalService.Source 六字段 + index/filename）。
 */
public record KnowledgeSource(int index, String docId, int versionNo, Integer pageNo,
                              String snippet, String artifactId, double score, String filename) {
}
