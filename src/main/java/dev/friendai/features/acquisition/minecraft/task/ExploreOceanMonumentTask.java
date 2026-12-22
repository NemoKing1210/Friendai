package dev.friendai.features.acquisition.minecraft.task;

import dev.friendai.debug.DebugAction;
import dev.friendai.debug.DebugTarget;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.knowledge.search.MonumentExpeditionPolicy;
import dev.friendai.features.knowledge.search.StructureMarkers;
import dev.friendai.foundation.places.Place;
import dev.friendai.foundation.places.PlaceKind;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.interact.ContainerAccess;
import dev.friendai.task.interact.ContainerTakeRun;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.movement.MoveHelper;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Bounded ocean-monument expedition: reach the remembered monument place, verify its markers, dive for a requested
 * item through normal container interaction, and come back to a verified exit. Water breathing and air are read live;
 * a depleted supply, lost exit or dangerous health retreats before the body is lost.
 */
public final class ExploreOceanMonumentTask implements Task {
    public static final String TYPE = "explore_ocean_monument";
    private static final String MONUMENT_ID = "minecraft:ocean_monument";
    private static final String PLACE_NAME = "structure ocean_monument";
    private static final int MARKER_RADIUS = 16;
    private static final double MAX_PLACE_DISTANCE = 512.0;
    private static final int MIN_HEALTH = 6;
    private static final int MAX_TICKS = 12_000;
    private static final double EXIT_REACHED = 2.5;
    private static final int SelfCarePlannerLOW_AIR = 150;

    private final String item;
    private final int count;
    private final ItemMatcher matcher;
    private String summary = "";
    private BlockPos anchor;
    private BlockPos exit;
    private MoveHelper approach;
    private MoveHelper retreat;
    private ContainerTakeRun take;
    private boolean reached;
    private boolean retreating;
    private boolean returningWithLoot;
    private String retreatReason = "";
    private int ticks;
    private boolean failed;
    private dev.friendai.features.survival.minecraft.selfcare.SelfCareUse preDive;

