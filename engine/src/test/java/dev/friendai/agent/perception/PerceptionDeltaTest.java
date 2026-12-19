package dev.friendai.agent.perception;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.combat.Threat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PerceptionDeltaTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final PerceptionDelta.Context CONTEXT =
            new PerceptionDelta.Context("overworld", "0 64 0", OWNER, true);

    @Test
    void reportsHealthFoodThreatInventoryBlocksEntitiesAndMovement() {
        PerceptionSnapshot before = snapshot(
                "0 64 0",
                20f,
                20,
                List.of(new Threat("zombie", 4.0, "ahead", 20f, 20f, "me", true)),
                Map.of("oak_log", 5, "bread", 1),
                Map.of("oak_log", 10),
                Map.of("zombie", 1));
        PerceptionSnapshot after = snapshot(
                "0 64 5",
                14f,
                17,
                List.of(new Threat("creeper", 6.0, "left", 20f, 20f, "me", true)),
                Map.of("oak_log", 3, "bread", 1),
                Map.of("oak_log", 12, "poppy", 1),
                Map.of("zombie", 1, "creeper", 1));

        String delta = PerceptionDelta.delta(before, after, CONTEXT, CONTEXT);
        assertTrue(delta.startsWith("Since last look: "), delta);
        assertTrue(delta.contains("health 20/20 -> 14/20"), delta);
        assertTrue(delta.contains("food 20 -> 17"), delta);
        assertTrue(delta.contains("threats +creeper×1, -zombie×1"), delta);
        assertTrue(delta.contains("inventory -oak_log×2"), delta);
        assertTrue(delta.contains("nearby blocks +oak_log×2, +poppy×1"), delta);
        assertTrue(delta.contains("nearby entities +creeper×1"), delta);
        assertTrue(delta.contains("moved 5.0 blocks"), delta);
    }

    @Test
    void unchangedSnapshotsShowNoLine() {
        PerceptionSnapshot same = snapshot(
                "0 64 0",
                20f,
                20,
                List.of(new Threat("zombie", 4.0, "ahead", 20f, 20f, "me", true)),
                Map.of("oak_log", 5),
                Map.of(),
                Map.of("zombie", 1));
        assertEquals("", PerceptionDelta.delta(same, same, CONTEXT, CONTEXT));
        assertEquals("", PerceptionDelta.delta(null, same, null, CONTEXT));
    }

    @Test
    void resetConditionsMatchEveryBaselineBreak() {
        assertTrue(PerceptionDelta.resets(null, CONTEXT), "first look");
        assertTrue(
                PerceptionDelta.resets(CONTEXT, new PerceptionDelta.Context("overworld", "0 64 0", OWNER, false)),
                "death");
        assertTrue(
                PerceptionDelta.resets(CONTEXT, new PerceptionDelta.Context("the_nether", "0 64 0", OWNER, true)),
                "dimension change");
        assertTrue(
                PerceptionDelta.resets(
                        CONTEXT, new PerceptionDelta.Context("overworld", "0 64 0", UUID.randomUUID(), true)),
                "owner change");
        assertTrue(
                PerceptionDelta.resets(CONTEXT, new PerceptionDelta.Context("overworld", "0 64 40", OWNER, true)),
                "teleport");
        assertFalse(
                PerceptionDelta.resets(CONTEXT, new PerceptionDelta.Context("overworld", "2 64 0", OWNER, true)),
                "ordinary movement keeps the baseline");
    }

    @Test
    void resetsHideTheDeltaAndCapsBoundTheLine() {
        PerceptionSnapshot before = snapshot("0 64 0", 20f, 20, List.of(), Map.of(), Map.of(), Map.of());
        PerceptionSnapshot after = snapshot(
                "0 64 40",
                10f,
                10,
                List.of(),
                Map.of("a", 1, "b", 2, "c", 3, "d", 4),
                Map.of("x", 1, "y", 2, "z", 3, "w", 4),
                Map.of());
        PerceptionDelta.Context teleported = new PerceptionDelta.Context("overworld", "0 64 40", OWNER, true);
        assertEquals("", PerceptionDelta.delta(before, after, CONTEXT, teleported));

        PerceptionSnapshot far = snapshot(
                "200 64 0",
                10f,
                10,
                List.of(
                        new Threat("a", 1, "ahead", 1, 1, "me", true),
                        new Threat("b", 1, "ahead", 1, 1, "me", true),
                        new Threat("c", 1, "ahead", 1, 1, "me", true)),
                Map.of("a", 1, "b", 2, "c", 3, "d", 4),
                Map.of("x", 1, "y", 2, "z", 3, "w", 4),
                Map.of("e", 1, "f", 2, "g", 3, "h", 4));
        String capped = PerceptionDelta.delta(
                before, far, CONTEXT, new PerceptionDelta.Context("overworld", "10 64 0", OWNER, true));
        assertTrue(capped.length() <= PerceptionDelta.MAX_TEXT, capped);
        assertTrue(capped.contains("more)") || capped.endsWith("..."), capped);
        assertFalse(capped.isEmpty());
    }

    private static PerceptionSnapshot snapshot(
            String position,
            float health,
            int food,
            List<Threat> threats,
            Map<String, Integer> inventory,
            Map<String, Integer> blocks,
            Map<String, Integer> entities) {
        return new PerceptionSnapshot(
                position,
                "overworld",
                health,
                20f,
                food,
                "day",
                "plains",
                "clear",
                null,
                new LinkedHashMap<>(blocks),
                new LinkedHashMap<>(entities),
                new LinkedHashMap<>(inventory),
                "Wearing: nothing; holding: nothing; combat: bodyguard/balanced",
                "none",
                null,
                null,
                threats,
                null,
                null,
                0,
                false,
                List.of(),
                0.0F,
                true,
                List.of(),
                List.of(),
                "");
    }
}
