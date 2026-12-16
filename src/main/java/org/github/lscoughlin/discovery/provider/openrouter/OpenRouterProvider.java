package org.github.lscoughlin.discovery.provider.openrouter;

import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import org.github.lscoughlin.discovery.QueryExpander;
import org.github.lscoughlin.discovery.Reranker;
import org.github.lscoughlin.discovery.provider.http.JsonHttpSender;
import org.github.lscoughlin.discovery.provider.structured.StructuredOutput;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public final class OpenRouterProvider {
    private static final JsonMapper JSON = new JsonMapper();

    private final URI base;
    private final String key;
    private final JsonHttpSender sender;

    public OpenRouterProvider(URI base, String key, JsonHttpSender sender) {
        this.base = base;
        this.key = key;
        this.sender = sender;
    }

    public QueryExpander expander(String model, String effort) {
        return (question, remaining) -> chat(model, effort, StructuredOutput.EXPAND_INSTRUCTION,
                question, "queries", "string", remaining, StructuredOutput::queries);
    }

    public Reranker chatReranker(String model) {
        return (question, excerpts, limit, remaining) -> chat(model, null, StructuredOutput.RANK_INSTRUCTION,
                StructuredOutput.rankInput(question, excerpts, limit), "indices", "integer", remaining,
                StructuredOutput::indices);
    }

    public Reranker nativeReranker(String model) {
        return (question, excerpts, limit, remaining) -> StructuredOutput.map(send("/api/v1/rerank",
                Map.of("model", model, "query", question, "documents", excerpts, "top_n", limit), remaining),
                OpenRouterProvider::nativeIndices);
    }

    private <T> CompletableFuture<T> chat(String model, String effort, String instruction, String input,
            String field, String itemType, Duration remaining, Function<String, T> decode) {
        var body = new LinkedHashMap<String, Object>();
        body.put("model", model);
        body.put("messages", List.of(Map.of("role", "system", "content", instruction),
                Map.of("role", "user", "content", input)));
        body.put("response_format", Map.of("type", "json_schema", "json_schema", Map.of(
                "name", field, "strict", true, "schema", StructuredOutput.schema(field, itemType))));
        body.put("provider", Map.of("require_parameters", true));
        if (effort != null) {
            body.put("reasoning", Map.of("effort", effort));
        }
        return StructuredOutput.map(send("/api/v1/chat/completions", body, remaining),
                response -> decode.apply(outputText(response)));
    }

    private CompletableFuture<JsonNode> send(String path, Object body, Duration remaining) {
        if (key == null || key.isBlank()) {
            return CompletableFuture.failedFuture(new IllegalStateException("Missing provider credential"));
        }
        try {
            var request = HttpRequest.newBuilder(base.resolve(path))
                    .timeout(remaining)
                    .header("Authorization", "Bearer " + key)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)))
                    .build();
            return sender.send(request);
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(new IllegalStateException("Provider request failed"));
        }
    }

    private static String outputText(JsonNode response) {
        var choices = response.path("choices");
        if (!choices.isArray() || choices.isEmpty()) {
            throw StructuredOutput.invalidResponse();
        }
        var choice = choices.get(0);
        var message = choice.path("message");
        var refusal = message.get("refusal");
        if (!"stop".equals(choice.path("finish_reason").asString())
                || (refusal != null && !refusal.isNull())
                || !message.path("content").isTextual()) {
            throw StructuredOutput.invalidResponse();
        }
        return message.get("content").asString();
    }

    private static List<Integer> nativeIndices(JsonNode response) {
        var results = response.path("results");
        if (!results.isArray()) {
            throw StructuredOutput.invalidResponse();
        }
        var indices = new ArrayList<Integer>();
        for (var item : results) {
            var index = item.path("index");
            if (!index.isIntegralNumber() || !index.canConvertToInt()) {
                throw StructuredOutput.invalidResponse();
            }
            indices.add(index.intValue());
        }
        return indices;
    }
}
