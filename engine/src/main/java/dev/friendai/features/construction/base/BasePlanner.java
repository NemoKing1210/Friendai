package dev.friendai.features.construction.base;

import dev.friendai.foundation.spatial.Pos;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Bounded, deterministic layout pass for one survival base. It chooses non-overlapping footprints inside the agreed
 * territory, prefers a farm near water, places a mine entrance at the edge and reserves connected road corridors.
 * Terrain, protection and existing claims are supplied by the caller, so the same policy is testable without a world.
 */
public final class BasePlanner {
    public interface Terrain {
        boolean loaded(Pos pos);

        int surfaceY(int x, int z);

        boolean water(Pos pos);

        boolean protectedAt(Pos pos);

        boolean occupied(Pos pos);
    }

    public record Request(
            String name,
            String dimension,
            Pos anchor,
            int radius,
            int below,
            int above,
            String wood,
            String roof,
            String trim,
            boolean includeFarm,
            boolean includeMine,
            boolean includeRoads,
            List<BasePlan.Facility> existing) {
        public Request {
            name = name == null ? "" : name.strip();
            dimension = dimension == null ? "" : dimension.strip();
            anchor = anchor == null ? new Pos(0, 0, 0) : anchor;
            radius = Math.clamp(radius, 1, 64);
            below = Math.max(0, below);
            above = Math.max(0, above);
            existing = existing == null ? List.of() : List.copyOf(existing);
        }
    }

    public record Result(BasePlan plan, List<String> errors, List<String> notes) {
        public Result {
            errors = errors == null ? List.of() : List.copyOf(errors);
            notes = notes == null ? List.of() : List.copyOf(notes);
        }

        public boolean ok() {
            return errors.isEmpty() && plan != null;
        }
    }

    /** One viable layout with the measurements used to compare it with another option. */
    public record Option(BasePlan plan, int walkingDistance, int terrainWork, String priority) {}

    private static final int HOME_WIDTH = 5;
    private static final int HOME_DEPTH = 5;
    private static final int HOME_HEIGHT = 5;
    private static final int FARM_WIDTH = 5;
    private static final int FARM_DEPTH = 5;
    private static final int FARM_HEIGHT = 2;
    private static final int MINE_WIDTH = 3;
    private static final int MINE_DEPTH = 3;
    private static final int MINE_HEIGHT = 4;
    private static final int MAX_SLOPE = 4;

    private BasePlanner() {}

    public static Result plan(Request request, Terrain terrain) {
        Result water = planInternal(request, terrain, true);
        if (water.ok()) return water;
        Result walk = planInternal(request, terrain, false);
        if (walk.ok()) return walk;
        return water.errors().isEmpty() ? walk : water;
    }

    /** Returns the leading layout and at most one materially different viable layout. */
    public static List<Option> planOptions(Request request, Terrain terrain) {
        Result water = planInternal(request, terrain, true);
        Result walk = planInternal(request, terrain, false);
        List<Option> options = new ArrayList<>();
        if (water.ok()) options.add(option(water.plan(), terrain, "water access"));
        if (walk.ok() && (water.plan() == null || !sameFarm(water.plan(), walk.plan()))) {
            options.add(option(walk.plan(), terrain, "shorter daily walk"));
        }
        return List.copyOf(options);
    }

    private static boolean sameFarm(BasePlan first, BasePlan second) {
        var a = first.facility(BasePlan.FacilityKind.FARM).orElse(null);
        var b = second.facility(BasePlan.FacilityKind.FARM).orElse(null);
        return a == null || b == null || a.anchor().equals(b.anchor());
    }

    private static Option option(BasePlan plan, Terrain terrain, String priority) {
        var home = plan.facility(BasePlan.FacilityKind.HOME).orElse(null);
        var farm = plan.facility(BasePlan.FacilityKind.FARM).orElse(null);
        int walk = 0;
        if (home != null && farm != null) {
            Pos a = home.entranceApproach();
            Pos b = farm.entranceApproach();
            walk = Math.abs(a.x() - b.x()) + Math.abs(a.z() - b.z());
        }
        int work = 0;
        for (BasePlan.Facility facility : plan.facilities()) {
            for (int x = facility.minX(); x <= facility.maxX(); x++) {
                for (int z = facility.minZ(); z <= facility.maxZ(); z++) {
                    work += Math.abs(terrain.surfaceY(x, z) - facility.anchor().y());
                }
            }
        }
        return new Option(plan, walk, work, priority);
    }

