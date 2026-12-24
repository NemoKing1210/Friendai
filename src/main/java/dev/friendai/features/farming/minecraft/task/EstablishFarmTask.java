package dev.friendai.features.farming.minecraft.task;

import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Creates a new food plot from unprepared ground: obtains the requested crop's seeds and a hoe when they are missing,
 * finds a viable irrigated plot near the named centre and runs the ordinary tilling, planting and verification pass.
 * The owner's requested crop is retained; a real blocker from acquisition or the farm pass is returned unchanged
 * instead of an empty-pass retry. Tending an existing farm remains the ordinary {@link FarmTask}.
 */
public final class EstablishFarmTask implements Task {
    /** Composition seam supplied by the world tool layer; this farming task never depends on acquisition internals. */
    @FunctionalInterface
    public interface ObtainFactory {
        Task create(String item, int count);

        static ObtainFactory unavailable() {
            return (item, count) -> new Task() {
                @Override
                public String type() {
                    return "unavailable";
                }

                @Override
                public void start(TaskContext context) {}

                @Override
                public TaskStatus tick(TaskContext context) {
                    return TaskStatus.FAILED;
                }

                @Override
                public void stop(TaskContext context) {}

                @Override
                public String describe() {
                    return "seeds and tools are unavailable";
                }

                @Override
                public String resultSummary() {
                    return "no acquisition factory is configured for establishing a farm";
                }
            };
        }
    }

    private static final int SEED_STOCK = 4;

    private enum Phase {
        SEEDS,
        HOE,
        PLANT
    }

    private final BlockPos center;
    private final int radius;
    private final Item seed;
    private final boolean allowSearch;
    private final ObtainFactory obtainFactory;

    private Phase phase = Phase.SEEDS;
    private Task current;
    private boolean started;
    private String summary = "";

    public EstablishFarmTask(BlockPos center, int radius, Item seed, boolean allowSearch, ObtainFactory obtainFactory) {
        if (center == null || seed == null) throw new IllegalArgumentException("a farm needs a centre and a crop seed");
        this.center = center;
        this.radius = Math.clamp(radius, 1, 16);
        this.seed = seed;
        this.allowSearch = allowSearch;
        this.obtainFactory = obtainFactory == null ? ObtainFactory.unavailable() : obtainFactory;
    }

    @Override
    public String type() {
        return "establish_farm";
    }

    private static String seedId(Item item) {
        return BuiltInRegistries.ITEM.getKey(item).toString();
    }

    private static boolean hasHoe(TaskContext context) {
        var companion = context.companion();
        if (companion.getMainHandItem().is(net.minecraft.tags.ItemTags.HOES)) return true;
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            if (companion.inventory().getItem(slot).is(net.minecraft.tags.ItemTags.HOES)) return true;
        }
        return false;
    }

    private static boolean carriesSeeds(TaskContext context, Item seed) {
        return context.companion().inventory().countItem(seed) >= 1;
    }

    @Override
    public void start(TaskContext context) {
        started = false;
        current = null;
        phase = carriesSeeds(context, seed) ? Phase.HOE : Phase.SEEDS;
        if (phase == Phase.HOE && hasHoe(context)) phase = Phase.PLANT;
    }

    @Override
    public TaskStatus tick(TaskContext context) {
        if (!started) {
            started = true;
            ensureCurrent(context);
        }
        while (true) {
            if (current == null) {
                advance(context);
                ensureCurrent(context);
            }
            if (current == null) return TaskStatus.FAILED;
            TaskStatus status = current.tick(context);
            if (status == TaskStatus.RUNNING) return status;
            summary = current.resultSummary();
            current = null;
            if (status == TaskStatus.FAILED) return TaskStatus.FAILED;
            if (phase == Phase.PLANT) {
                if (!cropEstablished(context)) {
                    summary = "no " + seedId(seed) + " crop was established in the worked plot";
                    return TaskStatus.FAILED;
                }
                return TaskStatus.SUCCESS;
            }
            advance(context);
        }
    }

    /** Verifies the requested crop actually stands in the worked plot, not merely an unrelated harvest or tilling. */
    private boolean cropEstablished(TaskContext context) {
        var level = context.level();
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                for (int dy = -2; dy <= 3; dy++) {
                    BlockPos pos = center.offset(dx, dy, dz);
                    if (!level.hasChunkAt(pos)) continue;
                    BlockState state = level.getBlockState(pos);
                    if (dev.friendai.features.farming.minecraft.Crops.seedFor(state)
                            .filter(seed::equals)
                            .isPresent()) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private void advance(TaskContext context) {
        if (phase == Phase.SEEDS) {
            phase = hasHoe(context) ? Phase.PLANT : Phase.HOE;
        } else if (phase == Phase.HOE) {
            phase = Phase.PLANT;
        }
    }

    private void ensureCurrent(TaskContext context) {
        if (current != null) return;
        if (phase == Phase.SEEDS) {
            current = obtainFactory.create(seedId(seed), SEED_STOCK);
        } else if (phase == Phase.HOE) {
            current = obtainFactory.create("minecraft:wooden_hoe", 1);
        } else {
            FarmTask farm = new FarmTask(center, radius, seed, true);
            if (allowSearch) farm.movingToNearestWork();
            current = farm;
        }
        current.start(context);
    }

    @Override
    public void stop(TaskContext context) {
        if (current != null) {
            current.stop(context);
            current = null;
        }
    }

    @Override
    public String describe() {
        return "establishing a " + seedId(seed) + " plot within " + radius + " blocks of " + center.getX() + " "
                + center.getY() + " " + center.getZ();
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
