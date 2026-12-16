package org.github.lscoughlin.discovery.provider;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import org.github.lscoughlin.discovery.provider.http.JdkJsonHttpSender;
import org.github.lscoughlin.discovery.provider.openrouter.OpenRouterProvider;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

class ProviderLoopbackTest {
    @Test void openRouterRequestsUseRealHttpTransport() throws Exception {
        var json = new JsonMapper();
        var requests = new LinkedBlockingQueue<JsonNode>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            var body = json.readTree(exchange.getRequestBody().readAllBytes());
            requests.add(body);
            String response = exchange.getRequestURI().getPath().endsWith("rerank")
                ? "{\"results\":[{\"index\":1},{\"index\":0}]}"
                : body.path("reasoning").isMissingNode()
                    ? "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"{\\\"indices\\\":[1,0]}\"}}]}"
                    : "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"{\\\"queries\\\":[\\\"expanded\\\"]}\"}}]}";
            byte[] bytes = response.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (var out = exchange.getResponseBody()) { out.write(bytes); }
        });
        server.start();
        try (var client = HttpClient.newHttpClient()) {
            var provider = new OpenRouterProvider(URI.create("http://127.0.0.1:" + server.getAddress().getPort()), "fixture", new JdkJsonHttpSender(client));
            var timeout = Duration.ofSeconds(5);
            assertEquals(List.of("expanded"), provider.expander("vendor/model", "high").expand("question", timeout).join());
            var expansion = requests.take();
            assertEquals("vendor/model", expansion.path("model").asString());
            assertEquals("high", expansion.path("reasoning").path("effort").asString());
            assertEquals(List.of(1, 0), provider.chatReranker("vendor/chat").rerank("question", List.of("a", "b"), 2, timeout).join());
            var chat = requests.take();
            assertEquals("vendor/chat", chat.path("model").asString());
            assertTrue(chat.path("reasoning").isMissingNode());
            for (var model : List.of("qwen/qwen3-reranker-8b", "mongodb/rerank-3-lite", "cohere/rerank-v3.5")) {
                assertEquals(List.of(1, 0),
                        provider.nativeReranker(model).rerank("question", List.of("a", "b"), 2, timeout).join());
                var nativeRequest = requests.take();
                assertEquals(model, nativeRequest.path("model").asString());
                assertEquals("question", nativeRequest.path("query").asString());
                assertTrue(nativeRequest.path("reasoning").isMissingNode());
            }
        } finally { server.stop(0); }
    }
}
