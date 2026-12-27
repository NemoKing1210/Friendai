package dev.friendai.features.acquisition;

import dev.friendai.features.crafting.Ingredient;
import dev.friendai.features.crafting.Recipe;
import dev.friendai.features.crafting.RecipeBook;
import dev.friendai.features.crafting.Station;
import dev.friendai.features.knowledge.search.ExpeditionKitPolicy;
import dev.friendai.features.knowledge.search.ResourceFamily;
import dev.friendai.features.trading.TradeBudget;
import dev.friendai.features.trading.TradeItem;
import dev.friendai.features.trading.TradePlan;
import dev.friendai.features.trading.TradePlanner;
import dev.friendai.features.trading.TradeQuery;
import dev.friendai.features.trading.TraderRecord;
import dev.friendai.foundation.item.OreDepths;
import dev.friendai.foundation.item.Tier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Plans how to get an item from what is around: carried items first, then containers, crafting, smelting,
 * mining, hunting, harvesting, and exploring and mining when a resource is not nearby. Every option is tried
 * on a simulated inventory; the cheapest complete chain wins, and a partial source (two of three ingots in a
 * chest) is combined with another for the rest.
 */
public final class ObtainPlanner {
    /** How many nested obtain steps the search may chain. */
    public static final int MAX_DEPTH = 8;
    /** Upper bound on recursive provider evaluations in one plan, so many ingredient alternatives cannot stall. */
    public static final int MAX_PROVIDER_EVALUATIONS = WorkAllowance.DEFAULT_EVALUATIONS;
    /**
     * Upper bound on simulated-inventory copies in one plan. An evaluation copies once per candidate provider, so a
     * book full of mutually substituting ingredients multiplies the work without multiplying evaluations; both
     * counters bound the same recursion.
     */
    public static final int MAX_SIMULATION_COPIES = WorkAllowance.DEFAULT_COPIES;

    /**
     * Extra cost for a mine source whose block is the item itself. Stone drops cobblestone and the registered
     * cobblestone block drops cobblestone too; without this, an even tie could send the companion to look for a
     * placed cobblestone block instead of the stone a player would mine. A self-only source stays plannable.
     */
    private static final int SELF_SOURCE_PENALTY = 40;

    /**
     * A job this large is worth preparing a faster tool for: below it the craft chain and station detour cost more
     * than the saved break time, so small gatherings keep the minimum required tool or bare hands.
     */
    private static final int OPTIONAL_TOOL_MIN_BLOCKS = 8;

    /**
     * At this many hand-gathered blocks the modelled craft chain can overestimate a cheap tool's preparation, so the
     * first affordable tool is accepted even when its total estimate is a little above bare-hand work.
     */
    private static final int HAND_TOOL_ALWAYS_BLOCKS = 12;

    /** Items the planner will burn; the first obtainable one is used. */
    private static final List<String> FUELS = List.of(
            "minecraft:coal",
            "minecraft:charcoal",
            "minecraft:oak_planks",
            "minecraft:birch_planks",
            "minecraft:spruce_planks",
            "minecraft:jungle_planks",
            "minecraft:acacia_planks",
            "minecraft:dark_oak_planks",
            "minecraft:mangrove_planks",
            "minecraft:cherry_planks",
            "minecraft:bamboo_planks",
            "minecraft:crimson_planks",
            "minecraft:warped_planks");

    private ObtainPlanner() {}

    public static ObtainPlan plan(
            String target,
            int count,
            Map<String, Integer> inventory,
            RecipeBook recipes,
            SourceBook sources,
            WorldFacts world) {
        return plan(target, count, inventory, recipes, sources, world, null);
    }

    /** Adds merchant candidates only when the caller supplies an explicit, owner-authorized trading context. */
    public static ObtainPlan plan(
            String target,
            int count,
            Map<String, Integer> inventory,
            RecipeBook recipes,
            SourceBook sources,
            WorldFacts world,
            TradingContext trading) {
        return plan(
                target,
                count,
                inventory,
                recipes,
                sources,
                world,
                trading,
                MAX_PROVIDER_EVALUATIONS,
                MAX_SIMULATION_COPIES);
    }

    /**
     * The same plan under a caller-owned allowance: the pass takes its share from {@code allowance}, and the work it
     * really spent is returned to it, so several planning paths in one server tick share a single budget instead of
     * each spending a full one. The allowance is left untouched on an invalid request, so a refusal costs nothing.
     */
    public static ObtainPlan plan(
            String target,
            int count,
            Map<String, Integer> inventory,
            RecipeBook recipes,
            SourceBook sources,
            WorldFacts world,
            TradingContext trading,
            WorkAllowance allowance) {
        Objects.requireNonNull(allowance, "allowance");
        WorkAllowance.Claim claim = allowance.claim();
        ObtainPlan plan =
                plan(target, count, inventory, recipes, sources, world, trading, claim.evaluations(), claim.copies());
        allowance.spend(plan);
        return plan;
    }

    /** The same plan under explicit work caps, so a test can reach a limit without building a huge book. */
    static ObtainPlan plan(
            String target,
            int count,
            Map<String, Integer> inventory,
            RecipeBook recipes,
            SourceBook sources,
            WorldFacts world,
            TradingContext trading,
            int maxEvaluations,
            int maxCopies) {
        if (maxEvaluations < 1 || maxCopies < 1) {
            throw new IllegalArgumentException("work caps must be positive");
        }
        Objects.requireNonNull(target, "target");
        if (target.isEmpty()) {
            throw new IllegalArgumentException("target must not be empty");
        }
        if (count <= 0) {
            throw new IllegalArgumentException("count must be positive: " + count);
        }
        Objects.requireNonNull(recipes, "recipes");
        Objects.requireNonNull(sources, "sources");
        Objects.requireNonNull(world, "world");
        Sim sim = new Sim();
        sim.mineBudget.putAll(world.blocksNearby());
        sim.toolBlocks.putAll(world.toolBlocks());
        if (inventory != null) {
            inventory.forEach((item, amount) -> {
                if (item != null && amount != null && amount > 0) {
                    sim.items.put(item, amount);
                }
            });
        }
        world.containerItems().forEach((item, amount) -> {
            if (item != null && amount != null && amount > 0) {
                sim.containers.put(item, amount);
            }
        });
        world.groundItems().forEach((item, amount) -> {
            if (item != null && amount != null && amount > 0) {
                sim.groundItems.put(item, amount);
            }
        });
        Search search = new Search(recipes, sources, world, trading, maxEvaluations, maxCopies, false);
        Attempt attempt = search.need(target, count, 0, new LinkedHashSet<>(), sim, true, true);
        List<ObtainStep> steps = merge(attempt.steps);
        // A conditional pass has not resolved its source yet, so it claims the whole count its child will replan for;
        // otherwise the covered part is what the target's own residual in {@code missing} does not account for.
        int supplied = attempt.conditional ? count : Math.max(0, count - attempt.missing.getOrDefault(target, 0));
        return new ObtainPlan(
                steps,
                attempt.missing,
                steps.size(),
                attempt.conditional,
                new ObtainPlan.Work(search.evaluations, search.copies, search.providers),
                search.limited,
                supplied);
    }

    /** Merges consecutive steps that do the same thing. */
    private static List<ObtainStep> merge(List<ObtainStep> steps) {
        List<ObtainStep> merged = new ArrayList<>(steps.size());
        for (ObtainStep step : steps) {
            if (!merged.isEmpty() && mergeable(merged.get(merged.size() - 1), step)) {
                merged.set(merged.size() - 1, combine(merged.get(merged.size() - 1), step));
            } else {
                merged.add(step);
            }
        }
        return merged;
    }

    private static boolean mergeable(ObtainStep left, ObtainStep right) {
        if (left instanceof ObtainStep.Take a && right instanceof ObtainStep.Take b) {
            return a.item().equals(b.item());
        }
        if (left instanceof ObtainStep.Craft a && right instanceof ObtainStep.Craft b) {
            return a.item().equals(b.item());
        }
        if (left instanceof ObtainStep.Smelt a && right instanceof ObtainStep.Smelt b) {
            return a.input().equals(b.input()) && a.output().equals(b.output());
        }
        if (left instanceof ObtainStep.Mine a && right instanceof ObtainStep.Mine b) {
            return a.block().equals(b.block()) && a.tool().equals(b.tool());
        }
        if (left instanceof ObtainStep.Hunt a && right instanceof ObtainStep.Hunt b) {
            return a.mob().equals(b.mob());
        }
        if (left instanceof ObtainStep.Harvest a && right instanceof ObtainStep.Harvest b) {
            return a.crop().equals(b.crop());
        }
        if (left instanceof ObtainStep.Shear a && right instanceof ObtainStep.Shear b) {
            return a.mob().equals(b.mob()) && java.util.Objects.equals(a.variant(), b.variant());
        }
        return left instanceof ObtainStep.Milk && right instanceof ObtainStep.Milk;
    }

