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
        assertEquals(
                Optional.of("\u0441\u0442\u043e\u043f"),
                TeamOrders.parse(
                        "\u043f\u043e\u0436\u0430\u043b\u0443\u0439\u0441\u0442\u0430, \u0432\u0441\u0435 \u0441\u0442\u043e\u043f"));
    }

    @Test
    void aMemberNameAfterTheCrewAddressSurvivesInTheParsedOrder() {
        // The handler strips the crew address first and then checks for a companion name, so the name must still be
        // the opening word of the order it receives: "Everyone, Ada, come here" addresses Ada, not the crew.
        assertEquals(Optional.of("Ada, come here"), TeamOrders.parse("Everyone, Ada, come here"));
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
    void aLongerCrewAddressWinsOverTheWordItBeginsWith() {
        // The Russian for "all together" begins with the Russian for "all"; the shorter address must not claim the
        // line and leave the rest of the longer address as the order. Set iteration order is unspecified, so the
        // parser has to pick the longest opening whole address.
        assertEquals(
                Optional.of("\u0438\u0434\u0438\u0442\u0435 \u0434\u043e\u043c\u043e\u0439"),
                TeamOrders.parse(
                        "\u0432\u0441\u0435 \u0432\u043c\u0435\u0441\u0442\u0435 \u0438\u0434\u0438\u0442\u0435 \u0434\u043e\u043c\u043e\u0439"));
        assertEquals(
                Optional.of("\u0441\u0442\u0440\u043e\u0439 \u0441\u0442\u0435\u043d\u0443"),
                TeamOrders.parse(
                        "\u0432\u0441\u0435 \u0432\u043c\u0435\u0441\u0442\u0435, \u0441\u0442\u0440\u043e\u0439 \u0441\u0442\u0435\u043d\u0443"));
        assertEquals(
                Optional.of("\u0438\u0434\u0438\u0442\u0435 \u0434\u043e\u043c\u043e\u0439"),
                TeamOrders.parse("\u0432\u0441\u0435 \u0438\u0434\u0438\u0442\u0435 \u0434\u043e\u043c\u043e\u0439"));
        assertTrue(
                TeamOrders.parse(
                                "\u0432\u0441\u0435\u0433\u043e \u043f\u044f\u0442\u044c \u0431\u0440\u0451\u0432\u0435\u043d")
                        .isEmpty(),
                "the Russian for 'only' is not the crew address");
    }

    @Test
    void anOrdinaryLineIsNeverClaimed() {
        assertFalse(TeamOrders.isTeamAddress("bring two torches"));
        assertTrue(TeamOrders.parse("bring two torches").isEmpty());
        assertTrue(TeamOrders.parse(null).isEmpty());
        assertTrue(TeamOrders.parse("  ").isEmpty());
    }
}
