package dev.friendai.execution.queue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class ErrandTripPolicyTest {
    private static ErrandTripPolicy.Errand errand(
            long id,
            ErrandTripPolicy.Kind kind,
            double x,
            double z,
            int priority,
            long order,
            long deadline,
            boolean eligible) {
        return new ErrandTripPolicy.Errand(id, kind, x, 2, z, priority, order, deadline, eligible);
    }

    @Test
    void nearbyPickupAndDropOffOrderSavesWalkingAndKeepsSeparateJobs() {
        var pickup = errand(1, ErrandTripPolicy.Kind.PICKUP, 8, 8, 1, 2, 0, true);
        var drop = errand(2, ErrandTripPolicy.Kind.DROP_OFF, 12, 8, 1, 1, 0, true);
        var trip = ErrandTripPolicy.plan(4, 2, 8, List.of(drop, pickup), 100).orElseThrow();
        assertEquals(List.of(1L, 2L), trip.jobIds(), "the pickup on the way comes before the drop-off");
        assertTrue(trip.savingBlocks() >= 1.0, "the combined route saves walking: " + trip);
    }

    @Test
    void farApartOrIneligibleErrandsStayIndependent() {
        var near = errand(1, ErrandTripPolicy.Kind.PICKUP, 4, 8, 1, 1, 0, true);
        var far = errand(2, ErrandTripPolicy.Kind.DROP_OFF, 60, 8, 1, 2, 0, true);
        assertFalse(ErrandTripPolicy.plan(4, 2, 8, List.of(near, far), 100).isPresent());
        var full = errand(3, ErrandTripPolicy.Kind.DROP_OFF, 12, 8, 1, 1, 0, false);
        assertFalse(ErrandTripPolicy.plan(4, 2, 8, List.of(near, full), 100).isPresent());
        assertFalse(ErrandTripPolicy.plan(4, 2, 8, List.of(near), 100).isPresent());
    }

    @Test
    void deadlinesAndHigherPriorityBreakOrRestrictGrouping() {
        var pickup = errand(1, ErrandTripPolicy.Kind.PICKUP, 8, 8, 1, 2, 0, true);
        var urgentDrop = errand(2, ErrandTripPolicy.Kind.DROP_OFF, 12, 8, 3, 1, 0, true);
        assertFalse(
                ErrandTripPolicy.plan(4, 2, 8, List.of(pickup, urgentDrop), 100).isPresent(),
                "a higher priority order is not combined with lower priority errands");

        var tightDrop = errand(3, ErrandTripPolicy.Kind.DROP_OFF, 12, 8, 1, 1, 101, true);
        assertFalse(
                ErrandTripPolicy.plan(4, 2, 8, List.of(pickup, tightDrop), 100).isPresent(),
                "a deadline the combined route cannot meet breaks the trip");
    }
}
