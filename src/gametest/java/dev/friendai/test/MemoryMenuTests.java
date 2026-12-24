package dev.friendai.test;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.features.memory.Category;
import dev.friendai.features.memory.CompanionDescription;
import dev.friendai.features.memory.CompanionProfile;
import dev.friendai.features.memory.MemoryBook;
import dev.friendai.features.memory.OwnerProfile;
import dev.friendai.features.memory.PersonaPresets;
import dev.friendai.features.memory.transcript.Speaker;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.conversation.Audience;
import dev.friendai.protocol.memory.MemoryRequest;
import dev.friendai.server.runtime.ServerRuntime;
import dev.friendai.server.runtime.ServerRuntimeRegistry;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;

/** Memory menu requests change only the sender's book, and opening the tab registers the viewer. */
public class MemoryMenuTests {
    private static void noControlRateLimit(GameTestHelper h) {
        // The original interval is put back by the next test that opens a seam, so parallel tests stay independent.
        GameTestSupport.openControlLimit(
                ServerRuntimeRegistry.getOrCreate(h.getLevel().getServer()));
    }

    @GameTest(maxTicks = 100)
    public void addAndTrustChangeSendersBook(GameTestHelper h) {
        noControlRateLimit(h);
        ServerPlayer a = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        ServerPlayer c = GameTestSupport.mockPlayerAt(h, 4, 2, 2);
        var server = h.getLevel().getServer();
        String text = "Menu fact " + UUID.randomUUID();
        TestMenuRequests.handle(
                a,
                TestMenuRequests.menuRequest(
                        TestMenuRequests.Action.MEMORY_ADD,
                        "world",
                        "{\"category\":\"NOTE\",\"text\":\"" + text + "\"}"));
        TestMenuRequests.handle(
                a,
                TestMenuRequests.menuRequest(
                        TestMenuRequests.Action.MEMORY_TRUST, c.getUUID().toString(), "true"));
        MemoryBook book = GameTestSupport.runtime(server).memory().book(a.getUUID());
        h.assertTrue(
                book.allFacts().stream().anyMatch(f -> f.text().equals(text)),
                "fact should be in the sender's book: " + book.allFacts());
        h.assertTrue(book.isTrusted(c.getUUID()), "the sender should trust C");
        h.succeed();
    }

    @GameTest(maxTicks = 100)
    public void requestsNeverTouchAnotherOwnersBook(GameTestHelper h) {
        ServerPlayer a = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        ServerPlayer c = GameTestSupport.mockPlayerAt(h, 4, 2, 2);
        var server = h.getLevel().getServer();
        TestMenuRequests.handle(
                a,
                TestMenuRequests.menuRequest(
                        TestMenuRequests.Action.MEMORY_TRUST, c.getUUID().toString(), "true"));
        h.assertTrue(GameTestSupport.runtime(server).memory().book(a.getUUID()).isTrusted(c.getUUID()), "A trusts C");
        MemoryBook cBook = GameTestSupport.runtime(server).memory().book(c.getUUID());
        h.assertTrue(cBook.trusted().isEmpty(), "C's book must not trust anyone: " + cBook.trusted());
        h.assertTrue(cBook.player(a.getUUID()).isEmpty(), "C's book must not gain a record of A");
        h.assertTrue(cBook.allFacts().isEmpty(), "C's book must gain no facts");
        h.succeed();
    }

    private static CompanionId primaryCompanionId(ServerRuntime state, ServerPlayer owner) {
        return state.companions().primaryId(owner.getUUID()).orElseThrow();
    }

    @GameTest(maxTicks = 100)
    public void personaSetChangesSendersBookAndPrompt(GameTestHelper h) {
        ServerPlayer a = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var server = h.getLevel().getServer();
        ServerRuntime state = GameTestSupport.runtime(server);
        CompanionManager.get(server).summon(a);
        CompanionId id = primaryCompanionId(state, a);
        String text = "Persona " + UUID.randomUUID();
        TestMenuRequests.handle(a, TestMenuRequests.menuRequest(TestMenuRequests.Action.PERSONA_SET, text, ""));
        h.assertTrue(
                state.profiles().description(id, a.getUUID()).summary().equals(text),
                "the persona should be in the companion's description");
        h.assertTrue(
                state.profiles().profile(a.getUUID()).description().summary().isEmpty(),
                "the legacy owner profile stays untouched by a selected companion's persona");
        var prompt = state.sessions().currentPrompt(a.getUUID());
        h.assertTrue(prompt.isPresent() && prompt.get().contains(text), "prompt: " + prompt);
        h.succeed();
    }