    private static Result planInternal(Request request, Terrain terrain, boolean preferWater) {
        if (request == null || terrain == null) {
            return new Result(null, List.of("a base plan needs a request and terrain"), List.of());
        }
        List<String> errors = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        if (request.name().isBlank()) errors.add("a base needs a name");
        if (request.dimension().isBlank()) errors.add("a base needs a dimension");
        if (request.radius() < 4) errors.add("a base territory needs a radius of at least 4 blocks");
        if (!errors.isEmpty()) return new Result(null, errors, notes);
        if (!boundaryLoaded(request, terrain)) {
            return new Result(null, List.of("the base territory is not fully loaded"), notes);
        }

        BasePlan empty = new BasePlan(
                0,
                request.name(),
                request.dimension(),
                request.anchor(),
                request.radius(),
                request.below(),
                request.above(),
                request.wood(),
                request.roof(),
                request.trim(),
                List.of(),
                List.of(),
                0);
        List<BasePlan.Facility> facilities = new ArrayList<>();
        for (BasePlan.Facility existing : request.existing()) {
            if (existing == null || !empty.contains(existing.anchor())) continue;
            if (!empty.contains(new Pos(existing.maxX(), existing.anchor().y(), existing.maxZ()))) continue;
            if (existing.kind() == BasePlan.FacilityKind.HOME
                    || existing.kind() == BasePlan.FacilityKind.FARM
                    || existing.kind() == BasePlan.FacilityKind.MINE
                    || existing.kind() == BasePlan.FacilityKind.STORAGE
                    || existing.kind() == BasePlan.FacilityKind.WORKSHOP) {
                facilities.add(existing);
                notes.add(
                        "reusing existing " + existing.kind().name().toLowerCase(Locale.ROOT) + " " + existing.name());
            }
        }

        BasePlan.Facility home = facilities.stream()
                .filter(f -> f.kind() == BasePlan.FacilityKind.HOME)
                .findFirst()
                .orElse(null);
        if (home == null) {
            home = chooseHome(empty, request, terrain, facilities);
            if (home == null) {
                errors.add("no room for a furnished home inside the base territory");
            } else {
                facilities.add(home);
            }
        }
        if (home == null) return new Result(null, errors, notes);

        BasePlan.Facility farm = facilities.stream()
                .filter(f -> f.kind() == BasePlan.FacilityKind.FARM)
                .findFirst()
                .orElse(null);
        if (request.includeFarm() && farm == null) {
            farm = chooseFarm(empty, request, terrain, facilities, home, preferWater);
            if (farm == null) {
                errors.add("no room for a farm near water inside the base territory");
            } else {
                facilities.add(farm);
            }
        }

        BasePlan.Facility mine = facilities.stream()
                .filter(f -> f.kind() == BasePlan.FacilityKind.MINE)
                .findFirst()
                .orElse(null);
        if (request.includeMine() && mine == null) {
            mine = chooseMine(empty, request, terrain, facilities, home);
            if (mine == null) {
                errors.add("no room for a safe mine entrance inside the base territory");
            } else {
                facilities.add(mine);
            }
        }

        List<BasePlan.Corridor> corridors = new ArrayList<>();
        if (request.includeRoads()) {
            if (farm != null) {
                corridors.add(route(
                        "home to farm", home.entranceApproach(), farm.entranceApproach(), facilities, empty, terrain));
            }
            if (mine != null) {
                corridors.add(route(
                        "home to mine", home.entranceApproach(), mine.entranceApproach(), facilities, empty, terrain));
            }
        }
        BasePlan plan = new BasePlan(
                0,
                request.name(),
                request.dimension(),
                request.anchor(),
                request.radius(),
                request.below(),
                request.above(),
                request.wood(),
                request.roof(),
                request.trim(),
                facilities,
                corridors,
                0);
        List<String> invalid = validate(plan, terrain);
        if (!invalid.isEmpty()) return new Result(null, invalid, notes);
        notes.add("planned " + facilities.size() + " facilities and " + corridors.size() + " road corridors");
        return new Result(plan, List.of(), notes);
    }

