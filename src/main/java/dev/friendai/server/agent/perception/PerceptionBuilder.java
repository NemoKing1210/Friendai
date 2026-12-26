package dev.friendai.server.agent.perception;

import dev.friendai.agent.autonomy.FreeTimeText;
import dev.friendai.agent.perception.ContainerEvidence;
import dev.friendai.agent.perception.DayTime;
import dev.friendai.agent.perception.NearbyDrops;
import dev.friendai.agent.perception.NearbyPlayers;
import dev.friendai.agent.perception.OwnerFocus;
import dev.friendai.agent.perception.PerceptionDelta;
import dev.friendai.agent.perception.PerceptionSnapshot;
import dev.friendai.agent.perception.SelfStatus;
import dev.friendai.agent.perception.StructureHint;
import dev.friendai.agent.perception.SurfaceContext;
import dev.friendai.agent.perception.TeammateView;
import dev.friendai.agent.turn.UtteranceReferent;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.combat.Threat;
import dev.friendai.features.knowledge.minecraft.LandmarkScanner;
import dev.friendai.features.mining.minecraft.mining.TreeFinder;
import dev.friendai.features.mining.tree.TreeSummary;
import dev.friendai.features.survival.minecraft.selfcare.SelfCareItems;
import dev.friendai.foundation.spatial.RelativeDirection;
import dev.friendai.perception.resource.ResourceCandidates;
import dev.friendai.server.configuration.ServerSettings;
import dev.friendai.world.biome.BiomeLookup;
import dev.friendai.world.block.BlockMatcher;
import dev.friendai.world.targeting.Threats;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

public final class PerceptionBuilder {
    private static final Set<String> IGNORED_BLOCKS =
            Set.of("air", "cave_air", "void_air", "stone", "deepslate", "dirt", "grass_block", "water", "bedrock");
    private static final int BRIEF_RADIUS = 8;
    private static final int DETAILED_RADIUS = 16;
    private static final int ENTITY_RADIUS = 16;
    private static final int TOP = 10;
    private static final int MAX_THREATS = 3;
    private static final int MAX_TREES = 3;
    private static final int TREE_DOWN = 4;
    private static final int TREE_UP = 24;

    private PerceptionBuilder() {}

    /**
     * Detailed snapshots built for the same companion and the same runtime context within one game tick. The menu and
     * the {@code perceive} tool ask for the same evidence; building it twice would scan the world twice for one tick.
     */
    private static final Map<CompanionEntity, DetailedCache> DETAILED = new java.util.WeakHashMap<>();

    private record DetailedCache(PerceptionContext context, long tick, PerceptionSnapshot snapshot) {}

    /** Most companions whose previous look is retained; a loaded world normally stays far below this. */
    private static final int MAX_LAST_LOOKS = 128;

    /**
     * The previous look per consumer scope, kept weakly per companion. A menu refresh, a detailed perception tool and
     * a model turn must not consume each other's delta: the menu opening is not the world changing, so only the
     * model-facing turn advances the baseline the next model turn diffs against.
     */
    private static final Map<CompanionEntity, Map<String, LastLook>> LAST_LOOK = new java.util.WeakHashMap<>();

    private record LastLook(PerceptionSnapshot snapshot, PerceptionDelta.Context context) {}

    private static final String SCOPE_MODEL = "model";
    private static final String SCOPE_MENU = "menu";

    public static PerceptionSnapshot brief(CompanionEntity c, PerceptionContext context) {
        return build(c, BRIEF_RADIUS, null, context, null, java.util.Set.of());
    }

    /** The brief snapshot with the view of {@code principal} (or the owner when null or offline). */
    public static PerceptionSnapshot brief(CompanionEntity c, UUID principal, PerceptionContext context) {
        return build(c, BRIEF_RADIUS, OwnerFocusBuilder.of(c, principal), context, principal, java.util.Set.of());
    }

    /**
     * The same brief snapshot with the items the current goal or order still needs. A rare required item stays in the
     * inventory line even when ten bulk stacks would otherwise fill it, so the model does not have to query again or
     * plan a redundant acquisition. The set is small and already scoped by the caller.
     */
    public static PerceptionSnapshot brief(
            CompanionEntity c, UUID principal, PerceptionContext context, java.util.Set<String> goalItems) {
        return build(
                c,
                BRIEF_RADIUS,
                OwnerFocusBuilder.of(c, principal),
                context,
                principal,
                goalItems == null ? java.util.Set.of() : goalItems);
    }

