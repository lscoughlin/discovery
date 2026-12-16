package org.github.lscoughlin.discovery.research;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

import org.github.lscoughlin.discovery.ClaritySearch;
import org.github.lscoughlin.discovery.QueryExpander;
import org.github.lscoughlin.discovery.Reranker;
import org.github.lscoughlin.discovery.ResearchRequest;
import org.github.lscoughlin.discovery.ResearchResult;
import org.github.lscoughlin.discovery.ResearchResult.QueryExpansion;
import org.github.lscoughlin.discovery.ResearchResult.Ranking;
import org.github.lscoughlin.discovery.SearchHit;

/** Coordinates independent research requests using shared stage adapters. */
public final class ResearchService {
    private static final int MAX_VARIANTS = 3;
    private static final int QUERY_CODE_POINTS = 4_000;
    private static final int MAX_CANDIDATES = 40;
    private static final int EXCERPT_CODE_POINTS = 2_000;
    private static final int RRF_K = 60;

    private final QueryExpander expander;
    private final ClaritySearch search;
    private final Reranker reranker;
    private final Duration expansionTimeout;
    private final Duration searchTimeout;
    private final Duration rankingTimeout;

    public ResearchService(QueryExpander expander, ClaritySearch search, Reranker reranker,
            Duration expansionTimeout, Duration searchTimeout, Duration rankingTimeout) {
        this.expander = expander;
        this.search = search;
        this.reranker = reranker;
        this.expansionTimeout = expansionTimeout;
        this.searchTimeout = searchTimeout;
        this.rankingTimeout = rankingTimeout;
    }

    public CompletableFuture<ResearchResult> research(ResearchRequest request) {
        var work = new RequestWork();
        work.result.whenComplete((value, error) -> work.cancelOutstanding());
        Thread.ofVirtual().start(() -> {
            try {
                work.result.complete(run(request, work));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                work.result.cancel(true);
            } catch (RuntimeException e) {
                work.result.completeExceptionally(e);
            } catch (Error e) {
                work.result.completeExceptionally(e);
                throw e;
            }
        });
        return work.result;
    }

    private ResearchResult run(ResearchRequest request, RequestWork work) throws InterruptedException {
        var plan = expand(request.question(), work);
        var round = search(request, plan.queries(), work);
        var merged = merge(round.lists());
        var ranked = rerank(request, merged, work);
        return new ResearchResult(ranked.hits(), plan.status(), ranked.status(), round.partial());
    }

    private QueryPlan expand(String question, RequestWork work) throws InterruptedException {
        var deadline = System.nanoTime() + expansionTimeout.toNanos();
        List<String> variants;
        try {
            var call = work.start(() -> expander.expand(question, remaining(deadline)));
            variants = Objects.requireNonNull(awaitIfInTime(call, deadline));
        } catch (ExecutionException | TimeoutException | RuntimeException e) {
            work.checkCancelled();
            return new QueryPlan(List.of(question), QueryExpansion.FALLBACK);
        }

        var queries = new ArrayList<String>();
        queries.add(question);
        var seen = new HashSet<String>();
        seen.add(question.strip());
        for (var value : variants) {
            if (value == null) {
                continue;
            }
            var variant = value.strip();
            if (!variant.isEmpty() && variant.codePointCount(0, variant.length()) <= QUERY_CODE_POINTS
                    && seen.add(variant)) {
                queries.add(variant);
                if (queries.size() > MAX_VARIANTS) {
                    break;
                }
            }
        }
        var status = queries.size() == 1 ? QueryExpansion.NONE : QueryExpansion.USED;
        return new QueryPlan(queries, status);
    }

    private SearchRound search(ResearchRequest request, List<String> queries, RequestWork work)
            throws InterruptedException {
        var deadline = System.nanoTime() + searchTimeout.toNanos();
        var calls = new ArrayList<CompletableFuture<Timed<List<SearchHit>>>>();
        for (var query : queries) {
            calls.add(work.start(() -> search.search(request.index(), query,
                    Math.max(10, request.topK()), remaining(deadline))));
        }

        var lists = new ArrayList<List<SearchHit>>();
        int successes = 0;
        for (var call : calls) {
            work.checkCancelled();
            try {
                lists.add(Objects.requireNonNull(awaitIfInTime(call, deadline)));
                successes++;
            } catch (ExecutionException | TimeoutException | RuntimeException e) {
                work.checkCancelled();
                lists.add(List.of());
            }
        }
        if (successes == 0) {
            throw new IllegalStateException("All Clarity searches failed");
        }
        return new SearchRound(lists, successes != calls.size());
    }

