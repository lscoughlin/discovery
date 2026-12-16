package org.github.lscoughlin.discovery.provider.structured;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

public final class StructuredOutput {
    public static final String EXPAND_INSTRUCTION = "Generate up to three distinct, focused search queries. "
            + "Preserve exact identifiers and explore useful alternative terms.";
    public static final String RANK_INSTRUCTION = "Rank the indexed excerpts by how well they answer the question. "
            + "Return the requested number of unique indices in descending relevance order.";

    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    private StructuredOutput() {}

    public static Map<String, Object> schema(String field, String itemType) {
        return Map.of("type", "object", "properties", Map.of(
                field, Map.of("type", "array", "items", Map.of("type", itemType))),
                "required", List.of(field), "additionalProperties", false);
    }

    public static String rankInput(String question, List<String> excerpts, int limit) {
        var indexed = new ArrayList<Map<String, Object>>(excerpts.size());
        for (int position = 0; position < excerpts.size(); position++) {
            indexed.add(Map.of("index", position, "text", excerpts.get(position)));
        }
        return JSON.writeValueAsString(Map.of("question", question, "excerpts", indexed, "limit", limit));
    }

    public static List<String> queries(String text) {
        var values = new ArrayList<String>();
        for (var item : array(text, "queries")) {
            if (!item.isTextual()) {
                throw invalidResponse();
            }
            values.add(item.asString());
        }
        return values;
    }

    public static List<Integer> indices(String text) {
        var values = new ArrayList<Integer>();
        for (var item : array(text, "indices")) {
            if (!item.isIntegralNumber() || !item.canConvertToInt()) {
                throw invalidResponse();
            }
            values.add(item.intValue());
        }
        return values;
    }

    public static <T> CompletableFuture<T> map(CompletableFuture<JsonNode> exchange, Function<JsonNode, T> decode) {
        var result = exchange.thenApply(decode);
        result.whenComplete((value, error) -> {
            if (result.isCancelled()) {
                exchange.cancel(true);
            }
        });
        return result;
    }

    public static IllegalStateException invalidResponse() {
        return new IllegalStateException("Invalid provider response");
    }

    private static JsonNode array(String text, String field) {
        JsonNode node;
        try {
            node = JSON.readTree(text);
        } catch (JacksonException e) {
            throw invalidResponse();
        }
        if (node == null || !node.isObject() || node.size() != 1 || !node.path(field).isArray()) {
            throw invalidResponse();
        }
        return node.get(field);
    }
}
