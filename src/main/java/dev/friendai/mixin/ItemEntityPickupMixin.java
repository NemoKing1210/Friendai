package dev.friendai.mixin;

import dev.friendai.server.companion.OwnerPickupReceipts;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Vanilla has no pickup event and {@code Inventory.add} only reports whether anything moved. Redirecting that one
 * call in {@code ItemEntity.playerTouch} lets the companion record the exact number of items the owner actually took
 * from a drop it handed over, before the entity is discarded or the stack is topped back up for a partial pickup.
 */
@Mixin(ItemEntity.class)
abstract class ItemEntityPickupMixin {
    @Redirect(
            method = "playerTouch",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/world/entity/player/Inventory;add(Lnet/minecraft/world/item/ItemStack;)Z"))
    private boolean friendai$recordOwnerPickup(Inventory inventory, ItemStack stack) {
        int before = stack.getCount();
        Item item = stack.getItem();
        boolean added = inventory.add(stack);
        if (!added) return false;
        int remaining = stack.isEmpty() ? 0 : stack.getCount();
        int picked = before - Math.max(0, remaining);
        if (picked > 0) {
            OwnerPickupReceipts.record((ItemEntity) (Object) this, inventory.player, item, picked);
        }
        return true;
    }
}
