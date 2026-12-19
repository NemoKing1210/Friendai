package dev.friendai.features.construction.foundation;

import java.util.Locale;

/** The two bounded foundation materials an owner may ask for. */
public enum FoundationMaterial {
    DIRT("dirt", "minecraft:dirt"),
    COBBLESTONE("cobblestone", "minecraft:cobblestone");

    private final String key;
    private final String blockId;

    FoundationMaterial(String key, String blockId) {
        this.key = key;
        this.blockId = blockId;
    }

    /** The short name accepted by the tool and written in checkpoints. */
    public String key() {
        return key;
    }

    /** The registry block state id placed in the world. */
    public String blockId() {
        return blockId;
    }

    public static FoundationMaterial parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("material must be dirt or cobblestone");
        }
        String text = raw.strip().toLowerCase(Locale.ROOT);
        if (text.equals("minecraft:dirt") || text.equals("dirt")) return DIRT;
        if (text.equals("minecraft:cobblestone") || text.equals("cobblestone")) return COBBLESTONE;
        throw new IllegalArgumentException("material must be dirt or cobblestone, not " + raw);
    }
}
