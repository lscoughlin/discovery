package org.github.lscoughlin.discovery.mcp;

import io.modelcontextprotocol.server.McpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import org.github.lscoughlin.discovery.QueryExpander;
import org.github.lscoughlin.discovery.Reranker;
import org.github.lscoughlin.discovery.clarity.ClarityClient;
import org.github.lscoughlin.discovery.config.ConfigException;
import org.github.lscoughlin.discovery.config.ConfigLoader;
import org.github.lscoughlin.discovery.config.DiscoveryConfig;
import org.github.lscoughlin.discovery.config.DiscoveryConfig.ApiKey;
import org.github.lscoughlin.discovery.config.DiscoveryConfig.Provider;
import org.github.lscoughlin.discovery.provider.anthropic.AnthropicAdapter;
import org.github.lscoughlin.discovery.provider.http.JdkJsonHttpSender;
import org.github.lscoughlin.discovery.provider.http.JsonHttpSender;
import org.github.lscoughlin.discovery.provider.openai.OpenAiAdapter;
import org.github.lscoughlin.discovery.provider.openrouter.OpenRouterProvider;
import org.github.lscoughlin.discovery.research.ResearchService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.ExitCode;
import picocli.CommandLine.IVersionProvider;
import picocli.CommandLine.Option;
import picocli.CommandLine.ScopeType;
import reactor.core.publisher.Mono;

@Command(name = "discovery", mixinStandardHelpOptions = true, versionProvider = Main.Version.class,
        subcommands = CommandLine.HelpCommand.class,
        description = "Find and rerank passages from a Clarity index for coding agents over stdio MCP.",
        footer = DiscoveryHelp.SETUP_AND_USAGE)
public final class Main implements Callable<Integer> {
    private static final Logger LOG = LoggerFactory.getLogger(Main.class);
    private static final Endpoints PRODUCTION = new Endpoints(
            URI.create("https://openrouter.ai"),
            URI.create("https://api.anthropic.com/v1/messages"),
            URI.create("https://api.openai.com/v1/responses"));

    @Option(names = "--config", paramLabel = "PATH", scope = ScopeType.INHERIT,
            description = "Configuration file. Defaults to .discovery/config.yaml in the working directory.")
    private Path configPath;

    public static void main(String[] args) {
        System.exit(new CommandLine(new Main())
                .setExpandAtFiles(false)
                .setInterpolateVariables(false) // Keep YAML environment references literal in help.
                .execute(args));
    }

    @Override
    public Integer call() {
        var cwd = Path.of("").toAbsolutePath();
        try {
            if (configPath != null && configPath.toString().isBlank()) {
                throw new ConfigException("Expected a nonblank path for --config");
            }
            var environment = System.getenv();
            var config = ConfigLoader.load(cwd, configPath, environment);
            serve(cwd, config, environment, PRODUCTION, System.in, System.out);
            return ExitCode.OK;
        } catch (ConfigException e) {
            LOG.atError().log(e.getMessage());
            return ExitCode.USAGE;
        } catch (IOException | RuntimeException e) {
            LOG.atError().log("Discovery could not serve MCP over stdio");
            return ExitCode.SOFTWARE;
        }
    }

    @Command(name = "mcp", mixinStandardHelpOptions = true, versionProvider = Version.class,
            description = "Start the read-only research tool as a stdio MCP server.",
            footer = DiscoveryHelp.SETUP_AND_USAGE)
    int mcp() {
        return call();
    }

    public static final class Version implements IVersionProvider {
        @Override
        public String[] getVersion() {
            return new String[] {"discovery " + version()};
        }
    }

    private static String version() {
        return Objects.requireNonNullElse(Main.class.getPackage().getImplementationVersion(), "development");
    }

    static void serve(Path cwd, DiscoveryConfig config, Map<String, String> environment,
            Endpoints endpoints, InputStream input, OutputStream output) throws IOException {
        var transport = new CancellableStdioTransport(input, output);
        var credentialVariables = new HashSet<String>();
        config.expand().apiKey().ifPresent(key -> credentialVariables.addAll(key.environmentVariables()));
        config.rerank().apiKey().ifPresent(key -> credentialVariables.addAll(key.environmentVariables()));
        var clarity = new ClarityClient(config.clarity(), cwd, credentialVariables);
        var http = HttpClient.newHttpClient();
        var shutdown = Thread.ofPlatform().unstarted(() -> close(transport, clarity, http));
        Runtime.getRuntime().addShutdownHook(shutdown);
        try {
            var sender = new JdkJsonHttpSender(http);
            var service = new ResearchService(expander(config.expand(), environment, endpoints, sender),
                    clarity, reranker(config.rerank(), environment, endpoints, sender),
                    config.expand().timeout(), config.clarity().timeout(), config.rerank().timeout());
            McpServer.async(transport).serverInfo("discovery", version())
                    .instructions(DiscoveryHelp.MCP_INSTRUCTIONS)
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
        var key = credential(config.apiKey(), config.provider(), environment);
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
        var key = credential(config.apiKey(), config.provider(), environment);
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

    private static String credential(Optional<ApiKey> apiKey, Provider provider, Map<String, String> environment) {
        return apiKey.map(ApiKey::value).orElseGet(() -> environment.get(switch (provider) {
            case OPENROUTER -> "OPENROUTER_API_KEY";
            case ANTHROPIC -> "ANTHROPIC_API_KEY";
            case OPENAI -> "OPENAI_API_KEY";
        }));
    }

    private static <T> CompletableFuture<T> missingCredential() {
        return CompletableFuture.failedFuture(new IllegalStateException("Missing provider credential"));
    }

    record Endpoints(URI openRouter, URI anthropic, URI openAi) {}
}
