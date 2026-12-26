package dev.friendai.features.survival.minecraft.task;

import dev.friendai.FriendaiMod;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.survival.SleepTogetherPolicy;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.interact.PlaceSpot;
import dev.friendai.task.inventory.DropSettle;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.world.block.BlockSearch;
import dev.friendai.world.block.BreakAction;
import dev.friendai.world.movement.Approach;
import dev.friendai.world.movement.LevelCellView;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.block.AbstractBedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.AABB;
import org.jetbrains.annotations.Nullable;

/**
 * Joins the owner's night sleep: takes a free bed, or takes a carried bed, or crafts one from three same-colour wool
 * and three planks at a real crafting table, places it on a checked two-cell spot through the normal fake-player
 * placement path, sleeps, and on wake removes and collects only the bed it placed itself.
 */
public final class SleepTogetherTask implements Task {
    public static final String TOOL = "sleep_together";
    private static final int CRAFT_WAIT_TICKS = 4;
    private static final int SETTLE_TICKS = 20;
    private static final int SPOT_RADIUS = 4;
    private static final Direction[] HORIZONTAL = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};

    private enum Phase {
        START,
        APPROACH_BED,
        APPROACH_TABLE,
        CRAFTING,
        APPROACH_SPOT,
        PLACING,
        SLEEPING,
        CLEANUP,
        DONE
    }

    private record SpotChoice(BlockPos foot, BlockPos head, Direction facing) {}

    private final SleepTogetherPolicy.BedSource source;
    private final @Nullable BlockPos preferredBed;

    private Phase phase = Phase.START;
    private Approach approach;
    private BlockPos bedFoot;
    private BlockPos bedHead;
    private net.minecraft.world.level.block.Block placedBedBlock;
    private boolean ownedBed;
    private boolean asleep;
    private float healthAtSleep;
    private BlockPos spotFoot;
    private BlockPos spotHead;
    private Direction spotFacing;
    private BlockPos table;
    private int craftTicks;
    private final List<BlockPos> cleanupTargets = new ArrayList<>();
    private int cleanupIndex;
    private BreakAction cleanupAction;
    private DropSettle settle;
    private String summary = "";

    public SleepTogetherTask(SleepTogetherPolicy.BedSource source, @Nullable BlockPos preferredBed) {
        this.source = source;
        this.preferredBed = preferredBed;
    }

    @Override
    public boolean ownsDropCollection() {
        return true;
    }

    @Override
    public String type() {
        return TOOL;
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        return switch (phase) {
            case START -> startSource(c);
            case APPROACH_BED -> approachBed(c);
            case APPROACH_TABLE -> approachTable(c);
            case CRAFTING -> tickCrafting(c);
            case APPROACH_SPOT -> approachSpot(c);
            case PLACING -> placeBed(c);
            case SLEEPING -> tickSleeping(c);
            case CLEANUP -> tickCleanup(c);
            case DONE -> TaskStatus.SUCCESS;
        };
    }

    private TaskStatus startSource(TaskContext c) {
        if (source == SleepTogetherPolicy.BedSource.EXISTING) {
            return startExisting(c);
        }
        if (source == SleepTogetherPolicy.BedSource.CARRIED) {
            if (!hasBed(c.companion())) {
                return fail("no carried bed");
            }
            return prepareSpot(c);
        }
        return beginCraft(c);
    }

    private TaskStatus startExisting(TaskContext c) {
        ServerLevel level = c.level();
        List<BlockPos> beds = SleepTask.findNearbyBeds(level, c.companion().blockPosition());
        if (preferredBed != null && beds.contains(preferredBed)) {
            beds = List.of(preferredBed);
        }
        for (BlockPos foot : beds) {
            BlockPos head = SleepTask.headAt(level, foot);
            if (head != null && SleepTask.isBedAt(level, head)) {
                bedFoot = foot;
                bedHead = head;
                ownedBed = false;
                phase = Phase.APPROACH_BED;
                approach = new Approach(head);
                return TaskStatus.RUNNING;
            }
        }
        return fail("no free bed nearby");
    }

    private TaskStatus beginCraft(TaskContext c) {
        ServerLevel level = c.level();
        BlockPos nearby = BlockSearch.nearest(
                        level, c.companion().blockPosition(), 8, state -> state.is(Blocks.CRAFTING_TABLE), Set.of())
                .orElse(null);
        if (nearby != null) {
            table = nearby;
            phase = Phase.APPROACH_TABLE;
            approach = new Approach(table);
            return TaskStatus.RUNNING;
        }
        if (carries(c.companion(), stack -> stack.is(Items.CRAFTING_TABLE))) {
            if (placeCarriedTable(c)) {
                phase = Phase.APPROACH_TABLE;
                approach = new Approach(table);
                return TaskStatus.RUNNING;
            }
        }
        if (countTag(c.companion(), ItemTags.PLANKS) >= 7) {
            List<ItemStack> plankUnits = collectUnits(c.companion(), stack -> stack.is(ItemTags.PLANKS), 4);
            if (plankUnits.size() == 4) {
                List<ItemStack> grid =
                        List.of(plankUnits.get(0), plankUnits.get(1), plankUnits.get(2), plankUnits.get(3));
                if (craftRecipe(c, grid, 2, 2, Items.CRAFTING_TABLE, new ArrayList<>(plankUnits))) {
                    if (placeCarriedTable(c)) {
                        phase = Phase.APPROACH_TABLE;
                        approach = new Approach(table);
                        return TaskStatus.RUNNING;
                    }
                }
            }
        }
        return fail("no crafting table and not enough planks to make one");
    }

    private boolean placeCarriedTable(TaskContext c) {
        CompanionEntity companion = c.companion();
        ItemStack stack = takeOne(companion, item -> item.is(Items.CRAFTING_TABLE));
        if (stack.isEmpty()) {
            return false;
        }
        Optional<PlaceSpot.Spot> found = PlaceSpot.nearForStation(c.level(), companion, 3);
        if (found.isEmpty()) {
            InventoryOps.insertOrDrop(companion, stack);
            return false;
        }
        PlaceSpot.Spot spot = found.get();
        if (PlaceSpot.problem(c.level(), spot.pos(), companion).isPresent()
                || !companion.hands().canInteract(spot.pos())) {
            InventoryOps.insertOrDrop(companion, stack);
            return false;
        }
        companion.hands().place(stack, spot.against(), spot.face());
        if (!c.level().getBlockState(spot.pos()).is(Blocks.CRAFTING_TABLE)) {
            return false;
        }
        table = spot.pos();
        return true;
    }

    private TaskStatus approachTable(TaskContext c) {
        if (table == null || !c.level().getBlockState(table).is(Blocks.CRAFTING_TABLE)) {
            return fail("the crafting table is gone");
        }
        return switch (approach.tick(c)) {
            case MOVING -> TaskStatus.RUNNING;
            case UNREACHABLE -> {
                approach.stop(c);
                approach = null;
                yield fail("can't reach the crafting table");
            }
            case IN_REACH -> {
                approach = null;
                craftTicks = 0;
                phase = Phase.CRAFTING;
                yield TaskStatus.RUNNING;
            }
        };
    }

    private TaskStatus tickCrafting(TaskContext c) {
        if (++craftTicks < CRAFT_WAIT_TICKS) {
            return TaskStatus.RUNNING;
        }
        craftTicks = 0;
        CompanionEntity companion = c.companion();
        companion.swing(
                net.minecraft.world.InteractionHand.MAIN_HAND,
                net.minecraft.world.item.component.SwingAnimation.DEFAULT);
        if (!craftBed(c, companion)) {
            return fail("can't craft a bed from the carried wool and planks");
        }
        return prepareSpot(c);
    }

    /** Crafts one matching-colour bed at the table with real item costs. */
    private boolean craftBed(TaskContext c, CompanionEntity companion) {
        List<String> wools = new ArrayList<>();
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (!stack.isEmpty() && stack.is(ItemTags.WOOL)) {
                String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
                for (int i = 0; i < Math.min(stack.getCount(), 3); i++) {
                    wools.add(id);
                }
            }
        }
        int plankCount = countTag(companion, ItemTags.PLANKS);
        Optional<SleepTogetherPolicy.CraftPlan> plan = SleepTogetherPolicy.craftBed(wools, plankCount);
        if (plan.isEmpty()) {
            return false;
        }
        Identifier woolId = Identifier.tryParse(plan.get().woolColor());
        Item wool = woolId == null || !BuiltInRegistries.ITEM.containsKey(woolId)
                ? null
                : BuiltInRegistries.ITEM.getValue(woolId);
        if (wool == null) {
            return false;
        }
        List<ItemStack> woolUnits =
                collectUnits(companion, stack -> stack.is(wool), plan.get().woolUsed());
        List<ItemStack> plankUnits = collectUnits(
                companion, stack -> stack.is(ItemTags.PLANKS), plan.get().planksUsed());
        if (woolUnits.size() != plan.get().woolUsed()
                || plankUnits.size() != plan.get().planksUsed()) {
            return false;
        }
        Item bedItem = bedItemFor(plan.get().woolColor());
        if (bedItem == null) {
            return false;
        }
        List<ItemStack> grid = List.of(
                woolUnits.get(0),
                woolUnits.get(1),
                woolUnits.get(2),
                plankUnits.get(0),
                plankUnits.get(1),
                plankUnits.get(2));
        List<ItemStack> consumed = new ArrayList<>(woolUnits);
        consumed.addAll(plankUnits);
        return craftRecipe(c, grid, 3, 2, bedItem, consumed);
    }

    private boolean craftRecipe(
            TaskContext c, List<ItemStack> grid, int width, int height, Item expected, List<ItemStack> consumed) {
        ServerLevel level = c.level();
        CraftingInput input = CraftingInput.of(width, height, grid);
        Optional<RecipeHolder<CraftingRecipe>> match =
                level.recipeAccess().getRecipeFor(RecipeType.CRAFTING, input, level);
        if (match.isEmpty()) {
            return false;
        }
        CraftingRecipe recipe = match.get().value();
        if (!recipe.matches(input, level)) {
            return false;
        }
        ItemStack result = recipe.assemble(input);
        if (result.isEmpty() || !result.is(expected)) {
            return false;
        }
        CompanionEntity companion = c.companion();
        for (ItemStack unit : consumed) {
            if (!removeOne(companion, unit)) {
                return false;
            }
        }
        InventoryOps.insertOrDrop(companion, result);
        for (ItemStack remaining : recipe.getRemainingItems(input)) {
            if (!remaining.isEmpty()) {
                InventoryOps.insertOrDrop(companion, remaining);
            }
        }
        return true;
    }

    private static @Nullable Item bedItemFor(String woolId) {
        Identifier id = Identifier.tryParse(woolId);
        if (id == null) {
            return null;
        }
        String path = id.getPath();
        if (!path.endsWith("_wool")) {
            return null;
        }
        String color = path.substring(0, path.length() - "_wool".length());
        Identifier bedId = Identifier.fromNamespaceAndPath(id.getNamespace(), color + "_bed");
        return BuiltInRegistries.ITEM.containsKey(bedId) ? BuiltInRegistries.ITEM.getValue(bedId) : null;
    }

    private TaskStatus prepareSpot(TaskContext c) {
        SpotChoice spot = findBedSpot(c);
        if (spot == null) {
            return fail("no safe spot for a bed");
        }
        spotFoot = spot.foot();
        spotHead = spot.head();
        spotFacing = spot.facing();
        phase = Phase.APPROACH_SPOT;
        approach = new Approach(spotFoot);
        return TaskStatus.RUNNING;
    }

    private TaskStatus approachSpot(TaskContext c) {
        return switch (approach.tick(c)) {
            case MOVING -> TaskStatus.RUNNING;
            case UNREACHABLE -> {
                approach.stop(c);
                approach = null;
                yield fail("can't reach the bed spot");
            }
            case IN_REACH -> {
                approach = null;
                phase = Phase.PLACING;
                yield placeBed(c);
            }
        };
    }

    private TaskStatus placeBed(TaskContext c) {
        ServerLevel level = c.level();
        CompanionEntity companion = c.companion();
        SleepTogetherPolicy.BedSpot spot = evaluateSpot(level, spotFoot, spotHead, companion);
        if (SleepTogetherPolicy.spotRefusal(spot).isPresent()) {
            return fail("the bed spot is no longer safe");
        }
        ItemStack bed = takeOne(companion, stack -> stack.is(ItemTags.BEDS));
        if (bed.isEmpty()) {
            return fail("no bed in the inventory");
        }
        InteractionResult result =
                companion.hands().placeFacing(bed, spotFoot.below(), Direction.UP, spotFacing.toYRot());
        if (!isBedPair(level, spotFoot, spotHead, spotFacing)) {
            return fail("the bed did not appear: " + result);
        }
        bedFoot = spotFoot;
        bedHead = spotHead;
        placedBedBlock = level.getBlockState(spotFoot).getBlock();
        ownedBed = true;
        phase = Phase.APPROACH_BED;
        approach = new Approach(bedHead);
        return TaskStatus.RUNNING;
    }

    private TaskStatus approachBed(TaskContext c) {
        if (bedHead == null || !SleepTask.isBedAt(c.level(), bedHead)) {
            if (approach != null) {
                approach.stop(c);
                approach = null;
            }
            return fail("the bed disappeared");
        }
        return switch (approach.tick(c)) {
            case MOVING -> TaskStatus.RUNNING;
            case UNREACHABLE -> {
                approach.stop(c);
                approach = null;
                yield fail("can't reach the bed");
            }
            case IN_REACH -> {
                approach = null;
                CompanionEntity companion = c.companion();
                if (!companion.startSleeping(bedHead)) {
                    yield fail("couldn't lie down in that bed");
                }
                asleep = true;
                healthAtSleep = companion.getHealth();
                BlockPos foot = SleepTask.footAt(c.level(), bedHead);
                if (foot != null && companion.ownerUuid() != null) {
                    c.setRespawnPoint(
                            companion.ownerUuid(),
                            new dev.friendai.entity.CompanionLifeData.RespawnPoint(
                                    c.level().dimension(), foot));
                }
                phase = Phase.SLEEPING;
                yield TaskStatus.RUNNING;
            }
        };
    }

    private TaskStatus tickSleeping(TaskContext c) {
        CompanionEntity companion = c.companion();
        if (!companion.isSleeping()) {
            return beginWake(c);
        }
        if (companion.getHealth() < healthAtSleep
                || companion.getTarget() != null
                || !SleepTask.isBedAt(c.level(), bedHead)) {
            companion.stopSleeping();
            return beginWake(c);
        }
        Optional<ServerPlayer> owner = companion.owner().filter(player -> player.level() == c.level());
        if (owner.isEmpty() || !owner.get().isSleeping() || !SleepTask.isNight(c.level())) {
            companion.stopSleeping();
            return beginWake(c);
        }
        return TaskStatus.RUNNING;
    }

    private TaskStatus beginWake(TaskContext c) {
        asleep = false;
        SleepTogetherPolicy.WakeResult result = SleepTogetherPolicy.onWake(ownedBed, false);
        if (!result.removePlacedBed()) {
            summary = ownedBed ? "woke up" : "woke up beside the owner";
            phase = Phase.DONE;
            return TaskStatus.SUCCESS;
        }
        cleanupTargets.clear();
        if (bedFoot != null && isBedHalf(c.level(), bedFoot)) {
            cleanupTargets.add(bedFoot);
        }
        if (bedHead != null && isBedHalf(c.level(), bedHead) && !bedHead.equals(bedFoot)) {
            cleanupTargets.add(bedHead);
        }
        cleanupIndex = 0;
        cleanupAction = null;
        settle = null;
        if (cleanupTargets.isEmpty()) {
            summary = "woke up; my bed was already gone";
            phase = Phase.DONE;
            return TaskStatus.SUCCESS;
        }
        summary = "woke up and taking back my bed";
        phase = Phase.CLEANUP;
        return TaskStatus.RUNNING;
    }

    private TaskStatus tickCleanup(TaskContext c) {
        ServerLevel level = c.level();
        if (settle != null) {
            if (!settle.tick(c)) {
                return TaskStatus.RUNNING;
            }
            settle = null;
            summary = "woke up and took back my bed";
            phase = Phase.DONE;
            return TaskStatus.SUCCESS;
        }
        while (cleanupIndex < cleanupTargets.size()) {
            BlockPos target = cleanupTargets.get(cleanupIndex);
            if (!isBedHalf(level, target)) {
                cleanupIndex++;
                cleanupAction = null;
                continue;
            }
            if (cleanupAction == null) {
                cleanupAction = new BreakAction(target);
            }
            BreakAction.State state = cleanupAction.tick(c, current -> current.getBlock() instanceof AbstractBedBlock);
            if (state == BreakAction.State.WORKING) {
                return TaskStatus.RUNNING;
            }
            cleanupAction = null;
            cleanupIndex++;
        }
        if (!ownedBed) {
            phase = Phase.DONE;
            return TaskStatus.SUCCESS;
        }
        settle = new DropSettle(SETTLE_TICKS, DropSettle.INTERACT_RADIUS, null);
        return TaskStatus.RUNNING;
    }

    private SpotChoice findBedSpot(TaskContext c) {
        ServerLevel level = c.level();
        BlockPos origin = c.companion().blockPosition();
        SpotChoice best = null;
        int bestDistance = Integer.MAX_VALUE;
        for (int radius = 1; radius <= SPOT_RADIUS; radius++) {
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) {
                        continue;
                    }
                    for (int dy = -1; dy <= 1; dy++) {
                        BlockPos foot = origin.offset(dx, dy, dz);
                        int distance = dx * dx + dy * dy * 4 + dz * dz;
                        if (distance >= bestDistance || !level.hasChunkAt(foot)) {
                            continue;
                        }
                        for (Direction facing : HORIZONTAL) {
                            BlockPos head = foot.relative(facing);
                            if (!level.hasChunkAt(head)) {
                                continue;
                            }
                            SleepTogetherPolicy.BedSpot spot = evaluateSpot(level, foot, head, c.companion());
                            if (SleepTogetherPolicy.spotRefusal(spot).isEmpty()) {
                                best = new SpotChoice(foot, head, facing);
                                bestDistance = distance;
                                break;
                            }
                        }
                    }
                }
            }
        }
        return best;
    }

    private static SleepTogetherPolicy.BedSpot evaluateSpot(
            ServerLevel level, BlockPos foot, BlockPos head, CompanionEntity companion) {
        if (!level.hasChunkAt(foot) || !level.hasChunkAt(head)) {
            return new SleepTogetherPolicy.BedSpot(false, false, false, false, true);
        }
        BlockState footState = level.getBlockState(foot);
        BlockState headState = level.getBlockState(head);
        boolean airAtFoot =
                footState.canBeReplaced() && footState.getFluidState().isEmpty();
        boolean airAtHead =
                headState.canBeReplaced() && headState.getFluidState().isEmpty();
        boolean solidBelow = sturdy(level, foot.below()) && sturdy(level, head.below());
        boolean notProtected =
                companion.hands().canInteract(foot) && companion.hands().canInteract(head);
        boolean occupied = occupied(level, foot) || occupied(level, head);
        // The policy record's last field is named notOccupied but its safe() test negates it, so it carries "occupied".
        return new SleepTogetherPolicy.BedSpot(solidBelow, airAtFoot, airAtHead, notProtected, occupied);
    }

    private static boolean sturdy(ServerLevel level, BlockPos pos) {
        if (!level.hasChunkAt(pos)) {
            return false;
        }
        BlockState state = level.getBlockState(pos);
        return !state.getCollisionShape(level, pos).isEmpty()
                && state.getFluidState().isEmpty()
                && !LevelCellView.hazardous(state);
    }

    private static boolean occupied(ServerLevel level, BlockPos pos) {
        return !level.getEntitiesOfClass(
                        Entity.class, new AABB(pos), entity -> entity.isAlive() && !(entity instanceof ItemEntity))
                .isEmpty();
    }

    private static boolean isBedPair(ServerLevel level, BlockPos foot, BlockPos head, Direction facing) {
        BlockState footState = level.getBlockState(foot);
        BlockState headState = level.getBlockState(head);
        return footState.getBlock() instanceof AbstractBedBlock
                && footState.getBlock() == headState.getBlock()
                && footState.hasProperty(BlockStateProperties.BED_PART)
                && headState.hasProperty(BlockStateProperties.BED_PART)
                && footState.getValue(BlockStateProperties.BED_PART) == BedPart.FOOT
                && headState.getValue(BlockStateProperties.BED_PART) == BedPart.HEAD
                && footState.hasProperty(HorizontalDirectionalBlock.FACING)
                && headState.hasProperty(HorizontalDirectionalBlock.FACING)
                && footState.getValue(HorizontalDirectionalBlock.FACING) == facing
                && headState.getValue(HorizontalDirectionalBlock.FACING) == facing;
    }

    private boolean isBedHalf(ServerLevel level, BlockPos pos) {
        return level.hasChunkAt(pos)
                && level.getBlockState(pos).getBlock() instanceof AbstractBedBlock
                && (placedBedBlock == null || level.getBlockState(pos).getBlock() == placedBedBlock);
    }

    private static boolean hasBed(CompanionEntity companion) {
        return carries(companion, stack -> stack.is(ItemTags.BEDS));
    }

    private static boolean carries(CompanionEntity companion, Predicate<ItemStack> filter) {
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (!stack.isEmpty() && filter.test(stack)) {
                return true;
            }
        }
        return false;
    }

    private static int countTag(CompanionEntity companion, net.minecraft.tags.TagKey<Item> tag) {
        int total = 0;
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (!stack.isEmpty() && stack.is(tag)) {
                total += stack.getCount();
            }
        }
        return total;
    }

    private static List<ItemStack> collectUnits(CompanionEntity companion, Predicate<ItemStack> filter, int limit) {
        List<ItemStack> units = new ArrayList<>();
        for (int slot = 0; slot < companion.inventory().getContainerSize() && units.size() < limit; slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (stack.isEmpty() || !filter.test(stack)) {
                continue;
            }
            for (int i = 0; i < stack.getCount() && units.size() < limit; i++) {
                units.add(stack.copyWithCount(1));
            }
        }
        return units;
    }

    private static ItemStack takeOne(CompanionEntity companion, Predicate<ItemStack> filter) {
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (stack.isEmpty() || !filter.test(stack)) {
                continue;
            }
            ItemStack one = stack.copyWithCount(1);
            stack.shrink(1);
            if (stack.isEmpty()) {
                companion.inventory().setItem(slot, ItemStack.EMPTY);
            }
            companion.inventory().setChanged();
            return one;
        }
        return ItemStack.EMPTY;
    }

    private static boolean removeOne(CompanionEntity companion, ItemStack expected) {
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (stack.isEmpty() || !ItemStack.isSameItemSameComponents(stack, expected)) {
                continue;
            }
            stack.shrink(1);
            if (stack.isEmpty()) {
                companion.inventory().setItem(slot, ItemStack.EMPTY);
            }
            companion.inventory().setChanged();
            return true;
        }
        return false;
    }

    private TaskStatus fail(String reason) {
        summary = reason;
        FriendaiMod.LOGGER.info("Sleep together: {}", reason);
        if (settle != null) {
            settle = null;
        }
        phase = Phase.DONE;
        return TaskStatus.FAILED;
    }

    @Override
    public void stop(TaskContext c) {
        if (approach != null) {
            approach.stop(c);
            approach = null;
        }
        if (cleanupAction != null) {
            cleanupAction.stop(c);
            cleanupAction = null;
        }
        if (c.companion().isSleeping()) {
            c.companion().stopSleeping();
        }
        settle = null;
        asleep = false;
    }

    @Override
    public String describe() {
        return asleep ? "sleeping with the owner" : "getting ready to sleep with the owner";
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    @Override
    public boolean hasTimeout() {
        return !asleep;
    }

    @Override
    public boolean emitsEvents() {
        return false;
    }

    @Override
    public boolean affectsMood() {
        return false;
    }
}
