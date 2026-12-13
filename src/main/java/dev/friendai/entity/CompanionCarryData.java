package dev.friendai.entity;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.friendai.FriendaiMod;
import dev.friendai.features.survival.DeathRecord;
import dev.friendai.foundation.companion.CompanionId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

/**
 * What a companion carries through death, plus the last few deaths themselves, stored per owner.
 *
 * <p>The body is the same NBT a world save writes for the entity's inventory, equipment, hunger, XP,
 * settings and task queue, captured before the entity is removed and applied to the replacement. The
 * record outlives an automatic respawn so that "auto-respawn off, summon later" restores the same
 * state, and it survives a server restart because it is a {@link SavedData}. A death log is capped:
 * the model only ever needs the most recent one.
 */
public final class CompanionCarryData extends SavedData {
    /**
     * The format version of this store; a newer one is not guessed. Version 2 added the recovery facts to a death:
     * the item entities it spawned, the stack fallback and the respawn point. Version 3 adds the per-companion map;
     * the old per-owner map is still read and written for the legacy primary, so a pre-roster file keeps working.
     */
    public static final int SAVE_VERSION = 3;

    /** How many deaths are kept per owner; the prompt renders only the newest. */
    public static final int MAX_DEATHS = 5;

    private static final Codec<DeathRecord.Drops> DROPS_CODEC = RecordCodecBuilder.create(instance -> instance.group(
                    Codec.STRING
                            .listOf()
                            .optionalFieldOf("entities", List.of())
                            .forGetter(drops -> drops.entities().stream()
                                    .map(UUID::toString)
                                    .toList()),
                    Codec.STRING.listOf().optionalFieldOf("stacks", List.of()).forGetter(DeathRecord.Drops::stacks),
                    Codec.BOOL.optionalFieldOf("unrecoverable", false).forGetter(DeathRecord.Drops::unrecoverable))
            .apply(
                    instance,
                    (entities, stacks, unrecoverable) ->
                            new DeathRecord.Drops(uuids(entities), stacks, unrecoverable)));

    private static final Codec<DeathRecord.Respawn> RESPAWN_CODEC =
            RecordCodecBuilder.create(instance -> instance.group(
                            Codec.STRING.optionalFieldOf("dimension", "").forGetter(DeathRecord.Respawn::dimension),
                            Codec.INT.optionalFieldOf("x", 0).forGetter(DeathRecord.Respawn::x),
                            Codec.INT.optionalFieldOf("y", 0).forGetter(DeathRecord.Respawn::y),
                            Codec.INT.optionalFieldOf("z", 0).forGetter(DeathRecord.Respawn::z))
                    .apply(instance, DeathRecord.Respawn::new));

    private static final Codec<DeathRecord> DEATH_RECORD_CODEC = RecordCodecBuilder.create(instance -> instance.group(
                    Codec.STRING.optionalFieldOf("dimension", "").forGetter(DeathRecord::dimension),
                    Codec.INT.optionalFieldOf("x", 0).forGetter(DeathRecord::x),
                    Codec.INT.optionalFieldOf("y", 0).forGetter(DeathRecord::y),
                    Codec.INT.optionalFieldOf("z", 0).forGetter(DeathRecord::z),
                    Codec.STRING.optionalFieldOf("cause", "").forGetter(DeathRecord::cause),
                    Codec.STRING.optionalFieldOf("killer", "").forGetter(DeathRecord::killer),
                    Codec.LONG.optionalFieldOf("tick", 0L).forGetter(DeathRecord::tick),
                    DROPS_CODEC.optionalFieldOf("drops").forGetter(death -> Optional.of(death.drops())),
                    RESPAWN_CODEC.optionalFieldOf("respawn").forGetter(death -> Optional.ofNullable(death.respawn())))
            .apply(
                    instance,
                    (dimension, x, y, z, cause, killer, tick, drops, respawn) -> new DeathRecord(
                            dimension,
                            x,
                            y,
                            z,
                            cause,
                            killer,
                            tick,
                            drops.orElse(DeathRecord.Drops.NONE),
                            respawn.orElse(null))));

