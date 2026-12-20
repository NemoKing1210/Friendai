package dev.friendai.features.knowledge;

import dev.friendai.foundation.spatial.Pos;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

public final class ResourceQuery {
    private ResourceQuery() {}

    public record Request(
            Set<String> blockIds, String dimension, Pos origin, double maxDistance, int limit, boolean includeStale) {
        public Request {
            blockIds = Set.copyOf(Objects.requireNonNull(blockIds, "blockIds"));
            if (dimension == null || dimension.isBlank())
                throw new IllegalArgumentException("dimension must not be blank");
            Objects.requireNonNull(origin, "origin");
            if (!Double.isFinite(maxDistance) || maxDistance < 0)
                throw new IllegalArgumentException("maxDistance must be finite and nonnegative");
            if (limit < 1 || limit > 20) throw new IllegalArgumentException("limit must be in 1..20");
        }
    }

    public record Result(ResourceSite site, double distanceBlocks, int lastObservedBlocks, long ageTicks) {}

    /**
     * How many of the nearest sites the query keeps before the diversity pass, so a fresh site just beyond the nearest
     * few is still considered instead of being cut by pure distance.
     */
    public static final int NEAREST_POOL = 3;

    /** How many of the freshest sites the query keeps, so a farther but confirmed site can win over stale near ones. */
    public static final int FRESH_POOL = 2;

    /** The bounded pool one resource is ranked from; never larger than this however many sites are remembered. */
    public static final int MAX_POOL = 12;

    public static List<Result> find(ResourceKnowledge book, Request request) {
        return find(book, request, book.logicalTick());
    }

    public static List<Result> find(ResourceKnowledge book, Request request, long now) {
        Objects.requireNonNull(book, "book");
        Objects.requireNonNull(request, "request");
        if (now < 0) throw new IllegalArgumentException("now must be nonnegative");
        double maxDistanceSquared = request.maxDistance() * request.maxDistance();
        List<Result> inRange = book.querySites(request.blockIds(), request.dimension(), now).stream()
                .map(site -> {
                    double dx = (double) site.representative().x()
                            - request.origin().x();
                    double dy = (double) site.representative().y()
                            - request.origin().y();
                    double dz = (double) site.representative().z()
                            - request.origin().z();
                    double distanceSquared = dx * dx + dy * dy + dz * dz;
                    long age = Math.max(0, Math.max(book.logicalTick(), now) - site.lastSeen());
                    return distanceSquared <= maxDistanceSquared
                            ? new Result(site, Math.sqrt(distanceSquared), book.historicalBlockCount(site.id()), age)
                            : null;
                })
                .filter(Objects::nonNull)
                .filter(result ->
                        request.includeStale() || result.site().availability() != ResourceSite.Availability.STALE)
                .toList();
        // Build a small representative pool first: the nearest few (so a close site is never lost) plus the freshest
        // few (so a confirmed, reachable site beyond the nearest ones is still seen). Ranking that pool by the final
        // per-resource criteria happens downstream, where the planner already weighs freshness, yield and approach.
        Set<Long> poolIds = new LinkedHashSet<>();
        List<Result> nearest = inRange.stream()
                .sorted(Comparator.comparingDouble(Result::distanceBlocks)
                        .thenComparingLong(result -> result.site().id()))
                .toList();
        for (int i = 0; i < Math.min(NEAREST_POOL, nearest.size()); i++)
            poolIds.add(nearest.get(i).site().id());
        List<Result> fresh = inRange.stream()
                .sorted(Comparator.comparingLong(Result::ageTicks)
                        .thenComparingDouble(Result::distanceBlocks)
                        .thenComparingLong(result -> result.site().id()))
                .toList();
        for (int i = 0; i < Math.min(FRESH_POOL, fresh.size()); i++)
            poolIds.add(fresh.get(i).site().id());
        List<Result> pool = new ArrayList<>();
        for (Result result : nearest) {
            if (poolIds.contains(result.site().id())) {
                pool.add(result);
                if (pool.size() >= MAX_POOL) break;
            }
        }
        return pool.stream()
                .sorted(Comparator.comparingDouble(Result::distanceBlocks)
                        .thenComparingLong(result -> result.site().id()))
                .limit(request.limit())
                .toList();
    }
}