    @GameTest(maxTicks = 100)
    public void blankPersonaRestoresServerDefaultInPrompt(GameTestHelper h) {
        noControlRateLimit(h);
        ServerPlayer a = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var server = h.getLevel().getServer();
        ServerRuntime state = GameTestSupport.runtime(server);
        CompanionManager.get(server).summon(a);
        CompanionId id = primaryCompanionId(state, a);
        String text = "Persona " + UUID.randomUUID();
        TestMenuRequests.handle(a, TestMenuRequests.menuRequest(TestMenuRequests.Action.PERSONA_SET, text, ""));
        TestMenuRequests.handle(a, TestMenuRequests.menuRequest(TestMenuRequests.Action.PERSONA_SET, "  ", ""));
        h.assertTrue(
                state.profiles().description(id, a.getUUID()).summary().isEmpty(), "the persona should be cleared");
        String prompt = state.sessions().currentPrompt(a.getUUID()).orElse("");
        h.assertTrue(prompt.contains(state.config().companion.description), "prompt: " + prompt);
        h.assertTrue(!prompt.contains(text), "the custom text should be gone: " + prompt);
        h.succeed();
    }

    @GameTest(maxTicks = 100)
    public void badPersonaIsRefused(GameTestHelper h) {
        noControlRateLimit(h);
        ServerPlayer a = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var state = GameTestSupport.runtime(h.getLevel().getServer());
        CompanionManager.get(h.getLevel().getServer()).summon(a);
        CompanionId id = primaryCompanionId(state, a);
        String good = "Persona " + UUID.randomUUID();
        TestMenuRequests.handle(a, TestMenuRequests.menuRequest(TestMenuRequests.Action.PERSONA_SET, good, ""));
        TestMenuRequests.handle(a, TestMenuRequests.menuRequest(TestMenuRequests.Action.PERSONA_SET, "§bad", ""));
        h.assertTrue(
                state.profiles().description(id, a.getUUID()).summary().equals(good),
                "a refused text must keep the old persona");
        h.succeed();
    }

    @GameTest(maxTicks = 100)
    public void personaRequestNeverTouchesAnotherOwnersBook(GameTestHelper h) {
        ServerPlayer a = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        ServerPlayer c = GameTestSupport.mockPlayerAt(h, 4, 2, 2);
        var server = h.getLevel().getServer();
        var state = GameTestSupport.runtime(server);
        CompanionManager.get(server).summon(a);
        CompanionId id = primaryCompanionId(state, a);
        String text = "Persona " + UUID.randomUUID();
        TestMenuRequests.handle(a, TestMenuRequests.menuRequest(TestMenuRequests.Action.PERSONA_SET, text, ""));
        h.assertTrue(
                state.profiles().description(id, a.getUUID()).summary().equals(text),
                "A's companion description holds it");
        h.assertTrue(
                state.profiles().profile(a.getUUID()).description().summary().isEmpty(),
                "A's legacy owner profile stays empty");
        h.assertTrue(
                state.profiles().profile(c.getUUID()).description().summary().isEmpty(),
                "C's profile must stay without one");
        h.succeed();
    }

