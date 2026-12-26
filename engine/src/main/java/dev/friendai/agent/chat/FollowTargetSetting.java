package dev.friendai.agent.chat;

import dev.friendai.foundation.companion.CompanionId;
import java.util.Locale;
import java.util.Optional;

/**
 * The owner's per-companion follow target choice: walk with the owner, the crew's current leader, one named same-owner
 * companion, or stay. A named target keeps its stable companion identity across rename and reload; the leader role
 * resolves live so a promotion changes who is followed.
 */
public record FollowTargetSetting(Mode mode, CompanionId companion) {
    public enum Mode {
        OWNER,
        LEADER,
        NAMED,
        STAY
    }

    public static final int MAX_ENCODED = 160;
    public static final FollowTargetSetting OWNER_SETTING = new FollowTargetSetting(Mode.OWNER, null);
    public static final FollowTargetSetting LEADER_SETTING = new FollowTargetSetting(Mode.LEADER, null);
    public static final FollowTargetSetting STAY_SETTING = new FollowTargetSetting(Mode.STAY, null);

    public FollowTargetSetting {
        mode = mode == null ? Mode.OWNER : mode;
        if (mode == Mode.NAMED && companion == null) {
            throw new IllegalArgumentException("a named follow target needs a companion identity");
        }
        if (mode != Mode.NAMED) companion = null;
    }

    public static FollowTargetSetting named(CompanionId companion) {
        return new FollowTargetSetting(Mode.NAMED, companion);
    }

    /** Stable encoded value kept in owner persistence. */
    public String encode() {
        return switch (mode) {
            case OWNER -> "owner";
            case LEADER -> "leader";
            case STAY -> "stay";
            case NAMED -> "companion:" + companion;
        };
    }

    /** Parses an encoded target, including a bare companion id for compatibility. */
    public static Optional<FollowTargetSetting> parse(String saved) {
        if (saved == null) return Optional.empty();
        String text = saved.strip();
        if (text.isEmpty() || text.length() > MAX_ENCODED) return Optional.empty();
        String lower = text.toLowerCase(Locale.ROOT);
        if (lower.equals("owner")) return Optional.of(OWNER_SETTING);
        if (lower.equals("leader")) return Optional.of(LEADER_SETTING);
        if (lower.equals("stay")) return Optional.of(STAY_SETTING);
        String id = lower.startsWith("companion:") ? text.substring("companion:".length()) : text;
        return CompanionId.parse(id).map(FollowTargetSetting::named);
    }
}
