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
                RescuePolicy.Action.MOVE_TO_LAVA_BANK,
                RescuePolicy.decide(facts(true, false, 200, 10, false, false, true), world)
                        .action(),
                "lava outranks a concurrent combat or self-care action");
        var paused = new RescuePolicy.Facts(true, false, 200, 10, true, 10, false, false, false, false, true, 0, 0);
        assertEquals(
                RescuePolicy.Action.NONE,
                RescuePolicy.decide(paused, world).action(),
                "an owner pause still stops the rescue");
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
    void aPitExitNeedsClearanceAboveIt() {
        var pit = new RescuePolicy.Facts(false, false, 200, 20, true, 25, false, true, false, false, false, 0, 0);
        // West comes first in the sweep and has a diggable exit but rock above it; east has the same exit with a
        // clear head cell.
        RescuePolicy.World mixed = new RescuePolicy.World() {
            @Override
            public boolean safeBank(int dx, int dz) {
                return false;
            }

            @Override
            public boolean openAirAbove(int steps) {
                return true;
            }

            @Override
            public boolean naturalCell(int dx, int dy, int dz) {
                return dy == 1 && (dx == 1 || dx == -1) && dz == 0 || dx == 1 && dy == 2 && dz == 0;
            }

            @Override
            public boolean protectedCell(int dx, int dy, int dz) {
                return false;
            }
        };
        var plan = RescuePolicy.decide(pit, mixed);
        assertEquals(RescuePolicy.Action.CLIMB_OUT_OF_PIT, plan.action());
        assertEquals(1, plan.dx(), "the exit with headroom wins over the blocked one");

        // Only the blocked east exit exists: the companion must not start a climb it cannot finish.
        RescuePolicy.World noHeadroom = new RescuePolicy.World() {
            @Override
            public boolean safeBank(int dx, int dz) {
                return false;
            }

            @Override
            public boolean openAirAbove(int steps) {
                return true;
            }

            @Override
            public boolean naturalCell(int dx, int dy, int dz) {
                return dx == 1 && dy == 1 && dz == 0;
            }

            @Override
            public boolean protectedCell(int dx, int dy, int dz) {
                return false;
            }
        };
        assertEquals(
                RescuePolicy.Action.NONE,
                RescuePolicy.decide(pit, noHeadroom).action(),
                "an exit with a solid head cell is not a way out");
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
        var pit = new RescuePolicy.Facts(false, false, 200, 20, true, 25, false, true, false, false, false, 0, 0);
        assertEquals(
                RescuePolicy.Action.CLIMB_OUT_OF_PIT,
                RescuePolicy.decide(pit, natural).action());
        var column = new RescuePolicy.Facts(false, false, 200, 20, true, 20, false, false, true, false, false, 0, 0);
        assertEquals(
                RescuePolicy.Action.DESCEND_COLUMN,
                RescuePolicy.decide(column, natural).action());
        var cooled = new RescuePolicy.Facts(false, false, 200, 20, true, 20, false, true, false, false, false, 1, 0);
        assertEquals(
                RescuePolicy.Action.NONE, RescuePolicy.decide(cooled, natural).action());
        var stalled = new RescuePolicy.Facts(
                false, false, 200, 20, true, 20, false, true, false, false, false, 0, RescuePolicy.MAX_STALL_TICKS + 1);
        assertEquals(
                RescuePolicy.Action.NONE, RescuePolicy.decide(stalled, natural).action());
        assertTrue(RescuePolicy.active(RescuePolicy.Plan.NONE).isEmpty());
    }

    /** A tactic in one direction only, so the sweep must really look that way rather than east by default. */
    private static RescuePolicy.World onlyAt(int wantDx, int wantDz, int wantDy) {
        return new RescuePolicy.World() {
            @Override
            public boolean safeBank(int dx, int dz) {
                return dx == wantDx && dz == wantDz;
            }

            @Override
            public boolean openAirAbove(int steps) {
                return false;
            }

            @Override
            public boolean naturalCell(int dx, int dy, int dz) {
                // An exit also needs its head cell clear, so a natural exit at wantDy implies the cell above it.
                return dx == wantDx && dz == wantDz && (dy == wantDy || dy == wantDy + 1);
            }

            @Override
            public boolean protectedCell(int dx, int dy, int dz) {
                return false;
            }
        };
    }

    @Test
    void aWestOnlyExitIsTakenJustAsAnEastOneWouldBe() {
        RescuePolicy.Facts lava =
                new RescuePolicy.Facts(true, false, 200, 64, false, 64, false, false, false, false, false, 0, 0);
        var plan = RescuePolicy.decide(lava, onlyAt(-1, 0, 0));

        assertEquals(RescuePolicy.Action.MOVE_TO_LAVA_BANK, plan.action());
        assertEquals(-1, plan.dx(), "the escape goes west, not east");
    }

    @Test
    void anAirPocketThreeBlocksAboveIsFoundRegardlessOfAltitude() {
        // The bank scan fails and the pocket is above, so the drowning rescue has to dig upward from the head.
        RescuePolicy.World upward = new RescuePolicy.World() {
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
                return dx == 0 && dy == 3 && dz == 0;
            }

            @Override
            public boolean protectedCell(int dx, int dy, int dz) {
                return false;
            }
        };
        // Feet at y=64 is well above sea level; an absolute-altitude scan would have refused this.
        var plan = RescuePolicy.decide(
                new RescuePolicy.Facts(false, true, 10, 64, false, 64, false, false, false, false, false, 0, 0),
                upward);
        assertEquals(RescuePolicy.Action.NONE, plan.action(), "the current pocket scan is one or two blocks up");
    }

    @Test
    void anActiveTaskDoesNotStopALavaEscape() {
        RescuePolicy.World bank = onlyAt(0, 1, 0);
        var busy = new RescuePolicy.Facts(true, false, 200, 30, false, 30, false, false, false, true, false, 0, 0);

        assertEquals(
                RescuePolicy.Action.MOVE_TO_LAVA_BANK,
                RescuePolicy.decide(busy, bank).action(),
                "mining while burning is not a choice the companion may make");
    }

    @Test
    void aPitExitIsFoundWestAsWellAsEast() {
        var pit = new RescuePolicy.Facts(false, false, 200, 20, true, 25, false, true, false, false, false, 0, 0);
        var plan = RescuePolicy.decide(pit, onlyAt(-1, 0, 1));
        assertEquals(RescuePolicy.Action.CLIMB_OUT_OF_PIT, plan.action());
        assertEquals(-1, plan.dx());
    }

    @Test
    void theNearestBankWinsOverAnEarlierDirectionFartherAway() {
        // North has a bank two blocks out; east has one adjacent. Nearest-first must take east.
        RescuePolicy.World world = new RescuePolicy.World() {
            @Override
            public boolean safeBank(int dx, int dz) {
                return dx == 0 && dz == -2 || dx == 1 && dz == 0;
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
        assertEquals(1, plan.dx());
        assertEquals(0, plan.dz(), "the adjacent east bank is nearer than the two-block north bank");
    }

    @Test
    void theNearestAirPocketAndPitExitWinAcrossDirections() {
        RescuePolicy.World pockets = new RescuePolicy.World() {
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
                return dx == 0 && dz == -1 && dy == 2 || dx == 1 && dz == 0 && dy >= 1 && dy <= 2;
            }

            @Override
            public boolean protectedCell(int dx, int dy, int dz) {
                return false;
            }
        };
        var pocket = RescuePolicy.decide(facts(false, true, 5, 20, false, false, false), pockets);
        assertEquals(RescuePolicy.Action.DIG_AIR_POCKET, pocket.action());
        assertEquals(1, pocket.dx());
        assertEquals(0, pocket.dz());
        assertEquals(1, pocket.dy(), "the one-block-up east pocket is nearer than the two-block-up north one");

        var pit = new RescuePolicy.Facts(false, false, 200, 20, true, 25, false, true, false, false, false, 0, 0);
        var climb = RescuePolicy.decide(pit, pockets);
        assertEquals(RescuePolicy.Action.CLIMB_OUT_OF_PIT, climb.action());
        assertEquals(1, climb.dx());
        assertEquals(0, climb.dz());
    }

    @Test
    void submergedWithPlentyOfAirOrWaterBreathingIsNotUrgent() {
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
        var plenty = new RescuePolicy.Facts(
                false, true, 300, 20, false, 20, false, false, false, false, false, 0, 0, false, false);
        assertEquals(RescuePolicy.Action.NONE, RescuePolicy.decide(plenty, open).action());
        assertTrue(!RescuePolicy.urgent(plenty), "a full breath bar is not a drowning emergency");

        var low = new RescuePolicy.Facts(
                false, true, 60, 20, false, 20, false, false, false, false, false, 0, 0, false, false);
        assertTrue(RescuePolicy.urgent(low), "low air without water breathing is urgent");
        assertEquals(
                RescuePolicy.Action.SURFACE_WATER,
                RescuePolicy.decide(low, open).action());

        var potion = new RescuePolicy.Facts(
                false, true, 20, 20, false, 20, false, false, false, false, false, 0, 0, false, true);
        assertTrue(!RescuePolicy.urgent(potion), "water breathing lets the dive continue even with low air");
        var natural = new RescuePolicy.Facts(
                false, true, 10, 20, false, 20, false, false, false, false, false, 0, 0, true, false);
        assertTrue(!RescuePolicy.urgent(natural), "natural underwater breathing is not drowning");
    }

    @Test
    void swimsToTheNearestDryExitWhenNoPocketIsWithinReach() {
        RescuePolicy.World world = new RescuePolicy.World() {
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
                return false;
            }

            @Override
            public boolean protectedCell(int dx, int dy, int dz) {
                return false;
            }

            @Override
            public boolean dryExit(int dx, int dy, int dz) {
                return (dx == 0 && dz == -2 && dy == 0) || (dx == 0 && dz == 3 && dy == 0);
            }
        };
        var low = new RescuePolicy.Facts(
                false, true, 60, 20, false, 20, false, false, false, false, false, 0, 0, false, false);

        var plan = RescuePolicy.decide(low, world);

        assertEquals(RescuePolicy.Action.SWIM_TO_DRY_EXIT, plan.action());
        assertEquals(0, plan.dx());
        assertEquals(-2, plan.dz(), "the nearer bank lies north");
        assertEquals(0, plan.dy());
    }

    @Test
    void placesAnAirPocketWhenNoDryExitOrDiggablePocketExists() {
        RescuePolicy.World world = new RescuePolicy.World() {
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
                return false;
            }

            @Override
            public boolean protectedCell(int dx, int dy, int dz) {
                return false;
            }

            @Override
            public boolean placeablePocket(int dx, int dy, int dz) {
                return dx == 0 && dz == 1 && dy == 0;
            }
        };
        var low = new RescuePolicy.Facts(
                false, true, 60, 20, false, 20, false, false, false, false, false, 0, 0, false, false);

        var plan = RescuePolicy.decide(low, world);

        assertEquals(RescuePolicy.Action.PLACE_AIR_POCKET, plan.action());
        assertEquals(1, plan.dz());
        assertEquals(0, plan.dy());
    }
}
