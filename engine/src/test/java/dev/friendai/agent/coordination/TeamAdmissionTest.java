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
}
