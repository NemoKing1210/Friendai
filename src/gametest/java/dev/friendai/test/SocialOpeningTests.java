package dev.friendai.test;

import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.agent.turn.LlmGateway;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionLifeData;
import dev.friendai.entity.CompanionManager;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.features.interaction.minecraft.task.WaitTask;
import dev.friendai.features.social.OwnerConversation;
import dev.friendai.foundation.conversation.Audience;
import dev.friendai.server.agent.chat.ChatRouter;
import dev.friendai.server.net.AuthenticatedRequestContext;
import dev.friendai.server.net.VoiceTranscriptHandler;
import dev.friendai.server.runtime.ServerRuntime;
import dev.friendai.testutil.RecordingSpeaker;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.Vec3;

/** The companion may start a line about what happened, with no tools and no invented work. */
public class SocialOpeningTests {
    private static final class Script implements LlmGateway {
        final List<List<Message>> requests = Collections.synchronizedList(new ArrayList<>());
        final List<Integer> toolCounts = Collections.synchronizedList(new ArrayList<>());

        @Override
        public CompletableFuture<LlmResponse> complete(String system, List<Message> messages, List<ToolSpec> tools) {
            requests.add(new ArrayList<>(messages));
            toolCounts.add(tools.size());
            return CompletableFuture.completedFuture(
                    new LlmResponse("I am back.", List.of(), StopReason.END, new Usage(0, 0)));
        }
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 500)
    public void ownerAnswersTeachTasteAndSilenceForgetsIt(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        UUID ownerId = owner.getUUID();
        setOwnerLanguage(runtime, ownerId, "English");
        Script script = new Script();
        runtime.sessions().setGatewayOverride(ownerId, script);
        CompanionManager.get(h.getLevel().getServer()).summon(owner);
        var book = runtime.memory().book(ownerId);
        int[] factId = {addFishingFact(ownerId, book)};
        String topic = "owner stated earlier (preference): Do you like fishing?";
        long[] clock = {h.getLevel().getGameTime() + 1_000};
        h.runAfterDelay(40, () -> {
            h.assertValueEqual(
                    openingsAbout(socialOpenings(script), topic), 1, "the first grounded question is posted");
            runtime.socialDirector().ownerSpoke(ownerId, clock[0] + 100, "yes, I like fishing");
            book.removeFact(factId[0]);
            factId[0] = addFishingFact(ownerId, book);
            clock[0] += 9_000;
            runtime.socialDirector().tickOpeningsFor(ownerId, runtime, clock[0]);
            h.runAfterDelay(40, () -> {
                h.assertValueEqual(
                        openingsAbout(socialOpenings(script), topic), 2, "the second same-subject question is posted");
                runtime.socialDirector().ownerSpoke(ownerId, clock[0] + 100, "yes, I like fishing");
                h.assertValueEqual(
                        runtime.socialDirector().learnedWeight(ownerId, topic),
                        1,
                        "two answers mark the subject liked");
                book.removeFact(factId[0]);
                factId[0] = addFishingFact(ownerId, book);
                clock[0] += 10_000;
                runtime.socialDirector().tickOpeningsFor(ownerId, runtime, clock[0]);
                h.runAfterDelay(40, () -> {
                    h.assertValueEqual(openingsAbout(socialOpenings(script), topic), 3, "the third question is posted");
                    runtime.socialDirector().tickOpeningsFor(ownerId, runtime, clock[0] + 1_901);
                    h.assertValueEqual(
                            runtime.socialDirector().learnedWeight(ownerId, topic),
                            0,
                            "a matched silence marks the subject ignored");
                    h.succeed();
                });
            });
        });
        runtime.socialDirector().tickOpeningsFor(ownerId, runtime, clock[0]);
    }

