package dev.friendai.mixin;

import dev.friendai.task.EndPresence;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.dimension.end.EnderDragonFight;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Lets an approved End expedition participate in vanilla's dragon fight with no real player in the End. Vanilla
 * populates the boss event only from {@code ServerLevel.getPlayers}; this hook adds the synthetic participant of an
 * active {@link EndPresence.Lease} after that refresh, so vanilla's own arena ticket, dragon spawn, crystal scan,
 * phase ticks, death sequence and exit portal all run unchanged.
 */
@Mixin(EnderDragonFight.class)
public abstract class EnderDragonFightMixin {
    @Shadow
    private ServerBossEvent dragonEvent;

    @Shadow
    private ServerLevel level;

    @Inject(method = "updatePlayers", at = @At("RETURN"))
    private void friendai$includeApprovedExpeditionParticipants(CallbackInfo ci) {
        for (ServerPlayer participant : EndPresence.participants(level)) {
            if (participant != null && participant.isAlive()) {
                dragonEvent.addPlayer(participant);
            }
        }
    }
}
