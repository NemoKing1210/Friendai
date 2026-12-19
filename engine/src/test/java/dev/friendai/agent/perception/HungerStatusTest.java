package dev.friendai.agent.perception;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class HungerStatusTest {
    @Test
    void fastRegenerationNeedsFullFoodWithSaturation() {
        assertEquals("saturated", HungerStatus.state(20, 5.0F, 20.0F, 20.0F, true));
        assertEquals("saturated", HungerStatus.state(20, 0.5F, 20.0F, 20.0F, true));
        assertEquals("regenerating", HungerStatus.state(20, 5.0F, 10.0F, 20.0F, true));
    }

    @Test
    void slowRegenerationNeedsEighteenFood() {
        assertEquals("regenerating", HungerStatus.state(20, 0.0F, 10.0F, 20.0F, true));
        assertEquals("regenerating", HungerStatus.state(18, 0.0F, 10.0F, 20.0F, true));
        assertEquals("regenerating", HungerStatus.state(18, 5.0F, 10.0F, 20.0F, true));
        assertEquals("can regenerate", HungerStatus.state(18, 5.0F, 20.0F, 20.0F, true));
        assertEquals("needs food", HungerStatus.state(17, 5.0F, 10.0F, 20.0F, true));
        assertEquals("needs food", HungerStatus.state(17, 0.0F, 20.0F, 20.0F, true));
    }

    @Test
    void reportsWhenTheRuleIsDisabled() {
        assertEquals("natural regeneration off", HungerStatus.state(20, 5.0F, 10.0F, 20.0F, false));
        assertEquals("natural regeneration off", HungerStatus.state(17, 0.0F, 20.0F, 20.0F, false));
    }
}
