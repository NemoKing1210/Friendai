package dev.friendai.perception.resource;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.acquisition.ResourceCandidate;
import dev.friendai.features.acquisition.ResourceCandidate.ApproachEvidence;
import dev.friendai.features.acquisition.ResourceCandidate.ToolReadiness;
import dev.friendai.features.acquisition.ResourceCandidateRanker;
import dev.friendai.features.knowledge.ObservationWindow;
import dev.friendai.features.knowledge.ResourceKnowledge;
import dev.friendai.features.knowledge.ResourceObservation;
import dev.friendai.features.knowledge.ResourceQuery;
import dev.friendai.features.knowledge.ResourceSite;
import dev.friendai.features.knowledge.TransientBook;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.infrastructure.persistence.knowledge.KnowledgeStore;
import dev.friendai.world.block.BlockMatcher;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/** Shared access to direct and face-exposed resource evidence and remembered resource sites. */
public final class ResourceCandidates {
    private static final long CAVE_ENTRANCE_TTL = 6_000;
    private static final int MAX_CAVE_ENTRANCES = 32;
    /** How long a direct sighting stays usable as recent evidence. */
    public static final long RECENT_EVIDENCE_TICKS = 200;

    private static final int MAX_RECENT_OBSERVATIONS = 2_048;
    /** How long a blocked sightline from one viewpoint stops the same site being rechecked from it. */
    static final long OCCLUSION_TTL_TICKS = 2_400;

    private static final int MAX_OCCLUDED_SITES = 16;
    private static final double SAME_VIEWPOINT_SQR = 16.0;
    /** Bounds the transient books even when an unload callback is missed; least recently seen companions go first. */
    private static final int MAX_TRANSIENT_COMPANIONS = 32;

    public enum Verification {
        PENDING,
        PRESENT,
        ABSENT,
        OCCLUDED,
        UNLOADED,
        TIMED_OUT
    }

    /** The exact remembered member checks launched from one reached viewpoint. */
    public record VerificationTicket(long siteId, Map<Pos, Long> requests, boolean blockedViewpoint) {
        public VerificationTicket {
            requests = requests == null ? Map.of() : Map.copyOf(requests);
        }

        public VerificationTicket(long siteId, Map<Pos, Long> requests) {
            this(siteId, requests, false);
        }
    }

    /** What one completed direct check settled for one remembered member; only {@link #REMOVED} forgets it. */
    public enum MemberResult {
        PRESENT,
        REMOVED,
        OCCLUDED,
        UNLOADED,
        PENDING
    }

    /**
     * The per-member settlement of one inspection. The verdict summarises the visit, while the members keep what each
     * completed ray actually proved, so a hidden block is never dropped because another one was gone.
     */
    public record VerificationReport(Verification verdict, Map<Pos, MemberResult> members) {
        public VerificationReport {
            members = members == null ? Map.of() : Map.copyOf(members);
        }

        public static VerificationReport blockedViewpoint() {
            return new VerificationReport(Verification.OCCLUDED, Map.of());
        }

        /** The members a completed ray proved gone or replaced. */
        public java.util.Set<Pos> removed() {
            java.util.Set<Pos> gone = new java.util.LinkedHashSet<>();
            members.forEach((pos, result) -> {
                if (result == MemberResult.REMOVED) gone.add(pos);
            });
            return gone;
        }

        /** True when a completed sightline was blocked, so the same viewpoint must not be retried at once. */
        public boolean blockedSightline() {
            return members.containsValue(MemberResult.OCCLUDED);
        }

        /** Summarises per-member results; a fresh sight of any member keeps the site present. */
        public static VerificationReport of(Map<Pos, MemberResult> members, boolean visible) {
            Verification verdict;
            if (visible || members.containsValue(MemberResult.PRESENT)) {
                verdict = Verification.PRESENT;
            } else if (members.isEmpty() || members.containsValue(MemberResult.PENDING)) {
                // A member still being checked may yet prove a removal, so a blocked neighbour does not end the visit.
                verdict = Verification.PENDING;
            } else if (members.containsValue(MemberResult.UNLOADED)) {
                verdict = Verification.UNLOADED;
            } else if (members.containsValue(MemberResult.OCCLUDED)) {
                verdict = Verification.OCCLUDED;
            } else {
                verdict = Verification.ABSENT;
            }
            return new VerificationReport(verdict, members);
        }
    }

    /** Most members one visit asks the bounded observer to check; enough to prove presence, few enough to all settle. */
    private static final int MAX_VERIFIED_MEMBERS = 32;

    /** Where a site was last seen through a blocked sightline, so one position is not retried every visit. */
    public record Occlusion(Pos viewpoint, long tick) {}

    /** Where a listed block came from: this session's revalidated sight, or the durable owner book. */
    public enum Evidence {
        OBSERVED,
        REMEMBERED
    }

