package dev.friendai.features.animals;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class PetBondBookTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000111");

    private static PetBonds.Bond bond(PetBonds.Kind kind, UUID entity, int x) {
        return new PetBonds.Bond(kind, entity, OWNER, "minecraft:overworld", x, 64, 0, PetBonds.State.FOLLOW, 10L);
    }

    @Test
    void adoptsOnePerKindAndCommandsStates() {
        PetBondBook book = new PetBondBook();
        UUID cat = UUID.randomUUID();
        UUID dog = UUID.randomUUID();
        book.adopt(bond(PetBonds.Kind.CAT, cat, 1), 20L);
        book.adopt(bond(PetBonds.Kind.DOG, dog, 2), 20L);
        assertEquals(2, book.bonds().size());
        assertEquals(2, book.revision());
        assertTrue(book.command(PetBonds.Kind.CAT, PetBonds.State.SIT, 30L).isPresent());
        assertEquals(
                PetBonds.State.SIT, book.byKind(PetBonds.Kind.CAT).orElseThrow().state());
        assertEquals(30L, book.byKind(PetBonds.Kind.CAT).orElseThrow().updatedAtMillis());
        UUID secondCat = UUID.randomUUID();
        book.adopt(bond(PetBonds.Kind.CAT, secondCat, 9), 40L);
        assertEquals(2, book.bonds().size());
        assertEquals(secondCat, book.byKind(PetBonds.Kind.CAT).orElseThrow().entityUuid());
        assertTrue(book.forget(PetBonds.Kind.DOG));
        assertFalse(book.forget(PetBonds.Kind.DOG));
        assertTrue(book.byKind(PetBonds.Kind.DOG).isEmpty());
    }

    @Test
    void positionUpdatesOnlyBumpRevisionOnRealChange() {
        PetBondBook book = new PetBondBook();
        UUID cat = UUID.randomUUID();
        book.adopt(bond(PetBonds.Kind.CAT, cat, 1), 20L);
        long revision = book.revision();
        assertFalse(book.see(cat, "minecraft:overworld", 1, 64, 0, 30L));
        assertEquals(revision, book.revision());
        assertTrue(book.see(cat, "minecraft:overworld", 5, 64, -3, 30L));
        assertEquals(5, book.byKind(PetBonds.Kind.CAT).orElseThrow().x());
        assertTrue(book.revision() > revision);
        assertTrue(book.place(PetBonds.Kind.CAT, "minecraft:the_nether", 7, 50, 2, 40L));
        PetBonds.Bond home = book.byKind(PetBonds.Kind.CAT).orElseThrow();
        assertEquals("minecraft:the_nether", home.dimension());
        assertEquals(7, home.x());
        assertEquals(PetBonds.State.FOLLOW, home.state());
    }
}
