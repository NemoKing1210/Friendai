package dev.friendai.agent.turn;

import static dev.friendai.testutil.FakeGateway.call;
import static dev.friendai.testutil.FakeGateway.calls;
import static dev.friendai.testutil.FakeGateway.text;
import static dev.friendai.testutil.FakeGateway.truncated;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import dev.friendai.agent.goal.RiskClass;
import dev.friendai.agent.llm.model.LlmErrorKind;
import dev.friendai.agent.llm.model.LlmException;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.Role;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.plan.PlanFailure;
import dev.friendai.agent.plan.PlannerException;
import dev.friendai.execution.TaskWorkResult;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.foundation.conversation.Audience;
import dev.friendai.testutil.FakeGateway;
import dev.friendai.testutil.FakeToolExecutor;
import dev.friendai.testutil.ManualScheduler;
import dev.friendai.testutil.RecordingSpeaker;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CompanionBrainTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID GUEST = UUID.fromString("00000000-0000-0000-0000-000000000002");

    private FakeGateway gateway;
    private FakeToolExecutor tools;
    private RecordingSpeaker speaker;
    private ManualScheduler scheduler;
    private int maxSteps;
    private long cooldown;
    private long guestCooldown;
    private String perceptionText;
    private Supplier<LlmGateway> gatewaySupplier;
    private final Set<UUID> trusted = new HashSet<>();
    private CompanionBrain brain;

    @BeforeEach
    void setUp() {
        gateway = new FakeGateway();
        tools = new FakeToolExecutor();
        speaker = new RecordingSpeaker();
        scheduler = new ManualScheduler();
        maxSteps = 8;
        cooldown = 0;
        guestCooldown = 0;
        perceptionText = "state-1";
        gatewaySupplier = () -> gateway;
        brain = new CompanionBrain(
                () -> new Persona("Friendai", "friendly", "auto"),
                () -> new BrainSettings(maxSteps, 30, cooldown, guestCooldown),
                () -> gatewaySupplier.get(),
                tools,
                () -> perceptionText,
                speaker,
                scheduler,
                AccessResolver.of(OWNER, trusted::contains));
    }

    @Test
    void systemPromptCarriesTheMissionForTheOwner() {
        brain.setGoalSource(caller -> new dev.friendai.agent.goal.GoalView(
                "gather 12 logs", List.of("12 logs"), "plan 4 running", "", RiskClass.CAREFUL));
        gateway.enqueue(text("ok"));
        brain.post(said("hi"));
        String system = gateway.requests.get(0).system();
        assertTrue(system.contains("Mission:"), system);
        assertTrue(system.contains("gather 12 logs"), system);
    }

    @Test
    void queuedCooldownCountsAsPendingWork() {
        cooldown = 100;
        CompletableFuture<LlmResponse> first = gateway.enqueuePending();
        gateway.enqueue(text("second"));

        brain.post(said("hi"));
        brain.post(said("another turn"));
        first.complete(text("ok"));

        assertFalse(brain.isThinking());
        assertTrue(brain.hasPendingWork());
        scheduler.advance(100);
        assertFalse(brain.hasPendingWork());
    }

    @Test
    void cancelledTaskIsLoggedWithoutCallingTheModel() {
        List<String> dropped = new ArrayList<>();
        brain.setObserver(new BrainObserver() {
            @Override
            public void onEventDropped(BrainEvent event, String reason) {
                dropped.add(reason);
            }
        });

        brain.post(new BrainEvent.TaskCancelled(7, "mine_blocks", "owner stopped it"));

        assertTrue(gateway.requests.isEmpty());
        assertFalse(brain.hasPendingWork());
        assertEquals(List.of("cancellation retained in task history"), dropped);
    }

    @Test
    void repeatedAuthorityBlockerIsLoggedAndAskedAgainAfterCooldown() {
        List<String> dropped = new ArrayList<>();
        brain.setObserver(new BrainObserver() {
            @Override
            public void onEventDropped(BrainEvent event, String reason) {
                dropped.add(reason);
            }
        });
        BrainEvent.PlanBlocked blocker = new BrainEvent.PlanBlocked(8, "shelter", 2, "build", "missing materials", 3);
        gateway.enqueue(text("I need your decision."));
        gateway.enqueue(text("I'll answer your question."));
        gateway.enqueue(text("A new blocker needs attention."));
        gateway.enqueue(text("I still need your decision."));

        brain.post(blocker);
        scheduler.advance(1_000);
        brain.post(new BrainEvent.PlanBlocked(9, "another plan", 4, " BUILD ", " MISSING  MATERIALS ", 1));

        assertEquals(1, gateway.requests.size());
        assertEquals(List.of("authority blocker is still pending; question cooldown"), dropped);

        brain.post(said("Please help me with this."));
        assertEquals(2, gateway.requests.size(), "an owed player reply bypasses the blocker cooldown");

        brain.post(new BrainEvent.PlanBlocked(9, "another plan", 4, "build", "protection denied", 1));
        assertEquals(3, gateway.requests.size(), "a new hard blocker is not hidden by the previous cooldown");

        scheduler.advance(CompanionSpeechPolicy.AUTHORITY_QUESTION_COOLDOWN_MILLIS - 1_000);
        brain.post(new BrainEvent.PlanBlocked(10, "shelter", 5, "build", "missing materials", 2));

        assertEquals(4, gateway.requests.size());
        assertEquals(
                4, speaker.said.size(), "the repeat is quiet while new blockers and the player reply remain audible");
    }

    @Test
    void systemPromptCarriesKnownPlaces() {
        brain.setPlaceSource(caller -> "Known places: home at 1 2 3");
        gateway.enqueue(text("ok"));
        brain.post(said("hi"));
        String system = gateway.requests.get(0).system();
        assertTrue(system.contains("home at 1 2 3"), system);
    }

    private static ToolSpec spec(String name) {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "object");
        schema.add("properties", new JsonObject());
        return new ToolSpec(name, "d", schema);
    }

    private static dev.friendai.agent.llm.model.ToolCall requestTools(String id, String group) {
        JsonObject args = new JsonObject();
        args.addProperty("group", group);
        return new dev.friendai.agent.llm.model.ToolCall(id, "request_tools", args, args.toString(), null);
    }

    private static dev.friendai.agent.llm.model.ToolCall requestPlan(String id, boolean showOnly) {
        JsonObject args = new JsonObject();
        if (showOnly) args.addProperty("show_only", true);
        return new dev.friendai.agent.llm.model.ToolCall(id, "request_plan", args, args.toString(), null);
    }

    private static List<String> toolNames(FakeGateway.Request request) {
        return request.tools().stream().map(ToolSpec::name).toList();
    }

    private void routedToolbox(boolean routing) {
        tools.available.clear();
        tools.available.addAll(
                List.of(spec("stop"), spec("stay"), spec("mine_blocks"), spec("request_tools"), spec("request_plan")));
        brain.setAgentSettings(() -> new AgentSettings(
                routing, AgentSettings.Initiative.ASSISTIVE, 3, 30, 0, 20, dev.friendai.agent.route.PlannerMode.AUTO));
    }

    @Test
    void theRequestNamesThePrefixAProviderMayCache() {
        gateway.enqueue(text("Right here."));
        brain.post(said("where are you?"));
        FakeGateway.Request request = gateway.requests.get(0);
        assertTrue(request.cacheableChars() > 0, "the brain sent no cacheable prefix");
        assertTrue(request.system().startsWith("You are Friendai"), request.system());
        assertTrue(
                request.system().substring(0, request.cacheableChars()).contains("Rules:"),
                "the cacheable prefix does not reach the rules");
        assertFalse(
                request.system().substring(0, request.cacheableChars()).contains(perceptionText),
                "the perception must not sit inside the cacheable prefix");
    }

    @Test
    void routingOffSendsEveryToolSpec() {
        routedToolbox(false);
        gateway.enqueue(text("Right here."));
        brain.post(said("where are you?"));
        assertEquals(
                List.of("stop", "stay", "mine_blocks", "request_tools", "request_plan"),
                toolNames(gateway.requests.get(0)));
    }

    @Test
    void playerTurnHidesActionGroups() {
        routedToolbox(true);
        gateway.enqueue(text("Right here."));
        brain.post(said("where are you?"));
        List<String> sent = toolNames(gateway.requests.get(0));
        assertFalse(sent.contains("mine_blocks"), sent.toString());
        assertTrue(sent.contains("stop") && sent.contains("request_tools"), sent.toString());
    }

    @Test
    void aPlayerTurnStartsWithTheBoundedFloorPlusTheFamiliesItsWordsName() {
        routedToolbox(true);
        gateway.enqueue(text("On it."));
        brain.post(said("mine some stone"));
        List<String> sent = toolNames(gateway.requests.get(0));
        assertTrue(sent.contains("stay"), "movement is in the player floor: " + sent);
        // Item 576: a clear mining order names gathering, so the family is offered from the first request instead of
        // costing a request_tools round trip when the catalog has room for it; the floor and the unlock tools are still
        // present either way. This fixture's catalog is the small defaults one, whose floor already fills the ceiling.
        assertTrue(sent.contains("request_tools") && sent.contains("request_plan"), sent.toString());
    }

    @Test
    void requestToolsAddsTheGroupOnTheNextStep() {
        routedToolbox(true);
        gateway.enqueue(calls("", requestTools("r1", "gathering")));
        gateway.enqueue(text("Unlocked."));
        brain.post(said("where are you?"));
        assertFalse(toolNames(gateway.requests.get(0)).contains("mine_blocks"));
        assertTrue(toolNames(gateway.requests.get(1)).contains("mine_blocks"));
        assertFalse(tools.executed.contains("request_tools"), "the brain answers request_tools itself");
        Message result = gateway.requests.get(1).messages().stream()
                .filter(m -> m.role() == Role.TOOL)
                .findFirst()
                .orElseThrow();
        assertTrue(result.text().contains("tools unlocked: gathering"), result.text());
        assertTrue(result.text().contains("mine_blocks"), result.text());
    }

    @Test
    void malformedArgumentsToRequestToolsBecomeAnErrorResult() {
        routedToolbox(true);
        gateway.enqueue(
                calls("", new dev.friendai.agent.llm.model.ToolCall("r1", "request_tools", null, "{bad", null)));
        gateway.enqueue(text("I could not unlock it."));
        brain.post(said("where are you?"));

        Message result = gateway.requests.get(1).messages().stream()
                .filter(m -> m.role() == Role.TOOL && "r1".equals(m.toolCallId()))
                .findFirst()
                .orElseThrow();
        assertTrue(result.text().contains("not valid JSON"), result.text());
        assertFalse(result.text().contains("Tool groups:"), result.text());
    }

    @Test
    void malformedArgumentsToRequestPlanBecomeAnErrorResult() {
        routedToolbox(true);
        gateway.enqueue(
                calls("", new dev.friendai.agent.llm.model.ToolCall("p1", "request_plan", null, "[broken", null)));
        gateway.enqueue(text("I did not start a plan."));
        brain.post(said("make a plan for logs"));

        Message result = gateway.requests.get(1).messages().stream()
                .filter(m -> m.role() == Role.TOOL && "p1".equals(m.toolCallId()))
                .findFirst()
                .orElseThrow();
        assertTrue(result.text().contains("not valid JSON"), result.text());
        assertFalse(result.text().contains("Steps are being prepared"), result.text());
    }

    @Test
    void unlockedGroupsDoNotLeakIntoTheNextTurn() {
        routedToolbox(true);
        gateway.enqueue(calls("", requestTools("r1", "gathering")));
        gateway.enqueue(text("Unlocked."));
        gateway.enqueue(text("Still here."));
        brain.post(said("where are you?"));
        brain.post(said("where are you now?"));
        assertFalse(toolNames(gateway.requests.get(2)).contains("mine_blocks"));
    }

    @Test
    void unknownGroupReturnsAnErrorListingGroups() {
        routedToolbox(true);
        gateway.enqueue(calls("", requestTools("r1", "teleportation")));
        gateway.enqueue(text("Hm."));
        brain.post(said("where are you?"));
        Message result = gateway.requests.get(1).messages().stream()
                .filter(m -> m.role() == Role.TOOL)
                .findFirst()
                .orElseThrow();
        assertTrue(result.text().contains("Unknown tool group"), result.text());
        assertTrue(result.text().contains("gathering"), result.text());
        assertFalse(toolNames(gateway.requests.get(1)).contains("mine_blocks"));
    }

    /** The ordered tool results a request carried, newest request last. */
    private static List<Message> toolResults(FakeGateway.Request request) {
        return request.messages().stream().filter(m -> m.role() == Role.TOOL).toList();
    }

    /** The one tool result a request carried for this provider call id. */
    private static Message toolResult(FakeGateway.Request request, String id) {
        return toolResults(request).stream()
                .filter(m -> id.equals(m.toolCallId()))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void aHiddenToolCallIsRefusedWithoutEffect() {
        routedToolbox(true);
        gateway.enqueue(calls("", call("m1", "mine_blocks")));
        gateway.enqueue(text("I did not mine anything."));

        brain.post(said("where are you?"));

        assertFalse(toolNames(gateway.requests.get(0)).contains("mine_blocks"), "the chat turn starts without it");
        assertTrue(tools.executed.isEmpty(), "a call the request never offered must not run: " + tools.executed);
        Message refused = toolResults(gateway.requests.get(1)).getFirst();
        assertEquals("m1", refused.toolCallId(), "the refusal keeps the provider's id");
        assertTrue(refused.text().contains("not offered"), refused.text());
        assertTrue(refused.text().contains("request_tools"), "the model is told how to unlock it: " + refused.text());
        assertFalse(
                toolNames(gateway.requests.get(1)).contains("mine_blocks"),
                "a guessed call does not reveal its own schema");
    }

    @Test
    void aHiddenToolRefusalNamesRequestToolsOnlyWhenItIsOffered() {
        tools.available.clear();
        tools.available.addAll(List.of(spec("stop"), spec("mine_blocks")));
        brain.setAgentSettings(() -> new AgentSettings(
                true, AgentSettings.Initiative.ASSISTIVE, 3, 30, 0, 20, dev.friendai.agent.route.PlannerMode.AUTO));
        gateway.enqueue(calls("", call("m1", "mine_blocks")));
        gateway.enqueue(text("I did not mine anything."));

        brain.post(said("where are you?"));

        assertTrue(toolNames(gateway.requests.get(0)).contains("stop"), "the request stays valid");
        assertFalse(toolNames(gateway.requests.get(0)).contains("request_tools"), "request_tools was not offered");
        Message refused = toolResults(gateway.requests.get(1)).getFirst();
        assertTrue(refused.text().contains("not offered"), refused.text());
        assertFalse(
                refused.text().contains("request_tools"),
                "a refusal must not suggest a tool the request did not offer: " + refused.text());
    }

    @Test
    void aTeachingOnlyToolIsRefusedOutsideATeachingTurn() {
        routedToolbox(true);
        tools.available.add(spec("manage_skill"));
        gateway.enqueue(calls("", call("s1", "manage_skill")));
        gateway.enqueue(text("Nothing was saved."));

        brain.post(said("mine some stone"));

        assertFalse(toolNames(gateway.requests.get(0)).contains("manage_skill"), "no teaching context, no schema");
        assertTrue(tools.executed.isEmpty(), tools.executed.toString());
        Message refused = toolResults(gateway.requests.get(1)).getFirst();
        assertTrue(refused.text().contains("not offered"), refused.text());
        assertFalse(
                refused.text().contains("request_tools"),
                "a teaching turn is not unlocked by a group: " + refused.text());
    }

    @Test
    void aHugeToolResultIsBoundedInTheHistoryButWholeForTheObserver() {
        String huge = "HEAD" + "z".repeat(20_000) + "TAIL";
        tools.results
                .computeIfAbsent("stay", name -> new java.util.ArrayDeque<>())
                .add(dev.friendai.execution.tool.ToolResult.ok(huge));
        List<String> observed = new ArrayList<>();
        brain.setObserver(new BrainObserver() {
            @Override
            public void onToolResult(
                    dev.friendai.agent.llm.model.ToolCall call, dev.friendai.execution.tool.ToolResult result) {
                observed.add(result.content());
            }
        });
        gateway.enqueue(calls("", call("s1", "stay")));
        gateway.enqueue(text("Waiting."));

        brain.post(said("wait here"));

        String history = toolResults(gateway.requests.get(1)).getFirst().text();
        assertTrue(history.length() < ToolResultText.MAX_CHARS + 120, "history carried " + history.length());
        assertTrue(history.contains("characters omitted"), history);
        assertEquals(huge, observed.get(0), "the observer must see the whole result");
    }

    @Test
    void aMixedBatchKeepsOrderAndIdsAndRunsOnlyTheOfferedCalls() {
        routedToolbox(true);
        gateway.enqueue(calls("", call("a", "mine_blocks"), call("b", "stop"), call("c", "mine_blocks")));
        gateway.enqueue(text("Standing by."));

        brain.post(said("where are you?"));

        assertEquals(List.of("stop"), tools.executed, "only the offered call runs");
        List<Message> results = toolResults(gateway.requests.get(1));
        assertEquals(
                List.of("a", "b", "c"),
                results.stream().map(Message::toolCallId).toList());
        assertTrue(results.get(0).text().contains("not offered"), results.get(0).text());
        assertEquals("ok stop", results.get(1).text());
        assertTrue(results.get(2).text().contains("not offered"), results.get(2).text());
    }

    @Test
    void aRepeatedProviderIdRunsBothCallsOnceWithDistinctIds() {
        routedToolbox(false);
        gateway.enqueue(calls("", call("dup", "mine_blocks"), call("dup", "mine_blocks")));
        gateway.enqueue(text("Mined twice."));

        brain.post(said("gather some stone"));

        assertEquals(List.of("mine_blocks", "mine_blocks"), tools.executed, "both calls run, exactly once each");
        FakeGateway.Request next = gateway.requests.get(1);
        Message assistant = next.messages().stream()
                .filter(m -> m.role() == Role.ASSISTANT && !m.toolCalls().isEmpty())
                .findFirst()
                .orElseThrow();
        List<String> envelope = assistant.toolCalls().stream().map(c -> c.id()).toList();
        assertEquals(2, envelope.size(), "the envelope keeps both calls");
        assertTrue(envelope.get(0).startsWith("dup"), "the first call keeps the provider id: " + envelope);
        assertEquals(envelope.get(0) + "#2", envelope.get(1), "the repeat gets a unique id: " + envelope);
        assertEquals(
                envelope,
                toolResults(next).stream().map(Message::toolCallId).toList(),
                "one ordered result per distinct call");
    }

    @Test
    void aCallWithoutACorrelationIdNeverRuns() {
        routedToolbox(false);
        gateway.enqueue(calls("", call(null, "mine_blocks"), call(" ", "mine_blocks")));
        gateway.enqueue(text("I could not start that work."));

        brain.post(said("gather some stone"));

        assertEquals(List.of(), tools.executed, "an uncorrelated call cannot touch the world");
        List<Message> results = toolResults(gateway.requests.get(1));
        assertEquals(2, results.size(), "each call keeps its ordered refusal: " + results);
        assertTrue(results.get(0).text().contains("had no id"), results.get(0).text());
        assertTrue(results.get(1).text().contains("had no id"), results.get(1).text());
    }

    @Test
    void routingOffRunsEveryCallBecauseEverySchemaWasOffered() {
        routedToolbox(false);
        gateway.enqueue(calls("", call("m1", "mine_blocks")));
        gateway.enqueue(text("Done."));

        brain.post(said("where are you?"));

        assertEquals(List.of("mine_blocks"), tools.executed);
        assertEquals("ok mine_blocks", toolResult(gateway.requests.get(1), "m1").text());
    }

    @Test
    void requestToolsMakesTheNextCallEligible() {
        routedToolbox(true);
        gateway.enqueue(calls("", requestTools("r1", "gathering")));
        gateway.enqueue(calls("", call("m1", "mine_blocks")));
        gateway.enqueue(text("Mined."));

        brain.post(said("where are you?"));

        assertEquals(List.of("mine_blocks"), tools.executed, "the discovered tool runs on the next step");
        assertEquals("ok mine_blocks", toolResult(gateway.requests.get(2), "m1").text());
    }

    @Test
    void aCallToAnOfferedToolAddsNoNote() {
        routedToolbox(true);
        tools.results
                .computeIfAbsent("stay", name -> new java.util.ArrayDeque<>())
                .add(dev.friendai.execution.tool.ToolResult.error("no such block nearby"));
        gateway.enqueue(calls("", call("m1", "stay")));
        gateway.enqueue(text("Nothing to mine."));

        brain.post(said("mine some stone"));

        Message result = gateway.requests.get(1).messages().stream()
                .filter(m -> m.role() == Role.TOOL)
                .findFirst()
                .orElseThrow();
        assertEquals("no such block nearby", result.text());
    }

    @Test
    void hiddenToolNameIsStillCaughtByReplyGuard() {
        routedToolbox(true);
        gateway.enqueue(text("I will use mine_blocks now."));
        brain.post(said("where are you?"));
        assertTrue(speaker.said.stream().noneMatch(line -> line.contains("mine_blocks")), speaker.said.toString());
    }

    @Test
    void guestRequestsNeverContainOwnerConversation() {
        gateway.enqueue(text("OWNER_REPLY"));
        gateway.enqueue(text("GUEST_REPLY"));
        gateway.enqueue(text("OWNER_AGAIN"));
        brain.post(said("OWNER_SECRET"));
        brain.post(guest("GUEST_LINE"));
        brain.post(said("OWNER_SECOND"));
        List<Message> guestMessages = gateway.requests.get(1).messages();
        assertEquals(
                "[Bob (guest)]: GUEST_LINE", lastUser(gateway.requests.get(1)).text());
        assertFalse(
                guestMessages.stream()
                        .anyMatch(m ->
                                m.text().contains("OWNER_SECRET") || m.text().contains("OWNER_REPLY")),
                "guest input must not contain owner user or assistant history");
        List<Message> ownerMessages = gateway.requests.get(2).messages();
        assertTrue(ownerMessages.stream().anyMatch(m -> m.text().contains("OWNER_SECRET")), "owner history continues");
        assertFalse(
                ownerMessages.stream().anyMatch(m -> m.text().contains("GUEST_LINE")),
                "guest history must not enter the owner conversation");
    }

    @Test
    void ownerToolResultsStayOutOfGuestInput() {
        gateway.enqueue(calls("", call("c1", "stay")));
        gateway.enqueue(text("OWNER_TOOL_REPLY"));
        gateway.enqueue(text("guest reply"));
        brain.post(said("OWNER_SECRET"));
        brain.post(guest("GUEST_LINE"));
        List<Message> guestMessages = gateway.requests.get(2).messages();
        assertTrue(
                guestMessages.stream().noneMatch(m -> m.role() == Role.TOOL),
                "private tool results must not cross into a guest request");
        assertFalse(
                guestMessages.stream().anyMatch(m -> m.text().contains("OWNER_TOOL_REPLY")),
                "owner assistant text must not cross into a guest request");
    }

    @Test
    void guestHistoriesAreIsolatedFromEachOther() {
        UUID other = UUID.fromString("00000000-0000-0000-0000-000000000003");
        gateway.enqueue(text("FIRST_GUEST_REPLY"));
        gateway.enqueue(text("second guest reply"));
        brain.post(guest("FIRST_GUEST_SECRET"));
        brain.post(new BrainEvent.PlayerSaid(other, "Cara", "SECOND_GUEST_LINE", BrainEvent.Source.CHAT));
        List<Message> messages = gateway.requests.get(1).messages();
        assertEquals(
                "[Cara (guest)]: SECOND_GUEST_LINE",
                lastUser(gateway.requests.get(1)).text());
        assertFalse(
                messages.stream()
                        .anyMatch(m -> m.text().contains("FIRST_GUEST_SECRET")
                                || m.text().contains("FIRST_GUEST_REPLY")),
                "one guest must not see another guest's history");
    }

    @Test
    void revokingTrustInvalidatesTheTrustedHistory() {
        trusted.add(GUEST);
        gateway.enqueue(text("TRUSTED_REPLY"));
        gateway.enqueue(text("guest reply"));
        brain.post(guest("TRUSTED_SECRET"));
        trusted.remove(GUEST);
        brain.post(guest("AFTER_REVOKE"));
        List<Message> messages = gateway.requests.get(1).messages();
        assertFalse(
                messages.stream()
                        .anyMatch(m ->
                                m.text().contains("TRUSTED_SECRET") || m.text().contains("TRUSTED_REPLY")),
                "a revoked player must not receive the history built while trusted");
    }

    @Test
    void eventTurnsUseOnlyTheOwnerHistory() {
        gateway.enqueue(text("EVENT_REPLY"));
        gateway.enqueue(text("guest reply"));
        brain.post(new BrainEvent.WorldNotice("OWNER_EVENT_SECRET"));
        brain.post(guest("GUEST_LINE"));
        List<Message> messages = gateway.requests.get(1).messages();
        assertFalse(
                messages.stream()
                        .anyMatch(m -> m.text().contains("OWNER_EVENT_SECRET")
                                || m.text().contains("EVENT_REPLY")),
                "background event context belongs to the owner history");
    }

    @Test
    void historyMapIsBoundedAndEvictsTheLeastRecentlyUsedGuest() {
        gateway.enqueue(text("OWNER_REPLY"));
        brain.post(said("OWNER_ANCHOR"));
        List<UUID> guests = new ArrayList<>();
        for (int i = 0; i < 33; i++) {
            UUID id = UUID.fromString(String.format("00000000-0000-0000-0000-%012d", i + 100));
            guests.add(id);
            gateway.enqueue(text("reply " + i));
            brain.post(new BrainEvent.PlayerSaid(id, "G" + i, "LINE_" + i, BrainEvent.Source.CHAT));
        }
        gateway.enqueue(text("fresh reply"));
        brain.post(new BrainEvent.PlayerSaid(guests.getFirst(), "G0", "FRESH_LINE", BrainEvent.Source.CHAT));
        List<Message> fresh = gateway.requests.get(gateway.requests.size() - 1).messages();
        assertFalse(
                fresh.stream().anyMatch(m -> m.text().contains("LINE_0")),
                "the least recently used guest history is evicted");
        gateway.enqueue(text("OWNER_AGAIN"));
        brain.post(said("OWNER_SECOND"));
        List<Message> owner = gateway.requests.get(gateway.requests.size() - 1).messages();
        assertTrue(
                owner.stream().anyMatch(m -> m.text().contains("OWNER_ANCHOR")), "the owner history is never evicted");
    }

    private static BrainEvent said(String text) {
        return new BrainEvent.PlayerSaid(OWNER, "Steve", text, BrainEvent.Source.CHAT);
    }

    private static BrainEvent guest(String text) {
        return new BrainEvent.PlayerSaid(GUEST, "Bob", text, BrainEvent.Source.CHAT);
    }

    @Test
    void perceptionReceivesTheTurnReferent() {
        List<java.util.Optional<UtteranceReferent>> seen = new ArrayList<>();
        brain = new CompanionBrain(
                () -> new Persona("Friendai", "friendly", "auto"),
                () -> new BrainSettings(maxSteps, 30, cooldown, guestCooldown),
                () -> gatewaySupplier.get(),
                tools,
                new PerceptionSource() {
                    @Override
                    public String describe() {
                        return "plain";
                    }

                    @Override
                    public String describe(
                            dev.friendai.execution.tool.Caller caller, java.util.Optional<UtteranceReferent> referent) {
                        seen.add(referent);
                        return "VIEW";
                    }
                },
                speaker,
                scheduler,
                AccessResolver.of(OWNER, trusted::contains));
        gateway.enqueue(text("ok"));
        gateway.enqueue(text("ok"));
        gateway.enqueue(text("ok"));
        UtteranceReferent oak = referent(2, 3, 8, "minecraft:oak_log", UtteranceReferent.Kind.BLOCK);
        brain.post(new BrainEvent.PlayerSaid(
                OWNER, "Steve", "break this block", BrainEvent.Source.CHAT, Audience.PUBLIC, oak));
        // The pointed block stays with the turn while the model answers; an unrelated event turn has none.
        assertEquals(Optional.of(oak), seen.get(seen.size() - 1));
        brain.post(new BrainEvent.TaskFinished(1, "mine_blocks", true, "mined 3 logs"));
        assertEquals(Optional.empty(), seen.get(seen.size() - 1));
        assertEquals(2, seen.size());
    }

    @Test
    void aLaterTargetedLineWinsOverAnEarlierOne() {
        List<java.util.Optional<UtteranceReferent>> seen = new ArrayList<>();
        brain = new CompanionBrain(
                () -> new Persona("Friendai", "friendly", "auto"),
                () -> new BrainSettings(maxSteps, 30, cooldown, guestCooldown),
                () -> gatewaySupplier.get(),
                tools,
                new PerceptionSource() {
                    @Override
                    public String describe() {
                        return "plain";
                    }

                    @Override
                    public String describe(
                            dev.friendai.execution.tool.Caller caller, java.util.Optional<UtteranceReferent> referent) {
                        seen.add(referent);
                        return "VIEW";
                    }
                },
                speaker,
                scheduler,
                AccessResolver.of(OWNER, trusted::contains));
        gateway.enqueue(text("ok"));
        UtteranceReferent oak = referent(2, 3, 8, "minecraft:oak_log", UtteranceReferent.Kind.BLOCK);
        UtteranceReferent stone = referent(5, 6, 7, "minecraft:stone", UtteranceReferent.Kind.BLOCK);
        brain.post(new BrainEvent.PlayerSaid(OWNER, "Steve", "one", BrainEvent.Source.CHAT, Audience.PUBLIC, oak));
        brain.post(new BrainEvent.PlayerSaid(OWNER, "Steve", "two", BrainEvent.Source.CHAT, Audience.PUBLIC, stone));
        assertEquals(Optional.of(stone), seen.get(seen.size() - 1), "the last line that pointed at something wins");
    }

    private static UtteranceReferent referent(int x, int y, int z, String target, UtteranceReferent.Kind kind) {
        return new UtteranceReferent(OWNER, "minecraft:overworld", x, y, z, target, kind, 40L);
    }

    private static Message lastUser(FakeGateway.Request r) {
        for (int i = r.messages().size() - 1; i >= 0; i--) {
            if (r.messages().get(i).role() == Role.USER) {
                return r.messages().get(i);
            }
        }
        throw new AssertionError("no user message");
    }

    @Test
    void textReplyIsSpokenAndStored() {
        gateway.enqueue(text("Hi"));
        brain.post(said("hi"));
        assertEquals(List.of("Hi"), speaker.said);
        assertEquals(List.of(Audience.PUBLIC), speaker.audiences, "typed chat is a public line");
        assertEquals(List.of(true, false), speaker.thinkingLog);
        brain.post(said("again"));
        gateway.enqueue(text("Again"));
        List<Message> second = gateway.requests.get(gateway.requests.size() - 1).messages();
        assertEquals("[Steve (owner)]: hi", second.get(0).text());
        assertEquals(Role.ASSISTANT, second.get(1).role());
    }

    @Test
    void aVoiceReplyStaysPrivateToTheSpeaker() {
        gateway.enqueue(text("Only you"));
        brain.post(new BrainEvent.PlayerSaid(OWNER, "Steve", "hello", BrainEvent.Source.VOICE));

        assertEquals(List.of("Only you"), speaker.said);
        assertEquals(List.of(Audience.PRIVATE), speaker.audiences);
        assertEquals(List.of(OWNER), speaker.addressees);
    }

    @Test
    void anEventOnlyTurnSpeaksNearby() {
        gateway.enqueue(text("Done"));
        brain.post(new BrainEvent.TaskFinished(1, "stay", true, "ok"));

        assertEquals(List.of(Audience.NEARBY), speaker.audiences);
    }

    @Test
    void aMessageFromFarAwayIsAnsweredOnTheSpot() {
        perceptionText = "Owner: 40.0 blocks away, out of sight (I can't tell where they stand or look)";
        gateway.enqueue(text("Doing fine, thanks"));
        brain.post(said("how are you?"));
        assertEquals(List.of("Doing fine, thanks"), speaker.said);
        assertTrue(tools.executed.isEmpty(), "a plain message must not start a task such as a walk");
        assertTrue(gateway.requests.get(0).system().contains("Answering is never a reason to move"));
    }

    @Test
    void toolCallLoopsUntilText() {
        gateway.enqueue(calls("", call("c1", "stay")));
        gateway.enqueue(text("Staying"));
        brain.post(said("stay"));
        assertEquals(List.of("stay"), tools.executed);
        assertEquals(2, gateway.requests.size());
        Message toolMsg = gateway.requests.get(1).messages().stream()
                .filter(m -> m.role() == Role.TOOL)
                .findFirst()
                .orElseThrow();
        assertEquals("c1", toolMsg.toolCallId());
        assertEquals(List.of("Staying"), speaker.said);
    }

    @Test
    void executesAllToolCallsInOrder() {
        tools.available.addAll(List.of(spec("first"), spec("second")));
        gateway.enqueue(calls("", call("a", "first"), call("b", "second")));
        gateway.enqueue(text("ok"));
        brain.post(said("go"));
        assertEquals(List.of("first", "second"), tools.executed);
        List<Message> second = gateway.requests.get(1).messages();
        List<String> toolIds = second.stream()
                .filter(m -> m.role() == Role.TOOL)
                .map(Message::toolCallId)
                .toList();
        assertEquals(List.of("a", "b"), toolIds);
    }

    @Test
    void stopsAtMaxToolSteps() {
        maxSteps = 3;
        for (int i = 0; i < 10; i++) {
            gateway.enqueue(calls("", call("c" + i, "stay")));
        }
        brain.post(said("loop"));
        assertEquals(3, gateway.requests.size());
        assertFalse(brain.isThinking());
    }

    @Test
    void aPlayerOrderAtTheStepCeilingKeepsOneBoundedContinuation() {
        maxSteps = 2;
        routedToolbox(false);
        tools.available.add(spec("obtain_item"));
        gateway.enqueue(calls("", call("c1", "obtain_item")));
        gateway.enqueue(calls("", call("c2", "obtain_item")));
        gateway.enqueue(text("All done."));

        brain.post(said("build a house, make a farm and gather iron"));

        assertEquals(3, gateway.requests.size(), "the unfinished order continues once after the ceiling");
        assertTrue(speaker.said.contains("All done."), speaker.said.toString());
        assertFalse(brain.isThinking(), "the continuation ended normally");
    }

    @Test
    void aVerifiedPlanCompletionUsesACompactTerminalTurn() {
        gateway.enqueue(text("The farm is finished."));
        brain.post(new BrainEvent.PlanFinished(4, "make a farm", true, "planted four wheat"));

        assertEquals(1, gateway.requests.size());
        assertTrue(gateway.requests.getFirst().tools().isEmpty(), "routine verified completion needs no tool schemas");
        assertEquals(List.of("The farm is finished."), speaker.said);
    }

    @Test
    void aLearningOutcomeKeepsOnlyTheSkillTool() {
        routedToolbox(false);
        tools.available.add(spec("manage_skill"));
        gateway.enqueue(text("Noted."));
        brain.post(new BrainEvent.SkillOutcome(
                "farm-wheat",
                dev.friendai.foundation.teaching.TeachingContext.OutcomeKind.GOAL_SUCCESS,
                "planted four wheat"));

        assertEquals(1, gateway.requests.size());
        assertEquals(List.of("manage_skill"), toolNames(gateway.requests.getFirst()));
    }

    @Test
    void aNamelessCallIsRefusedAndTheValidCallOfTheSameBatchStillRuns() {
        routedToolbox(true);
        gateway.enqueue(calls("", call("u1", null), call("b2", "stop")));
        gateway.enqueue(text("Stopped."));
        gateway.enqueue(text("Still here."));

        brain.post(said("where are you?"));

        assertEquals(List.of("stop"), tools.executed, "only the named, offered call runs");
        List<Message> results = toolResults(gateway.requests.get(1));
        assertEquals(
                List.of("u1", "b2"), results.stream().map(Message::toolCallId).toList());
        assertTrue(
                results.get(0).text().contains("no tool name"), results.get(0).text());
        assertEquals("ok stop", results.get(1).text());
        assertFalse(
                gateway.requests.get(1).messages().stream()
                        .flatMap(m -> m.toolCalls().stream())
                        .anyMatch(c -> c.name() == null),
                "a nameless call is never echoed back to the provider");
        assertFalse(brain.isThinking(), "the turn finished instead of wedging on the malformed call");

        brain.post(said("still there?"));
        assertEquals(3, gateway.requests.size(), "the next owner turn is answered");
        assertTrue(speaker.said.contains("Still here."), speaker.said.toString());
    }

    @Test
    void aStepThatThrowsOutsideTheToolBoundaryEndsTheTurnAndDoesNotPoisonTheNextRequest() {
        routedToolbox(true);
        // Reading the settings inside the refusal path (a hidden, non-core tool) is outside the per-call tool
        // boundary. It throws only once the request has been built, so the failure lands where the loop runs.
        brain.setAgentSettings(() -> {
            if (!gateway.requests.isEmpty()) {
                throw new IllegalStateException("settings unavailable");
            }
            return AgentSettings.DEFAULTS;
        });
        gateway.enqueue(calls("", call("m1", "mine_blocks"), call("s2", "stop")));

        brain.post(said("where are you?"));

        assertFalse(brain.isThinking(), "a throw inside the response step must not leave the turn open");
        assertFalse(brain.hasPendingWork());
        assertTrue(speaker.errors.isEmpty(), "the failure is diagnostic, not a fixed chat error line");
        assertTrue(speaker.messages.isEmpty());
        assertTrue(tools.executed.isEmpty(), tools.executed.toString());

        brain.setAgentSettings(() -> AgentSettings.DEFAULTS);
        gateway.enqueue(text("Still here."));
        brain.post(said("still there?"));

        assertEquals(2, gateway.requests.size(), "the next owner turn reaches the provider");
        assertTrue(speaker.said.contains("Still here."), speaker.said.toString());
        assertFalse(
                gateway.requests.get(1).messages().stream()
                        .anyMatch(m -> m.role() == Role.ASSISTANT
                                && !m.toolCalls().isEmpty()
                                && toolResults(gateway.requests.get(1)).isEmpty()),
                "the unanswered call was dropped from history instead of being sent again");
    }

    @Test
    void aNullProviderReplyFinishesTheFailedTurnAndUnblocksQueuedWork() {
        CompletableFuture<LlmResponse> pending = gateway.enqueuePending();
        gateway.enqueue(text("Second request answered"));
        brain.post(said("first request"));
        brain.post(said("second request"));

        pending.complete(null);

        assertTrue(speaker.errors.isEmpty());
        assertTrue(speaker.messages.isEmpty());
        assertEquals(List.of("Second request answered"), speaker.said);
        assertEquals(List.of(true, false, true, false), speaker.thinkingLog);
    }

    @Test
    void aNullProviderFutureFinishesTheTurn() {
        gatewaySupplier = () -> (system, messages, specs) -> null;
        brain.post(said("first request"));

        assertTrue(speaker.errors.isEmpty());
        assertTrue(speaker.messages.isEmpty());
        assertEquals(List.of(true, false), speaker.thinkingLog);
    }

    @Test
    void aSynchronousProviderFailureFinishesTheTurn() {
        gatewaySupplier = () -> (system, messages, specs) -> {
            throw new LlmException(LlmErrorKind.NETWORK, "request failed");
        };
        brain.post(said("first request"));

        assertTrue(speaker.errors.isEmpty());
        assertTrue(speaker.messages.isEmpty());
        assertEquals(List.of(true, false), speaker.thinkingLog);
    }

    @Test
    void eventsDuringThinkingAreBatched() {
        CompletableFuture<LlmResponse> first = gateway.enqueuePending();
        gateway.enqueue(text("both"));
        brain.post(said("one"));
        brain.post(said("two"));
        brain.post(new BrainEvent.TaskFinished(1, "mine_blocks", true, "done"));
        assertEquals(1, gateway.requests.size());
        first.complete(text("first"));
        assertEquals(2, gateway.requests.size());
        assertEquals(
                "[Steve (owner)]: two\n[event] task #1 mine_blocks finished: done",
                lastUser(gateway.requests.get(1)).text());
    }

    @Test
    void failureDuringARequestRefreshesTheContextBeforeSpeakingOrRunningStaleCalls() {
        CompletableFuture<LlmResponse> pending = gateway.enqueuePending();
        gateway.enqueue(text("The path is blocked; I cannot reach you."));
        brain.post(said("come here"));
        brain.post(new BrainEvent.TaskFinished(7, "go_to", false, "no safe route"));
        pending.complete(calls("I am walking to you.", call("stale", "give_items")));

        assertEquals(List.of("The path is blocked; I cannot reach you."), speaker.said);
        assertTrue(tools.executed.isEmpty(), "the old response must not run work against superseded facts");
        assertEquals(2, gateway.requests.size());
        assertTrue(lastUser(gateway.requests.get(1)).text().contains("go_to failed: no safe route"));
        assertFalse(brain.hasPendingWork(), "the failure was consumed once in the refreshed request");
    }

    @Test
    void firstRequestAfterPartialFailureIncludesMeasuredWorkAndBlocker() {
        CompletableFuture<LlmResponse> pending = gateway.enqueuePending();
        gateway.enqueue(text("I will try another reachable tree."));
        TaskWorkResult result = new TaskWorkResult(
                List.of(new TaskWorkResult.Line("minecraft:oak_log", 12, 9, TaskWorkResult.Evidence.CARRIED)),
                "partial",
                "2 logs remain on the crown",
                "try the next reachable tree");
        brain.post(said("get 12 oak logs"));
        brain.post(new BrainEvent.TaskFinished(
                7, 0, 0, "obtain_logs", false, "cut 9 of 12 oak logs", "", Optional.of(result)));
        pending.complete(calls("The first attempt is still running.", call("stale", "give_items")));

        assertEquals(2, gateway.requests.size());
        String nextRequest = lastUser(gateway.requests.get(1)).text();
        assertTrue(nextRequest.contains("minecraft:oak_log carried=9/12 remaining=3"), nextRequest);
        assertTrue(nextRequest.contains("blocker=2 logs remain on the crown"), nextRequest);
        assertTrue(nextRequest.contains("next=try the next reachable tree"), nextRequest);
        assertTrue(tools.executed.isEmpty(), "the stale call must not run before the measured failure is sent");
    }

    @Test
    void ownerFailureDoesNotInvalidateAGuestResponseOrLeakItsFacts() {
        CompletableFuture<LlmResponse> pending = gateway.enqueuePending();
        gateway.enqueue(text("I cannot reach the owner."));
        brain.post(guest("hello"));
        brain.post(new BrainEvent.TaskFinished(7, "go_to", false, "private route failure"));
        pending.complete(text("Hello Bob."));

        assertEquals(List.of("Hello Bob.", "I cannot reach the owner."), speaker.said);
        assertFalse(gateway.requests.get(0).messages().toString().contains("private route failure"));
        assertTrue(lastUser(gateway.requests.get(1)).text().contains("private route failure"));
    }

    @Test
    void anUnrelatedPlanFailureDoesNotDiscardTheConversationReply() {
        CompletableFuture<LlmResponse> pending = gateway.enqueuePending();
        gateway.enqueue(text("Hello back."));
        gateway.enqueue(text("Acknowledged."));
        brain.post(said("hello"));
        brain.post(new BrainEvent.TaskFinished(7, 9, 0, "go_to", false, "a background route failed", ""));
        pending.complete(text("Hello back."));

        assertEquals("Hello back.", speaker.said.get(0), "an unrelated job's failure must not replace the reply");
        assertTrue(
                lastUser(gateway.requests.get(1)).text().contains("a background route failed"),
                "the failure is still reported to the model in the next turn");
    }

    @Test
    void aPlanFailureThisTurnIsAboutReplacesTheAnswer() {
        CompletableFuture<LlmResponse> pending = gateway.enqueuePending();
        gateway.enqueue(text("The repair is queued."));
        brain.post(new BrainEvent.PlanBlocked(8, "shelter", 2, "build", "missing planks", 3));
        brain.post(new BrainEvent.TaskFinished(7, 8, 0, "build", false, "ran out of planks", ""));
        pending.complete(calls("The wall is finished.", call("stale", "give_items")));

        assertEquals(List.of("The repair is queued."), speaker.said);
        assertTrue(tools.executed.isEmpty(), "the superseded answer must not run work");
        assertTrue(
                lastUser(gateway.requests.get(1)).text().contains("ran out of planks"),
                "the affected plan's failure is what the next request sees");
    }

    @Test
    void anOwnerCorrectionDropsThePendingAnswerAndUsesTheNewestIntent() {
        CompletableFuture<LlmResponse> first = gateway.enqueuePending();
        CompletableFuture<LlmResponse> second = gateway.enqueuePending();
        gateway.enqueue(text("Sandstone it is."));
        brain.post(said("build the wall out of wood"));
        brain.post(said("No, build it out of sandstone"));
        assertEquals(2, gateway.requests.size(), "the correction starts at once instead of waiting for the answer");
        first.complete(calls("I am building the wooden wall.", call("stale", "queue_add")));
        second.complete(text("Sandstone it is."));

        assertTrue(tools.executed.isEmpty(), "the answered-for order was replaced before it could act");
        assertEquals(List.of("Sandstone it is."), speaker.said);
        assertTrue(lastUser(gateway.requests.get(1)).text().contains("sandstone"));
    }

    @Test
    void anAdditionGetsItsOwnTurnWithoutDroppingTheAnswer() {
        CompletableFuture<LlmResponse> first = gateway.enqueuePending();
        gateway.enqueue(text("And the coal too."));
        brain.post(said("come here"));
        brain.post(said("and also bring me coal"));
        first.complete(text("On my way."));

        assertEquals(List.of("On my way.", "And the coal too."), speaker.said);
        assertEquals(2, gateway.requests.size());
    }

    @Test
    void aGuestMessageNeverSupersedesTheOwnerTurn() {
        CompletableFuture<LlmResponse> pending = gateway.enqueuePending();
        gateway.enqueue(text("Hello Steve."));
        brain.post(said("hello"));
        brain.post(guest("No, stop talking"));
        pending.complete(text("Hello Steve."));

        assertEquals("Hello Steve.", speaker.said.get(0), "a guest cannot replace the owner's answer");
    }

    @Test
    void blockedWorkUsesItsToolContextAndKeepsRecoveryAndDiscoveryAvailable() {
        for (String name : List.of(
                "obtain_item", "clear_area", "go_to", "queue_edit", "request_tools", "barter", "breed_animals")) {
            tools.available.add(new ToolSpec(name, name, new JsonObject()));
        }
        gateway.enqueue(text("I need to clear space for the crafting table."));
        brain.post(new BrainEvent.PlanBlocked(3, "tools", 4, "obtain_item", "no free spot for crafting table", 2));

        Set<String> sent = gateway.requests.getFirst().tools().stream()
                .map(ToolSpec::name)
                .collect(java.util.stream.Collectors.toSet());
        assertTrue(
                sent.containsAll(Set.of("obtain_item", "clear_area", "go_to", "queue_edit", "request_tools")),
                sent.toString());
        assertFalse(sent.contains("barter"), sent.toString());
        assertFalse(sent.contains("breed_animals"), sent.toString());
    }

    @Test
    void aNoticeThatNamesAToolOffersThatTool() {
        routedToolbox(true);
        tools.available.add(spec("obtain_item"));
        gateway.enqueue(text("I will get the iron."));

        brain.post(new BrainEvent.WorldNotice(
                "work on \"armor\" failed: missing materials; try: obtain_item minecraft:iron_ingot"));

        assertTrue(
                toolNames(gateway.requests.getFirst()).contains("obtain_item"),
                "a diagnosis naming a remedy must not leave the companion without it: "
                        + toolNames(gateway.requests.getFirst()));
    }

    @Test
    void aNoticeThatNamesNoToolStaysOnTheEventGroups() {
        routedToolbox(true);
        gateway.enqueue(text("Noted."));

        brain.post(new BrainEvent.WorldNotice("the furnace finished"));

        List<String> sent = toolNames(gateway.requests.getFirst());
        assertFalse(sent.contains("mine_blocks"), "news is not an order to mine: " + sent);
        assertTrue(sent.contains("stay") && sent.contains("request_tools"), sent.toString());
    }

    @Test
    void turnsAreGroupedByPrincipal() {
        CompletableFuture<LlmResponse> first = gateway.enqueuePending();
        gateway.enqueue(text("owner again"));
        gateway.enqueue(text("hi guest"));
        brain.post(said("one"));
        brain.post(guest("g1"));
        brain.post(said("two"));
        brain.post(new BrainEvent.TaskFinished(1, "mine_blocks", true, "done"));
        first.complete(text("first"));
        assertEquals("[Bob (guest)]: g1", lastUser(gateway.requests.get(1)).text());
        assertEquals(
                "[Steve (owner)]: two\n[event] task #1 mine_blocks finished: done",
                lastUser(gateway.requests.get(2)).text());
    }

    @Test
    void guestTurnUsesGuestAccessAndPrompt() {
        gateway.enqueue(calls("", call("c1", "stay")));
        gateway.enqueue(text("no"));
        brain.post(guest("stay"));
        assertEquals(AccessLevel.GUEST, tools.specAccess.get(0));
        assertEquals(List.of(AccessLevel.GUEST), tools.executeAccess);
        assertTrue(gateway.requests.get(0).system().contains("Current speaker: Bob (guest)."));
    }

    @Test
    void accessIsResolvedWhenTheTurnStarts() {
        CompletableFuture<LlmResponse> first = gateway.enqueuePending();
        gateway.enqueue(text("ok"));
        brain.post(said("one"));
        brain.post(guest("g1"));
        trusted.add(GUEST);
        first.complete(text("first"));
        assertEquals("[Bob (trusted)]: g1", lastUser(gateway.requests.get(1)).text());
    }

    @Test
    void worldNoticeStartsTurnForOwner() {
        gateway.enqueue(text("noted"));
        brain.post(new BrainEvent.WorldNotice("the furnace is done"));
        assertEquals(1, gateway.requests.size());
        assertEquals(
                "[event] the furnace is done", lastUser(gateway.requests.get(0)).text());
        assertEquals(AccessLevel.OWNER, tools.specAccess.get(0));
    }

    @Test
    void taskEventsOnlyTurnActsAsOwner() {
        gateway.enqueue(text("noted"));
        brain.post(new BrainEvent.TaskFinished(1, "stay", true, "ok"));
        assertEquals(AccessLevel.OWNER, tools.specAccess.get(0));
    }

    @Test
    void chatWordsNeverOpenTradingTurn() {
        List<Boolean> initiated = new ArrayList<>();
        brain.setTradingTurnPort((caller, playerInitiated) -> {
            initiated.add(playerInitiated);
            return caller.withTradingScope(playerInitiated ? UUID.randomUUID() : null);
        });
        gateway.enqueue(text("done"));
        gateway.enqueue(text("done"));
        gateway.enqueue(text("recovery noted"));
        gateway.enqueue(text("goal noted"));

        brain.post(said("trade"));
        brain.post(new BrainEvent.TaskFinished(1, "trade_item", true, "finished"));
        brain.post(new BrainEvent.PlanBlocked(2, "gather", 3, "obtain_item", "missing input", 1));
        brain.post(new BrainEvent.GoalTick("gather logs", List.of("logs")));

        assertEquals(List.of(false, false, false, false), initiated, "no chat or event turn mints a spending scope");
    }

    @Test
    void aDiscussionAboutTradingOpensNoSpendingScope() {
        List<Boolean> initiated = new ArrayList<>();
        brain.setTradingTurnPort((caller, playerInitiated) -> {
            initiated.add(playerInitiated);
            return caller.withTradingScope(playerInitiated ? UUID.randomUUID() : null);
        });
        for (String line : List.of(
                "Don't buy anything from the villager",
                "Не покупай у жителя ничего",
                "He said \"buy three emeralds\"",
                "If I gave you emeralds, would you buy a map?")) {
            gateway.enqueue(text("Understood."));
            brain.post(said(line));
            scheduler.advance(1_000);
        }

        assertEquals(List.of(false, false, false, false), initiated, "only an affirmative order may spend");
    }

    @Test
    void aBlockedPlanBesideADiscussionAboutTradingOpensNoScope() {
        List<Boolean> initiated = new ArrayList<>();
        brain.setTradingTurnPort((caller, playerInitiated) -> {
            initiated.add(playerInitiated);
            return caller.withTradingScope(playerInitiated ? UUID.randomUUID() : null);
        });
        CompletableFuture<LlmResponse> first = gateway.enqueuePending();
        gateway.enqueue(text("The plan is blocked."));
        // An event turn first: the owner's line preempts it, and the blocked plan queued behind waits for the next
        // batch.
        brain.post(new BrainEvent.TaskFinished(1, "stay", true, "ok"));
        brain.post(new BrainEvent.PlanBlocked(3, "gather", 4, "obtain_item", "missing input", 1));
        brain.post(said("Should I buy a map from the villager?"));
        first.complete(text("Noted."));

        assertEquals(2, gateway.requests.size(), "the question and the blocked plan are one turn");
        String prompt = gateway.requests.get(1).messages().stream()
                .map(Message::text)
                .filter(java.util.Objects::nonNull)
                .reduce("", (a, b) -> a + "\n" + b);
        assertTrue(prompt.contains("Should I buy a map"), prompt);
        assertTrue(prompt.contains("stopped at obtain_item"), prompt);
        assertEquals(
                List.of(false, false),
                initiated,
                "a recovery route from an unrelated blocked plan must not read as consent to spend");
    }

    @Test
    void aShowOnlyPlanRequestClearsThePendingSpendingScope() {
        routedToolbox(true);
        tools.available.add(spec("remember"));
        List<Boolean> initiated = new ArrayList<>();
        brain.setTradingTurnPort((caller, playerInitiated) -> {
            initiated.add(playerInitiated);
            return caller.withTradingScope(playerInitiated ? UUID.randomUUID() : null);
        });
        gateway.enqueue(calls("", requestPlan("p1", true)));
        gateway.enqueue(calls("", call("r1", "remember")));
        gateway.enqueue(text("Here is the plan."));

        brain.post(said("Make a plan to buy a map. Do nothing yet."));

        assertEquals(List.of(false), initiated, "the owner's words alone never open a spending scope");
        assertEquals(1, tools.executeCallers.size(), "the follow-up model step runs one read-only call");
        assertEquals(
                null,
                tools.executeCallers.getFirst().tradingScope(),
                "a plan the owner has not approved must not carry spending authority");
    }

    @Test
    void anAffirmativeChatTradeOrderOpensNoScopeWithoutATypedAction() {
        List<Boolean> initiated = new ArrayList<>();
        brain.setTradingTurnPort((caller, playerInitiated) -> {
            initiated.add(playerInitiated);
            return caller.withTradingScope(playerInitiated ? UUID.randomUUID() : null);
        });
        gateway.enqueue(text("On it."));

        brain.post(said("Buy a map from the villager"));

        assertEquals(List.of(false), initiated);
    }

    @Test
    void guestAndTrustedPlayerTurnsCannotOpenTradingScope() {
        List<Boolean> initiated = new ArrayList<>();
        brain.setTradingTurnPort((caller, playerInitiated) -> {
            initiated.add(playerInitiated);
            return caller.withTradingScope(playerInitiated ? UUID.randomUUID() : null);
        });
        gateway.enqueue(text("guest"));
        gateway.enqueue(text("trusted"));

        brain.post(guest("hello"));
        trusted.add(GUEST);
        brain.post(guest("hello again"));

        assertEquals(List.of(false, false), initiated);
    }

    @Test
    void tradingQuestionsCannotCreateAScopeForAQueuedSpendingStep() {
        List<Boolean> initiated = new ArrayList<>();
        brain.setTradingTurnPort((caller, playerInitiated) -> {
            initiated.add(playerInitiated);
            return caller.withTradingScope(playerInitiated ? UUID.randomUUID() : null);
        });
        gateway.enqueue(text("The remembered quotes are old."));

        brain.post(said("What trades does the villager have?"));

        assertEquals(
                List.of(false), initiated, "a chat response must not have an owner scope that queue_add could capture");
    }

    @Test
    void fallbackRoutingDoesNotCreateSpendingScopeWithoutAnExplicitTradeVerb() {
        List<Boolean> initiated = new ArrayList<>();
        brain.setTradingTurnPort((caller, playerInitiated) -> {
            initiated.add(playerInitiated);
            return caller.withTradingScope(playerInitiated ? UUID.randomUUID() : null);
        });
        gateway.enqueue(text("Okay."));

        brain.post(said("hmm okay then"));

        assertEquals(
                List.of(false), initiated, "fallback routing exposes every schema but must not mint trade authority");
    }

    @Test
    void toolsNeverCarryAChosenSpendingScopeFromChat() {
        brain.setTradingTurnPort(
                (caller, playerInitiated) -> caller.withTradingScope(playerInitiated ? UUID.randomUUID() : null));
        tools.available.addAll(List.of(spec("first"), spec("second")));
        gateway.enqueue(calls("", call("a", "first")));
        gateway.enqueue(text("first done"));
        gateway.enqueue(calls("", call("b", "second")));
        gateway.enqueue(text("second done"));

        brain.post(said("buy an emerald from the villager"));
        UUID firstScope = tools.executeCallers.getFirst().tradingScope();
        brain.post(said("sell wheat to a villager"));
        UUID secondScope = tools.executeCallers.get(1).tradingScope();

        assertTrue(firstScope == null && secondScope == null, "words in chat cannot mint spending authority");
    }

    @Test
    void guestCooldownDropsQuickRepeat() {
        guestCooldown = 5_000;
        gateway.enqueue(text("a"));
        gateway.enqueue(text("c"));
        brain.post(guest("a"));
        brain.post(guest("b"));
        assertEquals(1, gateway.requests.size());
        scheduler.advance(5_000);
        brain.post(guest("c"));
        assertEquals("[Bob (guest)]: c", lastUser(gateway.requests.get(1)).text());
    }

    @Test
    void guestPendingIsCapped() {
        CompletableFuture<LlmResponse> first = gateway.enqueuePending();
        gateway.enqueue(text("ok"));
        brain.post(said("busy"));
        brain.post(guest("g1"));
        brain.post(guest("g2"));
        brain.post(guest("g3"));
        first.complete(text("done"));
        assertEquals(
                "[Bob (guest)]: g1\n[Bob (guest)]: g2",
                lastUser(gateway.requests.get(1)).text());
    }

    @Test
    void ownerIsNeverThrottled() {
        guestCooldown = 60_000;
        CompletableFuture<LlmResponse> first = gateway.enqueuePending();
        gateway.enqueue(text("ok"));
        brain.post(said("1"));
        brain.post(said("2"));
        brain.post(said("3"));
        brain.post(said("4"));
        first.complete(text("done"));
        assertEquals(
                "[Steve (owner)]: 2\n[Steve (owner)]: 3\n[Steve (owner)]: 4",
                lastUser(gateway.requests.get(1)).text());
    }

    @Test
    void lateResponseAfterCancelIsIgnored() {
        CompletableFuture<LlmResponse> pending = gateway.enqueuePending();
        brain.post(said("hi"));
        brain.cancel();
        pending.complete(calls("late speech", call("c1", "stay")));
        assertTrue(speaker.said.isEmpty());
        assertTrue(tools.executed.isEmpty());
        assertFalse(brain.isThinking());
    }

    @Test
    void aDeliveredTurnIsNotCancelledAgain() {
        List<String> ends = new ArrayList<>();
        brain.setObserver(new BrainObserver() {
            @Override
            public void onTurnEnd(long turn, String outcome) {
                ends.add(outcome);
            }
        });
        gateway.enqueue(text("done"));
        brain.post(said("hi"));
        assertEquals(List.of("delivered"), ends);
        brain.cancel();
        brain.cancel();
        assertEquals(List.of("delivered"), ends, "a finished turn ends once");
    }

    @Test
    void cancellingOneFlightTwiceReportsOneEnd() {
        List<String> ends = new ArrayList<>();
        brain.setObserver(new BrainObserver() {
            @Override
            public void onTurnEnd(long turn, String outcome) {
                ends.add(outcome);
            }
        });
        gateway.enqueuePending();
        brain.post(said("hi"));
        brain.cancel();
        brain.cancel();
        assertEquals(List.of("cancelled"), ends);
    }

    @Test
    void aSilentIdleGoalNudgeStaysSilentAndLogsTheTurn() {
        List<String> ends = new ArrayList<>();
        brain.setObserver(new BrainObserver() {
            @Override
            public void onTurnEnd(long turn, String outcome) {
                ends.add(outcome);
            }
        });
        gateway.enqueue(text("[silent]"));
        brain.post(new BrainEvent.GoalTick("stone tools", List.of("stone pickaxe")));
        assertTrue(speaker.messages.isEmpty(), "no fixed goal_blocked line is spoken");
        assertTrue(speaker.said.isEmpty(), "the model stayed silent, so the companion stays silent");
        assertEquals(List.of("silent"), ends, "the silent nudge still ends the turn in the log");
    }

    @Test
    void theIdleGoalNudgeStaysQuietWhenTheOwnerJustHeardALine() {
        gateway.enqueue(text("I'm still looking for iron."));
        brain.post(new BrainEvent.TaskFinished(1, "search_resource", false, "not ready"));
        gateway.enqueue(text("[silent]"));
        brain.post(new BrainEvent.GoalTick("stone tools", List.of("stone pickaxe")));
        assertEquals(List.of("I'm still looking for iron."), speaker.said);
        assertTrue(speaker.messages.isEmpty(), "a fresh line from the companion is enough; no status template");
    }

    @Test
    void aQuietGoalNudgeNeverSpeaksTheBlockedFallback() {
        var chatter = new java.util.concurrent.atomic.AtomicBoolean(false);
        brain.setAllowRoutineSpeech(chatter::get);
        gateway.enqueue(text("[silent]"));
        brain.post(new BrainEvent.GoalTick("stone tools", List.of("stone pickaxe")));
        assertEquals(1, gateway.requests.size(), "the nudge still reached the model");
        assertTrue(speaker.messages.isEmpty(), "quiet routine speech must not emit the blocked-goal line");
        assertTrue(speaker.said.isEmpty(), "no model line was spoken either");
    }

    @Test
    void silentGoalNudgesNeverSpeakAComposedLine() {
        gateway.enqueue(text("[silent]"));
        brain.post(new BrainEvent.GoalTick("stone tools", List.of("stone pickaxe")));
        gateway.enqueue(text("[silent]"));
        brain.post(new BrainEvent.GoalTick("stone tools", List.of("stone pickaxe")));
        assertEquals(2, gateway.requests.size(), "the second nudge reached the model");
        assertTrue(speaker.messages.isEmpty(), "no fixed fallback line is spoken on either nudge");
        assertTrue(speaker.said.isEmpty());
    }

    @Test
    void aCancelDuringTheCooldownDoesNotCancelTheDeliveredTurn() {
        cooldown = 500;
        List<String> ends = new ArrayList<>();
        brain.setObserver(new BrainObserver() {
            @Override
            public void onTurnEnd(long turn, String outcome) {
                ends.add(outcome);
            }
        });
        gateway.enqueue(text("done"));
        gateway.enqueue(text("later"));
        brain.post(said("one"));
        brain.post(said("two"));
        assertEquals(List.of("delivered"), ends);
        brain.cancel();
        brain.cancel();
        assertEquals(List.of("delivered"), ends, "a queued event is not a turn to cancel");
    }

    @Test
    void aPlayerTurnStaysSilentWhenTheModelSaysSo() {
        gateway.enqueue(text("[silent]"));
        brain.post(said("just checking in"));
        assertTrue(speaker.messages.isEmpty(), "the fallback belongs to goal nudges only: " + speaker.messages);
    }

    @Test
    void theStepCeilingEndsTheTurnOnceAndStaysSilent() {
        maxSteps = 1;
        List<String> ends = new ArrayList<>();
        List<String> suppressed = new ArrayList<>();
        brain.setObserver(new BrainObserver() {
            @Override
            public void onTurnEnd(long turn, String outcome) {
                ends.add(outcome);
            }

            @Override
            public void onReplySuppressed(String reason) {
                suppressed.add(reason);
            }
        });
        gateway.enqueue(calls("", call("c1", "stay")));

        brain.post(said("stay"));

        assertEquals(List.of("step_limit"), ends, "the ceiling is the turn's one terminal record");
        assertTrue(speaker.messages.isEmpty(), "no fixed step_limit line is spoken");
        assertTrue(speaker.said.isEmpty());
        assertTrue(suppressed.contains("step_limit"), "the ceiling stays in the diagnostics: " + suppressed);
    }

    @Test
    void diagnosticToolsShareABudgetAcrossBatchesWithoutBlockingOtherTools() {
        tools.offers("read_log", "logs_search", "get_inventory");
        gateway.enqueue(calls(
                "",
                call("read", "read_log"),
                call("search", "logs_search"),
                call("another", "read_log"),
                call("inventory", "get_inventory")));
        gateway.enqueue(text("I've got the supplies, but nothing is queued."));
        gateway.enqueue(calls("", call("next", "logs_search")));
        gateway.enqueue(text("Here's what happened."));

        brain.post(said("Why are we standing around?"));
        brain.post(said("Show me the logs."));

        assertEquals(List.of("read_log", "logs_search", "get_inventory", "logs_search"), tools.executed);
        assertEquals(4, gateway.requests.size());
        var followUp = gateway.requests.get(1);
        assertEquals(
                List.of("read", "search", "another", "inventory"),
                followUp.messages().stream()
                        .filter(message -> message.role() == Role.TOOL)
                        .map(Message::toolCallId)
                        .toList());
        assertTrue(followUp.messages().stream()
                .anyMatch(message ->
                        "another".equals(message.toolCallId()) && message.text().contains("Log lookup limit")));
        assertFalse(followUp.tools().stream()
                .anyMatch(spec -> spec.name().equals("read_log") || spec.name().equals("logs_search")));
        assertEquals(List.of("I've got the supplies, but nothing is queued.", "Here's what happened."), speaker.said);
    }

    @Test
    void repeatedLogPagingPromptsForOneGroundedAnswer() {
        tools.offers("read_log", "logs_search", "get_inventory");
        gateway.enqueue(calls("", call("read", "read_log")));
        gateway.enqueue(calls("", call("search", "logs_search")));
        gateway.enqueue(calls("", call("another", "read_log")));
        gateway.enqueue(text("I couldn't find any iron nearby. Want me to look farther out?"));

        brain.post(said("Why are we standing around?"));

        assertEquals(List.of("read_log", "logs_search"), tools.executed);
        assertEquals(4, gateway.requests.size());
        var lastRequest = gateway.requests.getLast();
        assertTrue(lastRequest.tools().isEmpty(), "finish the reply with the evidence already gathered");
        assertTrue(lastRequest.messages().stream()
                .anyMatch(message ->
                        "search".equals(message.toolCallId()) && message.text().contains("ok logs_search")));
        assertEquals(List.of("I couldn't find any iron nearby. Want me to look farther out?"), speaker.said);
        assertTrue(speaker.messages.isEmpty(), "the reply needs no automatic continuation line");
    }

    @Test
    void theStepCeilingDoesNotInterruptTheOwnerWithABackgroundStatus() {
        maxSteps = 1;
        tools.offers("get_inventory");
        gateway.enqueue(calls("", call("inventory", "get_inventory")));

        brain.post(new BrainEvent.TaskFinished(1, "search_resource", false, "not ready"));

        assertEquals(List.of("get_inventory"), tools.executed);
        assertTrue(speaker.messages.isEmpty());
        assertTrue(speaker.said.isEmpty());
    }

    @Test
    void aCrewSpeechPreferenceChangeRequiresACurrentOwnerLine() {
        tools.offers("set_companion_chatter");
        gateway.enqueue(calls("", call("forged", "set_companion_chatter")));
        gateway.enqueue(text("[silent]"));
        gateway.enqueue(calls("", call("owner", "set_companion_chatter")));
        gateway.enqueue(text("Sure, I'll keep it down."));

        brain.post(new BrainEvent.TaskFinished(1, "search_resource", false, "not ready"));
        brain.post(said("Please stop the running commentary."));

        assertFalse(toolNames(gateway.requests.getFirst()).contains("set_companion_chatter"));
        assertTrue(toolNames(gateway.requests.get(2)).contains("set_companion_chatter"));
        assertEquals(List.of("set_companion_chatter"), tools.executed);
        assertEquals(List.of("Sure, I'll keep it down."), speaker.said);
    }

    @Test
    void aCrewQuestionReadsCurrentFactsAndAnswersOnceWithoutOwnerAuthority() {
        tools.offers("get_inventory", "queue_show", "team_status", "tell_teammate", "assign_task", "share_items");
        gateway.enqueue(text("I heard you."));
        brain.post(new BrainEvent.PlayerSaid(OWNER, "Steve", "private owner detail", BrainEvent.Source.VOICE));

        var question = new BrainEvent.TeammateSaid(
                new dev.friendai.foundation.companion.CompanionId(GUEST), "Ada", "Do you have any logs?", 42, true);
        CompletableFuture<LlmResponse> reply = gateway.enqueuePending();
        gateway.enqueue(calls(
                "I'll tell the owner too.",
                call("answer", "tell_teammate"),
                call("again", "tell_teammate"),
                call("share", "share_items")));
        brain.post(question);

        assertEquals(Optional.of(question), brain.activeTeammateQuestion());
        var firstCrewRequest = gateway.requests.get(1);
        assertEquals(
                Set.of("get_inventory", "queue_show", "team_status", "tell_teammate"),
                Set.copyOf(toolNames(firstCrewRequest)));
        assertFalse(firstCrewRequest.messages().stream()
                .anyMatch(message -> message.text().contains("private owner detail")));

        reply.complete(calls("", call("read", "get_inventory"), call("forged", "assign_task")));

        assertEquals(List.of("get_inventory", "tell_teammate"), tools.executed);
        assertEquals(3, gateway.requests.size(), "one read and one answer request");
        assertEquals(List.of("tell_teammate"), toolNames(gateway.requests.getLast()));
        assertTrue(gateway.requests.getLast().messages().stream()
                .anyMatch(message ->
                        "read".equals(message.toolCallId()) && message.text().contains("ok get_inventory")));
        assertEquals(List.of("I heard you."), speaker.said, "crew talk cannot narrate to the owner");
        assertTrue(brain.activeTeammateQuestion().isEmpty());
    }

    @Test
    void aGoalTickReminderStartsWithTheTeamToolsAndChecksInOneCall() {
        tools.available.clear();
        tools.offers("team_status", "show_inventory", "get_inventory");
        List<String> ends = new ArrayList<>();
        brain.setObserver(new BrainObserver() {
            @Override
            public void onTurnEnd(long turn, String outcome) {
                ends.add(outcome);
            }
        });
        gateway.enqueue(calls("", call("check", "team_status")));
        gateway.enqueue(text("[silent]"));

        brain.post(new BrainEvent.GoalTick(
                "craft a stone axe",
                List.of(),
                List.of("Jadevale: 0/1 minecraft:stone_axe blocked — no stone axe"),
                true));

        List<String> first = toolNames(gateway.requests.getFirst());
        assertTrue(first.contains("team_status"), "a goal reminder carries TEAM on its first request: " + first);
        assertTrue(
                first.contains("show_inventory"),
                "a possesses criterion carries INVENTORY on its first request: " + first);
        String prompt = gateway.requests.getFirst().messages().stream()
                .map(Message::text)
                .filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.joining("\n"));
        assertTrue(prompt.contains("Jadevale"), "the reminder names the blocking teammate: " + prompt);
        assertTrue(prompt.contains("minecraft:stone_axe"), "the reminder names the blocked item: " + prompt);
        assertEquals(List.of("team_status"), tools.executed, "one team check call, no request_tools chain");
        assertEquals(2, gateway.requests.size(), "the check and the closing reply are two requests");
        assertFalse(brain.isThinking(), "the reminder turn ends after the check");
        assertFalse(ends.contains("step_limit"), "the reminder turn must not hit the step limit: " + ends);
    }

    @Test
    void aGoalTickWithoutAPossessionCriterionKeepsInventoryHidden() {
        tools.available.clear();
        tools.offers("team_status", "show_inventory");
        gateway.enqueue(text("[silent]"));

        brain.post(new BrainEvent.GoalTick(
                "craft a stone axe", List.of(), List.of("Jadevale: 0/1 minecraft:stone_axe blocked — no stone axe")));

        List<String> first = toolNames(gateway.requests.getFirst());
        assertTrue(first.contains("team_status"), first.toString());
        assertFalse(first.contains("show_inventory"), "no possessive criterion means no INVENTORY group: " + first);
    }

    @Test
    void anOrdinaryEventTurnDoesNotOpenTheTeamTools() {
        tools.available.clear();
        tools.offers("team_status", "show_inventory");
        gateway.enqueue(text("[silent]"));

        brain.post(new BrainEvent.WorldNotice("the furnace finished"));

        List<String> first = toolNames(gateway.requests.getFirst());
        assertFalse(first.contains("team_status"), "a plain event turn stays on its event groups: " + first);
        assertFalse(first.contains("show_inventory"), "a plain event turn stays on its event groups: " + first);
    }

    private static dev.friendai.agent.llm.model.ToolCall crewCall(String id, String message) {
        JsonObject args = new JsonObject();
        args.addProperty("name", "Ada");
        args.addProperty("message", message);
        return new dev.friendai.agent.llm.model.ToolCall(id, "tell_teammate", args, args.toString(), null);
    }

    @Test
    void aFollowUpCrewTurnCarriesTheExchangeContextAndAllowsOneClarification() {
        tools.offers("tell_teammate", "get_inventory");
        var said = new BrainEvent.TeammateSaid(
                new dev.friendai.foundation.companion.CompanionId(GUEST),
                "Ada",
                "How many logs should I bring?",
                44,
                true,
                List.of("You: Bring the wood.", "Ada: How many?"));
        gateway.enqueue(calls("", crewCall("clarify", "Eight logs.")));

        brain.post(said);

        String prompt = gateway.requests.getFirst().messages().stream()
                .map(Message::text)
                .filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.joining("\n"));
        assertTrue(prompt.contains("Bring the wood."), "earlier exchange context reaches the model: " + prompt);
        assertTrue(prompt.contains("How many?"), prompt);
        assertTrue(gateway.requests.getFirst().system().contains("expects_reply=true"), "clarification stays bounded");
        assertEquals(List.of("tell_teammate"), tools.executed);
        assertEquals(1, gateway.requests.size(), "one answer request, then the crew turn ends");
        assertFalse(brain.isThinking());
    }

    @Test
    void ownerSpeechPreemptsAPendingCrewTurn() {
        tools.offers("tell_teammate", "get_inventory");
        CompletableFuture<LlmResponse> crewReply = gateway.enqueuePending();
        brain.post(new BrainEvent.TeammateSaid(
                new dev.friendai.foundation.companion.CompanionId(GUEST), "Ada", "Can you help?", 45, true));
        gateway.enqueue(text("Yes, for you."));

        brain.post(said("Come here."));
        crewReply.complete(calls("", crewCall("late", "A late crew line.")));

        assertEquals(2, gateway.requests.size(), "the crew request was cancelled and the owner's request ran");
        assertTrue(
                gateway.requests.getLast().messages().stream()
                        .map(Message::text)
                        .filter(java.util.Objects::nonNull)
                        .anyMatch(text -> text.contains("Come here.")),
                "the owner turn took priority");
        assertTrue(tools.executed.isEmpty(), "the late crew line never ran");
        assertEquals(List.of("Yes, for you."), speaker.said);
    }

    @Test
    void ownerSpeechPreemptsARunningEventTurn() {
        List<String> ends = new ArrayList<>();
        List<String> discarded = new ArrayList<>();
        brain.setObserver(new BrainObserver() {
            @Override
            public void onTurnEnd(long turn, String outcome) {
                ends.add(outcome);
            }

            @Override
            public void onRequestDiscarded(long requestId, String reason) {
                discarded.add(reason);
            }
        });
        gateway.enqueue(calls("", call("e1", "stay")));
        CompletableFuture<LlmResponse> secondStep = gateway.enqueuePending();
        gateway.enqueue(text("On it."));

        brain.post(new BrainEvent.WorldNotice("the furnace finished"));
        assertEquals(2, gateway.requests.size(), "the event turn took its second step and now waits on the model");

        brain.post(said("Come here."));

        assertEquals(
                List.of("superseded", "delivered"),
                ends,
                "the event turn ended once through the generation path, then the owner turn answered");
        assertEquals(3, gateway.requests.size(), "the owner turn starts without waiting for the event turn's steps");
        String ownerRequest = lastUser(gateway.requests.get(2)).text();
        assertTrue(ownerRequest.contains("Come here."), ownerRequest);
        assertFalse(ownerRequest.contains("the furnace finished"), "the dropped reminder is not carried over");
        assertTrue(discarded.contains("stale_generation"), "the cancelled event request is recorded: " + discarded);

        secondStep.complete(calls("The furnace is done.", call("late", "stay")));
        assertEquals(List.of("On it."), speaker.said, "the late event response never speaks");
        assertEquals(List.of("stay"), tools.executed, "the late event response never runs work");
    }

    @Test
    void anOwnerLineKeepsAnEssentialRecoveryEventAfterThePlayerLine() {
        CompletableFuture<LlmResponse> eventReply = gateway.enqueuePending();
        gateway.enqueue(text("On my way."));

        brain.post(new BrainEvent.TaskFinished(7, "go_to", false, "no safe route"));
        brain.post(said("Come here."));

        assertEquals(2, gateway.requests.size(), "the owner turn starts at once");
        String ownerRequest = lastUser(gateway.requests.get(1)).text();
        assertTrue(ownerRequest.contains("[Steve (owner)]: Come here."), ownerRequest);
        assertTrue(
                ownerRequest.contains("no safe route"), "the failed step still reaches the next turn: " + ownerRequest);
        assertTrue(
                ownerRequest.indexOf("Come here.") < ownerRequest.indexOf("no safe route"),
                "the player line comes before the kept recovery report: " + ownerRequest);
        eventReply.complete(text("done"));
        assertEquals(List.of("On my way."), speaker.said);
    }

    @Test
    void aGuestLineNeverPreemptsARunningEventTurn() {
        List<String> ends = new ArrayList<>();
        brain.setObserver(new BrainObserver() {
            @Override
            public void onTurnEnd(long turn, String outcome) {
                ends.add(outcome);
            }
        });
        CompletableFuture<LlmResponse> eventReply = gateway.enqueuePending();
        gateway.enqueue(text("Hello Bob."));
        brain.post(new BrainEvent.WorldNotice("the furnace finished"));

        brain.post(guest("hello"));

        assertTrue(brain.isThinking(), "the event turn keeps running for a guest line");
        assertEquals(1, gateway.requests.size());
        assertTrue(ends.isEmpty());
        eventReply.complete(text("The furnace is done."));
        assertFalse(ends.contains("superseded"), "the guest line did not supersede the event turn: " + ends);
        assertEquals(List.of("The furnace is done.", "Hello Bob."), speaker.said);
    }

    @Test
    void anOversizedCrewAnswerGetsOneCorrectiveRound() {
        tools.offers("tell_teammate", "get_inventory");
        tools.results
                .computeIfAbsent("tell_teammate", name -> new java.util.ArrayDeque<>())
                .add(ToolResult.error("a teammate message must be 1-200 characters"));
        tools.results.get("tell_teammate").add(ToolResult.ok("told Ada"));
        gateway.enqueue(calls("", crewCall("long", "x".repeat(201))));
        gateway.enqueue(calls("", crewCall("short", "Three logs.")));

        brain.post(new BrainEvent.TeammateSaid(
                new dev.friendai.foundation.companion.CompanionId(GUEST), "Ada", "Do you have logs?", 42, true));

        assertEquals(2, gateway.requests.size(), "the rejected line is followed by one corrective request");
        assertEquals(List.of("tell_teammate", "tell_teammate"), tools.executed);
        Message rejected = gateway.requests.get(1).messages().stream()
                .filter(message -> message.role() == Role.TOOL && "long".equals(message.toolCallId()))
                .findFirst()
                .orElseThrow();
        assertTrue(rejected.text().contains("1-200 characters"), rejected.text());
        assertTrue(brain.activeTeammateQuestion().isEmpty(), "the answered question is closed");
        assertTrue(speaker.said.isEmpty(), "crew talk cannot narrate to the owner");
    }

    @Test
    void aPermanentlyInvalidCrewAnswerEndsBoundedAndSilent() {
        tools.offers("tell_teammate", "get_inventory");
        tools.results
                .computeIfAbsent("tell_teammate", name -> new java.util.ArrayDeque<>())
                .add(ToolResult.error("a teammate message must be 1-200 characters"));
        tools.results.get("tell_teammate").add(ToolResult.error("a teammate message must be 1-200 characters"));
        tools.results.get("tell_teammate").add(ToolResult.error("a teammate message must be 1-200 characters"));
        gateway.enqueue(calls("", crewCall("one", "a".repeat(201))));
        gateway.enqueue(calls("", crewCall("two", "b".repeat(201))));
        gateway.enqueue(calls("", crewCall("three", "c".repeat(201))));

        brain.post(new BrainEvent.TeammateSaid(
                new dev.friendai.foundation.companion.CompanionId(GUEST), "Ada", "Do you have logs?", 42, true));

        assertEquals(2, gateway.requests.size(), "the corrective step is spent at most once");
        assertEquals(List.of("tell_teammate", "tell_teammate"), tools.executed);
        assertFalse(brain.isThinking(), "the crew turn ended");
        assertTrue(brain.activeTeammateQuestion().isEmpty(), "no valid answer was delivered");
        assertTrue(speaker.said.isEmpty(), "crew talk cannot narrate to the owner");
    }

    @Test
    void anAssignmentTurnAnswersOnceInTheWorkersOwnWords() {
        tools.offers("tell_teammate", "assign_task", "get_inventory");
        gateway.enqueue(calls("", call("answer", "tell_teammate"), call("second-message", "tell_teammate")));
        List<BrainEvent.AssignmentGiven> missing = new ArrayList<>();
        brain.setObserver(new BrainObserver() {
            @Override
            public void onCrewAssignmentReplyMissing(BrainEvent.AssignmentGiven assignment) {
                missing.add(assignment);
            }
        });
        var assignment = new BrainEvent.AssignmentGiven(
                new dev.friendai.foundation.companion.CompanionId(GUEST), "Ada", "your share of the crew order");
        brain.post(assignment);

        assertEquals(1, gateway.requests.size(), "the assignment is one provider turn");
        var request = gateway.requests.getFirst();
        assertEquals(List.of("tell_teammate"), toolNames(request));
        assertTrue(request.system().contains("assigned you"), request.system());
        assertTrue(request.system().contains("Ada"), request.system());
        assertTrue(request.system().contains("your share of the crew order"), request.system());
        assertEquals(List.of("tell_teammate"), tools.executed, "only one reply is allowed");
        assertTrue(missing.isEmpty(), "a delivered line needs no fallback");
        assertTrue(speaker.said.isEmpty(), "crew talk never narrates to the owner");
        assertFalse(brain.isThinking());
    }

    @Test
    void anAssignmentWithoutAProviderLineFallsBackOnce() {
        List<BrainEvent.AssignmentGiven> missing = new ArrayList<>();
        brain.setObserver(new BrainObserver() {
            @Override
            public void onCrewAssignmentReplyMissing(BrainEvent.AssignmentGiven assignment) {
                missing.add(assignment);
            }
        });
        var assignment = new BrainEvent.AssignmentGiven(
                new dev.friendai.foundation.companion.CompanionId(GUEST), "Ada", "a queued task");
        gateway.enqueue(text("I have nothing to add."));
        brain.post(assignment);
        assertEquals(1, missing.size(), "silent text-only crew turn falls back once");
        assertEquals(assignment, missing.getFirst());

        gateway.enqueueFailure(new LlmException(LlmErrorKind.AUTH, "bad key"));
        brain.post(assignment);
        assertEquals(2, missing.size(), "a provider error also falls back once");
        assertFalse(brain.isThinking());
    }

    @Test
    void aCrewOpeningIsOneShortDirectedTurnAndCanBeMuted() {
        var chatter = new java.util.concurrent.atomic.AtomicBoolean(true);
        brain.setAllowRoutineSpeech(chatter::get);
        tools.offers("tell_teammate", "get_inventory");
        var opening = new BrainEvent.TeammateOpening(
                new dev.friendai.foundation.companion.CompanionId(GUEST), "Ada", "Ask about the tools.");
        CompletableFuture<LlmResponse> reply = gateway.enqueuePending();
        brain.post(opening);

        assertEquals(Optional.of(opening), brain.activeTeammateOpening());
        assertEquals(List.of("tell_teammate"), toolNames(gateway.requests.getFirst()));
        reply.complete(calls("", call("greeting", "tell_teammate"), call("second-message", "tell_teammate")));

        assertEquals(List.of("tell_teammate"), tools.executed);
        assertEquals(1, gateway.requests.size());
        assertTrue(brain.activeTeammateOpening().isEmpty());
        assertTrue(speaker.said.isEmpty());

        chatter.set(false);
        brain.post(opening);
        assertEquals(1, gateway.requests.size(), "a muted opener does not spend a provider request");
    }

    @Test
    void aCrewAnswerIsPassiveAndIsKeptOutOfPublicDialogue() {
        brain.post(new BrainEvent.TeammateSaid(
                new dev.friendai.foundation.companion.CompanionId(GUEST), "Ada", "I have three logs.", 43, false));
        assertTrue(gateway.requests.isEmpty(), "an answer cannot open another crew turn");

        gateway.enqueue(text("Sure."));
        brain.post(said("Do we have supplies?"));
        assertFalse(gateway.requests.getFirst().system().contains("I have three logs."));

        gateway.enqueue(text("I'll check what we can use."));
        brain.post(new BrainEvent.PlayerSaid(OWNER, "Steve", "What did Ada say?", BrainEvent.Source.VOICE));
        assertTrue(gateway.requests.getLast().system().contains("I have three logs."));
    }

    @Test
    void anAnsweredQuestionWakesTheAskerOnceAndExpiresAsVerifiedContext() {
        // The answer arrives on the asker's brain marked answersQuestion, outside any owner-initiated private turn.
        gateway.enqueue(text("[silent]"));
        brain.post(new BrainEvent.TeammateSaid(
                new dev.friendai.foundation.companion.CompanionId(GUEST),
                "Ada",
                "There are spruce trees by the river at 30 70 12.",
                700,
                false,
                List.of(),
                true));
        assertEquals(1, gateway.requests.size(), "an answer to the asker's own question wakes one turn");
        String woke = gateway.requests.getFirst().system();
        assertTrue(woke.contains("spruce trees by the river"), "the grounded answer reaches the asker: " + woke);
        assertTrue(woke.contains("Verify it before using"), "it stays context only, not authority: " + woke);

        // Within the context window another turn still sees it; after it expires the stale answer is gone.
        gateway.enqueue(text("Heading for the trees."));
        brain.post(said("Find some wood."));
        assertTrue(gateway.requests.getLast().system().contains("spruce trees by the river"));
        scheduler.advance(60_001L);
        gateway.enqueue(text("Nothing stale."));
        brain.post(said("Anything else?"));
        assertFalse(
                gateway.requests.getLast().system().contains("spruce trees by the river"),
                "an expired teammate answer is not shown on a much later turn");
    }

    @Test
    void quietPreferenceSuppressesAnInFlightSocialReplyButAnswersThePlayer() {
        var chatter = new java.util.concurrent.atomic.AtomicBoolean(true);
        brain.setAllowRoutineSpeech(chatter::get);
        CompletableFuture<LlmResponse> socialResponse = gateway.enqueuePending();
        gateway.enqueue(text("I'll wait here."));

        brain.post(social());
        chatter.set(false);
        socialResponse.complete(text("The light is good today."));
        brain.post(said("Will you wait here?"));

        assertEquals(List.of("I'll wait here."), speaker.said);
    }

    @Test
    void aReplyDeliveredBeforeTheCeilingIsNotRepeated() {
        maxSteps = 1;
        List<String> ends = new ArrayList<>();
        brain.setObserver(new BrainObserver() {
            @Override
            public void onTurnEnd(long turn, String outcome) {
                ends.add(outcome);
            }
        });
        gateway.enqueue(calls("Working on it.", call("c1", "stay")));

        brain.post(said("stay"));

        assertEquals(List.of("step_limit"), ends, "the turn still ends once, at the ceiling");
        assertEquals(List.of("Working on it."), speaker.said);
        assertTrue(speaker.messages.isEmpty(), "a turn that already spoke keeps its silence at the ceiling");
    }

    @Test
    void aSilentAnswerStillLeavesOneTerminalRecord() {
        List<String> ends = new ArrayList<>();
        brain.setObserver(new BrainObserver() {
            @Override
            public void onTurnEnd(long turn, String outcome) {
                ends.add(outcome);
            }
        });
        gateway.enqueue(text("[silent]"));

        brain.post(said("just checking in"));

        assertEquals(List.of("silent"), ends, "a silent turn is still a started turn");
        assertTrue(speaker.messages.isEmpty(), "silence is the answer here, not a fallback line");
    }

    @Test
    void errorIsReportedAndBrainRecovers() {
        List<String> errors = new ArrayList<>();
        List<String> suppressed = new ArrayList<>();
        brain.setObserver(new BrainObserver() {
            @Override
            public void onError(Throwable error) {
                errors.add(error.getClass().getSimpleName());
            }

            @Override
            public void onReplySuppressed(String reason) {
                suppressed.add(reason);
            }
        });
        gateway.enqueueFailure(new LlmException(LlmErrorKind.AUTH, "bad key"));
        brain.post(said("hi"));
        assertTrue(speaker.errors.isEmpty(), "provider errors stay out of chat");
        assertTrue(speaker.messages.isEmpty());
        assertEquals(1, errors.size(), "the observer records the provider error");
        assertTrue(suppressed.contains("provider_error"), suppressed.toString());
        gateway.enqueue(text("back"));
        brain.post(said("again"));
        assertEquals(List.of("back"), speaker.said);
    }

    @Test
    void aTruncatedBatchRunsNoCallAndLetsTheNextTurnStart() {
        routedToolbox(false);
        List<String> ends = new ArrayList<>();
        brain.setObserver(new BrainObserver() {
            @Override
            public void onTurnEnd(long turn, String outcome) {
                ends.add(outcome);
            }
        });
        gateway.enqueue(truncated("", call("m1", "mine_blocks")));
        gateway.enqueue(text("Ready when you are."));

        brain.post(said("gather some stone"));
        assertEquals(List.of(), tools.executed, "the decoded prefix of a cut-off batch never touches the world");
        assertEquals(List.of("truncated"), ends, "truncation is the turn's one terminal record");
        assertTrue(speaker.errors.isEmpty(), "a cut reply posts no fixed chat notice");
        assertTrue(speaker.messages.isEmpty());
        assertTrue(speaker.said.isEmpty(), "a cut reply is not spoken as an answer");
        assertEquals(1, gateway.requests.size(), "no second request is spent on the cut reply");

        brain.post(said("where are you?"));
        assertEquals(List.of("Ready when you are."), speaker.said, "the next owner line starts cleanly");
        assertEquals(2, gateway.requests.size());
        assertTrue(
                gateway.requests.get(1).messages().stream()
                        .noneMatch(message -> message.role() == Role.ASSISTANT
                                && !message.toolCalls().isEmpty()),
                "a call from the cut reply is not remembered: "
                        + gateway.requests.get(1).messages());
    }

    @Test
    void aTruncatedTextReplyIsNotSpokenAndIsNotRememberedAsAnAnswer() {
        gateway.enqueue(truncated("I started by breaking the"));
        gateway.enqueue(text("Right here."));

        brain.post(said("where are you?"));
        assertTrue(speaker.said.isEmpty(), "half a sentence is not an answer: " + speaker.said);
        assertTrue(speaker.errors.isEmpty(), "a cut reply posts no fixed chat notice");
        assertTrue(speaker.messages.isEmpty());

        brain.post(said("where are you?"));
        assertEquals(List.of("Right here."), speaker.said);
        assertTrue(
                gateway.requests.get(1).messages().stream().noneMatch(message -> message.role() == Role.ASSISTANT),
                "the cut text never enters the transcript");
    }

    @Test
    void cooldownDelaysNextTurn() {
        cooldown = 500;
        gateway.enqueue(text("one"));
        gateway.enqueue(text("two"));
        brain.post(said("a"));
        brain.post(said("b"));
        assertEquals(1, gateway.requests.size());
        scheduler.advance(499);
        assertEquals(1, gateway.requests.size());
        scheduler.advance(1);
        assertEquals(2, gateway.requests.size());
    }

    @Test
    void systemPromptHasFreshPerception() {
        gateway.enqueue(text("a"));
        gateway.enqueue(text("b"));
        brain.post(said("1"));
        perceptionText = "state-2";
        brain.post(said("2"));
        assertTrue(gateway.requests.get(0).system().contains("state-1"));
        assertTrue(gateway.requests.get(1).system().contains("state-2"));
    }

    @Test
    void toolCallsCarryTheTurnCaller() {
        gateway.enqueue(calls("", call("c1", "stay")));
        gateway.enqueue(text("ok"));
        brain.post(guest("stay"));
        assertEquals(List.of(AccessLevel.GUEST), tools.executeAccess);
    }

    @Test
    void memoryBlockFollowsTurnCaller() {
        brain = new CompanionBrain(
                () -> new Persona("Friendai", "friendly", "auto"),
                () -> new BrainSettings(maxSteps, 30, cooldown, guestCooldown),
                () -> gatewaySupplier.get(),
                tools,
                () -> perceptionText,
                speaker,
                scheduler,
                AccessResolver.of(OWNER, trusted::contains),
                caller -> "MEM:" + caller.access().label());
        gateway.enqueue(text("guest reply"));
        gateway.enqueue(text("owner reply"));
        brain.post(guest("hi"));
        assertTrue(gateway.requests.get(0).system().contains("MEM:guest"));
        brain.post(said("hi"));
        assertTrue(gateway.requests.get(1).system().contains("MEM:owner"));
    }

    @Test
    void anAutomaticEventTurnRetrievesFromTheGoalAndEventText() {
        dev.friendai.features.memory.MemoryBook book = new dev.friendai.features.memory.MemoryBook();
        book.ensurePlayer(OWNER, "Steve");
        book.addFact(
                dev.friendai.features.memory.Subject.WORLD,
                dev.friendai.features.memory.Category.NOTE,
                "The oak forest is north of the village",
                OWNER,
                "Steve",
                1,
                dev.friendai.features.memory.MemoryLimits.DEFAULTS);
        dev.friendai.features.memory.retrieval.MemoryRetrieval.Settings retrieval =
                new dev.friendai.features.memory.retrieval.MemoryRetrieval.Settings(true, 4, 600);
        dev.friendai.features.memory.retrieval.RetrievalCache cache =
                new dev.friendai.features.memory.retrieval.RetrievalCache();
        brain = new CompanionBrain(
                () -> new Persona("Friendai", "friendly", "auto"),
                () -> new BrainSettings(maxSteps, 30, cooldown, guestCooldown),
                () -> gatewaySupplier.get(),
                tools,
                () -> perceptionText,
                speaker,
                scheduler,
                AccessResolver.of(OWNER, trusted::contains),
                new MemorySource() {
                    @Override
                    public String describe(dev.friendai.execution.tool.Caller caller) {
                        return "";
                    }

                    @Override
                    public String describe(dev.friendai.execution.tool.Caller caller, String playerText) {
                        String text = dev.friendai.features.memory.retrieval.MemoryRetrieval.lookup(
                                        book, OWNER, caller, playerText, retrieval, cache, null)
                                .text();
                        return text.isEmpty() ? "Memory: nothing relevant to this line." : text;
                    }
                });
        gateway.enqueue(text("ok"));

        brain.post(new BrainEvent.GoalTick("gather logs from the oak forest", List.of("collect logs")));

        String system = gateway.requests.get(0).system();
        assertTrue(system.contains("The oak forest is north of the village"), system);
        assertFalse(system.contains("nothing relevant to this line"), system);
    }

    @Test
    void socialPromptSourceReachesThePromptWithoutAMemoryBlock() {
        brain.setSocialPromptSource(caller -> "TONE:" + caller.access().label());
        gateway.enqueue(text("ok"));
        brain.post(said("hi"));
        String system = gateway.requests.get(0).system();
        assertTrue(system.contains("TONE:owner"), system);
        assertFalse(system.contains("Facts marked \"from\""), system);
    }

    /** A memory source that records the query it was given, so a test can see what retrieval would search for. */
    private void recordMemoryQueries(List<String> queries) {
        brain = new CompanionBrain(
                () -> new Persona("Friendai", "friendly", "auto"),
                () -> new BrainSettings(maxSteps, 30, cooldown, guestCooldown),
                () -> gatewaySupplier.get(),
                tools,
                () -> perceptionText,
                speaker,
                scheduler,
                AccessResolver.of(OWNER, trusted::contains),
                new MemorySource() {
                    @Override
                    public String describe(dev.friendai.execution.tool.Caller caller) {
                        return "";
                    }

                    @Override
                    public String describe(dev.friendai.execution.tool.Caller caller, String playerText) {
                        queries.add(playerText);
                        return "MEM";
                    }
                });
    }

    @Test
    void anEventOnlyRecoveryTurnAsksMemoryAboutTheGoalAndItsBlocker() {
        List<String> queries = new ArrayList<>();
        recordMemoryQueries(queries);
        brain.setGoalSource(caller -> new dev.friendai.agent.goal.GoalView(
                "gather 12 iron ore", List.of("12 iron ore"), "plan 4 running", "", RiskClass.CAREFUL));
        gateway.enqueue(text("I need a stone pickaxe first."));
        brain.post(new BrainEvent.TaskFinished(7, "mine_blocks", false, "no pickaxe in the inventory"));

        assertEquals(1, queries.size());
        assertTrue(queries.get(0).contains("gather 12 iron ore"), queries.get(0));
        assertTrue(queries.get(0).contains("no pickaxe in the inventory"), queries.get(0));
        assertTrue(
                queries.get(0).length() <= 400,
                "a recovery query is bounded: " + queries.get(0).length());
        assertTrue(gateway.requests.get(0).system().contains("MEM"));
    }

    @Test
    void aLongToolTurnKeepsItsOrderThroughAFailureInjection() {
        brain = new CompanionBrain(
                () -> new Persona("Friendai", "friendly", "auto"),
                () -> new BrainSettings(maxSteps, 4, cooldown, guestCooldown),
                () -> gatewaySupplier.get(),
                tools,
                () -> perceptionText,
                speaker,
                scheduler,
                AccessResolver.of(OWNER, trusted::contains));
        gateway.enqueue(calls("", call("c1", "stay")));
        CompletableFuture<LlmResponse> pending = gateway.enqueuePending();
        gateway.enqueue(text("I need a stone pickaxe."));

        brain.post(said("mine everything"));
        brain.post(new BrainEvent.TaskFinished(7, "mine_blocks", false, "no pickaxe in the inventory"));
        pending.complete(text("I keep mining."));

        List<Message> recovery =
                gateway.requests.get(gateway.requests.size() - 1).messages();
        assertEquals(Role.USER, recovery.getFirst().role(), recovery.toString());
        assertTrue(recovery.getFirst().text().contains("mine everything"), recovery.toString());
        assertTrue(
                recovery.stream()
                        .anyMatch(m -> m.role() == Role.TOOL && m.toolCallId().equals("c1")),
                "the pre-failure tool exchange stays: " + recovery);
        assertTrue(
                recovery.stream().anyMatch(m -> m.text().contains("no pickaxe in the inventory")),
                "the injected failure outcome is present: " + recovery);
    }

    @Test
    void aFailureDuringARequestReAsksMemoryAboutTheBlockerNotOnlyTheOrder() {
        List<String> queries = new ArrayList<>();
        recordMemoryQueries(queries);
        CompletableFuture<LlmResponse> pending = gateway.enqueuePending();
        gateway.enqueue(text("I will look elsewhere."));
        brain.post(said("collect iron ore"));
        brain.post(new BrainEvent.TaskFinished(7, "mine_blocks", false, "no pickaxe in the inventory"));

        assertEquals("collect iron ore", queries.get(0), "the first request asks about the order alone");

        pending.complete(text("The cave wall is too hard."));
        assertEquals(2, gateway.requests.size());
        assertEquals(2, queries.size());
        assertTrue(queries.get(1).contains("collect iron ore"), queries.get(1));
        assertTrue(queries.get(1).contains("no pickaxe in the inventory"), queries.get(1));
    }

    @Test
    void perceptionReceivesTheTurnCaller() {
        java.util.List<dev.friendai.execution.tool.Caller> seen = new java.util.ArrayList<>();
        brain = new CompanionBrain(
                () -> new Persona("Friendai", "friendly", "auto"),
                () -> new BrainSettings(maxSteps, 30, cooldown, guestCooldown),
                () -> gatewaySupplier.get(),
                tools,
                new PerceptionSource() {
                    @Override
                    public String describe() {
                        return "no-caller";
                    }

                    @Override
                    public String describe(dev.friendai.execution.tool.Caller caller) {
                        seen.add(caller);
                        return "VIEW-FOR-" + caller.name();
                    }
                },
                speaker,
                scheduler,
                AccessResolver.of(OWNER, trusted::contains));
        trusted.add(GUEST);
        gateway.enqueue(text("ok"));
        brain.post(guest("look"));
        assertFalse(seen.isEmpty());
        assertEquals(
                new dev.friendai.execution.tool.Caller(GUEST, "Bob", AccessLevel.TRUSTED), seen.get(seen.size() - 1));
        assertTrue(gateway.requests.get(0).system().contains("VIEW-FOR-Bob"));
        assertFalse(gateway.requests.get(0).system().contains("no-caller"));
    }

    @Test
    void gatewaySupplierReadEachTurn() {
        FakeGateway other = new FakeGateway();
        gateway.enqueue(text("a"));
        other.enqueue(text("b"));
        brain.post(said("1"));
        gatewaySupplier = () -> other;
        brain.post(said("2"));
        assertEquals(1, gateway.requests.size());
        assertEquals(1, other.requests.size());
    }

    @Test
    void replyIsAddressedToTheTurnCaller() {
        gateway.enqueue(text("Hi"));
        brain.post(said("hi"));
        assertEquals(List.of(OWNER), speaker.addressees);
    }

    @Test
    void guestReplyIsAddressedToTheGuest() {
        gateway.enqueue(text("Hello"));
        brain.post(guest("hi"));
        assertEquals(List.of(GUEST), speaker.addressees);
    }

    @Test
    void eventTurnCanStaySilent() {
        gateway.enqueue(text(ReplyGuard.SILENT));
        brain.post(new BrainEvent.TaskFinished(1, "mine_blocks", true, "mined 3 logs"));
        assertTrue(speaker.said.isEmpty());
        assertTrue(gateway.requests.get(0).system().contains("This turn: task events or world notices"));
        assertFalse(brain.isThinking());
    }

    @Test
    void silentTurnIsRememberedAsSentinel() {
        gateway.enqueue(text(ReplyGuard.SILENT));
        brain.post(new BrainEvent.TaskFinished(1, "mine_blocks", true, "mined 3 logs"));
        gateway.enqueue(text("Hi"));
        brain.post(said("hello"));
        Message assistant = gateway.requests.get(1).messages().stream()
                .filter(m -> m.role() == Role.ASSISTANT)
                .findFirst()
                .orElseThrow();
        assertEquals(ReplyGuard.SILENT, assistant.text());
    }

    @Test
    void proseWithheldAfterAFailedCallIsNeverRememberedAsSpoken() {
        routedToolbox(true);
        gateway.enqueue(calls("On my way to gather the stone.", call("m1", "stay")));
        gateway.enqueue(text("I could not gather the stone: no pickaxe here."));
        tools.results.put("stay", new java.util.ArrayDeque<>(List.of(ToolResult.error("no pickaxe here"))));

        brain.post(said("gather some stone"));
        assertFalse(
                speaker.said.contains("On my way to gather the stone."),
                "a claim made before a refusal is not delivered: " + speaker.said);

        FakeGateway.Request next = gateway.requests.get(1);
        Message assistant = next.messages().stream()
                .filter(m -> m.role() == Role.ASSISTANT && !m.toolCalls().isEmpty())
                .findFirst()
                .orElseThrow();
        assertEquals(ReplyGuard.SILENT, assistant.text(), "the withheld claim does not come back as delivered prose");
        assertEquals(
                List.of("m1"), assistant.toolCalls().stream().map(c -> c.id()).toList(), "the envelope stays");
        assertEquals(
                List.of("m1"),
                toolResults(next).stream().map(Message::toolCallId).toList(),
                "one ordered result per call");
        assertTrue(
                toolResults(next).getFirst().text().contains("no pickaxe here"),
                toolResults(next).getFirst().text());
    }

    @Test
    void proseDeliveredWithASuccessfulCallStaysInTheHistory() {
        routedToolbox(true);
        gateway.enqueue(calls("Heading out now.", call("m1", "stay")));
        gateway.enqueue(text("Done."));

        brain.post(said("gather some stone"));

        assertTrue(speaker.said.contains("Heading out now."), speaker.said.toString());
        Message assistant = gateway.requests.get(1).messages().stream()
                .filter(m -> m.role() == Role.ASSISTANT && !m.toolCalls().isEmpty())
                .findFirst()
                .orElseThrow();
        assertEquals("Heading out now.", assistant.text(), "a line the owner heard stays in the conversation");
    }

    private static BrainEvent social(String... happenings) {
        return new BrainEvent.SocialOpening(
                BrainEvent.SocialOpening.Urgency.ORDINARY, List.of(happenings), "How was the trip?", true);
    }

    @Test
    void aSocialTurnOffersTheModelNoTools() {
        routedToolbox(false);
        gateway.enqueue(text("The light is good today."));
        brain.post(social());

        assertTrue(gateway.requests.get(0).tools().isEmpty(), "a social turn must not offer a tool");
        assertEquals(List.of("The light is good today."), speaker.said);
        assertTrue(tools.executed.isEmpty(), tools.executed.toString());
    }

    @Test
    void aCasualOpeningCarriesItsKindAndStillOffersNoTools() {
        routedToolbox(false);
        gateway.enqueue(text("The light is good today."));
        brain.post(new BrainEvent.SocialOpening(
                BrainEvent.SocialOpening.Urgency.ORDINARY,
                List.of(),
                "make one short observation about the verified surroundings: plains biome, day",
                false,
                dev.friendai.features.social.OwnerConversation.Kind.SMALL_OBSERVATION));

        assertEquals(1, gateway.requests.size());
        assertTrue(gateway.requests.get(0).tools().isEmpty(), "a casual owner line still offers no tools");
        String prompt = lastUser(gateway.requests.get(0)).text();
        assertTrue(prompt.contains("[event] social"), prompt);
        assertTrue(prompt.contains("Kind: one small observation"), prompt);
        assertTrue(prompt.contains("no logs, task reports or diagnostics"), prompt);
        assertTrue(prompt.contains("plains biome, day"), prompt);
    }

    @Test
    void aSocialOpeningBatchedWithAWorkReportKeepsItsTools() {
        routedToolbox(false);
        CompletableFuture<LlmResponse> running = gateway.enqueuePending();
        brain.post(said("hi"));
        brain.post(social());
        brain.post(new BrainEvent.PlanBlocked(3, "stone kit", 1, "obtain_item", "no pickaxe here", 2));
        gateway.enqueue(text("On it."));
        running.complete(text("Hi"));

        assertEquals(2, gateway.requests.size());
        assertFalse(
                toolNames(gateway.requests.get(1)).isEmpty(),
                "asked to repair a plan, the model must be able to call queue_edit");
    }

    @Test
    void aSocialOpeningWithFinishedWorkStillSendsNoSchema() {
        routedToolbox(false);
        CompletableFuture<LlmResponse> running = gateway.enqueuePending();
        brain.post(said("hi"));
        brain.post(social());
        brain.post(new BrainEvent.TaskFinished(7, "mine_blocks", true, "mined 3 logs"));
        gateway.enqueue(text("Nice."));
        running.complete(text("Hi"));

        assertEquals(2, gateway.requests.size());
        assertTrue(toolNames(gateway.requests.get(1)).isEmpty(), "chatter about finished work spends no schema");
    }

    @Test
    void aToolCallTypedIntoTheReplyIsNeverDelivered() {
        gateway.enqueue(text("\n\n<tool_calls>\n<invoke name=\"find_trees\">\n<parameter name=\"radius\">32</parameter>"
                + "\n</invoke>\n</tool_calls>"));
        brain.post(social());

        assertTrue(speaker.said.isEmpty(), speaker.said.toString());
        assertTrue(speaker.addressees.isEmpty(), speaker.addressees.toString());
        assertFalse(brain.isThinking());
    }

    @Test
    void aSilentSocialReplySaysAndSpeaksNothing() {
        gateway.enqueue(text(ReplyGuard.SILENT));
        brain.post(new BrainEvent.SocialOpening(
                BrainEvent.SocialOpening.Urgency.HIGH, List.of("you died to a creeper"), "", false));

        assertTrue(speaker.said.isEmpty(), speaker.said.toString());
        assertTrue(speaker.addressees.isEmpty(), "nothing was spoken to anyone: " + speaker.addressees);
        assertFalse(brain.isThinking());
    }

    @Test
    void aFailedSocialRequestLeavesTheQueuedJobAlone() {
        CompletableFuture<LlmResponse> pending = gateway.enqueuePending();
        gateway.enqueue(text("Back to work."));
        brain.post(social());
        brain.post(new BrainEvent.TaskFinished(7, "mine_blocks", true, "mined 3 logs"));
        assertEquals(1, gateway.requests.size(), "the queued job waits behind the running social turn");

        pending.completeExceptionally(new LlmException(LlmErrorKind.AUTH, "bad key"));

        assertEquals(2, gateway.requests.size(), "the queued job still gets its turn");
        Message user = lastUser(gateway.requests.get(1));
        assertTrue(user.text().contains("task #7"), "the queued job reached the model: " + user.text());
        assertTrue(user.text().contains("mined 3 logs"), user.text());
        assertEquals(List.of("Back to work."), speaker.said);
        assertFalse(brain.isThinking());
    }

    @Test
    void playerTurnKeepsCoordinatesWhenAsked() {
        gateway.enqueue(text("The hive is at 1279 68 358."));
        brain.post(said("where is the hive?"));
        assertEquals(List.of("The hive is at 1279 68 358."), speaker.said);
    }

    @Test
    void playerTurnWithoutQuestionStripsCoordinates() {
        gateway.enqueue(text("The hive is nearby (1279 68 358)."));
        brain.post(said("hello"));
        assertEquals(List.of("The hive is nearby."), speaker.said);
    }

    @Test
    void guestQuestionDoesNotUnlockOwnerEventCoordinates() {
        gateway.enqueue(text("I don't know."));
        brain.post(guest("where is the hive?"));
        gateway.enqueue(text("The hive is nearby (1279 68 358)."));
        brain.post(new BrainEvent.TaskFinished(1, "explore", true, "found the hive"));
        assertEquals(List.of("I don't know.", "The hive is nearby."), speaker.said);
    }

    @Test
    void eventTurnBeforeAnyPlayerMessageHasNoCoordinates() {
        gateway.enqueue(text("A hive appeared at 1279 68 358."));
        brain.post(new BrainEvent.WorldNotice("a hive appeared"));
        assertEquals(List.of("A hive appeared."), speaker.said);
    }

    @Test
    void ownerWhereQuestionUnlocksCoordinatesInALaterEventTurn() {
        gateway.enqueue(text("ok"));
        brain.post(said("where is the hive?"));
        gateway.enqueue(text("The hive is at 1279 68 358."));
        brain.post(new BrainEvent.TaskFinished(1, "explore", true, "found the hive"));
        assertEquals(List.of("ok", "The hive is at 1279 68 358."), speaker.said);
    }

    @Test
    void ownerWhereQuestionExpiresAfterTheWindow() {
        gateway.enqueue(text("ok"));
        brain.post(said("where is the hive?"));
        scheduler.advance(121_000);
        gateway.enqueue(text("The hive is at 1279 68 358."));
        brain.post(new BrainEvent.TaskFinished(1, "explore", true, "found the hive"));
        assertEquals(List.of("ok", "The hive is."), speaker.said);
    }

    @Test
    void directAnswerIsNeverSuppressedAsARepeat() {
        gateway.enqueue(text("Done."));
        brain.post(said("do it"));
        gateway.enqueue(text("Done."));
        brain.post(said("do it again"));
        assertEquals(List.of("Done.", "Done."), speaker.said);
    }

    @Test
    void aPartialHandoverStaysGroundedInHistoryForAFollowUpQuestion() {
        TaskWorkResult partial = new TaskWorkResult(
                List.of(new TaskWorkResult.Line("minecraft:wheat", 8, 3, TaskWorkResult.Evidence.HANDED_OVER)),
                "partial",
                "",
                "bring the remaining 5 wheat");
        gateway.enqueue(text("I delivered 3 of the 8 wheat."));
        brain.post(new BrainEvent.TaskFinished(
                4, 0, 0, "give_items", true, "handed over 3 wheat", "", Optional.of(partial)));
        assertTrue(
                lastUser(gateway.requests.getFirst()).text().contains("minecraft:wheat handed_over=3/8 remaining=5"),
                lastUser(gateway.requests.getFirst()).text());

        gateway.enqueue(text("Three of the eight, so five are still with me."));
        brain.post(said("how many wheat did you hand over?"));
        String followUp = gateway.requests.getLast().messages().toString();
        assertTrue(followUp.contains("minecraft:wheat handed_over=3/8 remaining=5"), followUp);
        assertEquals(
                List.of("I delivered 3 of the 8 wheat.", "Three of the eight, so five are still with me."),
                speaker.said);
    }

    @Test
    void failedHandoverKeepsItsBlockerAndMeasuredShortfallInTheOutcome() {
        TaskWorkResult failed = new TaskWorkResult(
                List.of(new TaskWorkResult.Line("minecraft:bread", 5, 0, TaskWorkResult.Evidence.HANDED_OVER)),
                "blocked",
                "the owner is offline",
                "wait for the owner to return");
        gateway.enqueue(text("I could not hand over the bread."));
        brain.post(new BrainEvent.TaskFinished(
                5, 0, 0, "give_items", false, "owner out of reach", "", Optional.of(failed)));
        String event = lastUser(gateway.requests.getFirst()).text();
        assertTrue(event.contains("give_items failed:"), event);
        assertTrue(event.contains("minecraft:bread handed_over=0/5 remaining=5"), event);
        assertTrue(event.contains("blocker=the owner is offline"), event);
        assertTrue(event.contains("next=wait for the owner to return"), event);
    }

    @Test
    void repeatedEventReplyIsSpokenOnce() {
        gateway.enqueue(text("Done."));
        brain.post(new BrainEvent.TaskFinished(1, "mine_blocks", true, "done"));
        gateway.enqueue(text("Done."));
        brain.post(new BrainEvent.TaskFinished(2, "mine_blocks", true, "done"));
        assertEquals(List.of("Done."), speaker.said);
    }

    @Test
    void eventReplyThatRestatesTheLastAnswerInOtherWordsIsDropped() {
        gateway.enqueue(text("Даю тебе три жареные котлеты — три оставлю себе."));
        brain.post(said("дай мне мяса"));
        gateway.enqueue(text("Держи, три котлеты твои."));
        brain.post(new BrainEvent.TaskFinished(1, "give_items", true, "gave 3 minecraft:cooked_porkchop"));
        assertEquals(List.of("Даю тебе три жареные котлеты — три оставлю себе."), speaker.said);
    }

    @Test
    void eventReplyWithNewsIsStillSpokenAfterAParaphrase() {
        gateway.enqueue(text("Жарю пять котлет на досках."));
        brain.post(said("приготовь мяса"));
        gateway.enqueue(text("Топливо закончилось, пять котлет остались в печи."));
        brain.post(new BrainEvent.TaskFinished(1, "smelt_items", false, "ran out of fuel"));
        assertEquals(
                List.of("Жарю пять котлет на досках.", "Топливо закончилось, пять котлет остались в печи."),
                speaker.said);
    }

    @Test
    void eventRepeatIsAllowedAfterTheWindow() {
        gateway.enqueue(text("Done."));
        brain.post(new BrainEvent.TaskFinished(1, "mine_blocks", true, "done"));
        scheduler.advance(121_000);
        gateway.enqueue(text("Done."));
        brain.post(new BrainEvent.TaskFinished(2, "mine_blocks", true, "done"));
        assertEquals(List.of("Done.", "Done."), speaker.said);
    }

    @Test
    void filteredTextIsWhatHistoryRemembers() {
        gateway.enqueue(text("The hive is nearby (1279 68 358)."));
        brain.post(said("hello"));
        gateway.enqueue(text("ok"));
        brain.post(said("and?"));
        List<Message> messages = gateway.requests.get(1).messages();
        Message assistant = messages.stream()
                .filter(m -> m.role() == Role.ASSISTANT)
                .findFirst()
                .orElseThrow();
        assertEquals("The hive is nearby.", assistant.text());
        assertFalse(messages.stream().anyMatch(m -> m.text().contains("1279")));
    }

    @Test
    void specFailureIsDiagnosedAndTheBrainRecovers() {
        tools.failSpecs = true;
        brain.post(said("go"));
        assertFalse(brain.isThinking());
        assertTrue(speaker.errors.isEmpty(), "the provider failure is diagnostic, not a fixed chat line");
        assertTrue(speaker.messages.isEmpty());
        tools.failSpecs = false;
        gateway.enqueue(text("back"));
        brain.post(said("again"));
        assertEquals(List.of("back"), speaker.said);
    }

    @Test
    void underscoredToolNamesAreNotSpoken() {
        tools.available.add(new ToolSpec("run_plan", "Run a plan", new JsonObject()));
        gateway.enqueue(text("Calling run_plan now."));
        brain.post(said("go"));
        assertEquals(List.of("Calling now."), speaker.said);
    }

    @Test
    void fullwidthQuestionMarkInQuotesRemembersTheQuestionForAShortFollowUp() {
        gateway.enqueue(text("\"Which chest？\""));
        brain.post(said("build a shelf"));
        gateway.enqueue(text("The left one."));
        brain.post(said("left"));
        String followUp = lastUser(gateway.requests.get(1)).text();
        assertTrue(followUp.contains("clarification context"), followUp);
        assertTrue(followUp.contains("your earlier question was \"Which chest？\";"), followUp);

        gateway.enqueue(text("Done."));
        brain.post(said("ok"));
        assertFalse(
                lastUser(gateway.requests.get(2)).text().contains("clarification context"),
                "the short follow-up consumed the question");
    }

    @Test
    void clearingAnIdleConversationDropsAPendingClarification() {
        gateway.enqueue(text("Which chest?"));
        brain.post(said("build a shelf"));
        brain.clearConversationHistory();
        gateway.enqueue(text("Done."));
        brain.post(said("left"));

        String followUp = lastUser(gateway.requests.get(1)).text();
        assertFalse(followUp.contains("clarification context"), followUp);
        assertFalse(followUp.contains("Which chest?"), followUp);
    }

    @Test
    void clearingDuringATurnDropsAPendingClarificationWhenTheTurnEnds() {
        gateway.enqueue(text("Which chest?"));
        brain.post(said("build a shelf"));
        CompletableFuture<dev.friendai.agent.llm.model.LlmResponse> pending = gateway.enqueuePending();
        brain.post(new BrainEvent.WorldNotice("the sun set"));
        assertTrue(brain.isThinking());
        brain.clearConversationHistory();
        pending.complete(text("noted"));

        gateway.enqueue(text("Done."));
        brain.post(said("left"));
        String followUp = lastUser(gateway.requests.get(2)).text();
        assertFalse(followUp.contains("clarification context"), followUp);
        assertFalse(followUp.contains("Which chest?"), followUp);
    }

    @Test
    void offlineOwnerReplyIsNotRecordedAsDeliveredOrRemembered() {
        RecordingSpeaker inner = new RecordingSpeaker();
        boolean[] online = {false};
        List<String> suppressed = new ArrayList<>();
        List<String> replies = new ArrayList<>();
        CompanionBrain quiet = new CompanionBrain(
                () -> new Persona("Friendai", "friendly", "auto"),
                () -> new BrainSettings(maxSteps, 30, cooldown, guestCooldown),
                () -> gateway,
                tools,
                () -> perceptionText,
                new OwnerPresentSpeaker(inner, () -> online[0]),
                scheduler,
                AccessResolver.of(OWNER, trusted::contains));
        quiet.setObserver(new BrainObserver() {
            @Override
            public void onReply(dev.friendai.execution.tool.Caller caller, String text, Audience audience) {
                replies.add(text);
            }

            @Override
            public void onReplySuppressed(String reason) {
                suppressed.add(reason);
            }
        });
        gateway.enqueue(text("Done."));
        quiet.post(new BrainEvent.TaskFinished(1, "mine_blocks", true, "done"));
        assertTrue(inner.said.isEmpty(), "the owner is away, so nothing is spoken: " + inner.said);
        assertTrue(replies.isEmpty(), "an unheard line is not reported as delivered: " + replies);
        assertEquals(List.of("owner_away"), suppressed);

        online[0] = true;
        gateway.enqueue(text("Done."));
        quiet.post(new BrainEvent.TaskFinished(2, "mine_blocks", true, "done"));
        assertEquals(List.of("Done."), inner.said, "the unheard line was not remembered as recently spoken");
    }

    @Test
    void fallbackReasonsReportTheActualPlannerFailureCode() {
        assertEquals(
                "truncated",
                CompanionBrain.fallbackReason(
                        new PlannerException(new PlanFailure(PlanFailure.Code.TRUNCATED, "cut", 1))));
        assertEquals(
                "limit",
                CompanionBrain.fallbackReason(
                        new PlannerException(new PlanFailure(PlanFailure.Code.LIMIT_EXCEEDED, "steps", 1))));
        assertEquals(
                "too_large",
                CompanionBrain.fallbackReason(
                        new PlannerException(new PlanFailure(PlanFailure.Code.TOO_LARGE, "big", 1))));
        assertEquals(
                "parse",
                CompanionBrain.fallbackReason(
                        new PlannerException(new PlanFailure(PlanFailure.Code.STEPS_INVALID, "bad", 1))));
        assertEquals(
                "blocked",
                CompanionBrain.fallbackReason(
                        new PlannerException(new PlanFailure(PlanFailure.Code.BLOCKED, "missing", 1))));
        assertEquals("transport", CompanionBrain.fallbackReason(new IllegalStateException("x")));
    }
}
