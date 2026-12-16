package org.github.lscoughlin.discovery.research;

import org.github.lscoughlin.discovery.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

/** Coordinates independent research requests using shared stage adapters. */
public final class ResearchService {
    private final QueryExpander expander;
    private final ClaritySearch search;
    private final Reranker reranker;
    private final Duration expansionTimeout, searchTimeout, rankingTimeout;

    public ResearchService(QueryExpander expander, ClaritySearch search, Reranker reranker,
                           Duration expansionTimeout, Duration searchTimeout, Duration rankingTimeout) {
        this.expander = expander; this.search = search; this.reranker = reranker;
        this.expansionTimeout = expansionTimeout; this.searchTimeout = searchTimeout; this.rankingTimeout = rankingTimeout;
    }

    public CompletableFuture<ResearchResult> research(ResearchRequest request) {
        var result = new CompletableFuture<ResearchResult>();
        var active = Collections.synchronizedList(new ArrayList<CompletableFuture<?>>());
        var worker = new AtomicReference<Thread>();
        result.whenComplete((v, e) -> { if (result.isCancelled()) { synchronized (active) { active.forEach(f -> f.cancel(true)); } var t = worker.get(); if (t != null) t.interrupt(); } });
        Thread.ofVirtual().start(() -> {
            worker.set(Thread.currentThread());
            try { result.complete(run(request, result, active)); }
            catch (Throwable e) { result.completeExceptionally(e); }
        });
        return result;
    }

    private ResearchResult run(ResearchRequest request, CompletableFuture<?> result, List<CompletableFuture<?>> active) throws Exception {
        check(result);
        var queries = new ArrayList<String>(); queries.add(request.question());
        var seen = new HashSet<String>(); seen.add(request.question().trim());
        ResearchResult.QueryExpansion expansion;
        try {
            var variants = await(expander.expand(request.question(), expansionTimeout), expansionTimeout, active);
            for (String value : variants) {
                if (value == null) continue;
                String q = value.trim();
                if (!q.isEmpty() && q.codePointCount(0, q.length()) <= 4000 && seen.add(q)) {
                    queries.add(q); if (queries.size() == 4) break;
                }
            }
            expansion = queries.size() == 1 ? ResearchResult.QueryExpansion.NONE : ResearchResult.QueryExpansion.USED;
        } catch (Exception e) { check(result); expansion = ResearchResult.QueryExpansion.FALLBACK; }
        check(result);
        long deadline = System.nanoTime() + searchTimeout.toNanos();
        var futures = new ArrayList<CompletableFuture<List<SearchHit>>>();
        for (String query : queries) {
            check(result);
            try { var f = search.search(request.index(), query, Math.max(10, request.topK()), remaining(deadline)); futures.add(f); active.add(f); }
            catch (Exception e) { futures.add(CompletableFuture.failedFuture(e)); }
        }
        var lists = new ArrayList<List<SearchHit>>(); boolean partial = false; int successes = 0;
        for (var f : futures) {
            check(result);
            try { var hits = f.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS); lists.add(Objects.requireNonNull(hits)); successes++; }
            catch (Exception e) { check(result); f.cancel(true); lists.add(List.of()); partial = true; }
            finally { active.remove(f); }
        }
        if (successes == 0) throw new IllegalStateException("All Clarity searches failed");
        var merged = merge(lists);
        check(result);
        if (!merged.isEmpty()) {
            var candidates = merged.subList(0, Math.min(40, merged.size()));
            var excerpts = candidates.stream().map(h -> clip(h.text(), 2000)).toList();
            int limit = Math.min(request.topK(), candidates.size());
            try {
                var indices = await(reranker.rerank(request.question(), excerpts, limit, rankingTimeout), rankingTimeout, active);
                if (indices == null || indices.size() != limit || indices.stream().anyMatch(i -> i == null || i < 0 || i >= candidates.size()) || new HashSet<>(indices).size() != limit) throw new IllegalArgumentException("Invalid ranking");
                return new ResearchResult(indices.stream().map(candidates::get).toList(), expansion, ResearchResult.Ranking.RERANKED, partial);
            } catch (Exception e) { check(result); }
        }
        return new ResearchResult(merged.subList(0, Math.min(request.topK(), merged.size())), expansion, ResearchResult.Ranking.MERGED, partial);
    }
    private static void check(CompletableFuture<?> result) { if (result.isCancelled() || Thread.currentThread().isInterrupted()) throw new CancellationException(); }
    private static Duration remaining(long deadline) { return Duration.ofNanos(Math.max(1, deadline - System.nanoTime())); }
    private static <T> T await(CompletableFuture<T> f, Duration timeout, List<CompletableFuture<?>> active) throws Exception {
        active.add(f); try { return f.get(timeout.toNanos(), TimeUnit.NANOSECONDS); } finally { active.remove(f); if (!f.isDone()) f.cancel(true); }
    }
    private static String clip(String text, int limit) { return text.codePointCount(0, text.length()) <= limit ? text : text.substring(0, text.offsetByCodePoints(0, limit)); }
    private static final class Entry { SearchHit hit; double score; int query, rank; Entry(SearchHit h, int q, int r) { hit=h; query=q; rank=r; } }
    private static List<SearchHit> merge(List<List<SearchHit>> lists) {
        var entries = new HashMap<String, Entry>();
        for (int q=0; q<lists.size(); q++) { var seen = new HashSet<String>(); var hits=lists.get(q);
            for (int r=0; r<hits.size(); r++) { var hit=hits.get(r); if (!seen.add(hit.location())) continue; var entry=entries.get(hit.location()); if (entry == null) { entry=new Entry(hit,q,r); entries.put(hit.location(),entry); } entry.score += 1.0/(61+r); }
        }
        return entries.values().stream().sorted(Comparator.<Entry>comparingDouble(e -> e.score).reversed().thenComparingInt(e -> e.query).thenComparingInt(e -> e.rank).thenComparing(e -> e.hit.location())).map(e -> e.hit).toList();
    }
}
