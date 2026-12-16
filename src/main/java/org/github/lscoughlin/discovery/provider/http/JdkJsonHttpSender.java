package org.github.lscoughlin.discovery.provider.http;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public final class JdkJsonHttpSender implements JsonHttpSender {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    private final HttpClient client;

    public JdkJsonHttpSender(HttpClient client) {
        this.client = client;
    }

    @Override
    public CompletableFuture<JsonNode> send(HttpRequest request) {
        var exchange = client.sendAsync(request, HttpResponse.BodyHandlers.ofString());
        var result = exchange.handle((response, failure) -> {
            if (failure != null) {
                throw new CompletionException(new IllegalStateException("Provider request failed"));
            }
            return read(response);
        });
        result.whenComplete((value, error) -> {
            if (result.isCancelled()) {
                exchange.cancel(true);
            }
        });
        return result;
    }

    private static JsonNode read(HttpResponse<String> response) {
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IllegalStateException("Provider HTTP status " + response.statusCode());
        }
        JsonNode node;
        try {
            node = JSON.readTree(response.body());
        } catch (JacksonException e) {
            throw new IllegalStateException("Invalid provider response");
        }
        if (node == null || !node.isObject()) {
            throw new IllegalStateException("Invalid provider response");
        }
        return node;
    }
}