    /**
     * The brief snapshot for a player turn, with what {@code principal} pointed at when their line was accepted. The
     * live aim stays visible beside it; {@code player_view} is the explicit refresh.
     */
    public static PerceptionSnapshot brief(
            CompanionEntity c, UUID principal, PerceptionContext context, Optional<UtteranceReferent> referent) {
        return build(
                c, BRIEF_RADIUS, OwnerFocusBuilder.of(c, principal, referent), context, principal, java.util.Set.of());
    }

    /** The referent-aware brief snapshot that also keeps the goal's own items in the inventory line. */
    public static PerceptionSnapshot brief(
            CompanionEntity c,
            UUID principal,
            PerceptionContext context,
            Optional<UtteranceReferent> referent,
            java.util.Set<String> goalItems) {
        return build(
                c,
                BRIEF_RADIUS,
                OwnerFocusBuilder.of(c, principal, referent),
                context,
                principal,
                goalItems == null ? java.util.Set.of() : goalItems);
    }

    /** The detailed snapshot, shared by every consumer that asks in the same tick with the same context. */
    public static PerceptionSnapshot detailed(CompanionEntity c, PerceptionContext context) {
        long tick = c.level().getGameTime();
        synchronized (DETAILED) {
            DetailedCache cached = DETAILED.get(c);
            if (cached != null && cached.tick() == tick && cached.context().equals(context)) {
                return cached.snapshot();
            }
        }
        PerceptionSnapshot snapshot = build(c, DETAILED_RADIUS, SCOPE_MENU, null, context, null);
        synchronized (DETAILED) {
            DETAILED.put(c, new DetailedCache(context, tick, snapshot));
        }
        return snapshot;
    }

    private static PerceptionSnapshot build(
            CompanionEntity c, int blockRadius, OwnerFocus focus, PerceptionContext context, UUID principal) {
        return build(c, blockRadius, SCOPE_MODEL, focus, context, principal, java.util.Set.of());
    }

    private static PerceptionSnapshot build(
            CompanionEntity c,
            int blockRadius,
            OwnerFocus focus,
            PerceptionContext context,
            UUID principal,
            java.util.Set<String> goalItems) {
        return build(c, blockRadius, SCOPE_MODEL, focus, context, principal, goalItems);
    }

    /**
     * @param scope which consumer owns the delta baseline: the model turn is advanced by its own request, while a
     *     menu or diagnostic view keeps a separate one so its refresh cannot consume the model's change
     */
    private static PerceptionSnapshot build(
            CompanionEntity c,
            int blockRadius,
            String scope,
            OwnerFocus focus,
            PerceptionContext context,
            UUID principal) {
        return build(c, blockRadius, scope, focus, context, principal, java.util.Set.of());
    }

    private static PerceptionSnapshot build(
            CompanionEntity c,
            int blockRadius,
            String scope,
            OwnerFocus focus,
            PerceptionContext context,
            UUID principal,
            java.util.Set<String> goalItems) {
        ServerLevel level = (ServerLevel) c.level();
        BlockPos pos = c.blockPosition();
        String biome = BiomeLookup.label(level.getBiome(pos));
        String weather = level.isThundering() ? "thunder" : level.isRaining() ? "rain" : "clear";
        String timeOfDay =
                level.dimensionType().hasFixedTime() ? DayTime.NO_CYCLE : DayTime.describe(level.getDefaultClockTime());
        Double ownerDistance = c.owner()
                .filter(o -> o.level() == level)
                .map(o -> (double) c.distanceTo(o))
                .orElse(null);
        String task = c.executionCoordinator().queueSummary();
        if (c.ownerUuid() != null) {
            String freeTime =
                    FreeTimeText.stateLine(context.freeTime().state(c.ownerUuid()), System.currentTimeMillis());
            task = freeTime.isEmpty() ? task : task + "\n" + freeTime;
        }
        var resources = context.resources();
        VisibleEntities visible = scanEntities(c, level, principal, context.players());
        BlockFindings blocks = scanBlocks(resources, c, blockRadius);
        String dimension = level.dimension().identifier().toString();
        String structure = StructureHint.promptLine(blocks.visibleIds(), dimension);
        String interior = interiorLine(c, level, dimension, pos);
        if (!interior.isEmpty()) structure = structure.isEmpty() ? interior : structure + "\n" + interior;
        String storage = storageEvidence(c, level, pos);
        PerceptionSnapshot base = new PerceptionSnapshot(
                pos.getX() + " " + pos.getY() + " " + pos.getZ(),
                level.dimension().identifier().getPath(),
                c.getHealth(),
                c.getMaxHealth(),
                c.hunger().food(),
                timeOfDay,
                biome,
                weather,
                ownerDistance,
                top(blocks.counts()),
                top(visible.counts()),
                inventory(c, goalItems),
                equipmentText(c),
                task,
                focus,
                selfStatus(c, level, pos),
                threats(c, level),
                LandmarkScanner.scan(c, resources),
                trees(c, resources, pos, context.settings()),
                c.experience().level(),
                c.creativeMode(),
                teammates(c, context),
                c.hunger().saturation(),
                level.getGameRules().get(GameRules.NATURAL_HEALTH_REGENERATION),
                visible.drops(),
                visible.players(),
                storage,
                structure);
        String sinceLastLook = recordAndDelta(c, scope, principal, base);
        return sinceLastLook.isEmpty() ? base : base.withSinceLastLook(sinceLastLook);
    }

