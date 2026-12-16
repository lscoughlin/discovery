package org.github.lscoughlin.discovery;
public record ResearchResult(java.util.List<SearchHit> hits, QueryExpansion queryExpansion, Ranking ranking, boolean partialSearch) {
 public ResearchResult { hits = java.util.List.copyOf(hits); }
 public enum QueryExpansion { USED("used"), NONE("none"), FALLBACK("fallback"); private final String wire; QueryExpansion(String wire){this.wire=wire;} public String wireValue(){return wire;} }
 public enum Ranking { RERANKED("reranked"), MERGED("merged"); private final String wire; Ranking(String wire){this.wire=wire;} public String wireValue(){return wire;} }
}
