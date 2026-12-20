package dev.friendai.server.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.turn.LlmGateway;
import dev.friendai.features.memory.MemoryBook;
import dev.friendai.features.memory.Subject;
import dev.friendai.features.social.OwnTopics;
import dev.friendai.foundation.companion.CompanionId;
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
            ConversationExtractionCoordinator coordinator = new ConversationExtractionCoordinator(
                    Runnable::run, memory, session -> gateway.get(), text -> text, () -> cfg, id -> "Owner");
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
            coordinator.observePlayer(session, owner, "I also like oak.");
            assertEquals(1, memory.book(owner).facts(Subject.player(owner)).size(), "a failed pass stores nothing");

            gateway.set((system, messages, tools) -> CompletableFuture.completedFuture(new LlmResponse(
                    "{\"facts\":[{\"category\":\"PREFERENCE\",\"text\":\"The owner likes oak wood.\"}]}",
                    List.of(),
                    StopReason.END,
                    new Usage(1, 1))));
            coordinator.onOwnerJoined(owner);
            coordinator.observePlayer(session, owner, "And I like oak.");
            assertEquals(2, memory.book(owner).facts(Subject.player(owner)).size(), "the retained batch is retried");
            assertTrue(
                    memory.book(owner).facts(Subject.player(owner)).stream()
                            .anyMatch(fact -> fact.text().contains("oak")),
                    "the retried line is condensed");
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
}
