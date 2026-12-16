package org.github.lscoughlin.discovery;
public interface ClaritySearch extends AutoCloseable { java.util.concurrent.CompletableFuture<java.util.List<SearchHit>> search(String index, String query, int topN, java.time.Duration remaining); void close(); }
