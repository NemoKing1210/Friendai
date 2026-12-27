package dev.friendai.features.mining.minecraft.tool;

import com.google.gson.JsonObject;
import dev.friendai.agent.tools.Cost;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.agent.tools.ToolMeta;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.SchemaBuilder;
import dev.friendai.execution.tool.Tool;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.inventory.minecraft.tool.ToolContract;
import dev.friendai.features.mining.MiningEntry;
import dev.friendai.features.mining.minecraft.mining.ExcavationGuard;
import dev.friendai.features.mining.minecraft.mining.TreeFinder;
import dev.friendai.features.mining.tree.TreeSummary;
import dev.friendai.features.mining.tree.TreeText;
import dev.friendai.features.places.minecraft.PlaceService;
import dev.friendai.foundation.spatial.CellView;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.perception.resource.FocusedLook;
import dev.friendai.perception.resource.ResourceCandidates;
import dev.friendai.server.execution.tools.FeatureToolContributor;
import dev.friendai.server.execution.tools.FeatureToolRegistry;
import dev.friendai.task.TaskContext;
import dev.friendai.world.block.BlockMatcher;
import dev.friendai.world.block.MiningRefusal;
import dev.friendai.world.block.MiningToolView;
import dev.friendai.world.targeting.NearResolver;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.IntSupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** Queries over directly observed, remembered and visible blocks. */
public final class BlockInfoTools implements FeatureToolContributor {
    private static final double SPEAKER_VIEW_RANGE = 32.0;
    private static final double LOOK_RANGE = 64.0;
    /** How far an empty find_blocks answer still looks for the nearest known block to name. */
    private static final int FARTHEST_HINT = 32;

    private final IntSupplier mineRadius;
    private final IntSupplier treeRadius;
    private final Function<CompanionEntity, ResourceCandidates> resourceCandidates;
    private final PlaceService places;

    public BlockInfoTools(
            IntSupplier mineRadius,
            IntSupplier treeRadius,
            Function<CompanionEntity, ResourceCandidates> resourceCandidates) {
        this(mineRadius, treeRadius, resourceCandidates, PlaceService.unavailable());
    }

    public BlockInfoTools(
            IntSupplier mineRadius,
            IntSupplier treeRadius,
            Function<CompanionEntity, ResourceCandidates> resourceCandidates,
            PlaceService places) {
        this.mineRadius = Objects.requireNonNull(mineRadius);
        this.treeRadius = Objects.requireNonNull(treeRadius);
        this.resourceCandidates = resourceCandidates;
        this.places = Objects.requireNonNull(places);
    }

    @Override
    public void register(FeatureToolRegistry registry) {
        registry.registerTool(
                callerTool(
                        "find_trees",
                        "List trees recently seen or remembered with their kind, height, log count, distance and direction; "
                                + "a remembered tree is not guaranteed to still be there. A log structure has no leaves and "
                                + "is not felled automatically. Use it before selecting a wood species the player did not name; "
                                + "choose the nearest reported log type, then use it to choose a tree before fell_tree.",
                        ToolContract.targetSchema(SchemaBuilder.object())
                                .string("type", "Log block id like minecraft:oak_log, or a tag like #minecraft:logs")
                                .integer("radius", "Search radius in blocks", 4, 64)
                                .integer("limit", "How many trees to list per page", 1, 64)
                                .integer("offset", "Skip this many nearest trees (pagination)", 0, 1024)
                                .build(),
                        AccessLevel.TRUSTED,
                        (companion, caller, args) -> findTrees(companion, caller, args)),
                metadata("find_trees"));
        registry.registerTool(
                callerTool(
                        "find_blocks",
                        "List directly observed or remembered blocks of a given id or #tag with coordinates. Each entry "
                                + "says whether it is observed now or remembered and how old the sighting is, whether "
                                + "its chunk is loaded, and whether a stance could start it today. Results are "
                                + "observations, not a survey of unseen terrain.",
                        ToolContract.targetSchema(ToolContract.boxSchema(SchemaBuilder.object()))
                                .string("block", "Block id like minecraft:iron_ore, or a tag like #minecraft:logs")
                                .array(
                                        "blocks",
                                        "Several block ids or #tags to list together (up to 8)",
                                        blockIdSchema(),
                                        1,
                                        8)
                                .integer("radius", "Search radius around the target in blocks", 1, 128)
                                .integer("limit", "How many blocks to list per page", 1, 64)
                                .integer("offset", "Skip this many nearest matches (pagination)", 0, 4096)
                                .build(),
                        AccessLevel.TRUSTED,
                        (companion, caller, args) -> findBlocks(companion, caller, args)),
                metadata("find_blocks"));
        registry.registerTool(
                callerTool(
                        "describe_block",
                        "Facts about a block: id, hardness, whether it can be dug by hand or needs a proper tool "
                                + "(and whether you have one), plus the light level there. Omit x, y and z to describe the "
                                + "block the speaker is looking at. A block you have never seen returns unknown.",
                        SchemaBuilder.object()
                                .integer("x", "Block x coordinate", -30000000, 30000000)
                                .integer("y", "Block y coordinate", -64, 320)
                                .integer("z", "Block z coordinate", -30000000, 30000000)
                                .build(),
                        AccessLevel.TRUSTED,
                        (companion, caller, args) -> describeBlock(companion, caller, args)),
                metadata("describe_block"));
    }

