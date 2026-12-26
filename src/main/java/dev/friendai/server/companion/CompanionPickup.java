package dev.friendai.server.companion;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.mixin.ItemEntityTargetAccessor;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;

/** Applies item pickup policy and transfers eligible drops into the companion inventory. */
public final class CompanionPickup {
    private CompanionPickup() {}

    /**
     * Picks up the drops the companion touches this tick, the way a player does: the same inflated bounding box,
     * the vanilla pickup delay and target check, and only what the bag accepts. The companion's own throws stay
     * out through {@link CompanionEntity#canCollect}.
     */
    public static int collectTouched(CompanionEntity companion) {
        var pickupArea = companion.getBoundingBox();
        if (companion.isPassenger()
                && companion.getVehicle() != null
                && !companion.getVehicle().isRemoved()) {
            pickupArea =
                    pickupArea.minmax(companion.getVehicle().getBoundingBox()).inflate(1.0, 0.0, 1.0);
        } else {
            pickupArea = pickupArea.inflate(1.0, 0.5, 1.0);
        }
        List<ItemEntity> items =
                companion.level().getEntitiesOfClass(ItemEntity.class, pickupArea, item -> touchable(companion, item));
        int moved = 0;
        for (ItemEntity item : items) {
            moved += companion.storeTouched(item);
        }
        return moved;
    }

    private static boolean touchable(CompanionEntity companion, ItemEntity item) {
        if (item.hasPickUpDelay()
                || !item.isAlive()
                || !companion.canCollect(item)
                || !companion.inventory().canAddItem(item.getItem())) {
            return false;
        }
        UUID target = ((ItemEntityTargetAccessor) item).friendai$target();
        return target == null || target.equals(companion.getUUID());
    }

    public static int collect(CompanionEntity companion, double radius, Predicate<ItemEntity> filter) {
        int moved = 0;
        List<ItemEntity> items = companion
                .level()
                .getEntitiesOfClass(ItemEntity.class, companion.getBoundingBox().inflate(radius));
        for (ItemEntity item : items) {
            if (companion.canCollect(item) && filter.test(item)) moved += companion.storeItem(item);
        }
        return moved;
    }

    /**
     * The items the owner threw that the companion may collect right now: the owner's own throws, still on the ground,
     * past the vanilla pickup delay and not held by another entity. Never the companion's own drops.
     */
    public static List<ItemEntity> ownerGifts(CompanionEntity companion, double radius, UUID owner) {
        return companion
                .level()
                .getEntitiesOfClass(
                        ItemEntity.class,
                        companion.getBoundingBox().inflate(radius),
                        item -> isOwnerGift(companion, item, owner));
    }

    /** Whether {@code item} is one the owner threw and the companion may collect now. */
    public static boolean isOwnerGift(CompanionEntity companion, ItemEntity item, UUID owner) {
        if (item.isRemoved() || !item.isAlive() || item.hasPickUpDelay()) {
            return false;
        }
        if (owner == null || !(item.getOwner() instanceof ServerPlayer player)) {
            return false;
        }
        return player.getUUID().equals(owner) && companion.canCollect(item);
    }

    /** Identifies the stack a drop carries, so a changed or merged stack counts as a fresh gift. */
    public static String giftSignature(ItemEntity item) {
        var stack = item.getItem();
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString() + ":" + stack.getCount();
    }

    /**
     * Moves one owner gift into the bag and records the gift only for what actually moved. Returns the number of items
     * that entered the inventory; the remainder stays on the ground.
     */
    public static int takeOwnerGift(CompanionEntity companion, ItemEntity item) {
        if (item.isRemoved() || !item.isAlive()) {
            return 0;
        }
        var stack = item.getItem().copy();
        int moved = companion.storeItem(item);
        if (moved > 0) {
            String kind = BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath();
            companion.noteGift(kind, companion.inventory().countItem(stack.getItem()));
            if (item.getOwner() instanceof ServerPlayer giver) {
                companion.body().requestGiftNod(giver.getUUID());
            }
        }
        return moved;
    }
}
