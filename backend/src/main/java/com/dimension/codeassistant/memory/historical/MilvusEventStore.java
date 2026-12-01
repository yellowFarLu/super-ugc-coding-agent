package com.dimension.codeassistant.memory.historical;

import java.util.List;

/**
 * 历史事件向量存储抽象（实现为 Milvus）。
 * 召回时按 user_id 过滤，返回命中事件的 eventId 列表（按相似度降序）。
 */
public interface MilvusEventStore {

    boolean isAvailable();

    /** 集合不存在则创建（建表+索引+加载）。失败不抛出，置为不可用。 */
    void ensureCollection();

    /** 写入一条向量，返回 Milvus 自动生成的主键 id。 */
    long insert(String eventId, String userId, float[] vector);

    /** 按向量检索该用户的 topK 个 eventId（相似度降序）。 */
    List<String> search(String userId, float[] vector, int topK);
}
