package dev.friendai.server.agent.chat;

import dev.friendai.agent.turn.Speaker;
import dev.friendai.common.Components;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.features.conversation.AudienceOrigin;
import dev.friendai.features.conversation.AudiencePolicy;
import dev.friendai.features.conversation.ReplySplitter;
import dev.friendai.features.speech.tts.VoiceVariation;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.conversation.Audience;
import dev.friendai.foundation.text.UserMessage;
import dev.friendai.protocol.ProtocolCapabilities;
import dev.friendai.protocol.ProtocolFamily;
import dev.friendai.protocol.speech.CompanionSpeechProtocolViewCodec;
import dev.friendai.protocol.speech.CompanionSpeechStreamView;
import dev.friendai.protocol.speech.CompanionSpeechView;
import dev.friendai.protocol.speech.CompanionTextSpeechProtocolViewCodec;
import dev.friendai.protocol.speech.CompanionTextSpeechView;
import dev.friendai.server.companion.CompanionNames;
import dev.friendai.server.runtime.ServerRuntimeRegistry;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

/**
 * The companion's voice. Typed chat is public, unanswered speech is heard nearby, and push-to-talk stays private;
 * status and errors go only to the owner.
 */
public final class CompanionSpeaker implements Speaker {
    private final MinecraftServer server;
    private final UUID owner;
    private final Supplier<String> name;
    private final IntSupplier maxReplyChars;
    /** Passes the thinking state to the entity, whose client draws a thought bubble: no screen text is shown. */
    private final Consumer<Boolean> thinkingSink;
    /** The speaking entity and how far its voice carries, so clients can place it in the world. */
    private final Supplier<UUID> companionId;

    private final IntSupplier audibleRange;

    public CompanionSpeaker(
            MinecraftServer server,
            UUID owner,
            Supplier<String> name,
            IntSupplier maxReplyChars,
            Consumer<Boolean> thinkingSink,
            Supplier<UUID> companionId,
            IntSupplier audibleRange) {
        this.server = server;
        this.owner = owner;
        this.name = name;
        this.maxReplyChars = maxReplyChars;
        this.thinkingSink = thinkingSink;
        this.companionId = companionId;
        this.audibleRange = audibleRange;
    }

    @Override
    public void say(String text) {
        say(text, Audience.NEARBY, owner);
    }

    /**
     * One intent, two renditions: the chat line follows {@code chatFor} and speech follows {@code speechFor}, so a
     * public typed chat is read by everyone but only spoken around the companion, while a private turn keeps both
     * to its speaker.
     */
    private void emit(String text, Audience audience, UUID addressee) {
        emitChat(text, AudienceOrigin.chatFor(audience), addressee);
        if (text.isBlank()) {
            return;
        }
        noteSpoken(addressee, text.length());
        CompanionSpeechView view =
                speechView(name.get(), text, addressee, companionId.get(), audibleRange.getAsInt(), voiceSlot());
        for (ServerPlayer player : recipients(AudienceOrigin.speechFor(audience), addressee)) {
            ServerRuntimeRegistry.getOrCreate(server)
                    .protocolConnections()
                    .sendView(player, ProtocolFamily.SPEECH, CompanionSpeechProtocolViewCodec.encode(view));
        }
    }

    /** Two bodies have to be close enough to talk in the world. The owner is a separate listener. */
    public static boolean canHearTeammate(CompanionEntity speaker, CompanionEntity listener, int hearingRadius) {
        return listener != speaker
                && speaker.isAlive()
                && listener.isAlive()
                && withinEarshot(speaker, listener, hearingRadius);
    }

    /**
     * The crew hears its line through its own event. Every player nearby in the speaker's dimension gets the chat
     * line and, when their client negotiated speech, the positional audio copy.
     */
    public static void teammateLine(CompanionEntity speaker, CompanionEntity listener, String text, int hearingRadius) {
        if (!canHearTeammate(speaker, listener, hearingRadius)) return;
        text = dev.friendai.agent.coordination.TeammateAddress.address(
                text, listener.getName().getString());
        speaker.noteSpokenTo(listener.getUUID(), text.length());
        listener.noteHeardTeammate(speaker);
        String name = speaker.getName().getString();
        UUID addressee = speaker.ownerUuid();
        MinecraftServer server = speaker.level().getServer();
        if (server == null) return;
        var connections = ServerRuntimeRegistry.getOrCreate(server).protocolConnections();
        int slot = voiceSlotFor(speaker);
        for (ServerPlayer player : nearbyPlayers(speaker, hearingRadius)) {
            player.sendSystemMessage(chatLine(name, text), false);
            if (addressee == null) continue;
            var view = speechView(name, text, addressee, speaker.getUUID(), hearingRadius, slot);
            connections.sendView(player, ProtocolFamily.SPEECH, CompanionSpeechProtocolViewCodec.encode(view));
        }
    }

