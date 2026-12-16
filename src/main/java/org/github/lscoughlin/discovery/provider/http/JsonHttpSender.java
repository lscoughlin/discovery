package org.github.lscoughlin.discovery.provider.http;

import java.net.http.HttpRequest;
import java.util.concurrent.CompletableFuture;
import tools.jackson.databind.JsonNode;

@FunctionalInterface
public interface JsonHttpSender {
    CompletableFuture<JsonNode> send(HttpRequest request);
}
