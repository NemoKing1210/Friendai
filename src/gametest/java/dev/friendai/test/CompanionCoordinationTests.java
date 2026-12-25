package dev.friendai.test;

import com.google.gson.JsonObject;
import dev.friendai.agent.coordination.HandoffRequest;
import dev.friendai.agent.coordination.HandoffRun;
import dev.friendai.agent.coordination.HelpRequest;
import dev.friendai.agent.coordination.TeamAssignment;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.execution.TaskDisposition;
import dev.friendai.execution.TaskWorkResult;
import dev.friendai.execution.queue.FailurePolicy;
import dev.friendai.execution.queue.Guard;
import dev.friendai.execution.queue.GuardAction;
import dev.friendai.execution.queue.Job;
import dev.friendai.execution.queue.JobQueue;
import dev.friendai.execution.queue.JobState;
import dev.friendai.execution.queue.PlanDefinition;
import dev.friendai.execution.queue.PlanFingerprint;
import dev.friendai.execution.queue.PlanNode;
import dev.friendai.execution.queue.PlanOptions;
import dev.friendai.execution.queue.QueuedStep;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolExecutor;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.coordination.minecraft.task.HandoffThrowTask;
import dev.friendai.features.memory.minecraft.tool.MemoryAccess;
import dev.friendai.features.mining.minecraft.tool.GatheringTools;
import dev.friendai.server.agent.chat.ChatRouter;
import dev.friendai.server.agent.coordination.ServerCoordination;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.server.execution.TaskEventSink;
import dev.friendai.server.net.CompanionRequestHandler;
import dev.friendai.server.runtime.ServerRuntime;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;

/**
 * Claims are derived from the other companion's live queue; help requests are bounded and decline cleanly. A team
 * order reaches two worker queues through the real tools once the assignment policy splits it.
 */
