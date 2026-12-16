package org.github.lscoughlin.discovery.clarity;

import io.modelcontextprotocol.client.McpAsyncClient;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import org.github.lscoughlin.discovery.ClaritySearch;
import org.github.lscoughlin.discovery.SearchHit;
import org.github.lscoughlin.discovery.config.DiscoveryConfig;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;

public final class ClarityClient implements ClaritySearch {
    private final DiscoveryConfig.Clarity config;
    private final Path workingDirectory;
    private final Set<String> credentialVariables;
    private Connection current;
    private boolean closed;

    public ClarityClient(DiscoveryConfig.Clarity config, Path workingDirectory) {
        this(config, workingDirectory, Set.of());
    }

    public ClarityClient(DiscoveryConfig.Clarity config, Path workingDirectory, Set<String> credentialVariables) {
        this.config = config;
        this.workingDirectory = workingDirectory.toAbsolutePath();
        this.credentialVariables = Set.copyOf(credentialVariables);
    }

    @Override
    public CompletableFuture<List<SearchHit>> search(String index, String query, int topN, Duration remaining) {
        Duration budget = remaining.compareTo(config.timeout()) < 0 ? remaining : config.timeout();
        if (budget.isNegative() || budget.isZero()) {
            return CompletableFuture.failedFuture(new TimeoutException("Clarity search budget exhausted"));
        }
        var request = new CallToolRequest("search", Map.of(
                "index", index, "query", query, "top_n", topN, "syntax", "hybrid", "full_text", false));
        return Mono.defer(() -> {
            Connection connection = connection();
            return Mono.firstWithSignal(
                    connection.ready.then(Mono.defer(() -> connection.client.callTool(request))).map(ClarityClient::decode),
                    connection.ended.asMono().then(Mono.error(new IllegalStateException("Clarity session closed"))));
        }).timeout(budget).toFuture();
    }

    private synchronized Connection connection() {
        if (closed) {
            throw new IllegalStateException("Clarity client is closed");
        }
        if (current == null) {
            current = new Connection();
        }
        return current;
    }

    private void invalidate(Connection connection) {
        synchronized (this) {
            if (current != connection) {
                return;
            }
            current = null;
        }
        connection.close();
    }

    @Override
    public void close() {
        Connection connection;
        synchronized (this) {
            closed = true;
            connection = current;
            current = null;
        }
        if (connection != null) {
            connection.close();
        }
    }

    private static List<SearchHit> decode(CallToolResult result) {
        if (Boolean.TRUE.equals(result.isError())) {
            throw new IllegalStateException("Clarity search returned a tool error");
        }
        if (!(result.structuredContent() instanceof Map<?, ?> data)
                || !(data.get("hits") instanceof List<?> records)) {
            throw new IllegalStateException("Clarity search response is missing structured hits");
        }
        var hits = new ArrayList<SearchHit>(records.size());
        for (Object record : records) {
            if (!(record instanceof Map<?, ?> hit)
                    || !(hit.get("location") instanceof String location)
                    || !(hit.get("heading") instanceof String heading)
                    || !(hit.get("text") instanceof String text)
                    || !(hit.get("truncated") instanceof Boolean truncated)) {
                throw new IllegalStateException("Clarity search returned a malformed hit");
            }
            hits.add(new SearchHit(location, heading, text, truncated));
        }
        return List.copyOf(hits);
    }

    private final class Connection {
        private final Sinks.Empty<Void> ended = Sinks.empty();
        private final ClarityStdioTransport transport =
                new ClarityStdioTransport(config.command(), workingDirectory, credentialVariables, () -> invalidate(this));
        private final McpAsyncClient client = McpClient.async(transport)
                .requestTimeout(config.timeout()).initializationTimeout(config.timeout()).build();
        // Keep initialization running when an individual subscriber times out or cancels.
        private final Mono<Void> ready = client.initialize()
                .then().doOnError(error -> invalidate(this)).cache();

        private void close() {
            ended.tryEmitEmpty();
            transport.stop();
            client.close();
        }
    }
}
