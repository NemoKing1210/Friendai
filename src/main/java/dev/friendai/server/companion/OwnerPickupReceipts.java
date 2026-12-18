package dev.friendai.server.companion;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;

/** Attributes a real vanilla owner pickup to the companion ledgers that recorded that exact drop. */
public final class OwnerPickupReceipts {
    private OwnerPickupReceipts() {}

    public static void record(ItemEntity drop, Player player, Item item, int picked) {
        if (drop == null || !(player instanceof ServerPlayer owner) || picked <= 0) return;
        if (!(drop.level() instanceof ServerLevel level)) return;
        String itemId = BuiltInRegistries.ITEM.getKey(item).toString();
        for (CompanionEntity companion : CompanionManager.get(level.getServer()).loadedForOwner(owner.getUUID())) {
            companion.recordOwnerPickup(drop.getUUID(), itemId, picked);
        }
    }
}
