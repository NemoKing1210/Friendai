package dev.friendai.entity;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.friendai.FriendaiMod;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

/** Per-owner lifecycle preferences and bed checkpoints, persisted independently from companion entities. */
public final class CompanionLifeData extends SavedData {
    public record RespawnPoint(ResourceKey<Level> dimension, BlockPos bed) {}

    /**
     * @param followMode the owner's follow switch; empty until they make the choice, so the config default applies
     * @param companionRespawns per-companion checkpoints keyed by the logical companion id, falling back to the shared
     *     {@code respawnPoint} for older saves and pre-roster companions
     * @param companionFollowTargets per-companion owner follow-target choices keyed by the logical companion id
     */
    private record OwnerState(
            boolean autoRespawn,
            String respawnPoint,
            boolean creativeMode,
            Optional<Boolean> followMode,
            boolean outline,
            Map<String, String> companionRespawns,
            Map<String, String> companionFollowTargets) {
        static final Codec<OwnerState> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                        Codec.BOOL.optionalFieldOf("autoRespawn", true).forGetter(OwnerState::autoRespawn),
                        Codec.STRING.optionalFieldOf("respawnPoint", "").forGetter(OwnerState::respawnPoint),
                        Codec.BOOL.optionalFieldOf("creativeMode", false).forGetter(OwnerState::creativeMode),
                        Codec.BOOL.optionalFieldOf("followMode").forGetter(OwnerState::followMode),
                        Codec.BOOL.optionalFieldOf("outline", false).forGetter(OwnerState::outline),
                        Codec.unboundedMap(Codec.STRING, Codec.STRING)
                                .optionalFieldOf("companionRespawns", Map.of())
                                .forGetter(OwnerState::companionRespawns),
                        Codec.unboundedMap(Codec.STRING, Codec.STRING)
                                .optionalFieldOf("companionFollowTargets", Map.of())
                                .forGetter(OwnerState::companionFollowTargets))
                .apply(instance, OwnerState::new));

        OwnerState {
            companionRespawns = companionRespawns == null ? Map.of() : Map.copyOf(companionRespawns);
            companionFollowTargets = companionFollowTargets == null ? Map.of() : Map.copyOf(companionFollowTargets);
        }
    }

    private static final Codec<CompanionLifeData> CODEC = Codec.unboundedMap(UUIDUtil.STRING_CODEC, OwnerState.CODEC)
            .xmap(CompanionLifeData::new, data -> data.owners);
    public static final SavedDataType<CompanionLifeData> TYPE =
            new SavedDataType<>(FriendaiMod.id("companion_life"), CompanionLifeData::new, CODEC, DataFixTypes.LEVEL);

    private final Map<UUID, OwnerState> owners = new HashMap<>();

    public CompanionLifeData() {}

    private CompanionLifeData(Map<UUID, OwnerState> owners) {
        this.owners.putAll(owners);
    }

    public static CompanionLifeData get(MinecraftServer server) {
        return server.getDataStorage().computeIfAbsent(TYPE);
    }

    public boolean autoRespawn(UUID owner) {
        return state(owner).autoRespawn();
    }

    public boolean creativeMode(UUID owner) {
        return state(owner).creativeMode();
    }

    private OwnerState state(UUID owner) {
        return owners.getOrDefault(owner, new OwnerState(true, "", false, Optional.empty(), false, Map.of(), Map.of()));
    }

    public Optional<RespawnPoint> respawnPoint(UUID owner) {
        return parseRespawn(state(owner).respawnPoint());
    }

    /**
     * The checkpoint for one logical companion, falling back to the owner's shared legacy point when that companion
     * has none of its own (an older save or a companion the roster has not recorded yet).
     */
    public Optional<RespawnPoint> respawnPoint(UUID owner, dev.friendai.foundation.companion.CompanionId companion) {
        if (owner == null) return Optional.empty();
        if (companion != null) {
            Optional<RespawnPoint> own =
                    parseRespawn(state(owner).companionRespawns().get(companion.toString()));
            if (own.isPresent()) return own;
        }
        return respawnPoint(owner);
    }

    private static Optional<RespawnPoint> parseRespawn(String saved) {
        if (saved == null || saved.isBlank()) {
            return Optional.empty();
        }
        int separator = saved.lastIndexOf('|');
        if (separator <= 0 || separator == saved.length() - 1) {
            return Optional.empty();
        }
        Identifier dimension = Identifier.tryParse(saved.substring(0, separator));
        if (dimension == null) {
            return Optional.empty();
        }
        try {
            long packedBed = Long.parseLong(saved.substring(separator + 1));
            return Optional.of(
                    new RespawnPoint(ResourceKey.create(Registries.DIMENSION, dimension), BlockPos.of(packedBed)));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static String encodeRespawn(RespawnPoint point) {
        return point == null
                ? ""
                : point.dimension().identifier() + "|" + point.bed().asLong();
    }

    public void setAutoRespawn(UUID owner, boolean enabled) {
        OwnerState current = state(owner);
        if (current.autoRespawn() != enabled) {
            owners.put(
                    owner,
                    new OwnerState(
                            enabled,
                            current.respawnPoint(),
                            current.creativeMode(),
                            current.followMode(),
                            current.outline(),
                            current.companionRespawns(),
                            current.companionFollowTargets()));
            setDirty();
        }
    }

    public void setRespawnPoint(UUID owner, RespawnPoint point) {
        OwnerState current = state(owner);
        String next = encodeRespawn(point);
        if (!current.respawnPoint().equals(next)) {
            owners.put(
                    owner,
                    new OwnerState(
                            current.autoRespawn(),
                            next,
                            current.creativeMode(),
                            current.followMode(),
                            current.outline(),
                            current.companionRespawns(),
                            current.companionFollowTargets()));
            setDirty();
        }
    }

    /** Sets one logical companion's own checkpoint, leaving the other siblings' points untouched. */
    public void setRespawnPoint(
            UUID owner, dev.friendai.foundation.companion.CompanionId companion, RespawnPoint point) {
        if (companion == null) {
            setRespawnPoint(owner, point);
            return;
        }
        OwnerState current = state(owner);
        String key = companion.toString();
        String next = encodeRespawn(point);
        String previous = current.companionRespawns().get(key);
        if (next.equals(previous == null ? "" : previous)) {
            return;
        }
        Map<String, String> points = new HashMap<>(current.companionRespawns());
        if (next.isEmpty()) {
            points.remove(key);
        } else {
            points.put(key, next);
        }
        owners.put(
                owner,
                new OwnerState(
                        current.autoRespawn(),
                        current.respawnPoint(),
                        current.creativeMode(),
                        current.followMode(),
                        current.outline(),
                        points,
                        current.companionFollowTargets()));
        setDirty();
    }

    /** The owner's follow switch, empty until they choose; the config default applies otherwise. */
    public Optional<Boolean> followModeChoice(UUID owner) {
        return state(owner).followMode();
    }

    /** @param enabled whether the companion walks to its owner on its own initiative */
    public void setFollowMode(UUID owner, boolean enabled) {
        OwnerState current = state(owner);
        if (!current.followMode().equals(Optional.of(enabled))
                || !current.companionFollowTargets().isEmpty()) {
            owners.put(
                    owner,
                    new OwnerState(
                            current.autoRespawn(),
                            current.respawnPoint(),
                            current.creativeMode(),
                            Optional.of(enabled),
                            current.outline(),
                            current.companionRespawns(),
                            Map.of()));
            setDirty();
        }
    }

    public void setCreativeMode(UUID owner, boolean enabled) {
        OwnerState current = state(owner);
        if (current.creativeMode() != enabled) {
            owners.put(
                    owner,
                    new OwnerState(
                            current.autoRespawn(),
                            current.respawnPoint(),
                            enabled,
                            current.followMode(),
                            current.outline(),
                            current.companionRespawns(),
                            current.companionFollowTargets()));
            setDirty();
        }
    }

    /** The owner's outline switch for this world's companion; off until they turn it on. */
    public boolean outline(UUID owner) {
        return state(owner).outline();
    }

    public void setOutline(UUID owner, boolean enabled) {
        OwnerState current = state(owner);
        if (current.outline() != enabled) {
            owners.put(
                    owner,
                    new OwnerState(
                            current.autoRespawn(),
                            current.respawnPoint(),
                            current.creativeMode(),
                            current.followMode(),
                            enabled,
                            current.companionRespawns(),
                            current.companionFollowTargets()));
            setDirty();
        }
    }

    /** The owner's follow target for one logical companion, when they chose one. */
    public Optional<dev.friendai.agent.chat.FollowTargetSetting> followTargetChoice(
            UUID owner, dev.friendai.foundation.companion.CompanionId companion) {
        if (owner == null || companion == null) return Optional.empty();
        return dev.friendai.agent.chat.FollowTargetSetting.parse(
                state(owner).companionFollowTargets().get(companion.toString()));
    }

    /** Stores or clears one logical companion's owner-chosen follow target, leaving siblings untouched. */
    public void setFollowTarget(
            UUID owner,
            dev.friendai.foundation.companion.CompanionId companion,
            dev.friendai.agent.chat.FollowTargetSetting setting) {
        if (owner == null || companion == null) return;
        OwnerState current = state(owner);
        String key = companion.toString();
        String next = setting == null ? "" : setting.encode();
        String previous = current.companionFollowTargets().getOrDefault(key, "");
        if (next.equals(previous)) return;
        Map<String, String> targets = new HashMap<>(current.companionFollowTargets());
        if (next.isEmpty()) targets.remove(key);
        else targets.put(key, next);
        owners.put(
                owner,
                new OwnerState(
                        current.autoRespawn(),
                        current.respawnPoint(),
                        current.creativeMode(),
                        current.followMode(),
                        current.outline(),
                        current.companionRespawns(),
                        targets));
        setDirty();
    }
}
