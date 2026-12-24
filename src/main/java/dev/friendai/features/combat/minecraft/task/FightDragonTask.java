package dev.friendai.features.combat.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.TaskWorkResult;
import dev.friendai.execution.queue.CommittedEvent;
import dev.friendai.features.combat.CombatPolicy;
import dev.friendai.task.EndPresence;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.block.BlockBreaker;
import dev.friendai.world.equipment.Equipment;
import dev.friendai.world.placement.PlacementLedger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.enderdragon.EnderDragonPart;
import net.minecraft.world.entity.boss.enderdragon.phases.EnderDragonPhase;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.dimension.end.EnderDragonFight;
import net.minecraft.world.level.levelgen.feature.EndSpikeFeature;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * An owner-approved fight against the live vanilla Ender Dragon. Passive dragon avoidance stays untouched: only
 * this explicit task targets the dragon and its crystals, using the companion's real Player hands so vanilla's
 * damage rules, crystal healing and caged spike crystals all behave as they do for a player.
 *
 * <p>Victory is reported only after the dragon actually reaches its death and the real fight opens the exit portal;
 * a dragon removed by a command or another actor never counts as the companion's victory.
 */
public final class FightDragonTask implements Task {
    public static final String TYPE = "fight_dragon";
    private static final int MAX_TICKS = 16_000;
    private static final int DRAGON_WAIT_TICKS = 1_400;
    private static final int SETTLE_TICKS = 1_200;
    private static final int SHOT_INTERVAL = 20;
    private static final int MELEE_INTERVAL = 12;
    private static final float ARROW_SPEED = 3.0F;
    private static final float ARROW_INACCURACY = 0.4F;
    private static final double MAX_SHOT_RANGE = 80.0;
    private static final double MELEE_REACH = 4.2;
    private static final ItemMatcher ARROW =
            ItemMatcher.parse("minecraft:arrow").orElseThrow();

    private EnderDragonFight fight;
    private EnderDragon dragon;
    private EndCrystal crystal;
    private BlockBreaker breaker;
    private final PlacementLedger placements = new PlacementLedger();
    private final List<BlockPos> cleanup = new ArrayList<>();
    private BlockBreaker cleanupBreaker;
    private int ticks;
    private int dragonWaitTicks;
    private int nextShotTick;
    private int nextMeleeTick;
    private int settleTicks;
    private float lastDragonHealth = -1.0F;
    private boolean sawDragon;
    private boolean ourFatal;
    private boolean settleStarted;
    private boolean failed;
    private boolean done;
    private String summary = "";
    private CommittedEvent committed;
    private EndPresence.Lease presence;

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public void start(TaskContext c) {
        if (!c.level().dimension().equals(Level.END)) {
            fail("the Ender Dragon can only be fought in the End");
            return;
        }
        fight = c.level().getDragonFight();
        if (fight == null) {
            fail("the End dragon fight is not available here");
            return;
        }
        Equipment.equipBestArmor(c.companion());
        if (findBowSlot(c.companion()) < 0) {
            fail("I need a bow and arrows to fight the Ender Dragon");
            return;
        }
        if (c.companion().ownerUuid() == null) {
            fail("I need an owner's approval to start an End expedition");
            return;
        }
        acquirePresence(c);
    }

    private boolean acquirePresence(TaskContext c) {
        if (presence != null && presence.isActive()) return true;
        releasePresence();
        presence = EndPresence.acquire(c.level(), c.companion());
        return presence != null;
    }

    private void releasePresence() {
        if (presence != null) {
            presence.release();
            presence = null;
        }
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (done) return TaskStatus.SUCCESS;
        if (failed) return TaskStatus.FAILED;
        if (++ticks > MAX_TICKS) return fail("I could not finish the Ender Dragon fight in time");
        CompanionEntity companion = c.companion();
        if (!companion.isAlive()) {
            releasePresence();
            return fail("I died fighting the Ender Dragon");
        }
        if (!acquirePresence(c)) {
            return fail("the End expedition needs an approved participant presence");
        }

        if (!cleanup.isEmpty()) {
            if (tickCleanup(c)) return TaskStatus.RUNNING;
        }
        if (settleStarted) return tickSettle(c);

        resolveDragon(c);
        if (dragon == null) {
            if (sawDragon) {
                if (!ourFatal) return fail("the dragon disappeared before I defeated it");
                settleStarted = true;
                settleTicks = 0;
                return TaskStatus.RUNNING;
            }
            if (++dragonWaitTicks > DRAGON_WAIT_TICKS) return fail("there is no live Ender Dragon to fight");
            return TaskStatus.RUNNING;
        }

        sawDragon = true;
        if (lastDragonHealth < 0.0F) lastDragonHealth = dragon.getHealth();
        trackDragonHealth(c);
        if (dragon.isDeadOrDying() || dragon.getPhaseManager().getCurrentPhase().getPhase() == EnderDragonPhase.DYING) {
            return TaskStatus.RUNNING;
        }

        EndCrystal target = chooseCrystal(c);
        if (target != null) return tickCrystal(c, target);
        return tickDragon(c);
    }

