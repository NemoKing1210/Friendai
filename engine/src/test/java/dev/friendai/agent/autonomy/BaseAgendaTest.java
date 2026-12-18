package dev.friendai.agent.autonomy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class BaseAgendaTest {
    @Test
    void anEmptySiteNamesShelterThenBedsAndFoodWithoutRepeatingCompletedWork() {
        var plan = BaseAgenda.plan(new BaseAgenda.Facilities(false, 0, 2, 0, 0, 0, 0), 2);
        assertFalse(plan.complete());
        assertEquals(BaseAgenda.Milestone.SHELTER, BaseAgenda.next(plan).milestone());
        assertTrue(plan.remaining().stream().anyMatch(step -> step.milestone() == BaseAgenda.Milestone.BEDS));
        assertTrue(plan.remaining().stream().anyMatch(step -> step.milestone() == BaseAgenda.Milestone.FOOD));

        var finished = BaseAgenda.plan(new BaseAgenda.Facilities(true, 2, 2, 6, 2, 8, 2), 2);
        assertTrue(finished.complete());
        assertNull(BaseAgenda.next(finished));
    }
}
