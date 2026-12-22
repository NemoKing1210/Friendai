package dev.friendai.server.construction;

import dev.friendai.FriendaiMod;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.features.construction.board.BuildSiteBoardState;
import dev.friendai.features.construction.minecraft.build.BlueprintStore;
import dev.friendai.features.construction.minecraft.build.BuildSiteBoard;
import dev.friendai.features.construction.minecraft.build.BuildSiteChest;
import dev.friendai.features.construction.minecraft.build.Materials;
import dev.friendai.features.construction.minecraft.build.Placement;
import dev.friendai.features.construction.minecraft.build.Site;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.server.runtime.ServerRuntime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.block.entity.SignTextSlot;
import net.minecraft.world.phys.BlockHitResult;

/**
 * Server-owned build site board and material chest. The board reuses the unfinished {@link BlueprintStore.InProgress}
 * record for its blueprint and rows, owns the owner-only pause/resume/cancel-confirm transitions and keeps one bounded
 * 27-slot vanilla chest beside the site that accepts only the item types the remaining build needs. When the build
 * finishes or is cancelled the chest is simply forgotten: whatever is left in it stays as an ordinary chest.
 */
public final class BuildSiteBoardService {
    /** One cancel request arms for this many server ticks before a second click is accepted. */
    public static final int CANCEL_CONFIRM_TICKS = BuildSiteBoardState.CANCEL_CONFIRM_TICKS;

    public enum CancelResult {
        ARMED,
        CANCELLED,
        REFUSED
    }

    private static final Map<MinecraftServer, Map<String, Tracked>> BOARDS = new WeakHashMap<>();

    private static final class Tracked {
        final ServerLevel level;
        final String buildId;
        final UUID owner;
        final String companion;
        final Pos origin;
        final String dimension;
        final BlockPos chestPos;
        final BlockPos boardPos;
        BuildSiteBoardState state = BuildSiteBoardState.idle();
        Set<Item> neededTypes = Set.of();
        List<Placement.PlacedSpec> foundation = List.of();
        BlueprintStore.InProgress record;
        long nextRefreshTick;
        String signSignature = "";

        Tracked(
                ServerLevel level,
                String buildId,
                UUID owner,
                String companion,
                Pos origin,
                String dimension,
                BlockPos chestPos,
                BlockPos boardPos) {
            this.level = level;
            this.buildId = buildId;
            this.owner = owner;
            this.companion = companion;
            this.origin = origin;
            this.dimension = dimension;
            this.chestPos = chestPos;
            this.boardPos = boardPos;
        }
    }

    private BuildSiteBoardService() {}

    /**
     * Finds or creates the board and site chest for one unfinished build the caller owns, placing both beside the
     * footprint. An absent, foreign or unowned record returns empty; the caller never sees another owner's board.
     */
    public static Optional<BuildSiteBoard> open(ServerLevel level, ServerPlayer player, String buildId) {
        BlueprintStore.InProgress record =
                BlueprintStore.forLevel(level).loadInProgress(buildId).orElse(null);
        if (record == null || !owned(record, player)) {
            return Optional.empty();
        }
        Tracked tracked = board(level, buildId);
        if (tracked == null) {
            tracked = deploy(level, player, record);
            if (tracked == null) {
                return Optional.empty();
            }
        }
        if (!owned(tracked, player)) {
            return Optional.empty();
        }
        return Optional.of(view(level, tracked, record));
    }

    /**
     * Deploys the board and site chest for a build record entering persistence, when its owner is online. Called by
     * the real build checkpoint path; a record whose owner is blank or offline stays without a board instead of
     * reserving world space for nobody. Safe to call on every checkpoint because the tracked map is checked first.
     */
    public static void ensure(ServerLevel level, BlueprintStore.InProgress record) {
        if (level == null
                || record == null
                || record.owner() == null
                || record.owner().isBlank()) return;
        if (board(level, record.id()) != null) return;
        UUID owner;
        try {
            owner = UUID.fromString(record.owner());
        } catch (IllegalArgumentException invalid) {
            return;
        }
        ServerPlayer player = level.getServer().getPlayerList().getPlayer(owner);
        if (player == null) return;
        deploy(level, player, record);
    }