    private void resolveDragon(TaskContext c) {
        if (dragon != null && (dragon.isRemoved() || !dragon.isAlive())) dragon = null;
        if (dragon != null) return;
        java.util.UUID id = fight.dragonUUID();
        if (id == null) return;
        Entity entity = c.level().getEntity(id);
        if (entity instanceof EnderDragon found && found.isAlive() && !found.isRemoved()) {
            dragon = found;
        }
    }

    private void trackDragonHealth(TaskContext c) {
        float health = dragon.getHealth();
        EnderDragonPhase<?> phase = dragon.getPhaseManager().getCurrentPhase().getPhase();
        boolean ours = dragon.getLastHurtByPlayer() == c.companion().hands().player();
        // The killing blow clamps the dragon to one health and enters DYING without lowering health again, so the
        // phase transition itself must count as our fatal hit as well as a direct drop of the health bar.
        if (ours && (phase == EnderDragonPhase.DYING || health < lastDragonHealth && health <= 0.0F)) {
            ourFatal = true;
        }
        lastDragonHealth = health;
    }

    private TaskStatus tickSettle(TaskContext c) {
        resolveDragon(c);
        if (dragon != null && dragon.isAlive() && !dragon.isRemoved()) {
            settleStarted = false;
            return TaskStatus.RUNNING;
        }
        if (fight.hasPreviouslyKilledDragon() && activeExitPortal(c.level()) != null) {
            summary = "defeated the Ender Dragon and opened the exit portal";
            committed = new CommittedEvent(
                    CommittedEvent.Kind.DRAGON_DEFEATED,
                    c.level().dimension().identifier().toString(),
                    0,
                    0,
                    0,
                    c.level().getGameTime());
            done = true;
            releasePresence();
            return TaskStatus.SUCCESS;
        }
        if (++settleTicks > SETTLE_TICKS) {
            return fail("the dragon is gone, but the exit portal did not open");
        }
        return TaskStatus.RUNNING;
    }

    private EndCrystal chooseCrystal(TaskContext c) {
        if (crystal != null && crystal.isAlive() && !crystal.isRemoved()) return crystal;
        if (crystal != null) {
            // The crystal this scaffold was built for is destroyed: schedule its ledger-backed cleanup now instead
            // of discarding the reference before the cleanup branch can run.
            startCleanup();
        }
        crystal = null;
        CompanionEntity companion = c.companion();
        for (EndSpikeFeature.EndSpike spike : EndSpikeFeature.getSpikesForLevel(c.level())) {
            List<EndCrystal> found = c.level()
                    .getEntitiesOfClass(
                            EndCrystal.class,
                            spike.getTopBoundingBox(),
                            candidate ->
                                    candidate.isAlive() && !candidate.isRemoved() && candidate.level() == c.level());
            for (EndCrystal candidate : found) {
                if (crystal == null || candidate.distanceToSqr(companion) < crystal.distanceToSqr(companion)) {
                    crystal = candidate;
                }
            }
        }
        return crystal;
    }

    private TaskStatus tickCrystal(TaskContext c, EndCrystal target) {
        CompanionEntity companion = c.companion();
        if (!target.isAlive() || target.isRemoved()) {
            crystal = null;
            startCleanup();
            return TaskStatus.RUNNING;
        }
        if (breaker != null) {
            BlockBreaker.State state = breaker.tick(c);
            if (state == BlockBreaker.State.WORKING) return TaskStatus.RUNNING;
            BlockBreaker finished = breaker;
            breaker = null;
            finished.stop(c);
            if (state != BlockBreaker.State.BROKEN && state != BlockBreaker.State.GONE) {
                return fail("I can't break the cage bar blocking the crystal at " + coords(target.blockPosition()));
            }
            return TaskStatus.RUNNING;
        }
        Vec3 eye = companion.getEyePosition();
        Vec3 center = target.getBoundingBox().getCenter();
        double distance = eye.distanceTo(center);
        BlockPos blocked = firstBlocking(c.level(), companion, eye, center);
        if (blocked != null) {
            BlockState state = c.level().getBlockState(blocked);
            if (state.is(Blocks.IRON_BARS)) {
                breaker = new BlockBreaker(
                        List.of(blocked), live -> live.is(Blocks.IRON_BARS), true, true, false, false, placements);
                return TaskStatus.RUNNING;
            }
            return fail("a block at " + coords(blocked) + " blocks my shot at the crystal");
        }
        if (distance > MAX_SHOT_RANGE) {
            return fail("the crystal at " + coords(target.blockPosition()) + " is too far to shoot");
        }
        if (ticks < nextShotTick) return TaskStatus.RUNNING;
        if (!ensureBow(c)) return fail("I need a bow and arrows to fight the Ender Dragon");
        if (!hasAmmo(companion)) return fail("I have no arrows left");
        Vec3 aim = aimPoint(center, Vec3.ZERO, eye);
        AbstractArrow arrow =
                companion.hands().shootAt(aim, companion.getMainHandItem(), ARROW_SPEED, ARROW_INACCURACY);
        if (arrow == null) return fail("I could not shoot the crystal at " + coords(target.blockPosition()));
        nextShotTick = ticks + SHOT_INTERVAL;
        return TaskStatus.RUNNING;
    }

