package com.dimension.codeassistant.knowledge;

/**
 * Task 2：知识检索查询值对象。version 为 1.0/2.0，Task 3 起必填。
 */
public record KnowledgeQuery(String query, String version, String domain, Integer topK) {

    public static KnowledgeQuery of(String query, String version) {
        return new KnowledgeQuery(query, version, null, null);
    }
}