    private static ObtainStep combine(ObtainStep left, ObtainStep right) {
        if (left instanceof ObtainStep.Take a && right instanceof ObtainStep.Take b) {
            return new ObtainStep.Take(a.item(), a.count() + b.count());
        }
        if (left instanceof ObtainStep.Craft a && right instanceof ObtainStep.Craft b) {
            return new ObtainStep.Craft(a.item(), a.count() + b.count());
        }
        if (left instanceof ObtainStep.Smelt a && right instanceof ObtainStep.Smelt b) {
            return new ObtainStep.Smelt(a.input(), a.count() + b.count(), a.output());
        }
        if (left instanceof ObtainStep.Mine a && right instanceof ObtainStep.Mine b) {
            return new ObtainStep.Mine(a.block(), a.count() + b.count(), a.tool());
        }
        if (left instanceof ObtainStep.Hunt a && right instanceof ObtainStep.Hunt b) {
            return new ObtainStep.Hunt(a.mob(), a.count() + b.count());
        }
        if (left instanceof ObtainStep.Harvest a && right instanceof ObtainStep.Harvest b) {
            return new ObtainStep.Harvest(a.count() + b.count(), a.crop());
        }
        if (left instanceof ObtainStep.Shear a && right instanceof ObtainStep.Shear b) {
            return new ObtainStep.Shear(a.mob(), a.count() + b.count(), a.variant());
        }
        return new ObtainStep.Milk(((ObtainStep.Milk) left).count() + ((ObtainStep.Milk) right).count());
    }

    /** The simulated world of one search branch. */
    private static final class Sim {
        final Map<String, Integer> items = new LinkedHashMap<>();
        final Map<String, Integer> containers = new LinkedHashMap<>();
        /** Items already lying on the ground within pickup reach of a visible claim. */
        final Map<String, Integer> groundItems = new LinkedHashMap<>();

        final Set<String> reserved = new LinkedHashSet<>();
        final Set<Long> reservedSites = new LinkedHashSet<>();
        final Map<Long, Integer> siteBlocks = new LinkedHashMap<>();
        final Set<String> searchReserved = new LinkedHashSet<>();
        final Map<String, Integer> mineBudget = new LinkedHashMap<>();
        final Map<String, Integer> tradeSpent = new LinkedHashMap<>();
        /** Blocks each carried tool still breaks; an item with no entry has no known limit. */
        final Map<String, Integer> toolBlocks = new LinkedHashMap<>();
        /** Suppresses optional tool upgrades while a tool's own craft chain is being simulated. */
        boolean noToolUpgrade;

        Sim copy() {
            Sim copy = new Sim();
            copy.items.putAll(items);
            copy.containers.putAll(containers);
            copy.groundItems.putAll(groundItems);
            copy.reserved.addAll(reserved);
            copy.reservedSites.addAll(reservedSites);
            copy.siteBlocks.putAll(siteBlocks);
            copy.searchReserved.addAll(searchReserved);
            copy.mineBudget.putAll(mineBudget);
            copy.tradeSpent.putAll(tradeSpent);
            copy.toolBlocks.putAll(toolBlocks);
            copy.noToolUpgrade = noToolUpgrade;
            return copy;
        }

        void adopt(Sim other) {
            items.clear();
            items.putAll(other.items);
            containers.clear();
            containers.putAll(other.containers);
            groundItems.clear();
            groundItems.putAll(other.groundItems);
            reserved.clear();
            reserved.addAll(other.reserved);
            reservedSites.clear();
            reservedSites.addAll(other.reservedSites);
            siteBlocks.clear();
            siteBlocks.putAll(other.siteBlocks);
            searchReserved.clear();
            searchReserved.addAll(other.searchReserved);
            mineBudget.clear();
            mineBudget.putAll(other.mineBudget);
            tradeSpent.clear();
            tradeSpent.putAll(other.tradeSpent);
            toolBlocks.clear();
            toolBlocks.putAll(other.toolBlocks);
            noToolUpgrade = other.noToolUpgrade;
        }

        int available(String item) {
            return reserved.contains(item) ? 0 : items.getOrDefault(item, 0);
        }

        int take(String item, int qty) {
            int available = available(item);
            int taken = Math.min(available, qty);
            if (taken > 0) {
                int left = available - taken;
                if (left == 0) {
                    items.remove(item);
                } else {
                    items.put(item, left);
                }
            }
            return taken;
        }

        void add(String item, int qty) {
            if (qty > 0 && !item.isEmpty()) {
                items.merge(item, qty, Integer::sum);
            }
        }
    }

    /** Steps and missing items produced while obtaining something, with the search cost used to rank them. */
    private static final class Attempt {
        final List<ObtainStep> steps = new ArrayList<>();
        final Map<String, Integer> missing = new LinkedHashMap<>();
        int cost;
        boolean conditional;

        boolean ok() {
            return missing.isEmpty();
        }

        void add(ObtainStep step) {
            steps.add(step);
        }

        void merge(Attempt other) {
            steps.addAll(other.steps);
            other.missing.forEach((item, qty) -> missing.merge(item, qty, Integer::sum));
            cost += other.cost;
            conditional |= other.conditional;
        }
    }

    private interface Provider {
        int capacity(Sim sim, int want);

        Candidate take(Search search, Sim sim, int want, int depth, Set<String> path, boolean emitCraft);
    }

    private record Candidate(
            Provider provider,
            Attempt attempt,
            Sim sim,
            int supplied,
            ResourceCandidate resource,
            int estimatedSupply) {
        Candidate(Provider provider, Attempt attempt, Sim sim, int supplied) {
            this(provider, attempt, sim, supplied, null, supplied);
        }

        int cost() {
            return attempt.cost;
        }
    }

    private static final class Search {
        private final RecipeBook book;
        private final SourceBook sources;
        private final WorldFacts world;
        private final TradingContext trading;
        private final int maxEvaluations;
        private final int maxCopies;
        private final boolean optionalPreparation;
        private int evaluations;
        private int copies;
        /** Candidate providers actually simulated, one per inventory copy handed to a provider's {@code take}. */
        private int providers;
        /** The pass hit a work cap before it could decide; its {@code missing} is not proof the item is absent. */
        private boolean limited;

        Search(
                RecipeBook book,
                SourceBook sources,
                WorldFacts world,
                TradingContext trading,
                int maxEvaluations,
                int maxCopies,
                boolean optionalPreparation) {
            this.book = book;
            this.sources = sources;
            this.world = world;
            this.trading = trading;
            this.maxEvaluations = maxEvaluations;
            this.maxCopies = maxCopies;
            this.optionalPreparation = optionalPreparation;
        }

        /**
         * A working copy of the simulated inventory, counted against this pass's budget. Returns null once the budget
         * is spent: the caller stops exploring further candidates instead of paying for the copy.
         */
        private Sim copyFor(Sim sim) {
            if (copies >= maxCopies) {
                limited = true;
                return null;
            }
            copies++;
            return sim.copy();
        }

        /**
         * Obtains {@code qty} of {@code item} from {@code sim}. A craft step of this call is emitted only when
         * {@code emitCraft} is true: the ingredient recursion of a craft leaves its purely crafting
         * intermediates to the crafting task. {@code allowExplore} is the policy of the whole pass and every
         * nested decision — ingredient, tool, station and fuel — inherits it, so a local-only comparison cannot
         * bootstrap an exploration-dependent chain.
         */
        Attempt need(
                String item, int qty, int depth, Set<String> path, Sim sim, boolean emitCraft, boolean allowExplore) {
            Attempt total = new Attempt();
            qty -= sim.take(item, qty);
            if (qty <= 0) {
                return total;
            }
            if (evaluations >= maxEvaluations) {
                limited = true;
                total.missing.merge(item, qty, Integer::sum);
                return total;
            }
            evaluations++;
            if (depth > MAX_DEPTH || path.contains(item)) {
                total.missing.merge(item, qty, Integer::sum);
                return total;
            }
            Set<String> nextPath = new LinkedHashSet<>(path);
            nextPath.add(item);
            List<Provider> pool = new ArrayList<>(providers(item, sim, allowExplore));
            boolean ore = OreDepths.depthFor(item).isPresent();
            while (qty > 0) {
                Candidate best = null;
                Candidate knownOre = null;
                for (Provider provider : pool) {
                    int capacity = Math.min(provider.capacity(sim, qty), qty);
                    if (capacity <= 0) {
                        continue;
                    }
                    Sim copy = copyFor(sim);
                    if (copy == null) {
                        total.missing.merge(item, qty, Integer::sum);
                        return total;
                    }
                    providers++;
                    Candidate candidate = provider.take(this, copy, capacity, depth, nextPath, emitCraft);
                    if (candidate == null || (candidate.supplied() <= 0 && !candidate.attempt().conditional)) {
                        continue;
                    }
                    if (best == null || cheaper(candidate, best)) {
                        best = candidate;
                    }
                    if (ore && knownOreSource(provider) && (knownOre == null || cheaper(candidate, knownOre))) {
                        knownOre = candidate;
                    }
                }
                // A speculative yield is not a reason to leave confirmed ore behind, even if it supplies only
                // part of this order. A refused local route may still lose to a different source on the next pass.
                if (knownOre != null && best != null && best.provider() instanceof MineProvider mine && mine.explore) {
                    best = knownOre;
                }
                if (best == null) {
                    total.missing.merge(item, qty, Integer::sum);
                    return total;
                }
                sim.adopt(best.sim());
                total.merge(best.attempt());
                if (best.attempt().conditional) {
                    total.conditional = true;
                    if (total.missing.isEmpty()) total.missing.merge(item, qty, Integer::sum);
                    return total;
                }
                qty -= best.supplied();
                pool.remove(best.provider());
            }
            return total;
        }

        private static boolean knownOreSource(Provider provider) {
            return provider instanceof VisitProvider
                    || (provider instanceof MineProvider mine && !mine.explore && !mine.hinted && mine.failures == 0);
        }

