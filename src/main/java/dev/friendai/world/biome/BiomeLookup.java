package dev.friendai.world.biome;

import dev.friendai.agent.perception.BiomeTraits;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.biome.Biome;

/**
 * One server-thread lookup for a biome's canonical {@code namespace:path} id and the tag facts behind its perception
 * traits, shared by perception, guards, search and the terrain sampler so every path compares the same id.
 */
public final class BiomeLookup {
    private BiomeLookup() {}

    /** The canonical biome id at {@code pos}, or "" when the holder has no registered key. */
    public static String idAt(LevelReader level, BlockPos pos) {
        return id(level.getBiome(pos));
    }

    /** The canonical biome id of a holder, or "" when it has no registered key. */
    public static String id(Holder<Biome> biome) {
        return biome.unwrapKey().map(key -> key.identifier().toString()).orElse("");
    }

    /** The raw data and tag facts used to derive prompt traits. */
    public static BiomeTraits traits(Holder<Biome> biome) {
        Biome value = biome.value();
        return new BiomeTraits(
                value.getBaseTemperature(),
                value.hasPrecipitation(),
                biome.is(BiomeTags.IS_FOREST) || biome.is(BiomeTags.IS_TAIGA) || biome.is(BiomeTags.IS_JUNGLE),
                biome.is(BiomeTags.IS_OCEAN) || biome.is(BiomeTags.IS_DEEP_OCEAN) || biome.is(BiomeTags.IS_RIVER));
    }

    /** The perception biome text: canonical id with traits, or {@code unknown}. */
    public static String label(Holder<Biome> biome) {
        return BiomeTraits.text(id(biome), traits(biome));
    }
}
