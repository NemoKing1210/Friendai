package dev.friendai.agent.turn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.llm.model.LlmErrorKind;
import dev.friendai.agent.llm.model.LlmException;
import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.llm.stream.SpeechStreamBuffer;
import dev.friendai.agent.llm.stream.StreamDelta;
import dev.friendai.agent.llm.stream.StreamingLlmGateway;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.foundation.conversation.Audience;
import dev.friendai.foundation.text.UserMessage;
import dev.friendai.testutil.FakeGateway;
import dev.friendai.testutil.FakeToolExecutor;
import dev.friendai.testutil.ManualScheduler;
import dev.friendai.testutil.RecordingSpeaker;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

class CompanionBrainStreamTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private record Step(List<StreamDelta> deltas, LlmResponse response) {}

    private static final class StreamingGateway implements StreamingLlmGateway {
        final Queue<Step> steps = new ArrayDeque<>();
        final List<String> order = new ArrayList<>();

        @Override
        public CompletableFuture<LlmResponse> complete(String system, List<Message> messages, List<ToolSpec> tools) {
            throw new UnsupportedOperationException("streaming only");
        }

        @Override
        public CompletableFuture<LlmResponse> completeStreaming(
                String system, List<Message> messages, List<ToolSpec> tools, Consumer<StreamDelta> onDelta) {
            Step step = steps.poll();
            if (step == null) return CompletableFuture.failedFuture(new IllegalStateException("no step"));
            step.deltas().forEach(onDelta);
            order.add("complete");
            return CompletableFuture.completedFuture(step.response());
        }
    }

    private static CompanionBrain brain(LlmGateway gateway, FakeToolExecutor tools, Speaker speaker) {
        return brain(gateway, tools, speaker, new ManualScheduler());
    }

    private static CompanionBrain brain(
            LlmGateway gateway, FakeToolExecutor tools, Speaker speaker, BrainScheduler scheduler) {
        return new CompanionBrain(
                () -> new Persona("Friendai", "friendly", "auto"),
                () -> new BrainSettings(8, 30, 0, 0),
                () -> gateway,
                tools,
                () -> "state",
                speaker,
                scheduler,
                AccessResolver.of(OWNER, new HashSet<>()::contains));
    }

    private static BrainEvent said(String text) {
        return new BrainEvent.PlayerSaid(OWNER, "Steve", text, BrainEvent.Source.CHAT);
    }

    /**
     * Records what reached the transport and throws where the test asks it to: a wasted close attempt, a broken chat
     * line, a failing thinking indicator or a failing error line.
     */
    private static final class FlakySpeaker implements Speaker {
        final RecordingSpeaker sent = new RecordingSpeaker();
        final Set<Long> failOnceAt = new HashSet<>();
        final List<String> rejected = new ArrayList<>();
        boolean failAllStreams;
        boolean failSay;
        boolean failThinking;
        boolean failError;
        int streamAttempts;

        @Override
        public void say(String text) {
            if (failSay) throw new IllegalStateException("say failed");
            sent.say(text);
        }

        @Override
        public void say(String text, UUID addressee) {
            if (failSay) throw new IllegalStateException("say failed");
            sent.say(text, addressee);
        }

        @Override
        public void streamSentence(
                long streamId, long sessionId, long sequence, String text, boolean last, UUID addressee) {
            streamAttempts++;
            if (failAllStreams || failOnceAt.remove(sequence)) {
                rejected.add(sequence + ":" + text);
                throw new IllegalStateException("stream failed at sequence " + sequence);
            }
            sent.streamSentence(streamId, sessionId, sequence, text, last, addressee);
        }

        @Override
        public void say(UserMessage message) {
            sent.say(message);
        }

        @Override
        public void thinking(boolean on) {
            if (failThinking) throw new IllegalStateException("thinking failed");
            sent.thinking(on);
        }

        @Override
        public void error(UserMessage message) {
            if (failError) throw new IllegalStateException("error failed");
            sent.errors.add(message);
        }
    }

    /** Holds scheduled work until the test drains it, so a delta can be queued behind a finished response. */
    private static final class QueueingScheduler implements BrainScheduler {
        private final ArrayDeque<Runnable> queued = new ArrayDeque<>();
        int executes;

        @Override
        public void execute(Runnable r) {
            executes++;
            queued.addLast(r);
        }

        @Override
        public void schedule(Runnable r, long delayMs) {
            queued.addLast(r);
        }

        @Override
        public long nowMillis() {
            return 0;
        }

        void drain() {
            while (!queued.isEmpty()) {
                queued.removeFirst().run();
            }
        }
    }

    /** Records each request's delta sink and answers from futures the test completes. */
    private static final class ScriptedStreamingGateway implements StreamingLlmGateway {
        final List<Consumer<StreamDelta>> deltas = new ArrayList<>();
        final List<String> systems = new ArrayList<>();
        final Queue<CompletableFuture<LlmResponse>> answers = new ArrayDeque<>();

        @Override
        public CompletableFuture<LlmResponse> complete(String system, List<Message> messages, List<ToolSpec> tools) {
            throw new UnsupportedOperationException("streaming only");
        }

        @Override
        public CompletableFuture<LlmResponse> completeStreaming(
                String system, List<Message> messages, List<ToolSpec> tools, Consumer<StreamDelta> onDelta) {
            deltas.add(onDelta);
            systems.add(system);
            CompletableFuture<LlmResponse> answer = answers.poll();
            return answer == null
                    ? CompletableFuture.failedFuture(new IllegalStateException("no answer scripted"))
                    : answer;
        }
    }

    private static LlmResponse reply(String text) {
        return new LlmResponse(text, List.of(), StopReason.END, null);
    }

    @Test
    void anEmptyEnvelopeIsReconstructedFromTextIncrements() {
        StreamingGateway gateway = new StreamingGateway();
        gateway.steps.add(new Step(
                List.of(new StreamDelta.Text("Hel"), new StreamDelta.Text("lo"), new StreamDelta.Done()),
                new LlmResponse("", List.of(), StopReason.END, new Usage(1, 2))));
        FakeToolExecutor tools = new FakeToolExecutor();
        RecordingSpeaker speaker = new RecordingSpeaker();

        brain(gateway, tools, speaker).post(new BrainEvent.PlayerSaid(OWNER, "Steve", "hi", BrainEvent.Source.CHAT));

        assertTrue(speaker.said.stream().anyMatch(line -> line.contains("Hello")), speaker.said.toString());
        assertTrue(gateway.order.contains("complete"));
        assertTrue(tools.executed.isEmpty(), "text increments never execute a tool");
    }

    @Test
    void aCancelledStreamCannotSpeakOrExecute() {
        CompletableFuture<LlmResponse> pending = new CompletableFuture<>();
        StreamingLlmGateway gateway = new StreamingLlmGateway() {
            @Override
            public CompletableFuture<LlmResponse> complete(
                    String system, List<Message> messages, List<ToolSpec> tools) {
                throw new UnsupportedOperationException("streaming only");
            }

            @Override
            public CompletableFuture<LlmResponse> completeStreaming(
                    String system, List<Message> messages, List<ToolSpec> tools, Consumer<StreamDelta> onDelta) {
                onDelta.accept(new StreamDelta.Text("Late."));
                onDelta.accept(new StreamDelta.ToolCall(0, "c", "mine", "{}"));
                return pending;
            }
        };
        FakeToolExecutor tools = new FakeToolExecutor();
        RecordingSpeaker speaker = new RecordingSpeaker();
        CompanionBrain brain = brain(gateway, tools, speaker);

        brain.post(new BrainEvent.PlayerSaid(OWNER, "Steve", "mine", BrainEvent.Source.CHAT));
        brain.cancel();
        pending.complete(new LlmResponse("", List.of(), StopReason.END, null));

        assertTrue(speaker.said.isEmpty(), speaker.said.toString());
        assertTrue(tools.executed.isEmpty(), "a cancelled stream has no effect");
    }

    @Test
    void aCancelledTurnCancelsTheStreamingRequest() {
        CompletableFuture<LlmResponse> pending = new CompletableFuture<>();
        StreamingLlmGateway gateway = new StreamingLlmGateway() {
            @Override
            public CompletableFuture<LlmResponse> complete(
                    String system, List<Message> messages, List<ToolSpec> tools) {
                throw new UnsupportedOperationException("streaming only");
            }

            @Override
            public CompletableFuture<LlmResponse> completeStreaming(
                    String system, List<Message> messages, List<ToolSpec> tools, Consumer<StreamDelta> onDelta) {
                return pending;
            }
        };
        CompanionBrain brain = brain(gateway, new FakeToolExecutor(), new RecordingSpeaker());

        brain.post(new BrainEvent.PlayerSaid(OWNER, "Steve", "hi", BrainEvent.Source.CHAT));
        brain.cancel();

        assertTrue(pending.isCancelled(), "a stop must release the request it started, not only ignore its answer");
    }

    @Test
    void aWorkOrderWaitsForTheWholeResponseBeforeStreaming() {
        CompletableFuture<LlmResponse> pending = new CompletableFuture<>();
        StreamingLlmGateway gateway = new StreamingLlmGateway() {
            @Override
            public CompletableFuture<LlmResponse> complete(
                    String system, List<Message> messages, List<ToolSpec> tools) {
                throw new UnsupportedOperationException("streaming only");
            }

            @Override
            public CompletableFuture<LlmResponse> completeStreaming(
                    String system, List<Message> messages, List<ToolSpec> tools, Consumer<StreamDelta> onDelta) {
                onDelta.accept(new StreamDelta.Text("Hello. There."));
                return pending;
            }
        };
        RecordingSpeaker speaker = new RecordingSpeaker();
        CompanionBrain brain = brain(gateway, new FakeToolExecutor(), speaker);

        brain.post(new BrainEvent.PlayerSaid(OWNER, "Steve", "build a house", BrainEvent.Source.CHAT));

        assertTrue(
                speaker.streamed.isEmpty(),
                "a work order waits for the whole response before speaking: " + speaker.streamed);
        pending.complete(new LlmResponse("Hello. There.", List.of(), StopReason.END, null));
        assertEquals(
                "Hello. There.",
                speaker.streamed.stream().map(RecordingSpeaker.Streamed::text).reduce("", String::concat));
        assertTrue(speaker.streamed.getLast().last());
        assertTrue(
                speaker.streamed.stream().allMatch(frame -> frame.audience() == Audience.PUBLIC),
                "the brain streams the turn's public intent and the speaker decides how it sounds: "
                        + speaker.streamed);
    }

    @Test
    void aPlainConversationStreamsEarlyWithTheLighterPromptWhileAWorkOrderActs() {
        ScriptedStreamingGateway gateway = new ScriptedStreamingGateway();
        CompletableFuture<LlmResponse> pending = new CompletableFuture<>();
        gateway.answers.add(pending);
        gateway.answers.add(CompletableFuture.completedFuture(reply("On it.")));
        RecordingSpeaker speaker = new RecordingSpeaker();

        CompanionBrain brain = brain(gateway, new FakeToolExecutor().offers("queue_add"), speaker);
        brain.post(said("Hello!"));
        gateway.deltas.getFirst().accept(new StreamDelta.Text("Hi there."));

        assertFalse(speaker.streamed.isEmpty(), "the first safe sentence streams before the provider finishes");
        assertEquals("Hi there.", speaker.streamed.getFirst().text());
        assertFalse(speaker.streamed.getFirst().last(), "the reply is not finished yet");
        String chatPrompt = gateway.systems.getFirst();
        assertFalse(chatPrompt.contains("queue_add"), "a chat turn carries the lighter prompt");
        assertFalse(chatPrompt.contains("finish_goal"), chatPrompt);
        pending.complete(reply("Hi there."));
        assertTrue(speaker.streamed.getLast().last());
        assertEquals(
                "Hi there.",
                speaker.streamed.stream().map(RecordingSpeaker.Streamed::text).reduce("", String::concat));

        brain.post(said("build a house"));
        String actingPrompt = gateway.systems.get(1);
        assertTrue(actingPrompt.contains("queue_add"), "a work order keeps the full acting prompt");
    }

    @Test
    void aWorkOrderDoesNotStreamEarlyEvenAsAnActionTurn() {
        ScriptedStreamingGateway gateway = new ScriptedStreamingGateway();
        CompletableFuture<LlmResponse> order = new CompletableFuture<>();
        gateway.answers.add(order);
        RecordingSpeaker speaker = new RecordingSpeaker();
        CompanionBrain brain = brain(gateway, new FakeToolExecutor().offers("queue_add"), speaker);

        brain.post(said("mine three stone"));
        if (!gateway.deltas.isEmpty()) gateway.deltas.getFirst().accept(new StreamDelta.Text("On it."));
        assertTrue(speaker.streamed.isEmpty(), "a work order waits for the whole response: " + speaker.streamed);
        order.complete(reply("On it."));
    }

    @Test
    void aSmallTalkLineStreamsEarlyWhileAWorkOrderWaits() {
        ScriptedStreamingGateway gateway = new ScriptedStreamingGateway();
        CompletableFuture<LlmResponse> talk = new CompletableFuture<>();
        gateway.answers.add(talk);
        gateway.answers.add(CompletableFuture.completedFuture(reply("On it.")));
        RecordingSpeaker speaker = new RecordingSpeaker();
        CompanionBrain brain = brain(gateway, new FakeToolExecutor().offers("queue_add"), speaker);

        // Small talk: no action verb, no world topic, no question — it cannot launch a tool, so it streams early.
        brain.post(said("that was really funny"));
        assertTrue(gateway.deltas.size() >= 1, "the turn started a streaming request");
        gateway.deltas.getFirst().accept(new StreamDelta.Text("Glad you liked it."));
        boolean earlySpoke = !speaker.streamed.isEmpty();
        talk.complete(reply("Glad you liked it."));
        assertTrue(earlySpoke, "ordinary small talk speaks before the provider finishes");
    }

    @Test
    void anActionTurnReleasesNoEarlyFrameBeforeAdmission() {
        StreamingGateway gateway = new StreamingGateway();
        gateway.steps.add(new Step(
                List.of(new StreamDelta.Text("Queued."), new StreamDelta.Done()),
                FakeGateway.calls("Queued.", FakeGateway.call("q1", "queue_add"))));
        gateway.steps.add(new Step(
                List.of(new StreamDelta.Text("I could not queue it."), new StreamDelta.Done()),
                reply("I could not queue it.")));
        FakeToolExecutor tools = new FakeToolExecutor().offers("queue_add");
        tools.results.put("queue_add", new ArrayDeque<>(List.of(ToolResult.error("unknown tool 'teleport'"))));
        RecordingSpeaker speaker = new RecordingSpeaker();

        brain(gateway, tools, speaker).post(said("mine 3 stone"));

        assertEquals(List.of("queue_add"), tools.executed);
        assertTrue(
                speaker.streamed.stream().noneMatch(frame -> frame.text().contains("Queued.")),
                "an unadmitted start claim is never streamed: " + speaker.streamed);
        assertEquals(List.of("I could not queue it."), speaker.said, "the grounded answer speaks once");
    }

    @Test
    void streamedSpeechIsOrderedAndTheFullReplyIsRecordedOnce() {
        StreamingGateway gateway = new StreamingGateway();
        gateway.steps.add(new Step(
                List.of(new StreamDelta.Text("Hello there. Second."), new StreamDelta.Done()),
                new LlmResponse("", List.of(), StopReason.END, new Usage(1, 2))));
        FakeToolExecutor tools = new FakeToolExecutor();
        RecordingSpeaker speaker = new RecordingSpeaker();

        brain(gateway, tools, speaker).post(new BrainEvent.PlayerSaid(OWNER, "Steve", "hi", BrainEvent.Source.CHAT));

        assertFalse(speaker.streamed.isEmpty(), "a streaming turn sends streamed speech");
        assertEquals(1, speaker.streamed.stream().filter(s -> s.last()).count(), "exactly one last sentence");
        assertEquals(
                "Hello there. Second.",
                speaker.streamed.stream().map(RecordingSpeaker.Streamed::text).reduce("", String::concat));
        assertEquals(1, speaker.said.size(), "the full reply reaches chat once");
        assertTrue(speaker.said.getFirst().contains("Hello there. Second."));
    }

    @Test
    void aGuardedFinalAnswerSpeaksWhenTheRawReplyNoLongerMatchesIt() {
        StreamingGateway gateway = new StreamingGateway();
        gateway.steps.add(new Step(
                List.of(
                        new StreamDelta.Text("The "),
                        new StreamDelta.Text("minecraft:vault"),
                        new StreamDelta.Text(" holds your gold."),
                        new StreamDelta.Done()),
                reply("The minecraft:vault holds your gold.")));
        FakeToolExecutor tools = new FakeToolExecutor();
        RecordingSpeaker speaker = new RecordingSpeaker();

        brain(gateway, tools, speaker).post(said("where is my gold?"));

        String spoken =
                speaker.streamed.stream().map(RecordingSpeaker.Streamed::text).reduce("", String::concat);
        assertTrue(spoken.contains("vault holds your gold"), "the owner hears the answer: " + speaker.streamed);
        assertFalse(spoken.contains("minecraft:"), "the guard's redaction is never spoken");
        assertEquals(
                1,
                speaker.streamed.stream()
                        .filter(RecordingSpeaker.Streamed::last)
                        .count());
        assertTrue(
                speaker.said.stream().anyMatch(line -> line.contains("vault holds your gold")),
                speaker.said.toString());
    }

    @Test
    void streamingDeltasCoalesceIntoSentenceBoundaryWakeUps() {
        ScriptedStreamingGateway gateway = new ScriptedStreamingGateway();
        CompletableFuture<LlmResponse> answer = new CompletableFuture<>();
        gateway.answers.add(answer);
        RecordingSpeaker speaker = new RecordingSpeaker();
        QueueingScheduler scheduler = new QueueingScheduler();
        CompanionBrain brain = brain(gateway, new FakeToolExecutor(), speaker, scheduler);

        brain.post(new BrainEvent.PlayerSaid(OWNER, "Steve", "Hello!", BrainEvent.Source.CHAT));
        int before = scheduler.executes;
        for (int i = 0; i < 200; i++) {
            gateway.deltas.getFirst().accept(new StreamDelta.Text("x"));
        }
        assertEquals(before, scheduler.executes, "partial words without a sentence end schedule no guard work");

        gateway.deltas.getFirst().accept(new StreamDelta.Text("."));
        int afterBoundary = scheduler.executes;
        assertEquals(before + 1, afterBoundary, "one sentence boundary schedules one release");
        for (int i = 0; i < 50; i++) {
            gateway.deltas.getFirst().accept(new StreamDelta.Text(" more" + i + "."));
        }
        assertEquals(afterBoundary, scheduler.executes, "deltas arriving while a release is pending coalesce");
        scheduler.drain();
        assertFalse(speaker.streamed.isEmpty(), "the first sentence still streams early");

        String reply = "x".repeat(200) + "." + " more".repeat(50) + ".";
        answer.complete(reply(reply));
        scheduler.drain();
        assertEquals(
                1,
                speaker.streamed.stream()
                        .filter(RecordingSpeaker.Streamed::last)
                        .count(),
                "the stream closes once: " + speaker.streamed);
    }

    @Test
    void aFinalReplyEndingInANumberSpeaksExactlyOnce() {
        StreamingGateway gateway = new StreamingGateway();
        gateway.steps.add(
                new Step(List.of(new StreamDelta.Text("I brought 64"), new StreamDelta.Done()), reply("I brought 64")));
        RecordingSpeaker speaker = new RecordingSpeaker();

        brain(gateway, new FakeToolExecutor(), speaker).post(said("how many did you bring?"));

        assertEquals(1, speaker.streamed.size(), speaker.streamed.toString());
        assertEquals("I brought 64", speaker.streamed.getFirst().text());
        assertTrue(speaker.streamed.getFirst().last());
    }

    @Test
    void aGuardedFinalAnswerSpeaksOnceWhenNothingWasStreamedEarly() {
        StreamingGateway gateway = new StreamingGateway();
        gateway.steps.add(new Step(
                List.of(new StreamDelta.Text("The minecraft:vault holds it."), new StreamDelta.Done()),
                reply("The minecraft:vault holds it.")));
        FakeToolExecutor tools = new FakeToolExecutor();
        RecordingSpeaker speaker = new RecordingSpeaker();

        brain(gateway, tools, speaker).post(said("where is my gold?"));

        assertEquals(1, speaker.streamed.size(), speaker.streamed.toString());
        assertEquals("The vault holds it.", speaker.streamed.getFirst().text());
        assertTrue(speaker.streamed.getFirst().last());
    }

    @Test
    void everyStreamedRequestCarriesAFreshValidIdentity() {
        StreamingGateway gateway = new StreamingGateway();
        gateway.steps.add(new Step(
                List.of(new StreamDelta.Text("One."), new StreamDelta.Done()),
                new LlmResponse("One.", List.of(), StopReason.END, null)));
        gateway.steps.add(new Step(
                List.of(new StreamDelta.Text("Two."), new StreamDelta.Done()),
                new LlmResponse("Two.", List.of(), StopReason.END, null)));
        FakeToolExecutor tools = new FakeToolExecutor();
        RecordingSpeaker speaker = new RecordingSpeaker();
        CompanionBrain brain = brain(gateway, tools, speaker);

        brain.post(new BrainEvent.PlayerSaid(OWNER, "Steve", "how are you?", BrainEvent.Source.CHAT));
        brain.post(new BrainEvent.PlayerSaid(OWNER, "Steve", "what is new?", BrainEvent.Source.CHAT));

        assertEquals(2, speaker.streamed.size(), speaker.streamed.toString());
        for (int i = 0; i < speaker.streamed.size(); i++) {
            RecordingSpeaker.Streamed streamed = speaker.streamed.get(i);
            assertTrue(streamed.streamId() >= 1 && streamed.sessionId() >= 1, "a positive identity: " + streamed);
            assertEquals(streamed.streamId(), streamed.sessionId(), "one identity per request: " + streamed);
            assertEquals(0, streamed.sequence(), "each reply starts its sequence at zero: " + streamed);
            assertTrue(streamed.last(), streamed.toString());
        }
        assertNotEquals(
                speaker.streamed.get(0).streamId(),
                speaker.streamed.get(1).streamId(),
                "a second reply must not reuse the first reply's stream: " + speaker.streamed);
    }

    @Test
    void twoBrainsNeverShareAStreamIdentity() {
        StreamingGateway firstGateway = new StreamingGateway();
        firstGateway.steps.add(new Step(
                List.of(new StreamDelta.Text("From the first."), new StreamDelta.Done()),
                new LlmResponse("From the first.", List.of(), StopReason.END, null)));
        StreamingGateway secondGateway = new StreamingGateway();
        secondGateway.steps.add(new Step(
                List.of(new StreamDelta.Text("From the second."), new StreamDelta.Done()),
                new LlmResponse("From the second.", List.of(), StopReason.END, null)));
        RecordingSpeaker firstSpeaker = new RecordingSpeaker();
        RecordingSpeaker secondSpeaker = new RecordingSpeaker();
        CompanionBrain first = brain(firstGateway, new FakeToolExecutor(), firstSpeaker);
        CompanionBrain second = brain(secondGateway, new FakeToolExecutor(), secondSpeaker);

        first.post(said("hello"));
        second.post(said("hello"));

        RecordingSpeaker.Streamed firstFrame = firstSpeaker.streamed.getFirst();
        RecordingSpeaker.Streamed secondFrame = secondSpeaker.streamed.getFirst();
        assertNotEquals(
                firstFrame.streamId(),
                secondFrame.streamId(),
                "two companions answering at once must not collide in the client's speech buffer");
    }

    @Test
    void anIncompleteEarlyStreamReportsOneNotice() {
        CompletableFuture<LlmResponse> pending = new CompletableFuture<>();
        List<Consumer<StreamDelta>> late = new ArrayList<>();
        StreamingLlmGateway gateway = new StreamingLlmGateway() {
            @Override
            public CompletableFuture<LlmResponse> complete(
                    String system, List<Message> messages, List<ToolSpec> tools) {
                throw new UnsupportedOperationException("streaming only");
            }

            @Override
            public CompletableFuture<LlmResponse> completeStreaming(
                    String system, List<Message> messages, List<ToolSpec> tools, Consumer<StreamDelta> onDelta) {
                late.add(onDelta);
                onDelta.accept(new StreamDelta.Text("Hello."));
                return pending;
            }
        };
        RecordingSpeaker speaker = new RecordingSpeaker();
        CompanionBrain brain = brain(gateway, new FakeToolExecutor(), speaker);
        List<String> direct = new ArrayList<>();
        List<String> suppressed = new ArrayList<>();
        brain.setObserver(new BrainObserver() {
            @Override
            public void onDirectLine(String key) {
                direct.add(key);
            }

            @Override
            public void onReplySuppressed(String reason) {
                suppressed.add(reason);
            }
        });
        brain.post(new BrainEvent.PlayerSaid(OWNER, "Steve", "hi", BrainEvent.Source.CHAT));
        late.getFirst().accept(new StreamDelta.Text("```unfinished"));
        pending.complete(new LlmResponse("Hello. ```unfinished", List.of(), StopReason.END, null));

        assertTrue(speaker.errors.isEmpty(), "no fixed chat notice is posted for the incomplete stream");
        assertTrue(direct.isEmpty(), "no delivered translation line is claimed");
        assertTrue(suppressed.contains("unsafe_final"), "the unsafe final stays diagnostic: " + suppressed);
        assertFalse(suppressed.contains("stream_incomplete"), "a completed reply is not a transport abort");
        assertTrue(
                speaker.streamed.stream().noneMatch(frame -> frame.text().contains("```")),
                "a fenced fragment is never spoken: " + speaker.streamed);
        assertTrue(speaker.streamed.getLast().last(), "the early stream is closed: " + speaker.streamed);
    }

    @Test
    void aGuardRewrittenTailAfterEarlySpeechIsNotATransportAbort() {
        CompletableFuture<LlmResponse> pending = new CompletableFuture<>();
        List<Consumer<StreamDelta>> deltas = new ArrayList<>();
        StreamingLlmGateway gateway = new StreamingLlmGateway() {
            @Override
            public CompletableFuture<LlmResponse> complete(
                    String system, List<Message> messages, List<ToolSpec> tools) {
                throw new UnsupportedOperationException("streaming only");
            }

            @Override
            public CompletableFuture<LlmResponse> completeStreaming(
                    String system, List<Message> messages, List<ToolSpec> tools, Consumer<StreamDelta> onDelta) {
                deltas.add(onDelta);
                return pending;
            }
        };
        RecordingSpeaker speaker = new RecordingSpeaker();
        CompanionBrain brain = brain(gateway, new FakeToolExecutor(), speaker);
        List<String> suppressed = new ArrayList<>();
        brain.setObserver(new BrainObserver() {
            @Override
            public void onReplySuppressed(String reason) {
                suppressed.add(reason);
            }
        });

        brain.post(new BrainEvent.PlayerSaid(OWNER, "Steve", "Hello!", BrainEvent.Source.CHAT));
        deltas.getFirst().accept(new StreamDelta.Text("The cave is safe."));
        assertEquals("The cave is safe.", speaker.streamed.getFirst().text());
        deltas.getFirst().accept(new StreamDelta.Text("The cave is safe. The vault is at 10 20 30."));
        pending.complete(
                new LlmResponse("The cave is safe. The vault is at 10 20 30.", List.of(), StopReason.END, null));

        assertTrue(speaker.errors.isEmpty(), "no chat system line for a completed reply");
        assertTrue(suppressed.contains("guard_parity"), suppressed.toString());
        assertFalse(suppressed.contains("stream_incomplete"), suppressed.toString());
        assertEquals(
                "The cave is safe.",
                speaker.streamed.stream().map(RecordingSpeaker.Streamed::text).reduce("", String::concat),
                "already spoken audio is not repeated");
        assertTrue(speaker.streamed.getLast().last(), "the stream is closed quietly");
    }

    @Test
    void aRealTransportAbortAfterEarlySpeechReportsStreamIncomplete() {
        CompletableFuture<LlmResponse> pending = new CompletableFuture<>();
        StreamingLlmGateway gateway = new StreamingLlmGateway() {
            @Override
            public CompletableFuture<LlmResponse> complete(
                    String system, List<Message> messages, List<ToolSpec> tools) {
                throw new UnsupportedOperationException("streaming only");
            }

            @Override
            public CompletableFuture<LlmResponse> completeStreaming(
                    String system, List<Message> messages, List<ToolSpec> tools, Consumer<StreamDelta> onDelta) {
                onDelta.accept(new StreamDelta.Text("Hello."));
                return pending;
            }
        };
        RecordingSpeaker speaker = new RecordingSpeaker();
        CompanionBrain brain = brain(gateway, new FakeToolExecutor(), speaker);
        List<String> suppressed = new ArrayList<>();
        brain.setObserver(new BrainObserver() {
            @Override
            public void onReplySuppressed(String reason) {
                suppressed.add(reason);
            }
        });

        brain.post(new BrainEvent.PlayerSaid(OWNER, "Steve", "hi", BrainEvent.Source.CHAT));
        pending.completeExceptionally(new LlmException(LlmErrorKind.NETWORK, "connection reset"));

        assertTrue(suppressed.contains("stream_incomplete"), "a real abort still reports its error: " + suppressed);
        assertTrue(speaker.errors.isEmpty(), "the abort stays diagnostic, not a fixed chat line");
        assertTrue(speaker.streamed.getLast().last(), "the interrupted stream closes cleanly");
    }

    @Test
    void unsafeEarlyTextIsNotStreamed() {
        StreamingGateway gateway = new StreamingGateway();
        gateway.steps.add(new Step(
                List.of(new StreamDelta.Text("The hive is at 10 20 30."), new StreamDelta.Done()),
                new LlmResponse("The hive is at 10 20 30.", List.of(), StopReason.END, null)));
        RecordingSpeaker speaker = new RecordingSpeaker();

        brain(gateway, new FakeToolExecutor(), speaker)
                .post(new BrainEvent.PlayerSaid(OWNER, "Steve", "hi", BrainEvent.Source.CHAT));

        assertEquals(
                "The hive is.",
                speaker.streamed.stream().map(RecordingSpeaker.Streamed::text).reduce("", String::concat),
                "the unasked coordinates are stripped before the reply is streamed");
        assertTrue(speaker.said.stream().noneMatch(line -> line.contains("10 20 30")), speaker.said.toString());
        assertTrue(speaker.streamed.getLast().last());
    }

    @Test
    void nullStreamCompletionKeepsEarlySpeechIncompleteAndAllowsAnotherTurn() {
        StreamingGateway gateway = new StreamingGateway();
        gateway.steps.add(new Step(List.of(new StreamDelta.Text("First. Second.")), null));
        gateway.steps.add(new Step(List.of(), new LlmResponse("New reply.", List.of(), StopReason.END, null)));
        RecordingSpeaker speaker = new RecordingSpeaker();
        CompanionBrain brain = brain(gateway, new FakeToolExecutor(), speaker);
        brain.post(new BrainEvent.PlayerSaid(OWNER, "Steve", "hi", BrainEvent.Source.CHAT));

        assertTrue(speaker.errors.isEmpty(), "a provider failure posts no fixed chat line");
        assertTrue(speaker.messages.isEmpty());
        assertFalse(speaker.streamed.isEmpty(), "the early sentence was already spoken: " + speaker.streamed);
        assertEquals("First. Second.", speaker.streamed.getFirst().text());
        assertTrue(
                speaker.streamed.getLast().last(), "a missing completion closes the early stream: " + speaker.streamed);
        assertFalse(brain.isThinking());

        brain.post(new BrainEvent.PlayerSaid(OWNER, "Steve", "again", BrainEvent.Source.CHAT));
        assertEquals(List.of("New reply."), speaker.said);
        assertFalse(brain.isThinking());
    }

    @Test
    void cancelDropsLaterEarlySentences() {
        CompletableFuture<LlmResponse> pending = new CompletableFuture<>();
        List<Consumer<StreamDelta>> late = new ArrayList<>();
        StreamingLlmGateway gateway = new StreamingLlmGateway() {
            @Override
            public CompletableFuture<LlmResponse> complete(
                    String system, List<Message> messages, List<ToolSpec> tools) {
                throw new UnsupportedOperationException("streaming only");
            }

            @Override
            public CompletableFuture<LlmResponse> completeStreaming(
                    String system, List<Message> messages, List<ToolSpec> tools, Consumer<StreamDelta> onDelta) {
                late.add(onDelta);
                onDelta.accept(new StreamDelta.Text("First. Second."));
                return pending;
            }
        };
        RecordingSpeaker speaker = new RecordingSpeaker();
        CompanionBrain brain = brain(gateway, new FakeToolExecutor(), speaker);
        brain.post(new BrainEvent.PlayerSaid(OWNER, "Steve", "hi", BrainEvent.Source.CHAT));
        assertEquals("First. Second.", speaker.streamed.getFirst().text());
        assertFalse(speaker.streamed.getFirst().last(), "the early sentence is not the end yet");
        brain.cancel();
        late.getFirst().accept(new StreamDelta.Text("Third."));
        pending.complete(new LlmResponse("First. Second. Third.", List.of(), StopReason.END, null));

        assertEquals(
                "First. Second.",
                speaker.streamed.stream().map(RecordingSpeaker.Streamed::text).reduce("", String::concat),
                "a cancelled stream drops later sentences");
        assertTrue(speaker.streamed.getLast().last(), "cancelling closes the early stream: " + speaker.streamed);
        assertTrue(speaker.said.isEmpty(), "a cancelled stream says nothing in chat");
    }

    @Test
    void toolFragmentsExecuteOnceOnlyAfterTheCompleteResponse() {
        StreamingGateway gateway = new StreamingGateway();
        gateway.steps.add(new Step(
                List.of(
                        new StreamDelta.ToolCall(0, "c1", "mine", "{\"block\""),
                        new StreamDelta.ToolCall(0, "", "", ":\"stone\"}"),
                        new StreamDelta.Done()),
                new LlmResponse("", List.of(), StopReason.END, new Usage(1, 2))));
        gateway.steps.add(new Step(
                List.of(new StreamDelta.Text("Done.")),
                new LlmResponse("Done.", List.of(), StopReason.END, new Usage(1, 1))));
        FakeToolExecutor tools = new FakeToolExecutor().offers("mine");
        RecordingSpeaker speaker = new RecordingSpeaker();

        brain(gateway, tools, speaker)
                .post(new BrainEvent.PlayerSaid(OWNER, "Steve", "mine stone", BrainEvent.Source.CHAT));

        assertEquals(List.of("mine"), tools.executed);
        assertTrue(gateway.order.contains("complete"));
    }

    @Test
    void aThrowingSpeakerCannotLeaveTheBrainThinking() {
        ScriptedStreamingGateway gateway = new ScriptedStreamingGateway();
        CompletableFuture<LlmResponse> first = new CompletableFuture<>();
        gateway.answers.add(first);
        gateway.answers.add(CompletableFuture.completedFuture(reply("Fine.")));
        FlakySpeaker speaker = new FlakySpeaker();
        speaker.failOnceAt.add(1L);
        CompanionBrain brain = brain(gateway, new FakeToolExecutor(), speaker);

        brain.post(said("hi"));
        gateway.deltas.getFirst().accept(new StreamDelta.Text("Hello."));
        gateway.deltas.getFirst().accept(new StreamDelta.Text(" There."));
        first.complete(reply("Hello. There."));

        assertFalse(brain.isThinking(), "a failed frame must not leave the brain thinking");
        assertFalse(brain.hasPendingWork());
        assertEquals(List.of("Hello. There."), speaker.sent.said, "the full reply still reaches chat");
        assertTrue(speaker.sent.streamed.getLast().last(), "the stream is closed: " + speaker.sent.streamed);

        brain.post(said("again"));
        assertEquals(2, gateway.deltas.size(), "the next message is answered");
        assertFalse(brain.isThinking());
    }

    @Test
    void aTransientFrameFailureClosesWithoutASequenceGap() {
        ScriptedStreamingGateway gateway = new ScriptedStreamingGateway();
        CompletableFuture<LlmResponse> first = new CompletableFuture<>();
        gateway.answers.add(first);
        FlakySpeaker speaker = new FlakySpeaker();
        speaker.failOnceAt.add(0L);
        CompanionBrain brain = brain(gateway, new FakeToolExecutor(), speaker);

        brain.post(said("hi"));
        gateway.deltas.getFirst().accept(new StreamDelta.Text("Hello."));
        gateway.deltas.getFirst().accept(new StreamDelta.Text(" There."));
        first.complete(reply("Hello. There."));

        List<RecordingSpeaker.Streamed> frames = speaker.sent.streamed;
        for (int i = 0; i < frames.size(); i++) {
            assertEquals(i, frames.get(i).sequence(), "contiguous sequences: " + frames);
        }
        assertEquals(1, frames.stream().filter(RecordingSpeaker.Streamed::last).count(), frames.toString());
        assertTrue(
                frames.stream().noneMatch(frame -> frame.text().contains("There")),
                "the failed final sentence is not retried: " + frames);
        assertTrue(speaker.rejected.contains("0:Hello."), speaker.rejected.toString());

        SpeechStreamBuffer buffer = new SpeechStreamBuffer();
        buffer.activate();
        for (RecordingSpeaker.Streamed frame : frames) {
            buffer.offer(new SpeechStreamBuffer.Sentence(
                    frame.streamId(), frame.sessionId(), frame.sequence(), frame.text(), frame.last()));
        }
        assertFalse(buffer.incomplete(frames.getFirst().streamId()), "the client stream is completed");
        assertFalse(brain.isThinking());
    }

    @Test
    void aPersistentSpeechFailureDoesNotPreventTheNextTurn() {
        ScriptedStreamingGateway gateway = new ScriptedStreamingGateway();
        gateway.answers.add(CompletableFuture.completedFuture(reply("Hello.")));
        gateway.answers.add(CompletableFuture.completedFuture(reply("Again.")));
        FlakySpeaker speaker = new FlakySpeaker();
        speaker.failAllStreams = true;
        CompanionBrain brain = brain(gateway, new FakeToolExecutor(), speaker);

        brain.post(said("hi"));

        assertEquals(2, speaker.streamAttempts, "one text attempt and one close attempt: " + speaker.rejected);
        assertFalse(brain.isThinking());
        assertFalse(brain.hasPendingWork());

        brain.post(said("again"));
        assertEquals(2, gateway.deltas.size(), "the next message is still processed");
        assertFalse(brain.isThinking());
    }

    @Test
    void staleDeltasCannotSpeakInTheNextRequest() {
        ScriptedStreamingGateway gateway = new ScriptedStreamingGateway();
        CompletableFuture<LlmResponse> first = new CompletableFuture<>();
        CompletableFuture<LlmResponse> second = new CompletableFuture<>();
        gateway.answers.add(first);
        gateway.answers.add(second);
        RecordingSpeaker speaker = new RecordingSpeaker();
        QueueingScheduler scheduler = new QueueingScheduler();
        CompanionBrain brain = brain(gateway, new FakeToolExecutor(), speaker, scheduler);

        brain.post(said("one"));
        gateway.deltas.getFirst().accept(new StreamDelta.Text("One."));
        scheduler.drain();
        first.complete(reply("One."));
        scheduler.drain();
        assertFalse(brain.isThinking());
        int completedFrames = speaker.streamed.size();

        gateway.deltas.getFirst().accept(new StreamDelta.Text(" Later."));
        scheduler.drain();
        assertEquals(completedFrames, speaker.streamed.size(), "a completed request accepts no queued delta");

        brain.post(said("two"));
        gateway.deltas.getFirst().accept(new StreamDelta.Text(" Stale."));
        scheduler.drain();
        assertEquals(completedFrames, speaker.streamed.size(), "an old delta cannot speak in the next request");

        gateway.deltas.get(1).accept(new StreamDelta.Text("Two."));
        scheduler.drain();
        second.complete(reply("Two."));
        scheduler.drain();

        assertEquals(
                "One.Two.",
                speaker.streamed.stream().map(RecordingSpeaker.Streamed::text).reduce("", String::concat));
    }

    @Test
    void aLongFinalReplyIsSplitIntoOrderedBoundedFrames() {
        String longSentence = "a".repeat(1_499) + ".";
        StreamingGateway gateway = new StreamingGateway();
        gateway.steps.add(new Step(
                List.of(new StreamDelta.Text(longSentence), new StreamDelta.Done()),
                new LlmResponse(longSentence, List.of(), StopReason.END, new Usage(1, 2))));
        RecordingSpeaker speaker = new RecordingSpeaker();

        brain(gateway, new FakeToolExecutor(), speaker)
                .post(new BrainEvent.PlayerSaid(OWNER, "Steve", "tell me a long story", BrainEvent.Source.CHAT));

        assertTrue(speaker.streamed.size() > 1, "a 1 500 character sentence is split: " + speaker.streamed.size());
        for (RecordingSpeaker.Streamed frame : speaker.streamed) {
            assertTrue(
                    frame.text().length() <= 1_000,
                    "frame exceeds the bound: " + frame.text().length());
        }
        assertEquals(
                longSentence,
                speaker.streamed.stream().map(RecordingSpeaker.Streamed::text).reduce("", String::concat));
        assertEquals(
                1,
                speaker.streamed.stream()
                        .filter(RecordingSpeaker.Streamed::last)
                        .count());
        SpeechStreamBuffer client = new SpeechStreamBuffer();
        client.activate();
        for (RecordingSpeaker.Streamed frame : speaker.streamed) {
            assertTrue(client.offer(new SpeechStreamBuffer.Sentence(
                                    frame.streamId(), frame.sessionId(), frame.sequence(), frame.text(), frame.last()))
                            .ready()
                            .size()
                    <= 1);
        }
        assertFalse(client.hasIncomplete(), "the long reply completes on the client without an exception");
    }

    @Test
    void earlySentenceThenProviderErrorsCloseEveryClientStream() {
        ScriptedStreamingGateway gateway = new ScriptedStreamingGateway();
        List<CompletableFuture<LlmResponse>> answers = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            CompletableFuture<LlmResponse> pending = new CompletableFuture<>();
            answers.add(pending);
            gateway.answers.add(pending);
        }
        RecordingSpeaker speaker = new RecordingSpeaker();
        SpeechStreamBuffer client = new SpeechStreamBuffer();
        client.activate();
        CompanionBrain brain = brain(gateway, new FakeToolExecutor(), speaker);

        for (int turn = 0; turn < 16; turn++) {
            int before = speaker.streamed.size();
            brain.post(said("Hello!"));
            gateway.deltas.get(turn).accept(new StreamDelta.Text("Turn " + turn + "."));
            answers.get(turn).completeExceptionally(new LlmException(LlmErrorKind.NETWORK, "down"));
            List<RecordingSpeaker.Streamed> frames = speaker.streamed.subList(before, speaker.streamed.size());
            assertFalse(frames.isEmpty(), "turn " + turn + " should have streamed early");
            for (RecordingSpeaker.Streamed frame : frames) {
                client.offer(new SpeechStreamBuffer.Sentence(
                        frame.streamId(), frame.sessionId(), frame.sequence(), frame.text(), frame.last()));
            }
            assertFalse(client.hasIncomplete(), "turn " + turn + " left an incomplete client stream");
            assertTrue(client.isOpen(), "the client keeps accepting later replies");
            assertFalse(brain.isThinking(), "the error ended the turn");
        }
        assertEquals(
                16,
                speaker.streamed.stream()
                        .filter(RecordingSpeaker.Streamed::last)
                        .count());
    }

    @Test
    void aThrowingSayStillEndsTheTurnAndProcessesQueuedWork() {
        FakeGateway gateway = new FakeGateway();
        gateway.enqueue(FakeGateway.text("one"));
        gateway.enqueue(FakeGateway.text("two"));
        FlakySpeaker speaker = new FlakySpeaker();
        speaker.failSay = true;
        CompanionBrain brain = brain(gateway, new FakeToolExecutor(), speaker);

        brain.post(said("first"));

        assertFalse(brain.isThinking(), "a broken chat line must not skip the turn cleanup");
        assertFalse(brain.hasPendingWork());
        brain.post(said("second"));
        assertEquals(2, gateway.requests.size(), "the next turn still runs");
        assertFalse(brain.isThinking());
    }

    @Test
    void aThrowingThinkingCannotStallTheTurnLoop() {
        FakeGateway gateway = new FakeGateway();
        gateway.enqueue(FakeGateway.text("one"));
        gateway.enqueue(FakeGateway.text("two"));
        FlakySpeaker speaker = new FlakySpeaker();
        speaker.failThinking = true;
        CompanionBrain brain = brain(gateway, new FakeToolExecutor(), speaker);

        brain.post(said("first"));

        assertEquals(1, gateway.requests.size(), "the turn runs even when the thinking indicator fails");
        assertFalse(brain.isThinking());
        brain.post(said("second"));
        assertEquals(2, gateway.requests.size(), "the next turn still runs");
    }

    @Test
    void aThrowingErrorStillFinishesTheTurnCleanup() {
        FakeGateway gateway = new FakeGateway();
        gateway.enqueueFailure(new LlmException(LlmErrorKind.AUTH, "bad key"));
        gateway.enqueue(FakeGateway.text("back"));
        FlakySpeaker speaker = new FlakySpeaker();
        speaker.failError = true;
        CompanionBrain brain = brain(gateway, new FakeToolExecutor(), speaker);

        brain.post(said("hi"));

        assertFalse(brain.isThinking(), "a failed error line must not skip the turn cleanup");
        brain.post(said("again"));
        assertEquals(List.of("back"), speaker.sent.said);
    }
}
