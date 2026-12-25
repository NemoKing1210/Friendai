package dev.friendai.features.acquisition;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** What a scan found around the companion, in the shape the planner consumes. */
public record WorldFacts(
        Map<String, Integer> blocksNearby,
        Map<String, Integer> mobsNearby,
        Map<String, Integer> containerItems,
        Map<String, Integer> matureCrops,
        Set<String> stationsNearby,
        boolean exploreAllowed,
        boolean dimensionHasOre,
        List<ResourceCandidate> resourceCandidates,
        Set<Long> verifiedSiteIds,
        Set<Long> excludedSiteIds,
        Map<String, Integer> attemptedSources,
        Map<String, Integer> toolBlocks,
        Map<String, Integer> fuelBurnTicks,
        Map<String, Integer> shearableNearby,
        Map<String, Integer> groundItems,
        Map<String, Double> nearestBlockDistance,
        Set<String> hintedSources,
        boolean dark) {
    public WorldFacts(
            Map<String, Integer> blocksNearby,
            Map<String, Integer> mobsNearby,
            Map<String, Integer> containerItems,
            Map<String, Integer> matureCrops,
            Set<String> stationsNearby,
            boolean exploreAllowed,
            boolean dimensionHasOre,
            List<ResourceCandidate> resourceCandidates,
            Set<Long> verifiedSiteIds,
            Set<Long> excludedSiteIds,
            Map<String, Integer> attemptedSources) {
        this(
                blocksNearby,
                mobsNearby,
                containerItems,
                matureCrops,
                stationsNearby,
                exploreAllowed,
                dimensionHasOre,
                resourceCandidates,
                verifiedSiteIds,
                excludedSiteIds,
                attemptedSources,
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Set.of(),
                false);
    }

    public WorldFacts(
            Map<String, Integer> blocksNearby,
            Map<String, Integer> mobsNearby,
            Map<String, Integer> containerItems,
            Map<String, Integer> matureCrops,
            Set<String> stationsNearby,
            boolean exploreAllowed,
            boolean dimensionHasOre) {
        this(
                blocksNearby,
                mobsNearby,
                containerItems,
                matureCrops,
                stationsNearby,
                exploreAllowed,
                dimensionHasOre,
                List.of(),
                Set.of(),
                Set.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Set.of(),
                false);
    }

    public WorldFacts(
            Map<String, Integer> blocksNearby,
            Map<String, Integer> mobsNearby,
            Map<String, Integer> containerItems,
            Map<String, Integer> matureCrops,
            Set<String> stationsNearby,
            boolean exploreAllowed,
            boolean dimensionHasOre,
            List<ResourceCandidate> resourceCandidates) {
        this(
                blocksNearby,
                mobsNearby,
                containerItems,
                matureCrops,
                stationsNearby,
                exploreAllowed,
                dimensionHasOre,
                resourceCandidates,
                Set.of(),
                Set.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Set.of(),
                false);
    }

    public WorldFacts(
            Map<String, Integer> blocksNearby,
            Map<String, Integer> mobsNearby,
            Map<String, Integer> containerItems,
            Map<String, Integer> matureCrops,
            Set<String> stationsNearby,
            boolean exploreAllowed,
            boolean dimensionHasOre,
            List<ResourceCandidate> resourceCandidates,
            Set<Long> verifiedSiteIds,
            Set<Long> excludedSiteIds) {
        this(
                blocksNearby,
                mobsNearby,
                containerItems,
                matureCrops,
                stationsNearby,
                exploreAllowed,
                dimensionHasOre,
                resourceCandidates,
                verifiedSiteIds,
                excludedSiteIds,
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Set.of(),
                false);
    }

    public WorldFacts {
        blocksNearby = copy(blocksNearby);
        mobsNearby = copy(mobsNearby);
        containerItems = copy(containerItems);
        matureCrops = copy(matureCrops);
        stationsNearby =
                stationsNearby == null ? Set.of() : Collections.unmodifiableSet(new LinkedHashSet<>(stationsNearby));
        resourceCandidates = resourceCandidates == null ? List.of() : List.copyOf(resourceCandidates);
        verifiedSiteIds = verifiedSiteIds == null ? Set.of() : Set.copyOf(verifiedSiteIds);
        excludedSiteIds = excludedSiteIds == null ? Set.of() : Set.copyOf(excludedSiteIds);
        attemptedSources = copy(attemptedSources);
        toolBlocks = copy(toolBlocks);
        fuelBurnTicks = copy(fuelBurnTicks);
        shearableNearby = copy(shearableNearby);
        groundItems = copy(groundItems);
        nearestBlockDistance = distances(nearestBlockDistance);
        hintedSources = hintedSources == null ? Set.of() : Set.copyOf(hintedSources);
    }

    public static WorldFacts empty() {
        return new WorldFacts(Map.of(), Map.of(), Map.of(), Map.of(), Set.of(), false, true);
    }

    /**
     * True when the two snapshots describe the same planning evidence. Only how long ago an observation was made is
     * left out: it rises every tick while the plan it feeds does not change, so a plan computed one tick ago is still
     * about the same world when everything else matches.
     */
    public boolean samePlanEvidence(WorldFacts other) {
        if (other == null) {
            return false;
        }
        return blocksNearby.equals(other.blocksNearby)
                && mobsNearby.equals(other.mobsNearby)
                && containerItems.equals(other.containerItems)
                && matureCrops.equals(other.matureCrops)
                && stationsNearby.equals(other.stationsNearby)
                && exploreAllowed == other.exploreAllowed
                && dimensionHasOre == other.dimensionHasOre
                && verifiedSiteIds.equals(other.verifiedSiteIds)
                && excludedSiteIds.equals(other.excludedSiteIds)
                && attemptedSources.equals(other.attemptedSources)
                && toolBlocks.equals(other.toolBlocks)
                && fuelBurnTicks.equals(other.fuelBurnTicks)
                && shearableNearby.equals(other.shearableNearby)
                && groundItems.equals(other.groundItems)
                && nearestBlockDistance.equals(other.nearestBlockDistance)
                && hintedSources.equals(other.hintedSources)
                && dark == other.dark
                && sameCandidates(resourceCandidates, other.resourceCandidates);
    }

    private static boolean sameCandidates(List<ResourceCandidate> left, List<ResourceCandidate> right) {
        if (left.size() != right.size()) {
            return false;
        }
        for (int i = 0; i < left.size(); i++) {
            if (!sameCandidate(left.get(i), right.get(i))) {
                return false;
            }
        }
        return true;
    }

    /** Every field the planner reads; {@code ageTicks} is the one that changes without changing the plan. */
    private static boolean sameCandidate(ResourceCandidate left, ResourceCandidate right) {
        return left.siteId() == right.siteId()
                && left.blockId().equals(right.blockId())
                && left.dimension().equals(right.dimension())
                && left.position().equals(right.position())
                && left.approach().equals(right.approach())
                && left.lastObservedBlocks() == right.lastObservedBlocks()
                && left.visibleNow() == right.visibleNow()
                && left.approximate() == right.approximate()
                && Double.compare(left.estimatedCost(), right.estimatedCost()) == 0
                && left.toolReadiness() == right.toolReadiness()
                && left.approachEvidence() == right.approachEvidence()
                && Double.compare(left.estimatedReturnCost(), right.estimatedReturnCost()) == 0;
    }

    /** The same scan facts with the sources an acquisition already failed to reach attached. */
    public WorldFacts withAttemptedSources(Map<String, Integer> sources) {
        return new WorldFacts(
                blocksNearby,
                mobsNearby,
                containerItems,
                matureCrops,
                stationsNearby,
                exploreAllowed,
                dimensionHasOre,
                resourceCandidates,
                verifiedSiteIds,
                excludedSiteIds,
                sources,
                toolBlocks,
                fuelBurnTicks,
                shearableNearby,
                groundItems,
                nearestBlockDistance,
                hintedSources,
                dark);
    }

    /**
     * The same scan facts with what each carried tool can still break attached. Empty means the scanner did not look:
     * the planner then treats every carried tool as ready instead of guessing a charge it was never given.
     */
    public WorldFacts withToolBlocks(Map<String, Integer> blocks) {
        return new WorldFacts(
                blocksNearby,
                mobsNearby,
                containerItems,
                matureCrops,
                stationsNearby,
                exploreAllowed,
                dimensionHasOre,
                resourceCandidates,
                verifiedSiteIds,
                excludedSiteIds,
                attemptedSources,
                blocks,
                fuelBurnTicks,
                shearableNearby,
                groundItems,
                nearestBlockDistance,
                hintedSources,
                dark);
    }

    /**
     * The same scan facts with how long one item of each known fuel burns. Empty means no table was read: the planner
     * then keeps its conservative one-fuel-per-eight estimate rather than guessing burn times.
     */
    public WorldFacts withFuelBurnTicks(Map<String, Integer> ticks) {
        return new WorldFacts(
                blocksNearby,
                mobsNearby,
                containerItems,
                matureCrops,
                stationsNearby,
                exploreAllowed,
                dimensionHasOre,
                resourceCandidates,
                verifiedSiteIds,
                excludedSiteIds,
                attemptedSources,
                toolBlocks,
                ticks,
                shearableNearby,
                groundItems,
                nearestBlockDistance,
                hintedSources,
                dark);
    }

    /** The same scan facts with the shearable animals seen, keyed by {@code entity type|variant}. */
    public WorldFacts withShearableNearby(Map<String, Integer> sheep) {
        return new WorldFacts(
                blocksNearby,
                mobsNearby,
                containerItems,
                matureCrops,
                stationsNearby,
                exploreAllowed,
                dimensionHasOre,
                resourceCandidates,
                verifiedSiteIds,
                excludedSiteIds,
                attemptedSources,
                toolBlocks,
                fuelBurnTicks,
                sheep,
                groundItems,
                nearestBlockDistance,
                hintedSources,
                dark);
    }

    /**
     * The same scan facts with the distance to the nearest visible block of each id, so a near source prices lower
     * than a far one at the same yield. Empty means the scanner did not measure: a source is then priced as adjacent.
     */
    public WorldFacts withNearestBlockDistance(Map<String, Double> distances) {
        return new WorldFacts(
                blocksNearby,
                mobsNearby,
                containerItems,
                matureCrops,
                stationsNearby,
                exploreAllowed,
                dimensionHasOre,
                resourceCandidates,
                verifiedSiteIds,
                excludedSiteIds,
                attemptedSources,
                toolBlocks,
                fuelBurnTicks,
                shearableNearby,
                groundItems,
                distances,
                hintedSources,
                dark);
    }

    /** The same scan facts with the items seen lying on the ground nearby, keyed by item id. */
    public WorldFacts withGroundItems(Map<String, Integer> items) {
        return new WorldFacts(
                blocksNearby,
                mobsNearby,
                containerItems,
                matureCrops,
                stationsNearby,
                exploreAllowed,
                dimensionHasOre,
                resourceCandidates,
                verifiedSiteIds,
                excludedSiteIds,
                attemptedSources,
                toolBlocks,
                fuelBurnTicks,
                shearableNearby,
                items,
                nearestBlockDistance,
                hintedSources,
                dark);
    }

    /**
     * The same scan facts with source blocks the order knows exist in this dimension even before they are seen, so
     * the planner searches for the real destination block instead of giving up on an empty local scan.
     */
    public WorldFacts withHintedSources(Set<String> sources) {
        return new WorldFacts(
                blocksNearby,
                mobsNearby,
                containerItems,
                matureCrops,
                stationsNearby,
                exploreAllowed,
                dimensionHasOre,
                resourceCandidates,
                verifiedSiteIds,
                excludedSiteIds,
                attemptedSources,
                toolBlocks,
                fuelBurnTicks,
                shearableNearby,
                groundItems,
                nearestBlockDistance,
                sources,
                dark);
    }

    /** The same scan facts with whether the companion is exposed to darkness on the surface. */
    public WorldFacts withDark(boolean exposedDark) {
        return new WorldFacts(
                blocksNearby,
                mobsNearby,
                containerItems,
                matureCrops,
                stationsNearby,
                exploreAllowed,
                dimensionHasOre,
                resourceCandidates,
                verifiedSiteIds,
                excludedSiteIds,
                attemptedSources,
                toolBlocks,
                fuelBurnTicks,
                shearableNearby,
                groundItems,
                nearestBlockDistance,
                hintedSources,
                exposedDark);
    }

    private static Map<String, Double> distances(Map<String, Double> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        Map<String, Double> copy = new LinkedHashMap<>();
        source.forEach((key, value) -> {
            if (key != null && value != null && value >= 0) {
                copy.put(key, value);
            }
        });
        return Collections.unmodifiableMap(copy);
    }

    private static Map<String, Integer> copy(Map<String, Integer> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        Map<String, Integer> copy = new LinkedHashMap<>();
        source.forEach((key, value) -> {
            if (key != null && value != null && value > 0) {
                copy.put(key, value);
            }
        });
        return Collections.unmodifiableMap(copy);
    }
}
