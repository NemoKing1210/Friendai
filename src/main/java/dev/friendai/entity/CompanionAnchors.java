package dev.friendai.entity;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.friendai.FriendaiMod;
import dev.friendai.foundation.companion.CompanionId;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

/**
 * Where each companion was last seen. Persisted with the world so the mod can load a companion's chunk on the next
 * server start, even when no player is near it.
 *
 * <p>Version 1 adds a per-companion map. The pre-roster file was one anchor per <em>owner</em>, because the mod
 * allowed exactly one companion per owner; that map is still read as {@code owners} and still written for the
 * owner's primary, so an existing world keeps its anchor and an older build can still read this file. A companion
 * bound to its owner's primary keeps both rows in step; a sibling has only its {@code companions} row.
 */
public final class CompanionAnchors extends SavedData {
    /** The format version of this store; older files carry no version and read as version 0. */
    public static final int SAVE_VERSION = 1;

    /** One companion's dimension and chunk. */
    public record Anchor(ResourceKey<Level> dimension, ChunkPos chunk) {
        static final Codec<Anchor> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                        ResourceKey.codec(Registries.DIMENSION)
                                .fieldOf("dimension")
                                .forGetter(Anchor::dimension),
                        ChunkPos.CODEC.fieldOf("chunk").forGetter(Anchor::chunk))
                .apply(instance, Anchor::new));
    }

    private static final Codec<Map<UUID, Anchor>> OWNER_MAP = Codec.unboundedMap(UUIDUtil.STRING_CODEC, Anchor.CODEC);
    private static final Codec<Map<UUID, Anchor>> COMPANION_MAP =
            Codec.unboundedMap(UUIDUtil.STRING_CODEC, Anchor.CODEC);

    private static final Codec<CompanionAnchors> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                    Codec.INT.optionalFieldOf("version", 0).forGetter(CompanionAnchors::version),
                    OWNER_MAP.optionalFieldOf("owners", Map.of()).forGetter(CompanionAnchors::ownerRows),
                    COMPANION_MAP.optionalFieldOf("companions", Map.of()).forGetter(CompanionAnchors::companionRows))
            .apply(instance, CompanionAnchors::new));

    public static final SavedDataType<CompanionAnchors> TYPE =
            new SavedDataType<>(FriendaiMod.id("companion_anchors"), CompanionAnchors::new, CODEC, DataFixTypes.LEVEL);

    private final Map<UUID, Anchor> owners = new HashMap<>();
    private final Map<UUID, Anchor> companions = new HashMap<>();
    private final int version;
    /** Bumped on every change, so a tick can notice a new saved anchor without copying the whole map. */
    private long revision;

    public CompanionAnchors() {
        this(SAVE_VERSION, Map.of(), Map.of());
    }

    private CompanionAnchors(int version, Map<UUID, Anchor> owners, Map<UUID, Anchor> companions) {
        this.version = version;
        this.owners.putAll(owners);
        this.companions.putAll(companions);
        if (version < SAVE_VERSION) {
            // A pre-roster file knew one body per owner; that body is the owner's deterministic legacy companion.
            for (Map.Entry<UUID, Anchor> entry : owners.entrySet()) {
                companions.putIfAbsent(CompanionId.legacy(entry.getKey()).value(), entry.getValue());
            }
        }
    }

    public int version() {
        return version;
    }

    /** The anchor of one logical companion. */
    public Optional<Anchor> get(CompanionId companion) {
        return Optional.ofNullable(companions.get(companion.value()));
    }

    /**
     * Stores a companion's anchor; only marks the data dirty when it actually changed.
     *
     * <p>The legacy owner row is written separately by {@link #mirrorOwner} for the owner's primary only, so this
     * method allocates nothing on a steady tick even though the loader calls it for every loaded companion.
     */
    public void put(CompanionId companion, Anchor anchor) {
        Anchor previous = companions.put(companion.value(), anchor);
        if (!anchor.equals(previous)) {
            revision++;
            setDirty();
        }
    }

    public void remove(CompanionId companion) {
        if (companions.remove(companion.value()) != null) {
            revision++;
            setDirty();
        }
    }

    /**
     * Legacy owner-keyed write: the owner's anchor and the deterministic legacy companion's anchor move together.
     * Kept for the old callers and old tests; new code addresses a companion by {@link CompanionId}.
     */
    public void put(UUID owner, Anchor anchor) {
        // One logical change, one revision bump: the companion row and the owner mirror move together.
        Anchor previous = companions.put(CompanionId.legacy(owner).value(), anchor);
        Anchor previousOwner = owners.put(owner, anchor);
        if (!anchor.equals(previous) || !anchor.equals(previousOwner)) {
            revision++;
            setDirty();
        }
    }

    /**
     * Writes the legacy owner mirror row alone, for the owner's primary whose identity is not the deterministic
     * legacy id. The legacy {@link #put(UUID, Anchor)} also plants a companion row under {@link
     * CompanionId#legacy(UUID)}, which would be a phantom anchor for a primary created under its own random
     * identity: a restart would arm chunk tickets for a companion that never existed.
     */
    public void mirrorOwner(UUID owner, Anchor anchor) {
        Anchor previous = owners.put(owner, anchor);
        if (!anchor.equals(previous)) {
            revision++;
            setDirty();
        }
    }

    /** Legacy owner-keyed read, falling back to the owner row of a pre-roster file. */
    public Optional<Anchor> get(UUID owner) {
        Anchor companion = companions.get(CompanionId.legacy(owner).value());
        return Optional.ofNullable(companion != null ? companion : owners.get(owner));
    }

    /** Legacy owner-keyed removal of both rows. */
    public void remove(UUID owner) {
        boolean removed = companions.remove(CompanionId.legacy(owner).value()) != null;
        if (owners.remove(owner) != null) {
            removed = true;
        }
        if (removed) {
            revision++;
            setDirty();
        }
    }

    /** Changes since the file was loaded; equal revisions mean the saved anchor set cannot have changed. */
    public long revision() {
        return revision;
    }

    /** Every companion anchor, as a copy safe to iterate while removing entries. */
    public Map<UUID, Anchor> all() {
        return new HashMap<>(companions);
    }

    /** The legacy owner rows, as a copy. */
    public Map<UUID, Anchor> allOwners() {
        return new HashMap<>(owners);
    }

    /** Companion ids that have an anchor row. */
    public Set<UUID> companionIds() {
        return Set.copyOf(companions.keySet());
    }

    private Map<UUID, Anchor> ownerRows() {
        return owners;
    }

    private Map<UUID, Anchor> companionRows() {
        return companions;
    }
}
