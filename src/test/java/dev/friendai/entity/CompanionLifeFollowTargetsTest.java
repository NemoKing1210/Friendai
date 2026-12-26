package dev.friendai.entity;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.friendai.agent.chat.FollowTargetSetting;
import dev.friendai.foundation.companion.CompanionId;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Pins per-companion follow targets: the legacy owner follow toggle never clears a sibling's stored choice. */
class CompanionLifeFollowTargetsTest {
    private static final UUID OWNER = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa");

    @Test
    void legacyFollowToggleKeepsEverySiblingTarget() {
        CompanionLifeData data = new CompanionLifeData();
        CompanionId leaderFollower = CompanionId.create();
        CompanionId namedFollower = CompanionId.create();
        CompanionId stayed = CompanionId.create();
        CompanionId target = CompanionId.create();
        data.setFollowTarget(OWNER, leaderFollower, FollowTargetSetting.LEADER_SETTING);
        data.setFollowTarget(OWNER, namedFollower, FollowTargetSetting.named(target));
        data.setFollowTarget(OWNER, stayed, FollowTargetSetting.STAY_SETTING);

        data.setFollowMode(OWNER, false);
        data.setFollowMode(OWNER, true);

        assertEquals(Optional.of(FollowTargetSetting.LEADER_SETTING), data.followTargetChoice(OWNER, leaderFollower));
        assertEquals(Optional.of(FollowTargetSetting.named(target)), data.followTargetChoice(OWNER, namedFollower));
        assertEquals(Optional.of(FollowTargetSetting.STAY_SETTING), data.followTargetChoice(OWNER, stayed));
    }
}
