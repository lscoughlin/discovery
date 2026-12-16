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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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
