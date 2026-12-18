package dev.friendai.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.world.level.dimension.end.EnderDragonFight;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Reads the live boss event and opened exit portal of the vanilla dragon fight without reflection. */
@Mixin(EnderDragonFight.class)
public interface EnderDragonFightAccessor {
    @Accessor("dragonEvent")
    ServerBossEvent friendai$dragonEvent();

    @Accessor("exitPortalLocation")
    @Nullable
    BlockPos friendai$exitPortalLocation();
}
