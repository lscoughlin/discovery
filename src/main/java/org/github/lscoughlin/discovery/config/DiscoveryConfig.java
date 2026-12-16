package org.github.lscoughlin.discovery.config;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;

public record DiscoveryConfig(Clarity clarity, Expansion expand, Reranking rerank) {
    public enum Provider { OPENROUTER, ANTHROPIC, OPENAI }
    public enum Mode { NATIVE, CHAT }
    public record Clarity(List<String> command, Duration timeout) {
        public Clarity { command = List.copyOf(command); }
    }
    public record Expansion(Provider provider, String model, Optional<String> reasoningEffort, Duration timeout,
            Optional<ApiKey> apiKey) {
        public Expansion(Provider provider, String model, Optional<String> reasoningEffort, Duration timeout) {
            this(provider, model, reasoningEffort, timeout, Optional.empty());
        }
    }

    public record Reranking(Provider provider, String model, Mode mode, Duration timeout, Optional<ApiKey> apiKey) {
        public Reranking(Provider provider, String model, Mode mode, Duration timeout) {
            this(provider, model, mode, timeout, Optional.empty());
        }
    }

    public record ApiKey(String value, Set<String> environmentVariables) {
        public ApiKey {
            environmentVariables = Set.copyOf(environmentVariables);
        }

        @Override
        public String toString() {
            return "ApiKey[redacted]";
        }
    }
}
