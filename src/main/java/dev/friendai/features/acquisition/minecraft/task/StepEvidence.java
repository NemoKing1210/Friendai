package dev.friendai.features.acquisition.minecraft.task;

import dev.friendai.features.acquisition.ObtainStep;
import dev.friendai.features.acquisition.ResourceCandidate;
import dev.friendai.features.acquisition.TradingContext;
import dev.friendai.features.acquisition.minecraft.search.DropIndex;
import dev.friendai.features.acquisition.minecraft.search.ResourceResolver;
import dev.friendai.features.trading.TradeOffer;
import dev.friendai.features.trading.TraderRecord;
import dev.friendai.world.block.BlockMatcher;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import org.jetbrains.annotations.Nullable;

/**
 * What one acquisition step can change, named from the plan and the world's drop tables: the items it may add to the
 * bag, and the one block it mines or searches for. A settlement compares these across the step's own run, so a stack
 * that arrived by eating, a gift or an unrelated pickup — and a site of a block the step never looked for — is not
 * evidence the step worked.
 *
 * <p>A mining step is credited for what its block really drops, not for the order's target: mining stone for a stone
 * pickaxe adds cobblestone. A hunt is credited for what its mob drops. A craft, smelt, take, harvest, shear, milk or
 * trade is credited for exactly the item the plan named. A target may be a {@code #tag} family, so a search counts every
 * member in sight and never a block outside it.
 */
final class StepEvidence {
    private StepEvidence() {}

    /**
     * The item ids the step may add to the bag. A mine names its block's drops plus the order's target (a datapack
     * block the probe could not read is never "no product"); a hunt names its mob's drops plus the target; every other
     * step names exactly its declared product.
     */
    static List<String> products(ObtainStep step, String target, ServerLevel level) {
        return products(step, target, level, null);
    }

    /**
     * The item ids the step may add to the bag, with the traded output resolved from the captured trading context
     * when the plan's final target is only an intermediate consumer.
     */
    static List<String> products(ObtainStep step, String target, ServerLevel level, @Nullable TradingContext trading) {
        String product = productOf(step, target, level, trading);
        Set<String> products = new LinkedHashSet<>();
        if (product != null && !product.isBlank()) {
            products.add(product);
        }
        DropIndex drops = level == null ? null : DropIndex.of(level);
        if (drops != null) {
            switch (step) {
                case ObtainStep.Mine mine -> products.addAll(drops.blockDrops(mine.block()));
                case ObtainStep.Hunt hunt -> products.addAll(drops.mobDrops(hunt.mob()));
                case ObtainStep.Harvest harvest -> {
                    products.add(harvest.crop());
                    products.addAll(drops.blockDrops(harvest.crop()));
                }
                case ObtainStep.Shear shear -> {
                    products.addAll(drops.mobDrops(shear.mob()));
                    if (shear.variant() != null && shear.variant().contains(":")) {
                        products.add(shear.variant());
                    }
                }
                default -> {}
            }
        }
        return List.copyOf(products);
    }

    /**
     * The item the step itself yields. Most steps name it; a drop step takes its own block or mob drops and prefers
     * the order's target when it is one of them, so an intermediate step in a longer plan is judged by its own
     * product instead of the final one.
     */
    static String productOf(ObtainStep step, String target, ServerLevel level, @Nullable TradingContext trading) {
        return switch (step) {
            case ObtainStep.Take take -> take.item();
            case ObtainStep.Pickup pickup -> pickup.item();
            case ObtainStep.Craft craft -> craft.item();
            case ObtainStep.Smelt smelt -> smelt.output();
            case ObtainStep.Milk ignored -> "minecraft:milk_bucket";
            case ObtainStep.Trade trade -> tradeProduct(trade, trading, target);
            case ObtainStep.Mine mine ->
                sourceProduct(target, level == null ? null : DropIndex.of(level).blockDrops(mine.block()));
            case ObtainStep.Hunt hunt ->
                sourceProduct(target, level == null ? null : DropIndex.of(level).mobDrops(hunt.mob()));
            case ObtainStep.Harvest harvest ->
                sourceProduct(target, level == null ? null : DropIndex.of(level).blockDrops(harvest.crop()));
            case ObtainStep.Shear shear ->
                sourceProduct(target, level == null ? null : DropIndex.of(level).mobDrops(shear.mob()));
            default -> target;
        };
    }

