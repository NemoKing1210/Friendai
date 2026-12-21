package dev.friendai.features.acquisition;

import java.util.Map;
import java.util.StringJoiner;
import java.util.stream.Collectors;

/** LLM-facing texts for obtaining items; the formats live here so they stay unit-tested. */
public final class ObtainText {
    private ObtainText() {}

    /** {@code to get 1 minecraft:iron_pickaxe: mine …, craft …; about 9 steps}. */
    public static String planText(ObtainPlan plan, String target, int count) {
        return planText(plan, target, count, Map.of());
    }

    /**
     * The plan text, knowing what the companion carries: a tool it already has gets no "will craft one"
     * annotation on the steps that need it.
     */
    public static String planText(ObtainPlan plan, String target, int count, Map<String, Integer> inventory) {
        return planText(plan, target, count, inventory, false);
    }

    /**
     * The preview text: the same plan, with every search for a resource that is not located yet marked as such, and
     * the search scope the acquisition will run under. The scope is the one execution resolved, so the preview and
     * the queued work cannot disagree about it.
     */
    public static String previewText(
            ObtainPlan plan,
            String target,
            int count,
            Map<String, Integer> inventory,
            String scope,
            int radius,
            int ticks) {
        return planText(plan, target, count, inventory, true) + scopeNote(scope, radius, ticks);
    }

    /** The search scope a preview names, so the model and the owner see the budget the queued work will run under. */
    public static String scopeNote(String scope, int radius, int ticks) {
        return "; search scope: " + scope + " (" + radius + " blocks, " + ticks + " ticks"
                + ("expedition".equals(scope) ? ", owner only and only when the server allows expeditions" : "")
                + ")";
    }

    private static String planText(
            ObtainPlan plan, String target, int count, Map<String, Integer> inventory, boolean markSearches) {
        if (plan.conditional()) {
            String prefix = plan.steps().stream()
                    .map(step -> labeledStep(step, markSearches))
                    .collect(Collectors.joining(", "));
            return "to get " + count + " " + target + ": conditional prefix " + prefix
                    + "; verify the remembered source, then decide again; unresolved: "
                    + missingText(plan.missing(), false);
        }
        if (!plan.ok()) {
            return failureText(plan, target, count, false);
        }
        String header = "to get " + count + " " + target + ": ";
        if (plan.steps().isEmpty()) {
            return header + "nothing to do; about 0 steps";
        }
        StringJoiner steps = new StringJoiner(", ");
        for (ObtainStep step : plan.steps()) {
            String text = labeledStep(step, markSearches);
            if (step instanceof ObtainStep.Mine mine && annotateTool(mine.tool(), plan.steps(), inventory)) {
                text += " (needs a " + mine.tool().words() + ": will craft one)";
            }
            steps.add(text);
        }
        return header + steps + "; about " + plan.estimatedSteps() + " steps";
    }

    private static String labeledStep(ObtainStep step, boolean markSearches) {
        String text = stepText(step);
        return markSearches && step instanceof ObtainStep.Explore ? text + " (not yet located)" : text;
    }

    /**
     * Why a plan cannot be executed. A pass that ran out of planning work is not evidence that the material is
     * absent, so it must never be reported as one; the measured counters let the reader see what was spent.
     */
    public static String failureText(ObtainPlan plan, String target, int count, boolean exploreOff) {
        if (plan.limited()) {
            return "planning stopped at its work limit before deciding whether " + count + " " + target
                    + " is reachable (" + plan.work().evaluations() + " candidate evaluations, "
                    + plan.work().copies() + " inventory copies). A route may still exist: narrow the request or "
                    + "retry when the surroundings change";
        }
        return "can't get " + count + " " + target + " here: " + missingText(plan.missing(), exploreOff);
    }

    /** {@code missing: 1 × minecraft:diamond (exploring is off)}. */
    public static String missingText(Map<String, Integer> missing, boolean exploreOff) {
        if (missing == null || missing.isEmpty()) {
            return exploreOff ? "missing: nothing (exploring is off)" : "missing: nothing";
        }
        String list = missing.entrySet().stream()
                .map(entry -> entry.getValue() + " × " + entry.getKey())
                .collect(Collectors.joining(", "));
        return "missing: " + list + (exploreOff ? " (exploring is off)" : "");
    }

