package dev.friendai.agent.autonomy;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * One lasting owner preference for free time, kept across shifts and reloads. It only ranks eligible non-urgent work:
 * safety reflexes, owner orders, an explicit wish and activity permissions always stay ahead of it.
 */
public enum FreeTimePriority {
    NONE("none", "friendai.freetime.priority.none", ""),
    FOOD_AND_FARMING("food_and_farming", "friendai.freetime.priority.food_and_farming", "food and farming"),
    BASE_AND_WORKSHOP("base_and_workshop", "friendai.freetime.priority.base_and_workshop", "base and workshop");

    private final String id;
    private final String translationKey;
    private final String label;

    FreeTimePriority(String id, String translationKey, String label) {
        this.id = id;
        this.translationKey = translationKey;
        this.label = label;
    }

    public String id() {
        return id;
    }

    public String translationKey() {
        return translationKey;
    }

    /** A short English label for status, prompts and diagnostics. */
    public String label() {
        return label;
    }

    /** Accepts an enum name or a short id; empty text means clearing the preference. */
    public static Optional<FreeTimePriority> parse(String text) {
        if (text == null || text.isBlank()) return Optional.of(NONE);
        String normalized =
                text.strip().toLowerCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        return switch (normalized) {
            case "none", "off", "clear", "default" -> Optional.of(NONE);
            case "food", "farming", "farm", "food_and_farming" -> Optional.of(FOOD_AND_FARMING);
            case "base", "workshop", "base_and_workshop" -> Optional.of(BASE_AND_WORKSHOP);
            default -> Optional.empty();
        };
    }

    public boolean active() {
        return this != NONE;
    }

    /** Whether this preference favors a normal agenda need or shift. */
    public boolean favors(NeedKind kind) {
        if (kind == null) return false;
        return switch (this) {
            case FOOD_AND_FARMING ->
                switch (kind) {
                    case FOOD, FARM, FARM_CREATE, ANIMALS -> true;
                    default -> false;
                };
            case BASE_AND_WORKSHOP ->
                switch (kind) {
                    case BUILD, LIGHT, STORAGE, SHELTER -> true;
                    default -> false;
                };
            case NONE -> false;
        };
    }

    /** Whether this preference favors a development milestone id. */
    public boolean favorsMilestone(String id) {
        if (id == null || id.isBlank()) return false;
        return switch (this) {
            case FOOD_AND_FARMING -> "FOOD".equals(id);
            case BASE_AND_WORKSHOP ->
                switch (id) {
                    case "SHELTER", "BEDS", "LIGHTING", "STORAGE", "WORKSHOP" -> true;
                    default -> false;
                };
            case NONE -> false;
        };
    }

    /** Reorders agenda entries so favored needs come first while keeping the original order within each group. */
    public static List<Need> orderNeeds(List<Need> needs, FreeTimePriority priority) {
        if (needs == null || needs.size() < 2 || priority == null || !priority.active()) {
            return needs == null ? List.of() : List.copyOf(needs);
        }
        List<Need> favored = new ArrayList<>();
        List<Need> rest = new ArrayList<>();
        for (Need need : needs) {
            if (priority.favors(need.kind())) favored.add(need);
            else rest.add(need);
        }
        favored.addAll(rest);
        return List.copyOf(favored);
    }

    /** Fallback template order with the preferred kinds tried first. */
    public static List<NeedKind> fallbackOrder(FreeTimePriority priority, List<NeedKind> base) {
        if (priority == null || !priority.active()) return base;
        List<NeedKind> favored = new ArrayList<>();
        List<NeedKind> rest = new ArrayList<>();
        for (NeedKind kind : base) {
            if (priority.favors(kind)) favored.add(kind);
            else rest.add(kind);
        }
        favored.addAll(rest);
        return List.copyOf(favored);
    }

    /** Stable milestone order with preferred development work first. */
    public static List<DevelopmentPlan.Milestone> orderMilestones(
            List<DevelopmentPlan.Milestone> milestones, FreeTimePriority priority) {
        if (milestones == null || milestones.size() < 2 || priority == null || !priority.active()) {
            return milestones == null ? List.of() : List.copyOf(milestones);
        }
        List<DevelopmentPlan.Milestone> favored = new ArrayList<>();
        List<DevelopmentPlan.Milestone> rest = new ArrayList<>();
        for (DevelopmentPlan.Milestone milestone : milestones) {
            if (priority.favorsMilestone(milestone.id())) favored.add(milestone);
            else rest.add(milestone);
        }
        favored.addAll(rest);
        return List.copyOf(favored);
    }
}
