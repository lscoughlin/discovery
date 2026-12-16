package org.github.lscoughlin.discovery.provider.anthropic;

import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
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

public final class AnthropicAdapter implements QueryExpander, Reranker {
    private static final JsonMapper JSON = new JsonMapper();

    private final URI endpoint;
    private final String key;
    private final String model;
    private final String effort;
    private final JsonHttpSender sender;

    public AnthropicAdapter(URI endpoint, String key, String model, String effort, JsonHttpSender sender) {
        this.endpoint = endpoint;
        this.key = key;
        this.model = model;
        this.effort = effort;
        this.sender = sender;
    }

    @Override
    public CompletableFuture<List<String>> expand(String question, Duration remaining) {
        return call(StructuredOutput.EXPAND_INSTRUCTION, question, StructuredOutput.schema("queries", "string"),
                effort, remaining, StructuredOutput::queries);
    }

    @Override
    public CompletableFuture<List<Integer>> rerank(String question, List<String> excerpts, int limit, Duration remaining) {
        return call(StructuredOutput.RANK_INSTRUCTION, StructuredOutput.rankInput(question, excerpts, limit),
                StructuredOutput.schema("indices", "integer"), null, remaining, StructuredOutput::indices);
    }

    private <T> CompletableFuture<T> call(String instruction, String input, Map<String, Object> schema,
            String reasoningEffort, Duration remaining, Function<String, T> decode) {
        var outputConfig = new LinkedHashMap<String, Object>();
        outputConfig.put("format", Map.of("type", "json_schema", "schema", schema));
        if (reasoningEffort != null) {
            outputConfig.put("effort", reasoningEffort);
        }
        var body = Map.of("model", model, "max_tokens", 4096, "system", instruction,
                "messages", List.of(Map.of("role", "user", "content", input)), "output_config", outputConfig);
        try {
            var request = HttpRequest.newBuilder(endpoint)
                    .timeout(remaining)
                    .header("Content-Type", "application/json")
                    .header("x-api-key", key)
                    .header("anthropic-version", "2023-06-01")
                    .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)))
                    .build();
            return StructuredOutput.map(sender.send(request), result -> decode.apply(outputText(result)));
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(new IllegalStateException("Provider request failed"));
        }
    }

    private static String outputText(JsonNode response) {
        if (!"end_turn".equals(response.path("stop_reason").asString()) || !response.path("content").isArray()) {
            throw StructuredOutput.invalidResponse();
        }
        var text = new StringBuilder();
        for (var block : response.get("content")) {
            switch (block.path("type").asString()) {
                case "text" -> {
                    if (!block.path("text").isTextual()) {
                        throw StructuredOutput.invalidResponse();
                    }
                    text.append(block.get("text").asString());
                }
                case "refusal" -> throw StructuredOutput.invalidResponse();
                default -> {
                    // Ignore non-text blocks, including thinking.
                }
            }
        }
        return text.toString();
    }
}
