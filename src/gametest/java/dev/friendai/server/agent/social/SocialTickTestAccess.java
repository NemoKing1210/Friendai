package dev.friendai.server.agent.social;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.social.ConversationCadence;
import dev.friendai.server.runtime.ServerRuntime;
import java.util.UUID;

/** Deterministic access to the social director's work-request decision for GameTests. */
public final class SocialTickTestAccess {
    private SocialTickTestAccess() {}

    public static boolean askForWork(ServerRuntime runtime, CompanionEntity companion, long now) {
        if (runtime == null || companion == null || companion.ownerUuid() == null) return false;
        UUID owner = companion.ownerUuid();
        return runtime.socialDirector()
                .maybeAskForWork(
                        runtime,
                        owner,
                        companion,
                        runtime.companions().loadedForOwner(owner),
                        runtime.config().chat.hearingRadius,
                        new ConversationCadence(),
                        ConversationCadence.Scene.FREE,
                        now);
    }
}
