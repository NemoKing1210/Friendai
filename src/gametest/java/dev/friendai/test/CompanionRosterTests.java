package dev.friendai.test;

import com.mojang.authlib.GameProfile;
import dev.friendai.entity.CompanionControlResult;
import dev.friendai.entity.CompanionCreateResult;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.server.net.CompanionRosterRequests;
import java.util.List;
import java.util.Optional;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/** Server-side roster paging and target resolution, without a network round trip. */
public class CompanionRosterTests {
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aRosterPageStopsAtThirtyTwoAndOrdersByCreation(GameTestHelper h) {
        int floor = 10;
        GameTestSupport.platformAt(h, floor, 16);
        var online = GameTestSupport.onlinePlayer(h, "roster-page", 2, floor + 1, 2, true);
        ServerPlayer owner = online.player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        h.assertTrue(created(manager, owner, "Ada").created(), "first create should be admitted");
        h.assertTrue(created(manager, owner, "Beck").created(), "second create should be admitted");
        for (int i = 0; i < 34; i++) {
            CompanionId id = CompanionId.create();
            h.assertTrue(
                    manager.roster()
                            .reserve(owner.getUUID(), id, "Member " + i, id, 0)
                            .admitted(),
                    "reserve " + i + " should be admitted");
        }
        CompanionEntity beck = manager.resolveName(owner.getUUID(), "Beck")
                .flatMap(manager::findById)
                .orElseThrow();
        beck.executionCoordinator().setManualPause(true);

        var first = CompanionRosterRequests.page(manager, owner.getUUID(), Optional.empty());

        h.assertTrue(
                first.entries().size() == 32,
                "a page holds at most 32 entries, got " + first.entries().size());
        h.assertTrue(first.hasMore(), "36 members do not fit on one page");
        h.assertTrue(first.next().isPresent(), "a truncated page carries a cursor");
        h.assertTrue(first.entries().get(0).name().equals("Ada"), "creation order starts at Ada");
        h.assertTrue(first.entries().get(1).name().equals("Beck"), "then Beck");
        h.assertTrue(first.entries().get(2).name().equals("Member 0"), "reserved members follow in order");
        h.assertTrue(first.entries().get(0).present(), "a created companion has a loaded body");
        h.assertTrue(first.entries().get(0).status().equals("idle"), "an unoccupied body is idle");
        h.assertTrue(first.entries().get(1).status().equals("paused"), "the owner's pause shows as paused");
        h.assertTrue(!first.entries().get(2).present(), "a reserved slot has no body yet");
        h.assertTrue(first.entries().get(2).status().equals("unavailable"), "no body reads as unavailable");

        var second = CompanionRosterRequests.page(manager, owner.getUUID(), first.next());

        h.assertTrue(second.entries().size() == 4, "the rest of the roster fits the second page");
        h.assertTrue(!second.hasMore(), "the second page is the last");
        h.assertTrue(second.next().isEmpty(), "the last page has no cursor");
        h.assertTrue(second.revision() == first.revision(), "unchanged membership keeps the revision");
        List<String> tail = second.entries().stream()
                .map(CompanionRosterRequests.RosterEntry::name)
                .toList();
        h.assertTrue(
                tail.equals(List.of("Member 30", "Member 31", "Member 32", "Member 33")),
                "the second page continues creation order: " + tail);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aForeignCompanionIdIsNeverResolvedForAnAction(GameTestHelper h) {
        int floor = 20;
        GameTestSupport.platformAt(h, floor, 16);
        var callerOnline = GameTestSupport.onlinePlayer(h, "roster-caller", 2, floor + 1, 2, true);
        var otherOnline = GameTestSupport.onlinePlayer(h, "roster-other", 6, floor + 1, 6, true);
        ServerPlayer callerOwner = callerOnline.player();
        ServerPlayer otherOwner = otherOnline.player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        h.assertTrue(created(manager, callerOwner, "Mine").created(), "the caller's own create should be admitted");
        var foreign = created(manager, otherOwner, "Theirs");
        h.assertTrue(foreign.created(), "the other owner's create should be admitted");
        CompanionEntity foreignBody = foreign.body().orElseThrow();
        CompanionId foreignId = foreignBody.companionId().orElseThrow();

        h.assertTrue(
                CompanionRosterRequests.resolve(manager, callerOwner.getUUID(), foreignId)
                        .isEmpty(),
                "a foreign identity does not resolve");
        h.assertTrue(
                CompanionRosterRequests.call(manager, callerOwner.getUUID(), foreignId)
                        instanceof CompanionControlResult.Missing,
                "call never falls back to a foreign body");
        h.assertTrue(
                CompanionRosterRequests.dismiss(manager, callerOwner.getUUID(), foreignId)
                        instanceof CompanionControlResult.Missing,
                "dismiss never falls back to a foreign body");
        h.assertTrue(
                CompanionRosterRequests.rename(manager, callerOwner.getUUID(), foreignId, "Stolen")
                        instanceof CompanionControlResult.Missing,
                "rename never falls back to a foreign body");
        h.assertTrue(
                CompanionRosterRequests.stop(
                                GameTestSupport.runtime(h.getLevel().getServer())
                                        .sessions(),
                                manager,
                                callerOwner.getUUID(),
                                foreignId)
                        instanceof CompanionControlResult.Missing,
                "stop never falls back to a foreign body");
        h.assertTrue(
                CompanionRosterRequests.teleport(manager, callerOwner, foreignId)
                        instanceof CompanionControlResult.Missing,
                "teleport never falls back to a foreign body");
        h.assertTrue(!foreignBody.isRemoved(), "the foreign body is untouched");
        h.assertTrue(
                manager.roster().roster().entry(foreignId).orElseThrow().name().equals("Theirs"),
                "the foreign address is untouched");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aStaleCompanionIdDoesNotFallBackToThePrimary(GameTestHelper h) {
        int floor = 30;
        GameTestSupport.platformAt(h, floor, 16);
        var online = GameTestSupport.onlinePlayer(h, "roster-stale", 2, floor + 1, 2, true);
        ServerPlayer owner = online.player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        var first = created(manager, owner, "Ada");
        var second = created(manager, owner, "Beck");
        h.assertTrue(first.created() && second.created(), "both creates should be admitted");
        CompanionId stale = first.body().orElseThrow().companionId().orElseThrow();
        CompanionId live = second.body().orElseThrow().companionId().orElseThrow();
        h.assertTrue(manager.dismissTarget(owner.getUUID(), stale).succeeded(), "Ada is dismissed");
        h.assertTrue(manager.primaryId(owner.getUUID()).equals(Optional.of(live)), "Beck is the primary now");

        h.assertTrue(
                CompanionRosterRequests.resolve(manager, owner.getUUID(), stale).isEmpty(),
                "a retired identity does not resolve");
        h.assertTrue(
                CompanionRosterRequests.call(manager, owner.getUUID(), stale) instanceof CompanionControlResult.Missing,
                "call on a retired identity reports it missing instead of calling the primary");
        h.assertTrue(
                CompanionRosterRequests.stop(
                                GameTestSupport.runtime(h.getLevel().getServer())
                                        .sessions(),
                                manager,
                                owner.getUUID(),
                                stale)
                        instanceof CompanionControlResult.Missing,
                "stop on a retired identity reports it missing");
        CompanionId unknown = CompanionId.create();
        h.assertTrue(
                CompanionRosterRequests.teleport(manager, owner, unknown) instanceof CompanionControlResult.Missing,
                "an unknown identity reports it missing");
        h.assertTrue(manager.findById(live).isPresent(), "the primary body was not moved or stopped");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aReconnectKeepsTheSelectedIdentityPresent(GameTestHelper h) {
        int floor = 40;
        GameTestSupport.platformAt(h, floor, 16);
        var owner = GameTestSupport.onlinePlayer(h, "roster-reconnect", 2, floor + 1, 2, true);
        MinecraftServer server = h.getLevel().getServer();
        CompanionManager manager = CompanionManager.get(server);
        var made = created(manager, owner.player(), "Ada");
        h.assertTrue(made.created(), "the create should be admitted");
        CompanionId selected = made.body().orElseThrow().companionId().orElseThrow();
        GameProfile profile = owner.player().getGameProfile();

        var before = CompanionRosterRequests.page(manager, owner.id(), Optional.empty());
        h.assertTrue(
                before.entries().stream().anyMatch(entry -> entry.id().equals(selected)),
                "the selected identity is on the first page");

        var runtime = GameTestSupport.runtime(server);
        runtime.onOwnerLeft(owner.player());
        server.getPlayerList().remove(owner.player());
        var again = GameTestSupport.onlinePlayer(h, profile, 2, floor + 1, 2);
        GameTestSupport.runtime(server).onOwnerJoined(again.player());

        var after = CompanionRosterRequests.page(manager, owner.id(), Optional.empty());
        h.assertTrue(
                after.entries().stream().anyMatch(entry -> entry.id().equals(selected)),
                "the selected identity stays present after a reconnect");
        h.assertTrue(after.revision() == before.revision(), "a reconnect does not change membership");
        h.assertTrue(
                after.entries().stream()
                        .filter(entry -> entry.id().equals(selected))
                        .findFirst()
                        .orElseThrow()
                        .name()
                        .equals("Ada"),
                "the selected identity keeps its name");
        h.succeed();
    }

    /**
     * A live config apply must never erase a roster name: the configured default reaches a body whose owner never
     * named it, not a companion the roster already addresses. Before this test, an apply renamed every body to the
     * configured default, so two siblings both answered to one name and a spoken name reached neither.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void applyingConfigKeepsEveryRosterName(GameTestHelper h) {
        int floor = 50;
        GameTestSupport.platformAt(h, floor, 16);
        var owner = GameTestSupport.onlinePlayer(h, "roster-name-sync", 2, floor + 1, 2, true);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        var first = created(manager, owner.player(), "Ada");
        var second = created(manager, owner.player(), "Beck");
        var runtime = GameTestSupport.runtime(h);
        var config = runtime.config();
        config.agent.plannerMode = config.agent.plannerMode.equals("off") ? "auto" : "off";
        runtime.applyConfig(config);

        h.assertValueEqual(
                first.body().orElseThrow().getName().getString(), "Ada", "the first body keeps its roster name");
        h.assertValueEqual(
                second.body().orElseThrow().getName().getString(), "Beck", "the second body keeps its roster name");
        h.succeed();
    }

    private static CompanionCreateResult created(CompanionManager manager, ServerPlayer owner, String name) {
        CompanionCreateResult result = manager.create(owner, name);
        if (!result.created()) {
            throw new AssertionError(
                    "create " + name + " failed: " + result.reason().orElse("no body"));
        }
        return result;
    }
}
