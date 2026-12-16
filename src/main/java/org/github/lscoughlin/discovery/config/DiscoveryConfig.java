package org.github.lscoughlin.discovery.config;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

public record DiscoveryConfig(Clarity clarity, Expansion expand, Reranking rerank) {
    public enum Provider { OPENROUTER, ANTHROPIC, OPENAI }
    public enum Mode { NATIVE, CHAT }
    public record Clarity(List<String> command, Duration timeout) {
        public Clarity { command = List.copyOf(command); }
    }
    public record Expansion(Provider provider, String model, Optional<String> reasoningEffort, Duration timeout) {}
    public record Reranking(Provider provider, String model, Mode mode, Duration timeout) {}
}
