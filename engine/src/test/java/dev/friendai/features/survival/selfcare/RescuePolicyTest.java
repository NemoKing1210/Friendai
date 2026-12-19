package dev.friendai.features.survival.selfcare;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class RescuePolicyTest {
    private static RescuePolicy.Facts facts(
            boolean lava, boolean underwater, int air, int feetY, boolean pit, boolean column, boolean busy) {
        return new RescuePolicy.Facts(lava, underwater, air, feetY, true, feetY, busy, pit, column, busy, 0, 0);
    }

    @Test
    void choosesNearestSafeLavaBankDirection() {
        RescuePolicy.World world = new RescuePolicy.World() {
            @Override
            public boolean safeBank(int dx, int dz) {
                return dx == 0 && dz == -2 || dx == 2 && dz == 0;
            }

            @Override
            public boolean openAirAbove(int steps) {
                return true;
            }

            @Override
            public boolean naturalCell(int dx, int dy, int dz) {
                return true;
            }

            @Override
            public boolean protectedCell(int dx, int dy, int dz) {
                return false;
            }
        };
        var plan = RescuePolicy.decide(facts(true, false, 200, 10, false, false, false), world);
        assertEquals(RescuePolicy.Action.MOVE_TO_LAVA_BANK, plan.action());
        assertEquals(0, plan.dx());
        assertEquals(-1, plan.dz());
        assertEquals(RescuePolicy.DEFAULT_COOLDOWN_TICKS, plan.cooldownTicks());
        assertEquals(
                RescuePolicy.Action.NONE,
                RescuePolicy.decide(facts(true, false, 200, 10, false, false, true), world)
                        .action());
        assertEquals(
                RescuePolicy.Action.NONE,
                RescuePolicy.decide(facts(false, false, 200, 10, false, false, false), new RescuePolicy.World() {
                            @Override
                            public boolean safeBank(int dx, int dz) {
                                return true;
                            }

                            @Override
                            public boolean openAirAbove(int steps) {
                                return true;
                            }

                            @Override
                            public boolean naturalCell(int dx, int dy, int dz) {
                                return true;
                            }

                            @Override
                            public boolean protectedCell(int dx, int dy, int dz) {
                                return false;
                            }
                        })
                        .action());
    }

    @Test
    void surfacesWaterOrDigsAnAirPocketAndRefusesProtectedCells() {
        RescuePolicy.World open = new RescuePolicy.World() {
            @Override
            public boolean safeBank(int dx, int dz) {
                return true;
            }

            @Override
            public boolean openAirAbove(int steps) {
                return true;
            }

            @Override
            public boolean naturalCell(int dx, int dy, int dz) {
                return true;
            }

            @Override
            public boolean protectedCell(int dx, int dy, int dz) {
                return false;
            }
        };
        assertEquals(
                RescuePolicy.Action.SURFACE_WATER,
                RescuePolicy.decide(facts(false, true, 5, 20, false, false, false), open)
                        .action());
        RescuePolicy.World ceiling = new RescuePolicy.World() {
            @Override
            public boolean safeBank(int dx, int dz) {
                return false;
            }

            @Override
            public boolean openAirAbove(int steps) {
                return false;
            }

            @Override
            public boolean naturalCell(int dx, int dy, int dz) {
                return true;
            }

            @Override
            public boolean protectedCell(int dx, int dy, int dz) {
                return dy == 1;
            }
        };
        assertEquals(
                RescuePolicy.Action.DIG_AIR_POCKET,
                RescuePolicy.decide(facts(false, true, 5, 20, false, false, false), ceiling)
                        .action());
        RescuePolicy.World refused = new RescuePolicy.World() {
            @Override
            public boolean safeBank(int dx, int dz) {
                return false;
            }

            @Override
            public boolean openAirAbove(int steps) {
                return false;
            }

            @Override
            public boolean naturalCell(int dx, int dy, int dz) {
                return true;
            }

            @Override
            public boolean protectedCell(int dx, int dy, int dz) {
                return true;
            }
        };
        assertEquals(
                RescuePolicy.Action.NONE,
                RescuePolicy.decide(facts(false, true, 5, 20, false, false, false), refused)
                        .action());
    }

    @Test
    void climbsPitRefusesProtectedBlocksAndDescendsColumn() {
        RescuePolicy.World natural = new RescuePolicy.World() {
            @Override
            public boolean safeBank(int dx, int dz) {
                return true;
            }

            @Override
            public boolean openAirAbove(int steps) {
                return true;
            }

            @Override
            public boolean naturalCell(int dx, int dy, int dz) {
                return true;
            }

            @Override
            public boolean protectedCell(int dx, int dy, int dz) {
                return false;
            }
        };
        var pit = new RescuePolicy.Facts(false, false, 200, 20, true, 25, false, true, false, false, 0, 0);
        assertEquals(
                RescuePolicy.Action.CLIMB_OUT_OF_PIT,
                RescuePolicy.decide(pit, natural).action());
        var column = new RescuePolicy.Facts(false, false, 200, 20, true, 20, false, false, true, false, 0, 0);
        assertEquals(
                RescuePolicy.Action.DESCEND_COLUMN,
                RescuePolicy.decide(column, natural).action());
        var cooled = new RescuePolicy.Facts(false, false, 200, 20, true, 20, false, true, false, false, 1, 0);
        assertEquals(
                RescuePolicy.Action.NONE, RescuePolicy.decide(cooled, natural).action());
        var stalled = new RescuePolicy.Facts(
                false, false, 200, 20, true, 20, false, true, false, false, 0, RescuePolicy.MAX_STALL_TICKS + 1);
        assertEquals(
                RescuePolicy.Action.NONE, RescuePolicy.decide(stalled, natural).action());
        assertTrue(RescuePolicy.active(RescuePolicy.Plan.NONE).isEmpty());
    }
}
