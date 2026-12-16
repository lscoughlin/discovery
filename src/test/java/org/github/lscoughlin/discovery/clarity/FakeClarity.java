package org.github.lscoughlin.discovery.clarity;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Standalone JSON-RPC fixture. A pair of barrier queries receives replies in reverse order. */
public final class FakeClarity {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    public static List<String> command(String... arguments) {
        var command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), FakeClarity.class.getName()));
        command.addAll(List.of(arguments));
        return List.copyOf(command);
    }

    public static void main(String[] args) throws Exception {
        JsonNode pending = null;
        try (var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            for (String line; (line = input.readLine()) != null; ) {
                JsonNode request = JSON.readTree(line);
                String method = request.path("method").asString();
                if (method.equals("initialize")) {
                    if (args.length > 0) {
                        Files.writeString(Path.of(args[0]), ProcessHandle.current().pid() + "\n",
                                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                    }
                    if (args.length > 1) {
                        Path release = Path.of(args[1]);
                        while (!Files.exists(release)) {
                            Thread.sleep(10);
                        }
                    }
                    reply(request, Map.of("protocolVersion", request.at("/params/protocolVersion").asString(),
                            "serverInfo", Map.of("name", "fake-clarity", "version", "1"), "capabilities",
                            Map.of("tools", Map.of())));
                    continue;
                }
                if (!method.equals("tools/call")) {
                    continue;
                }
                JsonNode arguments = request.at("/params/arguments");
                if (!request.at("/params/name").asString().equals("search")
                        || !arguments.path("index").isString()
                        || !arguments.path("top_n").isIntegralNumber()
                        || !arguments.path("syntax").asString().equals("hybrid")
                        || !arguments.path("full_text").isBoolean()
                        || arguments.path("full_text").asBoolean()) {
                    reply(request, Map.of("isError", true, "content", List.of()));
                    continue;
                }
                String query = arguments.path("query").asString();
                switch (query) {
                    case "empty" -> reply(request, hits(List.of()));
                    case "check-credential-environment" -> {
                        if (System.getenv("DISCOVERY_FIXTURE_PRIVATE_TOKEN") != null) {
                            reply(request, Map.of("isError", true, "content", List.of()));
                        } else {
                            reply(request, hits(List.of()));
                        }
                    }
                    case "missing" -> reply(request, Map.of("content", List.of()));
                    case "malformed" -> reply(request, hits(List.of(Map.of("location", 7))));
                    case "error" -> reply(request, Map.of("isError", true, "content", List.of()));
                    case "hold" -> { }
                    case "die" -> System.exit(17);
                    case "environment" -> hit(request, Boolean.toString(
                            System.getenv("OPENROUTER_API_KEY") == null
                            && System.getenv("ANTHROPIC_API_KEY") == null
                            && System.getenv("OPENAI_API_KEY") == null));
                    default -> {
                        if (query.startsWith("barrier")) {
                            if (pending == null) {
                                pending = request;
                            } else {
                                hit(request, query);
                                hit(pending, pending.at("/params/arguments/query").asString());
                                pending = null;
                            }
                        } else {
                            hit(request, query);
                        }
                    }
                }
            }
        }
    }

    private static void hit(JsonNode request, String text) throws Exception {
        reply(request, hits(List.of(
                Map.of("location", "doc.md:7", "heading", "Demo", "text", text, "truncated", true, "score", 12),
                Map.of("location", "README.md", "heading", "", "text", "second", "truncated", false))));
    }

    private static Map<String, Object> hits(List<?> records) {
        return Map.of("content", List.of(), "structuredContent", Map.of("hits", records));
    }

    private static void reply(JsonNode request, Map<String, Object> result) throws Exception {
        System.out.println(JSON.writeValueAsString(Map.of("jsonrpc", "2.0", "id", request.get("id"), "result", result)));
    }
}
