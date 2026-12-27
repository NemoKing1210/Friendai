package dev.friendai.features.mining.minecraft.tool;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.friendai.agent.tools.Cost;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.agent.tools.ToolMeta;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.SchemaBuilder;
import dev.friendai.features.inventory.minecraft.tool.ToolContract;
import dev.friendai.features.mining.minecraft.mining.BlockFilter;
import dev.friendai.features.mining.minecraft.mining.TreeFinder;
import dev.friendai.features.mining.minecraft.task.AssignedFellTask;
import dev.friendai.features.mining.minecraft.task.FellTreeSearchTask;
import dev.friendai.features.mining.minecraft.task.FellTreeTask;
import dev.friendai.features.mining.minecraft.task.FellTreesTask;
import dev.friendai.features.mining.minecraft.task.MineBlockAtTask;
import dev.friendai.features.mining.minecraft.task.MineBlocksCheckpoints;
import dev.friendai.features.mining.minecraft.task.MineBlocksTask;
import dev.friendai.features.mining.minecraft.task.TreeCheckpoints;
import dev.friendai.features.places.minecraft.PlaceService;
import dev.friendai.perception.resource.ResourceCandidates;
import dev.friendai.server.execution.tools.FeatureToolContributor;
import dev.friendai.server.execution.tools.FeatureToolRegistry;
import dev.friendai.server.execution.tools.TaskToolDefinition;
import dev.friendai.task.BlockSearchTaskFactory;
import dev.friendai.task.Task;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.block.BlockMatcher;
import dev.friendai.world.targeting.NearResolver;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.IntSupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;

/** Getting resources: mining blocks and picking up what is lying around. */
public final class GatheringTools implements FeatureToolContributor {
    private final IntSupplier mineRadius;
    private final IntSupplier treeRadius;
    private final BooleanSupplier mineCollectDrops;
    private final BooleanSupplier fellCollectDrops;
    private final Function<CompanionEntity, ResourceCandidates> resourceCandidates;
    private final PlaceService places;
    private final BlockSearchTaskFactory blockSearch;

    public GatheringTools(IntSupplier mineRadius, IntSupplier treeRadius) {
        this(mineRadius, treeRadius, () -> true, () -> true);
    }

    public GatheringTools(
            IntSupplier mineRadius,
            IntSupplier treeRadius,
            BooleanSupplier mineCollectDrops,
            BooleanSupplier fellCollectDrops) {
        this(mineRadius, treeRadius, mineCollectDrops, fellCollectDrops, (ResourceCandidates) null);
    }

    public GatheringTools(
            IntSupplier mineRadius,
            IntSupplier treeRadius,
            BooleanSupplier mineCollectDrops,
            BooleanSupplier fellCollectDrops,
            ResourceCandidates resourceCandidates) {
        this(mineRadius, treeRadius, mineCollectDrops, fellCollectDrops, ignored -> resourceCandidates);
    }

    public GatheringTools(
            IntSupplier mineRadius,
            IntSupplier treeRadius,
            BooleanSupplier mineCollectDrops,
            BooleanSupplier fellCollectDrops,
            Function<CompanionEntity, ResourceCandidates> resourceCandidates) {
        this(
                mineRadius,
                treeRadius,
                mineCollectDrops,
                fellCollectDrops,
                resourceCandidates,
                PlaceService.unavailable());
    }

    public GatheringTools(
            IntSupplier mineRadius,
            IntSupplier treeRadius,
            BooleanSupplier mineCollectDrops,
            BooleanSupplier fellCollectDrops,
            Function<CompanionEntity, ResourceCandidates> resourceCandidates,
            PlaceService places) {
        this(
                mineRadius,
                treeRadius,
                mineCollectDrops,
                fellCollectDrops,
                resourceCandidates,
                places,
                BlockSearchTaskFactory.NONE);
    }

    public GatheringTools(
            IntSupplier mineRadius,
            IntSupplier treeRadius,
            BooleanSupplier mineCollectDrops,
            BooleanSupplier fellCollectDrops,
            Function<CompanionEntity, ResourceCandidates> resourceCandidates,
            PlaceService places,
            BlockSearchTaskFactory blockSearch) {
        this.mineRadius = mineRadius;
        this.treeRadius = treeRadius;
        this.mineCollectDrops = mineCollectDrops;
        this.fellCollectDrops = fellCollectDrops;
        this.resourceCandidates = resourceCandidates;
        this.places = java.util.Objects.requireNonNull(places);
        this.blockSearch = java.util.Objects.requireNonNull(blockSearch);
    }

