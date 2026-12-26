package dev.friendai.server.net;

import dev.friendai.agent.turn.BrainEvent;
import dev.friendai.features.conversation.AddressDetector;
import dev.friendai.features.conversation.AudienceOrigin;
import dev.friendai.features.conversation.CompanionPicker;
import dev.friendai.features.speech.VoiceTranscript;
import dev.friendai.protocol.ProtocolFamily;
import dev.friendai.protocol.speech.SpeechAcknowledgement;
import dev.friendai.protocol.speech.SpeechAcknowledgementProtocolViewCodec;
import dev.friendai.server.agent.chat.CompanionRouting;
import dev.friendai.server.agent.chat.ConversationFeedback;
import dev.friendai.server.agent.chat.ConversationRouter;
import dev.friendai.server.agent.chat.LocalOrderExecutor;
import dev.friendai.server.runtime.ServerRuntime;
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
        if (!runtime.protocolConnections().voiceLimiter().tryAcquire(player.getUUID())) {
            acknowledge(context, SpeechAcknowledgement.Outcome.RATE_LIMITED);
            return;
        }
        // A spoken yes or no to a pending small-chore offer resolves exactly as the typed one does: the owner's
        // answer must not depend on whether they typed it or said it.
        if (!recognitionUnsure && runtime.activityOffers().answer(runtime, player, clean)) {
            acknowledge(context, SpeechAcknowledgement.Outcome.ACCEPTED);
            return;
        }
        // A yes/no answer to a pending trust request is handled before the line reaches any companion,
        // but only when the companion is close enough to have heard it.
        if (!recognitionUnsure
                && CompanionRouting.ownWithinHearing(runtime, player)
                && runtime.trust().answer(player, clean)) {
            acknowledge(context, SpeechAcknowledgement.Outcome.ACCEPTED);
            return;
        }
        // A spoken line may address the whole crew, name one companion, or continue the conversation focus.
        // The configured default name selects a recipient again, even if the speaker was talking to someone else.
        // Every default summon carries that tag, so matching it as an individual name would make it ambiguous
        // as soon as two default-named companions were within hearing.
        String addressed = CompanionRouting.leadingName(runtime, player, clean);
        boolean byDefaultName = !addressed.isBlank() && CompanionRouting.isConfiguredName(runtime, addressed);
        String explicitName = !addressed.isBlank() && !byDefaultName ? addressed : "";
        String routeText = byDefaultName ? AddressDetector.stripLeadingName(addressed, clean) : clean;
        ConversationRouter.Result routed = ConversationRouter.resolve(
                runtime,
                player,
                routeText,
                BrainEvent.Source.VOICE,
                explicitName,
                byDefaultName,
                false,
                false,
                !recognitionUnsure);
        switch (routed.outcome()) {
            case CREW_ACCEPTED -> {
                acknowledge(context, SpeechAcknowledgement.Outcome.ACCEPTED);
                return;
            }
            case CREW_REFUSED -> {
                acknowledge(context, SpeechAcknowledgement.Outcome.REFUSED);
                return;
            }
            case CREW_CLARIFY -> {
                acknowledge(context, SpeechAcknowledgement.Outcome.CLARIFY);
                return;
            }
            case CLARIFY_GROUP -> {
                ConversationFeedback.groupClarify(player);
                acknowledge(context, SpeechAcknowledgement.Outcome.CLARIFY);
                return;
            }
            case CLARIFY_FOCUS -> {
                ConversationFeedback.focusLost(player);
                acknowledge(context, SpeechAcknowledgement.Outcome.CLARIFY);
                return;
            }
            case AMBIGUOUS_NAME -> {
                acknowledge(context, SpeechAcknowledgement.Outcome.AMBIGUOUS);
                player.sendSystemMessage(Component.translatable("friendai.companion.ambiguous"));
                return;
            }
            case UNAVAILABLE_NAME, NOTHING -> {
                boolean hasOwn = runtime.companions().roster().roster().countedSlots(player.getUUID()) > 0;
                acknowledge(
                        context,
                        routed.reason() == CompanionPicker.Reason.AMBIGUOUS
                                ? SpeechAcknowledgement.Outcome.AMBIGUOUS
                                : hasOwn
                                        ? SpeechAcknowledgement.Outcome.TOO_FAR
                                        : SpeechAcknowledgement.Outcome.NO_COMPANION);
                if (routed.reason() == CompanionPicker.Reason.AMBIGUOUS) {
                    player.sendSystemMessage(Component.translatable("friendai.companion.ambiguous"));
                } else {
                    player.sendSystemMessage(Component.translatable(
                            hasOwn ? "friendai.companion.too_far" : "friendai.voice.need_companion"));
                }
                return;
            }
            case INDIVIDUAL -> {
                // handled below
            }
        }
        CompanionRouting.Candidate target = routed.target();
        UUID owner = target.owner();
        String heard = routed.heard();
        // Accepted before the turn is delivered: the confirmation must not wait for a model reply.
        acknowledge(context, SpeechAcknowledgement.Outcome.ACCEPTED);
        ConversationFeedback.voiceEcho(
                BrainEvent.Source.VOICE, player, heard, ConversationFeedback.companionName(target.name()));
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
        boolean cleanTurn = ambiguity.isEmpty() && !recognitionUnsure;
        if (cleanTurn) {
            runtime.conversationFocus().acceptedIndividual(runtime, player, AudienceOrigin.of(true), target.id());
        }
        if (cleanTurn
                && dev.friendai.server.agent.chat.TeamOrdersHandler.interceptIndividualFollow(
                        runtime, player, target, heard, BrainEvent.Source.VOICE, AudienceOrigin.of(true))) {
            return;
        }
        if (cleanTurn
                && LocalOrderExecutor.tryRun(
                        runtime,
                        player,
                        owner,
                        heard,
                        target.id(),
                        dev.friendai.foundation.conversation.Audience.PRIVATE)) {
            return;
        }
        if (recognitionUnsure) {
            runtime.sessions()
                    .debug()
                    .logOf(owner)
                    .add(
                            dev.friendai.foundation.diagnostics.LogKind.MANUAL,
                            "voice uncertainty: " + recognition.uncertaintyLabel());
        }
        if (ambiguity.isPresent()) {
            runtime.sessions()
                    .debug()
                    .logOf(owner)
                    .add(
                            dev.friendai.foundation.diagnostics.LogKind.MANUAL,
                            "voice ambiguity: '" + ambiguity.get().word() + "' could be "
                                    + String.join(" or ", ambiguity.get().candidates()));
        }
        // Push-to-talk is private: the transcript line and the reply stay with the player who spoke.
        CompanionRouting.deliver(
                runtime, player, owner, target.id(), heard, BrainEvent.Source.VOICE, AudienceOrigin.of(true));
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
