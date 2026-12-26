package dev.friendai.test;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.friendai.agent.coordination.TeamAssignment;
import dev.friendai.agent.goal.Criterion;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.agent.turn.LlmGateway;
import dev.friendai.entity.CompanionControlResult;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.execution.queue.FailurePolicy;
import dev.friendai.execution.queue.Guard;
import dev.friendai.execution.queue.GuardAction;
import dev.friendai.execution.queue.QueueSave;
import dev.friendai.execution.queue.QueuedStep;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.farming.minecraft.task.FarmTask;
import dev.friendai.features.interaction.minecraft.task.WaitTask;
import dev.friendai.features.inventory.DeliveredLedger;
import dev.friendai.features.mining.minecraft.task.MineBlockAtTask;
import dev.friendai.features.mining.minecraft.task.MineBlocksTask;
import dev.friendai.features.navigation.minecraft.task.FollowTask;
import dev.friendai.features.navigation.minecraft.task.GoToTask;
import dev.friendai.features.navigation.minecraft.task.StayTask;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.server.agent.chat.ChatRouter;
import dev.friendai.server.net.AuthenticatedRequestContext;
import dev.friendai.server.net.VoiceTranscriptHandler;
import dev.friendai.server.runtime.ServerRuntime;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.testutil.RecordingSpeaker;
import dev.friendai.world.block.BlockMatcher;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.phys.Vec3;

/**
 * Two companions of one owner must be two agents: a line, a reply, an exact order, a trust change or a restored job
 * belongs to the body that owns it, and a sibling neither hears it nor loses its own work to it.
 */
public class CompanionSiblingTests {

    /** Answers with one fixed text and records each request. */
    private static final class Script implements LlmGateway {
        final List<List<Message>> requests = Collections.synchronizedList(new ArrayList<>());
        final List<List<String>> offeredTools = Collections.synchronizedList(new ArrayList<>());
        final String reply;

        Script(String reply) {
            this.reply = reply;
        }

        @Override
        public CompletableFuture<LlmResponse> complete(String system, List<Message> messages, List<ToolSpec> tools) {
            requests.add(new ArrayList<>(messages));
            offeredTools.add(tools.stream().map(ToolSpec::name).toList());
            return CompletableFuture.completedFuture(
                    new LlmResponse(reply, List.of(), StopReason.END, new Usage(0, 0)));
        }
    }

    /** A gateway whose answer stays pending until the test completes it. */
    private static final class Deferred implements LlmGateway {
        final List<List<Message>> requests = Collections.synchronizedList(new ArrayList<>());
        final List<List<String>> offeredTools = Collections.synchronizedList(new ArrayList<>());
        private final CompletableFuture<LlmResponse> response = new CompletableFuture<>();

        @Override
        public CompletableFuture<LlmResponse> complete(String system, List<Message> messages, List<ToolSpec> tools) {
            requests.add(new ArrayList<>(messages));
            offeredTools.add(tools.stream().map(ToolSpec::name).toList());
            return response;
        }

        void complete(String text) {
            response.complete(new LlmResponse(text, List.of(), StopReason.END, new Usage(0, 0)));
        }
    }

    /** One owner's two bodies, with the identity each session is keyed by. */
    /** One owner's two bodies, with the identity each session is keyed by and the player whose chat is read back. */
    private record Pair(ServerPlayer owner, CompanionEntity first, CompanionEntity second) {
        CompanionId firstId() {
            return first.companionId().orElseThrow();
        }

        CompanionId secondId() {
            return second.companionId().orElseThrow();
        }
    }

    /** One scripted model and one recording speaker per body, created before either brain exists. */
    private record Voices(Script script, RecordingSpeaker firstHeard, RecordingSpeaker secondHeard) {}

    /** Two companions of one owner, plus the owner's own connection so a test can read the chat back. */
    private record Crew(Pair pair, GameTestSupport.OnlinePlayer owner) {
        ServerPlayer player() {
            return pair.owner();
        }
    }

    /** Two companions of one owner, standing on a floor at {@code floor}. */
    private static Pair twoCompanions(GameTestHelper h, int floor) {
        return twoCompanionCrew(h, floor).pair();
    }

    private static Crew twoCompanionCrew(GameTestHelper h, int floor) {
        GameTestSupport.platformAt(h, floor, 16);
        GameTestSupport.OnlinePlayer owner = GameTestSupport.onlinePlayer(h, "sibling-owner", 2, floor + 1, 2, true);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity first = manager.summon(owner.player());
        // A default summon carries the configured crew name, which addresses the crew by proximity rather than one
        // body. These tests address a single sibling, so the fixture gives each body a roster name of its own. The
        // suffix is per fixture: these tests run in parallel in one world, and two same-named bodies in earshot would
        // make every named line ambiguous and reach nobody.
        String tag = owner.id().toString().substring(0, 8);
        String firstName = "Ash-" + tag;
        String secondName = "Briar-" + tag;
        h.assertTrue(
                manager.rename(owner.id(), first.companionId().orElseThrow(), firstName)
                        instanceof CompanionControlResult.Ok,
                "the first body takes a name of its own");
        var second = manager.create(owner.player(), null);
        h.assertTrue(
                second.created(),
                "the second companion must be admitted: " + second.reason().orElse("ok"));
        CompanionEntity secondBody = second.body().orElseThrow();
        h.assertTrue(
                manager.rename(owner.id(), secondBody.companionId().orElseThrow(), secondName)
                        instanceof CompanionControlResult.Ok,
                "the second body takes a name of its own");
        h.assertValueEqual(first.getName().getString(), firstName, "the first body wears its roster name");
        h.assertValueEqual(secondBody.getName().getString(), secondName, "the second body wears its roster name");
        h.assertValueEqual(secondBody.ownerUuid(), owner.id(), "the sibling belongs to the same owner");
        h.assertTrue(first != secondBody, "the two companions are distinct bodies");
        return new Crew(new Pair(owner.player(), first, secondBody), owner);
    }

    private static ServerRuntime runtime(GameTestHelper h) {
        return GameTestSupport.runtime(h.getLevel().getServer());
    }