    /** Removes a finished or cancelled build's board; the site chest is left as an ordinary leftover chest. */
    public static void retire(ServerLevel level, String buildId) {
        if (level == null || buildId == null) return;
        Tracked tracked = board(level, buildId);
        if (tracked == null) return;
        untrack(tracked, true);
        log(tracked, "retired");
    }

    /** The current board view for the owner, or empty when no active build board matches. */
    public static Optional<BuildSiteBoard> view(ServerLevel level, ServerPlayer player, String buildId) {
        Tracked tracked = board(level, buildId);
        if (tracked != null && owned(tracked, player) && tracked.record != null) {
            return Optional.of(view(level, tracked, tracked.record));
        }
        BlueprintStore.InProgress record =
                BlueprintStore.forLevel(level).loadInProgress(buildId).orElse(null);
        if (record == null || !owned(record, player)) {
            return Optional.empty();
        }
        if (tracked == null || !owned(tracked, player)) {
            return Optional.empty();
        }
        return Optional.of(view(level, tracked, record));
    }

    /** True only for the owner of an active site chest; unrelated chests stay ordinary world furniture. */
    public static boolean canOpenChest(ServerLevel level, ServerPlayer player, BlockPos pos) {
        Tracked tracked = chestAt(level, pos);
        return tracked == null || tracked.owner.equals(player.getUUID());
    }

    /** Owner-only board click: normal click toggles pause, sneak click arms or confirms a cancel. */
    public static InteractionResult interact(Player player, Level level, InteractionHand hand, BlockHitResult hit) {
        if (!(level instanceof ServerLevel serverLevel) || !(player instanceof ServerPlayer serverPlayer)) {
            return InteractionResult.PASS;
        }
        BlockPos pos = hit.getBlockPos();
        Tracked board = boardAt(serverLevel, pos);
        if (board != null) {
            if (!board.owner.equals(serverPlayer.getUUID()) || stale(serverLevel, board)) {
                return InteractionResult.FAIL;
            }
            if (serverPlayer.isShiftKeyDown()) {
                requestCancel(serverLevel, serverPlayer, board.buildId, serverLevel.getGameTime());
            } else {
                togglePause(serverLevel, serverPlayer, board.buildId);
            }
            return InteractionResult.SUCCESS;
        }
        Tracked chest = chestAt(serverLevel, pos);
        if (chest != null) {
            if (!chest.owner.equals(serverPlayer.getUUID()) || stale(serverLevel, chest)) {
                return InteractionResult.FAIL;
            }
            filterChest(serverLevel, chest);
        }
        return InteractionResult.PASS;
    }

    /** Pauses or resumes the build board and its companion; only the owner of an active board may change it. */
    public static boolean setPaused(ServerLevel level, ServerPlayer player, String buildId, boolean paused) {
        Tracked tracked = board(level, buildId);
        if (tracked == null || !owned(tracked, player) || stale(level, tracked)) {
            return false;
        }
        tracked.state =
                paused ? tracked.state.pause().state() : tracked.state.resume().state();
        CompanionEntity companion = companion(level, tracked);
        if (companion != null) {
            companion.executionCoordinator().setManualPause(paused);
        }
        if (tracked.record != null) refreshSign(level, tracked);
        log(tracked, paused ? "paused" : "resumed");
        return true;
    }

    public static boolean togglePause(ServerLevel level, ServerPlayer player, String buildId) {
        Tracked tracked = board(level, buildId);
        if (tracked == null || !owned(tracked, player) || stale(level, tracked)) {
            return false;
        }
        return setPaused(level, player, buildId, !tracked.state.paused());
    }

