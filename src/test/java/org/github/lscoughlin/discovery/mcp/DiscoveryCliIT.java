package org.github.lscoughlin.discovery.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.github.lscoughlin.discovery.config.ConfigLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

class DiscoveryCliIT {
    @TempDir
    Path directory;

    @Test
    void helpWorksWithoutAConfigFile() throws Exception {
        var root = run("--help");
        assertEquals(0, root.exitCode());
        assertTrue(root.stdout().contains("Usage: discovery "));
        assertTrue(root.stdout().contains("With no subcommand"));
        assertTrue(root.stdout().contains(".discovery/config.yaml"));
        assertEquals("", root.stderr());

        var mcp = run("mcp", "--help");
        assertEquals(0, mcp.exitCode());
        assertTrue(mcp.stdout().contains("Usage: discovery mcp "));
        assertTrue(mcp.stdout().contains("--config=PATH"));
        assertEquals("", mcp.stderr());
        assertEquals(mcp, run("help", "mcp"));
    }

    @Test
    void helpContainsUsableSetupAndToolCallExamples() throws Exception {
        var help = run("mcp", "--help").stdout();
        var yaml = String.join("\n", help.lines()
                .dropWhile(line -> !line.equals("     clarity:"))
                .takeWhile(line -> !line.isBlank())
                .map(line -> line.substring(5))
                .toList());
        var path = Files.writeString(directory.resolve("example.yaml"), yaml);
        var config = ConfigLoader.load(directory, path);
        assertEquals(List.of("clarity", "mcp", "--dir", "/absolute/path/to/project"), config.clarity().command());
        assertEquals("google/gemini-3.1-flash-lite", config.expand().model());
        assertEquals("qwen/qwen3-reranker-8b", config.rerank().model());

        var example = help.lines().map(String::strip).filter(line -> line.startsWith("{")).findFirst().orElseThrow();
        var arguments = new JsonMapper().readTree(example);
        assertEquals("docs", arguments.path("index").asString());
        assertTrue(arguments.path("question").isTextual());
        assertEquals(5, arguments.path("top_k").asInt());
        assertTrue(help.contains("api_key: \"${MY_KEY}\""));
        assertTrue(help.contains("args: [\"mcp\", \"--config\""));
    }

    @Test
    void versionMatchesThePackagedMcpVersion() throws Exception {
        var expected = new Result(0, "discovery " + System.getProperty("discovery.version")
                + System.lineSeparator(), "");
        assertEquals(expected, run("--version"));
        assertEquals(expected, run("mcp", "--version"));
    }

    @Test
    void invalidOptionsReportUsageOnStderr() throws Exception {
        var unknown = run("mcp", "--unknown");
        assertEquals(2, unknown.exitCode());
        assertEquals("", unknown.stdout());
        assertTrue(unknown.stderr().contains("Unknown option"));
        assertTrue(unknown.stderr().contains("Usage: discovery mcp "));

        var missing = run("--config");
        assertEquals(2, missing.exitCode());
        assertEquals("", missing.stdout());
        assertTrue(missing.stderr().contains("Missing required parameter"));
        assertTrue(missing.stderr().contains("Usage: discovery "));
    }

    private Result run(String... arguments) throws IOException, InterruptedException {
        var command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-jar", System.getProperty("discovery.jar")));
        command.addAll(List.of(arguments));

        var stdout = Files.createTempFile(directory, "stdout-", ".txt");
        var stderr = Files.createTempFile(directory, "stderr-", ".txt");
        var process = new ProcessBuilder(command)
                .directory(directory.toFile())
                .redirectOutput(stdout.toFile())
                .redirectError(stderr.toFile())
                .start();
        try {
            process.getOutputStream().close();
            assertTrue(process.waitFor(10, TimeUnit.SECONDS), "Discovery CLI timed out");
            return new Result(process.exitValue(), Files.readString(stdout, StandardCharsets.UTF_8),
                    Files.readString(stderr, StandardCharsets.UTF_8));
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                process.waitFor(5, TimeUnit.SECONDS);
            }
        }
    }

    private record Result(int exitCode, String stdout, String stderr) {}
}