    /**
     * A localizable line the mod composed itself. The chat copy stays translatable, and a client that understands
     * {@link ProtocolCapabilities#SPEECH_LOCALIZED} resolves the same key for speech in its own language.
     */
    public static void teammateLine(
            CompanionEntity speaker, CompanionEntity listener, UserMessage line, int hearingRadius) {
        if (!canHearTeammate(speaker, listener, hearingRadius)) return;
        speaker.noteSpokenTo(listener.getUUID(), 0);
        listener.noteHeardTeammate(speaker);
        String name = speaker.getName().getString();
        UUID addressee = speaker.ownerUuid();
        MinecraftServer server = speaker.level().getServer();
        if (server == null) return;
        var connections = ServerRuntimeRegistry.getOrCreate(server).protocolConnections();
        for (ServerPlayer player : nearbyPlayers(speaker, hearingRadius)) {
            player.sendSystemMessage(chatLine(name, "").copy().append(Components.of(line)), false);
            if (addressee == null || !connections.supports(player, ProtocolCapabilities.SPEECH_LOCALIZED)) continue;
            var view = new CompanionTextSpeechView(
                    name, line, addressee, speaker.getUUID(), hearingRadius, voiceSlotFor(speaker));
            connections.sendView(player, ProtocolFamily.SPEECH, CompanionTextSpeechProtocolViewCodec.encode(view));
        }
    }

    /**
     * One verbatim companion line (a bounded story or joke) to everyone in the speaker's dimension within hearing.
     * Uses the normal styled chat line and positional speech view; no model turn is involved.
     */
    public static void companionLine(CompanionEntity speaker, String text, int hearingRadius) {
        if (speaker == null || text == null || text.isBlank()) return;
        String name = speaker.getName().getString();
        UUID addressee = speaker.ownerUuid();
        MinecraftServer server = speaker.level().getServer();
        if (server == null) return;
        speaker.noteSpokenTo(addressee, text.length());
        var connections = ServerRuntimeRegistry.getOrCreate(server).protocolConnections();
        int slot = voiceSlotFor(speaker);
        for (ServerPlayer player : nearbyPlayers(speaker, hearingRadius)) {
            player.sendSystemMessage(chatLine(name, text), false);
            if (addressee == null) continue;
            var view = speechView(name, text, addressee, speaker.getUUID(), hearingRadius, slot);
            connections.sendView(player, ProtocolFamily.SPEECH, CompanionSpeechProtocolViewCodec.encode(view));
        }
    }

    /**
     * One leader-originated localizable line acknowledged to the owner and everyone nearby, with no companion
     * listener needed. The chat copy carries the leader's styled name; a client that negotiated
     * {@link ProtocolCapabilities#SPEECH_LOCALIZED} also gets the localized speech view in its own language.
     */
    public static void leaderLine(CompanionEntity speaker, UserMessage line, int hearingRadius) {
        if (speaker == null || line == null) return;
        String name = speaker.getName().getString();
        UUID addressee = speaker.ownerUuid();
        MinecraftServer server = speaker.level().getServer();
        if (server == null) return;
        var connections = ServerRuntimeRegistry.getOrCreate(server).protocolConnections();
        List<ServerPlayer> recipients = new ArrayList<>(nearbyPlayers(speaker, hearingRadius));
        if (addressee != null) {
            ServerPlayer owner = server.getPlayerList().getPlayer(addressee);
            if (owner != null && !recipients.contains(owner)) recipients.add(owner);
        }
        for (ServerPlayer player : recipients) {
            player.sendSystemMessage(chatLine(name, "").copy().append(Components.of(line)), false);
            if (addressee == null || !connections.supports(player, ProtocolCapabilities.SPEECH_LOCALIZED)) continue;
            var view = new CompanionTextSpeechView(
                    name, line, addressee, speaker.getUUID(), hearingRadius, voiceSlotFor(speaker));
            connections.sendView(player, ProtocolFamily.SPEECH, CompanionTextSpeechProtocolViewCodec.encode(view));
        }
    }

