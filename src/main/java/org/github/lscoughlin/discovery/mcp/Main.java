package org.github.lscoughlin.discovery.mcp;

import io.modelcontextprotocol.server.McpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import org.github.lscoughlin.discovery.QueryExpander;
import org.github.lscoughlin.discovery.Reranker;
import org.github.lscoughlin.discovery.clarity.ClarityClient;
import org.github.lscoughlin.discovery.config.ConfigException;
import org.github.lscoughlin.discovery.config.ConfigLoader;
import org.github.lscoughlin.discovery.config.DiscoveryConfig;
import org.github.lscoughlin.discovery.config.DiscoveryConfig.Provider;
import org.github.lscoughlin.discovery.provider.anthropic.AnthropicAdapter;
import org.github.lscoughlin.discovery.provider.http.JdkJsonHttpSender;
import org.github.lscoughlin.discovery.provider.http.JsonHttpSender;
import org.github.lscoughlin.discovery.provider.openai.OpenAiAdapter;
import org.github.lscoughlin.discovery.provider.openrouter.OpenRouterProvider;
import org.github.lscoughlin.discovery.research.ResearchService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Mono;

public final class Main {
    private static final Logger LOG = LoggerFactory.getLogger(Main.class);
    private static final Endpoints PRODUCTION = new Endpoints(
            URI.create("https://openrouter.ai"),
            URI.create("https://api.anthropic.com/v1/messages"),
            URI.create("https://api.openai.com/v1/responses"));

    private Main() {}

    public static void main(String[] args) {
        var cwd = Path.of("").toAbsolutePath();
        try {
            var config = ConfigLoader.load(cwd, configPath(args));
            serve(cwd, config, System.getenv(), PRODUCTION, System.in, System.out);
        } catch (ConfigException e) {
            LOG.atError().log(e.getMessage());
            System.exit(2);
        } catch (IOException | RuntimeException e) {
            LOG.atError().log("Discovery could not serve MCP over stdio");
            System.exit(1);
        }
    }

    private static Path configPath(String[] args) {
        if (args.length == 0) {
            return null;
        }
        if (args.length == 2 && "--config".equals(args[0]) && !args[1].isBlank()) {
            try {
                return Path.of(args[1]);
            } catch (InvalidPathException e) {
                throw new ConfigException("Invalid --config path");
            }
        }
        throw new ConfigException("Usage: java -jar discovery.jar [--config PATH]");
    }

    static void serve(Path cwd, DiscoveryConfig config, Map<String, String> environment,
            Endpoints endpoints, InputStream input, OutputStream output) throws IOException {
        var transport = new CancellableStdioTransport(input, output);
        var clarity = new ClarityClient(config.clarity(), cwd);
        var http = HttpClient.newHttpClient();
        var shutdown = Thread.ofPlatform().unstarted(() -> close(transport, clarity, http));
        Runtime.getRuntime().addShutdownHook(shutdown);
        try {
            var sender = new JdkJsonHttpSender(http);
            var service = new ResearchService(expander(config.expand(), environment, endpoints, sender),
                    clarity, reranker(config.rerank(), environment, endpoints, sender),
                    config.expand().timeout(), config.clarity().timeout(), config.rerank().timeout());
            var version = Objects.requireNonNullElse(Main.class.getPackage().getImplementationVersion(), "development");
            McpServer.async(transport).serverInfo("discovery", version)
                    .tools(ResearchTool.specification(request -> Mono.fromFuture(service.research(request))))
                    .build();
            transport.serve();
        } finally {
            close(transport, clarity, http);
            try {
                Runtime.getRuntime().removeShutdownHook(shutdown);
            } catch (IllegalStateException e) {
                // JVM shutdown is already running.
            }
        }
    }

    private static void close(CancellableStdioTransport transport, ClarityClient clarity, HttpClient http) {
        try {
            transport.close();
            clarity.close();
        } finally {
            http.shutdownNow();
        }
    }

    private static QueryExpander expander(DiscoveryConfig.Expansion config, Map<String, String> environment,
            Endpoints endpoints, JsonHttpSender sender) {
        var key = credential(config.provider(), environment);
        if (key == null || key.isBlank()) {
            return (question, remaining) -> missingCredential();
        }
        var effort = config.reasoningEffort().orElse(null);
        return switch (config.provider()) {
            case OPENROUTER -> new OpenRouterProvider(endpoints.openRouter(), key, sender)
                    .expander(config.model(), effort);
            case ANTHROPIC -> new AnthropicAdapter(endpoints.anthropic(), key, config.model(), effort, sender);
            case OPENAI -> new OpenAiAdapter(endpoints.openAi(), key, config.model(), effort, sender);
        };
    }

    private static Reranker reranker(DiscoveryConfig.Reranking config, Map<String, String> environment,
            Endpoints endpoints, JsonHttpSender sender) {
        var key = credential(config.provider(), environment);
        if (key == null || key.isBlank()) {
            return (question, excerpts, limit, remaining) -> missingCredential();
        }
        return switch (config.provider()) {
            case OPENROUTER -> {
                var provider = new OpenRouterProvider(endpoints.openRouter(), key, sender);
                yield switch (config.mode()) {
                    case NATIVE -> provider.nativeReranker(config.model());
                    case CHAT -> provider.chatReranker(config.model());
                };
            }
            case ANTHROPIC -> new AnthropicAdapter(endpoints.anthropic(), key, config.model(), null, sender);
            case OPENAI -> new OpenAiAdapter(endpoints.openAi(), key, config.model(), null, sender);
        };
    }

    private static String credential(Provider provider, Map<String, String> environment) {
        return environment.get(switch (provider) {
            case OPENROUTER -> "OPENROUTER_API_KEY";
            case ANTHROPIC -> "ANTHROPIC_API_KEY";
            case OPENAI -> "OPENAI_API_KEY";
        });
    }

    private static <T> CompletableFuture<T> missingCredential() {
        return CompletableFuture.failedFuture(new IllegalStateException("Missing provider credential"));
    }

    record Endpoints(URI openRouter, URI anthropic, URI openAi) {}
}
