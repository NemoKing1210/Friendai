package dev.friendai.entity;

import com.mojang.datafixers.util.Either;
import com.mojang.serialization.Codec;
import com.mojang.serialization.Dynamic;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.friendai.FriendaiMod;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.companion.CompanionRoster;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

/**
 * Persists the authoritative {@link CompanionRoster} in the world save under {@code friendai:companion_roster}.
 *
 * <p>The roster is the single source of membership: a companion that is not in this record does not exist, and a
 * record that this build cannot read is kept rather than guessed. The file carries its own format version; a file
 * written by a newer build, or a file with one unreadable row, is loaded read-only so that the next autosave cannot
 * erase data this build does not understand. Every mutation therefore checks {@link #readOnly()} first.
 *
 * <p>It is a {@link SavedData} and not a second writer beside the existing protected stores: the world save is
 * already the durable record for the entity, the anchors and the life settings, and the roster has to move with
 * them. {@code setDirty()} is what makes the next save include it; the completion of that save is the world save
 * itself, which is the same guarantee the other three stores already rely on.
 */
public final class CompanionRosterData extends SavedData {
    /** The format version of this store; a newer one is read but never overwritten. */
    public static final int SAVE_VERSION = 2;

    private static final Codec<CompanionRoster.Entry> ENTRY_CODEC =
            RecordCodecBuilder.create(instance -> instance.group(
                            UUIDUtil.STRING_CODEC
                                    .fieldOf("id")
                                    .forGetter(entry -> entry.id().value()),
                            UUIDUtil.STRING_CODEC.fieldOf("owner").forGetter(CompanionRoster.Entry::owner),
                            Codec.STRING.optionalFieldOf("name", "").forGetter(CompanionRoster.Entry::name),
                            Codec.STRING
                                    .optionalFieldOf("state", "PUBLISHED")
                                    .forGetter(entry -> entry.state().name()),
                            Codec.LONG.optionalFieldOf("order", 0L).forGetter(CompanionRoster.Entry::creationOrder),
                            UUIDUtil.STRING_CODEC.optionalFieldOf("body").forGetter(CompanionRoster.Entry::body))
                    .apply(
                            instance,
                            (id, owner, name, state, order, body) -> new CompanionRoster.Entry(
                                    new CompanionId(id),
                                    owner,
                                    name,
                                    CompanionRoster.State.valueOf(state),
                                    order,
                                    body)));

    /**
     * One stored row, either a row this build understands or the raw encoded row it could not read. A raw row is
     * written back verbatim and forces the whole store read-only.
     */
    private static final Codec<Either<CompanionRoster.Entry, Dynamic<?>>> ROW =
            Codec.either(ENTRY_CODEC, Codec.PASSTHROUGH);

