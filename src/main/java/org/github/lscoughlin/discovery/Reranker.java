package org.github.lscoughlin.discovery;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;

@FunctionalInterface
public interface Reranker {
    CompletableFuture<List<Integer>> rerank(String question, List<String> excerpts, int limit, Duration remaining);
}
