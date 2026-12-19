package dev.friendai.server.agent.social;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.social.SocialMemoryRepository;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CombatCommentaryPolicyTest {
    private final UUID owner = UUID.randomUUID();

    @Test
    void routineCombatNoticesShareOneLinePerWindowWhileUrgentWarningsPass() {
        SocialDirector director = new SocialDirector(SocialMemoryRepository.NONE);
        assertTrue(director.allowCombatNotice(owner, "a zombie attacked me; fighting back", 1_000, true));
        assertFalse(
                director.allowCombatNotice(owner, "fight over: killed 1 zombie, health 20/20", 1_020, true),
                "a fight outcome within the same window is dropped");
        assertFalse(
                director.allowCombatNotice(owner, "a skeleton attacked me; fighting back", 1_040, true),
                "another routine fight start is dropped");
        assertTrue(
                director.allowCombatNotice(owner, "retreating: health 4/20", 1_060, true),
                "an urgent retreat warning gets through");
        assertFalse(
                director.allowCombatNotice(owner, "out of arrows; switching to melee", 1_080, true),
                "routine news stays quiet after an urgent line");
        assertTrue(
                director.allowCombatNotice(owner, "fight over: killed 1 zombie, health 20/20", 1_600, true),
                "the next window allows one routine line");
    }

    @Test
    void ambientSpeechAndChatterOffSuppressUnpromptedCombatLines() {
        SocialDirector director = new SocialDirector(SocialMemoryRepository.NONE);
        assertFalse(director.allowCombatNotice(owner, "a zombie attacked me; fighting back", 1_000, false));
        assertFalse(director.allowCombatNotice(owner, "retreating: health 4/20", 1_100, false));
        director.setRoutineSpeech(owner, false);
        assertFalse(director.allowCombatNotice(owner, "a zombie attacked me; fighting back", 1_200, true));
        assertFalse(director.allowCombatNotice(owner, "retreating: health 4/20", 1_220, true));
        assertTrue(director.allowCombatNotice(owner, "task finished: mined 3 stone", 1_300, true));
    }
}