    /** Deterministic geometry, access and furnishing-fit checks for a proposed base. */
    public static List<String> validate(BasePlan plan, Terrain terrain) {
        List<String> errors = new ArrayList<>();
        if (plan == null) return List.of("a base plan is required");
        if (terrain == null) return List.of("terrain is required");
        Set<String> names = new HashSet<>();
        for (BasePlan.Facility facility : plan.facilities()) {
            String label = facility.kind().name().toLowerCase(Locale.ROOT) + " " + facility.name();
            if (facility.name().isBlank()) errors.add("a facility needs a name");
            if (!names.add(facility.name().toLowerCase(Locale.ROOT))) {
                errors.add("facility name " + facility.name() + " is repeated");
            }
            if (!plan.contains(facility.anchor())
                    || !plan.contains(new Pos(facility.maxX(), facility.anchor().y(), facility.maxZ()))) {
                errors.add(label + " does not fit inside the base territory");
            }
            if (facility.kind() == BasePlan.FacilityKind.HOME
                    && (facility.width() < 5 || facility.depth() < 5 || facility.height() < 4)) {
                errors.add(label + " cannot fit a bed, chest, crafting table and circulation");
            }
            if ((facility.kind() == BasePlan.FacilityKind.FARM
                            || facility.kind() == BasePlan.FacilityKind.MINE
                            || facility.kind() == BasePlan.FacilityKind.STORAGE
                            || facility.kind() == BasePlan.FacilityKind.WORKSHOP)
                    && (facility.width() < 3 || facility.depth() < 3)) {
                errors.add(label + " is too small for its required furnishings");
            }
            for (int x = facility.minX(); x <= facility.maxX(); x++) {
                for (int z = facility.minZ(); z <= facility.maxZ(); z++) {
                    Pos cell = new Pos(x, facility.anchor().y(), z);
                    if (!terrain.loaded(cell)) {
                        errors.add(label + " reaches an unloaded chunk");
                        break;
                    }
                    if (terrain.protectedAt(cell)) {
                        errors.add(label + " overlaps a protected area");
                        break;
                    }
                    if (terrain.occupied(cell)) {
                        errors.add(label + " overlaps an existing build or claim");
                        break;
                    }
                }
            }
            Pos approach = facility.entranceApproach();
            if (!plan.contains(approach)) {
                errors.add(label + " has its entrance outside the base territory");
            } else if (!terrain.loaded(approach)) {
                errors.add(label + " has an unloaded entrance");
            } else if (terrain.protectedAt(approach) || terrain.occupied(approach) || terrain.water(approach)) {
                errors.add(label + " has a blocked entrance");
            }
            for (BasePlan.Facility other : plan.facilities()) {
                if (other == facility) continue;
                if (other.contains(approach)) {
                    errors.add(label + " has its entrance inside " + other.name());
                }
            }
        }
        for (int i = 0; i < plan.facilities().size(); i++) {
            for (int j = i + 1; j < plan.facilities().size(); j++) {
                BasePlan.Facility first = plan.facilities().get(i);
                BasePlan.Facility second = plan.facilities().get(j);
                if (first.overlaps(second)) {
                    errors.add("facilities " + first.name() + " and " + second.name() + " overlap");
                }
            }
        }
        for (BasePlan.Corridor corridor : plan.corridors()) {
            if (corridor.cells().isEmpty()) {
                errors.add("corridor " + corridor.name() + " has no cells");
                continue;
            }
            boolean connectedFrom = false;
            boolean connectedTo = false;
            for (BasePlan.Facility facility : plan.facilities()) {
                Pos approach = facility.entranceApproach();
                if (near(corridor.from(), approach)) connectedFrom = true;
                if (near(corridor.to(), approach)) connectedTo = true;
            }
            if (!connectedFrom || !connectedTo) {
                errors.add("corridor " + corridor.name() + " is disconnected from a facility entrance");
            }
            for (Pos cell : corridor.cells()) {
                if (!plan.contains(cell)) {
                    errors.add("corridor " + corridor.name() + " leaves the base territory");
                    break;
                }
                if (!terrain.loaded(cell)) {
                    errors.add("corridor " + corridor.name() + " reaches an unloaded chunk");
                    break;
                }
                if (terrain.protectedAt(cell)) {
                    errors.add("corridor " + corridor.name() + " crosses a protected area");
                    break;
                }
                if (terrain.water(cell)) {
                    errors.add("corridor " + corridor.name() + " crosses water without a bridge");
                    break;
                }
                if (terrain.occupied(cell)) {
                    errors.add("corridor " + corridor.name() + " crosses an existing build or claim");
                    break;
                }
                for (BasePlan.Facility facility : plan.facilities()) {
                    if (facility.contains(cell)) {
                        errors.add("corridor " + corridor.name() + " crosses " + facility.name());
                        break;
                    }
                }
            }
        }
        return List.copyOf(errors);
    }

