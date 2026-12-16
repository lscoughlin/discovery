package org.github.lscoughlin.discovery.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConfigLoaderTest {
    private static final String VALID = """
            clarity:
              command: [clarity, mcp, '--dir', 'path with spaces', '']
            expand:
              provider: openai
              model: test
            rerank:
              provider: openrouter
              model: test
            """;

    @TempDir
    Path dir;

    @Test
    void defaultPathLoadsTheCheckedInSample() {
        var config = ConfigLoader.load(Path.of(System.getProperty("user.dir")), null);
        assertEquals("google/gemini-3.1-flash-lite", config.expand().model());
        assertEquals(Optional.of("minimal"), config.expand().reasoningEffort());
        assertEquals("qwen/qwen3-reranker-8b", config.rerank().model());
    }

    @Test
    void honorsExplicitPathsAndDefaultsWithoutRewritingArguments() throws IOException {
        var path = Files.writeString(dir.resolve("other.yaml"), VALID);
        for (var input : List.of(Path.of("other.yaml"), path)) {
            var config = ConfigLoader.load(dir, input);
            assertEquals(List.of("clarity", "mcp", "--dir", "path with spaces", ""), config.clarity().command());
            assertEquals(Duration.ofSeconds(10), config.clarity().timeout());
            assertEquals(Duration.ofSeconds(5), config.expand().timeout());
            assertEquals(Duration.ofSeconds(5), config.rerank().timeout());
            assertEquals(DiscoveryConfig.Provider.OPENAI, config.expand().provider());
            assertEquals(DiscoveryConfig.Mode.NATIVE, config.rerank().mode());
            assertTrue(config.expand().reasoningEffort().isEmpty());
        }
    }

    @Test
    void validatesModeIndependentlyForEachProvider() throws IOException {
        for (var provider : List.of("anthropic", "openai")) {
            assertEquals(DiscoveryConfig.Mode.CHAT,
                    load(VALID.replace("provider: openrouter", "provider: " + provider)).rerank().mode());
            assertThrows(ConfigException.class, () ->
                    load(VALID.replace("provider: openrouter", "provider: " + provider + "\n  mode: native")));
        }
        assertEquals(DiscoveryConfig.Mode.CHAT,
                load(VALID.replace("provider: openrouter", "provider: openrouter\n  mode: chat")).rerank().mode());
    }

    @Test
    void rejectsMalformedDocumentsAndInvalidFields() {
        for (var yaml : List.of(
                "{",
                "clarity: []",
                VALID + "extra: x\n",
                VALID + "clarity: {}\n",
                VALID + "---\nextra: second document\n",
                VALID.replace("model: test", "model: ''"),
                VALID.replace("model: test", "model: 23"),
                VALID.replace("model: test", "model: test\n  timeout_seconds: 0"),
                VALID.replace("model: test", "model: test\n  timeout_seconds: 1.5"),
                VALID.replace("model: test", "model: test\n  timeout_seconds: 9223372036854775807"),
                VALID.replace("provider: openai", "provider: unknown"),
                VALID.replace("provider: openai", "provider: anthropic\n  reasoning_effort: minimal"),
                VALID.replace("provider: openai", "provider: openai\n  reasoning_effort: null"),
                VALID.replace("[clarity, mcp, '--dir', 'path with spaces', '']", "[]"),
                VALID.replace("[clarity, mcp, '--dir', 'path with spaces', '']", "[false, 4]"))) {
            assertThrows(ConfigException.class, () -> load(yaml));
        }
        assertThrows(ConfigException.class, () -> ConfigLoader.load(dir, Path.of("missing.yaml")));
    }

    private DiscoveryConfig load(String yaml) throws IOException {
        return ConfigLoader.load(dir, Files.writeString(dir.resolve("config.yaml"), yaml));
    }
}
