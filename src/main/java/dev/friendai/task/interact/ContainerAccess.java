package dev.friendai.task.interact;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.knowledge.ContainerFreshness;
import dev.friendai.features.knowledge.ContainerWithdrawals;
import dev.friendai.features.knowledge.ResourceKnowledge;
import dev.friendai.features.knowledge.ResourceObservation;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.task.TaskContext;
import dev.friendai.world.block.BlockMatcher;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.chunk.LevelChunk;

/** Storage containers the companion may use: chests (double chests merged), barrels, shulker boxes. */
public final class ContainerAccess {
    private ContainerAccess() {}

    /** The storage container at pos, or empty for no container, furnaces and ender chests. */
    public static Optional<Container> at(ServerLevel level, BlockPos pos) {
        BlockEntity blockEntity = level.getBlockEntity(pos);
        if (!(blockEntity instanceof Container)) {
            return Optional.empty();
        }
        Container container = HopperBlockEntity.getContainerAt(level, pos);
        if (container == null || container instanceof AbstractFurnaceBlockEntity) {
            return Optional.empty();
        }
        return Optional.of(container);
    }

    /**
     * The live container carried by one entity: a chest boat or a chest minecart. Only a loaded entity of the
     * current level with an actual container counts; an absent, removed or non-container entity is empty.
     */
    public static Optional<Container> entityAt(ServerLevel level, java.util.UUID entityId) {
        if (level == null || entityId == null) return Optional.empty();
        net.minecraft.world.entity.Entity entity = level.getEntity(entityId);
        if (entity == null || entity.isRemoved()) {
            return Optional.empty();
        }
        if (entity instanceof net.minecraft.world.entity.vehicle.ContainerEntity container) {
            return Optional.of(container);
        }
        if (entity instanceof net.minecraft.world.entity.animal.equine.AbstractChestedHorse chested
                && chested.isAlive()
                && chested.hasChest()) {
            return Optional.of(new MountInventoryContainer(chested));
        }
        return Optional.empty();
    }

    /** A view of a chested llama, donkey or mule's saddlebag slots through the entity's own slot access. */
    private static final class MountInventoryContainer implements Container {
        private static final int SLOT_OFFSET = 500;
        private final net.minecraft.world.entity.animal.equine.AbstractChestedHorse horse;
        private final int size;

        private MountInventoryContainer(net.minecraft.world.entity.animal.equine.AbstractChestedHorse horse) {
            this.horse = horse;
            this.size = Math.max(horse.getInventoryColumns() * 3, horse.getInventorySize());
        }

        private net.minecraft.world.entity.SlotAccess access(int slot) {
            return slot >= 0 && slot < size ? horse.getSlot(SLOT_OFFSET + slot) : null;
        }

        @Override
        public int getContainerSize() {
            return horse.isAlive() && horse.hasChest() ? size : 0;
        }

        @Override
        public boolean isEmpty() {
            for (int i = 0; i < getContainerSize(); i++) {
                if (!getItem(i).isEmpty()) return false;
            }
            return true;
        }

        @Override
        public ItemStack getItem(int slot) {
            var access = access(slot);
            return access == null ? ItemStack.EMPTY : access.get();
        }

        @Override
        public ItemStack removeItem(int slot, int count) {
            var access = access(slot);
            if (access == null || count <= 0) return ItemStack.EMPTY;
            ItemStack stack = access.get();
            if (stack.isEmpty()) return ItemStack.EMPTY;
            ItemStack taken = stack.split(count);
            access.set(stack);
            setChanged();
            return taken;
        }

        @Override
        public ItemStack removeItemNoUpdate(int slot) {
            var access = access(slot);
            if (access == null) return ItemStack.EMPTY;
            ItemStack stack = access.get();
            access.set(ItemStack.EMPTY);
            return stack;
        }

        @Override
        public void setItem(int slot, ItemStack stack) {
            var access = access(slot);
            if (access != null) {
                access.set(stack.copy());
                setChanged();
            }
        }

        @Override
        public int getMaxStackSize() {
            return 64;
        }

        @Override
        public void setChanged() {}

        @Override
        public boolean stillValid(net.minecraft.world.entity.player.Player player) {
            return horse.isAlive();
        }

        public void startOpen(net.minecraft.world.entity.player.Player player) {}

        public void stopOpen(net.minecraft.world.entity.player.Player player) {}

        @Override
        public boolean canPlaceItem(int slot, ItemStack stack) {
            return access(slot) != null;
        }

