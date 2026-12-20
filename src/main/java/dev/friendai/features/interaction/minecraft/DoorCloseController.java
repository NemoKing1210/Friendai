package dev.friendai.features.interaction.minecraft;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.interaction.DoorClosePolicy;
import dev.friendai.world.movement.Reach;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Closes wooden doors and unpowered fence gates the route opened once the companion has passed and the doorway is
 * clear. Runs from the companion tick after path execution; it only remembers doors the route itself opened, never
 * closes a door a room hold owns, a powered gate or a protected cell, and forgets an entry after bounded retries.
 */
public final class DoorCloseController {
    /** How often the bounded pending set is evaluated; no work at all while it is empty. */
    private static final int CHECK_INTERVAL = 2;
    /** A route-opened door that was never passed is forgotten rather than kept forever. */
    private static final int STALE_TICKS = 600;

    private static final double REACH = Reach.DISTANCE + 0.5;
    private static final double OCCUPIED_MARGIN = 0.05;

    private final CompanionEntity companion;
    private List<DoorClosePolicy.Entry> entries = List.of();
    private final Set<String> passed = new HashSet<>();
    private int checkTicks;

    public DoorCloseController(CompanionEntity companion) {
        this.companion = companion;
    }

    /** Remembers one door or gate the route just opened; already-open or foreign doors are never passed here. */
    public void routeOpened(BlockPos raw, boolean wooden, boolean fenceGate) {
        if (!(companion.level() instanceof ServerLevel level)) {
            return;
        }
        BlockPos pos = lowerHalf(level, raw);
        DoorClosePolicy.Opened opened = new DoorClosePolicy.Opened(
                pos.getX(), pos.getY(), pos.getZ(), dimension(level), level.getGameTime(), true, wooden, fenceGate);
        entries = DoorClosePolicy.remember(entries, opened);
    }

    /** Marks that the companion has left or completed the step through the door, so it may be closed once clear. */
    public void routePassed(BlockPos raw) {
        if (!(companion.level() instanceof ServerLevel level)) {
            return;
        }
        String token = token(dimension(level), lowerHalf(level, raw));
        for (DoorClosePolicy.Entry entry : entries) {
            if (token(entry).equals(token)) {
                passed.add(token);
                return;
            }
        }
    }

    /** Whether this route opened and still owns the open door at pos (either half). */
    public boolean ownsDoor(BlockPos raw) {
        if (!(companion.level() instanceof ServerLevel level) || entries.isEmpty()) {
            return false;
        }
        String token = token(dimension(level), lowerHalf(level, raw));
        for (DoorClosePolicy.Entry entry : entries) {
            if (token(entry).equals(token)) {
                return true;
            }
        }
        return false;
    }

    /** Drops a door from the pending set, such as after a room task closed it itself. */
    public void forget(BlockPos raw) {
        if (!(companion.level() instanceof ServerLevel level)) {
            return;
        }
        String token = token(dimension(level), lowerHalf(level, raw));
        for (DoorClosePolicy.Entry entry : entries) {
            if (token(entry).equals(token)) {
                entries = DoorClosePolicy.remove(entries, entry.opened());
                passed.remove(token);
                return;
            }
        }
    }

