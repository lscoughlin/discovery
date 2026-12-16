package org.github.lscoughlin.discovery.mcp;

import io.modelcontextprotocol.server.McpServerFeatures.AsyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import io.modelcontextprotocol.spec.McpSchema.ToolAnnotations;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.github.lscoughlin.discovery.ResearchRequest;
import org.github.lscoughlin.discovery.ResearchResult;
import reactor.core.publisher.Mono;

final class ResearchTool {
    private static final Set<String> FIELDS = Set.of("index", "question", "top_k");
    private static final int DEFAULT_TOP_K = 5;
    private static final int MAX_TOP_K = 20;
    private static final int MAX_QUESTION_LENGTH = 4_000;

    private ResearchTool() {}

    static AsyncToolSpecification specification(
            Function<ResearchRequest, Mono<ResearchResult>> research) {
        var tool = Tool.builder()
                .name("research")
                .description("""
                        Find citable passages in a Clarity index for questions about a codebase or its documentation.
                        Discovery searches with the original question and query variants, then reranks the hits.
                        Use hits[].location as the citation (usually path:line) and hits[].text as the evidence.
                        hits[].truncated marks an excerpt. query_expansion=fallback means the original question
                        was used alone. ranking=merged means hits are in merged Clarity order.
                        partial_search=true means some Clarity searches failed or timed out.
                        Hosted expansion sends the question, and hosted reranking sends the question and
                        candidate excerpts to their configured providers.
                        """)
                .annotations(ToolAnnotations.builder().readOnlyHint(true).openWorldHint(true).build())
                .inputSchema(Map.of("type", "object", "required", List.of("index", "question"),
                        "additionalProperties", false,
                        "properties", Map.of(
                                "index", Map.of("type", "string", "minLength", 1,
                                        "description", "Exact index name from the target project's .clarity/config.yaml. "
                                                + "Use Clarity's list_indexes if the index name is unknown."),
                                "question", Map.of("type", "string", "minLength", 1, "maxLength", MAX_QUESTION_LENGTH,
                                        "description", "Focused question in natural language. Include known symbols, "
                                                + "file names, or error messages that help locate relevant passages."),
                                "top_k", Map.of("type", "integer", "minimum", 1, "maximum", MAX_TOP_K,
                                        "default", DEFAULT_TOP_K, "description", "Maximum passages to return. "
                                                + "Omit for the default. Choose a smaller value when you need less context."))))
                .build();
        return new AsyncToolSpecification(tool, (exchange, request) -> Mono.defer(() -> {
            ResearchRequest parsed;
            try {
                parsed = validate(request.arguments());
            } catch (IllegalArgumentException e) {
                return Mono.just(error(e.getMessage()));
            }
            return research.apply(parsed)
                    .map(ResearchTool::render)
                    .onErrorReturn(error("Clarity search failed"));
        }));
    }

    private static ResearchRequest validate(Map<String, Object> arguments) {
        if (arguments == null || !FIELDS.containsAll(arguments.keySet())) {
            throw new IllegalArgumentException("Expected index, question and optional top_k");
        }
        if (!(arguments.get("index") instanceof String index) || index.isBlank()) {
            throw new IllegalArgumentException("index must be a nonblank string");
        }
        if (!(arguments.get("question") instanceof String question) || question.isBlank()
                || question.codePointCount(0, question.length()) > MAX_QUESTION_LENGTH) {
            throw new IllegalArgumentException("question must be a nonblank string of at most 4000 code points");
        }
        return new ResearchRequest(index, question, topK(arguments));
    }

    private static int topK(Map<String, Object> arguments) {
        if (!arguments.containsKey("top_k")) {
            return DEFAULT_TOP_K;
        }
        var value = arguments.get("top_k");
        long count = switch (value) {
            case Byte number -> number;
            case Short number -> number;
            case Integer number -> number;
            case Long number -> number;
            case BigInteger number when number.bitLength() <= 63 -> number.longValue();
            case null, default -> 0;
        };
        if (count < 1 || count > MAX_TOP_K) {
            throw new IllegalArgumentException("top_k must be an integer from 1 to 20");
        }
        return (int) count;
    }

    private static CallToolResult render(ResearchResult result) {
        var hits = result.hits().stream()
                .map(hit -> Map.of("location", hit.location(), "heading", hit.heading(),
                        "text", hit.text(), "truncated", hit.truncated()))
                .toList();
        var output = CallToolResult.builder().structuredContent(Map.of(
                "hits", hits, "query_expansion", result.queryExpansion().wireValue(),
                "ranking", result.ranking().wireValue(), "partial_search", result.partialSearch()));
        if (result.queryExpansion() == ResearchResult.QueryExpansion.FALLBACK) {
            output.addTextContent("Query expansion was unavailable. Searched the original question.");
        }
        if (result.partialSearch()) {
            output.addTextContent("Some Clarity searches failed or timed out.");
        }
        if (result.hits().isEmpty()) {
            output.addTextContent("No matches.");
        } else if (result.ranking() == ResearchResult.Ranking.MERGED) {
            output.addTextContent("Reranking was unavailable. Results are in merged search order.");
        }
        for (var hit : result.hits()) {
            var heading = hit.heading().isEmpty() ? "" : " [" + hit.heading() + "]";
            output.addTextContent(hit.location() + heading + "\n" + hit.text());
        }
        return output.build();
    }

    private static CallToolResult error(String message) {
        return CallToolResult.builder().isError(true).addTextContent(message).build();
    }
}