        @Override
        public void clearContent() {
            for (int i = 0; i < size; i++) {
                var access = access(i);
                if (access != null) access.set(ItemStack.EMPTY);
            }
        }
    }

    /** The owner's own ender-chest inventory, only while the owner is online in the same level. */
    public static Optional<Container> enderChest(ServerLevel level, CompanionEntity companion) {
        var owner = companion.owner().orElse(null);
        if (owner == null || owner.level() != level) return Optional.empty();
        return Optional.of(owner.getEnderChestInventory());
    }

    /** The nearest position within radius whose block is a storage container. */
    public static Optional<BlockPos> nearest(ServerLevel level, BlockPos origin, int radius) {
        return nearest(level, origin, radius, container -> true);
    }

    /** Evidence-backed storage candidates; contents are never read during discovery. */
    public static List<BlockPos> known(TaskContext context, int radius) {
        CompanionEntity companion = context.companion();
        BlockMatcher matcher = BlockMatcher.parse("#minecraft:shulker_boxes").orElse(null);
        BlockMatcher containers = new BlockMatcher() {
            @Override
            public boolean test(net.minecraft.world.level.block.state.BlockState state) {
                return state.is(net.minecraft.world.level.block.Blocks.CHEST)
                        || state.is(net.minecraft.world.level.block.Blocks.TRAPPED_CHEST)
                        || state.is(net.minecraft.world.level.block.Blocks.BARREL)
                        || matcher != null && matcher.test(state);
            }

            @Override
            public String label() {
                return "storage containers";
            }
        };
        return context.resources().knownOrVisible(companion, containers, radius, 32);
    }

    public static Optional<BlockPos> nearest(TaskContext context, int radius) {
        List<BlockPos> found = known(context, radius);
        return found.isEmpty() ? Optional.empty() : Optional.of(found.get(0));
    }

    /** The nearest position within radius whose container passes the filter. */
    public static Optional<BlockPos> nearest(
            ServerLevel level, BlockPos origin, int radius, Predicate<Container> filter) {
        List<BlockPos> found = all(level, origin, radius, filter);
        return found.isEmpty() ? Optional.empty() : Optional.of(found.get(0));
    }

    /** Every storage container within radius, nearest first. */
    public static List<BlockPos> all(ServerLevel level, BlockPos origin, int radius) {
        return all(level, origin, radius, container -> true);
    }

    /** Every storage container within radius whose contents pass the filter, nearest first. */
    public static List<BlockPos> all(ServerLevel level, BlockPos origin, int radius, Predicate<Container> filter) {
        List<BlockPos> found = new ArrayList<>();
        int minChunkX = (origin.getX() - radius) >> 4;
        int maxChunkX = (origin.getX() + radius) >> 4;
        int minChunkZ = (origin.getZ() - radius) >> 4;
        int maxChunkZ = (origin.getZ() + radius) >> 4;
        for (int chunkX = minChunkX; chunkX <= maxChunkX; chunkX++) {
            for (int chunkZ = minChunkZ; chunkZ <= maxChunkZ; chunkZ++) {
                BlockPos sample = new BlockPos(chunkX << 4, origin.getY(), chunkZ << 4);
                if (!level.hasChunkAt(sample)) {
                    continue;
                }
                LevelChunk chunk = level.getChunkAt(sample);
                for (BlockPos pos : chunk.getBlockEntities().keySet()) {
                    if (origin.distSqr(pos) > (double) radius * radius) {
                        continue;
                    }
                    if (at(level, pos).filter(filter).isPresent()) {
                        found.add(pos.immutable());
                    }
                }
            }
        }
        found.sort(Comparator.<BlockPos>comparingDouble(origin::distSqr)
                .thenComparingInt(BlockPos::getX)
                .thenComparingInt(BlockPos::getY)
                .thenComparingInt(BlockPos::getZ));
        return found;
    }

    /** "minecraft:chest" for summaries. */
    public static String label(ServerLevel level, BlockPos pos) {
        return BuiltInRegistries.BLOCK
                .getKey(level.getBlockState(pos).getBlock())
                .toString();
    }

    /** The block id's path ("chest", "barrel"), for prose in summaries. */
    public static String shortLabel(ServerLevel level, BlockPos pos) {
        return BuiltInRegistries.BLOCK
                .getKey(level.getBlockState(pos).getBlock())
                .getPath();
    }

