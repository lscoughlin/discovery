package org.github.lscoughlin.discovery.config;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.dataformat.yaml.YAMLFactory;
import tools.jackson.dataformat.yaml.YAMLMapper;
import static org.github.lscoughlin.discovery.config.DiscoveryConfig.*;

public final class ConfigLoader {
    private ConfigLoader() {}
    public static DiscoveryConfig load(Path cwd, Path path) {
        Path resolved = cwd.resolve(path == null ? Path.of(".discovery/config.yaml") : path);
        try {
            var mapper = YAMLMapper.builder(YAMLFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build()).build();
            JsonNode root = mapper.readTree(resolved.toFile());
            fields(root, Set.of("clarity", "expand", "rerank"));
            JsonNode c = root.get("clarity"), e = root.get("expand"), r = root.get("rerank");
            fields(c, Set.of("command", "timeout_seconds"));
            fields(e, Set.of("provider", "model", "reasoning_effort", "timeout_seconds"));
            fields(r, Set.of("provider", "model", "mode", "timeout_seconds"));
            JsonNode cmd = c.get("command");
            if (cmd == null || !cmd.isArray() || cmd.isEmpty()) throw new ConfigException("invalid clarity command");
            var command = new ArrayList<String>();
            for (JsonNode part : cmd) { if (!part.isTextual() || part.asString().isBlank()) throw new ConfigException("invalid clarity command"); command.add(part.asString()); }
            Provider ep = provider(e), rp = provider(r);
            String effort = e.has("reasoning_effort") ? string(e, "reasoning_effort") : null;
            Set<String> efforts = ep == Provider.ANTHROPIC ? Set.of("low", "medium", "high", "xhigh", "max") : Set.of("none", "minimal", "low", "medium", "high", "xhigh", "max");
            if (effort != null && !efforts.contains(effort)) throw new ConfigException("invalid reasoning effort");
            Mode mode = r.has("mode") ? parseMode(string(r, "mode")) : rp == Provider.OPENROUTER ? Mode.NATIVE : Mode.CHAT;
            if (mode == Mode.NATIVE && rp != Provider.OPENROUTER) throw new ConfigException("unsupported reranking mode");
            return new DiscoveryConfig(new Clarity(command, timeout(c, 10)), new Expansion(ep, string(e, "model"), Optional.ofNullable(effort), timeout(e, 5)), new Reranking(rp, string(r, "model"), mode, timeout(r, 5)));
        } catch (ConfigException ex) { throw ex; } catch (Exception ex) { throw new ConfigException("cannot load configuration", ex); }
    }
    private static void fields(JsonNode n, Set<String> allowed) {
        if (n == null || !n.isObject()) throw new ConfigException("expected configuration object");
        n.propertyNames().forEach(k -> { if (!allowed.contains(k)) throw new ConfigException("unknown configuration field: " + k); });
    }
    private static String string(JsonNode n, String key) {
        JsonNode v = n.get(key); if (v == null || !v.isTextual() || v.asString().isBlank()) throw new ConfigException("invalid " + key); return v.asString();
    }
    private static Provider provider(JsonNode n) { try { return Provider.valueOf(string(n, "provider").toUpperCase(Locale.ROOT)); } catch (IllegalArgumentException ex) { throw new ConfigException("invalid provider"); } }
    private static Mode parseMode(String s) { try { return Mode.valueOf(s.toUpperCase(Locale.ROOT)); } catch (IllegalArgumentException ex) { throw new ConfigException("invalid mode"); } }
    private static Duration timeout(JsonNode n, long fallback) {
        JsonNode v = n.get("timeout_seconds"); if (v == null) return Duration.ofSeconds(fallback);
        if (!v.isIntegralNumber() || !v.canConvertToLong() || v.longValue() <= 0) throw new ConfigException("invalid timeout");
        try { Duration d = Duration.ofSeconds(v.longValue()); d.toNanos(); return d; } catch (ArithmeticException ex) { throw new ConfigException("invalid timeout"); }
    }
}
