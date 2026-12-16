package org.github.lscoughlin.discovery.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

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

    @Test
    void resolvesConfigStringsAfterYamlParsingAndPreservesCredentialPrecedenceInputs() throws IOException {
        var path = Files.writeString(dir.resolve("env.yaml"), """
                clarity:
                  command: ["${CLARITY_BIN}", mcp, --dir, "${BASE}/${CORPUS}"]
                  timeout_seconds: "${TIMEOUT}"
                expand:
                  provider: "${EXPAND_PROVIDER}"
                  model: "vendor/${MODEL_SUFFIX}"
                  api_key: "${KEY_PREFIX}${EXPANSION_KEY}"
                  reasoning_effort: "${EFFORT}"
                rerank:
                  provider: openrouter
                  mode: "${RANK_MODE}"
                  model: "vendor/ranker"
                  api_key: "literal # key"
                """);
        var environment = Map.ofEntries(
                Map.entry("CLARITY_BIN", "/path with spaces/clarity"),
                Map.entry("BASE", "/work"), Map.entry("CORPUS", "index: # docs"),
                Map.entry("TIMEOUT", "7"), Map.entry("EXPAND_PROVIDER", "openai"),
                Map.entry("MODEL_SUFFIX", "model"), Map.entry("KEY_PREFIX", "test-"),
                Map.entry("EXPANSION_KEY", "$5\\sample"), Map.entry("EFFORT", "low"),
                Map.entry("RANK_MODE", "native"));
        var config = ConfigLoader.load(dir, path, environment);

        assertEquals(List.of("/path with spaces/clarity", "mcp", "--dir", "/work/index: # docs"),
                config.clarity().command());
        assertEquals(Duration.ofSeconds(7), config.clarity().timeout());
        assertEquals(DiscoveryConfig.Provider.OPENAI, config.expand().provider());
        assertEquals("vendor/model", config.expand().model());
        assertEquals(Optional.of("low"), config.expand().reasoningEffort());
        var expansionKey = config.expand().apiKey().orElseThrow();
        assertEquals("test-$5\\sample", expansionKey.value());
        assertEquals(Set.of("KEY_PREFIX", "EXPANSION_KEY"), expansionKey.environmentVariables());
        var rerankKey = config.rerank().apiKey().orElseThrow();
        assertEquals("literal # key", rerankKey.value());
        assertTrue(rerankKey.environmentVariables().isEmpty());
        assertFalse(config.toString().contains(expansionKey.value()));
        assertFalse(config.toString().contains(rerankKey.value()));
    }

    @Test
    void rejectsMissingMalformedAndBlankKeyReferencesWithoutLeakingValues() throws IOException {
        var path = dir.resolve("key.yaml");
        for (var reference : List.of("${MISSING}", "${BAD-NAME}", "${UNCLOSED", "${BLANK}", "${INVALID}")) {
            Files.writeString(path, VALID.replace("provider: openai",
                    "provider: openai\n  api_key: '" + reference + "'"));
            var exception = assertThrows(ConfigException.class, () -> ConfigLoader.load(dir, path,
                    Map.of("BLANK", "", "INVALID", "private\nvalue")));
            assertTrue(exception.getMessage().contains("expand.api_key"));
            assertFalse(exception.getMessage().contains("private"));
        }
    }

    private DiscoveryConfig load(String yaml) throws IOException {
        return ConfigLoader.load(dir, Files.writeString(dir.resolve("config.yaml"), yaml));
    }
}