    /** Saves contents observed by an authorized interaction, never by candidate discovery. */
    public static void recordContents(TaskContext context, BlockPos pos, Container container) {
        ServerLevel level = context.level();
        CompanionEntity companion = context.companion();
        if (companion.ownerUuid() == null) return;
        Contents contents = contents(container);
        BlockPos canonical = canonicalChest(level, pos);
        long tick = level.getServer().overworld().getGameTime();
        ResourceKnowledge book = context.ownerKnowledge();
        // recordContainer replaces the earlier record itself and keeps it when nothing can make room.
        book.recordContainer(new ResourceKnowledge.ContainerObservation(
                location(level, canonical),
                contents.items(),
                tick,
                shortLabel(level, canonical),
                contents.used(),
                container.getContainerSize()));
    }

    /**
     * The live view: for {@link ContainerFreshness#LIVE_TICKS} after the companion opened a container it still sees
     * what happens inside, the owner's own changes included, without another trip. Re-reads every live record of this
     * level whose chunk is loaded and forgets one whose container is gone. The window is never renewed here: only
     * opening the container again starts a new one. Server thread only.
     *
     * @return the locations this call re-read; only those counts are verified for the query that asked
     */
    public static Set<ResourceObservation.Location> refreshLive(
            ServerLevel level, CompanionEntity companion, ResourceKnowledge book) {
        Set<ResourceObservation.Location> refreshed = new LinkedHashSet<>();
        long now = level.getServer().overworld().getGameTime();
        String dimension = level.dimension().identifier().toString();
        for (ResourceKnowledge.ContainerObservation observation : book.containerObservations()) {
            if (!dimension.equals(observation.location().dimension())
                    || !ContainerFreshness.live(observation.observedTick(), now)) continue;
            Pos at = observation.location().pos();
            BlockPos pos = new BlockPos(at.x(), at.y(), at.z());
            if (!level.hasChunkAt(pos)) continue;
            if (!companion.hands().mayReadStorage(pos)) {
                book.invalidateContainer(observation.location());
                continue;
            }
            Optional<Container> container = at(level, pos);
            if (container.isEmpty()) {
                book.invalidateContainer(observation.location());
                continue;
            }
            Contents contents = contents(container.get());
            book.refreshContainer(observation.location(), contents.items(), contents.used());
            refreshed.add(observation.location());
        }
        return refreshed;
    }

    /** True when the container at a canonical position was opened within the live window. */
    public static boolean seenLive(ResourceKnowledge book, ServerLevel level, BlockPos canonical) {
        long now = level.getServer().overworld().getGameTime();
        ResourceObservation.Location location = location(level, canonical);
        for (ResourceKnowledge.ContainerObservation observation : book.containerObservations()) {
            if (observation.location().equals(location)) {
                return ContainerFreshness.live(observation.observedTick(), now);
            }
        }
        return false;
    }

    /**
     * The nearest remembered container within radius whose record holds an item the predicate accepts, live records
     * first: the companion goes to the chest it saw the item in, not to whichever chest is closest.
     */
    public static Optional<BlockPos> recordedWith(TaskContext context, Predicate<String> itemId, int radius) {
        ServerLevel level = context.level();
        if (context.companion().ownerUuid() == null) return Optional.empty();
        ResourceKnowledge book = context.ownerKnowledge();
        refreshLive(level, context.companion(), book);
        long now = level.getServer().overworld().getGameTime();
        String dimension = level.dimension().identifier().toString();
        BlockPos origin = context.companion().blockPosition();
        BlockPos best = null;
        boolean bestLive = false;
        double bestDistance = Double.MAX_VALUE;
        for (ResourceKnowledge.ContainerObservation observation : book.containerObservations()) {
            if (!dimension.equals(observation.location().dimension())
                    || !ContainerFreshness.remembered(observation.observedTick(), now)
                    || observation.items().keySet().stream().noneMatch(itemId)) continue;
            Pos at = observation.location().pos();
            BlockPos pos = new BlockPos(at.x(), at.y(), at.z());
            double distance = origin.distSqr(pos);
            if (distance > (double) radius * radius) continue;
            boolean live = ContainerFreshness.live(observation.observedTick(), now);
            if (best == null || live && !bestLive || live == bestLive && distance < bestDistance) {
                best = pos;
                bestLive = live;
                bestDistance = distance;
            }
        }
        return Optional.ofNullable(best);
    }

