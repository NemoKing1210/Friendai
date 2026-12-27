package dev.friendai.features.instructions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class SkillTransferTest {
    @Test
    void turnKindsUseTheClosedLowercaseVocabulary() {
        assertEquals(
                List.of("chat", "event", "planning", "free_time", "building", "combat"),
                InstructionSkill.Kind.wireNames());
        SkillDraft draft = SkillTransfer.read("{\"turnKinds\":[\"chat\",\"free_time\"]}");
        assertEquals(Set.of(InstructionSkill.Kind.CHAT, InstructionSkill.Kind.FREE_TIME), draft.turnKinds());
        IllegalArgumentException refused =
                assertThrows(IllegalArgumentException.class, () -> SkillTransfer.read("{\"turnKinds\":[\"bogus\"]}"));
        assertTrue(
                refused.getMessage().contains("allowed: [chat, event, planning, free_time, building, combat]"),
                refused.getMessage());
    }
}
