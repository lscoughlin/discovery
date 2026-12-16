package org.github.lscoughlin.discovery.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.github.lscoughlin.discovery.provider.http.JdkJsonHttpSender;
import org.junit.jupiter.api.Test;

class JdkJsonHttpSenderTest {
    @Test
    void rejectsStatusAndMalformedBodiesWithoutDisclosingResponseContent() throws Exception {
        var server = localServer();
        server.createContext("/status", exchange -> {
            try (exchange) {
                var response = "private provider error".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(429, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.createContext("/invalid", exchange -> {
            try (exchange) {
                var response = "{ malformed private body".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, response.length);
                exchange.getResponseBody().write(response);
            }
        });
        server.start();
        try (var http = HttpClient.newHttpClient()) {
            var sender = new JdkJsonHttpSender(http);
            assertEquals("Provider HTTP status 429", failedMessage(sender, request(server, "/status", 2_000)));
            assertEquals("Invalid provider response", failedMessage(sender, request(server, "/invalid", 2_000)));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void appliesHttpTimeoutBeforeResponseHeaders() throws Exception {
        var server = localServer();
        var release = new CompletableFuture<Void>();
        server.createContext("/", exchange -> {
            try (exchange) {
                release.join();
            }
        });
        server.start();
        try (var http = HttpClient.newHttpClient()) {
            var sender = new JdkJsonHttpSender(http);
            assertEquals("Provider request failed", failedMessage(sender, request(server, "/", 100)));
        } finally {
            release.complete(null);
            server.stop(0);
        }
    }

    private static String failedMessage(JdkJsonHttpSender sender, HttpRequest request) {
        var error = assertThrows(ExecutionException.class,
                () -> sender.send(request).get(5, TimeUnit.SECONDS));
        assertTrue(error.getCause() instanceof IllegalStateException);
        return error.getCause().getMessage();
    }

    private static HttpRequest request(HttpServer server, String path, int timeoutMilliseconds) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path))
                .timeout(Duration.ofMillis(timeoutMilliseconds)).build();
    }

    private static HttpServer localServer() throws IOException {
        return HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    }
}