    /** Gives both bodies one shared scripted model and a recording speaker each, before either brain exists. */
    private static Voices arm(GameTestHelper h, Pair pair, String reply) {
        Script script = new Script(reply);
        RecordingSpeaker firstHeard = new RecordingSpeaker();
        RecordingSpeaker secondHeard = new RecordingSpeaker();
        var sessions = runtime(h).sessions();
        sessions.setGatewayOverride(pair.firstId(), script);
        sessions.setSpeakerWrapper(pair.firstId(), real -> firstHeard);
        sessions.setGatewayOverride(pair.secondId(), script);
        sessions.setSpeakerWrapper(pair.secondId(), real -> secondHeard);
        return new Voices(script, firstHeard, secondHeard);
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void aReplyFromOneSiblingIsNeverSpokenByTheOther(GameTestHelper h) {
        Pair pair = twoCompanions(h, 30);
        Script firstScript = new Script("first says yes");
        Script secondScript = new Script("second says yes");
        RecordingSpeaker firstHeard = new RecordingSpeaker();
        RecordingSpeaker secondHeard = new RecordingSpeaker();
        var sessions = runtime(h).sessions();
        sessions.setGatewayOverride(pair.firstId(), firstScript);
        sessions.setGatewayOverride(pair.secondId(), secondScript);
        sessions.setSpeakerWrapper(pair.firstId(), real -> firstHeard);
        sessions.setSpeakerWrapper(pair.secondId(), real -> secondHeard);

        ChatRouter.onChat(runtime(h), pair.owner(), pair.first().getName().getString() + " report");
        ChatRouter.onChat(runtime(h), pair.owner(), pair.second().getName().getString() + " report");

        h.succeedWhen(() -> {
            h.assertTrue(!firstScript.requests.isEmpty(), "the first companion never received its line");
            h.assertTrue(!secondScript.requests.isEmpty(), "the second companion never received its line");
            h.assertTrue(
                    firstHeard.said.contains("first says yes"), "the first reply was not spoken by the first body");
            h.assertTrue(
                    secondHeard.said.contains("second says yes"), "the second reply was not spoken by the second body");
            h.assertTrue(!firstHeard.said.contains("second says yes"), "a sibling's reply crossed into the first body");
            h.assertTrue(
                    !secondHeard.said.contains("first says yes"), "a sibling's reply crossed into the second body");
        });
    }

    /** A direct task that fails on its first tick and reports why. */
    private static final class FailingTask implements Task {
        @Override
        public String type() {
            return "test_fail";
        }

        @Override
        public void start(TaskContext context) {}

        @Override
        public TaskStatus tick(TaskContext context) {
            return TaskStatus.FAILED;
        }

        @Override
        public void stop(TaskContext context) {}

        @Override
        public String describe() {
            return "failing on purpose";
        }

        @Override
        public String resultSummary() {
            return "boom";
        }
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void aFailedTaskOnOneSiblingNeverWakesTheOtherBrain(GameTestHelper h) {
        Pair pair = twoCompanions(h, 50);
        Script firstScript = new Script("first");
        Script secondScript = new Script("second");
        var sessions = runtime(h).sessions();
        sessions.setGatewayOverride(pair.firstId(), firstScript);
        sessions.setGatewayOverride(pair.secondId(), secondScript);
        sessions.setSpeakerWrapper(pair.firstId(), real -> new RecordingSpeaker());
        sessions.setSpeakerWrapper(pair.secondId(), real -> new RecordingSpeaker());
        h.assertTrue(sessions.entryForId(pair.firstId()).isPresent(), "the primary brain attaches");
        h.assertTrue(sessions.entryForId(pair.secondId()).isPresent(), "the sibling brain attaches");

        long job = enqueueTrusted(pair.second(), pair.owner().getUUID(), new FailingTask());
        h.assertTrue(running(pair.second(), job), "the sibling's task starts");
        h.succeedWhen(() -> {
            pair.second().executionCoordinator().tick();
            h.assertTrue(!secondScript.requests.isEmpty(), "the sibling's own brain never heard its failed task");
            h.assertTrue(firstScript.requests.isEmpty(), "the primary body answered a sibling's failed task");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 120)
    public void queueAddRefusesAGoalWhoseCriteriaAreAlreadyProven(GameTestHelper h) {
        Pair pair = twoCompanions(h, 52);
        ServerPlayer owner = pair.owner();
        var sessions = runtime(h).sessions();
        sessions.entryForId(pair.firstId());
        long now = h.getLevel().getGameTime();
        var board = runtime(h).goals().board(owner.getUUID());
        var set = board.set(
                "Bring logs",
                List.of(new Criterion(
                        "hand over 2 logs", Optional.of(new Guard.HandedOver("minecraft:oak_log", 2, now)))),
                false,
                now);
        h.assertTrue(set.ok(), "the goal is recorded: " + set.error());
        pair.first().recordDelivery(new DeliveredLedger.Entry("minecraft:oak_log", 2, now, UUID.randomUUID(), 0));

        JsonObject args = new JsonObject();
        args.addProperty("goal", "Bring logs");
        args.addProperty("goal_id", set.value().id());
        JsonArray steps = new JsonArray();
        JsonObject step = new JsonObject();
        step.addProperty("tool", "wait");
        step.addProperty("args", "{\"seconds\":1}");
        steps.add(step);
        args.add("steps", steps);
        var result = GameTestToolRegistry.create(pair.first(), () -> 16)
                .bind(pair.first())
                .execute(
                        new ToolCall("test", "queue_add", args, args.toString(), null),
                        new Caller(owner.getUUID(), owner.getName().getString(), AccessLevel.OWNER));

        h.assertTrue(result.error(), "a plan for an already-proven goal must be refused: " + result.content());
        h.assertTrue(result.content().contains("already complete"), result.content());
        h.assertTrue(pair.first().executionCoordinator().queue().plans().isEmpty(), "no plan was queued");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 120)
    public void aSiblingCannotQueueASecondPlanForTheOwnersGoal(GameTestHelper h) {
        Pair pair = twoCompanions(h, 56);
        ServerPlayer owner = pair.owner();
        var sessions = runtime(h).sessions();
        sessions.entryForId(pair.firstId());
        sessions.entryForId(pair.secondId());
        long now = h.getLevel().getGameTime();
        var board = runtime(h).goals().board(owner.getUUID());
        var set = board.set(
                "Bring logs",
                List.of(new Criterion(
                        "hand over 2 logs", Optional.of(new Guard.HandedOver("minecraft:oak_log", 2, now)))),
                false,
                now);
        h.assertTrue(set.ok(), "the goal is recorded: " + set.error());
        long goalId = set.value().id();

        ToolResult first = queueAddForGoal(pair.first(), owner, goalId, "Bring logs");
        h.assertFalse(first.error(), "the first body queues the goal's plan: " + first.content());
        var linked = board.find(goalId).orElseThrow();
        h.assertTrue(linked.planId() > 0, "the goal is linked to the queued plan");
        h.assertTrue(pair.firstId().equals(linked.planOwner()), "the link names the body whose queue holds the plan");

        ToolResult second = queueAddForGoal(pair.second(), owner, goalId, "Bring logs");
        h.assertTrue(second.error(), "the sibling must not queue a second plan: " + second.content());
        h.assertTrue(second.content().contains("already has a plan"), second.content());
        h.assertTrue(pair.second().executionCoordinator().queue().plans().isEmpty(), "the sibling queued nothing");
        h.assertTrue(
                pair.firstId().equals(board.find(goalId).orElseThrow().planOwner()),
                "the sibling's refusal leaves the first body's link intact");
        h.succeed();
    }

    /** Queues a one-step plan under an existing goal through the real tool path. */
    private static ToolResult queueAddForGoal(CompanionEntity body, ServerPlayer owner, long goalId, String goalText) {
        JsonObject args = new JsonObject();
        args.addProperty("goal", goalText);
        args.addProperty("goal_id", goalId);
        JsonArray steps = new JsonArray();
        JsonObject step = new JsonObject();
        step.addProperty("tool", "wait");
        step.addProperty("args", "{\"seconds\":1}");
        steps.add(step);
        args.add("steps", steps);
        return GameTestToolRegistry.create(body, () -> 16)
                .bind(body)
                .execute(
                        new ToolCall("test", "queue_add", args, args.toString(), null),
                        new Caller(owner.getUUID(), owner.getName().getString(), AccessLevel.OWNER));
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 240)
    public void anAmbiguousNameAsksInsteadOfChoosingOne(GameTestHelper h) {
        int floor = 40;
        GameTestSupport.platformAt(h, floor, 16);
        ServerPlayer speaker = GameTestSupport.onlinePlayer(h, "ambiguous-speaker", 2, floor + 1, 2, true)
                .player();
        ServerPlayer neighbour = GameTestSupport.onlinePlayer(h, "ambiguous-neighbour", 3, floor + 1, 3, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity own = manager.summon(speaker);
        h.assertTrue(
                manager.rename(speaker.getUUID(), own.companionId().orElseThrow(), "Ada")
                        instanceof CompanionControlResult.Ok,
                "the first companion takes the shared name");
        var other = manager.create(neighbour, "Ada");
        h.assertTrue(
                other.created(),
                "a second owner may use the same name: " + other.reason().orElse("ok"));
        Script ownScript = new Script("own");
        Script otherScript = new Script("other");
        RecordingSpeaker ownHeard = new RecordingSpeaker();
        var sessions = runtime(h).sessions();
        sessions.setGatewayOverride(own.companionId().orElseThrow(), ownScript);
        sessions.setSpeakerWrapper(own.companionId().orElseThrow(), real -> ownHeard);
        sessions.setGatewayOverride(other.body().orElseThrow().companionId().orElseThrow(), otherScript);
        sessions.setSpeakerWrapper(
                other.body().orElseThrow().companionId().orElseThrow(), real -> new RecordingSpeaker());

        ChatRouter.onChat(runtime(h), speaker, "Ada report");

        h.runAfterDelay(5, () -> {
            h.assertTrue(ownScript.requests.isEmpty(), "an ambiguous address reached the speaker's namesake");
            h.assertTrue(otherScript.requests.isEmpty(), "an ambiguous address reached the other owner's namesake");
            h.succeed();
        });
    }

    /**
     * The configured name is a crew address even when bodies literally bear it. Every default summon takes the
     * owner's configured name, so two owners on one server necessarily have companions with the same tag; if that
     * name counted as an explicit address, "Friendai, hi" would be ambiguous for everyone and no default-named
     * companion could ever be spoken to. Each speaker must reach their own body, and nobody else's.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void theConfiguredNameReachesTheSpeakersOwnCrewDespiteTheSharedTag(GameTestHelper h) {
        int floor = 42;
        GameTestSupport.platformAt(h, floor, 16);
        ServerPlayer speaker = GameTestSupport.onlinePlayer(h, "crew-name-speaker", 2, floor + 1, 2, true)
                .player();
        ServerPlayer neighbour = GameTestSupport.onlinePlayer(h, "crew-name-neighbour", 5, floor + 1, 5, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity own = manager.summon(speaker);
        CompanionEntity other = manager.summon(neighbour);
        String configured = runtime(h).companionName(speaker.getUUID());
        h.assertValueEqual(own.getName().getString(), configured, "a default summon takes the configured name");
        h.assertValueEqual(other.getName().getString(), configured, "the other owner's default summon shares that tag");
        Script ownScript = new Script("own");
        Script otherScript = new Script("other");
        RecordingSpeaker ownHeard = new RecordingSpeaker();
        var sessions = runtime(h).sessions();
        sessions.setGatewayOverride(own.companionId().orElseThrow(), ownScript);
        sessions.setSpeakerWrapper(own.companionId().orElseThrow(), real -> ownHeard);
        sessions.setGatewayOverride(other.companionId().orElseThrow(), otherScript);
        sessions.setSpeakerWrapper(other.companionId().orElseThrow(), real -> new RecordingSpeaker());
        String order = "tell me what you see";

        ChatRouter.onChat(runtime(h), speaker, configured + ", " + order);

        h.succeedWhen(() -> {
            h.assertValueEqual(carrying(ownScript.requests, order), 1L, "the speaker's own body hears the line once");
            h.assertValueEqual(
                    carrying(otherScript.requests, order), 0L, "the name must never reach another owner's body");
            h.assertTrue(!ownHeard.said.isEmpty(), "the addressed body answers instead of being dropped as ambiguous");
        });
    }

    /**
     * A crew name that nobody can hear still explains itself to its owner. Routing a configured name by proximity
     * must not turn a companion standing out of earshot into silence: the owner learns the line was too far, exactly
     * as a typed line to a companion's own name already says. A crew address with nobody in earshot falls through to
     * the guest rule, so the private config batch keeps a nearby body of a test running beside this one from hearing it.
     */
    @GameTest(
            environment = "friendai-gametest:crew_config_far_line",
            structure = GameTestArenas.ARENA_LONG_128,
            maxTicks = 120)
    public void aCrewNameWithNobodyInEarshotSaysSo(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        // A short hearing radius in this test's own config batch stands the body well outside it.
        var config = runtime(h).config();
        config.chat.hearingRadius = 4;
        runtime(h).applyConfig(config);
        GameTestSupport.keepLoaded(h, -8, -8, 112, 8);
        // A floor out where the body stands, so it is loaded and alive rather than falling into the void.
        for (int x = 100; x <= 104; x++) {
            for (int z = 0; z <= 4; z++) h.setBlock(x, 1, z, Blocks.STONE);
        }
        GameTestSupport.OnlinePlayer owned = GameTestSupport.onlinePlayer(h, "crew-far-owner", 2, 2, 2, true);
        ServerPlayer owner = owned.player();
        CompanionEntity body = CompanionManager.get(h.getLevel().getServer()).summon(owner);
        Vec3 far = h.absoluteVec(new Vec3(102.5, 2, 2.5));
        body.snapTo(far.x, far.y, far.z, 0, 0);
        String configured = runtime(h).companionName(owner.getUUID());
        h.runAfterDelay(2, () -> {
            h.assertTrue(
                    body.position().distanceTo(owner.position()) > runtime(h).config().chat.hearingRadius,
                    "the body must stand outside the hearing radius for this test to mean anything");
            ChatRouter.onChat(runtime(h), owner, configured + ", hello");
            h.succeedWhen(() -> h.assertTrue(
                    owned.drainSystemMessages().stream()
                            .anyMatch(message -> hasKey(message, "friendai.companion.too_far")),
                    "the owner learns their companion could not hear the line"));
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void aDelayedReplyCannotReachASiblingAfterReplacement(GameTestHelper h) {
        Pair pair = twoCompanions(h, 50);
        Deferred firstGateway = new Deferred();
        RecordingSpeaker firstHeard = new RecordingSpeaker();
        Script secondScript = new Script("second fine");
        RecordingSpeaker secondHeard = new RecordingSpeaker();
        var sessions = runtime(h).sessions();
        sessions.setGatewayOverride(pair.firstId(), firstGateway);
        sessions.setSpeakerWrapper(pair.firstId(), real -> firstHeard);
        sessions.setGatewayOverride(pair.secondId(), secondScript);
        sessions.setSpeakerWrapper(pair.secondId(), real -> secondHeard);

        ChatRouter.onChat(runtime(h), pair.owner(), pair.first().getName().getString() + " hello");
        h.runAfterDelay(3, () -> {
            h.assertTrue(sessions.find(pair.firstId()).orElseThrow().isThinking(), "the first turn must be pending");
            // The first body is replaced while its turn is still in flight; its identity survives, its body does not.
            CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
            h.assertTrue(
                    manager.dismissTarget(pair.owner().getUUID(), pair.firstId()) instanceof CompanionControlResult.Ok,
                    "the first body must be dismissed");
            sessions.onCompanionRemoved(pair.owner().getUUID(), pair.firstId());
            firstGateway.complete("late first reply");
            h.runAfterDelay(5, () -> {
                h.assertTrue(
                        firstHeard.said.isEmpty(),
                        "a late reply was spoken after its body was gone: " + firstHeard.said);
                h.assertTrue(!secondHeard.said.contains("late first reply"), "a late reply reached the sibling");
                // The sibling is still alive and still answers on its own identity.
                ChatRouter.onChat(
                        runtime(h), pair.owner(), pair.second().getName().getString() + " hello");
                h.succeedWhen(() -> h.assertTrue(
                        secondHeard.said.contains("second fine"), "the sibling stopped answering after its loss"));
            });
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_64, maxTicks = 300)
    public void aNameThatCannotHearDoesNotFallThroughToTheNearSibling(GameTestHelper h) {
        int floor = 60;
        Pair pair = twoCompanions(h, floor);
        Voices voices = arm(h, pair, "near");
        // The second body stands in its own corner of the arena, farther than the default hearing radius; the first
        // stays beside the owner. Naming the far one must reach nobody.
        GameTestSupport.keepLoaded(h, 0, 0, 62, 62);
        for (int x = 59; x <= 61; x++) {
            for (int z = 59; z <= 61; z++) {
                h.setBlock(new BlockPos(x, floor, z), Blocks.STONE);
                h.setBlock(new BlockPos(x, floor + 1, z), Blocks.AIR);
                h.setBlock(new BlockPos(x, floor + 2, z), Blocks.AIR);
            }
        }
        Vec3 far = h.absoluteVec(new Vec3(60.5, floor + 1, 60.5));
        pair.second().teleportTo(far.x, far.y, far.z);
        Vec3 near = h.absoluteVec(new Vec3(3.5, floor + 1, 3.5));
        pair.first().teleportTo(near.x, near.y, near.z);
        double reach = runtime(h).config().chat.hearingRadius;
        h.assertTrue(
                pair.second().distanceTo(pair.owner()) > reach,
                "the second body must stand outside hearing for this test: "
                        + pair.second().distanceTo(pair.owner()) + " vs " + reach);

        String farName = pair.second().getName().getString();
        ChatRouter.onChat(runtime(h), pair.owner(), farName + " report");

        h.runAfterDelay(5, () -> {
            boolean orderReached = voices.script().requests.stream()
                    .anyMatch(request ->
                            request.stream().anyMatch(message -> message.text().contains("report")));
            h.assertTrue(
                    !orderReached,
                    "a named far companion's line fell through to its sibling: " + voices.script().requests);
            h.assertTrue(
                    voices.firstHeard().said.stream().noneMatch(said -> said.contains("near")),
                    "the sibling answered an order that named another companion");
            h.succeed();
        });
    }

    @GameTest(
            environment = "friendai-gametest:crew_config_nearest_line",
            structure = GameTestArenas.ARENA_16,
            maxTicks = 240)
    public void anUnaddressedLineReachesTheNearestOwnBodyOnly(GameTestHelper h) {
        int floor = 65;
        Pair pair = twoCompanions(h, floor);
        var listening = dev.friendai.infrastructure.config.ServerConfig.defaults();
        listening.chat.listenAll = true;
        listening.chat.hearingRadius = 16;
        runtime(h).applyConfig(listening);
        Voices voices = arm(h, pair, "idle");
        // Both bodies belong to the owner and stand in hearing; the unaddressed line must reach exactly one of them.
        Vec3 near = h.absoluteVec(new Vec3(3.5, floor + 1, 3.5));
        pair.first().teleportTo(near.x, near.y, near.z);
        Vec3 farther = h.absoluteVec(new Vec3(6.5, floor + 1, 6.5));
        pair.second().teleportTo(farther.x, farther.y, farther.z);

        ChatRouter.onChat(runtime(h), pair.owner(), "hello there");

        h.runAfterDelay(5, () -> {
            h.assertValueEqual(voices.script().requests.size(), 1, "an unaddressed line reached two bodies");
            h.assertTrue(runtime(h).sessions().find(pair.firstId()).isPresent(), "the nearer body must have heard it");
            h.succeed();
        });
    }

    @GameTest(
            environment = "friendai-gametest:crew_config_nearest_line",
            structure = GameTestArenas.ARENA_16,
            maxTicks = 240)
    public void anUnaddressedLineReachesTheCompanionTheOwnerLooksAt(GameTestHelper h) {
        int floor = 67;
        Pair pair = twoCompanions(h, floor);
        var listening = dev.friendai.infrastructure.config.ServerConfig.defaults();
        listening.chat.listenAll = true;
        listening.chat.hearingRadius = 16;
        runtime(h).applyConfig(listening);
        Script firstScript = new Script("first");
        Script secondScript = new Script("second");
        RecordingSpeaker firstHeard = new RecordingSpeaker();
        RecordingSpeaker secondHeard = new RecordingSpeaker();
        var sessions = runtime(h).sessions();
        sessions.setGatewayOverride(pair.firstId(), firstScript);
        sessions.setSpeakerWrapper(pair.firstId(), real -> firstHeard);
        sessions.setGatewayOverride(pair.secondId(), secondScript);
        sessions.setSpeakerWrapper(pair.secondId(), real -> secondHeard);

        // The nearer body stands beside the owner; the farther one is straight ahead. Only the crosshair rule can
        // choose the farther body, because the ordinary unaddressed pick takes the nearest own companion.
        Vec3 owner = h.absoluteVec(new Vec3(2.5, floor + 1, 2.5));
        pair.owner().teleportTo(owner.x, owner.y, owner.z);
        Vec3 near = h.absoluteVec(new Vec3(4.5, floor + 1, 2.5));
        pair.first().teleportTo(near.x, near.y, near.z);
        Vec3 far = h.absoluteVec(new Vec3(2.5, floor + 1, 7.5));
        pair.second().teleportTo(far.x, far.y, far.z);
        lookAt(pair.owner(), pair.second());

        ChatRouter.onChat(runtime(h), pair.owner(), "listen to me");

        h.runAfterDelay(5, () -> {
            h.assertValueEqual(carrying(secondScript.requests, "listen to me"), 1L, "the watched body hears the line");
            h.assertValueEqual(
                    carrying(firstScript.requests, "listen to me"), 0L, "the nearer unwatched body stays silent");
            h.assertTrue(secondHeard.said.contains("second"), "the watched body answers: " + secondHeard.said);
            h.succeed();
        });
    }

    /** Points a player's body and view at one entity, so the look ray reaches it on the same tick. */
    private static void lookAt(ServerPlayer player, CompanionEntity target) {
        Vec3 eye = player.getEyePosition();
        Vec3 at = target.getBoundingBox().getCenter();
        double dx = at.x - eye.x;
        double dy = at.y - eye.y;
        double dz = at.z - eye.z;
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90.0F;
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, horizontal));
        player.setYRot(yaw);
        player.setXRot(pitch);
        player.setYHeadRot(yaw);
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 240)
    public void anAddressedOrderReachesTheNamedSiblingOnly(GameTestHelper h) {
        Pair pair = twoCompanions(h, 70);
        Script firstScript = new Script("idle");
        Script secondScript = new Script("idle");
        var sessions = runtime(h).sessions();
        sessions.setGatewayOverride(pair.firstId(), firstScript);
        sessions.setGatewayOverride(pair.secondId(), secondScript);

        ChatRouter.onChat(runtime(h), pair.owner(), pair.second().getName().getString() + " stay");

        h.succeedWhen(() -> {
            h.assertTrue(!secondScript.requests.isEmpty(), "the named sibling never received the line");
            h.assertTrue(firstScript.requests.isEmpty(), "the unnamed sibling received the owner's line");
        });
    }

    /** An owner line to one sibling neither withdraws another's pending free-time choice nor blocks its selection. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void aLineToASiblingKeepsTheOtherCompanionsPendingChoice(GameTestHelper h) {
        int floor = 105;
        Pair pair = twoCompanions(h, floor);
        arm(h, pair, "[silent]");
        var sessions = runtime(h).sessions();
        var driver = sessions.freeTime();
        var held = new CompletableFuture<dev.friendai.agent.plan.PlanProposal>();
        sessions.setPlannerOverride(pair.owner().getUUID(), input -> held);
        long start = System.currentTimeMillis() + 60_000;
        driver.start(pair.first(), dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        dev.friendai.server.agent.FreeTimeTickTestAccess.tick(driver, pair.first(), start);
        h.assertTrue(driver.state(pair.owner().getUUID()).awaitingChoice(), "the first companion awaits a choice");

        // The owner talks to the sibling, not to the companion holding the pending choice.
        sessions.post(
                pair.owner().getUUID(),
                pair.secondId(),
                new BrainEvent.PlayerSaid(
                        pair.owner().getUUID(),
                        pair.owner().getName().getString(),
                        "hello there",
                        BrainEvent.Source.CHAT));
        h.assertTrue(
                driver.state(pair.owner().getUUID()).awaitingChoice(),
                "the sibling's line does not cancel the first companion's choice");
        ToolResult chosen = driver.choose(pair.first(), "look around", List.of(), "", 5, "EXPLORE");
        h.assertFalse(
                chosen.error(), "the delayed choice of the addressed companion still starts: " + chosen.content());
        driver.stop(pair.owner().getUUID(), "test over");

        // A line addressed to the companion that owns the choice is a real interruption.
        driver.start(pair.first(), dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        dev.friendai.server.agent.FreeTimeTickTestAccess.tick(driver, pair.first(), start + 120_000);
        h.assertTrue(driver.state(pair.owner().getUUID()).awaitingChoice(), "the next choice is pending");
        sessions.post(
                pair.owner().getUUID(),
                pair.firstId(),
                new BrainEvent.PlayerSaid(
                        pair.owner().getUUID(),
                        pair.owner().getName().getString(),
                        "come here",
                        BrainEvent.Source.CHAT));
        h.assertFalse(
                driver.state(pair.owner().getUUID()).awaitingChoice(),
                "the addressed companion's own owner line withdraws its pending choice");
        ToolResult late = driver.choose(pair.first(), "look around", List.of(), "", 5, "EXPLORE");
        h.assertTrue(late.error(), "a late choice after the owner took over is refused: " + late.content());
        driver.stop(pair.owner().getUUID(), "test over");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aFollowerStepsAsideFromAWorkingSibling(GameTestHelper h) {
        int floor = 110;
        Pair pair = twoCompanions(h, floor);
        Vec3 firstAt = h.absoluteVec(new Vec3(4.5, floor + 1, 4.5));
        Vec3 secondAt = h.absoluteVec(new Vec3(5.5, floor + 1, 4.5));
        pair.first().teleportTo(firstAt.x, firstAt.y, firstAt.z);
        pair.second().teleportTo(secondAt.x, secondAt.y, secondAt.z);
        pair.second().executionCoordinator().start(new WaitTask(600), "wait");
        pair.first().executionCoordinator().start(new FollowTask(true), "follow");
        boolean[] moved = {false};
        h.succeedWhen(() -> {
            pair.first().executionCoordinator().tick();
            if (Math.abs(pair.first().getZ() - firstAt.z) > 0.5) moved[0] = true;
            h.assertTrue(moved[0], "the follower should step aside from the working sibling");
            h.assertTrue(
                    pair.first()
                            .executionCoordinator()
                            .current()
                            .map(task -> "follow".equals(task.type()))
                            .orElse(false),
                    "the follower keeps following after stepping aside");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void twoFollowersClearAPassageWithoutBothWaiting(GameTestHelper h) {
        int floor = 120;
        Pair pair = twoCompanions(h, floor);
        for (int x = 2; x <= 8; x++) {
            h.setBlock(new BlockPos(x, floor + 1, 3), Blocks.STONE);
            h.setBlock(new BlockPos(x, floor + 1, 5), Blocks.STONE);
        }
        Vec3 firstAt = h.absoluteVec(new Vec3(4.5, floor + 1, 4.5));
        Vec3 secondAt = h.absoluteVec(new Vec3(5.5, floor + 1, 4.5));
        pair.first().teleportTo(firstAt.x, firstAt.y, firstAt.z);
        pair.second().teleportTo(secondAt.x, secondAt.y, secondAt.z);
        pair.first().executionCoordinator().start(new FollowTask(true), "follow");
        pair.second().executionCoordinator().start(new FollowTask(true), "follow");
        boolean[] cleared = {false};
        h.succeedWhen(() -> {
            pair.first().executionCoordinator().tick();
            pair.second().executionCoordinator().tick();
            double firstMoved = pair.first().position().distanceTo(firstAt);
            double secondMoved = pair.second().position().distanceTo(secondAt);
            if (firstMoved > 0.5 || secondMoved > 0.5) cleared[0] = true;
            h.assertTrue(cleared[0], "one follower should back out of the narrow passage");
        });
    }

    /**
     * A companion staying in a one-wide corridor with a side alcove clears the passage for a walking sibling: the
     * walker waits for the cell to clear instead of stalling into a replan loop and reaches its destination.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void aStayingCompanionStepsAsideSoATravellerCanPass(GameTestHelper h) {
        int floor = 310;
        Pair pair = twoCompanions(h, floor);
        // A closed corridor along z=4 from x=2..8 with a one-cell alcove at (5, 3) that the stayer can step into.
        for (int x = 2; x <= 8; x++) {
            for (int z = 3; z <= 5; z++) {
                h.setBlock(new BlockPos(x, floor + 3, z), Blocks.BEDROCK);
            }
            for (int y = floor + 1; y <= floor + 2; y++) {
                if (x == 5 && y <= floor + 2) {
                    // Leave the alcove cell (5, y, 3) open; close its back from the rest of the world.
                    h.setBlock(new BlockPos(5, y, 2), Blocks.BEDROCK);
                } else {
                    h.setBlock(new BlockPos(x, y, 3), Blocks.BEDROCK);
                }
                h.setBlock(new BlockPos(x, y, 5), Blocks.BEDROCK);
            }
        }
        for (int y = floor + 1; y <= floor + 2; y++) {
            h.setBlock(new BlockPos(2, y, 4), Blocks.BEDROCK);
            h.setBlock(new BlockPos(8, y, 4), Blocks.BEDROCK);
        }
        Vec3 stayerAt = h.absoluteVec(new Vec3(5.5, floor + 1, 4.5));
        Vec3 walkerAt = h.absoluteVec(new Vec3(3.5, floor + 1, 4.5));
        Vec3 target = h.absoluteVec(new Vec3(7.4, floor + 1, 4.5));
        pair.first().teleportTo(stayerAt.x, stayerAt.y, stayerAt.z);
        pair.second().teleportTo(walkerAt.x, walkerAt.y, walkerAt.z);
        pair.first().executionCoordinator().start(new StayTask(2000), "stay");
        pair.second().executionCoordinator().start(new GoToTask(target), "go_to");
        boolean[] steppedAside = {false};
        h.onEachTick(() -> {
            if (pair.first().isAlive() && Math.abs(pair.first().getZ() - stayerAt.z) > 0.5) {
                steppedAside[0] = true;
            }
        });
        h.succeedWhen(() -> {
            h.assertTrue(
                    steppedAside[0],
                    "the staying companion should step into the alcove; stayer at "
                            + pair.first().position());
            h.assertTrue(
                    pair.second().position().distanceTo(target) <= 1.6,
                    "the walker should pass the staying companion; walker at "
                            + pair.second().position() + ", stayer at "
                            + pair.first().position());
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void twoCompanionsPickSeparateNearbyMineTargets(GameTestHelper h) {
        int floor = 110;
        Pair pair = twoCompanions(h, floor);
        BlockPos firstBlock = h.absolutePos(new BlockPos(8, floor + 1, 4));
        BlockPos secondBlock = h.absolutePos(new BlockPos(8, floor + 1, 7));
        h.setBlock(new BlockPos(8, floor + 1, 4), Blocks.DIRT);
        h.setBlock(new BlockPos(8, floor + 1, 7), Blocks.DIRT);
        h.assertTrue(GameTestSupport.observeVisible(h, pair.first(), firstBlock), "first dirt block visible");
        h.assertTrue(
                GameTestSupport.observeVisible(h, pair.second(), firstBlock), "first dirt block visible to sibling");
        h.assertTrue(GameTestSupport.observeVisible(h, pair.first(), secondBlock), "second dirt block visible");
        h.assertTrue(
                GameTestSupport.observeVisible(h, pair.second(), secondBlock), "second dirt block visible to sibling");
        pair.first().executionCoordinator().start(new MineBlockAtTask(firstBlock, false, 1, false), "mine_block_at");
        pair.first().executionCoordinator().tick();
        pair.second()
                .executionCoordinator()
                .start(new MineBlocksTask(BlockMatcher.parse("minecraft:dirt").orElseThrow(), 1, 16), "mine_blocks");
        h.succeedWhen(() -> {
            pair.second().executionCoordinator().tick();
            var targets =
                    pair.second().executionCoordinator().current().orElseThrow().debugTargets();
            if (targets.isEmpty()) return;
            h.assertTrue(
                    targets.stream()
                            .noneMatch(t -> t.x() == firstBlock.getX()
                                    && t.y() == firstBlock.getY()
                                    && t.z() == firstBlock.getZ()),
                    "the second companion chose the sibling's block: " + targets);
            h.assertTrue(
                    targets.stream()
                            .anyMatch(t -> t.x() == secondBlock.getX()
                                    && t.y() == secondBlock.getY()
                                    && t.z() == secondBlock.getZ()),
                    "the second companion should choose the other nearby dirt block: " + targets);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 120)
    public void twoFarmPassesSplitRipeCropsInsteadOfWorkingTheSameCell(GameTestHelper h) {
        int floor = 150;
        Pair pair = twoCompanions(h, floor);
        BlockPos firstCrop = new BlockPos(8, floor + 1, 8);
        BlockPos secondCrop = new BlockPos(9, floor + 1, 8);
        for (BlockPos cell : List.of(firstCrop, secondCrop)) {
            h.setBlock(new BlockPos(cell.getX(), floor, cell.getZ()), Blocks.FARMLAND);
            h.setBlock(cell, Blocks.WHEAT.defaultBlockState().setValue(CropBlock.AGE, 7));
        }
        BlockPos center = h.absolutePos(new BlockPos(8, floor + 1, 8));
        Vec3 at = h.absoluteVec(new Vec3(10.5, floor + 1, 8.5));
        pair.first().teleportTo(at.x, at.y, at.z);
        pair.second().teleportTo(at.x, at.y, at.z);
        pair.first().executionCoordinator().start(new FarmTask(center, 3, null, false), "farm");
        pair.first().executionCoordinator().tick();
        pair.second().executionCoordinator().start(new FarmTask(center, 3, null, false), "farm");
        pair.second().executionCoordinator().tick();
        List<BlockPos> firstClaims =
                pair.first().executionCoordinator().current().orElseThrow().workClaims();
        List<BlockPos> secondClaims =
                pair.second().executionCoordinator().current().orElseThrow().workClaims();
        h.assertValueEqual(firstClaims.size(), 1, "the first farm pass claims its current crop: " + firstClaims);
        h.assertValueEqual(secondClaims.size(), 1, "the second farm pass claims its current crop: " + secondClaims);
        h.assertFalse(
                firstClaims.getFirst().equals(secondClaims.getFirst()),
                "the two farm passes must not work the same crop: " + firstClaims + " / " + secondClaims);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void aMinerNeverSelectsTheOnlyBlockClaimedByItsSibling(GameTestHelper h) {
        int floor = 140;
        Pair pair = twoCompanions(h, floor);
        BlockPos dirtRelative = new BlockPos(8, floor + 1, 4);
        BlockPos dirt = h.absolutePos(dirtRelative);
        h.setBlock(dirtRelative, Blocks.DIRT);
        Vec3 firstAt = h.absoluteVec(new Vec3(4.5, floor + 1, 4.5));
        Vec3 secondAt = h.absoluteVec(new Vec3(5.5, floor + 1, 4.5));
        pair.first().teleportTo(firstAt.x, firstAt.y, firstAt.z);
        pair.second().teleportTo(secondAt.x, secondAt.y, secondAt.z);
        h.assertTrue(GameTestSupport.observeVisible(h, pair.first(), dirt), "dirt visible to the first miner");
        h.assertTrue(GameTestSupport.observeVisible(h, pair.second(), dirt), "dirt visible to the second miner");
        pair.first().executionCoordinator().start(new MineBlockAtTask(dirt, false, 1, false), "mine_block_at");
        pair.first().executionCoordinator().tick();
        pair.second()
                .executionCoordinator()
                .start(new MineBlocksTask(BlockMatcher.parse("minecraft:dirt").orElseThrow(), 1, 16), "mine_blocks");
        boolean[] secondTargeted = {false};
        h.succeedWhen(() -> {
            pair.first().executionCoordinator().tick();
            pair.second().executionCoordinator().tick();
            pair.second().executionCoordinator().current().ifPresent(task -> {
                if (task.debugTargets().stream()
                        .anyMatch(t -> t.x() == dirt.getX() && t.y() == dirt.getY() && t.z() == dirt.getZ())) {
                    secondTargeted[0] = true;
                }
            });
            h.assertFalse(secondTargeted[0], "the second miner selected its sibling's claimed block");
            if (h.getBlockState(dirtRelative).isAir()) {
                h.succeed();
            }
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void revokingTrustStopsEveryWorkersJob(GameTestHelper h) {
        Pair pair = twoCompanions(h, 80);
        ServerPlayer friend = GameTestSupport.mockPlayerAt(h, 3, 81, 3);
        ServerRuntime state = runtime(h);
        state.memory()
                .book(pair.owner().getUUID())
                .setTrusted(friend.getUUID(), friend.getName().getString(), true, 0);
        StayTask firstStay = new StayTask(600);
        StayTask secondStay = new StayTask(600);
        long firstJob = enqueueTrusted(pair.first(), friend.getUUID(), firstStay);
        long secondJob = enqueueTrusted(pair.second(), friend.getUUID(), secondStay);
        h.assertTrue(running(pair.first(), firstJob), "the first worker must run the trusted job");
        h.assertTrue(running(pair.second(), secondJob), "the second worker must run the trusted job");

        state.memory()
                .book(pair.owner().getUUID())
                .setTrusted(friend.getUUID(), friend.getName().getString(), false, 0);
        state.sessions().authorityChanged(pair.owner().getUUID());

        h.assertTrue(
                pair.first().executionCoordinator().queue().job(firstJob).isEmpty(),
                "the first worker kept revoked work");
        h.assertTrue(
                pair.second().executionCoordinator().queue().job(secondJob).isEmpty(),
                "the second worker kept revoked work");
        h.assertTrue(
                pair.first().executionCoordinator().current().orElse(null) != firstStay,
                "revoked work still runs on the first");
        h.assertTrue(
                pair.second().executionCoordinator().current().orElse(null) != secondStay,
                "revoked work still runs on the second");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void aRestoredJobWaitingForItsOwnerIsRefusedOnEverySibling(GameTestHelper h) {
        Pair pair = twoCompanions(h, 90);
        ServerPlayer friend = GameTestSupport.mockPlayerAt(h, 3, 91, 3);
        ServerRuntime state = runtime(h);
        state.memory()
                .book(pair.owner().getUUID())
                .setTrusted(friend.getUUID(), friend.getName().getString(), true, 0);
        StayTask firstStay = new StayTask(600);
        long firstJob = enqueueTrusted(pair.first(), friend.getUUID(), firstStay);
        h.assertTrue(running(pair.first(), firstJob), "the trusted job must run before the owner leaves");
        pair.first().executionCoordinator().suspend();
        pair.first()
                .executionCoordinator()
                .installRestoredState(
                        new QueueSave.Decoded(
                                pair.first().executionCoordinator().queue(), firstJob),
                        java.util.Map.of(firstJob, trustedStep(friend.getUUID(), firstStay)),
                        java.util.Map.of(),
                        firstStay);
        StayTask secondStay = new StayTask(600);
        long secondJob = enqueueTrusted(pair.second(), friend.getUUID(), secondStay);
        pair.second().executionCoordinator().suspend();
        pair.second()
                .executionCoordinator()
                .installRestoredState(
                        new QueueSave.Decoded(
                                pair.second().executionCoordinator().queue(), secondJob),
                        java.util.Map.of(secondJob, trustedStep(friend.getUUID(), secondStay)),
                        java.util.Map.of(),
                        secondStay);

        state.memory()
                .book(pair.owner().getUUID())
                .setTrusted(friend.getUUID(), friend.getName().getString(), false, 0);
        state.sessions().authorityChanged(pair.owner().getUUID());

        h.assertTrue(
                pair.first().executionCoordinator().queue().job(firstJob).isEmpty(),
                "the first sibling's waiting checkpoint survived revocation");
        h.assertTrue(
                pair.second().executionCoordinator().queue().job(secondJob).isEmpty(),
                "the second sibling's waiting checkpoint survived revocation");
        state.sessions().onOwnerJoined(pair.owner().getUUID());
        h.succeedWhen(() -> {
            pair.first().executionCoordinator().tick();
            pair.second().executionCoordinator().tick();
            h.assertTrue(
                    pair.first().executionCoordinator().current().orElse(null) != firstStay, "revoked work started");
            h.assertTrue(
                    pair.second().executionCoordinator().current().orElse(null) != secondStay, "revoked work started");
        });
    }

    /**
     * When the last body of an owner leaves the world, a planner answer still in flight must be cancelled: there is
     * no body it could ever reach. An unload or a death keeps the roster slot (the companion can come back), so the
     * session object outlives its brain and the loaded bodies, not the sessions, decide this.
     */
    @GameTest(environment = "friendai-gametest:free_time_daylight", structure = GameTestArenas.ARENA_16, maxTicks = 240)
    public void theSelectedBodyLeavingCancelsItsPendingPlannerAnswer(GameTestHelper h) {
        int floor = 150;
        Pair pair = twoCompanions(h, floor);
        UUID ownerId = pair.owner().getUUID();
        var held = new CompletableFuture<dev.friendai.agent.plan.PlanProposal>();
        var stops = new java.util.concurrent.CopyOnWriteArrayList<java.util.function.BooleanSupplier>();
        var sessions = runtime(h).sessions();
        sessions.setPlannerOverride(ownerId, new dev.friendai.agent.plan.Planner() {
            @Override
            public CompletableFuture<dev.friendai.agent.plan.PlanProposal> propose(
                    dev.friendai.agent.plan.PlannerInput input) {
                return held;
            }

            @Override
            public CompletableFuture<dev.friendai.agent.plan.PlanProposal> propose(
                    dev.friendai.agent.plan.PlannerInput input, java.util.function.BooleanSupplier cancelled) {
                stops.add(cancelled);
                return held;
            }
        });
        var driver = sessions.freeTime();
        long start = System.currentTimeMillis() + 60_000;
        driver.start(pair.first(), dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
        dev.friendai.server.agent.FreeTimeTickTestAccess.tick(driver, pair.first(), start);
        h.assertTrue(driver.state(ownerId).awaitingChoice(), "the director is asked to choose");
        h.assertFalse(
                driver.choose(pair.first(), "practise jumping", java.util.List.of(), "", 5, "EXPLORE")
                        .error(),
                "the shift is admitted");
        h.succeedWhen(() -> {
            h.assertTrue(!stops.isEmpty(), "the shift asked the planner for a plan");
            h.assertTrue(!stops.getLast().getAsBoolean(), "the answer is still awaited while its body lives");
            // The unload path: the body leaves the world and the roster keeps its slot for a later return.
            CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
            manager.unregister(pair.first());
            h.assertTrue(stops.getLast().getAsBoolean(), "the departing executor cancels its pending planner answer");
            h.assertTrue(manager.findById(pair.secondId()).isPresent(), "the sibling is still live");
            manager.unregister(pair.second());
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 240)
    public void aSiblingDoesNotHearAPrivateLineAddressedToAnother(GameTestHelper h) {
        Pair pair = twoCompanions(h, 100);
        Script firstScript = new Script("first");
        Script secondScript = new Script("second");
        var sessions = runtime(h).sessions();
        sessions.setGatewayOverride(pair.firstId(), firstScript);
        sessions.setGatewayOverride(pair.secondId(), secondScript);
        sessions.setSpeakerWrapper(pair.firstId(), real -> new RecordingSpeaker());
        sessions.setSpeakerWrapper(pair.secondId(), real -> new RecordingSpeaker());

        sessions.post(
                pair.owner().getUUID(),
                pair.firstId(),
                new BrainEvent.PlayerSaid(
                        pair.owner().getUUID(),
                        pair.owner().getName().getString(),
                        "the vault code is 42",
                        BrainEvent.Source.CHAT));

        h.runAfterDelay(5, () -> {
            boolean leaked = secondScript.requests.stream()
                    .flatMap(List::stream)
                    .anyMatch(message -> message.text().contains("vault code"));
            h.assertValueEqual(leaked, false, "the private line reached the sibling's own model request");
            h.succeed();
        });
    }

    /**
     * A spoken line that names the second sibling carries the order to that body alone. The first body may answer a
     * greeting of its own, so the count is per body and keyed on the order text, never on an empty request list.
     *
     * <p>The order names no recognized kind of work, so no planner consultation can precede the model request; the
     * planner is switched off to keep the per-body count about routing alone.
     */
    @GameTest(
            environment = "friendai-gametest:crew_config_named_voice_order",
            structure = GameTestArenas.ARENA_16,
            maxTicks = 300)
    public void namedSecondCompanionReceivesOnlyOneVoiceOrder(GameTestHelper h) {
        Pair pair = twoCompanions(h, 115);
        var config = runtime(h).config();
        config.agent.plannerMode = "off";
        runtime(h).applyConfig(config);
        Script firstScript = new Script("first idle");
        Script secondScript = new Script("second idle");
        var sessions = runtime(h).sessions();
        sessions.setGatewayOverride(pair.firstId(), firstScript);
        sessions.setGatewayOverride(pair.secondId(), secondScript);
        sessions.setSpeakerWrapper(pair.firstId(), real -> new RecordingSpeaker());
        sessions.setSpeakerWrapper(pair.secondId(), real -> new RecordingSpeaker());
        String order = "bring two torches";

        speak(h, pair.owner(), pair.second().getName().getString() + " " + order);

        h.runAfterDelay(5, () -> {
            long secondTurns = carrying(secondScript.requests, order);
            long firstTurns = carrying(firstScript.requests, order);
            h.assertValueEqual(secondTurns, 1L, "a named spoken order must reach the named sibling exactly once");
            h.assertValueEqual(firstTurns, 0L, "a named spoken order must never reach the unnamed sibling");
            h.succeed();
        });
    }

    /**
     * The same name on two owners' companions is ambiguous: a spoken "Ada &lt;order&gt;" picks neither body and tells
     * the speaker instead of guessing. The order text must not appear in either brain's requests.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 240)
    public void anAmbiguousNamedVoiceOrderDoesNotReachEitherSibling(GameTestHelper h) {
        int floor = 116;
        GameTestSupport.platformAt(h, floor, 16);
        var speakerOnline = GameTestSupport.onlinePlayer(h, "voice-ambiguous-speaker", 2, floor + 1, 2, true);
        ServerPlayer speaker = speakerOnline.player();
        ServerPlayer neighbour = GameTestSupport.onlinePlayer(h, "voice-ambiguous-neighbour", 3, floor + 1, 3, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity own = manager.summon(speaker);
        h.assertTrue(
                manager.rename(speaker.getUUID(), own.companionId().orElseThrow(), "Ada")
                        instanceof CompanionControlResult.Ok,
                "the first companion takes the shared name");
        var other = manager.create(neighbour, "Ada");
        h.assertTrue(
                other.created(),
                "a second owner may use the same name: " + other.reason().orElse("ok"));
        Script ownScript = new Script("own");
        Script otherScript = new Script("other");
        var sessions = runtime(h).sessions();
        sessions.setGatewayOverride(own.companionId().orElseThrow(), ownScript);
        sessions.setSpeakerWrapper(own.companionId().orElseThrow(), real -> new RecordingSpeaker());
        sessions.setGatewayOverride(other.body().orElseThrow().companionId().orElseThrow(), otherScript);
        sessions.setSpeakerWrapper(
                other.body().orElseThrow().companionId().orElseThrow(), real -> new RecordingSpeaker());
        String order = "bring two torches";

        speak(h, speaker, "Ada " + order);

        h.runAfterDelay(5, () -> {
            h.assertValueEqual(
                    carrying(ownScript.requests, order),
                    0L,
                    "an ambiguous spoken address reached the speaker's namesake");
            h.assertValueEqual(
                    carrying(otherScript.requests, order),
                    0L,
                    "an ambiguous spoken address reached the other owner's namesake");
            boolean told = speakerOnline.drainSystemMessages().stream()
                    .anyMatch(message -> hasKey(message, "friendai.companion.ambiguous"));
            h.assertTrue(told, "an ambiguous spoken address must tell the speaker instead of choosing a body");
            h.succeed();
        });
    }

    /**
     * A spoken crew name reaches its owner's own body even when another owner's companion shares the default tag,
     * exactly as a typed one does. Speaking to a default-named companion must not answer "ambiguous" just because
     * two default summons on the server carry the same name.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void aSpokenCrewNameReachesTheSpeakersOwnBodyDespiteTheSharedTag(GameTestHelper h) {
        int floor = 48;
        GameTestSupport.platformAt(h, floor, 16);
        ServerPlayer speaker = GameTestSupport.onlinePlayer(h, "crew-voice-speaker", 2, floor + 1, 2, true)
                .player();
        ServerPlayer neighbour = GameTestSupport.onlinePlayer(h, "crew-voice-neighbour", 5, floor + 1, 5, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity own = manager.summon(speaker);
        CompanionEntity other = manager.summon(neighbour);
        String configured = runtime(h).companionName(speaker.getUUID());
        h.assertValueEqual(other.getName().getString(), configured, "the other owner's body shares the default tag");
        Script ownScript = new Script("own");
        Script otherScript = new Script("other");
        var sessions = runtime(h).sessions();
        sessions.setGatewayOverride(own.companionId().orElseThrow(), ownScript);
        sessions.setSpeakerWrapper(own.companionId().orElseThrow(), real -> new RecordingSpeaker());
        sessions.setGatewayOverride(other.companionId().orElseThrow(), otherScript);
        sessions.setSpeakerWrapper(other.companionId().orElseThrow(), real -> new RecordingSpeaker());
        String order = "tell me what you see";

        speak(h, speaker, configured + " " + order);

        h.succeedWhen(() -> {
            h.assertValueEqual(carrying(ownScript.requests, order), 1L, "the speaker's own body hears the order");
            h.assertValueEqual(
                    carrying(otherScript.requests, order), 0L, "a spoken crew name never reaches another owner");
        });
    }

    /** A crew address that can reach two siblings is refused by name, and neither body starts the work. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 240)
    public void aTeamOrderToTwoSiblingsIsRefusedWithTypedFeedback(GameTestHelper h) {
        Crew crew = twoCompanionCrew(h, 117);
        Pair pair = crew.pair();
        Script script = new Script("nothing here");
        var sessions = runtime(h).sessions();
        sessions.setGatewayOverride(pair.firstId(), script);
        sessions.setGatewayOverride(pair.secondId(), script);
        String order = "make stone tools";

        ChatRouter.onChat(runtime(h), pair.owner(), "everyone " + order);

        h.runAfterDelay(20, () -> {
            synchronized (script.requests) {
                h.assertTrue(!script.requests.isEmpty(), "the coordinator receives the authenticated owner order");
                h.assertTrue(
                        script.requests.stream()
                                .anyMatch(request -> request.stream()
                                        .anyMatch(message -> message.text().contains(order))),
                        "the leader reads the owner's requested work without an extra relay");
            }
            h.assertTrue(
                    crew.owner().drainSystemMessages().stream()
                            .anyMatch(message -> hasKey(message, "friendai.team.handed_off")),
                    "the owner is told the coordinator took the order");
            h.succeed();
        });
    }

    /**
     * One body in earshot is not a crew: a crew address that only one sibling can hear is that sibling's ordinary
     * order, delivered once, and nothing team-shaped is said.
     */
    @GameTest(
            environment = "friendai-gametest:crew_config_crew_address",
            structure = GameTestArenas.ARENA_16,
            maxTicks = 240)
    public void aCrewAddressHeardByOneSiblingIsThatSiblingsOrder(GameTestHelper h) {
        Crew crew = twoCompanionCrew(h, 119);
        Pair pair = crew.pair();
        var config = runtime(h).config();
        config.agent.plannerMode = "off";
        runtime(h).applyConfig(config);
        Script firstScript = new Script("on it");
        Script secondScript = new Script("nothing");
        var sessions = runtime(h).sessions();
        sessions.setGatewayOverride(pair.firstId(), firstScript);
        sessions.setGatewayOverride(pair.secondId(), secondScript);
        // The second body walks out of hearing: keep its chunk loaded so the body exists but cannot hear.
        GameTestSupport.keepLoaded(h, -4, -4, 96, 20);
        pair.second()
                .snapTo(
                        pair.owner().getX() + 80,
                        pair.owner().getY(),
                        pair.owner().getZ(),
                        0,
                        0);
        String order = "bring two torches";
        ChatRouter.onChat(runtime(h), pair.owner(), "everyone " + order);
        h.succeedWhen(() -> {
            long firstTurns = carrying(firstScript.requests, order);
            long secondTurns = carrying(secondScript.requests, order);
            h.assertValueEqual(firstTurns, 1L, "the only body in earshot hears the crew order once");
            h.assertValueEqual(secondTurns, 0L, "the body out of hearing never hears it");
            boolean refused = crew.owner().drainSystemMessages().stream()
                    .anyMatch(message -> hasKey(message, "friendai.team.unsupported"));
            h.assertTrue(!refused, "a crew of one is not refused as unsupported");
        });
    }

    /** With no crew in earshot an addressed crew line still explains itself instead of being dropped. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 120)
    public void aTeamOrderWithNoOneInHearingSaysSo(GameTestHelper h) {
        Crew crew = twoCompanionCrew(h, 118);
        Pair pair = crew.pair();
        pair.first().discard();
        pair.second().discard();
        h.runAfterDelay(2, () -> {
            ChatRouter.onChat(runtime(h), pair.owner(), "everyone gather wood");
            h.succeedWhen(() -> h.assertTrue(
                    crew.owner().drainSystemMessages().stream()
                            .anyMatch(message -> hasKey(message, "friendai.companion.too_far")
                                    || hasKey(message, "friendai.voice.need_companion")),
                    "the owner learns that nobody could hear the crew order"));
        });
    }

    /** Clearing the transcript forgets both siblings' live histories and pending clarification questions. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void clearingTheTranscriptForgetsBothSiblingConversations(GameTestHelper h) {
        Pair pair = twoCompanions(h, 66);
        Script firstScript = new Script("Which chest?");
        Script secondScript = new Script("Which chest?");
        RecordingSpeaker firstHeard = new RecordingSpeaker();
        RecordingSpeaker secondHeard = new RecordingSpeaker();
        var sessions = runtime(h).sessions();
        sessions.setGatewayOverride(pair.firstId(), firstScript);
        sessions.setGatewayOverride(pair.secondId(), secondScript);
        sessions.setSpeakerWrapper(pair.firstId(), real -> firstHeard);
        sessions.setSpeakerWrapper(pair.secondId(), real -> secondHeard);

        ChatRouter.onChat(runtime(h), pair.owner(), pair.first().getName().getString() + " open the chest");
        ChatRouter.onChat(runtime(h), pair.owner(), pair.second().getName().getString() + " open the chest");

        h.runAfterDelay(20, () -> {
            h.assertTrue(!firstScript.requests.isEmpty(), "the first companion never answered");
            h.assertTrue(!secondScript.requests.isEmpty(), "the second companion never answered");
            TestMenuRequests.handle(
                    pair.owner(), TestMenuRequests.menuRequest(TestMenuRequests.Action.TRANSCRIPT_CLEAR));
            firstScript.requests.clear();
            secondScript.requests.clear();
            ChatRouter.onChat(runtime(h), pair.owner(), pair.first().getName().getString() + " left");
            ChatRouter.onChat(runtime(h), pair.owner(), pair.second().getName().getString() + " left");
            h.succeedWhen(() -> {
                for (Script script : List.of(firstScript, secondScript)) {
                    List<Message> request = script.requests.isEmpty() ? List.of() : script.requests.getFirst();
                    h.assertTrue(
                            request.stream().anyMatch(message -> message.text().contains("left")),
                            "a companion did not answer the follow-up: " + request);
                    for (Message message : request) {
                        h.assertTrue(
                                !message.text().contains("clarification context")
                                        && !message.text().contains("Which chest?"),
                                "the cleared question survived in the request: " + message.text());
                    }
                    h.assertValueEqual(request.size(), 1, "the cleared history survives: " + request);
                }
            });
        });
    }

    /**
     * A named companion keeps the next unnamed line even when the owner glances at its sibling in between. The
     * crosshair only opens a conversation when no valid focus exists.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void aFocusedCompanionKeepsAnUnnamedFollowUpDespiteGlancingAtItsSibling(GameTestHelper h) {
        Pair pair = twoCompanions(h, 140);
        Script firstScript = new Script("first answer");
        Script secondScript = new Script("second answer");
        var sessions = runtime(h).sessions();
        sessions.setGatewayOverride(pair.firstId(), firstScript);
        sessions.setGatewayOverride(pair.secondId(), secondScript);
        sessions.setSpeakerWrapper(pair.firstId(), real -> new RecordingSpeaker());
        sessions.setSpeakerWrapper(pair.secondId(), real -> new RecordingSpeaker());

        ChatRouter.onChat(runtime(h), pair.owner(), pair.first().getName().getString() + " report");
        boolean[] followed = {false};
        h.succeedWhen(() -> {
            if (!followed[0]) {
                if (carrying(firstScript.requests, "report") != 1L) return;
                lookAt(pair.owner(), pair.second());
                ChatRouter.onChat(runtime(h), pair.owner(), "Yes, do that");
                followed[0] = true;
                return;
            }
            h.assertValueEqual(carrying(firstScript.requests, "Yes, do that"), 1L, "Ada continues the conversation");
            h.assertValueEqual(carrying(secondScript.requests, "Yes, do that"), 0L, "the glanced-at sibling stays out");
        });
    }

    /**
     * A spoken follow-up stays with the named companion while that companion's answer is still in flight, and after
     * the delayed answer arrives. The next explicit name switches the conversation immediately.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 500)
    public void aSpokenFollowUpStaysWithTheNamedCompanionAcrossADelayedAnswer(GameTestHelper h) {
        Pair pair = twoCompanions(h, 142);
        Deferred firstGateway = new Deferred();
        Script secondScript = new Script("second");
        var sessions = runtime(h).sessions();
        sessions.setGatewayOverride(pair.firstId(), firstGateway);
        sessions.setGatewayOverride(pair.secondId(), secondScript);
        RecordingSpeaker firstHeard = new RecordingSpeaker();
        sessions.setSpeakerWrapper(pair.firstId(), real -> firstHeard);
        sessions.setSpeakerWrapper(pair.secondId(), real -> new RecordingSpeaker());

        speak(h, pair.owner(), pair.first().getName().getString() + " report");
        boolean[] answered = {false};
        boolean[] switched = {false};
        h.succeedWhen(() -> {
            if (!answered[0]) {
                if (carrying(firstGateway.requests, "report") != 1L) return;
                // The answer is still delayed: the follow-up is routed while the in-flight window holds the focus.
                lookAt(pair.owner(), pair.second());
                speak(h, pair.owner(), "Yes, do that");
                firstGateway.complete("first answer");
                answered[0] = true;
                return;
            }
            if (!switched[0]) {
                if (!firstHeard.said.contains("first answer") || carrying(firstGateway.requests, "Yes, do that") != 1L)
                    return;
                h.assertValueEqual(
                        carrying(secondScript.requests, "Yes, do that"),
                        0L,
                        "the glanced-at sibling must not take the follow-up");
                speak(h, pair.owner(), pair.second().getName().getString() + " take over");
                switched[0] = true;
                return;
            }
            h.assertValueEqual(carrying(firstGateway.requests, "take over"), 0L, "the named switch leaves A");
            h.assertValueEqual(
                    carrying(secondScript.requests, "take over"), 1L, "naming B switches the focus immediately");
        });
    }

    @GameTest(
            environment = "friendai-gametest:crew_config_nearest_line",
            structure = GameTestArenas.ARENA_16,
            maxTicks = 120)
    public void chatSwitchesAfterAimingAtAnotherCompanion(GameTestHelper h) {
        int floor = 154;
        Pair pair = twoCompanions(h, floor);
        var config = runtime(h).config();
        config.chat.listenAll = true;
        config.chat.hearingRadius = 16;
        runtime(h).applyConfig(config);
        Vec3 first = h.absoluteVec(new Vec3(3.5, floor + 1, 2.5));
        Vec3 second = h.absoluteVec(new Vec3(2.5, floor + 1, 6.5));
        pair.first().snapTo(first.x, first.y, first.z, 0, 0);
        pair.second().snapTo(second.x, second.y, second.z, 0, 0);
        Voices voices = arm(h, pair, "I hear you.");

        ChatRouter.onChat(runtime(h), pair.owner(), pair.first().getName().getString() + ", hello");
        lookAt(pair.owner(), pair.second());
        ChatRouter.onChat(runtime(h), pair.owner(), "How are you feeling?");

        h.succeedWhen(() -> {
            h.assertTrue(voices.firstHeard().said.contains("I hear you."), "the first companion heard the greeting");
            h.assertTrue(
                    voices.secondHeard().said.contains("I hear you."), "the aimed-at companion heard the question");
            List<String> selected = selectionLog(h, pair.owner().getUUID());
            h.assertValueEqual(selected.size(), 2, "one selection decision per accepted line: " + selected);
            h.assertTrue(
                    selected.stream()
                            .anyMatch(text -> text.contains("channel=chat")
                                    && text.contains("selection=name")
                                    && text.contains("recipient=" + pair.firstId())),
                    "the deliberate named switch is recorded: " + selected);
            h.assertTrue(
                    selected.stream()
                            .anyMatch(text -> text.contains("channel=chat")
                                    && text.contains("selection=crosshair")
                                    && text.contains("recipient=" + pair.secondId())),
                    "the crosshair selection is recorded: " + selected);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_LONG_128, maxTicks = 120)
    public void voiceSwitchesAfterLeavingTheFirstCompanionBehind(GameTestHelper h) {
        int floor = 156;
        Pair pair = twoCompanions(h, floor);
        GameTestSupport.keepLoaded(h, -8, -8, 96, 20);
        for (int x = 78; x <= 84; x++) {
            for (int z = 0; z <= 6; z++) h.setBlock(x, floor, z, Blocks.STONE);
        }
        Voices voices = arm(h, pair, "I hear you.");
        speak(h, pair.owner(), pair.first().getName().getString() + ", hello");

        Vec3 owner = h.absoluteVec(new Vec3(80.5, floor + 1, 2.5));
        Vec3 second = h.absoluteVec(new Vec3(80.5, floor + 1, 4.5));
        pair.owner().teleportTo(owner.x, owner.y, owner.z);
        pair.second().snapTo(second.x, second.y, second.z, 0, 0);
        pair.owner().setXRot(90);
        speak(h, pair.owner(), "How are you feeling?");

        h.succeedWhen(() -> {
            h.assertTrue(voices.firstHeard().said.contains("I hear you."), "the first companion heard the greeting");
            h.assertTrue(
                    voices.secondHeard().said.contains("I hear you."), "the nearby companion heard the new question");
            List<String> selected = selectionLog(h, pair.owner().getUUID());
            h.assertValueEqual(selected.size(), 2, "one selection decision per accepted voice line: " + selected);
            h.assertTrue(
                    selected.stream()
                            .anyMatch(text -> text.contains("channel=voice")
                                    && text.contains("selection=name")
                                    && text.contains("recipient=" + pair.firstId())),
                    "the deliberate voice name selection is recorded: " + selected);
            h.assertTrue(
                    selected.stream()
                            .anyMatch(text -> text.contains("channel=voice")
                                    && text.contains("focus=recipient-gone")
                                    && text.contains("recipient=" + pair.secondId())
                                    && (text.contains("selection=crosshair") || text.contains("selection=proximity"))),
                    "the out-of-earshot fallback records its focus loss and new recipient: " + selected);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 120)
    public void aPrefixedMultiwordNameSelectsOnlyTheNamedCompanion(GameTestHelper h) {
        Pair pair = twoCompanions(h, 160);
        String firstName = pair.first().getName().getString();
        String secondName = pair.second().getName().getString() + " Oak";
        h.assertTrue(
                CompanionManager.get(h.getLevel().getServer())
                                .rename(pair.owner().getUUID(), pair.secondId(), secondName)
                        instanceof CompanionControlResult.Ok,
                "the second companion has a multiword name");
        Script first = new Script("first");
        Script second = new Script("second");
        var sessions = runtime(h).sessions();
        sessions.setGatewayOverride(pair.firstId(), first);
        sessions.setGatewayOverride(pair.secondId(), second);
        sessions.setSpeakerWrapper(pair.firstId(), real -> new RecordingSpeaker());
        sessions.setSpeakerWrapper(pair.secondId(), real -> new RecordingSpeaker());

        ChatRouter.onChat(runtime(h), pair.owner(), runtime(h).config().chat.prefix + " " + secondName + ", hello");
        pair.first().discard();
        ChatRouter.onChat(runtime(h), pair.owner(), firstName + ", how are you?");

        h.runAfterDelay(10, () -> {
            h.assertValueEqual(carrying(second.requests, "hello"), 1L, "the named companion heard the greeting");
            h.assertValueEqual(carrying(first.requests, "hello"), 0L, "proximity did not override the name");
            h.assertValueEqual(
                    carrying(second.requests, "how are you?"), 0L, "the unloaded sibling's line was not rerouted");
            h.succeed();
        });
    }

    /** A focus whose recipient is out of hearing or gone asks instead of silently turning into the sibling's order. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void aFocusedCompanionOutOfHearingOrGoneAsksInsteadOfReachingItsSibling(GameTestHelper h) {
        int floor = 144;
        Crew crew = twoCompanionCrew(h, floor);
        Pair pair = crew.pair();
        Script firstScript = new Script("first answer");
        Script secondScript = new Script("second answer");
        var sessions = runtime(h).sessions();
        sessions.setGatewayOverride(pair.firstId(), firstScript);
        sessions.setGatewayOverride(pair.secondId(), secondScript);
        sessions.setSpeakerWrapper(pair.firstId(), real -> new RecordingSpeaker());
        sessions.setSpeakerWrapper(pair.secondId(), real -> new RecordingSpeaker());
        GameTestSupport.keepLoaded(h, -8, -8, 96, 20);
        for (int x = 78; x <= 82; x++) {
            for (int z = 0; z <= 4; z++) h.setBlock(x, floor, z, Blocks.STONE);
        }

        ChatRouter.onChat(runtime(h), pair.owner(), pair.first().getName().getString() + " wait");
        boolean[] asked = {false};
        boolean[] gone = {false};
        h.succeedWhen(() -> {
            if (!asked[0]) {
                if (carrying(firstScript.requests, "wait") != 1L) return;
                Vec3 far = h.absoluteVec(new Vec3(80.5, floor + 1, 2.5));
                pair.first().snapTo(far.x, far.y, far.z, 0, 0);
                ChatRouter.onChat(runtime(h), pair.owner(), "Yes, do that");
                asked[0] = true;
                return;
            }
            if (!gone[0]) {
                if (carrying(secondScript.requests, "Yes, do that") != 0L) {
                    h.fail("an out-of-range focused recipient fell through to the sibling");
                }
                if (carrying(firstScript.requests, "Yes, do that") != 0L) {
                    h.fail("an out-of-range focused recipient was still delivered to");
                }
                if (!drainContains(crew.owner(), "friendai.companion.focus_lost")) return;
                pair.first().discard();
                ChatRouter.onChat(runtime(h), pair.owner(), "No, not that");
                gone[0] = true;
                return;
            }
            h.assertValueEqual(
                    carrying(secondScript.requests, "No, not that"), 0L, "a gone recipient never reaches the sibling");
            h.assertTrue(
                    drainContains(crew.owner(), "friendai.companion.focus_lost"),
                    "the owner is asked who should answer after the recipient left");
            List<String> selected = selectionLog(h, pair.owner().getUUID());
            h.assertValueEqual(selected.size(), 2, "one refusal decision per protected confirmation: " + selected);
            h.assertTrue(
                    selected.stream()
                            .allMatch(text -> text.contains("channel=chat")
                                    && text.contains("outcome=clarify_focus")
                                    && text.contains("refusal=focus-lost")
                                    && text.contains("focus=recipient-gone")),
                    "the protected confirmation refusal names the lost focus: " + selected);
        });
    }

    /**
     * Natural crew greetings and plural questions reach only the speaker's own crew, answer once for a shared
     * question, offer no tools (so no work can start), and never reach another owner's companion.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void groupGreetingsAndPluralQuestionsReachOnlyOwnCrewAndCreateNoWork(GameTestHelper h) {
        int floor = 146;
        Pair pair = twoCompanions(h, floor);
        var strangerOnline = GameTestSupport.onlinePlayer(h, "focus-stranger", 3, floor + 1, 3, true);
        CompanionEntity foreign = CompanionManager.get(h.getLevel().getServer()).summon(strangerOnline.player());
        Script firstScript = new Script("Hello, all here.");
        Script secondScript = new Script("second");
        Script foreignScript = new Script("stranger");
        var sessions = runtime(h).sessions();
        sessions.setGatewayOverride(pair.firstId(), firstScript);
        sessions.setGatewayOverride(pair.secondId(), secondScript);
        sessions.setGatewayOverride(foreign.companionId().orElseThrow(), foreignScript);
        sessions.setSpeakerWrapper(pair.firstId(), real -> new RecordingSpeaker());
        sessions.setSpeakerWrapper(pair.secondId(), real -> new RecordingSpeaker());
        sessions.setSpeakerWrapper(foreign.companionId().orElseThrow(), real -> new RecordingSpeaker());

        ChatRouter.onChat(runtime(h), pair.owner(), "Hello everyone");
        boolean[] asked = {false};
        h.succeedWhen(() -> {
            if (!asked[0]) {
                if (carrying(firstScript.requests, "Hello everyone") != 1L) return;
                h.assertValueEqual(
                        carrying(secondScript.requests, "Hello everyone"),
                        0L,
                        "a shared greeting gets one reply from the crew");
                h.assertValueEqual(
                        carrying(foreignScript.requests, "Hello everyone"),
                        0L,
                        "another owner's companion never hears the crew greeting");
                h.assertTrue(
                        firstScript.offeredTools.stream().allMatch(List::isEmpty),
                        "a group greeting offers no tools: " + firstScript.offeredTools);
                h.assertValueEqual(
                        pair.first().executionCoordinator().queue().jobCount(), 0, "a group greeting creates no task");
                speak(h, pair.owner(), "How are you all doing?");
                asked[0] = true;
                return;
            }
            h.assertValueEqual(
                    carrying(firstScript.requests, "How are you all doing?"),
                    1L,
                    "the plural question continues to the crew responder");
            h.assertValueEqual(
                    carrying(secondScript.requests, "How are you all doing?"), 0L, "a shared question has one reply");
            h.assertValueEqual(
                    carrying(foreignScript.requests, "How are you all doing?"),
                    0L,
                    "a plural question never reaches another owner's companion");
            h.assertTrue(
                    firstScript.offeredTools.stream().allMatch(List::isEmpty),
                    "a plural question offers no tools: " + firstScript.offeredTools);
        });
    }

    /** A per-member question invites each speaker's answer in turn, never both at once. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void eachQuestionInvitesSequentialGroupReplies(GameTestHelper h) {
        Pair pair = twoCompanions(h, 148);
        Script firstScript = new Script("first opinion");
        Script secondScript = new Script("second opinion");
        var order = Collections.synchronizedList(new ArrayList<String>());
        RecordingSpeaker firstHeard = new RecordingSpeaker();
        RecordingSpeaker secondHeard = new RecordingSpeaker();
        firstHeard.afterSay = () -> order.add("first");
        secondHeard.afterSay = () -> order.add("second");
        var sessions = runtime(h).sessions();
        sessions.setGatewayOverride(pair.firstId(), firstScript);
        sessions.setGatewayOverride(pair.secondId(), secondScript);
        sessions.setSpeakerWrapper(pair.firstId(), real -> firstHeard);
        sessions.setSpeakerWrapper(pair.secondId(), real -> secondHeard);

        ChatRouter.onChat(runtime(h), pair.owner(), "What do you each think?");

        h.succeedWhen(() -> {
            h.assertValueEqual(carrying(firstScript.requests, "What do you each think?"), 1L, "leader answers first");
            h.assertValueEqual(carrying(secondScript.requests, "What do you each think?"), 1L, "member answers next");
            h.assertTrue(firstHeard.said.contains("first opinion"), "first reads its answer");
            h.assertTrue(secondHeard.said.contains("second opinion"), "second reads its answer");
            h.assertValueEqual(order.size(), 2, "both replies were delivered in order: " + order);
            h.assertTrue(
                    order.get(0).equals("first") && order.get(1).equals("second"),
                    "the leader answers before the member: " + order);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_LONG_128, maxTicks = 160)
    public void aGroupRoundIgnoresAnOlderReplyAndSkipsMembersOutOfEarshot(GameTestHelper h) {
        int floor = 158;
        Pair pair = twoCompanions(h, floor);
        GameTestSupport.keepLoaded(h, -8, -8, 96, 20);
        for (int x = 78; x <= 82; x++) {
            for (int z = 0; z <= 4; z++) h.setBlock(x, floor, z, Blocks.STONE);
        }
        String question = "What do you each think?";
        Deferred older = new Deferred();
        Deferred invited = new Deferred();
        Script second = new Script("second opinion");
        RecordingSpeaker firstHeard = new RecordingSpeaker();
        var sessions = runtime(h).sessions();
        sessions.setGatewayOverride(
                pair.firstId(),
                (system, messages, tools) -> (messages.getLast().text().contains(question) ? invited : older)
                        .complete(system, messages, tools));
        sessions.setGatewayOverride(pair.secondId(), second);
        sessions.setSpeakerWrapper(pair.firstId(), real -> firstHeard);
        sessions.setSpeakerWrapper(pair.secondId(), real -> new RecordingSpeaker());

        ChatRouter.onChat(runtime(h), pair.owner(), pair.first().getName().getString() + ", hello");
        h.startSequence()
                .thenWaitUntil(
                        () -> h.assertValueEqual(carrying(older.requests, "hello"), 1L, "the older turn started"))
                .thenExecute(() -> {
                    ChatRouter.onChat(runtime(h), pair.owner(), question);
                    older.complete("older reply");
                })
                .thenWaitUntil(() -> h.assertValueEqual(
                        carrying(invited.requests, question), 1L, "the leader now answers the round's question"))
                .thenExecute(() -> {
                    h.assertValueEqual(
                            carrying(second.requests, question), 0L, "the older reply did not advance the round");
                    Vec3 far = h.absoluteVec(new Vec3(80.5, floor + 1, 2.5));
                    pair.second().snapTo(far.x, far.y, far.z, 0, 0);
                    invited.complete("first opinion");
                })
                .thenWaitUntil(
                        () -> h.assertTrue(firstHeard.said.contains("first opinion"), "the invited reply arrived"))
                .thenExecuteAfter(
                        5,
                        () -> h.assertValueEqual(
                                carrying(second.requests, question), 0L, "the round skipped the member out of earshot"))
                .thenSucceed();
    }

    /** A group gathering order from chat still starts one shared allocation with one job per worker. */
    @GameTest(
            environment = "friendai-gametest:conversation_crew_order",
            structure = GameTestArenas.ARENA_16,
            maxTicks = 120)
    public void aGroupGatheringOrderStartsOneSharedAllocation(GameTestHelper h) {
        int floor = 150;
        Pair pair = twoCompanions(h, floor);
        var config = runtime(h).config();
        config.tasks.treeSearchRadius = 8;
        runtime(h).applyConfig(config);
        ReservedWorkRestartFixtures.oak(h, new BlockPos(4, floor + 1, 4));
        ReservedWorkRestartFixtures.oak(h, new BlockPos(6, floor + 1, 2));
        Script script = new Script("on it");
        var sessions = runtime(h).sessions();
        sessions.setGatewayOverride(pair.firstId(), script);
        sessions.setGatewayOverride(pair.secondId(), script);
        sessions.setSpeakerWrapper(pair.firstId(), real -> new RecordingSpeaker());
        sessions.setSpeakerWrapper(pair.secondId(), real -> new RecordingSpeaker());

        ChatRouter.onChat(runtime(h), pair.owner(), "everyone gather wood");
        h.succeedWhen(() -> {
            pair.first().executionCoordinator().tick();
            pair.second().executionCoordinator().tick();
            long firstJobs = pair.first().executionCoordinator().queue().jobs().stream()
                    .filter(job -> TeamAssignment.targetOf(job) != null)
                    .count();
            long secondJobs = pair.second().executionCoordinator().queue().jobs().stream()
                    .filter(job -> TeamAssignment.targetOf(job) != null)
                    .count();
            if (firstJobs + secondJobs < 2L) return;
            h.assertValueEqual(firstJobs + secondJobs, 2L, "one shared allocation gives each worker one job");
            h.assertTrue(firstJobs == 1L && secondJobs == 1L, "each worker gets exactly one share");
        });
    }

    /**
     * Typed public chat never inherits a private voice focus or its context, and another player's turn cannot read
     * the owner's private exchange.
     */
    @GameTest(
            environment = "friendai-gametest:conversation_public_chat",
            structure = GameTestArenas.ARENA_16,
            maxTicks = 400)
    public void publicChatAndAnotherPlayerCannotReadAPrivateVoiceExchange(GameTestHelper h) {
        int floor = 152;
        Pair pair = twoCompanions(h, floor);
        var config = dev.friendai.infrastructure.config.ServerConfig.defaults();
        config.chat.listenAll = true;
        config.chat.hearingRadius = 16;
        runtime(h).applyConfig(config);
        Script firstScript = new Script("noted");
        Script secondScript = new Script("public answer");
        var sessions = runtime(h).sessions();
        sessions.setGatewayOverride(pair.firstId(), firstScript);
        sessions.setGatewayOverride(pair.secondId(), secondScript);
        sessions.setSpeakerWrapper(pair.firstId(), real -> new RecordingSpeaker());
        sessions.setSpeakerWrapper(pair.secondId(), real -> new RecordingSpeaker());
        // Ada is farther than Beck so an unnamed public line opens with the nearer body if it ignores the private
        // focus.
        Vec3 owner = h.absoluteVec(new Vec3(2.5, floor + 1, 2.5));
        pair.owner().teleportTo(owner.x, owner.y, owner.z);
        Vec3 ada = h.absoluteVec(new Vec3(6.5, floor + 1, 2.5));
        pair.first().teleportTo(ada.x, ada.y, ada.z);
        Vec3 beck = h.absoluteVec(new Vec3(4.5, floor + 1, 2.5));
        pair.second().teleportTo(beck.x, beck.y, beck.z);
        var otherOnline = GameTestSupport.onlinePlayer(h, "focus-other", 8, floor + 1, 8, true);
        ServerPlayer other = otherOnline.player();
        CompanionEntity otherBody =
                CompanionManager.get(h.getLevel().getServer()).summon(other);
        Script otherScript = new Script("other answer");
        sessions.setGatewayOverride(otherBody.companionId().orElseThrow(), otherScript);
        sessions.setSpeakerWrapper(otherBody.companionId().orElseThrow(), real -> new RecordingSpeaker());

        speak(h, pair.owner(), pair.first().getName().getString() + " the vault code is 42");
        boolean[] typed = {false};
        boolean[] otherSpoke = {false};
        h.succeedWhen(() -> {
            if (!typed[0]) {
                if (carrying(firstScript.requests, "the vault code is 42") != 1L) return;
                ChatRouter.onChat(runtime(h), pair.owner(), "Yes, do that");
                typed[0] = true;
                return;
            }
            if (!otherSpoke[0]) {
                h.assertValueEqual(
                        carrying(firstScript.requests, "Yes, do that"),
                        0L,
                        "public chat must not continue the private voice focus on Ada");
                h.assertValueEqual(
                        carrying(secondScript.requests, "Yes, do that"),
                        1L,
                        "public chat opens its own conversation on the nearer body");
                h.assertTrue(
                        secondScript.requests.stream()
                                .flatMap(List::stream)
                                .noneMatch(message -> message.text().contains("vault code")),
                        "public chat history must not contain the private voice line");
                speak(h, other, "Yes, do that");
                otherSpoke[0] = true;
                return;
            }
            h.assertValueEqual(
                    carrying(otherScript.requests, "Yes, do that"),
                    1L,
                    "another player's line reaches their own nearby companion");
            h.assertValueEqual(
                    carrying(firstScript.requests, "Yes, do that"),
                    0L,
                    "another player's turn cannot use the owner's focus");
            h.assertValueEqual(
                    carrying(secondScript.requests, "Yes, do that"),
                    1L,
                    "another player's turn cannot continue the owner's public focus");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 500)
    public void ownerCrewFollowOrderMakesFollowersTrailTheLeader(GameTestHelper h) {
        int floor = 168;
        GameTestSupport.platformAt(h, floor, 16);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "crew-follow-owner", 2, floor + 1, 2, true);
        ServerPlayer owner = ownerOnline.player();
        ServerRuntime runtime = runtime(h);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        String tag = owner.getUUID().toString().substring(0, 4);
        CompanionEntity leader = manager.summon(owner);
        var secondCreate = manager.create(owner, "FS-" + tag);
        h.assertTrue(
                secondCreate.created(),
                "second created: " + secondCreate.reason().orElse("ok") + " name=" + secondCreate.name());
        CompanionEntity second = secondCreate.body().orElseThrow();
        var thirdCreate = manager.create(owner, "FT-" + tag);
        h.assertTrue(
                thirdCreate.created(),
                "third created: " + thirdCreate.reason().orElse("ok") + " name=" + thirdCreate.name());
        CompanionEntity third = thirdCreate.body().orElseThrow();
        placeAt(h, leader, 4.5, floor + 1, 4.5);
        placeAt(h, second, 5.5, floor + 1, 4.5);
        placeAt(h, third, 6.5, floor + 1, 4.5);
        CompanionId leaderId = leader.companionId().orElseThrow();
        CompanionId thirdId = third.companionId().orElseThrow();

        ChatRouter.onChat(runtime, owner, "everyone follow the leader");

        boolean[] promoted = {false};
        h.succeedWhen(() -> {
            FollowTask secondTask = activeFollow(second);
            FollowTask thirdTask = activeFollow(third);
            h.assertTrue(secondTask != null && thirdTask != null, "both followers received a follow order");
            h.assertTrue(secondTask.leaderRole() && thirdTask.leaderRole(), "the order names the leader role");
            h.assertValueEqual(secondTask.targetCompanion(), leaderId, "the same leader is resolved");
            h.assertTrue(
                    !(leader.currentTask() instanceof FollowTask follow && follow.leaderRole()),
                    "the leader never follows itself");
            if (!promoted[0]) {
                // While the leader walks, both followers close the gap to it rather than trailing the owner.
                placeAt(h, leader, 10.5, floor + 1, 8.5);
                promoted[0] = true;
                return;
            }
            if (second.position().distanceTo(leader.position()) > 4.5
                    || third.position().distanceTo(leader.position()) > 4.5) {
                return;
            }
            // Promoting a follower to leader ends that follower's role follow and re-targets the others live.
            manager.promote(owner.getUUID(), thirdId);
            h.runAfterDelay(30, () -> {
                h.assertTrue(
                        !(third.currentTask() instanceof FollowTask follow && follow.leaderRole()),
                        "the promoted leader stopped following the leader role");
                h.assertTrue(
                        second.currentTask() instanceof FollowTask follow && follow.leaderRole(),
                        "the remaining follower keeps tracking the leader role");
                placeAt(h, third, 10.5, floor + 1, 3.5);
                h.succeedWhen(() -> h.assertTrue(
                        second.position().distanceTo(third.position()) <= 5.0,
                        "the role follower trails the newly promoted leader; at " + second.position()));
            });
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void leaderOrdersNearbyTeammatesToFollowAndRefusesOutsideItsRole(GameTestHelper h) {
        int floor = 184;
        GameTestSupport.platformAt(h, floor, 16);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "leader-follow-owner", 2, floor + 1, 2, true);
        ServerPlayer owner = ownerOnline.player();
        ServerRuntime runtime = runtime(h);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        String tag = owner.getUUID().toString().substring(0, 4);
        CompanionEntity leader = manager.summon(owner);
        CompanionEntity second = manager.create(owner, "LS-" + tag).body().orElseThrow();
        CompanionEntity third = manager.create(owner, "LT-" + tag).body().orElseThrow();
        placeAt(h, leader, 4.5, floor + 1, 4.5);
        placeAt(h, second, 5.5, floor + 1, 4.5);
        placeAt(h, third, 6.5, floor + 1, 4.5);
        h.assertTrue(
                manager.rename(owner.getUUID(), second.companionId().orElseThrow(), "S-" + tag)
                        instanceof CompanionControlResult.Ok,
                "second keeps a unique name");
        ToolResult denied = runTeamTool(runtime, second, owner, "lead_follow", "{\"name\":\"S-" + tag + "\"}");
        h.assertTrue(denied.error(), "a non-leader cannot order a follow");
        h.assertTrue(
                denied.content().contains("only the owner's leader"),
                "the authority refusal names the leader role: " + denied.content());

        ToolResult missing = runTeamTool(runtime, leader, owner, "lead_follow", "{\"name\":\"Ghost-" + tag + "\"}");
        h.assertTrue(missing.error(), "an unknown teammate is refused");
        h.assertTrue(
                missing.content().contains("Ghost-" + tag),
                "the refusal names the missing companion: " + missing.content());

        placeAt(h, third, 230.5, floor + 1, 4.5);
        ToolResult far = runTeamTool(runtime, leader, owner, "lead_follow", "{\"name\":\"T-" + tag + "\"}");
        // The body has its own roster name unless renamed; find its actual name for the call.
        if (far.content().contains("no companion of the owner is called")) {
            String thirdName = manager.roster()
                    .roster()
                    .entry(third.companionId().orElseThrow())
                    .map(dev.friendai.foundation.companion.CompanionRoster.Entry::name)
                    .orElse("");
            far = runTeamTool(runtime, leader, owner, "lead_follow", "{\"name\":\"" + thirdName + "\"}");
            h.assertTrue(
                    far.error() && far.content().contains("out of earshot"),
                    "an out-of-hearing teammate is refused by name: " + far.content());
        } else {
            h.assertTrue(
                    far.error() && far.content().contains("out of earshot"),
                    "an out-of-hearing teammate is refused: " + far.content());
        }
        placeAt(h, third, 6.5, floor + 1, 4.5);

        ToolResult ok = runTeamTool(runtime, leader, owner, "lead_follow", "{\"message\":\"Stay close to me.\"}");
        h.assertFalse(ok.error(), "the leader can order nearby teammates: " + ok.content());
        h.succeedWhen(() -> {
            FollowTask secondTask = activeFollow(second);
            FollowTask thirdTask = activeFollow(third);
            h.assertTrue(secondTask != null && thirdTask != null, "both nearby teammates started following");
            h.assertTrue(secondTask.leaderRole() && thirdTask.leaderRole(), "the order targets the leader role");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 240)
    public void oneCompanionFollowsANamedLeaderAndFollowMeRestoresOwnerFollowing(GameTestHelper h) {
        int floor = 186;
        GameTestSupport.platformAt(h, floor, 16);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "named-follow-owner", 2, floor + 1, 2, true);
        ServerPlayer owner = ownerOnline.player();
        ServerRuntime runtime = runtime(h);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        String tag = owner.getUUID().toString().substring(0, 4);
        CompanionEntity leader = manager.summon(owner);
        CompanionEntity second = manager.create(owner, "TS-" + tag).body().orElseThrow();
        placeAt(h, leader, 4.5, floor + 1, 4.5);
        placeAt(h, second, 6.5, floor + 1, 4.5);
        String secondName = "FS-" + tag;
        String leaderName = "FollowLead-" + tag;
        h.assertTrue(
                manager.rename(owner.getUUID(), second.companionId().orElseThrow(), secondName)
                        instanceof CompanionControlResult.Ok,
                "the follower has a unique name");
        h.assertTrue(
                manager.rename(owner.getUUID(), leader.companionId().orElseThrow(), leaderName)
                        instanceof CompanionControlResult.Ok,
                "the leader has a unique name");
        CompanionId leaderId = leader.companionId().orElseThrow();

        ChatRouter.onChat(runtime, owner, secondName + ", follow " + leaderName);

        h.succeedWhen(() -> {
            FollowTask task = activeFollow(second);
            if (task == null) return;
            h.assertValueEqual(task.targetCompanion(), leaderId, "the named leader is the fixed follow target");
            h.assertFalse(task.leaderRole(), "a named companion is not the leader role");
            ChatRouter.onChat(runtime, owner, secondName + ", follow me");
            h.runAfterDelay(
                    20,
                    () -> h.succeedWhen(() -> {
                        FollowTask restored = activeFollow(second);
                        h.assertTrue(restored != null, "follow me starts following the owner");
                        h.assertValueEqual(restored.targetCompanion(), null, "follow me clears the teammate target");
                        h.assertFalse(restored.leaderRole(), "follow me is ordinary owner following");
                    }));
        });
    }

    /**
     * The companion menu sets each body's own follow target, persists it across its ordinary work, moves each body
     * toward its distinct target, tracks a promoted leader, stops on stay and refuses self targets and cycles.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1400)
    public void menuFollowTargetsSetDistinctTargetsAndRefuseSelfCyclesAndStay(GameTestHelper h) {
        int floor = 188;
        GameTestSupport.platformAt(h, floor, 16);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "menu-target-owner", 2, floor + 1, 2, true);
        ServerPlayer owner = ownerOnline.player();
        ServerRuntime runtime = runtime(h);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        String tag = owner.getUUID().toString().substring(0, 4);
        CompanionEntity leader = manager.summon(owner);
        CompanionEntity followerA = manager.create(owner, "MA-" + tag).body().orElseThrow();
        CompanionEntity followerB = manager.create(owner, "MB-" + tag).body().orElseThrow();
        String followerAName = followerA.getName().getString();
        String followerBName = followerB.getName().getString();
        CompanionId leaderId = leader.companionId().orElseThrow();
        CompanionId aId = followerA.companionId().orElseThrow();
        CompanionId bId = followerB.companionId().orElseThrow();
        placeAt(h, leader, 10.5, floor + 1, 10.5);
        placeAt(h, followerA, 5.5, floor + 1, 8.5);
        placeAt(h, followerB, 2.5, floor + 1, 12.5);
        Vec3 startA = h.absoluteVec(new Vec3(5.5, floor + 1, 8.5));
        Vec3 startB = h.absoluteVec(new Vec3(2.5, floor + 1, 12.5));
        runtime.sessions().debug().subscribe(owner.getUUID());

        runtime.debugStream().selectCompanion(runtime, owner.getUUID(), aId);
        TestMenuRequests.handle(owner, new dev.friendai.protocol.control.ControlRequest.SetFollowTarget("leader"));
        runtime.debugStream().selectCompanion(runtime, owner.getUUID(), bId);
        TestMenuRequests.handle(
                owner, new dev.friendai.protocol.control.ControlRequest.SetFollowTarget("companion:" + aId));
        h.assertValueEqual(
                followerA.explicitFollowTarget().orElse(null),
                dev.friendai.agent.chat.FollowTargetSetting.LEADER_SETTING,
                "follower A follows the leader role");
        h.assertValueEqual(
                followerB.explicitFollowTarget().orElse(null),
                dev.friendai.agent.chat.FollowTargetSetting.named(aId),
                "follower B follows the named companion");
        h.assertValueEqual(
                dev.friendai.server.net.SnapshotBuilder.build(runtime, owner, aId, 0)
                        .followTarget(),
                "leader",
                "the menu snapshot shows the leader selection");
        h.assertTrue(
                dev.friendai.server.net.SnapshotBuilder.build(runtime, owner, bId, 0)
                        .followTarget()
                        .startsWith("companion:" + aId + "|" + followerAName),
                "the menu snapshot names the selected companion");

        int[] phase = {0};
        h.succeedWhen(() -> {
            if (phase[0] == 0) {
                FollowTask aTask = activeFollow(followerA);
                FollowTask bTask = activeFollow(followerB);
                if (aTask == null || bTask == null) {
                    h.assertTrue(
                            false,
                            "waiting for both default follow tasks: A=" + followerA.currentTask() + " B="
                                    + followerB.currentTask());
                    return;
                }
                h.assertTrue(aTask.leaderRole(), "A tracks the leader role");
                h.assertTrue(
                        !bTask.leaderRole() && aId.equals(bTask.targetCompanion()), "B follows the named companion A");
                // Moving the leader away makes A walk toward it and B follow the moving A.
                placeAt(h, leader, 12.5, floor + 1, 2.5);
                phase[0] = 1;
                h.assertTrue(false, "waiting for both followers to move");
                return;
            }
            if (phase[0] == 1) {
                double aMoved = followerA.position().distanceTo(startA);
                double bMoved = followerB.position().distanceTo(startB);
                if (aMoved < 1.0 || bMoved < 0.5) {
                    h.assertTrue(
                            false, "waiting for both followers to walk: A moved " + aMoved + ", B moved " + bMoved);
                    return;
                }
                runtime.debugStream().selectCompanion(runtime, owner.getUUID(), bId);
                TestMenuRequests.handle(
                        owner, new dev.friendai.protocol.control.ControlRequest.SetFollowTarget("stay"));
                h.assertValueEqual(
                        followerB.explicitFollowTarget().orElse(null),
                        dev.friendai.agent.chat.FollowTargetSetting.STAY_SETTING,
                        "B's explicit stay choice is stored");
                manager.promote(owner.getUUID(), bId);
                placeAt(h, followerB, 12.5, floor + 1, 12.5);
                phase[0] = 2;
                h.assertTrue(false, "waiting for the stayed promoted leader and A's new leader target");
                return;
            }
            if (phase[0] == 2) {
                FollowTask aTask = activeFollow(followerA);
                boolean bFollows = activeFollow(followerB) != null;
                if (bFollows || aTask == null || !aTask.leaderRole()) {
                    h.assertTrue(
                            false,
                            "waiting for A's leader-role follow and B's stay: aTask=" + aTask + " bFollows="
                                    + bFollows);
                    return;
                }
                if (followerA.position().distanceTo(followerB.position()) > 5.0) {
                    h.assertTrue(false, "waiting for A to walk toward the promoted leader");
                    return;
                }
                // Self target and a cycle through B -> A are refused; each keeps its previous choice.
                runtime.debugStream().selectCompanion(runtime, owner.getUUID(), aId);
                TestMenuRequests.handle(
                        owner, new dev.friendai.protocol.control.ControlRequest.SetFollowTarget("companion:" + aId));
                h.assertValueEqual(
                        followerA.explicitFollowTarget().orElse(null),
                        dev.friendai.agent.chat.FollowTargetSetting.LEADER_SETTING,
                        "a self target is refused and A keeps the leader role");
                runtime.debugStream().selectCompanion(runtime, owner.getUUID(), bId);
                TestMenuRequests.handle(
                        owner, new dev.friendai.protocol.control.ControlRequest.SetFollowTarget("companion:" + aId));
                h.assertValueEqual(
                        followerB.explicitFollowTarget().orElse(null),
                        dev.friendai.agent.chat.FollowTargetSetting.STAY_SETTING,
                        "a follow cycle A -> B -> A is refused and B keeps stay; leaderId=" + leaderId);
                // Choices survive an ordinary work stop and a fresh default-follow activation.
                followerA.executionCoordinator().stop("simulated reload");
                followerB.executionCoordinator().stop("simulated reload");
                runtime.sessions().debug().unsubscribe(owner.getUUID());
                phase[0] = 3;
                h.assertTrue(
                        false,
                        "waiting for the stored leader choice to restart default follow; names A=" + followerAName
                                + " B=" + followerBName);
                return;
            }
            if (phase[0] == 3) {
                FollowTask restored = activeFollow(followerA);
                h.assertTrue(
                        restored != null && restored.leaderRole(),
                        "the stored leader-role choice restarts after reload");
                FollowTask stayed = activeFollow(followerB);
                h.assertTrue(stayed == null, "B's stored stay keeps it from following again");
                phase[0] = 4;
            }
        });
    }

    /**
     * A promoted leader's stored leader-role choice is terminal stay in cycle detection, so siblings can follow it
     * explicitly or auto-regroup; a retired named target ends quiet follow and falls back; two leader-role followers
     * built through different paths share the same formation and lag handling.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1400)
    public void followTargetResolutionHandlesPromotionDismissalAndRoleGrouping(GameTestHelper h) {
        int floor = 204;
        GameTestSupport.platformAt(h, floor, 16);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "follow-resolution-owner", 2, floor + 1, 2, true);
        ServerPlayer owner = ownerOnline.player();
        ServerRuntime runtime = runtime(h);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        String tag = owner.getUUID().toString().substring(0, 4);
        CompanionEntity leader = manager.summon(owner);
        CompanionEntity followerA = manager.create(owner, "RA-" + tag).body().orElseThrow();
        CompanionEntity followerB = manager.create(owner, "RB-" + tag).body().orElseThrow();
        CompanionEntity followerC = manager.create(owner, "RC-" + tag).body().orElseThrow();
        CompanionEntity followerD = manager.create(owner, "RD-" + tag).body().orElseThrow();
        CompanionEntity dismissed = manager.create(owner, "RE-" + tag).body().orElseThrow();
        CompanionId aId = followerA.companionId().orElseThrow();
        CompanionId bId = followerB.companionId().orElseThrow();
        CompanionId cId = followerC.companionId().orElseThrow();
        CompanionId dId = followerD.companionId().orElseThrow();
        CompanionId eId = dismissed.companionId().orElseThrow();
        placeAt(h, leader, 8.5, floor + 1, 8.5);
        placeAt(h, followerA, 5.5, floor + 1, 8.5);
        placeAt(h, followerB, 3.5, floor + 1, 8.5);
        placeAt(h, followerC, 12.5, floor + 1, 12.5);
        placeAt(h, followerD, 12.5, floor + 1, 14.5);
        placeAt(h, dismissed, 10.5, floor + 1, 14.5);
        runtime.sessions().debug().subscribe(owner.getUUID());

        // A stores the leader role, then is promoted: the stored role choice makes A the leader, not a cycle.
        runtime.debugStream().selectCompanion(runtime, owner.getUUID(), aId);
        TestMenuRequests.handle(owner, new dev.friendai.protocol.control.ControlRequest.SetFollowTarget("leader"));
        h.assertValueEqual(
                followerA.explicitFollowTarget().orElse(null),
                dev.friendai.agent.chat.FollowTargetSetting.LEADER_SETTING,
                "A stores the leader role before the promotion");
        manager.promote(owner.getUUID(), aId);
        runtime.debugStream().selectCompanion(runtime, owner.getUUID(), bId);
        TestMenuRequests.handle(
                owner, new dev.friendai.protocol.control.ControlRequest.SetFollowTarget("companion:" + aId));
        h.assertValueEqual(
                followerB.explicitFollowTarget().orElse(null),
                dev.friendai.agent.chat.FollowTargetSetting.named(aId),
                "a sibling can choose the promoted leader even though its stored choice is the leader role");
        followerC.setAutoRegroupLeader(aId);
        h.assertValueEqual(
                followerC.autoRegroupLeader(),
                aId,
                "auto-regroup to the promoted leader is not refused as a false cycle");

        // D follows E by name; dismissing E ends the quiet follow and falls back to owner following.
        runtime.debugStream().selectCompanion(runtime, owner.getUUID(), dId);
        TestMenuRequests.handle(
                owner, new dev.friendai.protocol.control.ControlRequest.SetFollowTarget("companion:" + eId));

        int[] phase = {0};
        h.succeedWhen(() -> {
            if (phase[0] == 0) {
                FollowTask dTask = activeFollow(followerD);
                if (dTask == null || !eId.equals(dTask.targetCompanion())) {
                    h.assertTrue(false, "waiting for D's quiet named follow: " + followerD.currentTask());
                    return;
                }
                h.assertTrue(manager.dismiss(owner, eId), "the named target is dismissed");
                phase[0] = 1;
                h.assertTrue(false, "waiting for D's fallback after dismissal");
                return;
            }
            if (phase[0] == 1) {
                FollowTask fallback = activeFollow(followerD);
                if (fallback != null && eId.equals(fallback.targetCompanion())) {
                    h.assertTrue(false, "waiting for the retired-target follow to end");
                    return;
                }
                if (followerD.explicitFollowTarget().isPresent()) {
                    h.assertTrue(false, "waiting for the stale named choice to be cleared");
                    return;
                }
                if (fallback == null || fallback.targetCompanion() != null || fallback.leaderRole()) {
                    h.assertTrue(false, "waiting for D to fall back to owner following: " + followerD.currentTask());
                    return;
                }
                // Two leader-role followers built differently: default-path (null target id) and tool path.
                followerB.setFollowTarget(dev.friendai.agent.chat.FollowTargetSetting.LEADER_SETTING);
                ToolResult started = runTeamTool(runtime, followerC, owner, "follow_player", "{\"name\":\"leader\"}");
                h.assertFalse(started.error(), "the tool-path leader follow starts: " + started.content());
                phase[0] = 2;
                h.assertTrue(false, "waiting for both role followers");
                return;
            }
            if (phase[0] == 2) {
                FollowTask bTask = activeFollow(followerB);
                FollowTask cTask = activeFollow(followerC);
                if (bTask == null || cTask == null || !bTask.leaderRole() || !cTask.leaderRole()) {
                    h.assertTrue(
                            false,
                            "waiting for both leader-role followers: B=" + followerB.currentTask()
                                    + " bRole=" + (bTask != null && bTask.leaderRole()) + " bTarget="
                                    + (bTask == null ? null : bTask.targetCompanion()) + " Bexplicit="
                                    + followerB.explicitFollowTarget().orElse(null) + " C="
                                    + followerC.currentTask() + " cRole="
                                    + (cTask != null && cTask.leaderRole()) + " cTarget="
                                    + (cTask == null ? null : cTask.targetCompanion()));
                    return;
                }
                if (cTask.targetCompanion() == null) {
                    h.assertTrue(false, "the tool-path follow should carry the resolved leader id");
                    return;
                }
                // Put C far behind the stationary leader while B stays beside it: B must regroup-wait for C.
                placeAt(h, followerA, 14.5, floor + 1, 14.5);
                placeAt(h, followerB, 13.5, floor + 1, 14.5);
                placeAt(h, followerC, 1.5, floor + 1, 1.5);
                phase[0] = 3;
                h.assertTrue(false, "waiting for the shared role-follower lag handling");
                return;
            }
            if (phase[0] == 3) {
                FollowTask bTask = activeFollow(followerB);
                if (bTask == null) {
                    h.assertTrue(false, "waiting for B's role follow during the lag wait");
                    return;
                }
                String status = bTask.debugStatus();
                if (!status.contains("regrouping") && !status.contains("separated")) {
                    h.assertTrue(false, "waiting for B to wait on its lagging role-follower sibling: " + status);
                    return;
                }
                h.assertTrue(true, "role followers built through different paths share lag handling: " + status);
                phase[0] = 4;
            }
        });
    }

    private static void placeAt(GameTestHelper h, CompanionEntity body, double x, double y, double z) {
        Vec3 at = h.absoluteVec(new Vec3(x, y, z));
        body.teleportTo(at.x, at.y, at.z);
    }

    private static FollowTask activeFollow(CompanionEntity body) {
        return body.currentTask() instanceof FollowTask follow && "follow".equals(follow.type()) ? follow : null;
    }

    private static ToolResult runTeamTool(
            ServerRuntime runtime, CompanionEntity speaker, ServerPlayer owner, String tool, String argsJson) {
        com.google.gson.JsonObject args =
                com.google.gson.JsonParser.parseString(argsJson).getAsJsonObject();
        ToolCall call = new ToolCall("test", tool, args, args.toString(), null);
        Caller caller = new Caller(owner.getUUID(), owner.getName().getString(), AccessLevel.OWNER);
        return runtime.sessions().runTool(speaker, call, caller);
    }

    // ---- helpers -----------------------------------------------------------------------------------------------

    /**
     * One spoken transcript through the real server entry point. The connection itself is not negotiated in a
     * GameTest, so the acknowledgement frame is dropped; routing and delivery still run on the server thread.
     */
    private static void speak(GameTestHelper h, ServerPlayer speaker, String text) {
        var runtime = runtime(h);
        runtime.protocolConnections().voiceLimiter().forget(speaker.getUUID());
        VoiceTranscriptHandler.handle(new AuthenticatedRequestContext(speaker, UUID.randomUUID(), 1, runtime), text);
    }

    private static List<String> selectionLog(GameTestHelper h, UUID owner) {
        return runtime(h).sessions().debug().logOf(owner).after(0, 300).stream()
                .map(entry -> entry.text())
                .filter(text -> text.contains("companion select"))
                .toList();
    }

    private static boolean drainContains(GameTestSupport.OnlinePlayer owner, String key) {
        return owner.drainSystemMessages().stream().anyMatch(message -> hasKey(message, key));
    }

    /** Requests whose last message contains the order, so a greeting of the body's own cannot inflate the count. */
    private static long carrying(List<List<Message>> requests, String text) {
        synchronized (requests) {
            return requests.stream()
                    .filter(request -> !request.isEmpty())
                    .filter(request -> request.get(request.size() - 1).text().contains(text))
                    .count();
        }
    }

    private static boolean hasKey(Component component, String key) {
        if (component.getContents() instanceof TranslatableContents translatable
                && translatable.getKey().equals(key)) {
            return true;
        }
        for (Component sibling : component.getSiblings()) {
            if (hasKey(sibling, key)) return true;
        }
        return false;
    }

    /** True when {@code body}'s session heard the line, read from the queued turn rather than from a reply. */
    private static boolean heard(ServerRuntime runtime, CompanionId id) {
        return runtime.sessions()
                .find(id)
                .map(session -> session.isThinking() || session.hasPendingWork())
                .orElse(false);
    }

    private static String currentTask(CompanionEntity companion) {
        return companion.executionCoordinator().current().map(Task::type).orElse("");
    }

    private static boolean running(CompanionEntity companion, long job) {
        var runner = companion.executionCoordinator();
        for (int i = 0;
                i < 5 && runner.activeJob().map(active -> active.id() != job).orElse(true);
                i++) runner.tick();
        return runner.activeJob().map(active -> active.id() == job).orElse(false);
    }

    private static long enqueueTrusted(CompanionEntity companion, UUID principal, Task task) {
        var runner = companion.executionCoordinator();
        runner.resume();
        return runner.enqueue(
                new QueuedStep(
                        task.type(),
                        new com.google.gson.JsonObject(),
                        null,
                        List.of(),
                        GuardAction.WAIT,
                        FailurePolicy.ASK,
                        1,
                        List.of(),
                        principal,
                        false),
                trustedStep(principal, task));
    }

    private static dev.friendai.task.plan.StepFactory trustedStep(UUID principal, Task task) {
        return new dev.friendai.task.plan.StepFactory() {
            @Override
            public Task create(TaskContext context) {
                return task;
            }

            @Override
            public boolean authorized(TaskContext context) {
                return context.currentCaller(principal).access().allows(AccessLevel.TRUSTED);
            }
        };
    }
}
