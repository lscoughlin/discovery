package org.github.lscoughlin.discovery.provider.openrouter;

import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import org.github.lscoughlin.discovery.QueryExpander;
import org.github.lscoughlin.discovery.Reranker;
import org.github.lscoughlin.discovery.provider.http.JsonHttpSender;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public final class OpenRouterProvider {
    private static final JsonMapper JSON = new JsonMapper();
    private final URI base;
    private final String key;
    private final JsonHttpSender sender;
    public OpenRouterProvider(URI base, String key, JsonHttpSender sender) { this.base = base; this.key = key; this.sender = sender; }
    public QueryExpander expander(String model, String effort) {
        return (question, remaining) -> map(chat(model, effort, "Generate up to three focused search queries.", question, "queries", "string", remaining), n -> strings(n, "queries"));
    }
    public Reranker chatReranker(String model) {
        return (question, excerpts, limit, remaining) -> map(chat(model, null, "Rank the indexed excerpts by relevance. Return the requested number of indices.", JSON.writeValueAsString(Map.of("question", question, "excerpts", excerpts, "limit", limit)), "indices", "integer", remaining), n -> integers(n.path("indices")));
    }
    public Reranker nativeReranker(String model) {
        return (question, excerpts, limit, remaining) -> map(send("/api/v1/rerank", Map.of("model", model, "query", question, "documents", excerpts, "top_n", limit), remaining), n -> {
            var results = n.path("results"); if (!results.isArray()) throw new IllegalStateException("Invalid provider response");
            List<Integer> indices = new ArrayList<>(); for (var item : results) indices.add(integer(item.path("index"))); return indices;
        });
    }
    private CompletableFuture<JsonNode> chat(String model, String effort, String instruction, String payload, String field, String type, Duration remaining) {
        var body = new java.util.LinkedHashMap<String,Object>();
        body.put("model", model);
        body.put("messages", List.of(Map.of("role", "system", "content", instruction), Map.of("role", "user", "content", payload)));
        body.put("response_format", Map.of("type", "json_schema", "json_schema", Map.of("name", field, "strict", true, "schema", Map.of("type", "object", "properties", Map.of(field, Map.of("type", "array", "items", Map.of("type", type))), "required", List.of(field), "additionalProperties", false))));
        if (effort != null) { body.put("reasoning", Map.of("effort", effort)); body.put("provider", Map.of("require_parameters", true)); }
        return map(send("/api/v1/chat/completions", body, remaining), n -> {
            var choices = n.path("choices"); if (!choices.isArray() || choices.isEmpty()) throw new IllegalStateException("Invalid provider response");
            var choice = choices.get(0); var message = choice.path("message");
            if (!"stop".equals(choice.path("finish_reason").asString()) || !message.path("refusal").isMissingNode() && !message.path("refusal").isNull() || !message.path("content").isTextual()) throw new IllegalStateException("Invalid provider response");
            try { var content = JSON.readTree(message.path("content").asString()); if (!content.isObject()) throw new IllegalArgumentException(); return content; } catch (Exception e) { throw new IllegalStateException("Invalid provider response"); }
        });
    }
    private CompletableFuture<JsonNode> send(String path, Object body, Duration remaining) {
        if (key == null || key.isBlank()) return CompletableFuture.failedFuture(new IllegalStateException("Missing provider credential"));
        if (remaining.isZero() || remaining.isNegative()) return CompletableFuture.failedFuture(new IllegalStateException("Provider deadline expired"));
        var request = HttpRequest.newBuilder(base.resolve(path)).timeout(remaining).header("Authorization", "Bearer " + key).header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body))).build();
        return sender.send(request);
    }
    private static <T, U> CompletableFuture<U> map(CompletableFuture<T> source, Function<T, U> mapper) {
        var result = source.thenApply(mapper);
        result.whenComplete((value, failure) -> { if (result.isCancelled()) source.cancel(true); });
        return result;
    }
    private static List<String> strings(JsonNode n, String field) { var a = n.path(field); if (!a.isArray()) throw new IllegalStateException("Invalid provider response"); List<String> out = new ArrayList<>(); for (var v : a) { if (!v.isTextual()) throw new IllegalStateException("Invalid provider response"); out.add(v.asString()); } return out; }
    private static List<Integer> integers(JsonNode a) { if (!a.isArray()) throw new IllegalStateException("Invalid provider response"); List<Integer> out = new ArrayList<>(); for (var v : a) out.add(integer(v)); return out; }
    private static int integer(JsonNode n) { if (!n.isIntegralNumber() || !n.canConvertToInt()) throw new IllegalStateException("Invalid provider response"); return n.intValue(); }
}
