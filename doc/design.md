# Discovery design

Discovery gives a coding agent one read-only MCP tool for finding evidence in a
Clarity index. It expands the question with a configured model, runs Clarity
searches concurrently, and reranks the merged passages with a separately
configured model. The first version uses one search round.

```mermaid
sequenceDiagram
    participant Agent as Coding agent
    participant Discovery
    participant Expander as Query expander
    participant Reranker
    participant Clarity
    Agent->>Discovery: research(index, question, top_k)
    Discovery->>Expander: Generate up to three search queries
    Expander-->>Discovery: Query variants
    Discovery->>Clarity: Concurrent search calls for question and variants
    Clarity-->>Discovery: Structured search hits
    Discovery->>Reranker: Rerank question against merged excerpts
    Reranker-->>Discovery: Ordered candidate indices
    Discovery-->>Agent: Original passages with source locations
```

## MCP contract

Expose `research` over stdio with the MCP `readOnlyHint` annotation. Validate
arguments before calling either dependency.

| Argument | Contract |
| --- | --- |
| `index` | Required nonblank string. A configured index name in the selected Clarity project. |
| `question` | Required nonblank string, up to 4,000 Unicode code points. Preserve the original value for search and reranking. |
| `top_k` | Optional integer from 1 to 20, default 5. |

Return structured content with `hits`, `query_expansion` (`used`, `none`, or
`fallback`), `ranking` (`reranked` or `merged`), and `partial_search` (boolean).
Each hit contains `location`, `heading`, `text`, and `truncated` as returned by
Clarity. Also render the returned passages and citations as MCP text content for
clients that display text only. If the result is degraded, include a short
status message in the text output. Return up to `top_k` hits. Preserve
Clarity's bare path when its response supplies no line number.

## Retrieval pipeline

1. **Expand the question.** Ask the configured expander using a fixed
   instruction to produce up to
   three distinct, focused search strings and a structured response of the
   form `{"queries":["..."]}`. The user message contains just the question.
   Request JSON Schema output and validate the shape locally. Trim generated
   queries and discard blank or overlong entries. Deduplicate using trimmed
   strings, including against the original question. Keep up to three surviving
   variants in model order and put the unchanged original question first. Apply
   the same 4,000-code-point limit to each variant.
   On HTTP failure, timeout, refusal, or malformed output, use the original
   question alone. A valid response with zero usable variants also searches
   with the original question and reports `query_expansion: none`.
