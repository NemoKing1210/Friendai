package dev.friendai.agent.coordination;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class TeammateAddressTest {
    @Test
    void prefixesTheResolvedRecipientWhenTheLineDoesNotNameThem() {
        assertEquals(
                "Glenhollow, could you gather eight logs?",
                TeammateAddress.address("could you gather eight logs?", "Glenhollow"));
    }

    @Test
    void keepsALineThatAlreadyAddressesTheRecipient() {
        assertEquals(
                "Glenhollow, could you gather eight logs?",
                TeammateAddress.address("Glenhollow, could you gather eight logs?", "Glenhollow"));
        assertEquals(
                "Could you gather eight logs, Glenhollow?",
                TeammateAddress.address("Could you gather eight logs, Glenhollow?", "Glenhollow"));
    }

    @Test
    void doesNotMatchTheNameInsideAnotherWord() {
        assertEquals("Al, also bring the planks", TeammateAddress.address("also bring the planks", "Al"));
    }

    @Test
    void ignoresCaseAndUnicodeWordBoundaries() {
        assertEquals("kite, I will get them.", TeammateAddress.address("kite, I will get them.", "Kite"));
        assertEquals("Кайт, принеси брёвна", TeammateAddress.address("принеси брёвна", "Кайт"));
        assertEquals("Кайт, принеси брёвна", TeammateAddress.address("Кайт, принеси брёвна", "Кайт"));
    }

    @Test
    void normalizesATransliteratedLeadingAddressOnce() {
        assertEquals("Tarragon, принеси брёвна", TeammateAddress.address("Таррагон, принеси брёвна", "Tarragon"));
        assertEquals(
                "Glenhollow, gather eight logs",
                TeammateAddress.address("Гленхоллоу, gather eight logs", "Glenhollow"));
    }

    @Test
    void doesNotTreatASimilarDistinctNameAsTheRecipient() {
        assertEquals("Kite, Kate, could you help?", TeammateAddress.address("Kate, could you help?", "Kite"));
    }

    @Test
    void leavesBlankTextOrNamesAlone() {
        assertEquals("", TeammateAddress.address("", "Kite"));
        assertEquals("hello", TeammateAddress.address("hello", ""));
        assertEquals("hello", TeammateAddress.address("hello", null));
    }
}
