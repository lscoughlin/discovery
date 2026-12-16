package org.github.lscoughlin.discovery;
public interface Reranker { java.util.concurrent.CompletableFuture<java.util.List<Integer>> rerank(String question, java.util.List<String> excerpts, int limit, java.time.Duration remaining); }