    /**
     * A bounded withdrawal order. The first list is what recorded evidence says holds the item, ranked live-first,
     * nearer-first and more-stock-first; the second is containers the companion can currently see with no record of
     * the item, as a last resort. A recorded container whose stock is stale stays in the first list only while the
     * record still names the item; the caller revalidates every candidate by opening it.
     */
    public record WithdrawalTargets(List<BlockPos> recorded, List<BlockPos> visible) {
        public WithdrawalTargets {
            recorded = List.copyOf(recorded);
            visible = List.copyOf(visible);
        }

        public boolean isEmpty() {
            return recorded.isEmpty() && visible.isEmpty();
        }
    }

    /** Ranked withdrawal candidates for the items the predicate accepts, live records first. */
    public static WithdrawalTargets withdrawals(TaskContext context, Predicate<String> item, int radius) {
        CompanionEntity companion = context.companion();
        if (companion.ownerUuid() == null || item == null) {
            return new WithdrawalTargets(List.of(), List.of());
        }
        ServerLevel level = context.level();
        ResourceKnowledge book = context.ownerKnowledge();
        refreshLive(level, companion, book);
        long now = level.getServer().overworld().getGameTime();
        String dimension = level.dimension().identifier().toString();
        BlockPos origin = companion.blockPosition();
        List<BlockPos> recorded = new ArrayList<>();
        Set<BlockPos> seen = new LinkedHashSet<>();
        for (ContainerWithdrawals.Candidate candidate : ContainerWithdrawals.rank(
                book.containerObservations(),
                item,
                dimension,
                origin.getX(),
                origin.getY(),
                origin.getZ(),
                now,
                radius)) {
            Pos at = candidate.location().pos();
            BlockPos pos = new BlockPos(at.x(), at.y(), at.z());
            if (seen.add(pos)) recorded.add(pos);
        }
        List<BlockPos> visible = new ArrayList<>();
        for (BlockPos raw : known(context, radius)) {
            if (recorded.size() + visible.size() >= ContainerWithdrawals.MAX_CANDIDATES) break;
            BlockPos pos = canonicalChest(level, raw);
            if (seen.add(pos)) visible.add(pos);
        }
        return new WithdrawalTargets(recorded, visible);
    }

    private record Contents(Map<String, Integer> items, int used) {}

    private static Contents contents(Container container) {
        Map<String, Integer> items = new LinkedHashMap<>();
        int used = 0;
        for (int slot = 0; slot < container.getContainerSize(); slot++) {
            ItemStack stack = container.getItem(slot);
            if (!stack.isEmpty()) {
                used++;
                items.merge(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), stack.getCount(), Integer::sum);
            }
        }
        return new Contents(items, used);
    }

    private static ResourceObservation.Location location(ServerLevel level, BlockPos canonical) {
        return new ResourceObservation.Location(
                level.dimension().identifier().toString(),
                new Pos(canonical.getX(), canonical.getY(), canonical.getZ()));
    }

    /**
     * The half of a double chest with the lower x, then the lower z; a single chest keeps its own position.
     */
    public static BlockPos canonicalChest(ServerLevel level, BlockPos position) {
        BlockState origin = level.getBlockState(position);
        if (!(origin.getBlock() instanceof ChestBlock) || origin.getValue(ChestBlock.TYPE) == ChestType.SINGLE)
            return position;
        BlockPos connected = ChestBlock.getConnectedBlockPos(position, origin);
        if (connected.equals(position)) return position;
        return canonicalChest(position, candidate -> {
            if (!candidate.equals(connected)) return false;
            BlockState other = level.getBlockState(candidate);
            return other.getBlock() instanceof ChestBlock && other.getValue(ChestBlock.TYPE) != ChestType.SINGLE;
        });
    }

    public static BlockPos canonicalChest(BlockPos position, Predicate<BlockPos> otherHalfAt) {
        for (BlockPos candidate : List.of(position.west(), position.east(), position.north(), position.south())) {
            if (otherHalfAt.test(candidate)) {
                return lower(position, candidate);
            }
        }
        return position;
    }

    private static BlockPos lower(BlockPos left, BlockPos right) {
        if (left.getX() != right.getX()) {
            return left.getX() < right.getX() ? left : right;
        }
        if (left.getZ() != right.getZ()) {
            return left.getZ() < right.getZ() ? left : right;
        }
        return left;
    }

    /** Inserts as much of the stack as fits, with vanilla rules; returns the leftover. */
    public static ItemStack insert(Container to, ItemStack stack) {
        return HopperBlockEntity.addItem(null, to, stack, null);
    }
}
