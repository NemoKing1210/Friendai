package dev.friendai.features.construction.minecraft.tool;

import com.google.gson.JsonObject;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.SchemaBuilder;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.construction.base.BasePlan;
import dev.friendai.features.construction.minecraft.base.BaseService;
import dev.friendai.features.construction.minecraft.base.RenovationService;
import dev.friendai.features.construction.minecraft.task.BuildTask;
import dev.friendai.features.places.minecraft.PlaceService;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.server.execution.tools.FeatureToolContributor;
import dev.friendai.server.execution.tools.FeatureToolRegistry;
import dev.friendai.task.interact.RenovationTask;
import java.util.List;
import java.util.Set;

/** Base planning: propose a coherent site, inspect its stages and build one stage at a time. */
public final class BaseTools implements FeatureToolContributor {
    private final BaseService service;
    private final RenovationService renovations;
    private final PlaceService places;

    public BaseTools(PlaceService places, BuildTask.ObtainFactory obtainFactory) {
        this.places = places;
        this.service = new BaseService(places, obtainFactory);
        this.renovations = new RenovationService(places);
    }

    @Override
    public void register(FeatureToolRegistry registry) {
        ConstructionToolSupport.registerTool(
                registry,
                ToolGroup.BLUEPRINT,
                "plan_base",
                "Plan a coherent survival base inside a bounded territory: a furnished lit home, a farm near water, "
                        + "a safe mine entrance and connected road corridors. Reuses suitable existing facilities and "
                        + "refuses overlapping, blocked or protected sites.",
                planSchema(),
                (companion, args) -> {
                    BaseService.Planned planned = service.planWithOptions(companion, args);
                    return ToolResult.ok(service.summary(planned.plan()) + service.optionsText(planned.options()));
                });
        ConstructionToolSupport.registerTool(
                registry,
                ToolGroup.BLUEPRINT,
                "preview_base",
                "Show a planned base's facilities, style, road corridors, material estimate and next stage before "
                        + "building anything.",
                nameSchema(),
                (companion, args) -> ToolResult.ok(
                        service.find(companion, args).map(service::summary).orElse("no base plan found")));
        ConstructionToolSupport.registerTool(
                registry,
                ToolGroup.BLUEPRINT,
                "inspect_base",
                "Inspect the current base plan: planned and verified facilities, corridors, materials and next stage.",
                nameSchema(),
                (companion, args) -> ToolResult.ok(
                        service.find(companion, args).map(service::summary).orElse("no base plan found")));
        ConstructionToolSupport.registerTool(
                registry,
                ToolGroup.BLUEPRINT,
                "preview_renovation",
                "Preview expanding an occupied base workshop or storage room: list removed cells, containers that "
                        + "must move and their eligible replacement destinations, and the route that stays usable "
                        + "before anything is changed.",
                renovationSchema(),
                (companion, args) -> ToolResult.ok(renovations.previewText(renovations.prepare(companion, args))));
        ConstructionToolSupport.registerTool(
                registry,
                ToolGroup.BLUEPRINT,
                "manage_base",
                "Manage named base territories: list or inspect bases, rename, expand, assign a manager, mark "
                        + "bounded land-use zones, record routes between outposts, and pause or resume activities.",
                manageSchema(),
                (companion, args) -> manage(companion, args));
        ConstructionToolSupport.registerTask(
                registry,
                ToolGroup.BLUEPRINT,
                "build_base",
                "Build one stage of the planned base with the existing build task: stage 1 is the furnished lit home, "
                        + "stage 2 the farm, stage 3 the mine entrance and stage 4 roads and decoration. Resumes from "
                        + "verified world progress and marks the stage verified only after every part succeeds.",
                buildSchema(),
                (companion, args) -> service.build(companion, args),
                true);
        ConstructionToolSupport.registerTask(
                registry,
                ToolGroup.BLUEPRINT,
                "renovate_base",
                "Expand an occupied base workshop or storage room while preserving belongings and access: move "
                        + "every required container through ordinary container interactions, verify each source is "
                        + "empty, then remove only the verified empty sources.",
                renovationSchema(),
                (companion, args) -> renovations.apply(companion, args),
                true,
                "renovate_base",
                (state, context) -> RenovationTask.restore(state.data(), context));
    }

