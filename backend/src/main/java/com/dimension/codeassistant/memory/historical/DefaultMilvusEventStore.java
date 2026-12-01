package com.dimension.codeassistant.memory.historical;

import java.util.ArrayList;
import java.util.List;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.milvus.client.MilvusServiceClient;
import io.milvus.common.clientenum.ConsistencyLevelEnum;
import io.milvus.grpc.DataType;
import io.milvus.param.ConnectParam;
import io.milvus.param.IndexType;
import io.milvus.param.MetricType;
import io.milvus.param.R;
import io.milvus.param.collection.CreateCollectionParam;
import io.milvus.param.collection.DropCollectionParam;
import io.milvus.param.collection.FieldType;
import io.milvus.param.collection.HasCollectionParam;
import io.milvus.param.collection.LoadCollectionParam;
import io.milvus.param.highlevel.dml.InsertRowsParam;
import io.milvus.param.highlevel.dml.SearchSimpleParam;
import io.milvus.param.highlevel.dml.response.InsertResponse;
import io.milvus.param.highlevel.dml.response.SearchResponse;
import io.milvus.param.index.CreateIndexParam;
import io.milvus.response.QueryResultsWrapper;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 历史事件向量存储的 Milvus 实现（milvus-sdk-java 2.5.x）。
 *
 * <p>集合字段：id（Int64 自增主键）、user_id（VarChar，用于召回过滤）、
 * event_id（VarChar，搜回后回表 MySQL）、vector（FloatVector）。
 *
 * <p>启动时 {@link #ensureCollection()} 失败仅置为不可用，不阻断应用启动；
 * 后续调用会刷新可用性（自愈）。任何读写失败都抛出，由上层降级为空（设计稿 4.4.7）。
 */
@Component
public class DefaultMilvusEventStore implements MilvusEventStore {

    private static final Logger log = LoggerFactory.getLogger(DefaultMilvusEventStore.class);

    private final MilvusServiceClient client;
    private final String collection;
    private final int dim;
    private volatile boolean available;

    @Autowired
    public DefaultMilvusEventStore(
            @Value("${assistant.memory.milvus.host:127.0.0.1}") String host,
            @Value("${assistant.memory.milvus.port:19530}") int port,
            @Value("${assistant.memory.milvus.collection:assistant_historical_event}") String collection,
            @Value("${assistant.memory.milvus.dim:1024}") int dim) {
        this.collection = collection;
        this.dim = dim;
        MilvusServiceClient c = null;
        try {
            ConnectParam connectParam = ConnectParam.newBuilder().withHost(host).withPort(port).build();
            c = new MilvusServiceClient(connectParam);
            this.available = true;
        } catch (Exception ex) {
            log.warn("milvus client init failed, historical vector memory degraded: {}", ex.getMessage());
            this.available = false;
        }
        this.client = c;
    }

    /** 测试用：直接指定连接与集合（{@code forTest} 仅用于区分构造器签名，无业务含义）。 */
    DefaultMilvusEventStore(String host, int port, String collection, int dim, boolean forTest) {
        this.collection = collection;
        this.dim = dim;
        ConnectParam connectParam = ConnectParam.newBuilder().withHost(host).withPort(port).build();
        this.client = new MilvusServiceClient(connectParam);
        this.available = true;
    }

    @PostConstruct
    void init() {
        try {
            ensureCollection();
        } catch (Exception ex) {
            log.warn("milvus init collection failed, historical vector memory degraded: {}", ex.getMessage());
            available = false;
        }
    }

    @Override
    public boolean isAvailable() {
        return available && client != null;
    }

    @Override
    public void ensureCollection() {
        if (client == null) {
            available = false;
            return;
        }
        try {
            R<Boolean> has = client.hasCollection(
                    HasCollectionParam.newBuilder().withCollectionName(collection).build());
            check(has, "hasCollection");
            available = true;
            if (Boolean.TRUE.equals(has.getData())) {
                return;
            }
            CreateCollectionParam create = CreateCollectionParam.newBuilder()
                    .withCollectionName(collection)
                    .withDescription("historical event vectors")
                    .addFieldType(FieldType.newBuilder()
                            .withName("id").withDataType(DataType.Int64)
                            .withPrimaryKey(true).withAutoID(true).build())
                    .addFieldType(FieldType.newBuilder()
                            .withName("user_id").withDataType(DataType.VarChar)
                            .withMaxLength(64).build())
                    .addFieldType(FieldType.newBuilder()
                            .withName("event_id").withDataType(DataType.VarChar)
                            .withMaxLength(64).build())
                    .addFieldType(FieldType.newBuilder()
                            .withName("vector").withDataType(DataType.FloatVector)
                            .withDimension(dim).build())
                    .build();
            check(client.createCollection(create), "createCollection");

            CreateIndexParam index = CreateIndexParam.newBuilder()
                    .withCollectionName(collection).withFieldName("vector")
                    .withIndexType(IndexType.AUTOINDEX).withMetricType(MetricType.COSINE)
                    .withExtraParam("{}").build();
            check(client.createIndex(index), "createIndex");

            check(client.loadCollection(
                    LoadCollectionParam.newBuilder().withCollectionName(collection).withSyncLoad(true).build()),
                    "loadCollection");
            available = true;
        } catch (Exception ex) {
            log.warn("milvus ensureCollection failed for {}: {}", collection, ex.getMessage());
            available = false;
        }
    }

    @Override
    public long insert(String eventId, String userId, float[] vector) {
        if (!isAvailable()) {
            throw new IllegalStateException("milvus unavailable");
        }
        ensureCollection();
        if (!isAvailable()) {
            throw new IllegalStateException("milvus unavailable after ensureCollection");
        }
        JsonObject row = new JsonObject();
        row.addProperty("user_id", userId);
        row.addProperty("event_id", eventId);
        JsonArray arr = new JsonArray();
        for (float v : vector) {
            arr.add(v);
        }
        row.add("vector", arr);
        try {
            InsertRowsParam param = InsertRowsParam.newBuilder()
                    .withCollectionName(collection)
                    .withRows(List.of(row))
                    .build();
            R<InsertResponse> resp = client.insert(param);
            check(resp, "insert");
            InsertResponse data = resp.getData();
            if (data == null || data.getInsertIds() == null || data.getInsertIds().isEmpty()) {
                throw new IllegalStateException("milvus insert returned no ids");
            }
            return ((Number) data.getInsertIds().get(0)).longValue();
        } catch (Exception ex) {
            available = false;
            throw ex;
        }
    }

    @Override
    public List<String> search(String userId, float[] vector, int topK) {
        if (!isAvailable()) {
            throw new IllegalStateException("milvus unavailable");
        }
        ensureCollection();
        if (!isAvailable()) {
            throw new IllegalStateException("milvus unavailable after ensureCollection");
        }
        List<Float> vec = new ArrayList<>(vector.length);
        for (float v : vector) {
            vec.add(v);
        }
        try {
            SearchSimpleParam param = SearchSimpleParam.newBuilder()
                    .withCollectionName(collection)
                    .withVectors(List.of(vec))
                    .withFilter("user_id == \"" + userId + "\"")
                    .withOutputFields(List.of("event_id"))
                    .withLimit((long) topK)
                    .withConsistencyLevel(ConsistencyLevelEnum.STRONG)
                    .build();
            R<SearchResponse> resp = client.search(param);
            check(resp, "search");
            SearchResponse data = resp.getData();
            if (data == null || data.getRowRecords() == null) {
                return List.of();
            }
            List<String> ids = new ArrayList<>();
            for (QueryResultsWrapper.RowRecord record : data.getRowRecords()) {
                Object value = record.get("event_id");
                if (value != null) {
                    ids.add(value.toString());
                }
            }
            return ids;
        } catch (Exception ex) {
            available = false;
            throw ex instanceof RuntimeException re ? re : new RuntimeException(ex);
        }
    }

    /** 测试清理用：删除集合（不存在时忽略错误）。 */
    void dropCollection() {
        if (client == null) {
            return;
        }
        try {
            client.dropCollection(DropCollectionParam.newBuilder().withCollectionName(collection).build());
        } catch (Exception ignore) {
            // 集合不存在或连接失败均忽略，由后续 ensureCollection 重建
        }
    }

    private static void check(R<?> r, String action) {
        if (r == null) {
            throw new IllegalStateException("milvus null response: " + action);
        }
        if (r.getException() != null) {
            throw new IllegalStateException("milvus " + action + " failed: " + r.getMessage(), r.getException());
        }
    }
}
