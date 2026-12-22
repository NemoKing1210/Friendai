package dev.friendai.test;

import dev.friendai.agent.autonomy.FreeTime;
import dev.friendai.entity.CompanionCreateResult;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.protocol.control.ControlRequest;
import dev.friendai.server.net.CompanionRosterActions;
import dev.friendai.server.net.CompanionRosterRequests;
import java.util.Optional;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;

/**
 * The named roster actions and the paged roster the menu drives, exercised at the server adapter boundary: a menu
 * click carries the stable identity the tab showed, and that identity — never the primary — is what acts.
 */
public class CompanionRosterActionTests {
    /** Creating through the same path the menu uses admits a body and counts it once. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aCreateThroughTheMenuSpawnsAdmittedBody(GameTestHelper h) {
        int floor = 60;
        GameTestSupport.platformAt(h, floor, 16);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "roster-create", 2, floor + 1, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        h.assertTrue(manager.countedFor(owner.getUUID()) == 0, "the owner starts with no slots");

        CompanionCreateResult result = manager.create(owner, "Ada");
        h.assertTrue(result.created(), "the first create is admitted");
        CompanionId id = result.body().orElseThrow().companionId().orElseThrow();
        h.assertTrue(manager.countedFor(owner.getUUID()) == 1, "a created companion counts once");
        h.assertValueEqual(
                manager.roster().roster().entry(id).orElseThrow().name(), "Ada", "the roster address is Ada");

        var page = CompanionRosterRequests.page(manager, owner.getUUID(), Optional.empty());
        h.assertValueEqual(page.counted(), 1, "the page carries the owner's count");
        h.assertTrue(page.entries().size() == 1, "one companion is on the page");
        h.assertValueEqual(page.entries().getFirst().creationOrder(), 0L, "the first companion is first by creation");
        h.succeed();
    }

    /** The menu's plus sends Create(""), which means "choose a name"; it must admit a body, not refuse it. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aMenuCreateWithNoTypedNameDrawsOneAndSpawns(GameTestHelper h) {
        int floor = 80;
        GameTestSupport.platformAt(h, floor, 16);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "roster-blank-name", 2, floor + 1, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());

        CompanionCreateResult result = manager.create(owner, new ControlRequest.Create("").name());
        h.assertTrue(result.created(), "the menu's empty name draws a name instead of being refused");
        CompanionEntity body = result.body().orElseThrow();
        CompanionId id = body.companionId().orElseThrow();
        String drawn = manager.roster().roster().entry(id).orElseThrow().name();
        h.assertTrue(!drawn.isBlank(), "the drawn name is a real address");
        h.assertValueEqual(body.getCustomName().getString(), drawn, "the body answers to the drawn name");
        h.assertValueEqual(manager.countedFor(owner.getUUID()), 1, "the drawn-name create counts once");
        h.succeed();
    }

    /** A menu teleport acts on the listed identity, keeping the owner's other body where it is. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aMenuTeleportMovesOnlyTheSelectedSibling(GameTestHelper h) {
        int floor = 70;
        GameTestSupport.platformAt(h, floor, 16);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "roster-teleport", 2, floor + 1, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity first = manager.create(owner, "Ada").body().orElseThrow();
        CompanionEntity second = manager.create(owner, "Beck").body().orElseThrow();
        CompanionId secondId = second.companionId().orElseThrow();
        double firstX = first.getX();
        second.snapTo(owner.getX() + 20, owner.getY(), owner.getZ(), 0, 0);

        CompanionRosterActions.teleport(
                GameTestSupport.runtime(h.getLevel().getServer()), owner, new ControlRequest.TeleportNamed(secondId));

        h.assertTrue(first.distanceTo(owner) < 3, "the unselected body stays where it was");
        h.assertTrue(Math.abs(first.getX() - firstX) < 1, "the unselected body does not move");
        h.assertTrue(second.distanceTo(owner) < 3, "the selected body arrives at the owner");
        h.succeed();
    }

    /**
     * A targeted teleport that crosses dimensions replaces the vanilla body, and the old body's brain is invalidated
     * eagerly, exactly as create, restore and respawn do. Otherwise the session keeps running work for an entity the
     * world has already removed until something happens to re-read the binding.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aCrossDimensionMenuTeleportInvalidatesTheOldBodysBrain(GameTestHelper h) {
        var nether = h.getLevel().getServer().getLevel(net.minecraft.world.level.Level.NETHER);
        if (nether == null) {
            h.succeed();
            return;
        }
        int floor = 90;
        GameTestSupport.platformAt(h, floor, 16);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "roster-teleport-nether", 2, floor + 1, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        var runtime = GameTestSupport.runtime(h.getLevel().getServer());
        CompanionEntity created = manager.create(owner, "Far").body().orElseThrow();
        CompanionId id = created.companionId().orElseThrow();
        // Put the body in the Nether, where a teleport to the owner must build a replacement instead of moving it.
        nether.getChunk(created.blockPosition());
        created.teleport(new net.minecraft.world.level.portal.TeleportTransition(
                nether,
                created.position(),
                net.minecraft.world.phys.Vec3.ZERO,
                0.0F,
                0.0F,
                net.minecraft.world.level.portal.TeleportTransition.DO_NOTHING));
        CompanionEntity inNether = manager.findById(id).orElse(null);
        h.assertTrue(inNether != null && inNether.level() == nether, "the body is loaded in the Nether");
        // Prove a brain is attached before the teleport, so an empty session afterwards means invalidation.
        h.assertTrue(runtime.sessions().entryForId(id).isPresent(), "the session attaches to the Nether body");

        CompanionRosterActions.teleport(runtime, owner, new ControlRequest.TeleportNamed(id));

        CompanionEntity moved = manager.findById(id).orElseThrow();
        h.assertTrue(moved != inNether, "the cross-dimension teleport built a replacement body");
        h.assertTrue(moved.level() == h.getLevel(), "the body is back in the owner's dimension");
        h.assertTrue(
                runtime.sessions().brainOf(id).isEmpty(),
                "a replaced body's brain is invalidated with the replacement, not left running");
        // The next use binds a fresh brain to the replacement body rather than to the removed entity.
        h.assertTrue(runtime.sessions().entryForId(id).isPresent(), "the session reattaches to the new body");
        h.succeed();
    }

    /**
     * A teleport naming another owner's or an unlisted identity has no side effect at all: it must be refused before
     * the addressed body is stopped, or any client could cancel work it does not own by naming a body it guessed.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aTeleportToAForeignIdentityStopsNothing(GameTestHelper h) {
        int floor = 68;
        GameTestSupport.platformAt(h, floor, 16);
        ServerPlayer caller = GameTestSupport.onlinePlayer(h, "roster-teleport-foreign", 2, floor + 1, 2, true)
                .player();
        ServerPlayer other = GameTestSupport.onlinePlayer(h, "roster-teleport-victim", 6, floor + 1, 6, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        var runtime = GameTestSupport.runtime(h.getLevel().getServer());
        CompanionEntity victim = manager.create(other, "Victim").body().orElseThrow();
        CompanionId victimId = victim.companionId().orElseThrow();
        // The victim has an in-flight planner answer, the exact state a teleport invalidates.
        int epochBefore = runtime.sessions().freeTime().planningEpoch(other.getUUID(), victimId);

        CompanionRosterActions.teleport(runtime, caller, new ControlRequest.TeleportNamed(victimId));

        h.assertValueEqual(
                epochBefore,
                runtime.sessions().freeTime().planningEpoch(other.getUUID(), victimId),
                "a foreign teleport must not invalidate the victim's planning; before=" + epochBefore + " after="
                        + runtime.sessions().freeTime().planningEpoch(other.getUUID(), victimId));
        h.assertTrue(victim.isAlive() && !victim.isRemoved(), "and must not remove or move its body");
        h.succeed();
    }

    /** A menu stop ends the selected body's work and leaves a sibling's alone. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aMenuStopStopsOnlyTheNamedBody(GameTestHelper h) {
        int floor = 80;
        GameTestSupport.platformAt(h, floor, 16);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "roster-stop", 2, floor + 1, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity first = manager.create(owner, "Ada").body().orElseThrow();
        CompanionEntity second = manager.create(owner, "Beck").body().orElseThrow();
        CompanionId secondId = second.companionId().orElseThrow();
        first.executionCoordinator()
                .start(
                        new dev.friendai.features.navigation.minecraft.task.StayTask(),
                        "stay",
                        null,
                        false,
                        dev.friendai.server.execution.ExecutionCoordinator.ORIGIN_COMMAND);
        h.assertTrue(first.executionCoordinator().hasWork(), "the first body is busy");

        CompanionRosterActions.stop(
                GameTestSupport.runtime(h.getLevel().getServer()), owner, new ControlRequest.StopNamed(secondId));

        h.assertTrue(first.executionCoordinator().hasWork(), "the sibling keeps its work");
        h.succeed();
    }

    /**
     * A stop aimed at one companion must not end the sibling's model turn. Both bodies are scripted with a held
     * answer, so the check is the sibling's turn still being in flight when the target is stopped.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aNamedStopLeavesTheSiblingsTurnRunning(GameTestHelper h) {
        int floor = 155;
        GameTestSupport.platformAt(h, floor, 16);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "roster-stop-turn", 2, floor + 1, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity first = manager.create(owner, "Ada").body().orElseThrow();
        CompanionEntity second = manager.create(owner, "Beck").body().orElseThrow();
        CompanionId firstId = first.companionId().orElseThrow();
        CompanionId secondId = second.companionId().orElseThrow();
        var sessions = GameTestSupport.runtime(h.getLevel().getServer()).sessions();
        var firstGate = new java.util.concurrent.CompletableFuture<dev.friendai.agent.llm.model.LlmResponse>();
        var secondGate = new java.util.concurrent.CompletableFuture<dev.friendai.agent.llm.model.LlmResponse>();
        sessions.setGatewayOverride(firstId, (system, messages, tools) -> firstGate);
        sessions.setGatewayOverride(secondId, (system, messages, tools) -> secondGate);
        sessions.post(
                owner.getUUID(),
                firstId,
                new dev.friendai.agent.turn.BrainEvent.PlayerSaid(
                        owner.getUUID(),
                        owner.getName().getString(),
                        "one",
                        dev.friendai.agent.turn.BrainEvent.Source.CHAT));
        sessions.post(
                owner.getUUID(),
                secondId,
                new dev.friendai.agent.turn.BrainEvent.PlayerSaid(
                        owner.getUUID(),
                        owner.getName().getString(),
                        "two",
                        dev.friendai.agent.turn.BrainEvent.Source.CHAT));
        h.runAfterDelay(3, () -> {
            h.assertTrue(sessions.find(firstId).orElseThrow().isThinking(), "the first body is waiting on its answer");
            h.assertTrue(
                    sessions.find(secondId).orElseThrow().isThinking(), "the second body is waiting on its answer");

            CompanionRosterActions.stop(
                    GameTestSupport.runtime(h.getLevel().getServer()), owner, new ControlRequest.StopNamed(secondId));

            h.assertTrue(!sessions.find(secondId).orElseThrow().isThinking(), "the named body's turn is cancelled");
            h.assertTrue(
                    sessions.find(firstId).orElseThrow().isThinking(),
                    "the sibling's turn is still in flight: a named stop does not reach every brain");
            h.succeed();
        });
    }

    /** A rename through the menu keeps the sibling's address and changes only the named identity's. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aMenuRenameRenamesTheNamedSiblingOnly(GameTestHelper h) {
        int floor = 90;
        GameTestSupport.platformAt(h, floor, 16);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "roster-rename", 2, floor + 1, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        manager.create(owner, "Ada").body().orElseThrow();
        CompanionId secondId =
                manager.create(owner, "Beck").body().orElseThrow().companionId().orElseThrow();

        CompanionRosterActions.rename(
                GameTestSupport.runtime(h.getLevel().getServer()),
                owner,
                new ControlRequest.RenameNamed(secondId, "Bronwyn"));

        h.assertValueEqual(
                manager.resolveName(owner.getUUID(), "Bronwyn").orElse(null),
                secondId,
                "the renamed identity answers to its new name");
        h.assertTrue(manager.resolveName(owner.getUUID(), "Ada").isPresent(), "the sibling keeps its address");
        h.succeed();
    }

    /** A menu call sends the listed identity walking to the owner and leaves the sibling's own work alone. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aMenuCallSendsOnlyTheNamedSibling(GameTestHelper h) {
        int floor = 120;
        GameTestSupport.platformAt(h, floor, 16);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "roster-call", 2, floor + 1, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity first = manager.create(owner, "Ada").body().orElseThrow();
        CompanionEntity second = manager.create(owner, "Beck").body().orElseThrow();
        CompanionId secondId = second.companionId().orElseThrow();
        first.executionCoordinator()
                .start(
                        new dev.friendai.features.navigation.minecraft.task.StayTask(),
                        "stay",
                        null,
                        false,
                        dev.friendai.server.execution.ExecutionCoordinator.ORIGIN_COMMAND);

        CompanionRosterActions.call(
                GameTestSupport.runtime(h.getLevel().getServer()), owner, new ControlRequest.Call(secondId));

        h.assertTrue(
                second.executionCoordinator().current().stream().anyMatch(task -> "follow".equals(task.type())),
                "the listed companion is told to follow on foot");
        h.assertTrue(
                first.executionCoordinator().current().stream().anyMatch(task -> "stay".equals(task.type())),
                "the sibling keeps the work it already had");
        h.succeed();
    }

    /**
     * A summon after a dismissal still gives the body the owner's configured name when no sibling holds it. The
     * retired identity released the name, so the replacement is a fresh companion, and the configured name is what a
     * legacy summon has always applied; the drawn name pool is not consulted while that name is free.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aSummonAfterDismissKeepsTheConfiguredNameWhenFree(GameTestHelper h) {
        int floor = 130;
        GameTestSupport.platformAt(h, floor, 16);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "roster-summon-name", 2, floor + 1, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        String configured = GameTestSupport.runtime(h.getLevel().getServer()).companionName(owner.getUUID());
        manager.summon(owner);
        h.assertTrue(manager.dismiss(owner), "the summoned companion is dismissed");

        CompanionEntity again = manager.summon(owner);

        h.assertValueEqual(
                again.getName().getString(), configured, "a summon after a dismissal keeps the configured name");
        h.assertTrue(again.companionId().isPresent(), "the replacement is a registered companion");
        h.succeed();
    }

    /** The roster request answers with the owner's page in creation order and no cursor when it is complete. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aRosterRequestPagesInCreationOrder(GameTestHelper h) {
        int floor = 100;
        GameTestSupport.platformAt(h, floor, 16);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "roster-page-view", 2, floor + 1, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        for (int i = 0; i < 3; i++) manager.create(owner, "C" + i).body().orElseThrow();

        var page = CompanionRosterRequests.page(manager, owner.getUUID(), Optional.empty());
        h.assertValueEqual(page.entries().size(), 3, "all three fit one page");
        h.assertValueEqual(page.entries().get(0).name(), "C0", "creation order is stable");
        h.assertValueEqual(page.entries().get(2).name(), "C2", "and keeps the last created last");
        h.assertTrue(page.next().isEmpty(), "a complete roster has no cursor");
        h.succeed();
    }

    /** An identity that is not one of the owner's is refused by a menu action, and no real body is touched. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void anUnlistedIdentityIsNeverActedOn(GameTestHelper h) {
        int floor = 110;
        GameTestSupport.platformAt(h, floor, 16);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "roster-unlisted", 2, floor + 1, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity mine = manager.create(owner, "Ada").body().orElseThrow();
        CompanionId unknown = CompanionId.create();

        CompanionRosterActions.stop(
                GameTestSupport.runtime(h.getLevel().getServer()), owner, new ControlRequest.StopNamed(unknown));

        h.assertTrue(manager.findById(mine.companionId().orElseThrow()).isPresent(), "the owner's body is untouched");
        h.assertFalse(mine.isRemoved(), "an unknown identity never removes a real body");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void dismissingDropsToolShieldArmorAndBagExactlyOnce(GameTestHelper h) {
        int floor = 100;
        GameTestSupport.platformAt(h, floor, 16);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "roster-dismiss-equipment", 2, floor + 1, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity body = manager.create(owner, "Equipped").body().orElseThrow();
        body.setNoAi(true);
        CompanionId id = body.companionId().orElseThrow();
        body.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.STONE_AXE));
        body.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD));
        body.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
        body.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
        body.setItemSlot(EquipmentSlot.LEGS, new ItemStack(Items.IRON_LEGGINGS));
        body.setItemSlot(EquipmentSlot.FEET, new ItemStack(Items.IRON_BOOTS));
        for (int slot = 0; slot < 4; slot++) {
            body.inventory().setItem(slot, new ItemStack(Items.TORCH, slot + 1));
        }
        int expectedItems = 6 + 10;

        h.assertTrue(manager.dismiss(owner, id), "the equipped companion is dismissed");
        h.assertTrue(manager.findById(id).isEmpty(), "the dismissed body is gone");
        int onGround =
                h.getLevel().getEntitiesOfClass(ItemEntity.class, new AABB(body.blockPosition()).inflate(3)).stream()
                        .mapToInt(e -> e.getItem().getCount())
                        .sum();
        h.assertValueEqual(onGround, expectedItems, "every worn, held and carried stack is recoverable once");
        h.assertTrue(
                h.getLevel().getEntitiesOfClass(ItemEntity.class, new AABB(body.blockPosition()).inflate(3)).stream()
                        .map(e -> e.getItem().getItem())
                        .collect(java.util.stream.Collectors.toSet())
                        .containsAll(java.util.List.of(
                                Items.STONE_AXE,
                                Items.SHIELD,
                                Items.IRON_HELMET,
                                Items.IRON_CHESTPLATE,
                                Items.IRON_LEGGINGS,
                                Items.IRON_BOOTS,
                                Items.TORCH)),
                "the exact equipment and bag items reached the world");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void refusedMenuDismissalLeavesFreeTimeRunning(GameTestHelper h) {
        int floor = 120;
        GameTestSupport.platformAt(h, floor, 16);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "roster-dismiss-free-time", 2, floor + 1, 2, true)
                .player();
        var runtime = GameTestSupport.runtime(h.getLevel().getServer());
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity body = manager.create(owner, "Busy").body().orElseThrow();
        CompanionId id = body.companionId().orElseThrow();
        var freeTime = runtime.sessions().freeTime();
        freeTime.start(body, FreeTime.Origin.COMMAND, "");
        h.assertTrue(freeTime.state(owner.getUUID()).on(), "free time starts on for the owner");

        CompanionRosterActions.dismiss(runtime, owner, new ControlRequest.DismissNamed(CompanionId.create()));

        h.assertTrue(manager.findById(id).isPresent(), "the missing target did not dismiss the body");
        h.assertTrue(
                freeTime.state(owner.getUUID()).on(), "a refused dismissal must leave the owner's free time running");

        CompanionRosterActions.dismiss(runtime, owner, new ControlRequest.DismissNamed(id));
        h.assertTrue(manager.findById(id).isEmpty(), "the selected companion is dismissed");
        h.assertTrue(!freeTime.state(owner.getUUID()).on(), "a successful dismissal ends free time");
        h.succeed();
    }

    /** Dismissing one companion ends only its free-time shift, leaving a sibling's shift running. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aNamedDismissalEndsOnlyThatCompanionsShift(GameTestHelper h) {
        int floor = 115;
        GameTestSupport.platformAt(h, floor, 16);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "roster-dismiss-scoped", 2, floor + 1, 2, true)
                .player();
        var runtime = GameTestSupport.runtime(h.getLevel().getServer());
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity first = manager.create(owner, "Ada").body().orElseThrow();
        CompanionEntity second = manager.create(owner, "Beck").body().orElseThrow();
        CompanionId firstId = first.companionId().orElseThrow();
        var service = runtime.freeTime();
        // Both companions carry their own shift on the owner record.
        service.start(owner.getUUID(), FreeTime.Origin.COMMAND, "", 0);
        service.beginShift(
                owner.getUUID(),
                first.companionId().orElseThrow(),
                "mine stone",
                java.util.List.of(),
                "",
                dev.friendai.agent.autonomy.NeedKind.GEAR,
                false,
                0,
                100_000);
        service.beginShift(
                owner.getUUID(),
                second.companionId().orElseThrow(),
                "chop wood",
                java.util.List.of(),
                "",
                dev.friendai.agent.autonomy.NeedKind.FARM,
                false,
                0,
                100_000);

        CompanionRosterActions.dismiss(runtime, owner, new ControlRequest.DismissNamed(firstId));

        h.assertTrue(manager.findById(firstId).isEmpty(), "the addressed companion is dismissed");
        h.assertValueEqual(
                service.state(owner.getUUID())
                        .shiftFor(second.companionId().orElseThrow())
                        .goal(),
                "chop wood",
                "the sibling's free-time shift is untouched by a named dismissal");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void refusedDismissalKeepsIdentityAndTheRejectedStack(GameTestHelper h) {
        int floor = 110;
        GameTestSupport.platformAt(h, floor, 16);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "roster-dismiss-refused", 2, floor + 1, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity body = manager.create(owner, "Kept").body().orElseThrow();
        body.setNoAi(true);
        CompanionId id = body.companionId().orElseThrow();
        body.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.DIAMOND_CHESTPLATE));
        body.inventory().setItem(0, new ItemStack(Items.COAL, 4));
        body.refuseDropForTest(stack -> stack.is(Items.DIAMOND_CHESTPLATE));

        var result = manager.dismissTarget(owner.getUUID(), id);

        h.assertTrue(!result.succeeded(), "a refused drop must not report a completed dismissal");
        h.assertTrue(manager.findById(id).isPresent(), "the body and identity remain present");
        h.assertTrue(manager.roster().roster().live(id), "the roster slot is not retired");
        h.assertValueEqual(
                body.getItemBySlot(EquipmentSlot.CHEST).getCount(), 1, "the rejected armor stays on the body");
        h.assertValueEqual(body.inventory().countItem(Items.COAL), 0, "the accepted bag stack left the body");
        int coal = h.getLevel().getEntitiesOfClass(ItemEntity.class, new AABB(body.blockPosition()).inflate(3)).stream()
                .filter(e -> e.getItem().is(Items.COAL))
                .mapToInt(e -> e.getItem().getCount())
                .sum();
        h.assertValueEqual(coal, 4, "the accepted drop exists once");

        body.refuseDropForTest(null);
        h.assertTrue(manager.dismiss(owner, id), "a later unblocked dismissal succeeds");
        int diamonds =
                h.getLevel().getEntitiesOfClass(ItemEntity.class, new AABB(body.blockPosition()).inflate(3)).stream()
                        .filter(e -> e.getItem().is(Items.DIAMOND_CHESTPLATE))
                        .mapToInt(e -> e.getItem().getCount())
                        .sum();
        h.assertValueEqual(diamonds, 1, "the armor is dropped once after the retry");
        h.assertTrue(manager.findById(id).isEmpty(), "the retried dismissal removes the body");
        h.succeed();
    }
}
