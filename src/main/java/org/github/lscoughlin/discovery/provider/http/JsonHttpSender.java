package org.github.lscoughlin.discovery.provider.http;
public interface JsonHttpSender { java.util.concurrent.CompletableFuture<tools.jackson.databind.JsonNode> send(java.net.http.HttpRequest request); }
