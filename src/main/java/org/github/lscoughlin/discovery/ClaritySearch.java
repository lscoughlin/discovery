package org.github.lscoughlin.discovery;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;

public interface ClaritySearch extends AutoCloseable {
    CompletableFuture<List<SearchHit>> search(String index, String query, int topN, Duration remaining);

    @Override
    void close();
}
