package org.github.lscoughlin.discovery;
public interface QueryExpander { java.util.concurrent.CompletableFuture<java.util.List<String>> expand(String question, java.time.Duration remaining); }
