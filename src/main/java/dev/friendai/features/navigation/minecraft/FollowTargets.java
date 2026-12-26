package dev.friendai.features.navigation.minecraft;

import dev.friendai.agent.chat.FollowTargetSetting;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.companion.CompanionRoster;
import dev.friendai.server.runtime.ServerRuntime;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Resolves per-companion follow target choices, detects cycles and renders the bounded menu token. */
public final class FollowTargets {
    private FollowTargets() {}

    /** The companion a setting currently points at, or empty for owner/stay/unknown. */
    public static Optional<CompanionId> resolvedTarget(ServerRuntime runtime, UUID owner, FollowTargetSetting setting) {
        if (runtime == null || owner == null || setting == null) return Optional.empty();
        return switch (setting.mode()) {
            case NAMED -> Optional.ofNullable(setting.companion());
            case LEADER -> runtime.companions().roster().roster().primaryId(owner);
            case OWNER, STAY -> Optional.empty();
        };
    }

    /** Whether making {@code follower} follow {@code setting} would close a cycle through existing choices. */
    public static boolean createsCycle(
            ServerRuntime runtime, UUID owner, CompanionId follower, FollowTargetSetting setting) {
        if (runtime == null || owner == null || follower == null || setting == null) return false;
        CompanionId next = resolvedTarget(runtime, owner, setting).orElse(null);
        Set<CompanionId> seen = new HashSet<>();
        seen.add(follower);
        int bound = 0;
        while (next != null && bound++ < 32) {
            if (!seen.add(next)) return true;
            FollowTargetSetting stored =
                    runtime.companionLife().followTargetChoice(owner, next).orElse(null);
            if (stored == null) break;
            next = resolvedTarget(runtime, owner, stored).orElse(null);
        }
        return false;
    }

    /** The menu's bounded token: owner, leader, stay, or companion:&lt;id&gt;|&lt;name&gt;. */
    public static String snapshotToken(
            ServerRuntime runtime, UUID owner, CompanionId self, FollowTargetSetting setting, boolean fallbackFollow) {
        FollowTargetSetting chosen = setting;
        if (chosen == null && runtime != null && owner != null && self != null) {
            chosen = runtime.companionLife().followTargetChoice(owner, self).orElse(null);
        }
        if (chosen == null) {
            return fallbackFollow ? "owner" : "stay";
        }
        return switch (chosen.mode()) {
            case OWNER -> "owner";
            case LEADER -> "leader";
            case STAY -> "stay";
            case NAMED -> {
                String name = runtime == null
                        ? ""
                        : runtime.companions()
                                .roster()
                                .roster()
                                .entry(chosen.companion())
                                .filter(entry -> entry.state() != CompanionRoster.State.RETIRED)
                                .map(CompanionRoster.Entry::name)
                                .orElse("");
                yield "companion:" + chosen.companion() + "|" + name;
            }
        };
    }
}
