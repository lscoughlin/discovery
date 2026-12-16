# Discovery

Discovery is a stdio MCP server that expands a research question, searches a Clarity index and reranks the resulting passages. Candidate excerpts and the original question are sent to the configured ranking provider. Review the corpus and provider's data policies before enabling hosted reranking.

Build with Java 25 and Maven:

```sh
mvn verify
java -jar target/discovery-1.0-SNAPSHOT.jar --config .discovery/config.yaml
```

The process reads `.discovery/config.yaml` from its working directory by default. `--config PATH` selects another configuration; relative paths in the Clarity command still resolve from the working directory. Restart after changing configuration. See [the design](doc/design.md) for all fields and provider choices.

Set `OPENROUTER_API_KEY`, `ANTHROPIC_API_KEY`, and/or `OPENAI_API_KEY` in Discovery's environment for the configured stages. Missing keys make those stages fall back. For a trusted shell-format `.credentials` file containing plain assignments, a launcher can use `set -a; . ./.credentials; set +a` before starting Discovery. Do not commit credentials.

An MCP client can launch Discovery with a configuration like this (replace the paths and inject the key through your client's secret management):

```json
{
  "command": "java",
  "args": ["-jar", "/absolute/path/discovery/target/discovery-1.0-SNAPSHOT.jar", "--config", "/absolute/path/discovery/.discovery/config.yaml"],
  "cwd": "/absolute/path/discovery",
  "env": {"OPENROUTER_API_KEY": "<injected-secret>"}
}
```

Configure `clarity.command` for the installed Clarity executable:

```yaml
clarity:
  command: ["clarity", "mcp"]
```

Or invoke a Clarity JAR directly, using the actual path and arguments for your installation:

```yaml
clarity:
  command: ["java", "-jar", "/absolute/path/clarity.jar", "mcp"]
```

Discovery keeps stdout for MCP messages and writes diagnostics to stderr. Before rollout, evaluate known-answer questions on a corpus approved for hosted reranking and compare passage recall and latency against direct Clarity search.
