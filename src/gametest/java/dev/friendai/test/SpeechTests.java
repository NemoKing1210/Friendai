package dev.friendai.test;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.features.conversation.NameColor;
import dev.friendai.protocol.DecodeResult;
import dev.friendai.protocol.ProtocolView;
import dev.friendai.protocol.speech.CompanionSpeechProtocolViewCodec;
import dev.friendai.protocol.speech.CompanionSpeechView;
import dev.friendai.server.agent.chat.CompanionSpeaker;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

public class SpeechTests {
    @GameTest(maxTicks = 100)
    public void speechWithoutAChannelStillWritesChat(GameTestHelper h) {
        ServerPlayer player = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        UUID companionId = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
        CompanionSpeaker speaker = new CompanionSpeaker(
                h.getLevel().getServer(),
                player.getUUID(),
                () -> "Nova",
                () -> 400,
                thinking -> {},
                () -> companionId,
                () -> 16);
        speaker.say("Hello there", player.getUUID());
        h.succeed();
    }

    @GameTest(maxTicks = 100)
    public void aCrewAcknowledgementIsAStyledLeaderLineAndSpeaksOnlyWhenNegotiated(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        var online = GameTestSupport.onlinePlayer(h, "crew-ack", 2, 2, 2, true);
        ServerPlayer owner = online.player();
        var plain = GameTestSupport.onlinePlayer(h, "crew-ack-plain", 4, 2, 2, true);
        CompanionEntity leader = h.spawn(FriendaiEntities.COMPANION, 3, 2, 2);
        leader.setOwner(owner.getUUID());
        leader.applyName("Leader");
        var runtime = GameTestSupport.runtime(h.getLevel().getServer());
        var connections = runtime.protocolConnections();
        connections.negotiateForTest(owner, dev.friendai.protocol.ProtocolCapabilities.friendai());
        h.assertTrue(
                connections.supports(owner, dev.friendai.protocol.ProtocolCapabilities.SPEECH_LOCALIZED),
                "the negotiated owner advertises localized speech");
        h.assertFalse(
                connections.supports(plain.player(), dev.friendai.protocol.ProtocolCapabilities.SPEECH_LOCALIZED),
                "the plain owner did not negotiate localized speech");

        java.util.List<byte[]> views = new java.util.ArrayList<>();
        connections.setViewSenderForTest((player, frame) -> {
            if (player.getUUID().equals(owner.getUUID())) views.add(frame);
        });
        try {
            CompanionSpeaker.leaderLine(
                    leader, dev.friendai.foundation.text.UserMessage.of("friendai.team.started"), 16);
        } finally {
            connections.setViewSenderForTest(null);
        }
        online.channel().flushOutbound();
        plain.channel().flushOutbound();

        java.util.List<Component> plainChat = new java.util.ArrayList<>();
        Object packet;
        while ((packet = plain.channel().outboundMessages().poll()) != null) {
            if (packet instanceof net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket custom) {
                h.assertFalse(
                        custom.payload() instanceof dev.friendai.transport.payload.ProtocolViewS2CPayload,
                        "an unnegotiated client never gets operation 131");
            }
            if (packet instanceof net.minecraft.network.protocol.game.ClientboundSystemChatPacket system) {
                plainChat.add(system.content());
            }
        }
        h.assertTrue(
                plainChat.stream()
                        .anyMatch(message -> message.getString().contains("<Leader>")
                                && message.getString().contains("takes the crew order")),
                "the unnegotiated owner still reads the styled leader chat line: " + plainChat);

        java.util.List<Component> ownerChat = new java.util.ArrayList<>();
        while ((packet = online.channel().outboundMessages().poll()) != null) {
            if (packet instanceof net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket custom) {
                h.assertFalse(
                        custom.payload() instanceof dev.friendai.transport.payload.ProtocolViewS2CPayload,
                        "the mocked channel carries no raw view frame");
            }
            if (packet instanceof net.minecraft.network.protocol.game.ClientboundSystemChatPacket system) {
                ownerChat.add(system.content());
            }
        }
        h.assertTrue(
                ownerChat.stream()
                        .anyMatch(message -> message.getString().contains("<Leader>")
                                && message.getString().contains("takes the crew order")),
                "the negotiated owner reads the same styled leader line: " + ownerChat);
        h.assertTrue(!views.isEmpty(), "the negotiated owner gets the localized speech view");
        var decoded = dev.friendai.protocol.speech.CompanionTextSpeechProtocolViewCodec.decode(views.getFirst());
        h.assertTrue(
                decoded instanceof dev.friendai.protocol.DecodeResult.Valid<?>, "the speech view decodes: " + decoded);
        @SuppressWarnings("unchecked")
        var view = ((dev.friendai.protocol.DecodeResult.Valid<
                                dev.friendai.protocol.ProtocolView<
                                        dev.friendai.protocol.speech.CompanionTextSpeechView>>)
                        decoded)
                .value()
                .value();
        h.assertValueEqual("friendai.team.started", view.message().key(), "the view carries the localized key");
        h.assertValueEqual(owner.getUUID(), view.addressee(), "the owner is the addressee");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void aClosingStreamFrameReachesTheAddresseeAfterTheSpeakerWalksAway(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        var online = GameTestSupport.onlinePlayer(h, "stream-close", 2, 2, 2, true);
        ServerPlayer owner = online.player();
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.setOwner(owner.getUUID());
        var runtime = GameTestSupport.runtime(h.getLevel().getServer());
        var connections = runtime.protocolConnections();
        connections.negotiateForTest(owner, dev.friendai.protocol.ProtocolCapabilities.friendai());
        java.util.List<byte[]> frames = new java.util.ArrayList<>();
        connections.setViewSenderForTest((player, frame) -> {
            if (player.getUUID().equals(owner.getUUID())) frames.add(frame);
        });
        try {
            CompanionSpeaker speaker = new CompanionSpeaker(
                    h.getLevel().getServer(),
                    owner.getUUID(),
                    () -> "Nova",
                    () -> 400,
                    thinking -> {},
                    () -> companion.getUUID(),
                    () -> 8);
            speaker.streamSentence(42L, 42L, 0, "Hello.", false, owner.getUUID());
            h.assertValueEqual(1, frames.size(), "the early frame reaches the nearby addressee");
            companion.snapTo(
                    h.absolutePos(new net.minecraft.core.BlockPos(14, 2, 14)).getX() + 0.5,
                    2,
                    h.absolutePos(new net.minecraft.core.BlockPos(14, 2, 14)).getZ() + 0.5,
                    0,
                    0);
            speaker.streamSentence(42L, 42L, 1, "", true, owner.getUUID());
            h.assertValueEqual(
                    2, frames.size(), "the closing frame still reaches the addressee after walking out of range");
            var decoded = CompanionSpeechProtocolViewCodec.decodeStream(frames.getLast());
            h.assertTrue(decoded instanceof DecodeResult.Valid<?>, "closing frame decodes: " + decoded);
            @SuppressWarnings("unchecked")
            var view = ((DecodeResult.Valid<ProtocolView<dev.friendai.protocol.speech.CompanionSpeechStreamView>>)
                            decoded)
                    .value()
                    .value();
            h.assertTrue(view.last(), "the frame is marked last");
            h.assertValueEqual(owner.getUUID(), view.addressee(), "the owner is the closing frame's addressee");
            h.assertValueEqual(1L, view.sequence(), "the closing frame keeps the stream sequence");
        } finally {
            connections.setViewSenderForTest(null);
        }
        h.succeed();
    }

    @GameTest(maxTicks = 100)
    public void speechPayloadRoundTrips(GameTestHelper h) {
        UUID companionId = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
        UUID addressee = UUID.fromString("00000000-0000-0000-0000-0000000000c2");
        CompanionSpeechView view = new CompanionSpeechView("Nova", "Hello there", addressee, companionId, 16);
        var decoded = CompanionSpeechProtocolViewCodec.decode(CompanionSpeechProtocolViewCodec.encode(view, 7));
        h.assertTrue(decoded instanceof DecodeResult.Valid<?>, "speech view should decode");
        var received = ((DecodeResult.Valid<ProtocolView<CompanionSpeechView>>) decoded).value();
        h.assertValueEqual(7L, received.requestId(), "correlation id");
        h.assertValueEqual("Nova", received.value().companion(), "companion");
        h.assertValueEqual("Hello there", received.value().text(), "text");
        h.assertValueEqual(addressee, received.value().addressee(), "addressee");
        h.assertValueEqual(companionId, received.value().companionId(), "companion id");
        h.assertValueEqual(16, received.value().audibleRange(), "range");
        h.succeed();
    }

    @GameTest(maxTicks = 100)
    public void chatLineColoursOnlyTheName(GameTestHelper h) {
        Component line = CompanionSpeaker.chatLine("Nova", "Hello there");
        h.assertValueEqual("<Nova> Hello there", line.getString(), "chat text");
        Component name = line.getSiblings().get(0);
        h.assertValueEqual(NameColor.rgb("Nova"), name.getStyle().getColor().getValue(), "name colour");
        h.assertTrue(
                line.getSiblings().get(1).getStyle().getColor() == null,
                "the reply itself must keep the default colour");
        h.succeed();
    }

    @GameTest(maxTicks = 100)
    public void renamingTheCompanionRecoloursItsNameTag(GameTestHelper h) {
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        companion.applyName("Nova");
        h.assertTrue(companion.getCustomName() != null, "name tag is missing");
        h.assertValueEqual(
                NameColor.rgb("Nova"),
                companion.getCustomName().getStyle().getColor().getValue(),
                "name tag colour");
        companion.applyName("Ember");
        h.assertValueEqual(
                NameColor.rgb("Ember"),
                companion.getCustomName().getStyle().getColor().getValue(),
                "name tag colour after a rename");
        h.succeed();
    }
}
