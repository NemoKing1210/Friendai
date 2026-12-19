package dev.friendai.features.animals;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class HorseBondTest {
    @Test
    void adoptsOneStableBondAndReportsLocation() {
        UUID owner = UUID.randomUUID();
        UUID horse = UUID.randomUUID();
        var bond = new HorseBond.Bond(horse, owner, "minecraft:overworld", 3, 64, 5, true, 10L);
        List<HorseBond.Bond> bonds = HorseBond.adopt(List.of(), bond);
        bonds = HorseBond.adopt(bonds, bond.withPosition("minecraft:overworld", 9, 65, 7, true, 20L));
        assertEquals(1, bonds.size());
        assertEquals(horse, HorseBond.bond(bonds).orElseThrow().entityUuid());
        assertEquals(9, HorseBond.bond(bonds).orElseThrow().x());
        assertEquals(
                "horse at 9 65 7 in minecraft:overworld (saddled)",
                HorseBond.location(HorseBond.bond(bonds).orElseThrow()).orElseThrow());
    }

    @Test
    void saddleAccountingConsumesOnlyWhenNeeded() {
        var ridden = HorseBond.useSaddle(List.of("minecraft:apple", "minecraft:saddle"), false);
        assertTrue(ridden.equipped());
        assertEquals(List.of("minecraft:apple"), ridden.remaining());
        var already = HorseBond.useSaddle(List.of("minecraft:saddle"), true);
        assertTrue(already.equipped());
        assertEquals(List.of("minecraft:saddle"), already.remaining());
        var none = HorseBond.useSaddle(List.of("minecraft:apple"), false);
        assertFalse(none.equipped());
        assertEquals(1, none.remaining().size());
    }

    @Test
    void rideJumpAndFallbackDecisions() {
        var ok = new HorseBond.RideFacts(true, true, true, false, false, false, 0, true, true, false);
        assertEquals(HorseBond.MountDecision.RIDE, HorseBond.decide(ok));
        var jump = new HorseBond.RideFacts(true, true, true, false, false, false, 1, true, true, false);
        assertEquals(HorseBond.MountDecision.JUMP, HorseBond.decide(jump));
        var tall = new HorseBond.RideFacts(true, true, true, false, false, false, 2, true, true, false);
        assertEquals(HorseBond.MountDecision.DISMOUNT_AND_WALK, HorseBond.decide(tall));
        var water = new HorseBond.RideFacts(true, true, true, true, false, false, 0, true, true, false);
        assertEquals(HorseBond.MountDecision.DISMOUNT_AND_WALK, HorseBond.decide(water));
        var damage = new HorseBond.RideFacts(true, true, true, false, true, false, 0, true, true, false);
        assertEquals(HorseBond.MountDecision.DISMOUNT_AND_WALK, HorseBond.decide(damage));
        var far = new HorseBond.RideFacts(true, true, true, false, false, true, 0, true, true, false);
        assertEquals(HorseBond.MountDecision.DISMOUNT_AND_WALK, HorseBond.decide(far));
        var stopped = new HorseBond.RideFacts(true, true, true, false, false, false, 0, true, true, true);
        assertEquals(HorseBond.MountDecision.DISMOUNT_AND_WALK, HorseBond.decide(stopped));
        var noSaddle = new HorseBond.RideFacts(true, false, true, false, false, false, 0, true, true, false);
        assertEquals(HorseBond.MountDecision.REFUSE, HorseBond.decide(noSaddle));
        var noHeadroom = new HorseBond.RideFacts(true, true, true, false, false, false, 1, false, true, false);
        assertEquals(HorseBond.MountDecision.REFUSE, HorseBond.decide(noHeadroom));
    }
}
