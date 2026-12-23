package dev.friendai.features.acquisition;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Whether a finished acquisition step actually changed something the next plan can use. A child's reported status
 * says it ran the action, not that the action had an effect: a mined block can drop into lava or the void, a craft
 * can be reported done while the bag never gained its product. The acquisition credits the step only on one of the
 * measured effects, and treats a nominal success with none of them as an attempt that yielded nothing.
 *
 * <p>Every fact is scoped to the step. A step's products are what it can really produce — the drops of the block it
 * mines, the output it crafts or smelts, the item it takes, hunts, harvests, shears or trades for — and its sources
 * are the remembered or visible sites of the one block it targets. A meal eaten or a gift received while a mining
 * step yielded nothing is therefore neither a product nor a source, and cannot clear the charge.
 */
public final class StepVerification {
    private StepVerification() {}

    /** What the step's own evidence shows since it began: a product grew, a source of its block appeared, or a visit verified. */
    public record Effect(boolean produced, boolean revealed, boolean verified) {
        public static final Effect NONE = new Effect(false, false, false);

        public Effect(boolean produced, boolean revealed) {
            this(produced, revealed, false);
        }
    }

    /**
     * One step's own evidence, frozen at a point in time: the counts of the items it can produce, and the sources of
     * the one block it targets. Two snapshots compare equal only when nothing the step could be credited for moved,
     * which is what a repeat of an unchanged attempt is judged on.
     *
     * @param products the step's own product items and how many the bag holds, keyed by item id
     * @param blocks how many of the step's target block are in sight
     * @param sites the remembered sites of the step's target block
     */
    public record Evidence(Map<String, Integer> products, int blocks, Set<Long> sites) {
        public static final Evidence NONE = new Evidence(Map.of(), 0, Set.of());

        public Evidence {
            products = Map.copyOf(products);
            sites = Set.copyOf(sites);
            if (blocks < 0) {
                throw new IllegalArgumentException("a source count is never negative: " + blocks);
            }
        }

        /** The live evidence of one step: its named products in the bag, plus its block's count and site identities. */
        public static Evidence of(Map<String, Integer> bag, Collection<String> products, int blocks, Set<Long> sites) {
            Objects.requireNonNull(bag, "bag");
            Objects.requireNonNull(products, "products");
            Map<String, Integer> counts = new LinkedHashMap<>();
            for (String item : products) {
                counts.put(item, bag.getOrDefault(item, 0));
            }
            return new Evidence(counts, blocks, sites);
        }

        /** True when this snapshot carries something {@code earlier} did not: a product grew or a source appeared. */
        public boolean betterThan(Evidence earlier) {
            Objects.requireNonNull(earlier, "earlier");
            return produced(earlier.products, products) || revealed(earlier.blocks, earlier.sites, blocks, sites);
        }
    }

    /** What one step's two measurements show, with a visit's own verdict carried alongside. */
    public static Effect between(Evidence before, Evidence after, boolean verified) {
        Objects.requireNonNull(before, "before");
        Objects.requireNonNull(after, "after");
        return new Effect(
                produced(before.products(), after.products()),
                revealed(before.blocks(), before.sites(), after.blocks(), after.sites()),
                verified);
    }

    /**
     * @param step the step that just reported success
     * @param effect what the step's own evidence shows since it began
     */
    public static boolean progressed(ObtainStep step, Effect effect) {
        Objects.requireNonNull(step, "step");
        Objects.requireNonNull(effect, "effect");
        return switch (step) {
            case ObtainStep.VisitResource ignored -> effect.verified();
            // A trader inspection succeeds by reading the offers, which the plan reads in its own place; it has no
            // carried or source effect the acquisition can see, so it is not judged here.
            case ObtainStep.InspectTrader ignored -> true;
            // A search is credited by a source it revealed, or by the item it went for when it also gathered it. A
            // confirmation from existing evidence is not progress on its own: the acquisition credits it only when the
            // refreshed facts expose a usable source for the next plan, otherwise the same search would be repeated
            // until the step budget is spent.
            case ObtainStep.Explore ignored -> effect.revealed() || effect.produced();
            // A mine can also reveal the next source of its block; every other step is judged by what it produced.
            case ObtainStep.Mine ignored -> effect.produced() || effect.revealed();
            // Arriving in the destination dimension is the trip's own result: it produces no carried item, so judging
            // it by `produced` made every real arrival read as an unchanged step and fail the order.
            case ObtainStep.Travel ignored -> true;
            default -> effect.produced();
        };
    }

    /**
     * True when a step whose action succeeded can still come back without its product: a hunted mob may roll a
     * poor drop or its drop may be lost before pickup. Another unchanged attempt is expected variance there, not
     * proof that the route is stuck, so the acquisition may try again within its normal step and time limits.
     */
    public static boolean yieldMayMiss(ObtainStep step) {
        Objects.requireNonNull(step, "step");
        if (step instanceof ObtainStep.Hunt) return true;
        // A mine can also roll a rare or no drop (gravel into flint, tall grass into seeds): two unlucky attempts are
        // variance, not proof that the route is stuck, so the step may be retried and then replaced like a hunt.
        return step instanceof ObtainStep.Mine;
    }

    /**
     * True when one of the named products grew in the bag. The maps are the step's own product counts (see
     * {@link Evidence#of}), so an unrelated stack arriving is not in them at all.
     */
    public static boolean produced(Map<String, Integer> before, Map<String, Integer> after) {
        Objects.requireNonNull(before, "before");
        Objects.requireNonNull(after, "after");
        for (Map.Entry<String, Integer> entry : after.entrySet()) {
            if (entry.getValue() > before.getOrDefault(entry.getKey(), 0)) {
                return true;
            }
        }
        return false;
    }

    /**
     * True when the step's block has a source it did not have, not merely the same number of sources: more of the
     * block in sight, or a site identity that was not there before. A site that replaced another at the same count is
     * a real new source, and a source that was mined away is not progress.
     */
    public static boolean revealed(int blocksBefore, Set<Long> sitesBefore, int blocksAfter, Set<Long> sitesAfter) {
        Objects.requireNonNull(sitesBefore, "sitesBefore");
        Objects.requireNonNull(sitesAfter, "sitesAfter");
        if (blocksAfter > blocksBefore) {
            return true;
        }
        for (long site : sitesAfter) {
            if (!sitesBefore.contains(site)) {
                return true;
            }
        }
        return false;
    }
}
