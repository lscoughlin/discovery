package org.github.lscoughlin.discovery.mcp;

import io.modelcontextprotocol.json.TypeRef;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.JSONRPCMessage;
import io.modelcontextprotocol.spec.McpSchema.JSONRPCNotification;
import io.modelcontextprotocol.spec.McpSchema.JSONRPCRequest;
import io.modelcontextprotocol.spec.McpServerSession;
import io.modelcontextprotocol.spec.McpServerTransport;
import io.modelcontextprotocol.spec.McpServerTransportProvider;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.Disposable;
import reactor.core.Disposables;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

/** Stdio framing and cancellation for the SDK's single server session. */
final class CancellableStdioTransport implements McpServerTransportProvider, McpServerTransport {
    private static final Logger LOG = LoggerFactory.getLogger(CancellableStdioTransport.class);
    private static final int MAX_FRAME_CHARS = 1024 * 1024;
    private static final JacksonMcpJsonMapper JSON = new JacksonMcpJsonMapper(new JsonMapper());

    private final InputStream input;
    private final OutputStream output;
    private final Map<Object, Disposable.Swap> calls = new ConcurrentHashMap<>();
    private final AtomicBoolean closed = new AtomicBoolean();
    private McpServerSession session;

    CancellableStdioTransport(InputStream input, OutputStream output) {
        this.input = input;
        this.output = output;
    }

    @Override
    public void setSessionFactory(McpServerSession.Factory factory) {
        session = factory.create(this);
    }

    void serve() throws IOException {
        var reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
        try {
            var frame = new StringBuilder();
            int character;
            while (!closed.get() && (character = reader.read()) != -1) {
                if (character == '\n') {
                    receive(frame.toString());
                    frame.setLength(0);
                } else {
                    if (frame.length() >= MAX_FRAME_CHARS) {
                        throw new IOException("MCP input exceeded the frame size limit");
                    }
                    frame.append((char) character);
                }
            }
        } finally {
            close();
        }
    }

    private void receive(String frame) {
        if (frame.isBlank()) {
            return;
        }
        JSONRPCMessage message;
        try {
            message = McpSchema.deserializeJsonRpcMessage(JSON, frame);
        } catch (IOException | RuntimeException e) {
            LOG.atWarn().log("Discarded malformed MCP input");
            return;
        }
        if (message instanceof JSONRPCNotification notification && "notifications/cancelled".equals(notification.method())) {
            if (notification.params() instanceof Map<?, ?> params && params.get("requestId") != null) {
                var call = calls.remove(params.get("requestId"));
                if (call != null) {
                    call.dispose();
                }
            }
            return;
        }
        if (message instanceof JSONRPCRequest request && request.id() != null) {
            var call = Disposables.swap();
            if (calls.putIfAbsent(request.id(), call) == null) {
                if (closed.get()) {
                    calls.remove(request.id(), call);
                    call.dispose();
                } else {
                    call.update(session.handle(message)
                            .doFinally(signal -> calls.remove(request.id(), call))
                            .subscribe(ignored -> {}, error -> LOG.atWarn().log("MCP request handling failed")));
                }
            }
        } else {
            session.handle(message).subscribe(ignored -> {}, error -> LOG.atWarn().log("MCP message handling failed"));
        }
    }

    @Override
    public Mono<Void> notifyClients(String method, Object params) {
        return session.sendNotification(method, params);
    }

    @Override
    public Mono<Void> sendMessage(JSONRPCMessage message) {
        return Mono.fromRunnable(() -> {
            synchronized (output) {
                if (closed.get()) {
                    return;
                }
                try {
                    var bytes = (JSON.writeValueAsString(message) + "\n").getBytes(StandardCharsets.UTF_8);
                    output.write(bytes);
                    output.flush();
                } catch (IOException e) {
                    throw new IllegalStateException("MCP output closed");
                }
            }
        });
    }

    @Override
    public <T> T unmarshalFrom(Object data, TypeRef<T> typeRef) {
        return JSON.convertValue(data, typeRef);
    }

    @Override
    public List<String> protocolVersions() {
        return McpServerTransportProvider.super.protocolVersions();
    }

    @Override
    public Mono<Void> closeGracefully() {
        return Mono.fromRunnable(this::close);
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            calls.values().forEach(Disposable::dispose);
            calls.clear();
        }
    }
}
