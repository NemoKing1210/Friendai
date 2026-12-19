package dev.friendai.agent.perception;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class GearStatusTest {
    @Test
    void plainGearRendersNothing() {
        assertEquals("", new GearStatus(0, 1561, Map.of()).suffix());
        assertEquals("", new GearStatus(0, 0, Map.of()).suffix());
    }

    @Test
    void damagedGearNamesPercentAndPoints() {
        GearStatus damaged = new GearStatus(891, 1561, Map.of());
        assertEquals(670, damaged.remaining());
        assertEquals(43, damaged.percent());
        assertEquals(" (43% 670/1561)", damaged.suffix());

        GearStatus rounded = new GearStatus(1, 3, Map.of());
        assertEquals(" (67% 2/3)", rounded.suffix());
        assertEquals(" (0% 0/165)", new GearStatus(165, 165, Map.of()).suffix());
    }

    @Test
    void enchantmentsAreSortedAndCombinedWithWear() {
        Map<String, Integer> enchantments = new LinkedHashMap<>();
        enchantments.put("unbreaking", 3);
        enchantments.put("efficiency", 5);
        GearStatus both = new GearStatus(891, 1561, enchantments);
        assertEquals(" (43% 670/1561, efficiency 5, unbreaking 3)", both.suffix());
        assertEquals(" (sharpness 5)", new GearStatus(0, 0, Map.of("sharpness", 5)).suffix());
    }

    @Test
    void enchantmentListAndSuffixAreBounded() {
        Map<String, Integer> many = new LinkedHashMap<>();
        many.put("a", 1);
        many.put("b", 2);
        many.put("c", 3);
        many.put("d", 4);
        many.put("e", 5);
        many.put("f", 6);
        GearStatus bound = new GearStatus(0, 0, many);
        assertTrue(bound.suffix().contains("+2 more"), bound.suffix());
        assertTrue(bound.suffix().length() <= GearStatus.MAX_SUFFIX, bound.suffix());

        Map<String, Integer> longNames = new LinkedHashMap<>();
        longNames.put("x".repeat(120), 10);
        GearStatus capped = new GearStatus(0, 0, longNames);
        assertTrue(capped.suffix().endsWith("...)"), capped.suffix());
        assertTrue(capped.suffix().length() <= GearStatus.MAX_SUFFIX, capped.suffix());
    }
}