    private record OwnerCarry(CompoundTag body, List<DeathRecord> deaths, boolean refusedRecovery) {
        private static final Codec<OwnerCarry> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                        CompoundTag.CODEC
                                .optionalFieldOf("body", new CompoundTag())
                                .forGetter(OwnerCarry::body),
                        DEATH_RECORD_CODEC
                                .listOf()
                                .optionalFieldOf("deaths", List.of())
                                .forGetter(OwnerCarry::deaths),
                        Codec.BOOL.optionalFieldOf("refused_recovery", false).forGetter(OwnerCarry::refusedRecovery))
                .apply(instance, OwnerCarry::new));

        private OwnerCarry {
            body = body == null ? new CompoundTag() : body;
            deaths = List.copyOf(deaths == null ? List.of() : deaths);
        }

        private OwnerCarry withBody(CompoundTag next) {
            return new OwnerCarry(next, deaths, refusedRecovery);
        }

        private OwnerCarry withDeaths(List<DeathRecord> next) {
            return new OwnerCarry(body, next, refusedRecovery);
        }

        private boolean hasBody() {
            return !body.isEmpty();
        }
    }

    private static final Codec<Map<UUID, OwnerCarry>> OWNER_CARRY_MAP =
            Codec.unboundedMap(UUIDUtil.STRING_CODEC, OwnerCarry.CODEC);
    private static final Codec<Map<UUID, OwnerCarry>> COMPANION_CARRY_MAP =
            Codec.unboundedMap(UUIDUtil.STRING_CODEC, OwnerCarry.CODEC);

    private static final Codec<CompanionCarryData> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                    Codec.INT.optionalFieldOf("version", SAVE_VERSION).forGetter(data -> data.version),
                    OWNER_CARRY_MAP.optionalFieldOf("owners", Map.of()).forGetter(data -> data.owners),
                    COMPANION_CARRY_MAP.optionalFieldOf("companions", Map.of()).forGetter(data -> data.companions))
            .apply(instance, CompanionCarryData::new));

    public static final SavedDataType<CompanionCarryData> TYPE =
            new SavedDataType<>(FriendaiMod.id("companion_carry"), CompanionCarryData::new, CODEC, DataFixTypes.LEVEL);

    /** The pre-roster per-owner rows, kept for the legacy primary so an older build can read them. */
    private final Map<UUID, OwnerCarry> owners;
    /** The per-companion rows the roster addresses. */
    private final Map<UUID, OwnerCarry> companions;

    private final int version;
    /** A file written by a newer build is read but never overwritten. */
    private final boolean readOnly;

    public CompanionCarryData() {
        this(SAVE_VERSION, Map.of(), Map.of());
    }

    private CompanionCarryData(int version, Map<UUID, OwnerCarry> owners, Map<UUID, OwnerCarry> companions) {
        if (version > SAVE_VERSION) {
            FriendaiMod.LOGGER.warn(
                    "Companion carry data has format {} but this build reads {}; keeping it read-only",
                    version,
                    SAVE_VERSION);
            this.version = version;
            this.owners = new HashMap<>();
            this.companions = new HashMap<>();
            this.readOnly = true;
            return;
        }
        this.version = SAVE_VERSION;
        this.owners = new HashMap<>(owners == null ? Map.of() : owners);
        this.companions = new HashMap<>(companions == null ? Map.of() : companions);
        if (version < SAVE_VERSION) {
            // A pre-roster file knew one body per owner; that body becomes the owner's deterministic legacy companion.
            for (Map.Entry<UUID, OwnerCarry> entry : owners.entrySet()) {
                companions.putIfAbsent(CompanionId.legacy(entry.getKey()).value(), entry.getValue());
            }
        }
        this.readOnly = false;
    }

    /** Parses stored ids, skipping anything corrupted rather than dropping the whole record. */
    private static List<UUID> uuids(List<String> stored) {
        List<UUID> ids = new ArrayList<>(stored.size());
        for (String id : stored) {
            try {
                ids.add(UUID.fromString(id));
            } catch (IllegalArgumentException ignored) {
                // A hand-edited file keeps its other drops.
            }
        }
        return ids;
    }

    public static CompanionCarryData get(MinecraftServer server) {
        return server.getDataStorage().computeIfAbsent(TYPE);
    }

    /** Stores the body captured at death for one logical companion and appends the death. */
    public void record(CompanionId companion, CompoundTag body, DeathRecord death) {
        if (companion == null || readOnly) {
            return;
        }
        UUID key = companion.value();
        OwnerCarry current = companions.get(key);
        companions.put(key, withDeath(current, body, death));
        setDirty();
    }

    /**
     * Legacy owner-keyed record. The owner's one companion is their deterministic legacy identity, so this writes
     * that companion's row and the legacy owner row together.
     */
    public void record(UUID owner, CompoundTag body, DeathRecord death) {
        if (owner == null || readOnly) {
            return;
        }
        OwnerCarry current = owners.get(owner);
        owners.put(owner, withDeath(current, body, death));
        companions.put(CompanionId.legacy(owner).value(), owners.get(owner));
        setDirty();
    }

    private static OwnerCarry withDeath(OwnerCarry current, CompoundTag body, DeathRecord death) {
        List<DeathRecord> deaths = new ArrayList<>(current == null ? List.of() : current.deaths());
        if (death != null) {
            deaths.add(death);
            while (deaths.size() > MAX_DEATHS) {
                deaths.removeFirst();
            }
        }
        return new OwnerCarry(body, deaths, false);
    }

    /** The body waiting to be applied to one companion's next body, if any. */
    public Optional<CompoundTag> carry(CompanionId companion) {
        OwnerCarry current = companions.get(companion.value());
        return current != null && current.hasBody() ? Optional.of(current.body().copy()) : Optional.empty();
    }

    /** Legacy owner-keyed read of the owner's deterministic legacy companion. */
    public Optional<CompoundTag> carry(UUID owner) {
        OwnerCarry current = companions.get(CompanionId.legacy(owner).value());
        if (current == null) {
            current = owners.get(owner);
        }
        return current != null && current.hasBody() ? Optional.of(current.body().copy()) : Optional.empty();
    }

    /** Drops a companion's pending body but keeps its death log: the state was applied, the death is remembered. */
    public void clearCarry(CompanionId companion) {
        if (readOnly) {
            return;
        }
        UUID key = companion.value();
        OwnerCarry current = companions.get(key);
        if (current == null || !current.hasBody()) {
            return;
        }
        OwnerCarry cleared = current.withBody(new CompoundTag());
        companions.put(key, cleared);
        syncLegacyRow(key, cleared);
        setDirty();
    }

    /** Legacy owner-keyed clear of the owner's deterministic legacy companion. */
    public void clearCarry(UUID owner) {
        clearCarry(CompanionId.legacy(owner));
        if (readOnly) {
            return;
        }
        OwnerCarry current = owners.get(owner);
        if (current != null && current.hasBody()) {
            owners.put(owner, current.withBody(new CompoundTag()));
            setDirty();
        }
    }

    /** How many deaths this build has recorded for a companion, capped at {@link #MAX_DEATHS}. */
    public int deathCount(CompanionId companion) {
        OwnerCarry current = companions.get(companion.value());
        return current == null ? 0 : current.deaths().size();
    }

    /** Legacy owner-keyed death count. */
    public int deathCount(UUID owner) {
        return deathCount(CompanionId.legacy(owner));
    }

    /** The newest recorded death of a companion, empty when it has never died in this world. */
    public Optional<DeathRecord> lastDeath(CompanionId companion) {
        OwnerCarry current = companions.get(companion.value());
        if (current == null || current.deaths().isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(current.deaths().getLast());
    }

    /** Legacy owner-keyed last death. */
    public Optional<DeathRecord> lastDeath(UUID owner) {
        return lastDeath(CompanionId.legacy(owner));
    }

    /** The newest death of a companion that still has drops to fetch. */
    public Optional<DeathRecord> openDrops(CompanionId companion) {
        return lastDeath(companion).filter(death -> !death.drops().empty());
    }

    /** Legacy owner-keyed open drops. */
    public Optional<DeathRecord> openDrops(UUID owner) {
        return openDrops(CompanionId.legacy(owner));
    }

    /** Marks a companion's drops as dealt with (collected, gone or forbidden) and keeps the death itself. */
    public void clearDrops(CompanionId companion) {
        if (readOnly) {
            return;
        }
        UUID key = companion.value();
        OwnerCarry current = companions.get(key);
        if (current == null || current.deaths().isEmpty()) {
            return;
        }
        OwnerCarry updated = withDropsCleared(current);
        companions.put(key, updated);
        syncLegacyRow(key, updated);
        setDirty();
    }

    /** Legacy owner-keyed drop clear. */
    public void clearDrops(UUID owner) {
        clearDrops(CompanionId.legacy(owner));
        if (readOnly) {
            return;
        }
        OwnerCarry current = owners.get(owner);
        if (current == null || current.deaths().isEmpty()) {
            return;
        }
        owners.put(owner, withDropsCleared(current));
        setDirty();
    }

    private static OwnerCarry withDropsCleared(OwnerCarry current) {
        List<DeathRecord> deaths = new ArrayList<>(current.deaths());
        DeathRecord newest = deaths.getLast();
        deaths.set(
                deaths.size() - 1,
                new DeathRecord(
                        newest.dimension(),
                        newest.x(),
                        newest.y(),
                        newest.z(),
                        newest.cause(),
                        newest.killer(),
                        newest.tick(),
                        DeathRecord.Drops.NONE,
                        newest.respawn()));
        return current.withDeaths(deaths);
    }

    /** Whether the owner told a companion not to go back for its last death. */
    public boolean refusedRecovery(CompanionId companion) {
        OwnerCarry current = companions.get(companion.value());
        if (current != null) {
            return current.refusedRecovery();
        }
        // A pre-roster row for a legacy identity may not have been mirrored into the companion map yet.
        OwnerCarry legacy = owners.get(ownerOf(companion));
        return legacy != null && legacy.refusedRecovery();
    }

    private UUID ownerOf(CompanionId companion) {
        for (Map.Entry<UUID, OwnerCarry> entry : owners.entrySet()) {
            if (CompanionId.legacy(entry.getKey()).equals(companion)) {
                return entry.getKey();
            }
        }
        return null;
    }

    /** Legacy owner-keyed refusal read. */
    public boolean refusedRecovery(UUID owner) {
        return refusedRecovery(CompanionId.legacy(owner));
    }

    /** Sets or clears a companion's refusal; a later death clears it by itself. */
    public void setRefuseRecovery(CompanionId companion, boolean refused) {
        if (readOnly) {
            return;
        }
        UUID key = companion.value();
        OwnerCarry current = companions.get(key);
        OwnerCarry updated;
        if (current == null) {
            updated = new OwnerCarry(new CompoundTag(), List.of(), refused);
        } else if (current.refusedRecovery() != refused) {
            updated = new OwnerCarry(current.body(), current.deaths(), refused);
        } else {
            return;
        }
        companions.put(key, updated);
        syncLegacyRow(key, updated);
        setDirty();
    }

    /** Legacy owner-keyed refusal write; it updates the deterministic legacy companion's row too. */
    public void setRefuseRecovery(UUID owner, boolean refused) {
        if (readOnly) {
            return;
        }
        OwnerCarry current = owners.get(owner);
        OwnerCarry updated;
        if (current == null) {
            updated = new OwnerCarry(new CompoundTag(), List.of(), refused);
        } else if (current.refusedRecovery() != refused) {
            updated = new OwnerCarry(current.body(), current.deaths(), refused);
        } else {
            // Already in the requested state on the owner row, but a companion row may disagree; keep them equal.
            companions.put(CompanionId.legacy(owner).value(), current);
            return;
        }
        owners.put(owner, updated);
        companions.put(CompanionId.legacy(owner).value(), updated);
        setDirty();
    }

    /** One prompt line for a companion's newest death, or an empty string when there is none. */
    public String lastDeathLine(CompanionId companion) {
        return lastDeath(companion)
                .map(death -> "Last death: " + death.describe() + ".")
                .orElse("");
    }

    /** Legacy owner-keyed prompt line. */
    public String lastDeathLine(UUID owner) {
        return lastDeathLine(CompanionId.legacy(owner));
    }

    /** Mirrors a companion row into the legacy owner row when that companion is the owner's deterministic legacy one. */
    private void syncLegacyRow(UUID companionKey, OwnerCarry updated) {
        for (Map.Entry<UUID, OwnerCarry> entry : new ArrayList<>(owners.entrySet())) {
            if (CompanionId.legacy(entry.getKey()).value().equals(companionKey)) {
                owners.put(entry.getKey(), updated);
            }
        }
    }
}
