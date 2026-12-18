package dev.friendai.test;

import com.mojang.authlib.GameProfile;
import dev.friendai.entity.CompanionAnchors;
import dev.friendai.entity.CompanionControlResult;
import dev.friendai.entity.CompanionCreateResult;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.entity.CompanionRosterData;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.features.speech.tts.VoiceVariation;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.server.agent.chat.CompanionSpeaker;
import dev.friendai.server.net.CompanionRosterRequests;
import java.util.List;
import java.util.Optional;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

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
        h.assertTrue(first.entries().get(0).leader(), "the first created companion leads the crew");
        h.assertTrue(!first.entries().get(1).leader(), "a sibling is not the leader");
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
    public void aChosenLeaderIsStoredAndMarkedOnThePage(GameTestHelper h) {
        int floor = 14;
        GameTestSupport.platformAt(h, floor, 16);
        var online = GameTestSupport.onlinePlayer(h, "roster-leader", 2, floor + 1, 2, true);
        ServerPlayer owner = online.player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        var first = created(manager, owner, "Ada");
        h.assertTrue(first.created(), "first create should be admitted");
        var second = created(manager, owner, "Beck");
        h.assertTrue(second.created(), "second create should be admitted");
        CompanionId firstId = manager.resolveName(owner.getUUID(), "Ada").orElseThrow();
        CompanionId secondId = manager.resolveName(owner.getUUID(), "Beck").orElseThrow();
        CompanionEntity firstBody = first.body().orElseThrow();
        CompanionEntity secondBody = second.body().orElseThrow();
        h.assertValueEqual(manager.primaryId(owner.getUUID()), Optional.of(firstId), "the first created leads");
        h.assertTrue(firstBody.syncedLeader(), "the first body carries the leader mark");
        h.assertTrue(!secondBody.syncedLeader(), "a sibling does not carry the leader mark");

        h.assertTrue(manager.promote(owner.getUUID(), secondId), "the owner can promote a live sibling");
        h.assertValueEqual(manager.primaryId(owner.getUUID()), Optional.of(secondId), "the chosen leader is primary");
        h.assertTrue(!firstBody.syncedLeader(), "the previous leader loses the mark");
        h.assertTrue(secondBody.syncedLeader(), "the chosen leader carries the mark");

        var page = CompanionRosterRequests.page(manager, owner.getUUID(), Optional.empty());
        h.assertTrue(
                page.entries().stream()
                        .filter(entry -> entry.id().equals(secondId))
                        .allMatch(CompanionRosterRequests.RosterEntry::leader),
                "the page marks the chosen leader");
        h.assertTrue(
                page.entries().stream()
                        .filter(entry -> entry.id().equals(firstId))
                        .noneMatch(CompanionRosterRequests.RosterEntry::leader),
                "the previous leader is no longer marked");

        // A save and load is what the leader must survive: the same codec the world save uses.
        var encoded = CompanionRosterData.TYPE
                .codec()
                .encodeStart(net.minecraft.nbt.NbtOps.INSTANCE, manager.roster())
                .result()
                .orElseThrow();
        CompanionRosterData reloaded = CompanionRosterData.TYPE
                .codec()
                .parse(net.minecraft.nbt.NbtOps.INSTANCE, encoded)
                .result()
                .orElseThrow();
        h.assertValueEqual(
                reloaded.roster().primaryId(owner.getUUID()),
                Optional.of(secondId),
                "the chosen leader survives a save and load");
        h.assertTrue(manager.dismiss(owner, secondId), "the leader can be dismissed");
        h.assertTrue(firstBody.syncedLeader(), "the remaining companion takes the leader mark");
        h.assertTrue(
                !manager.promote(owner.getUUID(), CompanionId.create()),
                "an identity outside the roster cannot be promoted");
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
     *
     * <p>The private config batch is required here: the test flips a server-wide setting to prove the apply path
     * runs, and without its own copy that setting would stay flipped for every test after it in the shared world.
     */
    @GameTest(
            structure = GameTestArenas.ARENA_16,
            environment = "friendai-gametest:roster_config_apply",
            maxTicks = 200)
    public void applyingConfigKeepsEveryRosterName(GameTestHelper h) {
        int floor = 50;
        GameTestSupport.platformAt(h, floor, 16);
        var owner = GameTestSupport.onlinePlayer(h, "roster-name-sync", 2, floor + 1, 2, true);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        var first = created(manager, owner.player(), "Ada");
        var second = created(manager, owner.player(), "Beck");
        var runtime = GameTestSupport.runtime(h);
        var config = runtime.config();
        config.agent.maxReplans = config.agent.maxReplans == 0 ? 1 : 0;
        runtime.applyConfig(config);

        h.assertValueEqual(
                first.body().orElseThrow().getName().getString(), "Ada", "the first body keeps its roster name");
        h.assertValueEqual(
                second.body().orElseThrow().getName().getString(), "Beck", "the second body keeps its roster name");
        h.succeed();
    }

    /**
     * A second body claiming an identity that already has a live one is rejected, and the fresh identity it gets
     * must be indexed too. Otherwise the rejected body is reachable by nothing: an owner-wide sweep would miss it and
     * a load callback pair would leave it invisible.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aRejectedDuplicateBodyIsStillIndexedUnderItsFreshIdentity(GameTestHelper h) {
        int floor = 60;
        GameTestSupport.platformAt(h, floor, 16);
        var owner = GameTestSupport.onlinePlayer(h, "roster-duplicate", 2, floor + 1, 2, true);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity admitted = manager.create(owner.player(), "Ada").body().orElseThrow();
        CompanionId shared = admitted.companionId().orElseThrow();

        CompanionEntity duplicate = FriendaiEntities.COMPANION.create(h.getLevel(), EntitySpawnReason.COMMAND);
        h.assertTrue(duplicate != null, "a duplicate body can be built");
        duplicate.setOwner(owner.player().getUUID());
        duplicate.bindCompanionId(shared);
        // Admission alone, as a load callback runs it: the world insertion callback registers the body a second
        // time, which would make an unindexed identity look indexed.
        manager.register(duplicate);

        CompanionId fresh = duplicate.companionId().orElseThrow();
        h.assertTrue(!fresh.equals(shared), "the rejected body got a fresh identity");
        h.assertTrue(manager.findById(fresh).isPresent(), "the fresh identity is indexed, not just bound");
        h.assertTrue(
                manager.loadedForOwner(owner.player().getUUID()).stream()
                        .anyMatch(body -> body.getUUID().equals(duplicate.getUUID())),
                "an owner-wide lookup finds the rejected body");
        h.assertValueEqual(
                manager.findById(shared).orElseThrow().getUUID(),
                admitted.getUUID(),
                "the admitted body keeps the shared identity");
        // The body is a real body in the world, so the menu has to show it and let the owner dismiss it.
        var page = CompanionRosterRequests.page(manager, owner.player().getUUID(), Optional.empty());
        h.assertTrue(
                page.entries().stream().anyMatch(entry -> entry.id().equals(fresh) && entry.present()),
                "the rejected body appears in the roster as a loaded companion");
        h.assertTrue(manager.dismiss(owner.player(), fresh), "the owner can dismiss the body the roster lists");
        h.assertTrue(manager.findById(fresh).isEmpty(), "the dismissed body is gone");
        h.succeed();
    }

    /**
     * A body that loads from an older copy of the world under a name a live companion already holds must not take
     * that address when the roster reconciles it. The owner's spoken name keeps reaching the companion they named;
     * the stranger gets a row of its own, which the menu shows and can dismiss, instead of stealing the orders.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aStrangerLoadedUnderAnOwnedNameDoesNotStealIt(GameTestHelper h) {
        int floor = 80;
        GameTestSupport.platformAt(h, floor, 16);
        var owner = GameTestSupport.onlinePlayer(h, "roster-name-clash", 2, floor + 1, 2, true);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity named = created(manager, owner.player(), "Ada").body().orElseThrow();
        CompanionId namedId = named.companionId().orElseThrow();

        // A separate body of the same owner, as an old copy of the world would load it: an identity nobody has
        // published yet, carrying the same name.
        CompanionEntity stranger = FriendaiEntities.COMPANION.create(h.getLevel(), EntitySpawnReason.COMMAND);
        h.assertTrue(stranger != null, "a stranger body can be built");
        stranger.setOwner(owner.player().getUUID());
        stranger.bindCompanionId(CompanionId.create());
        // Place the body in the arena's loaded chunks so the entity-load callback indexes it before the assertions.
        stranger.snapTo(
                owner.player().getX(), owner.player().getY(), owner.player().getZ(), 0, 0);
        h.getLevel().addFreshEntity(stranger);
        CompanionId strangerId = stranger.companionId().orElseThrow();
        h.assertTrue(!strangerId.equals(namedId), "precondition: the stranger has its own identity");
        manager.roster().roster().ensurePublished(owner.player().getUUID(), strangerId, stranger.getUUID(), "Ada");

        h.assertValueEqual(
                manager.resolveName(owner.player().getUUID(), "Ada").orElse(null),
                namedId,
                "the spoken name still reaches the companion the owner named");
        h.assertTrue(manager.findById(strangerId).isPresent(), "the stranger is still indexed and dismissable");
        h.assertTrue(
                !manager.roster()
                        .roster()
                        .entry(strangerId)
                        .orElseThrow()
                        .name()
                        .equals("Ada"),
                "the stranger must not answer to a name another companion holds");
        h.succeed();
    }

    /** Newly created siblings get distinct automatic voice slots that survive rename and body re-registration. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void createdSiblingsGetDistinctStableVoiceSlots(GameTestHelper h) {
        int floor = 150;
        GameTestSupport.platformAt(h, floor, 16);
        var online = GameTestSupport.onlinePlayer(h, "roster-voices", 2, floor + 1, 2, true);
        ServerPlayer owner = online.player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity first = created(manager, owner, "VoiceAda").body().orElseThrow();
        CompanionEntity second = created(manager, owner, "VoiceBeck").body().orElseThrow();
        CompanionEntity third = created(manager, owner, "VoiceCyd").body().orElseThrow();
        int a = CompanionSpeaker.voiceSlotFor(first);
        int b = CompanionSpeaker.voiceSlotFor(second);
        int c = CompanionSpeaker.voiceSlotFor(third);
        h.assertTrue(
                a != b && b != c && a != c, "three siblings speak with distinct variations: " + a + "," + b + "," + c);
        for (int slot : new int[] {a, b, c}) {
            h.assertTrue(slot >= 0 && slot < VoiceVariation.SLOT_COUNT, "bounded slot: " + slot);
        }
        h.assertTrue(
                manager.rename(owner.getUUID(), first.companionId().orElseThrow(), "RenamedVoice")
                        instanceof CompanionControlResult.Ok,
                "the first companion can be renamed");
        h.assertValueEqual(CompanionSpeaker.voiceSlotFor(first), a, "rename keeps the same voice slot");
        manager.unregister(second);
        manager.register(second);
        h.assertValueEqual(CompanionSpeaker.voiceSlotFor(second), b, "reloading the body keeps the same voice slot");
        h.succeed();
    }

    /** Legacy summon must not replace an unloaded living body; loading the original keeps its identity and stock. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void legacySummonKeepsAnUnloadedLivingBodyInsteadOfReplacingIt(GameTestHelper h) {
        int floor = 170;
        GameTestSupport.platformAt(h, floor, 16);
        var online = GameTestSupport.onlinePlayer(h, "roster-unloaded-summon", 2, floor + 1, 2, true);
        ServerPlayer owner = online.player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity original = created(manager, owner, "Kept").body().orElseThrow();
        CompanionId id = original.companionId().orElseThrow();
        original.inventory().addItem(new ItemStack(Items.DIAMOND, 3));
        CompanionAnchors anchors = h.getLevel().getServer().getDataStorage().computeIfAbsent(CompanionAnchors.TYPE);
        anchors.put(id, new CompanionAnchors.Anchor(h.getLevel().dimension(), original.chunkPosition()));
        manager.unregister(original);

        CompanionEntity summoned = manager.summon(owner);

        h.assertTrue(summoned == null, "legacy summon must not build a replacement for a living unloaded body");
        h.assertTrue(manager.findById(id).isEmpty(), "no empty duplicate was admitted");
        h.assertTrue(manager.roster().roster().live(id), "the identity remains live in the roster");
        h.assertTrue(manager.loadedForOwner(owner.getUUID()).isEmpty(), "no new body took the owner's slot");

        manager.register(original);
        h.assertTrue(manager.findById(id).orElse(null) == original, "the loaded original keeps the identity");
        h.assertValueEqual(original.inventory().countItem(Items.DIAMOND), 3, "its carried stock survived");
        h.assertValueEqual(manager.loadedForOwner(owner.getUUID()).size(), 1, "only the original body exists");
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
