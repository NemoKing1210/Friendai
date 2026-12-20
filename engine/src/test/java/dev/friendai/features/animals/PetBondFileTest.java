package dev.friendai.features.animals;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.persistence.UnsupportedStoreVersionException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PetBondFileTest {
    private static final UUID OWNER = UUID.fromString("00000000-0000-0000-0000-000000000111");
    private static final UUID CAT = UUID.fromString("00000000-0000-0000-0000-000000000222");
    private static final UUID DOG = UUID.fromString("00000000-0000-0000-0000-000000000333");
    private static final CompanionId COMPANION =
            new CompanionId(UUID.fromString("00000000-0000-0000-0000-000000000444"));

    @Test
    void roundTripKeepsKindPlaceStateAndCompanionIdentity() {
        PetBonds.Bond bond = new PetBonds.Bond(
                PetBonds.Kind.CAT, CAT, OWNER, COMPANION, "minecraft:overworld", 4, 65, -2, PetBonds.State.SIT, 1234L);
        String json = PetBondFile.encode(List.of(bond)).toJson();
        PetBonds.Bond restored = PetBondFile.decode(json).getFirst();
        assertEquals(bond, restored);
    }

    @Test
    void aFutureVersionIsUnsupportedNotCorruption() {
        String json = "{\"version\":2,\"bonds\":[]}";
        assertThrows(UnsupportedStoreVersionException.class, () -> PetBondFile.decode(json));
    }

    @Test
    void missingOrOlderVersionIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> PetBondFile.decode("{\"bonds\":[]}"));
        assertThrows(IllegalArgumentException.class, () -> PetBondFile.decode("{\"version\":0,\"bonds\":[]}"));
    }

    @Test
    void duplicateKindAndTooManyRowsAreRejected() {
        String one = row(PetBonds.Kind.CAT, CAT);
        String two = row(PetBonds.Kind.CAT, DOG);
        String duplicate = "{\"version\":1,\"bonds\":[" + one + "," + two + "]}";
        assertThrows(IllegalArgumentException.class, () -> PetBondFile.decode(duplicate));
        String tooMany = "{\"version\":1,\"bonds\":["
                + row(PetBonds.Kind.CAT, CAT) + ","
                + row(PetBonds.Kind.DOG, DOG) + ","
                + row(PetBonds.Kind.PARROT, UUID.randomUUID()) + ","
                + row(PetBonds.Kind.CAT, UUID.randomUUID()) + "]}";
        assertThrows(IllegalArgumentException.class, () -> PetBondFile.decode(tooMany));
    }

    @Test
    void malformedRowsAreRejected() {
        assertThrows(
                IllegalArgumentException.class,
                () -> PetBondFile.decode(
                        "{\"version\":1,\"bonds\":[{\"kind\":\"fish\",\"entity\":\"" + CAT + "\",\"owner\":\""
                                + OWNER + "\",\"dimension\":\"overworld\",\"x\":0,\"y\":0,\"z\":0,"
                                + "\"state\":\"follow\",\"updated\":1}]}"));
        assertThrows(
                IllegalArgumentException.class,
                () -> PetBondFile.decode("{\"version\":1,\"bonds\":[{\"kind\":\"cat\",\"entity\":\"bad\",\"owner\":\""
                        + OWNER + "\",\"dimension\":\"overworld\",\"x\":0,\"y\":0,\"z\":0,"
                        + "\"state\":\"follow\",\"updated\":1}]}"));
        assertThrows(
                IllegalArgumentException.class,
                () -> PetBondFile.decode(
                        "{\"version\":1,\"bonds\":[{\"kind\":\"cat\",\"entity\":\"" + CAT + "\",\"owner\":\""
                                + OWNER + "\",\"companion\":\"bad\",\"dimension\":\"overworld\",\"x\":0,\"y\":0,"
                                + "\"z\":0,\"state\":\"follow\",\"updated\":1}]}"));
    }

    @Test
    void encodedSizeIsBounded() {
        String json = PetBondFile.encode(List.of(new PetBonds.Bond(
                        PetBonds.Kind.DOG,
                        DOG,
                        OWNER,
                        COMPANION,
                        "minecraft:overworld",
                        1,
                        2,
                        3,
                        PetBonds.State.FOLLOW,
                        9L)))
                .toJson();
        assertTrue(PetBondFile.encode(List.of(new PetBonds.Bond(
                                PetBonds.Kind.DOG,
                                DOG,
                                OWNER,
                                COMPANION,
                                "minecraft:overworld",
                                1,
                                2,
                                3,
                                PetBonds.State.FOLLOW,
                                9L)))
                        .estimatedEncodedBytes()
                >= json.length());
    }

    private static String row(PetBonds.Kind kind, UUID entity) {
        return "{\"kind\":\"" + kind.name().toLowerCase() + "\",\"entity\":\"" + entity + "\",\"owner\":\""
                + OWNER + "\",\"dimension\":\"minecraft:overworld\",\"x\":1,\"y\":64,\"z\":1,"
                + "\"state\":\"follow\",\"updated\":10}";
    }
}
