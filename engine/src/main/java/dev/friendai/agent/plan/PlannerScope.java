package dev.friendai.agent.plan;

import dev.friendai.agent.tools.ToolCatalog;
import dev.friendai.agent.tools.ToolGroup;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Which tools one planning occasion may plan with. Every occasion keeps the whole plannable set: an owner order
 * legitimately names a step from any group, so narrowing it by group would remove real capability. A repair is the one
 * exception — it keeps the groups its steps belong to and the shared recovery groups, so a replacement can clear a
 * blocked route or obtain missing equipment before retrying the work.
 *
 * <p>Every tool in the map carries a {@link ToolGroup}, and a repair can only use tools present in the map because the
 * caller intersects the selection with the plannable set before the planner sees it.
 *
 * <p>The building tool names are derived from those groups, so the setting that withholds building from free time covers
 * a newly added placement tool without a second list to keep in step.
 */
public final class PlannerScope {
    private PlannerScope() {}

    /**
     * The groups whose tools raise, place or clear construction. {@code use_block} shares the building family in the
     * catalog because a right-click may place a block or spend an item, but opening or switching an existing door is
     * not construction, so it is the one name excluded from the family.
     */
    public static final Set<ToolGroup> BUILDING_GROUPS =
            Set.of(ToolGroup.BUILDING, ToolGroup.BLUEPRINT, ToolGroup.STRUCTURE);

    /** Tools the catalog files with a building group that only use an existing block. */
    public static final Set<String> NOT_CONSTRUCTION = Set.of("use_block");

    /** Whether a tool name and its group mean construction. */
    public static boolean builds(String tool, ToolGroup group) {
        return group != null && BUILDING_GROUPS.contains(group) && !NOT_CONSTRUCTION.contains(tool);
    }

    /**
     * The tools of the building families, with the flag each registration declares. A tool the catalog places in one
     * of those groups builds, and a registration that marks itself as building is kept too: the two sources are a union.
     *
     * @param groups the group of every plannable tool
     * @param registered the names whose own registration declares that it builds
     */
    public static Set<String> buildingTools(Map<String, ToolGroup> groups, Set<String> registered) {
        Set<String> building = new LinkedHashSet<>(registered);
        groups.forEach((name, group) -> {
            if (builds(name, group)) building.add(name);
        });
        return building;
    }

    /** The same selection for a tool map that only carries the group. */
    public static Set<String> buildingTools(Map<String, ToolGroup> groups) {
        return buildingTools(groups, Set.of());
    }

    /** The same selection for a plan whose steps are known only through the jobs that emitted them. */
    public static Set<String> toolNames(PlanSubject subject, Map<String, ToolGroup> tools, Set<String> planStepTools) {
        return toolNames(subject, tools, planStepTools, Set.of());
    }

    /**
     * The tool names this subject may plan with: every plannable tool, except that a repair keeps only the groups its
     * steps belong to and their recovery prerequisites.
     *
     * <p>A plan replaced before its first job was emitted has no jobs to name its steps, but it still declares them in
     * its own tree. Its declared tools are kept as well, so a build held before it started can be repaired with the
     * build tool that queued it: the planner sees the same capability the plan already used, and nothing beyond the
     * repair's groups.
     *
     * @param planStepTools the tools the plan's jobs name; never null
     * @param declaredStepTools the tools the plan's own tree declares, for a plan whose jobs do not exist yet
     */
    public static Set<String> toolNames(
            PlanSubject subject,
            Map<String, ToolGroup> tools,
            Set<String> planStepTools,
            Set<String> declaredStepTools) {
        if (!(subject instanceof PlanSubject.TroubledPlan)) {
            return new LinkedHashSet<>(tools.keySet());
        }
        Set<ToolGroup> repairGroups = ToolCatalog.recoveryGroups();
        for (String step : planStepTools) {
            ToolGroup group = tools.get(step);
            if (group != null) {
                repairGroups.add(group);
            }
        }
        for (String step : declaredStepTools) {
            ToolGroup group = tools.get(step);
            if (group != null) {
                repairGroups.add(group);
            }
        }
        Set<String> kept = new LinkedHashSet<>();
        tools.forEach((name, group) -> {
            if (repairGroups.contains(group)) {
                kept.add(name);
            }
        });
        return kept;
    }