    /**
     * First request arms the cancel for {@link #CANCEL_CONFIRM_TICKS}; a second request inside the window stops the
     * active build, removes its resume record and forgets the site chest so its leftovers stay as an ordinary chest.
     */
    public static CancelResult requestCancel(ServerLevel level, ServerPlayer player, String buildId, long tick) {
        Tracked tracked = board(level, buildId);
        if (tracked == null || !owned(tracked, player) || stale(level, tracked)) {
            return CancelResult.REFUSED;
        }
        var transition = tracked.state.requestCancel(tick);
        tracked.state = transition.state();
        if (transition.action() == BuildSiteBoardState.Action.CANCEL_ARMED) {
            if (tracked.record != null) refreshSign(level, tracked);
            log(tracked, "cancel armed");
            return CancelResult.ARMED;
        }
        if (transition.action() != BuildSiteBoardState.Action.CANCELLED) {
            return CancelResult.REFUSED;
        }
        CompanionEntity companion = companion(level, tracked);
        if (companion != null) {
            // Cancel only this build's own activation and plan: a whole-queue stop from the board would throw away
            // unrelated owner work and skip the build's cleanup.
            companion.executionCoordinator().setManualPause(false);
            BlueprintStore.InProgress record = tracked.record;
            companion
                    .executionCoordinator()
                    .cancelBuild(buildId, job -> matchesPendingBuild(job, record), "cancelled from build site board");
        }
        BlueprintStore.forLevel(level).deleteInProgress(buildId);
        untrack(tracked, true);
        log(tracked, "cancelled");
        return CancelResult.CANCELLED;
    }

    /**
     * A queued or retrying build_structure job belongs to this board when its stable build id matches the record.
     * A job saved before ids were carried in the arguments falls back to its explicit origin; a job with coordinates
     * in another dimension never matches a record from this board's dimension.
     */
    private static boolean matchesPendingBuild(dev.friendai.execution.queue.Job job, BlueprintStore.InProgress record) {
        if (record == null || !"build_structure".equals(job.tool())) return false;
        var args = job.argsView();
        var id = dev.friendai.features.construction.minecraft.task.BuildTask.idFromArgs(args);
        if (id.isPresent()) {
            return id.get().equals(record.id());
        }
        if (!args.has("x") || !args.has("y") || !args.has("z")) return false;
        if (args.get("x").isJsonNull()
                || args.get("y").isJsonNull()
                || args.get("z").isJsonNull()) return false;
        if (args.has("dimension") && args.get("dimension").isJsonPrimitive()) {
            String dimension = args.get("dimension").getAsString();
            if (!dimension.equals(record.dimension())) return false;
        }
        return args.get("x").getAsInt() == record.origin().getX()
                && args.get("y").getAsInt() == record.origin().getY()
                && args.get("z").getAsInt() == record.origin().getZ();
    }

    /** Periodic server tick: filters active site chests, returns unneeded stacks and retires finished boards. */
    public static void tick(ServerRuntime runtime) {
        MinecraftServer server = runtime.server();
        if (server == null) return;
        Map<String, Tracked> boards = BOARDS.get(server);
        if (boards == null || boards.isEmpty()) return;
        List<Tracked> snapshot = new ArrayList<>(boards.values());
        for (Tracked tracked : snapshot) {
            if (tracked.level.getServer() != server) {
                boards.remove(tracked.buildId, tracked);
                continue;
            }
            long now = tracked.level.getGameTime();
            if (tracked.record == null || now >= tracked.nextRefreshTick) {
                BlueprintStore.InProgress loaded = BlueprintStore.forLevel(tracked.level)
                        .loadInProgress(tracked.buildId)
                        .orElse(null);
                if (loaded == null) {
                    untrack(tracked, true);
                    continue;
                }
                tracked.record = loaded;
                tracked.foundation = foundationFor(tracked.level, tracked, loaded);
                tracked.neededTypes = BuildSiteChest.neededTypes(loaded, tracked.foundation);
                tracked.nextRefreshTick = now + 100L;
                refreshSign(tracked.level, tracked);
            }
            if (!tracked.level.getBlockState(tracked.chestPos).is(Blocks.CHEST)) {
                untrack(tracked, true);
                continue;
            }
            filterChest(tracked.level, tracked);
        }
    }

