package dev.friendai.features.inventory.minecraft.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ItemSelectorsTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void carriedStockWinsAndTheFirstCandidateIsTheFallback() {
        assertEquals(
                "minecraft:spruce_planks",
                ItemSelectors.choose(
                        List.of("minecraft:oak_planks", "minecraft:spruce_planks"),
                        id -> id.equals("minecraft:spruce_planks") ? 12 : 4));
        assertEquals(
                "minecraft:oak_planks",
                ItemSelectors.choose(List.of("minecraft:oak_planks", "minecraft:spruce_planks"), id -> 0));
    }

    @Test
    void alternativesResolveToAConcreteItemAndRejectUnknownEntries() {
        JsonObject args = JsonParser.parseString(
                        "{\"item\":\"minecraft:oak_planks\",\"alternatives\":[\"minecraft:birch_planks\"]}")
                .getAsJsonObject();
        assertEquals("minecraft:oak_planks", ItemSelectors.resolve(null, args, "item", "alternatives"));

        IllegalArgumentException unknown = assertThrows(
                IllegalArgumentException.class,
                () -> ItemSelectors.resolve(
                        null,
                        JsonParser.parseString("{\"item\":\"nonsense:planks\"}").getAsJsonObject(),
                        "item",
                        "alternatives"));
        assertTrue(unknown.getMessage().contains("unknown item"), unknown.getMessage());
    }
}
