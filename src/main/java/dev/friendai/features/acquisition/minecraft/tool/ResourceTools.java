package dev.friendai.features.acquisition.minecraft.tool;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.friendai.agent.tools.Cost;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.agent.tools.ToolMeta;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.SchemaBuilder;
import dev.friendai.execution.tool.Tool;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.acquisition.SearchScope;
import dev.friendai.features.acquisition.minecraft.ResourceSearchTaskFactory;
import dev.friendai.features.acquisition.minecraft.search.ResourceResolver;
import dev.friendai.features.acquisition.minecraft.search.SearchTargets;
import dev.friendai.features.acquisition.minecraft.task.ExploreEndCityTask;
import dev.friendai.features.acquisition.minecraft.task.ExploreOceanMonumentTask;
import dev.friendai.features.acquisition.minecraft.task.SearchResourceCheckpoints;
import dev.friendai.features.acquisition.minecraft.task.SearchResourceTask;
import dev.friendai.features.knowledge.ResourceKnowledgeText;
import dev.friendai.features.knowledge.ResourceQuery;
import dev.friendai.features.knowledge.minecraft.LandmarkScanner;
import dev.friendai.features.knowledge.search.ResourceSearchProfile;
import dev.friendai.features.knowledge.search.SearchHint;
import dev.friendai.features.knowledge.search.SearchPlanner;
import dev.friendai.features.knowledge.search.TargetKind;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.server.execution.tools.FeatureToolContributor;
import dev.friendai.server.execution.tools.FeatureToolRegistry;
import dev.friendai.server.execution.tools.TaskToolDefinition;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;

/** Bounded queries over the owner's remembered resource evidence. */
public final class ResourceTools implements FeatureToolContributor {
    private static final Gson GSON = new Gson();
    private static final int DEFAULT_LIMIT = 3;
    private static final int MAX_DISTANCE = 30_000_000;
    private final ResourceSearchTaskFactory taskFactory;

    public ResourceTools(ResourceSearchTaskFactory taskFactory) {
        this.taskFactory = taskFactory;
    }

