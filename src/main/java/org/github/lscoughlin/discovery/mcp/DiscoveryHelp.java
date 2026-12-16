package org.github.lscoughlin.discovery.mcp;

final class DiscoveryHelp {
    static final String SETUP_AND_USAGE = """

            Set up
              1. Use Java 25+ and install Clarity. Set up a Clarity index in your project.
              2. Save this YAML as .discovery/config.yaml, replacing the project path.

                 clarity:
                   command: [clarity, mcp, --dir, /absolute/path/to/project]
                 expand:
                   provider: openrouter
                   model: google/gemini-3.1-flash-lite
                 rerank:
                   provider: openrouter
                   mode: native
                   model: qwen/qwen3-reranker-8b

              3. Supply OPENROUTER_API_KEY in the MCP client's server environment
                 to enable both hosted stages in the example. For direct Anthropic
                 or OpenAI, set each stage's provider and model as needed and
                 supply ANTHROPIC_API_KEY or OPENAI_API_KEY. For direct reranking,
                 use mode: chat or omit mode to select chat by default.
                 Each stage can instead use api_key: "${MY_KEY}". Set MY_KEY in
                 the server environment before starting Discovery.

            Connect
              Register a stdio server with this command and arguments.

                 command: /absolute/path/to/discovery
                 args: ["mcp", "--config", "/absolute/path/to/.discovery/config.yaml"]

              With no subcommand, Discovery also starts the MCP server. The server
              reads and writes MCP messages on stdin and stdout.

            Call the tool
              In the MCP client, call research with arguments such as:

                 {"index":"docs","question":"How is the search index refreshed?","top_k":5}

              Use a Clarity index name from the target project's .clarity/config.yaml.
              top_k is optional (default 5, range 1–20). Results contain original
              passages and source locations such as path:line. Use those locations
              as citations. Status fields indicate fallback or partial results.

            Hosted data and fallback
              Expansion sends the question to its provider. Reranking sends the
              question and candidate excerpts to its provider. Missing default
              credentials or provider failures fall back to the original question
              or merged Clarity results. Use hosted stages only with shareable text.
            """;

    static final String MCP_INSTRUCTIONS = """
            Use research to find citable passages in a Clarity index before answering questions about
            a codebase or its documentation. Pass the configured Clarity index name and a focused
            question. Cite returned hit locations and check for truncated passages, partial search,
            or fallback before relying on the results.
            """;

    private DiscoveryHelp() {}
}
