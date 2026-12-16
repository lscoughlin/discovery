package org.github.lscoughlin.discovery.config;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;
class ConfigLoaderTest {
 @TempDir Path dir;
 private DiscoveryConfig load(String yaml) throws Exception { Files.writeString(dir.resolve("config.yaml"), yaml); return ConfigLoader.load(dir, Path.of("config.yaml")); }
 private static final String VALID = "clarity:\n  command: [clarity, serve]\nexpand:\n  provider: openai\n  model: test\nrerank:\n  provider: openrouter\n  model: test\n";
 @Test void defaultsAndMixedProviders() throws Exception { var c=load(VALID); assertEquals(10,c.clarity().timeout().toSeconds()); assertEquals(5,c.expand().timeout().toSeconds()); assertEquals(DiscoveryConfig.Mode.NATIVE,c.rerank().mode()); assertTrue(c.expand().reasoningEffort().isEmpty()); }
 @Test void sample() { assertNotNull(ConfigLoader.load(Path.of(System.getProperty("user.dir")), null)); }
 @Test void rejectsBadValues() { for (String text : new String[]{VALID+"extra: x\n", VALID.replace("model: test", "model: ''"), VALID.replace("command: [clarity, serve]", "command: []"), VALID.replace("provider: openai", "provider: unknown"), VALID.replace("model: test", "model: test\n  timeout_seconds: 0"), VALID.replace("provider: openai", "provider: anthropic\n  reasoning_effort: minimal"), VALID.replace("provider: openrouter", "provider: openai\n  mode: native"), VALID+"clarity: {}\n"}) assertThrows(ConfigException.class, () -> load(text)); }
}
