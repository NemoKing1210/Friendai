package dev.friendai.foundation.companion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CompanionIdTest {
    private static final UUID OWNER = UUID.fromString("6f2b5f1e-3c1a-4c6e-9f6e-0f6a1c2d3e4f");

    @Test
    void legacyDerivationIsStableForOneOwnerAndDiffersBetweenOwners() {
        CompanionId first = CompanionId.legacy(OWNER);
        assertEquals(first, CompanionId.legacy(OWNER));
        assertNotEquals(first, CompanionId.legacy(UUID.randomUUID()));
    }

    @Test
    void legacyDerivationIsItsOwnNamespacedUuidAndNotTheOwner() {
        CompanionId legacy = CompanionId.legacy(OWNER);
        assertEquals(
                UUID.nameUUIDFromBytes(("friendai:legacy-companion:" + OWNER).getBytes(StandardCharsets.UTF_8)),
                legacy.value());
        assertNotEquals(OWNER, legacy.value());
    }

    @Test
    void createAlwaysYieldsANewIdentity() {
        assertNotEquals(CompanionId.create(), CompanionId.create());
    }

    @Test
    void parseRoundTripsAndRejectsGarbage() {
        CompanionId id = CompanionId.create();
        assertEquals(Optional.of(id), CompanionId.parse(id.toString()));
        assertEquals(Optional.empty(), CompanionId.parse("not-a-uuid"));
        assertEquals(Optional.empty(), CompanionId.parse(""));
        assertEquals(Optional.empty(), CompanionId.parse(null));
    }

    @Test
    void identityIsNotNull() {
        assertThrows(NullPointerException.class, () -> new CompanionId(null));
        assertThrows(NullPointerException.class, () -> CompanionId.legacy(null));
    }

    @Test
    void orderingIsStableSoAStablePrimaryCanBeChosen() {
        CompanionId low = new CompanionId(new UUID(0L, 1L));
        CompanionId high = new CompanionId(new UUID(0L, 2L));
        assertTrue(low.compareTo(high) < 0);
        assertTrue(high.compareTo(low) > 0);
        assertEquals(0, low.compareTo(low));
    }
}
