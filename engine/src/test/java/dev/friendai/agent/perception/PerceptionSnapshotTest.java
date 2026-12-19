package dev.friendai.agent.perception;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.combat.Threat;
import dev.friendai.features.knowledge.Landmark;
import dev.friendai.features.mining.tree.TreeSummary;
import dev.friendai.features.survival.selfcare.SelfCareStock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PerceptionSnapshotTest {
    @Test
    void promptReportsCreativeCapabilitiesAndKeepsSurvivalAsTheLegacyDefault() {
        PerceptionSnapshot creative = new PerceptionSnapshot(
                "0 64 0",
                "overworld",
                20f,
                20f,
                20,
                "day",
                "plains",
                "clear",
                null,
                Map.of(),
                Map.of(),
                Map.of(),
                "Wearing: nothing",
                "none",
                null,
                null,
                null,
                null,
                List.of(),
                17,
                true);
        String creativeText = creative.toPromptText();
        assertTrue(creativeText.contains("Mode: creative"), creativeText);
        assertTrue(creativeText.contains("Ordinary damage and hunger are disabled"), creativeText);
        assertTrue(
                creativeText.contains(
                        "flight, free materials, item creation and command execution require the online owner's live permissions"),
                creativeText);

        PerceptionSnapshot survival = new PerceptionSnapshot(
                "0 64 0",
                "overworld",
                20f,
                20f,
                20,
                "day",
                "plains",
                "clear",
                null,
                Map.of(),
                Map.of(),
                Map.of(),
                "Wearing: nothing",
                "none",
                null,
                null,
                null,
                null,
                List.of());
        assertTrue(survival.toPromptText().contains("Mode: survival"), survival.toPromptText());
        assertTrue(
                survival.toPromptText().contains("Normal damage, hunger, material use and ground movement apply"),
                survival.toPromptText());
    }

    @Test
    void reportsExperienceLevel() {
        PerceptionSnapshot snapshot = new PerceptionSnapshot(
                "0 64 0",
                "overworld",
                20f,
                20f,
                20,
                "day",
                "plains",
                "clear",
                null,
                Map.of(),
                Map.of(),
                Map.of(),
                "Wearing: nothing",
                "follow",
                null,
                null,
                null,
                null,
                List.of(),
                17);
        String text = snapshot.toPromptText();
        assertTrue(text.contains("Hunger: 20/20, saturation 0, can regenerate\nExperience level: 17\n"), text);
    }

    @Test
    void formatsAllSections() {
        Map<String, Integer> blocks = new LinkedHashMap<>();
        blocks.put("oak_log", 12);
        blocks.put("poppy", 3);
        PerceptionSnapshot snapshot = new PerceptionSnapshot(
                "10 64 -5",
                "overworld",
                20f,
                20f,
                14,
                "day",
                "plains",
                "clear",
                3.25,
                blocks,
                Map.of("zombie", 2),
                Map.of(),
                "Wearing: nothing; holding: nothing; combat: bodyguard/balanced",
                "follow",
                null,
                null,
                null,
                null,
                List.of());
        String text = snapshot.toPromptText();
        assertTrue(text.contains("Position: 10 64 -5"), text);
        assertTrue(text.contains("Health: 20/20"), text);
        assertTrue(text.contains("Health: 20/20\nHunger: 14/20, saturation 0, needs food\n"), text);
        assertTrue(text.contains("Nearby blocks: oak_log×12, poppy×3"), text);
        assertTrue(text.contains("Nearby entities: zombie×2"), text);
        assertTrue(text.contains("Inventory: empty"), text);
        assertTrue(text.contains("combat: bodyguard/balanced"), text);
        assertTrue(text.contains("Current task: follow"), text);
        assertTrue(text.contains("3.3 blocks away") || text.contains("3.2 blocks away"), text);
    }

    @Test
    void missingOwnerAndEmptySurroundings() {
        PerceptionSnapshot snapshot = new PerceptionSnapshot(
                "0 0 0",
                "the_nether",
                7.5f,
                20f,
                20,
                "night",
                "nether_wastes",
                "clear",
                null,
                Map.of(),
                Map.of(),
                Map.of(),
                "Wearing: nothing; holding: nothing; combat: bodyguard/balanced",
                "none",
                null,
                null,
                null,
                null,
                List.of());
        String text = snapshot.toPromptText();
        assertTrue(text.contains("Owner: not nearby"), text);
        assertTrue(text.contains("Health: 7.5/20"), text);
        assertTrue(text.contains("Nearby blocks: none"), text);
    }

    @Test
    void ownerFocusReplacesTheDistanceLine() {
        OwnerFocus focus = OwnerFocus.visible(
                "Owner",
                6.2,
                "10 64 -4",
                "grass_block at 10 63 -4",
                "nothing within 64 blocks",
                OwnerGear.NOTHING,
                "behind-right",
                "looking away from you",
                20f,
                20f,
                20,
                0,
                "ok");
        PerceptionSnapshot snapshot = new PerceptionSnapshot(
                "0 0 0",
                "overworld",
                20f,
                20f,
                20,
                "day",
                "plains",
                "clear",
                6.2,
                Map.of(),
                Map.of(),
                Map.of(),
                "Wearing: nothing; holding: nothing; combat: bodyguard/balanced",
                "none",
                focus,
                null,
                null,
                null,
                List.of());
        String text = snapshot.toPromptText();
        assertTrue(text.contains(focus.toPromptText() + "\nNearby blocks: none"), text);
        assertEquals(1, text.split("blocks away", -1).length - 1, text);
        assertFalse(text.contains("Owner: 6.2 blocks away\n"), text);
    }

    @Test
    void withoutOwnerFocusTheOldLineIsUnchanged() {
        PerceptionSnapshot snapshot = new PerceptionSnapshot(
                "0 0 0",
                "overworld",
                20f,
                20f,
                20,
                "day",
                "plains",
                "clear",
                6.25,
                Map.of(),
                Map.of(),
                Map.of(),
                "Wearing: nothing; holding: nothing; combat: bodyguard/balanced",
                "none",
                null,
                null,
                null,
                null,
                List.of());
        assertTrue(
                snapshot.toPromptText().contains("\nOwner: 6.2 blocks away\nNearby blocks: none\n")
                        || snapshot.toPromptText().contains("\nOwner: 6.3 blocks away\nNearby blocks: none\n"),
                snapshot.toPromptText());
    }

    @Test
    void newSectionsAppearInOrderAndSayNoneWhenEmpty() {
        SelfStatus self = new SelfStatus(true, false, false, false, false, true, 15, "stone at 1 63 2", 3);
        OwnerFocus focus = OwnerFocus.visible(
                "Owner",
                6.2,
                "10 64 -4",
                "grass_block at 10 63 -4",
                "nothing within 64 blocks",
                OwnerGear.NOTHING,
                "behind-right",
                "looking away from you",
                14f,
                20f,
                17,
                7,
                "on fire");
        PerceptionSnapshot snapshot = new PerceptionSnapshot(
                "0 0 0",
                "overworld",
                20f,
                20f,
                20,
                "day",
                "plains",
                "clear",
                6.2,
                Map.of(),
                Map.of(),
                Map.of(),
                "Wearing: nothing; holding: nothing; combat: bodyguard/balanced",
                "none",
                focus,
                self,
                List.of(new Threat("zombie", 4.2, "behind-right", 18f, 20f, "me", true)),
                List.of(new Landmark("crafting_table", "crafting_table", "12 64 -3", 4.1, "south-east")),
                List.of());
        String text = snapshot.toPromptText();
        assertTrue(text.indexOf("Self: ") < text.indexOf("Owner: "), text);
        assertTrue(text.contains("Threats: zombie 4.2 blocks behind-right, 18/20 hp, coming for me"), text);
        assertTrue(text.contains("Landmarks: crafting_table at 12 64 -3, 4.1 blocks south-east"), text);

        PerceptionSnapshot empty = new PerceptionSnapshot(
                "0 0 0",
                "overworld",
                20f,
                20f,
                20,
                "day",
                "plains",
                "clear",
                null,
                Map.of(),
                Map.of(),
                Map.of(),
                "Wearing: nothing; holding: nothing; combat: bodyguard/balanced",
                "none",
                null,
                self,
                List.of(),
                List.of(),
                List.of());
        assertTrue(empty.toPromptText().contains("Threats: none"), empty.toPromptText());
        assertTrue(empty.toPromptText().contains("Landmarks: none nearby"), empty.toPromptText());
    }

    @Test
    void formatsTrees() {
        PerceptionSnapshot snapshot = new PerceptionSnapshot(
                "0 0 0",
                "overworld",
                20f,
                20f,
                20,
                "day",
                "plains",
                "clear",
                null,
                Map.of(),
                Map.of(),
                Map.of(),
                "Wearing: nothing; holding: nothing; combat: bodyguard/balanced",
                "none",
                null,
                null,
                null,
                null,
                List.of(new TreeSummary("oak_log", "standing", "12 64 -3", 14, 12, 6.0, "north-west")));
        assertTrue(
                snapshot.toPromptText().contains("Trees: oak_log 6 blocks north-west (14 logs, height 12, standing)"),
                snapshot.toPromptText());
    }

    @Test
    void omitsTheTreesLineWhenEmpty() {
        PerceptionSnapshot snapshot = new PerceptionSnapshot(
                "0 0 0",
                "overworld",
                20f,
                20f,
                20,
                "day",
                "plains",
                "clear",
                null,
                Map.of(),
                Map.of(),
                Map.of(),
                "Wearing: nothing; holding: nothing; combat: bodyguard/balanced",
                "none",
                null,
                null,
                null,
                null,
                List.of());
        assertFalse(snapshot.toPromptText().contains("Trees:"), snapshot.toPromptText());
    }

    @Test
    void promptCarriesOwnFacingFromSelfStatus() {
        SelfStatus self = new SelfStatus(
                true,
                false,
                false,
                false,
                false,
                true,
                15,
                "stone at 1 63 2",
                4,
                1.0F,
                0.0F,
                List.of(),
                SelfCareStock.EMPTY,
                "north-west");
        PerceptionSnapshot snapshot = new PerceptionSnapshot(
                "0 0 0",
                "overworld",
                20f,
                20f,
                20,
                "day",
                "plains",
                "clear",
                null,
                Map.of(),
                Map.of(),
                Map.of(),
                "Wearing: nothing; holding: nothing; combat: bodyguard/balanced",
                "none",
                null,
                self,
                null,
                null,
                List.of());
        String text = snapshot.toPromptText();
        assertTrue(text.contains("\nFacing: north-west\n"), text);
        assertTrue(text.contains("Facing: north-west\nHealth: 20/20\n"), text);
    }

    @Test
    void promptShowsDayPhaseAndNoCycleDimension() {
        PerceptionSnapshot day = new PerceptionSnapshot(
                "0 0 0",
                "overworld",
                20f,
                20f,
                20,
                DayTime.describe(6_000),
                "plains",
                "clear",
                null,
                Map.of(),
                Map.of(),
                Map.of(),
                "Wearing: nothing; holding: nothing; combat: bodyguard/balanced",
                "none",
                null,
                null,
                null,
                null,
                List.of());
        assertTrue(
                day.toPromptText().contains("Time: noon, sunset in 5 min, weather: clear, biome: plains\n"),
                day.toPromptText());

        PerceptionSnapshot fixed = new PerceptionSnapshot(
                "0 0 0",
                "the_nether",
                20f,
                20f,
                20,
                DayTime.NO_CYCLE,
                "nether_wastes",
                "clear",
                null,
                Map.of(),
                Map.of(),
                Map.of(),
                "Wearing: nothing; holding: nothing; combat: bodyguard/balanced",
                "none",
                null,
                null,
                null,
                null,
                List.of());
        assertTrue(
                fixed.toPromptText().contains("Time: no day cycle, weather: clear, biome: nether_wastes\n"),
                fixed.toPromptText());
    }

    @Test
    void promptShowsSaturationAndRegenerationState() {
        PerceptionSnapshot noSaturation = snapshotForHunger(20, 0.0F, true);
        PerceptionSnapshot fed = snapshotForHunger(18, 5.0F, true);
        assertTrue(
                noSaturation.toPromptText().contains("Hunger: 20/20, saturation 0, can regenerate\n"),
                noSaturation.toPromptText());
        assertTrue(fed.toPromptText().contains("Hunger: 18/20, saturation 5, can regenerate\n"), fed.toPromptText());
        assertFalse(noSaturation.toPromptText().equals(fed.toPromptText()));

        PerceptionSnapshot rounded = snapshotForHunger(20, 2.34F, true);
        assertTrue(
                rounded.toPromptText().contains("Hunger: 20/20, saturation 2.3, saturated\n"), rounded.toPromptText());

        PerceptionSnapshot ruleOff = snapshotForHunger(20, 5.0F, false);
        assertTrue(
                ruleOff.toPromptText().contains("Hunger: 20/20, saturation 5, natural regeneration off\n"),
                ruleOff.toPromptText());
    }

    private static PerceptionSnapshot snapshotForHunger(int food, float saturation, boolean naturalRegeneration) {
        return new PerceptionSnapshot(
                "0 0 0",
                "overworld",
                20f,
                20f,
                food,
                "day",
                "plains",
                "clear",
                null,
                Map.of(),
                Map.of(),
                Map.of(),
                "Wearing: nothing; holding: nothing; combat: bodyguard/balanced",
                "none",
                null,
                null,
                null,
                null,
                List.of(),
                0,
                false,
                List.of(),
                saturation,
                naturalRegeneration);
    }

    @Test
    void promptShowsCanonicalBiomeIdWithTraits() {
        PerceptionSnapshot desert = new PerceptionSnapshot(
                "0 0 0",
                "overworld",
                20f,
                20f,
                20,
                "day",
                BiomeTraits.text("minecraft:desert", new BiomeTraits(2.0F, false, false, false)),
                "clear",
                null,
                Map.of(),
                Map.of(),
                Map.of(),
                "Wearing: nothing; holding: nothing; combat: bodyguard/balanced",
                "none",
                null,
                null,
                null,
                null,
                List.of());
        assertTrue(
                desert.toPromptText().contains("biome: minecraft:desert (hot, dry, desert)\n"), desert.toPromptText());
    }

    @Test
    void promptShowsNearbyDropsAndOmitsTheLineWhenEmpty() {
        PerceptionSnapshot withDrops = new PerceptionSnapshot(
                "0 0 0",
                "overworld",
                20f,
                20f,
                20,
                "day",
                "plains",
                "clear",
                null,
                Map.of(),
                Map.of("item", 3),
                Map.of(),
                "Wearing: nothing; holding: nothing; combat: bodyguard/balanced",
                "none",
                null,
                null,
                null,
                null,
                List.of(),
                0,
                false,
                List.of(),
                0.0F,
                true,
                List.of(
                        new NearbyDrops.Drop("oak_log", 5, 3.0, "ahead", false),
                        new NearbyDrops.Drop("wheat_seeds", 2, 2.0, "left", true)));
        assertTrue(
                withDrops
                        .toPromptText()
                        .contains("Nearby entities: item×3\n"
                                + "Drops: oak_log×5 3.0 blocks ahead; wheat_seeds×2 2.0 blocks left (pickup delay)\n"
                                + "Inventory: empty\n"),
                withDrops.toPromptText());

        PerceptionSnapshot withoutDrops = snapshotForHunger(20, 0.0F, true);
        assertFalse(withoutDrops.toPromptText().contains("Drops:"), withoutDrops.toPromptText());
    }

    @Test
    void promptShowsNearbyPlayersAndOmitsTheLineWhenEmpty() {
        PerceptionSnapshot withPlayers = new PerceptionSnapshot(
                "0 0 0",
                "overworld",
                20f,
                20f,
                20,
                "day",
                "plains",
                "clear",
                null,
                Map.of(),
                Map.of("player", 2),
                Map.of(),
                "Wearing: nothing; holding: nothing; combat: bodyguard/balanced",
                "none",
                null,
                null,
                null,
                null,
                List.of(),
                0,
                false,
                List.of(),
                0.0F,
                true,
                List.of(),
                List.of(
                        new NearbyPlayers.Player("Alice", "trusted", 4.2),
                        new NearbyPlayers.Player("Bob", "stranger", 6.0)));
        assertTrue(
                withPlayers
                        .toPromptText()
                        .contains("Nearby entities: player×2\n"
                                + "Players nearby: Alice (trusted, 4.2 blocks away); Bob (stranger, 6.0 blocks away)\n"
                                + "Inventory: empty\n"),
                withPlayers.toPromptText());

        PerceptionSnapshot withoutPlayers = snapshotForHunger(20, 0.0F, true);
        assertFalse(withoutPlayers.toPromptText().contains("Players nearby:"), withoutPlayers.toPromptText());
    }

    @Test
    void promptShowsChangeSinceLastLookAfterMode() {
        PerceptionSnapshot base = snapshotForHunger(20, 0.0F, true);
        assertFalse(base.toPromptText().contains("Since last look:"), base.toPromptText());
        PerceptionSnapshot changed = base.withSinceLastLook("Since last look: health 20/20 -> 14/20");
        assertTrue(
                changed.toPromptText()
                        .contains("Mode: survival. Normal damage, hunger, material use and ground movement apply.\n"
                                + "Since last look: health 20/20 -> 14/20\n"
                                + "Health: 20/20\n"),
                changed.toPromptText());
    }

    @Test
    void promptShowsStructureHintAfterTimeAndOmitsItWhenEmpty() {
        PerceptionSnapshot withStructure = new PerceptionSnapshot(
                "0 0 0",
                "minecraft:overworld",
                20f,
                20f,
                20,
                "day",
                "minecraft:plains",
                "clear",
                null,
                Map.of(),
                Map.of(),
                Map.of(),
                "Wearing: nothing; holding: nothing; combat: bodyguard/balanced",
                "none",
                null,
                null,
                null,
                null,
                List.of(),
                0,
                false,
                List.of(),
                0.0F,
                true,
                List.of(),
                List.of(),
                "",
                "Structure: village");
        assertTrue(
                withStructure
                        .toPromptText()
                        .contains("Time: day, weather: clear, biome: minecraft:plains\n"
                                + "Structure: village\n"
                                + "Owner: not nearby\n"),
                withStructure.toPromptText());
        assertFalse(
                snapshotForHunger(20, 0.0F, true).toPromptText().contains("Structure:"),
                snapshotForHunger(20, 0.0F, true).toPromptText());
    }

    @Test
    void runningTaskIsMarkedUnfinished() {
        assertEquals("mining ore (running; no result yet)", PerceptionSnapshot.runningTask("mining ore"));
        assertEquals("none", PerceptionSnapshot.runningTask(null));
        assertEquals("none", PerceptionSnapshot.runningTask(" "));
    }
}
