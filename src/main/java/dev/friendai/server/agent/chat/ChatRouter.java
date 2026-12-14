package dev.friendai.server.agent.chat;

import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.features.conversation.*;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.server.runtime.ServerRuntime;
import dev.friendai.server.runtime.ServerRuntimeRegistry;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/** Sends chat messages addressed to a companion to the companion that should hear them. */
public final class ChatRouter {
    private ChatRouter() {}

    public static void register() {
        ServerMessageEvents.CHAT_MESSAGE.register((message, sender, params) -> {
            var server = sender.level().getServer();
            if (server != null) {
                ServerRuntimeRegistry.find(server)
                        .ifPresent(runtime -> onChat(runtime, sender, message.signedContent()));
            }
        });
    }

    /**
     * Routes one line.
     *
     * <p>An addressed line names a companion: by the chat prefix, or by opening with one of the speaker's
     * companions' names. That name wins over proximity, is stripped before the brain reads the order, and an
     * ambiguous name asks instead of guessing. An unaddressed line only reaches the speaker's own nearby companion
     * when {@code listenAll} is on, exactly as before.
     */
    public static void onChat(ServerRuntime runtime, ServerPlayer player, String text) {
        boolean ownNear = CompanionRouting.ownWithinHearing(runtime, player);
        // A yes/no answer to a pending trust request is handled before any companion sees the line,
        // but only when the companion is close enough to have heard it.
        if (ownNear && runtime.trust().answer(player, text)) {
            return;
        }
        ServerConfig cfg = runtime.config();
        AddressDetector detector = new AddressDetector(cfg.chat.prefix, cfg.chat.prefix, false, false);
        Optional<String> prefixed = detector.match(text);
        // A line addressed to the whole crew takes its own path; an explicit companion name inside it still wins.
        if (prefixed.isEmpty() && TeamOrdersHandler.intercept(runtime, player, text, BrainEvent.Source.CHAT)) {
            return;
        }
        String named = prefixed.isPresent() ? "" : leadingName(runtime, player, text);
        // The configured default name is how a player addresses their crew as a whole: it routes like an
        // unaddressed line, by proximity, and still reaches nobody when no companion is in hearing.
        boolean byDefaultName = !named.isBlank() && CompanionRouting.isConfiguredName(runtime, named);
        CompanionRouting.Picked picked = prefixed.isPresent() || byDefaultName
                ? CompanionRouting.pick(runtime, player, null)
                : CompanionRouting.pick(runtime, player, named);
        if (picked.picked()) {
            UUID owner = picked.owner().orElseThrow();
            String heard = prefixed.isPresent() ? prefixed.get() : stripLeadingName(named, text);
            Optional<CompanionId> target = picked.id();
            if (LocalOrderExecutor.tryRun(runtime, player, owner, heard, target.orElse(null))) {
                return;
            }
            CompanionRouting.deliver(
                    runtime,
                    player,
                    owner,
                    target.orElse(null),
                    heard,
                    BrainEvent.Source.CHAT,
                    AudienceOrigin.of(false));
            return;
        }
        if (picked.reason() == CompanionPicker.Reason.AMBIGUOUS) {
            player.sendSystemMessage(Component.translatable("friendai.companion.ambiguous"));
            return;
        }
        if (prefixed.isPresent() || (!named.isBlank() && !byDefaultName)) {
            // The line was addressed to a companion, but no reachable one can hear it.
            if (!CompanionRouting.candidates(runtime, player).isEmpty()) {
                player.sendSystemMessage(Component.translatable("friendai.companion.too_far"));
            }
            return;
        }
        // Unaddressed lines only reach the speaker's own companion, never someone else's, and only when that
        // companion is close enough to hear them. A line addressed by the configured default name is one of these.
        if ((cfg.chat.listenAll || byDefaultName) && ownNear) {
            String heard = byDefaultName ? stripLeadingName(named, text) : text;
            Optional<CompanionId> ownId =
                    CompanionRouting.ownBody(runtime, player).map(CompanionRouting.Candidate::id);
            if (ownId.isEmpty()) {
                return;
            }
            if (!LocalOrderExecutor.tryRun(runtime, player, player.getUUID(), heard, ownId.get())) {
                CompanionRouting.deliver(
                        runtime,
                        player,
                        player.getUUID(),
                        ownId.get(),
                        heard,
                        BrainEvent.Source.CHAT,
                        AudienceOrigin.of(false));
            }
            return;
        }
        // The configured name is a crew address, so nobody reached it. Its owner still learns why instead of
        // silence when a body of theirs exists but stands out of earshot, exactly as a typed companion name says.
        if (byDefaultName
                && CompanionRouting.candidates(runtime, player).stream()
                        .anyMatch(candidate -> candidate.owner().equals(player.getUUID()))) {
            player.sendSystemMessage(Component.translatable("friendai.companion.too_far"));
        }
    }

    /** The leading word of the line when it names a loaded companion or the configured default name, else empty. */
    static String leadingName(ServerRuntime runtime, ServerPlayer player, String text) {
        String stripped = text.strip();
        int end = 0;
        while (end < stripped.length()) {
            char c = stripped.charAt(end);
            if (!(Character.isLetterOrDigit(c) || c == '_' || c == '-')) {
                break;
            }
            end++;
        }
        if (end == 0) {
            return "";
        }
        String first = stripped.substring(0, end);
        boolean namesACompanion = CompanionRouting.candidates(runtime, player).stream()
                        .anyMatch(candidate -> candidate.name().equalsIgnoreCase(first))
                || CompanionRouting.isConfiguredName(runtime, first);
        return namesACompanion ? first : "";
    }

    /** The line without the companion name it opens with, so the brain reads an order and not an address. */
    private static String stripLeadingName(String name, String text) {
        if (name == null || name.isBlank()) {
            return text;
        }
        String stripped = text.strip();
        if (!stripped.regionMatches(true, 0, name, 0, name.length())) {
            return text;
        }
        String rest = stripped.substring(name.length()).stripLeading();
        if (!rest.isEmpty() && ",:!".indexOf(rest.charAt(0)) >= 0) {
            rest = rest.substring(1).stripLeading();
        }
        return rest.isBlank() ? text : rest;
    }
}
