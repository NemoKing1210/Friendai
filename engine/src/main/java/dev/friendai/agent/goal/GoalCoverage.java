package dev.friendai.agent.goal;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.friendai.execution.queue.Guard;
import dev.friendai.execution.queue.PlanDefinition;
import dev.friendai.execution.queue.PlanNode;
import dev.friendai.execution.queue.QueuedStep;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Checks that a goal's criteria and a queued plan cover every measurable requirement of the owner's order. Pure:
 * the caller supplies the parsed order, the criteria the model chose, and the plan it wants to queue.
 */
public final class GoalCoverage {
    /** One requirement that neither the criteria nor the plan proves. */
    public record Missing(String item, int ownerCount, int companionCount, String reason) {
        public String describe() {
            StringBuilder text = new StringBuilder(item);
            if (ownerCount > 0) text.append(": owner ").append(ownerCount);
            if (companionCount > 0) {
                if (ownerCount > 0) text.append(", ");
                text.append("keep ").append(companionCount);
            }
            if (reason != null && !reason.isBlank())
                text.append(" (").append(reason).append(')');
            return text.toString();
        }
    }

    /** The requirements left uncovered and the free-form criteria that cannot prove anything. */
    public record Result(List<Missing> missing, List<String> unresolved) {
        public Result {
            missing = List.copyOf(missing);
            unresolved = List.copyOf(unresolved);
        }

        public boolean covered() {
            return missing.isEmpty();
        }

        public String describeMissing() {
            return String.join("; ", missing.stream().map(Missing::describe).toList());
        }
    }

    private GoalCoverage() {}

    /**
     * Tools whose step makes the named item exist in the companion's hands. What a step produces is read from its
     * own item argument, never from the tool's name alone: a delivery, a drop or a store moves an item that must come
     * from somewhere else, so none of them is a producer.
     */
    private static final Set<String> PRODUCERS = Set.of(
            "obtain_item",
            "obtain_items",
            "craft_item",
            "smelt_items",
            "cook_food",
            "brew_potion",
            "mine_blocks",
            "mine_block_at",
            "fell_tree",
            "pickup_items",
            "take_items",
            "collect_smelted",
            "fish",
            "shear",
            "harvest_honey",
            "milk",
            "farm",
            "tend_farm",
            "trade_item",
            "barter");

    /**
     * Whether a plan is about to do every measurable part of the order. This is an admission check: a planned step
     * is intent, not evidence, so it never answers {@link #checkProof}.
     *
     * <p>Only a share the owner must receive is admitted or refused here. A companion-only share ("get stone") says
     * what stock the goal ends with, which the goal's own criterion proves at completion; refusing a plan because it
     * does not itself mine the item would also refuse the plan that was asked to do something else first.
     */
    public static Result checkPlan(OrderIntent intent, PlanDefinition plan) {
        List<Missing> missing = new ArrayList<>();
        List<QueuedStep> steps = plan == null ? List.of() : actions(plan.nodes());
        for (OrderIntent.ItemNeed need : intent.items()) {
            // A possession question is answered from the owner's inventory, so no plan step is required.
            if (intent.possession() || need.ownerCount() == 0) continue;
            // A plan is a tree: each arm of a conditional that decides this item is a path of its own, and a repeat
            // guarantees only one iteration. The walk keeps the reading honest instead of summing the flattened tree.
            PlanPathWalk.Reading reading =
                    plan == null ? PlanPathWalk.Reading.NONE : PlanPathWalk.read(plan.nodes(), need.item(), PRODUCERS);
            if (reading.owner() < need.ownerCount()) {
                missing.add(new Missing(
                        need.item(),
                        need.ownerCount(),
                        need.companionCount(),
                        "no delivery of the requested quantity"));
            } else if (reading.companion() < need.companionCount()) {
                missing.add(new Missing(
                        need.item(), need.ownerCount(), need.companionCount(), "the retained share is not planned"));
            }
        }
        for (OrderIntent.BuildNeed build : intent.builds()) {
            // A build is proven by the plan's own step; criteria alone cannot describe a structure's parts. A plain
            // "build a house" names no parts, and it still needs a build step: criteria cannot make one exist.
            if (plan == null) {
                missing.add(new Missing(build.structure(), 0, 0, "no build step plans it"));
                continue;
            }
            Set<String> planned = new LinkedHashSet<>();
            boolean hasBuild = false;
            for (QueuedStep step : steps) {
                if (!step.tool().equals("build_structure")) continue;
                hasBuild = true;
                JsonObject args = step.args();
                if (!args.has("parts") || !args.get("parts").isJsonArray()) {
                    planned.addAll(build.parts());
                    continue;
                }
                for (JsonElement part : args.getAsJsonArray("parts")) {
                    planned.add(part.getAsString().toLowerCase(java.util.Locale.ROOT));
                }
            }
            if (!hasBuild) {
                missing.add(new Missing(build.structure(), 0, 0, "no build step plans it"));
            } else if (!build.parts().isEmpty() && !planned.containsAll(build.parts())) {
                Set<String> absent = new LinkedHashSet<>(build.parts());
                absent.removeAll(planned);
                missing.add(new Missing(build.structure(), 0, 0, "the build omits " + String.join(", ", absent)));
            }
        }
        return new Result(missing, intent.unresolved());
    }

