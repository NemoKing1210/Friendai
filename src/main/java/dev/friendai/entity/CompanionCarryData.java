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
 * <p>The body is captured by the same codec a world save uses for the entity's inventory, equipment,
 * XP, settings and task queue before the entity is removed and applied to the replacement. A revived
 * body starts with full health and hunger instead of the food it died at. The record outlives an
 * automatic respawn so that "auto-respawn off, summon later" restores the same state, and it survives
 * a server restart because it is a {@link SavedData}. A death log is capped: the model only ever
 * needs the most recent one.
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
        OwnerCarry updated = withDeath(current, body, death);
        companions.put(key, updated);
        // The legacy owner row still mirrors the primary companion, so an older build and the owner-keyed prompt
        // keep finding this death.
        syncLegacyRow(key, updated);
        setDirty();
    }

    /**
     * Legacy owner-keyed record: it writes the row the legacy reads mean — the owner's primary once the roster knows
     * it, and the deterministic legacy identity before that — and mirrors the pre-roster owner row.
     */
    public void record(UUID owner, CompoundTag body, DeathRecord death) {
        if (owner == null || readOnly) {
            return;
        }
        OwnerCarry updated = withDeath(legacyRow(owner), body, death);
        companions.put(legacyKey(owner).value(), updated);
        owners.put(owner, updated);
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

    /** Legacy owner-keyed read of the owner's primary companion. */
    public Optional<CompoundTag> carry(UUID owner) {
        OwnerCarry current = legacyRow(owner);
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

    /** Legacy owner-keyed clear: the row the legacy reads mean, plus the pre-roster owner row. */
    public void clearCarry(UUID owner) {
        clearCarry(legacyKey(owner));
        if (readOnly) {
            return;
        }
        OwnerCarry current = owners.get(owner);
        if (current != null && current.hasBody()) {
            owners.put(owner, current.withBody(new CompoundTag()));
            setDirty();
        }
    }

    /**
     * Which logical identity an owner's legacy owner-keyed read means.
     *
     * <p>A pre-roster world keyed everything by the owner and had exactly one companion, so the legacy read meant
     * that body. Once an owner has several, the legacy read means their stable primary: the same companion the
     * owner-keyed command, menu and prompt already resolve. The index is filled by the roster adapter, so this store
     * stays free of world classes.
     */
    public interface PrimaryIndex {
        java.util.Optional<CompanionId> primaryOf(UUID owner);
    }

    private PrimaryIndex primaryIndex = owner -> java.util.Optional.empty();

    /** Installs the roster-backed primary lookup the legacy owner-keyed reads resolve through. */
    public void primaryIndex(PrimaryIndex index) {
        this.primaryIndex = index == null ? owner -> java.util.Optional.empty() : index;
    }

    /** The row a legacy owner-keyed read means: the owner's primary once the roster knows it, else the legacy id. */
    private OwnerCarry legacyRow(UUID owner) {
        CompanionId primary = legacyKey(owner);
        OwnerCarry current = companions.get(primary.value());
        if (current != null) {
            return current;
        }
        return owners.get(owner);
    }

    /** The identity a legacy owner-keyed write goes to: the roster's primary, or the deterministic legacy id. */
    private CompanionId legacyKey(UUID owner) {
        return primaryIndex.primaryOf(owner).orElseGet(() -> CompanionId.legacy(owner));
    }

    /** How many deaths this build has recorded for a companion, capped at {@link #MAX_DEATHS}. */
    public int deathCount(CompanionId companion) {
        OwnerCarry current = companions.get(companion.value());
        return current == null ? 0 : current.deaths().size();
    }

    /** Legacy owner-keyed death count: the owner's primary as the roster sees it. */
    public int deathCount(UUID owner) {
        OwnerCarry current = legacyRow(owner);
        return current == null ? 0 : current.deaths().size();
    }

    /** The newest recorded death of a companion, empty when it has never died in this world. */
    public Optional<DeathRecord> lastDeath(CompanionId companion) {
        OwnerCarry current = companions.get(companion.value());
        if (current == null || current.deaths().isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(current.deaths().getLast());
    }

    /** Legacy owner-keyed last death: the owner's primary as the roster sees it. */
    public Optional<DeathRecord> lastDeath(UUID owner) {
        OwnerCarry current = legacyRow(owner);
        if (current == null || current.deaths().isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(current.deaths().getLast());
    }

    /** The newest death of a companion that still has drops to fetch. */
    public Optional<DeathRecord> openDrops(CompanionId companion) {
        return lastDeath(companion).filter(death -> !death.drops().empty());
    }

    /** Legacy owner-keyed open drops: the owner's primary as the roster sees it. */
    public Optional<DeathRecord> openDrops(UUID owner) {
        return lastDeath(owner).filter(death -> !death.drops().empty());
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

    /** Legacy owner-keyed drop clear: the row the legacy reads mean, plus the pre-roster owner row. */
    public void clearDrops(UUID owner) {
        clearDrops(legacyKey(owner));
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

    /** Legacy owner-keyed refusal read: the owner's primary as the roster sees it. */
    public boolean refusedRecovery(UUID owner) {
        OwnerCarry current = legacyRow(owner);
        return current != null && current.refusedRecovery();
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

    /**
     * Legacy owner-keyed refusal write: it updates the row the legacy reads mean — the owner's primary once the
     * roster knows it — and the pre-roster owner row, so both readings agree.
     */
    public void setRefuseRecovery(UUID owner, boolean refused) {
        if (readOnly) {
            return;
        }
        CompanionId key = legacyKey(owner);
        OwnerCarry current = companions.get(key);
        if (current == null) {
            current = owners.get(owner);
        }
        OwnerCarry updated = current == null ? new OwnerCarry(new CompoundTag(), List.of(), refused) : current;
        if (updated.refusedRecovery() != refused) {
            updated = new OwnerCarry(updated.body(), updated.deaths(), refused);
        }
        companions.put(key.value(), updated);
        owners.put(owner, updated);
        setDirty();
    }

    /** One prompt line for a companion's newest death, or an empty string when there is none. */
    public String lastDeathLine(CompanionId companion) {
        return lastDeath(companion)
                .map(death -> "Last death: " + death.describe() + ".")
                .orElse("");
    }

    /** Legacy owner-keyed prompt line: the owner's primary as the roster sees it. */
    public String lastDeathLine(UUID owner) {
        return lastDeath(owner)
                .map(death -> "Last death: " + death.describe() + ".")
                .orElse("");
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
