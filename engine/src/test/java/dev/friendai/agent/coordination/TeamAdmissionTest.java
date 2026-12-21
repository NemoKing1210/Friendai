package dev.friendai.agent.coordination;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** One tick's team admission is shared and takes owners in rotation. */
final class TeamAdmissionTest {
    private static final UUID A = new UUID(0L, 1);
    private static final UUID B = new UUID(0L, 2);
    private static final UUID C = new UUID(0L, 3);

    @Test
    void oneBusyOwnerCannotTakeAnotherOwnersShareOfATick() {
        TeamAdmission admission = new TeamAdmission();
        assertEquals(4, admission.admit(A, 5, 100), "the first owner fills this tick");
        assertEquals(0, admission.admit(B, 2, 100), "a second owner gets nothing once the allowance is spent");
        assertEquals(List.of(1, 2), admission.waitingCounts(), "A keeps one and B keeps both");

        assertEquals(1, admission.admit(A, 1, 101), "the waiting owner goes first on the next tick");
        assertEquals(2, admission.admit(B, 2, 101), "then the owner behind it, up to what the tick has left");
        assertEquals(1, admission.admit(C, 2, 101), "one admission fits before the tick is full");
        assertEquals(0, admission.admit(C, 1, 101), "the tick is full again");
        assertEquals(List.of(1), admission.waitingCounts(), "one of C's admissions still waits");

        assertEquals(1, admission.admit(C, 1, 102), "the waiting owner is served on the next tick");
    }

    @Test
    void aRequestedBatchIsSplitAndItsRemainderKeepsItsPlace() {
        TeamAdmission admission = new TeamAdmission();
        assertEquals(4, admission.admit(A, 10, 5), "the whole per-tick allowance may start");
        assertEquals(List.of(6), admission.waitingCounts(), "the rest waits instead of being dropped");
        assertEquals(4, admission.admit(A, 6, 6));
        assertEquals(2, admission.admit(A, 2, 7));
        assertEquals(List.of(), admission.waitingCounts());

        assertEquals(0, admission.admit(null, 3, 8), "a null owner admits nothing");
        assertEquals(0, admission.admit(B, 0, 8), "an empty batch admits nothing");
    }

    /**
     * An owner that is already in line must not overtake the request queued before it. The caller re-asks every
     * tick, so without this an owner behind the head would take the next tick's budget before the head is served.
     */
    @Test
    void anOwnerAlreadyWaitingCannotOvertakeTheHeadOfTheLine() {
        TeamAdmission admission = new TeamAdmission();
        assertEquals(4, admission.admit(A, 4, 1), "A spends this tick");
        assertEquals(0, admission.admit(B, 1, 1), "B is turned away first and heads the line");
        assertEquals(0, admission.admit(C, 4, 1), "C joins behind B");
        assertEquals(0, admission.admit(C, 4, 2), "C's repeat does not overtake B when the tick turns over");
        assertEquals(1, admission.admit(B, 1, 2), "the head is served first");
        assertEquals(3, admission.admit(C, 4, 2), "then C gets what the tick has left");
        assertEquals(List.of(1), admission.waitingCounts(), "C's remainder still waits");
    }

    @Test
    void aCancelledHeadReleasesTheLineForTheNextOwner() {
        TeamAdmission admission = new TeamAdmission();
        assertEquals(4, admission.admit(A, 4, 1), "A spends this tick");
        assertEquals(0, admission.admit(B, 2, 1), "B heads the line");
        assertEquals(0, admission.admit(C, 1, 1), "C waits behind B");
        admission.cancel(B);
        assertEquals(List.of(1), admission.waitingCounts(), "only C still waits");
        assertEquals(1, admission.admit(C, 1, 2), "the next owner is admitted once the stale head is gone");
        admission.cancel(B);
        assertEquals(List.of(), admission.waitingCounts(), "cancelling an absent owner is harmless");
    }

    /** The head keeps an accurate remainder when a partial grant happens, so the next tick serves only what is left. */
    @Test
    void aPartiallyServedHeadKeepsOnlyItsRemainder() {
        TeamAdmission admission = new TeamAdmission();
        assertEquals(4, admission.admit(A, 10, 1), "the full allowance starts");
        assertEquals(List.of(6), admission.waitingCounts());
        assertEquals(4, admission.admit(A, 6, 2), "the head is served again");
        assertEquals(List.of(2), admission.waitingCounts(), "only the remainder stays queued");
        assertEquals(2, admission.admit(A, 2, 3));
        assertEquals(List.of(), admission.waitingCounts());
    }
}