        private static boolean cheaper(Candidate candidate, Candidate best) {
            boolean candidateConditional = candidate.attempt().conditional;
            boolean bestConditional = best.attempt().conditional;
            if (candidateConditional != bestConditional) {
                if (candidate.cost() != best.cost()) return candidate.cost() < best.cost();
                return !candidateConditional;
            }
            if (candidateConditional) {
                ObtainStep.VisitResource a = firstVisit(candidate.attempt());
                ObtainStep.VisitResource b = firstVisit(best.attempt());
                if (candidate.resource() != null && best.resource() != null) {
                    int evidence = ResourceCandidateRanker.compareApproachEvidence(
                            candidate.resource().approachEvidence(),
                            best.resource().approachEvidence());
                    if (evidence != 0) return evidence < 0;
                    if (candidate.estimatedSupply() != best.estimatedSupply())
                        return candidate.estimatedSupply() > best.estimatedSupply();
                    int tool = ResourceCandidateRanker.compareToolReadiness(
                            candidate.resource().toolReadiness(),
                            best.resource().toolReadiness());
                    if (tool != 0) return tool < 0;
                }
                if (candidate.cost() != best.cost()) return candidate.cost() < best.cost();
                if (a != null && b != null) {
                    int site = Long.compare(a.siteId(), b.siteId());
                    if (site != 0) return site < 0;
                    return a.block().compareTo(b.block()) < 0;
                }
                return false;
            }
            long candidateUnit = unitCost(candidate);
            long bestUnit = unitCost(best);
            if (candidateUnit != bestUnit) {
                return candidateUnit < bestUnit;
            }
            if (candidate.cost() != best.cost()) {
                return candidate.cost() < best.cost();
            }
            if (candidate.attempt().steps.size() != best.attempt().steps.size()) {
                return candidate.attempt().steps.size() < best.attempt().steps.size();
            }
            return false;
        }

        /** Cost per supplied item; a conditional trip reports the whole trip, so its estimate supply anchors it. */
        private static long unitCost(Candidate candidate) {
            long supplied = candidate.supplied() > 0 ? candidate.supplied() : Math.max(1, candidate.estimatedSupply());
            return (long) candidate.cost() * 1000 / Math.max(1, supplied);
        }

        private static ObtainStep.VisitResource firstVisit(Attempt attempt) {
            return attempt.steps.stream()
                    .filter(ObtainStep.VisitResource.class::isInstance)
                    .map(ObtainStep.VisitResource.class::cast)
                    .findFirst()
                    .orElse(null);
        }

        private List<Provider> providers(String item, Sim sim, boolean allowExplore) {
            List<Provider> providers = new ArrayList<>();
            if (sim.containers.getOrDefault(item, 0) > 0) {
                providers.add(new ContainerProvider(item));
            }
            // An eligible pile of the item already on the ground is the cheapest source: it costs a walk, not a
            // mine or a craft, and it revises itself when the drop is gone or stolen.
            if (sim.groundItems.getOrDefault(item, 0) > 0) {
                providers.add(new PickupProvider(item));
            }
            // On 2026-11-07 a real `obtain_items minecraft:cobblestone` planned
            // `cobblestone_from_stone_stonecutting` and believed it could craft the stonecutter that
            // recipe needs, then failed against a world without one. A recipe whose station is not
            // here must not compete with mining the block itself; a station that is already here keeps
            // the recipe in the pool and the cost ranking decides, so carrying stone beside a placed
            // stonecutter still crafts.
            List<Provider> mines = mineProviders(item, allowExplore);
            boolean mineReachable = !mines.isEmpty();
            for (Recipe recipe : book.producing(item)) {
                if (mineReachable && !stationUsable(recipe, sim)) {
                    continue;
                }
                if (recipe.station().isCooking()) {
                    providers.add(new SmeltProvider(recipe, allowExplore));
                } else {
                    providers.add(new CraftProvider(recipe, allowExplore));
                }
            }
            providers.addAll(mines);
            for (Source source : sources.sourcesOf(item)) {
                switch (source) {
                    case Source.Mine ignored -> {
                        // Collected before the recipes: a reachable mine source hides a recipe whose
                        // station is not here.
                    }
                    case Source.Hunt hunt -> providers.add(new HuntProvider(hunt));
                    case Source.Harvest harvest -> providers.add(new HarvestProvider(harvest));
                    case Source.Shear shear -> providers.add(new ShearProvider(shear, allowExplore));
                    case Source.Milk milk -> providers.add(new MilkProvider(item, milk, allowExplore));
                }
            }
            if (trading != null && neutralItem(item)) {
                TradeQuery query = new TradeQuery(TradeQuery.Direction.BUY, item, "{}", TradeQuery.MAX_RESULTS);
                TradeBudget budget = remainingBudget(sim);
                if (budget == null) return providers;
                TradePlan plan = TradePlanner.plan(
                        query,
                        TradeItem.MAX_COUNT,
                        trading.traders(),
                        sim.items,
                        budget,
                        trading.nowTick(),
                        false,
                        trading.pricingActor());
                for (TradePlan.Fill fill : plan.fills()) {
                    TraderRecord trader = trading.traders().stream()
                            .filter(value -> value.id().equals(fill.trader()))
                            .findFirst()
                            .orElse(null);
                    var offer = trader == null
                            ? null
                            : trader.offers().stream()
                                    .filter(value -> value.ref().equals(fill.offerRef()))
                                    .findFirst()
                                    .orElse(null);
                    if (offer == null
                            || !neutralItem(offer.output().itemId())
                            || !offer.output().componentsJson().equals("{}")
                            || offer.effectiveInputs().stream()
                                    .anyMatch(cost -> cost.itemId().equals(item))) continue;
                    providers.add(new TradeProvider(item, fill, offer));
                }
                for (java.util.UUID traderId : plan.needsInspection())
                    providers.add(new InspectTraderProvider(traderId));
            }
            return providers;
        }

        /** Mine and visit providers for {@code item}; empty when no mine source is reachable right now. */
        private List<Provider> mineProviders(String item, boolean allowExplore) {
            List<Provider> providers = new ArrayList<>();
            List<Source> itemSources = sources.sourcesOf(item);
            Set<String> oreFamily =
                    allowExplore && world.exploreAllowed() ? sharedOreSources(item, itemSources) : Set.of();
            boolean offeredOreSearch = false;
            for (Source source : itemSources) {
                if (!(source instanceof Source.Mine mine)) {
                    continue;
                }
                // A search for the item's own block is a proxy for the item itself; when a real source block (stone
                // for cobblestone) is known, exploring for the self block only repeats the same ground under a
                // different name and doubles the work.
                boolean selfSourceWithAlternative = mine.block().equals(item)
                        && itemSources.stream()
                                .anyMatch(other -> other instanceof Source.Mine otherMine
                                        && !otherMine.block().equals(mine.block()));
                // A source that already failed costs more, so another valid recipe member wins the comparison. It is
                // never removed: a search that found nothing is not proof the block is absent, and a transient route
                // failure must not make the only route to the item unplannable.
                int failures = world.attemptedSources().getOrDefault(mine.block(), 0);
                boolean hinted = world.hintedSources().contains(mine.block());
                if (world.blocksNearby().getOrDefault(mine.block(), 0) > 0 || hinted) {
                    providers.add(new MineProvider(
                            item,
                            mine,
                            false,
                            failures,
                            allowExplore,
                            hinted && world.blocksNearby().getOrDefault(mine.block(), 0) <= 0));
                }
                if (allowExplore && world.exploreAllowed() && mine.searchable()) {
                    world.resourceCandidates().stream()
                            .filter(candidate -> !candidate.visibleNow()
                                    && candidate.blockId().equals(mine.block()))
                            .filter(candidate -> !world.excludedSiteIds().contains(candidate.siteId()))
                            // A site this acquisition already verified present must not be visited again; the next
                            // plan mines the block it proved or explores elsewhere.
                            .filter(candidate -> !world.verifiedSiteIds().contains(candidate.siteId()))
                            .sorted(ResourceCandidateRanker.comparator())
                            .forEach(candidate -> providers.add(new VisitProvider(item, mine, candidate)));
                }
                if (allowExplore && world.exploreAllowed() && explorable(mine) && !selfSourceWithAlternative) {
                    boolean hasRememberedSite = world.resourceCandidates().stream()
                            .anyMatch(candidate -> !candidate.visibleNow()
                                    && candidate.blockId().equals(mine.block())
                                    && !world.excludedSiteIds().contains(candidate.siteId())
                                    && !world.verifiedSiteIds().contains(candidate.siteId()));
                    if (!hasRememberedSite) {
                        if (oreFamily.contains(mine.block())) {
                            if (!offeredOreSearch) {
                                providers.add(new MineProvider(
                                        item,
                                        mine,
                                        true,
                                        world.attemptedSources().getOrDefault(item, 0),
                                        allowExplore,
                                        false,
                                        item));
                                offeredOreSearch = true;
                            }
                        } else {
                            providers.add(new MineProvider(item, mine, true, failures, allowExplore));
                        }
                    }
                }
            }
            return providers;
        }

        /** Ore variants that supply one item are one discovery target, but remain distinct extraction sources. */
        private Set<String> sharedOreSources(String item, List<Source> itemSources) {
            if (OreDepths.depthFor(item).isEmpty()) return Set.of();
            Set<String> blocks = new LinkedHashSet<>();
            for (Source source : itemSources) {
                if (!(source instanceof Source.Mine mine) || mine.surface() || !explorable(mine)) return Set.of();
                blocks.add(mine.block());
            }
            return blocks.size() > 1
                            && ResourceFamily.ofBlocks(blocks)
                                    .filter(item::equals)
                                    .isPresent()
                    ? blocks
                    : Set.of();
        }

