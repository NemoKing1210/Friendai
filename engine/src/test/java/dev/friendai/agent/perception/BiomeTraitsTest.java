package dev.friendai.agent.perception;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class BiomeTraitsTest {
    @Test
    void formatsPlainsDesertAndSnowyFixturesDifferently() {
        BiomeTraits plains = new BiomeTraits(0.8F, true, false, false);
        assertEquals("temperate", plains.temperatureClass());
        assertEquals("rainy", plains.moisture());
        assertEquals("open", plains.family());
        assertEquals("temperate, rainy, open", plains.toPromptText());

        BiomeTraits desert = new BiomeTraits(2.0F, false, false, false);
        assertEquals("hot", desert.temperatureClass());
        assertEquals("dry", desert.moisture());
        assertEquals("desert", desert.family());
        assertEquals("hot, dry, desert", desert.toPromptText());

        BiomeTraits snowy = new BiomeTraits(0.0F, true, false, false);
        assertEquals("cold", snowy.temperatureClass());
        assertEquals("snowy", snowy.moisture());
        assertEquals("open", snowy.family());
        assertEquals("cold, snowy, open", snowy.toPromptText());
    }

    @Test
    void derivesForestAndOceanFamiliesFromTags() {
        assertEquals("forest", new BiomeTraits(0.7F, true, true, false).family());
        assertEquals("ocean", new BiomeTraits(0.5F, true, false, true).family());
    }

    @Test
    void pinsTemperatureAndMoistureBoundaries() {
        assertEquals("cold", new BiomeTraits(0.149F, true, false, false).temperatureClass());
        assertEquals("temperate", new BiomeTraits(0.15F, true, false, false).temperatureClass());
        assertEquals("temperate", new BiomeTraits(0.999F, true, false, false).temperatureClass());
        assertEquals("hot", new BiomeTraits(1.0F, false, false, false).temperatureClass());
        assertEquals("snowy", new BiomeTraits(0.149F, true, false, false).moisture());
        assertEquals("rainy", new BiomeTraits(0.15F, true, false, false).moisture());
        assertEquals("dry", new BiomeTraits(0.15F, false, false, false).moisture());
    }

    @Test
    void formatsCanonicalBiomeIdWithTraits() {
        assertEquals(
                "minecraft:plains (temperate, rainy, open)",
                BiomeTraits.text("minecraft:plains", new BiomeTraits(0.8F, true, false, false)));
        assertEquals(
                "minecraft:desert (hot, dry, desert)",
                BiomeTraits.text("desert", new BiomeTraits(2.0F, false, false, false)));
        assertEquals(
                "minecraft:snowy_plains (cold, snowy, open)",
                BiomeTraits.text(" minecraft:snowy_plains ", new BiomeTraits(0.0F, true, false, false)));
        assertEquals("minecraft:plains", BiomeTraits.text("minecraft:plains", null));
        assertEquals("unknown", BiomeTraits.text("", null));
        assertEquals("unknown", BiomeTraits.canonical("   "));
    }
}
