package org.github.lscoughlin.discovery.provider.http;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.concurrent.CompletableFuture;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public final class JdkJsonHttpSender implements JsonHttpSender {
    private final HttpClient client;
    private final JsonMapper mapper = new JsonMapper();
    public JdkJsonHttpSender(HttpClient client) { this.client = client; }
    public CompletableFuture<JsonNode> send(HttpRequest request) {
        var exchange = client.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        var result = new CompletableFuture<JsonNode>();
        exchange.whenComplete((response, failure) -> {
            if (failure != null) { result.completeExceptionally(new IllegalStateException("Provider request failed")); return; }
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                result.completeExceptionally(new IllegalStateException("Provider HTTP status " + response.statusCode())); return;
            }
            try {
                JsonNode node = mapper.readTree(response.body());
                if (node == null || !node.isObject()) throw new IllegalArgumentException();
                result.complete(node);
            } catch (Exception e) { result.completeExceptionally(new IllegalStateException("Invalid provider response")); }
        });
        result.whenComplete((v, e) -> { if (result.isCancelled()) exchange.cancel(true); });
        return result;
    }
}