    private static BasePlan.Facility chooseHome(
            BasePlan boundary, Request request, Terrain terrain, List<BasePlan.Facility> existing) {
        for (Pos candidate : candidateAnchors(request.anchor(), request.radius(), HOME_WIDTH, HOME_DEPTH)) {
            BasePlan.Facility home = new BasePlan.Facility(
                    request.name() + " home",
                    BasePlan.FacilityKind.HOME,
                    candidate,
                    HOME_WIDTH,
                    HOME_DEPTH,
                    HOME_HEIGHT,
                    "south",
                    BasePlan.Stage.PLANNED,
                    "house",
                    "furnished home with bed, chest, crafting table and lighting");
            if (siteFree(boundary, home, terrain, existing, MAX_SLOPE)) return home;
        }
        return null;
    }

    private static BasePlan.Facility chooseFarm(
            BasePlan boundary,
            Request request,
            Terrain terrain,
            List<BasePlan.Facility> existing,
            BasePlan.Facility home,
            boolean preferWater) {
        BasePlan.Facility best = null;
        int bestScore = Integer.MAX_VALUE;
        for (Pos candidate : candidateAnchors(request.anchor(), request.radius(), FARM_WIDTH, FARM_DEPTH)) {
            BasePlan.Facility farm = new BasePlan.Facility(
                    request.name() + " farm",
                    BasePlan.FacilityKind.FARM,
                    candidate,
                    FARM_WIDTH,
                    FARM_DEPTH,
                    FARM_HEIGHT,
                    "south",
                    BasePlan.Stage.PLANNED,
                    "farm",
                    "wheat farm with water and a clear approach");
            if (!siteFree(boundary, farm, terrain, existing, 3)) continue;
            int score = Math.abs(candidate.x() - home.anchor().x())
                    + Math.abs(candidate.z() - home.anchor().z());
            if (preferWater && !waterNear(terrain, candidate, FARM_WIDTH, FARM_DEPTH, 4)) score += 100;
            if (score < bestScore) {
                bestScore = score;
                best = farm;
            }
        }
        return best;
    }

    private static BasePlan.Facility chooseMine(
            BasePlan boundary,
            Request request,
            Terrain terrain,
            List<BasePlan.Facility> existing,
            BasePlan.Facility home) {
        BasePlan.Facility best = null;
        int bestDistance = -1;
        for (Pos candidate : candidateAnchors(request.anchor(), request.radius(), MINE_WIDTH, MINE_DEPTH)) {
            int edge = Math.max(
                    Math.abs(candidate.x() + MINE_WIDTH / 2 - request.anchor().x()),
                    Math.abs(candidate.z() + MINE_DEPTH / 2 - request.anchor().z()));
            if (edge < Math.max(1, request.radius() - 3)) continue;
            String entrance = entranceToward(candidate, MINE_WIDTH, MINE_DEPTH, home.anchor());
            BasePlan.Facility mine = new BasePlan.Facility(
                    request.name() + " mine",
                    BasePlan.FacilityKind.MINE,
                    candidate,
                    MINE_WIDTH,
                    MINE_DEPTH,
                    MINE_HEIGHT,
                    entrance,
                    BasePlan.Stage.PLANNED,
                    "mine_entrance",
                    "safe lit mine entrance with a return route");
            if (!siteFree(boundary, mine, terrain, existing, MAX_SLOPE)) continue;
            int distance = Math.abs(candidate.x() - home.anchor().x())
                    + Math.abs(candidate.z() - home.anchor().z());
            if (distance > bestDistance) {
                bestDistance = distance;
                best = mine;
            }
        }
        return best;
    }

