package dev.friendai.test;

import dev.friendai.agent.autonomy.FreeTimeSettings;
import dev.friendai.agent.autonomy.NeedKind;
import dev.friendai.agent.autonomy.PlanAdmission;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.agent.turn.LlmGateway;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.execution.queue.JobQueue;
import dev.friendai.features.inventory.minecraft.task.DepositTask;
import dev.friendai.features.places.PlaceCandidate;
import dev.friendai.foundation.diagnostics.LogEvents;
import dev.friendai.foundation.diagnostics.LogFilter;
import dev.friendai.foundation.diagnostics.LogRecord;
import dev.friendai.foundation.diagnostics.LogScan;
import dev.friendai.foundation.diagnostics.ScanLimits;
import dev.friendai.foundation.places.PlaceKind;
import dev.friendai.foundation.places.PlaceSource;
import dev.friendai.foundation.places.PlaceValues;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.server.agent.FreeTimeTickTestAccess;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.server.execution.TaskEventSink;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import io.netty.channel.embedded.EmbeddedChannel;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

public class FreeTimeTests {
    private record MockOwner(net.minecraft.server.level.ServerPlayer player, EmbeddedChannel channel) {}

    private static final class Result implements TaskEventSink {
        TaskStatus status;
        String summary;

        @Override
        public void onFinished(int id, String toolName, TaskStatus status, String summary) {
            this.status = status;
            this.summary = summary;
        }

        @Override
        public void onCancelled(int id, String toolName, String reason) {}
    }

    private static ExecutionCoordinator runner(CompanionEntity c, Result result) {
        ExecutionCoordinator r = new ExecutionCoordinator(c, () -> 300, () -> false);
        r.setEventSink(result);
        return r;
    }

    /**
     * Whether the owner's debug ring holds a durable line containing {@code text}. A projected record carries its
     * identity first ({@code plan=1 shift started: ...}), so the message is matched anywhere in the line.
     */
    private static boolean logged(GameTestHelper h, UUID owner, String text) {
        return GameTestSupport.runtime(h.getLevel().getServer())
                .sessions()
                .debug()
                .logOf(owner)
                .query(new dev.friendai.foundation.diagnostics.DebugLog.Query(
                        java.util.Set.of(dev.friendai.foundation.diagnostics.LogKind.TASK), 0, 0, 500, false))
                .stream()
                .anyMatch(entry -> entry.text().contains(text));
    }

    /** A companion with its own owner, so its place book is not shared with other tests. */
    private static CompanionEntity companion(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(UUID.randomUUID());
        return c;
    }

    private static void storagePlace(GameTestHelper h, CompanionEntity c, String name, int x, int y, int z, int r) {
        BlockPos anchor = h.absolutePos(new BlockPos(x, y, z));
        GameTestSupport.runtime(c.level().getServer())
                .placeService()
                .book(c)
                .remember(
                        new PlaceValues(
                                name,
                                PlaceKind.STORAGE,
                                "",
                                c.level().dimension().identifier().toString(),
                                new Pos(anchor.getX(), anchor.getY(), anchor.getZ()),
                                r,
                                Set.of(),
                                PlaceSource.MANUAL,
                                c.ownerUuid(),
                                ""),
                        c.level().getGameTime());
    }

    /** Drains the companion's own hunger to {@code target} without waiting for vanilla depletion. */
    private static void drainHunger(GameTestHelper h, CompanionEntity c, int target) {
        while (c.hunger().food() > target) {
            c.hunger().addExhaustion(4.0f);
            c.hunger().tick(dev.friendai.foundation.body.Difficulty.NORMAL, true, c.getHealth(), c.getMaxHealth());
        }
    }

    private static Container chest(GameTestHelper h, int x, int y, int z) {
        return (Container) h.getLevel().getBlockEntity(h.absolutePos(new BlockPos(x, y, z)));
    }

    private static int count(Container container, Item item) {
        int total = 0;
        for (int i = 0; i < container.getContainerSize(); i++) {
            if (container.getItem(i).is(item)) {
                total += container.getItem(i).getCount();
            }
        }
        return total;
    }

