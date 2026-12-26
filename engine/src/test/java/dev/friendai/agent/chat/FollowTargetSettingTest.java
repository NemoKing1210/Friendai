package dev.friendai.agent.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.companion.CompanionId;
import org.junit.jupiter.api.Test;

class FollowTargetSettingTest {
    @Test
    void modesRoundTripThroughTheStableEncoding() {
        for (FollowTargetSetting setting : new FollowTargetSetting[] {
            FollowTargetSetting.OWNER_SETTING, FollowTargetSetting.LEADER_SETTING, FollowTargetSetting.STAY_SETTING
        }) {
            assertEquals(setting, FollowTargetSetting.parse(setting.encode()).orElseThrow());
        }
        CompanionId id = CompanionId.create();
        FollowTargetSetting named = FollowTargetSetting.named(id);
        assertEquals(named, FollowTargetSetting.parse(named.encode()).orElseThrow());
        assertEquals(named, FollowTargetSetting.parse(id.toString()).orElseThrow());
    }

    @Test
    void malformedOrUnknownTargetsAreRefused() {
        assertTrue(FollowTargetSetting.parse(null).isEmpty());
        assertTrue(FollowTargetSetting.parse("").isEmpty());
        assertTrue(FollowTargetSetting.parse("nobody").isEmpty());
        assertTrue(FollowTargetSetting.parse("companion:not-a-uuid").isEmpty());
        assertThrows(
                IllegalArgumentException.class, () -> new FollowTargetSetting(FollowTargetSetting.Mode.NAMED, null));
    }
}