    private static JsonObject planSchema() {
        return SchemaBuilder.object()
                .string("name", "Base name; defaults to base")
                .integer("radius", "Territory radius in blocks (4-512)", 4, 512)
                .integer("x", "Territory center x; omit to use your position")
                .integer("y", "Territory center y; omit to use the surface")
                .integer("z", "Territory center z; omit to use your position")
                .integer("below", "How far below the anchor the territory reaches", 0, 512)
                .integer("above", "How far above the anchor the territory reaches", 0, 512)
                .string("wood", "Wood family or block id for the base style")
                .string("roof", "Roof block id for the base style")
                .string("trim", "Frame or trim block id for the base style")
                .bool("farm", "Include a farm near water (default true)")
                .bool("mine", "Include a safe mine entrance (default true)")
                .bool("roads", "Reserve connected road corridors (default true)")
                .integer("variant", "Layout option to select: 0 for the leading option, 1 for the alternative", 0, 1)
                .build();
    }

    private static JsonObject manageSchema() {
        return SchemaBuilder.object()
                .enumeration(
                        "action",
                        "Management action",
                        "list",
                        "inspect",
                        "rename",
                        "expand",
                        "assign_manager",
                        "zone_add",
                        "zone_remove",
                        "route_add",
                        "route_remove",
                        "pause",
                        "resume")
                .string("base", "Base name; omit for the current base")
                .string("new_name", "New base name")
                .integer("amount", "Blocks to expand the territory, or negative to shrink", -256, 256)
                .string("manager", "Companion name or UUID to assign; empty clears")
                .string("zone", "Zone name")
                .string("zone_box", "Zone corners as \"x1 y1 z1 x2 y2 z2\"")
                .string("allowed", "Comma-separated permitted activities, or preserve")
                .string("route", "Route name")
                .string("route_from", "Route start as \"dimension:x y z\" (dimension optional)")
                .string("route_to", "Route end as \"dimension:x y z\" (dimension optional)")
                .string("activities", "Comma-separated activities to pause or resume, like construction,farming")
                .string("limits", "Optional budget,max_workers,travel_limit comma list; 0 means no limit")
                .required("action")
                .build();
    }

