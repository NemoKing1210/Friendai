package dev.friendai.server.agent.coordination;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.friendai.agent.coordination.TeamAdmission;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The server's team admission is the shared, per-tick, per-owner allowance every team order asks. */
final class TeamDispatchTest {
    @Test
    void oneTickIsSharedAcrossOwnersAndWaitsAreKept() {
        UUID a = new UUID(0L, 1);
        UUID b = new UUID(0L, 2);
        TeamDispatch dispatch = new TeamDispatch();

        assertEquals(4, dispatch.admit(a, 4, 7), "the first owner uses this tick's allowance");
        assertEquals(0, dispatch.admit(b, 1, 7), "another owner is turned away, not dropped");
        assertEquals(java.util.List.of(1), dispatch.waitingCounts(), "the waiting owner keeps its place");
        assertEquals(1, dispatch.admit(b, 1, 8), "the next tick serves the waiting owner first");
        assertEquals(TeamAdmission.MAX_PER_TICK, 4, "the stated bound is one shared allowance");
    }

    @Test
    void aResetForgetsWaitingWork() {
        UUID a = new UUID(0L, 1);
        TeamDispatch dispatch = new TeamDispatch();
        dispatch.admit(a, 10, 1);
        dispatch.reset();
        assertEquals(4, dispatch.admit(a, 4, 1), "a reset starts a fresh tick");
    }
}