    /** One step in words, for notices and summaries. */
    public static String stepText(ObtainStep step) {
        return switch (step) {
            case ObtainStep.Take take -> "take " + take.count() + " × " + take.item();
            case ObtainStep.Pickup pickup -> "pick up " + pickup.count() + " × " + pickup.item();
            case ObtainStep.Craft craft ->
                craft.count() == 1 ? "craft " + craft.item() : "craft " + craft.count() + " × " + craft.item();
            case ObtainStep.Smelt smelt -> "smelt " + smelt.count() + " × " + smelt.input();
            case ObtainStep.Mine mine -> "mine " + mine.count() + " × " + mine.block();
            case ObtainStep.VisitResource visit -> "visit remembered site " + visit.siteId() + " for " + visit.block();
            case ObtainStep.Hunt hunt -> "hunt " + hunt.count() + " × " + hunt.mob();
            case ObtainStep.Harvest harvest -> "harvest " + harvest.count() + " × " + harvest.crop();
            case ObtainStep.Shear shear -> "shear " + shear.count() + " × " + shear.mob();
            case ObtainStep.Milk milk -> "milk " + milk.count() + (milk.count() == 1 ? " bucket" : " buckets");
            case ObtainStep.Explore explore ->
                explore.down()
                        ? "explore down to Y " + explore.depthY() + " for " + explore.block()
                        : "explore for " + explore.block();
            case ObtainStep.Trade trade -> "trade " + trade.count() + " fill(s) with merchant " + trade.trader();
            case ObtainStep.InspectTrader inspect -> "inspect merchant " + inspect.trader() + " before trading";
            case ObtainStep.Travel travel -> "travel to " + shortDimension(travel.dimension());
        };
    }

    /** A dimension id without its namespace, for a step sentence. */
    private static String shortDimension(String dimension) {
        int separator = dimension.indexOf(':');
        return separator < 0 ? dimension : dimension.substring(separator + 1);
    }

    /**
     * True when the tool is neither carried nor listed as its own craft step, so the step's text has to say
     * that the tool will be made on the way.
     */
    private static boolean annotateTool(
            ToolNeed tool, java.util.List<ObtainStep> steps, Map<String, Integer> inventory) {
        String item = tool.vanillaItem();
        if (item == null) {
            return false;
        }
        if (carriesSatisfyingTool(tool, inventory)) {
            return false;
        }
        for (ObtainStep step : steps) {
            if (step instanceof ObtainStep.Craft craft && craft.item().equals(item)) {
                return false;
            }
        }
        return true;
    }

    /** True when the inventory holds a tool of the needed kind at the needed tier or better. */
    private static boolean carriesSatisfyingTool(ToolNeed need, Map<String, Integer> inventory) {
        if (inventory == null || inventory.isEmpty()) {
            return false;
        }
        for (var entry : inventory.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null || entry.getValue() <= 0) {
                continue;
            }
            ToolNeed carried = toolOfItem(entry.getKey());
            if (carried != null && need.satisfiedBy(carried)) {
                return true;
            }
        }
        return false;
    }

    /** The kind and tier of a vanilla tool id; null for anything that is not a plain tool. */
    static ToolNeed toolOfItem(String itemId) {
        String id = itemId.startsWith("minecraft:") ? itemId.substring("minecraft:".length()) : itemId;
        if (id.equals("shears")) {
            return new ToolNeed(ToolKind.SHEARS, dev.friendai.foundation.item.Tier.NONE);
        }
        int underscore = id.indexOf('_');
        if (underscore < 0) {
            return null;
        }
        dev.friendai.foundation.item.Tier tier = switch (id.substring(0, underscore)) {
            case "wooden", "golden" -> dev.friendai.foundation.item.Tier.WOOD;
            case "stone" -> dev.friendai.foundation.item.Tier.STONE;
            case "iron" -> dev.friendai.foundation.item.Tier.IRON;
            case "diamond" -> dev.friendai.foundation.item.Tier.DIAMOND;
            case "netherite" -> dev.friendai.foundation.item.Tier.NETHERITE;
            default -> null;
        };
        if (tier == null) {
            return null;
        }
        ToolKind kind = switch (id.substring(underscore + 1)) {
            case "pickaxe" -> ToolKind.PICKAXE;
            case "axe" -> ToolKind.AXE;
            case "shovel" -> ToolKind.SHOVEL;
            case "hoe" -> ToolKind.HOE;
            case "sword" -> ToolKind.SWORD;
            default -> null;
        };
        return kind == null ? null : new ToolNeed(kind, tier);
    }
}
