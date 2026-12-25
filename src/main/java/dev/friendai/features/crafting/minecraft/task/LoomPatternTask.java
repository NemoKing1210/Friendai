package dev.friendai.features.crafting.minecraft.task;

import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.interact.MenuBlockTask;
import dev.friendai.task.inventory.ItemMatcher;
import java.util.List;
import java.util.Locale;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BannerPatternTags;
import net.minecraft.world.inventory.LoomMenu;
import net.minecraft.world.item.BannerItem;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BannerPattern;
import net.minecraft.world.level.block.entity.BannerPatternLayers;
import org.jetbrains.annotations.Nullable;

/** Applies one requested banner pattern in a chosen dye colour at a reachable loom through the vanilla menu. */
public final class LoomPatternTask extends MenuBlockTask {
    private final String patternId;
    private final String dye;
    private final @Nullable ItemMatcher banner;

    public LoomPatternTask(
            String patternId, String dye, @Nullable ItemMatcher banner, @Nullable net.minecraft.core.BlockPos loom) {
        super(net.minecraft.world.level.block.Blocks.LOOM, "loom", loom);
        if (patternId == null || patternId.isBlank())
            throw new IllegalArgumentException("a banner pattern is required");
        if (dye == null || dye.isBlank()) throw new IllegalArgumentException("a dye colour is required");
        this.patternId = patternId.strip().toLowerCase(Locale.ROOT);
        this.dye = dye.strip().toLowerCase(Locale.ROOT);
        this.banner = banner;
    }

    @Override
    public String type() {
        return "apply_banner_pattern";
    }

    @Override
    public String describe() {
        return "applying the " + patternId + " banner pattern at a loom";
    }

    @Override
    protected TaskStatus operate(TaskContext c, net.minecraft.core.BlockPos pos) {
        var companion = c.companion();
        var registry = c.level().registryAccess().lookupOrThrow(Registries.BANNER_PATTERN);
        Identifier patternKey = Identifier.tryParse(patternId.contains(":") ? patternId : "minecraft:" + patternId);
        if (patternKey == null) return fail("unknown banner pattern: " + patternId);
        Holder<BannerPattern> pattern = registry.get(ResourceKey.create(Registries.BANNER_PATTERN, patternKey))
                .map(value -> (Holder<BannerPattern>) value)
                .orElse(null);
        if (pattern == null) return fail("unknown banner pattern: " + patternId);

        DyeColor color = parseColor(dye);
        if (color == null) return fail("unknown dye colour: " + dye);

        int bannerSlot = findBanner(companion);
        if (bannerSlot < 0)
            return fail("I'm not carrying a banner" + (banner == null ? "" : " matching " + banner.label()));
        int dyeSlot = findDye(companion, color);
        if (dyeSlot < 0) return fail("I'm not carrying " + color.getName() + " dye");

        boolean patternRequired = !noItemRequired(registry, pattern);
        int patternSlot = -1;
        if (patternRequired) {
            patternSlot = findPatternItem(companion, pattern);
            if (patternSlot < 0) {
                return fail("the " + patternId + " pattern needs its banner pattern item, which I'm not carrying");
            }
        }

        if (!(companion.hands().openMenu(pos) instanceof LoomMenu menu)) {
            return fail("the loom at " + coords(pos) + " would not open");
        }
        ServerPlayer player = companion.hands().player();
        ItemStack bannerStack = companion.inventory().getItem(bannerSlot);
        ItemStack dyeStack = companion.inventory().getItem(dyeSlot);
        ItemStack patternStack = patternSlot >= 0 ? companion.inventory().getItem(patternSlot) : ItemStack.EMPTY;
        BannerPatternLayers before =
                bannerStack.getOrDefault(DataComponents.BANNER_PATTERNS, BannerPatternLayers.EMPTY);
        int expectedLayers = before.layers().size() + 1;
        if (before.layers().size() >= 6) return fail("that banner already has the maximum of six patterns");

        ItemStack placedBanner = bannerStack.copyWithCount(1);
        ItemStack placedDye = dyeStack.copyWithCount(1);
        ItemStack placedPattern = patternRequired ? patternStack.copyWithCount(1) : ItemStack.EMPTY;
        // Take from the bag into the menu now: closing on any refusal returns these exact inputs to the companion.
        companion.inventory().removeItem(bannerSlot, 1);
        companion.inventory().removeItem(dyeSlot, 1);
        if (patternRequired) companion.inventory().removeItem(patternSlot, 1);
        companion.inventory().setChanged();

        menu.getBannerSlot().set(placedBanner);
        menu.getDyeSlot().set(placedDye);
        if (patternRequired) menu.getPatternSlot().set(placedPattern);

        List<Holder<BannerPattern>> selectable = menu.getSelectablePatterns();
        int index = -1;
        for (int i = 0; i < selectable.size(); i++) {
            if (selectable.get(i).value().equals(pattern.value())) {
                index = i;
                break;
            }
        }
        if (index < 0) return fail("the loom does not offer the " + patternId + " pattern");
        if (selectable.size() > 1 || menu.getSelectedBannerPatternIndex() != index) {
            if (!menu.clickMenuButton(player, index)) return fail("the loom refused the " + patternId + " pattern");
        }

        ItemStack result = menu.getResultSlot().getItem();
        if (result.isEmpty()) return fail("the loom could not apply the " + patternId + " pattern");
        BannerPatternLayers layers = result.get(DataComponents.BANNER_PATTERNS);
        if (layers == null || layers.layers().size() != expectedLayers) {
            return fail("the loom result did not add the requested pattern layer");
        }
        var last = layers.layers().getLast();
        if (!last.pattern().value().equals(pattern.value()) || last.color() != color) {
            return fail("the loom result did not match the requested pattern and colour");
        }
        for (int i = 0; i < before.layers().size(); i++) {
            if (!before.layers().get(i).equals(layers.layers().get(i))) {
                return fail("the loom did not preserve the banner's existing layers");
            }
        }

        ItemStack collected = menu.quickMoveStack(player, menu.getResultSlot().index);
        if (collected.isEmpty()) return fail("the patterned banner could not be collected");
        companion.inventory().setChanged();
        summary = "applied the " + patternId + " pattern in " + color.getName() + " to the banner at " + coords(pos);
        return TaskStatus.SUCCESS;
    }