    public ExploreOceanMonumentTask(String item, int count) {
        if (item == null || item.isBlank()) throw new IllegalArgumentException("an item to bring back is required");
        if (count < 1 || count > 64) throw new IllegalArgumentException("count must be between 1 and 64");
        this.item = item.strip();
        this.count = count;
        this.matcher = ItemMatcher.parse(this.item)
                .orElseThrow(() -> new IllegalArgumentException("unknown item: " + this.item));
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public void start(TaskContext c) {
        summary = "";
        ticks = 0;
        reached = false;
        retreating = false;
        returningWithLoot = false;
        retreatReason = "";
        failed = false;
        approach = null;
        retreat = null;
        take = null;
        preDive = null;
        exit = c.companion().blockPosition().immutable();
        if (!safeExit(c.level(), exit)) {
            fail("there is no safe place to come back to from here");
            return;
        }
        String dimension = c.level().dimension().identifier().toString();
        Place best = null;
        double bestDistance = Double.MAX_VALUE;
        for (Place place : c.placeLookup().all(c.companion())) {
            if (place.kind() != PlaceKind.LANDMARK
                    || !place.dimension().equals(dimension)
                    || !place.name().equalsIgnoreCase(PLACE_NAME)) {
                continue;
            }
            BlockPos at = new BlockPos(
                    place.anchor().x(), place.anchor().y(), place.anchor().z());
            double distance = at.distSqr(exit);
            if (distance <= MAX_PLACE_DISTANCE * MAX_PLACE_DISTANCE && distance < bestDistance) {
                best = place;
                bestDistance = distance;
            }
        }
        if (best == null) {
            fail("I have not found a verified ocean monument yet; find one first");
            return;
        }
        anchor =
                new BlockPos(best.anchor().x(), best.anchor().y(), best.anchor().z());
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (failed) return TaskStatus.FAILED;
        if (++ticks > MAX_TICKS) {
            stopChild(c);
            return fail("the ocean monument trip did not finish in time");
        }
        if (retreating) return tickRetreat(c);
        if (!reached) return tickApproach(c);
        return tickDive(c);
    }

    private TaskStatus tickApproach(TaskContext c) {
        CompanionEntity companion = c.companion();
        Vec3 target = new Vec3(anchor.getX() + 0.5, anchor.getY(), anchor.getZ() + 0.5);
        if (companion.position().distanceTo(target) <= 2.5) {
            return verifyMonument(c);
        }
        if (approach == null) approach = new MoveHelper(1.0, 2.0, false);
        return switch (approach.tick(c, target)) {
            case ARRIVED -> verifyMonument(c);
            case STUCK -> fail("I can't reach the remembered ocean monument");
            case MOVING -> TaskStatus.RUNNING;
        };
    }

    private TaskStatus verifyMonument(TaskContext c) {
        reached = true;
        if (!hasMonumentMarkers(c.level(), anchor)) { // markers are read live, never assumed from the place record
            return fail("the remembered monument place has no ocean monument markers");
        }
        return TaskStatus.RUNNING;
    }

    private TaskStatus tickDive(TaskContext c) {
        CompanionEntity companion = c.companion();
        if (!companion.hasEffect(MobEffects.WATER_BREATHING)) {
            dev.friendai.world.equipment.Equipment.equipDivingHelmet(companion);
        }
        if (preDive != null) {
            preDive.tick(companion);
            if (preDive.busy()) return TaskStatus.RUNNING;
            preDive = null;
        }
        if (!companion.hasEffect(MobEffects.WATER_BREATHING) && companion.getAirSupply() > SelfCarePlannerLOW_AIR) {
            int slot = waterBreathingPotionSlot(companion);
            if (slot >= 0) {
                ItemStack stack = companion.inventory().getItem(slot);
                ItemStack one = stack.copyWithCount(1);
                stack.shrink(1);
                if (stack.isEmpty()) companion.inventory().setItem(slot, ItemStack.EMPTY);
                companion.inventory().setChanged();
                preDive = new dev.friendai.features.survival.minecraft.selfcare.SelfCareUse();
                if (preDive.start(companion, one)) return TaskStatus.RUNNING;
                preDive = null;
            }
        }
        MonumentExpeditionPolicy.Decision decision = MonumentExpeditionPolicy.decide(facts(c, companion));
        if (decision == MonumentExpeditionPolicy.Decision.RETREAT_NO_EXIT) {
            stopChild(c);
            startRetreat("the exit route is no longer verified");
            return TaskStatus.RUNNING;
        }
        if (decision == MonumentExpeditionPolicy.Decision.RETREAT_DEPLETED) {
            stopChild(c);
            startRetreat("air or breathing supply is spent");
            return TaskStatus.RUNNING;
        }
        if (companion.getHealth() < MIN_HEALTH) {
            stopChild(c);
            startRetreat("I am too hurt to keep diving");
            return TaskStatus.RUNNING;
        }
        if (take == null) {
            take = new ContainerTakeRun(
                    matcher,
                    count,
                    null,
                    context -> ContainerAccess.withdrawals(context, matcher::accepts, 16),
                    true,
                    () -> "no storage container with " + matcher.label() + " within 16 blocks",
                    new LinkedHashSet<>());
            take.start(c);
        }
        TaskStatus status = take.tick(c);
        if (status == TaskStatus.RUNNING) return TaskStatus.RUNNING;
        String childSummary = take.resultSummary();
        stopChild(c);
        if (status == TaskStatus.SUCCESS && InventoryOps.count(companion.inventory(), matcher) >= count) {
            returningWithLoot = true;
            startRetreat("");
            return TaskStatus.RUNNING;
        }
        return fail("could not bring back " + count + " " + item + ": " + childSummary);
    }

    private MonumentExpeditionPolicy.Facts facts(TaskContext c, CompanionEntity companion) {
        boolean active = companion.hasEffect(MobEffects.WATER_BREATHING);
        boolean supply = hasWaterBreathingPotion(companion);
        return new MonumentExpeditionPolicy.Facts(active, supply, companion.getAirSupply(), safeExit(c.level(), exit));
    }

    /** Whether a carried drinkable potion grants water breathing without a harmful effect. */
    private static boolean hasWaterBreathingPotion(CompanionEntity companion) {
        for (int i = 0; i < companion.inventory().getContainerSize(); i++) {
            ItemStack stack = companion.inventory().getItem(i);
            if (!stack.is(Items.POTION)) continue;
            PotionContents contents = stack.get(DataComponents.POTION_CONTENTS);
            if (contents == null) continue;
            boolean breath = false;
            boolean harmful = false;
            for (MobEffectInstance instance : contents.getAllEffects()) {
                MobEffectCategory category = instance.getEffect().value().getCategory();
                if (category == MobEffectCategory.HARMFUL) harmful = true;
                if (instance.getEffect().is(MobEffects.WATER_BREATHING)) breath = true;
            }
            if (breath && !harmful) return true;
        }
        return false;
    }

    private static int waterBreathingPotionSlot(CompanionEntity companion) {
        for (int i = 0; i < companion.inventory().getContainerSize(); i++) {
            ItemStack stack = companion.inventory().getItem(i);
            if (!stack.is(Items.POTION)) continue;
            PotionContents contents = stack.get(DataComponents.POTION_CONTENTS);
            if (contents == null) continue;
            boolean breath = false;
            boolean harmful = false;
            for (MobEffectInstance instance : contents.getAllEffects()) {
                MobEffectCategory category = instance.getEffect().value().getCategory();
                if (category == MobEffectCategory.HARMFUL) harmful = true;
                if (instance.getEffect().is(MobEffects.WATER_BREATHING)) breath = true;
            }
            if (breath && !harmful) return i;
        }
        return -1;
    }

    private void startRetreat(String reason) {
        retreating = true;
        retreatReason = reason == null ? "" : reason;
        retreat = new MoveHelper(1.0, 2.0, false);
    }

    private TaskStatus tickRetreat(TaskContext c) {
        CompanionEntity companion = c.companion();
        Vec3 target = new Vec3(exit.getX() + 0.5, exit.getY(), exit.getZ() + 0.5);
        if (companion.position().distanceTo(target) <= EXIT_REACHED) {
            if (returningWithLoot) {
                summary = "reached the ocean monument and brought back " + count + " " + item;
                return TaskStatus.SUCCESS;
            }
            return fail("retreated from the ocean monument: " + retreatReason);
        }
        if (retreat == null) retreat = new MoveHelper(1.0, 2.0, false);
        return switch (retreat.tick(c, target)) {
            case ARRIVED -> {
                if (returningWithLoot) {
                    summary = "reached the ocean monument and brought back " + count + " " + item;
                    yield TaskStatus.SUCCESS;
                }
                yield fail("retreated from the ocean monument: " + retreatReason);
            }
            case STUCK -> fail("could not get back to the surface: " + retreatReason);
            case MOVING -> TaskStatus.RUNNING;
        };
    }

    private void stopChild(TaskContext c) {
        if (preDive != null) {
            preDive.stop(c.companion());
            preDive = null;
        }
        if (take != null) {
            take.stop(c);
            take = null;
        }
    }

    private TaskStatus fail(String reason) {
        summary = reason;
        failed = true;
        return TaskStatus.FAILED;
    }

    @Override
    public void stop(TaskContext c) {
        stopChild(c);
        if (approach != null) approach.stop(c);
        if (retreat != null) retreat.stop(c);
        c.companion().getNavigation().stop();
    }

    @Override
    public String describe() {
        return "diving at an ocean monument for " + count + " " + item;
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    @Override
    public List<DebugTarget> debugTargets() {
        if (anchor == null) return List.of();
        return List.of(new DebugTarget(anchor.getX(), anchor.getY(), anchor.getZ(), DebugAction.USE, "ocean monument"));
    }

    private static boolean hasMonumentMarkers(ServerLevel level, BlockPos center) {
        Set<String> markers = StructureMarkers.get(MONUMENT_ID)
                .map(StructureMarkers.Entry::markers)
                .orElse(Set.of());
        int minimum = StructureMarkers.get(MONUMENT_ID)
                .map(StructureMarkers.Entry::minimum)
                .orElse(1);
        int seen = 0;
        for (int dx = -MARKER_RADIUS; dx <= MARKER_RADIUS; dx++) {
            for (int dz = -MARKER_RADIUS; dz <= MARKER_RADIUS; dz++) {
                BlockPos column = new BlockPos(center.getX() + dx, center.getY(), center.getZ() + dz);
                if (!level.hasChunkAt(column)) continue;
                for (int dy = -8; dy <= 8; dy++) {
                    BlockPos at = column.offset(0, dy, 0);
                    String id = BuiltInRegistries.BLOCK
                            .getKey(level.getBlockState(at).getBlock())
                            .toString();
                    if (markers.contains(id)) {
                        seen++;
                        if (seen >= minimum) return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean safeExit(ServerLevel level, BlockPos pos) {
        if (pos == null || !level.hasChunkAt(pos) || pos.getY() <= level.getMinY() + 1) return false;
        BlockState feet = level.getBlockState(pos);
        BlockState head = level.getBlockState(pos.above());
        BlockState below = level.getBlockState(pos.below());
        return !danger(feet)
                && !danger(head)
                && feet.getFluidState().isEmpty()
                && head.getFluidState().isEmpty()
                && below.isFaceSturdy(level, pos.below(), Direction.UP);
    }

    private static boolean danger(BlockState state) {
        return state.is(Blocks.LAVA)
                || state.is(Blocks.FIRE)
                || state.is(Blocks.SOUL_FIRE)
                || state.getFluidState().getType() == net.minecraft.world.level.material.Fluids.LAVA;
    }
}
