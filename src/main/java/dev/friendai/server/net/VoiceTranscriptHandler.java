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
        handle(context, new dev.friendai.protocol.speech.SpeechRequest.Transcript(text));
    }

    public static void handle(
            AuthenticatedRequestContext context, dev.friendai.protocol.speech.SpeechRequest.Transcript request) {
        ServerPlayer player = context.player();
        ServerRuntime runtime = context.runtime();
        var server = player.level().getServer();
        if (server != null && !server.isSameThread()) {
            // Network threads call this directly; all world and memory access belongs to the server thread.
            server.execute(() -> handle(context, request));
            return;
        }
        String clean = VoiceTranscript.normalize(request.text());
        if (clean.isEmpty()) {
            // A blank line (or one made only of recognizer tokens) is never sent; there is nothing to acknowledge.
            return;
        }
        dev.friendai.features.speech.SpeechRecognition recognition = new dev.friendai.features.speech.SpeechRecognition(
                clean, request.alternatives(), request.confidencePercent());
        boolean recognitionUnsure = recognition.uncertain();
        if (VoiceTranscript.wireBytes(clean) > VoiceTranscript.MAX_WIRE_BYTES) {
            acknowledge(context, SpeechAcknowledgement.Outcome.TOO_LONG);
            return;
        }
        boolean ownNear = CompanionRouting.ownWithinHearing(runtime, player);
        // A spoken yes or no to a pending small-chore offer resolves exactly as the typed one does: the owner's
        // answer must not depend on whether they typed it or said it.
        if (runtime.activityOffers().answer(runtime, player, clean)) {
            acknowledge(context, SpeechAcknowledgement.Outcome.ACCEPTED);
            return;
        }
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
        TeamOrdersHandler.Intercept crew = TeamOrdersHandler.intercept(runtime, player, clean, BrainEvent.Source.VOICE);
        if (crew != TeamOrdersHandler.Intercept.NOT_HANDLED) {
            acknowledge(
                    context,
                    crew == TeamOrdersHandler.Intercept.ACCEPTED
                            ? SpeechAcknowledgement.Outcome.ACCEPTED
                            : SpeechAcknowledgement.Outcome.REFUSED);
            return;
        }
        // A spoken line may name one companion, exactly like a typed one: the name is stripped before the order is
        // read, and a name that two candidates share asks instead of reaching whoever happens to be nearest. The
        // configured default name is the crew address rather than one body's name, so it routes by proximity exactly
        // as an unaddressed line does; every default summon carries that tag, and reading it as an explicit name
        // would make it ambiguous for every owner on a server with two of them.
        String addressed = CompanionRouting.leadingName(runtime, player, clean, false);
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
        String heard = CompanionRouting.stripLeadingName(addressed, clean);
        // Push-to-talk is private: the transcript line and the reply stay with the player who spoke.
        player.sendSystemMessage(Component.translatable("friendai.voice.chat_line", name, heard), false);
        // A spoken line reaches the brain for model interpretation exactly like an addressed chat line; explicit
        // controls (the companion menu and commands) remain available without a provider.
        Optional<CompanionId> target = picked.id();
        // A near-miss on an item name is not acted on locally: it is recorded and handed to the brain, which asks which
        // item was meant before an expensive order runs. A clear line keeps its immediate local-control fast path.
        var ambiguity = dev.friendai.features.speech.VoiceUncertainty.ambiguousItem(heard, itemRegistryIds());
        // A spoken companion name may be a slip from two crew members' names ("Ad" for Ada or Ado); the line is
        // handed to the brain as an ambiguity rather than routed to whoever happens to be nearest.
        if (ambiguity.isEmpty()) {
            ambiguity = dev.friendai.features.speech.VoiceUncertainty.ambiguousCompanion(
                    heard, spokenCompanionNames(runtime, player));
        }
        // A count one transcription slip from another ("twenty" against "twenty-one") is clarified the same way: an
        // expensive order must not spend a number the speaker never said.
        if (ambiguity.isEmpty()) {
            ambiguity = dev.friendai.features.speech.VoiceUncertainty.ambiguousCount(heard);
        }
        if (ambiguity.isEmpty()
                && !recognitionUnsure
                && LocalOrderExecutor.tryRun(runtime, player, owner.get(), heard, target.orElse(null))) {
            return;
        }
        if (recognitionUnsure) {
            runtime.sessions()
                    .debug()
                    .logOf(owner.get())
                    .add(
                            dev.friendai.foundation.diagnostics.LogKind.MANUAL,
                            "voice uncertainty: " + recognition.uncertaintyLabel());
        }
        if (ambiguity.isPresent()) {
            runtime.sessions()
                    .debug()
                    .logOf(owner.get())
                    .add(
                            dev.friendai.foundation.diagnostics.LogKind.MANUAL,
                            "voice ambiguity: '" + ambiguity.get().word() + "' could be "
                                    + String.join(" or ", ambiguity.get().candidates()));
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

    /** The names the crew around this speaker answers to, for the spoken-name resolver. */
    private static java.util.Set<String> spokenCompanionNames(ServerRuntime runtime, ServerPlayer player) {
        java.util.Set<String> names = new java.util.HashSet<>();
        for (var candidate : CompanionRouting.candidates(runtime, player)) {
            if (candidate.name() != null && !candidate.name().isBlank()) names.add(candidate.name());
        }
        return names;
    }

    /** Every registered item id, built once and reused by every spoken line's item resolver. */
    private static volatile java.util.Set<String> itemIds;

    private static java.util.Set<String> itemRegistryIds() {
        java.util.Set<String> cached = itemIds;
        if (cached != null) {
            return cached;
        }
        synchronized (VoiceTranscriptHandler.class) {
            if (itemIds == null) {
                java.util.Set<String> ids = new java.util.HashSet<>();
                for (var key : net.minecraft.core.registries.BuiltInRegistries.ITEM.keySet()) {
                    ids.add(key.toString());
                }
                itemIds = java.util.Set.copyOf(ids);
            }
            return itemIds;
        }
    }

    private static void acknowledge(AuthenticatedRequestContext context, SpeechAcknowledgement.Outcome outcome) {
        byte[] frame =
                SpeechAcknowledgementProtocolViewCodec.encode(new SpeechAcknowledgement(outcome), context.requestId());
        context.runtime().protocolConnections().sendView(context.player(), ProtocolFamily.SPEECH, frame);
    }
}