    private @Nullable DyeColor parseColor(String raw) {
        String name = raw.strip().toLowerCase(Locale.ROOT);
        if (name.startsWith("minecraft:")) name = name.substring("minecraft:".length());
        if (name.startsWith("light_") && name.endsWith("_dye")) {
            // handled by DyeColor lookup below after stripping the suffix
        }
        if (name.endsWith("_dye")) name = name.substring(0, name.length() - 4);
        for (DyeColor candidate : DyeColor.values()) {
            if (candidate.getName().equals(name) || candidate.name().equalsIgnoreCase(name)) return candidate;
        }
        return null;
    }

    private static boolean noItemRequired(
            net.minecraft.core.HolderLookup.RegistryLookup<BannerPattern> registry, Holder<BannerPattern> pattern) {
        java.util.Optional<? extends HolderSet<BannerPattern>> tag = registry.get(BannerPatternTags.NO_ITEM_REQUIRED);
        return tag.map(set -> set.contains(pattern)).orElse(false);
    }

    private int findBanner(dev.friendai.entity.CompanionEntity companion) {
        var inventory = companion.inventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            ItemStack stack = inventory.getItem(i);
            if (stack.isEmpty() || !(stack.getItem() instanceof BannerItem)) continue;
            if (banner == null || banner.test(stack)) return i;
        }
        return -1;
    }

    private static int findDye(dev.friendai.entity.CompanionEntity companion, DyeColor color) {
        var inventory = companion.inventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            ItemStack stack = inventory.getItem(i);
            if (!stack.isEmpty()
                    && stack.is(net.minecraft.tags.ItemTags.LOOM_DYES)
                    && color.equals(stack.get(DataComponents.DYE))) {
                return i;
            }
        }
        return -1;
    }

    private static int findPatternItem(dev.friendai.entity.CompanionEntity companion, Holder<BannerPattern> pattern) {
        var inventory = companion.inventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            ItemStack stack = inventory.getItem(i);
            if (stack.isEmpty()) continue;
            HolderSet<BannerPattern> provides = stack.get(DataComponents.PROVIDES_BANNER_PATTERNS);
            if (provides != null && provides.contains(pattern)) return i;
        }
        return -1;
    }

    private TaskStatus fail(String reason) {
        summary = reason;
        return TaskStatus.FAILED;
    }
}
