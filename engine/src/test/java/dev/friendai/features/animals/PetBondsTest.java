package dev.friendai.features.animals;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PetBondsTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000111");

    private static PetBonds.Bond bond(PetBonds.Kind kind, UUID entity, int x) {
        return new PetBonds.Bond(kind, entity, OWNER, "minecraft:overworld", x, 64, 0, PetBonds.State.FOLLOW, 10L);
    }

    @Test
    void keepsOneBondPerKindAndNeverDuplicates() {
        UUID cat = UUID.randomUUID();
        UUID dog = UUID.randomUUID();
        UUID parrot = UUID.randomUUID();
        List<PetBonds.Bond> bonds = List.of();
        bonds = PetBonds.adopt(bonds, bond(PetBonds.Kind.CAT, cat, 1));
        bonds = PetBonds.adopt(bonds, bond(PetBonds.Kind.DOG, dog, 2));
        bonds = PetBonds.adopt(bonds, bond(PetBonds.Kind.PARROT, parrot, 3));
        assertEquals(3, bonds.size());
        UUID newCat = UUID.randomUUID();
        List<PetBonds.Bond> replaced = PetBonds.adopt(bonds, bond(PetBonds.Kind.CAT, newCat, 9));
        assertEquals(3, replaced.size());
        assertEquals(
                newCat,
                PetBonds.byKind(replaced, PetBonds.Kind.CAT).orElseThrow().entityUuid());
        assertTrue(PetBonds.byKind(replaced, PetBonds.Kind.DOG).isPresent());
        assertEquals(2, PetBonds.forget(replaced, PetBonds.Kind.DOG).size());
        assertFalse(PetBonds.isStray(UUID.randomUUID(), OWNER));
        assertTrue(PetBonds.isStray(null, OWNER));
    }

    @Test
    void baitSelectionConsumesOnlyOnAttemptAndCommandsUpdateState() {
        assertEquals(
                Optional.of("minecraft:cod"),
                PetBonds.selectBait(PetBonds.Kind.CAT, List.of("minecraft:cod", "minecraft:bone")));
        assertEquals(Optional.of("minecraft:bone"), PetBonds.selectBait(PetBonds.Kind.DOG, List.of("minecraft:bone")));
        assertEquals(Optional.empty(), PetBonds.selectBait(PetBonds.Kind.PARROT, List.of("minecraft:cod")));
        assertEquals(
                Optional.empty(),
                PetBonds.selectBait(PetBonds.Kind.DOG, List.of("minecraft:bone_meal")),
                "bone meal is not the bone a dog accepts");
        assertEquals(
                Optional.empty(),
                PetBonds.selectBait(PetBonds.Kind.CAT, List.of("minecraft:cooked_cod")),
                "a cat will not take cooked fish as bait");
        assertEquals(
                Optional.of("minecraft:wheat_seeds"),
                PetBonds.selectBait(PetBonds.Kind.PARROT, List.of("minecraft:wheat_seeds")));
        assertEquals(List.of("minecraft:cod"), PetBonds.consumeBait(List.of("minecraft:cod"), "minecraft:cod", false));
        assertEquals(List.of(), PetBonds.consumeBait(List.of("minecraft:cod"), "minecraft:cod", true));
        List<PetBonds.Bond> bonds = List.of(bond(PetBonds.Kind.CAT, UUID.randomUUID(), 4));
        var updated = PetBonds.command(bonds, PetBonds.Kind.CAT, PetBonds.State.SIT, 99L)
                .orElseThrow();
        assertEquals(PetBonds.State.SIT, updated.state());
        assertEquals(99L, updated.updatedAtMillis());
        assertEquals(Optional.of("cat at 4 64 0 in minecraft:overworld"), PetBonds.location(updated));
    }
}
