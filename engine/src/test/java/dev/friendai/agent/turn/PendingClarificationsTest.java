package dev.friendai.agent.turn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.conversation.AudienceOrigin;
import dev.friendai.foundation.conversation.Audience;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PendingClarificationsTest {
    private static final UUID OWNER = UUID.randomUUID();
    private static final UUID OTHER = UUID.randomUUID();
    private static final Audience PUBLIC = AudienceOrigin.of(false);
    private static final Audience PRIVATE = AudienceOrigin.of(true);

    private static BrainEvent.PlayerSaid said(UUID owner, String text) {
        return new BrainEvent.PlayerSaid(owner, "owner", text, BrainEvent.Source.CHAT);
    }

    @Test
    void routingOnlyUsesLiveQuestionsThatTheLineCanAnswer() {
        PendingClarifications pending = new PendingClarifications(100);
        pending.remember(
                OWNER,
                PUBLIC,
                PendingClarifications.Kind.CHOICE,
                "Oak or birch?",
                "wood",
                List.of(new PendingClarifications.Slot("wood", List.of("oak", "birch"))),
                1_000);
        assertTrue(pending.canAnswer(OWNER, PUBLIC, "birch", 1_100));
        assertFalse(pending.canAnswer(OWNER, PUBLIC, "birch", 1_101));
        assertFalse(pending.canAnswer(OWNER, PRIVATE, "birch", 1_050));
        assertFalse(pending.canAnswer(OWNER, PUBLIC, "How are you?", 1_050));
        assertFalse(pending.canAnswer(OWNER, PUBLIC, "bring me sand", 1_050));
        assertEquals(Optional.of("Oak or birch?"), pending.takeContext(said(OWNER, "birch"), 1_050));
    }

    @Test
    void aShortReplyConsumesOneEarlierQuestion() {
        PendingClarifications pending = new PendingClarifications();
        pending.remember(OWNER, PUBLIC, "Oak or spruce?", 1_000);
        assertEquals(Optional.of("Oak or spruce?"), pending.takeContext(said(OWNER, "spruce"), 2_000));
        assertTrue(pending.takeContext(said(OWNER, "spruce"), 3_000).isEmpty());
    }

    @Test
    void ownerAndAudienceBoundariesKeepQuestionsPrivate() {
        PendingClarifications pending = new PendingClarifications();
        pending.remember(OWNER, PRIVATE, "Which chest?", 1_000);
        assertTrue(pending.takeContext(said(OWNER, "left"), 2_000).isEmpty());
        assertTrue(pending.takeContext(said(OTHER, "left"), 2_000).isEmpty());
        pending.remember(OWNER, PRIVATE, "Which chest?", 3_000);
        var voice = new BrainEvent.PlayerSaid(OWNER, "owner", "left", BrainEvent.Source.VOICE);
        assertEquals(Optional.of("Which chest?"), pending.takeContext(voice, 4_000));
    }

    @Test
    void aLongNewOrderClearsStaleQuestionsAndExpiryDropsThem() {
        PendingClarifications pending = new PendingClarifications(10_000);
        pending.remember(OWNER, PUBLIC, "Which chest?", 1_000);
        assertTrue(pending.takeContext(
                        said(
                                OWNER,
                                "go and build a very long new order that is not an answer to your earlier question at all, please use the left chest"),
                        2_000)
                .isEmpty());
        pending.remember(OWNER, PUBLIC, "Which tree?", 20_000);
        assertTrue(pending.takeContext(said(OWNER, "spruce"), 40_000).isEmpty());
    }

    @Test
    void aSettledReplyClearsQuestionsForThatAudienceOnly() {
        PendingClarifications pending = new PendingClarifications();
        pending.remember(OWNER, PUBLIC, "Oak or spruce?", 1_000);
        pending.remember(OWNER, PUBLIC, "Which chest?", 1_100);
        pending.remember(OWNER, PRIVATE, "Which door?", 1_200);
        pending.clear(OWNER, PUBLIC);
        assertTrue(pending.takeContext(said(OWNER, "spruce"), 2_000).isEmpty());
        assertEquals(
                Optional.of("Which door?"),
                pending.takeContext(new BrainEvent.PlayerSaid(OWNER, "owner", "left", BrainEvent.Source.VOICE), 2_100));
    }

    @Test
    void severalOpenQuestionsArePresentedTogetherInsteadOfGuessing() {
        PendingClarifications pending = new PendingClarifications();
        // Two untyped questions: neither names options, so a short answer attaches both and the model must say which.
        pending.remember(OWNER, PUBLIC, "Which colour do you want?", 1_000);
        pending.remember(OWNER, PUBLIC, "Which chest should I use?", 2_000);
        String context = pending.takeContext(said(OWNER, "left"), 3_000).orElseThrow();
        assertTrue(context.contains("multiple open questions"), context);
        assertTrue(context.contains("Which chest should I use?"), context);
        assertTrue(pending.takeContext(said(OWNER, "left"), 4_000).isEmpty());
    }

    @Test
    void aChoiceQuestionResolvesOnlyWhenTheReplyNamesAnOption() {
        PendingClarifications pending = new PendingClarifications();
        pending.remember(
                OWNER,
                PUBLIC,
                PendingClarifications.Kind.CHOICE,
                "Oak or birch?",
                "design-1",
                List.of(new PendingClarifications.Slot("wood", List.of("oak", "birch"))),
                1_000);

        // An unrelated status line leaves the choice open rather than resolving it by accident.
        assertTrue(pending.takeContext(said(OWNER, "still mining here"), 2_000).isEmpty());
        assertEquals(1, pending.open(OWNER, PUBLIC).size(), "the choice survives an unrelated line");

        var resolved = pending.resolve(said(OWNER, "birch"), 3_000).orElseThrow();
        assertFalse(resolved.ambiguous());
        assertEquals("design-1", resolved.intentId());
        assertEquals("Oak or birch?", resolved.question());
        assertTrue(pending.open(OWNER, PUBLIC).isEmpty(), "naming an option resolves the choice");
    }

    @Test
    void anAmbiguousYesDoesNotApproveAChoice() {
        PendingClarifications pending = new PendingClarifications();
        pending.remember(
                OWNER,
                PUBLIC,
                PendingClarifications.Kind.CHOICE,
                "Oak or birch?",
                "design-1",
                List.of(new PendingClarifications.Slot("wood", List.of("oak", "birch"))),
                1_000);

        // A bare "yes" names none of the choice's options, so nothing resolves: the question stays open.
        assertTrue(pending.resolve(said(OWNER, "yes"), 2_000).isEmpty());
        assertEquals(1, pending.open(OWNER, PUBLIC).size(), "the choice stays open for a real answer");
    }

    @Test
    void anApprovalIsTiedToItsIntentAndAnUnrelatedYesCannotApproveIt() {
        PendingClarifications pending = new PendingClarifications();
        pending.remember(
                OWNER,
                PUBLIC,
                PendingClarifications.Kind.APPROVAL,
                "Shall I start plan #7 (house)?",
                "plan:7",
                List.of(new PendingClarifications.Slot("approval", List.of("yes", "no"))),
                1_000);

        var resolution = pending.resolve(said(OWNER, "yes"), 2_000).orElseThrow();
        assertFalse(resolution.ambiguous());
        assertEquals("plan:7", resolution.intentId(), "the approval belongs to the plan it named");

        // Superseding it by id is the explicit way it is withdrawn.
        pending.remember(
                OWNER,
                PUBLIC,
                PendingClarifications.Kind.APPROVAL,
                "Shall I start plan #8 (repair)?",
                "plan:8",
                List.of(new PendingClarifications.Slot("approval", List.of("yes", "no"))),
                3_000);
        assertTrue(pending.supersede(OWNER, "plan:8"));
        assertTrue(pending.open(OWNER, PUBLIC).isEmpty());
    }

    @Test
    void anUnrelatedReplyDoesNotClearATypedQuestion() {
        PendingClarifications pending = new PendingClarifications();
        pending.remember(
                OWNER,
                PUBLIC,
                PendingClarifications.Kind.CHOICE,
                "Oak or birch?",
                "design-1",
                List.of(new PendingClarifications.Slot("wood", List.of("oak", "birch"))),
                1_000);

        // The companion's own follow-up clears only untyped questions; a typed decision still owed survives.
        pending.clear(OWNER, PUBLIC);

        assertEquals(1, pending.open(OWNER, PUBLIC).size(), "the open choice stays for the owner to answer");
    }
}
