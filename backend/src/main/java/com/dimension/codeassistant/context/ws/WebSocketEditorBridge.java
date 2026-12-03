package com.dimension.codeassistant.context.ws;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import com.dimension.codeassistant.context.EditorBridge;
import com.dimension.codeassistant.context.EditorBridgeException;
import com.dimension.codeassistant.context.model.CursorContext;
import com.dimension.codeassistant.context.model.InsertResult;
import com.dimension.codeassistant.context.model.Position;
import com.dimension.codeassistant.context.model.ProjectSymbol;
import com.dimension.codeassistant.context.model.RegisterResult;
import com.dimension.codeassistant.context.model.Selection;
import com.dimension.codeassistant.context.model.UiRegistration;
import com.dimension.codeassistant.context.model.VariableSpec;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 通过 WebSocket 连接真实 editor-host。连接惰性建立，调用失败明确抛出，不做静默降级。
 */
@Component
public class WebSocketEditorBridge implements EditorBridge {

    private static final Logger log = LoggerFactory.getLogger(WebSocketEditorBridge.class);
    private static final Duration CALL_TIMEOUT = Duration.ofSeconds(5);

    private final ObjectMapper objectMapper;
    private final String wsUrl;
    private final HttpClient httpClient = HttpClient.newHttpClient();
    private final AtomicLong sequence = new AtomicLong();
    private final Map<String, CompletableFuture<JsonNode>> pending = new ConcurrentHashMap<>();
    private final StringBuilder receiveBuffer = new StringBuilder();

    private volatile WebSocket socket;

    public WebSocketEditorBridge(ObjectMapper objectMapper,
                                 @Value("${assistant.editor.ws-url:ws://127.0.0.1:7070/editor}") String wsUrl) {
        this.objectMapper = objectMapper;
        this.wsUrl = wsUrl;
    }

    @Override
    public CursorContext getCursorContext() {
        return objectMapper.convertValue(call("getCursorContext", null), CursorContext.class);
    }

    @Override
    public Selection getSelection() {
        return objectMapper.convertValue(call("getSelection", null), Selection.class);
    }

    @Override
    public List<ProjectSymbol> listProjectSymbols() {
        JsonNode result = call("listProjectSymbols", null);
        return objectMapper.convertValue(result, new TypeReference<List<ProjectSymbol>>() {
        });
    }

    @Override
    public InsertResult insertAt(Position position, String code) {
        ObjectNode payload = objectMapper.createObjectNode();
        payload.set("position", objectMapper.valueToTree(position));
        payload.put("code", code);
        return objectMapper.convertValue(call("insertAt", payload), InsertResult.class);
    }

    @Override
    public InsertResult replaceRange(Position start, Position end, String code) {
        ObjectNode payload = objectMapper.createObjectNode();
        payload.set("start", objectMapper.valueToTree(start));
        payload.set("end", objectMapper.valueToTree(end));
        payload.put("code", code);
        return objectMapper.convertValue(call("replaceRange", payload), InsertResult.class);
    }

    @Override
    public RegisterResult registerVariable(VariableSpec spec) {
        return objectMapper.convertValue(call("registerVariable", spec), RegisterResult.class);
    }

    @Override
    public RegisterResult registerPsdUi(UiRegistration registration) {
        return objectMapper.convertValue(call("registerPsdUi", registration), RegisterResult.class);
    }

    @Override
    public boolean unregisterVariable(String name) {
        ObjectNode payload = objectMapper.createObjectNode();
        payload.put("name", name);
        return call("unregisterVariable", payload).path("removed").asBoolean(false);
    }

    @Override
    public String getDocument() {
        return call("getDocument", null).path("content").asText();
    }

    @Override
    public String getScope() {
        return call("getScope", null).path("scope").asText("");
    }

    @Override
    public void setScope(String scope) {
        ObjectNode payload = objectMapper.createObjectNode();
        payload.put("scope", scope == null ? "" : scope);
        call("setScope", payload);
    }

    public String wsUrl() {
        return wsUrl;
    }

    private JsonNode call(String op, Object payload) {
        String id = Long.toString(sequence.incrementAndGet());
        ObjectNode message = objectMapper.createObjectNode();
        message.put("id", id);
        message.put("op", op);
        message.set("payload", payload == null ? objectMapper.createObjectNode() : objectMapper.valueToTree(payload));

        CompletableFuture<JsonNode> future = new CompletableFuture<>();
        pending.put(id, future);
        try {
            ensureConnected().sendText(objectMapper.writeValueAsString(message), true).join();
            JsonNode response = future.get(CALL_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            if (!response.path("ok").asBoolean(false)) {
                String error = response.path("error").asText("EDITOR_ERROR");
                throw new EditorBridgeException(error, "editor rejected " + op + ": " + error);
            }
            return response.path("result");
        } catch (EditorBridgeException ex) {
            throw ex;
        } catch (java.util.concurrent.TimeoutException ex) {
            throw new EditorBridgeException("EDITOR_TIMEOUT", "editor did not respond to " + op);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new EditorBridgeException("EDITOR_INTERRUPTED", "interrupted while calling editor");
        } catch (Exception ex) {
            throw new EditorBridgeException("EDITOR_UNAVAILABLE", "failed to call editor " + wsUrl + ": " + ex.getMessage());
        } finally {
            pending.remove(id);
        }
    }

    private synchronized WebSocket ensureConnected() {
        if (socket != null && !socket.isOutputClosed()) {
            return socket;
        }
        try {
            socket = httpClient.newWebSocketBuilder()
                    .connectTimeout(Duration.ofSeconds(3))
                    .buildAsync(URI.create(wsUrl), new Listener())
                    .get(5, TimeUnit.SECONDS);
            log.info("connected to editor-host at {}", wsUrl);
            return socket;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new EditorBridgeException("EDITOR_INTERRUPTED", "interrupted while connecting to editor");
        } catch (Exception ex) {
            throw new EditorBridgeException("EDITOR_UNAVAILABLE", "cannot connect to editor-host " + wsUrl);
        }
    }

    private void dispatch(String message) {
        try {
            JsonNode node = objectMapper.readTree(message);
            String id = node.path("id").asText(null);
            if (id == null) {
                return;
            }
            CompletableFuture<JsonNode> future = pending.get(id);
            if (future != null) {
                future.complete(node);
            }
        } catch (Exception ex) {
            log.warn("invalid message from editor-host: {}", message, ex);
        }
    }

    private void failAll(Throwable cause) {
        pending.forEach((id, future) -> future.completeExceptionally(cause));
        pending.clear();
    }

    @PreDestroy
    void close() {
        WebSocket current = socket;
        if (current != null) {
            try {
                current.sendClose(WebSocket.NORMAL_CLOSURE, "shutdown").join();
            } catch (RuntimeException ignored) {
                current.abort();
            }
        }
    }

    private final class Listener implements WebSocket.Listener {

        @Override
        public void onOpen(WebSocket webSocket) {
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            synchronized (receiveBuffer) {
                receiveBuffer.append(data);
                if (last) {
                    String message = receiveBuffer.toString();
                    receiveBuffer.setLength(0);
                    dispatch(message);
                }
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            failAll(error);
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            failAll(new EditorBridgeException("EDITOR_CLOSED", "editor-host closed: " + reason));
            return null;
        }
    }
}