    /**
     * One listed block with the evidence behind it.
     *
     * @param ageTicks how long ago the block was last seen
     * @param loaded whether its chunk is loaded now, so the block can be read again
     */
    public record KnownBlock(BlockPos pos, String blockId, Evidence evidence, long ageTicks, boolean loaded) {}

    private final KnowledgeStore knowledge;
    /** Recent sight is attached to the observing entity; only durable history is owner scoped. */
    private final TransientBook<ObservationWindow> recent = new TransientBook<>(MAX_TRANSIENT_COMPANIONS);

    private final TransientBook<List<ScopedCaveEntrance>> observedCaveEntrances =
            new TransientBook<>(MAX_TRANSIENT_COMPANIONS);

    /** Per companion and site, the viewpoint that already failed to see a member. */
    private final TransientBook<Map<Long, Occlusion>> occlusions = new TransientBook<>(MAX_TRANSIENT_COMPANIONS);

    private ObservationScheduler observations;

    public ResourceCandidates(KnowledgeStore knowledge) {
        this.knowledge = knowledge;
    }

    public void attach(ObservationScheduler observations) {
        this.observations = observations;
    }

    /**
     * Releases the transient evidence of a companion that is unloading or being removed. The owner's knowledge book is
     * untouched: only what this session saw around the entity goes away.
     */
    public void forget(CompanionEntity companion) {
        if (companion == null) return;
        recent.forget(companion.getUUID());
        recentCache.remove(companion.getUUID());
        observedCaveEntrances.forget(companion.getUUID());
        occlusions.forget(companion.getUUID());
    }

    public void observe(CompanionEntity companion, ResourceObservation observation) {
        UUID owner = companion.ownerUuid();
        if (owner != null) knowledge.book(owner).observe(observation, observation.blockId());
        recent.computeIfAbsent(
                        companion.getUUID(),
                        () -> new ObservationWindow(MAX_RECENT_OBSERVATIONS, RECENT_EVIDENCE_TICKS))
                .record(observation);
        recentCache.remove(companion.getUUID());
    }

    /** Retains a short-lived owner-scoped entrance sighting without reading the world. */
    public void observeCaveEntrance(CompanionEntity companion, CaveEntranceObservation entrance) {
        UUID owner = companion.ownerUuid();
        if (owner == null
                || !(companion.level() instanceof ServerLevel level)
                || !entrance.dimension().equals(level.dimension().identifier().toString())) return;
        long now = logicalTick(level);
        List<ScopedCaveEntrance> entries = observedCaveEntrances.computeIfAbsent(companion.getUUID(), ArrayList::new);
        entries.removeIf(entry -> !entry.owner().equals(owner)
                || now - entry.entrance().observedTick() > CAVE_ENTRANCE_TTL
                || sameOpening(entry.entrance(), entrance));
        entries.add(new ScopedCaveEntrance(owner, entrance));
        entries.sort(Comparator.comparingLong(
                        (ScopedCaveEntrance entry) -> entry.entrance().observedTick())
                .reversed());
        if (entries.size() > MAX_CAVE_ENTRANCES)
            entries.subList(MAX_CAVE_ENTRANCES, entries.size()).clear();
    }

    /** Recently observed openings in this owner's current dimension, nearest first. */
    public List<CaveEntranceObservation> observedCaveEntrances(CompanionEntity companion) {
        UUID owner = companion.ownerUuid();
        if (owner == null || !(companion.level() instanceof ServerLevel level)) return List.of();
        long now = logicalTick(level);
        String dimension = level.dimension().identifier().toString();
        List<ScopedCaveEntrance> entries = observedCaveEntrances.get(companion.getUUID());
        if (entries == null) return List.of();
        entries.removeIf(entry ->
                now < entry.entrance().observedTick() || now - entry.entrance().observedTick() > CAVE_ENTRANCE_TTL);
        if (entries.isEmpty()) {
            observedCaveEntrances.forget(companion.getUUID());
            return List.of();
        }
        return entries.stream()
                .filter(entry -> entry.owner().equals(owner))
                .map(ScopedCaveEntrance::entrance)
                .filter(entrance -> entrance.dimension().equals(dimension))
                .sorted(Comparator.comparingDouble(
                                (CaveEntranceObservation entrance) -> distanceSquared(companion, entrance.approach()))
                        .thenComparing(Comparator.comparingLong(CaveEntranceObservation::observedTick)
                                .reversed()))
                .limit(MAX_CAVE_ENTRANCES)
                .toList();
    }

    private static boolean sameOpening(CaveEntranceObservation left, CaveEntranceObservation right) {
        return left.dimension().equals(right.dimension()) && left.opening().equals(right.opening());
    }

    private static double distanceSquared(CompanionEntity companion, Pos pos) {
        return companion.position().distanceToSqr(Vec3.atCenterOf(new BlockPos(pos.x(), pos.y(), pos.z())));
    }

    private record ScopedCaveEntrance(UUID owner, CaveEntranceObservation entrance) {}

