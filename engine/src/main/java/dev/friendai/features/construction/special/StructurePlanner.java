package dev.friendai.features.construction.special;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Turns a structure and a world snapshot into ordered steps, or the reason it cannot be done. */
public final class StructurePlanner {
    private StructurePlanner() {}

    /** Checks run in this order and the first match wins. */
    public static StructurePlan plan(SpecialStructure structure, StructureSnapshot snap) {
        String id = structure.id();
        if (snap.outcomeAlreadyPresent()) {
            return new StructurePlan.Done(id);
        }
        if (snap.protectedArea()) {
            return blocked(StructurePlan.Reason.PROTECTED, id + " site is protected");
        }
        if (snap.inEnd() && !structure.allowedInEnd()) {
            return blocked(StructurePlan.Reason.WRONG_DIMENSION, id + " does not work in the End");
        }
        if (structure.outcome() instanceof Outcome.EntitySpawned spawned
                && snap.nearbySpawned() >= snap.maxNearbySpawned()) {
            return blocked(
                    StructurePlan.Reason.LIMIT_REACHED,
                    "already " + snap.nearbySpawned() + " " + spawned.entityType() + " nearby (limit "
                            + snap.maxNearbySpawned() + ")");
        }
        if (snap.entityInFootprint()) {
            String who = snap.blockers().isBlank() ? "someone" : snap.blockers();
            return blocked(StructurePlan.Reason.ENTITY_IN_WAY, who + " stands where " + id + " goes");
        }
        // The finishing action needs its own item too: a golem needs the pumpkin, a portal the lighter. A checked
        // trigger that is also a body block needs one more than the body counts, because the last one is placed by
        // the finishing step: a wither needs three skulls, two in the body and the one that wakes it.
        List<String> required = new ArrayList<>(structure.requiredItems());
        String triggerItem = triggerItem(structure.trigger());
        long triggerCount = 0;
        if (triggerItem != null && !triggerItem.isBlank()) {
            long inBody = structure.body().blocks().stream()
                    .filter(block -> baseId(block.state()).equals(triggerItem))
                    .count();
            // A trigger that is not a body block needs the item itself; one that is a body block needs its body
            // share plus the finishing block.
            triggerCount = inBody == 0 ? 1 : inBody + 1;
            if (inBody == 0) required.add(triggerItem);
        }
        for (String item : required) {
            if (snap.bag().getOrDefault(item, 0) < 1) {
                return blocked(StructurePlan.Reason.MISSING_ITEM, "need " + item);
            }
        }
        if (triggerCount > 0 && snap.bag().getOrDefault(triggerItem, 0) < triggerCount) {
            return blocked(StructurePlan.Reason.MISSING_ITEM, "need " + triggerCount + " " + triggerItem);
        }
        if (!snap.footprintFree()) {
            return blocked(StructurePlan.Reason.NO_ROOM, "no room for " + id);
        }

        Set<Offset> missing = new HashSet<>();
        for (var block : structure.body().blocks()) {
            Offset at = new Offset(block.x(), block.y(), block.z());
            if (!snap.correctBodyBlocks().contains(at)) {
                missing.add(at);
            }
        }
        List<StructureStep> steps = new ArrayList<>();
        if (!missing.isEmpty()) {
            steps.add(new StructureStep.Clear());
            steps.add(new StructureStep.BuildBody(missing));
        }
        steps.add(new StructureStep.Finish(structure.trigger()));
        steps.add(new StructureStep.Verify(structure.outcome()));
        return new StructurePlan.Ready(id, steps);
    }

    /** The item a finishing trigger places or uses, or null when it needs none. */
    private static String triggerItem(Trigger trigger) {
        return switch (trigger) {
            case Trigger.LastBlock last -> baseId(last.state());
            case Trigger.Ignite ignite -> ignite.item();
        };
    }

    /** A block state without its properties, which is how an item id names it. */
    private static String baseId(String state) {
        int bracket = state.indexOf('[');
        return bracket < 0 ? state : state.substring(0, bracket);
    }

    private static StructurePlan blocked(StructurePlan.Reason reason, String detail) {
        return new StructurePlan.Blocked(reason, detail);
    }
}