    /**
     * The foundation fill cells the site needs, computed from the live ground the same way the build's site preflight
     * does, so the board and its chest count those materials instead of leaving them out.
     */
    private static List<Placement.PlacedSpec> foundationFor(
            ServerLevel level, Tracked tracked, BlueprintStore.InProgress record) {
        if (level == null || record == null) return List.of();
        CompanionEntity body = companion(level, tracked);
        if (body == null) return List.of();
        try {
            Placement.PlacedBlueprint placed = Placement.at(record.blueprint(), record.origin(), record.rotation());
            Site.Staged staged = new Site.Staged(level, placed, body, record.clearSite(), pos -> false);
            staged.step(Integer.MAX_VALUE);
            return staged.report().foundation();
        } catch (RuntimeException ignored) {
            return List.of();
        }
    }

    private static Tracked deploy(ServerLevel level, ServerPlayer player, BlueprintStore.InProgress record) {
        Set<BlockPos> footprint = new HashSet<>();
        for (Placement.PlacedSpec spec : Placement.at(record.blueprint(), record.origin(), record.rotation())
                .specs()) {
            footprint.add(spec.pos());
        }
        BlockPos chestPos = freeSpot(level, record.origin(), record.blueprint(), footprint, Set.of());
        if (chestPos == null) return null;
        level.setBlock(chestPos, Blocks.CHEST.defaultBlockState(), Block.UPDATE_ALL);
        BlockPos boardPos = freeSpot(level, record.origin(), record.blueprint(), footprint, Set.of(chestPos));
        if (boardPos == null) {
            level.removeBlock(chestPos, false);
            return null;
        }
        level.setBlock(boardPos, Blocks.OAK_SIGN.defaultBlockState(), Block.UPDATE_ALL);
        Tracked tracked = new Tracked(
                level,
                record.id(),
                player.getUUID(),
                record.companion(),
                new Pos(
                        record.origin().getX(),
                        record.origin().getY(),
                        record.origin().getZ()),
                level.dimension().identifier().toString(),
                chestPos,
                boardPos);
        tracked.record = record;
        tracked.foundation = foundationFor(level, tracked, record);
        tracked.neededTypes = BuildSiteChest.neededTypes(record, tracked.foundation);
        tracked.nextRefreshTick = level.getGameTime() + 100L;
        BOARDS.computeIfAbsent(level.getServer(), ignored -> new HashMap<>()).put(tracked.buildId, tracked);
        refreshSign(level, tracked);
        log(tracked, "opened");
        return tracked;
    }

    private static BuildSiteBoard view(ServerLevel level, Tracked tracked, BlueprintStore.InProgress record) {
        CompanionEntity companion = companion(level, tracked);
        Map<Item, Integer> carried = companion == null ? Map.of() : Materials.carried(companion);
        List<Placement.PlacedSpec> all = Placement.at(record.blueprint(), record.origin(), record.rotation())
                .specs();
        Set<BlockPos> remaining = new HashSet<>(record.remaining());
        List<Placement.PlacedSpec> scope = new ArrayList<>();
        for (Placement.PlacedSpec spec : all) {
            if (remaining.isEmpty() || remaining.contains(spec.pos())) scope.add(spec);
        }
        Map<Item, Integer> needed = Materials.needed(scope, tracked.foundation);
        ContainerLike chest = new ContainerLike(chestEntity(level, tracked.chestPos));
        List<BuildSiteChest.Row> rows = BuildSiteChest.rows(needed, carried, chest.container());
        BuildSiteBoard.Status status = tracked.state.paused()
                ? BuildSiteBoard.Status.PAUSED
                : tracked.state.cancelArmed(level.getGameTime())
                        ? BuildSiteBoard.Status.CANCEL_ARMED
                        : BuildSiteBoard.Status.RUNNING;
        return new BuildSiteBoard(
                tracked.buildId,
                record.blueprint().name(),
                tracked.origin,
                tracked.dimension,
                tracked.boardPos,
                tracked.chestPos,
                tracked.state,
                status,
                rows);
    }

