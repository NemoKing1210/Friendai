package dev.friendai.features.navigation.minecraft.task;

import dev.friendai.features.navigation.WaterRoute;
import dev.friendai.features.navigation.minecraft.nav.ResourceJourney;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.movement.MoveHelper;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

public final class GoToTask implements Task {
    private final Vec3 target;
    private final boolean sneaking;
    /** The dimension the walk was planned in, or null for a walk that was never bound to one. */
    private final String dimension;

    /** The checkpoint of a water leg that was already in progress when this task was saved. */
    private String restoredBoatData;

    private static final double JOURNEY_DISTANCE = 64.0;
    private static final double BOAT_ARRIVE_DISTANCE = 1.5;
    private static final int LAUNCH_RADIUS = 4;
    private static final int LANDING_RADIUS = 16;
    private static final int MIN_WATER_RUN = 2;
    private static final int MAX_SEARCHES = 12;

    private static final ItemMatcher BOAT_ITEM = new ItemMatcher() {
        @Override
        public boolean test(ItemStack stack) {
            if (stack.isEmpty()) return false;
            String path = BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath();
            return path.endsWith("_boat") || path.endsWith("_raft");
        }

        @Override
        public String label() {
            return "boat";
        }
    };

    private final MoveHelper mover = new MoveHelper(1.0, 1.5);
    private ResourceJourney journey;
    private final SneakScope sneak;
    private String summary = "";
    private boolean wrongDimension;
    private boolean preflightFailed;
    private RideVehicleTask boat;
    private boolean boatTried;

    public GoToTask(Vec3 target) {
        this(target, false);
    }

    /** @param sneak whether to crouch for the walk, which is slower but quieter */
    public GoToTask(Vec3 target, boolean sneak) {
        this(target, sneak, null);
    }

    /**
     * @param sneak whether to crouch for the walk, which is slower but quieter
     * @param dimension the dimension the destination belongs to; a walk restored in another world is refused
     *     before it moves, and null leaves the walk unbound
     */
    public GoToTask(Vec3 target, boolean sneak, String dimension) {
        this(target, sneak, dimension, null);
    }

    GoToTask(Vec3 target, boolean sneak, String dimension, String restoredBoatData) {
        this.target = target;
        this.sneaking = sneak;
        this.dimension = dimension;
        this.restoredBoatData = restoredBoatData;
        this.sneak = new SneakScope(sneak);
    }

    /** The dimension this walk belongs to, or null when the caller did not bind one. */
    public String dimension() {
        return dimension;
    }

    /**
     * A restored walk: the destination, whether it was meant to be a quiet one, the world it belongs to and the
     * checkpoint of an automatic water leg that was already in progress.
     */
    public record Checkpoint(double x, double y, double z, boolean sneaking, String dimension, String boatData) {
        public Checkpoint(double x, double y, double z, boolean sneaking, String dimension) {
            this(x, y, z, sneaking, dimension, null);
        }

        /**
         * Reads the payload. Three numbers are a walk saved before the quiet flag existed, which was an ordinary
         * walk; four numbers leave the walk unbound; a fifth part is the dimension. A dimension that is not an
         * identifier, and anything else this cannot read, is not restored rather than guessed. A suffix after
         * {@code |boat:} carries the in-progress water leg checkpoint.
         */
        public static Optional<Checkpoint> decode(String data) {
            if (data == null) return Optional.empty();
            String walkPart = data;
            String boatData = null;
            int marker = data.indexOf("|boat:");
            if (marker >= 0) {
                walkPart = data.substring(0, marker);
                boatData = data.substring(marker + 6);
                if (boatData.isBlank()) return Optional.empty();
            }
            String[] parts = walkPart.split(",");
            if (parts.length < 3 || parts.length > 5) {
                return Optional.empty();
            }
            try {
                double x = Double.parseDouble(parts[0].strip());
                double y = Double.parseDouble(parts[1].strip());
                double z = Double.parseDouble(parts[2].strip());
                boolean sneaking = parts.length >= 4 && "1".equals(parts[3].strip());
                String dimension = null;
                if (parts.length == 5) {
                    Identifier parsed = Identifier.tryParse(parts[4].strip());
                    if (parsed == null) {
                        return Optional.empty();
                    }
                    dimension = parsed.toString();
                }
                return Optional.of(new Checkpoint(x, y, z, sneaking, dimension, boatData));
            } catch (NumberFormatException invalid) {
                return Optional.empty();
            }
        }
    }