        private TradeBudget remainingBudget(Sim sim) {
            var caps = new LinkedHashMap<String, Integer>();
            trading.budget().inputCaps().forEach((id, cap) -> {
                int left = Math.max(0, cap - sim.tradeSpent.getOrDefault(id, 0));
                if (left > 0) caps.put(id, left);
            });
            if (caps.isEmpty()) return null;
            var reserves = new LinkedHashMap<String, Integer>();
            trading.budget().reserves().forEach((id, amount) -> {
                if (caps.containsKey(id)) reserves.put(id, amount);
            });
            var unit = new LinkedHashMap<String, Integer>();
            trading.budget().maxUnitCosts().forEach((id, amount) -> {
                if (caps.containsKey(id)) unit.put(id, amount);
            });
            return new TradeBudget(caps, reserves, unit);
        }

        private static boolean neutralItem(String id) {
            return id != null && !id.isBlank();
        }

        private final class TradeProvider implements Provider {
            private final String item;
            private final TradePlan.Fill fill;
            private final dev.friendai.features.trading.TradeOffer offer;

            TradeProvider(String item, TradePlan.Fill fill, dev.friendai.features.trading.TradeOffer offer) {
                this.item = item;
                this.fill = fill;
                this.offer = offer;
            }

            @Override
            public int capacity(Sim sim, int want) {
                return Math.min(want, Math.multiplyExact(offer.output().count(), fill.repeats()));
            }

            @Override
            public Candidate take(Search search, Sim sim, int want, int depth, Set<String> path, boolean emitCraft) {
                int repeats = Math.min(
                        fill.repeats(),
                        (want + offer.output().count() - 1) / offer.output().count());
                var working = copyFor(sim);
                if (working == null) {
                    return null;
                }
                Attempt attempt = new Attempt();
                for (var input : offer.effectiveInputs()) {
                    int total = Math.multiplyExact(input.count(), repeats);
                    if (working.take(input.itemId(), total) != total) return null;
                    working.tradeSpent.merge(input.itemId(), total, Math::addExact);
                }
                int output = Math.multiplyExact(offer.output().count(), repeats);
                working.add(item, output);
                attempt.add(new ObtainStep.Trade(
                        fill.trader(), fill.offerRef(), fill.revision(), repeats, trading.scopeId()));
                attempt.cost = 10 + repeats;
                attempt.cost +=
                        world.attemptedSources().getOrDefault(offer.ref(), 0) * AcquisitionAttempts.PENALTY_PER_FAILURE;
                return new Candidate(this, attempt, working, Math.min(want, output));
            }
        }

        private final class InspectTraderProvider implements Provider {
            private final java.util.UUID trader;

            InspectTraderProvider(java.util.UUID trader) {
                this.trader = trader;
            }

            @Override
            public int capacity(Sim sim, int want) {
                return want;
            }

            @Override
            public Candidate take(Search search, Sim sim, int want, int depth, Set<String> path, boolean emitCraft) {
                Attempt attempt = new Attempt();
                attempt.add(new ObtainStep.InspectTrader(trader));
                attempt.conditional = true;
                Sim working = copyFor(sim);
                if (working == null) {
                    return null;
                }
                return new Candidate(this, attempt, working, 0);
            }
        }

        /**
         * The route cost of a local mine: the walk to the nearby block and back (a block already beside the companion
         * is nearly free), the break time at its tool, and the detour a nearly worn tool adds.
         */
        private int localRouteCost(Sim sim, Source.Mine source, int blocks) {
            return localRouteCost(sim, source, blocks, source.tool());
        }

        private int localRouteCost(Sim sim, Source.Mine source, int blocks, ToolNeed tool) {
            double distance = world.nearestBlockDistance().getOrDefault(source.block(), 0.0);
            long route = RouteCost.travelled(new RouteCost.Leg(distance, blocks, tool, true), source.perBlock())
                    + RouteCost.exposure(distance, world.dark(), source.surface());
            long wear = toolWearCost(sim, tool, blocks);
            return (int) Math.min(Integer.MAX_VALUE, route + wear);
        }

        /** Durability cost of a tool across this many blocks: missing or worn tools add a detour or spare penalty. */
        private long toolWearCost(Sim sim, ToolNeed tool, int blocks) {
            int remaining = 0;
            boolean spare = false;
            boolean measured = false;
            for (Map.Entry<String, Integer> entry : sim.toolBlocks.entrySet()) {
                if (sim.items.getOrDefault(entry.getKey(), 0) <= 0) continue;
                if (!tool.satisfiedBy(sources.toolOf(entry.getKey()))) continue;
                if (measured) spare = true;
                remaining = Math.max(remaining, entry.getValue());
                measured = true;
            }
            return measured
                    ? RouteCost.toolWear(blocks, RouteCost.breakTicks(tool), remaining, spare)
                    : RouteCost.toolWear(blocks, RouteCost.breakTicks(tool), -1, false);
        }

        /**
         * The cheap tool a hand-gatherable block would benefit from: an axe for wood, a shovel for soft ground. A block
         * with no such cheap tool keeps plain hand gathering.
         */
        private static ToolNeed handToolFor(String block) {
            if (block == null || block.isBlank()) return null;
            int separator = block.indexOf(':');
            String path = (separator < 0 ? block : block.substring(separator + 1)).toLowerCase(java.util.Locale.ROOT);
            if (path.endsWith("_log")
                    || path.endsWith("_wood")
                    || path.endsWith("_stem")
                    || path.endsWith("_hyphae")
                    || path.equals("bamboo_block")
                    || path.equals("stripped_bamboo_block")) {
                return new ToolNeed(ToolKind.AXE, Tier.WOOD);
            }
            if (path.equals("dirt")
                    || path.equals("coarse_dirt")
                    || path.equals("rooted_dirt")
                    || path.equals("grass_block")
                    || path.equals("podzol")
                    || path.equals("mycelium")
                    || path.equals("dirt_path")
                    || path.equals("sand")
                    || path.equals("red_sand")
                    || path.equals("gravel")
                    || path.equals("clay")
                    || path.equals("soul_sand")
                    || path.equals("soul_soil")
                    || path.equals("mud")) {
                return new ToolNeed(ToolKind.SHOVEL, Tier.WOOD);
            }
            return null;
        }

        private boolean hasCarriedTool(Sim sim, ToolNeed need) {
            for (Map.Entry<String, Integer> entry : sim.items.entrySet()) {
                if (entry.getValue() == null || entry.getValue() <= 0 || sim.reserved.contains(entry.getKey())) {
                    continue;
                }
                if (need.satisfiedBy(sources.toolOf(entry.getKey()))) return true;
            }
            return false;
        }

        /** An optional upgrade must not detour through crafting an auxiliary station (such as a stonecutter). */
        private boolean craftsStation(Attempt attempt) {
            for (ObtainStep step : attempt.steps) {
                if (!(step instanceof ObtainStep.Craft craft)) continue;
                for (Station station : Station.values()) {
                    String stationItem = book.stationItem(station);
                    if (stationItem != null && stationItem.equals(craft.item())) return true;
                }
            }
            return false;
        }

        private boolean explorable(Source.Mine mine) {
            if (!mine.searchable()) {
                return false;
            }
            if (mine.surface()) {
                return true;
            }
            return world.dimensionHasOre();
        }

        /**
         * Uses up to {@code blocks} of the carried tools' remaining life, best first, and reports how many it covered.
         * A tool the scanner never measured has no known limit and covers the rest at once. A tool the plan itself
         * obtained is reserved (so no craft eats it) but its remaining charges are still spendable by later steps.
         */
        private int takeToolCharges(Sim sim, ToolNeed need, int blocks) {
            if (need.kind() == ToolKind.HAND) {
                return blocks;
            }
            List<String> tools = new ArrayList<>();
            for (Map.Entry<String, Integer> entry : sim.items.entrySet()) {
                boolean spendable =
                        !sim.reserved.contains(entry.getKey()) || sim.toolBlocks.containsKey(entry.getKey());
                if (entry.getValue() > 0 && spendable && need.satisfiedBy(sources.toolOf(entry.getKey()))) {
                    tools.add(entry.getKey());
                }
            }
            tools.sort(java.util.Comparator.comparingInt(id -> sim.toolBlocks.getOrDefault(id, Integer.MAX_VALUE)));
            int taken = 0;
            for (String id : tools) {
                if (taken >= blocks) break;
                Integer charges = sim.toolBlocks.get(id);
                if (charges == null) return blocks;
                if (charges <= 0) continue;
                int use = Math.min(charges, blocks - taken);
                taken += use;
                int left = charges - use;
                if (left <= 0) {
                    // The stack is spent: the tool must leave the simulation too, or the replacement it now needs
                    // would be answered by the very tool that has no life left.
                    sim.toolBlocks.remove(id);
                    sim.items.remove(id);
                } else {
                    sim.toolBlocks.put(id, left);
                }
            }
            return taken;
        }