public class CompanionCoordinationTests {
    private static Job candidate(String tool, String item) {
        JsonObject args = new JsonObject();
        if (item != null) args.addProperty("item", item);
        return new Job(
                9_001,
                0,
                tool,
                args,
                0,
                false,
                9_001,
                JobState.PENDING,
                List.of(),
                GuardAction.WAIT,
                FailurePolicy.ASK,
                1,
                0,
                List.of(),
                "",
                0);
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void siblingClaimedBlockPositionsComeFromActiveTasks(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var owner = GameTestSupport.onlinePlayer(h, "sibling-pos", 2, 2, 2, true);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity first = manager.summon(owner.player());
        var second = manager.create(owner.player(), null);
        h.assertTrue(second.created(), "the sibling is created");
        CompanionEntity sibling = second.body().orElseThrow();
        BlockPos target = h.absolutePos(new BlockPos(6, 2, 6));
        h.setBlock(new BlockPos(6, 2, 6), Blocks.DIRT);
        sibling.executionCoordinator()
                .start(
                        new dev.friendai.features.mining.minecraft.task.MineBlockAtTask(target, false, 1, false),
                        "mine_block_at");
        h.assertTrue(
                runtime.coordination().claimedBlockPositions(first).contains(target),
                "an active sibling task's target is a claimed position");
        sibling.executionCoordinator().stop("test over");
        h.succeedWhen(() -> h.assertTrue(
                runtime.coordination().claimedBlockPositions(first).isEmpty(),
                "a stopped sibling task releases its claimed position"));
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void crewStockKeepsSiblingBagsDistinctAndCountsObservedStorage(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var owner = GameTestSupport.onlinePlayer(h, "crew-stock", 2, 2, 2, true);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity first = manager.summon(owner.player());
        CompanionEntity second =
                manager.create(owner.player(), "Carrier").body().orElseThrow();
        second.inventory().addItem(new ItemStack(Items.OAK_LOG, 5));
        BlockPos chest = h.absolutePos(new BlockPos(6, 2, 6));
        h.setBlock(new BlockPos(6, 2, 6), Blocks.CHEST);
        var container = (net.minecraft.world.Container) h.getLevel().getBlockEntity(chest);
        container.setItem(0, new ItemStack(Items.IRON_INGOT, 4));
        container.setChanged();
        dev.friendai.task.interact.ContainerAccess.recordContents(
                new TaskContext(second, h.getLevel()), chest, container);

        String stock = runtime.coordination()
                .crewStockSummary(owner.player().getUUID(), first.companionId().orElseThrow());
        h.assertTrue(stock.contains("Carrier") && stock.contains("5 minecraft:oak_log"), stock);
        h.assertTrue(stock.contains("4 minecraft:iron_ingot"), stock);
        h.assertTrue(stock.contains("distinct bags"), "stock is not folded into the observer's bag");
        h.assertValueEqual(first.inventory().countItem(Items.OAK_LOG), 0, "observer bag is unchanged");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aLeasedStationIsReservedFromSiblingClaimsUntilReleased(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var owner = GameTestSupport.onlinePlayer(h, "crew-station", 2, 2, 2, true);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity first = manager.summon(owner.player());
        CompanionEntity second = manager.create(owner.player(), "Cook").body().orElseThrow();
        BlockPos table = h.absolutePos(new BlockPos(6, 2, 6));
        second.stationLease()
                .keep(
                        dev.friendai.features.crafting.Station.CRAFTING_TABLE,
                        table.asLong(),
                        h.getLevel().getGameTime());
        h.assertTrue(
                runtime.coordination().claimedBlockPositions(first).contains(table),
                "a sibling's leased station is reserved while the lease is live");
        second.stationLease().release(dev.friendai.features.crafting.Station.CRAFTING_TABLE);
        h.assertFalse(
                runtime.coordination().claimedBlockPositions(first).contains(table),
                "releasing the station removes the reservation");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void coordinatedScoutsReceiveDistinctSectorHeadings(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var owner = GameTestSupport.onlinePlayer(h, "scout-sectors", 2, 2, 2, true);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity first = manager.summon(owner.player());
        CompanionEntity second =
                manager.create(owner.player(), "ScoutTwo").body().orElseThrow();
        int started = runtime.coordination().startScoutAssignments(owner.player(), "minecraft:oak_log", 1);
        h.assertValueEqual(2, started, "both free scouts received a distinct sector search");
        List<String> headings = new ArrayList<>();
        for (CompanionEntity scout : List.of(first, second)) {
            var job = scout.executionCoordinator().queue().jobs().stream()
                    .filter(candidate -> "search_resource".equals(candidate.tool()) && !JobQueue.terminal(candidate))
                    .findFirst()
                    .orElse(null);
            h.assertTrue(job != null, "each scout has a real search_resource job queued");
            headings.add(job.args().get("heading").getAsString());
        }
        h.assertTrue(
                headings.size() == 2 && !headings.get(0).equals(headings.get(1)), "headings are distinct: " + headings);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void sharedBaseAgendaNamesTheNextUnmetMilestoneFromRealFacilities(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var owner = GameTestSupport.onlinePlayer(h, "base-agenda", 2, 2, 2, true);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity companion = manager.summon(owner.player());
        var ownerId = owner.player().getUUID();
        String empty = runtime.coordination().baseAgendaSummary(ownerId);
        h.assertTrue(empty.contains("Shared base next:") && empty.contains("shelter"), empty);
        companion.inventory().addItem(new ItemStack(Items.BREAD, 4));
        BlockPos anchor = h.absolutePos(new BlockPos(5, 2, 5));
        h.setBlock(new BlockPos(5, 2, 5), Blocks.BED.white());
        h.setBlock(new BlockPos(6, 2, 5), Blocks.TORCH);
        h.setBlock(new BlockPos(7, 2, 5), Blocks.CHEST);
        h.setBlock(new BlockPos(4, 2, 5), Blocks.CRAFTING_TABLE);
        h.setBlock(new BlockPos(4, 2, 6), Blocks.FURNACE);
        var book = runtime.places().book(ownerId);
        for (String name : List.of("hut", "pantry")) {
            book.remember(
                    new dev.friendai.foundation.places.PlaceValues(
                            name,
                            name.equals("hut")
                                    ? dev.friendai.foundation.places.PlaceKind.HOUSE
                                    : dev.friendai.foundation.places.PlaceKind.STORAGE,
                            "",
                            "minecraft:overworld",
                            new dev.friendai.foundation.spatial.Pos(anchor.getX(), anchor.getY(), anchor.getZ()),
                            8,
                            java.util.Set.of(),
                            dev.friendai.foundation.places.PlaceSource.MANUAL,
                            ownerId,
                            "fixture",
                            1,
                            1),
                    h.getLevel().getGameTime());
        }
        String complete = runtime.coordination().baseAgendaSummary(ownerId);
        h.assertTrue(complete.contains("all core facilities are present"), complete);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void siblingClaimsExposeLiveSameOwnerTargetsAndDropWhenCleared(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var owner = GameTestSupport.onlinePlayer(h, "sibling-claim", 2, 2, 2, true);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity first = manager.summon(owner.player());
        var second = manager.create(owner.player(), null);
        h.assertTrue(
                second.created(), "the sibling is created: " + second.reason().orElse("ok"));
        CompanionEntity sibling = second.body().orElseThrow();
        var queue = sibling.executionCoordinator().queue();
        JsonObject work = new JsonObject();
        work.addProperty("item", "minecraft:iron_ore");
        queue.addPlan(
                "sibling work",
                List.of(new QueuedStep(
                        "mine_blocks", work, 0, List.of(), GuardAction.WAIT, FailurePolicy.ASK, 1, List.of())),
                PlanOptions.DEFAULT);
        h.assertTrue(
                runtime.coordination().claimedTargets(first, "mine_blocks").contains("minecraft:iron_ore"),
                "a live sibling target is visible as a claim");
        h.assertTrue(
                runtime.coordination().claimedTargets(first, "other_tool").isEmpty(),
                "another tool's target is not claimed");
        queue.clear();
        h.assertTrue(
                runtime.coordination().claimedTargets(first, "mine_blocks").isEmpty(),
                "clearing the sibling work drops the claim");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aLiveJobIsClaimedAcrossCompanionsAndHelpCanBeDeclined(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        ServerPlayer a =
                GameTestSupport.onlinePlayer(h, "coord-a", 2, 2, 2, true).player();
        ServerPlayer b =
                GameTestSupport.onlinePlayer(h, "coord-b", 5, 2, 5, true).player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        manager.summon(a);
        manager.summon(b);

        var queue =
                manager.find(a.getUUID()).orElseThrow().executionCoordinator().queue();
        queue.addPlan(
                "wait",
                List.of(new QueuedStep(
                        "wait", new JsonObject(), 0, List.of(), GuardAction.WAIT, FailurePolicy.ASK, 1, List.of())),
                PlanOptions.DEFAULT);

        var duplicate = runtime.coordination().duplicate(b.getUUID(), candidate("wait", null));
        h.assertTrue(duplicate.isPresent(), "the other companion's live wait claim must be found");
        h.assertValueEqual(duplicate.get().owner(), a.getUUID(), "the claim names its owner");
        h.assertTrue(
                runtime.coordination()
                        .duplicate(b.getUUID(), candidate("mine_blocks", "minecraft:stone"))
                        .isEmpty(),
                "a different tool is not a duplicate");

        long now = runtime.server().getTickCount();
        HelpRequest request = new HelpRequest(b.getUUID(), a.getUUID(), "bring 4 oak logs", now + 100);
        h.assertTrue(runtime.coordination().requestHelp(request), "one request is accepted");
        h.assertFalse(
                runtime.coordination().requestHelp(new HelpRequest(b.getUUID(), a.getUUID(), "again", now + 100)),
                "one open request per pair");
        h.assertValueEqual(runtime.coordination().openFor(a.getUUID(), now).size(), 1, "A sees one request");
        h.assertTrue(runtime.coordination().declineHelp(b.getUUID(), a.getUUID()), "decline removes it");
        h.assertTrue(runtime.coordination().openFor(a.getUUID(), now).isEmpty(), "no action after decline");
        h.succeed();
    }

    @GameTest(maxTicks = 40)
    public void aPlanPatchCanTargetARepeatBody(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        var owner =
                GameTestSupport.onlinePlayer(h, "repeat-owner", 2, 2, 2, true).player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        manager.summon(owner);
        var companion = manager.find(owner.getUUID()).orElseThrow();
        var one = new QueuedStep(
                "wait", new JsonObject(), null, List.of(), GuardAction.WAIT, FailurePolicy.ASK, 1, List.of());
        var repeat = new PlanNode.Repeat(List.of(new PlanNode.Action(one)), new Guard.OwnerOnline(), 2);
        long planId = companion
                .executionCoordinator()
                .queue()
                .addStructuredPlan("repeat plan", new PlanDefinition(List.of(repeat)), PlanOptions.DEFAULT);
        JsonObject args = new JsonObject();
        args.addProperty("plan", planId);
        args.addProperty(
                "expected", PlanFingerprint.of(companion.executionCoordinator().queue(), planId));
        args.addProperty("route", "0,3");
        args.addProperty("index", 0);
        args.addProperty("remove", 1);
        com.google.gson.JsonArray steps = new com.google.gson.JsonArray();
        JsonObject replacement = new JsonObject();
        replacement.addProperty("tool", "wait");
        replacement.addProperty("args", "{\"seconds\":3}");
        steps.add(replacement);
        args.add("steps", steps);
        var result = GameTestToolRegistry.create(companion, () -> 16, MemoryAccess.DISABLED)
                .bind(companion)
                .execute(
                        new dev.friendai.agent.llm.model.ToolCall("test", "plan_patch", args, args.toString(), null),
                        new Caller(owner.getUUID(), owner.getName().getString(), AccessLevel.OWNER));
        h.assertFalse(result.error(), result.content());
        var patched = (PlanNode.Repeat) companion
                .executionCoordinator()
                .queue()
                .plan(planId)
                .orElseThrow()
                .definition()
                .nodes()
                .getFirst();
        h.assertValueEqual(
                ((PlanNode.Action) patched.body().getFirst())
                        .step()
                        .args()
                        .get("seconds")
                        .getAsInt(),
                3,
                "the repeat body was patched");
        h.assertValueEqual(patched.maxIterations(), 2, "the repeat cap is preserved");
        h.succeed();
    }

    @GameTest(maxTicks = 40)
    public void aPlanPatchCanTargetAConditionalBranch(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        var owner =
                GameTestSupport.onlinePlayer(h, "branch-owner", 2, 2, 2, true).player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        manager.summon(owner);
        var companion = manager.find(owner.getUUID()).orElseThrow();
        var one = new QueuedStep(
                "wait", new JsonObject(), null, List.of(), GuardAction.WAIT, FailurePolicy.ASK, 1, List.of());
        var two = new QueuedStep(
                "wait", new JsonObject(), null, List.of(), GuardAction.WAIT, FailurePolicy.ASK, 1, List.of());
        var conditional = new PlanNode.Conditional(
                new Guard.OwnerOnline(), List.of(new PlanNode.Action(one)), List.of(new PlanNode.Action(two)));
        long planId = companion
                .executionCoordinator()
                .queue()
                .addStructuredPlan("branch plan", new PlanDefinition(List.of(conditional)), PlanOptions.DEFAULT);
        JsonObject args = new JsonObject();
        args.addProperty("plan", planId);
        args.addProperty(
                "expected", PlanFingerprint.of(companion.executionCoordinator().queue(), planId));
        args.addProperty("path", "step 1 → then #1");
        args.addProperty("remove", 1);
        com.google.gson.JsonArray steps = new com.google.gson.JsonArray();
        JsonObject replacement = new JsonObject();
        replacement.addProperty("tool", "wait");
        replacement.addProperty("args", "{\"seconds\":2}");
        steps.add(replacement);
        args.add("steps", steps);
        var result = GameTestToolRegistry.create(companion, () -> 16, MemoryAccess.DISABLED)
                .bind(companion)
                .execute(
                        new dev.friendai.agent.llm.model.ToolCall("test", "plan_patch", args, args.toString(), null),
                        new Caller(owner.getUUID(), owner.getName().getString(), AccessLevel.OWNER));
        h.assertFalse(result.error(), result.content());
        var patched = (PlanNode.Conditional) companion
                .executionCoordinator()
                .queue()
                .plan(planId)
                .orElseThrow()
                .definition()
                .nodes()
                .getFirst();
        h.assertValueEqual(
                ((PlanNode.Action) patched.thenNodes().getFirst())
                        .step()
                        .args()
                        .get("seconds")
                        .getAsInt(),
                2,
                "the then branch was patched");
        h.succeed();
    }

    @GameTest(maxTicks = 40)
    public void aPlanPatchNamesAnUnstartedStructuredPlan(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        var owner =
                GameTestSupport.onlinePlayer(h, "patch-owner", 2, 2, 2, true).player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        manager.summon(owner);
        var companion = manager.find(owner.getUUID()).orElseThrow();
        var step = new QueuedStep(
                "wait", new JsonObject(), null, List.of(), GuardAction.WAIT, FailurePolicy.ASK, 1, List.of());
        long planId = companion
                .executionCoordinator()
                .queue()
                .addStructuredPlan(
                        "patch plan", new PlanDefinition(List.of(new PlanNode.Action(step))), PlanOptions.DEFAULT);
        JsonObject args = new JsonObject();
        args.addProperty("plan", planId);
        args.addProperty(
                "expected", PlanFingerprint.of(companion.executionCoordinator().queue(), planId));
        args.addProperty("route", "");
        args.addProperty("index", 0);
        args.addProperty("remove", 1);
        com.google.gson.JsonArray steps = new com.google.gson.JsonArray();
        JsonObject replacement = new JsonObject();
        replacement.addProperty("tool", "wait");
        replacement.addProperty("args", "{\"seconds\":1}");
        steps.add(replacement);
        args.add("steps", steps);
        var result = GameTestToolRegistry.create(companion, () -> 16, MemoryAccess.DISABLED)
                .bind(companion)
                .execute(
                        new dev.friendai.agent.llm.model.ToolCall("test", "plan_patch", args, args.toString(), null),
                        new Caller(owner.getUUID(), owner.getName().getString(), AccessLevel.OWNER));
        h.assertFalse(result.error(), result.content());
        h.assertTrue(
                companion
                                .executionCoordinator()
                                .queue()
                                .plan(planId)
                                .orElseThrow()
                                .definition()
                        != null,
                "the structured plan keeps its definition");
        h.succeed();
    }

    @GameTest(maxTicks = 40)
    public void aReplanToolNamesAnExistingPlan(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        var owner =
                GameTestSupport.onlinePlayer(h, "replan-owner", 2, 2, 2, true).player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        manager.summon(owner);
        var companion = manager.find(owner.getUUID()).orElseThrow();
        long planId = companion
                .executionCoordinator()
                .queue()
                .addPlan(
                        "stalled plan",
                        List.of(new QueuedStep(
                                "wait",
                                new JsonObject(),
                                0,
                                List.of(),
                                GuardAction.WAIT,
                                FailurePolicy.ASK,
                                1,
                                List.of())),
                        PlanOptions.DEFAULT)
                .planId();
        JsonObject args = new JsonObject();
        args.addProperty("plan", planId);
        args.addProperty("reason", "missing pickaxe");
        ToolResult result = GameTestToolRegistry.create(companion, () -> 16, MemoryAccess.DISABLED)
                .bind(companion)
                .execute(
                        new dev.friendai.agent.llm.model.ToolCall("test", "replan_plan", args, args.toString(), null),
                        new Caller(owner.getUUID(), owner.getName().getString(), AccessLevel.OWNER));
        h.assertFalse(result.error(), result.content());
        h.assertFalse(result.content().contains("plan #"), result.content());
        h.assertTrue(result.content().contains("different approach"), result.content());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void aConsentedHandoffThrowsTheExactQuantityAndTheOtherPicksItUp(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        GameTestSupport.OnlinePlayer a = GameTestSupport.onlinePlayer(h, "handoff-a", 2, 2, 2, true);
        GameTestSupport.OnlinePlayer b = GameTestSupport.onlinePlayer(h, "handoff-b", 6, 2, 2, true);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity source = manager.summon(a.player());
        CompanionEntity target = manager.summon(b.player());
        // Both bodies stand at the meeting point with a gap the giver must close on foot before it throws.
        teleport(h, source, 2, 2, 2);
        teleport(h, target, 5, 2, 2);
        source.inventory().addItem(new ItemStack(Items.OAK_LOG, 10));
        ItemMatcher logs = ItemMatcher.parse("minecraft:oak_log").orElseThrow();

        JsonObject offer = new JsonObject();
        offer.addProperty("owner", b.player().getName().getString());
        offer.addProperty("item", "minecraft:oak_log");
        offer.addProperty("count", 6);
        offer.addProperty("x", source.blockPosition().getX());
        offer.addProperty("y", source.blockPosition().getY());
        offer.addProperty("z", source.blockPosition().getZ());
        ToolResult offered = GameTestToolRegistry.create(source, () -> 16, MemoryAccess.DISABLED)
                .bind(source)
                .execute(
                        new ToolCall("test", "offer_handoff", offer, offer.toString(), null),
                        new Caller(a.id(), a.player().getName().getString(), AccessLevel.OWNER));
        h.assertFalse(offered.error(), offered.content());
        h.assertValueEqual(
                runtime.coordination()
                        .openHandoffsFor(b.id(), runtime.coordination().clock())
                        .size(),
                1,
                "one open handoff");

        JsonObject accept = new JsonObject();
        accept.addProperty("owner", a.player().getName().getString());
        ToolResult accepted = GameTestToolRegistry.create(target, () -> 16, MemoryAccess.DISABLED)
                .bind(target)
                .execute(
                        new ToolCall("test", "accept_handoff", accept, accept.toString(), null),
                        new Caller(b.id(), b.player().getName().getString(), AccessLevel.OWNER));
        h.assertFalse(accepted.error(), accepted.content());
        h.assertTrue(
                runtime.coordination()
                        .openHandoffsFor(b.id(), runtime.coordination().clock())
                        .isEmpty(),
                "the offer is consumed when the physical attempt starts");
        // Nothing has moved yet: the giving companion still walks over with its stock.
        h.assertValueEqual(
                InventoryOps.count(source.inventory(), logs), 10, "the source keeps its stock until it throws");
        h.assertValueEqual(
                InventoryOps.count(target.inventory(), logs), 0, "the target bag is untouched before pickup");

        boolean[] retried = {false};
        TaskTrace.of(h, source.executionCoordinator(), source).succeedWhen(() -> {
            source.executionCoordinator().tick();
            target.executionCoordinator().tick();
            h.assertValueEqual(
                    InventoryOps.count(target.inventory(), logs), 6, "the other companion picked up exactly six");
            h.assertValueEqual(InventoryOps.count(source.inventory(), logs), 4, "the source paid exactly six once");
            h.assertTrue(
                    h.getLevel()
                            .getEntitiesOfClass(
                                    ItemEntity.class,
                                    source.getBoundingBox().inflate(12),
                                    e -> e.getItem().is(Items.OAK_LOG))
                            .isEmpty(),
                    "no handover log stayed on the ground");
            if (!retried[0]) {
                ToolResult again = call(target, b.player(), "accept_handoff", accept);
                h.assertTrue(again.error(), "a consumed handoff cannot be replayed");
                retried[0] = true;
            }
            h.assertValueEqual(InventoryOps.count(source.inventory(), logs), 4, "a retry does not move more");
            h.assertValueEqual(InventoryOps.count(target.inventory(), logs), 6, "a retry does not move more");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void handoffFailuresKeepBothInventoriesAndTheOffer(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var runtime = GameTestSupport.runtime(h);
        var a = GameTestSupport.onlinePlayer(h, "transfer-from", 2, 2, 2, true);
        var b = GameTestSupport.onlinePlayer(h, "transfer-to", 5, 2, 2, true);
        var source = runtime.companions().summon(a.player());
        var target = runtime.companions().summon(b.player());
        teleport(h, source, 2, 2, 2);
        teleport(h, target, 4, 2, 2);
        long now = runtime.coordination().clock();
        var pos = source.blockPosition();
        var logs = ItemMatcher.parse("minecraft:oak_log").orElseThrow();
        var offer = new HandoffRequest(
                a.id(),
                b.id(),
                "minecraft:oak_log",
                6,
                h.getLevel().dimension().identifier().toString(),
                pos.getX(),
                pos.getY(),
                pos.getZ(),
                now + 100);
        h.assertTrue(runtime.coordination().offerHandoff(offer), "offer is open");

        var accept = new JsonObject();
        accept.addProperty("owner", a.player().getName().getString());
        source.inventory().setItem(0, new ItemStack(Items.OAK_LOG, 4));
        h.assertTrue(call(target, b.player(), "accept_handoff", accept).error(), "short stock refuses");
        h.assertTrue(
                runtime.coordination().openHandoffsFor(b.id(), now).contains(offer), "short stock retains the offer");
        h.assertValueEqual(InventoryOps.count(source.inventory(), logs), 4, "short stock moves nothing");
        h.assertValueEqual(InventoryOps.count(target.inventory(), logs), 0, "target gets nothing on short stock");

        source.inventory().setItem(0, new ItemStack(Items.OAK_LOG, 10));
        for (int slot = 0; slot < target.inventory().getContainerSize(); slot++) {
            target.inventory().setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
        }
        h.assertTrue(call(target, b.player(), "accept_handoff", accept).error(), "full inventory refuses");
        h.assertValueEqual(InventoryOps.count(source.inventory(), logs), 10, "full inventory leaves the source alone");
        h.assertValueEqual(InventoryOps.count(target.inventory(), logs), 0, "full inventory gets nothing");

        ItemStack named = new ItemStack(Items.OAK_LOG, 62);
        named.set(DataComponents.CUSTOM_NAME, Component.literal("Kept separate"));
        target.inventory().setItem(0, named);
        target.inventory().setItem(1, new ItemStack(Items.OAK_LOG, 61));
        h.assertTrue(
                call(target, b.player(), "accept_handoff", accept).error(),
                "a free slot is needed beside two full named stacks");
        h.assertValueEqual(InventoryOps.count(source.inventory(), logs), 10, "partial room moves nothing");
        h.assertValueEqual(InventoryOps.count(target.inventory(), logs), 123, "neither destination stack changes");
        h.assertTrue(
                runtime.coordination().openHandoffsFor(b.id(), now).contains(offer),
                "capacity refusals retain the offer");

        target.inventory().setItem(1, new ItemStack(Items.OAK_LOG, 57));
        h.assertFalse(
                call(target, b.player(), "accept_handoff", accept).error(),
                "freeing enough compatible space allows retry");
        h.assertTrue(call(target, b.player(), "accept_handoff", accept).error(), "successful attempt cannot replay");
        TaskTrace.of(h, source.executionCoordinator(), source).succeedWhen(() -> {
            source.executionCoordinator().tick();
            target.executionCoordinator().tick();
            h.assertValueEqual(source.inventory().getItem(0).getCount(), 4, "source paid exactly six");
            h.assertValueEqual(InventoryOps.count(target.inventory(), logs), 125, "target picked up exactly six");
            h.assertTrue(ItemStack.matches(target.inventory().getItem(0), named), "named stack stays separate");
        });
    }

    /** A creative giver refuses before the offer is consumed, so the same handoff can still be accepted later. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 60)
    public void creativeGiverRefusesWithoutEatingTheOffer(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var runtime = GameTestSupport.runtime(h.getLevel().getServer());
        var a = GameTestSupport.onlinePlayer(h, "creative-from", 2, 2, 2, true);
        var b = GameTestSupport.onlinePlayer(h, "creative-to", 5, 2, 2, true);
        var source = runtime.companions().summon(a.player());
        var target = runtime.companions().summon(b.player());
        source.inventory().setItem(0, new ItemStack(Items.OAK_LOG, 10));
        var pos = source.blockPosition();
        long now = runtime.coordination().clock();
        var offer = new HandoffRequest(
                a.id(),
                b.id(),
                "minecraft:oak_log",
                6,
                h.getLevel().dimension().identifier().toString(),
                pos.getX(),
                pos.getY(),
                pos.getZ(),
                now + 100);
        h.assertTrue(runtime.coordination().offerHandoff(offer), "offer is open");

        runtime.companionLife().setCreativeMode(a.id(), true);
        source.syncCreativeModePreference();
        h.assertTrue(source.creativeMode(), "the giving companion is in creative mode");
        var accept = new JsonObject();
        accept.addProperty("owner", a.player().getName().getString());
        h.assertTrue(call(target, b.player(), "accept_handoff", accept).error(), "creative mode refuses the throw");
        h.assertTrue(
                runtime.coordination().openHandoffsFor(b.id(), now).contains(offer),
                "the refusal leaves the offer open for a later acceptance");
        h.assertValueEqual(source.inventory().countItem(Items.OAK_LOG), 10, "the source paid nothing");
        h.assertTrue(
                !source.executionCoordinator().hasWork(),
                "no throw starts after the refusal: "
                        + source.executionCoordinator().currentToolName());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 60)
    public void handoffInAnotherDimensionRemainsOpen(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var runtime = GameTestSupport.runtime(h);
        var a = GameTestSupport.onlinePlayer(h, "wrong-from", 2, 2, 2, true);
        var b = GameTestSupport.onlinePlayer(h, "wrong-to", 5, 2, 2, true);
        var source = runtime.companions().summon(a.player());
        var target = runtime.companions().summon(b.player());
        long now = runtime.coordination().clock();
        var pos = source.blockPosition();
        HandoffRequest offer = new HandoffRequest(
                a.id(),
                b.id(),
                "minecraft:oak_log",
                6,
                "minecraft:the_nether",
                pos.getX(),
                pos.getY(),
                pos.getZ(),
                now + 100);
        source.inventory().setItem(0, new ItemStack(Items.OAK_LOG, 10));
        h.assertTrue(runtime.coordination().offerHandoff(offer), "offer is open");
        var accept = new JsonObject();
        accept.addProperty("owner", a.player().getName().getString());
        h.assertTrue(call(target, b.player(), "accept_handoff", accept).error(), "wrong dimension refuses");
        h.assertTrue(
                runtime.coordination().openHandoffsFor(b.id(), now).contains(offer),
                "dimension refusal retains the offer");
        h.assertValueEqual(target.inventory().getItem(0).getCount(), 0, "wrong world transfers nothing");
        h.assertValueEqual(source.inventory().getItem(0).getCount(), 10, "wrong world consumes nothing");
        runtime.coordination().declineHandoff(a.id(), b.id());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 60)
    public void onlyTheRecipientCanActOnTheExactVisibleRequest(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var runtime = GameTestSupport.runtime(h);
        var a = GameTestSupport.onlinePlayer(h, "notice-a", 2, 2, 2, true);
        var b = GameTestSupport.onlinePlayer(h, "notice-b", 5, 2, 2, true);
        var unrelated = GameTestSupport.onlinePlayer(h, "notice-c", 8, 2, 2, true);
        long now = runtime.coordination().clock();
        HelpRequest first = new HelpRequest(a.id(), b.id(), "bring four logs", now + 100);
        h.assertTrue(runtime.coordination().requestHelp(first), "one open help request");
        var notice = notice(b, "friendai.coordination.help");
        h.assertTrue(notice != null, "the recipient gets a help notice");
        h.assertTrue(notice(a, "friendai.coordination.help") == null, "the notice is not addressed to the sender");
        h.assertTrue(notice(unrelated, "friendai.coordination.help") == null, "the notice is private");
        String accept = action(notice, "accept");
        String decline = action(notice, "decline");
        command(unrelated.player(), accept);
        h.assertValueEqual(
                runtime.coordination().openFor(b.id(), now), List.of(first), "unrelated owners cannot accept");
        command(b.player(), "friendai coordination");
        h.assertTrue(notice(b, "friendai.coordination.help") != null, "listing shows the live request again");
        command(b.player(), decline);
        h.assertTrue(runtime.coordination().openFor(b.id(), now).isEmpty(), "recipient declines the request");
        HelpRequest second = new HelpRequest(a.id(), b.id(), "bring two planks", now + 100);
        h.assertTrue(runtime.coordination().requestHelp(second), "replacement opens");
        var replacement = notice(b, "friendai.coordination.help");
        h.assertTrue(replacement != null, "replacement has its own notice");
        command(b.player(), accept);
        h.assertValueEqual(
                runtime.coordination().openFor(b.id(), now),
                List.of(second),
                "old actions cannot accept a replacement");
        command(b.player(), action(replacement, "accept"));
        h.assertTrue(runtime.coordination().openFor(b.id(), now).isEmpty(), "recipient accepts the new request");
        h.assertTrue(notice(a, "friendai.coordination.help_accepted") != null, "source sees the decision");
        h.assertTrue(
                runtime.coordination().requestHelp(new HelpRequest(b.id(), a.id(), "bring string", now + 100)),
                "the other owner can ask in turn");
        var reverse = notice(a, "friendai.coordination.help");
        h.assertTrue(reverse != null, "either owner can discover a request");
        command(a.player(), action(reverse, "accept"));
        h.assertTrue(runtime.coordination().openFor(a.id(), now).isEmpty(), "the other owner can accept as recipient");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 120)
    public void liveHandoffNoticesAllowAnExplicitDecisionButNeverReplay(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var runtime = GameTestSupport.runtime(h);
        var a = GameTestSupport.onlinePlayer(h, "decide-from", 2, 2, 2, true);
        var b = GameTestSupport.onlinePlayer(h, "decide-to", 5, 2, 2, true);
        var source = runtime.companions().summon(a.player());
        var target = runtime.companions().summon(b.player());
        teleport(h, source, 2, 2, 2);
        teleport(h, target, 4, 2, 2);
        source.inventory().setItem(0, new ItemStack(Items.OAK_LOG, 10));
        long now = runtime.coordination().clock();
        var expiring = offer(a, b, source, now + 1);
        h.assertTrue(runtime.coordination().offerHandoff(expiring), "one short handoff");
        var expiredNotice = notice(b, "friendai.coordination.handoff");
        h.assertTrue(expiredNotice != null, "recipient discovers the offer and meeting");
        h.assertTrue(notice(a, "friendai.coordination.handoff") == null, "creation notice is for the recipient");

        h.runAfterDelay(2, () -> {
            command(b.player(), action(expiredNotice, "accept"));
            h.assertValueEqual(source.inventory().getItem(0).getCount(), 10, "expired offer cannot take the logs");
            h.assertTrue(target.inventory().isEmpty(), "expired offer cannot deliver logs");

            long currentTick = runtime.coordination().clock();
            var declined = offer(a, b, source, currentTick + 100);
            h.assertTrue(runtime.coordination().offerHandoff(declined), "expired offer leaves room for a new one");
            var declineNotice = notice(b, "friendai.coordination.handoff");
            h.assertTrue(declineNotice != null, "new offer arrives");
            command(b.player(), action(declineNotice, "decline"));
            h.assertTrue(
                    runtime.coordination().openHandoffsFor(b.id(), currentTick).isEmpty(), "decline consumes it");
            h.assertTrue(target.inventory().isEmpty(), "decline moves nothing");

            var live = offer(a, b, source, currentTick + 100);
            h.assertTrue(runtime.coordination().offerHandoff(live), "a later offer can be accepted");
            var liveNotice = notice(b, "friendai.coordination.handoff");
            h.assertTrue(liveNotice != null, "recipient discovers the latest offer");
            var details = ((TranslatableContents) liveNotice.getContents()).getArgs();
            h.assertValueEqual(details[1], 6, "notice shows the offered count");
            h.assertValueEqual(details[2], "minecraft:oak_log", "notice shows the offered item");
            h.assertValueEqual(details[3], live.dimension(), "notice shows the meeting dimension");
            h.assertValueEqual(details[7], 5L, "notice shows seconds before expiry");
            String accept = action(liveNotice, "accept");
            command(b.player(), accept);
            h.assertValueEqual(
                    source.inventory().getItem(0).getCount(), 10, "acceptance starts the walk without moving items");
            h.assertTrue(target.inventory().isEmpty(), "acceptance moves nothing into the target bag");
            boolean[] replayed = {false};
            TaskTrace.of(h, source.executionCoordinator(), source).succeedWhen(() -> {
                source.executionCoordinator().tick();
                target.executionCoordinator().tick();
                h.assertValueEqual(target.inventory().getItem(0).getCount(), 6, "the receiver picked up the offer");
                h.assertValueEqual(source.inventory().getItem(0).getCount(), 4, "the sender retains the balance");
                if (!replayed[0]) {
                    command(b.player(), accept);
                    var reloaded = new ServerCoordination(runtime);
                    h.assertFalse(reloaded.answer(b.player(), live.id(), true), "a fresh book rejects a live stale id");
                    replayed[0] = true;
                }
                h.assertValueEqual(target.inventory().getItem(0).getCount(), 6, "replay and restart move nothing");
            });
        });
    }

    /**
     * An accepted offer stopped before the throw leaves both bags untouched and places nothing: the task only debits
     * the bag at the instant the world accepts the drops.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 120)
    public void aStoppedHandoffNeverDebitsTheGivingBag(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var runtime = GameTestSupport.runtime(h);
        var a = GameTestSupport.onlinePlayer(h, "stop-from", 2, 2, 2, true);
        var b = GameTestSupport.onlinePlayer(h, "stop-to", 6, 2, 2, true);
        var source = runtime.companions().summon(a.player());
        var target = runtime.companions().summon(b.player());
        teleport(h, source, 2, 2, 2);
        teleport(h, target, 6, 2, 2);
        source.inventory().setItem(0, new ItemStack(Items.OAK_LOG, 10));
        long now = runtime.coordination().clock();
        var live = offer(a, b, source, now + 100);
        h.assertTrue(runtime.coordination().offerHandoff(live), "offer is open");
        var accept = new JsonObject();
        accept.addProperty("owner", a.player().getName().getString());
        h.assertFalse(call(target, b.player(), "accept_handoff", accept).error(), "the attempt starts");

        // The giving body is stopped before it can close the gap to the receiver and throw.
        h.runAfterDelay(1, () -> source.executionCoordinator().stop("the owner stopped the handoff"));
        h.runAfterDelay(60, () -> {
            h.assertValueEqual(source.inventory().getItem(0).getCount(), 10, "a stopped attempt debits nothing");
            var logs = ItemMatcher.parse("minecraft:oak_log").orElseThrow();
            h.assertValueEqual(InventoryOps.count(target.inventory(), logs), 0, "the receiver gains nothing");
            int ground = h.getLevel()
                    .getEntitiesOfClass(
                            ItemEntity.class,
                            source.getBoundingBox().inflate(16),
                            e -> e.getItem().is(Items.OAK_LOG))
                    .size();
            h.assertValueEqual(ground, 0, "nothing was placed in the world");
            h.succeed();
        });
    }

    /**
     * A drop that disappears before it can be picked up does not become a receipt: the throw is a committed world
     * action, the giving bag is debited once, the receiver's bag stays untouched and the owners hear a partial
     * receipt, never a successful one.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 500)
    public void aVanishedDropIsNeverReportedAsAReceipt(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var runtime = GameTestSupport.runtime(h);
        var a = GameTestSupport.onlinePlayer(h, "vanish-from", 2, 2, 2, true);
        var b = GameTestSupport.onlinePlayer(h, "vanish-to", 4, 2, 2, true);
        var source = runtime.companions().summon(a.player());
        var target = runtime.companions().summon(b.player());
        teleport(h, source, 2, 2, 2);
        teleport(h, target, 4, 2, 2);
        source.inventory().setItem(0, new ItemStack(Items.OAK_LOG, 10));
        ItemMatcher logs = ItemMatcher.parse("minecraft:oak_log").orElseThrow();
        long now = runtime.coordination().clock();
        var live = offer(a, b, source, now + 100);
        h.assertTrue(runtime.coordination().offerHandoff(live), "offer is open");
        var accept = new JsonObject();
        accept.addProperty("owner", a.player().getName().getString());
        h.assertFalse(call(target, b.player(), "accept_handoff", accept).error(), "the attempt starts");

        // The giving body throws on its first tick. The drops carry the vanilla pickup delay, so the receiver cannot
        // take them before this test removes them from the world, the way a fire or a despawn would.
        boolean[] vanished = {false};
        TaskTrace.of(h, source.executionCoordinator(), source).succeedWhen(() -> {
            source.executionCoordinator().tick();
            target.executionCoordinator().tick();
            List<ItemEntity> placed = h.getLevel()
                    .getEntitiesOfClass(
                            ItemEntity.class,
                            source.getBoundingBox().inflate(8),
                            e -> e.getItem().is(Items.OAK_LOG));
            if (!vanished[0] && !placed.isEmpty()) {
                for (ItemEntity drop : placed) {
                    drop.discard();
                }
                vanished[0] = true;
            }
            h.assertValueEqual(
                    InventoryOps.count(source.inventory(), logs), 4, "the throw debited the bag exactly once");
            h.assertValueEqual(InventoryOps.count(target.inventory(), logs), 0, "a vanished drop is not a receipt");
            a.channel().flushOutbound();
            String keys = a.drainSystemMessages().stream()
                    .map(message -> message.getContents() instanceof TranslatableContents text ? text.getKey() : "?")
                    .toList()
                    .toString();
            h.assertFalse(
                    keys.contains("friendai.coordination.handoff_partly_received"),
                    "partial pickup details belong in the debug log");
            h.assertTrue(
                    GameTestSupport.runtime(h.getLevel().getServer())
                            .sessions()
                            .debug()
                            .logOf(a.player().getUUID())
                            .query(new dev.friendai.foundation.diagnostics.DebugLog.Query(
                                    java.util.Set.of(dev.friendai.foundation.diagnostics.LogKind.TASK),
                                    0,
                                    0,
                                    500,
                                    false))
                            .stream()
                            .anyMatch(entry -> entry.text().contains("friendai.coordination.handoff_partly_received")),
                    "the debug log records the actual receipt");
            h.assertTrue(
                    !keys.contains("friendai.coordination.handoff_received"),
                    "no successful receipt is claimed: " + keys);
        });
    }

    /** A drop a bystander takes is not a receipt: the intended companion gains nothing and no receipt is claimed. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void aBystanderTakingTheDropIsNotAReceipt(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var runtime = GameTestSupport.runtime(h);
        var a = GameTestSupport.onlinePlayer(h, "by-from", 2, 2, 2, true);
        var b = GameTestSupport.onlinePlayer(h, "by-to", 4, 2, 2, true);
        var c = GameTestSupport.onlinePlayer(h, "by-other", 10, 2, 2, true);
        var source = runtime.companions().summon(a.player());
        var target = runtime.companions().summon(b.player());
        teleport(h, source, 2, 2, 2);
        teleport(h, target, 4, 2, 2);
        source.inventory().setItem(0, new ItemStack(Items.OAK_LOG, 10));
        ItemMatcher logs = ItemMatcher.parse("minecraft:oak_log").orElseThrow();
        long now = runtime.coordination().clock();
        var live = offer(a, b, source, now + 100);
        h.assertTrue(runtime.coordination().offerHandoff(live), "offer is open");
        var accept = new JsonObject();
        accept.addProperty("owner", a.player().getName().getString());
        h.assertFalse(call(target, b.player(), "accept_handoff", accept).error(), "the attempt starts");

        // The giving body throws on its first tick. The drops carry the vanilla pickup delay, so the receiver's own
        // collector cannot take them before this test hands them to an unrelated player.
        boolean[] taken = {false};
        TaskTrace.of(h, source.executionCoordinator(), source).succeedWhen(() -> {
            source.executionCoordinator().tick();
            target.executionCoordinator().tick();
            List<ItemEntity> placed = h.getLevel()
                    .getEntitiesOfClass(
                            ItemEntity.class,
                            source.getBoundingBox().inflate(8),
                            e -> e.getItem().is(Items.OAK_LOG));
            if (!taken[0] && !placed.isEmpty()) {
                for (ItemEntity drop : placed) {
                    drop.setNoPickUpDelay();
                    drop.playerTouch(c.player());
                }
                taken[0] = true;
            }
            h.assertTrue(taken[0], "the giving companion has not placed the logs yet");
            h.assertValueEqual(c.player().getInventory().countItem(Items.OAK_LOG), 6, "the bystander took the drop");
            h.assertTrue(
                    target.executionCoordinator()
                            .current()
                            .map(task -> task.type().equals("handoff_receive"))
                            .orElse(false),
                    "the receiver is still trying to collect something that is gone");
            h.assertValueEqual(
                    InventoryOps.count(target.inventory(), logs), 0, "the intended companion gained nothing");
            h.assertValueEqual(
                    InventoryOps.count(source.inventory(), logs), 4, "the giving bag was still debited once");
        });
    }

    /** A refused spawn returns every withdrawn stack and leaves no drop in the world. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 120)
    public void aRefusedSpawnLeavesTheGivingBagWhole(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var runtime = GameTestSupport.runtime(h);
        var a = GameTestSupport.onlinePlayer(h, "spawn-from", 2, 2, 2, true);
        var b = GameTestSupport.onlinePlayer(h, "spawn-to", 5, 2, 2, true);
        var source = runtime.companions().summon(a.player());
        var target = runtime.companions().summon(b.player());
        teleport(h, source, 2, 2, 2);
        teleport(h, target, 4, 2, 2);
        source.inventory().setItem(0, new ItemStack(Items.OAK_LOG, 10));
        long now = runtime.coordination().clock();
        var live = offer(a, b, source, now + 100);

        HandoffRun run = new HandoffRun(live, source.getUUID(), target.getUUID());
        HandoffThrowTask refusing = new HandoffThrowTask(run, target, (level, drop) -> false);
        ExecutionCoordinator runner = new ExecutionCoordinator(source, () -> 300, () -> false);
        runner.start(refusing, "handoff_throw");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(run.abandoned(), "a refused spawn abandons the run");
        });
        h.assertValueEqual(
                InventoryOps.count(
                        source.inventory(),
                        ItemMatcher.parse("minecraft:oak_log").orElseThrow()),
                10,
                "every withdrawn stack went back");
        h.assertValueEqual(
                h.getLevel()
                        .getEntitiesOfClass(
                                ItemEntity.class,
                                source.getBoundingBox().inflate(6),
                                e -> e.getItem().is(Items.OAK_LOG))
                        .size(),
                0,
                "no refused drop stayed in the world");
    }

    /** Both owners accept; the giver walks to the receiver's live position without typed meeting coordinates. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 900)
    public void aConsentedHandoffApproachesTheReceiversLivePositionWithoutTypedCoordinates(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        GameTestSupport.OnlinePlayer a = GameTestSupport.onlinePlayer(h, "live-from", 2, 2, 2, true);
        GameTestSupport.OnlinePlayer b = GameTestSupport.onlinePlayer(h, "live-to", 8, 2, 2, true);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity source = manager.summon(a.player());
        CompanionEntity target = manager.summon(b.player());
        teleport(h, source, 2, 2, 2);
        teleport(h, target, 10, 2, 2);
        source.inventory().setItem(0, new ItemStack(Items.OAK_LOG, 10));
        ItemMatcher logs = ItemMatcher.parse("minecraft:oak_log").orElseThrow();
        JsonObject offer = new JsonObject();
        offer.addProperty("owner", b.player().getName().getString());
        offer.addProperty("item", "minecraft:oak_log");
        offer.addProperty("count", 4);
        ToolResult offered = call(source, a.player(), "offer_handoff", offer);
        h.assertFalse(offered.error(), offered.content());
        JsonObject accept = new JsonObject();
        accept.addProperty("owner", a.player().getName().getString());
        ToolResult accepted = call(target, b.player(), "accept_handoff", accept);
        h.assertFalse(accepted.error(), accepted.content());
        h.assertValueEqual(InventoryOps.count(source.inventory(), logs), 10, "no immediate debit");
        h.assertValueEqual(InventoryOps.count(target.inventory(), logs), 0, "no immediate credit");
        TaskTrace.of(h, source.executionCoordinator(), source).succeedWhen(() -> {
            source.executionCoordinator().tick();
            target.executionCoordinator().tick();
            h.assertValueEqual(
                    InventoryOps.count(target.inventory(), logs),
                    4,
                    "the receiver picked up the agreed amount at its live position");
            h.assertValueEqual(
                    InventoryOps.count(source.inventory(), logs), 6, "the source paid only the agreed amount");
        });
    }

    /** A receiver that moves out of approach range abandons the run before any bag changes. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void aConsentedHandoffAbandonsWhenTheReceiverLeavesApproachRange(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var runtime = GameTestSupport.runtime(h);
        var a = GameTestSupport.onlinePlayer(h, "range-from", 2, 2, 2, true);
        var b = GameTestSupport.onlinePlayer(h, "range-to", 6, 2, 2, true);
        var source = runtime.companions().summon(a.player());
        var target = runtime.companions().summon(b.player());
        teleport(h, source, 2, 2, 2);
        teleport(h, target, 6, 2, 2);
        source.inventory().setItem(0, new ItemStack(Items.OAK_LOG, 10));
        ItemMatcher logs = ItemMatcher.parse("minecraft:oak_log").orElseThrow();
        long now = runtime.coordination().clock();
        var live = offer(a, b, source, now + 100);
        h.assertTrue(runtime.coordination().offerHandoff(live), "offer is open");
        JsonObject accept = new JsonObject();
        accept.addProperty("owner", a.player().getName().getString());
        h.assertFalse(call(target, b.player(), "accept_handoff", accept).error(), "the attempt starts");
        Vec3 away = h.absoluteVec(new Vec3(120.0, 2, 2));
        target.teleportTo(away.x, away.y, away.z);
        TaskTrace.of(h, source.executionCoordinator(), source).succeedWhen(() -> {
            source.executionCoordinator().tick();
            target.executionCoordinator().tick();
            h.assertTrue(
                    !source.executionCoordinator().hasWork()
                            && !target.executionCoordinator().hasWork(),
                    "both bodies ended the abandoned handoff");
            h.assertValueEqual(
                    InventoryOps.count(source.inventory(), logs), 10, "out-of-range abandons before the throw");
            h.assertValueEqual(InventoryOps.count(target.inventory(), logs), 0, "no drop was credited");
            h.assertTrue(
                    h.getLevel()
                            .getEntitiesOfClass(
                                    ItemEntity.class,
                                    source.getBoundingBox().inflate(16),
                                    entity -> entity.getItem().is(Items.OAK_LOG))
                            .isEmpty(),
                    "no drop was placed in the world");
        });
    }

    /** A receiver that changes dimension mid-approach ends the run safely before the throw. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void aConsentedHandoffAbandonsWhenTheReceiverChangesDimension(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var runtime = GameTestSupport.runtime(h);
        var a = GameTestSupport.onlinePlayer(h, "dim-from", 2, 2, 2, true);
        var b = GameTestSupport.onlinePlayer(h, "dim-to", 6, 2, 2, true);
        var source = runtime.companions().summon(a.player());
        var target = runtime.companions().summon(b.player());
        teleport(h, source, 2, 2, 2);
        teleport(h, target, 6, 2, 2);
        source.inventory().setItem(0, new ItemStack(Items.OAK_LOG, 10));
        ItemMatcher logs = ItemMatcher.parse("minecraft:oak_log").orElseThrow();
        long now = runtime.coordination().clock();
        var live = offer(a, b, source, now + 100);
        h.assertTrue(runtime.coordination().offerHandoff(live), "offer is open");
        JsonObject accept = new JsonObject();
        accept.addProperty("owner", a.player().getName().getString());
        h.assertFalse(call(target, b.player(), "accept_handoff", accept).error(), "the attempt starts");
        var nether = h.getLevel().getServer().getLevel(net.minecraft.world.level.Level.NETHER);
        if (nether == null) {
            // Some GameTest configurations have only the overworld; the offered-dimension refusal covers the check.
            source.executionCoordinator().stop("the test has no second dimension");
            h.succeed();
            return;
        }
        target.teleport(new net.minecraft.world.level.portal.TeleportTransition(
                nether,
                new Vec3(0.5, 64, 0.5),
                Vec3.ZERO,
                0.0F,
                0.0F,
                net.minecraft.world.level.portal.TeleportTransition.DO_NOTHING));
        TaskTrace.of(h, source.executionCoordinator(), source).succeedWhen(() -> {
            source.executionCoordinator().tick();
            h.assertTrue(
                    !source.executionCoordinator().hasWork(),
                    "the giver ended the handoff after its receiver left the dimension");
            h.assertValueEqual(InventoryOps.count(source.inventory(), logs), 10, "a dimension change debits nothing");
            h.assertTrue(
                    h.getLevel()
                            .getEntitiesOfClass(
                                    ItemEntity.class,
                                    source.getBoundingBox().inflate(16),
                                    entity -> entity.getItem().is(Items.OAK_LOG))
                            .isEmpty(),
                    "no drop was placed for a receiver in another dimension");
        });
    }

    private static void teleport(GameTestHelper h, CompanionEntity companion, double x, double y, double z) {
        Vec3 spot = h.absoluteVec(new Vec3(x, y, z));
        companion.teleportTo(spot.x, spot.y, spot.z);
    }

    private static HandoffRequest offer(
            GameTestSupport.OnlinePlayer from,
            GameTestSupport.OnlinePlayer to,
            CompanionEntity source,
            long expiresAt) {
        var pos = source.blockPosition();
        return new HandoffRequest(
                from.id(),
                to.id(),
                "minecraft:oak_log",
                6,
                source.level().dimension().identifier().toString(),
                pos.getX(),
                pos.getY(),
                pos.getZ(),
                expiresAt);
    }

    private static Component notice(GameTestSupport.OnlinePlayer player, String key) {
        // Minecraft batches writes during its world tick. Expose that tick's packets before inspecting this channel.
        player.channel().flushOutbound();
        return player.drainSystemMessages().stream()
                .filter(message -> message.getContents() instanceof TranslatableContents text
                        && text.getKey().equals(key))
                .findFirst()
                .orElse(null);
    }

    private static String action(Component notice, String action) {
        return notice.getSiblings().stream()
                .map(child -> child.getStyle().getClickEvent())
                .filter(ClickEvent.RunCommand.class::isInstance)
                .map(ClickEvent.RunCommand.class::cast)
                .map(ClickEvent.RunCommand::command)
                .filter(command -> command.startsWith("/friendai coordination " + action + " "))
                .findFirst()
                .orElseThrow();
    }

    private static void command(ServerPlayer player, String command) {
        player.level().getServer().getCommands().performPrefixedCommand(player.createCommandSourceStack(), command);
    }

    private static ToolResult call(CompanionEntity companion, ServerPlayer owner, String tool, JsonObject args) {
        return GameTestToolRegistry.create(companion, () -> 16)
                .bind(companion)
                .execute(
                        new ToolCall("coordination", tool, args, args.toString(), null),
                        new Caller(owner.getUUID(), owner.getName().getString(), AccessLevel.OWNER));
    }

    /**
     * Two workers take one team order through the real {@code fell_tree} tool: the policy's single decision yields two
     * disjoint reserved trees, each worker's queue holds exactly its own exact-target job, the two receipts stay
     * separate and the aggregate is verified. A team is not a second dispatcher: every job here is an ordinary direct
     * job the tool created, and an independent order on another tree is never touched.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2400)
    public void twoWorkersHarvestDifferentTreesAndReportExactCollectedQuantity(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "team-harvest", 7, 2, 8, true).player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity first = manager.summon(owner);
        var second = manager.create(owner, "Second");
        h.assertTrue(
                second.created(),
                "a second worker is admitted: " + second.reason().orElse("ok"));
        CompanionEntity secondBody = second.body().orElseThrow();
        h.assertTrue(first != secondBody, "the two workers are distinct bodies");

        BlockPos firstTree = new BlockPos(3, 2, 3);
        BlockPos secondTree = new BlockPos(12, 2, 11);
        BlockPos independentTree = new BlockPos(12, 2, 2);
        ReservedWorkRestartFixtures.oak(h, firstTree);
        ReservedWorkRestartFixtures.oak(h, secondTree);
        ReservedWorkRestartFixtures.oak(h, independentTree);
        TeamAssignment.WorkTarget firstTarget = reservedTarget(h, firstTree);
        TeamAssignment.WorkTarget secondTarget = reservedTarget(h, secondTree);

        // The single acknowledgement: one decision over both bodies and both reserved footprints.
        TeamAssignment.Decision decision = TeamAssignment.allocate(
                new TeamAssignment.TeamOrder(TeamAssignment.Workload.TREE_FELLING, 8),
                List.of(facts(first, 10.0, 1), facts(secondBody, 10.0, 2)),
                List.of(firstTarget, secondTarget));
        h.assertValueEqual(decision.kind(), TeamAssignment.Decision.Kind.ASSIGNED, "one acknowledgement, split in two");
        h.assertValueEqual(decision.assignments().size(), 2, "one tree per worker");

        Map<CompanionEntity, TeamAssignment.Assignment> assignments = new LinkedHashMap<>();
        for (TeamAssignment.Assignment assignment : decision.assignments()) {
            CompanionEntity worker =
                    assignment.worker().equals(first.companionId().orElseThrow()) ? first : secondBody;
            assignments.put(worker, assignment);
        }
        h.assertValueEqual(assignments.size(), 2, "each assignment lands on its own worker");

        Caller caller = new Caller(owner.getUUID(), owner.getName().getString(), AccessLevel.OWNER);
        // The decision reached the real tool: without it the second worker's tree is never named and this call fails.
        long firstJob = startAssigned(first, caller, answeredTarget(assignments.get(first), firstTree, h));
        long secondJob = startAssigned(secondBody, caller, answeredTarget(assignments.get(secondBody), secondTree, h));
        h.assertTrue(
                !assignments
                        .get(first)
                        .target()
                        .key()
                        .equals(assignments.get(secondBody).target().key()),
                "the one decision handed each worker a different reserved tree");
        h.assertTrue(queueOf(first).job(firstJob).isPresent(), "the first worker queued its own exact-target job");
        h.assertTrue(
                queueOf(secondBody).job(secondJob).isPresent(), "the second worker queued its own exact-target job");
        h.assertValueEqual(
                TeamAssignment.targetOf(queueOf(first).job(firstJob).orElseThrow()),
                assignments.get(first).target(),
                "the first job carries exactly its assignment's reserved footprint");
        h.assertValueEqual(
                TeamAssignment.targetOf(queueOf(secondBody).job(secondJob).orElseThrow()),
                assignments.get(secondBody).target(),
                "the second job carries exactly its assignment's reserved footprint");

        List<Receipt> receipts = new ArrayList<>();
        first.executionCoordinator().setEventSink(receiptSink(receipts, first));
        secondBody.executionCoordinator().setEventSink(receiptSink(receipts, secondBody));

        h.succeedWhen(() -> {
            first.executionCoordinator().tick();
            secondBody.executionCoordinator().tick();
            // The independent tree stands: the team order never named it and nothing extends an assignment to it.
            h.assertValueEqual(
                    ReservedWorkRestartFixtures.standing(h, reservedTarget(h, independentTree)),
                    4,
                    "an unnamed tree is never harvested with a team order");
            List<Receipt> mine;
            synchronized (receipts) {
                mine = List.copyOf(receipts);
            }
            h.assertValueEqual(mine.size(), 2, "each worker reports one receipt, got " + mine.size());
            h.assertValueEqual(
                    ReservedWorkRestartFixtures.standing(h, firstTarget), 0, "the first reserved tree fell exactly");
            h.assertValueEqual(
                    ReservedWorkRestartFixtures.standing(h, secondTarget), 0, "the second reserved tree fell exactly");

            Map<CompanionEntity, Receipt> byWorker = new LinkedHashMap<>();
            for (Receipt receipt : mine) byWorker.put(receipt.worker(), receipt);
            h.assertValueEqual(byWorker.size(), 2, "each worker settled only its own job");
            h.assertValueEqual(
                    byWorker.get(first).jobId(), firstJob, "the first worker's receipt names its own local job");
            h.assertValueEqual(
                    byWorker.get(secondBody).jobId(), secondJob, "the second worker's receipt names its own local job");

            List<TeamAssignment.Outcome> outcomes = new ArrayList<>();
            for (CompanionEntity worker : List.of(first, secondBody)) {
                TeamAssignment.Assignment assignment = assignments.get(worker);
                long job = worker == first ? firstJob : secondJob;
                Receipt receipt = byWorker.get(worker);
                h.assertValueEqual(
                        receipt.status(),
                        TaskStatus.SUCCESS,
                        "the four-log reservation succeeded: " + receipt.summary());
                TaskWorkResult work = receipt.work();
                h.assertValueEqual(work.lines().size(), 1, "one product line per receipt");
                TaskWorkResult.Line line = work.lines().getFirst();
                h.assertValueEqual(line.itemId(), "minecraft:oak_log", "the receipt names the harvested wood");
                h.assertValueEqual(line.evidence(), TaskWorkResult.Evidence.PICKED_UP, "a verified pickup");
                h.assertValueEqual(line.requested(), 4, "the whole reserved tree was asked for");
                h.assertValueEqual(line.verified(), 4, "all four logs of the reservation were collected");
                outcomes.addAll(TeamAssignment.receipts(assignment.withJob(job), work, false));
            }
            // Each receipt keeps its own scope; only the aggregate sums them.
            h.assertValueEqual(outcomes.size(), 2, "two separately scoped outcomes");
            h.assertFalse(
                    outcomes.get(0).ref().worker().equals(outcomes.get(1).ref().worker()),
                    "the two receipts belong to two different workers");
            TeamAssignment.Report report = TeamAssignment.summarize(outcomes);
            h.assertValueEqual(report.requested(), 8, "two four-log trees were asked for");
            h.assertValueEqual(report.verified(), 8, "eight logs were verified across the two jobs");
            h.assertValueEqual(report.workers(), 2, "two workers, counted once each");
            h.assertTrue(report.complete(), "the aggregate is verified and complete: " + report);
            h.assertValueEqual(
                    carried(first) + carried(secondBody), 8, "the two bags together carry exactly the eight logs");
        });
    }

    /**
     * The team stop reaches only the jobs the order named: each worker's own reserved row closes with the team, while
     * a third independent order already running on the same crew keeps going and finishes untouched.
     */
    /**
     * The same split, now driven by the real chat ingress: one crew address, one acknowledgement, two exact-target jobs
     * on two ordinary queues, two separately scoped receipts and one verified aggregate. The tree outside the order's
     * area is never touched.
     */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 2400)
    public void aCrewOrderFromChatSplitsTreesAndReportsTheAggregate(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "crew-ingress", 2, 2, 2, true);
        ServerPlayer owner = ownerOnline.player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity first = manager.summon(owner);
        var second = manager.create(owner, "Second");
        h.assertTrue(
                second.created(),
                "a second worker is admitted: " + second.reason().orElse("ok"));
        CompanionEntity secondBody = second.body().orElseThrow();
        var config = dev.friendai.infrastructure.config.ServerConfig.defaults();
        config.tasks.treeSearchRadius = 8;
        runtime.applyConfig(config);

        BlockPos firstTree = new BlockPos(4, 2, 4);
        BlockPos secondTree = new BlockPos(6, 2, 2);
        BlockPos independentTree = new BlockPos(14, 2, 14);
        ReservedWorkRestartFixtures.oak(h, firstTree);
        ReservedWorkRestartFixtures.oak(h, secondTree);
        ReservedWorkRestartFixtures.oak(h, independentTree);
        List<String> prompts = Collections.synchronizedList(new ArrayList<>());
        runtime.sessions().setGatewayOverride(first.companionId().orElseThrow(), (system, messages, tools) -> {
            prompts.add(messages.toString());
            return CompletableFuture.completedFuture(
                    new LlmResponse("We'll handle the wood.", List.of(), StopReason.END, new Usage(0, 0)));
        });

        ChatRouter.onChat(runtime, owner, "everyone gather wood");
        List<Component> messages = new ArrayList<>();

        h.succeedWhen(() -> {
            first.executionCoordinator().tick();
            secondBody.executionCoordinator().tick();
            List<TeamAssignment.Outcome> outcomes = runtime.coordination().teamOutcomes(owner.getUUID());
            long workers = outcomes.stream()
                    .map(outcome -> outcome.ref().worker())
                    .distinct()
                    .count();
            h.assertValueEqual(workers, 2L, "two separately scoped receipts: " + outcomes);
            TeamAssignment.Report report =
                    runtime.coordination().teamReport(owner.getUUID()).orElseThrow();
            h.assertValueEqual(report.workers(), 2, "the aggregate counts both workers");
            h.assertValueEqual(report.remaining(), 0, "the aggregate is complete: " + report);
            h.assertValueEqual(report.blocked(), 0, "nothing is blocked: " + report);
            h.assertTrue(report.verified() > 0, "the aggregate verified collected wood: " + report);
            h.assertValueEqual(
                    ReservedWorkRestartFixtures.standing(h, reservedTarget(h, firstTree)),
                    0,
                    "the first reserved tree is gone");
            h.assertValueEqual(
                    ReservedWorkRestartFixtures.standing(h, reservedTarget(h, secondTree)),
                    0,
                    "the second reserved tree is gone");
            h.assertValueEqual(
                    ReservedWorkRestartFixtures.standing(h, reservedTarget(h, independentTree)),
                    4,
                    "the tree outside the crew area was never touched");
            ownerOnline.channel().flushOutbound();
            messages.addAll(ownerOnline.drainSystemMessages());
            synchronized (prompts) {
                h.assertTrue(
                        prompts.stream()
                                .anyMatch(text -> text.contains("crew order has started")
                                        && text.contains("tree felling")
                                        && text.contains("companions: 2")),
                        "the leader's live turn carries the crew-order facts: " + prompts);
                h.assertTrue(
                        prompts.stream()
                                .anyMatch(text -> text.contains("handing teammate")
                                        && text.contains("their share of the crew order")),
                        "the leader's live turn carries the assignment request facts: " + prompts);
            }
            h.assertTrue(
                    messages.stream().anyMatch(message -> message.getString().contains("We'll handle the wood.")),
                    "the owner hears the model-authored crew acknowledgement: " + messages);
            List<String> keys = messages.stream()
                    .map(message -> message.getContents() instanceof TranslatableContents text ? text.getKey() : "?")
                    .toList();
            h.assertFalse(
                    keys.contains("friendai.team.started")
                            || keys.contains("friendai.team.assignment_request")
                            || keys.contains("friendai.team.assignment_accepted"),
                    "no canned team lines are posted: " + keys);
            h.assertFalse(
                    keys.contains("friendai.team.report"),
                    "the aggregate report is logged, not posted to chat: " + keys);
        });
    }

    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 2400)
    public void aMiningCrewOrderSplitsExactBlocksAndReportsTheAggregate(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "crew-mining", 2, 2, 2, true);
        ServerPlayer owner = ownerOnline.player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity first = manager.summon(owner);
        var second = manager.create(owner, "Second");
        h.assertTrue(
                second.created(),
                "a second worker is admitted: " + second.reason().orElse("ok"));
        CompanionEntity secondBody = second.body().orElseThrow();
        first.inventory().addItem(new ItemStack(Items.IRON_PICKAXE));
        secondBody.inventory().addItem(new ItemStack(Items.IRON_PICKAXE));
        var config = dev.friendai.infrastructure.config.ServerConfig.defaults();
        config.tasks.treeSearchRadius = 8;
        runtime.applyConfig(config);

        BlockPos firstOre = new BlockPos(4, 2, 4);
        BlockPos secondOre = new BlockPos(6, 2, 2);
        BlockPos independentOre = new BlockPos(14, 2, 14);
        h.setBlock(firstOre, Blocks.IRON_ORE);
        h.setBlock(secondOre, Blocks.IRON_ORE);
        h.setBlock(independentOre, Blocks.IRON_ORE);

        ChatRouter.onChat(runtime, owner, "everyone mine");
        h.assertTrue(
                ownerOnline.drainSystemMessages().stream()
                        .anyMatch(message -> hasKey(message, "friendai.team.unsupported")),
                "a crew line without a block type keeps the typed refusal");

        ChatRouter.onChat(runtime, owner, "everyone mine iron");
        h.succeedWhen(() -> {
            first.executionCoordinator().tick();
            secondBody.executionCoordinator().tick();
            List<TeamAssignment.Outcome> outcomes = runtime.coordination().teamOutcomes(owner.getUUID());
            long workers = outcomes.stream()
                    .map(outcome -> outcome.ref().worker())
                    .distinct()
                    .count();
            if (workers < 2) {
                return;
            }
            TeamAssignment.Report report =
                    runtime.coordination().teamReport(owner.getUUID()).orElseThrow();
            h.assertValueEqual(workers, 2L, "two separately scoped receipts: " + outcomes);
            h.assertValueEqual(report.workers(), 2, "the aggregate counts both workers");
            h.assertValueEqual(report.remaining(), 0, "the aggregate is complete: " + report);
            h.assertValueEqual(report.blocked(), 0, "nothing is blocked: " + report);
            h.assertValueEqual(report.verified(), 2, "two exact iron ore blocks were verified: " + report);
            h.assertTrue(h.getBlockState(firstOre).isAir(), "the first reserved block was mined");
            h.assertTrue(h.getBlockState(secondOre).isAir(), "the second reserved block was mined");
            h.assertTrue(
                    h.getBlockState(independentOre).is(Blocks.IRON_ORE),
                    "the ore outside the order area was never touched");
            ownerOnline.channel().flushOutbound();
            List<Component> messages = ownerOnline.drainSystemMessages();
            boolean reported = false;
            for (Component message : messages) {
                if (message.getContents() instanceof TranslatableContents text
                        && text.getKey().contains("team_report")) {
                    reported = true;
                    break;
                }
            }
            h.assertFalse(reported, "the aggregate report is logged, not posted to chat: " + messages);
        });
    }

    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void theCrewPlanViewIsOwnerScopedAndStopOnlyCancelsOwnPlan(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "crew-menu-owner", 2, 2, 2, true);
        var guestOnline = GameTestSupport.onlinePlayer(h, "crew-menu-guest", 3, 2, 2, true);
        var plainOnline = GameTestSupport.onlinePlayer(h, "crew-menu-plain", 5, 2, 5, true);
        ServerPlayer owner = ownerOnline.player();
        ServerPlayer guest = guestOnline.player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity first = manager.summon(owner);
        CompanionEntity secondBody = manager.create(owner, "Second").body().orElseThrow();
        first.inventory().addItem(new ItemStack(Items.IRON_PICKAXE));
        secondBody.inventory().addItem(new ItemStack(Items.IRON_PICKAXE));
        var config = dev.friendai.infrastructure.config.ServerConfig.defaults();
        config.tasks.treeSearchRadius = 8;
        runtime.applyConfig(config);
        h.setBlock(new BlockPos(4, 2, 4), Blocks.IRON_ORE);
        h.setBlock(new BlockPos(6, 2, 2), Blocks.IRON_ORE);

        h.runAfterDelay(2, () -> {
            ChatRouter.onChat(runtime, owner, "everyone mine iron");
            runtime.coordination().tickTeams();
            List<Job> ownerJobs = new ArrayList<>();
            for (CompanionEntity body : List.of(first, secondBody)) {
                ownerJobs.addAll(queueOf(body).jobs().stream()
                        .filter(job -> "mine_block_at".equals(job.tool()) && !JobQueue.terminal(job))
                        .toList());
            }
            h.assertValueEqual(ownerJobs.size(), 2, "the owner's plan queued two jobs");
            var connections = runtime.protocolConnections();
            connections.negotiateForTest(owner, dev.friendai.protocol.ProtocolCapabilities.friendai());
            connections.negotiateForTest(guest, dev.friendai.protocol.ProtocolCapabilities.friendai());

            java.util.List<byte[]> frames = new java.util.ArrayList<>();
            var originalLimiter = connections.controlLimiter();
            connections.setControlLimiterForTest(
                    new dev.friendai.foundation.limits.RateLimiter(0, System::currentTimeMillis));
            connections.setViewSenderForTest((player, frame) -> frames.add(frame));
            try {
                CompanionRequestHandler.handle(
                        new dev.friendai.server.net.AuthenticatedRequestContext(
                                owner, java.util.UUID.randomUUID(), 41, runtime),
                        new dev.friendai.protocol.control.ControlRequest.Team());
                h.assertValueEqual(frames.size(), 1, "the owner gets one crew plan frame");
                var decoded = dev.friendai.protocol.control.TeamPlanProtocolCodec.decode(frames.getFirst());
                h.assertTrue(
                        decoded instanceof dev.friendai.protocol.DecodeResult.Valid<?>,
                        "the frame decodes: " + decoded);
                @SuppressWarnings("unchecked")
                var plan = ((dev.friendai.protocol.DecodeResult.Valid<
                                        dev.friendai.protocol.ProtocolView<
                                                dev.friendai.features.companion.view.TeamPlanView>>)
                                decoded)
                        .value()
                        .value();
                h.assertTrue(plan.present() && plan.active(), "the active plan is shown");
                h.assertFalse(plan.rows().isEmpty(), "assigned jobs appear as rows");

                frames.clear();
                CompanionRequestHandler.handle(
                        new dev.friendai.server.net.AuthenticatedRequestContext(
                                guest, java.util.UUID.randomUUID(), 42, runtime),
                        new dev.friendai.protocol.control.ControlRequest.StopTeam());
                h.assertValueEqual(frames.size(), 1, "the guest only gets their own empty view");
                @SuppressWarnings("unchecked")
                var guestPlan = ((dev.friendai.protocol.DecodeResult.Valid<
                                        dev.friendai.protocol.ProtocolView<
                                                dev.friendai.features.companion.view.TeamPlanView>>)
                                dev.friendai.protocol.control.TeamPlanProtocolCodec.decode(frames.getFirst()))
                        .value()
                        .value();
                h.assertFalse(guestPlan.present(), "a guest has no plan and cannot touch another owner's");
                for (Job job : ownerJobs) {
                    Job after = queueOf(first)
                            .job(job.id())
                            .orElse(queueOf(secondBody).job(job.id()).orElse(null));
                    h.assertTrue(
                            after == null || !JobQueue.terminal(after), "the guest stop left the owner's jobs running");
                }

                frames.clear();
                CompanionRequestHandler.handle(
                        new dev.friendai.server.net.AuthenticatedRequestContext(
                                plainOnline.player(), java.util.UUID.randomUUID(), 43, runtime),
                        new dev.friendai.protocol.control.ControlRequest.Team());
                h.assertTrue(frames.isEmpty(), "a client without the capability receives no crew frame");

                frames.clear();
                CompanionRequestHandler.handle(
                        new dev.friendai.server.net.AuthenticatedRequestContext(
                                owner, java.util.UUID.randomUUID(), 44, runtime),
                        new dev.friendai.protocol.control.ControlRequest.StopTeam());
                h.assertValueEqual(frames.size(), 1, "the owner gets the view after stopping");
                for (Job job : ownerJobs) {
                    Job after = queueOf(first)
                            .job(job.id())
                            .orElse(queueOf(secondBody).job(job.id()).orElse(null));
                    h.assertTrue(
                            after == null || JobQueue.terminal(after) || Job.TEAM_STOPPED.equals(after.result()),
                            "the owner's stop cancels its own crew jobs");
                }
            } finally {
                connections.setViewSenderForTest(null);
                connections.setControlLimiterForTest(originalLimiter);
            }
            h.succeed();
        });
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

    /** A crew stop closes the order's own jobs and leaves an unrelated body's work alone. */
    @GameTest(environment = "friendai-gametest:crew_order_area", structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void aCrewStopStopsOnlyTheOrdersJobs(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerRuntime runtime = GameTestSupport.runtime(h);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "crew-stop", 2, 2, 2, true);
        ServerPlayer owner = ownerOnline.player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity first = manager.summon(owner);
        var second = manager.create(owner, "Second");
        h.assertTrue(
                second.created(),
                "a second worker is admitted: " + second.reason().orElse("ok"));
        CompanionEntity secondBody = second.body().orElseThrow();
        var config = dev.friendai.infrastructure.config.ServerConfig.defaults();
        config.tasks.treeSearchRadius = 8;
        runtime.applyConfig(config);
        BlockPos firstTree = new BlockPos(4, 2, 4);
        BlockPos secondTree = new BlockPos(6, 2, 2);
        BlockPos independentTree = new BlockPos(14, 2, 14);
        ReservedWorkRestartFixtures.oak(h, firstTree);
        ReservedWorkRestartFixtures.oak(h, secondTree);
        ReservedWorkRestartFixtures.oak(h, independentTree);

        ChatRouter.onChat(runtime, owner, "everyone gather wood");

        boolean[] stopped = {false};
        long[] independentJob = {-1};
        long[] teamJobIds = {-1, -1};
        h.succeedWhen(() -> {
            first.executionCoordinator().tick();
            secondBody.executionCoordinator().tick();
            List<Job> teamJobs = new ArrayList<>();
            for (Job job : first.executionCoordinator().queue().jobs()) {
                if (TeamAssignment.targetOf(job) != null) teamJobs.add(job);
            }
            for (Job job : secondBody.executionCoordinator().queue().jobs()) {
                if (TeamAssignment.targetOf(job) != null) teamJobs.add(job);
            }
            if (!stopped[0]) {
                if (teamJobs.size() < 2) return;
                teamJobIds[0] = teamJobs.get(0).id();
                teamJobIds[1] = teamJobs.get(1).id();
                // An unrelated order on the same body was queued after the split; the team stop must not name it.
                Caller caller = new Caller(owner.getUUID(), owner.getName().getString(), AccessLevel.OWNER);
                independentJob[0] = startAssigned(first, caller, reservedTarget(h, independentTree));
                ChatRouter.onChat(runtime, owner, "everyone stop");
                stopped[0] = true;
            }
            for (long id : teamJobIds) {
                Job job = first.executionCoordinator().queue().job(id).orElse(null);
                if (job == null) {
                    job = secondBody.executionCoordinator().queue().job(id).orElse(null);
                }
                h.assertTrue(job != null, "the team job " + id + " is still in its queue");
                h.assertTrue(
                        Job.TEAM_STOPPED.equals(job.result()),
                        "every team job carries the persisted stop marker: " + job.result());
            }
            Job independent =
                    first.executionCoordinator().queue().job(independentJob[0]).orElse(null);
            h.assertTrue(independent != null, "the unrelated order is still in its queue");
            h.assertFalse(
                    Job.TEAM_STOPPED.equals(independent.result()),
                    "the team stop did not touch the unrelated order: " + independent.result());
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 2400)
    public void stoppingTheTeamLeavesAThirdIndependentOrderRunning(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "team-stop", 7, 2, 8, true).player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity first = manager.summon(owner);
        CompanionEntity secondBody = manager.create(owner, "Second").body().orElseThrow();

        BlockPos firstTree = new BlockPos(3, 2, 3);
        BlockPos secondTree = new BlockPos(12, 2, 11);
        BlockPos independentTree = new BlockPos(12, 2, 2);
        ReservedWorkRestartFixtures.oak(h, firstTree);
        ReservedWorkRestartFixtures.oak(h, secondTree);
        ReservedWorkRestartFixtures.oak(h, independentTree);
        TeamAssignment.WorkTarget firstTarget = reservedTarget(h, firstTree);
        TeamAssignment.WorkTarget thirdTarget = reservedTarget(h, independentTree);

        Caller caller = new Caller(owner.getUUID(), owner.getName().getString(), AccessLevel.OWNER);
        long firstJob = startAssigned(first, caller, firstTarget);
        long secondJob = startAssigned(secondBody, caller, reservedTarget(h, secondTree));
        // A third order the team never named, already running on the first worker's body.
        JsonObject independentArgs = assignedArgs(thirdTarget);
        ToolResult independent = workerTools(first)
                .execute(new ToolCall("test", "fell_tree", independentArgs, independentArgs.toString(), null), caller);
        h.assertTrue(!independent.error(), "the independent order starts against its own tree");
        long independentJob = queueOf(first).jobs().stream()
                .filter(job -> thirdTarget.equals(TeamAssignment.targetOf(job)))
                .findFirst()
                .orElseThrow()
                .id();
        h.assertTrue(independentJob != firstJob, "the independent order is its own job");

        // The team stop: each named assignment closes with Job.TEAM_STOPPED through the coordinator's cancel path, so
        // a running activation stops on its next tick boundary and only the named job is closed.
        first.executionCoordinator().cancelJob(firstJob, Job.TEAM_STOPPED);
        secondBody.executionCoordinator().cancelJob(secondJob, Job.TEAM_STOPPED);
        // A direct job is removed from the queue once it is cancelled; what must survive is the world's answer.
        h.assertTrue(
                queueOf(first)
                        .job(firstJob)
                        .filter(job -> !JobQueue.terminal(job))
                        .isEmpty(),
                "the first assignment closed");
        h.assertTrue(
                queueOf(secondBody)
                        .job(secondJob)
                        .filter(job -> !JobQueue.terminal(job))
                        .isEmpty(),
                "the second assignment closed");
        h.assertTrue(
                queueOf(first)
                        .job(independentJob)
                        .filter(job -> !JobQueue.terminal(job))
                        .isPresent(),
                "the independent order survives the team stop: "
                        + queueOf(first).job(independentJob).orElse(null));

        h.succeedWhen(() -> {
            first.executionCoordinator().tick();
            secondBody.executionCoordinator().tick();
            h.assertTrue(
                    queueOf(first).job(independentJob).isEmpty()
                            || queueOf(first)
                                    .job(independentJob)
                                    .filter(job -> job.state() == JobState.DONE)
                                    .isPresent(),
                    "the third order finished its own tree despite the team stop: "
                            + queueOf(first).job(independentJob).orElse(null));
            h.assertValueEqual(
                    ReservedWorkRestartFixtures.standing(h, thirdTarget), 0, "the independent tree was felled");
            h.assertValueEqual(
                    ReservedWorkRestartFixtures.standing(h, firstTarget), 4, "the stopped team tree still stands");
            h.assertValueEqual(
                    ReservedWorkRestartFixtures.standing(h, reservedTarget(h, secondTree)),
                    4,
                    "the other stopped team tree still stands");
        });
    }

    /** A reserved-target {@code fell_tree} call through the real tool: the test-only admission the plan asks for. */
    private static long startAssigned(CompanionEntity worker, Caller caller, TeamAssignment.WorkTarget target) {
        ToolExecutor tools = workerTools(worker);
        JsonObject args = GatheringTools.assignedFellArgs(
                target.dimension(),
                new BlockPos(target.base().x(), target.base().y(), target.base().z()),
                logsOf(target),
                "minecraft:oak_log");
        ToolResult started = tools.execute(new ToolCall("test", "fell_tree", args, args.toString(), null), caller);
        if (started.error()) throw new IllegalStateException("fell_tree refused: " + started.content());
        return queueOf(worker).jobs().stream()
                .filter(job -> target.equals(TeamAssignment.targetOf(job)))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("no job was queued for " + target.key()))
                .id();
    }

    private static TeamAssignment.WorkTarget answeredTarget(
            TeamAssignment.Assignment assignment, BlockPos tree, GameTestHelper h) {
        TeamAssignment.WorkTarget expected = reservedTarget(h, tree);
        if (!expected.equals(assignment.target())) {
            throw new IllegalStateException("the split gave worker " + assignment.worker() + " "
                    + assignment.target().key() + " instead of the tree it was given " + expected.key());
        }
        return assignment.target();
    }

    private static List<BlockPos> logsOf(TeamAssignment.WorkTarget target) {
        List<BlockPos> logs = new ArrayList<>();
        for (TeamAssignment.Cell cell : target.footprint()) logs.add(new BlockPos(cell.x(), cell.y(), cell.z()));
        return logs;
    }

    private static JsonObject assignedArgs(TeamAssignment.WorkTarget target) {
        return GatheringTools.assignedFellArgs(
                target.dimension(),
                new BlockPos(target.base().x(), target.base().y(), target.base().z()),
                logsOf(target),
                "minecraft:oak_log");
    }

    private static TeamAssignment.WorkTarget reservedTarget(GameTestHelper h, BlockPos relativeBase) {
        BlockPos base = h.absolutePos(relativeBase);
        TeamAssignment.Cell origin = new TeamAssignment.Cell(base.getX(), base.getY(), base.getZ());
        List<TeamAssignment.Cell> footprint = new ArrayList<>();
        for (int dy = 0; dy <= 3; dy++) {
            footprint.add(new TeamAssignment.Cell(base.getX(), base.getY() + dy, base.getZ()));
        }
        return new TeamAssignment.WorkTarget(
                h.getLevel().dimension().identifier().toString(), origin, footprint);
    }

    private static TeamAssignment.WorkerFacts facts(CompanionEntity companion, double distance, long creationOrder) {
        return new TeamAssignment.WorkerFacts(
                companion.companionId().orElseThrow(), true, false, false, distance, creationOrder, List.of());
    }

    private static JobQueue queueOf(CompanionEntity companion) {
        return companion.executionCoordinator().queue();
    }

    /** The real tool set, bound to one worker, with the server's live dependencies. */
    private static ToolExecutor workerTools(CompanionEntity companion) {
        return GameTestToolRegistry.create(companion, () -> 32).bind(companion);
    }

    private static int carried(CompanionEntity companion) {
        return companion.inventory().countItem(Items.OAK_LOG);
    }

    /** One worker's job settlement as a test reads it: the body that reported, its local job and the measured work. */
    private record Receipt(
            CompanionEntity worker, long jobId, TaskStatus status, String summary, TaskWorkResult work) {}

    private static TaskEventSink receiptSink(List<Receipt> receipts, CompanionEntity worker) {
        return new TaskEventSink() {
            @Override
            public void onFinished(int id, String toolName, TaskStatus status, String summary) {}

            @Override
            public void onCancelled(int id, String toolName, String reason) {}

            @Override
            public void onJobFinished(
                    long jobId,
                    long planId,
                    String toolName,
                    TaskDisposition disposition,
                    String summary,
                    long execution,
                    Optional<TaskWorkResult> workResult) {
                if (disposition != TaskDisposition.SUCCESS) return;
                workResult.ifPresent(work -> {
                    synchronized (receipts) {
                        receipts.add(new Receipt(worker, jobId, TaskStatus.SUCCESS, summary, work));
                    }
                });
            }
        };
    }
}