    @Override
    public void register(FeatureToolRegistry registry) {
        var fellSchema = SchemaBuilder.object()
                .string(
                        "type",
                        "Log block id like minecraft:oak_log, or a tag like #minecraft:logs. "
                                + "Naming one block id also allows felling a log structure of that wood")
                .string(
                        "near",
                        "Fell a tree around yourself (default), the speaker (me), or a remembered "
                                + "place (place:<name>)")
                .integer("x", "Block x coordinate to search around instead of near", -30000000, 30000000)
                .integer("y", "Block y coordinate to search around instead of near", -64, 320)
                .integer("z", "Block z coordinate to search around instead of near", -30000000, 30000000)
                .integer("radius", "Search radius in blocks", 4, 64)
                .integer(
                        "limit",
                        "Ignored: a tree is always felled whole, never leaving the upper trunk standing. "
                                + "Accepted for older plans",
                        1,
                        256)
                .bool("collect", "Whether to pick up the drops afterwards; default follows the server setting")
                .bool(
                        "structures",
                        "When a block id is named, also fell a log structure of that wood; a tag or no type never "
                                + "touches a building")
                .object("target", "A reserved tree to fell exactly, never a replacement", targetSchema())
                .build();
        String fellDescription = "Fell one whole tree: climb beside the trunk once and cut from the crown down, so "
                + "the logs and drops fall to the foot where they are collected. Picks the nearest real tree "
                + "(leaves, or the leftovers of one) around yourself; if no tree is in view it looks "
                + "around for a bounded time and starts when one is seen. A log structure such as a cabin is never "
                + "felled unless its block id is named. Use find_trees when the choice matters.";
        registry.registerTask(task(
                        "fell_tree",
                        fellDescription,
                        fellSchema,
                        (c, a) -> createFellTask(c, new Caller(null, "", AccessLevel.TRUSTED), a),
                        (c, caller, a) -> createFellTask(c, caller, a),
                        TaskToolDefinition.QueueTraits.DEFAULT)
                // A felling re-finds the same trunk and skips logs already gone, so a restart cannot fell twice.
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.REPEATABLE)
                .withCheckpoint("fell_tree", TreeCheckpoints::fell));
        registry.registerTask(task(
                        "fell_trees",
                        "Clear all eligible standing trees inside an inclusive box or radius from one queued job, using "
                                + "the normal felling, protection, drop and checkpoint path. Protected blocks, out-of-area "
                                + "trees and unloaded cells are left intact and reported.",
                        ToolContract.targetSchema(ToolContract.boxSchema(SchemaBuilder.object()))
                                .string("type", "Optional log block id or #tag (default #minecraft:logs)")
                                .integer("radius", "When box is absent: radius around the target", 1, 64)
                                .bool("collect", "Pick up the drops afterwards; default follows the server setting")
                                .integer(
                                        "limit",
                                        "Ignored: every tree is felled whole. Accepted for older plans",
                                        1,
                                        256)
                                .build(),
                        (c, a) -> createFellTreesTask(c, a),
                        (c, caller, a) -> createFellTreesTask(c, a),
                        TaskToolDefinition.QueueTraits.DEFAULT)
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.REPEATABLE));
        JsonObject excludeItem = new JsonObject();
        excludeItem.addProperty("type", "string");
        registry.registerTask(task(
                        "mine_blocks",
                        "Mine N blocks of the given block id or #tag near the companion and collect the drops. "
                                + "When the target has not been observed or remembered nearby, one bounded search runs first "
                                + "and may walk away from the start to find it; pass explore:false to skip it. A call that "
                                + "names a place, me or coordinates never searches away from that origin. "
                                + "One call mines up to 1024 blocks; give count for the whole batch; for a larger region use excavate. "
                                + "When the player gave no number (a plural: \"pick the flowers\", \"clear this sand away\", "
                                + "\"take the bushes\"), they mean all of them here: pass all_nearby:true with count 64, "
                                + "never count 1. "
                                + "For a standing tree use fell_tree: it climbs once and cuts the whole tree, while this tool "
                                + "would mine one log at a time. "
                                + "Stone and ores need a pickaxe of sufficient tier; without one the task refuses "
                                + "instead of destroying the block. near: me searches around the speaker; place:<name> "
                                + "around a remembered place. For one block the owner pointed at, use mine_block_at: it mines "
                                + "that block and continues into its connected vein.",
                        SchemaBuilder.object()
                                .string("block", "Block id like minecraft:oak_log, or a tag like #minecraft:logs")
                                .integer(
                                        "count",
                                        "How many blocks to mine, up to 1024; with all_nearby it is only a cap",
                                        1,
                                        4096)
                                .bool(
                                        "all_nearby",
                                        "Mine every matching block in view within the radius, then stop and succeed; it "
                                                + "never goes searching once it has mined one. Use it when the player "
                                                + "named no number")
                                .integer("radius", "How far around the search origin to look, in blocks", 4, 64)
                                .array("exclude", "Block ids or #tags to skip even when they match", excludeItem, 0, 8)
                                .string(
                                        "near",
                                        "Search around yourself (self, default), the speaker (me), or a "
                                                + "remembered place (place:<name>)")
                                .integer(
                                        "x", "Block x coordinate to search around instead of near", -30000000, 30000000)
                                .integer("y", "Block y coordinate to search around instead of near", -64, 320)
                                .integer(
                                        "z", "Block z coordinate to search around instead of near", -30000000, 30000000)
                                .bool(
                                        "collect",
                                        "Whether to pick up the drops afterwards; default follows the server setting")
                                .bool(
                                        "placed",
                                        "Mine only blocks you placed yourself that are still in the world; "
                                                + "never an unplaced neighbour")
                                .string(
                                        "until_item",
                                        "Stop once this many of this item have been taken, e.g. minecraft:raw_iron")
                                .integer("until_count", "How many of until_item to take before stopping", 1, 4096)
                                .bool(
                                        "require_tool",
                                        "Do not break a block that needs a harvest tool unless the companion carries one")
                                .bool(
                                        "explore",
                                        "Run one bounded search for an unseen target before giving up; default true. A call "
                                                + "that names a place, me or coordinates never searches away from that origin")
                                .required("block", "count")
                                .build(),
                        (c, a) -> createMineTask(c, new Caller(null, "", AccessLevel.TRUSTED), a),
                        (c, caller, a) -> createMineTask(c, caller, a),
                        new TaskToolDefinition.QueueTraits(false, "count"))
                // Blocks may already be broken and drops taken before the save, so a reload asks the owner.
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.NEEDS_PROGRESS)
                .withCheckpoint("mine_blocks", MineBlocksCheckpoints::mine));
        registry.registerTask(task(
                        "mine_block_at",
                        "Mine the block at the given coordinates and collect the drops. When the block is an ore or a log it "
                                + "continues into the whole connected vein of the same block (by default up to 32 blocks) and reports how "
                                + "many it mined and what it took. Use mine_blocks instead to collect a number of blocks of a "
                                + "kind found around you. For an order that means a block the player pointed at, pass expect: its "
                                + "block id, so a block that changed since the order is refused instead of mined.",
                        SchemaBuilder.object()
                                .integer("x", "Block X coordinate", -30000000, 30000000)
                                .integer("y", "Block Y coordinate", -64, 320)
                                .integer("z", "Block Z coordinate", -30000000, 30000000)
                                .bool("vein", "Continue into the connected ore or log vein (default true)")
                                .integer(
                                        "vein_limit",
                                        "How many vein blocks to mine at most, the pointed one included",
                                        1,
                                        64)
                                .bool(
                                        "collect",
                                        "Whether to pick up the drops afterwards; default follows the server setting")
                                .string(
                                        "expect",
                                        "The block id the order meant, such as minecraft:oak_log; the job refuses when the "
                                                + "block there is no longer that id")
                                .string(
                                        "dimension",
                                        "Dimension id of the order; leave unset to mine in the companion's current dimension")
                                .required("x", "y", "z")
                                .build(),
                        (c, a) -> createMineBlockAt(c, a),
                        null,
                        TaskToolDefinition.QueueTraits.DEFAULT)
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.NEEDS_PROGRESS));
    }

    private static TaskToolDefinition task(
            String name,
            String description,
            JsonObject schema,
            TaskToolDefinition.Factory factory,
            TaskToolDefinition.CallerFactory callerFactory,
            TaskToolDefinition.QueueTraits queueTraits) {
        return new TaskToolDefinition(
                name,
                description,
                schema,
                factory,
                callerFactory,
                true,
                AccessLevel.TRUSTED,
                queueTraits,
                true,
                true,
                metadata(name));
    }

    private MineBlocksTask createMineTask(CompanionEntity c, Caller caller, JsonObject a) {
        rejectUnknown(
                a,
                "block",
                "count",
                "radius",
                "exclude",
                "near",
                "x",
                "y",
                "z",
                "collect",
                "placed",
                "until_item",
                "until_count",
                "require_tool",
                "explore",
                "all_nearby");
        boolean collect = boolArg(a, "collect", mineCollectDrops.getAsBoolean());
        String untilItem = stringOrNull(a, "until_item");
        boolean hasUntilCount = a.has("until_count") && !a.get("until_count").isJsonNull();
        if ((untilItem == null) == hasUntilCount) {
            throw new IllegalArgumentException(
                    "give both until_item and until_count, or neither; until_item counts taken items");
        }
        if (untilItem != null && !collect) {
            throw new IllegalArgumentException("until_item needs collect:true, because it counts items actually taken");
        }
        ItemMatcher untilMatcher = null;
        int untilCount = 0;
        if (untilItem != null) {
            untilMatcher = ItemMatcher.parse(untilItem)
                    .orElseThrow(() -> new IllegalArgumentException("unknown item: " + untilItem));
            untilCount = a.get("until_count").getAsInt();
        }
        BlockFilter matcher = parseBlockFilter(a.get("block").getAsString(), stringList(a, "exclude"));
        int count = a.get("count").getAsInt();
        if (count > 1024) {
            throw new IllegalArgumentException(
                    "mine_blocks mines at most 1024 blocks in one job; use excavate for a larger bounded region");
        }
        // An unnamed origin is the companion: null makes the task search around it with the mining radius, while a
        // named one (coordinates, a place or "me") is searched around that point instead.
        NearResolver.Origin origin = NearResolver.resolve(places, c, caller, a);
        boolean placed = a.has("placed")
                && !a.get("placed").isJsonNull()
                && a.get("placed").getAsBoolean();
        int radius = a.has("radius") ? a.get("radius").getAsInt() : mineRadius.getAsInt();
        boolean requireTool = boolArg(a, "require_tool", false);
        // A placed-only job must never go looking for an unplaced block, so it never explores.
        boolean explore = boolArg(a, "explore", true) && !placed;
        BlockPos searchFrom = searchOrigin(origin, c.blockPosition());
        MineBlocksTask task = new MineBlocksTask(
                matcher,
                count,
                radius,
                searchFrom,
                collect,
                placed,
                requireTool,
                untilMatcher,
                untilCount,
                blockSearch,
                explore,
                caller,
                // Only a named origin can produce the explicit-origin miss sentence, so only then does the kind matter.
                originIsPlace(origin, searchFrom));
        return boolArg(a, "all_nearby", false) ? task.allNearby() : task;
    }

    /**
     * The origin a mining job searches from, or null when the call did not name one. A named point where the
     * companion already stands is not an explicit origin for the job: searching from the companion is the same place,
     * so the one bounded search stays allowed. Package-private so a headless test can pin the rule.
     */
    static BlockPos searchOrigin(NearResolver.Origin origin, BlockPos companionPosition) {
        return origin.explicit() && !origin.pos().equals(companionPosition) ? origin.pos() : null;
    }

    /**
     * Whether the job's miss sentence may suggest {@code go_to_place}: only a remembered place, and only when the job
     * actually keeps that origin. A job without an explicit origin never renders that sentence, so a stale flag would
     * be invisible; package-private so a headless test can pin the rule.
     */
    static boolean originIsPlace(NearResolver.Origin origin, BlockPos searchFrom) {
        return searchFrom != null && origin.place();
    }

    /** The search composition this instance was built with; {@link BlockSearchTaskFactory#NONE} disables it. */
    BlockSearchTaskFactory blockSearchFactory() {
        return blockSearch;
    }

    private static FellTreesTask createFellTreesTask(CompanionEntity c, JsonObject a) {
        JsonObject normalized = ToolContract.normalizeTarget(a);
        ToolContract.Box box = ToolContract.parseBox(a);
        if (box == null) {
            BlockPos center = normalized.has("x") && normalized.has("y") && normalized.has("z")
                    ? new BlockPos(
                            normalized.get("x").getAsInt(),
                            normalized.get("y").getAsInt(),
                            normalized.get("z").getAsInt())
                    : c.blockPosition();
            int r = normalized.has("radius") ? normalized.get("radius").getAsInt() : 16;
            box = new ToolContract.Box(
                    center.getX() - r,
                    center.getY() - 8,
                    center.getZ() - r,
                    center.getX() + r,
                    center.getY() + 24,
                    center.getZ() + r);
        }
        BlockMatcher type = normalized.has("type") && !normalized.get("type").isJsonNull()
                ? BlockMatcher.parse(normalized.get("type").getAsString())
                        .orElseThrow(() -> new IllegalArgumentException("unknown block or tag: "
                                + normalized.get("type").getAsString()))
                : null;
        boolean collect =
                normalized.has("collect") && !normalized.get("collect").isJsonNull()
                        ? normalized.get("collect").getAsBoolean()
                        : true;
        int limit = normalized.has("limit") && !normalized.get("limit").isJsonNull()
                ? normalized.get("limit").getAsInt()
                : 0;
        return new FellTreesTask(box, type, collect, limit);
    }

    private Task createFellTask(CompanionEntity c, Caller caller, JsonObject a) {
        rejectUnknown(a, "type", "near", "x", "y", "z", "radius", "limit", "collect", "structures", "target");
        if (isAssignedFell(a)) {
            return createAssignedFellTask(c, a);
        }
        NearResolver.Origin resolvedOrigin = NearResolver.resolve(places, c, caller, a);
        BlockPos origin = resolvedOrigin.pos();
        int radius = a.has("radius") ? a.get("radius").getAsInt() : treeRadius.getAsInt();
        BlockMatcher matcher = a.has("type") && !a.get("type").isJsonNull()
                ? parseBlockMatcher(a.get("type").getAsString())
                : null;
        // A named block id is the player's explicit word and may be a log structure; a tag or no type must never
        // pick one. structures:false refuses a building even when its id was named.
        boolean namedId = matcher != null && !matcher.label().startsWith("#");
        boolean structures = boolArg(a, "structures", namedId);
        boolean treesOnly = !structures;
        ServerLevel level = (ServerLevel) c.level();
        // The sight cache is companion-centred, but a call may search around its speaker. Expand only
        // the evidence radius here; the exact requested radius is applied around origin below.
        int evidenceRadius = Math.min(128, c.blockPosition().distManhattan(origin) + radius);
        BlockMatcher logs = matcher != null
                ? matcher
                : BlockMatcher.parse("#minecraft:logs").orElseThrow();
        ResourceCandidates resources = resourceCandidates.apply(c);
        Map<BlockPos, String> observedIds =
                resources == null ? Map.of() : resources.recentOrRememberedBlockIds(c, evidenceRadius, 1024);
        var observed = observedIds.entrySet().stream()
                .filter(entry -> entry.getKey().distSqr(origin) <= (double) radius * radius)
                .filter(entry -> {
                    var id = net.minecraft.resources.Identifier.tryParse(entry.getValue());
                    return id != null
                            && net.minecraft.core.registries.BuiltInRegistries.BLOCK.containsKey(id)
                            && logs.test(net.minecraft.core.registries.BuiltInRegistries.BLOCK
                                    .getValue(id)
                                    .defaultBlockState());
                })
                .collect(java.util.stream.Collectors.toMap(
                        (java.util.Map.Entry<BlockPos, String> entry) -> entry.getKey(),
                        (java.util.Map.Entry<BlockPos, String> entry) -> entry.getValue()));
        var leavesMatcher = BlockMatcher.parse("#minecraft:leaves").orElseThrow();
        Set<BlockPos> observedLeaves =
                resources == null ? Set.of() : resources.recentOrRemembered(c, leavesMatcher, evidenceRadius, 1024);
        Set<BlockPos> leaves = observedLeaves.stream()
                .filter(pos -> pos.distSqr(origin) <= (double) radius * radius)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        int limit = a.has("limit") ? a.get("limit").getAsInt() : 0;
        boolean collect = a.has("collect") && !a.get("collect").isJsonNull()
                ? a.get("collect").getAsBoolean()
                : fellCollectDrops.getAsBoolean();
        List<TreeFinder.TreeInfo> all = TreeFinder.findObserved(level, origin, observed, leaves, 1 + 8, true);
        if (all.isEmpty() && resolvedOrigin.explicit() && searchOrigin(resolvedOrigin, c.blockPosition()) != null) {
            // The sight cache holds nothing here: check the loaded world once around the named point before calling
            // the tree gone. A tree in plain view at explicit coordinates must be felled, not refused as stale.
            all = TreeFinder.find(level, origin, radius, logs, 1 + 8, treesOnly);
        }
        List<TreeFinder.TreeInfo> found = all.stream()
                .filter(tree -> !treesOnly || tree.kind() != TreeFinder.Kind.LOG_STRUCTURE)
                .toList();
        if (found.isEmpty()) {
            if (treesOnly) {
                List<TreeFinder.TreeInfo> logStructures = all.stream()
                        .filter(tree -> tree.kind() == TreeFinder.Kind.LOG_STRUCTURE)
                        .toList();
                if (!logStructures.isEmpty()) {
                    TreeFinder.TreeInfo s = logStructures.get(0);
                    String where = origin.getX() + " " + origin.getY() + " " + origin.getZ();
                    throw new IllegalArgumentException("no tree within " + radius + " blocks of " + where
                            + "; the nearest " + s.type() + " is a log structure at "
                            + s.base().getX() + " "
                            + s.base().getY() + " " + s.base().getZ()
                            + "; use mine_blocks to take named blocks");
                }
            }
            // A targeted request at an explicit tree whose remembered block is gone must fail fast with a stale reason
            // instead of waiting out the search grace: the sibling already felled it, and the owner's order named that
            // tree, so a fresh search elsewhere would be a different job.
            if (resolvedOrigin.explicit() && searchOrigin(resolvedOrigin, c.blockPosition()) != null) {
                String where = origin.getX() + " " + origin.getY() + " " + origin.getZ();
                throw new IllegalArgumentException("the " + (logs.label().startsWith("#") ? "tree" : logs.label())
                        + " at " + where + " is gone; nothing matches it within " + radius
                        + " blocks. Search for another"
                        + " with search_resource or name a different tree.");
            }
            return new FellTreeSearchTask(matcher, origin, radius, limit, collect, treesOnly);
        }
        Set<BlockPos> claimed =
                c.ownerUuid() == null ? Set.of() : new dev.friendai.task.TaskContext(c, level).claimedBlockPositions(c);
        List<TreeFinder.TreeInfo> free = claimed.isEmpty()
                ? found
                : found.stream()
                        .filter(tree -> !FellTreeSearchTask.claimed(tree, claimed))
                        .toList();
        if (free.isEmpty()) {
            return new FellTreeSearchTask(matcher, origin, radius, limit, collect, treesOnly);
        }
        return new FellTreeTask(free.get(0), logs, limit, collect);
    }

    /**
     * Whether {@code args} names a reserved tree rather than letting the tool choose one. A team assignment uses this
     * branch; the owner's own {@code fell_tree} never sets {@code target} and keeps its search fallback.
     */
    public static boolean isAssignedFell(JsonObject args) {
        return args != null && args.has("target") && !args.get("target").isJsonNull();
    }

    /** The exact-target request one assignment sends: the reserved footprint and the wood it names, nothing else. */
    public static JsonObject assignedFellArgs(String dimension, BlockPos base, List<BlockPos> logs, String type) {
        JsonObject args = new JsonObject();
        if (type != null && !type.isBlank()) args.addProperty("type", type);
        JsonObject target = new JsonObject();
        target.addProperty("dimension", dimension == null ? "" : dimension);
        target.addProperty("base_x", base.getX());
        target.addProperty("base_y", base.getY());
        target.addProperty("base_z", base.getZ());
        var array = new com.google.gson.JsonArray();
        for (BlockPos log : logs) {
            JsonObject entry = new JsonObject();
            entry.addProperty("x", log.getX());
            entry.addProperty("y", log.getY());
            entry.addProperty("z", log.getZ());
            array.add(entry);
        }
        target.add("logs", array);
        args.add("target", target);
        return args;
    }

    /**
     * The exact-target mining request one crew assignment sends: one reserved block, its expected block id and
     * dimension, with vein expansion off so the reservation stays exact and the drop collection on.
     */
    public static JsonObject assignedMineArgs(String dimension, BlockPos pos, String blockId) {
        JsonObject args = new JsonObject();
        args.addProperty("x", pos.getX());
        args.addProperty("y", pos.getY());
        args.addProperty("z", pos.getZ());
        args.addProperty("vein", false);
        args.addProperty("collect", true);
        if (blockId != null && !blockId.isBlank()) args.addProperty("expect", blockId);
        args.addProperty("dimension", dimension == null ? "" : dimension);
        return args;
    }

    /**
     * The exact-target path a team assignment uses: the reserved base, logs and dimension are re-read from the world
     * and only a tree that still matches them by its log footprint is handed to the task. A reserved tree that is
     * gone from the world fails here instead of turning into a search or a neighbouring tree.
     */
    private Task createAssignedFellTask(CompanionEntity c, JsonObject a) {
        JsonObject target = a.getAsJsonObject("target");
        rejectUnknown(target, "dimension", "base_x", "base_y", "base_z", "logs");
        String dimension = target.has("dimension") ? target.get("dimension").getAsString() : "";
        ServerLevel level = (ServerLevel) c.level();
        String current = level.dimension().identifier().toString();
        if (!dimension.isBlank() && !current.equals(dimension.strip())) {
            throw new IllegalArgumentException("the reserved tree is in " + dimension + ", not " + current);
        }
        BlockPos base = new BlockPos(
                target.get("base_x").getAsInt(),
                target.get("base_y").getAsInt(),
                target.get("base_z").getAsInt());
        Set<BlockPos> reserved = new LinkedHashSet<>();
        for (var element : target.getAsJsonArray("logs")) {
            JsonObject log = element.getAsJsonObject();
            reserved.add(new BlockPos(
                    log.get("x").getAsInt(),
                    log.get("y").getAsInt(),
                    log.get("z").getAsInt()));
        }
        BlockMatcher matcher = a.has("type") && !a.get("type").isJsonNull()
                ? parseBlockMatcher(a.get("type").getAsString())
                : BlockMatcher.parse("#minecraft:logs").orElseThrow();
        List<BlockPos> standing = reserved.stream()
                .filter(level::hasChunkAt)
                .filter(pos -> matcher.test(level.getBlockState(pos)))
                .toList();
        if (standing.isEmpty()) {
            throw new IllegalArgumentException("the reserved tree at " + base.getX() + " " + base.getY() + " "
                    + base.getZ() + " is gone; no other tree is felled in its place");
        }
        if (!level.hasChunkAt(base) || !matcher.test(level.getBlockState(base))) {
            throw new IllegalArgumentException("the reserved tree at " + base.getX() + " " + base.getY() + " "
                    + base.getZ() + " is gone; no other tree is felled in its place");
        }
        int minY = standing.stream().mapToInt(BlockPos::getY).min().orElse(base.getY());
        int maxY = standing.stream().mapToInt(BlockPos::getY).max().orElse(base.getY());
        String type = net.minecraft.core.registries.BuiltInRegistries.BLOCK
                .getKey(level.getBlockState(base).getBlock())
                .getPath();
        boolean collect = a.has("collect") && !a.get("collect").isJsonNull()
                ? a.get("collect").getAsBoolean()
                : fellCollectDrops.getAsBoolean();
        TreeFinder.TreeInfo tree = new TreeFinder.TreeInfo(
                type,
                List.copyOf(standing),
                base,
                maxY - minY + 1,
                TreeFinder.Kind.STANDING_TREE,
                Vec3.atCenterOf(base).distanceTo(c.position()),
                "");
        return new AssignedFellTask(tree, matcher, current, collect);
    }

    private static JsonObject targetSchema() {
        JsonObject log = new JsonObject();
        log.addProperty("type", "object");
        JsonObject logProps = new JsonObject();
        for (String axis : List.of("x", "y", "z")) {
            JsonObject value = new JsonObject();
            value.addProperty("type", "integer");
            logProps.add(axis, value);
        }
        log.add("properties", logProps);
        JsonObject logs = new JsonObject();
        logs.addProperty("type", "array");
        logs.add("items", log);
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        JsonObject properties = new JsonObject();
        JsonObject dimension = new JsonObject();
        dimension.addProperty("type", "string");
        properties.add("dimension", dimension);
        for (String axis : List.of("base_x", "base_y", "base_z")) {
            JsonObject value = new JsonObject();
            value.addProperty("type", "integer");
            properties.add(axis, value);
        }
        properties.add("logs", logs);
        schema.add("properties", properties);
        return schema;
    }

    private MineBlockAtTask createMineBlockAt(CompanionEntity c, JsonObject args) {
        rejectUnknown(args, "x", "y", "z", "vein", "vein_limit", "collect", "expect", "dimension");
        int x = args.get("x").getAsInt();
        int y = args.get("y").getAsInt();
        int z = args.get("z").getAsInt();
        String expected = expect(args);
        if (y < c.level().getMinY() || y > c.level().getMaxY()) {
            throw new IllegalArgumentException("y is outside the world ("
                    + c.level().getMinY() + ".." + c.level().getMaxY() + ")");
        }
        if (!c.level().hasChunkAt(x, z)) {
            throw new IllegalArgumentException("the chunk at " + x + " " + z + " is not loaded");
        }
        return new MineBlockAtTask(
                new BlockPos(x, y, z),
                boolArg(args, "vein", true),
                intArg(args, "vein_limit", 32),
                boolArg(args, "collect", mineCollectDrops.getAsBoolean()),
                expected,
                stringOrNull(args, "dimension") != null
                        ? stringOrNull(args, "dimension")
                        : c.level().dimension().identifier().toString());
    }

    /** The block id the order meant, normalized to a full id; null when the caller gave only coordinates. */
    private static String expect(JsonObject args) {
        String raw = stringOrNull(args, "expect");
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String full = raw.contains(":") ? raw.strip() : "minecraft:" + raw.strip();
        Identifier id = Identifier.tryParse(full);
        if (id == null) {
            throw new IllegalArgumentException("expect is not a block id: " + raw);
        }
        return id.toString();
    }

    private static BlockMatcher parseBlockMatcher(String value) {
        return BlockMatcher.parseTarget(value)
                .orElseThrow(() -> new IllegalArgumentException("unknown block or tag: " + value));
    }

    private static BlockFilter parseBlockFilter(String value, List<String> excludes) {
        return BlockFilter.parse(value, excludes)
                .orElseThrow(() -> new IllegalArgumentException(
                        excludes.isEmpty()
                                ? "unknown block or tag: " + value
                                : "unknown block, tag or exclude: " + value + " " + excludes));
    }

    private static void rejectUnknown(JsonObject args, String... accepted) {
        Set<String> allowed = Set.of(accepted);
        for (String key : args.keySet()) {
            if (!allowed.contains(key)) {
                throw new IllegalArgumentException(
                        "unknown argument '" + key + "'; accepted: " + String.join(", ", accepted));
            }
        }
    }

    private static boolean boolArg(JsonObject args, String name, boolean fallback) {
        return args.has(name) && !args.get(name).isJsonNull() ? args.get(name).getAsBoolean() : fallback;
    }

    private static int intArg(JsonObject args, String name, int fallback) {
        return args.has(name) && !args.get(name).isJsonNull() ? args.get(name).getAsInt() : fallback;
    }

    private static String stringOrNull(JsonObject args, String name) {
        return args.has(name) && !args.get(name).isJsonNull() ? args.get(name).getAsString() : null;
    }

    private static List<String> stringList(JsonObject args, String name) {
        if (!args.has(name) || args.get(name).isJsonNull()) {
            return List.of();
        }
        JsonArray array = args.getAsJsonArray(name);
        List<String> values = new ArrayList<>(array.size());
        for (var element : array) {
            if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException(name + " must contain block ids or #tags");
            }
            values.add(element.getAsString());
        }
        return values;
    }

    private static ToolMeta metadata(String name) {
        String hint = switch (name) {
            case "fell_tree" ->
                "- To chop a tree, call find_trees when the kind or the exact tree is unclear, then fell_tree. It climbs the trunk once and cuts the whole tree from the crown down, so no upper trunk with leaves is left standing and the logs fall to the foot; a limit from an older plan is ignored. Pass collect:false only when speed matters more than the drops.\n"
                        + "- A named block id may also match a log building; pass structures:false to refuse one. A tag or no type never touches a building.\n"
                        + "- Chopping, mining and a tree search start around you: near is not needed when nobody is named. near \"me\" is only the player's own position. When the player points at a tree or a block, pass the coordinates they mean, not a moved search origin.";
            case "fell_trees" ->
                "- Use fell_trees to clear several trees inside a named box or radius in one queued job; protected blocks and out-of-area trees stay intact.";
            case "mine_blocks" ->
                "- Use mine_blocks for a kind of block (ore, stone, a named log type); use fell_tree when the player asks for a tree.\n"
                        + "- When the player names no number (\"pick the flowers\", \"clear this sand away\", \"take the bushes\"), they mean all of them here: call mine_blocks with all_nearby:true and count 64, never count 1.\n"
                        + "- After placing blocks, mine_blocks with placed:true takes back only those blocks; it never touches an unplaced neighbour.\n"
                        + "- radius widens or narrows this call. exclude skips ids or tags. until_item/until_count stop once that many items were actually taken, e.g. until_item \"minecraft:raw_iron\" with until_count 16. require_tool:true refuses a block that needs a tool the companion does not carry.";
            case "mine_block_at" ->
                "- Use mine_block_at when the owner points at one block: it mines that block and continues into its connected vein, then says how many it mined and what it took. Use mine_blocks to collect a number of blocks of a kind found around you; use fell_tree for a whole tree.\n"
                        + "- For \"this block\", \"that one\" or any order about what the player pointed at, copy the block id from the speaker's \"when they spoke\" line into expect and use its coordinates: a block that changed since they spoke is then refused instead of mined.\n"
                        + "- vein:false mines only the pointed block; vein_limit caps the vein. collect:false skips the drop sweep when speed matters.";
            default -> throw new IllegalArgumentException("unknown gathering tool: " + name);
        };
        return new ToolMeta(name, ToolGroup.GATHERING, false, hint, List.of(), Cost.HIGH);
    }
}
