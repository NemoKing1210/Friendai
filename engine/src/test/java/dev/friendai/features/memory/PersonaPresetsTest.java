package dev.friendai.features.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.infrastructure.config.ServerConfig;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PersonaPresetsTest {
    @Test
    void hasSixPresetsInOrder() {
        assertEquals(
                List.of("friendly", "cheerful", "calm", "witty", "adventurer", "gruff"),
                PersonaPresets.all().stream().map(PersonaPresets.Preset::id).toList());
    }

    @Test
    void idsAreUnique() {
        var ids = PersonaPresets.all().stream().map(PersonaPresets.Preset::id).toList();
        assertEquals(ids.size(), new HashSet<>(ids).size());
    }

    @Test
    void everyTextParsesAndIsUnchangedByParse() {
        for (PersonaPresets.Preset preset : PersonaPresets.all()) {
            assertEquals(Optional.of(preset.text()), PersonaText.parse(preset.text()), preset.id());
        }
    }

    @Test
    void labelKeysUseThePresetNamespace() {
        for (PersonaPresets.Preset preset : PersonaPresets.all()) {
            assertEquals("friendai.menu.description.preset." + preset.id(), preset.labelKey());
        }
    }

    @Test
    void friendlyIsTheServerDefault() {
        PersonaPresets.Preset first = PersonaPresets.all().get(0);
        assertEquals("friendly", first.id());
        assertEquals(new ServerConfig.CompanionSection().description, first.text());
    }

    @Test
    void matchingFindsByExactText() {
        PersonaPresets.Preset calm = PersonaPresets.all().get(2);
        assertEquals(Optional.of(calm), PersonaPresets.matching(calm.text()));
        assertTrue(PersonaPresets.matching("nope").isEmpty());
    }

    @Test
    void everyPresetIsExpandedAndDescribesADistinctCharacter() {
        Set<String> texts = new HashSet<>();
        for (PersonaPresets.Preset preset : PersonaPresets.all()) {
            assertTrue(preset.text().length() > 300, preset.id() + " should no longer be a one-line stub");
            assertTrue(preset.text().length() <= PersonaText.MAX_LENGTH, preset.id() + " must fit the field");
            assertTrue(preset.text().indexOf('\n') < 0, preset.id() + " stays on one line");
            assertTrue(texts.add(preset.text()), preset.id() + " repeats another preset's text");
        }
    }

    @Test
    void randomPrefersAPresetNoCompanionUsesAndFallsBackWhenAllAreTaken() {
        Set<String> used = new HashSet<>();
        for (int seed = 0; seed < PersonaPresets.all().size(); seed++) {
            PersonaPresets.Preset drawn = PersonaPresets.random(new Random(seed), used);
            assertFalse(used.contains(drawn.text()), "an unused preset stays available until taken");
            used.add(drawn.text());
        }
        assertEquals(PersonaPresets.all().size(), used.size(), "six draws cover every preset once");

        PersonaPresets.Preset fallback = PersonaPresets.random(new Random(7), used);
        assertTrue(PersonaPresets.all().contains(fallback), "once all are used, any preset may be drawn");
        assertTrue(
                PersonaPresets.all().contains(PersonaPresets.random(new Random(1), Set.of())),
                "an empty used set draws a known preset");
    }
}
