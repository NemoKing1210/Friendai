package dev.friendai.test;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.routine.Routine;
import dev.friendai.agent.routine.Routine.Outcome;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.execution.queue.PlanStatus;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.memory.minecraft.tool.MemoryAccess;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.infrastructure.persistence.OwnerStoreWriter;
import dev.friendai.infrastructure.persistence.routines.RoutineStore;
import dev.friendai.server.agent.tools.FriendaiTools;
import dev.friendai.server.runtime.ServerRuntime;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.ServerLevelData;

/** Owner-defined routines through the real server driver, queue and world tasks. */
public final class RoutineTests {
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1_800)
    public void morningRoutineFeedsAndMinesOnce(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        MinecraftServer server = h.getLevel().getServer();
        ServerRuntime runtime = GameTestSupport.runtime(server);
        var owner = GameTestSupport.onlinePlayer(h, "routine", 3, 2, 3, true);
        CompanionEntity c = companion(h, owner.id());
        h.spawn(EntityTypes.COW, 4, 2, 4);
        h.spawn(EntityTypes.COW, 5, 2, 4);
        c.inventory().addItem(new ItemStack(Items.WHEAT, 2));
        h.setBlock(6, 2, 2, Blocks.OAK_LOG);
        BlockPos log = h.absolutePos(new BlockPos(6, 2, 2));

        var driver = runtime.sessions().routines();
        ToolResult set = driver.set(
                c,
                caller(owner.id()),
                routine(
                        "morning",
                        "morning",
                        "{\"tool\":\"breed_animals\",\"args\":\"{\\\"target\\\":\\\"minecraft:cow\\\",\\\"pairs\\\":1}\"}",
                        mineAt(log)));
        h.assertFalse(set.error(), set.content());

        Routine routine = driver.state(owner.id()).orElseThrow();
        withClockAt(server, routine, () -> driver.tick(owner.id()));

        h.runAfterDelay(900, () -> {
            driver.tick(owner.id());
            Routine now = driver.state(owner.id()).orElseThrow();
            h.assertValueEqual(now.lastOutcome(), Outcome.SUCCEEDED, "outcome: " + now.lastSummary());
            h.assertValueEqual(c.inventory().countItem(Items.WHEAT), 0, "both cows were fed");
            h.assertTrue(h.getBlockState(new BlockPos(6, 2, 2)).is(Blocks.AIR), "the routine mined its log");
            h.assertValueEqual(
                    countReports(owner), 0L, "a success is quiet by default, got " + owner.drainSystemMessages());

            for (int i = 0; i < 5; i++) {
                driver.tick(owner.id());
            }
            h.assertValueEqual(countReports(owner), 0L, "no repeated outcome line");
            long markers = c.executionCoordinator().queue().plans().stream()
                    .filter(plan -> plan.goal().startsWith("routine:"))
                    .count();
            h.assertTrue(markers <= 1, "repeated ticks must not enqueue another routine plan: " + markers);

            runtime.routines().flushAll();

            // The next occurrence must start a fresh plan, not read the archived plan from the previous one.
            withNextOccurrence(server, now, () -> driver.tick(owner.id()));
            h.assertTrue(
                    c.executionCoordinator().queue().plans().stream()
                            .anyMatch(plan -> plan.goal().startsWith("routine:")),
                    "the second occurrence is a new plan");
            driver.cancel(c, caller(owner.id()), nameArgs("morning"));
            Path dir =
                    server.getWorldPath(LevelResource.ROOT).resolve("friendai").resolve("routines");
            h.succeedWhen(() -> {
                // flushAll only queues the snapshot; wait for the writer before reopening the store.
                if (runtime.routines().status(owner.id()).dirty()) return;
                try (var writer = new OwnerStoreWriter();
                        var reopened = new RoutineStore(dir, writer)) {
                    h.assertValueEqual(
                            reopened.state(owner.id()).orElseThrow().lastOutcome(),
                            Outcome.SUCCEEDED,
                            "the routine survives a restart");
                }
            });
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void ownerOrderComesFirst(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        MinecraftServer server = h.getLevel().getServer();
        ServerRuntime runtime = GameTestSupport.runtime(server);
        var owner = GameTestSupport.onlinePlayer(h, "routine-order", 3, 2, 3, true);
        CompanionEntity c = companion(h, owner.id());
        var driver = runtime.sessions().routines();
        Caller caller = caller(owner.id());
        h.setBlock(8, 2, 8, Blocks.OAK_LOG);
        ToolResult set =
                driver.set(c, caller, routine("morning", "interval_min", mineAt(h.absolutePos(new BlockPos(8, 2, 8)))));
        h.assertFalse(set.error(), set.content());

        var builtins = FriendaiTools.build(() -> 16, MemoryAccess.DISABLED);
        h.setBlock(11, 2, 11, Blocks.OAK_LOG);
        JsonArray ownerSteps = new JsonArray();
        ownerSteps.add(JsonParser.parseString(mineAt(h.absolutePos(new BlockPos(11, 2, 11))))
                .getAsJsonObject());
        var ownerPlan = JsonParser.parseString("{\"goal\":\"owner order\",\"priority\":0,\"steps\":[]}")
                .getAsJsonObject();
        ownerPlan.add("steps", ownerSteps);
        ToolResult queued = GameTestToolRegistry.addPlan(c, caller, ownerPlan, builtins.plannable(), false, Set.of());
        h.assertFalse(queued.error(), queued.content());
        long ownerPlanId = c.executionCoordinator().queue().plans().getFirst().id();

        Routine routine = driver.state(owner.id()).orElseThrow();
        withClockAt(server, routine, () -> {
            driver.tick(owner.id());
            h.assertTrue(
                    c.executionCoordinator().queue().plans().stream()
                            .noneMatch(plan -> plan.goal().startsWith("routine:")),
                    "the routine must wait behind an owner order");
            h.assertValueEqual(
                    driver.state(owner.id()).orElseThrow().lastOutcome(), Outcome.NONE, "no occurrence started yet");

            c.executionCoordinator().cancelPlan(ownerPlanId, "test released the order");
            driver.tick(owner.id());
        });
        h.assertTrue(
                c.executionCoordinator().queue().plans().stream()
                        .anyMatch(plan -> plan.goal().startsWith("routine:")),
                "the routine starts once the owner order is gone");

        driver.cancel(c, caller, nameArgs("morning"));
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void dormantOwnerWorkDoesNotDelayTheRoutine(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        MinecraftServer server = h.getLevel().getServer();
        ServerRuntime runtime = GameTestSupport.runtime(server);
        var owner = GameTestSupport.onlinePlayer(h, "routine-dormant", 3, 2, 3, true);
        CompanionEntity c = companion(h, owner.id());
        var driver = runtime.sessions().routines();
        Caller caller = caller(owner.id());
        h.setBlock(8, 2, 8, Blocks.OAK_LOG);

        // An owner order that cannot start: its guard asks for a diamond the companion does not have.
        JsonObject guarded = JsonParser.parseString(mineAt(h.absolutePos(new BlockPos(8, 2, 8))))
                .getAsJsonObject();
        JsonArray when = new JsonArray();
        when.add(JsonParser.parseString("{\"type\":\"has_item\",\"item\":\"minecraft:diamond\",\"count\":1}"));
        guarded.add("when", when);
        JsonArray ownerSteps = new JsonArray();
        ownerSteps.add(guarded);
        JsonObject ownerPlan = JsonParser.parseString("{\"goal\":\"owner order\",\"priority\":0}")
                .getAsJsonObject();
        ownerPlan.add("steps", ownerSteps);
        var builtins = FriendaiTools.build(() -> 16, MemoryAccess.DISABLED);
        ToolResult queued = GameTestToolRegistry.addPlan(c, caller, ownerPlan, builtins.plannable(), false, Set.of());
        h.assertFalse(queued.error(), queued.content());

        h.setBlock(11, 2, 11, Blocks.OAK_LOG);
        ToolResult set = driver.set(
                c, caller, routine("morning", "interval_min", mineAt(h.absolutePos(new BlockPos(11, 2, 11)))));
        h.assertFalse(set.error(), set.content());
        Routine routine = driver.state(owner.id()).orElseThrow();
        withClockAt(server, routine, () -> driver.tick(owner.id()));

        h.assertTrue(
                c.executionCoordinator().queue().plans().stream()
                        .anyMatch(plan -> plan.goal().startsWith("routine:")),
                "a job that cannot start must not hold the routine back");
        h.assertTrue(
                c.executionCoordinator().queue().jobs().stream()
                        .filter(job -> job.planId() > 0)
                        .anyMatch(job -> job.state() == dev.friendai.execution.queue.JobState.PENDING),
                "the guarded owner job is still waiting");
        driver.cancel(c, caller, nameArgs("morning"));
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void aManualPauseHoldsTheRoutineBack(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        MinecraftServer server = h.getLevel().getServer();
        ServerRuntime runtime = GameTestSupport.runtime(server);
        var owner = GameTestSupport.onlinePlayer(h, "routine-paused", 3, 2, 3, true);
        CompanionEntity c = companion(h, owner.id());
        var driver = runtime.sessions().routines();
        Caller caller = caller(owner.id());
        h.setBlock(8, 2, 8, Blocks.OAK_LOG);
        ToolResult set =
                driver.set(c, caller, routine("morning", "interval_min", mineAt(h.absolutePos(new BlockPos(8, 2, 8)))));
        h.assertFalse(set.error(), set.content());
        Routine routine = driver.state(owner.id()).orElseThrow();

        withClockAt(server, routine, () -> {
            c.executionCoordinator().setManualPause(true);
            try {
                driver.tick(owner.id());
                h.assertTrue(
                        c.executionCoordinator().queue().plans().stream()
                                .noneMatch(plan -> plan.goal().startsWith("routine:")),
                        "a paused companion must not accept new work");
            } finally {
                c.executionCoordinator().setManualPause(false);
            }
            driver.tick(owner.id());
        });
        h.assertTrue(
                c.executionCoordinator().queue().plans().stream()
                        .anyMatch(plan -> plan.goal().startsWith("routine:")),
                "resuming dispatches the due routine");
        driver.cancel(c, caller, nameArgs("morning"));
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 900)
    public void anExplicitReportTellsTheOwnerOnce(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        MinecraftServer server = h.getLevel().getServer();
        ServerRuntime runtime = GameTestSupport.runtime(server);
        var owner = GameTestSupport.onlinePlayer(h, "routine-report", 3, 2, 3, true);
        CompanionEntity c = companion(h, owner.id());
        var driver = runtime.sessions().routines();
        Caller caller = caller(owner.id());
        h.setBlock(8, 2, 8, Blocks.OAK_LOG);
        ToolResult set = driver.set(c, caller, reported("morning", mineAt(h.absolutePos(new BlockPos(8, 2, 8)))));
        h.assertFalse(set.error(), set.content());
        Routine routine = driver.state(owner.id()).orElseThrow();
        h.assertTrue(routine.report(), "the choice is saved");
        List<String> prompts = scriptOwner(h, owner, "The morning routine finished.");

        h.succeedWhen(() -> {
            withClockAt(server, routine, () -> driver.tick(owner.id()));
            Routine now = driver.state(owner.id()).orElseThrow();
            h.assertValueEqual(now.lastOutcome(), Outcome.SUCCEEDED, "still running: " + now.lastOutcome());
            h.assertValueEqual(
                    countPrompt(prompts, "routine \"morning\" finished its run"), 1L, "one live report turn");
            owner.channel().flushOutbound();
            List<Component> messages = owner.drainSystemMessages();
            h.assertFalse(
                    messages.stream().anyMatch(message -> hasKey(message, "friendai.routine.done")),
                    "no canned routine.done line is posted: " + messages);
            h.assertValueEqual(
                    messages.stream()
                            .filter(message -> message.getString().contains("The morning routine finished."))
                            .count(),
                    1L,
                    "an explicitly requested report is delivered once by the model: " + messages);
            driver.cancel(c, caller, nameArgs("morning"));
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1_200)
    public void aRepeatedFailureIsReportedOnce(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        MinecraftServer server = h.getLevel().getServer();
        ServerRuntime runtime = GameTestSupport.runtime(server);
        var owner = GameTestSupport.onlinePlayer(h, "routine-failing", 3, 2, 3, true);
        CompanionEntity c = companion(h, owner.id());
        var driver = runtime.sessions().routines();
        Caller caller = caller(owner.id());
        // Bedrock has no recipe, so this step fails on its first tick every time.
        ToolResult set = driver.set(
                c,
                caller,
                routine(
                        "doomed",
                        "interval_min",
                        "{\"tool\":\"craft_item\",\"args\":\"{\\\"item\\\":\\\"minecraft:bedrock\\\",\\\"count\\\":1}\"}"));
        h.assertFalse(set.error(), set.content());
        Routine routine = driver.state(owner.id()).orElseThrow();
        List<String> prompts = scriptOwner(h, owner, "The doomed routine could not finish.");
        withClockAt(server, routine, () -> driver.tick(owner.id()));

        // GameTest succeeds as soon as the body returns without throwing, so the two occurrences are chained
        // through runAfterDelay instead of a state machine inside one succeedWhen.
        h.runAfterDelay(400, () -> {
            Routine firstOccurrence = driver.state(owner.id()).orElseThrow();
            h.assertValueEqual(
                    firstOccurrence.lastOutcome(),
                    Outcome.FAILED,
                    "the first occurrence fails: " + firstOccurrence.lastSummary());
            h.assertValueEqual(countPrompt(prompts, "routine \"doomed\" could not finish"), 1L, "one failure turn");
            List<Component> firstMessages = owner.drainSystemMessages();
            h.assertFalse(
                    firstMessages.stream().anyMatch(message -> hasKey(message, "friendai.routine.failed")),
                    "no canned routine.failed line is posted: " + firstMessages);
            h.assertValueEqual(
                    firstMessages.stream()
                            .filter(message -> message.getString().contains("The doomed routine could not finish."))
                            .count(),
                    1L,
                    "the model-authored failure report is delivered once");
            withNextOccurrence(server, firstOccurrence, () -> driver.tick(owner.id()));
            h.runAfterDelay(400, () -> {
                Routine secondOccurrence = driver.state(owner.id()).orElseThrow();
                h.assertValueEqual(
                        secondOccurrence.lastOutcome(),
                        Outcome.FAILED,
                        "the second occurrence fails too: " + secondOccurrence.lastSummary());
                h.assertValueEqual(
                        countPrompt(prompts, "routine \"doomed\" could not finish"),
                        1L,
                        "the same unresolved blocker does not start another report turn");
                List<Component> secondMessages = owner.drainSystemMessages();
                h.assertTrue(secondMessages.isEmpty(), "no repeated report line: " + secondMessages);
                driver.cancel(c, caller, nameArgs("doomed"));
                h.succeed();
            });
        });
    }

    private static JsonObject reported(String name, String... steps) {
        JsonObject args = routine(name, "interval_min", steps);
        args.addProperty("report", true);
        return args;
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void aCancelledRoutineDispatchesNothing(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        MinecraftServer server = h.getLevel().getServer();
        ServerRuntime runtime = GameTestSupport.runtime(server);
        var owner = GameTestSupport.onlinePlayer(h, "routine-cancel", 3, 2, 3, true);
        CompanionEntity c = companion(h, owner.id());
        var driver = runtime.sessions().routines();
        Caller caller = caller(owner.id());
        h.setBlock(8, 2, 8, Blocks.OAK_LOG);
        BlockPos log = h.absolutePos(new BlockPos(8, 2, 8));
        ToolResult set = driver.set(c, caller, routine("morning", "interval_min", mineAt(log)));
        h.assertFalse(set.error(), set.content());
        Routine routine = driver.state(owner.id()).orElseThrow();
        withClockAt(server, routine, () -> driver.tick(owner.id()));
        long planId = driver.state(owner.id()).orElseThrow().lastPlanId();
        h.assertTrue(planId > 0, "the routine queued its plan");

        ToolResult cancelled = driver.cancel(c, caller, nameArgs("morning"));
        h.assertFalse(cancelled.error(), cancelled.content());
        h.assertTrue(driver.state(owner.id()).isEmpty(), "the routine is gone");
        h.assertTrue(
                c.executionCoordinator().queue().plan(planId).isEmpty()
                        || c.executionCoordinator().queue().planStatus(planId) != PlanStatus.ACTIVE,
                "the routine plan is no longer active");
        driver.tick(owner.id());
        h.assertTrue(
                c.executionCoordinator().queue().plans().stream()
                        .noneMatch(plan -> plan.goal().startsWith("routine:")),
                "a cancelled routine does not dispatch again");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400, environment = "friendai-gametest:config")
    public void disabledAutonomyPausesDispatchOnce(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        MinecraftServer server = h.getLevel().getServer();
        ServerRuntime runtime = GameTestSupport.runtime(server);
        var owner = GameTestSupport.onlinePlayer(h, "routine-disabled", 3, 2, 3, true);
        CompanionEntity c = companion(h, owner.id());
        var driver = runtime.sessions().routines();
        Caller caller = caller(owner.id());
        h.setBlock(8, 2, 8, Blocks.OAK_LOG);
        ToolResult set =
                driver.set(c, caller, routine("morning", "interval_min", mineAt(h.absolutePos(new BlockPos(8, 2, 8)))));
        h.assertFalse(set.error(), set.content());
        Routine routine = driver.state(owner.id()).orElseThrow();
        List<String> prompts = scriptOwner(h, owner, "The morning routine is paused while autonomy is off.");

        ServerConfig original = runtime.config();
        ServerConfig disabled = new com.google.gson.Gson()
                .fromJson(new com.google.gson.Gson().toJsonTree(original), ServerConfig.class);
        disabled.autonomy.enabled = false;
        try {
            runtime.applyConfig(disabled);
            withClockAt(server, routine, () -> {
                driver.tick(owner.id());
                driver.tick(owner.id());
            });
            h.assertTrue(
                    c.executionCoordinator().queue().plans().stream()
                            .noneMatch(plan -> plan.goal().startsWith("routine:")),
                    "autonomy off must not dispatch");
            h.assertValueEqual(
                    driver.state(owner.id()).orElseThrow().lastOutcome(), Outcome.NONE, "no occurrence started");
            h.assertValueEqual(countPrompt(prompts, "routine \"morning\" is paused"), 1L, "one paused notice turn");
            List<Component> pausedMessages = owner.drainSystemMessages();
            h.assertFalse(
                    pausedMessages.stream().anyMatch(message -> hasKey(message, "friendai.routine.paused")),
                    "no canned routine.paused line is posted: " + pausedMessages);
            // Still disabled: the due window is now open, and only the policy keeps the routine from dispatching.
            driver.tick(owner.id());
            h.assertValueEqual(countPrompt(prompts, "routine \"morning\" is paused"), 1L, "no repeat on another tick");
        } finally {
            runtime.applyConfig(original);
        }
        withClockAt(server, routine, () -> driver.tick(owner.id()));
        h.assertTrue(
                c.executionCoordinator().queue().plans().stream()
                        .anyMatch(plan -> plan.goal().startsWith("routine:")),
                "re-enabling autonomy dispatches the due routine");
        driver.cancel(c, caller, nameArgs("morning"));
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aMissedWindowIsSkippedInsteadOfReplayed(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        MinecraftServer server = h.getLevel().getServer();
        ServerRuntime runtime = GameTestSupport.runtime(server);
        var owner = GameTestSupport.onlinePlayer(h, "routine-missed", 3, 2, 3, true);
        CompanionEntity c = companion(h, owner.id());
        var driver = runtime.sessions().routines();
        h.setBlock(8, 2, 8, Blocks.OAK_LOG);
        ToolResult set = driver.set(
                c,
                caller(owner.id()),
                routine("morning", "interval_min", mineAt(h.absolutePos(new BlockPos(8, 2, 8)))));
        h.assertFalse(set.error(), set.content());
        Routine routine = driver.state(owner.id()).orElseThrow();
        long now = routine.nextDueTick() + 5 * Routine.TICKS_PER_MINUTE + 1;
        withClockAt(server, now, () -> driver.tick(owner.id()));

        Routine skipped = driver.state(owner.id()).orElseThrow();
        h.assertValueEqual(skipped.lastOutcome(), Outcome.SKIPPED, "a missed interval is skipped");
        h.assertTrue(skipped.nextDueTick() > now, "the next occurrence is in the future");
        h.assertTrue(
                c.executionCoordinator().queue().plans().stream()
                        .noneMatch(plan -> plan.goal().startsWith("routine:")),
                "nothing is replayed");
        driver.cancel(c, caller(owner.id()), nameArgs("morning"));
        h.succeed();
    }

    private static CompanionEntity companion(GameTestHelper h, java.util.UUID owner) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(owner);
        CompanionManager.get(h.getLevel().getServer()).register(c);
        return c;
    }

    private static Caller caller(java.util.UUID owner) {
        return new Caller(owner, "", AccessLevel.OWNER);
    }

    /** Sleeping through the night moves the day clock; a morning routine must still fire that morning, once. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void aMorningRoutineFollowsTheDayClockAcrossSleep(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        MinecraftServer server = h.getLevel().getServer();
        ServerRuntime runtime = GameTestSupport.runtime(server);
        var owner = GameTestSupport.onlinePlayer(h, "routine-sleep", 3, 2, 3, true);
        CompanionEntity c = companion(h, owner.id());
        h.setBlock(6, 2, 2, Blocks.OAK_LOG);
        BlockPos log = h.absolutePos(new BlockPos(6, 2, 2));
        var driver = runtime.sessions().routines();
        ToolResult set = driver.set(c, caller(owner.id()), routine("sleepy", "morning", mineAt(log)));
        h.assertFalse(set.error(), set.content());
        Routine created = driver.state(owner.id()).orElseThrow();
        long dueDay = created.nextDueDay();
        h.assertTrue(dueDay > 0, "a phase routine carries the day it is next due: " + created);

        // Sleep: the day clock jumps to the morning while the game clock stays where it was. The shared world clocks
        // are restored afterwards so a sibling test's routine is not skipped by this window.
        adjustClock(server, created.nextDueTick(), dueDay * Routine.DAY_TICKS, () -> {
            driver.tick(owner.id());
            Routine after = driver.state(owner.id()).orElseThrow();
            h.assertValueEqual(after.nextDueDay(), dueDay + 1, "the next occurrence is the following day: " + after);
            h.assertTrue(after.lastOutcome() == Outcome.RUNNING, "the morning occurrence was not dispatched: " + after);
            int plans = c.executionCoordinator().queue().planCount();

            // The same morning is not dispatched twice.
            driver.tick(owner.id());
            h.assertValueEqual(
                    c.executionCoordinator().queue().planCount(), plans, "the same morning fired twice: " + plans);

            // Settling the occurrence keeps the schedule it already moved to at dispatch: tomorrow, not the day after.
            c.executionCoordinator().cancelPlan(after.lastPlanId(), "test settled the occurrence");
            driver.tick(owner.id());
            Routine settled = driver.state(owner.id()).orElseThrow();
            h.assertTrue(
                    settled.lastOutcome() != Outcome.RUNNING, "the cancelled plan settles the occurrence: " + settled);
            h.assertValueEqual(
                    settled.nextDueDay(), dueDay + 1, "settling must not skip the following morning, got " + settled);
        });
        h.succeed();
    }

    /**
     * The crash window: a record that never learned the plan it dispatched, whose plan already finished, settles as
     * that occurrence and counts one run, so a capped routine is never handed an extra one.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 900)
    public void aRecoveredArchivedOccurrenceCountsItsRun(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        MinecraftServer server = h.getLevel().getServer();
        ServerRuntime runtime = GameTestSupport.runtime(server);
        var owner = GameTestSupport.onlinePlayer(h, "routine-archived", 3, 2, 3, true);
        CompanionEntity c = companion(h, owner.id());
        var driver = runtime.sessions().routines();
        Caller caller = caller(owner.id());
        h.setBlock(8, 2, 8, Blocks.OAK_LOG);
        ToolResult set =
                driver.set(c, caller, routine("morning", "morning", mineAt(h.absolutePos(new BlockPos(8, 2, 8)))));
        h.assertFalse(set.error(), set.content());
        Routine routine = driver.state(owner.id()).orElseThrow();
        long dispatchedDay = routine.nextDueDay();
        // One game minute later the same window is still open; at its exact start the day clock reads as yesterday.
        long windowTick = routine.nextDueTick() + Routine.TICKS_PER_MINUTE;
        adjustClock(
                server,
                windowTick,
                dispatchedDay * Routine.DAY_TICKS + Routine.Phase.MORNING.start(),
                () -> driver.tick(owner.id()));
        Routine running = driver.state(owner.id()).orElseThrow();
        long planId = running.lastPlanId();
        h.assertTrue(planId > 0, "the plan was queued");

        h.succeedWhen(() -> {
            // The queued occurrence runs in the world, not on the test's clock; the pass without a park only reads it.
            driver.tick(owner.id());
            Routine now = driver.state(owner.id()).orElseThrow();
            h.assertTrue(now.lastOutcome() != Outcome.RUNNING, "the occurrence is still running: " + now);
            h.assertTrue(
                    c.executionCoordinator().queue().archives().stream().anyMatch(archive -> archive.id() == planId),
                    "the occurrence finished and archived");
            // The crash that lost both the plan id and the settled outcome: the record is back at the day it queued.
            runtime.routines()
                    .save(
                            owner.id(),
                            new Routine(
                                    running.name(),
                                    running.trigger(),
                                    running.steps(),
                                    running.maxRuns(),
                                    0,
                                    true,
                                    running.nextDueTick(),
                                    running.lastStartedTick(),
                                    0,
                                    Outcome.NONE,
                                    "",
                                    dispatchedDay));
            // The recovered record still stands on the day its plan names, so the window is the same one again.
            adjustClock(
                    server,
                    windowTick,
                    dispatchedDay * Routine.DAY_TICKS + Routine.Phase.MORNING.start(),
                    () -> driver.tick(owner.id()));
            Routine recovered = driver.state(owner.id()).orElseThrow();
            h.assertValueEqual(recovered.runs(), 1, "the archived occurrence counts one run: " + recovered);
            h.assertValueEqual(
                    recovered.lastOutcome(), Outcome.SUCCEEDED, "its archived result is recorded: " + recovered);
            driver.cancel(c, caller, nameArgs("morning"));
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 900)
    public void aRunningOccurrenceIsAdoptedAfterThePlanIdIsLost(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        MinecraftServer server = h.getLevel().getServer();
        ServerRuntime runtime = GameTestSupport.runtime(server);
        var owner = GameTestSupport.onlinePlayer(h, "routine-adopt", 3, 2, 3, true);
        CompanionEntity c = companion(h, owner.id());
        var driver = runtime.sessions().routines();
        Caller caller = caller(owner.id());
        h.setBlock(8, 2, 8, Blocks.OAK_LOG);
        ToolResult set =
                driver.set(c, caller, routine("morning", "morning", mineAt(h.absolutePos(new BlockPos(8, 2, 8)))));
        h.assertFalse(set.error(), set.content());
        Routine routine = driver.state(owner.id()).orElseThrow();
        long dispatchedDay = routine.nextDueDay();
        withClockAt(server, routine, () -> driver.tick(owner.id()));
        Routine running = driver.state(owner.id()).orElseThrow();
        h.assertValueEqual(running.lastOutcome(), Outcome.RUNNING, "the occurrence started: " + running);
        h.assertTrue(running.lastPlanId() > 0, "the plan was queued");

        // The crash: the plan is queued, but the routine never recorded which one.
        runtime.routines().save(owner.id(), running.withPlan(0));

        h.succeedWhen(() -> {
            // A RUNNING record stands on the day after the one it dispatched; its own due moment has already passed.
            withClockAt(server, running, () -> driver.tick(owner.id()));
            Routine now = driver.state(owner.id()).orElseThrow();
            h.assertTrue(now.lastOutcome() != Outcome.RUNNING, "the occurrence is still running: " + now);
            h.assertTrue(
                    now.lastOutcome() != Outcome.INTERRUPTED,
                    "the queued occurrence must be adopted, not left as an interruption: " + now);
            h.assertValueEqual(now.runs(), 1, "the adopted occurrence counts one run: " + now);
            h.assertValueEqual(
                    now.nextDueDay(), dispatchedDay + 1, "the schedule stays the day after the occurrence: " + now);
            driver.cancel(c, caller, nameArgs("morning"));
        });
    }

    /** Two named routines keep independent due times, cancelling one leaves the other, and reload keeps both. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void twoNamedRoutinesKeepIndependentSchedulesAndCancelIndependently(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        MinecraftServer server = h.getLevel().getServer();
        ServerRuntime runtime = GameTestSupport.runtime(server);
        var owner = GameTestSupport.onlinePlayer(h, "routine-many", 3, 2, 3, true);
        CompanionEntity c = companion(h, owner.id());
        var driver = runtime.sessions().routines();
        Caller caller = caller(owner.id());
        String wait = "{\"tool\":\"wait\",\"args\":\"{\\\"seconds\\\":1}\"}";
        ToolResult morning = driver.set(c, caller, routine("feed", "morning", wait));
        ToolResult evening = driver.set(c, caller, routine("torches", "evening", wait));
        h.assertFalse(morning.error(), morning.content());
        h.assertFalse(evening.error(), evening.content());
        List<Routine> both = driver.states(owner.id());
        h.assertValueEqual(both.size(), 2, "both named routines are kept");
        Routine feed =
                both.stream().filter(r -> r.name().equals("feed")).findFirst().orElseThrow();
        Routine torches = both.stream()
                .filter(r -> r.name().equals("torches"))
                .findFirst()
                .orElseThrow();
        h.assertTrue(
                feed.nextDueTick() != torches.nextDueTick() || feed.nextDueDay() != torches.nextDueDay(),
                "morning and evening have independent due moments");
        long feedDue = feed.nextDueTick();
        long feedDay = feed.nextDueDay();

        ToolResult cancelled = driver.cancel(c, caller, nameArgs("torches"));
        h.assertFalse(cancelled.error(), cancelled.content());
        List<Routine> left = driver.states(owner.id());
        h.assertValueEqual(left.size(), 1, "one cancelled routine leaves the other");
        h.assertValueEqual(left.getFirst().name(), "feed", "the other routine stays");
        h.assertValueEqual(left.getFirst().nextDueTick(), feedDue, "the remaining due tick is untouched");
        h.assertValueEqual(left.getFirst().nextDueDay(), feedDay, "the remaining due day is untouched");
        runtime.routines().flushAll();
        Path dir = server.getWorldPath(LevelResource.ROOT).resolve("friendai").resolve("routines");
        h.succeedWhen(() -> {
            if (runtime.routines().status(owner.id()).dirty()) return;
            try (var writer = new OwnerStoreWriter();
                    var reopened = new RoutineStore(dir, writer)) {
                List<Routine> loaded = reopened.all(owner.id());
                h.assertValueEqual(loaded.size(), 1, "reload keeps the remaining routine only");
                h.assertValueEqual(loaded.getFirst().name(), "feed", "the surviving routine reloads");
                h.assertValueEqual(loaded.getFirst().nextDueTick(), feedDue, "the due tick survives reload");
                h.assertValueEqual(loaded.getFirst().nextDueDay(), feedDay, "the due day survives reload");
            }
            driver.cancel(c, caller, nameArgs("feed"));
        });
    }

    /** Simultaneous due routines wait for a busy companion in stable order and never duplicate a plan. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void simultaneousDueRoutinesWaitForTheBusyCompanionWithoutDuplicates(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        MinecraftServer server = h.getLevel().getServer();
        ServerRuntime runtime = GameTestSupport.runtime(server);
        var owner = GameTestSupport.onlinePlayer(h, "routine-compete", 3, 2, 3, true);
        CompanionEntity c = companion(h, owner.id());
        var driver = runtime.sessions().routines();
        Caller caller = caller(owner.id());
        String wait = "{\"tool\":\"wait\",\"args\":\"{\\\"seconds\\\":1}\"}";
        h.assertFalse(
                driver.set(c, caller, routine("first", "interval_min", wait)).error(), "first set");
        h.assertFalse(
                driver.set(c, caller, routine("second", "interval_min", wait)).error(), "second set");
        List<Routine> both = driver.states(owner.id());
        long tick = both.stream().mapToLong(Routine::nextDueTick).max().orElseThrow();
        withClockAt(server, tick, () -> driver.tick(owner.id()));
        List<String> goals = c.executionCoordinator().queue().plans().stream()
                .map(plan -> plan.goal())
                .filter(goal -> goal.startsWith("routine:"))
                .toList();
        h.assertValueEqual(goals.size(), 1, "only the first due routine starts on the busy companion: " + goals);
        h.assertTrue(goals.getFirst().startsWith("routine:first#"), goals.toString());
        // A repeated tick while that occurrence runs does not duplicate it or start the blocked sibling.
        withClockAt(server, tick, () -> driver.tick(owner.id()));
        h.assertValueEqual(
                c.executionCoordinator().queue().plans().stream()
                        .filter(plan -> plan.goal().startsWith("routine:"))
                        .count(),
                1L,
                "no duplicate routine plan");
        driver.cancel(c, caller, nameArgs("first"));
        withClockAt(server, tick, () -> driver.tick(owner.id()));
        h.assertTrue(
                c.executionCoordinator().queue().plans().stream()
                        .anyMatch(plan -> plan.goal().startsWith("routine:second#")),
                "the second due routine runs once the companion is free");
        driver.cancel(c, caller, nameArgs("second"));
        h.succeed();
    }

    private static String mineAt(BlockPos pos) {
        return "{\"tool\":\"mine_block_at\",\"args\":\"{\\\"x\\\":" + pos.getX()
                + ",\\\"y\\\":" + pos.getY() + ",\\\"z\\\":" + pos.getZ()
                + ",\\\"vein\\\":false}\"}";
    }

    private static JsonObject nameArgs(String name) {
        JsonObject args = new JsonObject();
        args.addProperty("name", name);
        return args;
    }

    /** @param trigger "morning" or "interval_min" */
    private static JsonObject routine(String name, String trigger, String... steps) {
        JsonObject args = new JsonObject();
        args.addProperty("name", name);
        if ("interval_min".equals(trigger)) {
            args.addProperty("interval_min", 5);
        } else {
            args.addProperty("phase", trigger);
        }
        JsonArray rows = new JsonArray();
        for (String step : steps) {
            rows.add(JsonParser.parseString(step));
        }
        args.add("steps", rows);
        return args;
    }

    /** The game clock only: sleep and `/time set` do not move it the way the day clock moves. */
    private static void setGameTime(MinecraftServer server, long ticks) {
        ServerLevel level = server.overworld();
        ((ServerLevelData) level.getLevelData()).setGameTime(ticks);
    }

    /**
     * Runs {@code work} with both clocks on the routine's next due moment and puts them back afterwards.
     *
     * <p>The server clocks are shared by every test in the world, and the server's own once-a-second routine pass
     * reads them for every owner: a clock left parked fires the other tests' routines too, and one parked inside
     * another routine's window skips or replays its occurrence.
     */
    private static void withClockAt(MinecraftServer server, Routine routine, Runnable work) {
        adjustClock(server, routine.nextDueTick(), dayTickOf(routine), work);
    }

    /** Runs {@code work} with both clocks at {@code tick}, and restores them afterwards. */
    private static void withClockAt(MinecraftServer server, long tick, Runnable work) {
        adjustClock(server, tick, tick, work);
    }

    private static void adjustClock(MinecraftServer server, long tick, long dayTick, Runnable work) {
        ServerLevel level = server.overworld();
        long gameTime = level.getGameTime();
        long dayTime = level.getDefaultClockTime();
        try {
            setGameTime(server, tick);
            setDayTime(server, dayTick);
            work.run();
        } finally {
            setGameTime(server, gameTime);
            setDayTime(server, dayTime);
        }
    }

    /**
     * The same window, opened on a fresh tick: a previous occurrence already started at the due tick itself, and an
     * interval routine is due again only once the clock has moved past it.
     */
    private static void withNextOccurrence(MinecraftServer server, Routine routine, Runnable work) {
        long tick = routine.nextDueTick() + 1;
        adjustClock(server, tick, dayTickOf(routine, tick), work);
    }

    private static long dayTickOf(Routine routine) {
        return dayTickOf(routine, routine.nextDueTick());
    }

    private static long dayTickOf(Routine routine, long tick) {
        return routine.trigger() instanceof Routine.PhaseTrigger phase
                ? routine.nextDueDay() * Routine.DAY_TICKS + phase.phase().start()
                : tick;
    }

    /** The day clock; it can jump while the game clock does not. */
    private static void setDayTime(MinecraftServer server, long ticks) {
        ServerLevel level = server.overworld();
        level.dimensionType()
                .defaultClock()
                .ifPresent(clock -> server.clockManager().setTotalTicks(clock, ticks));
    }

    /** A gateway that records the prompts and answers every live turn with one model-authored line. */
    private static List<String> scriptOwner(GameTestHelper h, GameTestSupport.OnlinePlayer owner, String reply) {
        List<String> prompts = Collections.synchronizedList(new ArrayList<>());
        GameTestSupport.runtime(h.getLevel().getServer())
                .sessions()
                .setGatewayOverride(owner.id(), (system, messages, tools) -> {
                    prompts.add(messages.isEmpty() ? "" : messages.getLast().text());
                    return CompletableFuture.completedFuture(
                            new LlmResponse(reply, List.of(), StopReason.END, new Usage(0, 0)));
                });
        return prompts;
    }

    private static long countPrompt(List<String> prompts, String words) {
        synchronized (prompts) {
            return prompts.stream().filter(text -> text.contains(words)).count();
        }
    }

    private static long countReplies(GameTestSupport.OnlinePlayer owner, String text) {
        return owner.drainSystemMessages().stream()
                .filter(message -> message.getString().contains(text))
                .count();
    }

    private static long countReports(GameTestSupport.OnlinePlayer owner) {
        return countKeys(owner, "friendai.routine.done");
    }

    private static long countKeys(GameTestSupport.OnlinePlayer owner, String key) {
        return owner.drainSystemMessages().stream()
                .filter(message -> hasKey(message, key))
                .count();
    }

    private static boolean hasKey(Component component, String key) {
        if (component.getContents() instanceof TranslatableContents translated
                && translated.getKey().equals(key)) {
            return true;
        }
        return component.getSiblings().stream().anyMatch(sibling -> hasKey(sibling, key));
    }
}
