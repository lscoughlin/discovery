package org.github.lscoughlin.discovery.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.github.lscoughlin.discovery.clarity.FakeClarity;
import org.github.lscoughlin.discovery.config.ConfigLoader;
import org.github.lscoughlin.discovery.config.DiscoveryConfig;
import org.github.lscoughlin.discovery.config.DiscoveryConfig.Clarity;
import org.github.lscoughlin.discovery.config.DiscoveryConfig.Expansion;
import org.github.lscoughlin.discovery.config.DiscoveryConfig.Mode;
import org.github.lscoughlin.discovery.config.DiscoveryConfig.Provider;
import org.github.lscoughlin.discovery.config.DiscoveryConfig.Reranking;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class DiscoveryPipelineIT {
    private static final JsonMapper JSON = new JsonMapper();
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final String ORIGINAL = "  original question  ";

    @TempDir
    Path cwd;

    @Test
    void openRouterConfigRunsParallelSearchAndReranksOriginalPassages() throws Exception {
        try (var provider = new ProviderFixture();
                var wire = start(config(Provider.OPENROUTER), provider, Map.of("OPENROUTER_API_KEY", "fixture"))) {
            wire.sendCall(3, Map.of("index", "fixture-index", "question", ORIGINAL));
            assertResult(wire.read());
            var expansion = provider.next();
            assertEquals("/api/v1/chat/completions", expansion.path());
            assertEquals("Bearer fixture", expansion.auth());
            assertEquals("minimal", expansion.body().at("/reasoning/effort").asString());
            assertEquals(ORIGINAL, expansion.body().at("/messages/1/content").asString());
            assertRerankRequest(provider.next());
        }
    }

    @Test
    void mixedProvidersUseIndependentCredentialsAndPayloads() throws Exception {
        try (var provider = new ProviderFixture();
                var wire = start(config(Provider.OPENAI), provider,
                        Map.of("OPENAI_API_KEY", "fixture-openai", "OPENROUTER_API_KEY", "fixture-router"))) {
            wire.sendCall(3, Map.of("index", "fixture-index", "question", ORIGINAL, "top_k", 2));
            assertResult(wire.read());
            var expansion = provider.next();
            assertEquals("/v1/responses", expansion.path());
            assertEquals("Bearer fixture-openai", expansion.auth());
            assertEquals(ORIGINAL, expansion.body().path("input").asString());
            assertEquals("low", expansion.body().at("/reasoning/effort").asString());
            var ranking = provider.next();
            assertEquals("Bearer fixture-router", ranking.auth());
            assertRerankRequest(ranking);
        }
    }

    @Test
    void configuredKeysOverrideProviderDefaultsIndependently() throws Exception {
        var path = Files.writeString(cwd.resolve("keys.yaml"), """
                clarity:
                  command: %s
                expand:
                  provider: openai
                  model: fixture-openai-model
                  reasoning_effort: low
                  api_key: "${DISCOVERY_EXPAND_TOKEN}"
                rerank:
                  provider: openrouter
                  model: cohere/rerank-v3.5
                  api_key: "fixture-from-config"
                """.formatted(JSON.writeValueAsString(FakeClarity.command())));
        var environment = Map.of("DISCOVERY_EXPAND_TOKEN", "fixture-from-env-reference",
                "OPENAI_API_KEY", "unused-openai-default", "OPENROUTER_API_KEY", "unused-router-default");
        var config = ConfigLoader.load(cwd, path, environment);
        try (var provider = new ProviderFixture(); var wire = start(config, provider, environment)) {
            wire.sendCall(3, Map.of("index", "fixture-index", "question", ORIGINAL));
            assertResult(wire.read());
            var expansion = provider.next();
            assertEquals("/v1/responses", expansion.path());
            assertEquals("Bearer fixture-from-env-reference", expansion.auth());
            var ranking = provider.next();
            assertEquals("Bearer fixture-from-config", ranking.auth());
            assertRerankRequest(ranking);
        }
    }

    @Test
    void invalidInputAndCancelledCallsDoNotStartClarity() throws Exception {
        var pidPath = cwd.resolve("clarity.pid");
        try (var provider = new ProviderFixture();
                var wire = start(config(Provider.OPENROUTER, FakeClarity.command(pidPath.toString())),
                        provider, Map.of("OPENROUTER_API_KEY", "fixture"))) {
            wire.sendCall(3, Map.of("index", "fixture-index", "question", ORIGINAL, "top_k", 0));
            var invalid = wire.read();
            assertTrue(invalid.has("error") || invalid.at("/result/isError").asBoolean());
            assertTrue(provider.requests.isEmpty());
            assertFalse(Files.exists(pidPath));

            wire.sendCall(4, Map.of("index", "fixture-index", "question", "hold expansion"));
            assertEquals("hold expansion", provider.next().body().at("/messages/1/content").asString());
            wire.send(Map.of("jsonrpc", "2.0", "method", "notifications/cancelled", "params", Map.of("requestId", 4)));
            wire.send(Map.of("jsonrpc", "2.0", "id", 5, "method", "tools/list"));
            assertEquals(5, wire.read().path("id").asInt());
            provider.release.complete(null);
            assertNull(wire.output.lines.poll(300, TimeUnit.MILLISECONDS), "cancelled call must not reply");
            assertFalse(Files.exists(pidPath), "cancelled research must not advance to search");
        }
    }

    private static void assertResult(JsonNode response) {
        var result = response.at("/result/structuredContent");
        assertEquals("used", result.path("query_expansion").asString());
        assertEquals("reranked", result.path("ranking").asString());
        assertFalse(result.path("partial_search").asBoolean());
        assertEquals("README.md", result.at("/hits/0/location").asString());
        assertEquals("doc.md:7", result.at("/hits/1/location").asString());
        assertEquals(ORIGINAL, result.at("/hits/1/text").asString());
        assertTrue(response.at("/result/content/1/text").asString().contains("doc.md:7"));
    }

    private static void assertRerankRequest(Request request) {
        assertEquals("/api/v1/rerank", request.path());
        assertEquals("cohere/rerank-v3.5", request.body().path("model").asString());
        assertEquals(ORIGINAL, request.body().path("query").asString());
        assertEquals(2, request.body().path("top_n").asInt());
        assertEquals(List.of("documents", "model", "query", "top_n"),
                request.body().propertyNames().stream().sorted().toList());
        assertEquals(ORIGINAL, request.body().at("/documents/0").asString());
        assertEquals("second", request.body().at("/documents/1").asString());
    }

    private static DiscoveryConfig config(Provider provider) {
        return config(provider, FakeClarity.command());
    }

    private static DiscoveryConfig config(Provider provider, List<String> command) {
        var model = provider == Provider.OPENROUTER ? "google/gemini-3.1-flash-lite" : "fixture-openai-model";
        var effort = provider == Provider.OPENROUTER ? "minimal" : "low";
        return new DiscoveryConfig(new Clarity(command, TIMEOUT),
                new Expansion(provider, model, Optional.of(effort), TIMEOUT),
                new Reranking(Provider.OPENROUTER, "cohere/rerank-v3.5", Mode.NATIVE, TIMEOUT));
    }

    private Wire start(DiscoveryConfig config, ProviderFixture provider, Map<String, String> environment)
            throws Exception {
        var input = new PipedInputStream();
        var toDiscovery = new PipedOutputStream(input);
        var fromDiscovery = new Frames();
        var base = provider.base();
        var endpoints = new Main.Endpoints(base, base.resolve("/v1/messages"), base.resolve("/v1/responses"));
        var result = new CompletableFuture<Void>();
        Thread.ofVirtual().start(() -> {
            try {
                Main.serve(cwd, config, environment, endpoints, input, fromDiscovery);
                result.complete(null);
            } catch (Exception e) {
                result.completeExceptionally(e);
            }
        });
        var wire = new Wire(toDiscovery, fromDiscovery, result);
        wire.send(Map.of("jsonrpc", "2.0", "id", 1, "method", "initialize",
                "params", Map.of("protocolVersion", "2025-03-26", "capabilities", Map.of(),
                        "clientInfo", Map.of("name", "fixture", "version", "1"))));
        var initialize = wire.read().path("result");
        assertEquals("discovery", initialize.at("/serverInfo/name").asString());
        assertTrue(initialize.path("instructions").asString().contains("Use research"));
        assertTrue(initialize.path("instructions").asString().contains("Cite returned hit locations"));
        wire.send(Map.of("jsonrpc", "2.0", "method", "notifications/initialized"));
        wire.send(Map.of("jsonrpc", "2.0", "id", 2, "method", "tools/list"));
        var tools = wire.read().at("/result/tools");
        assertEquals(1, tools.size());
        assertEquals("research", tools.at("/0/name").asString());
        assertTrue(tools.at("/0/annotations/readOnlyHint").asBoolean());
        assertTrue(tools.at("/0/description").asString().contains("hits[].location"));
        assertTrue(tools.at("/0/description").asString().contains("partial_search=true"));
        assertTrue(tools.at("/0/inputSchema/properties/index/description").asString().contains(".clarity/config.yaml"));
        assertTrue(tools.at("/0/inputSchema/properties/question/description").asString().contains("natural language"));
        assertEquals(5, tools.at("/0/inputSchema/properties/top_k/default").asInt());
        return wire;
    }

    private record Wire(OutputStream input, Frames output, CompletableFuture<Void> done) implements AutoCloseable {
        void sendCall(int id, Map<String, Object> arguments) throws IOException {
            send(Map.of("jsonrpc", "2.0", "id", id, "method", "tools/call",
                    "params", Map.of("name", "research", "arguments", arguments)));
        }

        void send(Object message) throws IOException {
            input.write((JSON.writeValueAsString(message) + "\n").getBytes(StandardCharsets.UTF_8));
            input.flush();
        }

        JsonNode read() throws InterruptedException {
            var line = output.lines.poll(8, TimeUnit.SECONDS);
            assertNotNull(line, "Discovery did not reply");
            return JSON.readTree(line);
        }

        @Override
        public void close() throws Exception {
            input.close();
            done.get(8, TimeUnit.SECONDS);
        }
    }

    private static final class Frames extends OutputStream {
        private final ByteArrayOutputStream pending = new ByteArrayOutputStream();
        private final LinkedBlockingQueue<String> lines = new LinkedBlockingQueue<>();

        @Override
        public void write(int character) {
            if (character == '\n') {
                lines.add(pending.toString(StandardCharsets.UTF_8));
                pending.reset();
            } else {
                pending.write(character);
            }
        }
    }

    private record Request(String path, String auth, JsonNode body) {}

    private static final class ProviderFixture implements AutoCloseable {
        private final HttpServer server;
        private final LinkedBlockingQueue<Request> requests = new LinkedBlockingQueue<>();
        private final CompletableFuture<Void> release = new CompletableFuture<>();

        private ProviderFixture() throws IOException {
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", this::handle);
            server.start();
        }

        URI base() {
            return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        }

        Request next() throws InterruptedException {
            var request = requests.poll(8, TimeUnit.SECONDS);
            assertNotNull(request, "Expected provider call");
            return request;
        }

        private void handle(HttpExchange exchange) throws IOException {
            try (exchange) {
                var body = JSON.readTree(exchange.getRequestBody().readAllBytes());
                var path = exchange.getRequestURI().getPath();
                requests.add(new Request(path, exchange.getRequestHeaders().getFirst("Authorization"), body));
                String variants = JSON.writeValueAsString(Map.of("queries", List.of("barrier-1", "barrier-2")));
                Map<?, ?> response;
                if (path.equals("/api/v1/chat/completions")) {
                    if ("hold expansion".equals(body.at("/messages/1/content").asString())) {
                        release.completeOnTimeout(null, 5, TimeUnit.SECONDS).join();
                    }
                    response = Map.of("choices", List.of(Map.of("finish_reason", "stop",
                            "message", Map.of("content", variants))));
                } else if (path.equals("/v1/responses")) {
                    response = Map.of("status", "completed", "output", List.of(Map.of("type", "message",
                            "content", List.of(Map.of("type", "output_text", "text", variants)))));
                } else {
                    response = Map.of("results", List.of(Map.of("index", 1), Map.of("index", 0)));
                }
                var bytes = JSON.writeValueAsBytes(response);
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        }

        @Override
        public void close() {
            release.complete(null);
            server.stop(0);
        }
    }
}
