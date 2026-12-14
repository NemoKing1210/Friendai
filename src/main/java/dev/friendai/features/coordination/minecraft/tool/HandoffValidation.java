package dev.friendai.features.coordination.minecraft.tool;

import dev.friendai.agent.coordination.HandoffRequest;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;

/**
 * Decides whether an accepted offer can start a physical handoff right now. It reads the live world and nothing else:
 * both bodies, both owners, the offered dimension and meeting point, the source stock and the receiving room. Neither
 * bag is changed here — the giving companion debits itself when it actually places the drops in the world.
 */
public final class HandoffValidation {
    /** How far from the named meeting point either companion may stand, in blocks, horizontally and vertically. */
    static final double MEETING_RADIUS = 5.0;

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
        if (!atMeeting(source, request) || !atMeeting(target, request)) {
            return "both companions must be at the meeting point";
        }
        ItemMatcher matcher = ItemMatcher.parse(request.item()).orElse(null);
        if (matcher == null) return "unknown item or tag: " + request.item();
        int have = InventoryOps.count(source.inventory(), matcher);
        if (have < request.count()) {
            return "the source companion has only " + have + " " + request.item();
        }
        if (!hasRoom(target.inventory(), source.inventory(), matcher, request.count())) {
            return "the target companion has no room for the exact handoff";
        }
        return null;
    }

    /**
     * Whether the exact quantity would fit in the target's bag. The same container implementation performs the stack
     * merging and the component/capacity checks, on a copy of the target so the live inventory is never written.
     */
    public static boolean hasRoom(SimpleContainer target, SimpleContainer source, ItemMatcher matcher, int count) {
        SimpleContainer filled = InventoryOps.copy(target);
        SimpleContainer remaining = InventoryOps.copy(source);
        for (ItemStack stack : InventoryOps.remove(remaining, matcher, count)) {
            if (!filled.addItem(stack).isEmpty()) return false;
        }
        return true;
    }

    /** Whether the companion stands within the meeting radius of the offered point. */
    static boolean atMeeting(CompanionEntity companion, HandoffRequest request) {
        double dx = companion.getX() - (request.x() + 0.5);
        double dy = companion.getY() - request.y();
        double dz = companion.getZ() - (request.z() + 0.5);
        return dx * dx + dy * dy + dz * dz <= MEETING_RADIUS * MEETING_RADIUS;
    }
}