        /**
         * Makes sure the tool can break {@code blocks} of blocks, counting what the carried tools have left and
         * planning a replacement — or as many as the job needs, up to {@link ToolCharge#MAX_PLANNED_TOOLS} — when
         * they cannot. A nearly worn pickaxe no longer looks ready for a long ore job.
         */
        private boolean ensureTool(
                ToolNeed need,
                int blocks,
                int depth,
                Set<String> path,
                Sim sim,
                Attempt attempt,
                boolean allowExplore) {
            int wanted = Math.max(1, blocks);
            int covered = takeToolCharges(sim, need, wanted);
            if (covered >= wanted) {
                return true;
            }
            String item = sources.toolItem(need)
                    .or(() -> Optional.ofNullable(need.vanillaItem()))
                    .orElse(null);
            if (item == null) {
                return false;
            }
            int remaining = Math.max(1, wanted - covered);
            int perTool = ToolCharge.perTool(need);
            int tools = perTool <= 0
                    ? 1
                    : Math.min(ToolCharge.MAX_PLANNED_TOOLS, Math.max(1, (remaining + perTool - 1) / perTool));
            // A tool is its own chain: a gold trip may need an iron pickaxe whose chain is as long as any
            // other, and the shared path already guards real cycles.
            Attempt tool = need(item, tools, 0, path, sim, true, allowExplore);
            if (tool.conditional) {
                attempt.merge(tool);
                return false;
            }
            if (!tool.ok()) {
                return false;
            }
            attempt.merge(tool);
            sim.add(item, tools);
            // A freshly planned tool is reserved against this same chain crafting it again, yet its charges must
            // cover later mining steps of this plan: one crafted pickaxe that breaks ore and coal is not "missing".
            sim.reserved.add(item);
            if (perTool > 0) sim.toolBlocks.put(item, tools * perTool);
            return true;
        }

        /** Makes sure a station is usable: nearby, carried, or planned and then reserved. */
        private boolean ensureStation(
                Station station, int depth, Set<String> path, Sim sim, Attempt attempt, boolean allowExplore) {
            if (station == Station.INVENTORY || stationNearby(station)) {
                return true;
            }
            String item = book.stationItem(station);
            if (item == null) {
                return false;
            }
            if (sim.reserved.contains(item) || sim.available(item) > 0) {
                sim.reserved.add(item);
                return true;
            }
            Attempt planned = craftable(item, 1, 0, path, sim, allowExplore);
            if (!planned.ok() && !planned.conditional) {
                return false;
            }
            attempt.merge(planned);
            sim.add(item, 1);
            sim.reserved.add(item);
            return true;
        }

        /**
         * Obtains a station item by crafting or carrying it, never by mining a placed one: a table taken from
         * the world is infrastructure the rest of the plan is counting on.
         */
        private Attempt craftable(String item, int qty, int depth, Set<String> path, Sim sim, boolean allowExplore) {
            Attempt total = new Attempt();
            qty -= sim.take(item, qty);
            if (qty <= 0) {
                return total;
            }
            if (depth > MAX_DEPTH || path.contains(item)) {
                total.missing.merge(item, qty, Integer::sum);
                return total;
            }
            Set<String> nextPath = new LinkedHashSet<>(path);
            nextPath.add(item);
            Attempt best = null;
            Sim bestSim = null;
            for (Recipe recipe : book.producing(item)) {
                if (recipe.station().isCooking()) {
                    continue;
                }
                Sim copy = copyFor(sim);
                if (copy == null) {
                    total.missing.merge(item, qty, Integer::sum);
                    break;
                }
                providers++;
                Candidate candidate =
                        new CraftProvider(recipe, allowExplore).take(this, copy, qty, depth, nextPath, true);
                if (candidate != null
                        && (candidate.supplied() > 0 || candidate.attempt().conditional)
                        && (best == null || candidate.attempt().cost < best.cost)) {
                    best = candidate.attempt();
                    bestSim = copy;
                }
            }
            if (best == null) {
                total.missing.merge(item, qty, Integer::sum);
                return total;
            }
            sim.adopt(bestSim);
            return best;
        }

        /**
         * True when the recipe can be worked where the companion stands: hand crafting, its station placed
         * nearby, or the station item carried — the same availability {@code CraftPlanner.ensureStation}
         * offers the batch layer, so the two do not disagree about a furnace in the bag.
         */
        private boolean stationUsable(Recipe recipe, Sim sim) {
            Station station = recipe.station();
            if (station == Station.INVENTORY || stationNearby(station)) {
                return true;
            }
            String item = book.stationItem(station);
            return item != null && (sim.reserved.contains(item) || sim.available(item) > 0);
        }

        /** {@code WorldScan} stores {@link Station#noun()} in {@code stationsNearby}; enum names never appear. */
        private boolean stationNearby(Station station) {
            return world.stationsNearby().contains(station.noun());
        }

        /**
         * Plans enough fuel for the recipe's real duration: each candidate is budgeted by how long one of it burns
         * when the world scan knew that, else by the conservative one-item-per-eight-inputs estimate. A campfire
         * needs no fuel at all, and a fuel the runtime knows but the legacy list does not is still a candidate.
         */
        private boolean addFuel(
                Sim sim, Attempt attempt, Recipe recipe, int times, int depth, Set<String> path, boolean allowExplore) {
            if (recipe.station() == Station.CAMPFIRE) {
                return true;
            }
            int fallback = Math.max(1, (times + 7) / 8);
            int ticks = (int) Math.min(Integer.MAX_VALUE, (long) times * Math.max(0, recipe.cookTicks()));
            Map<String, Integer> burn = world.fuelBurnTicks();
            java.util.List<String> candidates = new java.util.ArrayList<>(FUELS);
            // A fuel the runtime knows is a candidate when it is already within reach; every known fuel would
            // multiply the search for nothing when none of it can be obtained.
            burn.keySet().stream()
                    .filter(id -> !candidates.contains(id))
                    .filter(id ->
                            sim.available(id) > 0 || world.containerItems().getOrDefault(id, 0) > 0)
                    .sorted()
                    .forEach(candidates::add);
            if (optionalPreparation) {
                // In a small readiness pass, do not spend the fuel budget simulating absent planks before using
                // a carried log. The first adequate stack is the existing order's first zero-cost candidate.
                for (String fuel : candidates) {
                    int count = fuelCount(burn.getOrDefault(fuel, 0), ticks, fallback);
                    if (sim.available(fuel) >= count) {
                        sim.take(fuel, count);
                        return true;
                    }
                }
            }
            Attempt best = null;
            Sim bestSim = null;
            for (String fuel : candidates) {
                int count = fuelCount(burn.getOrDefault(fuel, 0), ticks, fallback);
                Sim copy = copyFor(sim);
                if (copy == null) {
                    break;
                }
                Attempt planned = need(fuel, count, depth + 1, path, copy, true, allowExplore);
                if ((planned.ok() || planned.conditional) && (best == null || planned.cost < best.cost)) {
                    best = planned;
                    bestSim = copy;
                }
            }
            if (best == null) {
                return false;
            }
            attempt.merge(best);
            sim.adopt(bestSim);
            return true;
        }

        private static int fuelCount(int burnTicks, int cookTicks, int fallback) {
            return burnTicks > 0 && cookTicks > 0 ? Math.max(1, (cookTicks + burnTicks - 1) / burnTicks) : fallback;
        }

        private static String firstCarried(Ingredient ingredient, Sim sim) {
            for (String id : ingredient.items()) {
                if (sim.available(id) > 0) {
                    return id;
                }
            }
            return null;
        }

        private boolean fillIngredient(
                Ingredient ingredient,
                int qty,
                int depth,
                Set<String> path,
                Sim sim,
                Attempt attempt,
                boolean allowExplore) {
            for (String id : ingredient.items()) {
                if (sim.available(id) > 0) {
                    qty -= sim.take(id, qty);
                    if (qty == 0) {
                        return true;
                    }
                }
            }
            Choice best = bestIngredient(ingredient, qty, depth, path, sim, false);
            if (best != null) {
                attempt.merge(best.attempt);
                sim.adopt(best.sim);
                return !best.attempt.conditional;
            }
            Optional<String> family = IngredientFamilies.searchTag(ingredient);
            if (allowExplore && world.exploreAllowed() && family.isPresent()) {
                if (sim.searchReserved.add(family.get())) {
                    attempt.add(new ObtainStep.Explore(family.get(), false, 0));
                    attempt.cost += 20;
                }
                return true;
            }
            if (!allowExplore) {
                return false;
            }
            best = bestIngredient(ingredient, qty, depth, path, sim, true);
            if (best == null) {
                return false;
            }
            attempt.merge(best.attempt);
            sim.adopt(best.sim);
            return !best.attempt.conditional;
        }

        private Choice bestIngredient(
                Ingredient ingredient, int qty, int depth, Set<String> path, Sim sim, boolean allowExplore) {
            Choice best = null;
            for (String id : ingredient.items()) {
                Sim copy = copyFor(sim);
                if (copy == null) {
                    return best;
                }
                Attempt planned = need(id, qty, depth + 1, path, copy, false, allowExplore);
                if (!planned.ok() && !planned.conditional) {
                    continue;
                }
                if (best == null || betterIngredient(planned, best.attempt)) {
                    best = new Choice(planned, copy);
                }
            }
            return best;
        }

        private static boolean betterIngredient(Attempt candidate, Attempt best) {
            if (candidate.conditional != best.conditional) {
                if (candidate.cost != best.cost) return candidate.cost < best.cost;
                return !candidate.conditional;
            }
            if (candidate.cost != best.cost) return candidate.cost < best.cost;
            if (candidate.steps.size() != best.steps.size()) return candidate.steps.size() < best.steps.size();
            return false;
        }

        private record Choice(Attempt attempt, Sim sim) {}

