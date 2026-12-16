package org.github.lscoughlin.discovery.clarity;

import io.modelcontextprotocol.json.TypeRef;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.spec.McpClientTransport;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpSchema.JSONRPCMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;
import tools.jackson.databind.json.JsonMapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

final class ClarityStdioTransport implements McpClientTransport {
    private static final Logger LOG = LoggerFactory.getLogger(ClarityStdioTransport.class);
    private static final int MAX_FRAME_CHARS = 16 * 1024 * 1024;
    private static final JacksonMcpJsonMapper MAPPER = new JacksonMcpJsonMapper(JsonMapper.builder().build());
    private final ProcessBuilder builder;
    private final Runnable disconnected;
    private final Sinks.One<Process> started = Sinks.one();
    private Process child;
    private volatile boolean stopped;

    ClarityStdioTransport(List<String> command, Path directory, Set<String> credentialVariables, Runnable disconnected) {
        builder = new ProcessBuilder(command).directory(directory.toFile());
        stripProviderKeys(builder, credentialVariables);
        this.disconnected = disconnected;
    }

    static void stripProviderKeys(ProcessBuilder builder, Set<String> credentialVariables) {
        var environment = builder.environment();
        environment.remove("OPENROUTER_API_KEY");
        environment.remove("ANTHROPIC_API_KEY");
        environment.remove("OPENAI_API_KEY");
        credentialVariables.forEach(environment::remove);
    }

    @Override
    public Mono<Void> connect(Function<Mono<JSONRPCMessage>, Mono<JSONRPCMessage>> handler) {
        return Mono.<Void>fromRunnable(() -> {
            Process process = start();
            Thread.startVirtualThread(() -> readMessages(process, handler));
            Thread.startVirtualThread(() -> drainDiagnostics(process));
            process.onExit().thenRun(this::disconnect);
            started.tryEmitValue(process);
        }).doOnError(started::tryEmitError).subscribeOn(Schedulers.boundedElastic());
    }

    private synchronized Process start() {
        if (stopped || child != null) {
            throw new IllegalStateException("Clarity transport is unavailable");
        }
        try {
            child = builder.start();
            return child;
        } catch (IOException error) {
            throw new IllegalStateException("Could not start Clarity subprocess");
        }
    }

    private void readMessages(Process process, Function<Mono<JSONRPCMessage>, Mono<JSONRPCMessage>> handler) {
        try (var reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            var frame = new StringBuilder();
            int character;
            while (!stopped && (character = reader.read()) != -1) {
                if (character == '\n') {
                    JSONRPCMessage message = McpSchema.deserializeJsonRpcMessage(MAPPER, frame.toString());
                    frame.setLength(0);
                    handler.apply(Mono.just(message)).subscribe(ignored -> {}, error -> disconnect());
                } else {
                    if (frame.length() >= MAX_FRAME_CHARS) {
                        throw new IOException("Clarity frame exceeds size limit");
                    }
                    frame.append((char) character);
                }
            }
        } catch (IOException | RuntimeException error) {
            // Frame contents and exception details can contain questions or excerpts.
        } finally {
            disconnect();
        }
    }

    private void drainDiagnostics(Process process) {
        try (var stderr = process.getErrorStream()) {
            if (stderr.read() != -1) {
                LOG.debug("Clarity subprocess emitted diagnostics");
                stderr.transferTo(OutputStream.nullOutputStream());
            }
        } catch (IOException error) {
            if (!stopped) {
                LOG.debug("Could not read Clarity subprocess diagnostics");
            }
        }
    }

    @Override
    public Mono<Void> sendMessage(JSONRPCMessage message) {
        return started.asMono().flatMap(process -> Mono.<Void>fromRunnable(() -> {
            if (stopped) {
                throw new IllegalStateException("Clarity transport is closed");
            }
            try {
                byte[] frame = (MAPPER.writeValueAsString(message) + "\n").getBytes(StandardCharsets.UTF_8);
                var stdin = process.getOutputStream();
                synchronized (stdin) {
                    stdin.write(frame);
                    stdin.flush();
                }
            } catch (IOException error) {
                disconnect();
                throw new IllegalStateException("Could not send Clarity MCP message");
            }
        }).subscribeOn(Schedulers.boundedElastic()));
    }

    private void disconnect() {
        if (!stopped) {
            disconnected.run();
        }
    }

    @Override
    public <T> T unmarshalFrom(Object data, TypeRef<T> typeRef) {
        return MAPPER.convertValue(data, typeRef);
    }

    @Override
    public Mono<Void> closeGracefully() {
        return Mono.fromRunnable(this::stop);
    }

    synchronized void stop() {
        if (stopped) {
            return;
        }
        stopped = true;
        started.tryEmitError(new IllegalStateException("Clarity transport is closed"));
        if (child == null || !child.isAlive()) {
            return;
        }
        // ProcessHandle signals without contending with a writer blocked on the stdin pipe.
        child.toHandle().destroy();
        try {
            if (!child.waitFor(250, TimeUnit.MILLISECONDS)) {
                child.toHandle().destroyForcibly();
                if (!child.waitFor(750, TimeUnit.MILLISECONDS)) {
                    LOG.warn("Clarity subprocess did not exit within the shutdown budget");
                }
            }
        } catch (InterruptedException error) {
            child.toHandle().destroyForcibly();
            Thread.currentThread().interrupt();
        }
    }
}