    /** Recent direct-sight evidence matching a block id or tag, nearest first, still present in the world. */
    public List<BlockPos> visible(CompanionEntity companion, BlockMatcher matcher, int radius, int limit) {
        if (matcher == null || limit < 1) return List.of();
        return confirmedDirectSight(companion, radius).stream()
                .filter(observation -> matches(matcher, observation.blockId()))
                .map(observation -> new BlockPos(
                        observation.location().pos().x(),
                        observation.location().pos().y(),
                        observation.location().pos().z()))
                .limit(limit)
                .toList();
    }

    public Map<BlockPos, String> visibleBlockIds(CompanionEntity companion, int radius) {
        Map<BlockPos, String> result = new HashMap<>();
        confirmedDirectSight(companion, radius).forEach(observation -> {
            var pos = observation.location().pos();
            result.put(new BlockPos(pos.x(), pos.y(), pos.z()), observation.blockId());
        });
        return Map.copyOf(result);
    }

    /**
     * Direct observations from the current tick, bounded to the companion's visible radius. This is the strict
     * "what was completed this tick" view; planning and tools use {@link #confirmedRecent}.
     */
    public List<ResourceObservation> currentVisible(CompanionEntity companion, int radius) {
        long now = companion.level() instanceof ServerLevel level ? logicalTick(level) : Long.MIN_VALUE;
        return recentObservations(companion, radius).stream()
                .filter(ResourceCandidates::isDirectSight)
                .filter(observation -> observation.observedTick() == now)
                .toList();
    }

    /** Direct observations from the recent window, bounded to the companion's visible radius, nearest first. */
    public List<ResourceObservation> recentVisible(CompanionEntity companion, int radius) {
        return recentObservations(companion, radius).stream()
                .filter(ResourceCandidates::isDirectSight)
                .toList();
    }

    /** Short tick cache: revalidation is reused for a few ticks while the observation window is unchanged. */
    private static final int RECENT_CACHE_TICKS = 3;

    private final Map<UUID, RecentCache> recentCache = new HashMap<>();

    private record RecentCache(
            long tick, long revision, int radius, String dimension, List<ResourceObservation> list) {}

    /** Recent resource evidence whose block at the recorded position is still the recorded block. */
    public List<ResourceObservation> confirmedRecent(CompanionEntity companion, int radius) {
        if (!(companion.level() instanceof ServerLevel level)) return List.of();
        ObservationWindow window = recent.get(companion.getUUID());
        if (window == null) return List.of();
        long now = logicalTick(level);
        String dimension = level.dimension().identifier().toString();
        RecentCache cached = recentCache.get(companion.getUUID());
        if (cached != null
                && cached.radius() == radius
                && cached.dimension().equals(dimension)
                && cached.revision() == window.revision()
                && now >= cached.tick()
                && now - cached.tick() < RECENT_CACHE_TICKS) {
            return cached.list();
        }
        List<ResourceObservation> confirmed = recentObservations(companion, radius).stream()
                .filter(observation -> stillPresent(level, observation))
                .toList();
        recentCache.put(companion.getUUID(), new RecentCache(now, window.revision(), radius, dimension, confirmed));
        return confirmed;
    }

    /** Confirmed recent observations produced by geometric sight, excluding blocks exposed by excavation. */
    public List<ResourceObservation> confirmedDirectSight(CompanionEntity companion, int radius) {
        return confirmedRecent(companion, radius).stream()
                .filter(ResourceCandidates::isDirectSight)
                .toList();
    }

    private static boolean isDirectSight(ResourceObservation observation) {
        return observation.source() == ResourceObservation.EvidenceSource.DIRECT_SIGHT;
    }

    private List<ResourceObservation> recentObservations(CompanionEntity companion, int radius) {
        if (!(companion.level() instanceof ServerLevel level) || radius < 0) return List.of();
        ObservationWindow window = recent.get(companion.getUUID());
        if (window == null) return List.of();
        long now = logicalTick(level);
        String dimension = level.dimension().identifier().toString();
        double radiusSquared = (double) radius * radius;
        return window.recent(now).stream()
                .filter(observation -> observation.location().dimension().equals(dimension))
                .filter(observation -> distanceSquared(companion, observation) <= radiusSquared)
                .sorted(Comparator.comparingDouble(observation -> distanceSquared(companion, observation)))
                .toList();
    }

    /** Confirmed recent evidence as a position-to-block map. */
    public Map<BlockPos, String> confirmedRecentBlockIds(CompanionEntity companion, int radius) {
        Map<BlockPos, String> result = new HashMap<>();
        confirmedRecent(companion, radius).forEach(observation -> {
            var pos = observation.location().pos();
            result.put(new BlockPos(pos.x(), pos.y(), pos.z()), observation.blockId());
        });
        return Map.copyOf(result);
    }

