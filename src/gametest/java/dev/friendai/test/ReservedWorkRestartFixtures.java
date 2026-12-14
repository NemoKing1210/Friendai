package dev.friendai.test;

import com.google.gson.JsonObject;
import dev.friendai.agent.coordination.TeamAssignment;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.execution.queue.FailurePolicy;
import dev.friendai.execution.queue.GuardAction;
import dev.friendai.execution.queue.Job;
import dev.friendai.execution.queue.QueuedStep;
import dev.friendai.features.mining.minecraft.tool.GatheringTools;
import dev.friendai.server.execution.persistence.RestoreReport;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Fixtures shared by the reserved-work restart tests in {@link TreeFellingTests} and
 * {@link CompanionDeathTests}. Helpers only: nothing here carries {@code @GameTest}, so the class is not a GameTest
 * entrypoint.
 */
final class ReservedWorkRestartFixtures {
    private ReservedWorkRestartFixtures() {}

    static BlockState persistentOakLeaves() {
        return Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true);
    }

    /**
     * A four-log oak standing on {@code relativeBase}, with persistent leaves so it does not decay during the test.
     * The position is test-relative, like every other {@link GameTestHelper} position.
     */
    static void oak(GameTestHelper h, BlockPos relativeBase) {
        for (int dy = 0; dy <= 3; dy++) h.setBlock(relativeBase.offset(0, dy, 0), Blocks.OAK_LOG);
        h.setBlock(relativeBase.offset(-1, 3, 0), persistentOakLeaves());
        h.setBlock(relativeBase.offset(1, 3, 0), persistentOakLeaves());
        h.setBlock(relativeBase.offset(0, 3, -1), persistentOakLeaves());
        h.setBlock(relativeBase.offset(0, 3, 1), persistentOakLeaves());
    }

    /** The absolute positions of the four reserved logs standing on the absolute {@code base}. */
    static List<BlockPos> column(BlockPos base) {
        List<BlockPos> out = new java.util.ArrayList<>();
        for (int dy = 0; dy <= 3; dy++) out.add(base.offset(0, dy, 0));
        return out;
    }

    /** The job one worker would queue for its reservation: the exact footprint in the job's own arguments. */
    static long reserve(CompanionEntity worker, BlockPos base, UUID owner) {
        JsonObject args = GatheringTools.assignedFellArgs(
                worker.level().dimension().identifier().toString(), base, column(base), "minecraft:oak_log");
        return worker.executionCoordinator()
                .queue()
                .addDirect(new QueuedStep(
                        "fell_tree",
                        args,
                        null,
                        List.of(),
                        GuardAction.WAIT,
                        FailurePolicy.STOP_PLAN,
                        1,
                        List.of(),
                        owner,
                        false))
                .id();
    }

    /** An independent order on the same body, which a team stop may never touch. */
    static long stay(CompanionEntity worker, UUID owner, int seconds) {
        JsonObject args = new JsonObject();
        args.addProperty("seconds", seconds);
        return worker.executionCoordinator()
                .queue()
                .addDirect(new QueuedStep(
                        "stay",
                        args,
                        null,
                        List.of(),
                        GuardAction.WAIT,
                        FailurePolicy.STOP_PLAN,
                        1,
                        List.of(),
                        owner,
                        false))
                .id();
    }

    /**
     * A body the runtime knows: owned, registered under its identity and prepared for a restore, exactly as
     * {@code CompanionManager} leaves a summoned one before the first tick.
     */
    static CompanionEntity wired(GameTestHelper h, BlockPos relativeSpot, UUID owner) {
        CompanionEntity companion =
                h.spawn(FriendaiEntities.COMPANION, relativeSpot.getX(), relativeSpot.getY(), relativeSpot.getZ());
        companion.setOwner(owner);
        CompanionManager.get(h.getLevel().getServer()).register(companion);
        GameTestSupport.runtime(h).sessions().prepareForTaskRestore(companion);
        return companion;
    }

    /** A save of the body's whole execution, taken the way a world save takes it. */
    static String save(CompanionEntity companion) {
        var persistence = GameTestSupport.runtime(companion.level().getServer()).taskPersistence();
        return persistence.encode(
                persistence.capture(companion.executionCoordinator()).orElseThrow());
    }

    /** A brand-new body of the same owner that restores {@code stored} exactly as a world load would. */
    static Loaded reload(GameTestHelper h, UUID owner, BlockPos relativeSpot, String stored) {
        var persistence = GameTestSupport.runtime(h.getLevel().getServer()).taskPersistence();
        CompanionEntity fresh =
                h.spawn(FriendaiEntities.COMPANION, relativeSpot.getX(), relativeSpot.getY(), relativeSpot.getZ());
        fresh.setOwner(owner);
        return new Loaded(
                fresh, persistence.restore(fresh, persistence.decode(stored).orElseThrow()));
    }

    /** One reloaded body and what its restore reported, so a test can read both the body and the reason. */
    record Loaded(CompanionEntity body, RestoreReport report) {}

    static Job job(CompanionEntity companion, long id) {
        return companion.executionCoordinator().queue().job(id).orElseThrow();
    }

    /** The reloaded queue's row that carries the same reservation, since a save keeps job numbers stable. */
    static Job byTarget(CompanionEntity companion, TeamAssignment.WorkTarget target) {
        return companion.executionCoordinator().queue().jobs().stream()
                .filter(job -> target.equals(TeamAssignment.targetOf(job)))
                .findFirst()
                .orElseThrow(
                        () -> new IllegalStateException("the restored queue lost the reservation for " + target.key()));
    }

    static TeamAssignment.WorkTarget targetOf(Job job) {
        TeamAssignment.WorkTarget target = TeamAssignment.targetOf(job);
        if (target == null) throw new IllegalStateException("job #" + job.id() + " names no reserved target");
        return target;
    }

    /**
     * Counts the logs of a reserved footprint that still stand. The footprint holds absolute cells, so this reads the
     * level directly; {@link GameTestHelper#getBlockState(BlockPos)} takes test-relative positions.
     */
    static int standing(GameTestHelper h, TeamAssignment.WorkTarget target) {
        int count = 0;
        for (TeamAssignment.Cell cell : target.footprint()) {
            if (h.getLevel()
                    .getBlockState(new BlockPos(cell.x(), cell.y(), cell.z()))
                    .is(Blocks.OAK_LOG)) count++;
        }
        return count;
    }

    /** Clears an absolute column of reserved logs, for the fixtures that model a tree already felled by the body. */
    static void clear(GameTestHelper h, List<BlockPos> absoluteLogs) {
        for (BlockPos log : absoluteLogs) h.getLevel().setBlockAndUpdate(log, Blocks.AIR.defaultBlockState());
    }

    static int carriedOak(CompanionEntity companion) {
        return companion.inventory().countItem(Items.OAK_LOG);
    }
}
