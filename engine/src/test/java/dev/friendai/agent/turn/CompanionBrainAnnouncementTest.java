package dev.friendai.agent.turn;

import static dev.friendai.testutil.FakeGateway.call;
import static dev.friendai.testutil.FakeGateway.calls;
import static dev.friendai.testutil.FakeGateway.text;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.Role;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.route.PlannerMode;
import dev.friendai.foundation.companion.TurnPhase;
import dev.friendai.testutil.FakeGateway;
import dev.friendai.testutil.FakeToolExecutor;
import dev.friendai.testutil.ManualScheduler;
import dev.friendai.testutil.RecordingSpeaker;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Announcement-before-activation ordering: the reply line goes out before admitted work may start. */
class CompanionBrainAnnouncementTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private FakeGateway gateway;
    private FakeToolExecutor tools;
    private RecordingSpeaker speaker;
    private ManualScheduler scheduler;
    private CompanionBrain brain;

    @BeforeEach
    void setUp() {
        gateway = new FakeGateway();
        tools = new FakeToolExecutor();
        speaker = new RecordingSpeaker();
        scheduler = new ManualScheduler();
        brain = new CompanionBrain(
                () -> new Persona("Friendai", "friendly", "auto"),
                () -> new BrainSettings(8, 30, 0, 0),
                () -> gateway,
                tools,
                () -> "state",
                speaker,
                scheduler,
                AccessResolver.of(OWNER, ignored -> false));
        tools.available.clear();
        tools.available.addAll(List.of(spec("assign_task"), spec("queue_add"), spec("stay")));
        brain.setAgentSettings(
                () -> new AgentSettings(false, AgentSettings.Autonomy.ASSISTIVE, 3, 30, 0, 20, PlannerMode.AUTO));
    }

    @Test
    void oneResponseHandsOutOneTeammatePerStepAndKeepsOrderedResults() {
        boolean[] heldAtSay = {false};
        speaker.afterSay = () -> heldAtSay[0] = tools.announcementOpen;
        gateway.enqueue(calls(
                "I'll hand one part to Ada and one to Bo.", call("a1", "assign_task"), call("a2", "assign_task")));
        gateway.enqueue(calls("Ada is on the logs.", call("a3", "assign_task")));
        gateway.enqueue(text("[silent]"));

        brain.post(said("split the gathering"));

        assertEquals(List.of("assign_task", "assign_task"), tools.executed, "two calls over two steps, not three");
        FakeGateway.Request afterFirst = gateway.requests.get(1);
        List<Message> results = afterFirst.messages().stream()
                .filter(message -> message.role() == Role.TOOL)
                .filter(message -> "a1".equals(message.toolCallId()) || "a2".equals(message.toolCallId()))
                .toList();
        assertEquals(
                List.of("a1", "a2"), results.stream().map(Message::toolCallId).toList(), "ordered results");
        assertEquals("ok assign_task", results.get(0).text());
        assertTrue(
                results.get(1).text().contains("One teammate is handed a part per step"),
                "the second teammate waits for the next model step: "
                        + results.get(1).text());
        FakeGateway.Request afterSecond = gateway.requests.get(2);
        assertTrue(
                afterSecond.messages().stream()
                        .anyMatch(message ->
                                "a3".equals(message.toolCallId()) && "ok assign_task".equals(message.text())),
                "the next step hands out the second teammate");
        assertEquals(List.of("Ada is on the logs."), speaker.said, "the withheld first prose never spoke");
        assertTrue(heldAtSay[0], "the announcement hold was still open when the reply line was delivered");
        assertFalse(tools.announcementOpen, "the line delivery released the held activation");
        assertFalse(brain.isThinking());
    }

    @Test
    void aSpokenQueueAddHoldsActivationUntilTheReplyLineIsDelivered() {
        boolean[] heldAtSay = {false};
        speaker.afterSay = () -> heldAtSay[0] = tools.announcementOpen;
        gateway.enqueue(calls("Queued the mining.", call("q1", "queue_add")));

        brain.post(said("mine three logs"));

        assertEquals(List.of("Queued the mining."), speaker.said);
        assertTrue(tools.announcementBegins > 0, "the announcing response opened the hold");
        assertTrue(heldAtSay[0], "the hold was open while the reply line was delivered");
        assertFalse(tools.announcementOpen, "the hold closes once the line went out");
        assertFalse(brain.isThinking());
    }

    @Test
    void aTextlessQueueAddKeepsTheHoldOpenForTheAcknowledgementStep() {
        boolean[] heldAtSay = {false};
        speaker.afterSay = () -> heldAtSay[0] = tools.announcementOpen;
        gateway.enqueue(calls("", call("q1", "queue_add")));
        gateway.enqueue(text("Working on the logs."));

        brain.post(said("mine three logs"));

        assertEquals(List.of("Working on the logs."), speaker.said);
        assertEquals(2, gateway.requests.size(), "the words-only acknowledgement step ran");
        assertTrue(heldAtSay[0], "the plan's activation waited for the acknowledgement line");
        assertFalse(tools.announcementOpen, "the acknowledgement line released it");
    }

    @Test
    void cancelReleasesAnAnnouncementHoldWaitingForTheNextStep() {
        gateway.enqueue(calls("", call("q1", "queue_add")));
        CompletableFuture<LlmResponse> pending = gateway.enqueuePending();

        brain.post(said("mine three logs"));
        assertEquals(TurnPhase.WAITING_REPLY, brainPhase());
        assertTrue(tools.announcementOpen, "the hold stays open across the acknowledgement step");

        brain.cancel();

        assertTrue(pending.isCancelled(), "the in-flight step was cancelled");
        assertEquals(1, tools.announcementCancels, "cancel drops the held activation instead of starting it");
        assertFalse(tools.announcementOpen, "cancel releases the announcement hold");
    }

    @Test
    void anOwnerCorrectionCancelsTheHeldActivationInsteadOfReleasingIt() {
        gateway.enqueue(calls("", call("q1", "queue_add")));
        gateway.enqueuePending();

        brain.post(said("mine three logs"));
        assertTrue(tools.announcementOpen, "the plan waits for its acknowledgement line");
        brain.post(said("No, stay here instead"));

        assertEquals(1, tools.announcementCancels, "the replaced order never starts its held plan");
        assertEquals(0, tools.announcementEnds, "a correction does not release the old announcement");
        assertFalse(tools.announcementOpen);
    }

    @Test
    void aTurnThatEndsSilentlyReleasesTheHold() {
        gateway.enqueue(calls("", call("a1", "assign_task")));
        gateway.enqueue(text("[silent]"));

        brain.post(said("split the work"));

        assertFalse(tools.announcementOpen, "a silent turn end closes the hold");
        assertTrue(tools.announcementEnds > 0);
    }

    private TurnPhase brainPhase() {
        return brain.turnPhase();
    }

    private static BrainEvent said(String text) {
        return new BrainEvent.PlayerSaid(OWNER, "Steve", text, BrainEvent.Source.CHAT);
    }

    private static ToolSpec spec(String name) {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        schema.add("properties", new JsonObject());
        return new ToolSpec(name, "d", schema);
    }
}