    /** Confirmed recent positions first, then remembered positions whose block is still present. */
    public Map<BlockPos, String> recentOrRememberedBlockIds(CompanionEntity companion, int radius, int limit) {
        if (companion.ownerUuid() == null
                || !(companion.level() instanceof ServerLevel level)
                || radius < 0
                || limit < 1) return Map.of();
        Map<BlockPos, String> result = new java.util.LinkedHashMap<>();
        for (Map.Entry<BlockPos, String> entry : confirmedRecentBlockIds(companion, radius).entrySet().stream()
                .sorted(Comparator.comparingDouble(
                        entry -> companion.position().distanceToSqr(Vec3.atCenterOf(entry.getKey()))))
                .toList()) {
            // The caller's limit bounds the recent evidence too: returning every confirmed sighting ignored it and
            // let a busy scan hand back far more than the planner asked for.
            if (result.size() >= limit) break;
            result.putIfAbsent(entry.getKey(), entry.getValue());
        }
        if (result.size() >= limit) return Map.copyOf(result);
        String dimension = level.dimension().identifier().toString();
        double radiusSquared = (double) radius * radius;
        for (var record : knowledge.book(companion.ownerUuid()).snapshot().records()) {
            if (result.size() >= limit) break;
            if (!record.dimension().equals(dimension)) continue;
            BlockPos pos = new BlockPos(record.x(), record.y(), record.z());
            if (result.containsKey(pos)
                    || companion.position().distanceToSqr(Vec3.atCenterOf(pos)) > radiusSquared
                    || !level.hasChunkAt(pos)) continue;
            BlockState state = level.getBlockState(pos);
            if (!BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString().equals(record.blockId())) continue;
            result.put(pos, record.blockId());
        }
        return Map.copyOf(result);
    }

    /** Recent or remembered positions matching a block id or tag; remembered positions are not re-validated here. */
    public Set<BlockPos> recentOrRemembered(CompanionEntity companion, BlockMatcher matcher, int radius, int limit) {
        return Set.copyOf(knownOrVisible(companion, matcher, radius, limit));
    }

    private static boolean stillPresent(ServerLevel level, ResourceObservation observation) {
        var pos = observation.location().pos();
        BlockPos block = new BlockPos(pos.x(), pos.y(), pos.z());
        if (!observation
                        .location()
                        .dimension()
                        .equals(level.dimension().identifier().toString())
                || !level.hasChunkAt(block)) return false;
        BlockState state = level.getBlockState(block);
        return BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString().equals(observation.blockId());
    }

    /** Exact remembered positions matching a block id or tag, with no world or chunk reads. */
    public List<BlockPos> remembered(CompanionEntity companion, BlockMatcher matcher, int radius, int limit) {
        if (matcher == null || companion.ownerUuid() == null || limit < 1 || radius < 0) return List.of();
        ServerLevel level = (ServerLevel) companion.level();
        ResourceKnowledge book = knowledge.book(companion.ownerUuid());
        double radiusSquared = (double) radius * radius;
        return book.snapshot().records().stream()
                .filter(record ->
                        record.dimension().equals(level.dimension().identifier().toString()))
                .filter(record -> matches(matcher, record.blockId()))
                .map(record -> new BlockPos(record.x(), record.y(), record.z()))
                .filter(pos -> companion.position().distanceToSqr(Vec3.atCenterOf(pos)) <= radiusSquared)
                .distinct()
                .sorted(Comparator.comparingDouble(pos -> companion.position().distanceToSqr(Vec3.atCenterOf(pos))))
                .limit(limit)
                .toList();
    }

    public List<BlockPos> knownOrVisible(CompanionEntity companion, BlockMatcher matcher, int radius, int limit) {
        if (limit < 1) return List.of();
        java.util.LinkedHashSet<BlockPos> positions = new java.util.LinkedHashSet<>();
        positions.addAll(visible(companion, matcher, radius, limit));
        if (positions.size() < limit)
            positions.addAll(remembered(companion, matcher, radius, limit - positions.size()));
        return positions.stream()
                .sorted(Comparator.comparingDouble(pos -> companion.position().distanceToSqr(Vec3.atCenterOf(pos))))
                .limit(limit)
                .toList();
    }

