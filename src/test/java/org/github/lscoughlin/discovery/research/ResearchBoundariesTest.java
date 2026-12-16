package org.github.lscoughlin.discovery.research;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.github.lscoughlin.discovery.ClaritySearch;
import org.github.lscoughlin.discovery.ResearchRequest;
import org.github.lscoughlin.discovery.ResearchResult.QueryExpansion;
import org.github.lscoughlin.discovery.ResearchResult.Ranking;
import org.github.lscoughlin.discovery.SearchHit;
import org.junit.jupiter.api.Test;

class ResearchBoundariesTest {
    private static final Duration TIMEOUT = Duration.ofSeconds(2);
    private static final String QUESTION = "  original question  ";

    @Test
    void filtersBeforeTheVariantCapAndReranksClippedExcerpts() throws Exception {
        var large = "🦊".repeat(2_001);
        var originalHit = new SearchHit("f.md:17", "Heading", large, true);
        var searched = new ArrayList<String>();
        var rerankInput = new AtomicReference<List<String>>();
        var service = new ResearchService(
                (question, timeout) -> {
                    assertEquals(QUESTION, question);
                    return CompletableFuture.completedFuture(List.of(
                            "original question", " ", "🦊".repeat(4_001), " one ", "one", "two", "three", "four"));
                },
                search(query -> {
                    searched.add(query);
                    return CompletableFuture.completedFuture(
                            query.equals(QUESTION) ? List.of(originalHit) : List.of());
                }),
                (question, excerpts, limit, timeout) -> {
                    assertEquals(QUESTION, question);
                    assertEquals(1, limit);
                    rerankInput.set(excerpts);
                    return CompletableFuture.completedFuture(List.of(0));
                }, TIMEOUT, TIMEOUT, TIMEOUT);

        var result = service.research(new ResearchRequest("index", QUESTION, 5)).get(3, TimeUnit.SECONDS);
        assertEquals(List.of(QUESTION, "one", "two", "three"), searched);
        assertEquals(List.of("🦊".repeat(2_000)), rerankInput.get());
        assertEquals(List.of(originalHit), result.hits());
        assertEquals(QueryExpansion.USED, result.queryExpansion());
        assertEquals(Ranking.RERANKED, result.ranking());
    }

    @Test
    void capsCandidatesAndUsesRerankerOrder() throws Exception {
        var service = new ResearchService(
                (question, timeout) -> CompletableFuture.completedFuture(List.of("one", "two")),
                search(query -> CompletableFuture.completedFuture(java.util.stream.IntStream.range(0, 20)
                        .mapToObj(index -> new SearchHit(query + ":" + index, "", query + "-" + index, false))
                        .toList())),
                (question, excerpts, limit, timeout) -> {
                    assertEquals(40, excerpts.size());
                    assertEquals(3, limit);
                    return CompletableFuture.completedFuture(List.of(2, 1, 0));
                }, TIMEOUT, TIMEOUT, TIMEOUT);
        var result = service.research(new ResearchRequest("index", "original", 3)).get(3, TimeUnit.SECONDS);
        assertEquals(List.of("two:0", "one:0", "original:0"),
                result.hits().stream().map(SearchHit::location).toList());
        assertEquals(Ranking.RERANKED, result.ranking());
    }

    @Test
    void searchDeadlineRetainsCompletedCallsAndCancelsTheRest() throws Exception {
        var pending = new CompletableFuture<List<SearchHit>>();
        var hit = new SearchHit("file.md", "", "text", false);
        var service = new ResearchService(
                (question, timeout) -> CompletableFuture.completedFuture(List.of("completed")),
                search(query -> query.equals("completed") ? CompletableFuture.completedFuture(List.of(hit)) : pending),
                (question, excerpts, limit, timeout) -> CompletableFuture.failedFuture(new IllegalStateException()),
                TIMEOUT, Duration.ofMillis(150), TIMEOUT);

        var result = service.research(new ResearchRequest("index", "pending", 1)).get(3, TimeUnit.SECONDS);
        assertTrue(pending.isCancelled());
        assertTrue(result.partialSearch());
        assertEquals(List.of(hit), result.hits());
    }

    @Test
    void allSearchesFailedIsAnError() {
        var service = new ResearchService(
                (question, timeout) -> CompletableFuture.completedFuture(List.of("another")),
                search(query -> CompletableFuture.failedFuture(new IllegalStateException())),
                (question, excerpts, limit, timeout) -> {
                    throw new AssertionError("rerank after search failures");
                }, TIMEOUT, TIMEOUT, TIMEOUT);

        var thrown = assertThrows(ExecutionException.class,
                () -> service.research(new ResearchRequest("index", "question", 1)).get(3, TimeUnit.SECONDS));
        assertInstanceOf(IllegalStateException.class, thrown.getCause());
    }

    @Test
    void cancellingResearchCancelsActiveSearchesWithoutReranking() throws InterruptedException {
        var started = new LinkedBlockingQueue<CompletableFuture<List<SearchHit>>>();
        var service = new ResearchService(
                (question, timeout) -> CompletableFuture.completedFuture(List.of("variant")),
                search(query -> {
                    var pending = new CompletableFuture<List<SearchHit>>();
                    started.add(pending);
                    return pending;
                }),
                (question, excerpts, limit, timeout) -> {
                    throw new AssertionError("rerank after request cancellation");
                }, TIMEOUT, TIMEOUT, TIMEOUT);
        var result = service.research(new ResearchRequest("index", "question", 1));
        var original = started.poll(3, TimeUnit.SECONDS);
        var variant = started.poll(3, TimeUnit.SECONDS);
        assertTrue(result.cancel(true));
        assertTrue(original.isCancelled());
        assertTrue(variant.isCancelled());
    }

    private static ClaritySearch search(Function<String, CompletableFuture<List<SearchHit>>> handler) {
        return new ClaritySearch() {
            @Override
            public CompletableFuture<List<SearchHit>> search(String index, String query, int topN, Duration remaining) {
                return handler.apply(query);
            }

            @Override
            public void close() {}
        };
    }
}