    @Override
    public void register(FeatureToolRegistry registry) {
        JsonObject searchSchema = SchemaBuilder.object()
                .string("resource", "Block, block tag or item to search for")
                .enumeration("strategy", "Permitted search strategy", "auto", "surface", "cave", "mine")
                .enumeration("scope", "Search budget", "local", "expedition")
                .enumeration("heading", "Initial compass heading", "north", "east", "south", "west")
                .required("resource")
                .build();
        registerSearchTask(
                registry,
                "search_resource",
                "Search for a resource using bounded, resource-specific strategies. #minecraft:logs, "
                        + "#minecraft:planks, oak_planks and stick resolve to wood and use a surface search; the "
                        + "companion inspects its surroundings before travelling. Unknown locations are not assumed.",
                searchSchema,
                (companion, args) -> {
                    String resource = args.get("resource").getAsString();
                    SearchTargets.Resolution resolved = SearchTargets.resolve(context(companion), "resource", resource);
                    if (!resolved.ok()) throw new IllegalArgumentException(resolved.error());
                    validateStrategy(companion, resolved.kind(), strategy(args));
                    return taskFactory.create(null, resource, strategy(args), scope(args), heading(args), null);
                },
                (companion, caller, args) -> callerSearch(companion, caller, args, taskFactory));

        JsonObject targetSchema = SchemaBuilder.object()
                .enumeration("kind", "What to find", "resource", "structure", "biome", "entity", "place")
                .string("target", "Block id/tag or item for resource; structure id; biome id; entity id; place name")
                .enumeration("strategy", "Permitted search strategy", "auto", "surface", "cave", "mine")
                .enumeration("scope", "Search budget", "local", "expedition")
                .enumeration("heading", "Initial compass heading", "north", "east", "south", "west")
                .required("kind", "target")
                .build();
        registerSearchTask(
                registry,
                "find_target",
                "Find anything, not only materials: a block family or item source (resource), a generated "
                        + "structure (village, fortress, monument, ancient_city, stronghold, trial_chambers, mineshaft, "
                        + "ruined_portal, ...), a biome, a living entity, or a place from your place book. Uses visible "
                        + "evidence and a bounded local or expedition budget; it never assumes an unseen location.",
                targetSchema,
                (companion, args) -> {
                    SearchTargets.Resolution resolved = SearchTargets.resolve(
                            context(companion),
                            args.get("kind").getAsString(),
                            args.get("target").getAsString());
                    if (!resolved.ok()) throw new IllegalArgumentException(resolved.error());
                    validateStrategy(companion, resolved.kind(), strategy(args));
                    return taskFactory.create(resolved.kind(), null, strategy(args), scope(args), heading(args), null);
                },
                (companion, caller, args) -> callerFindTarget(companion, caller, args, taskFactory));

        JsonObject structureSchema = SchemaBuilder.object()
                .string(
                        "structure",
                        "Structure id, such as village, pillager_outpost, stronghold, "
                                + "nether_fortress, bastion_remnant, ancient_city or trial_chambers")
                .enumeration("scope", "Search budget", "local", "expedition")
                .enumeration("heading", "Initial compass heading", "north", "east", "south", "west")
                .required("structure")
                .build();
        registerSearchTask(
                registry,
                "find_structure",
                "Find a generated structure by its visible marker blocks: village, pillager outpost, stronghold, "
                        + "nether fortress, bastion, ancient city or trial chamber. The result names the evidence and "
                        + "the budget spent; an unseen structure is never reported as found.",
                structureSchema,
                (companion, args) -> structureTask(companion, null, args, taskFactory),
                (companion, caller, args) -> callerStructure(companion, caller, args, taskFactory));
        registerSearchTask(
                registry,
                "search_structure",
                "Travel to a verified structure instance after find_structure, or start the same bounded search "
                        + "when the instance is not yet known. It never assumes an unseen location.",
                structureSchema,
                (companion, args) -> structureTask(companion, null, args, taskFactory),
                (companion, caller, args) -> callerStructure(companion, caller, args, taskFactory));

        registerTool(
                registry,
                "search_hint",
                "Steer the next search without naming a waypoint: a direction, landmark, biome or rough area with "
                        + "one line of evidence. The engine validates it (loaded, on land, not inside a protected "
                        + "place) and only adds a bounded bonus to matching frontiers; it expires in about two "
                        + "minutes. Use look_around or survey_area first, and never use it as a movement command.",
                SchemaBuilder.object()
                        .enumeration("direction", "Compass direction", "north", "east", "south", "west")
                        .string("landmark", "Landmark you saw, such as a village bell")
                        .string("biome", "Biome id, such as minecraft:forest")
                        .integer("x", "Rough area x", -30_000_000, 30_000_000)
                        .integer("z", "Rough area z", -30_000_000, 30_000_000)
                        .integer("radius", "Rough area radius in blocks", 8, 2_048)
                        .string("reason", "One-line evidence for this hint")
                        .bool("clear", "Clear the current hint instead of setting one")
                        .build(),
                AccessLevel.TRUSTED,
                (companion, caller, args) -> hint(companion, args));
        registerTool(
                registry,
                "known_resources",
                "Query remembered resource sites for a block, block tag or item source. Results are historical evidence "
                        + "in the current dimension; they are not a guarantee that blocks or inventory remain there.",
                SchemaBuilder.object()
                        .string("resource", "Block id, block tag such as #minecraft:ores, or item id")
                        .integer("max_distance", "Maximum straight-line distance in blocks", 1, MAX_DISTANCE)
                        .integer("limit", "Requested maximum sites (1-20)", 1, 20)
                        .integer("x", "Original seat X")
                        .integer("y", "Original seat Y")
                        .integer("z", "Original seat Z")
                        .string("box", "Optional inclusive box \"x1,y1,z1,x2,y2,z2\" filtering results")
                        .bool("include_stale", "Include stale and depleted historical sites (default true)")
                        .required("resource")
                        .build(),
                AccessLevel.TRUSTED,
                (companion, caller, args) -> query(companion, args));
        registry.registerTask(new TaskToolDefinition(
                        "explore_ocean_monument",
                        "Travel to a remembered ocean monument, verify its markers, dive with water breathing and "
                                + "bring back the requested item from its containers, retreating to a safe exit when "
                                + "breath, health or the way back runs out.",
                        SchemaBuilder.object()
                                .string("item", "Item id to bring back from the monument")
                                .integer("count", "How many to bring back", 1, 64)
                                .required("item")
                                .build(),
                        (companion, args) -> monument(args),
                        (companion, caller, args) -> monument(args),
                        true,
                        AccessLevel.OWNER,
                        TaskToolDefinition.QueueTraits.DEFAULT,
                        true,
                        true,
                        metadata("explore_ocean_monument"))
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.NEEDS_PROGRESS));
        registry.registerTask(new TaskToolDefinition(
                        "explore_end_city",
                        "Travel to a verified End city or End ship (use an available End gateway when needed), "
                                + "collect the requested item from its real container and return to safe outer-island "
                                + "ground; city and ship are separate verified structures.",
                        SchemaBuilder.object()
                                .enumeration("structure", "Verified structure to visit", "end_city", "end_ship")
                                .string("item", "Item id to bring back from the structure")
                                .integer("count", "How many to bring back", 1, 64)
                                .required("structure", "item")
                                .build(),
                        (companion, args) -> endCity(args),
                        (companion, caller, args) -> endCity(args),
                        true,
                        AccessLevel.OWNER,
                        TaskToolDefinition.QueueTraits.DEFAULT,
                        true,
                        true,
                        metadata("explore_end_city"))
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.NEEDS_PROGRESS));
    }

    private static Task endCity(JsonObject args) {
        int count = args.has("count") && !args.get("count").isJsonNull()
                ? args.get("count").getAsInt()
                : 1;
        return new ExploreEndCityTask(
                args.get("structure").getAsString(), args.get("item").getAsString(), count);
    }

    private static Task monument(JsonObject args) {
        int count = args.has("count") && !args.get("count").isJsonNull()
                ? args.get("count").getAsInt()
                : 1;
        return new ExploreOceanMonumentTask(args.get("item").getAsString(), count);
    }

    private static Task structureTask(
            CompanionEntity companion, Caller caller, JsonObject args, ResourceSearchTaskFactory taskFactory) {
        String scope = args.has("scope") && !args.get("scope").isJsonNull()
                ? args.get("scope").getAsString()
                : "local";
        SearchTargets.Resolution resolved = SearchTargets.resolve(
                context(companion), "structure", args.get("structure").getAsString());
        if (!resolved.ok()) throw new IllegalArgumentException(resolved.error());
        return taskFactory.create(
                resolved.kind(),
                null,
                "auto",
                scope,
                args.has("heading") ? args.get("heading").getAsString() : null,
                caller);
    }

    /**
     * The requested search scope, authorized through the same {@link SearchScope} rule the acquisition tools use, so
     * every caller who asks for an expedition gets one refusal message wherever they ask.
     */
    private static String authorizedScope(CompanionEntity companion, Caller caller, JsonObject args) {
        String requested = args.has("scope") && !args.get("scope").isJsonNull()
                ? args.get("scope").getAsString()
                : SearchScope.LOCAL;
        return SearchScope.resolve(
                        requested,
                        caller.access() == AccessLevel.OWNER,
                        context(companion).resourceSearchSettings())
                .token();
    }

    private static Task callerStructure(
            CompanionEntity companion, Caller caller, JsonObject args, ResourceSearchTaskFactory taskFactory) {
        String scope = authorizedScope(companion, caller, args);
        return structureTask(companion, caller, args, taskFactory);
    }

    private static Task callerFindTarget(
            CompanionEntity companion, Caller caller, JsonObject args, ResourceSearchTaskFactory taskFactory) {
        String scope = authorizedScope(companion, caller, args);
        SearchTargets.Resolution resolved = SearchTargets.resolve(
                context(companion),
                args.get("kind").getAsString(),
                args.get("target").getAsString());
        if (!resolved.ok()) throw new IllegalArgumentException(resolved.error());
        validateStrategy(companion, resolved.kind(), strategy(args));
        return taskFactory.create(resolved.kind(), null, strategy(args), scope, heading(args), caller);
    }

    private static ToolResult hint(CompanionEntity companion, JsonObject args) {
        var owner = companion.ownerUuid();
        if (owner == null) return ToolResult.error("search hints need an owner");
        var taskContext = context(companion);
        long now = companion.level().getServer().overworld().getGameTime();
        if (args.has("clear") && args.get("clear").getAsBoolean()) {
            taskContext.searchHints().clear(owner);
            return ToolResult.ok("search hint cleared");
        }
        SearchPlanner.Heading direction = null;
        if (args.has("direction") && !args.get("direction").isJsonNull()) {
            direction = SearchPlanner.Heading.valueOf(
                    args.get("direction").getAsString().toUpperCase(java.util.Locale.ROOT));
        }
        String landmark = string(args, "landmark");
        String biome = string(args, "biome");
        if (biome != null) {
            Identifier biomeId = Identifier.tryParse(biome);
            if (biomeId == null
                    || !((ServerLevel) companion.level())
                            .registryAccess()
                            .lookupOrThrow(Registries.BIOME)
                            .containsKey(ResourceKey.create(Registries.BIOME, biomeId))) {
                return ToolResult.error("unknown biome: " + biome);
            }
            biome = biomeId.toString();
        }
        String reason = string(args, "reason");
        Pos origin = new Pos(
                companion.blockPosition().getX(),
                companion.blockPosition().getY(),
                companion.blockPosition().getZ());
        Pos area = args.has("x") && args.has("z")
                ? new Pos(args.get("x").getAsInt(), origin.y(), args.get("z").getAsInt())
                : null;
        boolean explicitRadius = args.has("radius");
        int areaRadius = explicitRadius ? args.get("radius").getAsInt() : 64;
        if (area == null && direction == null && landmark != null) {
            String needle = landmark.toLowerCase(java.util.Locale.ROOT);
            for (var seen : LandmarkScanner.scan((ServerLevel) companion.level(), companion.blockPosition())) {
                if (!seen.kind().toLowerCase(java.util.Locale.ROOT).contains(needle)
                        && !seen.block().toLowerCase(java.util.Locale.ROOT).contains(needle)) continue;
                String[] parts = seen.position().split(" ");
                if (parts.length == 3) {
                    try {
                        area = new Pos(
                                Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
                        if (!explicitRadius) areaRadius = 16;
                    } catch (NumberFormatException malformed) {
                        // A malformed landmark position is treated as not seen.
                    }
                }
                if (area != null) break;
            }
            if (area == null) {
                return ToolResult.error("no landmark matching '" + landmark + "' is in view; use look_around first");
            }
        }
        SearchHint hint;
        try {
            hint = SearchHint.create(direction, landmark, biome, area, areaRadius, reason, now);
        } catch (IllegalArgumentException invalid) {
            return ToolResult.error(invalid.getMessage());
        }
        Pos destination = area;
        if (destination == null && direction != null) {
            int d = 64;
            destination = switch (direction) {
                case NORTH -> new Pos(origin.x(), origin.y(), origin.z() - d);
                case EAST -> new Pos(origin.x() + d, origin.y(), origin.z());
                case SOUTH -> new Pos(origin.x(), origin.y(), origin.z() + d);
                case WEST -> new Pos(origin.x() - d, origin.y(), origin.z());
            };
        }
        if (destination != null) {
            ServerLevel level = (ServerLevel) companion.level();
            SearchHint.Validation validation = hint.validate(
                    new SearchHint.ValidationFacts(
                            level.hasChunkAt(new BlockPos(destination.x(), destination.y(), destination.z())),
                            SearchTargets.landAt(level, destination),
                            !SearchTargets.protectedAt(taskContext, destination),
                            SearchTargets.inWorld(level, destination)),
                    now);
            if (!validation.accepted()) return ToolResult.error("search hint rejected: " + validation.reason());
        }
        taskContext.searchHints().put(owner, hint);
        return ToolResult.ok("search hint set: " + hint.describe(now));
    }

    private static String strategy(JsonObject args) {
        return args.has("strategy") && !args.get("strategy").isJsonNull()
                ? args.get("strategy").getAsString()
                : "auto";
    }

    private static String scope(JsonObject args) {
        return args.has("scope") && !args.get("scope").isJsonNull()
                ? args.get("scope").getAsString()
                : "local";
    }

    private static String heading(JsonObject args) {
        return args.has("heading") && !args.get("heading").isJsonNull()
                ? args.get("heading").getAsString()
                : null;
    }

    /**
     * Rejects a strategy the target's profile does not allow before a task exists. The task keeps its own guard;
     * this boundary error names the allowed set so the model can correct the call instead of waiting for a failure.
     */
    private static void validateStrategy(CompanionEntity companion, TargetKind target, String requested) {
        if (requested == null || requested.isBlank() || requested.equalsIgnoreCase("auto")) return;
        ResourceSearchProfile.Strategy strategy;
        try {
            strategy = ResourceSearchProfile.Strategy.valueOf(requested.toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("unknown search strategy: " + requested);
        }
        if (!(target instanceof TargetKind.BlockFamily family)) {
            if (strategy != ResourceSearchProfile.Strategy.SURFACE) {
                throw new IllegalArgumentException("strategy " + requested.toLowerCase(java.util.Locale.ROOT)
                        + " applies to resource searches only; " + target.label() + " uses surface");
            }
            return;
        }
        String dimension = companion.level().dimension().identifier().toString();
        if (family.profile().allows(dimension, strategy)) return;
        String allowed = family.profile().strategies().stream()
                .map(value -> value.name().toLowerCase(java.util.Locale.ROOT))
                .sorted()
                .collect(java.util.stream.Collectors.joining(", "));
        String allowedText = allowed.isBlank() ? "none" : allowed;
        throw new IllegalArgumentException("strategy " + requested.toLowerCase(java.util.Locale.ROOT)
                + " is not available for " + target.label() + " in " + dimension + "; use one of: " + allowedText);
    }

    private static String string(JsonObject args, String field) {
        return args.has(field) && !args.get(field).isJsonNull()
                ? args.get(field).getAsString()
                : null;
    }

    private static Task callerSearch(
            CompanionEntity companion, Caller caller, JsonObject args, ResourceSearchTaskFactory taskFactory) {
        String scope = authorizedScope(companion, caller, args);
        String resource = args.get("resource").getAsString();
        SearchTargets.Resolution resolved = SearchTargets.resolve(context(companion), "resource", resource);
        if (!resolved.ok()) throw new IllegalArgumentException(resolved.error());
        validateStrategy(companion, resolved.kind(), strategy(args));
        return taskFactory.create(null, resource, strategy(args), scope, heading(args), caller);
    }

    private static ToolResult query(CompanionEntity companion, JsonObject args) {
        if (!(companion.level() instanceof ServerLevel level))
            return ToolResult.error("resource knowledge is unavailable");
        if (companion.ownerUuid() == null) return ToolResult.error("resource knowledge has no owner scope");
        String resource = args.get("resource").getAsString();
        ResourceResolver.Resolution resolution = ResourceResolver.resolve(level, resource);
        if (!resolution.executable() && resolution.reason().startsWith("unknown"))
            return ToolResult.error(resolution.reason());
        int limit =
                args.has("limit") ? Math.max(1, Math.min(20, args.get("limit").getAsInt())) : DEFAULT_LIMIT;
        int maxDistance = args.has("max_distance")
                ? Math.max(1, Math.min(MAX_DISTANCE, args.get("max_distance").getAsInt()))
                : MAX_DISTANCE;
        boolean includeStale =
                !args.has("include_stale") || args.get("include_stale").getAsBoolean();
        var origin = args.has("x") && args.has("y") && args.has("z")
                ? new BlockPos(
                        args.get("x").getAsInt(),
                        args.get("y").getAsInt(),
                        args.get("z").getAsInt())
                : companion.blockPosition();
        var book = context(companion).ownerKnowledge();
        ResourceQuery.Request request = new ResourceQuery.Request(
                resolution.blockIds(),
                level.dimension().identifier().toString(),
                new Pos(origin.getX(), origin.getY(), origin.getZ()),
                maxDistance,
                limit,
                includeStale);
        long now = level.getServer().overworld().getGameTime();
        var results = ResourceQuery.find(book, request, now);
        dev.friendai.features.inventory.minecraft.tool.ToolContract.Box filter =
                dev.friendai.features.inventory.minecraft.tool.ToolContract.parseBox(args);
        if (filter != null) {
            results = results.stream()
                    .filter(result -> {
                        var rep = result.site().representative();
                        return filter.contains(rep.x(), rep.y(), rep.z());
                    })
                    .toList();
        }
        JsonObject response = new JsonObject();
        response.addProperty("resource", resource);
        response.addProperty("scope", level.dimension().identifier().toString());
        response.addProperty("executable", resolution.executable());
        response.addProperty("coverage", resolution.coverage().name().toLowerCase(java.util.Locale.ROOT));
        response.addProperty("reason", resolution.reason());
        response.addProperty("summary", ResourceKnowledgeText.summary(results, 600));
        JsonArray sites = new JsonArray();
        for (ResourceQuery.Result result : results) {
            var site = result.site();
            JsonObject item = new JsonObject();
            item.addProperty("site_id", site.id());
            item.addProperty("family", site.family());
            item.addProperty("availability", site.availability().name().toLowerCase(java.util.Locale.ROOT));
            item.addProperty("historical_count", result.lastObservedBlocks());
            item.addProperty("age_ticks", result.ageTicks());
            item.addProperty("distance_blocks", result.distanceBlocks());
            item.addProperty("approximate", site.approximate());
            item.addProperty("route_status", site.routeStatus().name().toLowerCase(java.util.Locale.ROOT));
            item.add(
                    "position",
                    position(
                            site.representative().x(),
                            site.representative().y(),
                            site.representative().z()));
            item.add(
                    "approach",
                    position(
                            site.approach().x(),
                            site.approach().y(),
                            site.approach().z()));
            sites.add(item);
        }
        response.add("sites", sites);
        return ToolResult.ok(GSON.toJson(response));
    }

    private static JsonObject position(int x, int y, int z) {
        JsonObject position = new JsonObject();
        position.addProperty("x", x);
        position.addProperty("y", y);
        position.addProperty("z", z);
        return position;
    }

    private static TaskContext context(CompanionEntity companion) {
        return new TaskContext(companion, (ServerLevel) companion.level());
    }

    private void registerSearchTask(
            FeatureToolRegistry registry,
            String name,
            String description,
            JsonObject schema,
            TaskToolDefinition.Factory factory,
            TaskToolDefinition.CallerFactory callerFactory) {
        TaskToolDefinition definition = new TaskToolDefinition(
                        name,
                        description,
                        schema,
                        factory,
                        callerFactory,
                        true,
                        AccessLevel.TRUSTED,
                        TaskToolDefinition.QueueTraits.DEFAULT,
                        true,
                        true,
                        metadata(name))
                // A search only moves and looks; a repeat re-reads the live world and cannot spend anything.
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.REPEATABLE);
        // The four search tools all produce one task type, so its checkpoint decoder is contributed exactly once;
        // the registry rejects a second definition claiming the same type.
        if (SearchResourceTask.TYPE.equals(name)) {
            definition = definition.withCheckpoint(
                    SearchResourceTask.TYPE,
                    (state, context) -> SearchResourceCheckpoints.search(state, context, taskFactory));
        }
        registry.registerTask(definition);
    }

    private static void registerTool(
            FeatureToolRegistry registry,
            String name,
            String description,
            JsonObject schema,
            AccessLevel minAccess,
            ToolAction action) {
        registry.registerTool(
                new Tool<>() {
                    @Override
                    public String name() {
                        return name;
                    }

                    @Override
                    public String description() {
                        return description;
                    }

                    @Override
                    public JsonObject schema() {
                        return schema;
                    }

                    @Override
                    public AccessLevel minAccess() {
                        return minAccess;
                    }

                    @Override
                    public ToolResult execute(CompanionEntity companion, JsonObject args) {
                        return action.execute(companion, null, args);
                    }

                    @Override
                    public ToolResult execute(CompanionEntity companion, Caller caller, JsonObject args) {
                        return action.execute(companion, caller, args);
                    }
                },
                metadata(name));
    }

    private static ToolMeta metadata(String name) {
        return switch (name) {
            case "find_target" ->
                new ToolMeta(
                        name,
                        ToolGroup.INFO,
                        false,
                        "- Use find_target when the player asks to find something that is not a material: a village or other structure, a biome, a villager or animal, or a place you know.\n"
                                + "- A structure is found by seeing its marker blocks, never by assuming where one is; the result names the budget spent and why it stopped.",
                        java.util.List.of(),
                        Cost.LOW);
            case "find_structure", "search_structure" ->
                new ToolMeta(
                        name,
                        ToolGroup.INFO,
                        false,
                        "- Use " + name
                                + " when the player asks for a village, fortress, stronghold, bastion, ancient city or trial chamber. A structure is found by seeing its marker blocks, never by assuming where one is.",
                        java.util.List.of(),
                        Cost.LOW);
            case "search_hint" ->
                new ToolMeta(
                        name,
                        ToolGroup.INFO,
                        false,
                        "- Use search_hint only after look_around or survey_area gave you evidence: a direction, landmark, biome or rough area with one line of reason. It steers the next search; it never issues a waypoint, and a bad hint costs one leg.",
                        java.util.List.of(),
                        Cost.LOW);
            case "search_resource" ->
                new ToolMeta(
                        name,
                        ToolGroup.RESOURCE,
                        false,
                        "- Use search_resource when the material is not visible or remembered nearby: it runs a bounded trip that explores, inspects and returns, then reports what it found and where. Use find_blocks for the question alone and known_resources for remembered sites. Taking the material is a separate mine_blocks, excavate or obtain_item call.",
                        java.util.List.of(),
                        Cost.HIGH);
            case "known_resources" ->
                new ToolMeta(
                        name,
                        ToolGroup.RESOURCE,
                        false,
                        "- Use known_resources to list what you already remember about a material and where it was seen: read-only, no travel. Use find_blocks for the nearest visible or remembered blocks and search_resource to go looking when nothing is known.",
                        java.util.List.of(),
                        Cost.HIGH);
            case "explore_end_city" ->
                new ToolMeta(
                        name,
                        ToolGroup.RESOURCE,
                        false,
                        "- Use explore_end_city after find_structure found an End city or ship: it uses an End gateway when present, reaches the verified structure, collects the named item from real containers and returns to safe outer-island ground.",
                        java.util.List.of(),
                        Cost.HIGH);
            case "explore_ocean_monument" ->
                new ToolMeta(
                        name,
                        ToolGroup.RESOURCE,
                        false,
                        "- Use explore_ocean_monument after find_structure found an ocean monument: it reaches the remembered place, dives with water breathing, brings back the named item from its containers and returns to a safe exit, retreating when air or health runs out.",
                        java.util.List.of(),
                        Cost.HIGH);
            default -> new ToolMeta(name, ToolGroup.RESOURCE, false, "", java.util.List.of(), Cost.HIGH);
        };
    }

    @FunctionalInterface
    private interface ToolAction {
        ToolResult execute(CompanionEntity companion, Caller caller, JsonObject args);
    }
}