    /**
     * The same list as {@link #knownOrVisible}, each entry carrying where its evidence came from and how old it is.
     * Sight wins a position it shares with the book, because a revalidated block is a stronger claim than a record,
     * and a remembered position outside a loaded chunk says so instead of pretending it can be looked at again.
     */
    public List<KnownBlock> knownWithEvidence(
            CompanionEntity companion, BlockMatcher matcher, BlockPos origin, int radius, int limit) {
        if (matcher == null || limit < 1 || radius < 0 || !(companion.level() instanceof ServerLevel level)) {
            return List.of();
        }
        long now = logicalTick(level);
        Map<BlockPos, KnownBlock> found = new java.util.LinkedHashMap<>();
        int evidenceRadius = (int)
                Math.min(Integer.MAX_VALUE, Math.ceil(companion.blockPosition().distManhattan(origin)) + (long) radius);
        for (ResourceObservation observation : confirmedRecent(companion, evidenceRadius)) {
            if (!matches(matcher, observation.blockId())) continue;
            var at = observation.location().pos();
            BlockPos pos = new BlockPos(at.x(), at.y(), at.z());
            if (pos.distSqr(origin) > (double) radius * radius) continue;
            found.putIfAbsent(
                    pos,
                    new KnownBlock(
                            pos,
                            observation.blockId(),
                            Evidence.OBSERVED,
                            Math.max(0, now - observation.observedTick()),
                            true));
        }
        if (companion.ownerUuid() != null) {
            String dimension = level.dimension().identifier().toString();
            double radiusSquared = (double) radius * radius;
            for (var record : knowledge.book(companion.ownerUuid()).snapshot().records()) {
                if (!record.dimension().equals(dimension) || !matches(matcher, record.blockId())) continue;
                BlockPos pos = new BlockPos(record.x(), record.y(), record.z());
                if (found.containsKey(pos) || pos.distSqr(origin) > radiusSquared) continue;
                found.put(
                        pos,
                        new KnownBlock(
                                pos,
                                record.blockId(),
                                Evidence.REMEMBERED,
                                Math.max(0, now - record.lastSeen()),
                                level.hasChunkAt(pos)));
            }
        }
        return found.values().stream()
                .sorted(Comparator.comparingDouble(entry -> entry.pos().distSqr(origin)))
                .limit(limit)
                .toList();
    }

    public List<KnownBlock> knownWithEvidence(CompanionEntity companion, BlockMatcher matcher, int radius, int limit) {
        return knownWithEvidence(companion, matcher, companion.blockPosition(), radius, limit);
    }

    /**
     * True when the exact block was recently seen by direct sight and still holds the same block. Planning and
     * tools use this instead of the strict current-tick view, so a site a visit just verified reads as visible on
     * the next tick instead of making the planner ask for another visit.
     */
    public boolean recentlyVisible(CompanionEntity companion, BlockPos pos) {
        if (!(companion.level() instanceof ServerLevel level)) return false;
        ObservationWindow window = recent.get(companion.getUUID());
        if (window == null) return false;
        String dimension = level.dimension().identifier().toString();
        long now = logicalTick(level);
        Pos wanted = new Pos(pos.getX(), pos.getY(), pos.getZ());
        return window.recent(now).stream()
                .anyMatch(observation -> isDirectSight(observation)
                        && observation.location().dimension().equals(dimension)
                        && observation.location().pos().equals(wanted)
                        && stillPresent(level, observation));
    }

    public boolean currentlyVisible(CompanionEntity companion, BlockPos pos) {
        if (!(companion.level() instanceof ServerLevel level)) return false;
        ObservationWindow window = recent.get(companion.getUUID());
        if (window == null) return false;
        String dimension = level.dimension().identifier().toString();
        long tick = logicalTick(level);
        return window.recent(tick).stream()
                .anyMatch(observation -> observation.observedTick() == tick
                        && isDirectSight(observation)
                        && observation.location().dimension().equals(dimension)
                        && observation.location().pos().x() == pos.getX()
                        && observation.location().pos().y() == pos.getY()
                        && observation.location().pos().z() == pos.getZ());
    }

    public java.util.Optional<String> rememberedBlockId(CompanionEntity companion, BlockPos pos) {
        if (companion.ownerUuid() == null || !(companion.level() instanceof ServerLevel level))
            return java.util.Optional.empty();
        return knowledge.book(companion.ownerUuid()).snapshot().records().stream()
                .filter(record ->
                        record.dimension().equals(level.dimension().identifier().toString()))
                .filter(record -> record.x() == pos.getX() && record.y() == pos.getY() && record.z() == pos.getZ())
                .map(dev.friendai.features.knowledge.KnowledgeFile.MemberRecord::blockId)
                .findFirst();
    }

    private static boolean matches(BlockMatcher matcher, String blockId) {
        Identifier id = Identifier.tryParse(blockId);
        if (id == null || !BuiltInRegistries.BLOCK.containsKey(id)) return false;
        return matcher.test(BuiltInRegistries.BLOCK.getValue(id).defaultBlockState());
    }

    private static double distanceSquared(CompanionEntity companion, ResourceObservation observation) {
        var pos = observation.location().pos();
        return companion.position().distanceToSqr(Vec3.atCenterOf(new BlockPos(pos.x(), pos.y(), pos.z())));
    }

    /** Queries the owner's in-memory evidence only; it does not load or inspect world chunks. */
    public List<ResourceQuery.Result> known(CompanionEntity companion, ResourceQuery.Request request) {
        if (companion.ownerUuid() == null) return List.of();
        return ResourceQuery.find(knowledge.book(companion.ownerUuid()), request);
    }