    private String coords() {
        return (int) Math.floor(target.x) + " " + (int) Math.floor(target.y) + " " + (int) Math.floor(target.z);
    }

    @Override
    public String type() {
        return "go_to";
    }

    @Override
    public void start(TaskContext c) {
        if (dimension != null
                && !dimension.equals(c.level().dimension().identifier().toString())) {
            // The destination describes another world: opening a route here would walk it to meaningless numbers.
            wrongDimension = true;
            summary = "can't walk to " + coords() + ": it is in " + dimension + ", not in "
                    + c.level().dimension().identifier();
            return;
        }
        sneak.enter(c);
        if (restoredBoatData != null) {
            String savedBoat = restoredBoatData;
            restoredBoatData = null;
            RideVehicleTask restored = RideVehicleTask.restore(savedBoat, true).orElse(null);
            if (restored != null) {
                boatTried = true;
                boat = restored;
                boat.start(c);
                return;
            }
        }
        if (planInitialWaterLeg(c)) {
            return;
        }
        beginWalk(c);
    }

    /** Chooses the automatic carried-boat leg up front when the straight course crosses a wide water barrier. */
    private boolean planInitialWaterLeg(TaskContext c) {
        if (!carriesBoat(c)) return false;
        int surfaceY = c.companion().blockPosition().getY();
        WaterRoute.Surface surface = surface(c.level(), surfaceY);
        if (!crossesWater(c, surface)) return false;
        RideVehicleTask leg = planBoatLeg(c, surface, surfaceY);
        if (leg == null) {
            preflightFailed = true;
            summary = "can't reach " + coords() + ": there is no safe landing across the water";
            return true;
        }
        journey = null;
        mover.stop(c);
        boatTried = true;
        boat = leg;
        boat.start(c);
        return true;
    }

    /** After ordinary walking gets stuck, tries the same carried-boat water leg once. */
    private boolean tryBoatFallback(TaskContext c) {
        if (boatTried || !carriesBoat(c)) return false;
        boatTried = true;
        int surfaceY = c.companion().blockPosition().getY();
        WaterRoute.Surface surface = surface(c.level(), surfaceY);
        if (!crossesWater(c, surface)) return false;
        RideVehicleTask leg = planBoatLeg(c, surface, surfaceY);
        if (leg == null) return false;
        if (journey != null) {
            journey.stop(c);
            journey = null;
        }
        mover.stop(c);
        boat = leg;
        boat.start(c);
        return true;
    }

    private boolean crossesWater(TaskContext c, WaterRoute.Surface surface) {
        Vec3 start = c.companion().position();
        double dx = target.x - start.x;
        double dz = target.z - start.z;
        double horizontal = Math.hypot(dx, dz);
        if (horizontal < 4.0) return false;
        int targetX = (int) Math.floor(target.x);
        int targetZ = (int) Math.floor(target.z);
        if (surface.water(targetX, targetZ)) return false;
        int steps = Math.min(256, (int) Math.ceil(horizontal / 0.5));
        int run = 0;
        int longest = 0;
        for (int i = 1; i < steps; i++) {
            int x = (int) Math.floor(start.x + dx * i / steps);
            int z = (int) Math.floor(start.z + dz * i / steps);
            if (surface.water(x, z)) {
                run++;
                longest = Math.max(longest, run);
            } else {
                run = 0;
            }
        }
        return longest >= MIN_WATER_RUN;
    }