    /**
     * Stores the current snapshot as the companion's next baseline and returns the bounded change line against the
     * previous look. A dead companion drops its baseline; reset conditions (dimension, owner, teleport) are decided by
     * {@link PerceptionDelta#resets}.
     */
    private static String recordAndDelta(CompanionEntity c, String scope, UUID principal, PerceptionSnapshot current) {
        PerceptionDelta.Context context =
                new PerceptionDelta.Context(current.dimension(), current.position(), c.ownerUuid(), c.isAlive());
        // The same body seen by two principals is two observations: one player looking does not consume the change
        // another player's next turn would have seen.
        String key = scope + ":" + (principal == null ? "" : principal);
        synchronized (LAST_LOOK) {
            if (!context.alive()) {
                LAST_LOOK.remove(c);
                return "";
            }
            Map<String, LastLook> perScope = LAST_LOOK.get(c);
            if (perScope == null) {
                if (LAST_LOOK.size() >= MAX_LAST_LOOKS) LAST_LOOK.clear();
                perScope = new java.util.HashMap<>();
                LAST_LOOK.put(c, perScope);
            }
            LastLook previous = perScope.get(key);
            String delta = previous == null
                    ? ""
                    : PerceptionDelta.delta(previous.snapshot(), current, previous.context(), context);
            perScope.put(key, new LastLook(current, context));
            // A body seen by many principals must not grow one map without bound.
            if (perScope.size() > 8) {
                perScope.keySet().removeIf(existing -> !existing.equals(key) && existing.startsWith(SCOPE_MENU + ":"));
            }
            return delta;
        }
    }

    /**
     * The owner's other loaded companions in this dimension, bounded to the nearest few. The source caches its
     * observation for a short tick window, so the menu and the {@code perceive} tool asking in the same second pay
     * for one owner-index lookup, not one per call and never a world scan.
     */
    private static List<TeammateView> teammates(CompanionEntity c, PerceptionContext context) {
        TeammateSource source = context.teammates();
        if (source == null) return List.of();
        long now = c.level() == null ? 0L : c.level().getGameTime();
        return TeammateView.visible(TeammateView.fresh(source.near(c), now));
    }

