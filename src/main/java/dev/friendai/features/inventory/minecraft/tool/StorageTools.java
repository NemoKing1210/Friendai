package dev.friendai.features.inventory.minecraft.tool;

import com.google.gson.JsonObject;
import dev.friendai.agent.tools.Cost;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.agent.tools.ToolMeta;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.SchemaBuilder;
import dev.friendai.execution.tool.Tool;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.inventory.minecraft.storage.StorageAccess;
import dev.friendai.features.inventory.minecraft.task.CheckContainerTask;
import dev.friendai.features.inventory.minecraft.task.DepositTask;
import dev.friendai.features.inventory.minecraft.task.MoveItemsCheckpoints;
import dev.friendai.features.inventory.minecraft.task.MoveItemsTask;
import dev.friendai.features.inventory.minecraft.task.SortChestsCheckpoints;
import dev.friendai.features.inventory.minecraft.task.SortChestsTask;
import dev.friendai.features.inventory.minecraft.task.StoreItemsTask;
import dev.friendai.features.inventory.minecraft.task.SweepContainersTask;
import dev.friendai.features.inventory.minecraft.task.TakeItemsTask;
import dev.friendai.features.inventory.minecraft.task.TransferItemsTask;
import dev.friendai.features.storage.StorageText;
import dev.friendai.features.storage.StoredCandidate;
import dev.friendai.server.execution.tools.FeatureToolContributor;
import dev.friendai.server.execution.tools.FeatureToolRegistry;
import dev.friendai.server.execution.tools.TaskToolDefinition;
import dev.friendai.task.interact.ContainerTour;
import dev.friendai.task.inventory.ItemMatcher;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;

/** Moving items between the companion's inventory, storage containers and remembered places. */
public final class StorageTools implements FeatureToolContributor {
    private static final int MAX_ROWS = 32;
    private static final JsonObject FIND_SCHEMA = SchemaBuilder.object()
            .string("item", "Item id like minecraft:iron_ingot, or a tag like #minecraft:planks")
            .integer("count", "At least this many in one container", 1, 2304)
            .bool("fresh_only", "Skip records older than the configured staleness limit")
            .required("item")
            .build();

    private final StorageAccess access;

    public StorageTools(StorageAccess access) {
        this.access = Objects.requireNonNull(access, "storage access");
    }