    /**
     * Creating companions draws distinct presets for the owner's first six, then still finds a preset instead of
     * failing once every preset is already in use.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void createdCompanionsGetDistinctPresetDescriptions(GameTestHelper h) {
        int floor = 10;
        GameTestSupport.platformAt(h, floor, 16);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "persona-create", 2, floor + 1, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        ServerRuntime state = GameTestSupport.runtime(h.getLevel().getServer());
        Set<String> texts = new HashSet<>();
        for (int i = 0; i < PersonaPresets.all().size(); i++) {
            CompanionEntity body = manager.create(owner, "Friend " + i).body().orElseThrow();
            CompanionDescription description =
                    state.profiles().description(body.companionId().orElseThrow(), owner.getUUID());
            h.assertTrue(
                    PersonaPresets.matching(description.summary()).isPresent(),
                    "a new companion gets one of the presets: " + description.summary());
            h.assertTrue(description.details().isEmpty(), "creation stores only the preset text");
            h.assertTrue(texts.add(description.summary()), "each of the first six companions gets a new preset");
        }
        CompanionEntity extra = manager.create(owner, "Friend extra").body().orElseThrow();
        CompanionDescription rolled =
                state.profiles().description(extra.companionId().orElseThrow(), owner.getUUID());
        h.assertTrue(
                PersonaPresets.matching(rolled.summary()).isPresent(),
                "a seventh companion still gets a preset when all are in use");
        h.succeed();
    }

    /** Editing a selected companion's persona changes only that companion's description when the menu switches. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void personaEditsApplyToTheSelectedCompanionOnly(GameTestHelper h) {
        int floor = 10;
        GameTestSupport.platformAt(h, floor, 16);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "persona-select", 2, floor + 1, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        ServerRuntime state = GameTestSupport.runtime(h.getLevel().getServer());
        CompanionId firstId =
                manager.create(owner, "Ada").body().orElseThrow().companionId().orElseThrow();
        CompanionId secondId =
                manager.create(owner, "Beck").body().orElseThrow().companionId().orElseThrow();
        state.sessions().debug().subscribe(owner.getUUID());

        state.debugStream().selectCompanion(state, owner.getUUID(), secondId);
        String secondText = "Beck only " + UUID.randomUUID();
        TestMenuRequests.handle(
                owner, TestMenuRequests.menuRequest(TestMenuRequests.Action.PERSONA_SET, secondText, ""));
        h.assertTrue(
                state.profiles()
                        .description(secondId, owner.getUUID())
                        .summary()
                        .equals(secondText),
                "the selected companion receives the edit");
        String firstBefore =
                state.profiles().description(firstId, owner.getUUID()).summary();
        h.assertTrue(!firstBefore.equals(secondText), "the sibling keeps its own description");

        state.debugStream().selectCompanion(state, owner.getUUID(), firstId);
        String firstText = "Ada only " + UUID.randomUUID();
        TestMenuRequests.handle(
                owner, TestMenuRequests.menuRequest(TestMenuRequests.Action.PERSONA_SET, firstText, ""));
        h.assertTrue(
                state.profiles().description(firstId, owner.getUUID()).summary().equals(firstText),
                "switching tabs edits the newly selected companion");
        h.assertTrue(
                state.profiles()
                        .description(secondId, owner.getUUID())
                        .summary()
                        .equals(secondText),
                "the first companion keeps the earlier edit");
        h.succeed();
    }

    /** Clearing a companion's persona resets it to the default instead of exposing an older legacy owner text. */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void clearingCompanionPersonaDoesNotRestoreLegacyOwnerDescription(GameTestHelper h) {
        int floor = 10;
        GameTestSupport.platformAt(h, floor, 16);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "persona-clear", 2, floor + 1, 2, true)
                .player();
        CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
        ServerRuntime state = GameTestSupport.runtime(h.getLevel().getServer());
        CompanionId id =
                manager.create(owner, "Ada").body().orElseThrow().companionId().orElseThrow();
        state.profiles()
                .save(
                        owner.getUUID(),
                        new CompanionProfile(
                                "Ada",
                                new CompanionDescription("Legacy owner personality", "Legacy details"),
                                new OwnerProfile("auto", "")));