    private ToolResult findTrees(CompanionEntity companion, Caller caller, JsonObject args) {
        args = ToolContract.normalizeTarget(args);
        ResourceCandidates resources = resourceCandidates == null ? null : resourceCandidates.apply(companion);
        BlockPos origin = NearResolver.resolve(places, companion, caller, args).pos();
        ToolContract.Box box = ToolContract.parseBox(args);
        BlockMatcher matcher = args.has("type") && !args.get("type").isJsonNull()
                ? parseBlockMatcher(args.get("type").getAsString())
                : null;
        int radius = args.has("radius") ? args.get("radius").getAsInt() : treeRadius.getAsInt();
        int limit = args.has("limit") ? args.get("limit").getAsInt() : 5;
        int offset = args.has("offset") ? args.get("offset").getAsInt() : 0;
        // Observations are stored relative to the companion, while this query may be centred on the
        // speaking player. Expand only the evidence lookup; TreeFinder still applies the requested
        // radius around origin, and this does not inspect the world for unseen blocks.
        int evidenceRadius = Math.min(128, companion.blockPosition().distManhattan(origin) + radius);
        BlockMatcher logs = matcher == null ? parseBlockMatcher("#minecraft:logs") : matcher;
        Map<BlockPos, String> observedIds = resources == null
                ? Map.of()
                : resources.recentOrRememberedBlockIds(companion, evidenceRadius, 1024).entrySet().stream()
                        .filter(entry -> entry.getKey().distSqr(origin) <= (double) radius * radius)
                        .filter(entry -> box == null
                                || box.contains(
                                        entry.getKey().getX(),
                                        entry.getKey().getY(),
                                        entry.getKey().getZ()))
                        .filter(entry -> {
                            Identifier id = Identifier.tryParse(entry.getValue());
                            return id != null
                                    && BuiltInRegistries.BLOCK.containsKey(id)
                                    && logs.test(
                                            BuiltInRegistries.BLOCK.getValue(id).defaultBlockState());
                        })
                        .collect(java.util.stream.Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        BlockMatcher leavesMatcher = parseBlockMatcher("#minecraft:leaves");
        Set<BlockPos> leaves = resources == null
                ? Set.of()
                : resources.recentOrRemembered(companion, leavesMatcher, evidenceRadius, 1024).stream()
                        .filter(pos -> pos.distSqr(origin) <= (double) radius * radius)
                        .filter(pos -> box == null || box.contains(pos.getX(), pos.getY(), pos.getZ()))
                        .collect(java.util.stream.Collectors.toUnmodifiableSet());
        List<TreeFinder.TreeInfo> found = TreeFinder.findObserved(
                (ServerLevel) companion.level(), origin, observedIds, leaves, TreeFinder.MAX_SCANNED_LOGS);
        List<TreeSummary> trees = found.stream()
                .filter(tree -> tree.kind() != TreeFinder.Kind.LOG_STRUCTURE)
                .skip(offset)
                .limit(limit)
                .map(TreeFinder.TreeInfo::summary)
                .toList();
        List<TreeSummary> structures = found.stream()
                .filter(tree -> tree.kind() == TreeFinder.Kind.LOG_STRUCTURE)
                .skip(offset)
                .limit(limit)
                .map(TreeFinder.TreeInfo::summary)
                .toList();
        return ToolResult.ok(TreeText.toolListing(trees, structures, radius, "recently seen or remembered"));
    }

    private ToolResult findBlocks(CompanionEntity companion, Caller caller, JsonObject args) {
        args = ToolContract.normalizeTarget(args);
        ResourceCandidates resources = resourceCandidates == null ? null : resourceCandidates.apply(companion);
        BlockPos origin = NearResolver.resolve(places, companion, caller, args).pos();
        ToolContract.Box box = ToolContract.parseBox(args);
        List<String> labels = new java.util.ArrayList<>();
        if (args.has("block") && !args.get("block").isJsonNull()) {
            labels.add(args.get("block").getAsString());
        }
        if (args.has("blocks") && !args.get("blocks").isJsonNull()) {
            for (var entry : args.getAsJsonArray("blocks")) labels.add(entry.getAsString());
        }
        if (labels.isEmpty()) throw new IllegalArgumentException("give block or blocks");
        List<BlockMatcher> matchers = new java.util.ArrayList<>();
        for (String label : labels) matchers.add(parseBlockMatcher(label));
        BlockMatcher matcher = matchers.size() == 1 ? matchers.get(0) : null;
        String labelText = String.join(" or ", labels);
        int radius = args.has("radius") ? args.get("radius").getAsInt() : mineRadius.getAsInt();
        int limit = args.has("limit") ? args.get("limit").getAsInt() : 5;
        int offset = args.has("offset") ? args.get("offset").getAsInt() : 0;
        List<ResourceCandidates.KnownBlock> found = resources == null
                ? List.of()
                : findWithMatchers(resources, companion, matchers, origin, box, radius, offset + limit).stream()
                        .skip(offset)
                        .limit(limit)
                        .toList();
        boolean incompleteLook = false;
        if (found.isEmpty() && matcher != null && resources != null && companion.level() instanceof ServerLevel level) {
            FocusedLook.Result look = FocusedLook.lookFor(level, companion, resources, matcher::test, radius);
            incompleteLook = !look.complete();
            if (look.seen() > 0) found = resources.knownWithEvidence(companion, matcher, radius, limit);
        }
        if (found.isEmpty()) {
            // "Near us" is a player's word, not a radius: a block just past the asked radius is still the one they
            // mean, so name it instead of reporting that there is none.
            List<BlockPos> beyond = resources == null || radius >= FARTHEST_HINT || matcher == null
                    ? List.of()
                    : resources.knownOrVisible(companion, matcher, FARTHEST_HINT, 1);
            if (!beyond.isEmpty()) {
                BlockPos nearest = beyond.get(0);
                double distance = Math.sqrt(Vec3.atCenterOf(nearest).distanceToSqr(companion.position()));
                return ToolResult.ok("no " + labelText + " observed or remembered within " + radius
                        + " blocks, but the nearest "
                        + "observed or remembered one is at " + nearest.getX() + " " + nearest.getY() + " "
                        + nearest.getZ() + " (" + String.format(Locale.ROOT, "%.1f", distance)
                        + " blocks away); mine it or ask again with a larger radius"
                        + (incompleteLook ? "; the focused look was incomplete" : ""));
            }
            if (incompleteLook) {
                return ToolResult.ok("the focused look for " + labelText
                        + " was incomplete; no matching block has been observed yet. "
                        + "Use search_resource or look_around to continue looking");
            }
            return ToolResult.ok("no " + labelText + " observed or remembered within " + radius
                    + " blocks; use search_resource to search for it, or look_around for a visible exposure");
        }
        long observed = found.stream()
                .filter(block -> block.evidence() == ResourceCandidates.Evidence.OBSERVED)
                .count();
        StringBuilder text = new StringBuilder(found.size()
                + " "
                + labelText
                + " nearest first ("
                + observed
                + " observed, "
                + (found.size() - observed)
                + " remembered): ");
        TaskContext context = new TaskContext(companion, (ServerLevel) companion.level());
        // The same safety rule a path search will apply, probed without walking: a labelled entry is comparable with
        // what a mining task will actually find when it arrives.
        CellView view = ExcavationGuard.planningView(context, context.pathingConfig());
        for (int i = 0; i < found.size(); i++) {
            ResourceCandidates.KnownBlock block = found.get(i);
            BlockPos pos = block.pos();
            if (i > 0) {
                text.append(", ");
            }
            double distance = Math.sqrt(Vec3.atCenterOf(pos).distanceToSqr(companion.position()));
            text.append(pos.getX())
                    .append(' ')
                    .append(pos.getY())
                    .append(' ')
                    .append(pos.getZ())
                    .append(" (")
                    .append(String.format(Locale.ROOT, "%.1f", distance))
                    .append(" blocks, ")
                    .append(evidenceText(block));
            String readiness = readinessText(context, view, block);
            if (!readiness.isEmpty()) {
                text.append(", ").append(readiness);
            }
            text.append(')');
        }
        return ToolResult.ok(text.toString());
    }

    private static String evidenceText(ResourceCandidates.KnownBlock block) {
        String when = block.ageTicks() == 0 ? "now" : block.ageTicks() + " ticks ago";
        return block.evidence() == ResourceCandidates.Evidence.OBSERVED ? "observed " + when : "remembered " + when;
    }

    /** Whether a listed block can be started from a stance now, or why not. Empty only for a ready target. */
    private static String readinessText(TaskContext context, CellView view, ResourceCandidates.KnownBlock block) {
        if (!block.loaded()) {
            return "chunk not loaded";
        }
        BlockPos pos = block.pos();
        BlockState state = context.level().getBlockState(pos);
        if (state.isAir()) {
            return "no longer there";
        }
        MiningRefusal refusal = MiningRefusal.check(context, pos, false);
        if (refusal != null) {
            return "unmineable: " + refusal.cause();
        }
        MiningEntry.Verdict entry =
                MiningEntry.check(view, new Pos(pos.getX(), pos.getY(), pos.getZ()), Set.of(), false);
        return entry.ready() ? "stance ready" : entry.label();
    }

    private ToolResult describeBlock(CompanionEntity companion, Caller caller, JsonObject args) {
        ResourceCandidates resources = resourceCandidates == null ? null : resourceCandidates.apply(companion);
        Optional<BlockPos> asked = optionalPos(args);
        BlockPos pos = asked.orElse(null);
        if (pos == null) {
            pos = lookedAtBlock(companion, caller.uuid()).orElse(null);
        }
        if (pos == null) {
            return ToolResult.error("no block in view; pass x, y and z");
        }
        if (asked.isPresent() && (resources == null || !resources.currentlyVisible(companion, pos))) {
            Optional<String> remembered =
                    resources == null ? Optional.empty() : resources.rememberedBlockId(companion, pos);
            if (remembered.isEmpty()) {
                return ToolResult.ok("unknown at " + pos.getX() + " " + pos.getY() + " " + pos.getZ());
            }
            return ToolResult.ok("historically observed " + remembered.get() + " at " + pos.getX() + " " + pos.getY()
                    + " " + pos.getZ() + "; current contents are unknown until seen again");
        }
        ServerLevel level = (ServerLevel) companion.level();
        if (!level.hasChunkAt(pos)) {
            return ToolResult.error("that chunk is not loaded");
        }
        BlockState state = level.getBlockState(pos);
        String at = pos.getX() + " " + pos.getY() + " " + pos.getZ();
        int light = level.getMaxLocalRawBrightness(pos);
        if (state.isAir()) {
            return ToolResult.ok("air at " + at + "; light " + light);
        }
        String name = shortName(BuiltInRegistries.BLOCK.getKey(state.getBlock()));
        String mechanism = mechanismLine(state);
        float hardness = state.getDestroySpeed(level, pos);
        if (hardness < 0) {
            return ToolResult.ok(name + " at " + at + ": cannot be broken; light " + light);
        }
        String facts =
                name + " at " + at + (mechanism.isEmpty() ? "" : "; " + mechanism) + ": hardness " + number(hardness);
        if (!state.requiresCorrectToolForDrops()) {
            return ToolResult.ok(facts + ", can be dug by hand; light " + light);
        }
        String tool = MiningToolView.currentToolFor(companion, state).orElse(null);
        return ToolResult.ok(
                facts + ", needs a proper tool (you have " + (tool == null ? "none" : tool) + "); light " + light);
    }

    /**
     * The bounded visible state of a mechanism or crop, read from the live block. Only properties a player can see are
     * reported; a block that is not a mechanism yields "". A crop past its growing stage is reported as ripe so a
     * farm that behaves wrongly is diagnosable from the same answer as a powered repeater.
     */
    private static String mechanismLine(BlockState state) {
        int age = -1;
        boolean mature = false;
        if (state.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.AGE_7)) {
            age = state.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.AGE_7);
            mature = state.getBlock() instanceof net.minecraft.world.level.block.CropBlock crop && crop.isMaxAge(state);
        } else if (state.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.AGE_3)) {
            age = state.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.AGE_3);
            mature = state.getBlock() instanceof net.minecraft.world.level.block.SweetBerryBushBlock && age >= 2;
        } else if (state.getBlock() instanceof net.minecraft.world.level.block.NetherWartBlock) {
            age = state.getValue(net.minecraft.world.level.block.NetherWartBlock.AGE);
            mature = age >= 3;
        } else if (state.getBlock() instanceof net.minecraft.world.level.block.SweetBerryBushBlock) {
            age = state.getValue(net.minecraft.world.level.block.SweetBerryBushBlock.AGE);
            mature = age >= 2;
        }
        Boolean open = null;
        if (state.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.OPEN)) {
            open = state.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.OPEN);
        }
        Boolean powered = null;
        if (state.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.POWERED)) {
            powered = state.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.POWERED);
        } else if (state.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.LIT)) {
            powered = state.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.LIT);
        }
        int delay = -1;
        if (state.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.DELAY)) {
            delay = state.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.DELAY);
        }
        Boolean locked = null;
        if (state.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.LOCKED)) {
            locked = state.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.LOCKED);
        }
        Boolean enabled = null;
        if (state.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.ENABLED)) {
            enabled = state.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.ENABLED);
        }
        Boolean extended = null;
        if (state.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.EXTENDED)) {
            extended = state.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.EXTENDED);
        }
        return dev.friendai.world.block.MechanismState.describe(new dev.friendai.world.block.MechanismState.Facts(
                "", age, mature, open, powered, delay, locked, enabled, extended));
    }

    /**
     * The visible speaker's looked-at block. A caller-less run reads the owner's view; a named caller who is gone
     * yields nothing, so the tool asks for coordinates instead of answering with the owner's aim.
     */
    private static Optional<BlockPos> lookedAtBlock(CompanionEntity companion, java.util.UUID principal) {
        if (!(companion.level() instanceof ServerLevel level)) {
            return Optional.empty();
        }
        ServerPlayer speaker = principal == null
                ? companion.owner().orElse(null)
                : level.getServer().getPlayerList().getPlayer(principal);
        if (speaker == null
                || speaker.level() != level
                || companion.distanceTo(speaker) > SPEAKER_VIEW_RANGE
                || !companion.hasLineOfSight(speaker)) {
            return Optional.empty();
        }
        HitResult hit = speaker.pick(LOOK_RANGE, 1.0F, false);
        return hit instanceof BlockHitResult blockHit && hit.getType() == HitResult.Type.BLOCK
                ? Optional.of(blockHit.getBlockPos())
                : Optional.empty();
    }

    private static String number(float value) {
        return value == Math.rint(value) ? String.valueOf((int) value) : String.format(Locale.ROOT, "%.1f", value);
    }

    private static Optional<BlockPos> optionalPos(JsonObject args) {
        int present = 0;
        for (String name : new String[] {"x", "y", "z"}) {
            if (args.has(name) && !args.get(name).isJsonNull()) {
                present++;
            }
        }
        if (present == 0) {
            return Optional.empty();
        }
        if (present != 3) {
            throw new IllegalArgumentException("give all of x, y, z or none");
        }
        return Optional.of(new BlockPos(
                args.get("x").getAsInt(),
                args.get("y").getAsInt(),
                args.get("z").getAsInt()));
    }

    private static List<ResourceCandidates.KnownBlock> findWithMatchers(
            ResourceCandidates resources,
            CompanionEntity companion,
            List<BlockMatcher> matchers,
            BlockPos origin,
            ToolContract.Box box,
            int radius,
            int limit) {
        Map<BlockPos, ResourceCandidates.KnownBlock> merged = new java.util.LinkedHashMap<>();
        for (BlockMatcher matcher : matchers) {
            for (ResourceCandidates.KnownBlock block :
                    resources.knownWithEvidence(companion, matcher, origin, radius, limit)) {
                if (box != null
                        && !box.contains(
                                block.pos().getX(),
                                block.pos().getY(),
                                block.pos().getZ())) continue;
                merged.putIfAbsent(block.pos(), block);
            }
        }
        return merged.values().stream()
                .sorted(java.util.Comparator.comparingDouble(
                        block -> block.pos().distSqr(origin)))
                .limit(limit)
                .toList();
    }

    private static JsonObject blockIdSchema() {
        JsonObject item = new JsonObject();
        item.addProperty("type", "string");
        item.addProperty("description", "Block id or #tag");
        return item;
    }

    private static BlockMatcher parseBlockMatcher(String value) {
        return BlockMatcher.parse(value)
                .orElseThrow(() -> new IllegalArgumentException("unknown block or tag: " + value));
    }

    private static Tool<CompanionEntity> instantTool(
            String name, String description, JsonObject schema, Action action) {
        return new Tool<>() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public String description() {
                return description;
            }

            @Override
            public JsonObject schema() {
                return schema;
            }

            @Override
            public ToolResult execute(CompanionEntity companion, JsonObject args) {
                return action.run(companion, args);
            }
        };
    }

    private static Tool<CompanionEntity> callerTool(
            String name, String description, JsonObject schema, AccessLevel minAccess, CallerAction action) {
        return new Tool<>() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public String description() {
                return description;
            }

            @Override
            public JsonObject schema() {
                return schema;
            }

            @Override
            public AccessLevel minAccess() {
                return minAccess;
            }

            @Override
            public ToolResult execute(CompanionEntity companion, JsonObject args) {
                return action.run(companion, new Caller(null, "", minAccess), args);
            }

            @Override
            public ToolResult execute(CompanionEntity companion, Caller caller, JsonObject args) {
                return action.run(companion, caller, args);
            }
        };
    }

    private static ToolMeta metadata(String name) {
        return switch (name) {
            case "find_blocks" ->
                new ToolMeta(
                        name,
                        ToolGroup.INFO,
                        false,
                        "- Use find_blocks for a read-only question about what is already visible or remembered: it lists the nearest blocks of a kind with the freshness of the evidence and whether a stance can start them, and it never travels. Use search_resource when the material is not in sight and a trip is needed; use mine_blocks, excavate or obtain_item to take it.",
                        List.of(),
                        Cost.LOW);
            case "find_trees", "describe_block" -> new ToolMeta(name, ToolGroup.INFO, false, "", List.of(), Cost.LOW);
            default -> throw new IllegalArgumentException("unknown block information tool: " + name);
        };
    }

    private static String shortName(Identifier id) {
        return id.getNamespace().equals("minecraft") ? id.getPath() : id.toString();
    }

    @FunctionalInterface
    private interface Action {
        ToolResult run(CompanionEntity companion, JsonObject args);
    }

    @FunctionalInterface
    private interface CallerAction {
        ToolResult run(CompanionEntity companion, Caller caller, JsonObject args);
    }
}
