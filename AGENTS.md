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
This checkout starts with design documentation. Use one Maven module targeting
Java 25 for implementation, with MCP Java SDK 2.0.1, the JDK HTTP client,
Jackson 3 with YAML support, SLF4J/Logback, and JUnit 5.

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
- Read `OPENROUTER_API_KEY`, `ANTHROPIC_API_KEY`, and `OPENAI_API_KEY` from the
  process environment. The local `.credentials` file is Git-ignored. Keep its
  values out of source, config, logs, tests, and the Clarity child environment.
- Keep stdout reserved for MCP. Send runtime diagnostics to stderr via SLF4J.
  Keep questions, excerpts, and credentials out of diagnostics.

## Verification

Add tests under `src/test/java` for tool and pipeline behavior. Use a fake
Clarity stdio process and fake provider HTTP endpoints for integration
coverage. Test runs use fixtures and require no live credentials or hosted
requests. Run `mvn verify` once the build exists.
