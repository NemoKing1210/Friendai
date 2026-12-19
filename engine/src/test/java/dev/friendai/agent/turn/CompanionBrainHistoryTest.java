package dev.friendai.agent.turn;

import static dev.friendai.testutil.FakeGateway.text;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.Role;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.execution.tool.Caller;
import dev.friendai.foundation.conversation.Audience;
import dev.friendai.testutil.FakeGateway;
import dev.friendai.testutil.FakeToolExecutor;
import dev.friendai.testutil.ManualScheduler;
import dev.friendai.testutil.RecordingSpeaker;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A companion recreated after a reload keeps the last few delivered lines of its owner's conversation, so a short
 * follow-up can refer to the exchange before it. The seed is bounded, principals never share it, and clearing the
 * transcript removes it from the live conversation too.
 */
class CompanionBrainHistoryTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID GUEST = UUID.fromString("00000000-0000-0000-0000-000000000002");

    private FakeGateway gateway;
    private RecordingSpeaker speaker;
    private CompanionBrain brain;

    @BeforeEach
    void setUp() {
        gateway = new FakeGateway();
        speaker = new RecordingSpeaker();
        brain = newBrain(RecentConversationSource.NONE);
    }

    private CompanionBrain newBrain(RecentConversationSource source) {
        CompanionBrain created = new CompanionBrain(
                () -> new Persona("Friendai", "friendly", "auto"),
                () -> new BrainSettings(8, 30, 0, 0),
                () -> gateway,
                new FakeToolExecutor(),
                () -> "state",
                speaker,
                new ManualScheduler(),
                AccessResolver.of(OWNER, new HashSet<UUID>()::contains));
        created.setRecentConversationSource(source);
        return created;
    }

    private CompanionBrain newBrain(
            RecentConversationSource source,
            java.util.function.Supplier<BrainSettings> settings,
            dev.friendai.agent.turn.LlmGateway configured) {
        CompanionBrain created = new CompanionBrain(
                () -> new Persona("Friendai", "friendly", "auto"),
                settings,
                () -> configured,
                new FakeToolExecutor(),
                () -> "state",
                speaker,
                new ManualScheduler(),
                AccessResolver.of(OWNER, new HashSet<UUID>()::contains));
        created.setRecentConversationSource(source);
        return created;
    }

    private static BrainEvent said(UUID player, String name, String text) {
        return new BrainEvent.PlayerSaid(player, name, text, BrainEvent.Source.CHAT);
    }

    private static RecentConversationSource remembering(String... lines) {
        return (principal, maxMessages) -> {
            List<Message> messages = new ArrayList<>();
            for (int i = 0; i < lines.length; i += 2) {
                messages.add(Message.user(lines[i]));
                if (i + 1 < lines.length) {
                    messages.add(Message.assistant(lines[i + 1], List.of()));
                }
            }
            return messages;
        };
    }

    @Test
    void aFollowUpSeesTheExchangeDeliveredBeforeTheRecreation() {
        brain = newBrain(remembering("mine 3 stone", "On it."));
        gateway.enqueue(text("It is done."));

        brain.post(said(OWNER, "Steve", "did you finish?"));

        List<Message> history = gateway.requests.getFirst().messages();
        assertEquals(3, history.size(), history.toString());
        assertEquals(Role.USER, history.get(0).role());
        assertEquals("mine 3 stone", history.get(0).text());
        assertEquals(Role.ASSISTANT, history.get(1).role());
        assertEquals("On it.", history.get(1).text());
        assertEquals(Role.USER, history.get(2).role());
        assertTrue(history.get(2).text().contains("did you finish?"));
        assertEquals(List.of("It is done."), speaker.said);
    }

    @Test
    void theSeedIsReadOncePerPrincipal() {
        AtomicInteger reads = new AtomicInteger();
        brain = newBrain((principal, maxMessages) -> {
            reads.incrementAndGet();
            return List.of(Message.user("earlier"));
        });
        gateway.enqueue(text("first"));
        gateway.enqueue(text("second"));

        brain.post(said(OWNER, "Steve", "one"));
        brain.post(said(OWNER, "Steve", "two"));

        assertEquals(1, reads.get(), "an existing conversation is not rebuilt on every turn");
        assertEquals(4, gateway.requests.get(1).messages().size(), "two turns on the same seeded history");
    }

    @Test
    void aGuestConversationIsNeverRestored() {
        AtomicInteger reads = new AtomicInteger();
        brain = newBrain((principal, maxMessages) -> {
            reads.incrementAndGet();
            return List.of(Message.user("owner-only words"));
        });
        gateway.enqueue(text("hello"));

        brain.post(said(GUEST, "Alex", "hi"));

        assertEquals(0, reads.get(), "a guest's history never reaches the source");
        assertEquals(1, gateway.requests.getFirst().messages().size());
    }

    @Test
    void aFailingSourceCostsOnlyTheContinuity() {
        brain = newBrain((principal, maxMessages) -> {
            throw new IllegalStateException("transcript unavailable");
        });
        gateway.enqueue(text("still here"));

        brain.post(said(OWNER, "Steve", "hello"));

        assertEquals(List.of("still here"), speaker.said);
        assertEquals(1, gateway.requests.getFirst().messages().size());
    }

    @Test
    void onlyPlayerAndSpokenTextIsRestored() {
        brain = newBrain((principal, maxMessages) -> List.of(
                Message.user("what did you mine?"),
                Message.assistant("cobblestone.", List.of(FakeGateway.call("c1", "mine_blocks"))),
                Message.toolResult("c1", "mine_blocks", "{\"ok\":true}"),
                Message.assistant("spoken line", List.of())));
        gateway.enqueue(text("and then?"));

        brain.post(said(OWNER, "Steve", "and then?"));

        List<Message> history = gateway.requests.getFirst().messages();
        assertEquals(3, history.size(), history.toString());
        assertEquals("what did you mine?", history.get(0).text());
        assertTrue(history.get(1).toolCalls().isEmpty(), "a restored assistant line never carries a tool call");
        assertEquals("spoken line", history.get(1).text());
        assertEquals(
                0,
                history.stream().filter(message -> message.role() == Role.TOOL).count());
    }

    @Test
    void clearingTheTranscriptRemovesTheLiveContext() {
        brain = newBrain(remembering("mine 3 stone", "On it."));
        gateway.enqueue(text("done"));
        gateway.enqueue(text("fresh start"));
        brain.post(said(OWNER, "Steve", "did you finish?"));

        brain.clearConversationHistory();
        brain.post(said(OWNER, "Steve", "what now?"));

        List<Message> history = gateway.requests.get(1).messages();
        assertEquals(1, history.size(), "no line from the cleared conversation survives: " + history);
        assertTrue(history.getFirst().text().contains("what now?"));
        assertFalse(brain.isThinking());
    }

    @Test
    void clearingDuringAnInFlightToolCallKeepsTheActiveTurnValid() {
        brain = newBrain(remembering("mine 3 stone", "On it."));
        var pending = gateway.enqueuePending();
        brain.post(said(OWNER, "Steve", "did you finish?"));
        assertTrue(brain.isThinking());

        brain.clearConversationHistory();
        gateway.enqueue(text("done"));
        pending.complete(FakeGateway.calls("", FakeGateway.call("s1", "stay")));

        List<Message> toolLoop = gateway.requests.get(1).messages();
        assertEquals(Role.USER, toolLoop.getFirst().role(), toolLoop.toString());
        assertTrue(
                toolLoop.stream()
                        .anyMatch(message ->
                                message.role() == Role.USER && message.text().contains("did you finish?")),
                toolLoop.toString());
        assertTrue(toolLoop.stream().anyMatch(message -> message.role() == Role.TOOL), toolLoop.toString());
        assertFalse(brain.isThinking());

        gateway.enqueue(text("fresh start"));
        brain.post(said(OWNER, "Steve", "what now?"));
        List<Message> fresh = gateway.requests.get(2).messages();
        assertEquals(1, fresh.size(), "the deferred clear applied after the tool turn: " + fresh);
        assertTrue(fresh.getFirst().text().contains("what now?"));
    }

    @Test
    void aLargerContextBudgetKeepsMoreRestoredHistory() {
        RecentConversationSource many = (principal, maxMessages) -> {
            List<Message> messages = new ArrayList<>();
            for (int i = 0; i < 15; i++) {
                messages.add(Message.user("user " + i + " " + "x".repeat(700)));
                messages.add(Message.assistant("reply " + i + " " + "y".repeat(700), List.of()));
            }
            return messages;
        };

        int small = requestMessagesAfterSeed(many, 4_096);
        int large = requestMessagesAfterSeed(many, 131_072);

        assertTrue(small < 30, "a small context budget trims the restored history: " + small);
        assertTrue(large > small, "a larger context budget keeps more history: " + large + " vs " + small);
        assertTrue(large >= 20, "the large-context model keeps most of the seed: " + large);
    }

    private int requestMessagesAfterSeed(RecentConversationSource source, int contextTokens) {
        gateway = new FakeGateway();
        dev.friendai.agent.turn.LlmGateway sized = new dev.friendai.agent.turn.LlmGateway() {
            @Override
            public CompletableFuture<LlmResponse> complete(
                    String system, List<Message> messages, List<ToolSpec> tools) {
                return gateway.complete(system, messages, tools);
            }

            @Override
            public int contextTokens() {
                return contextTokens;
            }

            @Override
            public int maxOutputTokens() {
                return 256;
            }
        };
        brain = newBrain(source, () -> new BrainSettings(8, 30, 0, 0), sized);
        gateway.enqueue(text("ok"));
        brain.post(said(OWNER, "Steve", "hello"));
        return gateway.requests.getFirst().messages().size();
    }

    @Test
    void aRestoredConversationKeepsItsSummaryAndRecentRows() {
        brain = newBrain(
                new RecentConversationSource() {
                    @Override
                    public List<Message> recent(Caller principal, int maxMessages) {
                        return List.of(
                                Message.user("earlier question"), Message.assistant("earlier answer", List.of()));
                    }

                    @Override
                    public String summary(Caller principal, Audience audience) {
                        return "Player: find iron\nCompanion: On it.";
                    }
                },
                () -> new BrainSettings(8, 30, 0, 0),
                gateway);
        gateway.enqueue(text("sure"));
        brain.post(said(OWNER, "Steve", "what now?"));

        List<Message> history = gateway.requests.getFirst().messages();
        assertTrue(ConversationSummary.isSummaryMessage(history.getFirst()), history.toString());
        assertTrue(
                history.getFirst().text().contains("find iron"),
                history.getFirst().text());
        assertTrue(history.stream().anyMatch(m -> m.text().contains("earlier question")), history.toString());
        assertTrue(
                history.stream().anyMatch(m -> m.role() == Role.USER && m.text().contains("what now?")),
                history.toString());
        assertTrue(history.getFirst().toolCalls().isEmpty());
    }

    @Test
    void evictedExchangesRollIntoARedactedContextOnlySummary() {
        AtomicReference<String> stored = new AtomicReference<>("");
        RecentConversationSource source = new RecentConversationSource() {
            @Override
            public List<Message> recent(Caller principal, int maxMessages) {
                return List.of();
            }

            @Override
            public String summary(Caller principal, Audience audience) {
                return stored.get();
            }

            @Override
            public String rememberSummary(Caller principal, Audience audience, String summary) {
                String clean = summary.replace("sk-secret", "***");
                stored.set(clean);
                return clean;
            }
        };
        brain = newBrain(source, () -> new BrainSettings(8, 4, 0, 0), gateway);
        gateway.enqueue(text("first reply sk-secret"));
        brain.post(said(OWNER, "Steve", "first order sk-secret"));
        gateway.enqueue(text("second reply"));
        brain.post(said(OWNER, "Steve", "second order"));
        gateway.enqueue(text("third reply"));
        brain.post(said(OWNER, "Steve", "third order"));

        String summary = stored.get();
        assertFalse(summary.isBlank(), "evicted exchanges produced a summary");
        assertFalse(summary.contains("sk-secret"), summary);
        assertTrue(summary.contains("***"), summary);

        gateway.enqueue(text("fourth reply"));
        brain.post(said(OWNER, "Steve", "fourth order"));
        List<Message> history = gateway.requests.get(3).messages();
        List<Message> summaries =
                history.stream().filter(ConversationSummary::isSummaryMessage).toList();
        assertEquals(1, summaries.size(), history.toString());
        assertTrue(summaries.getFirst().toolCalls().isEmpty());
        assertTrue(
                summaries.getFirst().text().contains("context only"),
                summaries.getFirst().text());
        assertTrue(
                summaries.getFirst().text().contains("first order"),
                summaries.getFirst().text());
    }

    @Test
    void aLiveHistoryCapChangeAppliesToAnExistingBrain() {
        AtomicReference<BrainSettings> settings = new AtomicReference<>(new BrainSettings(8, 4, 0, 0));
        brain = newBrain(RecentConversationSource.NONE, settings::get, gateway);
        for (int i = 0; i < 6; i++) {
            gateway.enqueue(text("reply " + i));
            brain.post(said(OWNER, "Steve", "message " + i));
        }
        int capped = gateway.requests.get(5).messages().size();
        assertTrue(capped <= 4, "the old cap applies: " + capped);

        settings.set(new BrainSettings(8, 12, 0, 0));
        gateway.enqueue(text("after reload"));
        brain.post(said(OWNER, "Steve", "another message"));
        int raised = gateway.requests.get(6).messages().size();
        assertTrue(raised > capped, "the new cap applies without recreating the brain: " + raised + " vs " + capped);
    }

    @Test
    void clearingDuringATurnAppliesWhenTheTurnEnds() {
        brain = newBrain(remembering("mine 3 stone", "On it."));
        CompletableFuture<dev.friendai.agent.llm.model.LlmResponse> pending = gateway.enqueuePending();
        brain.post(said(OWNER, "Steve", "did you finish?"));
        assertTrue(brain.isThinking());

        brain.clearConversationHistory();
        gateway.enqueue(text("fresh start"));
        pending.complete(text("done"));

        brain.post(said(OWNER, "Steve", "what now?"));

        List<Message> history = gateway.requests.get(1).messages();
        assertEquals(1, history.size(), "the deferred clear applied at the turn's end: " + history);
        assertTrue(history.getFirst().text().contains("what now?"));
    }
}