    /**
     * One owner's leader selection. It is derived from the live roster at save time rather than kept as a second
     * in-memory map, so a promotion, a retirement or a rename can never leave two answers behind.
     */
    private record LeaderRow(UUID owner, CompanionId id) {
        private static final Codec<LeaderRow> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                        UUIDUtil.STRING_CODEC.fieldOf("owner").forGetter(LeaderRow::owner),
                        UUIDUtil.STRING_CODEC
                                .fieldOf("id")
                                .forGetter(row -> row.id().value()))
                .apply(instance, (owner, id) -> new LeaderRow(owner, new CompanionId(id))));
    }

    /** One stored leader row, tolerant exactly like an entry row: an unreadable row keeps the store read-only. */
    private static final Codec<Either<LeaderRow, Dynamic<?>>> LEADER_ROW =
            Codec.either(LeaderRow.CODEC, Codec.PASSTHROUGH);

    private static final Codec<CompanionRosterData> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                    Codec.INT.optionalFieldOf("version", SAVE_VERSION).forGetter(CompanionRosterData::writableVersion),
                    ROW.listOf().optionalFieldOf("entries", List.of()).forGetter(CompanionRosterData::rows),
                    LEADER_ROW
                            .listOf()
                            .optionalFieldOf("leaders", List.of())
                            .forGetter(CompanionRosterData::leaderRows))
            .apply(instance, CompanionRosterData::new));

    public static final SavedDataType<CompanionRosterData> TYPE = new SavedDataType<>(
            FriendaiMod.id("companion_roster"), CompanionRosterData::new, CODEC, DataFixTypes.LEVEL);

    private final CompanionRoster roster = new CompanionRoster();
    private final int version;
    private final boolean readOnly;
    /** Raw rows this build could not read, kept so a save writes them back untouched instead of deleting them. */
    private final List<Dynamic<?>> unreadable;
    /** Raw leader rows this build could not read, preserved for the same reason. */
    private final List<Dynamic<?>> unreadableLeaders;

    public CompanionRosterData() {
        this(SAVE_VERSION, List.of(), List.of());
    }

    private CompanionRosterData(
            int version,
            List<Either<CompanionRoster.Entry, Dynamic<?>>> rows,
            List<Either<LeaderRow, Dynamic<?>>> leaders) {
        this.version = version;
        if (version > SAVE_VERSION) {
            FriendaiMod.LOGGER.warn(
                    "Companion roster has format {} but this build reads {}; keeping it read-only",
                    version,
                    SAVE_VERSION);
            this.readOnly = true;
            this.unreadable = List.of();
            this.unreadableLeaders = List.of();
            return;
        }
        List<Dynamic<?>> raw = new ArrayList<>();
        for (Either<CompanionRoster.Entry, Dynamic<?>> row : rows) {
            if (row.left().isPresent()) {
                roster.restore(row.left().get());
            } else {
                row.right().ifPresent(raw::add);
            }
        }
        List<Dynamic<?>> rawLeaders = new ArrayList<>();
        for (Either<LeaderRow, Dynamic<?>> row : leaders) {
            if (row.left().isPresent()) {
                LeaderRow leader = row.left().get();
                roster.restoreLeader(leader.owner(), leader.id());
            } else {
                row.right().ifPresent(rawLeaders::add);
            }
        }
        this.unreadable = List.copyOf(raw);
        this.unreadableLeaders = List.copyOf(rawLeaders);
        this.readOnly = !raw.isEmpty() || !rawLeaders.isEmpty();
        if (readOnly) {
            FriendaiMod.LOGGER.warn(
                    "Companion roster has {} unreadable row(s) and {} unreadable leader row(s); keeping it read-only",
                    raw.size(),
                    rawLeaders.size());
        }
    }

    /** A supported older file is written back as the current format; a future one keeps its own version. */
    private int writableVersion() {
        return version > SAVE_VERSION ? version : SAVE_VERSION;
    }

    public static CompanionRosterData get(net.minecraft.server.MinecraftServer server) {
        return server.getDataStorage().computeIfAbsent(TYPE);
    }

    /** Whether a mutation would be lost on the next save; every adapter must check this before writing. */
    public boolean readOnly() {
        return readOnly;
    }

    /** The live membership ledger; mutations on it must go through this class. */
    public CompanionRoster roster() {
        return roster;
    }

    /** Marks the roster dirty after {@link CompanionRoster} was mutated directly. */
    public void changed() {
        if (!readOnly) {
            setDirty();
        }
    }

    /** Reserves a slot and persists the reservation; a read-only store refuses instead of losing the write. */
    public CompanionRoster.Admission reserve(
            UUID owner, CompanionId id, String name, CompanionId requestedId, int cap) {
        if (readOnly) {
            return new CompanionRoster.Admission(false, CompanionRoster.Refusal.ID_EXISTS, id, "roster is read-only");
        }
        CompanionRoster.Admission admission = roster.reserve(owner, id, name, requestedId, cap);
        if (admission.admitted()) {
            setDirty();
        }
        return admission;
    }

    /** Publishes a reserved slot and persists the transition. */
    public void publish(CompanionId id, UUID body) {
        if (readOnly) {
            return;
        }
        roster.publish(id, body);
        setDirty();
    }

    /** Publishes only when the admitted body is the one the creation recorded, so a stale callback cannot finish it. */
    public void publishExpected(CompanionId id, UUID body) {
        if (readOnly) {
            return;
        }
        roster.publish(id, body, true);
        setDirty();
    }

    /** Records the body a reservation intends to insert, before the world accepts it. */
    public void expectBody(CompanionId id, UUID body) {
        if (readOnly) {
            return;
        }
        roster.expectBody(id, body);
        setDirty();
    }

    /** Records the current body after a respawn or dimension change. */
    public void bindBody(CompanionId id, UUID body) {
        if (readOnly) {
            return;
        }
        roster.bindBody(id, body);
        setDirty();
    }

    /** Retires a dismissed identity once and persists it. */
    public void retire(CompanionId id) {
        if (readOnly) {
            return;
        }
        roster.retire(id);
        setDirty();
    }

    /** Rolls back a reservation whose spawn was refused. */
    public void rollback(CompanionId id) {
        if (readOnly) {
            return;
        }
        roster.rollback(id);
        setDirty();
    }

    /** Imports the pre-roster primary once. */
    public void importLegacy(UUID owner, CompanionId legacy, String name) {
        if (readOnly) {
            return;
        }
        roster.importLegacy(owner, legacy, name);
        setDirty();
    }

    /** Makes sure an admitted body has a published row; idempotent across a duplicate load notification. */
    public void ensurePublished(UUID owner, CompanionId id, UUID body, String name) {
        if (readOnly) {
            return;
        }
        roster.ensurePublished(owner, id, body, name);
        setDirty();
    }

    /** Makes one live companion its owner's leader, persisting a successful promotion. */
    public boolean promote(CompanionId id) {
        if (readOnly) {
            return false;
        }
        boolean changed = roster.promote(id);
        if (changed) {
            setDirty();
        }
        return changed;
    }

    /** Renames a companion, persisting a successful rename. */
    public CompanionRoster.Admission rename(CompanionId id, String name) {
        if (readOnly) {
            return new CompanionRoster.Admission(false, CompanionRoster.Refusal.ID_EXISTS, id, "roster is read-only");
        }
        CompanionRoster.Admission result = roster.rename(id, name);
        if (result.admitted()) {
            setDirty();
        }
        return result;
    }

    /** The rows to persist: every understood entry plus any raw row this build could not read. */
    private List<Either<CompanionRoster.Entry, Dynamic<?>>> rows() {
        List<Either<CompanionRoster.Entry, Dynamic<?>>> rows =
                new ArrayList<>(roster.all().size() + unreadable.size());
        for (CompanionRoster.Entry entry : roster.all()) {
            rows.add(Either.left(entry));
        }
        for (Dynamic<?> raw : unreadable) {
            rows.add(Either.right(raw));
        }
        return rows;
    }

    /**
     * The leader rows to persist: the live primary of every owner, in roster order, plus any raw leader row this build
     * could not read. Deriving here is what keeps the stored selection in step with the roster.
     */
    private List<Either<LeaderRow, Dynamic<?>>> leaderRows() {
        List<Either<LeaderRow, Dynamic<?>>> rows = new ArrayList<>();
        java.util.Set<UUID> owners = new java.util.LinkedHashSet<>();
        for (CompanionRoster.Entry entry : roster.all()) {
            owners.add(entry.owner());
        }
        for (UUID owner : owners) {
            roster.primaryId(owner).ifPresent(id -> rows.add(Either.left(new LeaderRow(owner, id))));
        }
        for (Dynamic<?> raw : unreadableLeaders) {
            rows.add(Either.right(raw));
        }
        return rows;
    }

    /** The minimum a caller needs to know about a persisted row count, for diagnostics. */
    public Optional<CompanionRoster.Entry> primaryEntry(UUID owner) {
        return roster.primaryId(owner).flatMap(roster::entry);
    }
}
