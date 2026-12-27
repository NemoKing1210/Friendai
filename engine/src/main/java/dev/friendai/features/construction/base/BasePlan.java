package dev.friendai.features.construction.base;

import dev.friendai.foundation.spatial.Pos;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * One owner-scoped base: a bounded territory, its architectural style and the planned or verified facilities and
 * connecting corridors inside it. The plan is pure data; observed world state is kept separately by the probe that
 * verifies a facility, so an unloaded or removed facility never counts as complete.
 */
public record BasePlan(
        long id,
        String name,
        String dimension,
        Pos anchor,
        int radius,
        int below,
        int above,
        String wood,
        String roof,
        String trim,
        List<Facility> facilities,
        List<Corridor> corridors,
        long revision,
        String manager,
        List<Zone> zones,
        List<Route> routes,
        ActivityPolicy activity) {
    /** Horizontal margin around a MINE facility where autonomous mining is allowed inside its base. */
    public static final int MINE_SITE_MARGIN = 4;

    /** Activities that take natural material from the base terrain; allowed only in a zone or at the mine. */
    public static final java.util.Set<String> PRESERVED_ACTIVITIES = java.util.Set.of("mining", "gathering");

    /** One bounded land-use zone inside a base; empty allowed means preserve the area untouched. */
    public record Zone(String name, Pos min, Pos max, java.util.Set<String> allowed) {
        public Zone {
            name = name == null ? "" : name.strip();
            if (min == null || max == null) throw new IllegalArgumentException("a zone needs two corners");
            allowed = allowed == null ? java.util.Set.of() : java.util.Set.copyOf(allowed);
            min = new Pos(Math.min(min.x(), max.x()), Math.min(min.y(), max.y()), Math.min(min.z(), max.z()));
            max = new Pos(Math.max(min.x(), max.x()), Math.max(min.y(), max.y()), Math.max(min.z(), max.z()));
        }

        public boolean contains(Pos pos) {
            return pos != null
                    && pos.x() >= min.x()
                    && pos.x() <= max.x()
                    && pos.y() >= min.y()
                    && pos.y() <= max.y()
                    && pos.z() >= min.z()
                    && pos.z() <= max.z();
        }

        public boolean allows(String activity) {
            return allowed.contains("*")
                    || allowed.contains(activity == null ? "" : activity.strip().toLowerCase(Locale.ROOT));
        }
    }

    /** One owner-approved route between base entrances with ordered bounded waypoints. */
    public record Route(
            String name,
            String fromDimension,
            Pos from,
            String toDimension,
            Pos to,
            List<Pos> waypoints,
            boolean paused) {
        public Route {
            name = name == null ? "" : name.strip();
            if (fromDimension == null || fromDimension.isBlank()) fromDimension = "minecraft:overworld";
            if (toDimension == null || toDimension.isBlank()) toDimension = fromDimension;
            if (from == null || to == null) throw new IllegalArgumentException("a route needs two endpoints");
            waypoints = waypoints == null ? List.of() : List.copyOf(waypoints);
        }
    }

    /** Per-base controls for autonomous work; paused activities block new work, budget and worker limits cap it. */
    public record ActivityPolicy(java.util.Set<String> paused, int budget, int maxWorkers, int travelLimit) {
        public ActivityPolicy {
            paused = paused == null ? java.util.Set.of() : java.util.Set.copyOf(paused);
            budget = Math.max(0, budget);
            maxWorkers = Math.max(0, maxWorkers);
            travelLimit = Math.max(0, travelLimit);
        }

        public static ActivityPolicy defaults() {
            return new ActivityPolicy(java.util.Set.of(), 0, 0, 0);
        }

        public boolean paused(String activity) {
            return paused.contains(activity == null ? "" : activity.strip().toLowerCase(Locale.ROOT));
        }

        public ActivityPolicy withPaused(String activity, boolean value) {
            java.util.Set<String> next = new java.util.LinkedHashSet<>(paused);
            String key = activity.strip().toLowerCase(Locale.ROOT);
            if (value) next.add(key);
            else next.remove(key);
            return new ActivityPolicy(next, budget, maxWorkers, travelLimit);
        }
    }

    /** Compatibility constructor for callers that predate the territory-management fields. */
    public BasePlan(
            long id,
            String name,
            String dimension,
            Pos anchor,
            int radius,
            int below,
            int above,
            String wood,
            String roof,
            String trim,
            List<Facility> facilities,
            List<Corridor> corridors,
            long revision) {
        this(
                id,
                name,
                dimension,
                anchor,
                radius,
                below,
                above,
                wood,
                roof,
                trim,
                facilities,
                corridors,
                revision,
                "",
                List.of(),
                List.of(),
                ActivityPolicy.defaults());
    }

    public enum FacilityKind {
        HOME,
        STORAGE,
        FARM,
        MINE,
        WORKSHOP,
        ROAD,
        DECORATION
    }

    public enum Stage {
        PLANNED,
        BUILT,
        VERIFIED
    }

    /** One planned building or site inside the base boundary. */
    public record Facility(
            String name,
            FacilityKind kind,
            Pos anchor,
            int width,
            int depth,
            int height,
            String entrance,
            Stage stage,
            String blueprintType,
            String note) {
        public Facility {
            name = name == null ? "" : name.strip();
            kind = kind == null ? FacilityKind.HOME : kind;
            anchor = anchor == null ? new Pos(0, 0, 0) : anchor;
            width = Math.max(1, width);
            depth = Math.max(1, depth);
            height = Math.max(1, height);
            entrance = entrance == null || entrance.isBlank()
                    ? "south"
                    : entrance.strip().toLowerCase(Locale.ROOT);
            stage = stage == null ? Stage.PLANNED : stage;
            blueprintType = blueprintType == null ? "" : blueprintType.strip();
            note = note == null ? "" : note.strip();
        }

        public int minX() {
            return anchor.x();
        }

        public int maxX() {
            return anchor.x() + width - 1;
        }

        public int minZ() {
            return anchor.z();
        }

        public int maxZ() {
            return anchor.z() + depth - 1;
        }

        public int minY() {
            return anchor.y();
        }

        public int maxY() {
            return anchor.y() + height - 1;
        }

        public boolean contains(Pos pos) {
            return pos != null
                    && pos.x() >= minX()
                    && pos.x() <= maxX()
                    && pos.y() >= minY()
                    && pos.y() <= maxY()
                    && pos.z() >= minZ()
                    && pos.z() <= maxZ();
        }

        public boolean overlaps(Facility other) {
            if (other == null) return false;
            return minX() <= other.maxX()
                    && maxX() >= other.minX()
                    && minY() <= other.maxY()
                    && maxY() >= other.minY()
                    && minZ() <= other.maxZ()
                    && maxZ() >= other.minZ();
        }

        /** The cell just outside the middle of the entrance side, where a path or road arrives. */
        public Pos entranceApproach() {
            int midX = anchor.x() + width / 2;
            int midZ = anchor.z() + depth / 2;
            return switch (entrance) {
                case "north" -> new Pos(midX, anchor.y(), anchor.z() - 1);
                case "east" -> new Pos(anchor.x() + width, anchor.y(), midZ);
                case "west" -> new Pos(anchor.x() - 1, anchor.y(), midZ);
                default -> new Pos(midX, anchor.y(), anchor.z() + depth);
            };
        }

        public Facility withStage(Stage next) {
            return new Facility(name, kind, anchor, width, depth, height, entrance, next, blueprintType, note);
        }

        public Facility withAnchor(Pos next) {
            return new Facility(name, kind, next, width, depth, height, entrance, stage, blueprintType, note);
        }
    }

    /** One reserved road corridor between two points, with a width in blocks and optional bend points. */
    public record Corridor(String name, Pos from, Pos to, int width, Stage stage, List<Pos> waypoints) {
        public Corridor {
            name = name == null ? "" : name.strip();
            from = from == null ? new Pos(0, 0, 0) : from;
            to = to == null ? from : to;
            width = Math.max(1, width);
            stage = stage == null ? Stage.PLANNED : stage;
            waypoints = waypoints == null ? List.of() : List.copyOf(waypoints);
        }

        public Corridor(String name, Pos from, Pos to, int width, Stage stage) {
            this(name, from, to, width, stage, List.of());
        }

        /** The corridor's cells along its axis-aligned segments, expanded to its width. */
        public List<Pos> cells() {
            List<Pos> cells = new ArrayList<>();
            List<Pos> points = new ArrayList<>();
            points.add(from);
            points.addAll(waypoints);
            points.add(to);
            for (int i = 0; i + 1 < points.size(); i++) {
                Pos start = points.get(i);
                Pos end = points.get(i + 1);
                int x = start.x();
                int z = start.z();
                int stepX = Integer.compare(end.x(), start.x());
                int stepZ = Integer.compare(end.z(), start.z());
                while (z != end.z()) {
                    addWidth(cells, x, start.y(), z);
                    z += stepZ;
                }
                while (x != end.x()) {
                    addWidth(cells, x, start.y(), z);
                    x += stepX;
                }
                addWidth(cells, end.x(), start.y(), end.z());
            }
            return List.copyOf(cells);
        }

        private void addWidth(List<Pos> cells, int x, int y, int z) {
            int extra = width - 1;
            for (int dx = 0; dx <= extra; dx++) {
                for (int dz = 0; dz <= extra; dz++) {
                    Pos cell = new Pos(x + dx, y, z + dz);
                    if (!cells.contains(cell)) cells.add(cell);
                }
            }
        }

        public Corridor withStage(Stage next) {
            return new Corridor(name, from, to, width, next, waypoints);
        }
    }

    public BasePlan {
        name = name == null ? "" : name.strip();
        dimension = dimension == null ? "" : dimension.strip();
        anchor = anchor == null ? new Pos(0, 0, 0) : anchor;
        radius = Math.clamp(radius, 1, 512);
        below = Math.max(0, below);
        above = Math.max(0, above);
        wood = wood == null || wood.isBlank() ? "oak" : wood.strip().toLowerCase(Locale.ROOT);
        roof = roof == null || roof.isBlank() ? "oak_stairs" : roof.strip().toLowerCase(Locale.ROOT);
        trim = trim == null || trim.isBlank() ? "oak_log" : trim.strip().toLowerCase(Locale.ROOT);
        facilities = facilities == null ? List.of() : List.copyOf(facilities);
        corridors = corridors == null ? List.of() : List.copyOf(corridors);
        manager = manager == null ? "" : manager.strip();
        zones = zones == null ? List.of() : List.copyOf(zones);
        routes = routes == null ? List.of() : List.copyOf(routes);
        activity = activity == null ? ActivityPolicy.defaults() : activity;
    }

    /** Why an activity is refused at a point by the base's zones and pause policy, or empty when allowed. */
    public String activityRefusal(Pos pos, String activityName) {
        if (pos == null) return "no position";
        if (!contains(pos)) return "outside base " + name;
        String key = activityName == null ? "" : activityName.strip().toLowerCase(Locale.ROOT);
        if (activity.paused(key)) return key + " is paused at base " + name;
        if (travelLimit() > 0) {
            double distance = Math.sqrt(Math.pow(pos.x() - anchor.x(), 2) + Math.pow(pos.z() - anchor.z(), 2));
            if (distance > travelLimit()) return "outside the base travel limit of " + travelLimit() + " blocks";
        }
        boolean allowedByZone = false;
        for (Zone zone : zones) {
            if (!zone.contains(pos)) continue;
            if (!zone.allows(key)) return "zone " + zone.name() + " does not allow " + key;
            allowedByZone = true;
        }
        if (!allowedByZone && PRESERVED_ACTIVITIES.contains(key) && !(key.equals("mining") && inMineSite(pos))) {
            String where = mineApproach().isPresent() ? " or at the base mine" : "";
            return "the landscape of base " + name + " is preserved; " + key + " is allowed only in an approved zone"
                    + where + " or outside the base";
        }
        return "";
    }

    /** The base's mine facility, when the plan reserves one. */
    public java.util.Optional<Facility> mineFacility() {
        return facilities.stream().filter(f -> f.kind() == FacilityKind.MINE).findFirst();
    }

    /** Where a companion stands at the base mine entrance; empty when the plan has no mine facility. */
    public java.util.Optional<Pos> mineApproach() {
        return mineFacility().map(Facility::entranceApproach);
    }

    /**
     * Whether {@code pos} lies in the base mine's work site: the MINE facility footprint expanded by
     * {@link #MINE_SITE_MARGIN} blocks horizontally and up to two blocks above its roof. The base territory bounds
     * the vertical band, so a shaft beneath the mine stays inside the work site for as deep as the territory reaches.
     */
    public boolean inMineSite(Pos pos) {
        if (pos == null) return false;
        for (Facility facility : facilities) {
            if (facility.kind() != FacilityKind.MINE) continue;
            if (pos.x() >= facility.minX() - MINE_SITE_MARGIN
                    && pos.x() <= facility.maxX() + MINE_SITE_MARGIN
                    && pos.z() >= facility.minZ() - MINE_SITE_MARGIN
                    && pos.z() <= facility.maxZ() + MINE_SITE_MARGIN
                    && pos.y() <= facility.maxY() + 2) {
                return true;
            }
        }
        return false;
    }

    public int travelLimit() {
        return activity.travelLimit();
    }

    public Optional<Route> route(String routeName) {
        if (routeName == null) return Optional.empty();
        return routes.stream()
                .filter(r -> r.name().equalsIgnoreCase(routeName.strip()))
                .findFirst();
    }

    public BasePlan withManager(String companion) {
        return new BasePlan(
                id,
                name,
                dimension,
                anchor,
                radius,
                below,
                above,
                wood,
                roof,
                trim,
                facilities,
                corridors,
                revision,
                companion == null ? "" : companion.strip(),
                zones,
                routes,
                activity);
    }

    public BasePlan withZone(Zone zone, boolean remove) {
        Map<String, Zone> byName = new LinkedHashMap<>();
        for (Zone existing : zones) byName.put(existing.name().toLowerCase(Locale.ROOT), existing);
        String key = zone.name().toLowerCase(Locale.ROOT);
        if (remove) byName.remove(key);
        else byName.put(key, zone);
        return new BasePlan(
                id,
                name,
                dimension,
                anchor,
                radius,
                below,
                above,
                wood,
                roof,
                trim,
                facilities,
                corridors,
                revision,
                manager,
                List.copyOf(byName.values()),
                routes,
                activity);
    }

    public BasePlan withRoute(Route route, boolean remove) {
        Map<String, Route> byName = new LinkedHashMap<>();
        for (Route existing : routes) byName.put(existing.name().toLowerCase(Locale.ROOT), existing);
        String key = route.name().toLowerCase(Locale.ROOT);
        if (remove) byName.remove(key);
        else byName.put(key, route);
        return new BasePlan(
                id,
                name,
                dimension,
                anchor,
                radius,
                below,
                above,
                wood,
                roof,
                trim,
                facilities,
                corridors,
                revision,
                manager,
                zones,
                List.copyOf(byName.values()),
                activity);
    }

    public BasePlan withActivity(ActivityPolicy next) {
        return new BasePlan(
                id,
                name,
                dimension,
                anchor,
                radius,
                below,
                above,
                wood,
                roof,
                trim,
                facilities,
                corridors,
                revision,
                manager,
                zones,
                routes,
                next == null ? ActivityPolicy.defaults() : next);
    }

    public BasePlan expanded(int amount) {
        if (amount == 0) return this;
        return new BasePlan(
                id,
                name,
                dimension,
                anchor,
                radius + amount,
                below,
                above,
                wood,
                roof,
                trim,
                facilities,
                corridors,
                revision,
                manager,
                zones,
                routes,
                activity);
    }

    public BasePlan withName(String nextName) {
        return new BasePlan(
                id,
                nextName,
                dimension,
                anchor,
                radius,
                below,
                above,
                wood,
                roof,
                trim,
                facilities,
                corridors,
                revision,
                manager,
                zones,
                routes,
                activity);
    }

    public BasePlan withRadius(int nextRadius) {
        return new BasePlan(
                id,
                name,
                dimension,
                anchor,
                nextRadius,
                below,
                above,
                wood,
                roof,
                trim,
                facilities,
                corridors,
                revision,
                manager,
                zones,
                routes,
                activity);
    }

    public boolean contains(Pos pos) {
        return pos != null
                && Math.abs(pos.x() - anchor.x()) <= radius
                && Math.abs(pos.z() - anchor.z()) <= radius
                && pos.y() >= anchor.y() - below
                && pos.y() <= anchor.y() + above;
    }

    public Optional<Facility> facility(String facilityName) {
        if (facilityName == null) return Optional.empty();
        return facilities.stream()
                .filter(f -> f.name().equalsIgnoreCase(facilityName.strip()))
                .findFirst();
    }

    public Optional<Facility> facility(FacilityKind kind) {
        return facilities.stream().filter(f -> f.kind() == kind).findFirst();
    }

    public BasePlan withFacility(Facility facility) {
        if (facility == null) return this;
        Map<String, Facility> byName = new LinkedHashMap<>();
        for (Facility existing : facilities) byName.put(existing.name().toLowerCase(Locale.ROOT), existing);
        byName.put(facility.name().toLowerCase(Locale.ROOT), facility);
        return new BasePlan(
                id,
                name,
                dimension,
                anchor,
                radius,
                below,
                above,
                wood,
                roof,
                trim,
                List.copyOf(byName.values()),
                corridors,
                revision,
                manager,
                zones,
                routes,
                activity);
    }

    public BasePlan withCorridor(Corridor corridor) {
        if (corridor == null) return this;
        Map<String, Corridor> byName = new LinkedHashMap<>();
        for (Corridor existing : corridors) byName.put(existing.name().toLowerCase(Locale.ROOT), existing);
        byName.put(corridor.name().toLowerCase(Locale.ROOT), corridor);
        return new BasePlan(
                id,
                name,
                dimension,
                anchor,
                radius,
                below,
                above,
                wood,
                roof,
                trim,
                facilities,
                List.copyOf(byName.values()),
                revision,
                manager,
                zones,
                routes,
                activity);
    }

    public BasePlan withStage(int stageNumber, Stage stage) {
        List<Facility> nextFacilities = new ArrayList<>(facilities.size());
        for (Facility facility : facilities) {
            nextFacilities.add(BaseStages.stageOf(facility) == stageNumber ? facility.withStage(stage) : facility);
        }
        List<Corridor> nextCorridors = new ArrayList<>(corridors.size());
        for (Corridor corridor : corridors) {
            nextCorridors.add(BaseStages.stageOf(corridor) == stageNumber ? corridor.withStage(stage) : corridor);
        }
        return new BasePlan(
                id,
                name,
                dimension,
                anchor,
                radius,
                below,
                above,
                wood,
                roof,
                trim,
                nextFacilities,
                nextCorridors,
                revision,
                manager,
                zones,
                routes,
                activity);
    }

    public BasePlan withIdentity(long nextId, long nextRevision) {
        return new BasePlan(
                nextId,
                name,
                dimension,
                anchor,
                radius,
                below,
                above,
                wood,
                roof,
                trim,
                facilities,
                corridors,
                nextRevision,
                manager,
                zones,
                routes,
                activity);
    }

    public BasePlan withStyle(String nextWood, String nextRoof, String nextTrim) {
        return new BasePlan(
                id,
                name,
                dimension,
                anchor,
                radius,
                below,
                above,
                nextWood,
                nextRoof,
                nextTrim,
                facilities,
                corridors,
                revision,
                manager,
                zones,
                routes,
                activity);
    }
}
