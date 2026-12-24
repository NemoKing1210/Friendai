package dev.friendai.server.agent;

import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.turn.LlmGateway;
import dev.friendai.entity.CompanionManager;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.features.memory.ConversationExtraction;
import dev.friendai.features.memory.Fact;
import dev.friendai.features.memory.MemoryActions;
import dev.friendai.features.memory.MemoryBook;
import dev.friendai.features.memory.PendingFact;
import dev.friendai.features.memory.Subject;
import dev.friendai.features.memory.transcript.TranscriptBook;
import dev.friendai.features.memory.transcript.TranscriptEntry;
import dev.friendai.features.social.OwnTopics;
import dev.friendai.features.social.TopicRing;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.social.Traits;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.infrastructure.persistence.memory.MemoryStore;
import dev.friendai.server.runtime.ServerRuntimeRegistry;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Opt-in background condensation of recent conversation lines into ordinary facts. It reuses the existing main
 * gateway once per batch, keeps one request in flight per owner, leaves the journal intact on a failed/empty/stale
 * response, acknowledges a non-empty unreadable response, and stops when memory is disabled.
 */
final class ConversationExtractionCoordinator {
    private static final Logger LOGGER = LoggerFactory.getLogger("friendai/memory-extraction");
    private static final String SYSTEM =
            "You condense a short Minecraft companion conversation into durable facts about the owner and bounded "
                    + "companion growth. Reply ONLY with JSON: {\"facts\":[{\"category\":\"PROFILE|PREFERENCE|PLACE|PROMISE|NOTE\",\"text\":\"...\"}],"
                    + "\"traits\":{\"humour\":1},\"topics\":[\"What would you like to build next?\"]}. "
                    + "Facts: at most 8 short new or corrected facts in the owner's language. Traits: optional object "
                    + "using only humour, warmth, curiosity, energy or teasing with an integer step from -2 to 2; use a "
                    + "negative step when the owner rejects a manner, and request at most one positive growth per reply. "
                    + "Topics: optional list of at most 4 short safe questions in the owner's language the companion "
                    + "could ask later; never invent personal or private details. Never include API keys, tokens, "
                    + "passwords, URLs, control text or coordinate lists; omit anything private or uncertain.";

    /** How many retries one unreadable batch gets before it is dropped, with a bounded doubling pause. */
    private static final int MAX_RETRIES = 2;

    private static final long BASE_RETRY_MILLIS = 1_000L;

    private static final class OwnerState {
        final ConversationExtraction.Journal journal = new ConversationExtraction.Journal();
        int generation;
        boolean inFlight;
        /** How many times the current pending batch was rejected as unreadable; reset on a usable answer. */
        int unreadableRetries;
        /** The earliest wall-clock time the next send may start, so a failing provider is not retried in a tight loop. */
        long notBeforeMillis;
        /** A generation watermark: a transcript clear bumps this, so an extraction built before it is dropped. */
        long clearWatermark;

        /** Whether one retry callback is already queued, so a repeated failure does not pile them up. */
        boolean retryScheduled;

        /** Takes back a departed session's pending journal and its durable progress markers. */
        void restore(Retained kept) {
            journal.copyFrom(kept.journal());
            clearWatermark = kept.clearWatermark();
            unreadableRetries = kept.unreadableRetries();
            notBeforeMillis = kept.notBeforeMillis();
        }
    }

    private final Executor executor;
    private final MemoryStore memory;
    private final Function<CompanionSession, LlmGateway> gatewayFor;
    private final UnaryOperator<String> redactor;
    private final Supplier<ServerConfig> config;
    private final Function<UUID, String> ownerName;
    private final MinecraftServer server;
    private final BiPredicate<UUID, String> topicAllowed;
    /** Optional transcript lookup for safe source links on pending inferred facts; null in pure tests. */
    private Function<UUID, TranscriptBook> transcriptFor = owner -> null;

    private final Map<UUID, OwnerState> states = new HashMap<>();
    /** The wall clock the retry backoff compares against; a test injects a clock it can advance. */
    private java.util.function.LongSupplier clock = System::currentTimeMillis;

