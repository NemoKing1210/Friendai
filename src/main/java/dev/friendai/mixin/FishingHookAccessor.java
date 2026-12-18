package dev.friendai.mixin;

import net.minecraft.world.entity.projectile.FishingHook;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Reads the vanilla bite window on a {@link FishingHook}. The server has no public accessor for the private nibble
 * counter, and reeling only yields vanilla loot while it is positive; tests also use the setter to shorten the wait.
 */
@Mixin(FishingHook.class)
public interface FishingHookAccessor {
    @Accessor("nibble")
    int friendai$nibble();

    @Accessor("nibble")
    void friendai$setNibble(int nibble);
}
