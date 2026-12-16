package org.github.lscoughlin.discovery;

import java.util.List;

public record ResearchResult(List<SearchHit> hits, QueryExpansion queryExpansion, Ranking ranking, boolean partialSearch) {
    public ResearchResult {
        hits = List.copyOf(hits);
    }

    public enum QueryExpansion {
        USED("used"),
        NONE("none"),
        FALLBACK("fallback");

        private final String wire;

        QueryExpansion(String wire) {
            this.wire = wire;
        }

        public String wireValue() {
            return wire;
        }
    }

    public enum Ranking {
        RERANKED("reranked"),
        MERGED("merged");

        private final String wire;

        Ranking(String wire) {
            this.wire = wire;
        }

        public String wireValue() {
            return wire;
        }
    }
}