        private final class ContainerProvider implements Provider {
            private final String item;

            ContainerProvider(String item) {
                this.item = item;
            }

            @Override
            public int capacity(Sim sim, int want) {
                return Math.min(want, sim.containers.getOrDefault(item, 0));
            }

            @Override
            public Candidate take(Search search, Sim sim, int want, int depth, Set<String> path, boolean emitCraft) {
                int taken = Math.min(want, sim.containers.getOrDefault(item, 0));
                if (taken <= 0) {
                    return null;
                }
                int left = sim.containers.get(item) - taken;
                if (left <= 0) {
                    sim.containers.remove(item);
                } else {
                    sim.containers.put(item, left);
                }
                Attempt attempt = new Attempt();
                attempt.add(new ObtainStep.Take(item, taken));
                attempt.cost += (taken + 63) / 64;
                return new Candidate(this, attempt, sim, taken);
            }
        }

        /**
         * Items already lying on the ground: the cheapest source, walked to and collected through the ordinary pickup
         * path. The simulated inventory loses that pile so a later step cannot claim it twice.
         */
        private final class PickupProvider implements Provider {
            private final String item;

            PickupProvider(String item) {
                this.item = item;
            }

            @Override
            public int capacity(Sim sim, int want) {
                return Math.min(want, sim.groundItems.getOrDefault(item, 0));
            }

            @Override
            public Candidate take(Search search, Sim sim, int want, int depth, Set<String> path, boolean emitCraft) {
                int picked = Math.min(want, sim.groundItems.getOrDefault(item, 0));
                if (picked <= 0) {
                    return null;
                }
                int left = sim.groundItems.get(item) - picked;
                if (left <= 0) {
                    sim.groundItems.remove(item);
                } else {
                    sim.groundItems.put(item, left);
                }
                Attempt attempt = new Attempt();
                attempt.add(new ObtainStep.Pickup(item, picked));
                // A short walk to a visible pile: cheaper than a mine, costlier than a container already in reach.
                attempt.cost += 1;
                return new Candidate(this, attempt, sim, picked);
            }
        }

        private final class CraftProvider implements Provider {
            private final Recipe recipe;
            private final boolean allowExplore;

            CraftProvider(Recipe recipe) {
                this(recipe, true);
            }

            CraftProvider(Recipe recipe, boolean allowExplore) {
                this.recipe = recipe;
                this.allowExplore = allowExplore;
            }

            @Override
            public int capacity(Sim sim, int want) {
                return want;
            }

            @Override
            public Candidate take(Search search, Sim sim, int want, int depth, Set<String> path, boolean emitCraft) {
                int times = (want + recipe.outputCount() - 1) / recipe.outputCount();
                // A recipe that hands a slot back between crafts (a bucket after each cake) can reuse it, so its
                // crafts are separate steps: the returned item exists before the next craft's ingredients are
                // obtained, and the plan buys the container once instead of once per craft.
                boolean splits = times > 1 && recipe.returnsAnything();
                Attempt attempt = new Attempt();
                // A split batch emits its crafts among the ingredient steps, so the station they need comes first.
                if (splits && !ensureStation(recipe.station(), depth, path, sim, attempt, allowExplore)) {
                    return null;
                }
                Map<Ingredient, Integer> slots = new LinkedHashMap<>();
                for (Ingredient ingredient : recipe.ingredients()) {
                    slots.merge(ingredient, 1, Integer::sum);
                }
                for (int craft = 0; craft < times; craft++) {
                    for (Map.Entry<Ingredient, Integer> slot : slots.entrySet()) {
                        if (!fillIngredient(slot.getKey(), slot.getValue(), depth, path, sim, attempt, allowExplore)) {
                            if (attempt.conditional) return new Candidate(this, attempt, sim, 0);
                            return null;
                        }
                    }
                    for (String returned : recipe.remainders()) {
                        sim.add(returned, 1);
                    }
                    if (emitCraft && splits) {
                        attempt.add(new ObtainStep.Craft(recipe.output(), recipe.outputCount()));
                    }
                }
                int leftover = times * recipe.outputCount() - want;
                if (!splits && !ensureStation(recipe.station(), depth, path, sim, attempt, allowExplore)) {
                    return null;
                }
                if (leftover > 0) {
                    sim.add(recipe.output(), leftover);
                }
                if (emitCraft && !splits) {
                    attempt.add(new ObtainStep.Craft(recipe.output(), want));
                }
                // A craft pays its station setup (zero when it already stands beside the companion) and the real
                // craft time, so a recipe whose station must be placed or fetched loses to one already at hand.
                attempt.cost += RouteCost.stationSetup(stationNearby(recipe.station())) + 2 * times;
                return new Candidate(this, attempt, sim, want);
            }
        }

        private final class SmeltProvider implements Provider {
            private final Recipe recipe;
            private final boolean allowExplore;

            SmeltProvider(Recipe recipe) {
                this(recipe, true);
            }

            SmeltProvider(Recipe recipe, boolean allowExplore) {
                this.recipe = recipe;
                this.allowExplore = allowExplore;
            }

            @Override
            public int capacity(Sim sim, int want) {
                return want;
            }

            @Override
            public Candidate take(Search search, Sim sim, int want, int depth, Set<String> path, boolean emitCraft) {
                int times = (want + recipe.outputCount() - 1) / recipe.outputCount();
                if (recipe.ingredients().isEmpty()) {
                    return null;
                }
                Ingredient input = recipe.ingredients().get(0);
                Attempt attempt = new Attempt();
                Attempt inputAttempt = new Attempt();
                String inputItem = null;
                Optional<String> family = IngredientFamilies.searchTag(input);
                boolean tag = input.label().startsWith("#");
                if (tag) {
                    // A carried member of the tag is used before any trip; the smelt step names the tag so any
                    // carried or found member is accepted. Only what is still missing is searched for as a family.
                    int carried = 0;
                    for (String id : input.items()) carried += sim.available(id);
                    if (carried >= times) {
                        int remaining = times;
                        for (String id : input.items()) {
                            if (remaining <= 0) break;
                            remaining -= sim.take(id, remaining);
                        }
                        inputItem = input.label();
                    } else if (allowExplore && world.exploreAllowed() && family.isPresent()) {
                        int remaining = times;
                        for (String id : input.items()) {
                            if (remaining <= 0) break;
                            remaining -= sim.take(id, remaining);
                        }
                        if (sim.searchReserved.add(family.get())) {
                            inputAttempt.add(new ObtainStep.Explore(family.get(), false, 0));
                            inputAttempt.cost += 20;
                        }
                        inputItem = input.label();
                    }
                }
                if (inputItem == null) {
                    for (String id : input.items()) {
                        Sim copy = copyFor(sim);
                        if (copy == null) {
                            break;
                        }
                        Attempt planned = need(id, times, depth + 1, path, copy, true, allowExplore);
                        if (planned.conditional) {
                            attempt.merge(planned);
                            sim.adopt(copy);
                            return new Candidate(this, attempt, sim, 0);
                        }
                        if (planned.ok()) {
                            inputAttempt = planned;
                            sim.adopt(copy);
                            inputItem = id;
                            break;
                        }
                    }
                }
                if (inputItem == null) {
                    return null;
                }
                Attempt fuelAttempt = new Attempt();
                if (!addFuel(sim, fuelAttempt, recipe, times, depth, path, allowExplore)) {
                    return null;
                }
                Attempt stationAttempt = new Attempt();
                if (!ensureStation(recipe.station(), depth, path, sim, stationAttempt, allowExplore)) {
                    return null;
                }
                if (tag) {
                    // A tag input may need a family search for wood: plan the station and its fuel before that trip,
                    // so the plan never sends the companion looking for logs before it has a way to cook them.
                    attempt.merge(stationAttempt);
                    attempt.merge(fuelAttempt);
                    attempt.merge(inputAttempt);
                } else {
                    attempt.merge(inputAttempt);
                    attempt.merge(fuelAttempt);
                    attempt.merge(stationAttempt);
                }
                int leftover = times * recipe.outputCount() - want;
                if (leftover > 0) {
                    sim.add(recipe.output(), leftover);
                }
                attempt.add(new ObtainStep.Smelt(inputItem, times, recipe.output()));
                // Cooking time plus the fuel it will burn: a fuel-hungry route stops tying a cheap one.
                attempt.cost += RouteCost.cooking(times, recipe.cookTicks(), fuelAttempt.steps.size() > 0);
                return new Candidate(this, attempt, sim, want);
            }
        }

        private static final ToolNeed STONE_SWORD = new ToolNeed(ToolKind.SWORD, Tier.STONE);
        private static final String TORCH = "minecraft:torch";
        private static final int TORCH_BATCH = 4;
        private static final int MAX_DEFENSIVE_PREP_STEPS = 4;
        private static final int MAX_LIGHTING_PREP_STEPS = 6;
        private static final int DEFENSIVE_PREP_EVALUATIONS = 48;
        private static final int DEFENSIVE_PREP_COPIES = 96;

        /** Prepare from local supplies without turning equipment into a second expedition. */
        private void prepareForDeepSearch(int depth, Set<String> path, Sim sim, Attempt attempt) {
            if (!hasUsableMeleeWeapon(sim)) {
                String sword = sources.toolItem(STONE_SWORD).orElseGet(STONE_SWORD::vanillaItem);
                if (prepareLocalSupply(sword, 1, MAX_DEFENSIVE_PREP_STEPS, depth, path, sim, attempt)) {
                    sim.toolBlocks.merge(sword, ToolCharge.perTool(STONE_SWORD), Integer::sum);
                }
            }
            if (sim.available(TORCH) == 0) {
                prepareLocalSupply(TORCH, TORCH_BATCH, MAX_LIGHTING_PREP_STEPS, depth, path, sim, attempt);
            }
        }

