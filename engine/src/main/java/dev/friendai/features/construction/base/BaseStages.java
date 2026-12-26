package dev.friendai.features.construction.base;

import dev.friendai.features.construction.blueprint.BlockSpec;
import dev.friendai.features.construction.blueprint.Blueprint;
import dev.friendai.features.construction.blueprint.ParseResult;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/** Groups a base plan into usable outcome stages and estimates the materials each stage needs. */
public final class BaseStages {
    public record StageGroup(
            int number, String label, List<BasePlan.Facility> facilities, List<BasePlan.Corridor> corridors) {
        public StageGroup {
            facilities = facilities == null ? List.of() : List.copyOf(facilities);
            corridors = corridors == null ? List.of() : List.copyOf(corridors);
        }

        public boolean empty() {
            return facilities.isEmpty() && corridors.isEmpty();
        }
    }

    private BaseStages() {}

    public static int stageOf(BasePlan.Facility facility) {
        if (facility == null) return 4;
        return switch (facility.kind()) {
            case HOME, STORAGE, WORKSHOP -> 1;
            case FARM -> 2;
            case MINE -> 3;
            case ROAD, DECORATION -> 4;
        };
    }

    public static int stageOf(BasePlan.Corridor corridor) {
        return 4;
    }

    public static String label(int stage) {
        return switch (stage) {
            case 1 -> "shelter, bed, light, storage and crafting";
            case 2 -> "farm";
            case 3 -> "mine entrance";
            default -> "roads and decoration";
        };
    }

    public static List<StageGroup> groups(BasePlan plan) {
        if (plan == null) return List.of();
        List<StageGroup> groups = new ArrayList<>();
        for (int stage = 1; stage <= 4; stage++) {
            List<BasePlan.Facility> facilities = new ArrayList<>();
            List<BasePlan.Corridor> corridors = new ArrayList<>();
            for (BasePlan.Facility facility : plan.facilities()) {
                if (stageOf(facility) == stage) facilities.add(facility);
            }
            for (BasePlan.Corridor corridor : plan.corridors()) {
                if (stageOf(corridor) == stage) corridors.add(corridor);
            }
            StageGroup group = new StageGroup(stage, label(stage), facilities, corridors);
            if (!group.empty()) groups.add(group);
        }
        return List.copyOf(groups);
    }

    public static int nextStage(BasePlan plan) {
        for (StageGroup group : groups(plan)) {
            boolean complete = group.facilities().stream().allMatch(f -> f.stage() == BasePlan.Stage.VERIFIED)
                    && group.corridors().stream().allMatch(c -> c.stage() == BasePlan.Stage.VERIFIED);
            if (!complete) return group.number();
        }
        return 0;
    }

    public static Map<String, Integer> materials(BasePlan plan, Predicate<String> knownState) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        if (plan == null) return counts;
        for (BasePlan.Facility facility : plan.facilities()) {
            ParseResult result = BaseBlueprints.blueprint(plan, facility, knownState);
            if (result.blueprint().isEmpty()) continue;
            addBlueprint(counts, result.blueprint().get());
        }
        for (BasePlan.Corridor corridor : plan.corridors()) {
            counts.merge("minecraft:stone_bricks", corridor.cells().size(), Integer::sum);
        }
        return counts;
    }

    public static Map<String, Integer> stageMaterials(BasePlan plan, int stage, Predicate<String> knownState) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        if (plan == null) return counts;
        for (BasePlan.Facility facility : plan.facilities()) {
            if (stageOf(facility) != stage) continue;
            ParseResult result = BaseBlueprints.blueprint(plan, facility, knownState);
            if (result.blueprint().isEmpty()) continue;
            addBlueprint(counts, result.blueprint().get());
        }
        for (BasePlan.Corridor corridor : plan.corridors()) {
            if (stageOf(corridor) != stage) continue;
            counts.merge("minecraft:stone_bricks", corridor.cells().size(), Integer::sum);
        }
        return counts;
    }

    private static void addBlueprint(Map<String, Integer> counts, Blueprint blueprint) {
        for (BlockSpec spec : blueprint.blocks()) {
            String state = spec.state();
            int bracket = state.indexOf('[');
            String id = bracket < 0 ? state : state.substring(0, bracket);
            if (id.equals("minecraft:air")) continue;
            counts.merge(id, 1, Integer::sum);
        }
    }
}