    private TaskStatus tickDragon(TaskContext c) {
        CompanionEntity companion = c.companion();
        Vec3 eye = companion.getEyePosition();
        if (isSitting(dragon) && ticks >= nextMeleeTick) {
            EnderDragonPart part = meleePart(dragon, eye);
            if (part != null) {
                ensureMelee(c);
                if (companion.hands().attack(part)) {
                    nextMeleeTick = ticks + MELEE_INTERVAL;
                    return TaskStatus.RUNNING;
                }
            }
        }
        if (ticks < nextShotTick) return TaskStatus.RUNNING;
        Vec3 aim = clearShotAim(c, eye);
        if (aim == null) return TaskStatus.RUNNING;
        if (!ensureBow(c)) return fail("I need a bow and arrows to fight the Ender Dragon");
        if (!hasAmmo(companion)) return fail("I have no arrows left");
        AbstractArrow arrow =
                companion.hands().shootAt(aim, companion.getMainHandItem(), ARROW_SPEED, ARROW_INACCURACY);
        if (arrow == null) return fail("I could not shoot the Ender Dragon");
        nextShotTick = ticks + SHOT_INTERVAL;
        return TaskStatus.RUNNING;
    }

    private Vec3 clearShotAim(TaskContext c, Vec3 eye) {
        Vec3 velocity = dragon.getDeltaMovement();
        EnderDragonPart[] parts = dragon.getSubEntities();
        // The neck and body are the broadest targets; only the head and neck take full arrow damage, and the body
        // gives the widest full-rate target while the wings and tail are quartered and thin.
        int[] priority = {1, 2, 0, 6, 7, 3, 4, 5};
        for (int index : priority) {
            if (index < 0 || index >= parts.length) continue;
            EnderDragonPart part = parts[index];
            if (part == null || !part.isAlive() || part.isRemoved()) continue;
            Vec3 center = part.getBoundingBox().getCenter();
            if (eye.distanceTo(center) > MAX_SHOT_RANGE) continue;
            Vec3 aim = aimPoint(center, velocity, eye);
            if (firstBlocking(c.level(), c.companion(), eye, aim) == null) return aim;
        }
        return null;
    }

    private static Vec3 aimPoint(Vec3 target, Vec3 velocity, Vec3 eye) {
        CombatPolicy.Lead lead = CombatPolicy.leadPoint(
                target.x, target.y, target.z, velocity.x, velocity.y, velocity.z, eye.x, eye.y, eye.z, ARROW_SPEED, 40);
        double drop = Math.min(12.0, 0.025 * lead.ticks() * lead.ticks());
        return new Vec3(lead.x(), lead.y() + drop, lead.z());
    }

    private static EnderDragonPart meleePart(EnderDragon dragon, Vec3 eye) {
        EnderDragonPart best = null;
        double bestDistance = MELEE_REACH;
        for (EnderDragonPart part : dragon.getSubEntities()) {
            if (part == null || !part.isAlive() || part.isRemoved()) continue;
            double distance = Math.sqrt(part.getBoundingBox().distanceToSqr(eye));
            if (distance <= bestDistance) {
                bestDistance = distance;
                best = part;
            }
        }
        return best;
    }

    private static boolean isSitting(EnderDragon dragon) {
        return dragon.getPhaseManager().getCurrentPhase().isSitting();
    }