    /**
     * The bounded storage facts for the prompt: containers the owner's companion remembers within the short scan are
     * re-inspected when loaded and permitted, showing their current contents; an inaccessible or unloaded one keeps
     * its contents unknown rather than trusting an old count.
     */
    /** Bounded view of a remembered house interior near the companion or owner; empty outside house range. */
    private static String interiorLine(CompanionEntity companion, ServerLevel level, String dimension, BlockPos self) {
        try {
            var runtime = dev.friendai.server.runtime.ServerRuntimeRegistry.find(level.getServer())
                    .orElse(null);
            if (runtime == null || companion.ownerUuid() == null) return "";
            BlockPos owner =
                    companion.owner().map(entity -> entity.blockPosition()).orElse(null);
            var best = runtime.placeService().book(companion).all().stream()
                    .filter(place -> place.dimension().equals(dimension)
                            && place.kind() == dev.friendai.foundation.places.PlaceKind.HOUSE)
                    .min(java.util.Comparator.comparingDouble(place -> {
                        double distance =
                                anchorDistance(place, self.getX() + 0.5, self.getY() + 0.5, self.getZ() + 0.5);
                        if (owner != null) {
                            distance = Math.min(
                                    distance,
                                    anchorDistance(place, owner.getX() + 0.5, owner.getY() + 0.5, owner.getZ() + 0.5));
                        }
                        return distance;
                    }))
                    .orElse(null);
            if (best == null) return "";
            if (!best.contains(new dev.friendai.foundation.spatial.Pos(self.getX(), self.getY(), self.getZ()))
                    && (owner == null
                            || !best.contains(new dev.friendai.foundation.spatial.Pos(
                                    owner.getX(), owner.getY(), owner.getZ())))) {
                double distance = anchorDistance(best, self.getX() + 0.5, self.getY() + 0.5, self.getZ() + 0.5);
                if (distance > 24.0) return "";
            }
            BlockPos anchor = new BlockPos(
                    best.anchor().x(), best.anchor().y(), best.anchor().z());
            return dev.friendai.features.interaction.minecraft.BuildingInteriorScanner.scan(level, anchor)
                    .promptLine();
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    private static double anchorDistance(dev.friendai.foundation.places.Place place, double x, double y, double z) {
        double dx = place.anchor().x() + 0.5 - x;
        double dy = place.anchor().y() + 0.5 - y;
        double dz = place.anchor().z() + 0.5 - z;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private static String storageEvidence(CompanionEntity c, ServerLevel level, BlockPos origin) {
        if (c.ownerUuid() == null) return "";
        try {
            var context = new dev.friendai.task.TaskContext(c, level);
            var book = context.ownerKnowledge();
            long now = level.getServer().overworld().getGameTime();
            String dimension = level.dimension().identifier().toString();
            List<ContainerEvidence.Known> rows = new java.util.ArrayList<>();
            for (var observation : book.containerObservations()) {
                if (!dimension.equals(observation.location().dimension())
                        || !dev.friendai.features.knowledge.ContainerFreshness.remembered(
                                observation.observedTick(), now)) {
                    continue;
                }
                var at = observation.location().pos();
                BlockPos pos = new BlockPos(at.x(), at.y(), at.z());
                double distance = Math.sqrt(origin.distSqr(pos));
                if (distance > 16.0) continue;
                String label = observation.kind().isBlank() ? "container" : observation.kind();
                boolean readable = level.hasChunkAt(pos)
                        && c.hands().mayReadStorage(pos)
                        && !dev.friendai.task.autonomy.PlaceGuard.protects(context, pos);
                if (!readable) {
                    rows.add(new ContainerEvidence.Known(
                            ContainerEvidence.State.UNKNOWN,
                            label,
                            pos.getX(),
                            pos.getY(),
                            pos.getZ(),
                            Map.of(),
                            distance));
                    continue;
                }
                var container = dev.friendai.task.interact.ContainerAccess.at(level, pos);
                if (container.isEmpty()) continue;
                Map<String, Integer> items = new LinkedHashMap<>();
                for (int slot = 0; slot < container.get().getContainerSize(); slot++) {
                    ItemStack stack = container.get().getItem(slot);
                    if (stack.isEmpty()) continue;
                    items.merge(
                            BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), stack.getCount(), Integer::sum);
                }
                rows.add(new ContainerEvidence.Known(
                        ContainerEvidence.State.OBSERVED, label, pos.getX(), pos.getY(), pos.getZ(), items, distance));
            }
            return ContainerEvidence.promptLine(rows);
        } catch (RuntimeException unavailable) {
            return "";
        }
    }

    private static String equipmentText(CompanionEntity c) {
        String text = c.equipmentText();
        String action = c.combatController().activeAction();
        if (!"none".equals(action)) {
            text += "; doing: " + action + " (" + c.combatController().activeReason() + ")";
        }
        return text;
    }

    /** The nearest tree-like clusters, so the model need not infer a tree from a count of log blocks. */
    private static List<TreeSummary> trees(
            CompanionEntity c, ResourceCandidates resources, BlockPos pos, ServerSettings settings) {
        if (!settings.tasks().treePerception()) {
            return List.of();
        }
        BlockMatcher leaves = BlockMatcher.parse("#minecraft:leaves").orElse(null);
        Map<BlockPos, String> observedLogs =
                resources.visibleBlockIds(c, settings.tasks().treePerceptionRadius()).entrySet().stream()
                        .filter(entry -> {
                            var id = Identifier.tryParse(entry.getValue());
                            return id != null
                                    && BuiltInRegistries.BLOCK.containsKey(id)
                                    && BuiltInRegistries.BLOCK
                                            .getValue(id)
                                            .defaultBlockState()
                                            .is(net.minecraft.tags.BlockTags.LOGS);
                        })
                        .collect(java.util.stream.Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        Set<BlockPos> observedLeaves = leaves == null
                ? Set.of()
                : Set.copyOf(resources.visible(c, leaves, settings.tasks().treePerceptionRadius(), 1024));
        return TreeFinder.findObserved((ServerLevel) c.level(), pos, observedLogs, observedLeaves, MAX_TREES).stream()
                .map(TreeFinder.TreeInfo::summary)
                .toList();
    }

    private static List<Threat> threats(CompanionEntity c, ServerLevel level) {
        List<Threat> result = new java.util.ArrayList<>();
        for (LivingEntity entity : Threats.dangersNear(level, c.position(), 16, c)) {
            if (result.size() >= MAX_THREATS) break;
            if (level.clip(new ClipContext(
                                    c.getEyePosition(),
                                    entity.getBoundingBox().getCenter(),
                                    ClipContext.Block.COLLIDER,
                                    ClipContext.Fluid.NONE,
                                    c))
                            .getType()
                    != HitResult.Type.MISS) continue;
            result.add(new Threat(
                    shortName(BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType())),
                    c.distanceTo(entity),
                    RelativeDirection.relativeTo(c.getYRot(), entity.getX() - c.getX(), entity.getZ() - c.getZ()),
                    entity.getHealth(),
                    entity.getMaxHealth(),
                    targetOf(c, entity),
                    Threats.isAttackable(entity, c)));
        }
        return List.copyOf(result);
    }

    private static String targetOf(CompanionEntity c, LivingEntity entity) {
        if (!(entity instanceof Mob mob) || mob.getTarget() == null) return "nothing";
        if (mob.getTarget() == c) return "me";
        ServerPlayer owner = c.owner().orElse(null);
        return owner != null && mob.getTarget() == owner ? "owner" : "someone else";
    }

    private static SelfStatus selfStatus(CompanionEntity c, ServerLevel level, BlockPos pos) {
        int headroom = 0;
        while (headroom < SelfStatus.MAX_HEADROOM) {
            BlockPos above = pos.above(headroom + 1);
            if (!level.hasChunkAt(above)
                    || !level.getBlockState(above)
                            .getCollisionShape(level, above)
                            .isEmpty()) {
                break;
            }
            headroom++;
        }
        boolean seesSky = level.canSeeSky(pos);
        int light = level.getMaxLocalRawBrightness(pos);
        boolean columnLoaded = level.hasChunkAt(pos);
        int surfaceHeight =
                columnLoaded ? level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, pos.getX(), pos.getZ()) : 0;
        String surface = SurfaceContext.classify(columnLoaded, pos.getY(), surfaceHeight, seesSky, light)
                .toPromptText();
        return new SelfStatus(
                c.onGround(),
                c.isInWater(),
                c.isInLava(),
                c.isOnFire(),
                c.isInWall(),
                seesSky,
                light,
                GroundText.under(level, c),
                headroom,
                c.getHealth() / Math.max(1.0F, c.getMaxHealth()),
                (float) c.fallDistance,
                SelfCareItems.effects(c),
                SelfCareItems.stock(c.inventory()),
                RelativeDirection.facing(c.getYRot()),
                surface);
    }

    private record BlockFindings(Map<String, Integer> counts, Set<String> visibleIds) {}

    /** One visible-block pass for the nearby block counts and the observed marker ids used for structures. */
    private static BlockFindings scanBlocks(ResourceCandidates resources, CompanionEntity companion, int radius) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        Set<String> visibleIds = new java.util.HashSet<>();
        for (var observation : resources.confirmedDirectSight(companion, radius)) {
            Identifier id = Identifier.tryParse(observation.blockId());
            if (id == null) continue;
            visibleIds.add(id.toString());
            String name = shortName(id);
            if (!IGNORED_BLOCKS.contains(name)) counts.merge(name, 1, Integer::sum);
        }
        return new BlockFindings(counts, visibleIds);
    }