    private Ranked rerank(ResearchRequest request, List<SearchHit> merged, RequestWork work)
            throws InterruptedException {
        var candidates = merged.subList(0, Math.min(MAX_CANDIDATES, merged.size()));
        int limit = Math.min(request.topK(), candidates.size());
        if (limit == 0) {
            return new Ranked(List.of(), Ranking.MERGED);
        }
        var excerpts = candidates.stream().map(hit -> clip(hit.text(), EXCERPT_CODE_POINTS)).toList();
        var deadline = System.nanoTime() + rankingTimeout.toNanos();
        try {
            var call = work.start(() -> reranker.rerank(request.question(), excerpts, limit, remaining(deadline)));
            var indices = awaitIfInTime(call, deadline);
            if (validIndices(indices, limit, candidates.size())) {
                return new Ranked(indices.stream().map(candidates::get).toList(), Ranking.RERANKED);
            }
        } catch (ExecutionException | TimeoutException | RuntimeException e) {
            work.checkCancelled();
        }
        return new Ranked(candidates.subList(0, limit), Ranking.MERGED);
    }

    private static boolean validIndices(List<Integer> indices, int limit, int size) {
        return indices != null && indices.size() == limit
                && indices.stream().allMatch(index -> index != null && index >= 0 && index < size)
                && new HashSet<>(indices).size() == limit;
    }

    private static Duration remaining(long deadline) {
        return Duration.ofNanos(Math.max(1, deadline - System.nanoTime()));
    }

    private static <T> T awaitIfInTime(CompletableFuture<Timed<T>> call, long deadline)
            throws ExecutionException, TimeoutException, InterruptedException {
        try {
            var timed = call.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            if (timed.completedAt() - deadline > 0) {
                throw new TimeoutException();
            }
            return timed.value();
        } catch (TimeoutException | InterruptedException e) {
            call.cancel(true);
            throw e;
        }
    }

    private static String clip(String text, int limit) {
        return text.codePointCount(0, text.length()) <= limit
                ? text
                : text.substring(0, text.offsetByCodePoints(0, limit));
    }

    private static List<SearchHit> merge(List<List<SearchHit>> lists) {
        var entries = new HashMap<String, Candidate>();
        for (int query = 0; query < lists.size(); query++) {
            var seen = new HashSet<String>();
            var hits = lists.get(query);
            for (int position = 0; position < hits.size(); position++) {
                var hit = hits.get(position);
                if (!seen.add(hit.location())) {
                    continue;
                }
                var entry = entries.get(hit.location());
                if (entry == null) {
                    entry = new Candidate(hit, query, position);
                    entries.put(hit.location(), entry);
                }
                entry.score += 1.0 / (RRF_K + position + 1);
            }
        }
        return entries.values().stream()
                .sorted(Comparator.<Candidate>comparingDouble(entry -> entry.score).reversed()
                        .thenComparingInt(entry -> entry.query)
                        .thenComparingInt(entry -> entry.position)
                        .thenComparing(entry -> entry.hit.location()))
                .map(entry -> entry.hit)
                .toList();
    }

    private static final class Candidate {
        private final SearchHit hit;
        private final int query;
        private final int position;
        private double score;

        private Candidate(SearchHit hit, int query, int position) {
            this.hit = hit;
            this.query = query;
            this.position = position;
        }
    }

    private static final class RequestWork {
        private final CompletableFuture<ResearchResult> result = new CompletableFuture<>();
        private final List<CompletableFuture<?>> active = new ArrayList<>();

        synchronized <T> CompletableFuture<Timed<T>> start(Supplier<CompletableFuture<T>> operation) {
            checkCancelled();
            try {
                var source = operation.get();
                var tracked = source.thenApply(value -> new Timed<>(value, System.nanoTime()));
                tracked.whenComplete((value, error) -> {
                    if (tracked.isCancelled()) {
                        source.cancel(true);
                    }
                });
                active.add(tracked);
                return tracked;
            } catch (RuntimeException e) {
                return CompletableFuture.failedFuture(e);
            }
        }

        void checkCancelled() {
            if (result.isCancelled()) {
                throw new CancellationException();
            }
        }

        synchronized void cancelOutstanding() {
            active.forEach(future -> future.cancel(true));
            active.clear();
        }
    }

    private record Timed<T>(T value, long completedAt) {}

    private record QueryPlan(List<String> queries, QueryExpansion status) {}

    private record SearchRound(List<List<SearchHit>> lists, boolean partial) {}

    private record Ranked(List<SearchHit> hits, Ranking status) {}
}
