package dev.friendai.agent.goal;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.friendai.execution.queue.Guard;
import dev.friendai.execution.queue.GuardFacts;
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
            StringBuilder text = new StringBuilder(item == null || item.isBlank() ? "the building" : item);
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
        return checkPlan(intent, plan, null);
    }

    /**
     * The same admission for a declared goal stage. A bounded stage answers its own {@code done_when} rather than the
     * whole order, so an intermediate craft or delivery stage is admitted before the final build; a stage whose
     * {@code done_when} claims the build still requires the {@code build_structure} step, and a plan that declares no
     * stage keeps the full-order check. Completion proof stays on the goal's criteria.
     */
    public static Result checkPlan(OrderIntent intent, PlanDefinition plan, GoalStage stage) {
        if (stage != null) return checkStage(intent, plan, stage);
        List<Missing> missing = new ArrayList<>();
        for (OrderIntent.ItemNeed need : intent.items()) {
            // A possession question is answered from the owner's inventory, so no plan step is required.
            if (intent.possession() || need.ownerCount() == 0) continue;
            // A plan is a tree: each arm of a conditional that decides this item is a path of its own, and a repeat
            // guarantees only one iteration. The walk keeps the reading honest instead of summing the flattened tree.
            PlanPathWalk.Reading reading =
                    plan == null ? PlanPathWalk.Reading.NONE : PlanPathWalk.read(plan.nodes(), need.item(), PRODUCERS);
            if (reading.delivered() < need.ownerCount()) {
                missing.add(new Missing(
                        need.item(),
                        need.ownerCount(),
                        need.companionCount(),
                        "no delivery of the requested quantity"));
            } else if (reading.stock() < need.companionCount()) {
                missing.add(new Missing(
                        need.item(), need.ownerCount(), need.companionCount(), "the retained share is not planned"));
            }
        }
        // A build is proven by the plan's own step; criteria alone cannot describe a structure's parts. A plain
        // "build a house" names no parts, and it still needs a build step: criteria cannot make one exist.
        checkBuilds(intent.builds(), plan, missing);
        return new Result(missing, intent.unresolved());
    }

    /** Checks a stage's done_when against the plan: item deliveries and build steps the stage claims. */
    private static Result checkStage(OrderIntent intent, PlanDefinition plan, GoalStage stage) {
        List<Missing> missing = new ArrayList<>();
        checkStageGuard(stage.doneWhen(), intent, plan, missing);
        return new Result(missing, intent == null ? List.of() : intent.unresolved());
    }

    private static void checkStageGuard(Guard guard, OrderIntent intent, PlanDefinition plan, List<Missing> missing) {
        switch (guard) {
            case Guard.HandedOver handover -> requireStageDelivery(plan, handover.item(), handover.count(), missing);
            case Guard.PickedUp pickup -> requireStageDelivery(plan, pickup.item(), pickup.count(), missing);
            case Guard.Possesses possesses -> requireStageDelivery(plan, possesses.item(), possesses.count(), missing);
            case Guard.OwnerHasAtLeast held -> requireStageDelivery(plan, held.item(), held.count(), missing);
            // Companion stock is a share the stage's live fact confirms at the boundary, like any companion-only
            // share in an order, but the staged item must still contribute to the order: an unrelated stocked item
            // must not advance a build or delivery order.
            case Guard.HasItem held -> {
                if (intent != null && intent.recognised() && !contributesToOrder(intent, held.item())) {
                    missing.add(new Missing(
                            held.item(), 0, held.count(), "the staged item is not part of the requested order"));
                }
            }
            case Guard.BlockAt ignored -> requireStageBuild(intent, plan, missing);
            case Guard.BlockWithin ignored -> requireStageBuild(intent, plan, missing);
            case Guard.AllOf all -> {
                for (Guard condition : all.conditions()) {
                    if (condition instanceof Guard.AnyOf any) {
                        checkStageGuard(any, intent, plan, missing);
                    } else {
                        checkStageGuard(condition, intent, plan, missing);
                    }
                }
            }
            case Guard.AnyOf any -> {
                if (any.conditions().isEmpty()) return;
                List<Missing> fallback = List.of();
                for (Guard condition : any.conditions()) {
                    List<Missing> arm = new ArrayList<>();
                    checkStageGuard(condition, intent, plan, arm);
                    if (arm.isEmpty()) return;
                    if (fallback.isEmpty()) fallback = arm;
                }
                missing.addAll(fallback);
            }
            // A live fact with no plan-step requirement (dimension, inventory space, negation) is proved at the end.
            default -> {}
        }
    }

    /** Whether a staged companion-stock fact can plausibly contribute to the requested order. */
    private static boolean contributesToOrder(OrderIntent intent, String item) {
        if (item == null || item.isBlank()) return false;
        String id = item.strip().toLowerCase(java.util.Locale.ROOT);
        for (OrderIntent.ItemNeed need : intent.items()) {
            if (need.item().equalsIgnoreCase(id)) return true;
        }
        if (intent.builds().isEmpty()) return false;
        if (id.startsWith("#")) {
            return id.contains("log")
                    || id.contains("plank")
                    || id.contains("stone")
                    || id.contains("wood")
                    || id.contains("leaves");
        }
        if (id.endsWith("_log")
                || id.endsWith("_planks")
                || id.endsWith("_slab")
                || id.endsWith("_stairs")
                || id.endsWith("_door")
                || id.endsWith("_fence")
                || id.endsWith("_wool")
                || id.endsWith("_glass")
                || id.endsWith("_terracotta")) {
            return true;
        }
        return Set.of(
                        "minecraft:stone",
                        "minecraft:cobblestone",
                        "minecraft:deepslate",
                        "minecraft:cobbled_deepslate",
                        "minecraft:sand",
                        "minecraft:gravel",
                        "minecraft:glass",
                        "minecraft:glass_pane",
                        "minecraft:torch",
                        "minecraft:coal",
                        "minecraft:charcoal",
                        "minecraft:stick",
                        "minecraft:iron_ingot",
                        "minecraft:chest",
                        "minecraft:crafting_table",
                        "minecraft:furnace",
                        "minecraft:white_bed",
                        "minecraft:ladder",
                        "minecraft:scaffolding",
                        "minecraft:lantern")
                .contains(id);
    }

    /** Owner and companion counts one criterion proves for {@code need}, recursing through composite guards. */
    private static int[] inheritedProof(Guard guard, OrderIntent.ItemNeed need, OrderIntent intent) {
        return switch (guard) {
            case Guard.HandedOver handover when handover.item().equals(need.item()) -> new int[] {handover.count(), 0};
            case Guard.PickedUp pickup when pickup.item().equals(need.item()) -> new int[] {pickup.count(), 0};
            case Guard.Possesses possession
            when intent.possession() && possession.item().equals(need.item()) -> new int[] {possession.count(), 0};
            case Guard.HasItem held when held.item().equals(need.item()) -> new int[] {0, held.count()};
            case Guard.AllOf all -> allOfProof(all.conditions(), need, intent);
            case Guard.AnyOf any -> anyOfProof(any.conditions(), need, intent);
            // A negation cannot prove a positive count: not handing over is not a delivery.
            default -> new int[] {0, 0};
        };
    }

    private static int[] allOfProof(List<Guard> conditions, OrderIntent.ItemNeed need, OrderIntent intent) {
        // An all_of proves the item through the arms that measure it: a delivery or count leaf, possibly nested. An
        // arm that names no item at all — a live fact such as the dimension — neither proves nor disproves the count;
        // it is settled at completion. An arm that names the item but proves too little makes the whole group short.
        int owner = 0;
        int companion = 0;
        boolean measuresOwner = false;
        boolean measuresCompanion = false;
        for (Guard child : conditions) {
            if (!measuresItem(child, need.item())) continue;
            int[] counts = inheritedProof(child, need, intent);
            if (need.ownerCount() > 0) {
                measuresOwner = true;
                if (counts[0] <= 0) return new int[] {0, 0};
                owner = Math.max(owner, counts[0]);
            }
            if (counts[1] > 0) {
                measuresCompanion = true;
                companion = Math.max(companion, counts[1]);
            }
        }
        if (need.ownerCount() > 0 && !measuresOwner) return new int[] {0, 0};
        if (need.companionCount() > 0 && !measuresCompanion) return new int[] {owner, 0};
        return new int[] {owner, companion};
    }

    /** Whether a guard's own tree names {@code item} in a count-bearing leaf. */
    private static boolean measuresItem(Guard guard, String item) {
        return switch (guard) {
            case Guard.HandedOver handover -> handover.item().equals(item);
            case Guard.PickedUp pickup -> pickup.item().equals(item);
            case Guard.Possesses possession -> possession.item().equals(item);
            case Guard.HasItem held -> held.item().equals(item);
            case Guard.AllOf all -> all.conditions().stream().anyMatch(child -> measuresItem(child, item));
            case Guard.AnyOf any -> any.conditions().stream().anyMatch(child -> measuresItem(child, item));
            default -> false;
        };
    }

    private static int[] anyOfProof(List<Guard> conditions, OrderIntent.ItemNeed need, OrderIntent intent) {
        // Any arm that fully proves is enough, but the owner and retained counts must come from ONE arm: taking the
        // best owner count from a delivery arm and the best companion count from a stock arm would prove a combined
        // requirement that no single alternative actually satisfies.
        int[] best = {0, 0};
        int bestScore = -1;
        for (Guard child : conditions) {
            int[] counts = inheritedProof(child, need, intent);
            int score = Math.min(counts[0], need.ownerCount()) + Math.min(counts[1], need.companionCount());
            if (score > bestScore) {
                bestScore = score;
                best = counts;
            }
        }
        return best;
    }

    /** Every {@code BlockAt} leaf under a guard, so a structure proof may sit inside a composite criterion. */
    private static java.util.stream.Stream<Guard.BlockAt> leafBlocks(Guard guard) {
        return switch (guard) {
            case Guard.BlockAt block -> java.util.stream.Stream.of(block);
            case Guard.AllOf all -> all.conditions().stream().flatMap(GoalCoverage::leafBlocks);
            case Guard.AnyOf any -> any.conditions().stream().flatMap(GoalCoverage::leafBlocks);
            default -> java.util.stream.Stream.empty();
        };
    }

    private static void requireStageDelivery(PlanDefinition plan, String item, int count, List<Missing> missing) {
        PlanPathWalk.Reading reading =
                plan == null ? PlanPathWalk.Reading.NONE : PlanPathWalk.read(plan.nodes(), item, PRODUCERS);
        if (reading.delivered() < count) {
            missing.add(new Missing(item, count, 0, "no delivery of the requested quantity"));
        }
    }

    private static void requireStageBuild(OrderIntent intent, PlanDefinition plan, List<Missing> missing) {
        List<OrderIntent.BuildNeed> builds = intent == null ? List.of() : intent.builds();
        checkBuilds(builds.isEmpty() ? List.of(new OrderIntent.BuildNeed("", Set.of())) : builds, plan, missing);
    }

    /**
     * What a plan promises a build from, along every executable path: whether a build step runs and which parts are
     * guaranteed. A sequence accumulates parts; a conditional keeps only what both arms guarantee; a repeat may run
     * zero times and adds nothing. An action whose parts are omitted is universal: it claims every requested part.
     */
    private record BuildCoverage(boolean hasBuild, boolean universal, Set<String> parts) {
        static final BuildCoverage NONE = new BuildCoverage(false, false, Set.of());

        BuildCoverage with(QueuedStep step) {
            if (!step.args().has("parts") || !step.args().get("parts").isJsonArray()) {
                return new BuildCoverage(true, true, Set.of());
            }
            if (universal) return this;
            Set<String> merged = new LinkedHashSet<>(parts);
            for (JsonElement part : step.args().getAsJsonArray("parts")) {
                if (part.isJsonPrimitive()) {
                    merged.add(part.getAsString().toLowerCase(java.util.Locale.ROOT));
                }
            }
            return new BuildCoverage(true, false, Set.copyOf(merged));
        }

        static BuildCoverage intersect(BuildCoverage left, BuildCoverage right) {
            if (!left.hasBuild || !right.hasBuild) return NONE;
            if (left.universal && right.universal) return left;
            if (left.universal) return new BuildCoverage(true, false, right.parts);
            if (right.universal) return new BuildCoverage(true, false, left.parts);
            Set<String> common = new LinkedHashSet<>(left.parts);
            common.retainAll(right.parts);
            return new BuildCoverage(true, false, Set.copyOf(common));
        }
    }

    private static BuildCoverage buildCoverage(List<PlanNode> nodes, OrderIntent.BuildNeed target, int totalBuilds) {
        return buildCoverage(nodes, BuildCoverage.NONE, target, totalBuilds);
    }

    private static BuildCoverage buildCoverage(
            List<PlanNode> nodes, BuildCoverage incoming, OrderIntent.BuildNeed target, int totalBuilds) {
        BuildCoverage current = incoming;
        for (PlanNode node : nodes) {
            switch (node) {
                case PlanNode.Action action -> {
                    if ("build_structure".equals(action.step().tool())
                            && matchesBuild(action.step(), target, totalBuilds)) {
                        current = current.with(action.step());
                    }
                }
                case PlanNode.Conditional branch -> {
                    BuildCoverage thenCoverage = buildCoverage(branch.thenNodes(), current, target, totalBuilds);
                    BuildCoverage elseCoverage = buildCoverage(branch.elseNodes(), current, target, totalBuilds);
                    current = BuildCoverage.intersect(thenCoverage, elseCoverage);
                }
                // A repeat checks until before its body, so it may run zero times and promises no build.
                case PlanNode.Repeat ignored -> {}
            }
        }
        return current;
    }

    /** Whether one declared build action answers this requested structure, site and (via parts) coverage. */
    private static boolean matchesBuild(QueuedStep step, OrderIntent.BuildNeed target, int totalBuilds) {
        JsonObject args = step.args();
        if (target.hasSite()) {
            boolean placed = args.has("x")
                    && args.has("y")
                    && args.has("z")
                    && args.get("x").isJsonPrimitive()
                    && args.get("y").isJsonPrimitive()
                    && args.get("z").isJsonPrimitive();
            if (placed) {
                OrderIntent.BuildNeed actionSite = OrderIntent.siteOf(structureName(args), args);
                if (actionSite.x() != target.x() || actionSite.y() != target.y() || actionSite.z() != target.z()) {
                    return false;
                }
                // The build tool names a dimension only when the step explicitly binds one; an unbound step builds
                // in the companion's own world, which is the world sitesInWorld already bound the target to.
                if (target.bindsDimension()
                        && actionSite.bindsDimension()
                        && !actionSite.dimension().equals(target.dimension())) {
                    return false;
                }
            }
        }
        String actionStructure = structureName(args);
        if (!target.structure().isBlank() && !actionStructure.isBlank()) {
            return OrderIntent.sameStructure(actionStructure, target.structure());
        }
        if (target.structure().isBlank() || actionStructure.isBlank()) {
            // An unnamed action is still unambiguous for a single requested building, or when its site was matched.
            return totalBuilds <= 1 || target.hasSite();
        }
        return false;
    }

    private static void checkBuilds(List<OrderIntent.BuildNeed> builds, PlanDefinition plan, List<Missing> missing) {
        List<PlanNode> nodes = plan == null ? List.of() : plan.nodes();
        int totalBuilds = builds.size();
        for (OrderIntent.BuildNeed build : builds) {
            BuildCoverage coverage = buildCoverage(nodes, build, totalBuilds);
            if (!coverage.hasBuild()) {
                missing.add(new Missing(build.structure(), 0, 0, "no build step plans it"));
            } else if (!build.parts().isEmpty()
                    && !coverage.universal()
                    && !coverage.parts().containsAll(build.parts())) {
                Set<String> absent = new LinkedHashSet<>(build.parts());
                absent.removeAll(coverage.parts());
                missing.add(new Missing(build.structure(), 0, 0, "the build omits " + String.join(", ", absent)));
            }
        }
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
                if (guard == null) continue;
                // A composite criterion is proved through its own leaves: a delivery wrapped in all_of must not hide
                // the proof, and an any_of proves only when one arm does. Existing stock and a possession check answer
                // a different question and cannot complete an order to bring something.
                int[] counts = inheritedProof(guard, need, intent);
                provenOwner = Math.max(provenOwner, counts[0]);
                provenCompanion = Math.max(provenCompanion, counts[1]);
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
                    .flatMap(GoalCoverage::leafBlocks)
                    .toList();
            String reason = null;
            if (blockChecks.isEmpty()) {
                reason = "no block criterion proves the structure";
            } else if (!build.hasSite()) {
                // A build the queue has no record of cannot name its place; admission with a build step is all the
                // plan can promise, and the block criterion is required once the site is known.
                continue;
            } else if (blockChecks.stream().noneMatch(block -> checksSite(block, build))) {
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
     * Whether a block criterion proves this build site. The coordinates must match, and so must the world when the
     * site names one: the same XYZ in another dimension is a different place. A site with no recorded world keeps the
     * older coordinate-only rule, as every goal and plan written before sites carried a world does.
     */
    private static boolean checksSite(Guard.BlockAt block, OrderIntent.BuildNeed build) {
        return block.x() == build.x()
                && block.y() == build.y()
                && block.z() == build.z()
                && (!build.bindsDimension()
                        || (block.bindsDimension() && block.dimension().equals(build.dimension())));
    }

    /**
     * The order with the owner's deliveries the world already proves removed. A recovery plan answers the work that
     * is still owed, so admitting it against the whole order would refuse a correct plan for the one item left (or
     * force it to repeat a delivery that already happened). The residual keeps the request's own text, builds and
     * possession question; only the counted deliveries shrink, and only by what a criterion proves.
     *
     * <p>Only recorded hand-overs and pickups count, exactly as {@link #checkProof} reads them. Existing stock is not
     * a delivery and never shrinks the order.
     */
    public static OrderIntent residual(OrderIntent intent, List<Criterion> criteria) {
        return residual(intent, criteria, null);
    }

    /**
     * The same residual with live facts: a delivery criterion can be partly satisfied, so only the quantity actually
     * handed over or picked up is credited and the outstanding count keeps the difference. Existing stock and items
     * of another kind never shrink the order.
     */
    public static OrderIntent residual(OrderIntent intent, List<Criterion> criteria, GuardFacts facts) {
        if (intent == null || !intent.recognised() || intent.possession()) return intent;
        List<OrderIntent.ItemNeed> remaining = new ArrayList<>(intent.items().size());
        boolean changed = false;
        for (OrderIntent.ItemNeed need : intent.items()) {
            int proven = need.ownerCount() == 0
                    ? 0
                    : facts == null
                            ? provenDelivery(need.item(), criteria)
                            : provenLiveDelivery(need.item(), criteria, facts);
            int ownerLeft = Math.max(0, need.ownerCount() - proven);
            if (ownerLeft == 0 && need.companionCount() == 0) {
                changed = true;
                continue;
            }
            if (ownerLeft != need.ownerCount()) changed = true;
            remaining.add(
                    ownerLeft == need.ownerCount()
                            ? need
                            : new OrderIntent.ItemNeed(need.item(), ownerLeft, need.companionCount()));
        }
        return changed ? intent.withItems(remaining) : intent;
    }

    private static int provenLiveDelivery(String item, List<Criterion> criteria, GuardFacts facts) {
        if (facts == null || criteria == null) return 0;
        int proven = 0;
        for (Criterion criterion : criteria) {
            Guard guard = criterion.check().orElse(null);
            if (guard instanceof Guard.HandedOver handover && handover.item().equals(item)) {
                proven = Math.max(
                        proven,
                        Math.min(handover.count(), Math.max(0, facts.handedOverItems(item, handover.afterTick()))));
            } else if (guard instanceof Guard.PickedUp pickup && pickup.item().equals(item)) {
                proven = Math.max(
                        proven, Math.min(pickup.count(), Math.max(0, facts.pickedUpItems(item, pickup.afterTick()))));
            }
        }
        return proven;
    }

    /**
     * The criteria whose checks the world already satisfies. A {@link #residual} built from these shrinks the order
     * only by what actually happened: a declared count is what the goal will prove, not what it has proved. A
     * criterion without a check, or one whose guard cannot be judged from these facts, is not delivered.
     */
    public static List<Criterion> proven(List<Criterion> criteria, GuardFacts facts) {
        if (criteria == null || facts == null) return List.of();
        return criteria.stream()
                .filter(criterion ->
                        criterion.check().isPresent() && criterion.check().get().holds(facts))
                .toList();
    }

    /** What a recorded hand-over or pickup of this item proves the owner has received. */
    private static int provenDelivery(String item, List<Criterion> criteria) {
        int proven = 0;
        if (criteria == null) return proven;
        for (Criterion criterion : criteria) {
            Guard guard = criterion.check().orElse(null);
            if (guard instanceof Guard.HandedOver handover && handover.item().equals(item)) {
                proven = Math.max(proven, handover.count());
            } else if (guard instanceof Guard.PickedUp pickup && pickup.item().equals(item)) {
                proven = Math.max(proven, pickup.count());
            }
        }
        return proven;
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
            String structure = structureName(args);
            sites.add(OrderIntent.siteOf(structure, args));
        }
        return sites;
    }

    /**
     * The name a build step's blueprint argument gives the structure. A saved or generated blueprint is its own name;
     * an inline blueprint object names itself through its fields, and one with no name is left unnamed so a single
     * build can still bind to its site.
     */
    private static String structureName(JsonObject args) {
        for (String field : List.of("blueprint", "generator", "template")) {
            if (!args.has(field) || !args.get(field).isJsonPrimitive()) continue;
            String text = args.get(field).getAsString().strip();
            if (text.isEmpty()) continue;
            if (!text.startsWith("{")) return text;
            try {
                JsonObject blueprint =
                        com.google.gson.JsonParser.parseString(text).getAsJsonObject();
                for (String key : List.of("name", "type", "structure")) {
                    if (blueprint.has(key) && blueprint.get(key).isJsonPrimitive()) {
                        return blueprint.get(key).getAsString();
                    }
                }
            } catch (RuntimeException malformed) {
                // An unreadable inline blueprint names nothing; the plan itself will refuse it.
            }
        }
        return "";
    }

    /**
     * The sites a plan builds at, each bound to the given world unless the step already names one. A build step with
     * no explicit world builds in the companion's world, and completion is proved there: the same coordinates in
     * another dimension are another place.
     */
    public static List<OrderIntent.BuildNeed> sitesInWorld(PlanDefinition plan, String dimension) {
        if (dimension == null || dimension.isBlank()) return sitesOf(plan);
        List<OrderIntent.BuildNeed> sites = new ArrayList<>();
        for (OrderIntent.BuildNeed site : sitesOf(plan)) {
            sites.add(
                    site.hasSite() && !site.bindsDimension()
                            ? new OrderIntent.BuildNeed(
                                    site.structure(), site.parts(), site.x(), site.y(), site.z(), dimension)
                            : site);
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
