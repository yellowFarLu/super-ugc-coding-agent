package com.dimension.codeassistant.memory.history;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import io.milvus.orm.iterator.QueryIterator;
import io.milvus.response.QueryResultsWrapper.RowRecord;
import io.milvus.v2.client.ConnectConfig;
import io.milvus.v2.client.MilvusClientV2;
import io.milvus.v2.common.ConsistencyLevel;
import io.milvus.v2.common.DataType;
import io.milvus.v2.common.IndexParam;
import io.milvus.v2.service.collection.request.CreateCollectionReq;
import io.milvus.v2.service.collection.request.HasCollectionReq;
import io.milvus.v2.service.collection.request.LoadCollectionReq;
import io.milvus.v2.service.vector.request.QueryIteratorReq;
import io.milvus.v2.service.vector.request.SearchReq;
import io.milvus.v2.service.vector.request.UpsertReq;
import io.milvus.v2.service.vector.request.data.FloatVec;
import io.milvus.v2.service.vector.response.SearchResp;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class MilvusHistoricalEventStore implements HistoricalEventStore, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(MilvusHistoricalEventStore.class);
    private static final Gson GSON = new Gson();
    private static final List<String> VECTOR_ROW_FIELDS = List.of(
            "event_id", "parent_id", "user_id", "session_id", "task_id", "project_id", "intent",
            "is_active", "vector");

    private final JdbcHistoricalEventMetadataStore metadataStore;
    private final EmbeddingClient embeddingClient;
    private final String uri;
    private final String database;
    private final String collection;
    private final int dimension;

    private MilvusClientV2 client;
    private boolean ready;

    public MilvusHistoricalEventStore(
            JdbcHistoricalEventMetadataStore metadataStore,
            EmbeddingClient embeddingClient,
            @Value("${assistant.memory.history.milvus.uri:http://127.0.0.1:19530}") String uri,
            @Value("${assistant.memory.history.milvus.database:default}") String database,
            @Value("${assistant.memory.history.milvus.collection:ugc_agent_history}") String collection,
            @Value("${assistant.memory.history.embedding.dimension:1024}") int dimension) {
        this.metadataStore = metadataStore;
        this.embeddingClient = embeddingClient;
        this.uri = uri;
        this.database = database;
        this.collection = collection;
        this.dimension = dimension;
    }

    @Override
    public void saveParentWithChildren(HistoricalEvent parent, List<HistoricalEvent> children,
                                       List<float[]> childVectors) {
        validateFamily(parent, children, childVectors);
        metadataStore.saveParentWithChildren(parent, children);
        try {
            ensureReady();
            List<JsonObject> rows = new ArrayList<>();
            for (int i = 0; i < children.size(); i++) {
                rows.add(vectorRow(children.get(i), childVectors.get(i)));
            }
            if (!rows.isEmpty()) {
                client().upsert(UpsertReq.builder().collectionName(collection).data(rows).build());
            }
            metadataStore.markIndexStatus(parent.eventId(), "INDEXED");
        } catch (Exception ex) {
            metadataStore.markIndexStatus(parent.eventId(), "INDEX_FAILED");
            log.warn("historical event indexing degraded for eventId={}: {}", parent.eventId(), ex.toString());
        }
    }

    @Override
    public List<HistoricalEvent> search(HistoricalEventQuery query) {
        try {
            return searchForPrompt(query);
        } catch (Exception ex) {
            log.warn("historical event recall degraded: {}", ex.toString());
            return List.of();
        }
    }

    @Override
    public List<HistoricalEvent> searchForPrompt(HistoricalEventQuery query) {
        float[] queryVector = embeddingClient.embed(query.intent());
        if (queryVector.length != dimension) {
            throw new IllegalStateException("Embedding 维度不匹配：配置=" + dimension + "，实际=" + queryVector.length);
        }
        ensureReady();
        int candidateLimit = Math.min(1000, Math.max(50, query.limit() * 20));
        SearchResp response = client().search(SearchReq.builder()
                .collectionName(collection)
                .annsField("vector")
                .metricType(IndexParam.MetricType.COSINE)
                .data(List.of(new FloatVec(queryVector)))
                .filter(scopeFilter(query))
                .outputFields(List.of("parent_id"))
                .groupByFieldName("parent_id")
                .groupSize(1)
                .strictGroupSize(false)
                .topK(candidateLimit)
                .consistencyLevel(ConsistencyLevel.STRONG)
                .build());
        if (response.getSearchResults().isEmpty()) {
            return List.of();
        }
        Set<String> parentIds = new LinkedHashSet<>();
        for (SearchResp.SearchResult result : response.getSearchResults().get(0)) {
            Object parentId = result.getEntity().get("parent_id");
            if (parentId != null) {
                parentIds.add(parentId.toString());
            }
        }
        return metadataStore.findActiveParents(new ArrayList<>(parentIds), query);
    }

    @Override
    public boolean deactivate(String eventId, String userId) {
        HistoricalEvent parent = metadataStore.deactivate(eventId, userId);
        if (parent == null) {
            return false;
        }
        if (!parent.active() && "DEACTIVATED".equals(parent.indexStatus())) {
            return true;
        }
        try {
            ensureReady();
            deactivateVectorRows(eventId, userId);
            metadataStore.markIndexStatus(eventId, "DEACTIVATED");
        } catch (Exception ex) {
            ready = false;
            log.warn("historical event vector deactivation remains pending for eventId={}: {}",
                    eventId, ex.toString());
        }
        return true;
    }

    private void deactivateVectorRows(String eventId, String userId) {
        QueryIterator iterator = client().queryIterator(QueryIteratorReq.builder()
                .collectionName(collection)
                .expr("parent_id == " + quote(eventId) + " AND user_id == " + quote(userId))
                .outputFields(VECTOR_ROW_FIELDS)
                .batchSize(500)
                .consistencyLevel(ConsistencyLevel.STRONG)
                .build());
        try {
            while (true) {
                List<RowRecord> rows = iterator.next();
                if (rows.isEmpty()) {
                    return;
                }
                List<JsonObject> deactivated = new ArrayList<>();
                for (RowRecord row : rows) {
                    JsonObject value = GSON.toJsonTree(row.getFieldValues()).getAsJsonObject();
                    value.addProperty("is_active", false);
                    deactivated.add(value);
                }
                client().upsert(UpsertReq.builder().collectionName(collection).data(deactivated).build());
            }
        } finally {
            iterator.close();
        }
    }

    private void validateFamily(HistoricalEvent parent, List<HistoricalEvent> children, List<float[]> childVectors) {
        Objects.requireNonNull(parent, "parent");
        Objects.requireNonNull(children, "children");
        Objects.requireNonNull(childVectors, "childVectors");
        if (parent.parentId() != null) {
            throw new IllegalArgumentException("parent event must not have a parentId");
        }
        if (children.size() != childVectors.size()) {
            throw new IllegalArgumentException("children and childVectors must have the same size");
        }
        Set<String> eventIds = new HashSet<>();
        eventIds.add(parent.eventId());
        for (int i = 0; i < children.size(); i++) {
            HistoricalEvent child = children.get(i);
            if (child == null || !eventIds.add(child.eventId())) {
                throw new IllegalArgumentException("eventId conflict within parent/children");
            }
            if (!parent.eventId().equals(child.parentId())) {
                throw new IllegalArgumentException("child parentId does not match parent eventId");
            }
            if (!Objects.equals(parent.userId(), child.userId())
                    || !Objects.equals(parent.projectId(), child.projectId())
                    || !Objects.equals(parent.sessionId(), child.sessionId())
                    || !Objects.equals(parent.taskId(), child.taskId())) {
                throw new IllegalArgumentException("child identity does not match parent");
            }
            float[] vector = childVectors.get(i);
            if (vector == null || vector.length != dimension) {
                throw new IllegalArgumentException("child vector dimension does not match configuration");
            }
        }
    }

    private synchronized void ensureReady() {
        if (ready) {
            return;
        }
        MilvusClientV2 current = client();
        if (!current.hasCollection(HasCollectionReq.builder().collectionName(collection).build())) {
            CreateCollectionReq.CollectionSchema schema = CreateCollectionReq.CollectionSchema.builder()
                    .enableDynamicField(false)
                    .fieldSchemaList(List.of(
                            varcharField("event_id", 128, true),
                            varcharField("parent_id", 128, false),
                            varcharField("user_id", 64, false),
                            varcharField("session_id", 64, false),
                            varcharField("task_id", 64, false),
                            varcharField("project_id", 128, false),
                            varcharField("intent", 128, false),
                            CreateCollectionReq.FieldSchema.builder()
                                    .name("is_active").dataType(DataType.Bool).build(),
                            CreateCollectionReq.FieldSchema.builder()
                                    .name("vector").dataType(DataType.FloatVector).dimension(dimension).build()))
                    .build();
            IndexParam vectorIndex = IndexParam.builder()
                    .fieldName("vector")
                    .indexName("history_vector_hnsw")
                    .indexType(IndexParam.IndexType.HNSW)
                    .metricType(IndexParam.MetricType.COSINE)
                    .extraParams(Map.of("M", 16, "efConstruction", 200))
                    .build();
            current.createCollection(CreateCollectionReq.builder()
                    .collectionName(collection)
                    .collectionSchema(schema)
                    .indexParams(List.of(vectorIndex))
                    .consistencyLevel(ConsistencyLevel.STRONG)
                    .build());
        }
        current.loadCollection(LoadCollectionReq.builder().collectionName(collection).build());
        ready = true;
    }

    private synchronized MilvusClientV2 client() {
        if (client == null) {
            client = new MilvusClientV2(ConnectConfig.builder().uri(uri).dbName(database).build());
        }
        return client;
    }

    private JsonObject vectorRow(HistoricalEvent child, float[] vector) {
        JsonObject row = new JsonObject();
        row.addProperty("event_id", child.eventId());
        row.addProperty("parent_id", child.parentId());
        row.addProperty("user_id", child.userId());
        row.addProperty("session_id", child.sessionId());
        row.addProperty("task_id", child.taskId());
        row.addProperty("project_id", child.projectId());
        row.addProperty("intent", child.intent());
        row.addProperty("is_active", child.active());
        row.add("vector", GSON.toJsonTree(vector));
        return row;
    }

    private String scopeFilter(HistoricalEventQuery query) {
        StringBuilder filter = new StringBuilder("user_id == ").append(quote(query.userId()))
                .append(" AND is_active == true");
        if (!query.crossProject()) {
            filter.append(" AND project_id == ").append(quote(query.projectId()));
        }
        if (!query.crossSession()) {
            filter.append(" AND session_id == ").append(quote(query.sessionId()));
        }
        return filter.toString();
    }

    private static CreateCollectionReq.FieldSchema varcharField(String name, int maxLength, boolean primaryKey) {
        return CreateCollectionReq.FieldSchema.builder()
                .name(name).dataType(DataType.VarChar).maxLength(maxLength).isPrimaryKey(primaryKey)
                .build();
    }

    private static String quote(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    @Override
    public synchronized void close() {
        if (client != null) {
            client.close();
            client = null;
            ready = false;
        }
    }
}
