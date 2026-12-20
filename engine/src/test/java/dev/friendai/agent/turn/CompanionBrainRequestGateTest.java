package dev.friendai.agent.turn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.foundation.limits.RequestGate;
import dev.friendai.testutil.FakeGateway;
import dev.friendai.testutil.FakeToolExecutor;
import dev.friendai.testutil.ManualScheduler;
import dev.friendai.testutil.RecordingSpeaker;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The turn loop asks a shared gate before spending a provider request, and gives the slot back when the turn ends.
 * The bound lives above the gateway, so the planner request a turn makes is covered by the same slot.
 */
class CompanionBrainRequestGateTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private FakeGateway gateway;
    private FakeToolExecutor tools;
    private ManualScheduler scheduler;
    private RequestGate gate;
    private CompanionBrain brain;

    @BeforeEach
    void setUp() {
        gateway = new FakeGateway();
        tools = new FakeToolExecutor().offers("stay", "queue_add", "set_goal", "mine_blocks");
        scheduler = new ManualScheduler();
        gate = new RequestGate();
        brain = newBrain();
    }

    private CompanionBrain newBrain() {
        CompanionBrain created = new CompanionBrain(
                () -> new Persona("Friendai", "friendly", "auto"),
                () -> new BrainSettings(8, 30, 0, 0),
                () -> gateway,
                tools,
                () -> "state",
                new RecordingSpeaker(),
                scheduler,
                AccessResolver.of(OWNER, new HashSet<>()::contains));
        created.setRequestGate(gate);
        return created;
    }

    private static BrainEvent said(String text) {
        return new BrainEvent.PlayerSaid(OWNER, "Steve", text, BrainEvent.Source.CHAT);
    }

    @Test
    void aTurnTakesOneSlotAndGivesItBackWhenItEnds() {
        gateway.enqueue(FakeGateway.text("hello"));

        brain.post(said("hi"));

        assertFalse(brain.isThinking(), "the scripted answer ended the turn");
        assertEquals(0, gate.running(OWNER), "a finished turn holds no request slot");
        assertEquals(0, gate.running(), "the server allowance is back");
    }

    @Test
    void aTurnWaitsForASlotAndStartsNoProviderRequestUntilItHasOne() {
        // Another body of the same owner holds both of the owner's slots; the gate is at its per-owner bound.
        RequestGate.Lease heldA = gate.admit(OWNER);
        RequestGate.Lease heldB = gate.admit(OWNER);
        gateway.enqueue(FakeGateway.text("answer"));

        brain.post(said("hi"));

        assertTrue(brain.hasPendingWork(), "the turn is parked, not dropped");
        assertTrue(gateway.requests.isEmpty(), "no provider request is spent without a slot");

        gate.release(heldA);
        scheduler.advance(CompanionBrain.REQUEST_RETRY_MS);

        assertEquals(1, gateway.requests.size(), "the retry starts the turn once a slot is free");
        assertEquals(1, gate.running(OWNER), "the running turn holds the slot it was given");
        gate.release(heldB);
    }

    @Test
    void oneOwnerRunsAtMostItsShareOfProviderRequestsAtOnce() {
        CompanionBrain first = brain;
        CompanionBrain second = newBrain();
        CompanionBrain third = newBrain();
        CompletableFuture<LlmResponse> firstPending = gateway.enqueuePending();
        CompletableFuture<LlmResponse> secondPending = gateway.enqueuePending();
        gateway.enqueue(FakeGateway.text("third answer"));

        first.post(said("first"));
        second.post(said("second"));
        assertEquals(2, gateway.requests.size(), "the owner may run two requests at once");

        third.post(said("third"));
        assertEquals(2, gateway.requests.size(), "the third body waits: the owner's share is in use");
        assertTrue(gate.waiting(OWNER), "the third body keeps its place");

        firstPending.complete(FakeGateway.text("first answer"));
        scheduler.advance(CompanionBrain.REQUEST_RETRY_MS);

        assertEquals(3, gateway.requests.size(), "the waiting body runs once a slot frees");
        secondPending.complete(FakeGateway.text("second answer"));
        assertEquals(0, gate.running(OWNER), "no finished turn leaks a slot");
    }

    @Test
    void aCancelledTurnHoldsNoSlotAfterwards() {
        CompletableFuture<LlmResponse> pending = gateway.enqueuePending();

        brain.post(said("hi"));
        assertTrue(gateway.requests.size() == 1, "the turn is running");
        assertEquals(1, gate.running(OWNER), "the running turn holds the owner's slot");

        brain.cancel();

        assertEquals(0, gate.running(OWNER), "a cancelled turn gives its slot back");
        assertEquals(0, gate.running(), "the server allowance is back");
        assertEquals(1, gateway.requests.size(), "a cancelled turn asks no further request");
    }

    @Test
    void aCorrectionFreesTheOldTurnsSlotForTheNewTurn() {
        CompletableFuture<LlmResponse> firstPending = gateway.enqueuePending();
        gateway.enqueue(FakeGateway.text("corrected answer"));

        brain.post(said("walk to the oak and cut it"));
        assertEquals(1, gateway.requests.size(), "the first turn started");
        assertEquals(1, gate.running(OWNER), "the first turn holds the owner's only free slot");

        // A second correction arrives while the first request is still in flight. The abort releases the slot, so the
        // corrected turn can ask at once without waiting for a retry.
        brain.post(said("wait, leave the oak alone"));

        firstPending.complete(FakeGateway.text("stale answer"));
        assertEquals(2, gateway.requests.size(), "the corrected turn asked the provider");
        assertEquals(0, gate.running(OWNER), "no slot leaked across the correction");
    }

    /**
     * A turn that was parked behind the gate and is then cancelled must not keep its owner's place in the waiting
     * line. The gate serves the head of the line first and turns everyone behind it away, so an abandoned place at
     * the head blocks every other owner forever — the failure that made several unrelated turns report "requests so
     * far: 0" in a shared GameTest world.
     */
    @Test
    void aCancelledTurnLeavesTheWaitingLineForOtherOwners() {
        UUID a = UUID.fromString("00000000-0000-0000-0000-000000000002");
        UUID b = UUID.fromString("00000000-0000-0000-0000-000000000003");
        UUID c = UUID.fromString("00000000-0000-0000-0000-000000000004");
        UUID d = UUID.fromString("00000000-0000-0000-0000-000000000005");
        List<RequestGate.Lease> held = new java.util.ArrayList<>();
        for (UUID owner : List.of(a, b, c, d)) {
            held.add(gate.admit(owner));
            held.add(gate.admit(owner));
        }
        assertEquals(RequestGate.MAX_TOTAL, gate.running(), "the server allowance is full");

        brain.post(said("hi"));
        assertTrue(gate.waiting(OWNER), "this owner was turned away at the server bound");
        brain.cancel();
        assertFalse(gate.waiting(OWNER), "a cancelled turn leaves the waiting line behind it");

        gate.release(held.removeFirst());
        assertNotNull(gate.admit(a), "an owner behind the cancelled place is served once a slot frees");
        for (RequestGate.Lease lease : held) gate.release(lease);
    }

    /** One brain of the fixture under another principal, wired to the same server gate. */
    private CompanionBrain brainOf(UUID owner) {
        CompanionBrain created = new CompanionBrain(
                () -> new Persona("Friendai", "friendly", "auto"),
                () -> new BrainSettings(8, 30, 0, 0),
                () -> gateway,
                new FakeToolExecutor().offers("stay", "queue_add", "set_goal", "mine_blocks"),
                () -> "state",
                new RecordingSpeaker(),
                scheduler,
                AccessResolver.of(owner, new HashSet<>()::contains));
        created.setRequestGate(gate);
        return created;
    }

    @Test
    void anOwnerLineIsAdmittedBeforeAFreeTimeShift() {
        UUID other = UUID.fromString("00000000-0000-0000-0000-000000000006");
        CompanionBrain otherBrain = brainOf(other);
        CompanionBrain shiftBrain = brainOf(OWNER);
        // Fill the server allowance so both waits start in a known order.
        List<RequestGate.Lease> held = new java.util.ArrayList<>();
        for (UUID owner : List.of(
                UUID.fromString("00000000-0000-0000-0000-000000000007"),
                UUID.fromString("00000000-0000-0000-0000-000000000008"),
                UUID.fromString("00000000-0000-0000-0000-000000000009"),
                UUID.fromString("00000000-0000-0000-0000-00000000000a"))) {
            held.add(gate.admit(owner));
            held.add(gate.admit(owner));
        }
        assertEquals(RequestGate.MAX_TOTAL, gate.running());

        shiftBrain.post(new BrainEvent.FreeTimeShift(List.of(), "", List.of(), List.of(), ""));
        otherBrain.post(said("hello"));

        assertEquals(RequestGate.Priority.BACKGROUND, gate.waitingAs(OWNER), "a free-time shift is optional work");
        assertEquals(RequestGate.Priority.INTERACTIVE, gate.waitingAs(other), "a player line is not");
        for (RequestGate.Lease lease : held) gate.release(lease);
    }

    @Test
    void anUnboundedGateLeavesTheTurnLoopUnchanged() {
        CompanionBrain standalone = new CompanionBrain(
                () -> new Persona("Friendai", "friendly", "auto"),
                () -> new BrainSettings(8, 30, 0, 0),
                () -> gateway,
                new FakeToolExecutor(),
                () -> "state",
                new RecordingSpeaker(),
                scheduler,
                AccessResolver.of(OWNER, new HashSet<>()::contains));
        gateway.enqueue(FakeGateway.text("hello"));

        standalone.post(said("hi"));

        assertEquals(1, gateway.requests.size(), "a brain with no server gate spends its request");
        assertEquals(0, standalone.requestGate().running(), "the default gate holds nothing after the turn");
    }
}