2. **Search Clarity.** Issue all searches concurrently over one initialized MCP
   session. Call `search` with `index`, `query`, `top_n = max(10, top_k)`,
   `syntax = "hybrid"`, and `full_text = false`. Read
   `structuredContent.hits` from each result. In the current Clarity contract
   `location` encodes source path and chunk start line, or the bare path
   when a line is unavailable. Use the exact location string as the deduplication
   key and preserve it in citations. Treat an MCP tool error, transport error,
   or missing or invalid structured hits as a failed search. Use successful
   responses when some searches fail and set `partial_search: true`. If all
   searches fail, return an MCP tool error. A successful response with no
   matches counts as a successful search.
   [Clarity MCP contract](https://github.com/lscoughlin/clarity/blob/main/clarity-cli/src/main/java/org/github/lscoughlin/clarity/mcp/ClarityMcpServer.java) ·
   [Clarity location format](https://github.com/lscoughlin/clarity/blob/main/clarity-daemon/src/main/java/org/github/lscoughlin/clarity/daemon/Hit.java)
3. **Merge candidates.** For each location, keep the first hit in query order
   (original first, then the model's order) and count each location at most
   once per search list. Sum `1 / (60 + rank)` over the search lists where
   the location appears, with rank starting at 1. Sort by descending fused
   score, then by first query and rank, then by location. This gives
   deterministic fallback results independent of search completion order.
   Send at most the first 40 unique candidates to reranking.
4. **Rerank excerpts.** Send the original question and the capped candidate
   excerpts to the configured reranker. Cap every outbound excerpt at 2,000
   Unicode code points because Clarity may return a full chunk even when
   snippets are requested. Ask for `min(top_k, candidate_count)` results.
   Each returned zero-based index selects an original Clarity hit. Use the
   returned order and report `ranking: reranked`. If reranking fails or
   returns invalid results, including duplicates, out-of-range indices, or
   the wrong result count, return the first `top_k` merged hits with
   `ranking: merged`. Skip reranking for an empty list and report
   `ranking: merged`. Return the original Clarity text in either case.

## Configuration

Load [`.discovery/config.yaml`](../.discovery/config.yaml) from the working
directory at startup. An optional `--config PATH` selects a different file.
Use the working directory for relative paths passed to Clarity even when
`--config` points elsewhere. Read the file once at startup and restart to apply
changes. Report a missing file, unknown field, unsupported provider and mode
pair, blank model ID, or invalid timeout as a configuration error. Treat a
model rejection from a provider at request time as a failure of that stage.

| Field | Contract |
| --- | --- |
| `clarity.command` | Required nonempty string array with the executable followed by arguments. Use a PATH executable or an explicit path. |
| `clarity.timeout_seconds` | Positive integer, default 10, for the parallel search round including connection setup. |
| `expand.provider`, `rerank.provider` | Required per stage. Choose `openrouter`, `anthropic`, or `openai`. |
| `expand.api_key`, `rerank.api_key` | Optional nonblank string, either a literal or an environment reference. Overrides the selected provider's default key for that stage. |
| `expand.model`, `rerank.model` | Required per stage. Use the model ID accepted by that provider and endpoint. OpenRouter uses slugs such as `google/gemini-3.1-flash-lite`. |
| `expand.reasoning_effort` | Optional model-specific reasoning level. Omit it to use the provider default. The sample sets `minimal` for Gemini Flash Lite. |
| `rerank.mode` | `native` for OpenRouter's dedicated rerank API, or `chat` for structured model ranking. Defaults to `native` on OpenRouter and `chat` on Anthropic and OpenAI. |
| `expand.timeout_seconds`, `rerank.timeout_seconds` | Positive integer per stage, default 5. |

String values support `${VAR}` substitutions after YAML parsing. Quote
references inside flow-style YAML arrays, for example
`command: [clarity, mcp, --dir, "${CLARITY_PROJECT}"]`. Substitution preserves a
command argument as one string even if its value contains spaces. A referenced
variable must be set, and the resolved value must satisfy the field's
validation. Referenced timeout values must resolve to positive integers.
Discovery substitutes once and performs no shell evaluation.

To use a different dedicated OpenRouter reranker, keep `provider: openrouter`
and `mode: native`, and set `model` to an eligible slug such as
`mongodb/rerank-3-lite` (VoyageAI by MongoDB) or `cohere/rerank-v3.5`.
Provider and mode select the API adapter. The model ID is passed to the API
as configured. [MongoDB reranker](https://openrouter.ai/mongodb/rerank-3-lite) ·
[Cohere reranker](https://openrouter.ai/cohere/rerank-v3.5)

For example, use a direct OpenAI model for query expansion and Cohere through
OpenRouter for reranking. Replace the two stage blocks in the sample with:

```yaml
expand:
  provider: openai
  model: gpt-4o-mini

rerank:
  provider: openrouter
  mode: native
  model: cohere/rerank-v3.5
```

For direct Anthropic expansion or reranking, choose `provider: anthropic` and
a Claude model that supports structured outputs. For either direct provider,
select `mode: chat` for reranking or use its default.

## Provider adapters

Use two stage interfaces. `QueryExpander.expand(question)` returns query
strings. `Reranker.rerank(question, excerpts, limit)` returns ordered,
zero-based indices into the supplied excerpts. Both honor the configured
deadline and request cancellation. Select implementations at startup.
The research pipeline owns query deduplication, excerpt limits, index
validation, fallbacks, and mapping back to Clarity results. It receives
provider-independent values from both adapters.

| Provider | Expansion and `chat` ranking | `native` ranking | Credential |
| --- | --- | --- | --- |
| OpenRouter | Chat Completions with JSON Schema in `response_format` | `POST /api/v1/rerank` with `model`, `query`, `documents`, and `top_n` | `OPENROUTER_API_KEY` |
| Anthropic | Messages API with JSON Schema in `output_config.format` | Unsupported configuration | `ANTHROPIC_API_KEY` |
| OpenAI | Responses API with JSON Schema in `text.format` | Unsupported configuration | `OPENAI_API_KEY` |

Share the structured-output adapter for expansion and chat ranking within
each provider. Expansion expects `{"queries":["..."]}`. Chat ranking sends a
fixed relevance instruction, the original question, the limit, and excerpts
identified by their numeric positions. It expects
`{"indices":[2,0,1]}` with the requested number of indices in rank order.
The native adapter maps OpenRouter's ordered `results[].index` into the same
return type. Validate responses locally even when the API enforces a schema.
[OpenRouter structured outputs](https://openrouter.ai/blog/tutorials/structured-output-llm/) ·
[OpenRouter rerank API](https://openrouter.ai/docs/api/api-reference/rerank/create-rerank) ·
[Anthropic structured outputs](https://platform.claude.com/docs/en/build-with-claude/structured-outputs) ·
[OpenAI structured outputs](https://developers.openai.com/api/docs/guides/structured-outputs?api-mode=responses)

### Expansion reasoning

Apply `expand.reasoning_effort` only to the expansion request. Omit the
reasoning setting from the API request when the config omits it.

| Expansion provider | Request field | Levels |
| --- | --- | --- |
| OpenRouter | `reasoning.effort`, with `provider.require_parameters: true` | `none`, `minimal`, `low`, `medium`, `high`, `xhigh`, or `max`. The sample Gemini Flash Lite model supports `minimal`, `low`, `medium`, and `high`. |
| Anthropic | `output_config.effort` alongside `output_config.format` | `low`, `medium`, `high`, `xhigh`, or `max` on models that support the selected effort. |
| OpenAI | `reasoning.effort` alongside `text.format` | `none`, `minimal`, `low`, `medium`, `high`, `xhigh`, or `max` on models that support the selected effort. |

Reject invalid provider-level values during config loading. Model and endpoint
support can vary within a provider. If a valid level is rejected by the
configured model, use the existing expansion fallback and search with the
original question. Preserve the requested effort on the hosted call.
[OpenRouter reasoning](https://github.com/OpenRouterTeam/docs/blob/main/guides/best-practices/reasoning-tokens.mdx) ·
[Gemini Flash Lite](https://openrouter.ai/google/gemini-3.1-flash-lite/) ·
[Anthropic effort](https://platform.claude.com/docs/en/build-with-claude/effort) ·
[OpenAI reasoning](https://developers.openai.com/api/docs/guides/reasoning)

## Runtime and credentials

Use one Java 25 Maven module. Use picocli for the default and explicit `mcp`
commands, including standard help and version options. Use Jackson for config
and request data and the JDK HTTP client for hosted API calls. Keep MCP request mapping at the server
boundary. Launch Clarity directly as a stdio subprocess, initialize an MCP
session, reuse it across research calls, and close it with Discovery. Keep
subprocess diagnostics off protocol stdout.

A configured `api_key` takes precedence for its stage. If omitted, use the
selected provider's environment variable from the table above. A missing or
blank default key triggers the affected stage's fallback. An unset variable
explicitly referenced in the YAML is a configuration error. Clarity's
subprocess environment excludes the three default key variables and every
environment variable referenced by a configured `api_key`.

Keep literal keys in a private config such as `.discovery/config.local.yaml`,
which is Git-ignored. The local `.credentials` file is also Git-ignored. To
use a trusted shell-format `.credentials` file with plain assignments, have
the launcher export those assignments before starting Discovery.

**Data sent to hosted providers.** Expansion sends the original question and
a fixed instruction. Reranking sends the original question and candidate
excerpts to the provider configured for that stage, including the serving
provider when routed through OpenRouter. Keep index names, citation metadata,
and frontmatter fields out of both hosted request bodies. Identifiers present
in question or passage text can still be sent. Keep payloads and credentials
out of diagnostics. A failed stage uses its Clarity fallback without sending
the request to a second provider.

An incoming MCP cancellation stops the research request and cancels outstanding
local futures and hosted HTTP exchanges. MCP Java SDK 2.0.1 cancels the local
wait for Clarity but does not send wire cancellation from its client. An
already-sent Clarity search can therefore finish on the shared session. Pass
completed search results through at the deadline and apply the same fallback
rules to expired calls.

## Verification before implementation handoff

- Verify the MCP input and result contracts with a fake Clarity stdio server,
  including overlapping searches, out-of-order completion, partial failure,
  and empty results.
- Test config loading, independent provider selection, default modes, and
  rejection of unsupported modes or reasoning levels. Verify the effort
  field is sent only to expansion and omitted when unset. Use fake HTTP
  endpoints to verify each adapter and to cover a mixed-provider request,
  excerpt limits, index mapping, missing credentials, and fallbacks. Verify that Clarity receives
  none of the provider keys.
- Verify both stages' timeout and cancellation behavior, and test that
  citations survive reranking. Run `mvn verify` with no live API calls.
- Before enabling the tool for a corpus, compare direct Clarity search,
  expanded search before reranking, and Discovery's final ranking on the
  same known-answer questions. Record whether the expected passage appears
  in the top five, along with end-to-end latency.
