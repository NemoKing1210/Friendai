package dev.friendai.server.companion;

import dev.friendai.entity.CompanionEntity;

/** Keeps the companion's per-tick execution order explicit without owning any subsystem behavior. */
public final class CompanionExecution {
    private CompanionExecution() {}

    public static void tick(CompanionEntity companion) {
        companion.roomGuard().tick();
        companion.combatController().tick();
        companion.fireReflex().tick();
        companion.selfCare().tick();
        companion.rescueReflex().tick();
        companion.areaEffectMirror().tick();
        companion.autoMeal().tick();
        companion.recoveryReflex().tick();
        companion.executionCoordinator().tick();
        companion.doorCloser().tick();
    }
}
