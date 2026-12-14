package dev.friendai.server.net;

import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.features.conversation.AudienceOrigin;
import dev.friendai.features.conversation.CompanionPicker;
import dev.friendai.features.speech.VoiceTranscript;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.protocol.ProtocolFamily;
import dev.friendai.protocol.speech.SpeechAcknowledgement;
import dev.friendai.protocol.speech.SpeechAcknowledgementProtocolViewCodec;
import dev.friendai.server.agent.chat.CompanionRouting;
import dev.friendai.server.agent.chat.LocalOrderExecutor;
import dev.friendai.server.agent.chat.TeamOrdersHandler;
import dev.friendai.server.runtime.ServerRuntime;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/**
 * Server side of voice input: validates the transcript, hands it to the companion that should hear it and tells the
 * speaker what happened to it. Every admitted transcript gets exactly one acknowledgement carrying its request id, so
 * a silent HUD can never stand for an ignored command.
 */
public final class VoiceTranscriptHandler {

    private VoiceTranscriptHandler() {}

    public static void handle(AuthenticatedRequestContext context, String text) {
        ServerPlayer player = context.player();
        ServerRuntime runtime = context.runtime();
        var server = player.level().getServer();
        if (server != null && !server.isSameThread()) {
            // Network threads call this directly; all world and memory access belongs to the server thread.
            server.execute(() -> handle(context, text));
            return;
        }
        if (text == null || text.isBlank()) {
            // A blank line is never sent by the client; there is nothing to acknowledge.
            return;
        }
        String clean = VoiceTranscript.normalize(text);
        if (VoiceTranscript.wireBytes(clean) > VoiceTranscript.MAX_WIRE_BYTES) {
            acknowledge(context, SpeechAcknowledgement.Outcome.TOO_LONG);
            return;
        }
        boolean ownNear = CompanionRouting.ownWithinHearing(runtime, player);
        // A yes/no answer to a pending trust request is handled before the line reaches any companion,
        // but only when the companion is close enough to have heard it.
        if (ownNear && runtime.trust().answer(player, clean)) {
            acknowledge(context, SpeechAcknowledgement.Outcome.ACCEPTED);
            return;
        }
        if (!runtime.protocolConnections().voiceLimiter().tryAcquire(player.getUUID())) {
            acknowledge(context, SpeechAcknowledgement.Outcome.RATE_LIMITED);
            return;
        }
        // A spoken line may address the whole crew; an explicit companion name inside it still wins.
        if (TeamOrdersHandler.intercept(runtime, player, clean, BrainEvent.Source.VOICE)) {
            acknowledge(context, SpeechAcknowledgement.Outcome.ACCEPTED);
            return;
        }
        // A spoken line may name one companion, exactly like a typed one: the name is stripped before the order is
        // read, and a name that two candidates share asks instead of reaching whoever happens to be nearest. The
        // configured default name is the crew address rather than one body's name, so it routes by proximity exactly
        // as an unaddressed line does; every default summon carries that tag, and reading it as an explicit name
        // would make it ambiguous for every owner on a server with two of them.
        String addressed = leadingName(runtime, player, clean);
        boolean byDefaultName = !addressed.isBlank() && CompanionRouting.isConfiguredName(runtime, addressed);
        CompanionRouting.Picked picked = CompanionRouting.pick(runtime, player, byDefaultName ? null : addressed);
        Optional<UUID> owner = picked.owner();
        if (owner.isEmpty()) {
            boolean hasOwn = CompanionRouting.candidates(runtime, player).stream()
                    .anyMatch(candidate -> candidate.owner().equals(player.getUUID()));
            acknowledge(
                    context,
                    picked.reason() == CompanionPicker.Reason.AMBIGUOUS
                            ? SpeechAcknowledgement.Outcome.AMBIGUOUS
                            : hasOwn
                                    ? SpeechAcknowledgement.Outcome.TOO_FAR
                                    : SpeechAcknowledgement.Outcome.NO_COMPANION);
            player.sendSystemMessage(Component.translatable(
                    switch (picked.reason()) {
                        case AMBIGUOUS -> "friendai.companion.ambiguous";
                        case NO_MATCH -> hasOwn ? "friendai.companion.too_far" : "friendai.voice.need_companion";
                        default -> "friendai.companion.too_far";
                    }));
            return;
        }
        // Accepted before the turn is delivered: the confirmation must not wait for a model reply.
        acknowledge(context, SpeechAcknowledgement.Outcome.ACCEPTED);
        String name = player.getName().getString();
        String heard = stripLeadingName(addressed, clean);
        // Push-to-talk is private: the transcript line and the reply stay with the player who spoke.
        player.sendSystemMessage(Component.translatable("friendai.voice.chat_line", name, heard), false);
        // A spoken line gets the same exact-order shortcut as an addressed chat line, so a stop or follow phrase works
        // at once, without a model and with the provider offline. Anything the grammar does not claim still reaches
        // the brain exactly as before.
        Optional<CompanionId> target = picked.id();
        if (LocalOrderExecutor.tryRun(runtime, player, owner.get(), heard, target.orElse(null))) {
            return;
        }
        CompanionRouting.deliver(
                runtime,
                player,
                owner.get(),
                target.orElse(null),
                heard,
                BrainEvent.Source.VOICE,
                AudienceOrigin.of(true));
    }

    /** The leading word of the line when it names one of the loaded companions, otherwise empty. */
    private static String leadingName(ServerRuntime runtime, ServerPlayer player, String text) {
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
                .anyMatch(candidate -> candidate.name().equalsIgnoreCase(first));
        return namesACompanion ? first : "";
    }

    /** The line without the companion name it opens with, so the order is read as an order and not an address. */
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

    private static void acknowledge(AuthenticatedRequestContext context, SpeechAcknowledgement.Outcome outcome) {
        byte[] frame =
                SpeechAcknowledgementProtocolViewCodec.encode(new SpeechAcknowledgement(outcome), context.requestId());
        context.runtime().protocolConnections().sendView(context.player(), ProtocolFamily.SPEECH, frame);
    }
}
