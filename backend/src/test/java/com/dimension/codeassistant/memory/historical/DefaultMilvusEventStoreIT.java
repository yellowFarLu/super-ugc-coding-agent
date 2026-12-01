package com.dimension.codeassistant.memory.historical;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 连接本地真实 Milvus（127.0.0.1:19530）验证建集合→插→搜，以及 user_id 过滤。
 * 使用小维度(4)确定性向量，不依赖 embedding 服务。
 */
class DefaultMilvusEventStoreIT {

    private DefaultMilvusEventStore store;

    @BeforeEach
    void setUp() {
        store = new DefaultMilvusEventStore("127.0.0.1", 19530, "it_historical_event", 4, true);
        store.dropCollection();
        store.ensureCollection();
    }

    @Test
    void inserts_and_searches_nearest_with_user_filter() {
        store.insert("A1", "u1", new float[]{1, 0, 0, 0});
        store.insert("A2", "u1", new float[]{0, 1, 0, 0});
        store.insert("B1", "u2", new float[]{1, 0, 0, 0});

        // 查询向量最接近 A1（cosine）
        List<String> result = store.search("u1", new float[]{0.9f, 0.1f, 0f, 0f}, 5);

        assertThat(result).contains("A1");
        assertThat(result).doesNotContain("B1");
        assertThat(result.get(0)).isEqualTo("A1");
    }

    @Test
    void returns_empty_when_no_match_for_user() {
        store.insert("A1", "u1", new float[]{1, 0, 0, 0});

        List<String> result = store.search("u-other", new float[]{1, 0, 0, 0}, 5);

        assertThat(result).isEmpty();
    }
}
