package dev.friendai.agent.perception;

import java.util.Locale;

/**
 * Simple climate and terrain traits of a biome, derived from the biome's own data and tags. Pure values, no Minecraft
 * types: the adapter reads temperature, precipitation and tags and this class decides the prompt wording.
 */
public record BiomeTraits(float temperature, boolean precipitation, boolean forestTag, boolean oceanTag) {
    /** Below this base temperature precipitation falls as snow (vanilla's rain threshold). */
    public static final float SNOW_TEMPERATURE = 0.15F;

    /** At or above this base temperature a dry biome reads as hot (desert and badlands). */
    public static final float HOT_TEMPERATURE = 1.0F;

    /** Prompt text for a biome that has no loaded identity. */
    public static final String UNKNOWN = "unknown";

    /** cold, temperate or hot. */
    public String temperatureClass() {
        if (temperature < SNOW_TEMPERATURE) {
            return "cold";
        }
        return temperature >= HOT_TEMPERATURE ? "hot" : "temperate";
    }

    /** snowy, rainy or dry. */
    public String moisture() {
        if (!precipitation) {
            return "dry";
        }
        return temperature < SNOW_TEMPERATURE ? "snowy" : "rainy";
    }

    /** ocean, forest, desert or open. */
    public String family() {
        if (oceanTag) {
            return "ocean";
        }
        if (forestTag) {
            return "forest";
        }
        if (!precipitation && temperature >= HOT_TEMPERATURE) {
            return "desert";
        }
        return "open";
    }

    /** "temperature, moisture, family", e.g. {@code temperate, rainy, forest}. */
    public String toPromptText() {
        return temperatureClass() + ", " + moisture() + ", " + family();
    }

    /**
     * Canonical `namespace:path` id for a raw biome string, assigning the default namespace when absent, or
     * {@link #UNKNOWN} when blank.
     */
    public static String canonical(String raw) {
        if (raw == null || raw.isBlank()) {
            return UNKNOWN;
        }
        String value = raw.strip().toLowerCase(Locale.ROOT);
        return value.indexOf(':') >= 0 ? value : "minecraft:" + value;
    }

    /** The perception biome text: canonical id followed by the traits in parentheses, or just the id when unknown. */
    public static String text(String biomeId, BiomeTraits traits) {
        String id = canonical(biomeId);
        if (traits == null || UNKNOWN.equals(id)) {
            return id;
        }
        return id + " (" + traits.toPromptText() + ")";
    }
}