    private static int bag(CompanionEntity c, String id) {
        return InventoryOps.count(c.inventory(), ItemMatcher.parse(id).orElseThrow());
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void depositLikeWithLike(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        h.setBlock(6, 2, 9, Blocks.CHEST);
        chest(h, 6, 2, 6).setItem(0, new ItemStack(Items.COBBLESTONE, 1));
        CompanionEntity c = companion(h);
        storagePlace(h, c, "deposit chests", 6, 2, 7, 3);
        c.inventory().addItem(new ItemStack(Items.COBBLESTONE, 52));
        c.inventory().addItem(new ItemStack(Items.RAW_IRON, 10));
        c.inventory().addItem(new ItemStack(Items.IRON_PICKAXE));
        c.inventory().addItem(new ItemStack(Items.BREAD, 5));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new DepositTask("deposit chests", FreeTimeSettings.DEFAULT_KEEP), "deposit_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(count(chest(h, 6, 2, 6), Items.COBBLESTONE), 21, "cobblestone joins the cobble chest");
            h.assertValueEqual(count(chest(h, 6, 2, 9), Items.RAW_IRON), 10, "raw iron goes to the empty chest");
            h.assertValueEqual(bag(c, "minecraft:cobblestone"), 32, "building blocks kept");
            h.assertValueEqual(bag(c, "minecraft:iron_pickaxe"), 1, "the pickaxe is kept");
            h.assertValueEqual(bag(c, "minecraft:bread"), 4, "food for 20 points is kept");
            h.assertValueEqual(bag(c, "minecraft:raw_iron"), 0, "ore is deposited");
        });
    }

    /** Finishes on its first tick, like a quick owner order. */
    private static final class QuickTask implements dev.friendai.task.Task {
        @Override
        public String type() {
            return "quick";
        }

        @Override
        public void start(dev.friendai.task.TaskContext c) {}

        @Override
        public TaskStatus tick(dev.friendai.task.TaskContext c) {
            return TaskStatus.SUCCESS;
        }

        @Override
        public void stop(dev.friendai.task.TaskContext c) {}

        @Override
        public String describe() {
            return "quick";
        }

        @Override
        public String resultSummary() {
            return "done";
        }
    }

    @GameTest(maxTicks = 200)
    public void marker(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = companion(h);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        var stay = new dev.friendai.execution.queue.QueuedStep(
                "stay",
                new com.google.gson.JsonObject(),
                null,
                java.util.List.of(),
                dev.friendai.execution.queue.GuardAction.WAIT,
                dev.friendai.execution.queue.FailurePolicy.ASK,
                1,
                java.util.List.of());
        long plan = runner.enqueuePlan(
                "free time",
                java.util.List.of(stay),
                java.util.List.of(ctx -> new dev.friendai.features.navigation.minecraft.task.StayTask()),
                new dev.friendai.execution.queue.PlanOptions(-10, dev.friendai.execution.queue.FailurePolicy.ASK, 0));
        runner.markAutonomousPlan(plan);
        runner.tick();
        h.assertTrue(runner.autonomousActive(), "the free-time job runs");
        runner.start(new QuickTask(), "quick");
        h.assertTrue(!runner.autonomousActive(), "an owner order is not free time");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(runner.autonomousActive(), "the free-time job resumes after the owner order");
            runner.unmarkAutonomousPlan(plan);
            h.assertTrue(!runner.autonomousActive(), "an unmarked plan is not free time");
            runner.markAutonomousPlan(plan);
        });
    }

    @GameTest
    public void deniedToolsAreRefused(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = companion(h);
        var builtins = dev.friendai.server.agent.tools.FriendaiTools.build(
                () -> 16, dev.friendai.features.memory.minecraft.tool.MemoryAccess.DISABLED);
        var args = com.google.gson.JsonParser.parseString(
                        "{\"goal\":\"g\",\"priority\":-10,\"steps\":[{\"tool\":\"stay\"},{\"tool\":\"attack_player\","
                                + "\"args\":\"{\\\"player\\\":\\\"x\\\"}\"}]}")
                .getAsJsonObject();
        var caller = new dev.friendai.execution.tool.Caller(
                c.ownerUuid(), "owner", dev.friendai.execution.tool.AccessLevel.OWNER);
        var refused =
                GameTestToolRegistry.addPlan(c, caller, args, builtins.plannable(), false, Set.of("attack_player"));
        h.assertTrue(refused.error(), "a denied step must be refused: " + refused.content());
        h.assertTrue(refused.content().contains("attack_player is not allowed in free time"), refused.content());
        h.assertValueEqual(c.executionCoordinator().queue().planCount(), 0, "nothing queued");
        var ok = GameTestToolRegistry.addPlan(
                c,
                caller,
                com.google.gson.JsonParser.parseString(
                                "{\"goal\":\"g\",\"priority\":-10,\"steps\":[{\"tool\":\"stay\"}]}")
                        .getAsJsonObject(),
                builtins.taskTools(),
                false,
                Set.of("attack_player"));
        h.assertTrue(!ok.error(), "an allowed plan is queued: " + ok.content());
        h.assertValueEqual(c.executionCoordinator().queue().plans().getFirst().priority(), -10, "free-time priority");
        h.succeed();
    }

    private static dev.friendai.server.agent.FreeTimeDriver driver(GameTestHelper h) {
        return GameTestSupport.runtime(h.getLevel().getServer()).sessions().freeTime();
    }

    /** A registered companion, so the server's free-time tick sees it. */
    private static CompanionEntity registered(GameTestHelper h, UUID owner) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(owner);
        dev.friendai.entity.CompanionManager.get(h.getLevel().getServer()).register(c);
        return c;
    }

    private static MockOwner mockOwner(GameTestHelper h) {
        var online = GameTestSupport.onlinePlayer(h, "free-time", 3, 2, 3, true);
        return new MockOwner(online.player(), online.channel());
    }

    private static List<Component> drainSystemMessages(EmbeddedChannel channel) {
        List<Component> messages = new ArrayList<>();
        Object packet;
        while ((packet = channel.outboundMessages().poll()) != null) {
            if (packet instanceof ClientboundSystemChatPacket chat) {
                messages.add(chat.content());
            }
        }
        return messages;
    }

    private static boolean containsTranslation(Component component, String key) {
        if (component.getContents() instanceof TranslatableContents translated
                && translated.getKey().equals(key)) {
            return true;
        }
        return component.getSiblings().stream().anyMatch(sibling -> containsTranslation(sibling, key));
    }

    /** Queues a free-time shift by hand: one plan the driver owns, the way a reflex would. */
    private static long shiftPlan(GameTestHelper h, CompanionEntity c, String steps) {
        return shiftPlan(h, c, steps, NeedKind.EXPLORE, Long.MAX_VALUE);
    }

    private static long shiftPlan(GameTestHelper h, CompanionEntity c, String steps, NeedKind need, long deadline) {
        var builtins = dev.friendai.server.agent.tools.FriendaiTools.build(
                () -> 16, dev.friendai.features.memory.minecraft.tool.MemoryAccess.DISABLED);
        var caller = new dev.friendai.execution.tool.Caller(
                c.ownerUuid(), "", dev.friendai.execution.tool.AccessLevel.OWNER);
        var result = GameTestToolRegistry.addPlan(
                c,
                caller,
                com.google.gson.JsonParser.parseString("{\"goal\":\""
                                + dev.friendai.server.agent.FreeTimeDriver.PLAN_PREFIX + "test\",\"priority\":-10,"
                                + "\"on_failure\":\"stop_plan\",\"steps\":" + steps + "}")
                        .getAsJsonObject(),
                builtins.taskTools(),
                false,
                Set.of());
        h.assertTrue(!result.error(), result.content());
        // The queue may settle a plan whose work starts at once and finishes inside the enqueue, so its own record
        // can already be terminal by the time the helper links the shift; the id in the reply is the plan either way.
        long plan = queuePlanId(result.content())
                .orElseGet(() -> c.executionCoordinator().queue().plans().stream()
                        .mapToLong(dev.friendai.execution.queue.PlanRecord::id)
                        .max()
                        .orElseThrow());
        c.executionCoordinator().markAutonomousPlan(plan);
        // The same classification the runtime registers, so a plan that builds is judged as one.
        c.executionCoordinator().setBuildTools(builtins.taskTools());
        var service = GameTestSupport.runtime(h.getLevel().getServer()).freeTime();
        service.beginShift(
                c.ownerUuid(), c.companionId().orElseThrow(), "test", List.of(), "", need, true, 0, deadline);
        service.linkPlan(c.ownerUuid(), plan);
        return plan;
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void unloadReflex(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        UUID owner = UUID.randomUUID();
        var brains = GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        brains.setGatewayOverride(owner, (system, messages, tools) -> {
            throw new AssertionError("a reflex must not ask the model");
        });
        CompanionEntity c = registered(h, owner);
        storagePlace(h, c, "unload chest", 6, 2, 6, 2);
        for (int i = 0; i < 25; i++) {
            c.inventory().setItem(i, new ItemStack(Items.ANDESITE, 64));
        }
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        h.succeedWhen(() -> {
            h.assertTrue(count(chest(h, 6, 2, 6), Items.ANDESITE) > 0, "the reflex deposits the loot");
            driver(h).stop(owner, "test over");
        });
    }

    @GameTest(environment = "friendai-gametest:free_time_daylight", structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void lookaheadStartsAPreparedIdleReflexWithoutADecisionWait(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        storagePlace(h, c, "unload chest", 6, 2, 6, 2);
        for (int i = 0; i < 25; i++) {
            c.inventory().setItem(i, new ItemStack(Items.ANDESITE, 64));
        }
        var driver = driver(h);
        long now = System.currentTimeMillis();
        driver.ownerActivity(owner, now - 290_000L);
        FreeTimeTickTestAccess.lookahead(driver, now);
        FreeTimeTickTestAccess.tick(driver, c, now + 11_000L);
        var state = driver.state(owner);
        h.assertTrue(state.on(), "idle start turned free time on: " + state);
        h.assertTrue(state.shift() != null, "the prepared reflex shift started at the idle boundary: " + state);
        h.assertTrue(state.shift().planId() != 0, "the shift plan is linked: " + state.shift());
        h.assertTrue(!state.awaitingChoice(), "no director choice was waited for: " + state);
        var facts = c.executionCoordinator().loopMetrics().facts(System.currentTimeMillis());
        h.assertValueEqual("1", facts.get("preparedPlan.hit"), "the prepared template was hit");
        driver.stop(owner, "test over");
        h.succeed();
    }

    @GameTest(environment = "friendai-gametest:free_time_daylight", structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void lookaheadMissedPrepStartsADeterministicReflexAtIdleBoundary(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        storagePlace(h, c, "unload chest", 6, 2, 6, 2);
        for (int i = 0; i < 25; i++) {
            c.inventory().setItem(i, new ItemStack(Items.ANDESITE, 64));
        }
        var driver = driver(h);
        long now = System.currentTimeMillis();
        driver.ownerActivity(owner, now - 290_000L);
        // No lookahead tick ran: the idle start itself must still queue the deterministic reflex at once.
        FreeTimeTickTestAccess.tick(driver, c, now + 11_000L);
        var state = driver.state(owner);
        h.assertTrue(state.on() && state.shift() != null, "the reflex shift started at idle start: " + state);
        h.assertTrue(state.shift().planId() != 0, "the reflex plan is linked: " + state.shift());
        var facts = c.executionCoordinator().loopMetrics().facts(System.currentTimeMillis());
        h.assertValueEqual("1", facts.get("preparedPlan.missed"), "the missed preparation is counted");
        h.assertValueEqual("0", facts.get("preparedPlan.hit"), "no prepared template was claimed");
        driver.stop(owner, "test over");
        h.succeed();
    }

    @GameTest(environment = "friendai-gametest:free_time_daylight", structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void lookaheadStartsTheNextDeterministicShiftAtItsBoundary(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        storagePlace(h, c, "unload chest", 6, 2, 6, 2);
        for (int i = 0; i < 25; i++) {
            c.inventory().setItem(i, new ItemStack(Items.ANDESITE, 64));
        }
        var driver = driver(h);
        long now = System.currentTimeMillis();
        driver.start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        driver.ownerActivity(owner, now - 120_000L);
        long firstPlan =
                shiftPlan(h, c, "[{\"tool\":\"wait\",\"args\":{\"seconds\":5}}]", NeedKind.EXPLORE, now + 300_000L);
        FreeTimeTickTestAccess.lookahead(driver, now);
        var runner = c.executionCoordinator();
        for (int i = 0; i < 110; i++) runner.tick();
        var state = driver.state(owner);
        h.assertTrue(state.shift() != null, "the next shift started on the plan boundary: " + state.history());
        h.assertTrue(
                state.shift().planId() != 0 && state.shift().planId() != firstPlan,
                "the new shift has its own plan: " + state.shift());
        var facts = runner.loopMetrics().facts(System.currentTimeMillis());
        h.assertValueEqual("1", facts.get("preparedPlan.hit"), "the prepared template was hit");
        driver.stop(owner, "test over");
        h.succeed();
    }

    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void aSiblingWithAnEmptyQueueCannotCloseAnotherCompanionsShift(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        MockOwner owner = mockOwner(h);
        var manager = GameTestSupport.runtime(h).companions();
        CompanionEntity leader = manager.summon(owner.player());
        CompanionEntity worker = manager.create(owner.player(), "Scout").body().orElseThrow();
        var freeTime = driver(h);
        freeTime.start(worker, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        long plan = shiftPlan(h, worker, "[{\"tool\":\"stay\"}]");

        FreeTimeTickTestAccess.tick(freeTime, leader, System.currentTimeMillis());

        var stillWorking = freeTime.state(worker.ownerUuid());
        h.assertTrue(stillWorking.shift() != null, "the sibling's idle tick cannot end the shift");
        h.assertValueEqual(stillWorking.shift().planId(), plan, "the worker still owns the shift plan");
        h.assertTrue(stillWorking.history().isEmpty(), "there is no false failed report");

        freeTime.stop(worker.ownerUuid(), "test over");
        h.assertTrue(
                worker.executionCoordinator().queue().plan(plan).isEmpty(),
                "owner stop cancels the worker's actual plan");
        h.succeed();
    }

    @GameTest(maxTicks = 400)
    public void ownerOrderPauses(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        UUID owner = mockOwner(h).player().getUUID();
        CompanionEntity c = registered(h, owner);
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        long plan = shiftPlan(h, c, "[{\"tool\":\"stay\"}]");
        c.executionCoordinator().tick();
        h.assertTrue(c.executionCoordinator().autonomousActive(), "the free-time job runs");
        c.executionCoordinator().start(new QuickTask(), "quick");
        h.assertTrue(!c.executionCoordinator().autonomousActive(), "the owner order runs first");
        h.succeedWhen(() -> {
            h.assertTrue(c.executionCoordinator().autonomousActive(), "the free-time job resumes");
            var shift = driver(h).state(owner).shift();
            h.assertTrue(shift != null && shift.planId() == plan, "the shift is kept: " + shift);
            driver(h).stop(owner, "test over");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void anUpdatedMineFollowsTheNewDig(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = companion(h);
        var places = GameTestSupport.runtime(c.level().getServer()).placeService();
        String dimension = c.level().dimension().identifier().toString();
        BlockPos first = h.absolutePos(new BlockPos(4, 70, 4));
        BlockPos second = h.absolutePos(new BlockPos(4, 66, 4));
        places.autoRegister(
                c,
                new PlaceCandidate(
                        PlaceKind.MINE,
                        "stone",
                        "",
                        dimension,
                        new Pos(first.getX(), first.getY(), first.getZ()),
                        2,
                        PlaceSource.MINE,
                        1,
                        1));
        places.autoRegister(
                c,
                new PlaceCandidate(
                        PlaceKind.MINE,
                        "stone",
                        "",
                        dimension,
                        new Pos(second.getX(), second.getY(), second.getZ()),
                        2,
                        PlaceSource.MINE,
                        4,
                        0));
        var mine = places.book(c).all().stream()
                .filter(place -> place.kind() == PlaceKind.MINE)
                .findFirst()
                .orElseThrow();
        h.assertValueEqual(4, mine.below(), "the updated mine follows the new dig: below");
        h.assertValueEqual(0, mine.above(), "the updated mine follows the new dig: above");
        h.succeed();
    }

    /** A shift states its purpose, budget and stop condition while it runs, and the audit records how it ended. */
    @GameTest(maxTicks = 400)
    public void ownerPauseStopsTheShift(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        UUID owner = mockOwner(h).player().getUUID();
        CompanionEntity c = registered(h, owner);
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        long plan = shiftPlan(h, c, "[{\"tool\":\"stay\"}]");
        var shift = driver(h).state(owner).shift();
        h.assertTrue(shift != null && shift.planId() == plan, "the shift is open: " + shift);
        h.assertValueEqual(shift.purpose(), "exploring", "the shift states what it is for");
        h.assertTrue(!shift.budget().isBlank(), "the shift states its budget: " + shift.budget());
        h.assertValueEqual(
                shift.stopWhen(),
                dev.friendai.agent.autonomy.ShiftStopWhen.DONE,
                "the shift states what ends it by itself");
        c.executionCoordinator().setManualPause(true);
        h.succeedWhen(() -> {
            var state = driver(h).state(owner);
            h.assertTrue(state.shift() == null, "the owner's pause ends the shift: " + state.shift());
            h.assertTrue(state.on(), "free time stays on until the owner says otherwise");
            h.assertValueEqual(
                    state.history().get(0).stopWhen(),
                    dev.friendai.agent.autonomy.ShiftStopWhen.OWNER_PAUSED,
                    "the audit records why it stopped");
            h.assertTrue(
                    c.executionCoordinator().queue().plan(plan).isEmpty()
                            || c.executionCoordinator().queue().planStatus(plan)
                                    != dev.friendai.execution.queue.PlanStatus.ACTIVE,
                    "the shift plan is released");
            h.assertTrue(logged(h, owner, "shift ended:"), "the shift end is written to the log: " + state);
            driver(h).stop(owner, "test over");
        });
    }

    /**
     * A shift that runs out on its deadline while its plan is still being drafted releases that request: the provider
     * is told to stop retrying and the next eligible shift asks for work again instead of waiting on a slot nothing
     * can fill.
     */
    @GameTest(environment = "friendai-gametest:free_time_daylight", maxTicks = 400)
    public void aTimedOutShiftReleasesItsPlannerRequest(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        var brains = GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        var held = heldPlan(brains, owner);
        var driver = driver(h);
        long start = System.currentTimeMillis() + 60_000;
        driver.start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        FreeTimeTickTestAccess.tick(driver, c, start);
        h.assertTrue(driver.state(owner).awaitingChoice(), "the director is asked to choose");
        // The shift's need is hunger although the companion is fed, so its end leaves the agenda free for a director.
        var chosen = driver.choose(c, "practise jumping", List.of(), "", 5, "HUNGER");
        h.assertTrue(!chosen.error(), chosen.content());
        h.assertTrue(FreeTimeTickTestAccess.planningInFlight(driver, owner), "the shift waits for its plan");

        FreeTimeTickTestAccess.tick(driver, c, start + 400_000); // well past the five-minute shift the choice began
        var expired = driver.state(owner);
        h.assertTrue(expired.shift() == null, "the shift ends on its deadline: " + expired);
        h.assertTrue(lastStopped(held), "the draft in flight is told to stop");
        h.assertFalse(FreeTimeTickTestAccess.planningInFlight(driver, owner), "the planning slot is free");

        FreeTimeTickTestAccess.tick(driver, c, start + 401_000);
        h.assertTrue(driver.state(owner).awaitingChoice(), "the next eligible shift is asked for at once");
        driver.stop(owner, "test over");
        h.succeed();
    }

    /** The owner's pause ends a shift whose plan is still being drafted, and releases that request with it. */
    @GameTest(environment = "friendai-gametest:free_time_daylight", maxTicks = 400)
    public void aPausedShiftReleasesItsPlannerRequest(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        var brains = GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        var held = heldPlan(brains, owner);
        var driver = driver(h);
        long start = System.currentTimeMillis() + 60_000;
        driver.start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        FreeTimeTickTestAccess.tick(driver, c, start);
        h.assertTrue(driver.state(owner).awaitingChoice(), "the director is asked to choose");
        var chosen = driver.choose(c, "practise jumping", List.of(), "", 5, "HUNGER");
        h.assertTrue(!chosen.error(), chosen.content());
        h.assertTrue(FreeTimeTickTestAccess.planningInFlight(driver, owner), "the shift waits for its plan");

        c.executionCoordinator().setManualPause(true);
        FreeTimeTickTestAccess.tick(driver, c, start + 1_000);
        var paused = driver.state(owner);
        h.assertTrue(paused.shift() == null, "the pause ends the shift: " + paused);
        h.assertValueEqual(
                paused.history().getFirst().stopWhen(),
                dev.friendai.agent.autonomy.ShiftStopWhen.OWNER_PAUSED,
                "the audit records why it stopped");
        h.assertTrue(lastStopped(held), "the draft in flight is told to stop");
        h.assertFalse(FreeTimeTickTestAccess.planningInFlight(driver, owner), "the planning slot is free");
        driver.stop(owner, "test over");
        h.succeed();
    }

    /** Work the queue already holds is not started again: the guard refuses it and records the reason. */
    @GameTest(maxTicks = 200)
    public void queuedWorkIsNotStartedTwice(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        UUID owner = mockOwner(h).player().getUUID();
        CompanionEntity c = registered(h, owner);
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        shiftPlan(h, c, "[{\"tool\":\"stay\"}]");
        var held = driver(h)
                .refusalToStart(
                        c,
                        false,
                        java.util.List.of(
                                new dev.friendai.agent.autonomy.ReflexStep("stay", new com.google.gson.JsonObject())));
        h.assertTrue(held.isPresent(), "a queued stay is not started again");
        h.assertTrue(held.get().contains("stay"), held.get());
        h.assertTrue(
                driver(h).status(owner).next().startsWith("held: "),
                "the refusal reason is recorded: " + driver(h).status(owner).next());
        h.assertTrue(
                driver(h)
                        .refusalToStart(
                                c,
                                false,
                                java.util.List.of(new dev.friendai.agent.autonomy.ReflexStep(
                                        "jump", new com.google.gson.JsonObject())))
                        .isEmpty(),
                "unrelated work may start");
        driver(h).stop(owner, "test over");
        h.succeed();
    }

    /**
     * The owner coming back does not stop a shift by itself: free time has no distance leash and keeps working with
     * the owner standing next to the companion. The owner's return order does stop it: the brain's {@code stop} call
     * ends free time, releases the shift's plan and leaves the companion under the owner's orders.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void theOwnersReturnOrderStopsTheShift(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var player = GameTestSupport.mockPlayerAt(h, 12, 2, 12);
        UUID owner = player.getUUID();
        var brains = GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        brains.setGatewayOverride(
                owner,
                (system, messages, tools) ->
                        CompletableFuture.failedFuture(new IllegalStateException("no model in tests")));
        CompanionEntity c = registered(h, owner);
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        long plan = shiftPlan(h, c, "[{\"tool\":\"stay\"}]");
        c.executionCoordinator().tick();
        h.assertTrue(
                c.executionCoordinator().autonomousActive(),
                "the shift job runs: " + c.executionCoordinator().currentToolName());
        // The owner walks back to the companion and stands beside it.
        BlockPos near = h.absolutePos(new BlockPos(3, 2, 3));
        player.teleportTo(near.getX() + 0.5, near.getY(), near.getZ() + 0.5);
        int[] ticks = {0};
        h.succeedWhen(() -> {
            ticks[0]++;
            if (ticks[0] == 40) {
                h.assertTrue(
                        driver(h).state(owner).on(),
                        "the owner standing nearby must not stop the shift: "
                                + driver(h).state(owner));
                h.assertTrue(driver(h).state(owner).shift() != null, "the shift is still open");
                brains.setGatewayOverride(owner, new ToolScript("stop", "{}"));
                brains.post(
                        owner,
                        new BrainEvent.PlayerSaid(
                                owner, "Steve", "that is enough, come back to me", BrainEvent.Source.CHAT));
            }
            h.assertTrue(ticks[0] > 40, "waiting for the owner's order");
            var state = driver(h).state(owner);
            h.assertTrue(!state.on(), "the owner's order ends free time");
            h.assertTrue(state.shift() == null, "the shift is closed: " + state.shift());
            h.assertTrue(
                    c.executionCoordinator().queue().plan(plan).isEmpty()
                            || c.executionCoordinator().queue().planStatus(plan)
                                    != dev.friendai.execution.queue.PlanStatus.ACTIVE,
                    "the shift plan is released");
            h.assertTrue(
                    state.history().stream().anyMatch(record -> record.summary().contains("owner asked to stop")),
                    "the owner's order is what ended it: " + state.history());
            h.assertTrue(
                    !c.executionCoordinator().autonomousActive(),
                    "no free-time work runs after the order: "
                            + c.executionCoordinator().currentToolName());
        });
    }

    @GameTest(maxTicks = 200)
    public void stopEnds(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        UUID owner = UUID.randomUUID();
        CompanionEntity c = registered(h, owner);
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        long plan = shiftPlan(h, c, "[{\"tool\":\"stay\"}]");
        var caller = new dev.friendai.execution.tool.Caller(owner, "", dev.friendai.execution.tool.AccessLevel.OWNER);
        var builtins = dev.friendai.server.agent.tools.FriendaiTools.build(
                () -> 16, dev.friendai.features.memory.minecraft.tool.MemoryAccess.DISABLED);
        GameTestToolRegistry.addPlan(
                c,
                caller,
                com.google.gson.JsonParser.parseString("{\"goal\":\"owner\",\"steps\":[{\"tool\":\"stay\"}]}")
                        .getAsJsonObject(),
                builtins.taskTools(),
                true,
                Set.of());
        long ownerPlan = c.executionCoordinator().queue().plans().stream()
                .mapToLong(dev.friendai.execution.queue.PlanRecord::id)
                .max()
                .orElseThrow();
        driver(h).stop(owner, "owner asked to stop");
        h.assertTrue(!driver(h).state(owner).on(), "free time is off");
        h.assertTrue(
                c.executionCoordinator().queue().plan(plan).isEmpty()
                        || c.executionCoordinator().queue().planStatus(plan)
                                != dev.friendai.execution.queue.PlanStatus.ACTIVE,
                "the shift plan is cancelled");
        h.assertTrue(c.executionCoordinator().queue().plan(ownerPlan).isPresent(), "the owner plan is untouched");
        h.assertValueEqual(driver(h).state(owner).history().get(0).summary(), "owner asked to stop", "record");
        h.succeed();
    }

    @GameTest(maxTicks = 200)
    public void idleStart(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        MockOwner ownerPlayer = mockOwner(h);
        UUID owner = ownerPlayer.player().getUUID();
        var brains = GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        List<String> prompts = Collections.synchronizedList(new ArrayList<>());
        brains.setGatewayOverride(owner, (system, messages, tools) -> {
            prompts.add(messages.toString());
            return CompletableFuture.completedFuture(
                    new LlmResponse("I'll look around on my own.", List.of(), StopReason.END, new Usage(0, 0)));
        });
        drainSystemMessages(ownerPlayer.channel());
        CompanionEntity c = registered(h, owner);
        driver(h).ownerActivity(owner, System.currentTimeMillis() - 6 * 60_000L);
        h.succeedWhen(() -> {
            var state = driver(h).state(owner);
            h.assertTrue(state.on(), "free time starts after the idle spell");
            h.assertValueEqual(state.origin(), dev.friendai.agent.autonomy.FreeTime.Origin.IDLE, "origin");
            synchronized (prompts) {
                h.assertTrue(
                        prompts.stream().anyMatch(text -> text.contains("free time has started")),
                        "the live turn carries the structured free-time fact: " + prompts);
            }
            ownerPlayer.channel().flushOutbound();
            List<Component> messages = drainSystemMessages(ownerPlayer.channel());
            h.assertTrue(
                    messages.stream().anyMatch(m -> m.getString().contains("I'll look around on my own.")),
                    "the owner hears the model-authored acknowledgement: " + messages);
            h.assertTrue(
                    messages.stream().noneMatch(m -> containsTranslation(m, "friendai.freetime.idle_start")),
                    "no fixed idle_start line is posted: " + messages);
            driver(h).stop(owner, "test over");
        });
    }

    @GameTest(
            environment = "friendai-gametest:free_time_autonomous",
            structure = GameTestArenas.ARENA_16,
            maxTicks = 200)
    public void autonomousIdleStartsFreeTimeWithoutAskingTheOwner(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        MockOwner ownerPlayer = mockOwner(h);
        UUID owner = ownerPlayer.player().getUUID();
        var runtime = GameTestSupport.runtime(h.getLevel().getServer());
        var config = runtime.config();
        config.agent.initiative = "autonomous";
        config.freeTime.enabled = true;
        config.freeTime.idleStart = true;
        runtime.applyConfig(config);
        var brains = runtime.sessions();
        List<String> prompts = Collections.synchronizedList(new ArrayList<>());
        brains.setGatewayOverride(owner, (system, messages, tools) -> {
            prompts.add(messages.toString());
            return CompletableFuture.completedFuture(
                    new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0)));
        });
        registered(h, owner);
        driver(h).ownerActivity(owner, System.currentTimeMillis() - 2 * 60_000L - 5_000L);

        h.succeedWhen(() -> {
            var state = driver(h).state(owner);
            h.assertTrue(state.on(), "an autonomous companion starts free time after its shorter idle wait");
            h.assertValueEqual(state.origin(), dev.friendai.agent.autonomy.FreeTime.Origin.IDLE, "origin");
            synchronized (prompts) {
                h.assertTrue(
                        prompts.stream().anyMatch(text -> text.contains("free time has started")),
                        "free time announces its own start: " + prompts);
                h.assertTrue(
                        prompts.stream().noneMatch(text -> text.contains("you have no goal and nothing queued")),
                        "it does not ask the owner what to do: " + prompts);
            }
            driver(h).stop(owner, "test over");
        });
    }

    /**
     * The report that started item 16: a shift is running, the owner says "don't follow me", and the companion never
     * works again. A stay must hold the job, not lose it, and must end by itself.
     */
    @GameTest(maxTicks = 600)
    public void stayDuringAShiftHoldsThenResumes(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        UUID owner = mockOwner(h).player().getUUID();
        CompanionEntity c = registered(h, owner);
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        long plan = shiftPlan(h, c, "[{\"tool\":\"jump\",\"args\":\"{}\"}]");
        c.executionCoordinator().tick();
        h.assertTrue(
                c.executionCoordinator().autonomousActive(),
                "the shift job runs: " + c.executionCoordinator().currentToolName());
        c.executionCoordinator().interrupt(new dev.friendai.features.navigation.minecraft.task.StayTask(40), "stay");
        h.assertTrue(c.executionCoordinator().movementOrderActive(), "the stay is a movement order, not owner work");
        h.assertTrue(!c.executionCoordinator().busyWithOther(), "a movement order is not work in the way");
        h.assertTrue(c.executionCoordinator().queue().plan(plan).isPresent(), "the held plan is still queued");
        var shift = driver(h).state(owner).shift();
        h.assertTrue(shift != null && shift.planId() == plan, "the shift is kept, not closed: " + shift);
        h.succeedWhen(() -> {
            c.executionCoordinator().tick();
            h.assertTrue(!c.executionCoordinator().movementOrderActive(), "the stay ends at its timeout");
            h.assertTrue(
                    c.executionCoordinator().autonomousActive(),
                    "the shift job resumes after the stay: "
                            + c.executionCoordinator().currentToolName());
            h.assertTrue(driver(h).state(owner).on(), "free time is still on");
            driver(h).stop(owner, "test over");
        });
    }

    /** "Don't follow me" switches the idle walk off and the choice is stored with the owner, not the entity. */
    @GameTest
    public void followModeGatesTheDefaultWalk(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = companion(h);
        c.setFollowMode(false);
        h.assertTrue(!c.followMode(), "the owner's choice is stored");
        h.assertTrue(!c.mayFollowOwner(), "a companion told not to follow stays put");
        c.executionCoordinator().tick();
        h.assertTrue(
                !c.executionCoordinator().currentIsDefaultActivity(),
                "no default follow starts: " + c.executionCoordinator().currentToolName());
        h.assertTrue(
                dev.friendai.entity.CompanionLifeData.get(h.getLevel().getServer())
                                .followModeChoice(c.ownerUuid())
                                .orElseThrow()
                        == Boolean.FALSE,
                "per-owner, so it survives a relog");
        c.setFollowMode(true);
        h.assertTrue(c.followMode(), "the switch turns back on");
        h.assertTrue(c.mayFollowOwner(), "following is allowed again");
        c.executionCoordinator().tick();
        h.assertTrue(c.executionCoordinator().currentIsDefaultActivity(), "the default follow is back");
        h.succeed();
    }

    /** "Come back" must turn following on even when free time was already off. */
    @GameTest(maxTicks = 200)
    public void endFreeTimeBringsTheCompanionBack(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        c.setFollowMode(false);
        h.assertTrue(!c.followMode(), "following is off");
        var result =
                GameTestSupport.runtime(h.getLevel().getServer()).sessions().runTool(owner, "end_free_time", "{}");
        h.assertTrue(!result.error(), result.content());
        h.assertTrue(c.followMode(), "the order to come back turns following on: " + result.content());
        h.succeed();
    }

    private static dev.friendai.agent.plan.PlanProposal jumpPlan() {
        var step = new dev.friendai.execution.queue.QueuedStep(
                "jump",
                new com.google.gson.JsonObject(),
                null,
                java.util.List.of(),
                dev.friendai.execution.queue.GuardAction.WAIT,
                null,
                1,
                java.util.List.of());
        return new dev.friendai.agent.plan.PlanProposal(
                new dev.friendai.execution.queue.PlanDefinition(java.util.List.of(
                        new dev.friendai.execution.queue.PlanNode.Action(step),
                        new dev.friendai.execution.queue.PlanNode.Action(step))),
                com.google.gson.JsonParser.parseString(
                                "[{\"tool\":\"jump\",\"args\":\"{}\"},{\"tool\":\"jump\"," + "\"args\":\"{}\"}]")
                        .getAsJsonArray(),
                "",
                "");
    }

    /** A plan the production queue accepts, so a stale reply is visible as a queued plan. */
    private static dev.friendai.agent.plan.PlanProposal stayPlan() {
        var step = new dev.friendai.execution.queue.QueuedStep(
                "stay",
                new com.google.gson.JsonObject(),
                null,
                java.util.List.of(),
                dev.friendai.execution.queue.GuardAction.WAIT,
                null,
                1,
                java.util.List.of());
        return new dev.friendai.agent.plan.PlanProposal(
                new dev.friendai.execution.queue.PlanDefinition(
                        java.util.List.of(new dev.friendai.execution.queue.PlanNode.Action(step))),
                com.google.gson.JsonParser.parseString("[{\"tool\":\"stay\",\"args\":\"{}\"}]")
                        .getAsJsonArray(),
                "",
                "");
    }

    /** A proposal whose only visit to one place sits behind a conditional, so the top-level nodes say nothing. */
    private static dev.friendai.agent.plan.PlanProposal nestedVisitPlan(String place) {
        var nested = new dev.friendai.execution.queue.QueuedStep(
                "go_to_place",
                argsOf("name", place),
                null,
                java.util.List.of(),
                dev.friendai.execution.queue.GuardAction.WAIT,
                null,
                1,
                java.util.List.of());
        var shelter = new dev.friendai.execution.queue.QueuedStep(
                "go_to_place",
                argsOf("name", "nested shelter"),
                null,
                java.util.List.of(),
                dev.friendai.execution.queue.GuardAction.WAIT,
                null,
                1,
                java.util.List.of());
        return new dev.friendai.agent.plan.PlanProposal(
                new dev.friendai.execution.queue.PlanDefinition(
                        java.util.List.of(new dev.friendai.execution.queue.PlanNode.Conditional(
                                new dev.friendai.execution.queue.Guard.HasItem("minecraft:oak_planks", 64),
                                java.util.List.of(new dev.friendai.execution.queue.PlanNode.Action(shelter)),
                                java.util.List.of(new dev.friendai.execution.queue.PlanNode.Action(nested))))),
                // No planks in hand, so the else arm runs now and only the nesting hides the walk the queue holds.
                com.google.gson.JsonParser.parseString("[{\"when\":{\"type\":\"has_item\","
                                + "\"item\":\"minecraft:oak_planks\",\"count\":64},"
                                + "\"then\":[{\"tool\":\"go_to_place\",\"args\":"
                                + "\"{\\\"name\\\":\\\"nested shelter\\\"}\"}],"
                                + "\"else\":[{\"tool\":\"go_to_place\",\"args\":"
                                + "\"{\\\"name\\\":\\\"" + place + "\\\"}\"}]}]")
                        .getAsJsonArray(),
                "",
                "");
    }

    private static com.google.gson.JsonObject argsOf(String key, String value) {
        var args = new com.google.gson.JsonObject();
        args.addProperty(key, value);
        return args;
    }

    /**
     * Two owners, both naming their own place "home" at different blocks: the names are not what the duplicate guard
     * compares. Once the second owner's place points at the first owner's block, the same step is held, though the
     * job in the first queue never changed.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, environment = "friendai-gametest:free_time_daylight", maxTicks = 200)
    public void homesAreComparedByBlockNotByOwnersName(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity first = onlineCompanion(h);
        CompanionEntity second = registered(h, mockOwner(h).player().getUUID());
        housePlace(h, first, "home", 2, 2, 2, 2);
        housePlace(h, second, "home", 9, 2, 9, 2);
        var caller = new dev.friendai.execution.tool.Caller(
                first.ownerUuid(), "", dev.friendai.execution.tool.AccessLevel.OWNER);
        var walked = GameTestToolRegistry.addPlan(
                first,
                caller,
                com.google.gson.JsonParser.parseString("{\"goal\":\"walk home\",\"on_failure\":\"stop_plan\","
                                + "\"steps\":[{\"tool\":\"go_to_place\",\"args\":"
                                + "\"{\\\"name\\\":\\\"home\\\"}\","
                                + "\"when\":[{\"type\":\"has_item\",\"item\":\"minecraft:bedrock\","
                                + "\"count\":1}]}]}")
                        .getAsJsonObject(),
                dev.friendai.server.agent.tools.FriendaiTools.build(
                                () -> 16, dev.friendai.features.memory.minecraft.tool.MemoryAccess.DISABLED)
                        .taskTools(),
                false,
                Set.of());
        h.assertTrue(!walked.error(), "the first owner's walk is queued: " + walked.content());
        var step = List.of(new dev.friendai.agent.autonomy.ReflexStep("go_to_place", argsOf("name", "home")));
        h.assertTrue(
                driver(h).refusalToStart(second, false, step).isEmpty(),
                "two different blocks called home are two different jobs");
        // The second owner remembers the same word for the first owner's block.
        housePlace(h, second, "home", 2, 2, 2, 2);
        Optional<String> held = driver(h).refusalToStart(second, false, step);
        h.assertTrue(held.isPresent(), "the same block under one's own name is held: " + held);
        h.assertTrue(held.orElse("").contains("go_to_place home"), held.orElse(""));
        h.succeed();
    }

    /**
     * A nested proposal visits the same place the queue already holds: the duplicate guard reads every executable
     * branch, so the shift ends instead of walking there a second time.
     */
    @GameTest(environment = "friendai-gametest:free_time_daylight", maxTicks = 300)
    public void aNestedVisitToQueuedWorkIsRefused(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        housePlace(h, c, "nested home", 4, 2, 4, 2);
        var walker = new dev.friendai.execution.tool.Caller(owner, "", dev.friendai.execution.tool.AccessLevel.OWNER);
        var walked = GameTestToolRegistry.addPlan(
                c,
                walker,
                com.google.gson.JsonParser.parseString("{\"goal\":\"walk home\",\"on_failure\":\"stop_plan\","
                                + "\"steps\":[{\"tool\":\"go_to_place\",\"args\":"
                                + "\"{\\\"name\\\":\\\"nested home\\\"}\","
                                + "\"when\":[{\"type\":\"has_item\",\"item\":\"minecraft:oak_planks\","
                                + "\"count\":64}]}],\"auto_repair\":false}")
                        .getAsJsonObject(),
                dev.friendai.server.agent.tools.FriendaiTools.build(
                                () -> 16, dev.friendai.features.memory.minecraft.tool.MemoryAccess.DISABLED)
                        .plannable(),
                false,
                Set.of());
        h.assertTrue(!walked.error(), "the first walk is queued: " + walked.content());
        // Free time's own earlier plan, not the owner's work: only the target matters to the duplicate guard.
        c.executionCoordinator()
                .markAutonomousPlan(queuePlanId(walked.content()).orElseThrow());
        h.assertValueEqual(c.executionCoordinator().queue().jobs().size(), 1, "the place is already being walked to");
        h.assertTrue(
                driver(h)
                        .refusalToStart(
                                c,
                                false,
                                java.util.List.of(new dev.friendai.agent.autonomy.ReflexStep(
                                        "go_to_place",
                                        nestedVisitPlan("nested home").plan().executableActions().stream()
                                                .filter(step -> "nested home"
                                                        .equals(step.args()
                                                                .get("name")
                                                                .getAsString()))
                                                .findFirst()
                                                .orElseThrow()
                                                .args())))
                        .isPresent(),
                "the guard reads the nested walk out of the plan tree");
        var brains = GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        brains.setPlannerOverride(
                owner, input -> java.util.concurrent.CompletableFuture.completedFuture(nestedVisitPlan("nested home")));
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        // The director turn itself is not what this test is about: the queued walk would rightly hold it back, so the
        // choice is taken directly and only the planner's answer is awaited.
        GameTestSupport.runtime(h.getLevel().getServer()).freeTime().awaitChoice(owner);
        var result = driver(h).choose(c, "visit the nested home", java.util.List.of(), "", 5, "EXPLORE");
        h.assertTrue(!result.error(), result.content());
        int[] waited = {0};
        h.succeedWhen(() -> {
            h.assertTrue(++waited[0] >= 60, "waiting for the nested refusal: " + waited[0]);
            var state = driver(h).state(owner);
            h.assertTrue(state.shift() == null, "the nested duplicate ends the shift: " + state);
            h.assertTrue(
                    !state.history().isEmpty()
                            && state.history().getFirst().summary().contains("already holds"),
                    "the refusal names the queued work: " + state.history());
            h.assertValueEqual(
                    c.executionCoordinator().queue().planCount(), 1, "only the original plan remains queued");
        });
    }

    /** A queued free-time plan holds a new duplicate shift before any planner consultation or failed shift. */
    @GameTest(environment = "friendai-gametest:free_time_daylight", maxTicks = 200)
    public void queuedAutonomousWorkSkipsThePlannerBeforeAnyCall(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        var builtins = dev.friendai.server.agent.tools.FriendaiTools.build(
                () -> 16, dev.friendai.features.memory.minecraft.tool.MemoryAccess.DISABLED);
        var caller = new dev.friendai.execution.tool.Caller(owner, "", dev.friendai.execution.tool.AccessLevel.OWNER);
        var queued = GameTestToolRegistry.addPlan(
                c,
                caller,
                com.google.gson.JsonParser.parseString("{\"goal\":\"wait here\",\"on_failure\":\"stop_plan\","
                                + "\"steps\":[{\"tool\":\"wait\",\"args\":{\"seconds\":10}}]}")
                        .getAsJsonObject(),
                builtins.taskTools(),
                false,
                Set.of());
        h.assertTrue(!queued.error(), queued.content());
        c.executionCoordinator()
                .markAutonomousPlan(queuePlanId(queued.content()).orElseThrow());
        var brains = GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        int[] plannerCalls = {0};
        brains.setPlannerOverride(owner, input -> {
            plannerCalls[0]++;
            return CompletableFuture.completedFuture(jumpPlan());
        });
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        GameTestSupport.runtime(h.getLevel().getServer()).freeTime().awaitChoice(owner);
        var result = driver(h).choose(c, "practise jumping", List.of(), "", 5, "EXPLORE");
        h.assertTrue(!result.error(), result.content());
        h.assertValueEqual(plannerCalls[0], 0, "no planner consultation for work the queue already holds");
        var state = driver(h).state(owner);
        h.assertTrue(state.shift() == null, "the duplicate shift is closed: " + state);
        h.assertTrue(
                !state.history().isEmpty()
                        && state.history().getFirst().summary().contains("already holds"),
                "the skip is recorded quietly: " + state.history());
        h.assertTrue(
                state.history().getFirst().success(),
                "a skipped duplicate is not counted as a failed shift: " + state.history());
        h.assertValueEqual(c.executionCoordinator().queue().planCount(), 1, "only the existing plan remains");
        driver(h).stop(owner, "test over");
        h.succeed();
    }

    /**
     * A sibling's free-time consultation is logged under the sibling's companion id and log session, not the owner's
     * primary body, so its plan records and shift records share one trace.
     */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void aSiblingShiftPlannerRecordsBelongToThatSibling(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "free-time-sibling", 3, 2, 3, true);
        var player = ownerOnline.player();
        UUID owner = player.getUUID();
        var runtime = GameTestSupport.runtime(h);
        var manager = runtime.companions();
        CompanionEntity leader = manager.summon(player);
        CompanionEntity worker = manager.create(player, "Scout").body().orElseThrow();
        var brains = runtime.sessions();
        brains.setPlannerOverride(owner, input -> CompletableFuture.completedFuture(jumpPlan()));
        driver(h).start(worker, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "practise staying");
        String siblingSession = brains.find(worker.companionId().orElseThrow())
                .map(dev.friendai.server.agent.CompanionSession::logSession)
                .orElse("");
        h.assertTrue(!siblingSession.isEmpty(), "the sibling has its own log session");
        h.assertTrue(
                !siblingSession.equals(brains.logSession(leader)),
                "the sibling session differs from the primary body's");

        h.succeedWhen(() -> {
            List<LogRecord> records = durableRecords(h, runtime, brains.logRootFor(owner));
            List<LogRecord> planner = records.stream()
                    .filter(r -> LogEvents.PLAN_REQUEST.equals(r.event())
                            || LogEvents.PLAN_DELIVERED.equals(r.event())
                            || LogEvents.PLAN_FALLBACK.equals(r.event()))
                    .filter(r -> "free_time_shift".equals(r.data().get("subject")))
                    .toList();
            h.assertTrue(
                    planner.stream().anyMatch(r -> LogEvents.PLAN_REQUEST.equals(r.event())),
                    "the shift's request is logged: " + planner);
            h.assertTrue(
                    planner.stream().anyMatch(r -> LogEvents.PLAN_DELIVERED.equals(r.event())),
                    "the shift's delivered plan is logged: " + planner);
            for (LogRecord record : planner) {
                h.assertValueEqual(record.companion(), worker.getUUID(), "planner record companion: " + record);
                h.assertValueEqual(record.session(), siblingSession, "planner record session: " + record);
                h.assertValueEqual(record.data().get("trace"), siblingSession, "planner record trace: " + record);
            }
            driver(h).stop(owner, "test over");
        });
    }

    /**
     * A sibling's model-backed planner attempt is attributed to the sibling's own companion id, log session and trace,
     * matching the shift's request, failure and fallback records instead of the owner's primary body.
     */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void aSiblingShiftPlannerAttemptBelongsToThatSibling(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "ft-attempt-sib", 3, 2, 3, true);
        var player = ownerOnline.player();
        UUID owner = player.getUUID();
        var runtime = GameTestSupport.runtime(h);
        var manager = runtime.companions();
        CompanionEntity leader = manager.summon(player);
        CompanionEntity worker = manager.create(player, "Scout").body().orElseThrow();
        var brains = runtime.sessions();
        LlmGateway refusing = (system, messages, tools) -> CompletableFuture.completedFuture(
                new LlmResponse("not a plan", List.of(), StopReason.END, new Usage(1, 1)));
        brains.setGatewayOverride(leader.companionId().orElseThrow(), refusing);
        brains.setGatewayOverride(worker.companionId().orElseThrow(), refusing);
        driver(h).start(worker, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "practise staying");
        String siblingSession = brains.find(worker.companionId().orElseThrow())
                .map(dev.friendai.server.agent.CompanionSession::logSession)
                .orElse("");
        h.assertTrue(!siblingSession.isEmpty(), "the sibling has its own log session");
        h.assertTrue(
                !siblingSession.equals(brains.logSession(leader)),
                "the sibling session differs from the primary body's");
        String siblingId = worker.companionId().orElseThrow().toString();

        h.succeedWhen(() -> {
            List<LogRecord> records = durableRecords(h, runtime, brains.logRootFor(owner));
            List<LogRecord> attempts = records.stream()
                    .filter(r -> LogEvents.PLANNER_ATTEMPT.equals(r.event()))
                    .toList();
            List<LogRecord> shift = records.stream()
                    .filter(r -> "free_time_shift".equals(r.data().get("subject")))
                    .filter(r -> LogEvents.PLAN_REQUEST.equals(r.event())
                            || LogEvents.PLAN_FAILED.equals(r.event())
                            || LogEvents.PLAN_FALLBACK.equals(r.event()))
                    .toList();
            h.assertTrue(!attempts.isEmpty(), "the sibling's planner attempt is logged: " + records);
            h.assertTrue(
                    shift.stream().anyMatch(r -> LogEvents.PLAN_REQUEST.equals(r.event())),
                    "the shift's request is logged: " + shift);
            h.assertTrue(
                    shift.stream().anyMatch(r -> LogEvents.PLAN_FALLBACK.equals(r.event())),
                    "the shift's fallback is logged: " + shift);
            List<LogRecord> identity = new ArrayList<>(attempts);
            identity.addAll(shift);
            for (LogRecord record : identity) {
                h.assertTrue(
                        worker.getUUID().equals(record.companion()), "attempt records the sibling body: " + record);
                h.assertTrue(siblingSession.equals(record.session()), "record session is the sibling's: " + record);
                h.assertTrue(
                        siblingSession.equals(record.data().get("trace")), "record trace is the sibling's: " + record);
                h.assertTrue(
                        siblingId.equals(record.data().get("companionId")),
                        "record companionId is the sibling's: " + record);
            }
            driver(h).stop(owner, "test over");
        });
    }

    private static List<LogRecord> durableRecords(
            GameTestHelper h, dev.friendai.server.runtime.ServerRuntime runtime, Path root) {
        runtime.fileLog().flushStatus().join();
        List<LogRecord> records = new ArrayList<>();
        if (!Files.isDirectory(root)) {
            return records;
        }
        try (var paths = Files.walk(root)) {
            for (Path path : paths.filter(p -> p.toString().endsWith(".jsonl")).toList()) {
                records.addAll(LogScan.scan(path, ScanLimits.DEFAULT, LogFilter.all(), 2000, false)
                        .records());
            }
        } catch (IOException failure) {
            h.fail("Could not read durable records: " + failure);
        }
        return records;
    }

    /** A second choose_activity after the shift started says plainly that nothing is waiting, not a generic refusal. */
    @GameTest(environment = "friendai-gametest:free_time_daylight", maxTicks = 200)
    public void aLateChooseAfterTheShiftStartedNamesTheRunningShift(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        var brains = GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        brains.setPlannerOverride(owner, input -> CompletableFuture.completedFuture(jumpPlan()));
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        boolean[] chosen = {false};
        h.succeedWhen(() -> {
            var state = driver(h).state(owner);
            if (!chosen[0]) {
                h.assertTrue(state.awaitingChoice(), "the director is asked to choose");
                var first = driver(h).choose(c, "practise jumping", List.of(), "", 5, "EXPLORE");
                h.assertTrue(!first.error(), first.content());
                var late = driver(h).choose(c, "mine stone", List.of(), "", 5, "GEAR");
                h.assertTrue(late.error(), "a second choice after the shift started is refused: " + late.content());
                h.assertTrue(late.content().contains("already chosen"), late.content());
                h.assertTrue(late.content().contains("shift is running"), late.content());
                chosen[0] = true;
                h.assertTrue(false, "wait for the queued first choice");
            }
            var current = driver(h).state(owner);
            h.assertTrue(
                    current.shift() != null
                            && "practise jumping".equals(current.shift().goal()),
                    "the first choice stands: " + current);
            h.assertValueEqual(c.executionCoordinator().queue().planCount(), 1, "only the first choice was planned");
            driver(h).stop(owner, "test over");
        });
    }

    /** A wood-stock plan that repeats a one-log fell_tree climb until the carried count reaches the target. */
    private static dev.friendai.agent.plan.PlanProposal fellingLoopProposal(int limit, int iterations, int target) {
        com.google.gson.JsonObject fell = new com.google.gson.JsonObject();
        fell.addProperty("type", "minecraft:oak_log");
        if (limit > 0) fell.addProperty("limit", limit);
        var step = new dev.friendai.execution.queue.QueuedStep(
                "fell_tree",
                fell.deepCopy(),
                null,
                List.of(),
                dev.friendai.execution.queue.GuardAction.WAIT,
                null,
                1,
                List.of());
        com.google.gson.JsonObject untilJson = com.google.gson.JsonParser.parseString(
                        "{\"type\":\"has_item\",\"item\":\"minecraft:oak_log\",\"count\":" + target + "}")
                .getAsJsonObject();
        var until = dev.friendai.execution.queue.Guard.parse(untilJson).orElseThrow();
        com.google.gson.JsonObject node = new com.google.gson.JsonObject();
        node.addProperty("tool", "fell_tree");
        node.add("args", fell.deepCopy());
        com.google.gson.JsonArray body = new com.google.gson.JsonArray();
        body.add(node);
        com.google.gson.JsonObject repeat = new com.google.gson.JsonObject();
        repeat.add("steps", body);
        repeat.add("until", untilJson);
        repeat.addProperty("max_iterations", iterations);
        com.google.gson.JsonObject wrapped = new com.google.gson.JsonObject();
        wrapped.add("repeat", repeat);
        com.google.gson.JsonArray steps = new com.google.gson.JsonArray();
        steps.add(wrapped);
        return new dev.friendai.agent.plan.PlanProposal(
                new dev.friendai.execution.queue.PlanDefinition(
                        List.of(new dev.friendai.execution.queue.PlanNode.Repeat(
                                List.of(new dev.friendai.execution.queue.PlanNode.Action(step)), until, iterations))),
                steps,
                "",
                "");
    }

    /** A scouting plan whose bounded search precedes an acquisition that the pre-scout facts cannot confirm. */
    private static dev.friendai.agent.plan.PlanProposal scoutThenObtainProposal() {
        com.google.gson.JsonObject find = new com.google.gson.JsonObject();
        find.addProperty("kind", "entity");
        find.addProperty("target", "minecraft:cow");
        com.google.gson.JsonObject leather = new com.google.gson.JsonObject();
        leather.addProperty("item", "minecraft:leather");
        leather.addProperty("count", 1);
        var scoutStep = new dev.friendai.execution.queue.QueuedStep(
                "find_target",
                find.deepCopy(),
                null,
                List.of(),
                dev.friendai.execution.queue.GuardAction.WAIT,
                null,
                1,
                List.of());
        var obtainStep = new dev.friendai.execution.queue.QueuedStep(
                "obtain_item",
                leather.deepCopy(),
                null,
                List.of(),
                dev.friendai.execution.queue.GuardAction.WAIT,
                null,
                1,
                List.of());
        com.google.gson.JsonArray steps = new com.google.gson.JsonArray();
        com.google.gson.JsonObject scoutNode = new com.google.gson.JsonObject();
        scoutNode.addProperty("tool", "find_target");
        scoutNode.add("args", find.deepCopy());
        steps.add(scoutNode);
        com.google.gson.JsonObject obtainNode = new com.google.gson.JsonObject();
        obtainNode.addProperty("tool", "obtain_item");
        obtainNode.add("args", leather.deepCopy());
        steps.add(obtainNode);
        return new dev.friendai.agent.plan.PlanProposal(
                new dev.friendai.execution.queue.PlanDefinition(List.of(
                        new dev.friendai.execution.queue.PlanNode.Action(scoutStep),
                        new dev.friendai.execution.queue.PlanNode.Action(obtainStep))),
                steps,
                "",
                "");
    }

    /** A planner proposal with one get_food step, the budget path that used to fail on its first tick. */
    private static dev.friendai.agent.plan.PlanProposal getFoodProposal(int count) {
        com.google.gson.JsonObject args = new com.google.gson.JsonObject();
        args.addProperty("count", count);
        var step = new dev.friendai.execution.queue.QueuedStep(
                "get_food",
                args.deepCopy(),
                null,
                List.of(),
                dev.friendai.execution.queue.GuardAction.WAIT,
                null,
                1,
                List.of());
        com.google.gson.JsonArray steps = new com.google.gson.JsonArray();
        com.google.gson.JsonObject node = new com.google.gson.JsonObject();
        node.addProperty("tool", "get_food");
        node.add("args", args.deepCopy());
        steps.add(node);
        return new dev.friendai.agent.plan.PlanProposal(
                new dev.friendai.execution.queue.PlanDefinition(
                        List.of(new dev.friendai.execution.queue.PlanNode.Action(step))),
                steps,
                "",
                "");
    }

    /** A free-time felling loop is sized by measured stock: no one-log cap and room for the remaining logs. */
    @GameTest(environment = "friendai-gametest:free_time_daylight", maxTicks = 200)
    public void fellingLoopIsNormalizedToWholeTreesAndEnoughIterations(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        var brains = GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        brains.setPlannerOverride(owner, input -> CompletableFuture.completedFuture(fellingLoopProposal(1, 4, 16)));
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        boolean[] chosen = {false};
        h.succeedWhen(() -> {
            var state = driver(h).state(owner);
            if (!chosen[0]) {
                h.assertTrue(state.awaitingChoice(), "the director is asked to choose");
                var result = driver(h).choose(c, "stock up on wood", List.of(), "", 5, "STOCK");
                h.assertTrue(!result.error(), result.content());
                chosen[0] = true;
                h.assertTrue(false, "wait for the queued plan");
            }
            if (state.shift() == null || state.shift().planId() == 0) return;
            var plan = c.executionCoordinator()
                    .queue()
                    .plan(state.shift().planId())
                    .orElseThrow();
            var repeat = (dev.friendai.execution.queue.PlanNode.Repeat)
                    plan.definition().nodes().getFirst();
            h.assertTrue(
                    repeat.maxIterations() >= 8,
                    "the repeat gets room for the remaining logs: " + repeat.maxIterations());
            var step = ((dev.friendai.execution.queue.PlanNode.Action)
                            repeat.body().getFirst())
                    .step();
            h.assertFalse(
                    step.args().has("limit"),
                    "a repeated free-time felling step is not capped to one log: " + step.args());
            driver(h).stop(owner, "test over");
        });
    }

    /** Every released sibling keeps its own autonomous shift and planner request without being stranded. */
    @GameTest(environment = "friendai-gametest:free_time_daylight", structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void releasedSiblingsEachHoldTheirOwnAutonomousShift(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity first = onlineCompanion(h);
        UUID owner = first.ownerUuid();
        var manager = dev.friendai.entity.CompanionManager.get(h.getLevel().getServer());
        CompanionEntity second =
                manager.create(first.owner().orElseThrow(), "SiblingTwo").body().orElseThrow();
        CompanionEntity third = manager.create(first.owner().orElseThrow(), "SiblingThree")
                .body()
                .orElseThrow();
        var brains = GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        var held = new CompletableFuture<dev.friendai.agent.plan.PlanProposal>();
        brains.setPlannerOverride(owner, input -> held);

        driver(h).start(first, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "gather wood");
        driver(h).start(second, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "mine stone");
        driver(h).start(third, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "look around");

        var state = driver(h).state(owner);
        var firstShift = state.shiftFor(first.companionId().orElseThrow());
        var secondShift = state.shiftFor(second.companionId().orElseThrow());
        var thirdShift = state.shiftFor(third.companionId().orElseThrow());
        h.assertTrue(firstShift != null, "the first body has its own shift");
        h.assertTrue(secondShift != null, "the second body has its own shift");
        h.assertTrue(thirdShift != null, "the third body has its own shift");
        h.assertValueEqual(
                state.activeShifts().size(), 3, "all three shifts live side by side: " + state.activeShifts());
        h.assertValueEqual(firstShift.goal(), "gather wood", "the first work is preserved");
        h.assertValueEqual(secondShift.goal(), "mine stone", "the second work is preserved");
        h.assertValueEqual(thirdShift.goal(), "look around", "the third work is preserved");
        h.assertTrue(
                firstShift.id() != secondShift.id()
                        && secondShift.id() != thirdShift.id()
                        && firstShift.id() != thirdShift.id(),
                "each sibling gets its own shift identity");
        driver(h).stop(owner, "test over");
        h.assertTrue(driver(h).state(owner).activeShifts().isEmpty(), "the owner stop closes every sibling shift");
        h.succeed();
    }

    /** An eight-log deficit is closed by felling two ordinary trees of different heights, not by capped climbs. */
    @GameTest(
            environment = "friendai-gametest:free_time_daylight",
            structure = GameTestArenas.ARENA_16,
            maxTicks = 2400)
    public void woodStockLoopReachesItsTargetFromOrdinaryTrees(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        int[][] trees = {{5, 11, 4}, {11, 12, 5}};
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        for (int[] tree : trees) {
            int x = tree[0];
            int z = tree[1];
            int height = tree[2];
            for (int y = 2; y < 2 + height; y++) {
                h.setBlock(new BlockPos(x, y, z), Blocks.OAK_LOG);
            }
            int top = 2 + height - 1;
            h.setBlock(
                    new BlockPos(x - 1, top, z),
                    Blocks.OAK_LEAVES
                            .defaultBlockState()
                            .setValue(net.minecraft.world.level.block.LeavesBlock.PERSISTENT, true));
            BlockPos absoluteTop = h.absolutePos(new BlockPos(x, top, z));
            c.teleportTo(absoluteTop.getX() + 1.5, absoluteTop.getY(), absoluteTop.getZ() + 0.5);
            h.assertTrue(
                    GameTestSupport.observeVisible(h, c, absoluteTop), "tree top should be visible at " + absoluteTop);
        }
        var start = h.absoluteVec(new Vec3(2.5, 2.0, 2.5));
        c.teleportTo(start.x, start.y, start.z);
        c.inventory().addItem(new ItemStack(Items.OAK_LOG, 8));
        c.inventory().addItem(new ItemStack(Items.IRON_AXE));
        c.inventory().addItem(new ItemStack(Items.DIRT, 32));
        var brains = GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        brains.setPlannerOverride(owner, input -> CompletableFuture.completedFuture(fellingLoopProposal(1, 4, 16)));
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        boolean[] chosen = {false};
        h.succeedWhen(() -> {
            var state = driver(h).state(owner);
            if (!chosen[0]) {
                h.assertTrue(state.awaitingChoice(), "the director is asked to choose");
                var result = driver(h).choose(c, "stock up on wood", List.of(), "", 5, "STOCK");
                h.assertTrue(!result.error(), result.content());
                chosen[0] = true;
                h.assertTrue(false, "wait for the felling plan");
            }
            c.executionCoordinator().tick();
            if (state.history().isEmpty()) return;
            var record = state.history().getFirst();
            h.assertTrue(record.success(), "the wood stock shift succeeds: " + record);
            h.assertTrue(
                    bag(c, "minecraft:oak_log") >= 16,
                    "the eight-log deficit is closed: " + bag(c, "minecraft:oak_log"));
            driver(h).stop(owner, "test over");
        });
    }

    /** A scouting stage is admitted despite no nearby leather; the impossible acquisition is not judged early. */
    @GameTest(environment = "friendai-gametest:free_time_daylight", structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void scoutingPlanIsAdmittedBeforeItsDependentAcquisition(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        var brains = GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        brains.setPlannerOverride(owner, input -> CompletableFuture.completedFuture(scoutThenObtainProposal()));
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        boolean[] chosen = {false};
        h.succeedWhen(() -> {
            var state = driver(h).state(owner);
            if (!chosen[0]) {
                h.assertTrue(state.awaitingChoice(), "the director is asked to choose");
                var result =
                        driver(h).choose(c, "scout for animals and a spot for a base", List.of(), "", 5, "EXPLORE");
                h.assertTrue(!result.error(), result.content());
                chosen[0] = true;
                h.assertTrue(false, "wait for the scouting plan");
            }
            boolean scoutQueued =
                    c.executionCoordinator().queue().jobs().stream().anyMatch(job -> "find_target".equals(job.tool()));
            boolean refused =
                    state.history().stream().anyMatch(record -> record.summary().startsWith("no plan:"));
            h.assertFalse(refused, "the scouting stage is not refused for missing leather: " + state.history());
            if (!scoutQueued) return;
            boolean scoutDone = c.executionCoordinator().queue().jobs().stream()
                    .anyMatch(job -> "find_target".equals(job.tool()) && JobQueue.terminal(job));
            boolean acquireStarted = c.executionCoordinator().queue().jobs().stream()
                    .anyMatch(job -> "obtain_item".equals(job.tool())
                            && !JobQueue.terminal(job)
                            && job.state() == dev.friendai.execution.queue.JobState.RUNNING);
            if (!scoutDone) h.assertFalse(acquireStarted, "the dependent acquisition waits for the scout");
            driver(h).stop(owner, "test over");
        });
    }

    /** A planner proposal with one obtain_item step, the shape a free-time director receives. */
    private static dev.friendai.agent.plan.PlanProposal obtainProposal(String item, int count, boolean explore) {
        com.google.gson.JsonObject args = new com.google.gson.JsonObject();
        args.addProperty("item", item);
        args.addProperty("count", count);
        if (!explore) args.addProperty("explore", false);
        var step = new dev.friendai.execution.queue.QueuedStep(
                "obtain_item",
                args.deepCopy(),
                null,
                List.of(),
                dev.friendai.execution.queue.GuardAction.WAIT,
                null,
                1,
                List.of());
        com.google.gson.JsonArray steps = new com.google.gson.JsonArray();
        com.google.gson.JsonObject node = new com.google.gson.JsonObject();
        node.addProperty("tool", "obtain_item");
        node.add("args", args.deepCopy());
        steps.add(node);
        return new dev.friendai.agent.plan.PlanProposal(
                new dev.friendai.execution.queue.PlanDefinition(
                        List.of(new dev.friendai.execution.queue.PlanNode.Action(step))),
                steps,
                "",
                "");
    }

    /** An autonomous gather step written with explore=false keeps exploring and completes. */
    @GameTest(
            environment = "friendai-gametest:free_time_daylight",
            structure = GameTestArenas.ARENA_16,
            maxTicks = 2400)
    public void anAutonomousGatherStepKeepsExploringOn(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        for (int x = 8; x <= 10; x++) {
            for (int y = 2; y <= 3; y++) {
                for (int z = 8; z <= 10; z++) h.setBlock(x, y, z, Blocks.STONE);
            }
        }
        c.inventory().addItem(new ItemStack(Items.WOODEN_PICKAXE));
        var brains = GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        brains.setPlannerOverride(
                owner, input -> CompletableFuture.completedFuture(obtainProposal("minecraft:cobblestone", 8, false)));
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        boolean[] chosen = {false};
        h.succeedWhen(() -> {
            var state = driver(h).state(owner);
            if (!chosen[0]) {
                h.assertTrue(state.awaitingChoice(), "the director is asked to choose");
                var result = driver(h).choose(c, "mine cobblestone", List.of(), "", 5, "GEAR");
                h.assertTrue(!result.error(), result.content());
                chosen[0] = true;
                h.assertTrue(false, "wait for the queued plan");
            }
            h.assertTrue(
                    c.inventory().countItem(Items.COBBLESTONE) >= 8,
                    "exploration was kept on and the gather ran: " + state + " have="
                            + c.inventory().countItem(Items.COBBLESTONE));
            h.assertTrue(
                    state.history().stream().anyMatch(record -> record.success()),
                    "the shift finished successfully: " + state.history());
            driver(h).stop(owner, "test over");
        });
    }

    /** A food activity without a furnace falls back to ready food already carried. */
    @GameTest(environment = "friendai-gametest:free_time_daylight", structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void foodActivityFallsBackToCarriedReadyFood(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        c.inventory().addItem(new ItemStack(Items.BEEF, 3));
        var brains = GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        brains.setPlannerOverride(
                owner, input -> CompletableFuture.completedFuture(obtainProposal("minecraft:cooked_beef", 3, false)));
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        boolean[] chosen = {false};
        h.succeedWhen(() -> {
            var state = driver(h).state(owner);
            if (!chosen[0]) {
                h.assertTrue(state.awaitingChoice(), "the director is asked to choose");
                var result = driver(h).choose(c, "cook food", List.of(), "", 5, "FOOD");
                h.assertTrue(!result.error(), result.content());
                chosen[0] = true;
                h.assertTrue(false, "wait for the fallback plan");
            }
            h.assertTrue(!state.history().isEmpty(), "the shift settles: " + state);
            var record = state.history().getFirst();
            h.assertTrue(record.success(), "the fallback food activity succeeds: " + record);
            h.assertTrue(
                    record.summary().contains("minecraft:beef"),
                    "the plan fell back to the carried food: " + record.summary());
            h.assertFalse(
                    record.summary().contains("cooked_beef"),
                    "the impossible food was not attempted: " + record.summary());
            driver(h).stop(owner, "test over");
        });
    }

    /** A get_food activity with nothing local either searches sensibly or is refused and cooled down. */
    @GameTest(environment = "friendai-gametest:free_time_daylight", structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void getFoodWithoutALocalSourceNeverStartsADoomedOneTickShift(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        var brains = GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        brains.setPlannerOverride(owner, input -> CompletableFuture.completedFuture(getFoodProposal(4)));
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        boolean[] chosen = {false};
        h.succeedWhen(() -> {
            var state = driver(h).state(owner);
            if (!chosen[0]) {
                h.assertTrue(state.awaitingChoice(), "the director is asked to choose");
                var result = driver(h).choose(c, "get food", List.of(), "", 5, "FOOD");
                h.assertTrue(!result.error(), result.content());
                chosen[0] = true;
                h.assertTrue(false, "wait for the admission decision");
            }
            if (state.shift() != null && state.shift().planId() != 0) {
                // Rewritten to a bounded search: never the one-tick get_food action.
                h.assertTrue(
                        c.executionCoordinator().queue().jobs().stream()
                                .anyMatch(job -> !JobQueue.terminal(job) && !"get_food".equals(job.tool())),
                        "a food search plan is queued instead of get_food");
                driver(h).stop(owner, "test over");
                h.succeed();
                return;
            }
            if (state.history().isEmpty()) return;
            var record = state.history().getFirst();
            h.assertFalse(record.success(), "the impossible food activity is refused: " + record);
            h.assertTrue(
                    record.summary().startsWith("no plan: no local food source"),
                    "the refusal names the missing local source: " + record.summary());
            h.assertValueEqual(c.executionCoordinator().queue().planCount(), 0, "no doomed plan is queued");
            Long until = state.cooldownUntil().get(NeedKind.FOOD);
            h.assertTrue(
                    until != null && until > System.currentTimeMillis(), "the refused need is cooled down: " + state);
            var again = driver(h).choose(c, "get food", List.of(), "", 5, "FOOD");
            h.assertTrue(
                    again.error() && again.content().contains("cooling down"),
                    "a retry is refused: " + again.content());
            driver(h).stop(owner, "test over");
        });
    }

    /** A get_food activity with a real local source is still admitted and takes the food. */
    @GameTest(
            environment = "friendai-gametest:free_time_daylight",
            structure = GameTestArenas.ARENA_16,
            maxTicks = 1200)
    public void getFoodWithALocalSourceRunsNormally(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        Container chest = chest(h, 6, 2, 6);
        chest.setItem(0, new ItemStack(Items.BREAD, 4));
        chest.setChanged();
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(6, 2, 6))),
                "the bread chest should be directly visible");
        var brains = GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        brains.setPlannerOverride(owner, input -> CompletableFuture.completedFuture(getFoodProposal(2)));
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        boolean[] chosen = {false};
        h.succeedWhen(() -> {
            var state = driver(h).state(owner);
            if (!chosen[0]) {
                h.assertTrue(state.awaitingChoice(), "the director is asked to choose");
                var result = driver(h).choose(c, "take bread", List.of(), "", 5, "FOOD");
                h.assertTrue(!result.error(), result.content());
                chosen[0] = true;
                h.assertTrue(false, "wait for the plan");
            }
            if (state.history().isEmpty()) {
                c.executionCoordinator().tick();
                return;
            }
            var record = state.history().getFirst();
            h.assertTrue(record.success(), "the viable food activity succeeds: " + record);
            h.assertTrue(c.inventory().countItem(Items.BREAD) >= 2, "bread was taken");
            driver(h).stop(owner, "test over");
        });
    }

    /** A food activity with neither a source nor ready food is refused before its shift starts. */
    @GameTest(environment = "friendai-gametest:free_time_daylight", structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void impossibleFoodActivityIsRefusedBeforeStarting(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        var brains = GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        brains.setPlannerOverride(
                owner, input -> CompletableFuture.completedFuture(obtainProposal("minecraft:cooked_beef", 3, false)));
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        boolean[] chosen = {false};
        h.succeedWhen(() -> {
            var state = driver(h).state(owner);
            if (!chosen[0]) {
                h.assertTrue(state.awaitingChoice(), "the director is asked to choose");
                var result = driver(h).choose(c, "cook food", List.of(), "", 5, "FOOD");
                h.assertTrue(!result.error(), result.content());
                chosen[0] = true;
                h.assertTrue(false, "wait for the admission decision");
            }
            h.assertTrue(!state.history().isEmpty(), "the shift settles: " + state);
            var record = state.history().getFirst();
            h.assertFalse(record.success(), "the impossible activity is refused: " + record);
            h.assertTrue(
                    record.summary().startsWith("no plan: needs a hunt for minecraft:cooked_beef"),
                    "the refusal names the missing hunt: " + record.summary());
            h.assertValueEqual(c.executionCoordinator().queue().planCount(), 0, "no plan was queued");
            driver(h).stop(owner, "test over");
        });
    }

    /** A planner proposal with one action step; the shape a free-time director receives. */
    private static dev.friendai.agent.plan.PlanProposal singleStepProposal(
            String tool, com.google.gson.JsonObject args) {
        var step = new dev.friendai.execution.queue.QueuedStep(
                tool,
                args.deepCopy(),
                null,
                List.of(),
                dev.friendai.execution.queue.GuardAction.WAIT,
                null,
                1,
                List.of());
        com.google.gson.JsonArray steps = new com.google.gson.JsonArray();
        com.google.gson.JsonObject node = new com.google.gson.JsonObject();
        node.addProperty("tool", tool);
        node.add("args", args.deepCopy());
        steps.add(node);
        return new dev.friendai.agent.plan.PlanProposal(
                new dev.friendai.execution.queue.PlanDefinition(
                        List.of(new dev.friendai.execution.queue.PlanNode.Action(step))),
                steps,
                "",
                "");
    }

    /**
     * A durable development milestone spans shifts: the first shift crafts the material deficit, an owner order and a
     * reload keep the same milestone, the next shift places the facility through a real task, and only the verified
     * world block advances the milestone.
     */
    @GameTest(
            environment = "friendai-gametest:free_time_daylight",
            structure = GameTestArenas.ARENA_16,
            maxTicks = 2400)
    public void developmentMilestoneCarriesAcrossShiftsAndAdvancesOnVerifiedWorldResult(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        var runtime = GameTestSupport.runtime(h);
        BlockPos anchor = h.absolutePos(new BlockPos(5, 2, 5));
        var book = runtime.placeService().book(c);
        for (String name : List.of("hut", "pantry")) {
            book.remember(
                    new PlaceValues(
                            name,
                            name.equals("hut") ? PlaceKind.HOUSE : PlaceKind.STORAGE,
                            "",
                            c.level().dimension().identifier().toString(),
                            new Pos(anchor.getX(), anchor.getY(), anchor.getZ()),
                            2,
                            Set.of(),
                            PlaceSource.MANUAL,
                            owner,
                            ""),
                    c.level().getGameTime());
        }
        h.setBlock(new BlockPos(5, 2, 5), Blocks.BED.white());
        h.setBlock(new BlockPos(4, 2, 5), Blocks.CRAFTING_TABLE);
        h.setBlock(new BlockPos(4, 2, 6), Blocks.FURNACE);
        h.setBlock(new BlockPos(6, 2, 5), Blocks.CHEST);
        h.setBlock(new BlockPos(6, 3, 5), Blocks.AIR);
        // A real roof over the remembered hut makes the shelter fact verifiable.
        for (int x = 3; x <= 7; x++) {
            for (int z = 3; z <= 7; z++) {
                h.setBlock(new BlockPos(x, 4, z), Blocks.OAK_PLANKS);
                if ((x != 5 || z != 5) && (x < 4 || x > 7 || z < 5 || z > 6)) {
                    h.setBlock(new BlockPos(x, 3, z), Blocks.AIR);
                }
            }
        }
        h.setBlock(new BlockPos(2, 2, 5), Blocks.AIR);
        BlockPos placeTarget = h.absolutePos(new BlockPos(2, 2, 5));
        c.inventory().addItem(new ItemStack(Items.BREAD, 4));
        c.inventory().addItem(new ItemStack(Items.COAL, 1));
        c.inventory().addItem(new ItemStack(Items.STICK, 1));
        var brains = runtime.sessions();
        brains.setPlannerOverride(owner, input -> {
            String goal = input.goal().text();
            if (goal.contains("torch") && !goal.contains("place")) {
                com.google.gson.JsonObject craft = new com.google.gson.JsonObject();
                craft.addProperty("item", "minecraft:torch");
                craft.addProperty("count", 1);
                return CompletableFuture.completedFuture(singleStepProposal("craft_item", craft));
            }
            com.google.gson.JsonObject place = new com.google.gson.JsonObject();
            place.addProperty("block", "minecraft:torch");
            place.addProperty("x", placeTarget.getX());
            place.addProperty("y", placeTarget.getY());
            place.addProperty("z", placeTarget.getZ());
            return CompletableFuture.completedFuture(singleStepProposal("place_block", place));
        });
        var driver = driver(h);
        dev.friendai.foundation.companion.CompanionId body = c.companionId().orElseThrow();
        driver.start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        int[] stage = {0};
        h.succeedWhen(() -> {
            var state = driver.state(owner);
            if (stage[0] == 0) {
                h.assertTrue(state.awaitingChoice(), "waiting for the first director choice: " + state);
                var result = driver.choose(
                        c,
                        "craft torches for the base",
                        List.of("home has one more light source"),
                        "the development milestone needs lighting",
                        5,
                        "LIGHT");
                h.assertFalse(result.error(), result.content());
                stage[0] = 1;
                h.assertTrue(false, "waiting for the craft shift to finish");
                return;
            }
            if (stage[0] == 1) {
                h.assertTrue(!state.history().isEmpty(), "waiting for the craft shift to finish: " + state);
                h.assertValueEqual(state.history().getFirst().success(), true, "craft shift succeeded: " + state);
                h.assertTrue(c.inventory().countItem(Items.TORCH) > 0, "the craft supplied the real torch deficit");
                var milestone = state.developmentFor(body);
                h.assertTrue(
                        milestone != null && "LIGHTING".equals(milestone.milestoneId()),
                        "lighting is still unfinished: " + milestone);
                driver.stop(owner, "owner order");
                var stopped = driver.state(owner);
                h.assertFalse(stopped.on(), "owner order ended free time");
                var reloaded = dev.friendai.agent.autonomy.FreeTimeSave.decode(
                                dev.friendai.agent.autonomy.FreeTimeSave.encode(stopped))
                        .orElseThrow();
                runtime.freeTime().update(owner, ignored -> reloaded);
                driver.start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
                FreeTimeTickTestAccess.tick(driver, c, System.currentTimeMillis() + 120_000L);
                stage[0] = 2;
                h.assertTrue(false, "waiting for the second director choice after the reload");
                return;
            }
            if (stage[0] == 2) {
                h.assertTrue(state.awaitingChoice(), "waiting for the second director choice: " + state);
                var milestone = state.developmentFor(body);
                h.assertTrue(
                        milestone != null && "LIGHTING".equals(milestone.milestoneId()),
                        "the same unfinished milestone resumed after reload: " + milestone);
                h.assertTrue(
                        milestone.nextStep().contains("torch"),
                        "the next step names the lighting action: " + milestone);
                var result = driver.choose(
                        c,
                        "place torches around home",
                        List.of("home has one more light source"),
                        "the development milestone needs lighting",
                        5,
                        "LIGHT");
                h.assertFalse(result.error(), result.content());
                stage[0] = 3;
                h.assertTrue(false, "waiting for the place shift to finish");
                return;
            }
            if (stage[0] == 3) {
                h.assertTrue(
                        !state.history().isEmpty()
                                && state.history().getFirst().goal().contains("place"),
                        "waiting for the place shift to finish: " + state);
                h.assertValueEqual(state.history().getFirst().success(), true, "place shift succeeded: " + state);
                h.assertTrue(h.getLevel().getBlockState(placeTarget).is(Blocks.TORCH), "the torch was really placed");
                FreeTimeTickTestAccess.tick(driver, c, System.currentTimeMillis() + 360_000L);
                var after = driver.state(owner);
                var milestone = after.developmentFor(body);
                h.assertTrue(
                        milestone == null || !"LIGHTING".equals(milestone.milestoneId()),
                        "the verified light advanced the milestone: " + milestone);
                h.assertTrue(
                        milestone != null && "GEAR_WOOD".equals(milestone.milestoneId()),
                        "the next unmet milestone is chosen: " + milestone);
                h.assertTrue(logged(h, owner, "development milestone:"), "the milestone change is logged");
                driver.stop(owner, "test over");
                stage[0] = 4;
            }
        });
    }

    /**
     * A protected home place defers the storage milestone with one concrete blocker instead of queueing an impossible
     * place_block; approving the home as a build place resumes the same milestone.
     */
    @GameTest(environment = "friendai-gametest:free_time_daylight", structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void protectedHomeDefersStorageWithABlockerAndApprovedBuildPlaceResumes(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        var runtime = GameTestSupport.runtime(h);
        var config = runtime.config();
        config.freeTime.protectPlaces = true;
        config.freeTime.allowBuilding = true;
        config.freeTime.approvedBuildPlaces = List.of();
        runtime.applyConfig(config);
        rememberPlace(h, c, "home", PlaceKind.HOUSE, 5, 2, 5, 4);
        h.setBlock(new BlockPos(5, 2, 5), Blocks.BED.white());
        h.setBlock(new BlockPos(4, 2, 5), Blocks.CRAFTING_TABLE);
        runtime.sessions()
                .setGatewayOverride(
                        owner,
                        (system, messages, tools) -> CompletableFuture.completedFuture(
                                new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0))));
        var driver = driver(h);
        var body = c.companionId().orElseThrow();
        runtime.freeTime()
                .setDevelopment(
                        owner,
                        body,
                        new dev.friendai.agent.autonomy.DevelopmentPlan.State(
                                "STORAGE", 500L, "craft and place a chest at home", ""));
        driver.start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        long now = System.currentTimeMillis() + 120_000L;
        FreeTimeTickTestAccess.tick(driver, c, now);
        var blocked = driver.state(owner).developmentFor(body);
        h.assertTrue(
                blocked != null && "STORAGE".equals(blocked.milestoneId()),
                "the storage milestone stays pending: " + blocked);
        h.assertTrue(
                blocked.blocker().contains("protected place")
                        && blocked.blocker().contains("home"),
                "the blocker names the protected home: " + blocked);
        h.assertTrue(blocked.nextStep().isEmpty(), "no impossible placement next step: " + blocked);
        h.assertTrue(
                c.executionCoordinator().queue().jobs().stream().noneMatch(job -> "place_block".equals(job.tool())),
                "no place_block was queued inside the protected home: "
                        + c.executionCoordinator().queue().jobs());
        var inside =
                new dev.friendai.agent.autonomy.ReflexStep("place_block", placeArgs(h, "minecraft:chest", 5, 2, 5));
        var outside =
                new dev.friendai.agent.autonomy.ReflexStep("place_block", placeArgs(h, "minecraft:chest", 12, 2, 12));
        h.assertValueEqual(
                FreeTimeTickTestAccess.reviewTemplate(config, c, NeedKind.STORAGE, List.of(inside)),
                "place-protected",
                "a free-time place_block inside the protected home is refused before queueing");
        h.assertValueEqual(
                FreeTimeTickTestAccess.reviewTemplate(config, c, NeedKind.STORAGE, List.of(outside)),
                "",
                "a place_block outside every protected place is admitted");
        config.freeTime.approvedBuildPlaces = List.of("home");
        runtime.applyConfig(config);
        FreeTimeTickTestAccess.tick(driver, c, now + 240_000L);
        var resumed = driver.state(owner).developmentFor(body);
        h.assertTrue(
                resumed != null && "STORAGE".equals(resumed.milestoneId()),
                "the approved home resumes the storage milestone: " + resumed);
        h.assertTrue(
                resumed.blocker().isEmpty(), "the blocker clears once home is an approved build place: " + resumed);
        h.assertTrue(resumed.nextStep().contains("chest"), "the storage next step returns: " + resumed);
        driver.stop(owner, "test over");
        h.succeed();
    }

    /** A lasting owner priority survives reloads and orders, while urgent needs and permissions stay ahead. */
    @GameTest(environment = "friendai-gametest:free_time_daylight", structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void aLastingFreeTimePrioritySurvivesReloadAndYieldsToUrgentNeedsAndOwnerOrders(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        var runtime = GameTestSupport.runtime(h);
        var driver = driver(h);
        var brains = runtime.sessions();
        brains.setPlannerOverride(owner, input -> CompletableFuture.completedFuture(jumpPlan()));
        dev.friendai.foundation.companion.CompanionId body = c.companionId().orElseThrow();
        driver.setPriority(owner, dev.friendai.agent.autonomy.FreeTimePriority.FOOD_AND_FARMING);
        h.assertValueEqual(
                driver.state(owner).priority(),
                dev.friendai.agent.autonomy.FreeTimePriority.FOOD_AND_FARMING,
                "the owner preference is stored");
        var reloaded = dev.friendai.agent.autonomy.FreeTimeSave.decode(
                        dev.friendai.agent.autonomy.FreeTimeSave.encode(driver.state(owner)))
                .orElseThrow();
        h.assertValueEqual(
                reloaded.priority(),
                dev.friendai.agent.autonomy.FreeTimePriority.FOOD_AND_FARMING,
                "the preference survives a save and reload");
        runtime.freeTime().update(owner, ignored -> reloaded);

        long now = System.currentTimeMillis() + 120_000L;
        driver.start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        FreeTimeTickTestAccess.tick(driver, c, now);
        var state = driver.state(owner);
        h.assertTrue(state.awaitingChoice(), "the director is asked to choose");
        h.assertValueEqual(
                state.developmentFor(body).milestoneId(),
                "FOOD",
                "food preference ranks the eligible food milestone first");
        var status = driver.status(owner);
        h.assertTrue(status.preference().contains("food"), "status shows the effective preference: " + status);
        h.assertTrue(
                dev.friendai.agent.autonomy.FreeTimeText.statusLine(status).contains("preference: food and farming"),
                dev.friendai.agent.autonomy.FreeTimeText.statusLine(status));

        var chosen = driver.choose(c, "practise jumping", List.of(), "", 5, "GEAR");
        h.assertFalse(chosen.error(), chosen.content());
        var otherWork = driver.status(owner);
        h.assertTrue(
                otherWork.preferenceNote().contains("active shift first: GEAR"),
                "status explains temporary other work: " + otherWork);

        driver.stop(owner, "owner order");
        var stopped = driver.state(owner);
        h.assertFalse(stopped.on(), "owner order ended free time");
        h.assertValueEqual(
                stopped.priority(),
                dev.friendai.agent.autonomy.FreeTimePriority.FOOD_AND_FARMING,
                "the owner order leaves the preference intact");
        driver.start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        FreeTimeTickTestAccess.tick(driver, c, now + 240_000L);
        var resumed = driver.state(owner);
        h.assertTrue(resumed.awaitingChoice(), "the director is asked again after the order");
        h.assertTrue(
                "FOOD".equals(resumed.developmentFor(body).milestoneId()),
                "the preferred milestone resumes after the owner order");
        driver.stop(owner, "test over");

        // A hungry companion still gets the urgent reflex ahead of the preference.
        var bread = new ItemStack(Items.BREAD, 2);
        c.inventory().addItem(bread);
        drainHunger(h, c, 0);
        driver.start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        FreeTimeTickTestAccess.tick(driver, c, now + 300_000L);
        var hungry = driver.state(owner);
        h.assertTrue(
                hungry.shift() != null && hungry.shift().need() == NeedKind.HUNGER,
                "the urgent hunger reflex ignores the preference: " + hungry);
        driver.stop(owner, "test over");
        c.hunger().eat(20, 1.0f);

        // A prohibited building milestone waits with a concrete reason instead of being selected or run.
        var off = runtime.config();
        boolean previousBuilding = off.freeTime.allowBuilding;
        try {
            off.freeTime.allowBuilding = false;
            runtime.applyConfig(off);
            runtime.freeTime()
                    .setDevelopment(
                            owner,
                            body,
                            new dev.friendai.agent.autonomy.DevelopmentPlan.State(
                                    "SHELTER", 500L, "build a house", ""));
            driver.setPriority(owner, dev.friendai.agent.autonomy.FreeTimePriority.BASE_AND_WORKSHOP);
            driver.start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
            FreeTimeTickTestAccess.tick(driver, c, now + 360_000L);
            var blocked = driver.state(owner);
            var milestone = blocked.developmentFor(body);
            h.assertTrue(
                    milestone != null && "SHELTER".equals(milestone.milestoneId()),
                    "the milestone waits: " + milestone);
            h.assertValueEqual(milestone.blocker(), "construction is disabled", "the reason is concrete");
            var blockedStatus = driver.status(owner);
            h.assertTrue(
                    blockedStatus.preferenceNote().contains("construction is disabled"),
                    blockedStatus.preferenceNote());
            driver.stop(owner, "test over");
        } finally {
            off.freeTime.allowBuilding = previousBuilding;
            runtime.applyConfig(off);
        }

        // Clearing the preference returns the default behavior and is saved too.
        driver.setPriority(owner, dev.friendai.agent.autonomy.FreeTimePriority.NONE);
        h.assertValueEqual(
                driver.state(owner).priority(),
                dev.friendai.agent.autonomy.FreeTimePriority.NONE,
                "clearing restores the default");
        h.assertValueEqual(
                dev.friendai.agent.autonomy.FreeTimeSave.decode(
                                dev.friendai.agent.autonomy.FreeTimeSave.encode(driver.state(owner)))
                        .orElseThrow()
                        .priority(),
                dev.friendai.agent.autonomy.FreeTimePriority.NONE,
                "the cleared preference stays cleared after reload");
        h.succeed();
    }

    /** The owner's approved places and travel limit review each autonomous work kind and every plan step. */
    @GameTest(environment = "friendai-gametest:free_time_daylight", structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void autonomyApprovedPlacesReviewEachWorkKindAndFollowUpSteps(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = companion(h);
        rememberPlace(h, c, "base", PlaceKind.HOUSE, 2, 2, 2, 4);
        rememberPlace(h, c, "buildpad", PlaceKind.LANDMARK, 8, 2, 2, 2);
        rememberPlace(h, c, "grove", PlaceKind.LANDMARK, 2, 2, 8, 2);
        rememberPlace(h, c, "mine", PlaceKind.MINE, 8, 2, 8, 2);
        var config = dev.friendai.infrastructure.config.ServerConfig.defaults();
        config.freeTime.allowBuilding = true;
        config.freeTime.approvedBuildPlaces = List.of("buildpad");
        config.freeTime.approvedGatherPlaces = List.of("grove");
        config.freeTime.approvedMinePlaces = List.of("mine");
        config.freeTime.travelLimitBlocks = 100;

        var buildIn = new dev.friendai.agent.autonomy.ReflexStep(
                "place_block", placeArgs(h, "minecraft:cobblestone", 8, 2, 2));
        var buildOut = new dev.friendai.agent.autonomy.ReflexStep(
                "place_block", placeArgs(h, "minecraft:cobblestone", 5, 2, 5));
        h.assertValueEqual(
                FreeTimeTickTestAccess.reviewTemplate(config, c, NeedKind.BUILD, List.of(buildIn)),
                "",
                "construction inside its approved place is admitted");
        h.assertValueEqual(
                FreeTimeTickTestAccess.reviewTemplate(config, c, NeedKind.BUILD, List.of(buildOut)),
                "outside-bounds",
                "construction outside every approved build place is refused");
        h.assertValueEqual(
                FreeTimeTickTestAccess.reviewTemplate(config, c, NeedKind.BUILD, List.of(buildIn, buildOut)),
                "outside-bounds",
                "a follow-up step outside the boundary refuses the whole drafted plan");

        var fellIn =
                new dev.friendai.agent.autonomy.ReflexStep("fell_tree", searchArgs(h, "minecraft:oak_log", 2, 2, 8));
        var fellOut =
                new dev.friendai.agent.autonomy.ReflexStep("fell_tree", searchArgs(h, "minecraft:oak_log", 2, 2, 2));
        h.assertValueEqual(
                FreeTimeTickTestAccess.reviewTemplate(config, c, NeedKind.BUILD, List.of(fellIn)),
                "",
                "gathering inside its approved grove is admitted");
        h.assertValueEqual(
                FreeTimeTickTestAccess.reviewTemplate(config, c, NeedKind.BUILD, List.of(fellOut)),
                "outside-bounds",
                "gathering outside the approved grove is refused");
        var mineIn =
                new dev.friendai.agent.autonomy.ReflexStep("mine_blocks", searchArgs(h, "minecraft:stone", 8, 2, 8));
        var mineOut =
                new dev.friendai.agent.autonomy.ReflexStep("mine_blocks", searchArgs(h, "minecraft:stone", 2, 2, 2));
        h.assertValueEqual(
                FreeTimeTickTestAccess.reviewTemplate(config, c, NeedKind.BUILD, List.of(mineIn)),
                "",
                "mining inside its approved mine is admitted");
        h.assertValueEqual(
                FreeTimeTickTestAccess.reviewTemplate(config, c, NeedKind.BUILD, List.of(mineOut)),
                "outside-bounds",
                "mining outside the approved mine is refused");

        // The travel limit is measured from the remembered base; the exact boundary is allowed and one block past is
        // not.
        config.freeTime.travelLimitBlocks = 6;
        var atLimit = new dev.friendai.agent.autonomy.ReflexStep(
                "place_block", placeArgs(h, "minecraft:cobblestone", 8, 2, 2));
        var pastLimit = new dev.friendai.agent.autonomy.ReflexStep(
                "place_block", placeArgs(h, "minecraft:cobblestone", 9, 2, 2));
        h.assertValueEqual(
                FreeTimeTickTestAccess.reviewTemplate(config, c, NeedKind.BUILD, List.of(atLimit)),
                "",
                "a target on the travel limit boundary is allowed");
        h.assertValueEqual(
                FreeTimeTickTestAccess.reviewTemplate(config, c, NeedKind.BUILD, List.of(pastLimit)),
                "outside-bounds",
                "a target past the travel limit boundary is refused");
        h.succeed();
    }

    /** A lowered travel limit stops active autonomous work, while the owner's own order keeps normal access. */
    @GameTest(environment = "friendai-gametest:free_time_bounds", structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void autonomyBoundsStopActiveQueuedWorkOnLimitChangeButKeepOwnerOrders(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        var runtime = GameTestSupport.runtime(h);
        rememberPlace(h, c, "base", PlaceKind.HOUSE, 2, 2, 2, 4);
        rememberPlace(h, c, "buildpad", PlaceKind.LANDMARK, 9, 2, 9, 2);
        var config = runtime.config();
        config.freeTime.approvedBuildPlaces = List.of("buildpad");
        config.freeTime.travelLimitBlocks = 4;
        runtime.applyConfig(config);
        var driver = driver(h);
        long plan = shiftPlan(h, c, "[{\"tool\":\"wait\",\"args\":{\"seconds\":30}}]");
        c.executionCoordinator().tick();
        h.assertTrue(c.executionCoordinator().autonomousActive(), "the free-time plan is running");
        // The owner's own plan is not free time and is never stopped by the limit.
        var builtins = dev.friendai.server.agent.tools.FriendaiTools.build(
                () -> 16, dev.friendai.features.memory.minecraft.tool.MemoryAccess.DISABLED);
        c.executionCoordinator().setBuildTools(builtins.taskTools());
        c.inventory().addItem(new ItemStack(Items.COBBLESTONE, 4));
        BlockPos ownerTarget = h.absolutePos(new BlockPos(6, 2, 6));
        long ownerPlan = placeCobblestone(c.executionCoordinator(), c, ownerTarget, false);
        // Simulate the companion beyond the lowered limit while free time runs.
        var far = h.absoluteVec(new Vec3(8.0, 2, 8.0));
        c.teleportTo(far.x, far.y, far.z);
        h.succeedWhen(() -> {
            c.executionCoordinator().tick();
            var archived = c.executionCoordinator().queue().archives().stream()
                    .filter(record -> record.id() == plan)
                    .findFirst()
                    .orElse(null);
            h.assertTrue(
                    archived != null && !archived.success(),
                    "the autonomous plan stops when the lowered travel limit is exceeded: " + archived);
            h.assertFalse(
                    c.executionCoordinator().autonomousActive()
                            || c.executionCoordinator().autonomousWorkQueued(),
                    "no autonomous travel work keeps running past the limit");
            h.assertBlockPresent(Blocks.COBBLESTONE, 6, 2, 6);
            h.assertTrue(
                    c.executionCoordinator().queue().plan(ownerPlan).isEmpty()
                            || c.executionCoordinator().queue().planStatus(ownerPlan)
                                    != dev.friendai.execution.queue.PlanStatus.ACTIVE,
                    "the owner plan ran to completion outside the free-time limit");
            driver.stop(owner, "test over");
        });
    }

    /**
     * An approved named quarry is a work area rather than a build, with the legacy place toggle off; an unapproved
     * target inside the travel limit is refused with a typed bounds failure and its block stays intact.
     */
    @GameTest(
            environment = "friendai-gametest:free_time_mining_bounds",
            structure = GameTestArenas.ARENA_16,
            maxTicks = 900)
    public void autonomousMiningObeysApprovedQuarryWithoutLegacyPlaceToggle(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        rememberPlace(h, c, "base", PlaceKind.HOUSE, 2, 2, 2, 4);
        rememberPlace(h, c, "quarry", PlaceKind.MINE, 8, 2, 8, 2);
        var runtime = GameTestSupport.runtime(h);
        var config = runtime.config();
        config.freeTime.protectPlaces = false;
        config.freeTime.approvedMinePlaces = List.of("quarry");
        config.freeTime.travelLimitBlocks = 100;
        runtime.applyConfig(config);
        h.setBlock(8, 2, 8, Blocks.DIRT);
        h.setBlock(6, 2, 6, Blocks.DIRT);
        var freeTime = driver(h);
        var approvedArgs = new com.google.gson.JsonObject();
        approvedArgs.addProperty("x", h.absolutePos(new BlockPos(8, 2, 8)).getX());
        approvedArgs.addProperty("y", h.absolutePos(new BlockPos(8, 2, 8)).getY());
        approvedArgs.addProperty("z", h.absolutePos(new BlockPos(8, 2, 8)).getZ());
        var approvedStep = new com.google.gson.JsonObject();
        approvedStep.addProperty("tool", "mine_block_at");
        approvedStep.add("args", approvedArgs);
        var approvedSteps = new com.google.gson.JsonArray();
        approvedSteps.add(approvedStep);
        long approvedPlan = shiftPlan(h, c, approvedSteps.toString());
        int[] phase = {0};
        long[] expected = {0};
        h.succeedWhen(() -> {
            c.executionCoordinator().tick();
            if (phase[0] == 0) {
                h.assertTrue(
                        h.getBlockState(new BlockPos(8, 2, 8)).is(Blocks.AIR),
                        "the approved quarry block is mined with the legacy place toggle off");
                {
                    freeTime.stop(owner, "approved done");
                    var args = new com.google.gson.JsonObject();
                    args.addProperty("x", h.absolutePos(new BlockPos(6, 2, 6)).getX());
                    args.addProperty("y", h.absolutePos(new BlockPos(6, 2, 6)).getY());
                    args.addProperty("z", h.absolutePos(new BlockPos(6, 2, 6)).getZ());
                    var step = new com.google.gson.JsonObject();
                    step.addProperty("tool", "mine_block_at");
                    step.add("args", args);
                    var steps = new com.google.gson.JsonArray();
                    steps.add(step);
                    expected[0] = shiftPlan(h, c, steps.toString());
                    phase[0] = 1;
                }
                return;
            }
            c.executionCoordinator().tick();
            var archived = c.executionCoordinator().queue().archives().stream()
                    .filter(record -> record.id() == expected[0])
                    .findFirst()
                    .orElse(null);
            h.assertTrue(archived != null, "the unapproved autonomous plan settles");
            h.assertTrue(!archived.success(), "mining outside the approved quarry is refused: " + archived);
            h.assertTrue(archived.summary().contains("approved"), archived.summary());
            h.assertTrue(
                    h.getBlockState(new BlockPos(6, 2, 6)).is(Blocks.DIRT), "the unapproved target block stays intact");
            freeTime.stop(owner, "test over");
        });
    }

    private static void rememberPlace(
            GameTestHelper h, CompanionEntity c, String name, PlaceKind kind, int x, int y, int z, int radius) {
        BlockPos anchor = h.absolutePos(new BlockPos(x, y, z));
        GameTestSupport.runtime(c.level().getServer())
                .placeService()
                .book(c)
                .remember(
                        new PlaceValues(
                                name,
                                kind,
                                "",
                                c.level().dimension().identifier().toString(),
                                new Pos(anchor.getX(), anchor.getY(), anchor.getZ()),
                                radius,
                                Set.of(),
                                PlaceSource.MANUAL,
                                c.ownerUuid(),
                                ""),
                        c.level().getGameTime());
    }

    private static com.google.gson.JsonObject placeArgs(GameTestHelper h, String block, int x, int y, int z) {
        var args = new com.google.gson.JsonObject();
        args.addProperty("block", block);
        BlockPos absolute = h.absolutePos(new BlockPos(x, y, z));
        args.addProperty("x", absolute.getX());
        args.addProperty("y", absolute.getY());
        args.addProperty("z", absolute.getZ());
        return args;
    }

    private static com.google.gson.JsonObject searchArgs(GameTestHelper h, String block, int x, int y, int z) {
        var args = new com.google.gson.JsonObject();
        args.addProperty("block", block);
        args.addProperty("count", 1);
        BlockPos absolute = h.absolutePos(new BlockPos(x, y, z));
        args.addProperty("x", absolute.getX());
        args.addProperty("y", absolute.getY());
        args.addProperty("z", absolute.getZ());
        return args;
    }

    /** An autonomous craft cannot spend carried stock below the owner's floor, while an owner order still can. */
    @GameTest(environment = "friendai-gametest:free_time_floors", structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void autonomousCraftRespectsOwnerSpendingFloorAndOwnerCraftKeepsAccess(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = onlineCompanion(h);
        var runtime = GameTestSupport.runtime(h);
        var config = runtime.config();
        config.freeTime.spendFloors = java.util.Map.of("minecraft:oak_planks", 12, "minecraft:coal", 16);
        runtime.applyConfig(config);
        c.inventory().setItem(0, new ItemStack(Items.OAK_PLANKS, 10));
        long first = shiftPlan(h, c, "[{\"tool\":\"craft_item\",\"args\":{\"item\":\"minecraft:stick\",\"count\":1}}]");
        long[] phase = {0, 0};
        h.succeedWhen(() -> {
            c.executionCoordinator().tick();
            if (phase[0] == 0) {
                h.assertTrue(
                        c.executionCoordinator().queue().archives().stream().anyMatch(record -> record.id() == first),
                        "waiting for the floor-blocked autonomous craft: "
                                + c.executionCoordinator().queue().archives());
                h.assertValueEqual(
                        c.inventory().countItem(Items.OAK_PLANKS), 10, "no planks were spent below the floor");
                h.assertValueEqual(c.inventory().countItem(Items.STICK), 0, "no sticks were crafted below the floor");
                c.inventory().addItem(new ItemStack(Items.OAK_PLANKS, 4));
                long second = shiftPlan(
                        h, c, "[{\"tool\":\"craft_item\",\"args\":{\"item\":\"minecraft:stick\",\"count\":1}}]");
                phase[0] = 1;
                phase[1] = second;
                h.assertTrue(false, "waiting for the craft above the floor");
                return;
            }
            if (phase[0] == 1) {
                h.assertTrue(
                        c.executionCoordinator().queue().archives().stream()
                                .anyMatch(record -> record.id() == phase[1]),
                        "waiting for the craft above the floor: "
                                + c.executionCoordinator().queue().archives());
                h.assertValueEqual(
                        c.inventory().countItem(Items.OAK_PLANKS), 12, "surplus above the floor was crafted");
                h.assertTrue(c.inventory().countItem(Items.STICK) > 0, "the craft produced sticks");
                long owned =
                        ownerPlan(c, "[{\"tool\":\"craft_item\",\"args\":{\"item\":\"minecraft:stick\",\"count\":1}}]");
                phase[0] = 2;
                phase[1] = owned;
                h.assertTrue(false, "waiting for the owner's own craft");
                return;
            }
            h.assertTrue(
                    c.executionCoordinator().queue().archives().stream().anyMatch(record -> record.id() == phase[1]),
                    "waiting for the owner's own craft");
            h.assertValueEqual(c.inventory().countItem(Items.OAK_PLANKS), 10, "the owner's order keeps normal access");
        });
    }

    /** Two autonomous withdrawals share the surplus above the floor; an owner order may still take below it. */
    @GameTest(environment = "friendai-gametest:free_time_floors", structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void twoCompanionsShareStorageSurplusAboveOwnerFloorAndOwnerTakeKeepsAccess(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        OnlineCrew crew = onlineCrew(h, "floors-crew");
        var runtime = GameTestSupport.runtime(h);
        var config = runtime.config();
        config.freeTime.spendFloors = java.util.Map.of("minecraft:oak_planks", 12, "minecraft:coal", 16);
        runtime.applyConfig(config);
        h.setBlock(new BlockPos(3, 2, 3), Blocks.CHEST);
        rememberPlace(h, crew.first(), "pantry", PlaceKind.STORAGE, 3, 2, 3, 2);
        BlockPos chestPos = h.absolutePos(new BlockPos(3, 2, 3));
        Container chest = (Container) h.getLevel().getBlockEntity(chestPos);
        chest.setItem(0, new ItemStack(Items.COAL, 20));
        var firstSpot = h.absoluteVec(new Vec3(2.0, 2, 2.0));
        crew.first().teleportTo(firstSpot.x, firstSpot.y, firstSpot.z);
        var secondSpot = h.absoluteVec(new Vec3(4.0, 2, 2.0));
        crew.second().teleportTo(secondSpot.x, secondSpot.y, secondSpot.z);
        String args = "\"item\":\"minecraft:coal\",\"count\":10,\"x\":" + chestPos.getX() + ",\"y\":" + chestPos.getY()
                + ",\"z\":" + chestPos.getZ();
        String steps = "[{\"tool\":\"take_items\",\"args\":{" + args + "}}]";
        long firstPlan = shiftPlan(h, crew.first(), steps);
        long secondPlan = shiftPlan(h, crew.second(), steps);
        long[] phase = {0, 0};
        h.succeedWhen(() -> {
            crew.first().executionCoordinator().tick();
            crew.second().executionCoordinator().tick();
            if (phase[0] == 0) {
                boolean bothDone = crew.first().executionCoordinator().queue().archives().stream()
                                .anyMatch(record -> record.id() == firstPlan)
                        && crew.second().executionCoordinator().queue().archives().stream()
                                .anyMatch(record -> record.id() == secondPlan);
                h.assertTrue(
                        bothDone,
                        "waiting for both autonomous withdrawals: "
                                + crew.first().executionCoordinator().queue().archives() + " / "
                                + crew.second().executionCoordinator().queue().archives());
                h.assertValueEqual(
                        count(chest, Items.COAL),
                        16,
                        "the owner's floor is left in shared storage: "
                                + crew.first().executionCoordinator().queue().archives() + " / "
                                + crew.second().executionCoordinator().queue().archives());
                int carried = crew.first().inventory().countItem(Items.COAL)
                        + crew.second().inventory().countItem(Items.COAL);
                h.assertValueEqual(carried, 4, "only the surplus above the floor moved");
                long owned = ownerPlan(crew.first(), steps.replace("\"count\":10", "\"count\":8"));
                phase[0] = 1;
                phase[1] = owned;
                h.assertTrue(false, "waiting for the owner's own withdrawal");
                return;
            }
            h.assertTrue(
                    crew.first().executionCoordinator().queue().archives().stream()
                            .anyMatch(record -> record.id() == phase[1]),
                    "waiting for the owner's own withdrawal: "
                            + crew.first().executionCoordinator().queue().archives());
            h.assertValueEqual(count(chest, Items.COAL), 8, "the owner's order takes below the floor normally");
        });
    }

    /** Queues one ordinary owner plan through the real admission, never marked as free time's own. */
    private static long ownerPlan(CompanionEntity c, String steps) {
        var builtins = dev.friendai.server.agent.tools.FriendaiTools.build(
                () -> 16, dev.friendai.features.memory.minecraft.tool.MemoryAccess.DISABLED);
        var caller = new dev.friendai.execution.tool.Caller(
                c.ownerUuid(), "", dev.friendai.execution.tool.AccessLevel.OWNER);
        var result = GameTestToolRegistry.addPlan(
                c,
                caller,
                com.google.gson.JsonParser.parseString(
                                "{\"goal\":\"owner order\",\"on_failure\":\"stop_plan\",\"steps\":" + steps + "}")
                        .getAsJsonObject(),
                builtins.taskTools(),
                false,
                java.util.Set.of());
        hAssertPlanQueued(result);
        String content = result.content();
        long plan = queuePlanId(content).orElseThrow(() -> new IllegalStateException(content));
        c.executionCoordinator().setBuildTools(builtins.taskTools());
        return plan;
    }

    private static void hAssertPlanQueued(dev.friendai.execution.tool.ToolResult result) {
        if (result.error()) throw new IllegalStateException(result.content());
    }

    /** One known dark base site starts one bounded lighting action and stops once the real block is lit. */
    @GameTest(
            environment = "friendai-gametest:free_time_maintenance",
            structure = GameTestArenas.ARENA_16,
            maxTicks = 800)
    public void knownDarkBaseSiteStartsOneBoundedMaintenanceActionAndStopsAfterItIsLit(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        var runtime = GameTestSupport.runtime(h);
        var config = runtime.config();
        config.freeTime.allowBuilding = true;
        config.freeTime.approvedBuildPlaces = List.of("home");
        runtime.applyConfig(config);
        rememberPlace(h, c, "home", PlaceKind.HOUSE, 5, 2, 5, 4);
        h.setBlock(new BlockPos(4, 2, 4), Blocks.AIR);
        c.inventory().setItem(0, new ItemStack(Items.TORCH, 2));
        c.setItemSlot(net.minecraft.world.entity.EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
        c.setItemSlot(net.minecraft.world.entity.EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
        c.setItemSlot(net.minecraft.world.entity.EquipmentSlot.LEGS, new ItemStack(Items.IRON_LEGGINGS));
        c.setItemSlot(net.minecraft.world.entity.EquipmentSlot.FEET, new ItemStack(Items.IRON_BOOTS));
        var driver = driver(h);
        driver.start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        FreeTimeTickTestAccess.tick(driver, c, System.currentTimeMillis() + 120_000L);
        long[] phase = {0};
        h.succeedWhen(() -> {
            c.executionCoordinator().tick();
            if (phase[0] == 0) {
                h.assertValueEqual(
                        c.inventory().countItem(Items.TORCH),
                        1,
                        "the maintenance used exactly one carried torch; state=" + driver.state(owner));
                h.assertTrue(
                        c.executionCoordinator().queue().archives().stream()
                                .anyMatch(record -> record.goal().startsWith("free time: ")
                                        && record.stepCount() == 2
                                        && record.success()),
                        "one bounded maintenance shift finished: "
                                + c.executionCoordinator().queue().archives());
                BlockPos anchor = h.absolutePos(new BlockPos(5, 2, 5));
                int lit = 0;
                for (int dx = -4; dx <= 4; dx++) {
                    for (int dz = -4; dz <= 4; dz++) {
                        for (int dy = 0; dy <= 4; dy++) {
                            if (h.getLevel()
                                    .getBlockState(anchor.offset(dx, dy, dz))
                                    .is(Blocks.TORCH)) lit++;
                        }
                    }
                }
                h.assertValueEqual(lit, 1, "exactly one torch was placed inside the approved estate");
                FreeTimeTickTestAccess.tick(driver, c, System.currentTimeMillis() + 180_000L);
                var after = driver.state(owner);
                h.assertTrue(
                        after.shift() == null || after.shift().need() != NeedKind.LIGHT,
                        "the resolved light site starts no repeated maintenance: " + after);
                h.assertValueEqual(c.inventory().countItem(Items.TORCH), 1, "no second torch is spent");
                driver.stop(owner, "test over");
                phase[0] = 1;
            }
        });
    }

    /** A milestone ready to craft from carried ingredients starts the template without any provider request. */
    @GameTest(
            environment = "friendai-gametest:free_time_templates",
            structure = GameTestArenas.ARENA_16,
            maxTicks = 600)
    public void readyMilestoneCraftStartsFromVerifiedTemplateWithoutProviderRequest(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        var runtime = GameTestSupport.runtime(h);
        var config = runtime.config();
        config.skills.enabled = false;
        runtime.applyConfig(config);
        var requests = new java.util.concurrent.atomic.AtomicInteger();
        runtime.sessions().setGatewayOverride(owner, (system, messages, tools) -> {
            requests.incrementAndGet();
            return CompletableFuture.completedFuture(
                    new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0)));
        });
        rememberPlace(h, c, "hut", PlaceKind.HOUSE, 5, 2, 5, 6);
        rememberPlace(h, c, "pantry", PlaceKind.STORAGE, 5, 2, 6, 2);
        h.setBlock(new BlockPos(5, 2, 5), Blocks.BED.white());
        h.setBlock(new BlockPos(4, 2, 5), Blocks.CRAFTING_TABLE);
        h.setBlock(new BlockPos(4, 2, 6), Blocks.FURNACE);
        c.inventory().addItem(new ItemStack(Items.BREAD, 4));
        c.inventory().addItem(new ItemStack(Items.COAL, 2));
        c.inventory().addItem(new ItemStack(Items.STICK, 1));
        for (ItemStack gear : List.of(
                new ItemStack(Items.DIAMOND_PICKAXE),
                new ItemStack(Items.DIAMOND_AXE),
                new ItemStack(Items.DIAMOND_SWORD),
                new ItemStack(Items.SHIELD),
                new ItemStack(Items.BUCKET),
                new ItemStack(Items.CRAFTING_TABLE),
                new ItemStack(Items.FURNACE))) {
            c.inventory().addItem(gear);
        }
        c.setItemSlot(net.minecraft.world.entity.EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
        c.setItemSlot(net.minecraft.world.entity.EquipmentSlot.LEGS, new ItemStack(Items.IRON_LEGGINGS));
        var driver = driver(h);
        driver.start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        long started = System.nanoTime();
        FreeTimeTickTestAccess.tick(driver, c, System.currentTimeMillis() + 120_000L);
        long firstTaskMs = (System.nanoTime() - started) / 1_000_000L;
        h.assertTrue(
                requests.get() == 0,
                "no provider request was made for the ready craft; requests=" + requests.get() + " state="
                        + driver.state(owner));
        var shift = driver.state(owner).shift();
        h.assertTrue(shift != null, "the ready craft started a shift without the director");
        h.assertValueEqual(shift.need(), NeedKind.LIGHT, "the milestone lighting need selected the craft template");
        h.assertTrue(
                c.executionCoordinator().queue().planCount() > 0,
                "the verified craft plan was queued; elapsed=" + firstTaskMs + "ms");
        h.assertTrue(firstTaskMs < 3_000L, "the first task was queued quickly: " + firstTaskMs + "ms");
        driver.ownerActivity(owner, null, System.currentTimeMillis());
        h.succeedWhen(() -> {
            c.executionCoordinator().tick();
            h.assertTrue(
                    c.inventory().countItem(Items.TORCH) >= 4,
                    "waiting for the verified craft to produce torches; state=" + driver.state(owner));
            h.assertValueEqual(requests.get(), 0, "the ready work still used no provider request");
            h.assertValueEqual(c.inventory().countItem(Items.COAL), 1, "the craft spent one coal and one stick");
            h.assertValueEqual(c.inventory().countItem(Items.STICK), 0, "the craft spent one stick");
            driver.stop(owner, "test over");
        });
    }

    /** Carried raw ore with a nearby furnace and fuel starts the verified smelt template with no provider request. */
    @GameTest(
            environment = "friendai-gametest:free_time_templates",
            structure = GameTestArenas.ARENA_16,
            maxTicks = 2400)
    public void readyOreSmeltStartsFromVerifiedTemplateWithoutProviderRequest(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        var runtime = GameTestSupport.runtime(h);
        var config = runtime.config();
        config.skills.enabled = false;
        runtime.applyConfig(config);
        var requests = new java.util.concurrent.atomic.AtomicInteger();
        runtime.sessions().setGatewayOverride(owner, (system, messages, tools) -> {
            requests.incrementAndGet();
            return CompletableFuture.completedFuture(
                    new LlmResponse("[silent]", List.of(), StopReason.END, new Usage(0, 0)));
        });
        h.setBlock(new BlockPos(3, 2, 3), Blocks.FURNACE);
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(3, 2, 3))),
                "the nearby furnace is visible to the companion");
        c.inventory().addItem(new ItemStack(Items.BREAD, 4));
        c.inventory().addItem(new ItemStack(Items.RAW_IRON, 8));
        c.inventory().addItem(new ItemStack(Items.COAL, 1));
        for (ItemStack gear : List.of(
                new ItemStack(Items.DIAMOND_PICKAXE),
                new ItemStack(Items.DIAMOND_AXE),
                new ItemStack(Items.DIAMOND_SWORD),
                new ItemStack(Items.SHIELD),
                new ItemStack(Items.BUCKET),
                new ItemStack(Items.CRAFTING_TABLE),
                new ItemStack(Items.FURNACE))) {
            c.inventory().addItem(gear);
        }
        c.setItemSlot(net.minecraft.world.entity.EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
        c.setItemSlot(net.minecraft.world.entity.EquipmentSlot.LEGS, new ItemStack(Items.IRON_LEGGINGS));
        var driver = driver(h);
        driver.start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        long started = System.nanoTime();
        FreeTimeTickTestAccess.tick(driver, c, System.currentTimeMillis() + 120_000L);
        long firstTaskMs = (System.nanoTime() - started) / 1_000_000L;
        h.assertValueEqual(requests.get(), 0, "no provider request was made for the ready smelt");
        var shift = driver.state(owner).shift();
        h.assertTrue(shift != null, "the ready smelt started a shift without the director");
        h.assertValueEqual(shift.need(), NeedKind.PROCESS, "the raw-ore processing need selected the smelt template");
        h.assertTrue(
                c.executionCoordinator().queue().planCount() > 0,
                "the verified smelt plan was queued; elapsed=" + firstTaskMs + "ms");
        h.assertTrue(firstTaskMs < 3_000L, "the first smelt task was queued quickly: " + firstTaskMs + "ms");
        driver.ownerActivity(owner, null, System.currentTimeMillis());
        h.succeedWhen(() -> {
            c.executionCoordinator().tick();
            if (c.inventory().countItem(Items.IRON_INGOT) < 4) {
                h.assertTrue(
                        driver.state(owner).shift() != null,
                        "waiting for the smelt shift; state=" + driver.state(owner));
                h.assertTrue(
                        false,
                        "waiting for the smelt to finish; ingots="
                                + c.inventory().countItem(Items.IRON_INGOT));
            }
            h.assertValueEqual(requests.get(), 0, "the ready smelt still used no provider request");
            h.assertValueEqual(c.inventory().countItem(Items.RAW_IRON), 4, "the bounded batch smelted four raw ore");
            driver.stop(owner, "test over");
        });
    }

    /** An owner who is online, whose brain never reaches a real model. */
    /** Facility probes verify a roofed shelter, exact stations, open storage, a farm cycle and a mine way out. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void facilityProbesRequireVerifiedShelterStationsStorageFarmAndMine(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = companion(h);
        rememberPlace(h, c, "home", PlaceKind.HOUSE, 8, 3, 8, 1);
        rememberPlace(h, c, "pantry", PlaceKind.STORAGE, 11, 3, 8, 1);
        rememberPlace(h, c, "farm", PlaceKind.FARM, 5, 3, 11, 2);
        rememberPlace(h, c, "mine", PlaceKind.MINE, 12, 3, 12, 1);
        var runtime = GameTestSupport.runtime(h);
        // One solid block is not a shelter.
        h.setBlock(new BlockPos(8, 3, 8), Blocks.STONE);
        var bare = dev.friendai.server.agent.DevelopmentFactsBuilder.probeFacilities(
                runtime.placeService(), List.of(c), c.ownerUuid());
        h.assertTrue(bare != null && !bare.sheltered(), "a lone solid block must not qualify as shelter: " + bare);
        // Floor, headroom and a roof make the house qualify.
        for (int x = 7; x <= 9; x++) {
            for (int z = 7; z <= 9; z++) {
                h.setBlock(new BlockPos(x, 2, z), Blocks.OAK_PLANKS);
                h.setBlock(new BlockPos(x, 3, z), Blocks.AIR);
                h.setBlock(new BlockPos(x, 4, z), Blocks.AIR);
                h.setBlock(new BlockPos(x, 5, z), Blocks.OAK_PLANKS);
            }
        }
        h.setBlock(new BlockPos(8, 3, 8), Blocks.AIR);
        // Storage is usable only while its top can be opened.
        h.setBlock(new BlockPos(11, 3, 8), Blocks.CHEST);
        h.setBlock(new BlockPos(11, 4, 8), Blocks.STONE);
        // A lone furnace must never set the crafting-table fact too.
        h.setBlock(new BlockPos(6, 2, 8), Blocks.STONE);
        h.setBlock(new BlockPos(6, 3, 8), Blocks.FURNACE);
        for (int x = 7; x <= 8; x++) h.setBlock(new BlockPos(x, 2, 8), Blocks.STONE);
        h.setBlock(new BlockPos(7, 3, 8), Blocks.AIR);
        h.setBlock(new BlockPos(7, 4, 8), Blocks.AIR);
        // Farm needs tilled soil, water and a planted crop.
        h.setBlock(new BlockPos(5, 3, 11), Blocks.FARMLAND);
        h.setBlock(new BlockPos(6, 3, 11), Blocks.WATER);
        h.setBlock(new BlockPos(5, 4, 11), Blocks.WHEAT);
        // Mine needs a standable shaft cell with a way out.
        h.setBlock(new BlockPos(12, 2, 12), Blocks.STONE);
        h.setBlock(new BlockPos(12, 3, 12), Blocks.AIR);
        h.setBlock(new BlockPos(12, 4, 12), Blocks.AIR);
        h.setBlock(new BlockPos(13, 2, 12), Blocks.STONE);
        h.setBlock(new BlockPos(13, 3, 12), Blocks.AIR);
        h.setBlock(new BlockPos(13, 4, 12), Blocks.AIR);

        var partial = dev.friendai.server.agent.DevelopmentFactsBuilder.probeFacilities(
                runtime.placeService(), List.of(c), c.ownerUuid());
        h.assertTrue(partial != null && partial.sheltered(), "the roofed house qualifies: " + partial);
        h.assertTrue(partial.hasFurnace(), "the furnace is seen: " + partial);
        h.assertFalse(partial.hasCraftingTable(), "a lone furnace is not a crafting table: " + partial);
        h.assertFalse(partial.storageUsable(), "a covered chest is not usable storage: " + partial);
        h.assertTrue(partial.farmUsable(), "tilled soil with water and a crop is a usable farm: " + partial);
        h.assertTrue(partial.mineReachable(), "a standable mine cell with an outlet is reachable: " + partial);

        h.setBlock(new BlockPos(11, 4, 8), Blocks.AIR);
        h.setBlock(new BlockPos(5, 3, 8), Blocks.OAK_PLANKS);
        h.setBlock(new BlockPos(4, 3, 8), Blocks.CRAFTING_TABLE);
        // Give the crafting table a usable stance on its other side too.
        for (int x = 3; x <= 4; x++) h.setBlock(new BlockPos(x, 2, 8), Blocks.STONE);
        h.setBlock(new BlockPos(3, 3, 8), Blocks.AIR);
        h.setBlock(new BlockPos(3, 4, 8), Blocks.AIR);
        h.setBlock(new BlockPos(6, 3, 11), Blocks.STONE);
        for (int x = 11; x <= 13; x++) {
            for (int z = 11; z <= 13; z++) {
                if (x != 12 || z != 12) h.setBlock(new BlockPos(x, 3, z), Blocks.STONE);
            }
        }
        var complete = dev.friendai.server.agent.DevelopmentFactsBuilder.probeFacilities(
                runtime.placeService(), List.of(c), c.ownerUuid());
        h.assertTrue(complete != null && complete.hasCraftingTable(), "the crafting table is seen: " + complete);
        h.assertTrue(complete.hasFurnace(), "the furnace is still seen: " + complete);
        h.assertTrue(complete.storageUsable(), "the opened chest is usable storage: " + complete);
        h.assertFalse(complete.farmUsable(), "a farm without water is unusable: " + complete);
        h.assertFalse(complete.mineReachable(), "a blocked mine exit is unusable: " + complete);
        h.succeed();
    }

    private static CompanionEntity onlineCompanion(GameTestHelper h) {
        var player = mockOwner(h).player();
        var brains = GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        brains.setGatewayOverride(
                player.getUUID(),
                (system, messages, tools) -> java.util.concurrent.CompletableFuture.failedFuture(
                        new IllegalStateException("no model in tests")));
        return registered(h, player.getUUID());
    }

    @GameTest(maxTicks = 400)
    public void timedOutHungerWaitsForSafeFood(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity companion = onlineCompanion(h);
        UUID owner = companion.ownerUuid();
        var driver = driver(h);
        drainHunger(h, companion, 6);
        driver.start(companion, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        long start = System.currentTimeMillis() + 60_000;
        shiftPlan(h, companion, "[{\"tool\":\"jump\",\"args\":\"{}\"}]", NeedKind.HUNGER, start - 1);
        FreeTimeTickTestAccess.tick(driver, companion, start);
        Long blockedUntil = driver.state(owner).cooldownUntil().get(NeedKind.HUNGER);
        h.assertTrue(blockedUntil != null && blockedUntil > start, "an expired hunger attempt cools down");

        companion.inventory().addItem(new ItemStack(Items.ROTTEN_FLESH));
        FreeTimeTickTestAccess.tick(driver, companion, start + 6_000);
        h.assertValueEqual(
                driver.state(owner).cooldownUntil().get(NeedKind.HUNGER),
                blockedUntil,
                "unsafe food keeps the cooldown");

        companion.inventory().addItem(new ItemStack(Items.BREAD));
        FreeTimeTickTestAccess.tick(driver, companion, start + 12_000);
        var resumed = driver.state(owner).shift();
        h.assertTrue(resumed != null && resumed.need() == NeedKind.HUNGER, "safe food reopens the hungry reflex");
        h.assertTrue(
                driver.state(owner).cooldownUntil().get(NeedKind.HUNGER) < blockedUntil, "the old blocker was cleared");
        driver.stop(owner, "test over");
        h.succeed();
    }

    @GameTest(maxTicks = 400)
    public void hungerReflexEats(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        drainHunger(h, c, 6);
        c.inventory().addItem(new ItemStack(Items.BREAD, 3));
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        h.succeedWhen(() -> {
            var state = driver(h).state(owner);
            h.assertTrue(
                    c.hunger().food() > 6, "the companion ate: " + c.hunger().food() + " " + state);
            h.assertTrue(
                    state.shift() != null && state.shift().need() == dev.friendai.agent.autonomy.NeedKind.HUNGER
                            || state.history().stream()
                                    .anyMatch(r -> r.need() == dev.friendai.agent.autonomy.NeedKind.HUNGER),
                    "the shift is a hunger reflex: " + state);
            driver(h).stop(owner, "test over");
        });
    }

    @GameTest(environment = "friendai-gametest:free_time_daylight", structure = GameTestArenas.ARENA_16, maxTicks = 900)
    public void farmCreationRegistersPlace(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        housePlace(h, c, "home", 4, 2, 4, 6);
        for (int x = 2; x <= 6; x++) {
            for (int z = 2; z <= 6; z++) {
                if (x == 4 && z == 4) {
                    h.setBlock(x, 1, z, Blocks.WATER);
                } else {
                    h.setBlock(x, 1, z, Blocks.FARMLAND);
                }
            }
        }
        c.inventory().addItem(new ItemStack(Items.WHEAT_SEEDS, 8));
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        h.succeedWhen(() -> {
            var state = driver(h).state(owner);
            boolean farm = GameTestSupport.runtime(c.level().getServer()).placeService().book(c).all().stream()
                    .anyMatch(place -> place.kind() == PlaceKind.FARM);
            h.assertTrue(farm, "the created farm is remembered: " + state);
            h.assertTrue(
                    state.history().stream()
                            .anyMatch(record -> record.need() == dev.friendai.agent.autonomy.NeedKind.FARM_CREATE),
                    "a farm-creation shift happened: " + state);
            driver(h).stop(owner, "test over");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void anAutoMineDoesNotProtectItsOwnSite(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(5, 2, 5, Blocks.DIORITE);
        CompanionEntity c = companion(h);
        c.inventory().addItem(new ItemStack(Items.IRON_PICKAXE));
        minePlace(h, c, "mine", 5, 2, 5, 8);
        BreakTask inside = breakIn(c, h.absolutePos(new BlockPos(5, 2, 5)), true);
        h.succeedWhen(() -> {
            h.assertTrue(
                    inside.last == dev.friendai.world.block.BlockBreaker.State.BROKEN,
                    "free time mines inside its own dig site: " + inside.last);
        });
    }

    @GameTest(maxTicks = 300)
    public void plannerFailureFallsBack(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        var brains = GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        brains.setPlannerOverride(
                owner,
                input -> java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("no plan")));
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        boolean[] chosen = {false};
        h.succeedWhen(() -> {
            var state = driver(h).state(owner);
            if (!chosen[0]) {
                h.assertTrue(state.awaitingChoice(), "the director is asked to choose");
                var result = driver(h).choose(c, "mine stone", java.util.List.of(), "", 5, "GEAR");
                h.assertTrue(!result.error(), result.content());
                chosen[0] = true;
                h.assertTrue(false, "wait for the planner failure and the fallback");
            }
            h.assertTrue(
                    state.shift() == null || state.shift().planId() != 0,
                    "a remaining shift has a linked plan: " + state);
            if (state.shift() != null) {
                h.assertTrue(
                        logged(h, owner, "shift started:"),
                        "the fallback plan's start is written to the log: " + state);
            }
            if (state.shift() == null) {
                h.assertTrue(
                        !state.history().isEmpty()
                                && state.history().getFirst().summary().startsWith("no plan:"),
                        "an unavailable fallback ends the shift with its planner failure: " + state);
            }
            h.assertTrue(
                    !state.cooldownUntil().containsKey(dev.friendai.agent.autonomy.NeedKind.GEAR),
                    "the need did not fail, so it is not cooling: " + state.cooldownUntil());
            driver(h).stop(owner, "test over");
        });
    }

    /** A silent director charges the existing backoff once; an idle watchdog cannot ask again on its own. */
    @GameTest(environment = "friendai-gametest:free_time_watchdog", maxTicks = 500)
    public void silentDirectorCannotBypassTheBackoff(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        var serverState = GameTestSupport.runtime(h.getLevel().getServer());
        var shortWatchdogConfig = serverState.config();
        shortWatchdogConfig.tasks.freeTimeWatchdogSec = 1;
        serverState.applyConfig(shortWatchdogConfig);
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        var driver = driver(h);
        long start = System.currentTimeMillis() + 60_000;
        FreeTimeTickTestAccess.tick(driver, c, start);
        var budget = driver.budget(owner, c.companionId().orElseThrow());
        h.assertTrue(driver.state(owner).awaitingChoice(), "the first decision asks the director");
        h.assertValueEqual(budget.used(start), 1, "one director request");
        h.assertTrue(
                FreeTimeTickTestAccess.choose(driver, c, start + 1_000).error(),
                "an answer received at the choice deadline cannot start a shift");
        FreeTimeTickTestAccess.tick(driver, c, start + 4_000);
        FreeTimeTickTestAccess.tick(driver, c, start + 6_000);

        h.assertValueEqual(budget.used(start + 6_000), 1, "watchdog cannot bypass budget");
        h.assertValueEqual(budget.failStreak(), 1, "charge the unanswered choice once");
        h.assertTrue(!driver.state(owner).awaitingChoice(), "the obsolete choice was cleared");
        driver.stop(owner, "test over");
        h.succeed();
    }

    @GameTest(environment = "friendai-gametest:free_time_daylight", maxTicks = 300)
    public void directorShift(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        var brains = GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        brains.setPlannerOverride(owner, input -> {
            h.assertTrue(!input.toolDigest().contains("attack_player"), "denied tools are not offered");
            return java.util.concurrent.CompletableFuture.completedFuture(jumpPlan());
        });
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        boolean[] chosen = {false};
        long[] plan = {0};
        h.succeedWhen(() -> {
            var state = driver(h).state(owner);
            if (!chosen[0]) {
                h.assertTrue(state.awaitingChoice(), "the director is asked to choose");
                var result = driver(h)
                        .choose(c, "practise jumping", java.util.List.of(), "I'll stretch my legs", 5, "EXPLORE");
                h.assertTrue(!result.error(), result.content());
                chosen[0] = true;
                h.assertTrue(false, "wait for the planner");
            }
            if (plan[0] == 0) {
                h.assertTrue(state.shift() != null && state.shift().planId() != 0, "the plan is linked: " + state);
                plan[0] = state.shift().planId();
                h.assertValueEqual(
                        c.executionCoordinator()
                                .queue()
                                .plan(plan[0])
                                .orElseThrow()
                                .priority(),
                        -10,
                        "priority");
            }
            h.assertTrue(state.shift() == null || state.shift().planId() != plan[0], "the shift ends with its plan");
            h.assertValueEqual(state.history().get(0).goal(), "practise jumping", "history");
            driver(h).stop(owner, "test over");
        });
    }

    @GameTest(maxTicks = 400)
    public void aFinishedTemplateClearsTheBackoff(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        var budget = driver(h).budget(owner, c.companionId().orElseThrow());
        for (int i = 0; i < dev.friendai.agent.tick.NudgeBackoff.MAX_STREAK; i++) {
            budget.failed();
        }
        h.assertTrue(!budget.backoffAllows(System.currentTimeMillis(), 60), "the director is backed off");
        shiftPlan(h, c, "[{\"tool\":\"jump\",\"args\":\"{}\"}]");
        h.succeedWhen(() -> {
            var state = driver(h).state(owner);
            if (state.history().isEmpty()) return;
            h.assertValueEqual(state.history().getFirst().success(), true, "the template shift ends well: " + state);
            h.assertValueEqual(budget.failStreak(), 0, "a good shift clears the backoff");
            driver(h).stop(owner, "test over");
        });
    }

    @GameTest(environment = "friendai-gametest:free_time_daylight", maxTicks = 300)
    public void latePlanAfterStopIsDropped(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        var brains = GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        var pending = new java.util.concurrent.CompletableFuture<dev.friendai.agent.plan.PlanProposal>();
        brains.setPlannerOverride(owner, input -> pending);
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        boolean[] stopped = {false};
        h.succeedWhen(() -> {
            if (!stopped[0]) {
                h.assertTrue(driver(h).state(owner).awaitingChoice(), "the director is asked to choose");
                driver(h).choose(c, "practise jumping", java.util.List.of(), "", 5, "EXPLORE");
                driver(h).stop(owner, "owner ended free time");
                pending.complete(jumpPlan());
                stopped[0] = true;
                h.assertTrue(false, "let the late answer arrive");
            }
            h.assertValueEqual(c.executionCoordinator().queue().planCount(), 0, "a late plan is not queued");
            h.assertTrue(!driver(h).state(owner).on(), "free time stays off");
        });
    }

    /**
     * Disabling autonomy while the planner thinks refuses the answer: no queued work, no fallback, and the shift ends
     * once with the policy that refused it instead of an unexplained wait.
     */
    @GameTest(environment = "friendai-gametest:free_time_admission_off", maxTicks = 400)
    public void aPlanArrivingAfterAutonomyIsDisabledIsRefused(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        var runtime = GameTestSupport.runtime(h.getLevel().getServer());
        var held = heldPlan(runtime.sessions(), owner);
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        boolean[] sent = {false};
        int[] waited = {0};
        h.succeedWhen(() -> {
            if (!sent[0]) {
                h.assertTrue(driver(h).state(owner).awaitingChoice(), "the director is asked to choose");
                var chosen = driver(h).choose(c, "practise jumping", java.util.List.of(), "", 5, "EXPLORE");
                h.assertTrue(!chosen.error(), "choose refused: " + chosen.content());
                dev.friendai.infrastructure.config.ServerConfig off = runtime.config();
                off.freeTime.enabled = false;
                runtime.applyConfig(off);
                held.answer().complete(jumpPlan());
                sent[0] = true;
                h.assertTrue(false, "let the answer arrive under the new settings");
            }
            h.assertTrue(++waited[0] >= 40, "waiting for the refused answer: " + waited[0]);
            var state = driver(h).state(owner);
            h.assertValueEqual(c.executionCoordinator().queue().planCount(), 0, "no plan is queued");
            h.assertTrue(state.shift() == null, "the shift ends instead of waiting: " + state);
            h.assertTrue(
                    !state.history().isEmpty()
                            && state.history().getFirst().summary().equals(PlanAdmission.DISABLED_SUMMARY),
                    "the end records the policy that refused the answer: " + state.history());
        });
    }

    /**
     * Logging out with offline work disabled refuses the answer the same way: nothing runs while the owner is away
     * without their permission.
     */
    @GameTest(environment = "friendai-gametest:free_time_admission_away", maxTicks = 400)
    public void aPlanArrivingWhileTheOwnerIsAwayWithoutOfflineWorkIsRefused(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        var runtime = GameTestSupport.runtime(h.getLevel().getServer());
        dev.friendai.infrastructure.config.ServerConfig cfg = runtime.config();
        cfg.freeTime.whileOffline = false;
        runtime.applyConfig(cfg);
        var held = heldPlan(runtime.sessions(), owner);
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        boolean[] sent = {false};
        int[] waited = {0};
        h.succeedWhen(() -> {
            if (!sent[0]) {
                h.assertTrue(driver(h).state(owner).awaitingChoice(), "the director is asked to choose");
                var chosen = driver(h).choose(c, "practise jumping", java.util.List.of(), "", 5, "EXPLORE");
                h.assertTrue(!chosen.error(), "choose refused: " + chosen.content());
                runtime.sessions().onOwnerLeft(owner);
                h.getLevel().getServer().getPlayerList().remove(c.owner().orElseThrow());
                held.answer().complete(jumpPlan());
                sent[0] = true;
                h.assertTrue(false, "let the answer arrive after the owner left");
            }
            h.assertTrue(++waited[0] >= 40, "waiting for the refused answer: " + waited[0]);
            var state = driver(h).state(owner);
            h.assertValueEqual(c.executionCoordinator().queue().planCount(), 0, "no plan is queued while away");
            h.assertTrue(state.shift() == null, "the shift ends instead of waiting: " + state);
            h.assertTrue(
                    !state.history().isEmpty()
                            && state.history().getFirst().summary().equals(PlanAdmission.OWNER_ABSENT_SUMMARY),
                    "the end records the absent owner: " + state.history());
        });
    }

    /** An unchanged eligible shift still applies its answer: the admission must not refuse what the tick allows. */
    @GameTest(environment = "friendai-gametest:free_time_admission", maxTicks = 300)
    public void anEligibleShiftStillAppliesTheAnswer(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        var brains = GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        var held = heldPlan(brains, owner);
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        boolean[] answered = {false};
        h.succeedWhen(() -> {
            if (!answered[0]) {
                h.assertTrue(driver(h).state(owner).awaitingChoice(), "the director is asked to choose");
                var chosen = driver(h).choose(c, "practise jumping", java.util.List.of(), "", 5, "EXPLORE");
                h.assertTrue(!chosen.error(), "choose refused: " + chosen.content());
                held.answer().complete(jumpPlan());
                answered[0] = true;
                h.assertTrue(false, "wait for the plan");
            }
            var state = driver(h).state(owner);
            h.assertTrue(
                    state.shift() != null && state.shift().planId() != 0, "an eligible answer is queued: " + state);
            h.assertTrue(c.executionCoordinator().queue().planCount() > 0, "the work is in the queue");
            driver(h).stop(owner, "test over");
        });
    }

    /** A teleport invalidates the planner reply in flight even though the shift itself survives. */
    @GameTest(environment = "friendai-gametest:free_time_daylight", maxTicks = 400)
    public void latePlanAfterInvalidationIsDropped(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        var brains = GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        var stale = new java.util.concurrent.CompletableFuture<dev.friendai.agent.plan.PlanProposal>();
        var fresh = new java.util.concurrent.CompletableFuture<dev.friendai.agent.plan.PlanProposal>();
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        brains.setPlannerOverride(owner, input -> calls.getAndIncrement() == 0 ? stale : fresh);
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        boolean[] sent = {false};
        int[] waited = {0};
        h.succeedWhen(() -> {
            if (!sent[0]) {
                h.assertTrue(driver(h).state(owner).awaitingChoice(), "the director is asked to choose");
                var chosen = driver(h).choose(c, "practise jumping", java.util.List.of(), "", 5, "EXPLORE");
                h.assertTrue(!chosen.error(), "choose refused: " + chosen.content());
                // The teleport request handler does exactly this before it cancels the brain.
                driver(h).invalidatePlanning(owner);
                stale.complete(stayPlan());
                sent[0] = true;
                h.assertTrue(false, "let the late answer arrive");
            }
            h.assertTrue(++waited[0] > 150, "waiting for a late plan to surface: " + waited[0]);
            var state = driver(h).state(owner);
            h.assertTrue(
                    state.history().stream()
                            .noneMatch(record -> record.summary().startsWith("no plan:")),
                    "the stale reply was acted on: "
                            + state.history().stream()
                                    .map(record -> record.summary())
                                    .toList());
            h.succeed();
        });
    }

    /** A held planner answer plus the stop predicate of every request the caller made, newest last. */
    private record HeldPlan(
            CompletableFuture<dev.friendai.agent.plan.PlanProposal> answer,
            java.util.List<java.util.function.BooleanSupplier> stops) {}

    private static HeldPlan heldPlan(dev.friendai.server.agent.CompanionSessions brains, UUID owner) {
        var pending = new CompletableFuture<dev.friendai.agent.plan.PlanProposal>();
        var stops = new java.util.concurrent.CopyOnWriteArrayList<java.util.function.BooleanSupplier>();
        brains.setPlannerOverride(owner, new dev.friendai.agent.plan.Planner() {
            @Override
            public CompletableFuture<dev.friendai.agent.plan.PlanProposal> propose(
                    dev.friendai.agent.plan.PlannerInput input) {
                return pending;
            }

            @Override
            public CompletableFuture<dev.friendai.agent.plan.PlanProposal> propose(
                    dev.friendai.agent.plan.PlannerInput input, java.util.function.BooleanSupplier cancelled) {
                stops.add(cancelled);
                return pending;
            }
        });
        return new HeldPlan(pending, stops);
    }

    /** A proposal that arrives after the body left the world must not queue work for it. */
    @GameTest(environment = "friendai-gametest:free_time_daylight", maxTicks = 400)
    public void latePlanAfterDeathIsDropped(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        var brains = GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        var held = heldPlan(brains, owner);
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        boolean[] sent = {false};
        boolean[] toldStopped = {false};
        int[] waited = {0};
        h.succeedWhen(() -> {
            if (!sent[0]) {
                h.assertTrue(driver(h).state(owner).awaitingChoice(), "the director is asked to choose");
                var chosen = driver(h).choose(c, "practise jumping", java.util.List.of(), "", 5, "EXPLORE");
                h.assertTrue(!chosen.error(), "choose refused: " + chosen.content());
                // The same notification the death and unload path sends before a replacement body exists.
                dev.friendai.entity.CompanionManager.get(h.getLevel().getServer())
                        .unregister(c);
                toldStopped[0] = lastStopped(held);
                held.answer().complete(jumpPlan());
                sent[0] = true;
                h.assertTrue(false, "let the late answer arrive");
            }
            h.assertTrue(++waited[0] >= 40, "waiting for the late answer: " + waited[0]);
            h.assertTrue(toldStopped[0], "the pending request learns that its body is gone");
            h.assertValueEqual(c.executionCoordinator().queue().planCount(), 0, "a plan for a removed body");
            var state = driver(h).state(owner);
            h.assertTrue(state.shift() == null || state.shift().planId() == 0, "the shift is not linked: " + state);
            h.succeed();
        });
    }

    /** The id in a successful {@code queue_add} reply, {@code plan #N "goal" added}. */
    private static java.util.OptionalLong queuePlanId(String content) {
        var matcher = java.util.regex.Pattern.compile("plan #(\\d+)").matcher(content == null ? "" : content);
        return matcher.find()
                ? java.util.OptionalLong.of(Long.parseLong(matcher.group(1)))
                : java.util.OptionalLong.empty();
    }

    /** Whether the newest planner request was told to stop; the request the test is holding is the last one. */
    private static boolean lastStopped(HeldPlan held) {
        return !held.stops().isEmpty() && held.stops().getLast().getAsBoolean();
    }

    /** A proposal that arrives after the runtime stopped accepting work must not queue anything. */
    @GameTest(environment = "friendai-gametest:free_time_shutdown", maxTicks = 400)
    public void latePlanAfterShutdownIsDropped(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        var brains = GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        var held = heldPlan(brains, owner);
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        boolean[] sent = {false};
        boolean[] toldStopped = {false};
        int[] waited = {0};
        h.succeedWhen(() -> {
            if (!sent[0]) {
                h.assertTrue(driver(h).state(owner).awaitingChoice(), "the director is asked to choose");
                var chosen = driver(h).choose(c, "practise jumping", java.util.List.of(), "", 5, "EXPLORE");
                h.assertTrue(!chosen.error(), "choose refused: " + chosen.content());
                // The shutdown path closes free time before the acknowledgement is awaited.
                driver(h).close();
                toldStopped[0] = lastStopped(held);
                held.answer().complete(jumpPlan());
                sent[0] = true;
                h.assertTrue(false, "let the late answer arrive");
            }
            h.assertTrue(++waited[0] >= 40, "waiting for the late answer: " + waited[0]);
            h.assertTrue(toldStopped[0], "the pending request learns that the runtime stopped");
            h.assertValueEqual(c.executionCoordinator().queue().planCount(), 0, "a plan after shutdown");
            var state = driver(h).state(owner);
            h.assertTrue(state.shift() == null || state.shift().planId() == 0, "the shift is not linked: " + state);
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void failedAwayShiftKeepsItsHistoryWithoutAnAutomaticMessage(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        Container full = chest(h, 6, 2, 6);
        for (int i = 0; i < full.getContainerSize(); i++) {
            full.setItem(i, new ItemStack(Items.TUFF, 64));
        }
        UUID owner = UUID.randomUUID();
        CompanionEntity c = registered(h, owner);
        storagePlace(h, c, "away chest", 6, 2, 6, 2);
        c.inventory().addItem(new ItemStack(Items.RAW_COPPER, 5));
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        shiftPlan(h, c, "[{\"tool\":\"deposit_items\",\"args\":\"{\\\"place\\\":\\\"away chest\\\"}\"}]");
        h.succeedWhen(() -> {
            var state = driver(h).state(owner);
            h.assertTrue(state.shift() == null, "the failed shift ends");
            h.assertTrue(state.history().get(0).summary().contains("storage is full"), "record: " + state.history());
            h.assertTrue(
                    state.cooldownUntil().containsKey(dev.friendai.agent.autonomy.NeedKind.EXPLORE),
                    "the need cools down");
            h.assertTrue(state.lessons().isEmpty(), "a template failing teaches the director nothing");
            h.assertTrue(
                    state.away().stream().anyMatch(line -> line.contains("storage")),
                    "the offline owner gets the failure as an away fact for their return: " + state.away());
            driver(h).stop(owner, "test over");
        });
    }

    /**
     * A known shift failure is delivered, not only logged: an offline owner finds the translated failure in the away
     * summary, so the model can tell them what got in the way when they return.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void anOfflineOwnerGetsTheKnownShiftFailureAsAnAwayFact(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        Container full = chest(h, 6, 2, 6);
        for (int i = 0; i < full.getContainerSize(); i++) {
            full.setItem(i, new ItemStack(Items.TUFF, 64));
        }
        UUID owner = UUID.randomUUID();
        CompanionEntity c = registered(h, owner);
        storagePlace(h, c, "away chest", 6, 2, 6, 2);
        c.inventory().addItem(new ItemStack(Items.RAW_COPPER, 5));
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        shiftPlan(h, c, "[{\"tool\":\"deposit_items\",\"args\":\"{\\\"place\\\":\\\"away chest\\\"}\"}]");
        h.succeedWhen(() -> {
            var state = driver(h).state(owner);
            h.assertTrue(state.shift() == null, "the failed shift ends");
            h.assertTrue(
                    state.away().stream().anyMatch(line -> line.contains("storage")),
                    "the owner finds the known failure as an away fact, not only in the log: " + state.away());
            driver(h).stop(owner, "test over");
        });
    }

    /** Breaks one block with the shared breaker and remembers how it went. */
    private static final class BreakTask implements dev.friendai.task.Task {
        private final BlockPos pos;
        private dev.friendai.world.block.BlockBreaker breaker;
        dev.friendai.world.block.BlockBreaker.State last;

        BreakTask(BlockPos pos) {
            this.pos = pos;
        }

        @Override
        public String type() {
            return "break_test";
        }

        @Override
        public void start(dev.friendai.task.TaskContext c) {
            breaker = new dev.friendai.world.block.BlockBreaker(pos, state -> !state.isAir());
        }

        @Override
        public TaskStatus tick(dev.friendai.task.TaskContext c) {
            last = breaker.tick(c);
            return last == dev.friendai.world.block.BlockBreaker.State.WORKING
                    ? TaskStatus.RUNNING
                    : last == dev.friendai.world.block.BlockBreaker.State.BROKEN
                            ? TaskStatus.SUCCESS
                            : TaskStatus.FAILED;
        }

        @Override
        public void stop(dev.friendai.task.TaskContext c) {
            breaker.stop(c);
        }

        @Override
        public String describe() {
            return "break";
        }

        @Override
        public String resultSummary() {
            return String.valueOf(last);
        }
    }

    private static BreakTask breakIn(CompanionEntity c, BlockPos pos, boolean autonomous) {
        BreakTask task = new BreakTask(pos);
        var step = new dev.friendai.execution.queue.QueuedStep(
                "break_test",
                new com.google.gson.JsonObject(),
                null,
                java.util.List.of(),
                dev.friendai.execution.queue.GuardAction.WAIT,
                dev.friendai.execution.queue.FailurePolicy.STOP_PLAN,
                1,
                java.util.List.of());
        long plan = c.executionCoordinator()
                .enqueuePlan(
                        "break",
                        java.util.List.of(step),
                        java.util.List.of(ctx -> task),
                        new dev.friendai.execution.queue.PlanOptions(
                                autonomous ? -10 : 0, dev.friendai.execution.queue.FailurePolicy.STOP_PLAN, 0));
        if (autonomous) {
            c.executionCoordinator().markAutonomousPlan(plan);
        }
        return task;
    }

    private static void housePlace(GameTestHelper h, CompanionEntity c, String name, int x, int y, int z, int r) {
        BlockPos anchor = h.absolutePos(new BlockPos(x, y, z));
        GameTestSupport.runtime(c.level().getServer())
                .placeService()
                .book(c)
                .remember(
                        new PlaceValues(
                                name,
                                PlaceKind.HOUSE,
                                "",
                                c.level().dimension().identifier().toString(),
                                new Pos(anchor.getX(), anchor.getY(), anchor.getZ()),
                                r,
                                Set.of(),
                                PlaceSource.MANUAL,
                                c.ownerUuid(),
                                ""),
                        c.level().getGameTime());
    }

    /** A dig site the companion registered itself, like the one a finished `mine_blocks` job earns. */
    private static void minePlace(GameTestHelper h, CompanionEntity c, String name, int x, int y, int z, int r) {
        BlockPos anchor = h.absolutePos(new BlockPos(x, y, z));
        GameTestSupport.runtime(c.level().getServer())
                .placeService()
                .book(c)
                .remember(
                        new PlaceValues(
                                name,
                                PlaceKind.MINE,
                                "",
                                c.level().dimension().identifier().toString(),
                                new Pos(anchor.getX(), anchor.getY(), anchor.getZ()),
                                r,
                                Set.of(),
                                PlaceSource.MINE,
                                c.ownerUuid(),
                                ""),
                        c.level().getGameTime());
    }

    /**
     * The owner switched building off for free time. An autonomous plan whose next step places a block is refused at the
     * activation boundary and ends with the reason, while the same step queued by the owner runs.
     */
    @GameTest(
            structure = GameTestArenas.ARENA_16,
            environment = "friendai-gametest:free_time_building_off",
            maxTicks = 400)
    public void autonomousBuildingIsRefusedWithTheSwitchOff(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var runtime = GameTestSupport.runtime(h.getLevel().getServer());
        CompanionEntity c = companion(h);
        c.inventory().addItem(new ItemStack(Items.COBBLESTONE, 8));
        var builtins = dev.friendai.server.agent.tools.FriendaiTools.build(
                () -> 16, dev.friendai.features.memory.minecraft.tool.MemoryAccess.DISABLED);
        ExecutionCoordinator runner = c.executionCoordinator();
        Result result = new Result();
        runner.setEventSink(result);
        runner.setBuildTools(builtins.taskTools());
        BlockPos autonomousTarget = h.absolutePos(new BlockPos(4, 2, 4));
        BlockPos ownerTarget = h.absolutePos(new BlockPos(7, 2, 7));
        // The environment hands this batch a private config, so switching building off cannot leak into another test.
        dev.friendai.infrastructure.config.ServerConfig off = runtime.config();
        off.freeTime.allowBuilding = false;
        runtime.applyConfig(off);

        long autonomous = placeCobblestone(runner, c, autonomousTarget, true);
        long[] owned = {0};
        h.succeedWhen(() -> {
            // One tick per attempt: the companion's movement is starved by a tight task loop that outruns the server.
            runner.tick();
            h.assertBlockPresent(Blocks.AIR, 4, 2, 4);
            h.assertTrue(
                    runner.queue().archives().stream()
                            .anyMatch(archive -> archive.id() == autonomous
                                    && !archive.success()
                                    && archive.summary().contains("autonomous building is switched off")),
                    "the refused plan says why: " + runner.queue().archives());
            // The owner still builds: the switch speaks for free time, not for the owner's own order.
            if (owned[0] == 0) owned[0] = placeCobblestone(runner, c, ownerTarget, false);
            h.assertBlockPresent(Blocks.COBBLESTONE, 7, 2, 7);
        });
    }

    /**
     * Queues one cobblestone placement through the real admission, marked as free time's own when {@code autonomous}.
     * The task factories come from the same registry a live companion uses, so the step is executed, not stubbed.
     */
    private static long placeCobblestone(
            ExecutionCoordinator runner, CompanionEntity c, BlockPos target, boolean autonomous) {
        var builtins = dev.friendai.server.agent.tools.FriendaiTools.build(
                () -> 16, dev.friendai.features.memory.minecraft.tool.MemoryAccess.DISABLED);
        var args = com.google.gson.JsonParser.parseString("{\"goal\":\"place a block\",\"on_failure\":\"stop_plan\","
                        + "\"steps\":[{\"tool\":\"place_block\",\"args\":\"{\\\"block\\\":\\\"minecraft:cobblestone\\\","
                        + "\\\"x\\\":" + target.getX() + ",\\\"y\\\":" + target.getY() + ",\\\"z\\\":" + target.getZ()
                        + "}\"}]}")
                .getAsJsonObject();
        if (autonomous) {
            args.addProperty(
                    "goal",
                    dev.friendai.server.agent.FreeTimeDriver.PLAN_PREFIX
                            + args.get("goal").getAsString());
        }
        var caller = new dev.friendai.execution.tool.Caller(
                c.ownerUuid(), "", dev.friendai.execution.tool.AccessLevel.OWNER);
        var queued = GameTestToolRegistry.addPlan(c, caller, args, builtins.taskTools(), false, java.util.Set.of());
        String content = queued.content();
        long plan = queuePlanId(content).orElseThrow(() -> new IllegalStateException(content));
        if (autonomous) c.executionCoordinator().markAutonomousPlan(plan);
        return plan;
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void placeProtected(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(5, 2, 5, Blocks.HONEYCOMB_BLOCK);
        CompanionEntity c = companion(h);
        housePlace(h, c, "guarded house", 5, 2, 5, 2);
        BreakTask inside = breakIn(c, h.absolutePos(new BlockPos(5, 2, 5)), true);
        h.succeedWhen(() -> {
            h.assertTrue(
                    inside.last == dev.friendai.world.block.BlockBreaker.State.PROTECTED,
                    "free time may not break inside a place: " + inside.last);
            h.assertBlockPresent(Blocks.HONEYCOMB_BLOCK, 5, 2, 5);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void ownerMayBreakInsideAPlace(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(5, 2, 5, Blocks.MUD_BRICKS);
        CompanionEntity c = companion(h);
        housePlace(h, c, "owner house", 5, 2, 5, 2);
        BreakTask owner = breakIn(c, h.absolutePos(new BlockPos(5, 2, 5)), false);
        h.succeedWhen(() -> {
            h.assertTrue(
                    owner.last == dev.friendai.world.block.BlockBreaker.State.BROKEN,
                    "an owner order still breaks it: " + owner.last);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void freeTimeBreaksOutsidePlaces(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(11, 2, 11, Blocks.PACKED_MUD);
        CompanionEntity c = companion(h);
        housePlace(h, c, "far house", 3, 2, 3, 2);
        BreakTask outside = breakIn(c, h.absolutePos(new BlockPos(11, 2, 11)), true);
        h.succeedWhen(() -> h.assertTrue(
                outside.last == dev.friendai.world.block.BlockBreaker.State.BROKEN,
                "free time breaks outside places: " + outside.last));
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void takeOutsidePlaceRefused(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(10, 2, 10, Blocks.CHEST);
        chest(h, 10, 2, 10).setItem(0, new ItemStack(Items.AMETHYST_SHARD, 4));
        UUID owner = UUID.randomUUID();
        CompanionEntity c = registered(h, owner);
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        BlockPos at = h.absolutePos(new BlockPos(10, 2, 10));
        shiftPlan(
                h,
                c,
                "[{\"tool\":\"take_items\",\"args\":\"{\\\"item\\\":\\\"minecraft:amethyst_shard\\\","
                        + "\\\"count\\\":4,\\\"x\\\":" + at.getX() + ",\\\"y\\\":" + at.getY() + ",\\\"z\\\":"
                        + at.getZ()
                        + "}\"}]");
        h.succeedWhen(() -> {
            var state = driver(h).state(owner);
            h.assertTrue(state.shift() == null && !state.history().isEmpty(), "the shift ends: " + state);
            h.assertTrue(
                    state.history().get(0).summary().contains("outside known places"),
                    "summary: " + state.history().get(0).summary());
            h.assertValueEqual(count(chest(h, 10, 2, 10), Items.AMETHYST_SHARD), 4, "nothing taken");
            driver(h).stop(owner, "test over");
        });
    }

    @GameTest(maxTicks = 100)
    public void command(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        var player = GameTestSupport.mockPlayerAt(h, 3, 2, 3);
        var brains = GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        brains.setGatewayOverride(
                player.getUUID(),
                (system, messages, tools) -> java.util.concurrent.CompletableFuture.failedFuture(
                        new IllegalStateException("no model in tests")));
        registered(h, player.getUUID());
        var commands = h.getLevel().getServer().getCommands();
        commands.performPrefixedCommand(player.createCommandSourceStack(), "friendai freetime on chop some wood");
        var on = driver(h).state(player.getUUID());
        h.assertTrue(on.on(), "the command turns free time on");
        h.assertValueEqual(on.origin(), dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "origin");
        h.assertValueEqual(on.wish(), "chop some wood", "wish");
        commands.performPrefixedCommand(player.createCommandSourceStack(), "friendai freetime off");
        h.assertTrue(!driver(h).state(player.getUUID()).on(), "the command turns free time off");
        h.succeed();
    }

    @GameTest(maxTicks = 100)
    public void stopCommandRecordsNoLesson(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        var player = GameTestSupport.mockPlayerAt(h, 3, 2, 3);
        var brains = GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        brains.setGatewayOverride(
                player.getUUID(),
                (system, messages, tools) -> java.util.concurrent.CompletableFuture.failedFuture(
                        new IllegalStateException("no model in tests")));
        CompanionEntity c = registered(h, player.getUUID());
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        shiftPlan(h, c, "[{\"tool\":\"stay\"}]");
        c.executionCoordinator().tick();
        h.getLevel()
                .getServer()
                .getCommands()
                .performPrefixedCommand(player.createCommandSourceStack(), "friendai stop");
        var state = driver(h).state(player.getUUID());
        h.assertTrue(!state.on(), "stop ends free time");
        h.assertTrue(state.lessons().isEmpty(), "an owner's stop teaches nothing: " + state.lessons());
        h.assertTrue(state.cooldownUntil().isEmpty(), "an owner's stop is no failure: " + state.cooldownUntil());
        h.assertValueEqual(state.history().get(0).summary(), "stopped by command", "record");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_32, environment = "friendai-gametest:free_time_night", maxTicks = 1800)
    public void buildsAndEntersShelterNearItselfWithTheOwnerFarAway(GameTestHelper h) {
        GameTestSupport.platformAt(h, 120, 32);
        var owner = GameTestSupport.onlinePlayer(h, "shelter", 28, 121, 27, true);
        CompanionEntity companion = registered(h, owner.id());
        Vec3 start = h.absoluteVec(new Vec3(12.5, 121, 14.5));
        companion.snapTo(start.x, start.y, start.z, 0, 0);
        companion.inventory().addItem(new ItemStack(Items.COBBLESTONE, 64));
        companion.inventory().addItem(new ItemStack(Items.COBBLESTONE, 16));
        driver(h).start(companion, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        h.succeedWhen(() -> {
            var state = driver(h).state(owner.id());
            BlockPos feet = companion.blockPosition();
            h.assertTrue(
                    feet.distSqr(BlockPos.containing(start)) <= 64
                            && h.getLevel().getBlockState(feet.above(2)).is(Blocks.COBBLESTONE),
                    "companion should be inside its new shelter near its starting point: " + feet + " " + state);
            driver(h).stop(owner.id(), "test over");
        });
    }

    @GameTest(environment = "friendai-gametest:free_time_night", maxTicks = 300)
    public void exposedAtNightWithoutMaterialsStillAsksTheDirector(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity companion = onlineCompanion(h);
        h.assertTrue(h.getLevel().isDarkOutside(), "fixture must start at night");
        h.assertTrue(h.getLevel().canSeeSky(companion.blockPosition()), "fixture must be exposed");
        driver(h).start(companion, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        h.succeedWhen(() -> {
            var state = driver(h).state(companion.ownerUuid());
            h.assertTrue(state.awaitingChoice(), "without a feasible shelter, ask the director: " + state);
            driver(h).stop(companion.ownerUuid(), "test over");
        });
    }

    @GameTest(environment = "friendai-gametest:free_time_night", maxTicks = 100)
    public void freeTimeRefusesSearchPlansWhileExposedAtNight(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity companion = onlineCompanion(h);
        h.assertTrue(h.getLevel().isDarkOutside(), "fixture must start at night");
        h.assertTrue(h.getLevel().canSeeSky(companion.blockPosition()), "fixture must be exposed");
        var config = GameTestSupport.runtime(h.getLevel().getServer()).config();
        List<dev.friendai.agent.autonomy.ReflexStep> search =
                List.of(new dev.friendai.agent.autonomy.ReflexStep("find_target", new com.google.gson.JsonObject()));
        h.assertValueEqual(
                FreeTimeTickTestAccess.reviewTemplate(config, companion, NeedKind.GEAR, search),
                "night-unsheltered",
                "a night search plan is refused, not started");
        List<dev.friendai.agent.autonomy.ReflexStep> local =
                List.of(new dev.friendai.agent.autonomy.ReflexStep("wait", new com.google.gson.JsonObject()));
        h.assertValueEqual(
                FreeTimeTickTestAccess.reviewTemplate(config, companion, NeedKind.GEAR, local),
                "",
                "a plan without searching is still allowed");
        h.succeed();
    }

    @GameTest(environment = "friendai-gametest:free_time_daylight", maxTicks = 200)
    public void directorTurnRefusesOtherTools(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        h.succeedWhen(() -> {
            h.assertTrue(driver(h).state(owner).awaitingChoice(), "the director is asked to choose");
            h.assertTrue(
                    driver(h).refusalDuringChoice(owner, c, "attack_player").isPresent(), "attack is refused");
            h.assertTrue(driver(h).refusalDuringChoice(owner, c, "mine_blocks").isPresent(), "direct work is refused");
            h.assertTrue(
                    driver(h).refusalDuringChoice(owner, c, "choose_activity").isEmpty(), "the choice is allowed");
            h.assertTrue(driver(h).refusalDuringChoice(owner, c, "look_around").isEmpty(), "looking is allowed");
            driver(h).ownerActivity(owner, System.currentTimeMillis());
            h.assertTrue(
                    driver(h).refusalDuringChoice(owner, c, "mine_blocks").isEmpty(),
                    "once the owner speaks, their orders are not limited");
            driver(h).stop(owner, "test over");
        });
    }

    /**
     * A pending free-time choice must not hold the owner's recovery turn hostage: owner work clears it and lets repair
     * tools run, while a refused choose_activity also withdraws the pending choice.
     */
    @GameTest(environment = "friendai-gametest:free_time_daylight", maxTicks = 200)
    public void ownerWorkClearsPendingChoiceAndAllowsRecoveryTools(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        var body = c.companionId().orElseThrow();
        var runtime = GameTestSupport.runtime(h.getLevel().getServer());
        var freeTime = runtime.freeTime();
        var driver = driver(h);
        driver.start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        long now = System.currentTimeMillis() + 120_000L;
        FreeTimeTickTestAccess.tick(driver, c, now);
        h.assertTrue(driver.state(owner).awaitingChoiceFor(body), "the director is asked to choose");
        h.assertTrue(
                driver.refusalDuringChoice(owner, c, "queue_edit").isPresent(),
                "repair is refused while the choice is pending without owner work");
        ownerPlan(c, "[{\"tool\":\"wait\",\"args\":{\"seconds\":30}}]");
        FreeTimeTickTestAccess.tick(driver, c, now + 1_000L);
        h.assertFalse(driver.state(owner).awaitingChoiceFor(body), "the pending choice clears once owner work starts");
        h.assertTrue(
                driver.refusalDuringChoice(owner, c, "queue_edit").isEmpty(),
                "a repair tool is allowed during owner work recovery");
        h.assertTrue(
                driver.refusalDuringChoice(owner, c, "fell_tree").isEmpty(),
                "a direct recovery action is allowed during owner work recovery");

        freeTime.awaitChoice(owner, body);
        var refused = driver.choose(c, "mine iron", List.of(), "test", 5, "EXPLORE");
        h.assertTrue(refused.error(), "choose_activity refuses while owner work is queued");
        h.assertTrue(refused.content().contains("owner's work comes first"), refused.content());
        h.assertFalse(
                driver.state(owner).awaitingChoiceFor(body),
                "a choose_activity refused for owner work withdraws the pending choice");
        h.assertTrue(
                driver.refusalDuringChoice(owner, c, "queue_edit").isEmpty(),
                "recovery tools stay available after the refused choice");
        driver.stop(owner, "test over");
        h.succeed();
    }

    /** Answers with one tool call, then one reply; records every request so the tool result can be read back. */
    private static final class ToolScript implements LlmGateway {
        private final Queue<LlmResponse> responses = new ArrayDeque<>();
        final List<List<Message>> requests = Collections.synchronizedList(new ArrayList<>());

        ToolScript(String tool, String json) {
            responses.add(new LlmResponse(
                    "",
                    List.of(new ToolCall(
                            "call_1",
                            tool,
                            com.google.gson.JsonParser.parseString(json).getAsJsonObject(),
                            json,
                            null)),
                    StopReason.TOOL_USE,
                    new Usage(0, 0)));
            responses.add(new LlmResponse("Right here.", List.of(), StopReason.END, new Usage(0, 0)));
        }

        @Override
        public CompletableFuture<LlmResponse> complete(String system, List<Message> messages, List<ToolSpec> tools) {
            requests.add(new ArrayList<>(messages));
            LlmResponse next = responses.poll();
            return next == null
                    ? CompletableFuture.failedFuture(new IllegalStateException("script exhausted"))
                    : CompletableFuture.completedFuture(next);
        }

        String transcript() {
            StringBuilder sb = new StringBuilder();
            for (List<Message> request : requests) {
                for (Message message : request) {
                    sb.append(message.text()).append('\n');
                }
            }
            return sb.toString();
        }
    }

    /**
     * Free time on: between activities the companion stands where it is. The owner walking away only grows the
     * distance — no default follow starts and the companion does not move.
     */
    @GameTest(structure = GameTestArenas.ARENA_24, maxTicks = 400)
    public void freeTimeStandsInsteadOfFollowing(GameTestHelper h) {
        GameTestSupport.platform(h, 24);
        var player = GameTestSupport.mockPlayerAt(h, 3, 2, 3);
        var brains = GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        brains.setGatewayOverride(
                player.getUUID(),
                (system, messages, tools) ->
                        CompletableFuture.failedFuture(new IllegalStateException("no model in tests")));
        CompanionEntity c = registered(h, player.getUUID());
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        ExecutionCoordinator runner = new ExecutionCoordinator(c, () -> 300, () -> true, c::mayFollowOwner);
        var origin = c.position();
        boolean[] moved = {false};
        int[] ticks = {0};
        h.succeedWhen(() -> {
            runner.tick();
            ticks[0]++;
            h.assertTrue(
                    runner.current().isEmpty(),
                    "free time must not start the default follow: " + runner.currentToolName());
            h.assertTrue(ticks[0] >= 20, "wait before the owner walks away");
            if (!moved[0]) {
                player.teleportTo(player.getX() + 24.0, player.getY(), player.getZ());
                moved[0] = true;
            }
            h.assertTrue(ticks[0] >= 40, "wait after the owner walked away");
            h.assertTrue(c.distanceToSqr(player) > 400.0, "the owner is out of reach: " + c.distanceToSqr(player));
            h.assertTrue(c.position().distanceToSqr(origin) < 0.25, "the companion stood still");
            driver(h).stop(c.ownerUuid(), "test over");
        });
    }

    /** The same runner with free time off still follows: the gate narrows the old default, it does not replace it. */
    @GameTest(maxTicks = 200)
    public void followWithoutFreeTimeStillFollows(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = onlineCompanion(h);
        h.assertTrue(!driver(h).state(c.ownerUuid()).on(), "free time is off");
        ExecutionCoordinator runner = new ExecutionCoordinator(c, () -> 300, () -> true, c::mayFollowOwner);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(runner.currentIsDefaultActivity(), "the default follow still starts");
            h.assertValueEqual(runner.currentToolName(), "follow", "a quiet follow");
        });
        runner.stop("test over");
    }

    /** A command wish becomes the shift's plan at once, without asking the director first. */
    @GameTest(maxTicks = 400)
    public void wishCommandQueuesAPlan(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        var brains = GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        brains.setPlannerOverride(owner, input -> CompletableFuture.completedFuture(jumpPlan()));
        var state = driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "practise jumping");
        h.assertTrue(!state.awaitingChoice(), "the wish does not wait for the director");
        h.assertTrue(state.shift() != null, "the wish is a shift");
        h.assertValueEqual(state.shift().goal(), "practise jumping", "the shift is the wish");
        h.succeedWhen(() -> {
            var linked = driver(h).state(owner);
            h.assertTrue(linked.shift() != null && linked.shift().planId() != 0, "the plan is linked: " + linked);
            h.assertTrue(
                    c.executionCoordinator()
                            .queue()
                            .plan(linked.shift().planId())
                            .isPresent(),
                    "the plan is queued");
            driver(h).stop(owner, "test over");
        });
    }

    /** A first step the game refuses as its task is built settles the shift, and the owner's plan recovery never runs. */
    @GameTest(maxTicks = 400)
    public void aFirstStepRefusalSettlesTheShiftAndNotTheOwner(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        MockOwner owner = mockOwner(h);
        CompanionEntity companion = registered(h, owner.player().getUUID());
        var brains = GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        java.util.concurrent.atomic.AtomicInteger requests = new java.util.concurrent.atomic.AtomicInteger();
        brains.setGatewayOverride(owner.player().getUUID(), (system, messages, tools) -> {
            requests.incrementAndGet();
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("no model in tests"));
        });
        // Both target=owner and x,y,z: the walk's own factory refuses this while it builds the task, during the
        // enqueue, before the shift could previously have learned the plan id.
        com.google.gson.JsonObject walk = new com.google.gson.JsonObject();
        walk.addProperty("target", "owner");
        walk.addProperty("x", 1);
        walk.addProperty("y", 2);
        walk.addProperty("z", 3);
        var step = new dev.friendai.execution.queue.QueuedStep(
                "go_to",
                walk,
                null,
                java.util.List.of(),
                dev.friendai.execution.queue.GuardAction.WAIT,
                null,
                1,
                java.util.List.of());
        com.google.gson.JsonObject entry = new com.google.gson.JsonObject();
        entry.addProperty("tool", "go_to");
        entry.addProperty("args", walk.toString());
        com.google.gson.JsonArray stepsJson = new com.google.gson.JsonArray();
        stepsJson.add(entry);
        var proposal = new dev.friendai.agent.plan.PlanProposal(
                new dev.friendai.execution.queue.PlanDefinition(
                        java.util.List.of(new dev.friendai.execution.queue.PlanNode.Action(step))),
                stepsJson,
                "",
                "");
        brains.setPlannerOverride(owner.player().getUUID(), input -> CompletableFuture.completedFuture(proposal));
        driver(h).start(companion, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "walk with me");

        h.succeedWhen(() -> {
            var state = driver(h).state(owner.player().getUUID());
            // The director may begin its own next activity afterwards; this test is only about the refused shift.
            var refused = state.history().stream()
                    .filter(record -> "walk with me".equals(record.goal()))
                    .toList();
            h.assertValueEqual(refused.size(), 1, "exactly one record for the refused shift: " + state.history());
            h.assertTrue(!refused.getFirst().success(), "the shift did not claim success");
            h.assertTrue(
                    refused.getFirst().summary().contains("give either target=owner or x,y,z"),
                    "the record names the concrete failure: " + refused.getFirst());
            // The director may have asked its own planner afterwards; a recovery turn for the refused plan would be
            // an ordinary model request through the owner's brain queue instead, which the gateway would have seen.
            var brain = brains.brainOf(owner.player().getUUID()).orElseThrow();
            h.assertTrue(
                    !brain.hasPendingWork(),
                    "no queued turn exists after the refused shift settled: pending=" + brain.hasPendingWork());
            h.assertTrue(
                    !logged(h, owner.player().getUUID(), "plan=3"),
                    "the refused plan never reached the owner's history");
            driver(h).stop(owner.player().getUUID(), "test over");
        });
    }

    @GameTest(maxTicks = 200)
    public void failingPlannerLetsTheModelExplainInItsOwnWords(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        MockOwner owner = mockOwner(h);
        drainSystemMessages(owner.channel());
        CompanionEntity companion = registered(h, owner.player().getUUID());
        var brains = GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        h.assertTrue(
                dev.friendai.agent.autonomy.ReflexPlans.fallback(dev.friendai.agent.autonomy.NeedKind.FOOD, null)
                        .isPresent(),
                "FOOD has a deterministic fallback template");
        List<String> prompts = Collections.synchronizedList(new ArrayList<>());
        brains.setGatewayOverride(owner.player().getUUID(), (system, messages, tools) -> {
            prompts.add(messages.toString());
            return CompletableFuture.completedFuture(new LlmResponse(
                    "I couldn't work out a plan for that camp.", List.of(), StopReason.END, new Usage(0, 0)));
        });
        CompletableFuture<dev.friendai.agent.plan.PlanProposal> pending = new CompletableFuture<>();
        brains.setPlannerOverride(owner.player().getUUID(), input -> pending);
        var started =
                driver(h).start(companion, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "make a small camp");
        h.assertTrue(started.shift() != null, "the owner wish starts a shift");
        h.assertValueEqual(started.shift().need(), dev.friendai.agent.autonomy.NeedKind.FOOD, "the selected need");
        pending.completeExceptionally(
                new dev.friendai.agent.plan.PlannerException(new dev.friendai.agent.plan.PlanFailure(
                        dev.friendai.agent.plan.PlanFailure.Code.BROKEN_JSON, "private parser detail", 2)));
        h.succeedWhen(() -> {
            synchronized (prompts) {
                h.assertTrue(
                        prompts.stream()
                                .anyMatch(text ->
                                        text.contains("make a small camp") && text.contains("unreadable plan data")),
                        "the model receives the wish and the safe failure fact: " + prompts);
                h.assertTrue(
                        prompts.stream().noneMatch(text -> text.contains("private parser detail")),
                        "raw parser detail stays private: " + prompts);
            }
            owner.channel().flushOutbound();
            List<Component> messages = drainSystemMessages(owner.channel());
            h.assertTrue(
                    messages.stream()
                            .anyMatch(line -> line.getString().contains("I couldn't work out a plan for that camp.")),
                    "the model's own line reaches the owner: " + messages);
            for (Component line : messages) {
                h.assertTrue(
                        !containsTranslation(line, "friendai.freetime.no_plan.broken_json"),
                        "no fixed planner-failure translation is posted: " + line);
                h.assertTrue(!line.getString().contains("Exception"), "no exception type leaks: " + line);
                h.assertTrue(
                        !line.getString().contains("private parser detail"), "parser detail stays private: " + line);
            }
            h.assertTrue(driver(h).state(owner.player().getUUID()).shift() == null, "the failed shift ends");
            h.assertValueEqual(companion.executionCoordinator().queue().planCount(), 0, "no fallback plan is guessed");
            h.succeed();
        });
    }

    @GameTest(maxTicks = 300)
    public void truncatedPlannerFailureIsRecordedInShiftEndWithoutStartingATask(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        MockOwner owner = mockOwner(h);
        drainSystemMessages(owner.channel());
        CompanionEntity companion = registered(h, owner.player().getUUID());
        var runtime = GameTestSupport.runtime(h.getLevel().getServer());
        var brains = runtime.sessions();
        brains.setGatewayOverride(
                owner.player().getUUID(),
                (system, messages, tools) -> CompletableFuture.completedFuture(
                        new LlmResponse("I could not plan that.", List.of(), StopReason.END, new Usage(0, 0))));
        CompletableFuture<dev.friendai.agent.plan.PlanProposal> pending = new CompletableFuture<>();
        brains.setPlannerOverride(owner.player().getUUID(), input -> pending);
        var started =
                driver(h).start(companion, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "make a small camp");
        h.assertTrue(started.shift() != null, "the owner wish starts a shift");
        pending.completeExceptionally(
                new dev.friendai.agent.plan.PlannerException(new dev.friendai.agent.plan.PlanFailure(
                        dev.friendai.agent.plan.PlanFailure.Code.TRUNCATED,
                        "reply was cut at the output token limit",
                        1)));

        h.succeedWhen(() -> {
            UUID ownerId = owner.player().getUUID();
            var state = driver(h).state(ownerId);
            if (state.shift() != null) return;
            h.assertValueEqual(companion.executionCoordinator().queue().planCount(), 0, "no plan was started");
            h.assertValueEqual(companion.executionCoordinator().queue().jobCount(), 0, "no task was started");
            List<LogRecord> records = durableRecords(h, runtime, brains.logRootFor(ownerId));
            LogRecord end = records.stream()
                    .filter(record -> LogEvents.SHIFT_END.equals(record.event()))
                    .filter(record -> record.data().getOrDefault("summary", "").contains("TRUNCATED"))
                    .findFirst()
                    .orElse(null);
            h.assertTrue(end != null, "shift.end carries the typed planner failure: " + records);
            h.assertValueEqual("TRUNCATED", end.data().get("diagnosisKind"), "the known planner code is the diagnosis");
            h.assertTrue(
                    !end.data().getOrDefault("diagnosisDetail", "").contains("reply was cut"),
                    "provider parser detail stays out of the shift diagnosis: " + end.data());
            h.assertTrue(
                    records.stream().noneMatch(record -> LogEvents.PLAN_DELIVERED.equals(record.event())),
                    "no planner delivery was recorded for the failed shift");
            driver(h).stop(ownerId, "test over");
        });
    }

    /** A chat turn during a shift that reaches for the owner is refused, and the work keeps running. */
    @GameTest(maxTicks = 3600)
    public void approachRefusedDuringShift(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        var player = GameTestSupport.mockPlayerAt(h, 3, 2, 3);
        UUID owner = player.getUUID();
        var server = h.getLevel().getServer();
        var brains = GameTestSupport.runtime(server).sessions();
        ToolScript script = new ToolScript("approach", "{\"target\":\"owner\"}");
        brains.setGatewayOverride(owner, script);
        CompanionEntity c = registered(h, owner);
        GameTestSupport.runtime(server)
                .freeTime()
                .start(owner, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "", System.currentTimeMillis());
        shiftPlan(h, c, "[{\"tool\":\"stay\"}]");
        h.assertTrue(
                dev.friendai.server.agent.FreeTimeDriver.DENIED.contains("follow_player"),
                "a free-time plan can never queue the follow task");
        brains.post(owner, new BrainEvent.PlayerSaid(owner, "owner", "come here", BrainEvent.Source.CHAT));
        h.succeedWhen(() -> {
            c.executionCoordinator().tick();
            h.assertTrue(script.requests.size() >= 2, "the refused call is answered: " + script.requests.size());
            String transcript = script.transcript();
            h.assertTrue(transcript.contains("stay where you are"), "the refusal names the reason: " + transcript);
            h.assertTrue(driver(h).state(owner).shift() != null, "the shift survives the message");
            h.assertTrue(!"approach".equals(c.executionCoordinator().currentToolName()), "no approach started");
            h.assertTrue(driver(h).refusalDuringShift(owner, c, "approach").isPresent(), "still refused");
            driver(h).stop(owner, "test over");
            h.assertTrue(
                    driver(h).refusalDuringShift(owner, c, "approach").isEmpty(),
                    "with free time off the owner may be approached");
        });
    }

    @GameTest(maxTicks = 200)
    public void foreignPlanIsNotAdopted(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        UUID owner = UUID.randomUUID();
        CompanionEntity c = registered(h, owner);
        var builtins = dev.friendai.server.agent.tools.FriendaiTools.build(
                () -> 16, dev.friendai.features.memory.minecraft.tool.MemoryAccess.DISABLED);
        var caller = new dev.friendai.execution.tool.Caller(owner, "", dev.friendai.execution.tool.AccessLevel.OWNER);
        GameTestToolRegistry.addPlan(
                c,
                caller,
                com.google.gson.JsonParser.parseString("{\"goal\":\"owner work\",\"steps\":[{\"tool\":\"stay\"}]}")
                        .getAsJsonObject(),
                builtins.taskTools(),
                true,
                Set.of());
        long ownerPlan = c.executionCoordinator().queue().plans().getFirst().id();
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        // A shift saved before a death or a rollback points at a plan id the new queue reused.
        var service = GameTestSupport.runtime(h.getLevel().getServer()).freeTime();
        service.beginShift(
                owner,
                "old shift",
                java.util.List.of(),
                "",
                dev.friendai.agent.autonomy.NeedKind.EXPLORE,
                true,
                0,
                Long.MAX_VALUE);
        service.linkPlan(owner, ownerPlan);
        h.succeedWhen(() -> {
            c.executionCoordinator().tick();
            var state = driver(h).state(owner);
            h.assertTrue(state.shift() == null, "the stale shift is closed: " + state.shift());
            h.assertTrue(!c.executionCoordinator().autonomousActive(), "the owner's plan is not free time's");
            h.assertTrue(c.executionCoordinator().queue().plan(ownerPlan).isPresent(), "the owner's plan is untouched");
            driver(h).stop(owner, "test over");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void depositStorageFull(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        h.setBlock(6, 2, 9, Blocks.CHEST);
        for (int[] at : new int[][] {{6, 2, 6}, {6, 2, 9}}) {
            Container full = chest(h, at[0], at[1], at[2]);
            for (int i = 0; i < full.getContainerSize(); i++) {
                full.setItem(i, new ItemStack(Items.GRAVEL, 64));
            }
        }
        CompanionEntity c = companion(h);
        storagePlace(h, c, "full chests", 6, 2, 7, 3);
        c.inventory().addItem(new ItemStack(Items.RAW_GOLD, 10));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new DepositTask("full chests", FreeTimeSettings.DEFAULT_KEEP), "deposit_items");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "not failed: " + result.status + " " + result.summary);
            h.assertValueEqual(result.summary, "storage is full", "summary");
            h.assertValueEqual(bag(c, "minecraft:raw_gold"), 10, "nothing moved");
        });
    }

    /**
     * The owner's own wish is the shift's goal while its need is whatever the general agenda found most urgent. With the
     * planner off, a template for that urgent need would answer a different request: the owner asked to build, and the
     * companion went off to cook. The wish instead ends with one translated line and no unrelated plan.
     */
    @GameTest(environment = "friendai-gametest:free_time_planner_off", maxTicks = 400)
    public void aWishWithThePlannerOffYieldsNoUnrelatedPlan(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        MockOwner owner = mockOwner(h);
        drainSystemMessages(owner.channel());
        CompanionEntity companion = registered(h, owner.player().getUUID());
        var runtime = GameTestSupport.runtime(h.getLevel().getServer());
        // The environment hands this batch a private config, so the planner mode cannot leak into another test.
        dev.friendai.infrastructure.config.ServerConfig off = runtime.config();
        off.agent.plannerMode = "off";
        runtime.applyConfig(off);
        List<String> prompts = Collections.synchronizedList(new ArrayList<>());
        runtime.sessions().setGatewayOverride(owner.player().getUUID(), (system, messages, tools) -> {
            prompts.add(messages.toString());
            return CompletableFuture.failedFuture(new IllegalStateException("no model in tests"));
        });
        h.assertTrue(
                dev.friendai.agent.autonomy.ReflexPlans.fallback(NeedKind.FOOD, null)
                        .isPresent(),
                "FOOD has a deterministic template the defect used to queue for an unrelated wish");
        // The planner-off path is synchronous, so the wish may already be settled by the time start returns.
        driver(h).start(companion, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "design a fancy tower");
        h.succeedWhen(() -> {
            synchronized (prompts) {
                h.assertTrue(
                        prompts.stream()
                                .anyMatch(text ->
                                        text.contains("design a fancy tower") && text.contains("could not be started")),
                        "the model receives the refused wish as a structured fact: " + prompts);
            }
            List<Component> messages = drainSystemMessages(owner.channel());
            h.assertTrue(messages.isEmpty(), "with no model answer the companion stays silent, got " + messages);
            var state = driver(h).state(owner.player().getUUID());
            h.assertTrue(state.shift() == null, "the wish shift ends: " + state.shift());
            h.assertTrue(
                    state.history().stream().anyMatch(record -> record.goal().contains("design a fancy tower")),
                    "the wish itself is what ended: " + state.history());
            h.assertValueEqual(companion.executionCoordinator().queue().planCount(), 0, "no unrelated plan is queued");
            driver(h).stop(owner.player().getUUID(), "test over");
        });
    }

    /**
     * A free-form wish is not guessed from its words when no planner answer exists: the shift ends with the honest
     * refusal and queues no unrelated work.
     */
    @GameTest(
            structure = GameTestArenas.ARENA_16,
            environment = "friendai-gametest:free_time_planner_off",
            maxTicks = 600)
    public void aFreeFormWishWithoutAPlannerEndsWithAnHonestRefusal(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        MockOwner owner = mockOwner(h);
        drainSystemMessages(owner.channel());
        CompanionEntity companion = registered(h, owner.player().getUUID());
        var runtime = GameTestSupport.runtime(h.getLevel().getServer());
        dev.friendai.infrastructure.config.ServerConfig off = runtime.config();
        off.agent.plannerMode = "off";
        runtime.applyConfig(off);
        companion.inventory().addItem(new ItemStack(Items.IRON_AXE, 1));
        List<String> prompts = Collections.synchronizedList(new ArrayList<>());
        runtime.sessions().setGatewayOverride(owner.player().getUUID(), (system, messages, tools) -> {
            prompts.add(messages.toString());
            return CompletableFuture.failedFuture(new IllegalStateException("no model in tests"));
        });
        // The planner-off path is synchronous: the wish is settled before start returns.
        var started = driver(h).start(companion, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "chop some wood");
        h.assertTrue(started.shift() == null, "a free-form wish is not guessed into a plan: " + started);
        h.assertValueEqual(companion.executionCoordinator().queue().planCount(), 0, "no guessed plan is queued");
        h.succeedWhen(() -> {
            synchronized (prompts) {
                h.assertTrue(
                        prompts.stream()
                                .anyMatch(text ->
                                        text.contains("chop some wood") && text.contains("could not be started")),
                        "the model receives the refused wish as a structured fact: " + prompts);
            }
            List<Component> messages = drainSystemMessages(owner.channel());
            h.assertTrue(messages.isEmpty(), "with no model answer the companion stays silent, got " + messages);
            driver(h).stop(owner.player().getUUID(), "test over");
        });
    }

    /** Two online companions of one owner, with the model disabled so only the free-time stack runs. */
    /** Two siblings do not select the same shared base facility for their development milestones. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void siblingsDoNotClaimTheSameSharedDevelopmentFacility(GameTestHelper h) {
        OnlineCrew crew = onlineCrew(h, "dev-siblings");
        var driver = driver(h);
        driver.start(crew.first(), dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        long now = System.currentTimeMillis() + 120_000L;
        FreeTimeTickTestAccess.tick(driver, crew.first(), now);
        FreeTimeTickTestAccess.tick(driver, crew.second(), now);
        var state = driver.state(crew.owner());
        var first = state.developmentFor(crew.first().companionId().orElseThrow());
        var second = state.developmentFor(crew.second().companionId().orElseThrow());
        h.assertTrue(first != null && second != null, "both siblings have a milestone: " + first + " / " + second);
        h.assertTrue(!"SHELTER".equals(second.milestoneId()), "the sibling did not duplicate the shelter claim");
        h.assertTrue(
                !first.milestoneId().equals(second.milestoneId()),
                "shared facility claims stay distinct: " + first.milestoneId() + " / " + second.milestoneId());
        driver.stop(crew.owner(), "test over");
        h.succeed();
    }

    private record OnlineCrew(UUID owner, CompanionEntity first, CompanionEntity second) {}

    private static OnlineCrew onlineCrew(GameTestHelper h, String name) {
        GameTestSupport.platform(h, 16);
        var player = GameTestSupport.onlinePlayer(h, name, 3, 2, 3, true).player();
        UUID owner = player.getUUID();
        var runtime = GameTestSupport.runtime(h);
        runtime.sessions()
                .setGatewayOverride(
                        owner,
                        (system, messages, tools) ->
                                CompletableFuture.failedFuture(new IllegalStateException("no model in tests")));
        var manager = runtime.companions();
        CompanionEntity first = manager.summon(player);
        CompanionEntity second = manager.create(player, null).body().orElseThrow();
        return new OnlineCrew(owner, first, second);
    }

    /**
     * A companion's own event-turn stop cancels its current task but is not the owner's order: free time stays on for
     * the whole crew and the task action is not held as an owner's stop.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void companionsOwnStopDuringFreeTimeDoesNotEndIt(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        var brains = GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        long plan = shiftPlan(h, c, "[{\"tool\":\"stay\"}]");
        c.executionCoordinator().tick();
        h.assertTrue(c.executionCoordinator().autonomousActive(), "the free-time shift runs");
        ToolScript script = new ToolScript("stop", "{}");
        brains.setGatewayOverride(owner, script);
        brains.post(owner, new BrainEvent.WorldNotice("ready"));
        h.succeedWhen(() -> {
            if (script.requests.size() < 2) return;
            var state = driver(h).state(owner);
            h.assertTrue(state.on(), "a companion's own stop leaves free time on: " + state);
            h.assertTrue(state.shift() == null, "the stop still cancels its current shift: " + state);
            h.assertFalse(c.executionCoordinator().stoppedByOrder(), "the self-stop is not an owner stop order");
            h.assertTrue(
                    c.executionCoordinator().queue().plan(plan).isEmpty()
                            || c.executionCoordinator().queue().planStatus(plan)
                                    != dev.friendai.execution.queue.PlanStatus.ACTIVE,
                    "the shift plan is released");
            driver(h).stop(owner, "test over");
        });
    }

    /** Each body keeps its own director allowance and backoff; a line to one sibling clears only its own backoff. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void eachCompanionKeepsItsOwnDirectorBudgetAndBackoff(GameTestHelper h) {
        OnlineCrew crew = onlineCrew(h, "free-time-budget");
        var driver = driver(h);
        long now = System.currentTimeMillis();
        var firstBudget = driver.budget(crew.owner(), crew.first().companionId().orElseThrow());
        var secondBudget =
                driver.budget(crew.owner(), crew.second().companionId().orElseThrow());
        h.assertTrue(firstBudget != secondBudget, "each body owns its director budget");
        for (int i = 0; i < 6; i++) firstBudget.record(now);
        firstBudget.failed();
        h.assertValueEqual(firstBudget.used(now), 6, "the first body spent its hour");
        h.assertValueEqual(secondBudget.used(now), 0, "a sibling still has its own hour");
        h.assertTrue(secondBudget.allows(now, 6), "a sibling's director turn is still allowed");
        secondBudget.failed();
        driver.ownerActivity(crew.owner(), crew.second().companionId().orElseThrow(), now);
        h.assertValueEqual(firstBudget.failStreak(), 1, "a line to one body leaves the sibling's backoff");
        h.assertValueEqual(secondBudget.failStreak(), 0, "the addressed body's backoff clears");

        driver.start(crew.first(), dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        long tickAt = now + 120_000L;
        FreeTimeTickTestAccess.tick(driver, crew.second(), tickAt);
        h.assertTrue(
                driver.state(crew.owner())
                        .awaitingChoiceFor(crew.second().companionId().orElseThrow()),
                "the director still asks the sibling whose own hour is free");
        FreeTimeTickTestAccess.tick(driver, crew.first(), tickAt);
        h.assertFalse(
                driver.state(crew.owner())
                        .awaitingChoiceFor(crew.first().companionId().orElseThrow()),
                "the body whose own hour is spent does not ask the director again");
        driver.stop(crew.owner(), "test over");
        h.succeed();
    }

    /** A line to one companion quietens that body only; its sibling is not delayed by the owner's quiet spell. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void ownerLineQuietsOnlyTheAddressedCompanion(GameTestHelper h) {
        OnlineCrew crew = onlineCrew(h, "free-time-quiet");
        var driver = driver(h);
        driver.start(crew.first(), dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        long now = System.currentTimeMillis() + 60_000L;
        driver.ownerActivity(crew.owner(), crew.first().companionId().orElseThrow(), now);
        FreeTimeTickTestAccess.tick(driver, crew.second(), now);
        h.assertTrue(
                driver.state(crew.owner())
                        .awaitingChoiceFor(crew.second().companionId().orElseThrow()),
                "the sibling is not held by the quiet spell of a line to the other body");
        FreeTimeTickTestAccess.tick(driver, crew.first(), now);
        h.assertFalse(
                driver.state(crew.owner())
                        .awaitingChoiceFor(crew.first().companionId().orElseThrow()),
                "the addressed body waits out the owner's quiet spell");
        driver.stop(crew.owner(), "test over");
        h.succeed();
    }

    /** An active owner goal whose link has no live plan does not hold any companion out of free time. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aStaleOwnerGoalDoesNotBlockFreeTime(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        var runtime = GameTestSupport.runtime(h);
        var board = runtime.goals().board(owner);
        h.assertTrue(
                board.set("build a wall", List.of(), false, h.getLevel().getGameTime())
                        .ok(),
                "the owner goal is recorded active");
        runtime.goals().save(owner);
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        h.succeedWhen(() -> {
            h.assertTrue(
                    driver(h).state(owner).awaitingChoiceFor(c.companionId().orElseThrow()),
                    "an active goal with no live plan leaves free time to choose: "
                            + driver(h).status(owner));
            driver(h).stop(owner, "test over");
        });
    }

    /** The active owner goal plan holds only the companion carrying it; a sibling still runs free time. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void anOwnerGoalPlanHoldsOnlyTheCompanionRunningIt(GameTestHelper h) {
        OnlineCrew crew = onlineCrew(h, "free-time-goal");
        var runtime = GameTestSupport.runtime(h);
        var builtins = dev.friendai.server.agent.tools.FriendaiTools.build(
                () -> 16, dev.friendai.features.memory.minecraft.tool.MemoryAccess.DISABLED);
        var caller =
                new dev.friendai.execution.tool.Caller(crew.owner(), "", dev.friendai.execution.tool.AccessLevel.OWNER);
        var result = GameTestToolRegistry.addPlan(
                crew.first(),
                caller,
                com.google.gson.JsonParser.parseString(
                                "{\"goal\":\"owner goal\",\"on_failure\":\"stop_plan\",\"steps\":[{\"tool\":\"stay\"}]}")
                        .getAsJsonObject(),
                builtins.taskTools(),
                false,
                Set.of());
        h.assertTrue(!result.error(), result.content());
        long plan = queuePlanId(result.content())
                .orElseGet(() -> crew.first().executionCoordinator().queue().plans().stream()
                        .mapToLong(dev.friendai.execution.queue.PlanRecord::id)
                        .max()
                        .orElseThrow());
        var board = runtime.goals().board(crew.owner());
        var goal = board.set("owner goal", List.of(), false, h.getLevel().getGameTime())
                .value();
        board.linkPlan(goal.id(), plan, List.of(), crew.first().companionId().orElseThrow());
        runtime.goals().save(crew.owner());
        driver(h).start(crew.first(), dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        h.succeedWhen(() -> {
            h.assertTrue(
                    driver(h)
                            .state(crew.owner())
                            .awaitingChoiceFor(crew.second().companionId().orElseThrow()),
                    "the sibling is not held by the first body's owner goal plan");
            driver(h).stop(crew.owner(), "test over");
            crew.first().executionCoordinator().cancelPlan(plan, "test over");
        });
    }

    /** The BUILD fallback with no home and partial stock queues schema-valid obtain steps and stays active. */
    @GameTest(environment = "friendai-gametest:free_time_daylight", structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void buildFallbackQueuesStockWithinTheObtainLimit(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        for (int x = 8; x <= 10; x++) {
            for (int y = 2; y <= 3; y++) {
                for (int z = 8; z <= 10; z++) h.setBlock(x, y, z, Blocks.STONE);
            }
        }
        c.inventory().addItem(new ItemStack(Items.STONE_PICKAXE));
        c.inventory().addItem(new ItemStack(Items.COBBLESTONE, 10));
        var driver = driver(h);
        long now = System.currentTimeMillis();
        var budget = driver.budget(owner, c.companionId().orElseThrow());
        for (int i = 0; i < 6; i++) budget.record(now);
        driver.start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        h.succeedWhen(() -> {
            FreeTimeTickTestAccess.tick(driver, c, now + 1_000);
            var state = driver.state(owner);
            h.assertTrue(state.shift() != null, "the BUILD fallback stays active: " + state.history());
            long planId = state.shift().planId();
            h.assertTrue(planId != 0, "the fallback plan is linked: " + state);
            var plan = c.executionCoordinator().queue().plan(planId).orElseThrow();
            h.assertTrue(plan.definition() != null, "the queued plan keeps its definition");
            boolean build = false;
            for (var node : plan.definition().nodes()) {
                if (!(node instanceof dev.friendai.execution.queue.PlanNode.Action action)) continue;
                var step = action.step();
                if ("obtain_item".equals(step.tool())) {
                    int count = step.args().get("count").getAsInt();
                    h.assertTrue(count >= 1 && count <= 64, "obtain count within the schema limit: " + count);
                    h.assertValueEqual(step.args().get("item").getAsString(), "minecraft:cobblestone", "obtained item");
                }
                if ("build_structure".equals(step.tool())) {
                    h.assertTrue(step.args().get("gather").getAsBoolean(), "the fallback build gathers the remainder");
                    build = true;
                }
            }
            h.assertTrue(
                    build, "the fallback builds a shelter: " + plan.definition().nodes());
            driver.stop(owner, "test over");
        });
    }

    @GameTest(maxTicks = 300)
    public void cancellingAStructuredShiftPlanRecordsATypedCancellationDiagnosis(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        var runtime = GameTestSupport.runtime(h.getLevel().getServer());
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        long plan = shiftPlan(
                h,
                c,
                "[{\"when\":{\"type\":\"has_item\",\"item\":\"minecraft:stone\",\"count\":64},"
                        + "\"then\":[{\"tool\":\"wait\",\"args\":{\"seconds\":2}}],"
                        + "\"else\":[{\"tool\":\"wait\",\"args\":{\"seconds\":2}}]}]");
        var runner = c.executionCoordinator();
        for (int i = 0; i < 5; i++) {
            runner.tick();
            if (!runner.queue().jobsOfPlan(plan).isEmpty()) break;
        }
        h.assertTrue(!runner.queue().jobsOfPlan(plan).isEmpty(), "the structured shift plan emitted a job");
        long job = runner.queue().jobsOfPlan(plan).getFirst().id();
        com.google.gson.JsonObject cancel = new com.google.gson.JsonObject();
        cancel.addProperty("action", "cancel");
        cancel.addProperty("job", job);
        var result = GameTestToolRegistry.create(c, () -> 32)
                .bind(c)
                .execute(
                        new ToolCall("cancel", "queue_edit", cancel, cancel.toString(), null),
                        new dev.friendai.execution.tool.Caller(
                                owner, "owner", dev.friendai.execution.tool.AccessLevel.OWNER));
        h.assertFalse(result.error(), "the structured-plan cancel is applied: " + result.content());
        h.assertTrue(
                result.content().contains("whole plan was cancelled"),
                "the applied outcome names the whole-plan cancellation: " + result.content());
        h.succeedWhen(() -> {
            runner.tick();
            var records = durableRecords(h, runtime, runtime.sessions().logRootFor(owner));
            var end = records.stream()
                    .filter(record -> LogEvents.SHIFT_END.equals(record.event()))
                    .findFirst();
            h.assertTrue(end.isPresent(), "the cancelled shift closes with an end record: " + records);
            h.assertValueEqual(
                    "CANCELLED",
                    end.get().data().get("diagnosisKind"),
                    "the cancelled shift has a typed diagnosis: " + end.get().data());
            h.assertFalse(
                    "UNKNOWN".equals(end.get().data().get("diagnosisKind"))
                            || "unclear cause".equalsIgnoreCase(end.get().data().getOrDefault("diagnosisDetail", "")),
                    "the cancelled shift is not diagnosed as unclear: "
                            + end.get().data());
            driver(h).stop(owner, "test over");
        });
    }

    /** A structured shift that finishes by skipping its only action reports no verified gain and fails backoff. */
    @GameTest(maxTicks = 300)
    public void skippedOnlyActionShiftReportsNoVerifiedGain(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        driver(h).start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        shiftPlan(
                h,
                c,
                "[{\"tool\":\"stay\",\"when\":[{\"type\":\"has_item\",\"item\":\"minecraft:diamond\","
                        + "\"count\":1}],\"on_unmet\":\"skip\"}]");
        var budget = driver(h).budget(owner, c.companionId().orElseThrow());
        h.succeedWhen(() -> {
            c.executionCoordinator().tick();
            var state = driver(h).state(owner);
            if (state.history().isEmpty()) return;
            var record = state.history().getFirst();
            h.assertFalse(record.success(), "a shift that only skipped its action has no gain: " + record);
            h.assertTrue(
                    record.summary().contains("no verified gain"),
                    "the shift names the missing verified gain: " + record.summary());
            h.assertTrue(budget.failStreak() > 0, "the no-gain shift charges the director backoff");
            driver(h).stop(owner, "test over");
        });
    }

    /** A template the queue refuses records the queue's refusal text in the durable shift end. */
    @GameTest(maxTicks = 200)
    public void refusedTemplateRecordsTheQueueReasonInTheShiftEnd(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        var runtime = GameTestSupport.runtime(h.getLevel().getServer());
        var driver = driver(h);
        driver.start(c, dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        long now = System.currentTimeMillis() + 1_000;
        var step = new dev.friendai.agent.autonomy.ReflexStep("give_items", new com.google.gson.JsonObject());
        h.assertTrue(
                !FreeTimeTickTestAccess.queueTemplate(driver, c, List.of(step), now),
                "the queue refuses the denied template");
        var state = driver.state(owner);
        h.assertTrue(state.shift() == null, "the refused shift ends: " + state);
        h.assertTrue(!state.history().isEmpty(), "the refusal is recorded in history");
        h.assertTrue(
                state.history().getFirst().summary().contains("give_items is not allowed in free time"),
                "the history names the queue refusal: "
                        + state.history().getFirst().summary());
        h.succeedWhen(() -> {
            var records = durableRecords(h, runtime, runtime.sessions().logRootFor(owner));
            var end = records.stream()
                    .filter(record -> LogEvents.SHIFT_END.equals(record.event()))
                    .filter(record -> record.data()
                            .getOrDefault("summary", "")
                            .contains("give_items is not allowed in free time"))
                    .findFirst();
            h.assertTrue(end.isPresent(), "shift.end carries the queue refusal reason: " + records);
            h.assertTrue(
                    end.get()
                            .data()
                            .getOrDefault("diagnosisDetail", "")
                            .contains("give_items is not allowed in free time"),
                    "diagnosisDetail carries the refusal reason: " + end.get().data());
            h.assertValueEqual("QUEUE_REFUSED", end.get().data().get("diagnosisKind"), "diagnosisKind");
            driver.stop(owner, "test over");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void freeTimeLootContainersStopsCleanlyWithAFullBag(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        UUID owner = UUID.randomUUID();
        var brains = GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        brains.setGatewayOverride(owner, (system, messages, tools) -> {
            throw new AssertionError("a free-time loot template must not ask the model");
        });
        CompanionEntity c = registered(h, owner);
        h.setBlock(6, 2, 6, Blocks.CHEST);
        Container chest = chest(h, 6, 2, 6);
        chest.setItem(0, new ItemStack(Items.IRON_INGOT, 5));
        for (int i = 0; i < c.inventory().getContainerSize(); i++) {
            c.inventory().setItem(i, new ItemStack(Items.STONE, 64));
        }
        long plan = shiftPlan(
                h, c, "[{\"tool\":\"loot_containers\",\"args\":{\"radius\":8}}]", NeedKind.EXPLORE, Long.MAX_VALUE);
        var runner = c.executionCoordinator();
        h.succeedWhen(() -> {
            runner.tick();
            var status = runner.queue().planStatus(plan);
            if (status == dev.friendai.execution.queue.PlanStatus.ACTIVE) return;
            h.assertValueEqual(count(chest, Items.IRON_INGOT), 5, "a full bag leaves the chest loot in place");
            driver(h).stop(owner, "test over");
        });
    }

    private static List<dev.friendai.agent.autonomy.ReflexStep> searchStoneSteps() {
        var args = new com.google.gson.JsonObject();
        args.addProperty("resource", "minecraft:stone");
        args.addProperty("strategy", "auto");
        return List.of(new dev.friendai.agent.autonomy.ReflexStep("search_resource", args));
    }

    private static ItemStack wornPickaxe(Item item, int remaining) {
        ItemStack stack = new ItemStack(item);
        stack.setDamageValue(Math.max(0, stack.getMaxDamage() - remaining));
        return stack;
    }

    /** A worn tool is replenished by a leading obtain step before the search plan leaves base. */
    @GameTest(environment = "friendai-gametest:free_time_daylight", structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void searchPlanPreparesMissingPickaxeDurabilityBeforeDeparture(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        CompanionEntity c = onlineCompanion(h);
        c.inventory().addItem(wornPickaxe(Items.STONE_PICKAXE, 10));
        c.inventory().addItem(new ItemStack(Items.COBBLESTONE, 3));
        c.inventory().addItem(new ItemStack(Items.STICK, 2));
        h.setBlock(new BlockPos(3, 2, 2), Blocks.CRAFTING_TABLE);
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(3, 2, 2))),
                "the nearby crafting table must be observed");
        var config = GameTestSupport.runtime(h.getLevel().getServer()).config();
        h.assertValueEqual(
                FreeTimeTickTestAccess.reviewTemplate(config, c, NeedKind.EXPLORE, searchStoneSteps()),
                "",
                "the search is admitted after the tool can be replaced");
        var reviewed = FreeTimeTickTestAccess.reviewedSteps(config, c, NeedKind.EXPLORE, searchStoneSteps());
        h.assertTrue(reviewed.size() == 2, "one supply step precedes the search: " + reviewed);
        h.assertValueEqual(reviewed.getFirst().tool(), "obtain_item", "the supply step obtains the pickaxe");
        h.assertValueEqual(reviewed.getFirst().args().get("item").getAsString(), "minecraft:stone_pickaxe", "item");
        h.assertTrue(
                reviewed.getFirst().args().get("count").getAsInt() >= 2, "the total held must cover the extra tool");
        h.assertValueEqual(reviewed.getLast().tool(), "search_resource", "the original search stays last");
        h.succeed();
    }

    /** When the missing tool cannot be made here, admission refuses and no search plan starts. */
    @GameTest(environment = "friendai-gametest:free_time_daylight", structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void searchPlanBlocksWhenMissingToolCannotBePrepared(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        CompanionEntity c = onlineCompanion(h);
        c.inventory().addItem(wornPickaxe(Items.STONE_PICKAXE, 10));
        var config = GameTestSupport.runtime(h.getLevel().getServer()).config();
        String code = FreeTimeTickTestAccess.reviewTemplate(config, c, NeedKind.EXPLORE, searchStoneSteps());
        h.assertFalse(code.isBlank(), "an unrepairable kit is refused instead of leaving base");
        h.assertTrue(
                FreeTimeTickTestAccess.reviewedSteps(config, c, NeedKind.EXPLORE, searchStoneSteps())
                        .isEmpty(),
                "a refused plan queues no search step");
        h.succeed();
    }

    /** An already equipped companion keeps the single search step with no redundant supply job. */
    @GameTest(environment = "friendai-gametest:free_time_daylight", structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void readySearchKitKeepsOnlyTheOriginalSearchStep(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        CompanionEntity c = onlineCompanion(h);
        c.inventory().addItem(new ItemStack(Items.STONE_PICKAXE));
        var config = GameTestSupport.runtime(h.getLevel().getServer()).config();
        h.assertValueEqual(
                FreeTimeTickTestAccess.reviewTemplate(config, c, NeedKind.EXPLORE, searchStoneSteps()),
                "",
                "a ready kit needs no preparation");
        var reviewed = FreeTimeTickTestAccess.reviewedSteps(config, c, NeedKind.EXPLORE, searchStoneSteps());
        h.assertTrue(reviewed.size() == 1, "no redundant supply job is added: " + reviewed);
        h.assertValueEqual(reviewed.getFirst().tool(), "search_resource", "the search is still the only step");
        h.succeed();
    }

    /** At dusk a sheltered search with no torches prepares a feasible torch supply before leaving. */
    @GameTest(environment = "friendai-gametest:free_time_night", structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void duskSearchPreparesMissingTorchesBeforeDeparture(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        CompanionEntity c = onlineCompanion(h);
        for (int x = 0; x <= 4; x++) {
            for (int z = 0; z <= 4; z++) h.setBlock(new BlockPos(x, 5, z), Blocks.STONE);
        }
        c.inventory().addItem(new ItemStack(Items.STONE_PICKAXE));
        c.inventory().addItem(new ItemStack(Items.COAL, 2));
        c.inventory().addItem(new ItemStack(Items.STICK, 2));
        var config = GameTestSupport.runtime(h.getLevel().getServer()).config();
        // canSeeSky reads propagated sky light, which the light engine settles after a tick.
        h.succeedWhen(() -> {
            h.assertTrue(!h.getLevel().canSeeSky(c.blockPosition()), "fixture companion must be sheltered at dusk");
            h.assertTrue(h.getLevel().isDarkOutside(), "fixture must be dark");
            h.assertValueEqual(
                    FreeTimeTickTestAccess.reviewTemplate(config, c, NeedKind.EXPLORE, searchStoneSteps()),
                    "",
                    "missing torches are prepared when feasible");
            var reviewed = FreeTimeTickTestAccess.reviewedSteps(config, c, NeedKind.EXPLORE, searchStoneSteps());
            h.assertTrue(reviewed.size() == 2, "a torch supply step precedes the search: " + reviewed);
            h.assertValueEqual(reviewed.getFirst().tool(), "obtain_item", "the supply step obtains torches");
            h.assertValueEqual(reviewed.getFirst().args().get("item").getAsString(), "minecraft:torch", "item");
            h.assertValueEqual(reviewed.getLast().tool(), "search_resource", "the search stays after the torch supply");
        });
    }

    /** Observed full storage, a crop seed deficit and a low-fuelled furnace become maintenance sites and clear from world evidence. */
    @GameTest(environment = "friendai-gametest:free_time_daylight", structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void maintenanceObservesStorageFarmAndFurnaceNeedsUntilRestored(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = onlineCompanion(h);
        rememberPlace(h, c, "home", PlaceKind.HOUSE, 5, 2, 5, 6);
        rememberPlace(h, c, "field", PlaceKind.FARM, 10, 2, 2, 2);
        for (int x = 4; x <= 6; x++) {
            for (int y = 2; y <= 4; y++) {
                for (int z = 4; z <= 6; z++) h.setBlock(new BlockPos(x, y, z), Blocks.AIR);
            }
        }
        h.setBlock(new BlockPos(4, 2, 4), Blocks.CHEST);
        h.setBlock(new BlockPos(5, 2, 4), Blocks.BREWING_STAND);
        h.setBlock(new BlockPos(6, 2, 4), Blocks.CHEST);
        Container full = chest(h, 4, 2, 4);
        for (int slot = 0; slot < full.getContainerSize(); slot++) {
            full.setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
        }
        full.setChanged();
        h.setBlock(new BlockPos(10, 2, 2), Blocks.FARMLAND);
        h.setBlock(new BlockPos(11, 2, 2), Blocks.FARMLAND);
        h.setBlock(new BlockPos(11, 3, 2), Blocks.WHEAT);
        BlockPos furnacePos = h.absolutePos(new BlockPos(3, 2, 3));
        h.setBlock(new BlockPos(3, 2, 3), Blocks.FURNACE);
        var furnace = (net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity)
                h.getLevel().getBlockEntity(furnacePos);
        furnace.setItem(0, new ItemStack(Items.RAW_IRON, 2));
        furnace.setChanged();
        c.inventory().addItem(new ItemStack(Items.COAL, 1));

        var observed = FreeTimeTickTestAccess.maintenanceFacts(c);
        h.assertTrue(observed.hasStorageSite(), "a full storage chest with a permitted empty alternative: " + observed);
        h.assertValueEqual(observed.firstStorageSite().item(), "minecraft:cobblestone", "storage move item");
        h.assertTrue(observed.firstStorageSite().count() > 0, "the storage move has a bounded count");
        BlockPos compatibleTarget = h.absolutePos(new BlockPos(6, 2, 4));
        h.assertValueEqual(
                observed.firstStorageSite().targetX(),
                compatibleTarget.getX(),
                "the storage move skips the incompatible brewing stand and picks the chest");
        h.assertValueEqual(observed.firstStorageSite().targetZ(), compatibleTarget.getZ(), "storage target z");
        h.assertTrue(observed.hasFarmSite(), "a known crop with open tilled cells and no seeds: " + observed);
        h.assertValueEqual(observed.firstFarmSite().item(), "minecraft:wheat_seeds", "farm seed deficit");
        h.assertTrue(observed.firstFarmSite().count() >= 1, "farm deficit count");
        h.assertTrue(observed.hasFuelSite(), "a working furnace with low fuel: " + observed);
        h.assertValueEqual(observed.firstFuelSite().item(), "minecraft:coal", "carried fuel selected");

        full.setItem(0, ItemStack.EMPTY);
        full.setChanged();
        c.inventory().addItem(new ItemStack(Items.WHEAT_SEEDS, 1));
        furnace.setItem(1, new ItemStack(Items.COAL, 2));
        furnace.setChanged();
        var healthy = FreeTimeTickTestAccess.maintenanceFacts(c);
        h.assertFalse(healthy.hasStorageSite(), "a free storage slot clears the full-storage need: " + healthy);
        h.assertFalse(healthy.hasFarmSite(), "enough carried seeds clear the farm deficit: " + healthy);
        h.assertFalse(healthy.hasFuelSite(), "loaded fuel clears the furnace need: " + healthy);
        h.succeed();
    }

    /** Siblings sharing one facts builder in the same tick get their own carried seeds and fuel maintenance facts. */
    @GameTest(environment = "friendai-gametest:free_time_daylight", structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void maintenanceCacheScopesFactsToTheRequestingSibling(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var player = mockOwner(h).player();
        var manager = dev.friendai.entity.CompanionManager.get(h.getLevel().getServer());
        CompanionEntity first = manager.summon(player);
        CompanionEntity second = manager.create(player, "Second").body().orElseThrow();
        rememberPlace(h, first, "home", PlaceKind.HOUSE, 5, 2, 5, 6);
        rememberPlace(h, first, "field", PlaceKind.FARM, 10, 2, 2, 2);
        h.setBlock(new BlockPos(10, 2, 2), Blocks.FARMLAND);
        h.setBlock(new BlockPos(11, 2, 2), Blocks.FARMLAND);
        h.setBlock(new BlockPos(11, 3, 2), Blocks.WHEAT);
        BlockPos furnacePos = h.absolutePos(new BlockPos(3, 2, 3));
        h.setBlock(new BlockPos(3, 2, 3), Blocks.FURNACE);
        var furnace = (net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity)
                h.getLevel().getBlockEntity(furnacePos);
        furnace.setItem(0, new ItemStack(Items.RAW_IRON, 2));
        furnace.setChanged();
        first.inventory().addItem(new ItemStack(Items.WHEAT_SEEDS, 1));
        first.inventory().addItem(new ItemStack(Items.COAL, 1));
        second.inventory().addItem(new ItemStack(Items.CHARCOAL, 1));

        var facts = FreeTimeTickTestAccess.maintenanceFactsTogether(first, second);
        h.assertFalse(
                facts[0].hasFarmSite(),
                "the first sibling carries its seeds so its farm need is satisfied: " + facts[0]);
        h.assertValueEqual(
                facts[0].firstFuelSite().item(), "minecraft:coal", "the first sibling's carried coal is named");
        h.assertTrue(facts[1].hasFarmSite(), "the second sibling still needs wheat seeds: " + facts[1]);
        h.assertValueEqual(
                facts[1].firstFarmSite().item(), "minecraft:wheat_seeds", "the second sibling's seed deficit");
        h.assertValueEqual(
                facts[1].firstFuelSite().item(),
                "minecraft:charcoal",
                "the second sibling's own carried fuel is named, not the first's coal");
        h.succeed();
    }

    /** The maintenance fuel action physically loads carried fuel into a waiting furnace. */
    @GameTest(environment = "friendai-gametest:free_time_daylight", structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void maintenanceFuelTaskLoadsCarriedFuelIntoFurnace(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = onlineCompanion(h);
        BlockPos pos = h.absolutePos(new BlockPos(4, 2, 4));
        h.getLevel().setBlockAndUpdate(pos, Blocks.FURNACE.defaultBlockState());
        var furnace = (net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity)
                h.getLevel().getBlockEntity(pos);
        furnace.setItem(0, new ItemStack(Items.RAW_IRON, 2));
        furnace.setChanged();
        c.inventory().addItem(new ItemStack(Items.COAL, 2));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(
                new dev.friendai.features.interaction.minecraft.task.UseBlockTask(pos, null, 0, null, "minecraft:coal"),
                "use_block");
        h.succeedWhen(() -> {
            runner.tick();
            if (result.status == null) return;
            h.assertTrue(result.status == TaskStatus.SUCCESS, result.summary);
            h.assertTrue(result.summary.contains("loaded"), result.summary);
            h.assertTrue(
                    !furnace.getItem(1).isEmpty() && furnace.getItem(1).is(Items.COAL),
                    "the furnace fuel slot received real coal: " + furnace.getItem(1));
            h.assertValueEqual(c.inventory().countItem(Items.COAL), 0, "carried coal was loaded");
        });
    }

    /** Autonomous maintenance fuel loading keeps the owner's spending floor and refuses when only protected fuel remains. */
    @GameTest(environment = "friendai-gametest:free_time_floors", structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void autonomousMaintenanceFuelRespectsOwnerSpendingFloor(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = onlineCompanion(h);
        var runtime = GameTestSupport.runtime(h);
        var config = runtime.config();
        config.freeTime.spendFloors = java.util.Map.of("minecraft:coal", 5);
        runtime.applyConfig(config);
        BlockPos pos = h.absolutePos(new BlockPos(4, 2, 4));
        h.getLevel().setBlockAndUpdate(pos, Blocks.FURNACE.defaultBlockState());
        var furnace = (net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity)
                h.getLevel().getBlockEntity(pos);
        furnace.setItem(0, new ItemStack(Items.RAW_IRON, 2));
        furnace.setChanged();
        c.inventory().addItem(new ItemStack(Items.COAL, 8));
        String step = "[{\"tool\":\"use_block\",\"args\":{\"x\":" + pos.getX() + ",\"y\":" + pos.getY() + ",\"z\":"
                + pos.getZ() + ",\"fuel\":\"minecraft:coal\"}}]";
        long first = shiftPlan(h, c, step);
        long[] phase = {0, 0};
        h.succeedWhen(() -> {
            c.executionCoordinator().tick();
            if (phase[0] == 0) {
                if (!c.executionCoordinator().queue().archives().stream().anyMatch(record -> record.id() == first))
                    return;
                h.assertValueEqual(c.inventory().countItem(Items.COAL), 5, "the owner's coal floor is preserved");
                h.assertValueEqual(furnace.getItem(1).getCount(), 3, "only coal above the floor was loaded");
                phase[0] = 1;
                phase[1] = shiftPlan(h, c, step);
                return;
            }
            if (!c.executionCoordinator().queue().archives().stream().anyMatch(record -> record.id() == phase[1]))
                return;
            h.assertValueEqual(c.inventory().countItem(Items.COAL), 5, "the protected coal stays in the bag");
            h.assertValueEqual(furnace.getItem(1).getCount(), 3, "the furnace received no protected coal");
            phase[0] = 2;
        });
    }

    /** Standing owner material agreements pick a default wood and keep a scoped exception for one shed. */
    @GameTest(environment = "friendai-gametest:free_time_daylight", structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void standingAgreementsPickDefaultWoodAndScopedException(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = onlineCompanion(h);
        UUID owner = c.ownerUuid();
        var book = GameTestSupport.runtime(h).memory().book(owner);
        book.addFact(
                dev.friendai.features.memory.Subject.WORLD,
                dev.friendai.features.memory.Category.PREFERENCE,
                "Use spruce by default for buildings",
                owner,
                "owner",
                0,
                dev.friendai.features.memory.MemoryLimits.DEFAULTS);
        book.addFact(
                dev.friendai.features.memory.Subject.WORLD,
                dev.friendai.features.memory.Category.PREFERENCE,
                "Use oak for the shed",
                owner,
                "owner",
                1,
                dev.friendai.features.memory.MemoryLimits.DEFAULTS);
        var houseSpec = new com.google.gson.JsonObject();
        houseSpec.addProperty("type", "house");
        houseSpec.addProperty("name", "house");
        var shedSpec = new com.google.gson.JsonObject();
        shedSpec.addProperty("type", "house");
        shedSpec.addProperty("name", "shed");

        var house = dev.friendai.features.construction.minecraft.build.LocalPalette.choose(
                h.getLevel(), c, c.blockPosition(), houseSpec);
        var shed = dev.friendai.features.construction.minecraft.build.LocalPalette.choose(
                h.getLevel(), c, c.blockPosition(), shedSpec);
        h.assertValueEqual(house.wood().family(), "spruce", "the default agreement chooses spruce");
        h.assertValueEqual(shed.wood().family(), "oak", "the shed exception chooses oak");
        var next = dev.friendai.features.construction.minecraft.build.LocalPalette.choose(
                h.getLevel(), c, c.blockPosition(), houseSpec);
        h.assertValueEqual(next.wood().family(), "spruce", "the next building keeps the spruce default");

        book.addFact(
                dev.friendai.features.memory.Subject.WORLD,
                dev.friendai.features.memory.Category.PREFERENCE,
                "Use birch for the shed",
                owner,
                "owner",
                2,
                dev.friendai.features.memory.MemoryLimits.DEFAULTS);
        h.assertValueEqual(
                dev.friendai.features.construction.minecraft.build.LocalPalette.choose(
                                h.getLevel(), c, c.blockPosition(), shedSpec)
                        .wood()
                        .family(),
                "birch",
                "changing the scoped agreement changes only the shed");
        h.assertValueEqual(
                dev.friendai.features.construction.minecraft.build.LocalPalette.choose(
                                h.getLevel(), c, c.blockPosition(), houseSpec)
                        .wood()
                        .family(),
                "spruce",
                "the default is still spruce");
        List<String> plannedOak = List.of("minecraft:oak_planks");
        String shedAdvice = String.join(
                " ",
                dev.friendai.features.construction.minecraft.build.LocalPalette.advice(
                        h.getLevel(), c, c.blockPosition(), plannedOak, "shed"));
        h.assertTrue(
                shedAdvice.contains("birch"), "the shed preview advice uses its scoped birch agreement: " + shedAdvice);
        String houseAdvice = String.join(
                " ",
                dev.friendai.features.construction.minecraft.build.LocalPalette.advice(
                        h.getLevel(), c, c.blockPosition(), plannedOak, "house"));
        h.assertTrue(
                houseAdvice.contains("spruce") && !houseAdvice.contains("birch"),
                "an unrelated project keeps the default spruce advice: " + houseAdvice);
        String unnamedAdvice = String.join(
                " ",
                dev.friendai.features.construction.minecraft.build.LocalPalette.advice(
                        h.getLevel(), c, c.blockPosition(), plannedOak));
        h.assertTrue(
                unnamedAdvice.contains("spruce") && !unnamedAdvice.contains("birch"),
                "an unnamed blueprint keeps the default fallback: " + unnamedAdvice);
        h.succeed();
    }

    /** A base's approved palette, roof and trim carry into later builds while a one-off override stays local. */
    @GameTest(environment = "friendai-gametest:free_time_daylight", structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void baseStyleCarriesAcrossLaterBuilds(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = onlineCompanion(h);
        var book = GameTestSupport.runtime(h).placeService().book(c);
        Pos anchor = new Pos(
                c.blockPosition().getX(),
                c.blockPosition().getY(),
                c.blockPosition().getZ());
        book.rememberBase(
                new dev.friendai.features.construction.base.BasePlan(
                        0,
                        "Riverside",
                        "minecraft:overworld",
                        anchor,
                        16,
                        2,
                        8,
                        "spruce",
                        "spruce_stairs",
                        "spruce_log",
                        List.of(),
                        List.of(),
                        0),
                1);
        com.google.gson.JsonObject workshop = new com.google.gson.JsonObject();
        workshop.addProperty("type", "house");
        workshop.addProperty("name", "Riverside workshop");
        workshop.addProperty("wood", "auto");
        var prepared = dev.friendai.features.construction.minecraft.build.LocalPalette.prepare(
                workshop, h.getLevel(), c, c.blockPosition());
        h.assertValueEqual(prepared.spec().get("wood").getAsString(), "spruce", "base wood carries");
        h.assertValueEqual(prepared.spec().get("roof").getAsString(), "spruce_stairs", "base roof carries");
        h.assertValueEqual(prepared.spec().get("frame").getAsString(), "spruce_log", "base trim carries");

        com.google.gson.JsonObject shed = new com.google.gson.JsonObject();
        shed.addProperty("type", "house");
        shed.addProperty("name", "shed");
        shed.addProperty("wood", "oak");
        var shedPrepared = dev.friendai.features.construction.minecraft.build.LocalPalette.prepare(
                shed, h.getLevel(), c, c.blockPosition());
        h.assertValueEqual(shedPrepared.spec().get("wood").getAsString(), "oak", "a one-off override stays local");

        book.rememberBase(
                new dev.friendai.features.construction.base.BasePlan(
                        0,
                        "North",
                        "minecraft:overworld",
                        anchor,
                        16,
                        2,
                        8,
                        "oak",
                        "oak_stairs",
                        "oak_log",
                        List.of(),
                        List.of(),
                        0),
                2);
        com.google.gson.JsonObject north = new com.google.gson.JsonObject();
        north.addProperty("type", "house");
        north.addProperty("name", "North workshop");
        north.addProperty("wood", "auto");
        var northPrepared = dev.friendai.features.construction.minecraft.build.LocalPalette.prepare(
                north, h.getLevel(), c, c.blockPosition());
        h.assertValueEqual(
                northPrepared.spec().get("wood").getAsString(), "oak", "the second base keeps its own style");
        var reloaded = dev.friendai.features.places.PlaceFile.decode(
                dev.friendai.features.places.PlaceFile.encode(book).toJson(),
                dev.friendai.foundation.places.PlaceLimits.DEFAULTS);
        h.assertValueEqual(
                reloaded.base("Riverside", "minecraft:overworld").orElseThrow().wood(),
                "spruce",
                "the base style survives a reload");
        h.succeed();
    }

    /** A standing stock agreement protects its selected container from autonomous withdrawals until changed. */
    @GameTest(environment = "friendai-gametest:free_time_daylight", structure = GameTestArenas.ARENA_16, maxTicks = 900)
    public void standingStockAgreementProtectsSelectedChestForAutonomousWithdrawals(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        OnlineCrew crew = onlineCrew(h, "agreement-stock");
        var runtime = GameTestSupport.runtime(h);
        h.setBlock(new BlockPos(3, 2, 3), Blocks.CHEST);
        rememberPlace(h, crew.first(), "pantry", PlaceKind.STORAGE, 3, 2, 3, 2);
        BlockPos chestPos = h.absolutePos(new BlockPos(3, 2, 3));
        Container chest = chest(h, 3, 2, 3);
        chest.setItem(0, new ItemStack(Items.SPRUCE_LOG, 20));
        chest.setChanged();
        var book = runtime.memory().book(crew.owner());
        book.addFact(
                dev.friendai.features.memory.Subject.WORLD,
                dev.friendai.features.memory.Category.PREFERENCE,
                "Keep 12 spruce logs in the chest at " + chestPos.getX() + " " + chestPos.getY() + " "
                        + chestPos.getZ(),
                crew.owner(),
                "owner",
                0,
                dev.friendai.features.memory.MemoryLimits.DEFAULTS);
        String args = "\"item\":\"minecraft:spruce_log\",\"count\":10,\"x\":" + chestPos.getX() + ",\"y\":"
                + chestPos.getY() + ",\"z\":" + chestPos.getZ();
        String steps = "[{\"tool\":\"take_items\",\"args\":{" + args + "}}]";
        long firstPlan = shiftPlan(h, crew.first(), steps);
        long[] phase = {0, 0};
        h.succeedWhen(() -> {
            crew.first().executionCoordinator().tick();
            if (phase[0] == 0) {
                h.assertTrue(
                        crew.first().executionCoordinator().queue().archives().stream()
                                .anyMatch(record -> record.id() == firstPlan),
                        "waiting for the first autonomous withdrawal");
                h.assertValueEqual(count(chest, Items.SPRUCE_LOG), 12, "the 12-log agreement keeps the chest stock");
                h.assertValueEqual(crew.first().inventory().countItem(Items.SPRUCE_LOG), 8, "only the surplus moved");
                book.addFact(
                        dev.friendai.features.memory.Subject.WORLD,
                        dev.friendai.features.memory.Category.PREFERENCE,
                        "Keep 5 spruce logs in the chest at " + chestPos.getX() + " " + chestPos.getY() + " "
                                + chestPos.getZ(),
                        crew.owner(),
                        "owner",
                        1,
                        dev.friendai.features.memory.MemoryLimits.DEFAULTS);
                phase[1] = shiftPlan(h, crew.second(), steps.replace("\"count\":10", "\"count\":7"));
                phase[0] = 1;
                h.assertTrue(false, "waiting for the changed agreement withdrawal");
                return;
            }
            crew.second().executionCoordinator().tick();
            h.assertTrue(
                    crew.second().executionCoordinator().queue().archives().stream()
                            .anyMatch(record -> record.id() == phase[1]),
                    "waiting for the changed agreement withdrawal");
            h.assertValueEqual(count(chest, Items.SPRUCE_LOG), 5, "the changed agreement protects 5 logs");
            h.assertValueEqual(crew.second().inventory().countItem(Items.SPRUCE_LOG), 7, "the new surplus moved");
        });
    }
}