    private static String entranceToward(Pos anchor, int width, int depth, Pos target) {
        int dx = target.x() - (anchor.x() + width / 2);
        int dz = target.z() - (anchor.z() + depth / 2);
        if (Math.abs(dx) >= Math.abs(dz)) return dx >= 0 ? "east" : "west";
        return dz >= 0 ? "south" : "north";
    }

    private static List<Pos> candidateAnchors(Pos center, int radius, int width, int depth) {
        List<Pos> candidates = new ArrayList<>();
        int limit = Math.max(0, radius - Math.max(width, depth) / 2);
        for (int ring = 0; ring <= limit; ring += 2) {
            for (int dx = -ring; dx <= ring; dx += 2) {
                for (int dz = -ring; dz <= ring; dz += 2) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != ring) continue;
                    candidates.add(new Pos(center.x() + dx - width / 2, center.y(), center.z() + dz - depth / 2));
                }
            }
        }
        candidates.sort(Comparator.comparingInt(
                        (Pos p) -> Math.abs(p.x() + width / 2 - center.x()) + Math.abs(p.z() + depth / 2 - center.z()))
                .thenComparingInt(Pos::x)
                .thenComparingInt(Pos::z));
        return candidates;
    }

    private static boolean siteFree(
            BasePlan boundary,
            BasePlan.Facility facility,
            Terrain terrain,
            List<BasePlan.Facility> existing,
            int maxSlope) {
        if (!boundary.contains(facility.anchor())
                || !boundary.contains(new Pos(facility.maxX(), facility.anchor().y(), facility.maxZ()))) {
            return false;
        }
        for (BasePlan.Facility other : existing) {
            if (facility.overlaps(other)) return false;
        }
        int minY = Integer.MAX_VALUE;
        int maxY = Integer.MIN_VALUE;
        for (int x = facility.minX(); x <= facility.maxX(); x++) {
            for (int z = facility.minZ(); z <= facility.maxZ(); z++) {
                Pos cell = new Pos(x, facility.anchor().y(), z);
                if (!terrain.loaded(cell)
                        || terrain.protectedAt(cell)
                        || terrain.occupied(cell)
                        || terrain.water(cell)) {
                    return false;
                }
                int surface = terrain.surfaceY(x, z);
                minY = Math.min(minY, surface);
                maxY = Math.max(maxY, surface);
            }
        }
        if (maxY - minY > maxSlope) return false;
        Pos approach = facility.entranceApproach();
        if (!boundary.contains(approach)
                || !terrain.loaded(approach)
                || terrain.protectedAt(approach)
                || terrain.occupied(approach)
                || terrain.water(approach)) {
            return false;
        }
        for (BasePlan.Facility other : existing) {
            if (other.contains(approach)) return false;
        }
        return true;
    }

    private static boolean waterNear(Terrain terrain, Pos anchor, int width, int depth, int radius) {
        for (int x = anchor.x() - radius; x <= anchor.x() + width - 1 + radius; x++) {
            for (int z = anchor.z() - radius; z <= anchor.z() + depth - 1 + radius; z++) {
                if (terrain.water(new Pos(x, anchor.y(), z))) return true;
            }
        }
        return false;
    }

    private static boolean boundaryLoaded(Request request, Terrain terrain) {
        int r = request.radius();
        Pos center = request.anchor();
        for (int dx = -r; dx <= r; dx += Math.max(1, r)) {
            for (int dz = -r; dz <= r; dz += Math.max(1, r)) {
                if (!terrain.loaded(new Pos(center.x() + dx, center.y(), center.z() + dz))) return false;
            }
        }
        return terrain.loaded(center);
    }

    private static BasePlan.Corridor route(
            String name, Pos from, Pos to, List<BasePlan.Facility> facilities, BasePlan boundary, Terrain terrain) {
        int minX = boundary.anchor().x() - boundary.radius();
        int maxX = boundary.anchor().x() + boundary.radius();
        int minZ = boundary.anchor().z() - boundary.radius();
        int maxZ = boundary.anchor().z() + boundary.radius();
        int width = maxX - minX + 1;
        int depth = maxZ - minZ + 1;
        boolean[][] blocked = new boolean[width][depth];
        for (int x = 0; x < width; x++) {
            for (int z = 0; z < depth; z++) {
                Pos cell = new Pos(minX + x, from.y(), minZ + z);
                boolean block = !boundary.contains(cell)
                        || !terrain.loaded(cell)
                        || terrain.protectedAt(cell)
                        || terrain.water(cell)
                        || terrain.occupied(cell);
                if (!block) {
                    for (BasePlan.Facility facility : facilities) {
                        if (facility.contains(cell)) {
                            block = true;
                            break;
                        }
                    }
                }
                blocked[x][z] = block;
            }
        }
        int sx = from.x() - minX;
        int sz = from.z() - minZ;
        int gx = to.x() - minX;
        int gz = to.z() - minZ;
        if (sx < 0 || sx >= width || sz < 0 || sz >= depth || gx < 0 || gx >= width || gz < 0 || gz >= depth) {
            return new BasePlan.Corridor(name, from, to, 1, BasePlan.Stage.PLANNED);
        }
        int[][] previous = new int[width][depth];
        for (int x = 0; x < width; x++) java.util.Arrays.fill(previous[x], -1);
        java.util.ArrayDeque<int[]> queue = new java.util.ArrayDeque<>();
        previous[sx][sz] = sx * depth + sz;
        queue.add(new int[] {sx, sz});
        int[][] steps = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        boolean found = false;
        while (!queue.isEmpty() && !found) {
            int[] current = queue.removeFirst();
            if (current[0] == gx && current[1] == gz) {
                found = true;
                break;
            }
            for (int[] step : steps) {
                int nx = current[0] + step[0];
                int nz = current[1] + step[1];
                if (nx < 0 || nx >= width || nz < 0 || nz >= depth) continue;
                if (previous[nx][nz] != -1) continue;
                if (blocked[nx][nz] && !(nx == gx && nz == gz)) continue;
                previous[nx][nz] = current[0] * depth + current[1];
                queue.add(new int[] {nx, nz});
            }
        }
        if (!found) return new BasePlan.Corridor(name, from, to, 1, BasePlan.Stage.PLANNED);
        List<Pos> path = new ArrayList<>();
        int cx = gx;
        int cz = gz;
        while (!(cx == sx && cz == sz)) {
            path.add(new Pos(minX + cx, from.y(), minZ + cz));
            int packed = previous[cx][cz];
            cx = packed / depth;
            cz = packed % depth;
        }
        path.add(from);
        java.util.Collections.reverse(path);
        List<Pos> waypoints = new ArrayList<>();
        for (int i = 1; i + 1 < path.size(); i++) {
            Pos before = path.get(i - 1);
            Pos here = path.get(i);
            Pos after = path.get(i + 1);
            int inX = Integer.signum(here.x() - before.x());
            int inZ = Integer.signum(here.z() - before.z());
            int outX = Integer.signum(after.x() - here.x());
            int outZ = Integer.signum(after.z() - here.z());
            if (inX != outX || inZ != outZ) waypoints.add(here);
        }
        return new BasePlan.Corridor(name, from, to, 1, BasePlan.Stage.PLANNED, waypoints);
    }

    private static boolean near(Pos first, Pos second) {
        return Math.abs(first.x() - second.x()) <= 2
                && Math.abs(first.y() - second.y()) <= 2
                && Math.abs(first.z() - second.z()) <= 2;
    }
}
