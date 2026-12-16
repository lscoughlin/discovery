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
}