    private static void filterChest(ServerLevel level, Tracked tracked) {
        ChestBlockEntity chest = chestEntity(level, tracked.chestPos);
        if (chest == null) return;
        List<ItemStack> overflow = new ArrayList<>();
        int removed = BuildSiteChest.filter(chest, tracked.neededTypes, overflow::add);
        if (removed == 0) return;
        for (ItemStack stack : overflow) {
            ServerPlayer owner = level.getServer().getPlayerList().getPlayer(tracked.owner);
            if (owner != null && owner.getInventory().add(stack)) continue;
            Block.popResource(level, tracked.chestPos, stack);
        }
        log(tracked, "filtered " + removed + " unneeded stack(s) out of the site chest");
        if (tracked.record != null) refreshSign(level, tracked);
    }

    /** Writes the current build status and top material rows onto the in-world board sign. */
    private static void refreshSign(ServerLevel level, Tracked tracked) {
        if (!(level.getBlockEntity(tracked.boardPos) instanceof SignBlockEntity sign)) return;
        BuildSiteBoard view = view(level, tracked, tracked.record);
        String signature = view.status() + "|" + view.rows();
        if (signature.equals(tracked.signSignature)) return;
        tracked.signSignature = signature;
        List<Component> lines = new ArrayList<>(4);
        lines.add(Component.literal(clip(view.blueprintName(), 15)));
        lines.add(Component.translatable(
                switch (view.status()) {
                    case RUNNING -> "friendai.build.board.running";
                    case PAUSED -> "friendai.build.board.paused";
                    case CANCEL_ARMED -> "friendai.build.board.cancel_armed";
                }));
        List<BuildSiteChest.Row> rows = view.rows();
        if (rows.isEmpty()) {
            lines.add(Component.translatable("friendai.build.board.ready"));
            lines.add(Component.empty());
        } else {
            lines.add(materialLine(rows.getFirst()));
            if (rows.size() > 1) {
                lines.add(materialLine(rows.get(1)));
            } else {
                lines.add(Component.empty());
            }
        }
        if (rows.size() > 2) {
            lines.set(3, Component.translatable("friendai.build.board.more", rows.size() - 2));
        }
        SignText text = new SignText(lines, lines, DyeColor.BLACK, false);
        sign.setText(text, SignTextSlot.FRONT);
        sign.setChanged();
    }

    private static Component materialLine(BuildSiteChest.Row row) {
        Identifier key = Identifier.tryParse(row.itemId());
        Item item = key == null ? null : BuiltInRegistries.ITEM.getOptional(key).orElse(null);
        Component name = item == null ? Component.literal(row.itemId()) : new ItemStack(item).getHoverName();
        return Component.translatable("friendai.build.board.material", name, row.needed(), row.carried(), row.stored());
    }

    private static String clip(String text, int max) {
        if (text == null) return "";
        return text.length() <= max ? text : text.substring(0, max);
    }

