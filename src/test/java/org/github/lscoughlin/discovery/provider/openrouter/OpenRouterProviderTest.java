package org.github.lscoughlin.discovery.provider.openrouter;

import static org.junit.jupiter.api.Assertions.*;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class OpenRouterProviderTest {
    @Test void cancellationPropagatesThroughEveryAdapter() {
        for (int stage = 0; stage < 3; stage++) {
            var pending = new CompletableFuture<JsonNode>();
            var provider = new OpenRouterProvider(URI.create("http://localhost"), "fixture", request -> pending);
            var result = switch (stage) {
                case 0 -> provider.expander("model", null).expand("question", Duration.ofSeconds(1));
                case 1 -> provider.chatReranker("model").rerank("question", List.of("excerpt"), 1, Duration.ofSeconds(1));
                default -> provider.nativeReranker("model").rerank("question", List.of("excerpt"), 1, Duration.ofSeconds(1));
            };
            result.cancel(true);
            assertTrue(pending.isCancelled());
        }
    }
}
