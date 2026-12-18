package dev.friendai.agent.perception;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.spatial.RelativeDirection;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class UndergroundSurveyTest {

    @Test
    void aDeepViewReportsDepthFacingVitalsAndNearestOresAndFluids() {
        UndergroundSurvey.Snapshot snapshot = new UndergroundSurvey.Snapshot(
                -12,
                -48,
                30,
                0.0,
                4,
                14.0f,
                20.0f,
                18,
                true,
                112,
                8,
                List.of(new UndergroundSurvey.Sighting("iron_ore", 5, 0, 5, 0)),
                List.of(new UndergroundSurvey.Sighting("lava", 4, 4, 0, 0)));

        String text = UndergroundSurvey.text(snapshot);

        assertTrue(text.startsWith("Underground at Y=-48 (112 blocks below the surface), facing south, light 4"), text);
        assertTrue(text.contains("health 14/20"), text);
        assertTrue(text.contains("hunger 18"), text);
        assertTrue(text.contains("Visible ores: iron_ore 5 blocks ahead."), text);
        assertTrue(text.contains("Visible fluids: lava 4 blocks left."), text);
    }

    @Test
    void aSurfaceViewSaysAboveGroundAndNamesMissingOresWithinTheRadius() {
        UndergroundSurvey.Snapshot snapshot = new UndergroundSurvey.Snapshot(
                4, 64, -8, 180.0, 15, 20.0f, 20.0f, 20, false, 0, 8, List.of(), List.of());

        String text = UndergroundSurvey.text(snapshot);

        assertTrue(text.startsWith("Above ground at Y=64, facing north, light 15"), text);
        assertFalse(text.contains("below the surface"), text);
        assertTrue(text.contains("Visible ores: none within 8 blocks."), text);
        assertTrue(text.contains("Visible fluids: none within 8 blocks."), text);
    }

    @Test
    void verticalOffsetIsNamedAndListsStayBoundedWithAMoreCounter() {
        List<UndergroundSurvey.Sighting> ores = List.of(
                new UndergroundSurvey.Sighting("iron_ore", 5, 0, 5, 0),
                new UndergroundSurvey.Sighting("coal_ore", 6, 5, 0, 0),
                new UndergroundSurvey.Sighting("gold_ore", 7, 0, -7, 2),
                new UndergroundSurvey.Sighting("redstone_ore", 8, -5, -5, -2),
                new UndergroundSurvey.Sighting("diamond_ore", 9, 0, 5, -3));
        UndergroundSurvey.Snapshot snapshot =
                new UndergroundSurvey.Snapshot(0, -20, 0, 0.0, 2, 10.0f, 20.0f, 12, true, 84, 8, ores, List.of());

        String text = UndergroundSurvey.text(snapshot);

        assertTrue(text.contains("gold_ore 7 blocks behind, 2 up"), text);
        assertTrue(text.contains("(+2 more)"), text);
        assertFalse(text.contains("diamond_ore"), "only the nearest three ores are listed");
    }

    @Test
    void theRenderedSnapshotNeverExceedsItsCharacterCap() {
        List<UndergroundSurvey.Sighting> ores = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            ores.add(new UndergroundSurvey.Sighting("very_long_ore_identifier_" + i, 5, 0, 5, 0));
        }
        UndergroundSurvey.Snapshot snapshot =
                new UndergroundSurvey.Snapshot(0, -20, 0, -90.0, 2, 10.0f, 20.0f, 12, true, 84, 8, ores, ores);

        String text = UndergroundSurvey.text(snapshot);

        assertTrue(text.length() <= UndergroundSurvey.MAX_TEXT, "length was " + text.length());
        assertTrue(text.endsWith("..."), "a cut summary should show it was cut: " + text);
    }

    @Test
    void facingNamesMatchMinecraftYaw() {
        assertEquals("south", RelativeDirection.facing(0));
        assertEquals("west", RelativeDirection.facing(90));
        assertEquals("north", RelativeDirection.facing(180));
        assertEquals("east", RelativeDirection.facing(-90));
    }
}