    /**
     * A conservative shortlist for a declared active-goal stage: base observation, acquisition, crafting and movement
     * always stay, and one family named by the stage objective adds its own groups. An uncertain or mixed objective
     * keeps every plannable tool, so a stage whose wording does not identify its work never loses a needed family.
     */
    public static Set<String> stageToolNames(String stageObjective, Map<String, ToolGroup> tools) {
        Set<String> all = new LinkedHashSet<>(tools.keySet());
        if (tools == null || tools.isEmpty() || stageObjective == null) return all;
        String text = stageObjective.strip().toLowerCase(java.util.Locale.ROOT);
        if (text.isEmpty() || text.contains("?") || text.contains("whatever") || text.contains("any ")) return all;
        java.util.EnumSet<ToolGroup> keep = java.util.EnumSet.noneOf(ToolGroup.class);
        keep.addAll(Set.of(
                ToolGroup.CORE,
                ToolGroup.QUEUE,
                ToolGroup.INFO,
                ToolGroup.MOVEMENT,
                ToolGroup.INVENTORY,
                ToolGroup.OBTAIN,
                ToolGroup.GATHERING,
                ToolGroup.CRAFTING,
                ToolGroup.SURVIVAL,
                ToolGroup.INTERACTION,
                ToolGroup.PLACE,
                ToolGroup.BODY,
                ToolGroup.RESOURCE,
                ToolGroup.COOKING));
        boolean specific = false;
        if (mentions(
                text, "place", "build", "shelter", "house", "floor", "roof", "wall", "fence", "door", "torch", "chest",
                "bed", "block")) {
            keep.addAll(BUILDING_GROUPS);
            keep.add(ToolGroup.INTERACTION);
            keep.add(ToolGroup.STORAGE);
            specific = true;
        }
        if (mentions(
                text, "farm", "seed", "crop", "plant", "harvest", "till", "breed", "animal", "hunt", "wool", "milk",
                "fish")) {
            keep.add(ToolGroup.FARMING);
            keep.add(ToolGroup.ANIMALS);
            keep.add(ToolGroup.SURVIVAL);
            specific = true;
        }
        if (mentions(text, "fight", "kill", "attack", "defend", "combat", "protect", "guard")) {
            keep.add(ToolGroup.COMBAT);
            specific = true;
        }
        if (mentions(
                text, "carry", "obtain", "gather", "collect", "mine", "dig", "craft", "make", "smelt", "cook", "ingot",
                "plank", "stick", "tool", "axe", "pickaxe", "shovel", "sword", "armor", "log", "wood", "ore", "stone",
                "dirt", "food", "eat")) {
            specific = true;
        }
        if (mentions(text, "trade", "villager", "merchant", "barter")) {
            keep.add(ToolGroup.TRADING);
            specific = true;
        }
        if (mentions(text, "enchant", "anvil", "repair")) {
            keep.add(ToolGroup.ENCHANT);
            specific = true;
        }
        if (mentions(text, "store", "storage", "deposit", "chest", "barrel")) {
            keep.add(ToolGroup.STORAGE);
            specific = true;
        }
        if (mentions(text, "follow", "team", "leader", "crew", "companion", "teammate")) {
            return all;
        }
        if (!specific) return all;
        Set<String> kept = new LinkedHashSet<>();
        tools.forEach((name, group) -> {
            if (group != null && keep.contains(group)) kept.add(name);
        });
        return kept.isEmpty() ? all : kept;
    }

    private static boolean mentions(String text, String... words) {
        for (String word : words) {
            if (text.contains(word)) return true;
        }
        return false;
    }
}