    private record VisibleEntities(
            Map<String, Integer> counts, List<NearbyDrops.Drop> drops, List<NearbyPlayers.Player> players) {}

    /**
     * One bounded entity pass for the type counts, the visible dropped items and the nearby players, under the same
     * sight clip. The speaking principal is already described by the owner focus and is never listed twice.
     */
    private static VisibleEntities scanEntities(
            CompanionEntity c, ServerLevel level, UUID principal, PlayerRelation relation) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        List<NearbyDrops.Sighting> sightings = new ArrayList<>();
        List<NearbyPlayers.Sighting> playerSightings = new ArrayList<>();
        List<Entity> nearby = level.getEntities(c, c.getBoundingBox().inflate(ENTITY_RADIUS));
        Vec3 eye = c.getEyePosition();
        for (Entity e : nearby) {
            Vec3 target = e.getBoundingBox().getCenter();
            if (eye.distanceToSqr(target) > ENTITY_RADIUS * ENTITY_RADIUS
                    || level.clip(new ClipContext(eye, target, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, c))
                                    .getType()
                            != HitResult.Type.MISS) continue;
            counts.merge(shortName(BuiltInRegistries.ENTITY_TYPE.getKey(e.getType())), 1, Integer::sum);
            if (e instanceof ItemEntity item && !item.getItem().isEmpty()) {
                ItemStack stack = item.getItem();
                sightings.add(new NearbyDrops.Sighting(
                        shortName(BuiltInRegistries.ITEM.getKey(stack.getItem())),
                        stack.getCount(),
                        e.getX() - c.getX(),
                        e.getY() - c.getY(),
                        e.getZ() - c.getZ(),
                        item.hasPickUpDelay()));
            } else if (e instanceof ServerPlayer player && (principal == null || !principal.equals(player.getUUID()))) {
                playerSightings.add(new NearbyPlayers.Sighting(
                        player.getName().getString(),
                        relation.relation(c.ownerUuid(), player.getUUID()),
                        c.distanceTo(player)));
            }
        }
        return new VisibleEntities(
                counts, NearbyDrops.summarize(sightings, c.getYRot()), NearbyPlayers.summarize(playerSightings));
    }

    private static Map<String, Integer> inventory(CompanionEntity c, java.util.Set<String> goalItems) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (int i = 0; i < c.inventory().getContainerSize(); i++) {
            ItemStack stack = c.inventory().getItem(i);
            if (!stack.isEmpty()) {
                counts.merge(shortName(BuiltInRegistries.ITEM.getKey(stack.getItem())), stack.getCount(), Integer::sum);
            }
        }
        if (goalItems == null || goalItems.isEmpty()) return top(counts);
        // The goal's own items are exact: an id the goal names is present with its real count, or shown as zero so a
        // missing rare ingredient is explicit rather than merely absent from a truncated list.
        Map<String, Integer> selected = new LinkedHashMap<>();
        for (String item : goalItems) {
            if (item == null || item.isBlank()) continue;
            String name = shortNameOf(item);
            selected.put(name, counts.getOrDefault(name, 0));
        }
        // Fill the remaining room with the most numerous other items, so the line still shows the bulk at a glance.
        counts.entrySet().stream()
                .filter(entry -> !selected.containsKey(entry.getKey()))
                .sorted(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder())
                        .thenComparing(Map.Entry.comparingByKey()))
                .limit(Math.max(0, TOP - selected.size()))
                .forEach(entry -> selected.put(entry.getKey(), entry.getValue()));
        return selected;
    }

    /** A goal's item id in the same short form the inventory uses, with or without the namespace. */
    private static String shortNameOf(String item) {
        String id = item.strip();
        Identifier parsed = Identifier.tryParse(id);
        return parsed == null ? id : shortName(parsed);
    }

    private static Map<String, Integer> top(Map<String, Integer> counts) {
        Map<String, Integer> sorted = new LinkedHashMap<>();
        counts.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue(Comparator.reverseOrder())
                        .thenComparing(Map.Entry.comparingByKey()))
                .limit(TOP)
                .forEach(e -> sorted.put(e.getKey(), e.getValue()));
        return sorted;
    }

    private static String shortName(Identifier id) {
        return id.getNamespace().equals("minecraft") ? id.getPath() : id.toString();
    }
}
