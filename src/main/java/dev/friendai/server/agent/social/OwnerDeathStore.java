package dev.friendai.server.agent.social;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dev.friendai.FriendaiMod;
import dev.friendai.features.survival.OwnerDeathLog;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

/** Versioned world-save record of each owner's bounded recent death places; never sent to other players. */
public final class OwnerDeathStore extends SavedData {
    public static final int VERSION = 1;
    private static final Codec<OwnerDeathLog.Entry> ENTRY_CODEC = RecordCodecBuilder.create(instance -> instance.group(
                    Codec.STRING.optionalFieldOf("dimension", "").forGetter(OwnerDeathLog.Entry::dimension),
                    Codec.INT.optionalFieldOf("x", 0).forGetter(OwnerDeathLog.Entry::x),
                    Codec.INT.optionalFieldOf("y", 0).forGetter(OwnerDeathLog.Entry::y),
                    Codec.INT.optionalFieldOf("z", 0).forGetter(OwnerDeathLog.Entry::z),
                    Codec.STRING.optionalFieldOf("cause", "").forGetter(OwnerDeathLog.Entry::cause),
                    Codec.STRING.listOf().optionalFieldOf("drops", List.of()).forGetter(OwnerDeathLog.Entry::drops),
                    Codec.LONG.optionalFieldOf("at", 0L).forGetter(OwnerDeathLog.Entry::atMillis))
            .apply(instance, OwnerDeathLog.Entry::new));
    private static final Codec<OwnerDeathStore> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                    Codec.INT.optionalFieldOf("version", VERSION).forGetter(store -> store.version),
                    Codec.unboundedMap(UUIDUtil.STRING_CODEC, ENTRY_CODEC.listOf())
                            .optionalFieldOf("owners", Map.of())
                            .forGetter(store -> store.owners))
            .apply(instance, OwnerDeathStore::new));
    public static final SavedDataType<OwnerDeathStore> TYPE =
            new SavedDataType<>(FriendaiMod.id("owner_deaths"), OwnerDeathStore::new, CODEC, DataFixTypes.LEVEL);

    private final Map<UUID, List<OwnerDeathLog.Entry>> owners;
    private final int version;
    private final boolean readOnly;
    private long revision;

    public OwnerDeathStore() {
        this(VERSION, Map.of());
    }

    private OwnerDeathStore(int version, Map<UUID, List<OwnerDeathLog.Entry>> owners) {
        this.version = version;
        this.owners = new HashMap<>();
        if (owners != null) {
            owners.forEach((owner, entries) -> {
                while (entries.size() > OwnerDeathLog.MAX_ENTRIES) entries = entries.subList(1, entries.size());
                this.owners.put(owner, List.copyOf(entries));
            });
        }
        this.readOnly = version > VERSION;
    }

    public static OwnerDeathStore get(MinecraftServer server) {
        return server.getDataStorage().computeIfAbsent(TYPE);
    }

    public void record(UUID owner, OwnerDeathLog.Entry entry) {
        if (owner == null || entry == null || readOnly) return;
        owners.put(owner, OwnerDeathLog.record(owners.get(owner), entry));
        revision++;
        setDirty();
    }

    /** Monotonic change counter for the recovery view stream; never persisted. */
    public long revision() {
        return revision;
    }

    public List<OwnerDeathLog.Entry> entries(UUID owner) {
        return List.copyOf(owners.getOrDefault(owner, List.of()));
    }

    public Optional<OwnerDeathLog.Entry> latest(UUID owner) {
        return OwnerDeathLog.latest(owners.get(owner));
    }

    public boolean forget(UUID owner, int newestIndex) {
        if (owner == null || readOnly) return false;
        List<OwnerDeathLog.Entry> current = owners.get(owner);
        List<OwnerDeathLog.Entry> next = OwnerDeathLog.forget(current, newestIndex);
        if (next.size() == (current == null ? 0 : current.size())) return false;
        if (next.isEmpty()) owners.remove(owner);
        else owners.put(owner, next);
        revision++;
        setDirty();
        return true;
    }
}
