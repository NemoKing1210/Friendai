package dev.friendai.agent.turn;

import static dev.friendai.testutil.FakeGateway.text;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.llm.model.Message;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.foundation.conversation.Audience;
import dev.friendai.testutil.FakeGateway;
import dev.friendai.testutil.FakeToolExecutor;
import dev.friendai.testutil.ManualScheduler;
import dev.friendai.testutil.RecordingSpeaker;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A private voice line and a later public typed line of the same player never share a turn or a conversation: the
 * public request cannot repeat, or reason from, text that was meant for the speaker alone.
 */
class CompanionBrainPrivacyTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID GUEST = UUID.fromString("00000000-0000-0000-0000-000000000002");

    private FakeGateway gateway;
    private RecordingSpeaker speaker;
    private CompanionBrain brain;

    @BeforeEach
    void setUp() {
        gateway = new FakeGateway();
        speaker = new RecordingSpeaker();
        brain = new CompanionBrain(
                () -> new Persona("Friendai", "friendly", "auto"),
                () -> new BrainSettings(8, 30, 0, 0),
                () -> gateway,
                new FakeToolExecutor(),
                () -> "state",
                speaker,
                new ManualScheduler(),
                AccessResolver.of(OWNER, new HashSet<UUID>()::contains));
    }

    private static BrainEvent said(String text, Audience audience) {
        return new BrainEvent.PlayerSaid(OWNER, "Steve", text, BrainEvent.Source.CHAT, audience, Optional.empty());
    }

    private static BrainEvent guestReady() {
        return new BrainEvent.PlayerSaid(
                GUEST, "Bob", "ready", BrainEvent.Source.CHAT, Audience.PUBLIC, Optional.empty());
    }

    @Test
    void aPrivateLineAndAPublicLineStartSeparateTurns() {
        // A guest turn is held in flight, so the private and the public owner line are both queued when it ends:
        // the same situation as a voice line followed by typed chat before the companion answers.
        CompletableFuture<dev.friendai.agent.llm.model.LlmResponse> pending = gateway.enqueuePending();
        gateway.enqueue(text("Understood, quietly."));
        gateway.enqueue(text("Hello, everyone."));
        brain.post(guestReady());
        brain.post(said("meet me at the vault", Audience.PRIVATE));
        brain.post(said("good morning", Audience.PUBLIC));
        pending.complete(text("Noted."));

        assertEquals(3, gateway.requests.size(), "a private and a public line were merged into one turn");
        String privateRequest = gateway.requests.get(1).messages().toString();
        String publicRequest = gateway.requests.get(2).messages().toString();
        assertTrue(privateRequest.contains("meet me at the vault"), privateRequest);
        assertFalse(privateRequest.contains("good morning"), "the public line waited for its own turn");
        assertFalse(publicRequest.contains("meet me at the vault"), "a public request repeated a whisper");
        assertFalse(publicRequest.contains("Understood, quietly."), "a public request repeated a private reply");
        assertEquals(
                List.of(Audience.PRIVATE, Audience.PUBLIC),
                speaker.audiences.subList(1, 3),
                "each answer went to the audience of its own turn");
    }

    @Test
    void anAudienceChangeSplitsTheOrderedStreamInsteadOfReorderingIt() {
        CompletableFuture<dev.friendai.agent.llm.model.LlmResponse> pending = gateway.enqueuePending();
        gateway.enqueue(text("A done."));
        gateway.enqueue(text("B done."));
        gateway.enqueue(text("C done."));
        brain.post(guestReady());
        brain.post(said("A: build the wall", Audience.PUBLIC));
        brain.post(said("B: no, use sandstone", Audience.PRIVATE));
        brain.post(said("C: start now", Audience.PUBLIC));
        pending.complete(text("Noted."));

        assertEquals(4, gateway.requests.size(), "each audience change starts its own turn");
        assertTrue(
                newestPlayerLine(gateway.requests.get(1)).contains("A: build the wall"), "the first command ran first");
        assertTrue(
                newestPlayerLine(gateway.requests.get(2)).contains("B: no, use sandstone"),
                "the correction ran after the command it corrects, not before it: "
                        + newestPlayerLine(gateway.requests.get(2)));
        assertTrue(newestPlayerLine(gateway.requests.get(3)).contains("C: start now"), "the newest line ran last");
        assertEquals(
                List.of(Audience.PUBLIC, Audience.PRIVATE, Audience.PUBLIC),
                speaker.audiences.subList(1, 4),
                "each reply kept the audience of its own line");
        assertEquals(
                List.of("A done.", "B done.", "C done."),
                speaker.said.subList(1, 4),
                "the replies follow the order the owner gave them");
    }

    /** The newest player line of one request, without the conversation history behind it. */
    private static String newestPlayerLine(FakeGateway.Request request) {
        return request.messages().stream()
                .filter(message -> message.role() == dev.friendai.agent.llm.model.Role.USER)
                .reduce((first, second) -> second)
                .map(Message::text)
                .orElseThrow(() -> new AssertionError("no player line in " + request.messages()));
    }

    @Test
    void theSeedOfAPublicConversationNeverHoldsAPrivateLine() {
        List<List<Message>> asked = new ArrayList<>();
        brain.setRecentConversationSource(new RecentConversationSource() {
            @Override
            public List<Message> recent(Caller principal, int maxMessages) {
                return recent(principal, maxMessages, Audience.PUBLIC);
            }

            @Override
            public List<Message> recent(Caller principal, int maxMessages, Audience audience) {
                asked.add(List.of(Message.user("seed asked for " + audience)));
                return List.of(Message.user("hello from before"));
            }
        });
        gateway.enqueue(text("first"));
        gateway.enqueue(text("second"));

        brain.post(said("quietly", Audience.PRIVATE));
        brain.post(said("hello", Audience.PUBLIC));

        assertEquals(
                AccessLevel.OWNER,
                AccessResolver.of(OWNER, new HashSet<UUID>()::contains).accessOf(OWNER));
        assertEquals(2, asked.size(), "each conversation is seeded once");
        assertEquals("seed asked for PRIVATE", asked.get(0).getFirst().text());
        assertEquals("seed asked for PUBLIC", asked.get(1).getFirst().text());
        List<Message> publicHistory = gateway.requests.get(1).messages();
        assertEquals("hello from before", publicHistory.getFirst().text());
        assertFalse(
                publicHistory.stream().anyMatch(message -> message.text().contains("quietly")),
                "the public conversation re-read a private line: " + publicHistory);
    }
}