    /**
     * Whether the world has actually proved every measurable part of the order. Only evidence counts here: a
     * criterion with a guard, never a queued step that has not run. A structure's parts were admitted with its plan;
     * at completion the world proves the resulting blocks through the goal's own criteria.
     */
    public static Result checkProof(OrderIntent intent, List<Criterion> criteria) {
        List<Missing> missing = new ArrayList<>();
        List<Criterion> safeCriteria = criteria == null ? List.of() : criteria;
        for (OrderIntent.ItemNeed need : intent.items()) {
            int provenOwner = 0;
            int provenCompanion = 0;
            for (Criterion criterion : safeCriteria) {
                Guard guard = criterion.check().orElse(null);
                // Only a recorded hand-over or pickup proves a new delivery. Existing stock and a possession check
                // answer a different question and cannot complete an order to bring something.
                if (guard instanceof Guard.HandedOver handover
                        && handover.item().equals(need.item())) {
                    provenOwner = Math.max(provenOwner, handover.count());
                } else if (guard instanceof Guard.PickedUp pickup
                        && pickup.item().equals(need.item())) {
                    provenOwner = Math.max(provenOwner, pickup.count());
                } else if (guard instanceof Guard.Possesses possession
                        && intent.possession()
                        && possession.item().equals(need.item())) {
                    provenOwner = Math.max(provenOwner, possession.count());
                } else if (guard instanceof Guard.HasItem held && held.item().equals(need.item())) {
                    provenCompanion = Math.max(provenCompanion, held.count());
                }
            }
            if (provenOwner < need.ownerCount()) {
                missing.add(new Missing(
                        need.item(),
                        need.ownerCount(),
                        need.companionCount(),
                        intent.possession() ? "no possession criterion for this item" : "no proven delivery"));
            } else if (provenCompanion < need.companionCount()) {
                missing.add(new Missing(
                        need.item(), need.ownerCount(), need.companionCount(), "the retained share is not proven"));
            }
        }
        for (OrderIntent.BuildNeed build : intent.builds()) {
            // A structure is admitted with its plan, but completion still needs a world fact: one of the goal's own
            // criteria must check the built place. A block anywhere else — an old wall the companion did not raise —
            // is not the structure, and an unplaced build has no place to check yet.
            var blockChecks = safeCriteria.stream()
                    .map(Criterion::check)
                    .flatMap(Optional::stream)
                    .filter(guard -> guard instanceof Guard.BlockAt)
                    .map(guard -> (Guard.BlockAt) guard)
                    .toList();
            String reason = null;
            if (blockChecks.isEmpty()) {
                reason = "no block criterion proves the structure";
            } else if (!build.hasSite()) {
                // A build the queue has no record of cannot name its place; admission with a build step is all the
                // plan can promise, and the block criterion is required once the site is known.
                continue;
            } else if (blockChecks.stream()
                    .noneMatch(block -> block.x() == build.x() && block.y() == build.y() && block.z() == build.z())) {
                reason = "no block criterion checks the build site";
            }
            if (reason != null) {
                missing.add(new Missing(build.structure(), 0, 0, reason));
            }
        }
        List<String> unresolved = new ArrayList<>();
        for (Criterion criterion : safeCriteria) {
            if (criterion.check().isEmpty()) unresolved.add(criterion.text());
        }
        unresolved.addAll(intent.unresolved());
        return new Result(missing, unresolved);
    }

    /**
     * The site each build step of this plan will place at, keyed by the structure the step names. A plan that builds
     * nothing at a known origin contributes nothing, and an order matched to it keeps no site.
     */
    public static List<OrderIntent.BuildNeed> sitesOf(PlanDefinition plan) {
        if (plan == null) return List.of();
        List<OrderIntent.BuildNeed> sites = new ArrayList<>();
        for (QueuedStep step : actions(plan.nodes())) {
            if (!step.tool().equals("build_structure")) continue;
            JsonObject args = step.args();
            if (!args.has("x") || !args.has("y") || !args.has("z")) continue;
            String structure = args.has("blueprint") && args.get("blueprint").isJsonPrimitive()
                    ? args.get("blueprint").getAsString()
                    : "";
            sites.add(OrderIntent.siteOf(structure, args));
        }
        return sites;
    }

    /** Whether a step of the given tool can make this item, as far as the tool name alone says. */
    public static boolean produces(String tool) {
        return PRODUCERS.contains(tool);
    }

    /** The action steps of a plan tree, in plan order. */
    public static List<QueuedStep> actions(List<PlanNode> nodes) {
        List<QueuedStep> steps = new ArrayList<>();
        collect(nodes, steps);
        return steps;
    }

    private static void collect(List<PlanNode> nodes, List<QueuedStep> steps) {
        for (PlanNode node : nodes) {
            if (node instanceof PlanNode.Action action) {
                steps.add(action.step());
            } else if (node instanceof PlanNode.Conditional branch) {
                collect(branch.thenNodes(), steps);
                collect(branch.elseNodes(), steps);
            } else if (node instanceof PlanNode.Repeat repeat) {
                collect(repeat.body(), steps);
            }
        }
    }
}