    private RideVehicleTask planBoatLeg(TaskContext c, WaterRoute.Surface surface, int surfaceY) {
        BlockPos origin = c.companion().blockPosition();
        List<WaterRoute.Cell> launches = new ArrayList<>();
        for (int dx = -LAUNCH_RADIUS; dx <= LAUNCH_RADIUS; dx++) {
            for (int dz = -LAUNCH_RADIUS; dz <= LAUNCH_RADIUS; dz++) {
                if (dx * dx + dz * dz > LAUNCH_RADIUS * LAUNCH_RADIUS) continue;
                int x = origin.getX() + dx;
                int z = origin.getZ() + dz;
                if (surface.water(x, z) && besideLand(surface, x, z)) {
                    launches.add(new WaterRoute.Cell(x, z));
                }
            }
        }
        if (launches.isEmpty()) return null;
        launches.sort(
                Comparator.comparingDouble(cell -> horizontalSqr(cell.x(), cell.z(), origin.getX(), origin.getZ())));

        int tx = (int) Math.floor(target.x);
        int tz = (int) Math.floor(target.z);
        List<WaterRoute.Cell> landings = new ArrayList<>();
        for (int dx = -LANDING_RADIUS; dx <= LANDING_RADIUS; dx++) {
            for (int dz = -LANDING_RADIUS; dz <= LANDING_RADIUS; dz++) {
                if (dx * dx + dz * dz > LANDING_RADIUS * LANDING_RADIUS) continue;
                int x = tx + dx;
                int z = tz + dz;
                if (surface.water(x, z) && besideLand(surface, x, z)) {
                    landings.add(new WaterRoute.Cell(x, z));
                }
            }
        }
        if (landings.isEmpty()) return null;
        landings.sort(Comparator.comparingDouble(cell -> horizontalSqr(cell.x(), cell.z(), tx, tz)));

        int searches = 0;
        for (WaterRoute.Cell launch : launches) {
            double launchToTarget = horizontalSqr(launch.x(), launch.z(), tx, tz);
            double launchAnchor = anchorDistanceSq(surface, launch, tx, tz);
            for (WaterRoute.Cell landing : landings) {
                if (searches++ >= MAX_SEARCHES) return null;
                if (launch.equals(landing)) continue;
                // The landing must lie on the far side of the water, closer to the destination than the launch;
                // a bank water cell beside the starting shore is never accepted as a landing just because it is
                // within the scan radius of a destination further inland.
                if (horizontalSqr(landing.x(), landing.z(), tx, tz) >= launchToTarget - 1.0) continue;
                if (horizontalSqr(launch.x(), launch.z(), landing.x(), landing.z()) < 9.0) continue;
                if (Math.sqrt(anchorDistanceSq(surface, landing, tx, tz)) >= Math.sqrt(launchAnchor) - 2.0) {
                    continue;
                }
                WaterRoute.Result result = WaterRoute.search(surface, launch, landing, 1_200);
                if (result instanceof WaterRoute.Found found && found.path().size() >= 2) {

                    WaterRoute.Cell dock = found.dock();
                    Vec3 legDestination = new Vec3(dock.x() + 0.5, surfaceY, dock.z() + 0.5);
                    return new RideVehicleTask(
                            legDestination, RideVehicleTask.Kind.BOAT, RideVehicleTask.Role.HELM, true, null, true);
                }
            }
        }
        return null;
    }

    private static boolean besideLand(WaterRoute.Surface surface, int x, int z) {
        return surface.land(x + 1, z) || surface.land(x - 1, z) || surface.land(x, z + 1) || surface.land(x, z - 1);
    }

    /** Distance from the nearest solid bank beside a water cell to the destination. */
    private static double anchorDistanceSq(WaterRoute.Surface surface, WaterRoute.Cell cell, int tx, int tz) {
        double best = Double.POSITIVE_INFINITY;
        int[][] around = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (int[] step : around) {
            int x = cell.x() + step[0];
            int z = cell.z() + step[1];
            if (surface.land(x, z)) {
                best = Math.min(best, horizontalSqr(x, z, tx, tz));
            }
        }
        return best;
    }

    private static double horizontalSqr(int ax, int az, int bx, int bz) {
        double dx = ax - bx;
        double dz = az - bz;
        return dx * dx + dz * dz;
    }

    private static WaterRoute.Surface surface(ServerLevel level, int surfaceY) {
        return new WaterRoute.Surface() {
            @Override
            public boolean water(int x, int z) {
                return level.getFluidState(new BlockPos(x, surfaceY, z)).is(FluidTags.WATER)
                        || level.getFluidState(new BlockPos(x, surfaceY - 1, z)).is(FluidTags.WATER);
            }

            @Override
            public boolean land(int x, int z) {
                BlockPos bank = new BlockPos(x, surfaceY - 1, z);
                BlockState state = level.getBlockState(bank);
                return state.isSolid() && !level.getFluidState(bank).is(FluidTags.WATER);
            }
        };
    }

