# AGENTS.md

<!-- CODEGRAPH_START -->
## CodeGraph

If the repository you are inspecting has a `.codegraph/` directory, use
`codegraph_explore` before searching or reading code. The shell equivalent is
`codegraph explore "<symbols or question>"`. If there is no index, use ordinary
source inspection. Creating an index is the user's decision.
<!-- CODEGRAPH_END -->

## Project

Discovery is a standalone stdio MCP server for coding agents. Its single
read-only tool, `research(index, question, top_k)`, uses independently configured providers
to expand a question and rerank passages retrieved through Clarity's existing MCP `search`
tool. The sibling checkout at `../clarity` is the reference for that interface.
Discovery owns query planning, parallel search, deduplication, and ranking.
Clarity owns corpus parsing, indexes, embeddings, and retrieval.

The implementation contract and runtime setup are in
[doc/design.md](doc/design.md). Keep design documentation under `doc/`.
Discovery builds as one Maven module targeting Java 25. Use the same
picocli, MCP Java SDK, Jackson 3, SLF4J/Logback, and JUnit versions as the
sibling Clarity checkout where practical. Discovery uses the JDK HTTP
client to call model providers.

## Contracts

- Call Clarity as a stdio MCP client. Use structured search hits and preserve
  Clarity's original text and location in the tool result.
- Load `.discovery/config.yaml` at startup. Keep expansion and reranking as
  separate provider interfaces, and select the provider and model for each
  stage from config. Honor optional `expand.reasoning_effort` in the expansion
  adapter. The checked-in sample uses Gemini and Qwen via OpenRouter.
- Send only the question as request-specific input to expansion. Send the
  original question and candidate excerpts to the configured reranker.
- When query generation fails, use the original question. When reranking fails,
  return the merged Clarity candidates in deterministic order.
- Resolve `${VAR}` references in YAML values after parsing. Each stage's
  optional `api_key` overrides the provider's environment default. Keep literal
  keys out of tracked files. `.credentials` and `.discovery/config.local.yaml`
  are Git-ignored. Strip the default provider key variables and any variables
  referenced by configured keys from the Clarity child environment.
- Declare CLI commands and options in picocli. Preserve both the default
  stdio invocation and the explicit `mcp` command.
- During MCP sessions, reserve stdout for protocol messages. Send runtime
  diagnostics to stderr via SLF4J. Keep questions, excerpts, and credentials
  out of diagnostics.

## Verification

Add tests under `src/test/java` for tool and pipeline behavior. Use a fake
Clarity stdio process and fake provider HTTP endpoints for integration
coverage. Test runs use fixtures and require no live credentials or hosted
requests. Run `mvn verify` to test and package the server.