    private static BlockPos freeSpot(
            ServerLevel level,
            BlockPos origin,
            dev.friendai.features.construction.blueprint.Blueprint blueprint,
            Set<BlockPos> footprint,
            Set<BlockPos> avoid) {
        int minX = origin.getX() - 2;
        int maxX = origin.getX() + blueprint.width() + 1;
        int minZ = origin.getZ() - 2;
        int maxZ = origin.getZ() + blueprint.depth() + 1;
        List<BlockPos> candidates = new ArrayList<>();
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                for (int y = origin.getY(); y <= origin.getY() + 1; y++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (footprint.contains(pos) || avoid.contains(pos)) continue;
                    if (x > origin.getX() - 1
                            && x < origin.getX() + blueprint.width()
                            && z > origin.getZ() - 1
                            && z < origin.getZ() + blueprint.depth()) {
                        continue;
                    }
                    candidates.add(pos);
                }
            }
        }
        candidates.sort(Comparator.comparingDouble(pos -> pos.distSqr(origin)));
        for (BlockPos pos : candidates) {
            if (!level.hasChunkAt(pos)) continue;
            if (!level.getBlockState(pos).canBeReplaced()) continue;
            BlockPos below = pos.below();
            if (level.getBlockState(below).getCollisionShape(level, below).isEmpty()) continue;
            if (level.getBlockState(pos).getFluidState().isEmpty()) return pos;
        }
        return null;
    }

    private static ChestBlockEntity chestEntity(ServerLevel level, BlockPos pos) {
        return level.getBlockEntity(pos) instanceof ChestBlockEntity chest ? chest : null;
    }

    private static CompanionEntity companion(ServerLevel level, Tracked tracked) {
        CompanionManager manager = CompanionManager.get(level.getServer());
        if (tracked.companion != null && !tracked.companion.isBlank()) {
            var named = dev.friendai.foundation.companion.CompanionId.parse(tracked.companion)
                    .orElse(null);
            if (named != null) {
                Optional<CompanionEntity> found = manager.findById(named);
                if (found.isPresent()) return found.get();
                // A created companion that is unloaded is unavailable: never act on a sibling's body instead. A
                // record naming only the owner's legacy identity (the historical single-companion shape) keeps the
                // legacy owner fallback below, so those boards still resolve.
                if (!named.equals(dev.friendai.foundation.companion.CompanionId.legacy(tracked.owner))) {
                    return null;
                }
            }
        }
        // Only a legacy companion-less record resolves to the owner's primary.
        Optional<CompanionEntity> byOwner = manager.find(tracked.owner);
        if (byOwner.isPresent()) return byOwner.get();
        var box = new net.minecraft.world.phys.AABB(-3.0E7, -4096, -3.0E7, 3.0E7, 4096, 3.0E7);
        for (CompanionEntity candidate : level.getEntitiesOfClass(
                CompanionEntity.class, box, entity -> tracked.owner.equals(entity.ownerUuid()))) {
            return candidate;
        }
        return null;
    }

    private static boolean owned(BlueprintStore.InProgress record, ServerPlayer player) {
        return record.owner() != null && record.owner().equals(player.getUUID().toString());
    }

    private static boolean owned(Tracked tracked, ServerPlayer player) {
        return tracked.owner.equals(player.getUUID());
    }

    private static boolean stale(ServerLevel level, Tracked tracked) {
        // The checkpoint writer is asynchronous, so a board deployed at the first offer can be live before the file
        // lands. Explicit finish/abandon/cancel paths retire it and the periodic tick retires a deleted record.
        return tracked.record == null;
    }

    private static Tracked board(ServerLevel level, String buildId) {
        Map<String, Tracked> boards = BOARDS.get(level.getServer());
        return boards == null ? null : boards.get(buildId);
    }

    private static Tracked boardAt(ServerLevel level, BlockPos pos) {
        Map<String, Tracked> boards = BOARDS.get(level.getServer());
        if (boards == null) return null;
        for (Tracked tracked : boards.values()) {
            if (tracked.level == level && tracked.boardPos.equals(pos)) return tracked;
        }
        return null;
    }

    private static Tracked chestAt(ServerLevel level, BlockPos pos) {
        Map<String, Tracked> boards = BOARDS.get(level.getServer());
        if (boards == null) return null;
        for (Tracked tracked : boards.values()) {
            if (tracked.level == level && tracked.chestPos.equals(pos)) return tracked;
        }
        return null;
    }

    private static void untrack(Tracked tracked, boolean removeBoard) {
        Map<String, Tracked> boards = BOARDS.get(tracked.level.getServer());
        if (boards != null) boards.remove(tracked.buildId, tracked);
        if (removeBoard && tracked.level.getBlockState(tracked.boardPos).is(Blocks.OAK_SIGN)) {
            tracked.level.removeBlock(tracked.boardPos, false);
        }
    }

    private static void log(Tracked tracked, String message) {
        FriendaiMod.LOGGER.info(
                "Build site board {} at {} {}: {}",
                tracked.buildId,
                tracked.origin.x(),
                tracked.origin.y() + " " + tracked.origin.z(),
                message);
    }

    /** Small adapter keeps the row helper usable when the chest is temporarily missing. */
    private record ContainerLike(ChestBlockEntity chest) {
        net.minecraft.world.Container container() {
            return chest != null ? chest : new net.minecraft.world.SimpleContainer(SLOTS);
        }

        static final int SLOTS = BuildSiteChest.SLOTS;
    }
}