        TestMenuRequests.handle(owner, TestMenuRequests.menuRequest(TestMenuRequests.Action.PERSONA_SET, "   ", ""));
        h.assertTrue(
                state.profiles().description(id, owner.getUUID()).summary().isEmpty(),
                "the explicit clear keeps the companion's description empty");
        String prompt = state.sessions().currentPrompt(owner.getUUID()).orElse("");
        h.assertTrue(prompt.contains(state.config().companion.description), "prompt uses the default: " + prompt);
        h.assertTrue(
                !prompt.contains("Legacy owner personality"),
                "the legacy owner description must not come back: " + prompt);
        h.succeed();
    }

    @GameTest(maxTicks = 100)
    public void openRegistersViewer(GameTestHelper h) {
        noControlRateLimit(h);
        ServerPlayer a = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var viewers = GameTestSupport.runtime(h.getLevel().getServer()).memoryViewers();
        TestMenuRequests.handle(a, TestMenuRequests.menuRequest(TestMenuRequests.Action.MEMORY_OPEN));
        h.assertTrue(viewers.viewers().contains(a.getUUID()), "MEMORY_OPEN should register the viewer");
        TestMenuRequests.handle(a, TestMenuRequests.menuRequest(TestMenuRequests.Action.MEMORY_CLOSE));
        h.assertTrue(!viewers.viewers().contains(a.getUUID()), "MEMORY_CLOSE should drop the viewer");
        h.succeed();
    }

    /** Pending inferred memories are reviewed only by their owner, with stale ids and stale sources refused. */
    @GameTest(maxTicks = 100)
    public void pendingInferredReviewIsOwnerOnlyAndRefusesStaleActions(GameTestHelper h) {
        noControlRateLimit(h);
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        ServerPlayer other = GameTestSupport.mockPlayerAt(h, 4, 2, 2);
        var runtime = GameTestSupport.runtime(h.getLevel().getServer());
        MemoryBook book = runtime.memory().book(owner.getUUID());
        var limits = runtime.config().memory.limits();
        var first = book.stagePendingFact(
                        Category.PREFERENCE, "The owner likes oak.", java.util.List.of(), 1_000L, limits)
                .orElseThrow();
        var second = book.stagePendingFact(
                        Category.PREFERENCE, "The owner likes spruce.", java.util.List.of(), 1_000L, limits)
                .orElseThrow();

        // Another player cannot approve or reject the owner's proposal, and their own book stays empty.
        TestMenuRequests.handle(other, new MemoryRequest.PendingApprove(first.id()));
        TestMenuRequests.handle(other, new MemoryRequest.PendingReject(second.id()));
        h.assertTrue(book.pendingFact(first.id()).isPresent(), "a foreign player cannot approve A's proposal");
        h.assertTrue(book.pendingFact(second.id()).isPresent(), "a foreign player cannot reject A's proposal");
        h.assertTrue(
                book.facts(dev.friendai.features.memory.Subject.player(owner.getUUID()))
                        .isEmpty(),
                "a foreign review action left A's facts empty");
        h.assertTrue(
                runtime.memory()
                        .book(other.getUUID())
                        .facts(dev.friendai.features.memory.Subject.player(other.getUUID()))
                        .isEmpty(),
                "the foreign player's book gained nothing");

        TestMenuRequests.handle(owner, new MemoryRequest.PendingApprove(first.id()));
        h.assertTrue(book.pendingFact(first.id()).isEmpty(), "approval resolves the chosen proposal");
        h.assertTrue(
                book.facts(dev.friendai.features.memory.Subject.player(owner.getUUID())).stream()
                        .anyMatch(fact -> fact.text().equals("The owner likes oak.")),
                "the chosen proposal is now an active fact");
        h.assertTrue(book.pendingFact(second.id()).isPresent(), "the other proposal is untouched");
        TestMenuRequests.handle(owner, new MemoryRequest.PendingReject(second.id()));
        h.assertTrue(book.pendingFact(second.id()).isEmpty(), "rejection resolves the second proposal");
        h.assertTrue(
                book.facts(dev.friendai.features.memory.Subject.player(owner.getUUID())).stream()
                        .noneMatch(fact -> fact.text().contains("spruce")),
                "a rejected proposal never becomes active");
        TestMenuRequests.handle(owner, new MemoryRequest.PendingApprove(first.id()));
        h.assertTrue(
                book.facts(dev.friendai.features.memory.Subject.player(owner.getUUID()))
                                .size()
                        == 1,
                "a stale approval of an already approved id changes nothing");

        // A named public transcript source authorizes review while retained; clearing it drops the proposal.
        var entry = runtime.transcripts()
                .book(owner.getUUID())
                .add(
                        owner.getUUID(),
                        owner.getName().getString(),
                        Speaker.PLAYER,
                        "I love birch.",
                        System.currentTimeMillis(),
                        Audience.PUBLIC,
                        null);
        var sourced = book.stagePendingFact(
                        Category.PREFERENCE, "The owner likes birch.", java.util.List.of(entry.id()), 2_000L, limits)
                .orElseThrow();
        TestMenuRequests.handle(owner, new MemoryRequest.PendingApprove(sourced.id()));
        h.assertTrue(
                book.facts(dev.friendai.features.memory.Subject.player(owner.getUUID())).stream()
                        .anyMatch(fact -> fact.text().contains("birch")),
                "a pending proposal with a retained source can be approved");

        var missingSource = book.stagePendingFact(
                        Category.PREFERENCE,
                        "The owner likes jungle wood.",
                        java.util.List.of(999_999L),
                        3_000L,
                        limits)
                .orElseThrow();
        TestMenuRequests.handle(owner, new MemoryRequest.PendingApprove(missingSource.id()));
        h.assertTrue(book.pendingFact(missingSource.id()).isPresent(), "a dead source link refuses approval");
        h.assertTrue(
                book.facts(dev.friendai.features.memory.Subject.player(owner.getUUID())).stream()
                        .noneMatch(fact -> fact.text().contains("jungle")),
                "an unverifiable proposal never becomes active");

        var toClear = book.stagePendingFact(
                        Category.PREFERENCE, "The owner likes acacia.", java.util.List.of(entry.id()), 4_000L, limits)
                .orElseThrow();
        TestMenuRequests.handle(owner, new MemoryRequest.TranscriptClear());
        h.assertTrue(book.pendingFact(toClear.id()).isEmpty(), "clearing the transcript drops its pending proposals");
        h.assertTrue(book.pendingFact(missingSource.id()).isEmpty(), "clearing drops every pending proposal");
        TestMenuRequests.handle(owner, new MemoryRequest.PendingApprove(toClear.id()));
        h.assertTrue(
                book.facts(dev.friendai.features.memory.Subject.player(owner.getUUID())).stream()
                        .noneMatch(fact -> fact.text().contains("acacia")),
                "a stale approval after transcript clear cannot restore deleted content");
        h.succeed();
    }
}
