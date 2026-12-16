package org.github.lscoughlin.discovery.provider.openai;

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

public final class OpenAiAdapter implements QueryExpander, Reranker {
    private static final JsonMapper JSON = new JsonMapper();

    private final URI endpoint;
    private final String key;
    private final String model;
    private final String effort;
    private final JsonHttpSender sender;

    public OpenAiAdapter(URI endpoint, String key, String model, String effort, JsonHttpSender sender) {
        this.endpoint = endpoint;
        this.key = key;
        this.model = model;
        this.effort = effort;
        this.sender = sender;
    }

    @Override
    public CompletableFuture<List<String>> expand(String question, Duration remaining) {
        return call(StructuredOutput.EXPAND_INSTRUCTION, question, "queries", "string",
                effort, remaining, StructuredOutput::queries);
    }

    @Override
    public CompletableFuture<List<Integer>> rerank(String question, List<String> excerpts, int limit, Duration remaining) {
        return call(StructuredOutput.RANK_INSTRUCTION, StructuredOutput.rankInput(question, excerpts, limit),
                "indices", "integer", null, remaining, StructuredOutput::indices);
    }

    private <T> CompletableFuture<T> call(String instruction, String input, String field, String itemType,
            String reasoningEffort, Duration remaining, Function<String, T> decode) {
        var body = new LinkedHashMap<String, Object>();
        body.put("model", model);
        body.put("store", false);
        body.put("instructions", instruction);
        body.put("input", input);
        body.put("text", Map.of("format", Map.of("type", "json_schema", "name", field,
                "strict", true, "schema", StructuredOutput.schema(field, itemType))));
        if (reasoningEffort != null) {
            body.put("reasoning", Map.of("effort", reasoningEffort));
        }
        try {
            var request = HttpRequest.newBuilder(endpoint)
                    .timeout(remaining)
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + key)
                    .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)))
                    .build();
            return StructuredOutput.map(sender.send(request), result -> decode.apply(outputText(result)));
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(new IllegalStateException("Provider request failed"));
        }
    }

    private static String outputText(JsonNode response) {
        if (!"completed".equals(response.path("status").asString()) || !response.path("output").isArray()) {
            throw StructuredOutput.invalidResponse();
        }
        var text = new StringBuilder();
        for (var item : response.get("output")) {
            if (!"message".equals(item.path("type").asString())) {
                continue;
            }
            for (var block : item.path("content")) {
                switch (block.path("type").asString()) {
                    case "output_text" -> {
                        if (!block.path("text").isTextual()) {
                            throw StructuredOutput.invalidResponse();
                        }
                        text.append(block.get("text").asString());
                    }
                    case "refusal" -> throw StructuredOutput.invalidResponse();
                    default -> {
                        // Ignore non-text blocks.
                    }
                }
            }
        }
        return text.toString();
    }
}
