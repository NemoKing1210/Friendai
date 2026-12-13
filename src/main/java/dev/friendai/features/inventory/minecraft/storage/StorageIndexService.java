package dev.friendai.features.inventory.minecraft.storage;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.knowledge.ResourceKnowledge;
import dev.friendai.features.knowledge.ResourceObservation;
import dev.friendai.features.storage.ContainerRecord;
import dev.friendai.features.storage.StorageIndex;
import dev.friendai.features.storage.StorageKey;
import dev.friendai.features.storage.StorageLimits;
import dev.friendai.features.storage.StorageTargets;
import dev.friendai.features.storage.StoredCandidate;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.task.interact.ContainerAccess;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;

/**
 * Builds the query view over the container observations the knowledge store already records after every
 * authorized interaction. It never scans the world and never writes a second record.
 */
public final class StorageIndexService implements StorageAccess {
    private final Function<UUID, ResourceKnowledge> books;
    private final Supplier<StorageLimits> limits;

    public StorageIndexService(Function<UUID, ResourceKnowledge> books, Supplier<StorageLimits> limits) {
        this.books = Objects.requireNonNull(books, "books");
        this.limits = Objects.requireNonNull(limits, "limits");
    }

    @Override
    public void forget(CompanionEntity companion, ServerLevel level, BlockPos position) {
        UUID owner = companion.ownerUuid();
        if (owner == null || position == null) {
            return;
        }
        BlockPos canonical = ContainerAccess.canonicalChest(level, position);
        books.apply(owner)
                .invalidateContainer(new ResourceObservation.Location(
                        level.dimension().identifier().toString(),
                        new Pos(canonical.getX(), canonical.getY(), canonical.getZ())));
    }

    @Override
    public List<ContainerRecord> records(CompanionEntity companion) {
        return List.copyOf(query(companion).index().records());
    }

    @Override
    public List<StoredCandidate> find(CompanionEntity companion, Set<String> itemIds, int minCount, long nowTick) {
        Query query = query(companion);
        BlockPos position = companion.blockPosition();
        return StorageTargets.ordered(
                query.index().find(itemIds, minCount, nowTick, query.verified()),
                dimension(companion.level()),
                position.getX(),
                position.getY(),
                position.getZ());
    }

    @Override
    public Optional<BlockPos> takeTarget(CompanionEntity companion, Set<String> itemIds, int minCount) {
        BlockPos position = companion.blockPosition();
        return StorageTargets.take(
                        query(companion).index(),
                        dimension(companion.level()),
                        position.getX(),
                        position.getY(),
                        position.getZ(),
                        itemIds,
                        minCount,
                        nowTick(companion),
                        limits.get())
                .map(record -> new BlockPos(
                        record.key().x(), record.key().y(), record.key().z()));
    }

    @Override
    public List<BlockPos> storeTargets(CompanionEntity companion, int radius, Set<String> itemIds) {
        BlockPos position = companion.blockPosition();
        return StorageTargets.storeOrder(
                        query(companion).index(),
                        dimension(companion.level()),
                        position.getX(),
                        position.getY(),
                        position.getZ(),
                        itemIds,
                        nowTick(companion),
                        limits.get(),
                        radius)
                .stream()
                .map(record -> new BlockPos(
                        record.key().x(), record.key().y(), record.key().z()))
                .toList();
    }

    @Override
    public Set<String> itemIds(String idOrTag) {
        return ids(idOrTag);
    }

    @Override
    public long nowTick(CompanionEntity companion) {
        return companion.level().getGameTime();
    }

    /**
     * The owner's query view, built from the knowledge store's container observations, together with the records
     * this call actually re-read. Only those counts are verified now; the rest are remembered.
     */
    private Query query(CompanionEntity companion) {
        StorageIndex index = new StorageIndex(limits.get());
        Set<StorageKey> verified = new LinkedHashSet<>();
        UUID owner = companion.ownerUuid();
        if (owner == null) {
            return new Query(index, Set.of());
        }
        ResourceKnowledge book = books.apply(owner);
        // A container opened a few minutes ago is still in view: answer with what it holds now.
        if (companion.level() instanceof ServerLevel level) {
            for (ResourceObservation.Location location : ContainerAccess.refreshLive(level, companion, book)) {
                Pos at = location.pos();
                verified.add(new StorageKey(location.dimension(), at.x(), at.y(), at.z()));
            }
        }
        for (ResourceKnowledge.ContainerObservation observation : book.containerObservations()) {
            index.observe(toRecord(observation));
        }
        return new Query(index, Set.copyOf(verified));
    }

    private record Query(StorageIndex index, Set<StorageKey> verified) {}

    /**
     * Maps one knowledge observation to the query record. A row without a slot count keeps total 0, which the query
     * policy reads as unknown capacity: it may be tried, but it never advertises room it was not seen to have.
     */
    static ContainerRecord toRecord(ResourceKnowledge.ContainerObservation observation) {
        int total = observation.slotsTotal();
        int used = total > 0 ? Math.min(observation.slotsUsed(), total) : observation.slotsUsed();
        return new ContainerRecord(
                new StorageKey(
                        observation.location().dimension(),
                        observation.location().pos().x(),
                        observation.location().pos().y(),
                        observation.location().pos().z()),
                observation.kind().isBlank() ? "container" : observation.kind(),
                observation.observedTick(),
                used,
                total,
                observation.items());
    }

    static Set<String> ids(String idOrTag) {
        if (idOrTag == null || idOrTag.isBlank()) {
            return Set.of();
        }
        String text = idOrTag.strip();
        boolean tag = text.startsWith("#");
        Identifier id = Identifier.tryParse(tag ? text.substring(1) : text);
        if (id == null) {
            return Set.of();
        }
        if (!tag) {
            return BuiltInRegistries.ITEM.containsKey(id) ? Set.of(id.toString()) : Set.of();
        }
        TagKey<Item> key = TagKey.create(Registries.ITEM, id);
        Set<String> found = new LinkedHashSet<>();
        for (var holder : BuiltInRegistries.ITEM.getTagOrEmpty(key)) {
            Item item = holder.value();
            found.add(BuiltInRegistries.ITEM.getKey(item).toString());
        }
        return Set.copyOf(found);
    }

    private static String dimension(net.minecraft.world.level.Level level) {
        return level.dimension().identifier().toString();
    }
}
