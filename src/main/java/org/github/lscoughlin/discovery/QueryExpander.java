package org.github.lscoughlin.discovery;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;

@FunctionalInterface
public interface QueryExpander {
    CompletableFuture<List<String>> expand(String question, Duration remaining);
}
