package dev.friendai.agent.route;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.plan.PlanSubject;
import dev.friendai.agent.tools.ToolCatalog;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.agent.turn.TurnKind;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TurnRouterTest {
    private final TurnRouter router = new TurnRouter(IntentVocabulary.load());

    private RouteDecision player(String text) {
        return route(TurnKind.PLAYER, text, false, true, false, PlannerMode.AUTO);
    }

    private RouteDecision route(
            TurnKind kind, String text, boolean blocked, boolean owner, boolean troubled, PlannerMode plannerMode) {
        return router.route(
                new RouteSignals(
                        kind, text, blocked, owner, troubled, false, false, false, false, 3L, "", 0L, List.of(), 0L),
                plannerMode);
    }

    @Test
    void everyPlayerMessageGetsTheSameBoundedCatalogueWhateverTheWords() {
        for (String text : List.of(
                "build a house and bring iron",
                "Построй дом и принеси железо",
                "qwrtp zxcvb",
                "hello, build a house",
                "where is the nearest village?",
                "mine some iron",
                "plan the farm for me",
                "")) {
            RouteDecision d = player(text);
            assertEquals(TurnMode.ACTION, d.mode(), text);
            assertEquals(ToolCatalog.playerGroups(), d.groups(), text);
            assertEquals(PlanNeed.NONE, d.planning().need(), text);
            assertFalse(d.wantPlanner(), text);
        }
    }

    @Test
    void aPlainConversationRoutesToChatWithTheReadOnlyCatalogue() {
        for (String greeting : List.of("Hello!", "hi", "Thanks.", "good morning", "Привет!", "спасибо")) {
            RouteDecision d = player(greeting);
            assertEquals(TurnMode.CHAT, d.mode(), greeting);
            assertEquals(ToolCatalog.readOnlyGroups(), d.groups(), greeting);
            assertEquals(PlanNeed.NONE, d.planning().need(), greeting);
            assertFalse(d.wantPlanner(), greeting);
        }
    }

    @Test
    void thePlayerCatalogueIsTheFallbackFloorPlusQueue() {
        Set<ToolGroup> groups = ToolCatalog.playerGroups();
        assertTrue(groups.containsAll(ToolCatalog.fallbackGroups()));
        assertTrue(groups.contains(ToolGroup.QUEUE), "the model can queue a plan in the same response");
        assertFalse(groups.contains(ToolGroup.CORE), "CORE is always loaded and never listed");
        assertTrue(groups.size() < ToolGroup.values().length, "the floor stays narrow");
        assertFalse(groups.contains(ToolGroup.GATHERING), "an action family needs request_tools");
        assertFalse(groups.contains(ToolGroup.TRADING), "spending tools need request_tools");
    }

    @Test
    void blockedEventRoutesToRecovery() {
        RouteDecision d = route(TurnKind.EVENT, "", true, true, true, PlannerMode.AUTO);
        assertEquals(TurnMode.RECOVERY, d.mode());
        assertTrue(d.wantPlanner(), "a queued troubled plan may be replanned");
        assertEquals(new PlanSubject.TroubledPlan(3, ""), d.planning().subject());
        assertEquals(ToolCatalog.recoveryTurnGroups(), d.groups());
    }

    @Test
    void aPlayerLineBesideAFailedPlanDoesNotPlanFromWordsInAutoMode() {
        RouteDecision d = route(TurnKind.PLAYER, "build a house and bring iron", true, true, true, PlannerMode.AUTO);
        assertEquals(TurnMode.RECOVERY, d.mode());
        assertEquals(ToolCatalog.recoveryTurnGroups(), d.groups());
        assertEquals(
                new PlanSubject.TroubledPlan(3, ""),
                d.planning().subject(),
                "the typed troubled plan is the automatic subject; the model itself can request_plan");
    }

    @Test
    void plannerAlwaysForcesAnOwnerOrderEvenWithoutRecognizedWords() {
        for (String text : List.of("qwrtp zxcvb", "build a house and bring iron", "Построй дом и принеси железо")) {
            RouteDecision d = route(TurnKind.PLAYER, text, false, true, false, PlannerMode.ALWAYS);
            assertEquals(TurnMode.ACTION, d.mode(), text);
            assertTrue(d.wantPlanner(), text);
            assertEquals("planner-always", d.planning().reason(), text);
            assertEquals(new PlanSubject.OwnerOrder(text), d.planning().subject(), text);
        }
    }

    @Test
    void plannerAlwaysLeavesGuestsEmptyMessagesAndEventsAlone() {
        assertEquals(
                PlanNeed.NONE,
                route(TurnKind.PLAYER, "mine some iron", false, false, false, PlannerMode.ALWAYS)
                        .planning()
                        .need());
        assertEquals(
                PlanNeed.NONE,
                route(TurnKind.PLAYER, "   ", false, true, false, PlannerMode.ALWAYS)
                        .planning()
                        .need());
        assertEquals(
                PlanNeed.NONE,
                route(TurnKind.EVENT, "", false, true, false, PlannerMode.ALWAYS)
                        .planning()
                        .need());
    }

    @Test
    void plannerAlwaysLetsAnOwnerLineWinOverATroubledPlan() {
        RouteDecision d = route(TurnKind.PLAYER, "build a house and bring iron", true, true, true, PlannerMode.ALWAYS);
        assertEquals(TurnMode.RECOVERY, d.mode());
        assertTrue(d.planning().subject() instanceof PlanSubject.OwnerOrder);
        assertEquals("planner-always", d.planning().reason());
    }

    @Test
    void plannerOffNeverPlansEvenTypedOccasions() {
        assertEquals(
                PlanNeed.NONE,
                route(TurnKind.EVENT, "", true, true, true, PlannerMode.OFF)
                        .planning()
                        .need());
        assertEquals(
                PlanNeed.NONE,
                route(TurnKind.EVENT, "", false, true, false, PlannerMode.OFF)
                        .planning()
                        .need());
    }

    @Test
    void eventTurnsGetTheEventGroupsAndNoPlanner() {
        RouteDecision d = route(TurnKind.EVENT, "", false, true, false, PlannerMode.AUTO);
        assertEquals(TurnMode.EVENT, d.mode());
        assertEquals(ToolCatalog.eventGroups(), d.groups());
        assertFalse(d.wantPlanner());
    }

    @Test
    void veryLongTextIsHandled() {
        RouteDecision d = route(TurnKind.PLAYER, "mine ".repeat(5_000), false, true, false, PlannerMode.ALWAYS);
        assertEquals(TurnMode.ACTION, d.mode());
        assertEquals(
                TurnRouter.MAX_TEXT,
                d.planning().subject() instanceof PlanSubject.OwnerOrder order
                        ? order.text().length()
                        : -1);
    }

    @Test
    void onlyAnUnambiguousApprovalCountsAsOne() {
        assertTrue(router.isPlanApproval("go ahead"));
        assertTrue(router.isPlanApproval("Yes, please."));
        // "Go ahead" in Russian.
        assertTrue(router.isPlanApproval("Давай."));
        assertFalse(router.isPlanApproval("go ahead, but use stone instead"), "a condition changes the request");
        assertFalse(router.isPlanApproval("actually, wait"));
    }

    @Test
    void onlyTradingActionVerbsCreateSpendingIntent() {
        for (String text :
                List.of("Buy a map", "Продай пшеницу", "barter with the piglin", "пополнить запасы жителя")) {
            assertTrue(router.explicitlyRequestsTrading(text), text);
        }
        for (String text : List.of("get emeralds", "What offers does the villager have?", "hmm okay then")) {
            assertFalse(router.explicitlyRequestsTrading(text), text);
        }
    }

    @Test
    void aQuotedNegatedOrHypotheticalTradeIsNotConsent() {
        for (String text : List.of(
                "He said \"buy three emeralds\" to the villager",
                "She told me «продай пшеницу» yesterday",
                "Don't buy anything from the villager",
                "Не покупай у жителя ничего",
                "Do not sell my wheat",
                "I never buy maps at that price",
                "If you had emeralds, would you buy a map",
                "Если бы у тебя были изумруды, ты бы купил карту",
                "Maybe buy a map later, I am not sure",
                "Should I buy a map from the villager?",
                "Стоит ли продавать пшеницу фермеру?")) {
            assertFalse(router.explicitlyRequestsTrading(text), text);
        }
    }

    @Test
    void anAffirmativeTradeAfterAContrastStillCounts() {
        for (String text : List.of(
                "Don't sell the wheat, but buy a map from the villager",
                "Не продавай пшеницу, но купи карту у жителя",
                "Buy a map please")) {
            assertTrue(router.explicitlyRequestsTrading(text), text);
        }
    }

    @Test
    void aPastTenseOrDescribedTradeIsNotAnInstruction() {
        for (String text : List.of("I bought a map yesterday", "The trade went well", "вчера купил карту")) {
            assertFalse(router.explicitlyRequestsTrading(text), text);
        }
    }

    @Test
    void aLineThatOpensByRestatingTheOrderMarksACorrection() {
        assertTrue(router.marksCorrection("No, build it out of sandstone."));
        assertTrue(router.marksCorrection("Actually, put the roof on first"));
        assertTrue(router.marksCorrection("нет, построй из песчаника"));
        assertFalse(router.marksCorrection("And also bring me coal."));
        assertFalse(router.marksCorrection("The wall is fine, no need to change it."));
    }
}
