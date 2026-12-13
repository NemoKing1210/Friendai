package dev.friendai.agent.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;

class TeamOrdersTest {

    @Test
    void aCrewAddressReturnsTheOrderWithoutIt() {
        assertEquals(Optional.of("gather wood"), TeamOrders.parse("everyone gather wood"));
        assertEquals(Optional.of("come here"), TeamOrders.parse("Everyone, come here"));
        assertEquals(Optional.of("gather wood"), TeamOrders.parse("all of you gather wood"));
        assertEquals(Optional.of("стоп"), TeamOrders.parse("пожалуйста, все стоп"));
    }

    @Test
    void aWordThatOnlyStartsLikeAnAddressIsNotOne() {
        assertTrue(TeamOrders.parse("everything is fine").isEmpty(), "everything is not everyone");
        assertTrue(TeamOrders.parse("guysen bring wood").isEmpty(), "a longer word is not the address");
        assertTrue(TeamOrders.parse("bring wood everyone").isEmpty(), "the address must open the line");
    }

    @Test
    void anAddressWithoutAnOrderIsNotATeamOrder() {
        assertTrue(TeamOrders.parse("everyone").isEmpty(), "nothing is ordered");
        assertTrue(TeamOrders.parse("everyone!").isEmpty(), "nothing is ordered");
        assertTrue(TeamOrders.isTeamAddress("everyone"), "the line still addressed the crew");
    }

    @Test
    void anOrdinaryLineIsNeverClaimed() {
        assertFalse(TeamOrders.isTeamAddress("bring two torches"));
        assertTrue(TeamOrders.parse("bring two torches").isEmpty());
        assertTrue(TeamOrders.parse(null).isEmpty());
        assertTrue(TeamOrders.parse("  ").isEmpty());
    }
}