    private static boolean carriesBoat(TaskContext c) {
        return InventoryOps.count(c.companion().inventory(), BOAT_ITEM) > 0;
    }

    private void beginWalk(TaskContext c) {
        mover.reset(c);
        journey = null;
        if (c.companion().position().distanceTo(target) <= JOURNEY_DISTANCE) {
            return;
        }
        var settings = c.resourceSearchSettings();
        journey = new ResourceJourney(
                c,
                c.level().dimension().identifier().toString(),
                new Pos((int) Math.floor(target.x), (int) Math.floor(target.y), (int) Math.floor(target.z)),
                null,
                c.ownerKnowledge().trails(),
                settings.allowExpeditions() && settings.chunkLoadingEnabled());
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (wrongDimension || preflightFailed) {
            return TaskStatus.FAILED;
        }
        if (boat != null) {
            TaskStatus status = boat.tick(c);
            if (status == TaskStatus.RUNNING) return TaskStatus.RUNNING;
            if (status == TaskStatus.SUCCESS) {
                boat = null;
                if (c.companion().position().distanceTo(target) <= BOAT_ARRIVE_DISTANCE) {
                    summary = "reached " + coords();
                    return TaskStatus.SUCCESS;
                }
                beginWalk(c);
                return TaskStatus.RUNNING;
            }
            String reason = boat.resultSummary();
            boat.stop(c);
            boat = null;
            summary = "can't reach " + coords() + (reason == null || reason.isBlank() ? "" : ": " + reason);
            return TaskStatus.FAILED;
        }
        if (journey != null) {
            return switch (journey.tick(c)) {
                case ARRIVED -> {
                    journey.stop(c);
                    journey = null;
                    if (atDestination(c)) {
                        summary = "reached " + coords();
                        yield TaskStatus.SUCCESS;
                    }
                    // The long leg can stop a floor away at the same X/Z; the ordinary final check must prove the
                    // intended floor before arrival is reported, or fail honestly if it cannot be reached.
                    mover.reset(c);
                    yield TaskStatus.RUNNING;
                }
                case BLOCKED, CANCELLED -> {
                    if (tryBoatFallback(c)) yield TaskStatus.RUNNING;
                    summary = "can't reach " + coords() + " across the loaded edge";
                    yield TaskStatus.FAILED;
                }
                case WAITING_FOR_CHUNK, WORKING -> TaskStatus.RUNNING;
            };
        }
        switch (mover.tick(c, target)) {
            case ARRIVED -> {
                summary = "reached " + coords();
                return TaskStatus.SUCCESS;
            }
            case STUCK -> {
                if (tryBoatFallback(c)) return TaskStatus.RUNNING;
                summary = "can't reach " + coords();
                return TaskStatus.FAILED;
            }
            default -> {
                return TaskStatus.RUNNING;
            }
        }
    }

    /** The ordinary final arrival check: horizontal tolerance like MoveHelper and within one block vertically. */
    private boolean atDestination(TaskContext c) {
        Vec3 position = c.companion().position();
        double horizontal = Math.hypot(position.x - target.x, position.z - target.z);
        return horizontal <= 1.5 && Math.abs(position.y - target.y) <= 1.0;
    }

    @Override
    public void stop(TaskContext c) {
        if (boat != null) {
            boat.stop(c);
            boat = null;
        }
        if (journey != null) journey.stop(c);
        mover.stop(c);
        c.companion().getNavigation().stop();
        sneak.exit(c);
    }

    @Override
    public void onTerminal(TaskContext c) {
        if (boat != null) {
            boat.stop(c);
            boat = null;
        }
        if (journey != null) journey.stop(c);
        mover.stop(c);
        sneak.exit(c);
    }

    @Override
    public String describe() {
        return "walking to " + coords();
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    @Override
    public String saveData() {
        String walk = String.format(Locale.ROOT, "%f,%f,%f,%d", target.x, target.y, target.z, sneaking ? 1 : 0);
        if (dimension != null) walk += "," + dimension;
        String boatData = boat == null ? restoredBoatData : boat.saveData();
        if (boatData != null && !boatData.isBlank()) walk += "|boat:" + boatData;
        return walk;
    }
}
