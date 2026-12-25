package dev.friendai.agent.autonomy;

import java.util.ArrayList;
import java.util.List;

/**
 * The shared base development agenda for one owner's crew. It reads the measured facilities the world already
 * reports (shelter, beds, food, light, storage, stations) and names the next unmet milestone in a fixed practical
 * order, so different companions can take complementary shifts and a completed milestone is never rebuilt. Missing
 * facts stay unknown and never count as complete.
 */
public final class BaseAgenda {
    public enum Milestone {
        SHELTER,
        BEDS,
        FOOD,
        LIGHTING,
        STORAGE,
        WORKSHOP
    }

    public record Facilities(
            boolean sheltered,
            int beds,
            int crewSize,
            int foodServings,
            int lightSources,
            int storageSlots,
            int craftingStations,
            boolean hasCraftingTable,
            boolean hasFurnace,
            boolean storageUsable,
            boolean farmUsable,
            boolean mineReachable) {
        /** Older callers carry a combined station count; both exact station facts follow that count. */
        public Facilities(
                boolean sheltered,
                int beds,
                int crewSize,
                int foodServings,
                int lightSources,
                int storageSlots,
                int craftingStations) {
            this(
                    sheltered,
                    beds,
                    crewSize,
                    foodServings,
                    lightSources,
                    storageSlots,
                    craftingStations,
                    craftingStations > 0,
                    craftingStations > 0,
                    storageSlots > 0,
                    false,
                    false);
        }
    }

    public record Step(Milestone milestone, String work, boolean required) {}

    public record Plan(List<Step> remaining, boolean complete) {
        public Plan {
            remaining = List.copyOf(remaining);
        }
    }

    private BaseAgenda() {}

    /** Fixed order: immediate safety first, then food and light, then durable storage and a shared workshop. */
    public static Plan plan(Facilities facilities, int crewSize) {
        if (facilities == null) {
            return new Plan(List.of(new Step(Milestone.SHELTER, "inspect the base site", true)), false);
        }
        int people = Math.max(1, Math.max(crewSize, facilities.crewSize()));
        List<Step> missing = new ArrayList<>();
        if (!facilities.sheltered()) missing.add(new Step(Milestone.SHELTER, "finish a safe roofed shelter", true));
        if (facilities.beds() < people) {
            missing.add(new Step(Milestone.BEDS, "place " + (people - facilities.beds()) + " more bed(s)", true));
        }
        if (facilities.foodServings() < people * 2) {
            missing.add(new Step(Milestone.FOOD, "grow or gather more food", true));
        }
        if (facilities.lightSources() < Math.max(1, people)) {
            missing.add(new Step(Milestone.LIGHTING, "light the base and its paths", false));
        }
        if (facilities.storageSlots() < people * 4) {
            missing.add(new Step(Milestone.STORAGE, "add storage for shared stock", false));
        }
        if (facilities.craftingStations() < 2) {
            missing.add(new Step(Milestone.WORKSHOP, "add a crafting table and furnace", false));
        }
        return new Plan(missing, missing.isEmpty());
    }

    /** The next milestone two workers should not duplicate: the first remaining required step, else the first step. */
    public static Step next(Plan plan) {
        if (plan == null || plan.remaining().isEmpty()) return null;
        return plan.remaining().stream()
                .filter(Step::required)
                .findFirst()
                .orElse(plan.remaining().getFirst());
    }
}