    private ToolResult manage(CompanionEntity companion, JsonObject args) {
        try {
            var book = places.book(companion);
            String action = args.get("action").getAsString();
            if (action.equals("list")) {
                if (book.bases().isEmpty()) return ToolResult.ok("no bases recorded");
                StringBuilder text = new StringBuilder();
                for (BasePlan b : book.bases()) {
                    text.append(b.name())
                            .append(" [")
                            .append(b.dimension())
                            .append("] at ")
                            .append(b.anchor().x())
                            .append(' ')
                            .append(b.anchor().y())
                            .append(' ')
                            .append(b.anchor().z())
                            .append(" radius ")
                            .append(b.radius())
                            .append(" manager ")
                            .append(b.manager().isBlank() ? "none" : b.manager())
                            .append('\n');
                }
                return ToolResult.ok(text.toString().strip());
            }
            String baseName = args.has("base") ? args.get("base").getAsString() : "";
            BasePlan plan = baseName.isBlank()
                    ? service.find(companion, args)
                            .orElseThrow(() -> new IllegalArgumentException("no base plan found"))
                    : book.base(
                                    baseName,
                                    companion.level().dimension().identifier().toString())
                            .or(() -> book.bases().stream()
                                    .filter(b -> b.name().equalsIgnoreCase(baseName.strip()))
                                    .findFirst())
                            .orElseThrow(() -> new IllegalArgumentException("no base named " + baseName));
            if (action.equals("inspect")) {
                return ToolResult.ok(service.summary(plan) + "\n" + describeExtras(plan));
            }
            BasePlan next = switch (action) {
                case "rename" -> plan.withName(requireText(args, "new_name"));
                case "expand" -> expanded(companion, book, plan, requireInt(args, "amount"));
                case "assign_manager" ->
                    plan.withManager(
                            args.has("manager") && !args.get("manager").isJsonNull()
                                    ? args.get("manager").getAsString()
                                    : "");
                case "zone_add" ->
                    plan.withZone(
                            new BasePlan.Zone(
                                    requireText(args, "zone"),
                                    new Pos(requireInt(args, "x1"), requireInt(args, "y1"), requireInt(args, "z1")),
                                    new Pos(requireInt(args, "x2"), requireInt(args, "y2"), requireInt(args, "z2")),
                                    allowed(args)),
                            false);
                case "zone_remove" ->
                    plan.withZone(
                            new BasePlan.Zone(requireText(args, "zone"), new Pos(0, 0, 0), new Pos(0, 0, 0), Set.of()),
                            true);
                case "route_add" ->
                    plan.withRoute(
                            new BasePlan.Route(
                                    requireText(args, "route"),
                                    companion.level().dimension().identifier().toString(),
                                    new Pos(
                                            requireInt(args, "from_x"),
                                            requireInt(args, "from_y"),
                                            requireInt(args, "from_z")),
                                    args.has("to_dimension")
                                            ? args.get("to_dimension").getAsString()
                                            : companion
                                                    .level()
                                                    .dimension()
                                                    .identifier()
                                                    .toString(),
                                    new Pos(
                                            requireInt(args, "to_x"),
                                            requireInt(args, "to_y"),
                                            requireInt(args, "to_z")),
                                    List.of(),
                                    false),
                            false);
                case "route_remove" ->
                    plan.withRoute(
                            new BasePlan.Route(
                                    "x",
                                    "minecraft:overworld",
                                    new Pos(0, 0, 0),
                                    "minecraft:overworld",
                                    new Pos(0, 0, 0),
                                    List.of(),
                                    false),
                            true);
                case "pause", "resume" -> {
                    BasePlan.ActivityPolicy policy = plan.activity();
                    String raw =
                            args.has("activities") && !args.get("activities").isJsonNull()
                                    ? args.get("activities").getAsString()
                                    : "construction,gathering,mining,farming,animal_care,delivery,maintenance";
                    for (String activity : raw.split(",")) {
                        String key = activity.strip().toLowerCase(java.util.Locale.ROOT);
                        if (!key.isEmpty()) policy = policy.withPaused(key, action.equals("pause"));
                    }
                    if (args.has("budget")) {
                        policy = new BasePlan.ActivityPolicy(
                                policy.paused(), requireInt(args, "budget"), policy.maxWorkers(), policy.travelLimit());
                    }
                    if (args.has("max_workers")) {
                        policy = new BasePlan.ActivityPolicy(
                                policy.paused(),
                                policy.budget(),
                                requireInt(args, "max_workers"),
                                policy.travelLimit());
                    }
                    if (args.has("travel_limit")) {
                        policy = new BasePlan.ActivityPolicy(
                                policy.paused(),
                                policy.budget(),
                                policy.maxWorkers(),
                                requireInt(args, "travel_limit"));
                    }
                    yield plan.withActivity(policy);
                }
                default -> throw new IllegalArgumentException("unknown manage_base action: " + action);
            };
            // Validate the route/zones names before persisting: replacement helpers use the actual name for remove.
            if (action.equals("zone_remove") || action.equals("route_remove")) {
                // withZone/withRoute need the real name key; rebuild from current plan without the named entry.
                next = switch (action) {
                    case "zone_remove" ->
                        plan.withZone(
                                new BasePlan.Zone(
                                        requireText(args, "zone"), new Pos(0, 0, 0), new Pos(0, 0, 0), Set.of()),
                                true);
                    default ->
                        plan.withRoute(
                                new BasePlan.Route(
                                        requireText(args, "route"),
                                        "minecraft:overworld",
                                        new Pos(0, 0, 0),
                                        "minecraft:overworld",
                                        new Pos(0, 0, 0),
                                        List.of(),
                                        false),
                                true);
                };
            }
            BasePlan stored = book.rememberBase(next, companion.level().getGameTime());
            return ToolResult.ok("base " + stored.name() + " updated: " + describeExtras(stored));
        } catch (IllegalArgumentException rejected) {
            return ToolResult.error(rejected.getMessage());
        }
    }

    private BasePlan expanded(
            CompanionEntity companion, dev.friendai.features.places.PlaceRegistry book, BasePlan plan, int amount) {
        int nextRadius = plan.radius() + amount;
        if (nextRadius < 4 || nextRadius > 512) {
            throw new IllegalArgumentException("the base radius must stay between 4 and 512 blocks");
        }
        String dimension = plan.dimension();
        for (BasePlan other : book.bases()) {
            if (other.id() == plan.id() || !other.dimension().equals(dimension)) continue;
            long reach = (long) nextRadius + other.radius();
            long dx = Math.abs((long) plan.anchor().x() - other.anchor().x());
            long dz = Math.abs((long) plan.anchor().z() - other.anchor().z());
            if (dx <= reach && dz <= reach) {
                throw new IllegalArgumentException("expanding " + plan.name() + " would overlap base " + other.name());
            }
        }
        return plan.withRadius(nextRadius);
    }

