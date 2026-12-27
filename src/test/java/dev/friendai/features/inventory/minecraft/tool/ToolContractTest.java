package dev.friendai.features.inventory.minecraft.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ToolContractTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void targetAcceptsCanonicalFormsAndRefusesMixedShapes() {
        JsonObject place = ToolContract.normalizeTarget(
                JsonParser.parseString("{\"target\":\"place:home\"}").getAsJsonObject());
        assertEquals("place:home", place.get("near").getAsString());
        JsonObject xyz = ToolContract.normalizeTarget(
                JsonParser.parseString("{\"target\":\"10, 64, -3\"}").getAsJsonObject());
        assertEquals(10, xyz.get("x").getAsInt());
        assertEquals(64, xyz.get("y").getAsInt());
        assertEquals(-3, xyz.get("z").getAsInt());
        IllegalArgumentException mixed = assertThrows(
                IllegalArgumentException.class,
                () -> ToolContract.normalizeTarget(
                        JsonParser.parseString("{\"target\":\"self\",\"x\":1}").getAsJsonObject()));
        assertTrue(mixed.getMessage().contains("not both"), mixed.getMessage());
        assertThrows(
                IllegalArgumentException.class,
                () -> ToolContract.normalizeTarget(
                        JsonParser.parseString("{\"target\":\"somewhere\"}").getAsJsonObject()));
    }

    @Test
    void boxesNormalizeEitherCornerOrderAndIncludeEdges() {
        ToolContract.Box box = ToolContract.parseBox(
                JsonParser.parseString("{\"box\":\"9,5,9,1,1,1\"}").getAsJsonObject());
        assertEquals(1, box.minX());
        assertEquals(9, box.maxX());
        assertTrue(box.contains(1, 1, 1));
        assertTrue(box.contains(9, 5, 9));
        assertFalse(box.contains(10, 5, 9));
        assertEquals(9 * 5 * 9, box.volume());
        assertEquals(
                box,
                ToolContract.parseBox(
                        JsonParser.parseString("{\"box\":{\"x1\":1,\"y1\":1,\"z1\":1," + "\"x2\":9,\"y2\":5,\"z2\":9}}")
                                .getAsJsonObject()));
    }

    @Test
    void selectorsAcceptListsAndPolicyAndRejectMixedErrors() {
        ItemSelectors.Selection any = ItemSelectors.selection(
                JsonParser.parseString("{\"items\":[\"minecraft:oak_planks\",\"minecraft:stick\"]}")
                        .getAsJsonObject(),
                "item");
        assertFalse(any.all());
        assertTrue(any.candidates().contains("minecraft:oak_planks"));
        assertTrue(any.candidates().contains("minecraft:stick"));
        ItemSelectors.Selection all = ItemSelectors.selection(
                JsonParser.parseString("{\"items\":[\"minecraft:stick\"],\"policy\":\"all\"}")
                        .getAsJsonObject(),
                "item");
        assertTrue(all.all());
        assertThrows(
                IllegalArgumentException.class,
                () -> ItemSelectors.selection(
                        JsonParser.parseString("{\"items\":[\"minecraft:stick\"],\"policy\":\"most\"}")
                                .getAsJsonObject(),
                        "item"));
    }
}
