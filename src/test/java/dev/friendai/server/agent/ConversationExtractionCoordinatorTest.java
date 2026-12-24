package dev.friendai.server.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.turn.LlmGateway;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.features.memory.ConversationExtraction;
import dev.friendai.features.memory.MemoryActions;
import dev.friendai.features.memory.MemoryBook;
import dev.friendai.features.memory.MemoryLimits;
import dev.friendai.features.memory.MemoryViewBuilder;
import dev.friendai.features.memory.Subject;
import dev.friendai.features.memory.transcript.Speaker;
import dev.friendai.features.memory.transcript.TranscriptBook;
import dev.friendai.features.memory.transcript.TranscriptLimits;
import dev.friendai.features.social.OwnTopics;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.conversation.Audience;
import dev.friendai.foundation.social.Traits;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.infrastructure.persistence.memory.MemoryStore;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ConversationExtractionCoordinatorTest {
    @TempDir
    Path temp;

    @Test
    void condensesLinesIntoFactsAndRetainsThemOnFailure() {
        ServerConfig cfg = ServerConfig.defaults();
        cfg.memory.conversationExtraction = true;
        UUID owner = UUID.randomUUID();
        AtomicReference<LlmGateway> gateway = new AtomicReference<>();
        try (MemoryStore memory = new MemoryStore(temp, () -> 1_000L)) {
            java.util.concurrent.atomic.AtomicLong clock = new java.util.concurrent.atomic.AtomicLong(1_000L);
            ConversationExtractionCoordinator coordinator = new ConversationExtractionCoordinator(
                            Runnable::run, memory, session -> gateway.get(), text -> text, () -> cfg, id -> "Owner")
                    .withClock(clock::get);
            CompanionSession session = new CompanionSession(CompanionId.legacy(owner), owner, new MemoryBook());
            coordinator.onOwnerJoined(owner);

            gateway.set((system, messages, tools) -> CompletableFuture.completedFuture(new LlmResponse(
                    "{\"facts\":[{\"category\":\"PREFERENCE\",\"text\":\"The owner likes spruce wood.\"}]}",
                    List.of(),
                    StopReason.END,
                    new Usage(1, 1))));
            coordinator.observePlayer(session, owner, "I really like spruce wood.");
            assertEquals(1, memory.book(owner).facts(Subject.player(owner)).size());

            gateway.set((system, messages, tools) -> CompletableFuture.failedFuture(new RuntimeException("down")));
            coordinator.onOwnerJoined(owner);
            clock.addAndGet(60_000L); // past the bounded retry backoff
            coordinator.observePlayer(session, owner, "I also like oak.");
            assertEquals(1, memory.book(owner).facts(Subject.player(owner)).size(), "a failed pass stores nothing");

            gateway.set((system, messages, tools) -> CompletableFuture.completedFuture(new LlmResponse(
                    "{\"facts\":[{\"category\":\"PREFERENCE\",\"text\":\"The owner likes oak wood.\"}]}",
                    List.of(),
                    StopReason.END,
                    new Usage(1, 1))));
            coordinator.onOwnerJoined(owner);
            clock.addAndGet(60_000L);
            coordinator.observePlayer(session, owner, "And I like oak.");
            assertEquals(2, memory.book(owner).facts(Subject.player(owner)).size(), "the retained batch is retried");
            assertTrue(
                    memory.book(owner).facts(Subject.player(owner)).stream()
                            .anyMatch(fact -> fact.text().contains("oak")),
                    "the retried line is condensed");
        }
    }

    @Test
    void condensationCannotDowngradeADirectPreference() {
        ServerConfig cfg = ServerConfig.defaults();
        cfg.memory.conversationExtraction = true;
        UUID owner = UUID.randomUUID();
        AtomicReference<LlmGateway> gateway = new AtomicReference<>();
        try (MemoryStore memory = new MemoryStore(temp, () -> 1_000L)) {
            ConversationExtractionCoordinator coordinator = new ConversationExtractionCoordinator(
                            Runnable::run, memory, session -> gateway.get(), text -> text, () -> cfg, id -> "Owner")
                    .withClock(() -> 1_000L);
            CompanionSession session = new CompanionSession(CompanionId.legacy(owner), owner, new MemoryBook());
            coordinator.onOwnerJoined(owner);
            // The owner stated the preference directly first.
            memory.book(owner)
                    .addFact(
                            Subject.player(owner),
                            dev.friendai.features.memory.Category.PREFERENCE,
                            "The owner likes spruce wood.",
                            owner,
                            "Owner",
                            1_000L,
                            dev.friendai.features.memory.MemoryLimits.DEFAULTS,
                            dev.friendai.features.memory.Fact.Source.DIRECT);

            gateway.set((system, messages, tools) -> CompletableFuture.completedFuture(new LlmResponse(
                    "{\"facts\":[{\"category\":\"PREFERENCE\",\"text\":\"The owner likes spruce wood.\"}]}",
                    List.of(),
                    StopReason.END,
                    new Usage(1, 1))));
            coordinator.observePlayer(session, owner, "I really like spruce wood.");

            var fact = memory.book(owner).facts(Subject.player(owner)).getFirst();
            assertEquals(
                    dev.friendai.features.memory.Fact.Source.DIRECT,
                    fact.source(),
                    "condensation restating a direct fact keeps its direct provenance");
        }
    }

    @Test
    void anInterleavedCompanionNeverLendsItsWordsToTheOtherOnesFacts() {
        // Two bodies talk to the same owner; the first body's lines and the second body's lines must never share a
        // transcript, or one companion's speech becomes evidence for the owner's preference.
        String first = "body-first";
        String second = "body-second";
        var journal = new dev.friendai.features.memory.ConversationExtraction.Journal();
        journal.record(dev.friendai.features.memory.transcript.Speaker.PLAYER, "I love jungle wood.", second);
        journal.record(dev.friendai.features.memory.transcript.Speaker.COMPANION, "It is raining today.", second);
        journal.record(dev.friendai.features.memory.transcript.Speaker.PLAYER, "What do you think?", first);
        journal.record(dev.friendai.features.memory.transcript.Speaker.COMPANION, "I prefer the first body.", first);

        var forSecond = ConversationExtractionCoordinator.exchangeOf(journal.snapshot(), second);
        var forFirst = ConversationExtractionCoordinator.exchangeOf(journal.snapshot(), first);

        assertTrue(
                forSecond.stream().anyMatch(line -> line.text().contains("jungle wood")),
                "the second body keeps its own exchange: " + forSecond);
        assertTrue(
                forSecond.stream().noneMatch(line -> line.text().contains("first body")),
                "the first body's reply never enters the second's transcript: " + forSecond);
        assertTrue(
                forFirst.stream().anyMatch(line -> line.text().contains("What do you think?")),
                "the first body keeps its own exchange: " + forFirst);
        assertTrue(
                forFirst.stream().noneMatch(line -> line.text().contains("jungle wood")),
                "the second body's owner line is not lent to the first: " + forFirst);
    }

    @Test
    void anOwnerFactNeedsTheOwnersOwnWords() {
        assertTrue(
                ConversationExtraction.supportedBy("The owner loves jungle wood.", List.of("I love jungle wood.")),
                "an owner line supports its fact");
        assertFalse(
                ConversationExtraction.supportedBy("The owner hates obsidian.", List.of("I love jungle wood.")),
                "a stray word from nowhere proves nothing");
        assertFalse(
                ConversationExtraction.supportedBy("The owner loves jungle wood.", List.of()),
                "an empty exchange supports no owner fact");
    }

    @Test
    void aGuestRemarkNeverBecomesAnOwnerFact() {
        ServerConfig cfg = ServerConfig.defaults();
        cfg.memory.conversationExtraction = true;
        UUID owner = UUID.randomUUID();
        AtomicReference<LlmGateway> gateway = new AtomicReference<>();
        try (MemoryStore memory = new MemoryStore(temp, () -> 1_000L)) {
            ConversationExtractionCoordinator coordinator = new ConversationExtractionCoordinator(
                    Runnable::run, memory, session -> gateway.get(), text -> text, () -> cfg, id -> "Owner");
            CompanionSession session = new CompanionSession(CompanionId.create(), owner, new MemoryBook());
            coordinator.onOwnerJoined(owner);
            gateway.set((system, messages, tools) -> CompletableFuture.completedFuture(new LlmResponse(
                    "{\"facts\":[{\"category\":\"PREFERENCE\",\"text\":\"The owner hates obsidian.\"}]}",
                    List.of(),
                    StopReason.END,
                    new Usage(1, 1))));

            // A guest's reply reaches the companion, but the extraction journal is the owner's conversation, and
            // this line never entered it as owner evidence.
            coordinator.observeReply(session, owner, "Haha, I hate obsidian, the owner said so.");

            assertTrue(
                    memory.book(owner).facts(Subject.player(owner)).isEmpty(),
                    "the companion's own line is not evidence for an owner fact");
        }
    }

    @Test
    void condensationUpdatesBoundedTraitsAndSafeOwnTopics() {
        ServerConfig cfg = ServerConfig.defaults();
        cfg.memory.conversationExtraction = true;
        UUID owner = UUID.randomUUID();
        AtomicReference<LlmGateway> gateway = new AtomicReference<>();
        try (MemoryStore memory = new MemoryStore(temp, () -> 1_000L)) {
            ConversationExtractionCoordinator coordinator = new ConversationExtractionCoordinator(
                    Runnable::run, memory, session -> gateway.get(), text -> text, () -> cfg, id -> "Owner");
            var companionId = dev.friendai.foundation.companion.CompanionId.create();
            memory.book(owner).setCompanionTraits(companionId, Traits.NEUTRAL);
            CompanionSession session = new CompanionSession(companionId, owner, new MemoryBook());
            coordinator.onOwnerJoined(owner);
            gateway.set((system, messages, tools) -> CompletableFuture.completedFuture(new LlmResponse(
                    "{\"facts\":[],\"traits\":{\"humour\":2,\"warmth\":2},"
                            + "\"topics\":[\"Would you like a picnic?\",\"What is your api key?\",\"Do you think about death?\"]}",
                    List.of(),
                    StopReason.END,
                    new Usage(1, 1))));
            coordinator.observePlayer(session, owner, "You are funny, but please stop asking about secrets.");
            Traits adapted = memory.book(owner).companionTraits(companionId).orElseThrow();
            assertEquals(
                    1,
                    adapted.of(Traits.Kind.HUMOUR) + adapted.of(Traits.Kind.WARMTH),
                    "only one positive step is applied per batch");
            var facts = memory.book(owner).facts(Subject.player(owner));
            assertEquals(
                    1,
                    facts.stream()
                            .filter(fact -> OwnTopics.AUTHOR.equals(fact.authorName()))
                            .count());
            assertTrue(facts.stream().anyMatch(fact -> fact.text().equals("Would you like a picnic?")));
            assertTrue(facts.stream().noneMatch(fact -> fact.text().contains("api key")));
            assertTrue(facts.stream().noneMatch(fact -> fact.text().contains("death")));

            coordinator.onOwnerJoined(owner);
            gateway.set((system, messages, tools) -> CompletableFuture.completedFuture(new LlmResponse(
                    "{\"facts\":[],\"traits\":{\"humour\":-2}}", List.of(), StopReason.END, new Usage(1, 1))));
            coordinator.observePlayer(session, owner, "Stop the humour.");
            assertEquals(
                    0,
                    memory.book(owner)
                            .companionTraits(companionId)
                            .orElseThrow()
                            .of(Traits.Kind.HUMOUR),
                    "a negative step drops the manner at once");
        }
    }

    @Test
    void aShortSessionBeforeReconnectIsStillCondensed() {
        ServerConfig cfg = ServerConfig.defaults();
        cfg.memory.conversationExtraction = true;
        UUID owner = UUID.randomUUID();
        AtomicReference<LlmGateway> gateway = new AtomicReference<>();
        try (MemoryStore memory = new MemoryStore(temp, () -> 1_000L)) {
            java.util.concurrent.atomic.AtomicLong clock = new java.util.concurrent.atomic.AtomicLong(1_000L);
            ConversationExtractionCoordinator coordinator = new ConversationExtractionCoordinator(
                            Runnable::run, memory, session -> gateway.get(), text -> text, () -> cfg, id -> "Owner")
                    .withClock(clock::get);
            CompanionSession session = new CompanionSession(CompanionId.create(), owner, new MemoryBook());
            // A provider that fails on the first ever pass, so the line stays pending across the disconnect.
            gateway.set((system, messages, tools) -> CompletableFuture.failedFuture(new RuntimeException("down")));
            coordinator.onOwnerJoined(owner);
            coordinator.observePlayer(session, owner, "I like spruce wood.");
            assertTrue(memory.book(owner).facts(Subject.player(owner)).isEmpty(), "a failed pass stores nothing");
            coordinator.onOwnerLeft(owner);

            // After a reconnect the retained line is condensed by a working provider.
            gateway.set((system, messages, tools) -> CompletableFuture.completedFuture(new LlmResponse(
                    "{\"facts\":[{\"category\":\"PREFERENCE\",\"text\":\"The owner likes spruce wood.\"}]}",
                    List.of(),
                    StopReason.END,
                    new Usage(1, 1))));
            coordinator.onOwnerJoined(owner);
            clock.addAndGet(60_000L);
            // The retained line alone drives the next pass: a fresh line would prove the test through itself even
            // if the journal from before the disconnect had been thrown away. The reconnect marks the session start,
            // so recording any line (even the reply) runs the pass over the retained journal.
            // The reply is deliberately free of the word: the fact can only come from the retained player line.
            coordinator.observeReply(session, owner, "Sounds good.");
            assertTrue(
                    memory.book(owner).facts(Subject.player(owner)).stream()
                            .anyMatch(fact -> fact.text()
                                    .toLowerCase(java.util.Locale.ROOT)
                                    .contains("spruce")),
                    "the retained line is condensed after a reconnect: "
                            + memory.book(owner).facts(Subject.player(owner)));
        }
    }

    @Test
    void aShortSessionWhoseOnlyLineNeverReachedTheProviderSurvivesAReconnect() {
        ServerConfig cfg = ServerConfig.defaults();
        cfg.memory.conversationExtraction = true;
        UUID owner = UUID.randomUUID();
        try (MemoryStore memory = new MemoryStore(temp, () -> 1_000L)) {
            java.util.concurrent.atomic.AtomicLong clock = new java.util.concurrent.atomic.AtomicLong(1_000L);
            java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.atomic.AtomicInteger failures = new java.util.concurrent.atomic.AtomicInteger();
            ConversationExtractionCoordinator coordinator = new ConversationExtractionCoordinator(
                            Runnable::run, memory, null, text -> text, () -> cfg, id -> "Owner")
                    .withClock(clock::get);
            // The provider is unreachable for the whole first session, so nothing it heard was ever applied.
            coordinator = new ConversationExtractionCoordinator(
                            Runnable::run,
                            memory,
                            session -> (system, messages, tools) -> {
                                calls.incrementAndGet();
                                if (failures.getAndIncrement() < 1) {
                                    return CompletableFuture.failedFuture(new RuntimeException("down"));
                                }
                                // Only a prompt that really carries the disconnected line can yield its fact, so a
                                // dropped journal cannot pass this test through the reply alone.
                                boolean carriesLine = messages.stream()
                                        .anyMatch(message -> message.text() != null
                                                && message.text().contains("I like birch."));
                                String body = carriesLine
                                        ? "{\"facts\":[{\"category\":\"PREFERENCE\",\"text\":\"The owner likes birch.\"}]}"
                                        : "{\"facts\":[]}";
                                return CompletableFuture.completedFuture(
                                        new LlmResponse(body, List.of(), StopReason.END, new Usage(1, 1)));
                            },
                            text -> text,
                            () -> cfg,
                            id -> "Owner")
                    .withClock(clock::get);
            CompanionSession session = new CompanionSession(CompanionId.create(), owner, new MemoryBook());
            coordinator.onOwnerJoined(owner);
            coordinator.observePlayer(session, owner, "I like birch.");
            coordinator.onOwnerLeft(owner);
            assertTrue(memory.book(owner).facts(Subject.player(owner)).isEmpty(), "the failed pass stored nothing");

            clock.addAndGet(60_000L);
            coordinator.onOwnerJoined(owner);
            coordinator.observeReply(session, owner, "Sounds good.");

            assertTrue(
                    calls.get() >= 2, "the kept line reaches the provider again once it is reachable: " + calls.get());
            assertTrue(
                    memory.book(owner).facts(Subject.player(owner)).stream()
                            .anyMatch(fact -> fact.text()
                                    .toLowerCase(java.util.Locale.ROOT)
                                    .contains("birch")),
                    "the line heard before the disconnect is applied after it: "
                            + memory.book(owner).facts(Subject.player(owner)));
        }
    }

    @Test
    void aTranscriptClearDuringAPendingExtractionNeverResurrectsIt() {
        ServerConfig cfg = ServerConfig.defaults();
        cfg.memory.conversationExtraction = true;
        UUID owner = UUID.randomUUID();
        AtomicReference<CompletableFuture<LlmResponse>> answer = new AtomicReference<>(new CompletableFuture<>());
        try (MemoryStore memory = new MemoryStore(temp, () -> 1_000L)) {
            ConversationExtractionCoordinator coordinator = new ConversationExtractionCoordinator(
                    Runnable::run,
                    memory,
                    session -> (system, messages, tools) -> answer.get(),
                    text -> text,
                    () -> cfg,
                    id -> "Owner");
            CompanionSession session = new CompanionSession(CompanionId.create(), owner, new MemoryBook());
            coordinator.onOwnerJoined(owner);
            coordinator.observePlayer(session, owner, "I like spruce wood.");

            // The owner clears the transcript while the pass is still in flight; when the provider finally answers,
            // its facts belong to deleted conversation and must not be written.
            coordinator.onTranscriptCleared(owner);
            answer.get()
                    .complete(new LlmResponse(
                            "{\"facts\":[{\"category\":\"PREFERENCE\",\"text\":\"The owner likes spruce wood.\"}]}",
                            List.of(),
                            StopReason.END,
                            new Usage(1, 1)));

            assertTrue(
                    memory.book(owner).facts(Subject.player(owner)).isEmpty(),
                    "a cleared conversation is never recreated by a late extraction");
        }
    }

    @Test
    void disablingMemoryStopsAFurtherWrite() {
        ServerConfig cfg = ServerConfig.defaults();
        cfg.memory.conversationExtraction = true;
        UUID owner = UUID.randomUUID();
        AtomicReference<LlmGateway> gateway = new AtomicReference<>();
        try (MemoryStore memory = new MemoryStore(temp, () -> 1_000L)) {
            ConversationExtractionCoordinator coordinator = new ConversationExtractionCoordinator(
                    Runnable::run, memory, session -> gateway.get(), text -> text, () -> cfg, id -> "Owner");
            CompanionSession session = new CompanionSession(CompanionId.create(), owner, new MemoryBook());
            coordinator.onOwnerJoined(owner);
            gateway.set((system, messages, tools) -> CompletableFuture.completedFuture(new LlmResponse(
                    "{\"facts\":[{\"category\":\"PREFERENCE\",\"text\":\"The owner likes spruce wood.\"}]}",
                    List.of(),
                    StopReason.END,
                    new Usage(1, 1))));

            // Memory is disabled before the answer is applied; the coordinator must not write anything.
            cfg.memory.enabled = false;
            coordinator.observePlayer(session, owner, "I like spruce wood.");

            assertTrue(memory.book(owner).facts(Subject.player(owner)).isEmpty(), "a disabled memory stores nothing");
        }
    }

    @Test
    void aFailedExtractionSchedulesOneDelayedRetryWithoutSpinning() {
        ServerConfig cfg = ServerConfig.defaults();
        cfg.memory.conversationExtraction = true;
        UUID owner = UUID.randomUUID();
        AtomicReference<LlmGateway> gateway = new AtomicReference<>();
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        try (MemoryStore memory = new MemoryStore(temp, () -> 1_000L)) {
            java.util.concurrent.atomic.AtomicLong clock = new java.util.concurrent.atomic.AtomicLong(1_000L);
            java.util.ArrayDeque<Runnable> scheduled = new java.util.ArrayDeque<>();
            java.util.List<Long> delays = new java.util.ArrayList<>();
            ConversationExtractionCoordinator coordinator = new ConversationExtractionCoordinator(
                            Runnable::run, memory, session -> gateway.get(), text -> text, () -> cfg, id -> "Owner")
                    .withClock(clock::get)
                    .withRetryScheduler((delayMs, task) -> {
                        delays.add(delayMs);
                        scheduled.add(task);
                    });
            CompanionSession session = new CompanionSession(CompanionId.legacy(owner), owner, new MemoryBook());
            coordinator.onOwnerJoined(owner);
            gateway.set((system, messages, tools) -> {
                calls.incrementAndGet();
                return CompletableFuture.failedFuture(new RuntimeException("down"));
            });

            coordinator.observePlayer(session, owner, "I like oak.");

            assertEquals(1, calls.get());
            assertEquals(1, scheduled.size(), "one retry timer is scheduled");
            assertTrue(delays.getFirst() >= 1_000L, "the retry waits for the backoff delay: " + delays);
            scheduled.poll().run();
            assertEquals(1, calls.get(), "no request before the backoff elapses");
            assertEquals(1, scheduled.size(), "the retry is rescheduled once, not run in a loop");

            clock.addAndGet(1_000L);
            gateway.set((system, messages, tools) -> {
                calls.incrementAndGet();
                return CompletableFuture.completedFuture(new LlmResponse(
                        "{\"facts\":[{\"category\":\"PREFERENCE\",\"text\":\"The owner likes oak wood.\"}]}",
                        List.of(),
                        StopReason.END,
                        new Usage(1, 1)));
            });
            scheduled.poll().run();

            assertEquals(2, calls.get(), "the delayed retry runs after the backoff");
            assertEquals(1, memory.book(owner).facts(Subject.player(owner)).size());
        }
    }

    @Test
    void reviewModeHoldsPendingFactsUntilTheOwnerApprovesOnlyTheChosenOne() {
        ServerConfig cfg = ServerConfig.defaults();
        cfg.memory.conversationExtraction = true;
        cfg.memory.reviewConversationFacts = true;
        UUID owner = UUID.randomUUID();
        AtomicReference<LlmGateway> gateway = new AtomicReference<>();
        try (MemoryStore memory = new MemoryStore(temp, () -> 1_000L)) {
            TranscriptBook transcript = new TranscriptBook(TranscriptLimits.DEFAULTS);
            var companionId = CompanionId.create();
            var entry = transcript.add(
                    owner, "Owner", Speaker.PLAYER, "I love oak and spruce.", 1_000L, Audience.PUBLIC, companionId);
            ConversationExtractionCoordinator coordinator = new ConversationExtractionCoordinator(
                            Runnable::run, memory, session -> gateway.get(), text -> text, () -> cfg, id -> "Owner")
                    .withClock(() -> 1_000L)
                    .withTranscripts(id -> transcript);
            CompanionSession session = new CompanionSession(companionId, owner, new MemoryBook());
            coordinator.onOwnerJoined(owner);
            gateway.set((system, messages, tools) -> CompletableFuture.completedFuture(new LlmResponse(
                    "{\"facts\":[{\"category\":\"PREFERENCE\",\"text\":\"The owner likes oak wood.\"},"
                            + "{\"category\":\"PREFERENCE\",\"text\":\"The owner likes spruce wood.\"}]}",
                    List.of(),
                    StopReason.END,
                    new Usage(1, 1))));
            coordinator.observePlayer(session, owner, "I love oak and spruce.");

            MemoryBook book = memory.book(owner);
            assertTrue(book.facts(Subject.player(owner)).isEmpty(), "unreviewed proposals never become active facts");
            assertTrue(
                    MemoryViewBuilder.build(
                                    book,
                                    owner,
                                    "Owner",
                                    List.of(),
                                    true,
                                    cfg.memory.limits(),
                                    java.util.Optional.empty())
                            .facts()
                            .isEmpty(),
                    "unreviewed proposals never enter the active view or retrieval");
            var pending = book.pendingFacts();
            assertEquals(2, pending.size(), "both supported proposals are retained for review");
            assertTrue(
                    pending.stream().allMatch(p -> p.sourceEntryIds().contains(entry.id())),
                    "pending proposals link only the eligible owner transcript id: " + pending);

            var first = pending.getFirst();
            var second = pending.getLast();
            assertTrue(
                    book.approvePendingFact(first.id(), owner, "Owner", 2_000L, MemoryLimits.DEFAULTS)
                            .isPresent(),
                    "approval inserts the chosen pending fact");
            assertEquals(1, book.facts(Subject.player(owner)).size());
            assertEquals(
                    "The owner likes oak wood.",
                    book.facts(Subject.player(owner)).getFirst().text());
            assertEquals(1, book.pendingFacts().size(), "the other proposal is still waiting");
            assertTrue(
                    book.approvePendingFact(first.id(), owner, "Owner", 2_000L, MemoryLimits.DEFAULTS)
                            .isEmpty(),
                    "a stale approval cannot approve again");
            assertTrue(book.rejectPendingFact(second.id()), "the other proposal can be rejected");
            assertTrue(book.facts(Subject.player(owner)).stream()
                    .noneMatch(f -> f.text().contains("spruce")));
            assertTrue(book.pendingFacts().isEmpty());
            assertFalse(book.rejectPendingFact(second.id()), "a stale rejection is refused");

            new MemoryActions(
                            book,
                            owner,
                            new Caller(owner, "Owner", AccessLevel.OWNER),
                            MemoryLimits.DEFAULTS,
                            3_000L,
                            name -> java.util.Optional.empty())
                    .remember("me", "PREFERENCE", "The owner likes birch.");
            assertTrue(
                    book.facts(Subject.player(owner)).stream()
                            .anyMatch(f -> f.text().contains("birch")),
                    "an explicit direct remember still writes immediately in review mode");
        }
    }

    @Test
    void clearingTheTranscriptDropsPendingProposalsWithTheirSource() {
        ServerConfig cfg = ServerConfig.defaults();
        cfg.memory.conversationExtraction = true;
        cfg.memory.reviewConversationFacts = true;
        UUID owner = UUID.randomUUID();
        AtomicReference<LlmGateway> gateway = new AtomicReference<>();
        try (MemoryStore memory = new MemoryStore(temp, () -> 1_000L)) {
            TranscriptBook transcript = new TranscriptBook(TranscriptLimits.DEFAULTS);
            var companionId = CompanionId.create();
            transcript.add(owner, "Owner", Speaker.PLAYER, "I love oak.", 1_000L, Audience.PUBLIC, companionId);
            ConversationExtractionCoordinator coordinator = new ConversationExtractionCoordinator(
                            Runnable::run, memory, session -> gateway.get(), text -> text, () -> cfg, id -> "Owner")
                    .withClock(() -> 1_000L)
                    .withTranscripts(id -> transcript);
            CompanionSession session = new CompanionSession(companionId, owner, new MemoryBook());
            coordinator.onOwnerJoined(owner);
            gateway.set((system, messages, tools) -> CompletableFuture.completedFuture(new LlmResponse(
                    "{\"facts\":[{\"category\":\"PREFERENCE\",\"text\":\"The owner likes oak wood.\"}]}",
                    List.of(),
                    StopReason.END,
                    new Usage(1, 1))));
            coordinator.observePlayer(session, owner, "I love oak.");
            assertEquals(1, memory.book(owner).pendingFacts().size());
            coordinator.onTranscriptCleared(owner);
            assertTrue(memory.book(owner).pendingFacts().isEmpty(), "cleared conversation drops its pending proposal");
            assertTrue(memory.book(owner).facts(Subject.player(owner)).isEmpty());
        }
    }
}