    /** Delays one retry callback; a test replaces it with a manually advanced queue. */
    interface RetryScheduler {
        void schedule(long delayMs, Runnable task);
    }

    private static final ScheduledExecutorService RETRY_TIMER = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "friendai-memory-retry");
        thread.setDaemon(true);
        return thread;
    });

    private RetryScheduler retryScheduler =
            (delayMs, task) -> RETRY_TIMER.schedule(task, Math.max(0L, delayMs), TimeUnit.MILLISECONDS);

    ConversationExtractionCoordinator(
            MinecraftServer server, MemoryStore memory, AgentGatewayFactory gateways, Supplier<ServerConfig> config) {
        this(server, memory, gateways, config, owner -> null);
    }

    ConversationExtractionCoordinator(
            MinecraftServer server,
            MemoryStore memory,
            AgentGatewayFactory gateways,
            Supplier<ServerConfig> config,
            Function<UUID, TranscriptBook> transcriptFor) {
        this(
                server::execute,
                memory,
                gateways::main,
                gateways.redactor(),
                config,
                owner -> {
                    ServerPlayer player = server.getPlayerList().getPlayer(owner);
                    return player == null ? null : player.getName().getString();
                },
                server,
                (owner, id) -> ServerRuntimeRegistry.find(server)
                        .map(runtime -> runtime.socialDirector().allowsTopic(owner, id))
                        .orElse(true));
        this.transcriptFor = transcriptFor == null ? owner -> null : transcriptFor;
    }

    ConversationExtractionCoordinator(
            Executor executor,
            MemoryStore memory,
            Function<CompanionSession, LlmGateway> gatewayFor,
            UnaryOperator<String> redactor,
            Supplier<ServerConfig> config,
            Function<UUID, String> ownerName) {
        this(executor, memory, gatewayFor, redactor, config, ownerName, null, (owner, id) -> true);
    }

    ConversationExtractionCoordinator(
            Executor executor,
            MemoryStore memory,
            Function<CompanionSession, LlmGateway> gatewayFor,
            UnaryOperator<String> redactor,
            Supplier<ServerConfig> config,
            Function<UUID, String> ownerName,
            MinecraftServer server,
            BiPredicate<UUID, String> topicAllowed) {
        this.executor = executor;
        this.memory = memory;
        this.gatewayFor = gatewayFor;
        this.redactor = redactor;
        this.config = config;
        this.ownerName = ownerName;
        this.server = server;
        this.topicAllowed = topicAllowed == null ? (owner, id) -> true : topicAllowed;
    }

    /** Test seam: gives pending extraction source links from a live transcript book. */
    ConversationExtractionCoordinator withTranscripts(Function<UUID, TranscriptBook> transcriptFor) {
        this.transcriptFor = transcriptFor == null ? owner -> null : transcriptFor;
        return this;
    }

    /** Test seam: the clock the bounded retry backoff reads. */
    ConversationExtractionCoordinator withClock(java.util.function.LongSupplier clock) {
        this.clock = clock == null ? System::currentTimeMillis : clock;
        return this;
    }

    /** At most this many departed owners keep a pending journal, so a busy server cannot grow the map forever. */
    private static final int MAX_RETAINED_OWNERS = 64;

    void onOwnerJoined(UUID owner) {
        if (owner == null) return;
        // A short session's unprocessed lines survive a reconnect: the journal kept by onOwnerLeft is taken back and
        // continues, so a line that arrived before a disconnect is still condensed instead of being silently lost.
        Retained kept = retained.remove(owner);
        if (!enabled()) return;
        OwnerState state = states.computeIfAbsent(owner, ignored -> new OwnerState());
        if (kept != null) state.restore(kept);
        state.journal.markSessionStart();
    }

    void onOwnerLeft(UUID owner) {
        OwnerState removed = states.remove(owner);
        if (removed != null) {
            removed.generation++;
            removed.inFlight = false;
            // Keep the unacknowledged journal and the clear watermark, so a later join condenses what this session
            // never got to. Only the in-flight marker and generation are dropped.
            retained.put(
                    owner,
                    new Retained(
                            removed.journal,
                            removed.clearWatermark,
                            removed.unreadableRetries,
                            removed.notBeforeMillis));
            while (retained.size() > MAX_RETAINED_OWNERS) {
                // Drop the oldest departure: its journal is the one most likely to be stale by now, and the map
                // must not grow with the number of players who ever visited.
                java.util.Iterator<UUID> order = retained.keySet().iterator();
                if (!order.hasNext()) break;
                retained.remove(order.next());
            }
        }
    }

    /** A journal kept across a disconnect, so a short session does not lose its valid pending material. */
    private record Retained(
            ConversationExtraction.Journal journal, long clearWatermark, int unreadableRetries, long notBeforeMillis) {}

    private final Map<UUID, Retained> retained = new HashMap<>();

    /**
     * The owner's transcript was cleared: every line the coordinator still holds, and any extraction already in
     * flight, belongs to deleted conversation and must never be written. The watermark makes the in-flight pass drop
     * silently instead of resurrecting cleared material.
     */
    void onTranscriptCleared(UUID owner) {
        if (owner == null) return;
        retained.remove(owner);
        // Pending inferred proposals came from the cleared conversation and must not outlive it, even when this
        // coordinator never observed a live session for the owner.
        if (memory != null) memory.book(owner).clearPendingFacts();
        OwnerState state = states.get(owner);
        if (state == null) return;
        state.clearWatermark++;
        state.generation++;
        state.inFlight = false;
        state.journal.acknowledge();
        state.unreadableRetries = 0;
        state.notBeforeMillis = 0L;
    }

    void close() {
        for (OwnerState state : states.values()) {
            state.generation++;
            state.inFlight = false;
        }
        states.clear();
    }

    void observePlayer(CompanionSession session, UUID owner, String text) {
        // A player line is scoped to the companion it was addressed to: the same owner talking to two bodies holds two
        // separate exchanges, and neither may lend its words to the other's facts.
        observe(session, owner, dev.friendai.features.memory.transcript.Speaker.PLAYER, text);
    }

    void observeReply(CompanionSession session, UUID owner, String text) {
        if (text == null || text.isBlank() || "[silent]".equals(text.strip())) return;
        observe(session, owner, dev.friendai.features.memory.transcript.Speaker.COMPANION, text);
    }

    private void observe(
            CompanionSession session,
            UUID owner,
            dev.friendai.features.memory.transcript.Speaker speaker,
            String text) {
        if (!enabled() || text == null || text.isBlank()) return;
        OwnerState state = states.computeIfAbsent(owner, ignored -> new OwnerState());
        String companion = session == null ? "" : session.id().toString();
        state.journal.record(speaker, ConversationExtraction.maskSensitive(redactor.apply(text)), companion);
        condense(session, owner, state);
    }

    private boolean enabled() {
        ServerConfig cfg = config.get();
        return cfg != null && cfg.memory.enabled && cfg.memory.conversationExtraction;
    }

    private void condense(CompanionSession session, UUID owner, OwnerState state) {
        if (state.inFlight || !state.journal.due()) return;
        long now = clock.getAsLong();
        if (state.notBeforeMillis > now) {
            // A rejected answer schedules a bounded backoff instead of hammering the provider with the same batch.
            scheduleRetry(session, owner, state, state.notBeforeMillis - now);
            return;
        }
        // One pass reads one companion's exchange at a time. The journal still holds the other bodies' lines, so
        // neither the transcript nor the traits it proposes can mix two companions into one owner fact.
        String companion = session == null ? "" : session.id().toString();
        List<ConversationExtraction.Line> batch = exchangeOf(state.journal.snapshot(), companion);
        if (batch.isEmpty()) return;
        StringBuilder transcript = new StringBuilder();
        for (ConversationExtraction.Line line : batch) {
            transcript
                    .append(
                            line.speaker() == dev.friendai.features.memory.transcript.Speaker.PLAYER
                                    ? "Player: "
                                    : "Companion: ")
                    .append(line.text())
                    .append('\n');
        }
        int generation = ++state.generation;
        long clearWatermark = state.clearWatermark;
        state.inFlight = true;
        CompanionId companionId = session.id();
        LlmGateway gateway = gatewayFor.apply(session);
        gateway.completeJson(SYSTEM, List.of(Message.user(transcript.toString())), 1)
                .whenComplete((response, error) -> executor.execute(() -> complete(
                        session, owner, state, generation, clearWatermark, companionId, batch, response, error)));
    }

    /**
     * The lines of the batch that belong to one companion's exchange: its own lines plus the owner player lines in
     * that same exchange. A player line is tagged with the companion it was addressed to, so an untagged line (older
     * data) counts for every body, and another body's line is never lent to this one.
     */
    static List<ConversationExtraction.Line> exchangeOf(List<ConversationExtraction.Line> snapshot, String companion) {
        List<ConversationExtraction.Line> batch = new ArrayList<>();
        for (ConversationExtraction.Line line : snapshot) {
            boolean sameBody = line.companion().isEmpty() || companion.equals(line.companion());
            if (sameBody) batch.add(line);
        }
        return batch;
    }

    /**
     * A single pending retry timer per owner state; a later failure reuses it through the notBefore gate, so a
     * failing provider cannot schedule an unbounded number of callbacks.
     */
    private void scheduleRetry(CompanionSession session, UUID owner, OwnerState state, long delayMs) {
        if (state.retryScheduled) return;
        state.retryScheduled = true;
        retryScheduler.schedule(
                delayMs,
                () -> executor.execute(() -> {
                    // The timer itself is not a clock: after the delay the retry is queued on the server executor, and
                    // only
                    // an owner state that is still live and past its backoff gate sends again.
                    if (states.get(owner) != state) return;
                    state.retryScheduled = false;
                    condense(session, owner, state);
                }));
    }

    /** Test seam: drives retry delays deterministically without sleeping. */
    ConversationExtractionCoordinator withRetryScheduler(RetryScheduler scheduler) {
        this.retryScheduler = scheduler;
        return this;
    }

    private void complete(
            CompanionSession session,
            UUID owner,
            OwnerState state,
            int generation,
            long clearWatermark,
            CompanionId companionId,
            List<ConversationExtraction.Line> batch,
            LlmResponse response,
            Throwable error) {
        if (states.get(owner) != state || state.generation != generation) return;
        state.inFlight = false;
        if (state.clearWatermark != clearWatermark) {
            // The owner cleared the transcript while this pass was in the air: it must not recreate what was deleted.
            LOGGER.debug("Conversation memory extraction for {} dropped after a transcript clear", owner);
            return;
        }
        if (error != null
                || response == null
                || response.text() == null
                || response.text().isBlank()) {
            // A cancelled generation and a genuine empty answer are different outcomes, but neither is a usable
            // extraction; a blank valid answer is still acknowledged so a permanently silent provider cannot wedge
            // the journal forever.
            if (response != null
                    && error == null
                    && response.text() != null
                    && response.text().isBlank()) {
                state.journal.acknowledge(batch);
                return;
            }
            state.unreadableRetries++;
            if (state.unreadableRetries > MAX_RETRIES) {
                // The batch keeps failing to produce anything usable; drop it rather than retry the same lines
                // forever, and record that the material was lost rather than silently pretending it was stored.
                LOGGER.warn(
                        "Conversation memory extraction for {} gave up after {} attempts; dropping {} pending line(s)",
                        owner,
                        MAX_RETRIES + 1,
                        batch.size());
                state.journal.acknowledge(batch);
                state.unreadableRetries = 0;
                state.notBeforeMillis = 0L;
                return;
            }
            long pause = BASE_RETRY_MILLIS << Math.min(4, state.unreadableRetries - 1);
            state.notBeforeMillis = clock.getAsLong() + pause;
            LOGGER.debug(
                    "Conversation memory extraction for {} did not answer; retrying in {} ms (attempt {}/{})",
                    owner,
                    pause,
                    state.unreadableRetries,
                    MAX_RETRIES + 1);
            scheduleRetry(session, owner, state, pause);
            return;
        }
        state.unreadableRetries = 0;
        state.notBeforeMillis = 0L;
        ServerConfig cfg = config.get();
        if (cfg == null || !cfg.memory.enabled || !cfg.memory.conversationExtraction) return;
        ConversationExtraction.Update update;
        try {
            update = ConversationExtraction.parseUpdate(
                    response.text(), ConversationExtraction.MAX_FACTS, cfg.memory.maxFactChars);
        } catch (IllegalArgumentException unreadable) {
            state.journal.acknowledge(batch);
            LOGGER.warn(
                    "Conversation memory extraction for {} returned an unusable response: {}",
                    owner,
                    unreadable.getMessage());
            return;
        }
        MemoryBook book = memory.book(owner);
        String name = ownerName.apply(owner);
        String ownerName = name == null ? "owner" : name;
        long now = System.currentTimeMillis();
        Caller caller = new Caller(owner, ownerName, AccessLevel.OWNER);
        MemoryActions actions = new MemoryActions(
                book,
                owner,
                caller,
                cfg.memory.limits(),
                now,
                name1 -> Optional.empty(),
                redactor,
                cfg.memory.compactAtPercent,
                cfg.memory.compactionEnabled);
        // Only the owner's own lines of this exchange are evidence: a fact the model cannot tie back to something
        // the owner said is an inference about someone else's words and is dropped instead of stored. Lines the
        // journal did not tag (older data, or a legacy caller) are owner evidence too, since only an owner line ever
        // entered untagged.
        List<String> ownerEvidence = new ArrayList<>();
        for (ConversationExtraction.Line line : batch) {
            if (line.speaker() == dev.friendai.features.memory.transcript.Speaker.PLAYER) {
                ownerEvidence.add(line.text());
            }
        }
        boolean review = cfg.memory.reviewConversationFacts;
        List<Long> sourceLinks = review ? sourceEntryIds(owner, companionId, ownerEvidence) : List.of();
        int stored = 0;
        int pending = 0;
        int unsupported = 0;
        for (ConversationExtraction.FactProposal fact : update.facts()) {
            if (!ConversationExtraction.supportedBy(fact.text(), ownerEvidence)) {
                unsupported++;
                continue;
            }
            try {
                if (review) {
                    if (book.stagePendingFact(fact.category(), fact.text(), sourceLinks, now, cfg.memory.limits())
                            .isPresent()) {
                        pending++;
                    }
                } else {
                    actions.rememberFromConversation(fact.category(), fact.text());
                    stored++;
                }
            } catch (RuntimeException refused) {
                LOGGER.debug("Conversation memory fact rejected for {}: {}", owner, refused.getMessage());
            }
        }
        boolean traitChanged = applyTraits(owner, companionId, book, update.traits());
        int topicsStored = applyOwnTopics(owner, book, actions, update.topics());
        state.journal.acknowledge(batch);
        LOGGER.info(
                "Conversation memory extraction stored {} fact(s), queued {} pending review, {} manner update(s) and "
                        + "{} topic(s) for {}"
                        + (unsupported > 0 ? " ({} unsupported dropped)" : ""),
                stored,
                pending,
                traitChanged ? 1 : 0,
                topicsStored,
                owner,
                unsupported);
    }

    /**
     * Safe source links for pending proposals: ids of the owner's public transcript lines that are still retained and
     * match owner evidence in this batch. Only ids travel, never the line text, so private content is never copied.
     */
    private List<Long> sourceEntryIds(UUID owner, CompanionId companionId, List<String> ownerEvidence) {
        if (ownerEvidence.isEmpty()) return List.of();
        TranscriptBook transcript = transcriptFor.apply(owner);
        if (transcript == null) return List.of();
        long now = clock.getAsLong();
        long cutoff = transcript.retentionCutoff(now);
        List<TranscriptEntry> entries = new ArrayList<>(transcript.query(owner, cutoff, 0, 200, false, companionId));
        java.util.LinkedHashSet<Long> ids = new java.util.LinkedHashSet<>();
        for (int i = entries.size() - 1; i >= 0 && ids.size() < PendingFact.MAX_SOURCE_LINKS; i--) {
            TranscriptEntry entry = entries.get(i);
            if (entry.speaker() != dev.friendai.features.memory.transcript.Speaker.PLAYER) continue;
            if (!entry.audience().broadcast()) continue;
            for (String evidence : ownerEvidence) {
                if (entry.text().equals(evidence)
                        || entry.text().startsWith(evidence)
                        || evidence.startsWith(entry.text())) {
                    ids.add(entry.id());
                    break;
                }
            }
        }
        return List.copyOf(ids);
    }

    /** Applies at most one positive manner step and immediate drops; rejected manners never grow back. */
    private boolean applyTraits(
            UUID owner,
            CompanionId companionId,
            MemoryBook book,
            List<ConversationExtraction.TraitProposal> proposals) {
        if (companionId == null || proposals.isEmpty()) return false;
        Set<Traits.Kind> rejected = rejectedManners(owner, book);
        Traits current = currentTraits(companionId, book);
        List<Traits.Kind> softened = new ArrayList<>();
        List<Traits.Kind> grown = new ArrayList<>();
        for (ConversationExtraction.TraitProposal proposal : proposals) {
            if (proposal.step() < 0) softened.add(proposal.kind());
            else if (proposal.step() > 0) grown.add(proposal.kind());
        }
        Traits next = current.adapt(rejected, softened, grown);
        if (next.equals(current)) return false;
        book.setCompanionTraits(companionId, next);
        if (server != null) {
            CompanionManager.get(server).findById(companionId).ifPresent(loaded -> loaded.adoptTraits(next));
        }
        return true;
    }

    private Traits currentTraits(CompanionId companionId, MemoryBook book) {
        return book.companionTraits(companionId).orElseGet(() -> {
            if (server != null) {
                var loaded = CompanionManager.get(server).findById(companionId);
                if (loaded.isPresent()) return loaded.get().traits();
            }
            return Traits.initialFor(companionId, -1L);
        });
    }

    private static Set<Traits.Kind> rejectedManners(UUID owner, MemoryBook book) {
        Set<Traits.Kind> rejected = EnumSet.noneOf(Traits.Kind.class);
        Subject subject = Subject.player(owner);
        for (Fact fact : book.facts(subject)) {
            if (fact.category() != dev.friendai.features.memory.Category.PREFERENCE) continue;
            for (Traits.Kind kind : Traits.Kind.values()) {
                if (fact.text().equals("dislikes a " + kind.name().toLowerCase(Locale.ROOT) + " manner")) {
                    rejected.add(kind);
                }
            }
        }
        return rejected;
    }

    /** Stores bounded, safe own-topic questions that are not already known or raised. */
    private int applyOwnTopics(UUID owner, MemoryBook book, MemoryActions actions, List<String> proposed) {
        if (proposed.isEmpty()) return 0;
        List<Fact> facts = book.facts(Subject.player(owner));
        List<String> existing = new ArrayList<>(OwnTopics.fromFacts(facts));
        int room = OwnTopics.MAX_TOPICS - existing.size();
        if (room <= 0) return 0;
        Set<String> existingIds = new java.util.HashSet<>();
        for (String topic : existing) {
            existingIds.add("own:" + topic.toLowerCase(Locale.ROOT));
        }
        TopicRing ring = TopicRing.of(new ArrayList<>(existingIds));
        String language = book.ownerLanguage(owner).orElse(null);
        List<String> safe = OwnTopics.allowed(proposed, ring, language);
        int stored = 0;
        for (String topic : safe) {
            if (stored >= room) break;
            String id = "own:" + topic.toLowerCase(Locale.ROOT);
            if (!topicAllowed.test(owner, id)) continue;
            try {
                actions.rememberOwnTopic(topic);
                existing.add(topic);
                stored++;
            } catch (RuntimeException refused) {
                LOGGER.debug("Own topic rejected for {}: {}", owner, refused.getMessage());
            }
        }
        return stored;
    }
}