    /** Advances the bounded close-behind work; called once per server tick after execution. */
    public void tick() {
        if (entries.isEmpty() || !(companion.level() instanceof ServerLevel level)) {
            return;
        }
        if (++checkTicks < CHECK_INTERVAL) {
            return;
        }
        checkTicks = 0;
        String dimension = dimension(level);
        long now = level.getGameTime();
        List<DoorClosePolicy.Entry> next = new ArrayList<>(entries.size());
        boolean changed = false;
        for (DoorClosePolicy.Entry entry : entries) {
            DoorClosePolicy.Opened opened = entry.opened();
            String token = token(entry);
            if (!opened.dimension().equals(dimension)) {
                changed = true;
                passed.remove(token);
                continue;
            }
            if (!passed.contains(token)) {
                if (now - opened.openedAtTick() > STALE_TICKS) {
                    changed = true;
                } else {
                    next.add(entry);
                }
                continue;
            }
            BlockPos pos = new BlockPos(opened.x(), opened.y(), opened.z());
            BlockState state = level.getBlockState(pos);
            boolean stillDoor = state.is(BlockTags.WOODEN_DOORS) || state.is(BlockTags.FENCE_GATES);
            boolean open = stillDoor
                    && state.hasProperty(BlockStateProperties.OPEN)
                    && state.getValue(BlockStateProperties.OPEN);
            boolean powered = stillDoor
                    && state.hasProperty(BlockStateProperties.POWERED)
                    && state.getValue(BlockStateProperties.POWERED);
            DoorClosePolicy.Check check = new DoorClosePolicy.Check(
                    open,
                    powered,
                    doorwayOccupied(level, pos),
                    companion.roomGuard().ownsDoor(pos),
                    !companion.hands().canInteract(pos),
                    true,
                    withinReach(pos));
            DoorClosePolicy.Evaluation evaluation = DoorClosePolicy.evaluate(entry, check);
            switch (evaluation.decision()) {
                case FORGET -> {
                    changed = true;
                    passed.remove(token);
                }
                case WAIT -> {
                    if (!evaluation.entry().equals(entry)) {
                        changed = true;
                    }
                    next.add(evaluation.entry());
                }
                case CLOSE -> {
                    if (!close(level, pos, state)) {
                        // The vanilla click did not close it (a change under us or an extra rule): retry through
                        // the policy's bounded retry count instead of toggling every tick.
                        int retries = entry.blockedRetries() + 1;
                        if (retries <= DoorClosePolicy.MAX_BLOCKED_RETRIES) {
                            next.add(new DoorClosePolicy.Entry(opened, retries));
                        }
                    }
                    changed = true;
                    passed.remove(token);
                }
            }
        }
        if (changed) {
            entries = List.copyOf(next);
            prunePassed(dimension);
        }
    }

    private boolean close(ServerLevel level, BlockPos pos, BlockState before) {
        companion.hands().use(pos);
        BlockState after = level.getBlockState(pos);
        return after.is(before.getBlock()) && !after.getValue(BlockStateProperties.OPEN);
    }

    private boolean withinReach(BlockPos pos) {
        return companion.getEyePosition().distanceToSqr(Vec3.atCenterOf(pos)) <= REACH * REACH;
    }

    private boolean doorwayOccupied(ServerLevel level, BlockPos pos) {
        AABB box = new AABB(
                pos.getX() - OCCUPIED_MARGIN,
                pos.getY() - OCCUPIED_MARGIN,
                pos.getZ() - OCCUPIED_MARGIN,
                pos.getX() + 1.0 + OCCUPIED_MARGIN,
                pos.getY() + 2.0 + OCCUPIED_MARGIN,
                pos.getZ() + 1.0 + OCCUPIED_MARGIN);
        return !level.getEntitiesOfClass(LivingEntity.class, box, entity -> entity.isAlive() && !entity.isSpectator())
                .isEmpty();
    }

    private void prunePassed(String dimension) {
        if (entries.isEmpty()) {
            passed.clear();
            return;
        }
        Set<String> live = new HashSet<>(entries.size() * 2);
        for (DoorClosePolicy.Entry entry : entries) {
            live.add(token(entry));
        }
        passed.retainAll(live);
    }

    private static String token(DoorClosePolicy.Entry entry) {
        DoorClosePolicy.Opened opened = entry.opened();
        return opened.dimension() + ":" + opened.x() + ":" + opened.y() + ":" + opened.z();
    }

    private static String token(String dimension, BlockPos pos) {
        return dimension + ":" + pos.getX() + ":" + pos.getY() + ":" + pos.getZ();
    }

    private static BlockPos lowerHalf(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (state.is(BlockTags.WOODEN_DOORS)
                && state.hasProperty(DoorBlock.HALF)
                && state.getValue(DoorBlock.HALF) == DoubleBlockHalf.UPPER) {
            return pos.below();
        }
        return pos;
    }

    private static String dimension(ServerLevel level) {
        return level.dimension().identifier().toString();
    }
}