    /** Converts owner-scoped historical sites into planner candidates without reading world chunks. */
    /**
     * Whether a remembered site can be verified by a visit. A compacted summary site has no member to observe, so a
     * visit could only walk there and time out; a real search or a newer observation replaces it.
     */
    static boolean verifiable(ResourceSite site) {
        return site != null && !site.approximate() && !site.members().isEmpty();
    }

    public List<ResourceCandidate> plannerCandidates(CompanionEntity companion, int limitPerBlock) {
        return plannerCandidates(
                companion, limitPerBlock, pos -> recentlyVisible(companion, new BlockPos(pos.x(), pos.y(), pos.z())));
    }

    /**
     * The same candidates, where {@code visibleAt} decides whether a member is currently offered as a local source.
     * The scanner passes its own usable-source test so a candidate marked visible is always one the planner can
     * mine right now; otherwise the planner would skip both the visit and the mine and repeat the search.
     */
    public List<ResourceCandidate> plannerCandidates(
            CompanionEntity companion, int limitPerBlock, java.util.function.Predicate<Pos> visibleAt) {
        if (companion.ownerUuid() == null || !(companion.level() instanceof ServerLevel level)) return List.of();
        ResourceKnowledge book = knowledge.book(companion.ownerUuid());
        String dimension = level.dimension().identifier().toString();
        BlockPos origin = companion.blockPosition();
        Set<String> blockIds = book.snapshot().records().stream()
                .filter(record -> record.dimension().equals(dimension))
                .map(dev.friendai.features.knowledge.KnowledgeFile.MemberRecord::blockId)
                .collect(java.util.stream.Collectors.toSet());
        Map<String, ResourceCandidate> result = new java.util.LinkedHashMap<>();
        long now = logicalTick(level);
        for (String blockId : blockIds) {
            ResourceQuery.Request request = new ResourceQuery.Request(
                    Set.of(blockId),
                    dimension,
                    new Pos(origin.getX(), origin.getY(), origin.getZ()),
                    30_000_000,
                    limitPerBlock,
                    true);
            for (ResourceQuery.Result found : ResourceQuery.find(book, request, now)) {
                ResourceSite site = found.site();
                if (!verifiable(site)) continue;
                Pos approach = site.approach();
                if (book.blockedAt(dimension, approach, now)
                        || site.members().stream().anyMatch(pos -> book.blockedAt(dimension, pos, now))) {
                    // Another sibling's live, scoped report marks this route or site blocked; choose an eligible
                    // alternative until a newer observation supersedes the report.
                    continue;
                }
                double dx = approach.x() - companion.getX();
                double dz = approach.z() - companion.getZ();
                double dy = Math.abs(approach.y() - companion.getY());
                boolean fresh = site.availability() == ResourceSite.Availability.OBSERVED;
                double cost = 4.6 * Math.hypot(dx, dz) + 10 * dy + (fresh ? 0 : 200);
                boolean visible = site.members().stream().anyMatch(pos -> visibleAt.test(pos));
                ApproachEvidence approachEvidence = approachEvidence(companion, book, dimension, approach, visible);
                ResourceCandidate candidate = new ResourceCandidate(
                        site.id(),
                        blockId,
                        site.dimension(),
                        site.representative(),
                        approach,
                        found.lastObservedBlocks(),
                        found.ageTicks(),
                        visible,
                        site.approximate(),
                        cost,
                        toolReadiness(companion, blockId),
                        approachEvidence,
                        cost);
                result.putIfAbsent(site.id() + ":" + blockId, candidate);
            }
        }
        return result.values().stream()
                .sorted(ResourceCandidateRanker.comparator())
                .toList();
    }