    @Override
    public void register(FeatureToolRegistry registry) {
        registry.registerTask(task(
                        "store_items",
                        "Put items from the companion's inventory into a chest, barrel or other storage container. Without item, stores everything. One call stores up to 2304 items: give item and count for two stacks instead of calling once per stack.",
                        SchemaBuilder.object()
                                .string("item", "Item id like minecraft:cobblestone, or a tag like #minecraft:planks")
                                .integer("count", "How many items to store", 1, 2304)
                                .integer("x", "Container X coordinate")
                                .integer("y", "Container Y coordinate")
                                .integer("z", "Container Z coordinate")
                                .bool("placed", "Use the nearest storage container you placed yourself")
                                .string(
                                        "container_entity",
                                        "UUID of a chest boat or chest minecart to use instead of block coordinates")
                                .bool("ender_chest", "Use your owner's own ender chest")
                                .build(),
                        (c, a) -> {
                            ItemMatcher matcher =
                                    a.has("item") && !a.get("item").isJsonNull()
                                            ? matcher(a.get("item").getAsString())
                                            : null;
                            int count = a.has("count") && !a.get("count").isJsonNull()
                                    ? a.get("count").getAsInt()
                                    : Integer.MAX_VALUE;
                            boolean placed = a.has("placed")
                                    && !a.get("placed").isJsonNull()
                                    && a.get("placed").getAsBoolean();
                            UUID entity = optionalUuid(a, "container_entity");
                            boolean ender = bool(a, "ender_chest");
                            requireOneEndpoint(a, entity, ender, "");
                            if (entity != null) return StoreItemsTask.forEntity(matcher, count, entity);
                            if (ender) return StoreItemsTask.forEnderChest(matcher, count);
                            return new StoreItemsTask(matcher, count, optionalPos(a), placed);
                        })
                // Items may already have left the bag before the save, so a reload asks the owner.
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.NEEDS_PROGRESS));
        registry.registerTask(task(
                        "take_items",
                        "Take items from a chest, barrel or other storage container into the companion's inventory."
                                + " With take_all=true it empties the container in one order, stopping honestly when"
                                + " the inventory is full.",
                        SchemaBuilder.object()
                                .string("item", "Item id like minecraft:iron_ingot, or a tag like #minecraft:planks")
                                .integer("count", "How many items to take", 1, 2304)
                                .bool("take_all", "Take every item from the container instead of one item kind")
                                .integer("x", "Container X coordinate")
                                .integer("y", "Container Y coordinate")
                                .integer("z", "Container Z coordinate")
                                .string(
                                        "container_entity",
                                        "UUID of a chest boat or chest minecart to use instead of block coordinates")
                                .bool("ender_chest", "Use your owner's own ender chest")
                                .build(),
                        (c, a) -> {
                            UUID entity = optionalUuid(a, "container_entity");
                            boolean ender = bool(a, "ender_chest");
                            requireOneEndpoint(a, entity, ender, "");
                            boolean takeAll = bool(a, "take_all");
                            if (!takeAll
                                    && (!a.has("item")
                                            || a.get("item").isJsonNull()
                                            || !a.has("count")
                                            || a.get("count").isJsonNull())) {
                                throw new IllegalArgumentException("give item and count, or take_all=true");
                            }
                            ItemMatcher matcher = takeAll
                                    ? ItemMatcher.any()
                                    : matcher(a.get("item").getAsString());
                            int count = takeAll ? 2304 : a.get("count").getAsInt();
                            if (entity != null) {
                                return TakeItemsTask.forEntity(matcher, count, entity);
                            }
                            if (ender) {
                                return TakeItemsTask.forEnderChest(matcher, count);
                            }
                            return new TakeItemsTask(matcher, count, optionalPos(a));
                        })
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.NEEDS_PROGRESS));
        registry.registerTask(task(
                        "sweep_structure_containers",
                        "Sweep the containers of a structure or bounded footprint at x, y, z: enumerate loaded containers within radius, open them in nearest-first order through the normal protected storage path, loot every eligible item, skip recently opened containers, and report per-container skips and final loot. Stops honestly when the inventory is full.",
                        SchemaBuilder.object()
                                .integer("x", "Structure center X coordinate")
                                .integer("y", "Structure center Y coordinate")
                                .integer("z", "Structure center Z coordinate")
                                .integer("radius", "Footprint radius in blocks", 4, 64)
                                .bool("loot", "Take the items; false only inspects (default true)")
                                .build(),
                        (c, a) -> {
                            int radius = a.has("radius") && !a.get("radius").isJsonNull()
                                    ? a.get("radius").getAsInt()
                                    : 16;
                            boolean loot = !a.has("loot")
                                    || a.get("loot").isJsonNull()
                                    || a.get("loot").getAsBoolean();
                            BlockPos anchor = optionalPos(a);
                            return SweepContainersTask.structure(
                                    anchor == null ? c.blockPosition() : anchor, radius, loot);
                        })
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.REPEATABLE));
        registry.registerTask(task(
                        "loot_containers",
                        "Loot the containers near the companion (bounded radius, nearest-first): opens each unchecked container through the protected storage path, takes every eligible item and stops when the inventory is full. Usable in free time.",
                        SchemaBuilder.object()
                                .integer("radius", "Search radius in blocks", 2, 16)
                                .bool("loot", "Take the items; false only inspects (default true)")
                                .build(),
                        (c, a) -> {
                            int radius = a.has("radius") && !a.get("radius").isJsonNull()
                                    ? a.get("radius").getAsInt()
                                    : 8;
                            boolean loot = !a.has("loot")
                                    || a.get("loot").isJsonNull()
                                    || a.get("loot").getAsBoolean();
                            return SweepContainersTask.nearby(c.blockPosition(), radius, loot);
                        })
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.REPEATABLE));
        registry.registerTask(task(
                        "check_container",
                        "Walk to a chest, barrel or other storage container and report what is inside.",
                        SchemaBuilder.object()
                                .integer("x", "Container X coordinate")
                                .integer("y", "Container Y coordinate")
                                .integer("z", "Container Z coordinate")
                                .string("container_entity", "UUID of a chest boat or chest minecart to inspect")
                                .bool("ender_chest", "Use your owner's own ender chest")
                                .build(),
                        (c, a) -> {
                            UUID entity = optionalUuid(a, "container_entity");
                            boolean ender = bool(a, "ender_chest");
                            requireOneEndpoint(a, entity, ender, "");
                            if (entity != null) return CheckContainerTask.forEntity(entity);
                            if (ender) return CheckContainerTask.forEnderChest();
                            return new CheckContainerTask(optionalPos(a));
                        })
                // Opening a container and reading it changes nothing, so the query may repeat after a reload.
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.REPEATABLE)
                .asCreativeSafe());
        registry.registerTask(task(
                        "check_containers",
                        "Open every chest, barrel and other storage container nearby that you have not looked into in"
                                + " the last five minutes and report what they hold. For five minutes after opening a"
                                + " container you still see changes inside it; after that what you remember may be"
                                + " out of date, and this looks again.",
                        SchemaBuilder.object()
                                .integer("radius", "How far around you to look, in blocks", 4, ContainerTour.RADIUS)
                                .build(),
                        (c, a) -> ContainerTour.around(
                                a.has("radius") && !a.get("radius").isJsonNull()
                                        ? a.get("radius").getAsInt()
                                        : ContainerTour.RADIUS))
                // Looking into containers only records what they hold.
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.REPEATABLE)
                .asCreativeSafe());
        registry.registerTask(task(
                        "deposit_items",
                        "Unload loot into the chests of a remembered storage place (or home), sorting like with like. Keeps the best tool of each kind, some food and building blocks, and the server's keep list.",
                        SchemaBuilder.object()
                                .string(
                                        "place",
                                        "Name of the storage place or home; the nearest storage place when omitted")
                                .build(),
                        (c, a) -> new DepositTask(
                                a.has("place") && !a.get("place").isJsonNull()
                                        ? a.get("place").getAsString()
                                        : null))
                // A deposit may already have emptied the bag into a chest before the save, so a reload asks the owner.
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.NEEDS_PROGRESS));
        TaskToolDefinition moveItems = new TaskToolDefinition(
                        "move_items",
                        "Move a known quantity of one item from one storage container to another in one call. Only the items "
                                + "withdrawn from the source reach the target; anything the target cannot hold goes back to "
                                + "the source and the result says how much did and did not arrive.",
                        SchemaBuilder.object()
                                .string("item", "Item id like minecraft:iron_ingot, or a tag like #minecraft:planks")
                                .integer("count", "How many items to move", 1, 2304)
                                .integer("from_x", "Source container X")
                                .integer("from_y", "Source container Y")
                                .integer("from_z", "Source container Z")
                                .integer("to_x", "Target container X")
                                .integer("to_y", "Target container Y")
                                .integer("to_z", "Target container Z")
                                .string("from_entity", "Source chest boat or chest minecart UUID")
                                .string("to_entity", "Target chest boat or chest minecart UUID")
                                .bool("from_ender_chest", "Use the owner's ender chest as the source")
                                .bool("to_ender_chest", "Use the owner's ender chest as the target")
                                .required("item", "count")
                                .build(),
                        (c, a) -> {
                            Endpoint from = endpoint(a, "from_", true);
                            Endpoint to = endpoint(a, "to_", true);
                            return new MoveItemsTask(
                                    matcher(a.get("item").getAsString()),
                                    a.get("count").getAsInt(),
                                    from.block(),
                                    to.block(),
                                    from.entity(),
                                    to.entity(),
                                    from.enderChest(),
                                    to.enderChest());
                        },
                        null,
                        true,
                        AccessLevel.TRUSTED,
                        TaskToolDefinition.QueueTraits.DEFAULT,
                        true,
                        false,
                        metadata("move_items"),
                        null,
                        null,
                        null)
                // Items may already have left the source before the save, so a reload asks the owner.
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.NEEDS_PROGRESS);
        registry.registerTask(moveItems.withCheckpoint("move_items", MoveItemsCheckpoints::move));
        registry.registerTask(task(
                        "transfer_items",
                        "Move one or more items (ids, #tags or an item list) from a source container to a target "
                                + "container, honouring a keep floor left in the source; preview reports the plan "
                                + "without moving anything.",
                        SchemaBuilder.object()
                                .string("item", "Item id or #tag")
                                .array("items", "Item ids or tags to move", ToolContract.selectorItemSchema(), 1, 32)
                                .enumeration("policy", "Match any or all selected items", "any", "all")
                                .integer("count", "Maximum pieces per item kind to move", 1, 2304)
                                .integer("keep", "Pieces of each item to leave in the source", 0, 2304)
                                .bool("all", "Move every matching piece above keep")
                                .bool("preview", "Report the plan without moving anything")
                                .integer("from_x", "Source X")
                                .integer("from_y", "Source Y")
                                .integer("from_z", "Source Z")
                                .integer("to_x", "Target X")
                                .integer("to_y", "Target Y")
                                .integer("to_z", "Target Z")
                                .bool("from_ender_chest", "Use the owner's ender chest as the source")
                                .bool("to_ender_chest", "Use the owner's ender chest as the target")
                                .build(),
                        (c, a) -> {
                            ItemSelectors.Selection selection = ItemSelectors.selection(a, "item");
                            Endpoint from = endpoint(a, "from_", true);
                            Endpoint to = endpoint(a, "to_", true);
                            return new TransferItemsTask(
                                    selection.candidates(),
                                    a.has("count") && !a.get("count").isJsonNull()
                                            ? a.get("count").getAsInt()
                                            : 2304,
                                    a.has("keep") && !a.get("keep").isJsonNull()
                                            ? a.get("keep").getAsInt()
                                            : 0,
                                    bool(a, "all"),
                                    from.block(),
                                    to.block(),
                                    null,
                                    null,
                                    from.enderChest(),
                                    to.enderChest(),
                                    bool(a, "preview"));
                        })
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.NEEDS_PROGRESS));
        registry.registerTask(task(
                        "sort_chests",
                        "Sort nearby ordinary chests and barrels by item kind using real transfers: merge partial"
                                + " stacks, move items to the deterministic group layout and report counts. Up to"
                                + " eight accessible containers within the radius are used; protected, foreign,"
                                + " locked, trapped or unreachable containers are skipped, and a blocked or full"
                                + " target is reported instead of looped on. Leftovers from the companion's bag are"
                                + " returned on stop, and a second call over the sorted chests moves nothing.",
                        SchemaBuilder.object()
                                .integer(
                                        "radius", "How far around you to sort, in blocks", 4, SortChestsTask.MAX_RADIUS)
                                .build(),
                        (c, a) -> new SortChestsTask(
                                a.has("radius") && !a.get("radius").isJsonNull()
                                        ? a.get("radius").getAsInt()
                                        : 8))
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.NEEDS_PROGRESS)
                .withCheckpoint(SortChestsTask.TYPE, SortChestsCheckpoints::sort));
        registry.registerTool(findStoredItem(access), metadata("find_stored_item"));
    }

    static Tool<CompanionEntity> findStoredItem(StorageAccess access) {
        return new Tool<>() {
            @Override
            public String name() {
                return "find_stored_item";
            }

            @Override
            public String description() {
                return "Report where you last saw an item in a container you opened, separating stock checked now"
                        + " from containers you only remember. Use it before take_items or store_items when you do not"
                        + " know which container holds the item; remembered stock is a lead, not a promise, so"
                        + " check_container first when it matters.";
            }

            @Override
            public JsonObject schema() {
                return FIND_SCHEMA;
            }

            @Override
            public ToolResult execute(CompanionEntity companion, JsonObject args) {
                String label = args.has("item") && !args.get("item").isJsonNull()
                        ? args.get("item").getAsString()
                        : "";
                Set<String> ids = access.itemIds(label);
                if (ids.isEmpty()) {
                    return ToolResult.error(StorageText.unknown(label));
                }
                int minCount = args.has("count") && !args.get("count").isJsonNull()
                        ? Math.max(1, args.get("count").getAsInt())
                        : 1;
                boolean freshOnly = args.has("fresh_only")
                        && !args.get("fresh_only").isJsonNull()
                        && args.get("fresh_only").getAsBoolean();
                List<StoredCandidate> all = access.find(companion, ids, minCount, access.nowTick(companion));
                if (all.isEmpty()) {
                    return ToolResult.ok(StorageText.noRecord(label));
                }
                List<StoredCandidate> rows = freshOnly
                        ? all.stream().filter(candidate -> !candidate.stale()).toList()
                        : all;
                if (rows.isEmpty()) {
                    return ToolResult.ok(StorageText.foundFreshOnly(label, all));
                }
                int verified = rows.stream()
                        .filter(StoredCandidate::verified)
                        .mapToInt(StoredCandidate::count)
                        .sum();
                int total = rows.stream().mapToInt(StoredCandidate::count).sum();
                List<StoredCandidate> capped = rows.size() > MAX_ROWS ? rows.subList(0, MAX_ROWS) : rows;
                return ToolResult.ok(StorageText.found(label, verified, total - verified, capped));
            }
        };
    }

    private static TaskToolDefinition task(
            String name, String description, JsonObject schema, TaskToolDefinition.Factory factory) {
        return new TaskToolDefinition(name, description, schema, factory, true, metadata(name));
    }

    private static ToolMeta metadata(String name) {
        if (name.equals("move_items")) {
            return new ToolMeta(name, ToolGroup.STORAGE, false, "", List.of(), Cost.MEDIUM);
        }
        if (name.equals("find_stored_item")) {
            return new ToolMeta(name, ToolGroup.STORAGE, false, "", List.of(), Cost.LOW);
        }
        if (name.equals("sort_chests")) {
            return new ToolMeta(
                    name,
                    ToolGroup.STORAGE,
                    false,
                    "- Use sort_chests when the owner asks to tidy nearby chests by kind; it only touches accessible"
                            + " ordinary containers within the radius and never opens protected or locked ones.",
                    List.of(),
                    Cost.HIGH);
        }
        if (name.equals("check_containers")) {
            return new ToolMeta(
                    name,
                    ToolGroup.STORAGE,
                    false,
                    "- When an item may be in the chests here but you have not looked in them for a while, use"
                            + " check_containers before deciding to craft, mine or hunt it.",
                    List.of(),
                    Cost.MEDIUM);
        }
        if (name.equals("transfer_items")) {
            return new ToolMeta(
                    name,
                    ToolGroup.STORAGE,
                    false,
                    "- Use transfer_items to move tags or several item kinds between two containers with an optional keep floor or preview.",
                    List.of(),
                    Cost.MEDIUM);
        }
        String hint = name.equals("store_items")
                ? "- When the player says to store it again in the container you placed, pass placed:true; it uses the nearest container from your placement record."
                : name.equals("deposit_items")
                        ? "- To unload loot at the base, use deposit_items with the storage place name; it keeps your tools and food. Use store_items only for one container or one item."
                        : "";
        return new ToolMeta(name, ToolGroup.STORAGE, false, hint, List.of(), Cost.MEDIUM);
    }

    private static ItemMatcher matcher(String idOrTag) {
        return ItemMatcher.parse(idOrTag)
                .orElseThrow(() -> new IllegalArgumentException("unknown item or tag: " + idOrTag));
    }

    private record Endpoint(BlockPos block, UUID entity, boolean enderChest) {}

    private static Endpoint endpoint(JsonObject args, String prefix, boolean required) {
        UUID entity = optionalUuid(args, prefix + "entity");
        boolean ender = bool(args, prefix + "ender_chest");
        boolean anyCoord = false;
        for (String axis : new String[] {"x", "y", "z"}) {
            if (args.has(prefix + axis) && !args.get(prefix + axis).isJsonNull()) anyCoord = true;
        }
        int kinds = (entity != null ? 1 : 0) + (ender ? 1 : 0) + (anyCoord ? 1 : 0);
        if (kinds > 1) {
            throw new IllegalArgumentException(
                    "name one " + prefix + "endpoint: coordinates, an entity or ender_chest");
        }
        BlockPos block = null;
        if (anyCoord) {
            int present = 0;
            for (String axis : new String[] {"x", "y", "z"}) {
                if (args.has(prefix + axis) && !args.get(prefix + axis).isJsonNull()) present++;
            }
            if (present != 3)
                throw new IllegalArgumentException(
                        "give all of " + prefix + "x, " + prefix + "y, " + prefix + "z or none");
            block = new BlockPos(
                    args.get(prefix + "x").getAsInt(),
                    args.get(prefix + "y").getAsInt(),
                    args.get(prefix + "z").getAsInt());
        }
        if (required && block == null && entity == null && !ender) {
            throw new IllegalArgumentException("give a " + prefix + "container position, entity or ender_chest");
        }
        return new Endpoint(block, entity, ender);
    }

    private static UUID optionalUuid(JsonObject args, String name) {
        if (!args.has(name) || args.get(name).isJsonNull()) return null;
        String raw = args.get(name).getAsString().strip();
        if (raw.isEmpty()) return null;
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException(name + " must be an entity UUID: " + raw);
        }
    }

    private static boolean bool(JsonObject args, String name) {
        return args.has(name) && !args.get(name).isJsonNull() && args.get(name).getAsBoolean();
    }

    private static void requireOneEndpoint(JsonObject args, UUID entity, boolean ender, String prefix) {
        boolean anyCoord = false;
        for (String axis : new String[] {"x", "y", "z"}) {
            if (args.has(prefix + axis) && !args.get(prefix + axis).isJsonNull()) anyCoord = true;
        }
        int kinds = (entity != null ? 1 : 0) + (ender ? 1 : 0) + (anyCoord ? 1 : 0);
        if (kinds > 1) {
            throw new IllegalArgumentException(
                    "name one container endpoint: coordinates, container_entity or ender_chest");
        }
    }

    private static net.minecraft.core.BlockPos optionalPos(JsonObject args) {
        int present = 0;
        for (String name : new String[] {"x", "y", "z"}) {
            if (args.has(name) && !args.get(name).isJsonNull()) present++;
        }
        if (present == 0) return null;
        if (present != 3) throw new IllegalArgumentException("give all of x, y, z or none");
        return new net.minecraft.core.BlockPos(
                args.get("x").getAsInt(),
                args.get("y").getAsInt(),
                args.get("z").getAsInt());
    }
}
