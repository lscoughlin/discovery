package org.github.lscoughlin.discovery.research;

import org.github.lscoughlin.discovery.*;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class ResearchServiceTest {
    private static final Duration TIMEOUT = Duration.ofSeconds(1);
    @Test void mergesInQueryOrderAndPreservesOriginalPayload() throws Exception {
        var calls = new ArrayList<CompletableFuture<List<SearchHit>>>();
        ClaritySearch search = new ClaritySearch() {
            public CompletableFuture<List<SearchHit>> search(String i, String q, int n, Duration d) { var f = new CompletableFuture<List<SearchHit>>(); synchronized (calls) { calls.add(f); calls.notifyAll(); } return f; }
            public void close() {}
        };
        var service = new ResearchService((q,d) -> CompletableFuture.completedFuture(List.of(" variant ", "variant")), search,
            (q,e,n,d) -> CompletableFuture.failedFuture(new RuntimeException()), TIMEOUT,TIMEOUT,TIMEOUT);
        var result = service.research(new ResearchRequest("idx", " original ", 5));
        synchronized (calls) { while (calls.size() < 2) calls.wait(1000); }
        var a = new SearchHit("a", "h", "original", false); var b = new SearchHit("b", "h", "b", false);
        calls.get(1).complete(List.of(b,new SearchHit("a", "h", "variant", false)));
        calls.get(0).complete(List.of(a,a,b));
        var actual = result.get(2, TimeUnit.SECONDS);
        assertEquals(List.of(a,b), actual.hits()); // duplicate retains its original rank
        assertEquals(ResearchResult.QueryExpansion.USED, actual.queryExpansion());
        assertEquals(ResearchResult.Ranking.MERGED, actual.ranking());
    }
    @Test void expansionFailureFallsBackAndEmptySearchSkipsRanking() throws Exception {
        var queries = new CopyOnWriteArrayList<String>();
        ClaritySearch search = new ClaritySearch() {
            public CompletableFuture<List<SearchHit>> search(String i, String q, int n, Duration d) { queries.add(q); return CompletableFuture.completedFuture(List.of()); }
            public void close() {}
        };
        var service = new ResearchService((q,d) -> CompletableFuture.failedFuture(new RuntimeException()), search,
            (q,e,n,d) -> { fail("empty candidates must skip reranking"); return null; }, TIMEOUT,TIMEOUT,TIMEOUT);
        var result = service.research(new ResearchRequest("idx", "question", 3)).get(2, TimeUnit.SECONDS);
        assertEquals(List.of("question"), queries);
        assertEquals(ResearchResult.QueryExpansion.FALLBACK, result.queryExpansion());
        assertTrue(result.hits().isEmpty());
    }

    @Test void invalidRerankIndicesFallBackToMergedResults() throws Exception {
        var hits = List.of(new SearchHit("a", "h", "one", false), new SearchHit("b", "h", "two", false));
        ClaritySearch search = new ClaritySearch() {
            public CompletableFuture<List<SearchHit>> search(String i, String q, int n, Duration d) { return CompletableFuture.completedFuture(hits); }
            public void close() {}
        };
        for (var indices : List.of(List.of(0,0), List.of(-1,1), List.of(0,2), List.of(0))) {
            var service = new ResearchService((q,d) -> CompletableFuture.completedFuture(List.of()), search,
                (q,e,n,d) -> CompletableFuture.completedFuture(indices), TIMEOUT,TIMEOUT,TIMEOUT);
            var result = service.research(new ResearchRequest("idx", "question", 2)).get(2, TimeUnit.SECONDS);
            assertEquals(hits, result.hits());
            assertEquals(ResearchResult.Ranking.MERGED, result.ranking());
        }
    }
}
