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
import dev.friendai.features.memory.Subject;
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

    private static final class OwnerState {
        final ConversationExtraction.Journal journal = new ConversationExtraction.Journal();
        int generation;
        boolean inFlight;
    }

    private final Executor executor;
    private final MemoryStore memory;
    private final Function<CompanionSession, LlmGateway> gatewayFor;
    private final UnaryOperator<String> redactor;
    private final Supplier<ServerConfig> config;
    private final Function<UUID, String> ownerName;
    private final MinecraftServer server;
    private final BiPredicate<UUID, String> topicAllowed;
    private final Map<UUID, OwnerState> states = new HashMap<>();

    ConversationExtractionCoordinator(
            MinecraftServer server, MemoryStore memory, AgentGatewayFactory gateways, Supplier<ServerConfig> config) {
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

    void onOwnerJoined(UUID owner) {
        if (!enabled()) return;
        OwnerState state = states.computeIfAbsent(owner, ignored -> new OwnerState());
        state.journal.markSessionStart();
    }

    void onOwnerLeft(UUID owner) {
        OwnerState removed = states.remove(owner);
        if (removed != null) {
            removed.generation++;
            removed.inFlight = false;
        }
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
        state.inFlight = true;
        CompanionId companionId = session.id();
        LlmGateway gateway = gatewayFor.apply(session);
        gateway.completeJson(SYSTEM, List.of(Message.user(transcript.toString())), 1)
                .whenComplete((response, error) -> executor.execute(
                        () -> complete(owner, state, generation, companionId, batch, response, error)));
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

    private void complete(
            UUID owner,
            OwnerState state,
            int generation,
            CompanionId companionId,
            List<ConversationExtraction.Line> batch,
            LlmResponse response,
            Throwable error) {
        if (states.get(owner) != state || state.generation != generation) return;
        state.inFlight = false;
        if (error != null
                || response == null
                || response.text() == null
                || response.text().isBlank()) {
            LOGGER.debug("Conversation memory extraction for {} did not answer; the batch stays pending", owner);
            return;
        }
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
        Caller caller = new Caller(owner, ownerName, AccessLevel.OWNER);
        MemoryActions actions = new MemoryActions(
                book,
                owner,
                caller,
                cfg.memory.limits(),
                System.currentTimeMillis(),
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
        int stored = 0;
        int unsupported = 0;
        for (ConversationExtraction.FactProposal fact : update.facts()) {
            if (!ConversationExtraction.supportedBy(fact.text(), ownerEvidence)) {
                unsupported++;
                continue;
            }
            try {
                actions.rememberFromConversation(fact.category(), fact.text());
                stored++;
            } catch (RuntimeException refused) {
                LOGGER.debug("Conversation memory fact rejected for {}: {}", owner, refused.getMessage());
            }
        }
        boolean traitChanged = applyTraits(owner, companionId, book, update.traits());
        int topicsStored = applyOwnTopics(owner, book, actions, update.topics());
        state.journal.acknowledge(batch);
        LOGGER.info(
                "Conversation memory extraction stored {} fact(s), {} manner update(s) and {} topic(s) for {}"
                        + (unsupported > 0 ? " ({} unsupported dropped)" : ""),
                stored,
                traitChanged ? 1 : 0,
                topicsStored,
                owner,
                unsupported);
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