        private boolean prepareLocalSupply(
                String item, int count, int maxSteps, int depth, Set<String> path, Sim sim, Attempt attempt) {
            if (maxEvaluations - evaluations < 2 * DEFENSIVE_PREP_EVALUATIONS
                    || maxCopies - copies < 2 * DEFENSIVE_PREP_COPIES
                    || book.producing(item).isEmpty()) {
                return false;
            }
            // Optional preparation gets a small slice of this pass. Its own limit or missing ingredients must
            // not look like the ore search ran out of work or requires an expedition just to obtain supplies.
            Sim trial = copyFor(sim);
            boolean alreadyReserved = !trial.reserved.add(item);
            Search local =
                    new Search(book, sources, world, null, DEFENSIVE_PREP_EVALUATIONS, DEFENSIVE_PREP_COPIES, true);
            Attempt prep = local.need(item, count, depth, path, trial, true, false);
            evaluations += local.evaluations;
            copies += local.copies;
            providers += local.providers;
            if (local.limited || !prep.ok() || prep.conditional || prep.steps.size() > maxSteps) {
                return false;
            }
            if (!alreadyReserved) {
                trial.reserved.remove(item);
            }
            trial.add(item, count);
            sim.adopt(trial);
            attempt.merge(prep);
            return true;
        }

        private boolean hasUsableMeleeWeapon(Sim sim) {
            for (Map.Entry<String, Integer> entry : sim.items.entrySet()) {
                ToolNeed tool = sources.toolOf(entry.getKey());
                if (tool.kind() != ToolKind.SWORD
                        && (tool.kind() != ToolKind.AXE || tool.tier().compareTo(Tier.STONE) < 0)) {
                    continue;
                }
                // If each counted stack had only one use left, combat would refuse every one of them.
                if (sim.toolBlocks.getOrDefault(entry.getKey(), Integer.MAX_VALUE) > entry.getValue()) {
                    return true;
                }
            }
            return false;
        }

        private final class MineProvider implements Provider {
            private final String item;
            private final Source.Mine source;
            private final boolean explore;
            private final int failures;
            /** The policy of the pass that offered this mine, inherited by the tool it needs. */
            private final boolean allowExplore;
            /** True when the source block is known to exist in this dimension before any sighting. */
            private final boolean hinted;

            private final String searchResource;

            MineProvider(String item, Source.Mine source, boolean explore, int failures, boolean allowExplore) {
                this(item, source, explore, failures, allowExplore, false);
            }

            MineProvider(
                    String item,
                    Source.Mine source,
                    boolean explore,
                    int failures,
                    boolean allowExplore,
                    boolean hinted) {
                this(item, source, explore, failures, allowExplore, hinted, source.block());
            }

            MineProvider(
                    String item,
                    Source.Mine source,
                    boolean explore,
                    int failures,
                    boolean allowExplore,
                    boolean hinted,
                    String searchResource) {
                this.item = item;
                this.source = source;
                this.explore = explore;
                this.failures = failures;
                this.allowExplore = allowExplore;
                this.hinted = hinted;
                this.searchResource = searchResource;
            }

            @Override
            public int capacity(Sim sim, int want) {
                if (explore || hinted) {
                    return want;
                }
                int nearby = sim.mineBudget.getOrDefault(source.block(), 0);
                if (nearby <= 0) {
                    return 0;
                }
                return Math.min(want, Math.max(1, (int) Math.floor(nearby * source.perBlock())));
            }

            @Override
            public Candidate take(Search search, Sim sim, int want, int depth, Set<String> path, boolean emitCraft) {
                if (explore && !source.searchable()) {
                    return null;
                }
                int blocks = Math.max(1, (int) Math.ceil(want / source.perBlock()));
                boolean deepSearch =
                        explore && !source.surface() && OreDepths.depthFor(item).isPresent();
                int requiredToolBlocks = ToolCharge.required(blocks, explore);
                if (deepSearch) {
                    requiredToolBlocks =
                            Math.max(requiredToolBlocks, ExpeditionKitPolicy.Stage.MINE_DEEP.pickaxeDurability());
                }
                Attempt attempt = new Attempt();
                ToolNeed base = source.tool();
                Sim bestSim;
                Attempt bestAttempt;
                ToolNeed tool;
                long bestCost;
                if (base.kind() == ToolKind.HAND) {
                    bestSim = sim;
                    bestAttempt = attempt;
                    tool = base;
                    bestCost = localRouteCost(sim, source, blocks, base);
                } else {
                    Sim baseSim = sim.copy();
                    Attempt baseAttempt = new Attempt();
                    if (!ensureTool(base, requiredToolBlocks, depth, path, baseSim, baseAttempt, allowExplore)) {
                        if (baseAttempt.conditional) {
                            sim.adopt(baseSim);
                            return new Candidate(this, baseAttempt, sim, 0);
                        }
                        return null;
                    }
                    bestSim = baseSim;
                    bestAttempt = baseAttempt;
                    tool = base;
                    bestCost = (long) baseAttempt.cost + localRouteCost(baseSim, source, blocks, base);
                }
                if (!sim.noToolUpgrade && blocks >= OPTIONAL_TOOL_MIN_BLOCKS) {
                    // A substantial job can pay for a higher tier than the block requires: stone or iron
                    // breaks it faster, and a carried better tool is reused at its real speed instead of the
                    // minimum tier's. Each candidate is priced with its whole craft chain and wear, and only a
                    // cheaper total wins; the starter material may be the very resource being gathered
                    // (logs into an axe, ones already mined into a pickaxe), so the chain starts from a clean path.
                    ToolNeed upgradeBase = base.kind() == ToolKind.HAND ? handToolFor(source.block()) : base;
                    if (upgradeBase != null
                            && upgradeBase.kind() != ToolKind.HAND
                            && upgradeBase.kind() != ToolKind.SHEARS) {
                        Tier from = base.kind() == ToolKind.HAND ? Tier.NONE : upgradeBase.tier();
                        for (Tier tier : Tier.values()) {
                            if (tier.ordinal() <= from.ordinal()) continue;
                            ToolNeed candidate = new ToolNeed(upgradeBase.kind(), tier);
                            String item = sources.toolItem(candidate)
                                    .or(() -> Optional.ofNullable(candidate.vanillaItem()))
                                    .orElse(null);
                            if (item == null) continue;
                            if (book.producing(item).isEmpty() && !hasCarriedTool(sim, candidate)) continue;
                            Sim trial = sim.copy();
                            trial.noToolUpgrade = true;
                            Attempt candidateAttempt = new Attempt();
                            boolean planned = ensureTool(
                                    candidate,
                                    requiredToolBlocks,
                                    depth,
                                    new LinkedHashSet<>(),
                                    trial,
                                    candidateAttempt,
                                    allowExplore);
                            trial.noToolUpgrade = false;
                            if (!planned || !candidateAttempt.ok()) continue;
                            if (craftsStation(candidateAttempt)) continue;
                            if (!explore && !hinted && trial.mineBudget.getOrDefault(source.block(), 0) < blocks) {
                                continue;
                            }
                            long cost = (long) candidateAttempt.cost + localRouteCost(trial, source, blocks, candidate);
                            boolean forceHandTool = base.kind() == ToolKind.HAND
                                    && blocks >= HAND_TOOL_ALWAYS_BLOCKS
                                    && bestAttempt == attempt;
                            if (cost < bestCost || forceHandTool) {
                                bestCost = cost;
                                bestSim = trial;
                                bestAttempt = candidateAttempt;
                                tool = candidate;
                            }
                        }
                    }
                }
                if (bestAttempt != attempt) attempt.merge(bestAttempt);
                if (bestSim != sim) sim.adopt(bestSim);
                if (deepSearch) {
                    prepareForDeepSearch(depth, path, sim, attempt);
                }
                if (explore) {
                    int depthY = source.surface() ? 0 : source.depthY();
                    attempt.add(new ObtainStep.Explore(searchResource, !source.surface(), depthY));
                    // A search is never cheaper than mining a block the companion can see: it must walk an unknown
                    // distance to find one, so it pays the conservative route estimate instead of a flat action cost.
                    attempt.cost += (int) RouteCost.travelled(
                            new RouteCost.Leg(RouteCost.SEARCH_DISTANCE_BLOCKS, blocks, tool, true), source.perBlock());
                    attempt.cost +=
                            (int) RouteCost.exposure(RouteCost.SEARCH_DISTANCE_BLOCKS, world.dark(), source.surface());
                } else if (!hinted) {
                    int available = sim.mineBudget.getOrDefault(source.block(), 0);
                    if (available < blocks) {
                        return null;
                    }
                    sim.mineBudget.put(source.block(), available - blocks);
                }
                attempt.add(new ObtainStep.Mine(source.block(), blocks, tool));
                // Break time by the carried tool's tier, plus the source's fixed start: a worn or weak tool costs
                // more of the same unit than a fresh one for the identical yield.
                attempt.cost += localRouteCost(sim, source, blocks, tool);
                if (source.block().equals(item)) {
                    attempt.cost += SELF_SOURCE_PENALTY;
                }
                // A single failure must not exclude the source- the terrain may have been the problem- but it must
                // lose a tie against an untried member of the same need, so an alternative source is tried next.
                attempt.cost += failures * AcquisitionAttempts.PENALTY_PER_FAILURE;
                return new Candidate(this, attempt, sim, want);
            }
        }

