package dev.friendai.features.coordination.minecraft.tool;

import dev.friendai.agent.coordination.HandoffBundle;
import dev.friendai.agent.coordination.HandoffEntry;
import dev.friendai.agent.coordination.HandoffRequest;
import dev.friendai.agent.coordination.HandoffRun;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;

/**
 * Decides whether an accepted offer can start a physical handoff right now. It reads the live world and nothing else:
 * both bodies, both owners, the offered dimension, live separation range, the source stock and the receiving room.
 * Neither bag is changed here — the giving companion debits itself when it actually places the drops in the world.
 */
public final class HandoffValidation {
    /** How far apart the two companions may be when a cross-owner handoff is accepted and still approach on foot. */
    public static final double MAX_APPROACH_DISTANCE = 64.0;
    /** Once the walk starts, a receiver that moves farther than this leaves the handoff range. */
    public static final double MAX_SEPARATION = 96.0;

    private HandoffValidation() {}

    /**
     * Why the offer cannot be acted out now, or {@code null} when it can. The owner presence is checked by the caller
     * that knows the player list; everything here is the world the two bodies stand in.
     */
    public static String refusal(
            HandoffRequest request, CompanionEntity source, CompanionEntity target, boolean ownersOnline) {
        if (source == null
                || target == null
                || source == target
                || !source.isAlive()
                || !target.isAlive()
                || !request.fromOwner().equals(source.ownerUuid())
                || !request.toOwner().equals(target.ownerUuid())) {
            return "both companions must exist";
        }
        if (!ownersOnline) {
            return "both owners must be online";
        }
        if (source.level() != target.level()
                || !source.level().dimension().identifier().toString().equals(request.dimension())) {
            return "both companions must be in the offered dimension";
        }
        if (source.distanceTo(target) > MAX_APPROACH_DISTANCE) {
            return "the companions are too far apart to approach";
        }
        if (request.entries().isEmpty()) return "at least one item is required";
        Map<String, Integer> held = new LinkedHashMap<>();
        Map<String, Integer> reserved = new LinkedHashMap<>();
        for (HandoffEntry entry : request.entries()) {
            ItemMatcher matcher = ItemMatcher.parse(entry.item()).orElse(null);
            if (matcher == null || matcher.label().startsWith("#")) {
                return "unknown item or tag: " + entry.item();
            }
            held.put(matcher.label(), InventoryOps.count(source.inventory(), matcher));
            reserved.put(matcher.label(), reservedFor(source, matcher.label()));
        }
        String stock = HandoffBundle.stockRefusal(request.entries(), held, reserved);
        if (stock != null) return stock;
        if (!hasRoom(target.inventory(), source.inventory(), request.entries())) {
            return "the target companion has no room for the exact handoff";
        }
        return null;
    }

    /**
     * Whether the exact quantity would fit in the target's bag. The same container implementation performs the stack
     * merging and the component/capacity checks, on a copy of the target so the live inventory is never written.
     */
    public static boolean hasRoom(SimpleContainer target, SimpleContainer source, ItemMatcher matcher, int count) {
        return hasRoom(target, source, List.of(new HandoffEntry(matcher.label(), count)));
    }

    /** Whether every line of the bundle fits in the target's bag after receiving all of them. */
    public static boolean hasRoom(SimpleContainer target, SimpleContainer source, List<HandoffEntry> entries) {
        SimpleContainer filled = InventoryOps.copy(target);
        SimpleContainer remaining = InventoryOps.copy(source);
        for (HandoffEntry entry : entries) {
            ItemMatcher matcher = ItemMatcher.parse(entry.item()).orElse(null);
            if (matcher == null) return false;
            for (ItemStack stack : InventoryOps.remove(remaining, matcher, entry.count())) {
                if (!filled.addItem(stack).isEmpty()) return false;
            }
        }
        return true;
    }

    /** Whether a receiver can take one exact bundle at the throw boundary, using current inventory contents. */
    public static boolean hasRoom(CompanionEntity target, CompanionEntity source, List<HandoffEntry> entries) {
        return hasRoom(target.inventory(), source.inventory(), entries);
    }

    /** Whether both swap directions fit after each giver's outgoing bundle has left its bag. */
    public static boolean swapRoom(
            CompanionEntity first,
            List<HandoffEntry> firstGives,
            CompanionEntity second,
            List<HandoffEntry> secondGives) {
        return firstSwapRoom(first, firstGives, second, secondGives)
                && secondSwapRoom(first, firstGives, second, secondGives);
    }

    /** Whether the first companion has room for its incoming bundle after giving its own away. */
    public static boolean firstSwapRoom(
            CompanionEntity first,
            List<HandoffEntry> firstGives,
            CompanionEntity second,
            List<HandoffEntry> secondGives) {
        SimpleContainer firstBag = InventoryOps.copy(first.inventory());
        if (!removeAll(firstBag, firstGives)) return false;
        SimpleContainer secondSource = InventoryOps.copy(second.inventory());
        for (HandoffEntry entry : secondGives) {
            ItemMatcher matcher = ItemMatcher.parse(entry.item()).orElse(null);
            if (matcher == null) return false;
            for (ItemStack stack : InventoryOps.remove(secondSource, matcher, entry.count())) {
                if (!firstBag.addItem(stack).isEmpty()) return false;
            }
        }
        return true;
    }

    /** Whether the second companion has room for its incoming bundle after giving its own away. */
    public static boolean secondSwapRoom(
            CompanionEntity first,
            List<HandoffEntry> firstGives,
            CompanionEntity second,
            List<HandoffEntry> secondGives) {
        SimpleContainer secondBag = InventoryOps.copy(second.inventory());
        if (!removeAll(secondBag, secondGives)) return false;
        SimpleContainer firstSource = InventoryOps.copy(first.inventory());
        for (HandoffEntry entry : firstGives) {
            ItemMatcher matcher = ItemMatcher.parse(entry.item()).orElse(null);
            if (matcher == null) return false;
            for (ItemStack stack : InventoryOps.remove(firstSource, matcher, entry.count())) {
                if (!secondBag.addItem(stack).isEmpty()) return false;
            }
        }
        return true;
    }

    private static boolean removeAll(SimpleContainer bag, List<HandoffEntry> entries) {
        for (HandoffEntry entry : entries) {
            ItemMatcher matcher = ItemMatcher.parse(entry.item()).orElse(null);
            if (matcher == null) return false;
            int removed = InventoryOps.remove(bag, matcher, entry.count()).stream()
                    .mapToInt(ItemStack::getCount)
                    .sum();
            if (removed < entry.count()) return false;
        }
        return true;
    }

    /** How many of one exact item the companion's active work has reserved. */
    public static int reservedFor(CompanionEntity donor, String item) {
        var reserve = donor.materialReserve();
        return reserve == null ? 0 : reserve.reserved(item);
    }

    /** Partial delivery receipts for one bundle line. */
    public static HandoffRun.Leftover leftover(java.util.UUID dropId, ItemStack stack, double x, double y, double z) {
        String item = net.minecraft.core.registries.BuiltInRegistries.ITEM
                .getKey(stack.getItem())
                .toString();
        return new HandoffRun.Leftover(dropId, item, stack.getCount(), x, y, z);
    }
}
