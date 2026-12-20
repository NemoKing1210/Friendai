package dev.friendai.features.inventory.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.task.interact.ContainerAccess;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;

/** Receipt-driven deposit used by sorting: only the withdrawn stacks move, and whatever will not fit stays tracked. */
final class SortTransfers {
    record Result(int stored, List<ItemStack> remaining) {
        Result {
            remaining = List.copyOf(remaining);
        }
    }

    private SortTransfers() {}

    static Result storeHeld(CompanionEntity companion, Container target, List<ItemStack> held) {
        int stored = 0;
        List<ItemStack> remaining = new ArrayList<>();
        for (ItemStack receipt : held == null ? List.<ItemStack>of() : held) {
            if (receipt == null || receipt.isEmpty()) continue;
            int left = receipt.getCount();
            for (int slot = 0; slot < companion.inventory().getContainerSize() && left > 0; slot++) {
                ItemStack stack = companion.inventory().getItem(slot);
                if (stack.isEmpty() || !ItemStack.isSameItemSameComponents(stack, receipt)) continue;
                int take = Math.min(left, stack.getCount());
                ItemStack rejected = ContainerAccess.insert(target, stack.copyWithCount(take));
                int accepted = take - rejected.getCount();
                if (accepted > 0) {
                    stack.shrink(accepted);
                    if (stack.isEmpty()) companion.inventory().setItem(slot, ItemStack.EMPTY);
                    left -= accepted;
                    stored += accepted;
                }
                if (!rejected.isEmpty()) break;
            }
            if (left > 0) remaining.add(receipt.copyWithCount(left));
        }
        companion.inventory().setChanged();
        target.setChanged();
        return new Result(stored, remaining);
    }
}
