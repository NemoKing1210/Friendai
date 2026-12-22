package dev.friendai.features.survival.minecraft;

import dev.friendai.entity.CompanionEntity;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.level.block.entity.BeaconBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ConduitBlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;

/**
 * Mirrors active vanilla area-effect sources onto a companion: a lit beacon with a valid pyramid and chosen effects,
 * and an active conduit underwater or in rain. Vanilla applies those effects only to players; this adapter reads the
 * real block entities in nearby loaded chunks on a bounded cadence, checks the companion is genuinely in range and
 * grants a short non-persistent effect that expires by itself. Leaving range removes only effects this mirror granted.
 */
public final class AreaEffectMirror {
    private static final int REFRESH_INTERVAL = 20;
    private static final int EFFECT_TICKS = 80;
    private static final int CONDUIT_RANGE = 32;

    private final CompanionEntity companion;
    private final Map<Holder<MobEffect>, Integer> granted = new HashMap<>();
    private int cooldown;

    public AreaEffectMirror(CompanionEntity companion) {
        this.companion = companion;
    }

    public void tick() {
        if (--cooldown > 0) return;
        cooldown = REFRESH_INTERVAL;
        if (!companion.isAlive() || !(companion.level() instanceof ServerLevel level)) return;
        Map<Holder<MobEffect>, Integer> desired = new HashMap<>();
        collect(level, desired);
        for (Map.Entry<Holder<MobEffect>, Integer> entry : desired.entrySet()) {
            Holder<MobEffect> effect = entry.getKey();
            int amplifier = entry.getValue();
            MobEffectInstance current = companion.getEffect(effect);
            boolean ours = granted.containsKey(effect);
            if (current == null
                    || current.getAmplifier() < amplifier
                    || (ours && current.getAmplifier() == amplifier && current.getDuration() < EFFECT_TICKS / 2)) {
                companion.addEffect(new MobEffectInstance(effect, EFFECT_TICKS, amplifier, true, true, true));
                granted.put(effect, amplifier);
            }
        }
        granted.keySet().removeIf(effect -> {
            if (desired.containsKey(effect)) return false;
            MobEffectInstance current = companion.getEffect(effect);
            if (current != null && current.getDuration() <= EFFECT_TICKS) {
                companion.removeEffect(effect);
            }
            return true;
        });
    }

    private void collect(ServerLevel level, Map<Holder<MobEffect>, Integer> desired) {
        BlockPos at = companion.blockPosition();
        int chunkX = at.getX() >> 4;
        int chunkZ = at.getZ() >> 4;
        for (int cx = chunkX - 2; cx <= chunkX + 2; cx++) {
            for (int cz = chunkZ - 2; cz <= chunkZ + 2; cz++) {
                if (!level.hasChunk(cx, cz)) continue;
                LevelChunk chunk = level.getChunk(cx, cz);
                for (BlockEntity blockEntity : chunk.getBlockEntities().values()) {
                    if (blockEntity instanceof BeaconBlockEntity beacon) {
                        collectBeacon(level, beacon, desired);
                    } else if (blockEntity instanceof ConduitBlockEntity conduit) {
                        collectConduit(level, conduit, desired);
                    }
                }
            }
        }
    }

    private void collectBeacon(ServerLevel level, BeaconBlockEntity beacon, Map<Holder<MobEffect>, Integer> desired) {
        CompoundTag tag = beacon.getUpdateTag(level.registryAccess());
        int levels = tag.getIntOr("Levels", 0);
        if (levels < 1) return;
        Holder<MobEffect> primary = effect(tag.getStringOr("primary_effect", ""));
        Holder<MobEffect> secondary = effect(tag.getStringOr("secondary_effect", ""));
        if (primary == null || !BeaconBlockEntity.validateEffects(primary, secondary, levels)) return;
        double range = 10.0 + levels * 10.0;
        if (beacon.getBlockPos().distSqr(companion.blockPosition()) > range * range) return;
        int amplifier = secondary != null && secondary.equals(primary) ? 1 : 0;
        desired.merge(primary, amplifier, Math::max);
        if (secondary != null) desired.merge(secondary, 0, Math::max);
    }

    private void collectConduit(
            ServerLevel level, ConduitBlockEntity conduit, Map<Holder<MobEffect>, Integer> desired) {
        if (!conduit.isActive()) return;
        if (conduit.getBlockPos().distSqr(companion.blockPosition()) > (double) CONDUIT_RANGE * CONDUIT_RANGE) {
            return;
        }
        if (!companion.isInWater() && !level.isRainingAt(companion.blockPosition())) return;
        desired.merge(MobEffects.CONDUIT_POWER, 0, Math::max);
    }

    private static Holder<MobEffect> effect(String id) {
        if (id == null || id.isBlank()) return null;
        Identifier key = Identifier.tryParse(id);
        if (key == null) return null;
        Optional<Holder.Reference<MobEffect>> holder = BuiltInRegistries.MOB_EFFECT.get(key);
        return holder.orElse(null);
    }
}
