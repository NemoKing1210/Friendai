package dev.friendai.features.animals;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.persistence.UnsupportedStoreVersionException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class HorseBondFileTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000111");
    private static final UUID HORSE = UUID.fromString("00000000-0000-0000-0000-000000000222");

    private static HorseBond.Bond bond(UUID entity, boolean saddled) {
        return new HorseBond.Bond(entity, OWNER, "minecraft:overworld", 3, 65, -4, saddled, 42L);
    }

    @Test
    void roundTripKeepsTheOneBond() {
        String json = HorseBondFile.encode(List.of(bond(HORSE, true))).toJson();
        assertEquals(bond(HORSE, true), HorseBondFile.decode(json).getFirst());
    }

    @Test
    void futureVersionIsUnsupportedAndOlderIsCorrupt() {
        assertThrows(
                UnsupportedStoreVersionException.class, () -> HorseBondFile.decode("{\"version\":2,\"bonds\":[]}"));
        assertThrows(IllegalArgumentException.class, () -> HorseBondFile.decode("{\"bonds\":[]}"));
        assertThrows(IllegalArgumentException.class, () -> HorseBondFile.decode("{\"version\":0,\"bonds\":[]}"));
    }

    @Test
    void moreThanOneBondIsRejected() {
        String json = HorseBondFile.encode(List.of(bond(HORSE, true))).toJson();
        String two = json.replace("\"bonds\":[", "\"bonds\":[" + "\"x\",");
        assertThrows(IllegalArgumentException.class, () -> HorseBondFile.decode(two));
    }

    @Test
    void malformedRowsAreRejected() {
        assertThrows(
                IllegalArgumentException.class,
                () -> HorseBondFile.decode("{\"version\":1,\"bonds\":[{\"entity\":\"bad\",\"owner\":\"" + OWNER
                        + "\",\"dimension\":\"overworld\",\"x\":0,\"y\":0,\"z\":0,"
                        + "\"saddled\":true,\"updated\":1}]}"));
        assertThrows(
                IllegalArgumentException.class,
                () -> HorseBondFile.decode(
                        "{\"version\":1,\"bonds\":[{\"entity\":\"" + HORSE + "\",\"owner\":\"" + OWNER
                                + "\",\"dimension\":\"overworld\",\"x\":0,\"y\":0,\"z\":0,"
                                + "\"saddled\":true,\"updated\":-1}]}"));
    }

    @Test
    void bookKeepsOneBondAndUpdatesSaddleAndPlace() {
        HorseBondBook book = new HorseBondBook();
        book.adopt(bond(HORSE, false), 50L);
        assertEquals(HORSE, book.bond().orElseThrow().entityUuid());
        long revision = book.revision();
        assertFalse(book.see(HORSE, "minecraft:overworld", 3, 65, -4, false, 60L));
        assertEquals(revision, book.revision());
        assertTrue(book.see(HORSE, "minecraft:overworld", 8, 66, 1, true, 60L));
        assertTrue(book.bond().orElseThrow().saddled());
        assertEquals(8, book.bond().orElseThrow().x());
        UUID replacement = UUID.randomUUID();
        book.adopt(bond(replacement, true), 70L);
        assertEquals(1, book.bonds().size());
        assertEquals(replacement, book.bond().orElseThrow().entityUuid());
        assertTrue(book.bond().isPresent());
    }
}