    private static int addFishingFact(UUID ownerId, dev.friendai.features.memory.MemoryBook book) {
        return book.addFact(
                        new dev.friendai.features.memory.Subject.Player(ownerId),
                        dev.friendai.features.memory.Category.PREFERENCE,
                        "Do you like fishing?",
                        ownerId,
                        "social-taste",
                        0,
                        dev.friendai.features.memory.MemoryLimits.DEFAULTS)
                .id();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void severalNearbyMobsBecomeOneDangerLine(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionManager.get(h.getLevel().getServer()).summon(owner);
        Zombie first = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 5, 2, 5);
        Zombie second = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 6, 2, 5);
        first.setNoAi(true);
        second.setNoAi(true);
        long[] clock = {1_000};
        h.succeedWhen(() -> {
            clock[0] += 50;
            runtime.socialDirector().tickOpeningsFor(owner.getUUID(), runtime, clock[0]);
            List<String> openings = socialOpenings(script);
            if (openings.isEmpty()) {
                return;
            }
            h.assertValueEqual(
                    openingsAbout(openings, "nearby hostile mobs: 2 zombies"),
                    1,
                    "one grouped structured danger fact for the group: " + openings);
            h.assertValueEqual(
                    openingsAbout(openings, "nearby hostile mobs"), 1, "no per-mob danger facts: " + openings);
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void aJournalEntryReachesTheOwnerAsOneToollessLine(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionManager.get(h.getLevel().getServer()).summon(owner);
        runtime.memory()
                .book(owner.getUUID())
                .recordHappening(
                        owner.getUUID(),
                        new dev.friendai.foundation.social.Happening(
                                dev.friendai.foundation.social.Happening.Kind.DEATH,
                                dev.friendai.foundation.social.Happening.Importance.HIGH,
                                0,
                                "death:1",
                                "you died to a creeper"));

        h.succeedWhen(() -> {
            boolean seen = false;
            synchronized (script.requests) {
                for (int i = 0; i < script.requests.size(); i++) {
                    String text = script.requests.get(i).toString();
                    if (text.contains("[event] social") && text.contains("creeper")) {
                        seen = true;
                        h.assertValueEqual(script.toolCounts.get(i), 0, "a social opening must offer no tools");
                    }
                }
            }
            h.assertTrue(seen, "the journal entry should have reached the owner as one line");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void quietCrewKeepsOrdinaryNewsInTheJournalButCanRaiseImportantNews(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionManager.get(h.getLevel().getServer()).summon(owner);
        runtime.socialDirector().setRoutineSpeech(owner.getUUID(), false);
        var book = runtime.memory().book(owner.getUUID());
        book.recordHappening(
                owner.getUUID(),
                new dev.friendai.foundation.social.Happening(
                        dev.friendai.foundation.social.Happening.Kind.ADVANCEMENT,
                        dev.friendai.foundation.social.Happening.Importance.HIGH,
                        0,
                        "advancement:quiet-crew",
                        "you found the cave opening"));

        h.runAfterDelay(80, () -> {
            h.assertTrue(socialOpenings(script).isEmpty(), "quiet mode should leave ordinary news unspoken");
            h.assertTrue(
                    journalKeys(runtime, owner).contains("advancement:quiet-crew"), "the journal still has the fact");
            book.recordHappening(
                    owner.getUUID(),
                    new dev.friendai.foundation.social.Happening(
                            dev.friendai.foundation.social.Happening.Kind.DEATH,
                            dev.friendai.foundation.social.Happening.Importance.HIGH,
                            1,
                            "death:quiet-crew",
                            "you died to a skeleton"));
            h.succeedWhen(() -> {
                var openings = socialOpenings(script);
                h.assertValueEqual(openingsAbout(openings, "you died to a skeleton"), 1, "important news can speak");
                h.assertValueEqual(
                        openingsAbout(openings, "you found the cave opening"), 0, "ordinary news stays quiet");
            });
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 500)
    public void aVerifiedNearbyDangerOpensOneToollessLine(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        Zombie zombie = h.spawn(EntityTypes.ZOMBIE, 5, 2, 4);
        long[] first = {0};
        h.succeedWhen(() -> {
            int seen = socialOpeningsAbout(script, "zombie");
            if (seen == 0) return;
            if (first[0] == 0) {
                first[0] = h.getTick();
                h.assertValueEqual(seen, 1, "the danger is announced once");
                synchronized (script.requests) {
                    for (int i = 0; i < script.requests.size(); i++) {
                        if (script.requests.get(i).toString().contains("[event] social")
                                && script.requests.get(i).toString().contains("zombie")) {
                            h.assertValueEqual(script.toolCounts.get(i), 0, "a social opening offers no tools");
                        }
                    }
                }
                return;
            }
            if (h.getTick() > first[0] + 80) {
                h.assertValueEqual(socialOpeningsAbout(script, "zombie"), 1, "an unchanged danger does not repeat");
                h.assertTrue(companion.isAlive(), "the companion is still there");
                h.assertTrue(zombie.isAlive(), "the danger is still there");
            }
        });
    }

    private static int socialOpeningsAbout(Script script, String word) {
        int count = 0;
        synchronized (script.requests) {
            for (List<Message> request : script.requests) {
                String text = request.toString();
                if (text.contains("[event] social") && text.contains(word)) count++;
            }
        }
        return count;
    }

    @GameTest(maxTicks = 300)
    public void anAdvancementLandsInTheJournal(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        CompanionManager.get(h.getLevel().getServer()).summon(owner);
        var holder = runtime.server()
                .getAdvancements()
                .get(net.minecraft.resources.Identifier.withDefaultNamespace("story/mine_stone"));
        h.assertTrue(holder != null, "the root advancement must exist");
        String criterion = holder.value().criteria().keySet().iterator().next();

        boolean awarded = owner.getAdvancements().award(holder, criterion);

        h.assertTrue(awarded, "the advancement should have been awarded");
        h.succeedWhen(() -> {
            var entry =
                    runtime
                            .memory()
                            .book(owner.getUUID())
                            .journal(owner.getUUID())
                            .recent(compatibilityLimit())
                            .stream()
                            .filter(record -> record.key().equals("advancement:minecraft:story/mine_stone"))
                            .findFirst()
                            .orElse(null);
            h.assertTrue(entry != null, "an announced advancement must reach the owner's journal");
            h.assertValueEqual(
                    entry.text(), "you earned Stone Age", "the stored sentence uses the canonical English title");
        });
    }

    private static int compatibilityLimit() {
        return 12;
    }

    private static void setOwnerLanguage(ServerRuntime runtime, java.util.UUID owner, String language) {
        var book = runtime.memory().book(owner);
        // setOwnerLanguage only edits an existing record, and a mock player may not have one yet.
        book.ensurePlayer(owner, "social-owner");
        book.setOwnerLanguage(owner, language);
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 900)
    public void aDeathOpensOneToollessLine(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        h.setBlock(new BlockPos(8, 2, 8), Blocks.BED.red().defaultBlockState());
        h.setBlock(
                new BlockPos(8, 2, 7),
                Blocks.BED.red().defaultBlockState().setValue(BlockStateProperties.BED_PART, BedPart.HEAD));
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        runtime.companionLife()
                .setRespawnPoint(
                        owner.getUUID(),
                        new CompanionLifeData.RespawnPoint(
                                h.getLevel().dimension(), h.absolutePos(new BlockPos(8, 2, 8))));
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);

        companion.hurtServer(h.getLevel(), h.getLevel().damageSources().genericKill(), 1000.0f);

        h.succeedWhen(() -> {
            boolean seen = false;
            synchronized (script.requests) {
                for (int i = 0; i < script.requests.size(); i++) {
                    String text = script.requests.get(i).toString();
                    if (text.contains("[event] social")) {
                        seen = true;
                        h.assertValueEqual(script.toolCounts.get(i), 0, "a social opening must offer no tools");
                    }
                }
            }
            h.assertTrue(seen, "the companion should have said one line about its death");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 3500)
    public void aJournaledCompanionDeathDoesNotRepeatFromCarryFallback(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionManager.get(h.getLevel().getServer()).summon(owner);
        long tick = h.getLevel().getGameTime();
        runtime.memory()
                .book(owner.getUUID())
                .recordHappening(
                        owner.getUUID(),
                        new dev.friendai.foundation.social.Happening(
                                dev.friendai.foundation.social.Happening.Kind.DEATH,
                                dev.friendai.foundation.social.Happening.Importance.NORMAL,
                                (int) tick,
                                "mydeath:" + tick,
                                "I died to a zombie"));
        dev.friendai.entity.CompanionCarryData.get(h.getLevel().getServer())
                .record(
                        owner.getUUID(),
                        new net.minecraft.nbt.CompoundTag(),
                        new dev.friendai.features.survival.DeathRecord("overworld", 3, 2, 2, "entity", "zombie", tick));

        long[] firstOpeningAt = {-1};
        h.succeedWhen(() -> {
            int count = openingsAbout(socialOpenings(script), "I died to a zombie");
            if (count > 0 && firstOpeningAt[0] < 0) {
                firstOpeningAt[0] = h.getLevel().getGameTime();
            }
            h.assertTrue(
                    firstOpeningAt[0] >= 0 && h.getLevel().getGameTime() - firstOpeningAt[0] >= 3000,
                    "wait through the cadence window after the first death line");
            h.assertValueEqual(count, 1, "the journaled death should be delivered once; carry data must not repeat it");
        });
    }

    /**
     * One owner death is said once, and only where it can be heard: beside the companion it raises a single line, while
     * the same death next to a companion that stands far above the owner raises nothing at all.
     */
    /** The journal entry the death hook writes, without needing a body the test harness can actually kill. */
    private static void death(ServerRuntime runtime, ServerPlayer owner, net.minecraft.server.level.ServerLevel level) {
        runtime.memory()
                .book(owner.getUUID())
                .recordHappening(
                        owner.getUUID(),
                        new dev.friendai.foundation.social.Happening(
                                dev.friendai.foundation.social.Happening.Kind.DEATH,
                                dev.friendai.foundation.social.Happening.Importance.HIGH,
                                (int) level.getGameTime(),
                                "death:" + level.getGameTime(),
                                "you died"));
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void anOwnerDeathSpeaksOnceOnlyInEarshot(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        GameTestSupport.platformAt(h, 200, 8);
        var level = h.getLevel();
        ServerRuntime runtime = GameTestSupport.runtime(level.getServer());
        CompanionManager manager = CompanionManager.get(level.getServer());
        int hearing = runtime.config().chat.hearingRadius;

        ServerPlayer nearOwner =
                GameTestSupport.onlinePlayer(h, "social-near", 2, 2, 2, true).player();
        setOwnerLanguage(runtime, nearOwner.getUUID(), "English");
        Script nearScript = new Script();
        runtime.sessions().setGatewayOverride(nearOwner.getUUID(), nearScript);
        CompanionEntity nearCompanion = manager.summon(nearOwner);

        ServerPlayer farOwner =
                GameTestSupport.onlinePlayer(h, "social-far", 6, 2, 6, true).player();
        setOwnerLanguage(runtime, farOwner.getUUID(), "English");
        Script farScript = new Script();
        runtime.sessions().setGatewayOverride(farOwner.getUUID(), farScript);
        CompanionEntity farCompanion = manager.summon(farOwner);
        // Earshot is a plain distance, so far above the companion is out of it. Two hundred blocks beat the widest
        // hearingRadius the config allows (64) instead of poking at the shared config other tests read.
        Vec3 highGround = h.absoluteVec(new Vec3(6, 201, 6));
        farOwner.teleportTo(highGround.x, highGround.y, highGround.z);

        h.assertTrue(
                nearOwner.distanceTo(nearCompanion) <= hearing,
                "precondition: the near owner is in earshot, distance " + nearOwner.distanceTo(nearCompanion));
        h.assertTrue(
                farOwner.distanceTo(farCompanion) > hearing,
                "precondition: the far owner is out of earshot, distance " + farOwner.distanceTo(farCompanion));
        // A joined test player rejects lethal damage in this harness, so the death reaches the journal the same way
        // the ServerLivingEntityEvents hook writes it; what this test proves is the director's earshot rule.
        death(runtime, nearOwner, level);
        death(runtime, farOwner, level);

        h.runAfterDelay(300, () -> {
            List<String> near = socialOpenings(nearScript);
            h.assertValueEqual(near.size(), 1, "one death must speak exactly once, openings: " + near);
            h.assertValueEqual(openingsAbout(near, "you died"), 1, "the line must be about the death: " + near);
            List<String> far = socialOpenings(farScript);
            h.assertValueEqual(far.size(), 0, "a death out of earshot must stay silent, openings: " + far);
            h.succeed();
        });
    }

    /**
     * A threat keeps the line back: with a hostile mob holding the companion while the owner dies, nothing is said;
     * when the threat is gone the held death is spoken once.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void noUrgentLineWhileAZombieIsOnTheOwner(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        var level = h.getLevel();
        ServerRuntime runtime = GameTestSupport.runtime(level.getServer());
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "social-threat", 2, 2, 2, true).player();
        runtime.memory().book(owner.getUUID()).ensurePlayer(owner.getUUID(), "social-threat");
        runtime.memory().book(owner.getUUID()).setOwnerLanguage(owner.getUUID(), "English");
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionEntity companion = CompanionManager.get(level.getServer()).summon(owner);

        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 3, 2, 2);
        zombie.setNoAi(true);
        zombie.setPersistenceRequired();
        // 26.3 has no setInvulnerable on a mob: enough health keeps the threat standing for the whole window.
        zombie.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH)
                .setBaseValue(500.0);
        zombie.setHealth(500.0f);
        boolean[] threatened = {true};
        h.onEachTick(() -> {
            if (!threatened[0] || !zombie.isAlive()) {
                return;
            }
            // The director asks whether the companion is still busy with a threat. Re-point it every tick so the
            // creature standing on the owner keeps holding the line for the whole window, whatever the goals do.
            companion.setTarget(zombie);
        });
        companion.setTarget(zombie);
        h.assertTrue(
                owner.distanceTo(companion) <= runtime.config().chat.hearingRadius,
                "precondition: the owner is in earshot");
        // The harness cannot land lethal damage on a joined player, so seed the journal entry the death hook writes;
        // what this test proves is that a threat holds the line back and the release speaks it once.
        death(runtime, owner, level);

        h.runAfterDelay(120, () -> {
            h.assertTrue(companion.getTarget() != null, "precondition: the threat must still hold the companion");
            h.assertValueEqual(
                    openingsAbout(socialOpenings(script), "you died"),
                    0,
                    "no line while a threat is on the owner, openings: " + socialOpenings(script));
            threatened[0] = false;
            zombie.discard();
            companion.setTarget(null);
            h.assertTrue(
                    owner.distanceTo(companion) <= runtime.config().chat.hearingRadius,
                    "precondition: the owner is back in earshot, distance " + owner.distanceTo(companion));
            h.runAfterDelay(120, () -> {
                h.assertValueEqual(
                        openingsAbout(socialOpenings(script), "you died"),
                        1,
                        "the held line must be spoken once the threat is gone, openings: " + socialOpenings(script));
                h.succeed();
            });
        });
    }

    /**
     * Finishing a task is not news: a short task that succeeds through the coordinator adds no journal happening and
     * raises no line about it. A self-raised subject may still arrive — the director's own opener, not a task report.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void aNormalTaskFinishProducesNoSocialLine(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        Set<String> journalBefore = journalKeys(runtime, owner);

        companion.executionCoordinator().start(new WaitTask(20), "wait");
        h.runAfterDelay(10, () -> {
            h.assertTrue(
                    "wait".equals(companion.executionCoordinator().currentToolName()),
                    "precondition: the wait task must be running, current "
                            + companion.executionCoordinator().currentToolName());
            h.runAfterDelay(110, () -> {
                h.assertTrue(
                        !"wait".equals(companion.executionCoordinator().currentToolName()),
                        "precondition: the wait task must have finished");
                h.assertValueEqual(journalKeys(runtime, owner), journalBefore, "a finished task is not a happening");
                List<String> openings = socialOpenings(script);
                for (String opening : openings) {
                    h.assertTrue(
                            opening.contains("Topic:") && !opening.contains("Happenings:"),
                            "a finished task must not be raised as a happening: " + opening);
                }
                h.succeed();
            });
        });
    }

    /**
     * "Clear this sand away" ended after one block with a question: the director's own opener arrived in the same
     * batch as the task's report, and a batch that carries an opening has no tools. The report now gets a turn of its
     * own, because no opening is posted for ten seconds after work was reported.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void noOpeningLandsBesideAFreshWorkReport(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        companion.executionCoordinator().start(new WaitTask(20), "wait");
        h.runAfterDelay(140, () -> {
            h.assertTrue(
                    !"wait".equals(companion.executionCoordinator().currentToolName()),
                    "precondition: the wait task must have finished");
            h.assertTrue(
                    socialOpenings(script).isEmpty(),
                    "no opening within ten seconds of a work report: " + socialOpenings(script));
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1100)
    public void advancementFactWaitsUntilAnOwnerJobFinishes(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        runtime.memory()
                .book(owner.getUUID())
                .recordHappening(
                        owner.getUUID(),
                        new dev.friendai.foundation.social.Happening(
                                dev.friendai.foundation.social.Happening.Kind.ADVANCEMENT,
                                dev.friendai.foundation.social.Happening.Importance.HIGH,
                                0,
                                "advancement:busy-low",
                                "you discovered a small cave"));
        companion.executionCoordinator().start(new WaitTask(600), "wait");

        h.runAfterDelay(160, () -> {
            h.assertTrue(
                    "wait".equals(companion.executionCoordinator().currentToolName()),
                    "precondition: the owner job is still active");
            h.assertTrue(
                    socialOpenings(script).isEmpty(),
                    "advancement facts and ambient topics stay quiet during an owner job");
            h.assertTrue(
                    journalKeys(runtime, owner).contains("advancement:busy-low"),
                    "a deferred fact remains in the journal");
            h.runAfterDelay(
                    600,
                    () -> h.succeedWhen(() -> {
                        h.assertTrue(
                                !"wait".equals(companion.executionCoordinator().currentToolName()),
                                "the owner job should have finished");
                        h.assertValueEqual(
                                openingsAbout(socialOpenings(script), "you discovered a small cave"),
                                1,
                                "the retained fact is spoken once after the job finishes");
                    }));
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 5500)
    public void importantFactBypassesDeferredAdvancement(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        runtime.memory()
                .book(owner.getUUID())
                .recordHappening(
                        owner.getUUID(),
                        new dev.friendai.foundation.social.Happening(
                                dev.friendai.foundation.social.Happening.Kind.ADVANCEMENT,
                                dev.friendai.foundation.social.Happening.Importance.HIGH,
                                0,
                                "advancement:deferred-low",
                                "you discovered a small cave"));
        companion.executionCoordinator().start(new WaitTask(600), "wait");

        h.runAfterDelay(160, () -> {
            h.assertTrue(socialOpenings(script).isEmpty(), "the advancement fact is deferred while the job runs");
            runtime.memory()
                    .book(owner.getUUID())
                    .recordHappening(
                            owner.getUUID(),
                            new dev.friendai.foundation.social.Happening(
                                    dev.friendai.foundation.social.Happening.Kind.DEATH,
                                    dev.friendai.foundation.social.Happening.Importance.HIGH,
                                    1,
                                    "death:urgent-during-job",
                                    "you died to a creeper"));
            h.runAfterDelay(80, () -> {
                h.assertValueEqual(
                        openingsAbout(socialOpenings(script), "you died to a creeper"),
                        1,
                        "an important fact bypasses the deferred low priority fact");
                h.assertValueEqual(
                        openingsAbout(socialOpenings(script), "you discovered a small cave"),
                        0,
                        "the advancement remains deferred while the job runs");
                h.runAfterDelay(
                        4300,
                        () -> h.succeedWhen(() -> {
                            h.assertTrue(
                                    !"wait"
                                            .equals(companion
                                                    .executionCoordinator()
                                                    .currentToolName()),
                                    "the owner job should have finished");
                            h.assertValueEqual(
                                    openingsAbout(socialOpenings(script), "you discovered a small cave"),
                                    1,
                                    "the deferred fact is delivered after the job finishes");
                        }));
            });
        });
    }

    /**
     * A fresh Russian owner must never receive the invented cave: with no happenings and an empty book, the only
     * topic available is a neutral question from the bank, and no fabricated recollection may reach the request.
     */
    /** Three idle companions all get turns opening a teammate line, without exceeding the owner-wide cadence. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void threeIdleTeammatesAllTakePartInSocialOpenings(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "social-rotation", 2, 2, 2, true);
        ServerPlayer owner = ownerOnline.player();
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        var manager = CompanionManager.get(h.getLevel().getServer());
        var first = manager.create(owner, "RotationOne");
        h.assertTrue(
                first.created(), "first companion created: " + first.reason().orElse("ok"));
        var second = manager.create(owner, "RotationTwo");
        h.assertTrue(
                second.created(), "second companion created: " + second.reason().orElse("ok"));
        var third = manager.create(owner, "RotationThree");
        h.assertTrue(
                third.created(), "third companion created: " + third.reason().orElse("ok"));
        CompanionEntity speakerA = first.body().orElseThrow();
        CompanionEntity speakerB = second.body().orElseThrow();
        CompanionEntity speakerC = third.body().orElseThrow();
        speakerA.snapTo(
                h.absolutePos(new net.minecraft.core.BlockPos(4, 2, 3)).getX() + 0.5,
                2,
                h.absolutePos(new net.minecraft.core.BlockPos(4, 2, 3)).getZ() + 0.5,
                0,
                0);
        speakerB.snapTo(
                h.absolutePos(new net.minecraft.core.BlockPos(6, 2, 3)).getX() + 0.5,
                2,
                h.absolutePos(new net.minecraft.core.BlockPos(6, 2, 3)).getZ() + 0.5,
                0,
                0);
        speakerC.snapTo(
                h.absolutePos(new net.minecraft.core.BlockPos(5, 2, 5)).getX() + 0.5,
                2,
                h.absolutePos(new net.minecraft.core.BlockPos(5, 2, 5)).getZ() + 0.5,
                0,
                0);
        Script ownerScript = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), ownerScript);
        java.util.Map<String, Script> scripts = new java.util.LinkedHashMap<>();
        for (CompanionEntity body : java.util.List.of(speakerA, speakerB, speakerC)) {
            Script script = new Script();
            scripts.put(body.getName().getString(), script);
            runtime.sessions().setGatewayOverride(body.companionId().orElseThrow(), script);
        }
        long[] clock = {1_000};
        h.succeedWhen(() -> {
            // Drive the social clock directly so rotation across three companions does not cost minutes of wall time.
            if (h.getTick() % 5 == 0) {
                clock[0] += 3_200;
                runtime.socialDirector().tickOpeningsFor(owner.getUUID(), runtime, clock[0]);
                return;
            }
            java.util.Set<String> speakers = new java.util.HashSet<>();
            java.util.Set<String> listeners = new java.util.HashSet<>();
            scripts.forEach((name, script) -> {
                synchronized (script.requests) {
                    for (java.util.List<Message> request : script.requests) {
                        String text = request.toString();
                        if (text.contains("[event] social") || text.contains("[event] a chance to talk")) {
                            speakers.add(name);
                        }
                        if (text.contains("[event] a chance to talk to teammate ")) {
                            int at = text.indexOf("[event] a chance to talk to teammate ");
                            String rest = text.substring(at + "[event] a chance to talk to teammate ".length());
                            int finish = rest.length();
                            for (int i = 0; i < rest.length(); i++) {
                                char ch = rest.charAt(i);
                                if (!Character.isLetterOrDigit(ch) && ch != '-' && ch != '_') {
                                    finish = i;
                                    break;
                                }
                            }
                            if (finish > 0) listeners.add(rest.substring(0, finish));
                        }
                    }
                }
            });
            h.assertTrue(
                    speakers.size() >= 3,
                    "all three idle companions got a turn to speak: " + speakers + " listeners=" + listeners);
            h.assertTrue(listeners.size() >= 2, "listeners rotate across the crew: " + listeners);
        });
    }

    /** Two idle companions exchange a short local line while a third keeps working nearby. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void anIdlePairCanTalkWhileASiblingWorks(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "social-break", 2, 2, 2, true);
        ServerPlayer owner = ownerOnline.player();
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        var manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity first = manager.create(owner, "BreakOne").body().orElseThrow();
        CompanionEntity second = manager.create(owner, "BreakTwo").body().orElseThrow();
        CompanionEntity worker = manager.create(owner, "BreakWorker").body().orElseThrow();
        Script ownerScript = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), ownerScript);
        Script firstScript = new Script();
        Script secondScript = new Script();
        Script workerScript = new Script();
        runtime.sessions().setGatewayOverride(first.companionId().orElseThrow(), firstScript);
        runtime.sessions().setGatewayOverride(second.companionId().orElseThrow(), secondScript);
        runtime.sessions().setGatewayOverride(worker.companionId().orElseThrow(), workerScript);
        worker.executionCoordinator().start(new WaitTask(1200), "mine_blocks");
        long[] clock = {1_000};
        h.succeedWhen(() -> {
            if (h.getTick() % 5 == 0) {
                clock[0] += 3_200;
                runtime.socialDirector().tickOpeningsFor(owner.getUUID(), runtime, clock[0]);
                return;
            }
            boolean spoke = containsEvent(firstScript, "[event] a chance to talk")
                    || containsEvent(secondScript, "[event] a chance to talk");
            if (!spoke) return;
            h.assertFalse(
                    containsEvent(workerScript, "[event] a chance to talk"),
                    "the working sibling was not pulled into the chat");
            h.assertTrue(worker.executionCoordinator().current().isPresent(), "the working sibling kept its task");
            h.assertTrue(
                    containsEvent(firstScript, "[event] a chance to talk")
                            || containsEvent(secondScript, "[event] a chance to talk"),
                    "the idle pair talked locally");
        });
    }

    /** Two idle companions can talk while the owner is away when offline autonomy is permitted. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void anIdlePairCanTalkWhileTheOwnerIsAway(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        var manager = CompanionManager.get(h.getLevel().getServer());
        UUID ownerId = UUID.randomUUID();
        runtime.memory().book(ownerId).ensurePlayer(ownerId, "away-owner");
        runtime.memory().book(ownerId).setOwnerLanguage(ownerId, "English");
        CompanionEntity first = h.spawn(FriendaiEntities.COMPANION, 4, 2, 4);
        CompanionEntity second = h.spawn(FriendaiEntities.COMPANION, 6, 2, 4);
        first.setOwner(ownerId);
        second.setOwner(ownerId);
        manager.register(first);
        manager.register(second);
        Script firstScript = new Script();
        Script secondScript = new Script();
        runtime.sessions().setGatewayOverride(first.companionId().orElseThrow(), firstScript);
        runtime.sessions().setGatewayOverride(second.companionId().orElseThrow(), secondScript);
        long[] clock = {1_000};
        h.succeedWhen(() -> {
            if (h.getTick() % 5 == 0) {
                clock[0] += 3_200;
                runtime.socialDirector().tickOpeningsFor(ownerId, runtime, clock[0]);
                return;
            }
            h.assertTrue(
                    containsEvent(firstScript, "[event] a chance to talk")
                            || containsEvent(secondScript, "[event] a chance to talk"),
                    "the idle pair held a short local conversation while the owner was away");
        });
    }

    /** Quiet-crew routine speech off suppresses the local exchange too, even while the owner is away. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 120)
    public void quietRoutineSpeechSuppressesOwnerAwayTeammateChat(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        var manager = CompanionManager.get(h.getLevel().getServer());
        UUID ownerId = UUID.randomUUID();
        runtime.memory().book(ownerId).ensurePlayer(ownerId, "quiet-away-owner");
        runtime.memory().book(ownerId).setOwnerLanguage(ownerId, "English");
        runtime.socialDirector().setRoutineSpeech(ownerId, false);
        CompanionEntity first = h.spawn(FriendaiEntities.COMPANION, 4, 2, 4);
        CompanionEntity second = h.spawn(FriendaiEntities.COMPANION, 6, 2, 4);
        first.setOwner(ownerId);
        second.setOwner(ownerId);
        manager.register(first);
        manager.register(second);
        Script firstScript = new Script();
        Script secondScript = new Script();
        runtime.sessions().setGatewayOverride(first.companionId().orElseThrow(), firstScript);
        runtime.sessions().setGatewayOverride(second.companionId().orElseThrow(), secondScript);
        long[] clock = {1_000};
        h.runAfterDelay(40, () -> {
            for (int i = 0; i < 4; i++) {
                clock[0] += 3_200;
                runtime.socialDirector().tickOpeningsFor(ownerId, runtime, clock[0]);
            }
        });
        h.runAfterDelay(90, () -> {
            h.assertFalse(
                    containsEvent(firstScript, "[event] a chance to talk")
                            || containsEvent(secondScript, "[event] a chance to talk"),
                    "routine speech off suppresses local chatter");
            h.succeed();
        });
    }

    private static boolean containsEvent(Script script, String needle) {
        synchronized (script.requests) {
            for (List<Message> request : script.requests) {
                if (request.toString().contains(needle)) return true;
            }
        }
        return false;
    }

    /** A teammate opening uses a verified completed job and never an unverified active goal, and says it once. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void teammateTopicsAreGroundedInVerifiedSharedWork(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "social-grounded", 2, 2, 2, true);
        ServerPlayer owner = ownerOnline.player();
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        var board = runtime.goals().board(owner.getUUID());
        h.assertTrue(
                board.set(
                                "unfinished secret plan",
                                java.util.List.of(),
                                false,
                                h.getLevel().getGameTime())
                        .ok(),
                "the active goal is recorded");
        var done = board.set(
                "build a shared shelter",
                java.util.List.of(),
                true,
                h.getLevel().getGameTime());
        h.assertTrue(done.ok(), "the finished goal is recorded");
        h.assertTrue(board.finish(done.value().id(), true, "done").ok(), "the goal is proved done");
        runtime.goals().save(owner.getUUID());
        var manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity first = manager.create(owner, "GroundOne").body().orElseThrow();
        CompanionEntity second = manager.create(owner, "GroundTwo").body().orElseThrow();
        Script ownerScript = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), ownerScript);
        Script firstScript = new Script();
        Script secondScript = new Script();
        runtime.sessions().setGatewayOverride(first.companionId().orElseThrow(), firstScript);
        runtime.sessions().setGatewayOverride(second.companionId().orElseThrow(), secondScript);
        long[] clock = {1_000};
        int[] pumps = {0};
        h.succeedWhen(() -> {
            if (h.getTick() % 5 == 0 && pumps[0] < 4) {
                clock[0] += 3_200;
                runtime.socialDirector().tickOpeningsFor(owner.getUUID(), runtime, clock[0]);
                pumps[0]++;
                return;
            }
            if (pumps[0] < 4) return;
            java.util.List<String> teammateLines = new java.util.ArrayList<>();
            for (Script script : java.util.List.of(firstScript, secondScript)) {
                synchronized (script.requests) {
                    for (Message message : script.requests.stream()
                            .flatMap(java.util.List::stream)
                            .toList()) {
                        String text = message.text();
                        if (text != null && text.contains("[event] a chance to talk to teammate ")) {
                            teammateLines.add(text);
                        }
                    }
                }
            }
            long grounded = teammateLines.stream()
                    .filter(line -> line.contains("build a shared shelter"))
                    .count();
            long unverified = teammateLines.stream()
                    .filter(line -> line.contains("unfinished secret plan"))
                    .count();
            h.assertTrue(grounded >= 1, "the verified shared job grounds a teammate line: " + teammateLines);
            h.assertValueEqual(grounded, 1L, "the same shared story is told only once: " + teammateLines);
            h.assertValueEqual(unverified, 0L, "an unfinished goal is never claimed as done: " + teammateLines);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void aFreshRussianOwnerGetsNoInventedMemory(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        runtime.memory().book(owner.getUUID()).ensurePlayer(owner.getUUID(), "social-russian");
        runtime.memory().book(owner.getUUID()).setOwnerLanguage(owner.getUUID(), "Russian");
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionManager.get(h.getLevel().getServer()).summon(owner);

        h.runAfterDelay(160, () -> {
            List<String> openings = socialOpenings(script);
            h.assertFalse(openings.isEmpty(), "an empty book still allows a neutral question");
            for (String opening : openings) {
                h.assertFalse(opening.contains("cave"), "no invented cave in the request: " + opening);
                h.assertFalse(opening.contains("пещер"), "no invented cave in the request: " + opening);
                h.assertFalse(opening.contains("вспоминаю"), "no fabricated recollection: " + opening);
                h.assertFalse(opening.contains("копали"), "no fabricated shared work: " + opening);
                h.assertTrue(
                        opening.contains("Topic: ask the owner") && opening.contains("phrase them in your own words"),
                        "the line carries a structured question subject for the model to phrase: " + opening);
            }
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 900)
    public void socialOpeningsWaitUntilOwnerLanguageIsKnown(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        // A unique owner keeps this test's journal and social state out of the shared mock-player record.
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "social-language", 2, 2, 2, true)
                .player();
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionManager.get(h.getLevel().getServer()).summon(owner);
        runtime.memory()
                .book(owner.getUUID())
                .recordHappening(
                        owner.getUUID(),
                        new dev.friendai.foundation.social.Happening(
                                dev.friendai.foundation.social.Happening.Kind.DEATH,
                                dev.friendai.foundation.social.Happening.Importance.HIGH,
                                0,
                                "death:before-language",
                                "you died to a creeper"));

        h.runAfterDelay(160, () -> {
            h.assertTrue(
                    socialOpenings(script).isEmpty(),
                    "the companion stays silent and retains events until it knows the owner's language");
            h.assertTrue(
                    runtime.memory().book(owner.getUUID()).journal(owner.getUUID()).recent(12).stream()
                            .anyMatch(entry -> entry.key().equals("death:before-language")),
                    "an undelivered event must stay in the journal");
            dev.friendai.server.agent.chat.CompanionRouting.deliver(
                    runtime,
                    owner,
                    owner.getUUID(),
                    "Привет, давай поговорим.",
                    dev.friendai.agent.turn.BrainEvent.Source.CHAT);
            h.assertValueEqual(
                    "Russian",
                    runtime.memory()
                            .book(owner.getUUID())
                            .ownerLanguage(owner.getUUID())
                            .orElse(""),
                    "the first owner message should teach the language used by social openings");
            h.runAfterDelay(160, () -> {
                // The director ticks once a second and the reply needs its own turn, so wait for the line instead
                // of asserting at a fixed tick: a loaded shard runs the same work several batches behind.
                h.succeedWhen(() -> {
                    List<String> openings = socialOpenings(script);
                    h.assertValueEqual(
                            openingsAbout(openings, "you died to a creeper"),
                            1,
                            "a retained event is spoken once after the owner's language is known: " + openings);
                    h.assertTrue(
                            openings.stream().anyMatch(opening -> opening.contains("Happenings:")),
                            "the opening should carry the retained happening: " + openings);
                });
            });
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void ordinarySmallTalkDoesNotCompeteWithFreeTimePlanning(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionManager.get(h.getLevel().getServer()).summon(owner);
        runtime.freeTime()
                .start(
                        owner.getUUID(),
                        dev.friendai.agent.autonomy.FreeTime.Origin.IDLE,
                        "",
                        System.currentTimeMillis());

        h.runAfterDelay(160, () -> {
            h.assertTrue(
                    socialOpenings(script).isEmpty(),
                    "autonomy should select useful work instead of opening a neutral small-talk turn");
            h.succeed();
        });
    }

    /**
     * A fact the owner stated is said back with its source named. The companion may repeat what it was told; it may
     * not present that as something it witnessed.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void anOwnerStatementIsAttributedNotWitnessed(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        runtime.memory()
                .book(owner.getUUID())
                .addFact(
                        new dev.friendai.features.memory.Subject.Player(owner.getUUID()),
                        dev.friendai.features.memory.Category.PREFERENCE,
                        "I like building with oak",
                        owner.getUUID(),
                        "social-owner",
                        0,
                        dev.friendai.features.memory.MemoryLimits.DEFAULTS);
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionManager.get(h.getLevel().getServer()).summon(owner);

        h.runAfterDelay(160, () -> {
            List<String> openings = socialOpenings(script);
            h.assertValueEqual(
                    openingsAbout(openings, "owner stated earlier (preference): I like building with oak"),
                    1,
                    "the owner's own words must be attributed, openings: " + openings);
            for (String opening : openings) {
                h.assertFalse(
                        opening.contains("we like building with oak"),
                        "the companion must not claim the owner's preference as shared experience: " + opening);
            }
            h.succeed();
        });
    }

    /**
     * The social openings that actually reached a turn, one entry per posted line. Only the newest message of a
     * request is that turn's event batch; the earlier ones are history and would repeat a line already counted.
     */
    private static List<String> socialOpenings(Script script) {
        return socialOpenings(script.requests);
    }

    private static List<String> socialOpenings(QueueScript script) {
        return socialOpenings(script.requests);
    }

    private static List<String> socialOpenings(List<List<Message>> requests) {
        List<String> openings = new ArrayList<>();
        synchronized (requests) {
            for (List<Message> request : requests) {
                if (request.isEmpty()) {
                    continue;
                }
                Message newest = request.get(request.size() - 1);
                for (String line : newest.text().split("\n")) {
                    if (line.startsWith("[event] social")) {
                        openings.add(line);
                    }
                }
            }
        }
        return openings;
    }

    /** How many openings carry the given words, so a line about a death is counted rather than any line at all. */
    private static int openingsAbout(List<String> openings, String words) {
        int count = 0;
        for (String opening : openings) {
            if (opening.contains(words)) {
                count++;
            }
        }
        return count;
    }

    /** The happenings the owner's journal holds, so a test can show that something did not become a fact. */
    private static Set<String> journalKeys(ServerRuntime runtime, ServerPlayer owner) {
        Set<String> keys = new HashSet<>();
        for (var happening :
                runtime.memory().book(owner.getUUID()).journal(owner.getUUID()).recent(12)) {
            keys.add(happening.key());
        }
        return keys;
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void anIdleCompanionOffersAChoreAndTheOwnersYesQueuesIt(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        var online = GameTestSupport.onlinePlayer(h, "offer-owner", 2, 2, 2, true);
        ServerPlayer owner = online.player();
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        companion.inventory().addItem(new net.minecraft.world.item.ItemStack(Items.BUCKET));
        h.setBlock(4, 2, 4, Blocks.WATER);
        h.runAfterDelay(10, () -> {
            runtime.socialDirector().tickOpeningsFor(owner.getUUID(), runtime, 1_000L);
            h.assertTrue(runtime.activityOffers().hasOpen(owner.getUUID()), "the idle companion should offer a chore");
            var guest = GameTestSupport.onlinePlayer(h, "offer-guest", 3, 2, 3, true);
            ChatRouter.onChat(runtime, guest.player(), "yes");
            h.assertTrue(runtime.activityOffers().hasOpen(owner.getUUID()), "a guest cannot accept the owner's offer");
            ChatRouter.onChat(runtime, owner, "yes");
            h.succeedWhen(() -> {
                boolean queued = companion.executionCoordinator().queue().jobs().stream()
                                .anyMatch(job -> "use_bucket".equals(job.tool()))
                        || companion
                                .executionCoordinator()
                                .current()
                                .map(task -> "use_bucket".equals(task.type()))
                                .orElse(false);
                h.assertTrue(queued, "the owner's yes starts the ordinary use_bucket task");
            });
        });
    }

    /**
     * A spoken yes accepts the offer exactly as a typed one does: the owner's answer must not depend on the input
     * mode, and the voice path used to skip the offer check entirely.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void aSpokenYesAcceptsTheChoreOffer(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        var online = GameTestSupport.onlinePlayer(h, "offer-voice-owner", 2, 2, 2, true);
        ServerPlayer owner = online.player();
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        runtime.sessions().setGatewayOverride(owner.getUUID(), new Script());
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        companion.inventory().addItem(new net.minecraft.world.item.ItemStack(Items.BUCKET));
        h.setBlock(4, 2, 4, Blocks.WATER);
        h.runAfterDelay(10, () -> {
            runtime.socialDirector().tickOpeningsFor(owner.getUUID(), runtime, 1_000L);
            h.assertTrue(runtime.activityOffers().hasOpen(owner.getUUID()), "the idle companion should offer a chore");
            runtime.protocolConnections().voiceLimiter().forget(owner.getUUID());
            dev.friendai.server.net.VoiceTranscriptHandler.handle(
                    new dev.friendai.server.net.AuthenticatedRequestContext(
                            owner, java.util.UUID.randomUUID(), 1, runtime),
                    "yes");
            h.succeedWhen(() -> {
                boolean queued = companion.executionCoordinator().queue().jobs().stream()
                                .anyMatch(job -> "use_bucket".equals(job.tool()))
                        || companion
                                .executionCoordinator()
                                .current()
                                .map(task -> "use_bucket".equals(task.type()))
                                .orElse(false);
                h.assertTrue(queued, "a spoken yes starts the ordinary use_bucket task");
            });
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aQuietMomentTellsAStoryAndChatterMustBeOn(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        var online = GameTestSupport.onlinePlayer(h, "story-owner", 2, 2, 2, true);
        ServerPlayer owner = online.player();
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        Script script = new Script();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        CompanionManager.get(h.getLevel().getServer()).summon(owner);
        runtime.socialDirector().setRoutineSpeech(owner.getUUID(), false);
        runtime.socialDirector().tickOpeningsFor(owner.getUUID(), runtime, 1_000L);
        h.assertTrue(
                online.drainSystemMessages().stream().noneMatch(message -> isStory(message.getString(), runtime)),
                "quiet chatter must suppress unprompted stories");
        runtime.socialDirector().setRoutineSpeech(owner.getUUID(), true);
        runtime.socialDirector().tickOpeningsFor(owner.getUUID(), runtime, 1_000L);
        h.runAfterDelay(40, () -> {
            runtime.socialDirector().tickOpeningsFor(owner.getUUID(), runtime, 5_000L);
            h.succeedWhen(() -> {
                var messages = online.drainSystemMessages();
                h.assertTrue(
                        messages.stream().anyMatch(message -> isStory(message.getString(), runtime)),
                        "a quiet moment should tell one loaded story, got " + messages);
            });
        });
    }

    private static boolean isStory(String line, ServerRuntime runtime) {
        return runtime.jokes().entries().stream().anyMatch(entry -> line.contains(entry.text()));
    }

    /** A gateway that answers each request with the next scripted line and records tools and requests. */
    private static final class QueueScript implements LlmGateway {
        final List<List<Message>> requests = Collections.synchronizedList(new ArrayList<>());
        final List<Integer> toolCounts = Collections.synchronizedList(new ArrayList<>());
        private final Deque<String> replies = new ArrayDeque<>();

        QueueScript(String... replies) {
            synchronized (this.replies) {
                for (String reply : replies) {
                    this.replies.addLast(reply);
                }
            }
        }

        @Override
        public CompletableFuture<LlmResponse> complete(String system, List<Message> messages, List<ToolSpec> tools) {
            requests.add(new ArrayList<>(messages));
            toolCounts.add(tools.size());
            String reply;
            synchronized (replies) {
                reply = replies.isEmpty() ? "Okay." : replies.removeFirst();
            }
            return CompletableFuture.completedFuture(
                    new LlmResponse(reply, List.of(), StopReason.END, new Usage(0, 0)));
        }
    }

    private static BrainEvent.SocialOpening casualOpening(
            OwnerConversation.Kind kind, String descriptor, boolean asks) {
        return new BrainEvent.SocialOpening(
                BrainEvent.SocialOpening.Urgency.ORDINARY, List.of(), descriptor, asks, kind);
    }

    /** A companion with an active owner job still posts one model-phrased casual line, then honors a fresh report. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void anActiveJobAllowsOneModelPhrasedOwnerLine(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "casual-job-owner", 2, 2, 2, true)
                .player();
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        QueueScript script = new QueueScript("I am back.");
        RecordingSpeaker heard = new RecordingSpeaker();
        runtime.sessions().setGatewayOverride(owner.getUUID(), script);
        runtime.sessions().setSpeakerWrapper(owner.getUUID(), real -> heard);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        companion.executionCoordinator().start(new WaitTask(600), "mine_blocks");
        UUID ownerId = owner.getUUID();

        h.runAfterDelay(5, () -> {
            // First look observes the job start and opens the 200-tick quiet window.
            runtime.socialDirector().tickOpeningsFor(ownerId, runtime, 10_000L);
            h.runAfterDelay(30, () -> {
                h.assertTrue(
                        socialOpenings(script).isEmpty(),
                        "a fresh job start must keep casual lines quiet: " + socialOpenings(script));
                runtime.socialDirector().tickOpeningsFor(ownerId, runtime, 10_300L);
                h.succeedWhen(() -> {
                    List<String> openings = socialOpenings(script);
                    if (openings.isEmpty()) return;
                    h.assertValueEqual(openings.size(), 1, "one casual line during the job: " + openings);
                    String opening = openings.getFirst();
                    h.assertTrue(opening.contains("[event] social"), opening);
                    h.assertTrue(opening.contains("Kind:"), "the casual kind is named for the model: " + opening);
                    h.assertTrue(opening.contains("mine blocks"), "the verified task grounds the line: " + opening);
                    for (int i = 0; i < script.toolCounts.size(); i++) {
                        h.assertValueEqual(script.toolCounts.get(i), 0, "a casual owner line offers no tools");
                    }
                    h.assertTrue(
                            heard.said.contains("I am back."),
                            "the line went through the normal speaker: " + heard.said);
                    h.assertTrue(
                            heard.audiences.contains(Audience.NEARBY),
                            "a started line is heard nearby: " + heard.audiences);
                    // A fresh work report silences the next casual line for the existing quiet window.
                    runtime.socialDirector().workReported(ownerId, 20_000L);
                    h.runAfterDelay(30, () -> {
                        runtime.socialDirector().tickOpeningsFor(ownerId, runtime, 20_100L);
                        h.runAfterDelay(30, () -> {
                            h.assertValueEqual(
                                    socialOpenings(script).size(),
                                    1,
                                    "a fresh work report suppresses the next casual line: " + socialOpenings(script));
                            h.succeed();
                        });
                    });
                });
            });
        });
    }

    /** A companion on a free-time shift posts one model-phrased casual line through the normal path. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void aFreeTimeShiftAllowsOneModelPhrasedOwnerLine(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "casual-free-owner", 2, 2, 2, true)
                .player();
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        setOwnerLanguage(runtime, owner.getUUID(), "English");
        QueueScript script = new QueueScript("Just taking a breather.");
        RecordingSpeaker heard = new RecordingSpeaker();
        UUID ownerId = owner.getUUID();
        runtime.sessions().setGatewayOverride(ownerId, script);
        runtime.sessions().setSpeakerWrapper(ownerId, real -> heard);
        CompanionManager.get(h.getLevel().getServer()).summon(owner);
        runtime.freeTime()
                .start(ownerId, dev.friendai.agent.autonomy.FreeTime.Origin.IDLE, "", System.currentTimeMillis());

        h.runAfterDelay(5, () -> {
            runtime.socialDirector().tickOpeningsFor(ownerId, runtime, 10_000L);
            h.runAfterDelay(30, () -> {
                h.assertTrue(
                        socialOpenings(script).isEmpty(),
                        "a fresh free-time start must keep casual lines quiet: " + socialOpenings(script));
                runtime.socialDirector().tickOpeningsFor(ownerId, runtime, 12_600L);
                h.succeedWhen(() -> {
                    List<String> openings = socialOpenings(script);
                    if (openings.isEmpty()) return;
                    h.assertValueEqual(openings.size(), 1, "one casual line during free time: " + openings);
                    h.assertTrue(openings.getFirst().contains("[event] social"), openings.toString());
                    h.assertTrue(openings.getFirst().contains("Kind:"), openings.toString());
                    for (int i = 0; i < script.toolCounts.size(); i++) {
                        h.assertValueEqual(script.toolCounts.get(i), 0, "a casual owner line offers no tools");
                    }
                    h.assertTrue(
                            heard.said.contains("Just taking a breather."),
                            "the free-time line went through the normal speaker: " + heard.said);
                    h.succeed();
                });
            });
        });
    }

    /** Speech switches, combat, an absent owner and a fresh report all suppress the casual line. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void casualOwnerLineRespectsSpeechCombatAbsenceAndWorkGates(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "casual-gate-owner", 2, 2, 2, true)
                .player();
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        UUID ownerId = owner.getUUID();
        setOwnerLanguage(runtime, ownerId, "English");
        QueueScript script = new QueueScript("Should not speak.");
        runtime.sessions().setGatewayOverride(ownerId, script);
        CompanionEntity companion =
                CompanionManager.get(h.getLevel().getServer()).summon(owner);
        companion.executionCoordinator().start(new WaitTask(600), "mine_blocks");
        runtime.socialDirector().tickOpeningsFor(ownerId, runtime, 10_000L);

        // Routine speech off.
        runtime.socialDirector().setRoutineSpeech(ownerId, false);
        runtime.socialDirector().tickOpeningsFor(ownerId, runtime, 10_300L);
        h.assertTrue(socialOpenings(script).isEmpty(), "routine speech off suppresses the line");

        // Ambient speech off, kept to one synchronous tick so the shared runtime config is never left changed.
        runtime.socialDirector().setRoutineSpeech(ownerId, true);
        boolean ambientBefore = runtime.config().chat.ambientSpeech;
        runtime.config().chat.ambientSpeech = false;
        try {
            runtime.socialDirector().tickOpeningsFor(ownerId, runtime, 11_000L);
        } finally {
            runtime.config().chat.ambientSpeech = ambientBefore;
        }
        h.assertTrue(socialOpenings(script).isEmpty(), "ambient speech off suppresses the line");

        // Combat scene.
        Zombie zombie = h.spawnWithNoFreeWill(EntityTypes.ZOMBIE, 5, 2, 5);
        zombie.setNoAi(true);
        companion.setTarget(zombie);
        try {
            runtime.socialDirector().tickOpeningsFor(ownerId, runtime, 12_000L);
        } finally {
            companion.setTarget(null);
            zombie.discard();
        }
        h.assertTrue(socialOpenings(script).isEmpty(), "combat suppresses the line");

        // Owner out of earshot.
        Vec3 home = owner.position();
        Vec3 away = h.absoluteVec(new Vec3(6, 222, 6));
        owner.teleportTo(away.x, away.y, away.z);
        runtime.socialDirector().tickOpeningsFor(ownerId, runtime, 13_000L);
        owner.teleportTo(home.x, home.y, home.z);
        h.assertTrue(socialOpenings(script).isEmpty(), "an absent owner suppresses the line");

        // A fresh work report (the only remaining gate after the quiet window has long passed).
        runtime.socialDirector().workReported(ownerId, 14_000L);
        runtime.socialDirector().tickOpeningsFor(ownerId, runtime, 14_100L);
        h.assertTrue(socialOpenings(script).isEmpty(), "a fresh work report suppresses the line");
        h.succeed();
    }

    /**
     * A companion-started question followed by a short owner reply in public chat or private voice reaches the asker
     * first instead of a nearer sibling, carries its earlier-question context, closes its copies and keeps a private
     * answer out of public chat.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 500)
    public void anUnpromptedQuestionReachesTheAskerByChatAndVoice(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "casual-ask-owner", 2, 2, 2, true)
                .player();
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        UUID ownerId = owner.getUUID();
        // Leave the owner's language unknown so the ambient director posts no idle opener of its own.
        var manager = CompanionManager.get(h.getLevel().getServer());
        String tag = ownerId.toString().substring(0, 8);
        CompanionEntity asker = manager.create(owner, "Ask-" + tag).body().orElseThrow();
        CompanionEntity nearer = manager.create(owner, "Near-" + tag).body().orElseThrow();
        VectorPlacement.place(h, asker, 6.5, 2.5);
        VectorPlacement.place(h, nearer, 3.5, 2.5);
        QueueScript askerScript = new QueueScript(
                "Which colour do you like?",
                "That sounds nice.",
                "What do you enjoy building?",
                "A tower sounds great.");
        QueueScript nearerScript = new QueueScript("Nearer sibling line.");
        RecordingSpeaker askerHeard = new RecordingSpeaker();
        RecordingSpeaker nearerHeard = new RecordingSpeaker();
        var sessions = runtime.sessions();
        sessions.setGatewayOverride(asker.companionId().orElseThrow(), askerScript);
        sessions.setGatewayOverride(nearer.companionId().orElseThrow(), nearerScript);
        sessions.setSpeakerWrapper(asker.companionId().orElseThrow(), real -> askerHeard);
        sessions.setSpeakerWrapper(nearer.companionId().orElseThrow(), real -> nearerHeard);

        int[] stage = {0};
        int[] counts = {0, 0, 0, 0};
        h.succeedWhen(() -> {
            switch (stage[0]) {
                case 0 -> {
                    if (!containsText(askerHeard.said, "Which colour do you like?")) return;
                    if (sessions.pendingQuestionHolders(ownerId, Audience.PUBLIC, "Blue")
                            .isEmpty()) return;
                    ChatRouter.onChat(runtime, owner, "Blue");
                    counts[0] = askerScript.requests.size();
                    counts[1] = askerHeard.said.size();
                    stage[0] = 1;
                }
                case 1 -> {
                    if (askerScript.requests.size() <= counts[0] || !lastRequestContains(askerScript, "Blue")) return;
                    if (askerHeard.said.size() <= counts[1]) return;
                    h.assertTrue(
                            lastRequestContains(askerScript, "Which colour do you like?"),
                            "the answer turn carries the earlier question as context");
                    h.assertValueEqual(
                            carryingLine(nearerScript, "Blue"), 0, "a nearer sibling must not receive the answer");
                    h.assertValueEqual(
                            sessions.pendingQuestionHolders(ownerId, Audience.PRIVATE, "Blue")
                                    .size(),
                            0,
                            "answering in public chat closes the private copy of the question");
                    for (int i = counts[1]; i < askerHeard.said.size(); i++) {
                        h.assertValueEqual(
                                askerHeard.audiences.get(i),
                                Audience.PUBLIC,
                                "the public chat continuation stays public");
                    }
                    sessions.post(
                            ownerId,
                            asker.companionId().orElseThrow(),
                            casualOpening(
                                    OwnerConversation.Kind.QUESTION,
                                    "ask the owner one short question about what you are doing: building",
                                    true));
                    stage[0] = 2;
                }
                case 2 -> {
                    if (!containsText(askerHeard.said, "What do you enjoy building?")) return;
                    if (sessions.pendingQuestionHolders(ownerId, Audience.PRIVATE, "A tower")
                            .isEmpty()) return;
                    counts[2] = askerScript.requests.size();
                    counts[3] = askerHeard.said.size();
                    runtime.protocolConnections().voiceLimiter().forget(ownerId);
                    VoiceTranscriptHandler.handle(
                            new AuthenticatedRequestContext(owner, UUID.randomUUID(), 1, runtime), "A tower");
                    stage[0] = 3;
                }
                case 3 -> {
                    if (askerScript.requests.size() <= counts[2] || !lastRequestContains(askerScript, "A tower"))
                        return;
                    if (askerHeard.said.size() <= counts[3]) return;
                    h.assertValueEqual(
                            carryingLine(nearerScript, "A tower"),
                            0,
                            "a nearer sibling must not receive the private voice answer");
                    for (int i = counts[3]; i < askerHeard.said.size(); i++) {
                        h.assertValueEqual(
                                askerHeard.audiences.get(i),
                                Audience.PRIVATE,
                                "a private voice answer never produces a public line");
                    }
                    h.assertTrue(nearerHeard.said.isEmpty(), "the nearer sibling said nothing: " + nearerHeard.said);
                    h.succeed();
                }
                default -> h.fail("unexpected stage " + stage[0]);
            }
        });
    }

    /** Positions one body at a horizontal offset on the platform's walking level. */
    private static final class VectorPlacement {
        static void place(GameTestHelper h, CompanionEntity body, double x, double z) {
            Vec3 at = h.absoluteVec(new Vec3(x, 2.5, z));
            body.teleportTo(at.x, at.y, at.z);
        }
    }

    private static boolean containsText(List<String> lines, String needle) {
        return lines.stream().anyMatch(line -> line.contains(needle));
    }

    private static boolean lastRequestContains(QueueScript script, String needle) {
        synchronized (script.requests) {
            if (script.requests.isEmpty()) return false;
            List<Message> last = script.requests.getLast();
            return !last.isEmpty() && last.getLast().text().contains(needle);
        }
    }

    private static long carryingLine(QueueScript script, String text) {
        synchronized (script.requests) {
            return script.requests.stream()
                    .filter(request -> !request.isEmpty())
                    .filter(request -> request.getLast().text().contains(text))
                    .count();
        }
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void idleLeaderAndWorkerAskForWorkThroughTheRightChannel(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        UUID ownerId = owner.getUUID();
        setOwnerLanguage(runtime, ownerId, "English");
        runtime.socialDirector().setRoutineSpeech(ownerId, true);
        Script script = new Script();
        runtime.sessions().setGatewayOverride(ownerId, script);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity leader = manager.summon(owner);
        CompanionEntity worker = manager.create(owner, "Worker").body().orElseThrow();
        long now = h.getLevel().getGameTime() + 2_000;
        h.assertTrue(
                dev.friendai.server.agent.social.SocialTickTestAccess.askForWork(runtime, worker, now),
                "the idle worker asks its eligible leader for work");
        h.succeedWhen(() -> {
            List<List<Message>> requests;
            synchronized (script.requests) {
                requests = new ArrayList<>(script.requests);
            }
            String text = requests.stream().map(List::toString).reduce("", (a, b) -> a + "\n" + b);
            if (!text.contains("a chance to talk to teammate Worker")) return;
            h.assertTrue(
                    text.contains(dev.friendai.features.social.TopicBank.WORK_REQUEST_TOPIC),
                    "the leader receives the work request topic: " + text);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void anIdleLeaderAsksTheOwnerForWork(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        ServerRuntime runtime = GameTestSupport.runtime(h.getLevel().getServer());
        UUID ownerId = owner.getUUID();
        setOwnerLanguage(runtime, ownerId, "English");
        runtime.socialDirector().setRoutineSpeech(ownerId, true);
        Script script = new Script();
        runtime.sessions().setGatewayOverride(ownerId, script);
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        CompanionEntity leader = manager.summon(owner);
        long now = h.getLevel().getGameTime() + 2_000;
        h.assertTrue(
                dev.friendai.server.agent.social.SocialTickTestAccess.askForWork(runtime, leader, now),
                "the idle leader asks the owner for work");
        h.succeedWhen(() -> {
            if (socialOpenings(script).isEmpty()) return;
            h.assertTrue(
                    openingsAbout(
                                    socialOpenings(script),
                                    dev.friendai.features.social.TopicBank.WORK_REQUEST_OWNER_TOPIC)
                            == 1,
                    "the owner gets one work request: " + socialOpenings(script));
        });
    }
}