    private String describeExtras(BasePlan plan) {
        StringBuilder text = new StringBuilder();
        text.append("manager: ").append(plan.manager().isBlank() ? "none" : plan.manager());
        text.append("\npaused: ")
                .append(
                        plan.activity().paused().isEmpty()
                                ? "none"
                                : String.join(",", plan.activity().paused()));
        text.append("\nzones:");
        for (BasePlan.Zone zone : plan.zones()) {
            text.append("\n  ")
                    .append(zone.name())
                    .append(' ')
                    .append(zone.min().x())
                    .append(' ')
                    .append(zone.min().y())
                    .append(' ')
                    .append(zone.min().z())
                    .append("..")
                    .append(zone.max().x())
                    .append(' ')
                    .append(zone.max().y())
                    .append(' ')
                    .append(zone.max().z())
                    .append(" allowed=")
                    .append(zone.allowed().isEmpty() ? "preserve" : String.join(",", zone.allowed()));
        }
        if (plan.zones().isEmpty()) text.append(" none");
        text.append("\nroutes:");
        for (BasePlan.Route route : plan.routes()) {
            text.append("\n  ")
                    .append(route.name())
                    .append(' ')
                    .append(route.fromDimension())
                    .append(' ')
                    .append(route.from().x())
                    .append(' ')
                    .append(route.from().y())
                    .append(' ')
                    .append(route.from().z())
                    .append(" -> ")
                    .append(route.toDimension())
                    .append(' ')
                    .append(route.to().x())
                    .append(' ')
                    .append(route.to().y())
                    .append(' ')
                    .append(route.to().z());
        }
        if (plan.routes().isEmpty()) text.append(" none");
        return text.toString();
    }

    private static String requireText(JsonObject args, String field) {
        if (!args.has(field)
                || args.get(field).isJsonNull()
                || args.get(field).getAsString().isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
        return args.get(field).getAsString();
    }

    private record RouteEnd(String dimension, Pos pos) {}

    private static RouteEnd routeEnd(String raw, String fallbackDimension) {
        String text = raw.strip();
        String dimension = fallbackDimension;
        int colon = text.indexOf(':');
        if (colon > 0) {
            String candidate = text.substring(0, colon).strip();
            if (candidate.equals("minecraft") || candidate.contains(":") || !candidate.contains(" ")) {
                dimension = candidate;
                text = text.substring(colon + 1).strip();
            }
        }
        int[] v = ints(text, 3, "route endpoint");
        return new RouteEnd(dimension, new Pos(v[0], v[1], v[2]));
    }

    private static int[] ints(String raw, int count, String field) {
        String[] parts = raw.strip().split("[\\s,]+");
        if (parts.length != count) {
            throw new IllegalArgumentException(field + " needs " + count + " integers");
        }
        int[] values = new int[count];
        for (int i = 0; i < count; i++) {
            try {
                values[i] = Integer.parseInt(parts[i]);
            } catch (NumberFormatException bad) {
                throw new IllegalArgumentException(field + " needs integers");
            }
        }
        return values;
    }

    private static int requireInt(JsonObject args, String field) {
        if (!args.has(field) || args.get(field).isJsonNull()) {
            throw new IllegalArgumentException(field + " is required");
        }
        return args.get(field).getAsInt();
    }

    private static Set<String> allowed(JsonObject args) {
        if (!args.has("allowed") || args.get("allowed").isJsonNull()) return Set.of();
        String raw = args.get("allowed").getAsString();
        if (raw.isBlank() || raw.strip().equalsIgnoreCase("preserve")) return Set.of();
        Set<String> values = new java.util.LinkedHashSet<>();
        for (String part : raw.split(",")) {
            String key = part.strip().toLowerCase(java.util.Locale.ROOT);
            if (key.equals("all") || key.equals("*")) {
                values.add("*");
            } else if (!key.isEmpty()) values.add(key);
        }
        return values;
    }

    private static JsonObject nameSchema() {
        return SchemaBuilder.object()
                .string("name", "Base name; omit for the current base")
                .build();
    }

    private static JsonObject renovationSchema() {
        return SchemaBuilder.object()
                .string("name", "Base name; omit for the current base")
                .string("facility", "Facility name or kind (workshop or storage); omit for the workshop")
                .integer("width", "New facility width; omit to expand the current width", 1, 64)
                .integer("depth", "New facility depth; omit to expand the current depth", 1, 64)
                .integer("expand", "Blocks added to both width and depth when width/depth are omitted", 1, 16)
                .integer("shiftX", "Shift the proposed footprint along x", -16, 16)
                .integer("shiftZ", "Shift the proposed footprint along z", -16, 16)
                .build();
    }

    private static JsonObject buildSchema() {
        return SchemaBuilder.object()
                .string("name", "Base name; omit for the current base")
                .integer("stage", "Stage to build: 1 home, 2 farm, 3 mine, 4 roads; omit for the next stage", 1, 4)
                .build();
    }
}
