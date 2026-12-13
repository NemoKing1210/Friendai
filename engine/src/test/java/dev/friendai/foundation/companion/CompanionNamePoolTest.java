package dev.friendai.foundation.companion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CompanionNamePoolTest {
    @Test
    void thePoolShipsAtLeast512DistinctAddressableNames() {
        assertTrue(CompanionNamePool.curated().size() >= 512, "the design asks for at least 512 names");
        Set<String> normalized = new HashSet<>();
        for (String name : CompanionNamePool.curated()) {
            assertTrue(CompanionNamePool.parse(name).isPresent(), "curated name must be showable: " + name);
            assertTrue(
                    normalized.add(CompanionNamePool.normalize(name)),
                    "two curated names must not address the same companion: " + name);
        }
    }

    @Test
    void nextAvoidsNamesTheOwnerAlreadyReserved() {
        Set<String> taken = new HashSet<>();
        taken.add(CompanionNamePool.normalize("Ada"));
        for (int i = 0; i < 50; i++) {
            String name = CompanionNamePool.next(taken::contains, new Random(7));
            assertNotEquals(CompanionNamePool.normalize("Ada"), CompanionNamePool.normalize(name));
            taken.add(CompanionNamePool.normalize(name));
        }
    }

    @Test
    void theSameInjectedRandomnessPicksTheSameName() {
        String first = CompanionNamePool.next(name -> false, new Random(42));
        String second = CompanionNamePool.next(name -> false, new Random(42));
        assertEquals(first, second);
    }

    @Test
    void aFullPoolFallsBackToAStableAddressableSuffix() {
        Set<String> taken = new HashSet<>();
        for (String name : CompanionNamePool.curated()) {
            taken.add(CompanionNamePool.normalize(name));
        }
        String first = CompanionNamePool.next(taken::contains, new Random(1));
        assertEquals(CompanionNamePool.curated().getFirst() + " 2", first);
        taken.add(CompanionNamePool.normalize(first));
        assertEquals(
                CompanionNamePool.curated().getFirst() + " 3", CompanionNamePool.next(taken::contains, new Random(1)));
    }

    @Test
    void suffixedNamesStillParseAsNames() {
        String suffixed = CompanionNamePool.curated().getFirst() + " 999999";
        assertTrue(CompanionNamePool.parse(suffixed).isPresent(), "a long suffix must still be showable");
        String tooLong = CompanionNamePool.curated().getFirst() + " " + "9".repeat(40);
        assertFalse(CompanionNamePool.parse(tooLong).isPresent(), "past the tag limit it is not a name");
    }
}