    /** The first solid block that stops the companion's line to {@code to}, or null when the way is clear. */
    private static BlockPos firstBlocking(ServerLevel level, CompanionEntity companion, Vec3 from, Vec3 to) {
        if (from.distanceToSqr(to) < 1.0E-6) return null;
        BlockHitResult hit =
                level.clip(new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, companion));
        if (hit.getType() == HitResult.Type.MISS) return null;
        if (hit.getLocation().distanceTo(from) >= to.distanceTo(from) - 0.05) return null;
        return hit.getBlockPos();
    }

    private static int findBowSlot(CompanionEntity companion) {
        if (companion.getMainHandItem().is(Items.BOW)) return -2;
        for (int i = 0; i < companion.inventory().getContainerSize(); i++) {
            if (companion.inventory().getItem(i).is(Items.BOW)) return i;
        }
        return -1;
    }

    private static boolean ensureBow(TaskContext c) {
        int slot = findBowSlot(c.companion());
        if (slot == -1) return false;
        if (slot >= 0) Equipment.hold(c.companion(), slot);
        return true;
    }

    private static boolean hasAmmo(CompanionEntity companion) {
        return InventoryOps.count(companion.inventory(), ARROW) > 0
                || companion.getMainHandItem().is(Items.BOW)
                        && companion.level() instanceof ServerLevel level
                        && hasInfinity(level, companion.getMainHandItem());
    }

    private static boolean hasInfinity(ServerLevel level, ItemStack bow) {
        return net.minecraft.world.item.enchantment.EnchantmentHelper.getItemEnchantmentLevel(
                        level.registryAccess()
                                .lookupOrThrow(net.minecraft.core.registries.Registries.ENCHANTMENT)
                                .getOrThrow(net.minecraft.world.item.enchantment.Enchantments.INFINITY),
                        bow)
                > 0;
    }

    private static void ensureMelee(TaskContext c) {
        CompanionEntity companion = c.companion();
        int slot = Equipment.bestMeleeWeaponSlot(companion);
        if (slot >= 0) Equipment.hold(companion, slot);
    }

    private void startCleanup() {
        if (cleanupBreaker != null || placements.isEmpty()) return;
        cleanup.clear();
        cleanup.addAll(placements.positions());
        cleanup.sort(Comparator.comparingInt((BlockPos pos) -> pos.getY()).reversed());
    }

    /** Takes down scaffold the breaker placed while reaching a cage, highest first. */
    private boolean tickCleanup(TaskContext c) {
        while (!cleanup.isEmpty()) {
            BlockPos pos = cleanup.get(0);
            if (!placements.stillPlaced(c.level(), pos)) {
                cleanup.remove(0);
                continue;
            }
            if (cleanupBreaker == null) {
                cleanupBreaker = new BlockBreaker(
                        List.of(pos), state -> placements.stillPlaced(c.level(), pos), false, false, false, true);
            }
            BlockBreaker.State state = cleanupBreaker.tick(c);
            if (state == BlockBreaker.State.WORKING) return true;
            cleanupBreaker.stop(c);
            cleanupBreaker = null;
            cleanup.remove(0);
        }
        placements.clear();
        return false;
    }

    private static BlockPos activeExitPortal(ServerLevel level) {
        BlockPos podium = EnderDragonFight.getPodiumLocation(new BlockPos(0, 0, 0));
        for (int dx = -4; dx <= 4; dx++) {
            for (int dz = -4; dz <= 4; dz++) {
                for (int dy = -12; dy <= 12; dy++) {
                    BlockPos pos = podium.offset(dx, dy, dz);
                    if (level.hasChunkAt(pos) && level.getBlockState(pos).is(Blocks.END_PORTAL)) return pos;
                }
            }
        }
        return null;
    }

    private TaskStatus fail(String reason) {
        releasePresence();
        summary = reason;
        failed = true;
        return TaskStatus.FAILED;
    }

    @Override
    public Optional<TaskWorkResult> workResult() {
        if (committed == null) return Optional.empty();
        return Optional.of(new TaskWorkResult(List.of(), "completed", "", "continue", List.of(committed)));
    }

    @Override
    public void stop(TaskContext c) {
        releasePresence();
        if (breaker != null) {
            breaker.stop(c);
            breaker = null;
        }
        if (cleanupBreaker != null) {
            cleanupBreaker.stop(c);
            cleanupBreaker = null;
        }
        cleanup.clear();
    }

    /** A stopped fight hands the ledger-backed scaffold cleanup to the coordinator instead of dropping it. */
    @Override
    public Task cleanupAfterCancel(TaskContext c) {
        return placements.isEmpty() ? null : new dev.friendai.world.block.ScaffoldCleanupTask(placements.blocks());
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    @Override
    public String describe() {
        return "fighting the Ender Dragon and its crystals";
    }

    private static String coords(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }
}
