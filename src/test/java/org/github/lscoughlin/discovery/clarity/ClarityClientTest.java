package org.github.lscoughlin.discovery.clarity;

import org.github.lscoughlin.discovery.SearchHit;
import org.github.lscoughlin.discovery.config.DiscoveryConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.*;

class ClarityClientTest {
    private static final Duration BUDGET = Duration.ofSeconds(5);
    @TempDir Path temp;

    @Test
    void overlapsSearchesOnOneSessionAndDecodesHitsByRequestId() throws Exception {
        try (var client = client()) {
            var first = client.search("docs", "barrier-a", 3, BUDGET);
            var second = client.search("docs", "barrier-b", 3, BUDGET);
            assertEquals(List.of(new SearchHit("doc.md:7", "Demo", "barrier-a", true),
                    new SearchHit("README.md", "", "second", false)), first.get(6, TimeUnit.SECONDS));
            assertEquals("barrier-b", second.get(6, TimeUnit.SECONDS).getFirst().text());
            assertEquals(1, pids().size());
        }
        assertFalse(ProcessHandle.of(Long.parseLong(pids().getFirst())).isPresent());
    }

    @Test
    void isolatesInvalidAndSlowCallsFromHealthySearches() throws Exception {
        try (var client = client()) {
            assertTrue(client.search("docs", "empty", 3, BUDGET).get(6, TimeUnit.SECONDS).isEmpty());
            for (String query : List.of("error", "malformed", "missing")) {
                var error = assertThrows(ExecutionException.class,
                        () -> client.search("docs", query, 3, BUDGET).get(6, TimeUnit.SECONDS));
                assertInstanceOf(IllegalStateException.class, error.getCause());
            }
            var timed = client.search("docs", "hold", 3, Duration.ofMillis(200));
            assertEquals("healthy", client.search("docs", "healthy", 3, BUDGET).get(6, TimeUnit.SECONDS).getFirst().text());
            assertInstanceOf(TimeoutException.class,
                    assertThrows(ExecutionException.class, () -> timed.get(6, TimeUnit.SECONDS)).getCause());
            assertTrue(client.search("docs", "hold", 3, BUDGET).cancel(true));
            assertEquals("true", client.search("docs", "environment", 3, BUDGET).get(6, TimeUnit.SECONDS).getFirst().text());
            assertEquals(1, pids().size());
        }
    }

    @Test
    void includesInitializationInBudgetWithoutCancellingItForOtherCalls() throws Exception {
        Path release = temp.resolve("release-initialization");
        try (var client = new ClarityClient(new DiscoveryConfig.Clarity(
                FakeClarity.command(temp.resolve("sessions").toString(), release.toString()), BUDGET), temp)) {
            var shortCall = client.search("docs", "short", 3, Duration.ofMillis(200));
            var survivor = client.search("docs", "survivor", 3, BUDGET);
            assertInstanceOf(TimeoutException.class,
                    assertThrows(ExecutionException.class, () -> shortCall.get(6, TimeUnit.SECONDS)).getCause());
            Files.createFile(release);
            assertEquals("survivor", survivor.get(6, TimeUnit.SECONDS).getFirst().text());
            assertEquals(1, pids().size());
        }
    }

    @Test
    void reconnectsAfterChildExitAndReapsReplacement() throws Exception {
        try (var client = client()) {
            assertThrows(ExecutionException.class,
                    () -> client.search("docs", "die", 3, BUDGET).get(6, TimeUnit.SECONDS));
            assertEquals("replacement", client.search("docs", "replacement", 3, BUDGET)
                    .get(6, TimeUnit.SECONDS).getFirst().text());
            assertEquals(2, pids().size());
        }
        for (String pid : pids()) {
            assertFalse(ProcessHandle.of(Long.parseLong(pid)).isPresent());
        }
    }

    @Test
    void stripsOnlyConfiguredProviderKeysFromInjectedEnvironment() {
        var process = new ProcessBuilder("unused");
        var environment = process.environment();
        environment.clear();
        environment.put("OPENROUTER_API_KEY", "fixture");
        environment.put("ANTHROPIC_API_KEY", "fixture");
        environment.put("OPENAI_API_KEY", "fixture");
        environment.put("CLARITY_FIXTURE", "fixture");
        environment.put("TEAM_EXPANSION_TOKEN", "fixture");
        ClarityStdioTransport.stripProviderKeys(process, Set.of("TEAM_EXPANSION_TOKEN"));
        assertEquals(java.util.Map.of("CLARITY_FIXTURE", "fixture"), environment);
    }

    private ClarityClient client() {
        return new ClarityClient(new DiscoveryConfig.Clarity(
                FakeClarity.command(temp.resolve("sessions").toString()), BUDGET), temp);
    }

    private List<String> pids() throws Exception {
        return Files.readAllLines(temp.resolve("sessions"));
    }
}