    /** Every player in the speaker's dimension within its hearing radius, in the server's player order. */
    private static List<ServerPlayer> nearbyPlayers(CompanionEntity speaker, int hearingRadius) {
        List<ServerPlayer> nearby = new ArrayList<>();
        var level = speaker.level();
        MinecraftServer server = speaker.level().getServer();
        if (server == null) return nearby;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player.level() == level && speaker.distanceToSqr(player) <= (double) hearingRadius * hearingRadius) {
                nearby.add(player);
            }
        }
        return nearby;
    }

    private static boolean withinEarshot(Entity speaker, Entity listener, int hearingRadius) {
        return speaker.level() == listener.level()
                && speaker.distanceToSqr(listener) <= (double) hearingRadius * hearingRadius;
    }

    private static CompanionSpeechView speechView(
            String name, String text, UUID addressee, UUID speaker, int hearingRadius, int voiceSlot) {
        return new CompanionSpeechView(
                clampUtf8(name, CompanionSpeechProtocolViewCodec.MAX_COMPANION_BYTES),
                clampUtf8(text, CompanionSpeechProtocolViewCodec.MAX_TEXT_BYTES),
                addressee,
                speaker,
                hearingRadius,
                voiceSlot);
    }

    /**
     * The stable automatic voice variation for this companion: its roster creation order when known, else its
     * permanent identity. Rename, body replacement and reload keep the same slot.
     */
    public static int voiceSlotFor(CompanionEntity companion) {
        if (companion == null) {
            return 0;
        }
        CompanionId id = companion.companionId().orElse(null);
        long order = -1L;
        MinecraftServer owner =
                companion.level() == null ? null : companion.level().getServer();
        if (owner != null && id != null) {
            try {
                order = CompanionManager.get(owner)
                        .roster()
                        .roster()
                        .entry(id)
                        .map(entry -> entry.creationOrder())
                        .orElse(-1L);
            } catch (RuntimeException ignored) {
                // A fixture without a manager still gets a stable identity-derived slot.
            }
        }
        return VoiceVariation.slotFor(id != null ? id : new CompanionId(companion.getUUID()), order);
    }

    private int voiceSlot() {
        Entity source = companion();
        return source instanceof CompanionEntity body ? voiceSlotFor(body) : 0;
    }

    /** The public chat line: only the name carries the derived colour, the reply keeps the default chat colour. */
    public static Component chatLine(String name, String text) {
        return Component.literal("<").append(CompanionNames.styled(name)).append(Component.literal("> " + text));
    }

    /** Offers the whole reply to the clients the audience reaches so they can speak it. */
    @Override
    public void say(String text, UUID addressee) {
        say(text, Audience.NEARBY, addressee);
    }

    @Override
    public void say(String text, Audience audience, UUID addressee) {
        emit(text, audience, addressee);
    }

    @Override
    public void sayChat(String text, Audience audience, UUID addressee) {
        if (!text.isBlank()) {
            noteSpoken(addressee, text.length());
        }
        emitChat(text, AudienceOrigin.chatFor(audience), addressee);
    }

    private void emitChat(String text, Audience audience, UUID addressee) {
        List<ServerPlayer> recipients = recipients(audience, addressee);
        if (recipients.isEmpty()) {
            return;
        }
        for (String chunk : ReplySplitter.split(text, maxReplyChars.getAsInt())) {
            Component line = chatLine(name.get(), chunk);
            for (ServerPlayer player : recipients) {
                player.sendSystemMessage(line, false);
            }
        }
    }

    @Override
    public void streamSentence(
            long streamId, long sessionId, long sequence, String text, boolean last, UUID addressee) {
        streamSentence(streamId, sessionId, sequence, text, last, Audience.NEARBY, addressee);
    }

    @Override
    public void streamSentence(
            long streamId,
            long sessionId,
            long sequence,
            String text,
            boolean last,
            Audience audience,
            UUID addressee) {
        if (text.isBlank() && !last) {
            return;
        }
        List<ServerPlayer> recipients = recipients(AudienceOrigin.speechFor(audience), addressee);
        if (last && addressee != null) {
            // The addressee's client owns the stream: the closing frame must arrive even after the companion moved
            // out of the audible range or the nearby recipient list changed.
            boolean present = false;
            for (ServerPlayer player : recipients) {
                if (player.getUUID().equals(addressee)) {
                    present = true;
                    break;
                }
            }
            if (!present) {
                ServerPlayer target = server.getPlayerList().getPlayer(addressee);
                if (target != null) {
                    recipients = new ArrayList<>(recipients);
                    recipients.add(target);
                }
            }
        }
        if (recipients.isEmpty()) {
            return;
        }
        if (!text.isBlank()) {
            noteSpoken(addressee, text.length());
        }
        CompanionSpeechStreamView view = new CompanionSpeechStreamView(
                clampUtf8(name.get(), CompanionSpeechProtocolViewCodec.MAX_COMPANION_BYTES),
                clampUtf8(text, CompanionSpeechProtocolViewCodec.MAX_TEXT_BYTES),
                addressee,
                companionId.get(),
                audibleRange.getAsInt(),
                streamId,
                sessionId,
                sequence,
                last,
                voiceSlot());
        for (ServerPlayer player : recipients) {
            ServerRuntimeRegistry.getOrCreate(server)
                    .protocolConnections()
                    .sendView(player, ProtocolFamily.SPEECH, CompanionSpeechProtocolViewCodec.encodeStream(view));
        }
    }

    /**
     * The exact clients a line reaches. PUBLIC is everyone, PRIVATE is the addressee alone, and NEARBY is the
     * same dimension within the companion's audible range.
     */
    private List<ServerPlayer> recipients(Audience audience, UUID addressee) {
        Entity source = companion();
        List<ServerPlayer> players = server.getPlayerList().getPlayers();
        List<AudiencePolicy.Candidate> candidates = new ArrayList<>(players.size());
        for (ServerPlayer player : players) {
            boolean sameDimension = source != null && player.level() == source.level();
            double distance =
                    source == null ? Double.MAX_VALUE : source.position().distanceTo(player.position());
            candidates.add(new AudiencePolicy.Candidate(player.getUUID(), sameDimension, distance));
        }
        Set<UUID> reached =
                new HashSet<>(AudiencePolicy.recipients(audience, addressee, candidates, audibleRange.getAsInt()));
        List<ServerPlayer> result = new ArrayList<>();
        for (ServerPlayer player : players) {
            if (reached.contains(player.getUUID())) {
                result.add(player);
            }
        }
        return result;
    }

    /**
     * Tells the body who is being answered, so an idle companion can turn toward the listener while it speaks.
     * A working companion ignores the note; the entity decides that on its own tick.
     */
    private void noteSpoken(UUID addressee, int textLength) {
        Entity source = companion();
        if (source instanceof CompanionEntity companion) {
            companion.noteSpokenTo(addressee, textLength);
        }
    }

    private Entity companion() {
        UUID id = companionId.get();
        if (id == null || server == null) {
            return null;
        }
        for (var level : server.getAllLevels()) {
            var entity = level.getEntity(id);
            if (entity != null) {
                return entity;
            }
        }
        return null;
    }

    private static String clampUtf8(String text, int maxBytes) {
        int bytes = 0;
        int end = 0;
        while (end < text.length()) {
            int codePoint = text.codePointAt(end);
            int width = new String(Character.toChars(codePoint)).getBytes(StandardCharsets.UTF_8).length;
            if (bytes + width > maxBytes) break;
            bytes += width;
            end += Character.charCount(codePoint);
        }
        return end == text.length() ? text : text.substring(0, end);
    }

    /** A line the mod composed itself: sent to the owner as a translatable component, so it follows their language. */
    @Override
    public void say(UserMessage message) {
        say(message, Audience.PRIVATE, owner);
    }

    @Override
    public void say(UserMessage message, Audience audience, UUID addressee) {
        noteSpoken(addressee, 0);
        for (ServerPlayer player : recipients(AudienceOrigin.chatFor(audience), addressee)) {
            player.sendSystemMessage(chatLine(name.get(), "").copy().append(Components.of(message)));
        }
    }

    @Override
    public void thinking(boolean on) {
        thinkingSink.accept(on);
    }

    @Override
    public void error(UserMessage message) {
        ServerPlayer player = server.getPlayerList().getPlayer(owner);
        if (player != null) {
            player.sendSystemMessage(Component.literal("[" + name.get() + "] ")
                    .append(Components.of(message))
                    .withStyle(ChatFormatting.RED));
        }
    }
}
