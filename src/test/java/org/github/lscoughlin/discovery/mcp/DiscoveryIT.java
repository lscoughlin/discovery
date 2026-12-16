package org.github.lscoughlin.discovery.mcp;

import org.github.lscoughlin.discovery.clarity.FakeClarity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

class DiscoveryIT {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test void packagedServerFallsBackAndExitsOnEof(@TempDir Path temp) throws Exception {
        Path config = temp.resolve("config.yaml");
        // JSON arrays are valid YAML and preserve paths containing spaces.
        Files.writeString(config, "clarity:\n  command: " + JSON.writeValueAsString(FakeClarity.command())
                + "\n  timeout_seconds: 5\nexpand:\n  provider: openrouter\n  model: test\n  timeout_seconds: 1\n"
                + "rerank:\n  provider: openrouter\n  mode: native\n  model: test\n  timeout_seconds: 1\n");
        var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-jar", System.getProperty("discovery.jar"), "--config", config.toString());
        for (String key : List.of("OPENROUTER_API_KEY", "ANTHROPIC_API_KEY", "OPENAI_API_KEY")) builder.environment().remove(key);
        builder.redirectError(temp.resolve("stderr.log").toFile());
        Process process = builder.start();
        var executor = Executors.newSingleThreadExecutor();
        try (var in = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
             var out = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8))) {
            send(out, Map.of("jsonrpc", "2.0", "id", 1, "method", "initialize", "params", Map.of(
                    "protocolVersion", "2025-03-26", "capabilities", Map.of(), "clientInfo", Map.of("name", "test", "version", "1"))));
            var initialized = read(in, executor);
            assertEquals(System.getProperty("discovery.version"), initialized.at("/result/serverInfo/version").asString());
            send(out, Map.of("jsonrpc", "2.0", "method", "notifications/initialized"));
            send(out, Map.of("jsonrpc", "2.0", "id", 2, "method", "tools/list"));
            assertTrue(read(in, executor).toString().contains("research"));
            send(out, Map.of("jsonrpc", "2.0", "id", 3, "method", "tools/call", "params", Map.of(
                    "name", "research", "arguments", Map.of("index", "test", "question", "original question", "top_k", 2))));
            JsonNode result = read(in, executor).at("/result/structuredContent");
            assertEquals("fallback", result.path("query_expansion").asString());
            assertEquals("merged", result.path("ranking").asString());
            assertEquals("doc.md:7", result.at("/hits/0/location").asString());
            assertEquals("original question", result.at("/hits/0/text").asString());
            out.close();
            assertTrue(process.waitFor(10, TimeUnit.SECONDS), "server did not exit after stdin closed");
            assertEquals(0, process.exitValue());
        } finally {
            process.destroyForcibly();
            process.waitFor(5, TimeUnit.SECONDS);
            executor.shutdownNow();
        }
    }

    private static void send(BufferedWriter out, Object message) throws IOException {
        out.write(JSON.writeValueAsString(message)); out.newLine(); out.flush();
    }

    private static JsonNode read(BufferedReader in, ExecutorService executor) throws Exception {
        String line = executor.submit(in::readLine).get(10, TimeUnit.SECONDS);
        assertNotNull(line, "server closed stdout before responding");
        return JSON.readTree(line);
    }
}