        private static int readinessPenalty(ResourceCandidate.ToolReadiness readiness) {
            if (readiness == null) return RouteCost.SOURCE_START_TICKS;
            return switch (readiness) {
                case READY -> 0;
                case UNKNOWN -> RouteCost.SOURCE_START_TICKS;
                case MISSING -> RouteCost.SOURCE_START_TICKS * 8;
            };
        }

        private final class VisitProvider implements Provider {
            private final String item;
            private final Source.Mine source;
            private final ResourceCandidate resource;

            VisitProvider(String item, Source.Mine source, ResourceCandidate resource) {
                this.item = item;
                this.source = source;
                this.resource = resource;
            }

            @Override
            public int capacity(Sim sim, int want) {
                if (sim.reservedSites.contains(resource.siteId())) return 0;
                int availableBlocks = sim.siteBlocks.computeIfAbsent(
                        resource.siteId(),
                        ignored -> world.resourceCandidates().stream()
                                .filter(candidate -> candidate.siteId() == resource.siteId())
                                .mapToInt(ResourceCandidate::lastObservedBlocks)
                                .max()
                                .orElse(0));
                if (availableBlocks < 1) return 0;
                return Math.min(want, Math.max(1, (int) Math.floor(availableBlocks * source.perBlock())));
            }

            @Override
            public Candidate take(Search search, Sim sim, int want, int depth, Set<String> path, boolean emitCraft) {
                int availableBlocks = sim.siteBlocks.getOrDefault(resource.siteId(), resource.lastObservedBlocks());
                int blocks = Math.min(availableBlocks, Math.max(1, (int) Math.ceil(want / source.perBlock())));
                if (blocks < 1) return null;
                sim.siteBlocks.put(resource.siteId(), availableBlocks - blocks);
                sim.reservedSites.add(resource.siteId());
                Attempt attempt = new Attempt();
                attempt.add(new ObtainStep.VisitResource(resource.siteId(), resource.dimension(), source.block()));
                attempt.conditional = true;
                // The remembered site already carries a trip estimate; the break cost of what it holds is added so a
                // far site with a harder block loses to a nearer soft one, and a worn tool is not free.
                attempt.cost += (int) Math.ceil(resource.estimatedTripCost())
                        + RouteCost.SOURCE_START_TICKS
                        + Math.max(1, blocks) * RouteCost.breakTicks(source.tool())
                        + (int) RouteCost.exposureFromTicks(
                                (long) Math.ceil(resource.estimatedTripCost()), world.dark(), true)
                        + readinessPenalty(resource.toolReadiness())
                        + (int) toolWearCost(sim, source.tool(), blocks);
                int estimatedSupply = (int) Math.floor(blocks * source.perBlock());
                return new Candidate(this, attempt, sim, 0, resource, estimatedSupply);
            }
        }

        private final class HuntProvider implements Provider {
            private final Source.Hunt source;

            HuntProvider(Source.Hunt source) {
                this.source = source;
            }

            @Override
            public int capacity(Sim sim, int want) {
                int mobs = world.mobsNearby().getOrDefault(source.mob(), 0);
                if (mobs <= 0) {
                    return 0;
                }
                return Math.min(want, Math.max(1, (int) Math.floor(mobs * source.perKill())));
            }

            @Override
            public Candidate take(Search search, Sim sim, int want, int depth, Set<String> path, boolean emitCraft) {
                int mobs = world.mobsNearby().getOrDefault(source.mob(), 0);
                // Never hunt more animals than the scan saw: a fractional yield rounds up to one animal, not the
                // two a naive ceil(want / perKill) would ask for.
                int kills = Math.min(Math.max(1, mobs), Math.max(1, (int) Math.ceil(want / source.perKill())));
                Attempt attempt = new Attempt();
                attempt.add(new ObtainStep.Hunt(source.mob(), kills));
                attempt.cost += 6 * kills;
                attempt.cost += (int) RouteCost.exposureFromTicks(6L * kills, world.dark(), true);
                attempt.cost += world.attemptedSources().getOrDefault(source.mob(), 0)
                        * AcquisitionAttempts.PENALTY_PER_FAILURE;
                return new Candidate(this, attempt, sim, want);
            }
        }

        private final class HarvestProvider implements Provider {
            private final Source.Harvest source;

            HarvestProvider(Source.Harvest source) {
                this.source = source;
            }

            @Override
            public int capacity(Sim sim, int want) {
                int crops = world.matureCrops().getOrDefault(source.crop(), 0);
                if (crops <= 0) {
                    return 0;
                }
                return Math.min(want, Math.max(1, (int) Math.floor(crops * source.perBlock())));
            }

            @Override
            public Candidate take(Search search, Sim sim, int want, int depth, Set<String> path, boolean emitCraft) {
                int crops = world.matureCrops().getOrDefault(source.crop(), 0);
                int blocks = Math.min(Math.max(1, crops), Math.max(1, (int) Math.ceil(want / source.perBlock())));
                Attempt attempt = new Attempt();
                attempt.add(new ObtainStep.Harvest(blocks, source.crop()));
                // A crop is cut faster than stone: use the hand rate for the plant.
                double distance = world.nearestBlockDistance().getOrDefault(source.crop(), 0.0);
                attempt.cost +=
                        (int) RouteCost.travelled(new RouteCost.Leg(distance, blocks, null, true), source.perBlock());
                attempt.cost += (int) RouteCost.exposure(distance, world.dark(), true);
                attempt.cost += world.attemptedSources().getOrDefault(source.crop(), 0)
                        * AcquisitionAttempts.PENALTY_PER_FAILURE;
                return new Candidate(this, attempt, sim, want);
            }
        }

        /**
         * Shearing animals that can supply the item. A scanned animal carries its variant (a sheep's wool colour), so
         * an order for white wool counts only white sheep: a nearer black sheep, or one already shorn, is not supply.
         * The shears are a tool like any other, obtained through the same chain when the companion lacks them.
         */
        private final class ShearProvider implements Provider {
            private final Source.Shear source;
            private final boolean allowExplore;

            ShearProvider(Source.Shear source, boolean allowExplore) {
                this.source = source;
                this.allowExplore = allowExplore;
            }

            @Override
            public int capacity(Sim sim, int want) {
                int animals = shearable();
                if (animals <= 0) {
                    return 0;
                }
                return Math.min(want, Math.max(1, (int) Math.floor(animals * source.perAnimal())));
            }

            /** Animals of this type with the source's variant, or every scanned animal when the scan knew no variant. */
            private int shearable() {
                int typed = world.mobsNearby().getOrDefault(source.mob(), 0);
                if (typed <= 0) {
                    return 0;
                }
                int matching = 0;
                for (Map.Entry<String, Integer> entry : world.shearableNearby().entrySet()) {
                    String[] parts = entry.getKey().split("\\|", 2);
                    if (!parts[0].equals(source.mob())) {
                        continue;
                    }
                    String variant = parts.length > 1 ? parts[1] : "";
                    if (source.variant() == null || source.variant().equals(variant)) {
                        matching += entry.getValue();
                    }
                }
                return matching;
            }

            @Override
            public Candidate take(Search search, Sim sim, int want, int depth, Set<String> path, boolean emitCraft) {
                int ready = shearable();
                int animals = Math.min(Math.max(1, ready), Math.max(1, (int) Math.ceil(want / source.perAnimal())));
                Attempt attempt = new Attempt();
                ToolNeed shears = new ToolNeed(ToolKind.SHEARS, Tier.NONE);
                if (!ensureTool(shears, animals, depth, path, sim, attempt, allowExplore)) {
                    if (attempt.conditional) return new Candidate(this, attempt, sim, 0);
                    return null;
                }
                attempt.add(new ObtainStep.Shear(source.mob(), animals, source.variant()));
                attempt.cost += 4 * animals;
                String key = source.variant() == null ? source.mob() : source.mob() + "|" + source.variant();
                attempt.cost += world.attemptedSources().getOrDefault(key, 0) * AcquisitionAttempts.PENALTY_PER_FAILURE;
                return new Candidate(this, attempt, sim, want);
            }
        }

        private final class MilkProvider implements Provider {
            private final String item;
            private final Source.Milk source;
            private final boolean allowExplore;

            MilkProvider(String item, Source.Milk source) {
                this(item, source, true);
            }

            MilkProvider(String item, Source.Milk source, boolean allowExplore) {
                this.item = item;
                this.source = source;
                this.allowExplore = allowExplore;
            }

            @Override
            public int capacity(Sim sim, int want) {
                return Math.min(want, world.mobsNearby().getOrDefault(source.mob(), 0));
            }

            @Override
            public Candidate take(Search search, Sim sim, int want, int depth, Set<String> path, boolean emitCraft) {
                Attempt attempt = new Attempt();
                Attempt buckets = need("minecraft:bucket", want, depth + 1, path, sim, true, allowExplore);
                if (!buckets.ok() && !buckets.conditional) {
                    return null;
                }
                attempt.merge(buckets);
                attempt.add(new ObtainStep.Milk(want));
                attempt.cost += 4 * want;
                attempt.cost +=
                        world.attemptedSources().getOrDefault("milk", 0) * AcquisitionAttempts.PENALTY_PER_FAILURE;
                return new Candidate(this, attempt, sim, want);
            }
        }
    }
}
