package dev.friendai.server.agent.chat;

import dev.friendai.agent.turn.BrainEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/** Player-facing feedback for conversation routing: private push-to-talk echo lines and short clarifications. */
public final class ConversationFeedback {
    private ConversationFeedback() {}

    /** Replaces the old private push-to-talk echo: the same single private line, now naming who heard it. */
    public static void voiceEcho(BrainEvent.Source source, ServerPlayer speaker, String heard, Component recipient) {
        if (source != BrainEvent.Source.VOICE) return;
        speaker.sendSystemMessage(
                Component.translatable(
                        "friendai.voice.chat_line", speaker.getName().getString(), recipient, heard),
                false);
    }

    public static Component companionName(String name) {
        return Component.literal(name == null ? "" : name);
    }

    /** The crew label shown on private voice feedback for a group or crew order. */
    public static Component crew() {
        return Component.translatable("friendai.voice.crew");
    }

    /** One short question for an ambiguous group address or plural form; no action is taken. */
    public static void groupClarify(ServerPlayer speaker) {
        speaker.sendSystemMessage(Component.translatable("friendai.companion.group_clarify"));
    }

    /** One short question when the focused recipient is gone or the dimension changed. */
    public static void focusLost(ServerPlayer speaker) {
        speaker.sendSystemMessage(Component.translatable("friendai.companion.focus_lost"));
    }
}
