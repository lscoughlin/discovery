package org.github.lscoughlin.discovery.provider;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.github.lscoughlin.discovery.provider.anthropic.AnthropicAdapter;
import org.github.lscoughlin.discovery.provider.http.JdkJsonHttpSender;
import org.github.lscoughlin.discovery.provider.openai.OpenAiAdapter;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

class DirectLoopbackTest {
    @Test void directProvidersUseNativeEnvelopesOverHttp() throws Exception {
        var json = new JsonMapper();
        var requests = new LinkedBlockingQueue<JsonNode>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            var body = json.readTree(exchange.getRequestBody().readAllBytes());
            requests.add(body);
            boolean anthropic = exchange.getRequestURI().getPath().equals("/anthropic");
            boolean expand = anthropic ? body.path("output_config").has("effort") : body.has("reasoning");
            String payload = expand ? "{\"queries\":[\"expanded\"]}" : "{\"indices\":[1,0]}";
            String response = anthropic
                ? json.writeValueAsString(java.util.Map.of("stop_reason", "end_turn", "content", List.of(java.util.Map.of("type", "text", "text", payload))))
                : json.writeValueAsString(java.util.Map.of("status", "completed", "output", List.of(java.util.Map.of("type", "message", "content", List.of(java.util.Map.of("type", "output_text", "text", payload))))));
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            try (var out = exchange.getResponseBody()) { out.write(bytes); }
        });
        server.start();
        try (var client = HttpClient.newHttpClient()) {
            var sender = new JdkJsonHttpSender(client);
            var base = "http://127.0.0.1:" + server.getAddress().getPort();
            var timeout = Duration.ofSeconds(5);
            var anthropic = new AnthropicAdapter(URI.create(base + "/anthropic"), "fixture", "anthropic-model", "high", sender);
            assertEquals(List.of("expanded"), anthropic.expand("question", timeout).join());
            var a = requests.poll(5, TimeUnit.SECONDS);
            assertEquals("anthropic-model", a.path("model").asString());
            assertEquals("question", a.path("messages").get(0).path("content").asString());
            assertEquals("high", a.path("output_config").path("effort").asString());
            assertEquals(List.of(1, 0), anthropic.rerank("question", List.of("excerpt-a", "excerpt-b"), 2, timeout).join());
            a = requests.poll(5, TimeUnit.SECONDS);
            assertTrue(a.path("output_config").path("effort").isMissingNode());
            var input = a.path("messages").get(0).path("content").asString();
            assertTrue(input.contains("question") && input.contains("excerpt-a") && input.contains("excerpt-b"));
            var openai = new OpenAiAdapter(URI.create(base + "/openai"), "fixture", "openai-model", "high", sender);
            assertEquals(List.of("expanded"), openai.expand("question", timeout).join());
            var o = requests.poll(5, TimeUnit.SECONDS);
            assertEquals("openai-model", o.path("model").asString());
            assertEquals("question", o.path("input").asString());
            assertEquals("high", o.path("reasoning").path("effort").asString());
            assertEquals(List.of(1, 0), openai.rerank("question", List.of("excerpt-a", "excerpt-b"), 2, timeout).join());
            o = requests.poll(5, TimeUnit.SECONDS);
            assertTrue(o.path("reasoning").isMissingNode());
            input = o.path("input").asString();
            assertTrue(input.contains("question") && input.contains("excerpt-a") && input.contains("excerpt-b"));
        } finally { server.stop(0); }
    }
}
