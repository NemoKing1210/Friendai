package dev.friendai.test;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.features.conversation.minecraft.music.CampfireMusicTask;
import dev.friendai.features.interaction.minecraft.task.EmoteTask;
import dev.friendai.features.interaction.minecraft.task.SitTask;
import dev.friendai.features.interaction.minecraft.task.TurnTask;
import dev.friendai.features.interaction.minecraft.task.WaitTask;
import dev.friendai.features.inventory.minecraft.task.ThrowItemTask;
import dev.friendai.features.navigation.minecraft.task.GoToTask;
import dev.friendai.features.navigation.minecraft.task.RelativeMoveTask;
import dev.friendai.foundation.movement.Emotes;
import dev.friendai.foundation.movement.Facing;
import dev.friendai.protocol.DecodeResult;
import dev.friendai.protocol.ProtocolCapabilities;
import dev.friendai.protocol.ProtocolView;
import dev.friendai.protocol.control.CampfireMusicProtocolCodec;
import dev.friendai.protocol.control.CampfireMusicView;
import dev.friendai.server.agent.chat.CompanionSpeaker;
import dev.friendai.server.runtime.ServerRuntime;
import dev.friendai.task.TaskContext;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.block.BreakAction;
import java.util.List;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

/** Turning, gestures, sneaking, sitting, short relative moves and tossing items. One floor band per test. */
public class BodyLanguageTests {
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void turnReachesRequestedYaw(GameTestHelper h) {
        int floor = 140;
        GameTestSupport.platformAt(h, floor, 12);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, floor + 1, 3);
        c.setYRot(0.0f);
        c.executionCoordinator().start(TurnTask.toYaw(90.0f, "west"), "turn");
        h.succeedWhen(() -> {
            float diff = Math.abs(net.minecraft.util.Mth.wrapDegrees(c.getYRot() - 90.0f));
            h.assertTrue(diff < 2.0f, "yaw was " + c.getYRot());
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void speechTurnsAnIdleCompanionTowardItsAddressee(GameTestHelper h) {
        int floor = 240;
        GameTestSupport.platformAt(h, floor, 12);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, floor + 1, 3);
        c.setYRot(0.0f);
        GameTestSupport.OnlinePlayer addressee = GameTestSupport.onlinePlayer(h, "speech-addressee", 9, floor + 1, 3);
        h.runAfterDelay(2, () -> c.noteSpokenTo(addressee.id(), 40));
        h.succeedWhen(() -> {
            float diff = Facing.difference(c.getYRot(), -90.0f);
            h.assertTrue(diff < 5.0f, "yaw was " + c.getYRot());
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void speechDoesNotTurnACompanionThatIsWorking(GameTestHelper h) {
        int floor = 250;
        GameTestSupport.platformAt(h, floor, 12);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, floor + 1, 3);
        c.setYRot(0.0f);
        GameTestSupport.OnlinePlayer addressee = GameTestSupport.onlinePlayer(h, "speech-busy", 9, floor + 1, 3);
        c.executionCoordinator().start(new WaitTask(80), "busy");
        h.runAfterDelay(2, () -> c.noteSpokenTo(addressee.id(), 40));
        h.runAfterDelay(30, () -> {
            float diff = Facing.difference(c.getYRot(), 0.0f);
            h.assertTrue(diff < 5.0f, "a working companion turned to " + c.getYRot());
            c.executionCoordinator().stop("test");
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void speechCanTurnTowardAnotherNearbyCompanion(GameTestHelper h) {
        int floor = 260;
        GameTestSupport.platformAt(h, floor, 12);
        CompanionEntity speaker = h.spawn(FriendaiEntities.COMPANION, 3, floor + 1, 3);
        speaker.setYRot(0.0f);
        CompanionEntity listener = h.spawn(FriendaiEntities.COMPANION, 9, floor + 1, 3);
        h.runAfterDelay(2, () -> speaker.noteSpokenTo(listener.getUUID(), 40));
        h.succeedWhen(() -> {
            float diff = Facing.difference(speaker.getYRot(), -90.0f);
            h.assertTrue(diff < 5.0f, "yaw was " + speaker.getYRot());
        });
    }

    /** An idle addressed sibling turns toward the teammate who spoke; an unrelated nearby body does not. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 120)
    public void aTeammateLineMakesAnIdleListenerLookAtTheSpeaker(GameTestHelper h) {
        int floor = 270;
        GameTestSupport.platformAt(h, floor, 12);
        CompanionEntity speaker = h.spawn(FriendaiEntities.COMPANION, 3, floor + 1, 3);
        CompanionEntity listener = h.spawn(FriendaiEntities.COMPANION, 9, floor + 1, 3);
        CompanionEntity bystander = h.spawn(FriendaiEntities.COMPANION, 6, floor + 1, 9);
        listener.setYRot(0.0f);
        bystander.setYRot(0.0f);
        h.runAfterDelay(2, () -> CompanionSpeaker.teammateLine(speaker, listener, "Second, could you help?", 16));
        h.runAfterDelay(20, () -> {
            float expected = Facing.yawToward(speaker.getX() - listener.getX(), speaker.getZ() - listener.getZ());
            float diff = Facing.difference(listener.getYRot(), expected);
            h.assertTrue(diff < 5.0f, "the listener looked toward the speaker: yaw " + listener.getYRot());
            float bystanderDiff = Facing.difference(bystander.getYRot(), 0.0f);
            h.assertTrue(bystanderDiff < 5.0f, "an unrelated nearby companion did not react: " + bystander.getYRot());
            h.succeed();
        });
    }

    /** A working listener keeps its task and does not turn away; the acknowledgement is cleared, not queued. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 160)
    public void aWorkingListenerKeepsItsActionInsteadOfAcknowledging(GameTestHelper h) {
        int floor = 280;
        GameTestSupport.platformAt(h, floor, 12);
        CompanionEntity speaker = h.spawn(FriendaiEntities.COMPANION, 3, floor + 1, 3);
        CompanionEntity listener = h.spawn(FriendaiEntities.COMPANION, 9, floor + 1, 3);
        listener.setYRot(0.0f);
        listener.executionCoordinator().start(new WaitTask(120), "busy");
        h.runAfterDelay(2, () -> CompanionSpeaker.teammateLine(speaker, listener, "Second, take this one?", 16));
        h.runAfterDelay(40, () -> {
            float diff = Facing.difference(listener.getYRot(), 0.0f);
            h.assertTrue(diff < 5.0f, "a working listener did not turn: " + listener.getYRot());
            h.assertFalse(listener.teammateLooking(), "no acknowledgement stayed queued while working");
            h.assertTrue(listener.executionCoordinator().current().isPresent(), "the listener kept its task");
            listener.executionCoordinator().stop("test");
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void emoteFinishesAndSneakClears(GameTestHelper h) {
        int floor = 150;
        GameTestSupport.platformAt(h, floor, 12);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, floor + 1, 3);
        c.executionCoordinator().start(new EmoteTask(Emotes.Kind.BOW), "emote");
        boolean[] crouched = {false};
        h.succeedWhen(() -> {
            if (c.getPose() == Pose.CROUCHING) {
                crouched[0] = true;
            }
            h.assertTrue(crouched[0], "a bow never crouched");
            h.assertTrue(
                    c.executionCoordinator().current().isEmpty()
                            || !"emote"
                                    .equals(c.executionCoordinator()
                                            .current()
                                            .get()
                                            .type()),
                    "emote still running");
            h.assertFalse(c.body().sneaking(), "sneak was not released after the emote");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void sitCrouchesUntilStopped(GameTestHelper h) {
        int floor = 160;
        GameTestSupport.platformAt(h, floor, 12);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, floor + 1, 3);
        c.executionCoordinator().start(new SitTask(), "sit");
        h.runAfterDelay(10, () -> {
            h.assertTrue(c.body().sitting(), "not sitting");
            h.assertTrue(c.getPose() == Pose.CROUCHING, "pose was " + c.getPose());
            c.executionCoordinator().stop("test");
        });
        h.runAfterDelay(30, () -> {
            h.assertFalse(c.body().sitting(), "still sitting after stop");
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_24, maxTicks = 200)
    public void stepMovesRelativeToFacing(GameTestHelper h) {
        int floor = 170;
        GameTestSupport.platformAt(h, floor, 20);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, floor + 1, 2);
        c.setYRot(-90.0f);
        Vec3 start = c.position();
        c.executionCoordinator()
                .start(
                        new RelativeMoveTask(
                                "step",
                                "stepping forward 5 blocks",
                                companion -> new Vec3(start.x + 5.0, start.y, start.z),
                                false),
                        "step");
        h.succeedWhen(() -> {
            double moved = c.position().x - start.x;
            h.assertTrue(moved > 4.0, "only moved " + moved + " blocks east");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void sneakingMoveReleasesSneakOnArrival(GameTestHelper h) {
        int floor = 200;
        GameTestSupport.platformAt(h, floor, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, floor + 1, 2);
        Vec3 target = new Vec3(c.getX() + 6.0, c.getY(), c.getZ());
        c.executionCoordinator().start(new GoToTask(target, true), "go_to");
        h.assertTrue(c.body().sneaking(), "the sneaking move must crouch while it walks");
        h.succeedWhen(() -> {
            h.assertFalse(isCurrent(c, "go_to"), "the sneaking move should have finished");
            h.assertFalse(c.body().sneaking(), "sneak must be released when the move ends");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void timedOutSneakingStepReleasesSneak(GameTestHelper h) {
        int floor = 220;
        GameTestSupport.platformAt(h, floor, 12);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, floor + 1, 2);
        Vec3 target = new Vec3(c.getX() + 8.0, c.getY(), c.getZ());
        var plan = new dev.friendai.task.plan.SequenceTask(
                "plan",
                List.of(new dev.friendai.task.plan.PlanEntry("go_to", context -> new GoToTask(target, true))),
                () -> 20);
        c.executionCoordinator().start(plan, "run_plan");
        boolean[] crouched = {false};
        h.succeedWhen(() -> {
            if (c.body().sneaking()) crouched[0] = true;
            h.assertFalse(isCurrent(c, "run_plan"), "the timed-out sneaking step must end the plan");
            h.assertTrue(crouched[0], "the sneaking step must crouch while it walks");
            h.assertFalse(c.body().sneaking(), "sneak must be released when the step times out");
        });
    }

    private static boolean isCurrent(CompanionEntity c, String type) {
        return c.executionCoordinator()
                .current()
                .map(task -> type.equals(task.type()))
                .orElse(false);
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void throwItemDropsItems(GameTestHelper h) {
        int floor = 180;
        GameTestSupport.platformAt(h, floor, 12);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, floor + 1, 3);
        c.inventory().addItem(new ItemStack(Items.APPLE, 3));
        ItemMatcher apple = ItemMatcher.parse("minecraft:apple").orElseThrow();
        c.executionCoordinator().start(new ThrowItemTask(apple, 2, null, ""), "throw_item");
        h.succeedWhen(() -> {
            int thrown = h
                    .getLevel()
                    .getEntitiesOfClass(ItemEntity.class, c.getBoundingBox().inflate(12.0))
                    .stream()
                    .map(ItemEntity::getItem)
                    .filter(s -> s.is(Items.APPLE))
                    .mapToInt(ItemStack::getCount)
                    .sum();
            h.assertTrue(thrown == 2, "thrown apples: " + thrown);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void waitFinishesAfterTicks(GameTestHelper h) {
        int floor = 190;
        GameTestSupport.platformAt(h, floor, 12);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, floor + 1, 3);
        c.executionCoordinator().start(new WaitTask(20), "wait");
        h.runAfterDelay(40, () -> {
            h.assertTrue(
                    c.executionCoordinator().current().isEmpty()
                            || !"wait"
                                    .equals(c.executionCoordinator()
                                            .current()
                                            .get()
                                            .type()),
                    "still waiting");
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 160)
    public void brokenBlockIsFacedByBodyAndHead(GameTestHelper h) {
        int floor = 240;
        GameTestSupport.platformAt(h, floor, 12);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, floor + 1, 2);
        c.setYRot(0.0F);
        c.setYBodyRot(0.0F);
        c.setYHeadRot(0.0F);
        c.setXRot(0.0F);
        c.inventory().addItem(new ItemStack(Items.IRON_PICKAXE));
        h.setBlock(2, floor + 1, 1, Blocks.STONE);
        BlockPos target = h.absolutePos(new BlockPos(2, floor + 1, 1));
        TaskContext context = new TaskContext(c, h.getLevel());
        BreakAction action = new BreakAction(target);
        BreakAction.State[] last = {BreakAction.State.WORKING};
        boolean[] broke = {false};
        boolean[] aligned = {false};
        int[] workingTicks = {0};
        h.onEachTick(() -> {
            if (broke[0]) {
                return;
            }
            last[0] = action.tick(context, block -> block.is(Blocks.STONE));
            if (last[0] == BreakAction.State.BROKEN || last[0] == BreakAction.State.GONE) {
                broke[0] = true;
                return;
            }
            if (++workingTicks[0] < 6) {
                return;
            }
            float body = Math.abs(net.minecraft.util.Mth.wrapDegrees(c.getYRot() - 180.0F));
            float head = Math.abs(net.minecraft.util.Mth.wrapDegrees(c.getYHeadRot() - 180.0F));
            if (body <= 30.0F && head <= 10.0F) {
                aligned[0] = true;
            }
        });
        h.succeedWhen(() -> {
            h.assertTrue(broke[0], "the block behind was not broken, last state " + last[0]);
            h.assertTrue(
                    aligned[0],
                    "body/head never settled on the block behind: yaw " + c.getYRot() + ", head " + c.getYHeadRot());
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 80)
    public void placementFacesTheClickedBlock(GameTestHelper h) {
        int floor = 260;
        GameTestSupport.platformAt(h, floor, 12);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, floor + 1, 3);
        c.setYRot(0.0F);
        c.setYBodyRot(0.0F);
        c.setYHeadRot(0.0F);
        c.setXRot(0.0F);
        BlockPos against = h.absolutePos(new BlockPos(3, floor, 1));
        c.hands().place(new ItemStack(Items.STONE), against, Direction.UP);
        h.assertFalse(
                h.getLevel().getBlockState(against.above()).isAir(), "the stone was not placed where the body looked");
        h.succeedWhen(() -> {
            float diff = Math.abs(net.minecraft.util.Mth.wrapDegrees(c.getYRot() - 180.0F));
            h.assertTrue(diff <= 15.0F, "the placement left the body facing " + c.getYRot() + ", not the clicked face");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 60)
    public void throwItemUsesBodyFacing(GameTestHelper h) {
        int floor = 250;
        GameTestSupport.platformAt(h, floor, 12);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, floor + 1, 3);
        c.setYRot(90.0F);
        c.setYBodyRot(90.0F);
        c.setYHeadRot(90.0F);
        c.setXRot(0.0F);
        c.inventory().addItem(new ItemStack(Items.APPLE));
        ItemMatcher apple = ItemMatcher.parse("minecraft:apple").orElseThrow();
        c.executionCoordinator().start(new ThrowItemTask(apple, 1, null, ""), "throw_item");
        h.succeedWhen(() -> {
            for (ItemEntity item : h.getLevel()
                    .getEntitiesOfClass(ItemEntity.class, c.getBoundingBox().inflate(6.0))) {
                if (item.getOwner() != c || !item.getItem().is(Items.APPLE)) {
                    continue;
                }
                Vec3 velocity = item.getDeltaMovement();
                h.assertTrue(
                        velocity.x < -0.05,
                        "apple left toward " + velocity + " instead of along the body yaw " + c.getYRot());
                return;
            }
            h.fail("no apple was thrown");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void theSitCommandSeatsAPlayerAndReleasesCleanly(GameTestHelper h) {
        int floor = 100;
        GameTestSupport.platformAt(h, floor, 12);
        var online = GameTestSupport.onlinePlayer(h, "sit-command", 2, floor + 1, 2, true);
        ServerPlayer player = online.player();
        h.runAfterDelay(5, () -> {
            player.setOnGround(true);
            var commands = h.getLevel().getServer().getCommands();
            commands.performPrefixedCommand(player.createCommandSourceStack(), "sit");
            h.assertTrue(player.isPassenger(), "the player should ride the seat");
            var seat = player.getVehicle();
            h.assertTrue(seat != null && !seat.isRemoved(), "the seat entity should exist");
            commands.performPrefixedCommand(player.createCommandSourceStack(), "sit");
            h.assertFalse(player.isPassenger(), "the second /sit releases the player");
            h.runAfterDelay(2, () -> {
                h.assertTrue(seat.isRemoved(), "the released seat is discarded");
                var back = h.absoluteVec(new Vec3(2, floor + 1, 2));
                player.teleportTo(back.x, back.y, back.z);
                player.setOnGround(true);
                commands.performPrefixedCommand(player.createCommandSourceStack(), "sit");
                h.assertTrue(player.isPassenger(), "the player sits again");
                h.setBlock(2, floor, 2, Blocks.AIR);
                h.succeedWhen(() -> h.assertFalse(player.isPassenger(), "removing the block releases the seat"));
            });
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 160)
    public void campfireMusicSendsAPositionalViewAndVanillaStopsIt(GameTestHelper h) {
        int floor = 110;
        GameTestSupport.platformAt(h, floor, 12);
        var online = GameTestSupport.onlinePlayer(h, "music-view", 2, floor + 1, 2, true);
        ServerPlayer owner = online.player();
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        var connections = runtime.protocolConnections();
        connections.negotiateForTest(owner, ProtocolCapabilities.friendai());
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 3, floor + 1, 3);
        companion.setOwner(owner.getUUID());
        java.util.List<byte[]> frames = new java.util.ArrayList<>();
        connections.setViewSenderForTest((player, frame) -> {
            if (player.getUUID().equals(owner.getUUID())) frames.add(frame);
        });
        try {
            var result = runtime.campfireMusic().play(companion, "another");
            h.assertTrue(result.isPresent(), "the bundled music library should select a track");
            h.assertFalse(frames.isEmpty(), "the nearby negotiated client should receive a music view");
            var decoded = CampfireMusicProtocolCodec.decode(frames.getLast());
            h.assertTrue(decoded instanceof DecodeResult.Valid<?>, "music view decodes: " + decoded);
            @SuppressWarnings("unchecked")
            ProtocolView<CampfireMusicView> view =
                    ((DecodeResult.Valid<ProtocolView<CampfireMusicView>>) decoded).value();
            h.assertTrue(view.value().playing(), "the view starts playback");
            h.assertTrue(
                    runtime.campfireMusic()
                            .current(companion.companionId().orElseThrow())
                            .isPresent(),
                    "the service remembers the playing track");
            frames.clear();
            h.assertTrue(
                    runtime.campfireMusic()
                            .play(companion, "vanilla")
                            .orElseThrow()
                            .vanilla(),
                    "vanilla is accepted");
            h.assertFalse(frames.isEmpty(), "vanilla sends a stop view");
            var stopDecoded = CampfireMusicProtocolCodec.decode(frames.getLast());
            @SuppressWarnings("unchecked")
            ProtocolView<CampfireMusicView> stop =
                    ((DecodeResult.Valid<ProtocolView<CampfireMusicView>>) stopDecoded).value();
            h.assertFalse(stop.value().playing(), "vanilla stops the custom track");
        } finally {
            connections.setViewSenderForTest(null);
            runtime.campfireMusic().stop(companion);
        }
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 160)
    public void campfireMusicTaskStopsWhenTheFireGoesOut(GameTestHelper h) {
        int floor = 120;
        GameTestSupport.platformAt(h, floor, 12);
        var online = GameTestSupport.onlinePlayer(h, "music-task", 2, floor + 1, 2, true);
        ServerPlayer owner = online.player();
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 3, floor + 1, 3);
        companion.setOwner(owner.getUUID());
        h.setBlock(4, floor + 1, 4, Blocks.CAMPFIRE);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        companion.executionCoordinator().start(new CampfireMusicTask("another"), "sit");
        h.runAfterDelay(10, () -> {
            h.assertTrue(companion.body().sitting(), "the companion should still be sitting while the fire burns");
            h.assertTrue(
                    runtime.campfireMusic()
                            .current(companion.companionId().orElseThrow())
                            .isPresent(),
                    "music is playing beside the lit campfire");
            h.setBlock(4, floor + 1, 4, Blocks.AIR);
            h.runAfterDelay(30, () -> {
                h.assertFalse(companion.body().sitting(), "the companion stood up when the fire went out");
                h.assertTrue(
                        runtime.campfireMusic()
                                .current(companion.companionId().orElseThrow())
                                .isEmpty(),
                        "music stopped when the fire went out");
                h.succeed();
            });
        });
    }
}
