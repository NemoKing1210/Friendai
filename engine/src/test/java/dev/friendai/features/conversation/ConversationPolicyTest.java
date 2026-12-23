package dev.friendai.features.conversation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import dev.friendai.features.conversation.CompanionPicker.Candidate;
import dev.friendai.features.conversation.ConversationFocus.Check;
import dev.friendai.features.conversation.ConversationFocus.Status;
import dev.friendai.features.conversation.ConversationPolicy.Decision;
import dev.friendai.features.conversation.ConversationPolicy.Route;
import dev.friendai.foundation.companion.CompanionId;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ConversationPolicyTest {
    private static final UUID S = UUID.fromString("00000000-0000-0000-0000-0000000000f0");
    private static final UUID X = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final CompanionId A = CompanionId.create();
    private static final CompanionId B = CompanionId.create();
    private static final CompanionId F = CompanionId.create();
    private static final Candidate CA = new Candidate(A, S, "Ada", true, 4, true);
    private static final Candidate CB = new Candidate(B, S, "Beck", true, 2, true);
    private static final Candidate CF = new Candidate(F, X, "Zoe", true, 3, true);

    private static Decision decide(
            String name,
            boolean crew,
            boolean clarify,
            Check focus,
            boolean shortReply,
            List<CompanionId> holders,
            CompanionId watched) {
        return ConversationPolicy.decide(
                S, List.of(CA, CB, CF), 16, true, name, crew, clarify, focus, shortReply, false, holders, watched);
    }

    @Test
    void anExplicitNameBeatsAValidFocusAndTheCrosshair() {
        Decision d = decide("beck", false, false, new Check(Status.VALID, false, List.of(A)), false, List.of(), A);
        assertEquals(Route.EXPLICIT_INDIVIDUAL, d.route());
        assertEquals(List.of(B), d.targets());
    }

    @Test
    void aCrewAddressBeatsAValidFocus() {
        Decision d = decide("", true, false, new Check(Status.VALID, false, List.of(A)), false, List.of(), A);
        assertEquals(Route.CREW, d.route());
        assertEquals(List.of(B, A), d.targets(), "own crew only, nearest first");
    }

    @Test
    void aFreshLineAimedAtAnotherCompanionSwitchesTheFocus() {
        Decision d = decide("", false, false, new Check(Status.VALID, false, List.of(A)), false, List.of(), B);
        assertEquals(Route.WATCHED, d.route());
        assertEquals(List.of(B), d.targets());
    }

    @Test
    void aCrewFocusContinuesAsCrew() {
        Decision d = decide("", false, false, new Check(Status.VALID, true, List.of(A, B)), false, List.of(), A);
        assertEquals(Route.FOCUS_CREW, d.route());
        assertEquals(List.of(A, B), d.targets());
    }

    @Test
    void aConfirmationDoesNotSwitchCompanions() {
        Decision intact = ConversationPolicy.decide(
                S,
                List.of(CA, CB),
                16,
                true,
                "",
                false,
                false,
                new Check(Status.VALID, false, List.of(A)),
                true,
                true,
                List.of(),
                B);
        assertEquals(List.of(A), intact.targets());
        for (Status status : List.of(Status.RECIPIENT_GONE, Status.DIMENSION_CHANGED)) {
            Decision d = ConversationPolicy.decide(
                    S,
                    List.of(CB),
                    16,
                    true,
                    "",
                    false,
                    false,
                    new Check(status, false, List.of()),
                    true,
                    true,
                    List.of(),
                    B);
            assertEquals(Route.CLARIFY_FOCUS, d.route(), status.name());
            assertFalse(d.found());
        }
    }

    @Test
    void aFreshLineCanOpenAnotherConversationAfterLeavingEarshot() {
        Check lost = new Check(Status.RECIPIENT_GONE, false, List.of());
        assertEquals(
                List.of(B),
                decide("", false, false, lost, true, List.of(), null).targets());
        assertEquals(
                List.of(A), decide("", false, false, lost, true, List.of(), A).targets());
    }

    @Test
    void anExpiredFocusOpensTheConversationByCrosshairOrNearest() {
        Decision watched = decide("", false, false, new Check(Status.EXPIRED, false, List.of()), false, List.of(), A);
        assertEquals(Route.WATCHED, watched.route());
        assertEquals(List.of(A), watched.targets());
        Decision nearest = decide("", false, false, new Check(Status.NONE, false, List.of()), false, List.of(), null);
        assertEquals(Route.NEAREST, nearest.route());
        assertEquals(List.of(B), nearest.targets());
    }

    @Test
    void aShortReplyReturnsToTheOneCompanionThatAsked() {
        Decision d = decide("", false, false, new Check(Status.EXPIRED, false, List.of()), true, List.of(A), B);
        assertEquals(Route.PENDING_QUESTION, d.route());
        assertEquals(List.of(A), d.targets(), "the pending question stays tied to Ada, not the looked-at Beck");
    }

    @Test
    void aMissingOrMultipleQuestionHolderAsks() {
        Decision gone = decide(
                "", false, false, new Check(Status.NONE, false, List.of()), true, List.of(CompanionId.create()), null);
        assertEquals(Route.CLARIFY_FOCUS, gone.route());
        Decision multiple =
                decide("", false, false, new Check(Status.NONE, false, List.of()), true, List.of(A, B), null);
        assertEquals(Route.CLARIFY_FOCUS, multiple.route());
    }

    @Test
    void aLongNewOrderDoesNotAnswerAnEarlierQuestion() {
        Decision d = decide("", false, false, new Check(Status.NONE, false, List.of()), false, List.of(A), B);
        assertEquals(Route.WATCHED, d.route(), "the new line opens a conversation instead of answering Ada");
        assertEquals(List.of(B), d.targets());
    }

    @Test
    void anAmbiguousGroupAddressAsksBeforeAnyAction() {
        Decision d = decide("", false, true, new Check(Status.VALID, false, List.of(A)), false, List.of(), A);
        assertEquals(Route.CLARIFY_GROUP, d.route());
        assertFalse(d.found());
    }
}