    private static ToolReadiness toolReadiness(CompanionEntity companion, String blockId) {
        Identifier id = Identifier.tryParse(blockId);
        if (id == null || !BuiltInRegistries.BLOCK.containsKey(id)) return ToolReadiness.UNKNOWN;
        BlockState state = BuiltInRegistries.BLOCK.getValue(id).defaultBlockState();
        if (!state.requiresCorrectToolForDrops()) return ToolReadiness.READY;
        if (correctTool(companion.getMainHandItem(), state)) return ToolReadiness.READY;
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            if (correctTool(companion.inventory().getItem(slot), state)) return ToolReadiness.READY;
        }
        return ToolReadiness.MISSING;
    }

    private static boolean correctTool(ItemStack stack, BlockState state) {
        return stack != null && !stack.isEmpty() && stack.isCorrectToolForDrops(state);
    }

    private static ApproachEvidence approachEvidence(
            CompanionEntity companion, ResourceKnowledge book, String dimension, Pos approach, boolean visible) {
        if (visible) return ApproachEvidence.VERIFIED;
        BlockPos currentBlock = companion.blockPosition();
        Pos current = new Pos(currentBlock.getX(), currentBlock.getY(), currentBlock.getZ());
        if (!book.trails().route(dimension, current, approach).isEmpty()) return ApproachEvidence.ESTIMATED;
        return ApproachEvidence.UNKNOWN;
    }

    /** Queues fresh bounded sight checks for remembered exact members of the requested site. */
    public Verification verify(CompanionEntity companion, long siteId) {
        if (companion.ownerUuid() == null || !(companion.level() instanceof ServerLevel level))
            return Verification.UNLOADED;
        ResourceKnowledge book = knowledge.book(companion.ownerUuid());
        ResourceSite site = book.site(siteId, logicalTick(level)).orElse(null);
        if (site == null) return Verification.ABSENT;
        if (site.members().isEmpty()) return Verification.PENDING;
        ResourceObserver observer = observations.observer(companion);
        site.members().forEach(pos -> observer.inspect(new BlockPos(pos.x(), pos.y(), pos.z())));
        return Verification.PENDING;
    }

    /** Starts exact member checks after a visit reaches its remembered approach. */
    public VerificationTicket beginVerification(CompanionEntity companion, long siteId) {
        java.util.Optional<ResourceSite> found = site(companion, siteId);
        if (found.isEmpty()) return new VerificationTicket(siteId, Map.of());
        if (blockedFromHere(companion, siteId)) return new VerificationTicket(siteId, Map.of(), true);
        ResourceObserver observer = observations.observer(companion);
        Map<Pos, Long> requests = new LinkedHashMap<>();
        // The observer's verification queue is bounded: asking for more members than fit would evict earlier
        // requests, and an evicted request never settles, leaving the visit PENDING forever. A bounded sample is
        // enough to prove a site present, and a removal stays scoped to the members actually checked.
        int checked = 0;
        for (Pos member : found.get().members()) {
            if (checked >= MAX_VERIFIED_MEMBERS) break;
            long request = observer.inspectForVerification(new BlockPos(member.x(), member.y(), member.z()));
            requests.put(member, request);
            checked++;
        }
        return new VerificationTicket(siteId, requests);
    }

    /**
     * Reads only the completed direct checks from a ticket; a blocked or unloaded ray is inconclusive. The member
     * results are kept apart so a removal proven by one ray is recorded even while another member stays hidden.
     */
    public VerificationReport verificationReport(CompanionEntity companion, VerificationTicket ticket) {
        if (ticket == null || companion.ownerUuid() == null || !(companion.level() instanceof ServerLevel))
            return new VerificationReport(Verification.UNLOADED, Map.of());
        if (ticket.blockedViewpoint()) return VerificationReport.blockedViewpoint();
        ResourceSite site = site(companion, ticket.siteId()).orElse(null);
        if (site == null) return new VerificationReport(Verification.ABSENT, Map.of());
        boolean visible = siteVisible(companion, ticket.siteId());
        if (ticket.requests().isEmpty()) return VerificationReport.of(Map.of(), visible);
        ResourceObserver observer = observations.observer(companion);
        Map<Pos, MemberResult> members = new LinkedHashMap<>();
        for (Map.Entry<Pos, Long> request : ticket.requests().entrySet()) {
            members.put(request.getKey(), settle(observer, request.getValue(), site.family()));
        }
        return VerificationReport.of(members, visible);
    }

    private static MemberResult settle(ResourceObserver observer, long request, String family) {
        if (request <= 0) return MemberResult.PENDING;
        ResourceObserver.TargetResult result = observer.targetResult(request);
        if (result == null) return MemberResult.PENDING;
        return switch (result.outcome()) {
            case PENDING -> MemberResult.PENDING;
            case UNLOADED -> MemberResult.UNLOADED;
            case OCCLUDED -> MemberResult.OCCLUDED;
            case ABSENT -> MemberResult.REMOVED;
            case VISIBLE -> family.equals(result.blockId()) ? MemberResult.PRESENT : MemberResult.REMOVED;
        };
    }

    /**
     * Forgets only the members a completed check proved gone or replaced. The site and every unproven member stay in
     * the book, so a blocked sightline or a partly mined outcrop keeps what was never actually inspected.
     */
    public void confirmAbsent(CompanionEntity companion, VerificationReport report) {
        if (report == null || companion.ownerUuid() == null || !(companion.level() instanceof ServerLevel level))
            return;
        java.util.Set<Pos> removed = report.removed();
        if (removed.isEmpty()) return;
        long tick = logicalTick(level);
        String dimension = level.dimension().identifier().toString();
        ResourceKnowledge book = knowledge.book(companion.ownerUuid());
        for (Pos pos : removed) {
            book.confirmAbsent(new ResourceObservation.Location(dimension, pos), tick);
        }
    }

    /** Remembers that a site was hidden from where the companion stands now, so one spot is not retried. */
    public void noteOcclusion(CompanionEntity companion, VerificationTicket ticket) {
        if (ticket == null || companion.ownerUuid() == null || !(companion.level() instanceof ServerLevel level))
            return;
        long now = logicalTick(level);
        BlockPos at = companion.blockPosition();
        Map<Long, Occlusion> sites = occlusions.computeIfAbsent(companion.getUUID(), LinkedHashMap::new);
        sites.entrySet().removeIf(entry -> now - entry.getValue().tick() > OCCLUSION_TTL_TICKS);
        sites.remove(ticket.siteId());
        sites.put(ticket.siteId(), new Occlusion(new Pos(at.getX(), at.getY(), at.getZ()), now));
        while (sites.size() > MAX_OCCLUDED_SITES) {
            sites.remove(sites.keySet().iterator().next());
        }
    }

    /** Whether this site already failed to be seen from a viewpoint the companion still stands at. */
    private boolean blockedFromHere(CompanionEntity companion, long siteId) {
        if (!(companion.level() instanceof ServerLevel level)) return false;
        Map<Long, Occlusion> sites = occlusions.get(companion.getUUID());
        if (sites == null) return false;
        Occlusion occlusion = sites.get(siteId);
        if (occlusion == null) return false;
        if (logicalTick(level) - occlusion.tick() > OCCLUSION_TTL_TICKS) return false;
        BlockPos at = companion.blockPosition();
        Pos viewpoint = occlusion.viewpoint();
        double dx = viewpoint.x() - at.getX();
        double dy = viewpoint.y() - at.getY();
        double dz = viewpoint.z() - at.getZ();
        return dx * dx + dy * dy + dz * dz <= SAME_VIEWPOINT_SQR;
    }

    public java.util.Optional<ResourceSite> site(CompanionEntity companion, long siteId) {
        if (companion.ownerUuid() == null || !(companion.level() instanceof ServerLevel level))
            return java.util.Optional.empty();
        return java.util.Optional.ofNullable(knowledge
                .book(companion.ownerUuid())
                .site(siteId, logicalTick(level))
                .orElse(null));
    }

    public dev.friendai.features.knowledge.travel.TrailGraph trails(CompanionEntity companion) {
        return companion.ownerUuid() == null
                ? new dev.friendai.features.knowledge.travel.TrailGraph()
                : knowledge.book(companion.ownerUuid()).trails();
    }

    public boolean siteVisible(CompanionEntity companion, long siteId) {
        ResourceSite site = site(companion, siteId).orElse(null);
        if (site == null || !(companion.level() instanceof ServerLevel level)) return false;
        ObservationWindow window = recent.get(companion.getUUID());
        if (window == null) return false;
        String dimension = level.dimension().identifier().toString();
        long tick = logicalTick(level);
        return window.recent(tick).stream()
                .anyMatch(observation -> observation.observedTick() == tick
                        && isDirectSight(observation)
                        && observation.location().dimension().equals(dimension)
                        && site.members().contains(observation.location().pos())
                        && site.family().equals(observation.blockId()));
    }

    /** Records loaded face neighbors of this companion's confirmed successful break and schedules sight checks. */
    public void ownBreak(CompanionEntity companion, BlockPos pos) {
        if (companion.ownerUuid() == null || !(companion.level() instanceof ServerLevel level)) return;
        // Opening a block changes what this companion can see, so a blocked-sightline notice it earned before is
        // stale: the site must be inspectable again from the very stance the visit failed from.
        occlusions.forget(companion.getUUID());
        BlockPos broken = pos.immutable();
        ResourceObservation.Location location = new ResourceObservation.Location(
                level.dimension().identifier().toString(), new Pos(broken.getX(), broken.getY(), broken.getZ()));
        long now = logicalTick(level);
        knowledge.book(companion.ownerUuid()).extracted(location, now);
        ObservationWindow window = recent.get(companion.getUUID());
        if (window != null) window.forget(location);
        Map<ResourceObservation.Location, Set<String>> recentDirectSight = new HashMap<>();
        if (window != null) {
            for (ResourceObservation observation : window.recent(now)) {
                if (isDirectSight(observation)) {
                    recentDirectSight
                            .computeIfAbsent(observation.location(), ignored -> new HashSet<>())
                            .add(observation.blockId());
                }
            }
        }
        for (Direction direction : Direction.values()) {
            BlockPos exposed = broken.relative(direction);
            if (!level.hasChunkAt(exposed)) continue;
            BlockState state = level.getBlockState(exposed);
            if (state.isAir()) continue;
            ResourceObservation.Location exposedLocation = new ResourceObservation.Location(
                    level.dimension().identifier().toString(), new Pos(exposed.getX(), exposed.getY(), exposed.getZ()));
            String blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
            if (!recentDirectSight.getOrDefault(exposedLocation, Set.of()).contains(blockId)) {
                observe(
                        companion,
                        new ResourceObservation(
                                blockId,
                                exposedLocation,
                                new Pos(
                                        companion.blockPosition().getX(),
                                        companion.blockPosition().getY(),
                                        companion.blockPosition().getZ()),
                                now,
                                ResourceObservation.EvidenceSource.ADJACENT_BREAK));
            }
        }
        observations.observer(companion).changed(broken);
    }

    private static long logicalTick(ServerLevel level) {
        return level.getServer().overworld().getGameTime();
    }
}
