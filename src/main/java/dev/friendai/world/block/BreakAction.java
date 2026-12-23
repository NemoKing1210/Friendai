package dev.friendai.world.block;

import dev.friendai.foundation.spatial.BreakProgress;
import dev.friendai.task.TaskContext;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Breaks one block over time: equips the best tool, swings, shows the crack overlay and destroys the block. The drop
 * falls to the ground the way a player's does, so collecting it is the caller's job. The caller decides what each
 * returned state means for its own task.
 */
public final class BreakAction {
    public enum State {
        WORKING,
        BROKEN,
        GONE,
        BLOCKED
    }

    private static final int SWING_INTERVAL = 5;

    private final BlockPos pos;
    /** Whether this is a cleanup break of a block placed directly under the companion. */
    private final boolean allowBreakingSupport;
    /** Generic resource gathering refuses blocks belonging to a build. */
    private final boolean protectBuilds;
    /** Whether the block is already broken: the action then keeps reporting it, however often it is ticked. */
    private boolean broken;

    private int breakTicks;
    private int breakNeeded;
    /** Why the last attempt refused, or null when it never did; the caller renders it. */
    private MiningRefusal refusal;

    public BreakAction(BlockPos pos) {
        this(pos, false);
    }

    public BreakAction(BlockPos pos, boolean allowBreakingSupport) {
        this(pos, allowBreakingSupport, false);
    }

    public BreakAction(BlockPos pos, boolean allowBreakingSupport, boolean protectBuilds) {
        this.pos = pos;
        this.allowBreakingSupport = allowBreakingSupport;
        this.protectBuilds = protectBuilds;
    }

    public BlockPos pos() {
        return pos;
    }

    public State tick(TaskContext c, Predicate<BlockState> stillValid) {
        if (broken) {
            return State.BROKEN;
        }
        var companion = c.companion();
        ServerLevel level = c.level();
        BlockState state = level.getBlockState(pos);
        if (!stillValid.test(state)) {
            stop(c);
            return State.GONE;
        }
        boolean creative = companion.creativeMode();
        MiningRefusal blocked = MiningRefusal.check(c, pos, allowBreakingSupport, protectBuilds);
        if (blocked != null) {
            refusal = blocked;
            stop(c);
            return State.BLOCKED;
        }
        if (creative) {
            Vec3 center = Vec3.atCenterOf(pos);
            companion.facing().lookAt(center, 3);
            MiningRefusal recheck = MiningRefusal.check(c, pos, allowBreakingSupport, protectBuilds);
            if (recheck != null) {
                refusal = recheck;
                stop(c);
                return State.BLOCKED;
            }
            if (!level.destroyBlock(pos, false, companion)) {
                stop(c);
                return level.getBlockState(pos).isAir() ? State.GONE : State.BLOCKED;
            }
            c.resources().ownBreak(companion, pos);
            broken = true;
            return State.BROKEN;
        }
        if (breakNeeded == 0) {
            ToolSelector.equipBest(companion, state);
            var tool = companion.getMainHandItem();
            boolean correct = !state.requiresCorrectToolForDrops() || tool.isCorrectToolForDrops(state);
            breakNeeded =
                    BreakProgress.ticksToBreak(state.getDestroySpeed(level, pos), tool.getDestroySpeed(state), correct);
        }
        Vec3 center = Vec3.atCenterOf(pos);
        companion.facing().lookAt(center, 3);
        if (breakTicks % SWING_INTERVAL == 0) {
            companion.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT);
        }
        breakTicks++;
        level.destroyBlockProgress(companion.getId(), pos, Math.min(9, breakTicks * 10 / breakNeeded));
        if (breakTicks < breakNeeded) {
            return State.WORKING;
        }
        level.destroyBlockProgress(companion.getId(), pos, -1);
        if (!stillValid.test(level.getBlockState(pos))) {
            stop(c);
            return State.BLOCKED;
        }
        MiningRefusal recheck = MiningRefusal.check(c, pos, allowBreakingSupport, protectBuilds);
        if (recheck != null) {
            refusal = recheck;
            stop(c);
            return State.BLOCKED;
        }
        // Level.destroyBlock drops with an empty tool, so stone would give cobblestone by hand. Drop by hand instead:
        // with the held tool, and nothing when the block needs a tool the companion does not hold.
        var heldTool = companion.getMainHandItem();
        BlockState brokenState = level.getBlockState(pos);
        var blockEntity = level.getBlockEntity(pos);
        boolean dropsLoot = !brokenState.requiresCorrectToolForDrops() || heldTool.isCorrectToolForDrops(brokenState);
        if (!level.destroyBlock(pos, false, companion)) {
            stop(c);
            return level.getBlockState(pos).isAir() ? State.GONE : State.BLOCKED;
        }
        if (dropsLoot) {
            Block.dropResources(brokenState, level, pos, blockEntity, companion, heldTool);
        }
        // Vanilla wears one point per block that takes time to break; the stack breaks on its last use.
        if (heldTool.isDamageableItem() && brokenState.getDestroySpeed(level, pos) > 0.0F) {
            heldTool.hurtAndBreak(1, companion, EquipmentSlot.MAINHAND);
        }
        c.resources().ownBreak(companion, pos);
        c.addBlockExhaustion();
        broken = true;
        return State.BROKEN;
    }

    /** Clears the crack overlay; safe to call at any time. */
    public void stop(TaskContext c) {
        c.level().destroyBlockProgress(c.companion().getId(), pos, -1);
    }

    /** Why the last attempt was refused, or null when it never was. */
    public MiningRefusal refusal() {
        return refusal;
    }
}
