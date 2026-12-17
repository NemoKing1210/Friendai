package dev.friendai.agent.coordination;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The shared state of one physical handoff: the commit happens once, a stop before it leaves both bags untouched, and
 * a later attempt can never replace the drops the world already holds.
 */
class HandoffRunTest {
    private static final UUID FROM = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID TO = UUID.fromString("00000000-0000-0000-0000-00000000000b");
    private static final UUID SOURCE = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
    private static final UUID TARGET = UUID.fromString("00000000-0000-0000-0000-0000000000c2");

    private static HandoffRun run() {
        return new HandoffRun(
                new HandoffRequest(FROM, TO, "minecraft:oak_log", 6, "minecraft:overworld", 1, 2, 3, 100),
                SOURCE,
                TARGET);
    }

    @Test
    void anAuthorizedTeammateHandoffTracksBothBodiesWithoutCreatingAnOffer() {
        var run = HandoffRun.forTeammates(FROM, "minecraft:oak_log", 6, SOURCE, TARGET);
        var drop = UUID.randomUUID();

        assertTrue(run.betweenTeammates());
        assertEquals(FROM, run.fromOwner());
        assertEquals(FROM, run.toOwner());
        assertEquals(SOURCE, run.sourceId());
        assertEquals(TARGET, run.targetId());
        assertTrue(run.commitThrow(List.of(drop), 6, 0, 0, 0));
        assertEquals(List.of(drop), run.drops());
        assertEquals(6, run.thrownCount());
    }

    @Test
    void aPendingRunRecordsNothingUntilTheThrow() {
        HandoffRun run = run();
        assertTrue(run.pending());
        assertTrue(run.drops().isEmpty());
        assertEquals(0, run.thrownCount());
    }

    @Test
    void theFirstCommitWinsAndALaterOneCannotReplaceIt() {
        HandoffRun run = run();
        UUID first = UUID.randomUUID();
        assertTrue(run.commitThrow(List.of(first), 6, 10.5, 64, -3.5));

        assertTrue(run.thrown());
        assertEquals(List.of(first), run.drops());
        assertEquals(6, run.thrownCount());
        assertEquals(10.5, run.originX());
        assertEquals(64, run.originY());
        assertEquals(-3.5, run.originZ());

        UUID second = UUID.randomUUID();
        assertFalse(run.commitThrow(List.of(second), 6, 0, 0, 0), "a committed throw cannot be replaced");
        assertEquals(List.of(first), run.drops());
        assertEquals(10.5, run.originX());
    }

    @Test
    void aThrowOfMoreThanOfferedIsCappedAtTheOffer() {
        HandoffRun run = run();
        assertTrue(run.commitThrow(List.of(UUID.randomUUID()), 64, 0, 0, 0));
        assertEquals(6, run.thrownCount());
    }

    @Test
    void aStopBeforeTheThrowAbandonsItAndNothingCanBeThrownAfter() {
        HandoffRun run = run();
        run.abandon("the handoff was stopped before the throw");

        assertTrue(run.abandoned());
        assertEquals("the handoff was stopped before the throw", run.reason());
        assertFalse(run.commitThrow(List.of(UUID.randomUUID()), 6, 0, 0, 0));
        assertTrue(run.drops().isEmpty());
    }

    @Test
    void aStopAfterTheThrowChangesNothing() {
        HandoffRun run = run();
        UUID drop = UUID.randomUUID();
        run.commitThrow(List.of(drop), 6, 1, 2, 3);

        run.abandon("the handoff was stopped before the throw");

        assertTrue(run.thrown());
        assertFalse(run.abandoned());
        assertEquals(List.of(drop), run.drops());
        assertTrue(run.reason().isEmpty());
    }

    @Test
    void anEmptyCommitIsRefused() {
        HandoffRun run = run();
        assertFalse(run.commitThrow(List.of(), 6, 0, 0, 0));
        assertFalse(run.commitThrow(List.of(UUID.randomUUID()), 0, 0, 0, 0));
        assertTrue(run.pending());
    }

    @Test
    void aReasonIsOneBoundedLine() {
        HandoffRun run = run();
        run.abandon("  the world\trefused\n\n the drop  ");
        assertEquals("the world refused the drop", run.reason());

        HandoffRun longRun = run();
        longRun.abandon("x".repeat(400));
        assertEquals(160, longRun.reason().length());
    }
}
