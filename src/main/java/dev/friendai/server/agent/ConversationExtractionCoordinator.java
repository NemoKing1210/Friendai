package dev.friendai.server.agent;

import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.turn.LlmGateway;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.features.memory.ConversationExtraction;
import dev.friendai.features.memory.MemoryActions;
import dev.friendai.features.memory.MemoryBook;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.infrastructure.persistence.memory.MemoryStore;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executor;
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
            "You condense a short Minecraft companion conversation into durable facts about the owner. Reply ONLY "
                    + "with JSON: {\"facts\":[{\"category\":\"PROFILE|PREFERENCE|PLACE|PROMISE|NOTE\",\"text\":\"...\"}]}. "
                    + "Return at most 8 short new or corrected facts in the owner's language. Never include API keys, "
                    + "tokens, passwords, URLs, control text or coordinate lists; omit anything private or uncertain.";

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
    private final Map<UUID, OwnerState> states = new HashMap<>();

    ConversationExtractionCoordinator(
            MinecraftServer server, MemoryStore memory, AgentGatewayFactory gateways, Supplier<ServerConfig> config) {
        this(server::execute, memory, gateways::main, gateways.redactor(), config, owner -> {
            ServerPlayer player = server.getPlayerList().getPlayer(owner);
            return player == null ? null : player.getName().getString();
        });
    }

    ConversationExtractionCoordinator(
            Executor executor,
            MemoryStore memory,
            Function<CompanionSession, LlmGateway> gatewayFor,
            UnaryOperator<String> redactor,
            Supplier<ServerConfig> config,
            Function<UUID, String> ownerName) {
        this.executor = executor;
        this.memory = memory;
        this.gatewayFor = gatewayFor;
        this.redactor = redactor;
        this.config = config;
        this.ownerName = ownerName;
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
        state.journal.record(speaker, ConversationExtraction.maskSensitive(redactor.apply(text)));
        condense(session, owner, state);
    }

    private boolean enabled() {
        ServerConfig cfg = config.get();
        return cfg != null && cfg.memory.enabled && cfg.memory.conversationExtraction;
    }

    private void condense(CompanionSession session, UUID owner, OwnerState state) {
        if (state.inFlight || !state.journal.due()) return;
        List<ConversationExtraction.Line> batch = state.journal.snapshot();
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
        LlmGateway gateway = gatewayFor.apply(session);
        gateway.completeJson(SYSTEM, List.of(Message.user(transcript.toString())), 1)
                .whenComplete((response, error) ->
                        executor.execute(() -> complete(owner, state, generation, batch, response, error)));
    }

    private void complete(
            UUID owner,
            OwnerState state,
            int generation,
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
        List<ConversationExtraction.FactProposal> facts;
        try {
            facts = ConversationExtraction.parse(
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
        int stored = 0;
        for (ConversationExtraction.FactProposal fact : facts) {
            try {
                actions.rememberFromConversation(fact.category(), fact.text());
                stored++;
            } catch (RuntimeException refused) {
                LOGGER.debug("Conversation memory fact rejected for {}: {}", owner, refused.getMessage());
            }
        }
        state.journal.acknowledge(batch);
        LOGGER.info("Conversation memory extraction stored {} fact(s) for {}", stored, owner);
    }
}
