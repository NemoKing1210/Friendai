package dev.friendai.features.interaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/** A crop and a repeater are distinguishable by their visible state, and a block with none says nothing. */
class MechanismStateTest {
    private static MechanismState.Facts facts(
            int age, boolean mature, Boolean open, Boolean powered, int delay, Boolean locked, Boolean enabled) {
        return new MechanismState.Facts("", age, mature, open, powered, delay, locked, enabled, null);
    }

    @Test
    void aMatureCropReportsItsAgeAndRipeness() {
        String line = MechanismState.describe(facts(7, true, null, null, -1, null, null));
        assertEquals("state: age=7, mature=true", line);
        assertEquals("ripe", MechanismState.cropHealth(facts(7, true, null, null, -1, null, null)));
        assertEquals("growing", MechanismState.cropHealth(facts(2, false, null, null, -1, null, null)));
    }

    @Test
    void aPoweredRepeaterReportsPowerAndDelay() {
        String line = MechanismState.describe(facts(-1, false, null, true, 3, false, null));
        assertTrue(line.contains("powered=true"), line);
        assertTrue(line.contains("delay=3"), line);
        assertTrue(line.contains("locked=false"), line);
        assertFalse(line.contains("age="), "a repeater has no age: " + line);
    }

    @Test
    void aDoorReportsItsOpenStateAndLampItsLitState() {
        assertTrue(MechanismState.describe(facts(-1, false, true, null, -1, null, null))
                .contains("open=true"));
        // A lamp's LIT is fed in as "powered" by the adapter, so the same property renders as powered/lit.
        assertTrue(MechanismState.describe(facts(-1, false, null, false, -1, null, null))
                .contains("powered=false"));
    }

    @Test
    void aBlockWithNoMechanismStateSaysNothing() {
        assertEquals("", MechanismState.describe(facts(-1, false, null, null, -1, null, null)));
        assertEquals(List.of(), MechanismState.properties(null));
    }

    @Test
    void aHopperReportsWhetherItIsEnabled() {
        String line =
                MechanismState.describe(new MechanismState.Facts("", -1, false, null, null, -1, null, false, null));
        assertTrue(line.contains("enabled=false"), line);
        // A piston's extension is its own property.
        var piston = new MechanismState.Facts("", -1, false, null, null, -1, null, null, true);
        assertTrue(MechanismState.describe(piston).contains("extended=true"));
    }
}