    private static String sourceProduct(String target, List<String> drops) {
        if (drops == null || drops.isEmpty()) {
            return target;
        }
        if (target != null && drops.contains(target)) {
            return target;
        }
        return drops.getFirst();
    }

    static @Nullable TradeOffer offer(ObtainStep.Trade trade, @Nullable TradingContext trading) {
        if (trade == null || trading == null) {
            return null;
        }
        for (TraderRecord record : trading.traders()) {
            if (!record.id().equals(trade.trader())) {
                continue;
            }
            for (TradeOffer offer : record.offers()) {
                if (offer.ref().equals(trade.offerRef())) {
                    return offer;
                }
            }
        }
        return null;
    }

    private static String tradeProduct(ObtainStep.Trade trade, @Nullable TradingContext trading, String target) {
        TradeOffer offer = offer(trade, trading);
        if (offer != null && offer.output() != null && offer.output().itemId() != null) {
            return offer.output().itemId();
        }
        return target;
    }

    /** The one block or family the step looks at; empty when it does not look for a block. */
    static Set<String> blocks(ObtainStep step) {
        Set<String> blocks = new LinkedHashSet<>();
        switch (step) {
            case ObtainStep.Mine mine -> blocks.add(mine.block());
            case ObtainStep.VisitResource visit -> blocks.add(visit.block());
            case ObtainStep.Explore explore -> blocks.add(explore.block());
            default -> {}
        }
        return blocks;
    }

    /** A step's planned blocks together with the source blocks resolved for it. */
    static Set<String> blocks(ObtainStep step, Set<String> resolved) {
        Set<String> blocks = blocks(step);
        if (step instanceof ObtainStep.Explore && resolved != null) {
            blocks.addAll(resolved);
        }
        return blocks;
    }

    /**
     * The blocks that count as the step's target in {@code level}. An Explore names a planned block, but the search
     * may resolve it to a source block through the recipe chain (cobblestone to stone); both the planned block and
     * every resolved source block count as evidence of that search.
     */
    static Set<String> blocks(ObtainStep step, ServerLevel level) {
        if (!(step instanceof ObtainStep.Explore explore) || level == null) {
            return blocks(step);
        }
        return blocks(step, ResourceResolver.resolve(level, explore.block()).blockIds());
    }

    /**
     * The candidate sites of the step's own block or family. A candidate names its exact block, matched through the
     * step's own matcher, so a family target counts its members and a single block counts only itself.
     */
    static Set<Long> sites(Set<String> blocks, List<ResourceCandidate> candidates) {
        if (blocks.isEmpty() || candidates == null || candidates.isEmpty()) {
            return Set.of();
        }
        List<BlockMatcher> matchers = matchers(blocks);
        Set<Long> sites = new LinkedHashSet<>();
        for (ResourceCandidate candidate : candidates) {
            if (matchesAny(matchers, candidate.blockId())) {
                sites.add(candidate.siteId());
            }
        }
        return sites;
    }

    /** How many of the step's block or family are in sight, from the scan's per-block counts. */
    static int blocksInSight(Set<String> blocks, Map<String, Integer> nearby) {
        if (blocks.isEmpty() || nearby == null || nearby.isEmpty()) {
            return 0;
        }
        List<BlockMatcher> matchers = matchers(blocks);
        int counted = 0;
        for (Map.Entry<String, Integer> entry : nearby.entrySet()) {
            if (matchesAny(matchers, entry.getKey())) {
                counted += entry.getValue();
            }
        }
        return counted;
    }

    private static List<BlockMatcher> matchers(Set<String> blocks) {
        List<BlockMatcher> matchers = new ArrayList<>(blocks.size());
        for (String block : blocks) {
            Optional<BlockMatcher> parsed = BlockMatcher.parse(block);
            parsed.ifPresent(matchers::add);
        }
        return matchers;
    }

    private static boolean matchesAny(List<BlockMatcher> matchers, String blockId) {
        if (blockId == null) {
            return false;
        }
        for (BlockMatcher matcher : matchers) {
            if (matcher.label().equals(blockId) || accepts(matcher, blockId)) {
                return true;
            }
        }
        return false;
    }

    private static boolean accepts(BlockMatcher matcher, String blockId) {
        Identifier id = Identifier.tryParse(blockId);
        if (id == null || !BuiltInRegistries.BLOCK.containsKey(id)) {
            return false;
        }
        return matcher.test(BuiltInRegistries.BLOCK.getValue(id).defaultBlockState());
    }
}
