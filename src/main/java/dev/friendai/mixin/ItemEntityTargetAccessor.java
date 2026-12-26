package dev.friendai.mixin;

import java.util.UUID;
import net.minecraft.world.entity.item.ItemEntity;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Reads the vanilla target UUID of an {@link ItemEntity}. {@code ItemEntity} has a setter but no getter, and
 * companion contact pickup must honour drops a player commands targeted at a specific player, such as {@code /give}.
 */
@Mixin(ItemEntity.class)
public interface ItemEntityTargetAccessor {
    @Accessor("target")
    @Nullable
    UUID friendai$target();
}
