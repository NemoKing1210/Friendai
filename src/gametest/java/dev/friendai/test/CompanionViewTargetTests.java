package dev.friendai.test;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.execution.TaskDisposition;
import dev.friendai.execution.history.TaskRecord;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.protocol.control.ControlRequest;
import dev.friendai.server.net.CompanionRosterRequests;
import dev.friendai.server.net.SnapshotBuilder;
import dev.friendai.server.runtime.ServerRuntime;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;

/**
 * The strip's view target: the menu describes the companion the owner selected, never the primary under another
 * tab, and falls back to the primary when the target stops resolving.
 */
public class CompanionViewTargetTests {
    /** A selected sibling is what the snapshot describes, and the resolver refuses to act on anything else. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aSelectedCompanionIsWhatTheMenuDescribes(GameTestHelper h) {
        int floor = 160;
        GameTestSupport.platformAt(h, floor, 16);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "view-target", 2, floor + 1, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity first = manager.create(owner, "Ada").body().orElseThrow();
        CompanionEntity second = manager.create(owner, "Beck").body().orElseThrow();
        CompanionId secondId = second.companionId().orElseThrow();
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        // The roster lists Beck after Ada, so a menu that ignored the selection would describe Ada.
        h.assertTrue(first.companionId().isPresent(), "the primary is registered");

        var described = SnapshotBuilder.build(runtime, owner, secondId, 0);
        var primary = SnapshotBuilder.build(runtime, owner, 0);

        h.assertValueEqual(described.companionName(), "Beck", "the snapshot follows the selection");
        h.assertValueEqual(primary.companionName(), "Ada", "without a selection the primary is unchanged");
        h.assertTrue(described.present(), "a loaded sibling is present");
        h.succeed();
    }

    /** A target that is not one of the owner's live entries falls back to the primary instead of showing nothing. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aForeignOrRetiredTargetFallsBackToThePrimary(GameTestHelper h) {
        int floor = 170;
        GameTestSupport.platformAt(h, floor, 16);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "view-fallback", 2, floor + 1, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        manager.create(owner, "Ada").body().orElseThrow();
        CompanionEntity second = manager.create(owner, "Beck").body().orElseThrow();
        CompanionId secondId = second.companionId().orElseThrow();
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        CompanionId foreign = CompanionId.create();

        var unknown = CompanionRosterRequests.menuBody(manager, owner.getUUID(), foreign);
        h.assertTrue(unknown.isPresent(), "an unknown identity still shows the owner's own menu");

        h.assertTrue(manager.dismiss(owner, secondId), "the selected companion is dismissed");
        var retired = CompanionRosterRequests.menuBody(manager, owner.getUUID(), secondId);
        var after = SnapshotBuilder.build(runtime, owner, secondId, 0);

        h.assertValueEqual(
                retired.flatMap(CompanionEntity::companionId).orElse(null),
                manager.primaryId(owner.getUUID()).orElse(null),
                "a retired identity resolves to the primary");
        h.assertValueEqual(after.companionName(), "Ada", "the panel never keeps a dismissed companion's tab");
        h.succeed();
    }

    /** An unloaded sibling keeps its roster name in the panel rather than the primary's data under its tab. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void anUnloadedSiblingIsNeverShownAsThePrimary(GameTestHelper h) {
        int floor = 180;
        GameTestSupport.platformAt(h, floor, 16);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "view-unloaded", 2, floor + 1, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        manager.create(owner, "Ada").body().orElseThrow();
        CompanionEntity second = manager.create(owner, "Beck").body().orElseThrow();
        CompanionId secondId = second.companionId().orElseThrow();
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        // Take the body out of the world without retiring the identity, which is what a dim change looks like.
        second.discard();
        manager.unregister(second);
        h.runAfterDelay(1, () -> {
            var described = SnapshotBuilder.build(runtime, owner, secondId, 0);
            h.assertFalse(described.present(), "an unloaded body is not shown as present");
            h.assertValueEqual(described.companionName(), "Beck", "the tab keeps the roster name");
            h.assertValueEqual(described.present(), false, "the panel never falls through to a sibling's body");
            h.succeed();
        });
    }

    /** Selecting resolves only for the caller's own live entries: a foreign identity is never accepted. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aSelectionOfAnotherOwnersCompanionIsRefused(GameTestHelper h) {
        int floor = 190;
        GameTestSupport.platformAt(h, floor, 16);
        ServerPlayer caller = GameTestSupport.onlinePlayer(h, "view-caller", 2, floor + 1, 2, true)
                .player();
        ServerPlayer other = GameTestSupport.onlinePlayer(h, "view-other", 6, floor + 1, 6, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        manager.create(caller, "Ada").body().orElseThrow();
        CompanionId theirs = manager.create(other, "Theirs")
                .body()
                .orElseThrow()
                .companionId()
                .orElseThrow();

        h.assertTrue(
                CompanionRosterRequests.resolve(manager, caller.getUUID(), theirs)
                        .isEmpty(),
                "another owner's companion never resolves");
        h.assertTrue(
                CompanionRosterRequests.menuBody(manager, caller.getUUID(), theirs)
                        .flatMap(CompanionEntity::companionId)
                        .filter(theirs::equals)
                        .isEmpty(),
                "the menu falls back instead of switching to a foreign body");
        h.assertTrue(
                CompanionRosterRequests.resolve(manager, other.getUUID(), theirs)
                        .isPresent(),
                "its real owner still resolves it");
        h.succeed();
    }

    /**
     * The Tasks tab and every legacy control describe the body the strip shows: a sibling's history is never listed
     * under another sibling's tab, and a legacy pause reaches the selected body rather than the primary.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void thePanelHistoryAndLegacyControlsFollowTheSelectedBody(GameTestHelper h) {
        int floor = 200;
        GameTestSupport.platformAt(h, floor, 16);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "view-history", 2, floor + 1, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity first = manager.create(owner, "Ada").body().orElseThrow();
        CompanionEntity second = manager.create(owner, "Beck").body().orElseThrow();
        CompanionId secondId = second.companionId().orElseThrow();
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        runtime.sessions()
                .debug()
                .historyOf(secondId)
                .add(new TaskRecord(1, "mine", TaskDisposition.SUCCESS, "mined a log"));

        var primary = SnapshotBuilder.build(runtime, owner, 0);
        var selected = SnapshotBuilder.build(runtime, owner, secondId, 0);

        h.assertTrue(
                primary.history().stream().noneMatch(row -> row.toolName().equals("mine")),
                "the primary tab never lists its sibling's work");
        h.assertTrue(
                selected.history().stream().anyMatch(row -> row.toolName().equals("mine")),
                "the selected tab lists the work of the body it shows");

        // A mock player never negotiates the roster family, so the test sets the selection the way the roster gate
        // would: the menu has to be subscribed first, and selecting before it opens must not outlive it.
        runtime.sessions().debug().subscribe(owner.getUUID());
        runtime.debugStream().selectCompanion(runtime, owner.getUUID(), secondId);
        TestMenuRequests.handle(owner, new ControlRequest.SetPaused(true));
        h.assertTrue(first.executionCoordinator().manualPause() == false, "the primary keeps working");
        h.assertTrue(second.executionCoordinator().manualPause(), "the selected body is the one that pauses");
        h.succeed();
    }

    /**
     * A selection that no longer resolves falls back to the primary body, so the panel and its Tasks tab must
     * describe that body. Reading history by the stale selection would show a removed companion's work under the
     * living body's panel.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void anUnresolvableSelectionShowsThePrimaryBodysHistory(GameTestHelper h) {
        int floor = 210;
        GameTestSupport.platformAt(h, floor, 16);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "view-fallback", 2, floor + 1, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity primary = manager.create(owner, "Ada").body().orElseThrow();
        CompanionId primaryId = primary.companionId().orElseThrow();
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        runtime.sessions().debug().historyOf(primaryId).add(new TaskRecord(1, "mine", TaskDisposition.SUCCESS, "dug"));
        CompanionId stale = CompanionId.create();
        runtime.sessions().debug().historyOf(stale).add(new TaskRecord(2, "build", TaskDisposition.SUCCESS, "built"));

        var snapshot = SnapshotBuilder.build(runtime, owner, stale, 0);

        h.assertTrue(
                snapshot.history().stream().anyMatch(row -> row.toolName().equals("mine")),
                "the panel falls back to the primary body, so its history is listed");
        h.assertTrue(
                snapshot.history().stream().noneMatch(row -> row.toolName().equals("build")),
                "a stale selection's history is never shown under the primary's panel");
        runtime.sessions().debug().subscribe(owner.getUUID());
        runtime.debugStream().selectCompanion(runtime, owner.getUUID(), stale);
        TestMenuRequests.handle(owner, new ControlRequest.SetPaused(true));
        h.assertTrue(!primary.executionCoordinator().manualPause(), "the sibling does not receive a stale tab's pause");
        h.succeed();
    }
}
