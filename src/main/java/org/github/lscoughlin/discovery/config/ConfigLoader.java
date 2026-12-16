package org.github.lscoughlin.discovery.config;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.github.lscoughlin.discovery.config.DiscoveryConfig.ApiKey;
import org.github.lscoughlin.discovery.config.DiscoveryConfig.Clarity;
import org.github.lscoughlin.discovery.config.DiscoveryConfig.Expansion;
import org.github.lscoughlin.discovery.config.DiscoveryConfig.Mode;
import org.github.lscoughlin.discovery.config.DiscoveryConfig.Provider;
import org.github.lscoughlin.discovery.config.DiscoveryConfig.Reranking;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.dataformat.yaml.YAMLFactory;
import tools.jackson.dataformat.yaml.YAMLMapper;

public final class ConfigLoader {
    private static final Path DEFAULT_PATH = Path.of(".discovery/config.yaml");
    private static final YAMLMapper YAML = YAMLMapper.builder(
                    YAMLFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();
    private static final Set<String> GENERAL_EFFORTS =
            Set.of("none", "minimal", "low", "medium", "high", "xhigh", "max");
    private static final Set<String> ANTHROPIC_EFFORTS =
            Set.of("low", "medium", "high", "xhigh", "max");

    private static final Pattern ENVIRONMENT_REFERENCE = Pattern.compile("\\$\\{([A-Za-z_][A-Za-z0-9_]*)}|\\$\\{");

    private final Map<String, String> environment;

    private ConfigLoader(Map<String, String> environment) {
        this.environment = environment;
    }

    public static DiscoveryConfig load(Path cwd, Path path) {
        return load(cwd, path, System.getenv());
    }

    public static DiscoveryConfig load(Path cwd, Path path, Map<String, String> environment) {
        return new ConfigLoader(environment).read(cwd, path);
    }

    private DiscoveryConfig read(Path cwd, Path path) {
        var resolved = cwd.resolve(path == null ? DEFAULT_PATH : path);
        JsonNode root;
        try {
            root = YAML.readTree(resolved.toFile());
        } catch (JacksonException e) {
            throw new ConfigException("Cannot read configuration at " + resolved);
        }

        checkFields(root, "configuration", Set.of("clarity", "expand", "rerank"));
        var clarity = root.get("clarity");
        var expand = root.get("expand");
        var rerank = root.get("rerank");
        checkFields(clarity, "clarity", Set.of("command", "timeout_seconds"));
        checkFields(expand, "expand", Set.of("provider", "model", "reasoning_effort", "timeout_seconds", "api_key"));
        checkFields(rerank, "rerank", Set.of("provider", "model", "mode", "timeout_seconds", "api_key"));

        return new DiscoveryConfig(
                new Clarity(command(clarity), timeout(clarity, "clarity", 10)),
                expansion(expand),
                reranking(rerank));
    }

    private Expansion expansion(JsonNode config) {
        var provider = enumValue(config, "expand", "provider", Provider.class);
        var effort = Optional.ofNullable(config.get("reasoning_effort"))
                .map(value -> nonblankText(config, "expand", "reasoning_effort"));
        var levels = provider == Provider.ANTHROPIC ? ANTHROPIC_EFFORTS : GENERAL_EFFORTS;
        if (effort.isPresent() && !levels.contains(effort.get())) {
            throw new ConfigException("Invalid expand.reasoning_effort for the configured provider");
        }
        return new Expansion(provider, nonblankText(config, "expand", "model"),
                effort, timeout(config, "expand", 5), apiKey(config, "expand"));
    }

    private Reranking reranking(JsonNode config) {
        var provider = enumValue(config, "rerank", "provider", Provider.class);
        var defaultMode = provider == Provider.OPENROUTER ? Mode.NATIVE : Mode.CHAT;
        var mode = config.has("mode") ? enumValue(config, "rerank", "mode", Mode.class) : defaultMode;
        if (mode == Mode.NATIVE && provider != Provider.OPENROUTER) {
            throw new ConfigException("Native reranking requires the OpenRouter provider");
        }
        return new Reranking(provider, nonblankText(config, "rerank", "model"),
                mode, timeout(config, "rerank", 5), apiKey(config, "rerank"));
    }

    private List<String> command(JsonNode clarity) {
        var command = clarity.get("command");
        if (command == null || !command.isArray() || command.isEmpty()) {
            throw new ConfigException("Expected a nonempty array for clarity.command");
        }
        var arguments = new ArrayList<String>();
        for (var argument : command) {
            if (!argument.isTextual()) {
                throw new ConfigException("Expected string arguments for clarity.command");
            }
            var text = resolve(argument.asString(), "clarity.command", null);
            if (text.indexOf('\0') >= 0) {
                throw new ConfigException("Expected string arguments for clarity.command");
            }
            arguments.add(text);
        }
        if (arguments.getFirst().isBlank()) {
            throw new ConfigException("Expected an executable in clarity.command");
        }
        return arguments;
    }

    private static void checkFields(JsonNode node, String section, Set<String> allowed) {
        if (node == null || !node.isObject()) {
            throw new ConfigException("Expected an object for " + section);
        }
        if (!allowed.containsAll(node.propertyNames())) {
            throw new ConfigException("Unknown field in " + section);
        }
    }

    private Optional<ApiKey> apiKey(JsonNode config, String section) {
        if (!config.has("api_key")) {
            return Optional.empty();
        }
        var references = new HashSet<String>();
        var value = nonblankText(config, section, "api_key", references);
        if (value.chars().anyMatch(Character::isISOControl)) {
            throw new ConfigException("Invalid control character in " + section + ".api_key");
        }
        return Optional.of(new ApiKey(value, references));
    }

    private String nonblankText(JsonNode config, String section, String key) {
        return nonblankText(config, section, key, null);
    }

    private String nonblankText(JsonNode config, String section, String key, Set<String> references) {
        var node = config.get(key);
        var field = section + "." + key;
        if (node == null || !node.isTextual()) {
            throw new ConfigException("Expected a nonblank string for " + field);
        }
        var value = resolve(node.asString(), field, references);
        if (value.isBlank()) {
            throw new ConfigException("Expected a nonblank string for " + field);
        }
        return value;
    }

    private String resolve(String text, String field, Set<String> references) {
        var matcher = ENVIRONMENT_REFERENCE.matcher(text);
        if (!matcher.find()) {
            return text;
        }
        var resolved = new StringBuilder();
        do {
            var name = matcher.group(1);
            if (name == null) {
                throw new ConfigException("Invalid environment variable reference in " + field);
            }
            var value = environment.get(name);
            if (value == null) {
                throw new ConfigException("Environment variable " + name + " is not set for " + field);
            }
            if (references != null) {
                references.add(name);
            }
            matcher.appendReplacement(resolved, Matcher.quoteReplacement(value));
        } while (matcher.find());
        return matcher.appendTail(resolved).toString();
    }

    private <E extends Enum<E>> E enumValue(JsonNode config, String section, String key, Class<E> type) {
        var value = nonblankText(config, section, key);
        try {
            return Enum.valueOf(type, value.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new ConfigException("Unsupported value for " + section + "." + key);
        }
    }

    private Duration timeout(JsonNode config, String section, long fallback) {
        var node = config.get("timeout_seconds");
        if (node == null) {
            return Duration.ofSeconds(fallback);
        }

        long seconds;
        if (node.isIntegralNumber() && node.canConvertToLong()) {
            seconds = node.longValue();
        } else if (node.isTextual() && node.asString().contains("${")) {
            var value = resolve(node.asString(), section + ".timeout_seconds", null);
            try {
                seconds = Long.parseLong(value);
            } catch (NumberFormatException e) {
                throw invalidTimeout(section);
            }
        } else {
            throw invalidTimeout(section);
        }
        if (seconds <= 0 || seconds > Long.MAX_VALUE / 1_000_000_000) {
            throw invalidTimeout(section);
        }
        return Duration.ofSeconds(seconds);
    }

    private static ConfigException invalidTimeout(String section) {
        return new ConfigException("Expected a positive timeout in seconds for " + section + ".timeout_seconds");
    }
}
