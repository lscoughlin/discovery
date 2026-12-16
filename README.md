# Discovery

Discovery is a Model Context Protocol (MCP) server that helps coding agents find relevant passages in a [Clarity](https://github.com/lscoughlin/clarity) index. Its read-only `research` tool expands a question into search variants, runs those searches alongside the original question, and reranks the results. It returns Clarity's original text and source citations.

## Install

Discovery requires Java 25 or later and access to a Clarity installation with a configured index. Download `discovery.zip` from the [latest release](https://github.com/lscoughlin/discovery/releases/latest) and run these commands from the download directory:

```sh
mkdir -p "$HOME/.local/discovery" "$HOME/.local/bin"
unzip -n discovery.zip -d "$HOME/.local/discovery"
ln -s "$HOME/.local/discovery/discovery.sh" "$HOME/.local/bin/discovery"
```

The launcher also works directly at `~/.local/discovery/discovery.sh`. It uses `JAVA_HOME` when it points to an executable Java runtime, then checks `PATH`.

Run `discovery --help` for available commands and `discovery --version` for the
installed version. Both `discovery` and `discovery mcp` start the stdio server.
Run `discovery mcp --help` for a complete configuration and tool-call example.

## Configure an MCP client

Edit the bundled `.discovery/config.yaml`. Set `clarity.command` to an argument list that launches Clarity in MCP mode against the project containing your index. Use an absolute path for `--dir` if the MCP client starts Discovery from a different directory.

```yaml
clarity:
  command: [clarity, mcp, --dir, /absolute/path/to/your/project]

expand:
  provider: openrouter
  model: google/gemini-3.1-flash-lite
  reasoning_effort: minimal

rerank:
  provider: openrouter
  mode: native
  model: qwen/qwen3-reranker-8b
```

In an MCP client that accepts a stdio server configuration, register Discovery using a command and arguments such as:

```json
{
  "mcpServers": {
    "discovery": {
      "command": "/absolute/path/to/.local/bin/discovery",
      "args": ["--config", "/absolute/path/to/.local/discovery/.discovery/config.yaml"]
    }
  }
}
```

Discovery reads `.discovery/config.yaml` from its working directory unless you
pass `--config`. Restart it after editing the config.

### API keys and environment variables

Set `api_key` separately under `expand` and `rerank` to override the selected
provider's environment default. The value can be a literal string in a private
config file or a reference to an environment variable supplied by your MCP
client or secret manager.

```yaml
expand:
  provider: openrouter
  model: "${DISCOVERY_EXPAND_MODEL}"
  api_key: "${DISCOVERY_EXPAND_KEY}"

rerank:
  provider: openrouter
  mode: native
  model: qwen/qwen3-reranker-8b
  api_key: "${DISCOVERY_RERANK_KEY}"
```

Discovery substitutes `${VAR}` in YAML values after parsing, including in
Clarity command arguments and timeout settings. An unset referenced variable
causes a startup configuration error. Substituted values are used as supplied
without shell evaluation or recursive expansion.

Omit a stage's `api_key` to use `OPENROUTER_API_KEY`, `ANTHROPIC_API_KEY`, or
`OPENAI_API_KEY` for that stage's provider. If that default key is unavailable,
the affected stage falls back. If you store a literal key, keep it in a private
file such as the Git-ignored `.discovery/config.local.yaml` and select that file
with `--config`. Keep literal keys out of the checked-in sample.

Expansion and reranking can use different providers and models. For OpenRouter native reranking, choose a model such as `qwen/qwen3-reranker-8b`, `mongodb/rerank-3-lite`, or `cohere/rerank-v3.5`. Anthropic and OpenAI use structured model output for reranking. To control expansion reasoning, set `expand.reasoning_effort` to a level supported by the selected model or omit it to use the provider default. See the [design](doc/design.md#configuration) for the full configuration reference.

## Use `research`

An MCP client can call `research` with these arguments:

```json
{
  "index": "docs",
  "question": "How does the server handle an outdated index?",
  "top_k": 5
}
```

Use a Clarity index name for `index`. `top_k` defaults to 5 and accepts values from 1 to 20. Hits include the passage text, heading, and original source location, typically a `path:line` citation. The result also reports whether expansion or reranking fell back and whether any Clarity searches failed.

If expansion is unavailable, Discovery searches with the original question. If reranking is unavailable, it returns the merged Clarity results. A missing provider key triggers the corresponding fallback.

## Data sent to providers

Clarity's index and search run locally. Discovery sends the question to the configured expansion provider and sends the question plus candidate excerpts to the configured reranking provider. Paths or identifiers in the question or excerpts travel with that text. Use hosted stages only for corpora you can share with the selected providers.

## Build from source

With Java 25, Maven, and [Go Task](https://taskfile.dev/):

```sh
task test   # Unit tests
task build  # Build and run unit and integration tests
task dist   # Build dist/discovery.zip with the JAR, launcher, config, and docs
```

You can also run `mvn verify` directly. Tests use local fixtures and require no hosted API keys.
