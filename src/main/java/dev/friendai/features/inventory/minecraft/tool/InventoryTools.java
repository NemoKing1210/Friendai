package dev.friendai.features.inventory.minecraft.tool;

import com.google.gson.JsonObject;
import dev.friendai.agent.perception.PerceptionSnapshot;
import dev.friendai.agent.tools.Cost;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.agent.tools.ToolMeta;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.SchemaBuilder;
import dev.friendai.execution.tool.Tool;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.inventory.HeldItemOrder;
import dev.friendai.features.inventory.minecraft.task.BookTask;
import dev.friendai.features.inventory.minecraft.task.BringHeldItemTask;
import dev.friendai.features.inventory.minecraft.task.DropItemsTask;
import dev.friendai.features.inventory.minecraft.task.EquipTask;
import dev.friendai.features.inventory.minecraft.task.GiveItemsTask;
import dev.friendai.features.inventory.minecraft.task.PickupItemsTask;
import dev.friendai.features.inventory.minecraft.task.RequestOwnerItemCheckpoints;
import dev.friendai.features.inventory.minecraft.task.RequestOwnerItemTask;
import dev.friendai.features.inventory.minecraft.task.ThrowItemTask;
import dev.friendai.foundation.body.HungerModel;
import dev.friendai.server.execution.tools.FeatureToolContributor;
import dev.friendai.server.execution.tools.FeatureToolRegistry;
import dev.friendai.server.execution.tools.TaskToolDefinition;
import dev.friendai.task.Task;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.movement.EntityTargets;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.monster.piglin.Piglin;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Carrying, throwing, equipping and picking up items. */
public final class InventoryTools implements FeatureToolContributor {
    private final BringHeldItemTask.ObtainFactory obtainFactory;

    public InventoryTools() {
        this(BringHeldItemTask.ObtainFactory.unavailable());
    }

    public InventoryTools(BringHeldItemTask.ObtainFactory obtainFactory) {
        this.obtainFactory = obtainFactory == null ? BringHeldItemTask.ObtainFactory.unavailable() : obtainFactory;
    }

    @Override
    public void register(FeatureToolRegistry registry) {
        registry.registerTask(task(
                        "give_items",
                        "Walk to the authenticated owner and hand over items the companion carries: the bag and both hands, never a stack lying on the ground. To deliver what is on the ground, call pickup_items first. retain keeps that many matching items with the companion; strict requires the full count in addition to retain. Calls without strict preserve legacy partial delivery. Example: {\"item\":\"minecraft:bread\",\"count\":8}.",
                        SchemaBuilder.object()
                                .string("item", "Item id like minecraft:oak_log, or a tag like #minecraft:planks")
                                .integer("count", "How many items to give", 1, 64)
                                .integer("retain", "How many matching items to keep with the companion", 0, 64)
                                .bool("strict", "Require the full requested count in addition to the retained share")
                                .required("item", "count")
                                .build(),
                        (c, a) -> new GiveItemsTask(
                                matcher(a.get("item").getAsString()),
                                a.get("count").getAsInt(),
                                a.has("retain") ? a.get("retain").getAsInt() : 0,
                                a.has("strict") && a.get("strict").getAsBoolean()))
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.REPEATABLE));
        registry.registerTask(task(
                        "bring_like_held",
                        "Bring more of the item in the owner's main hand. Captures the live held item and shown stack"
                                + " count at call time, checks carried stock, then accessible containers, then nearby"
                                + " ground in that order, and delivers the stack to the owner by a real drop. A shortfall"
                                + " needs the owner's agreement first: ask them, then call again with confirmed:true to"
                                + " craft or obtain it. Never brings more than the stack the owner is holding.",
                        SchemaBuilder.object()
                                .integer(
                                        "count",
                                        "How many to bring, at most the stack the owner is holding; defaults to that stack",
                                        1,
                                        HeldItemOrder.MAX_STACK)
                                .bool(
                                        "confirmed",
                                        "Set true only after the owner agreed to craft or obtain a shortfall")
                                .build(),
                        (c, a) -> bringLikeHeld(c, a))
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.NEEDS_PROGRESS));
        registry.registerTask(task(
                        "request_owner_item",
                        "Ask the owning player for a missing item and wait for their real handover: they drop it near"
                                + " you and you pick it up, or they move it into your inventory window. Only the"
                                + " owner's supply counts; partial handovers accumulate, other players and wrong or"
                                + " pre-existing drops do not satisfy it, and timeout or stop clears the request.",
                        SchemaBuilder.object()
                                .string("item", "Exact item id like minecraft:bone")
                                .integer("count", "How many to request", 1, 64)
                                .integer("timeout_seconds", "How long to wait for the owner", 5, 120)
                                .required("item", "count")
                                .build(),
                        (c, a) -> new RequestOwnerItemTask(
                                itemId(a.get("item").getAsString()),
                                a.get("count").getAsInt(),
                                (a.has("timeout_seconds")
                                                        && !a.get("timeout_seconds")
                                                                .isJsonNull()
                                                ? a.get("timeout_seconds").getAsInt()
                                                : 60)
                                        * 20))
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.REPEATABLE)
                .withCheckpoint(RequestOwnerItemTask.TYPE, RequestOwnerItemCheckpoints::request));
        registry.registerTask(task(
                        "drop_items",
                        "Drop items from the companion's inventory on the ground at its feet.",
                        SchemaBuilder.object()
                                .string("item", "Item id like minecraft:cobblestone, or a tag like #minecraft:planks")
                                .integer("count", "How many items to drop", 1, 64)
                                .required("item", "count")
                                .build(),
                        (c, a) -> new DropItemsTask(
                                matcher(a.get("item").getAsString()),
                                a.get("count").getAsInt()))
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.NEEDS_PROGRESS));
        registry.registerTask(task(
                        "pickup_items",
                        "Pick up dropped items within the given radius. One call collects every matching drop inside that area; widen the radius instead of repeating the call.",
                        SchemaBuilder.object()
                                .integer("radius", "Search radius in blocks", 1, 16)
                                .string("item", "Item id like minecraft:egg, or a tag; only these are picked up")
                                .bool(
                                        "placed",
                                        "Pick up around the nearest block you placed instead of around yourself")
                                .required("radius")
                                .build(),
                        (c, a) -> new PickupItemsTask(
                                a.get("radius").getAsInt(),
                                a.has("item") && !a.get("item").isJsonNull()
                                        ? matcher(a.get("item").getAsString())
                                        : null,
                                a.has("placed")
                                        && !a.get("placed").isJsonNull()
                                        && a.get("placed").getAsBoolean()))
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.REPEATABLE));
        registry.registerTask(task(
                        "write_book",
                        "Replace the pages of the carried writable book with bounded text pages; the book stays editable until a separate sign_book order.",
                        SchemaBuilder.object()
                                .array(
                                        "pages",
                                        "Book pages, each up to 1024 characters",
                                        SchemaBuilder.object()
                                                .string("text", "Page text", 1024)
                                                .build(),
                                        1,
                                        100)
                                .required("pages")
                                .build(),
                        (c, a) -> {
                            java.util.List<String> pages = new java.util.ArrayList<>();
                            for (var element : a.getAsJsonArray("pages")) {
                                if (element.isJsonPrimitive()) {
                                    pages.add(element.getAsString());
                                } else if (element.isJsonObject()
                                        && element.getAsJsonObject().has("text")) {
                                    pages.add(element.getAsJsonObject()
                                            .get("text")
                                            .getAsString());
                                }
                            }
                            return BookTask.edit(pages);
                        })
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.REPEATABLE));
        registry.registerTask(task(
                        "sign_book",
                        "Sign the carried written draft book with an explicit title, turning it into a finished written book with the same pages.",
                        SchemaBuilder.object()
                                .string("title", "Book title", 32)
                                .required("title")
                                .build(),
                        (c, a) -> BookTask.sign(a.get("title").getAsString()))
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.REPEATABLE));
        registry.registerTask(task(
                        "equip_item",
                        "Wear or hold an item from the inventory: armor goes to its slot, other items to the main hand unless a slot is given.",
                        SchemaBuilder.object()
                                .string("item", "Item id like minecraft:iron_helmet")
                                .enumeration(
                                        "slot",
                                        "Where to put it",
                                        "mainhand",
                                        "offhand",
                                        "head",
                                        "chest",
                                        "legs",
                                        "feet")
                                .required("item")
                                .build(),
                        (c, a) -> new EquipTask(item(a.get("item").getAsString()), slot(a)))
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.REPEATABLE));
        registry.registerTask(task(
                        "throw_item",
                        "Toss items toward a target or coordinates, or straight ahead. Use this only for a small number of items; use give_items to hand something to the owner.",
                        SchemaBuilder.object()
                                .string("item", "Item id or tag to throw")
                                .integer("count", "How many to throw (1 to 64); default 1", 1, 64)
                                .string("target", "owner, a player's name, or an animal/mob type such as cow")
                                .number("x", "Aim at this X coordinate")
                                .number("y", "Aim at this Y coordinate")
                                .number("z", "Aim at this Z coordinate")
                                .required("item")
                                .build(),
                        InventoryTools::throwItem)
                // A thrown stack leaves the bag before the attempt records it, so a repeat could toss a second one.
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.NEEDS_PROGRESS));
        registry.registerTool(
                inventoryTool(
                        "get_inventory",
                        "List carried items, equipped gear, hunger and current experience levels and points.",
                        SchemaBuilder.object().build(),
                        (c, a) -> {
                            Map<String, Integer> counts = new java.util.LinkedHashMap<>();
                            for (int i = 0; i < c.inventory().getContainerSize(); i++) {
                                ItemStack stack = c.inventory().getItem(i);
                                if (!stack.isEmpty()) {
                                    String id = BuiltInRegistries.ITEM
                                            .getKey(stack.getItem())
                                            .getPath();
                                    counts.merge(id, stack.getCount(), Integer::sum);
                                }
                            }
                            String equipment =
                                    c.equipmentText() + "; hunger " + c.hunger().food() + '/'
                                            + HungerModel.MAX_FOOD + "; experience "
                                            + c.experience().level() + " levels ("
                                            + c.experience().points() + " points)";
                            return counts.isEmpty()
                                    ? ToolResult.ok("Inventory is empty\n" + equipment)
                                    : ToolResult.ok(
                                            "Inventory: " + PerceptionSnapshot.counts(counts, "") + "\n" + equipment);
                        }),
                metadata("get_inventory"));
    }

    private Task bringLikeHeld(CompanionEntity companion, JsonObject args) {
        boolean confirmed = args.has("confirmed")
                && !args.get("confirmed").isJsonNull()
                && args.get("confirmed").getAsBoolean();
        HeldItemOrder.Sample sample = BringHeldItemTask.seededSample(args);
        if (sample == null) {
            HeldItemOrder.Result live = BringHeldItemTask.sampleLive(companion, System.currentTimeMillis());
            var refusal = HeldItemOrder.refusal(live);
            if (refusal.isPresent()) {
                throw new IllegalArgumentException(BringHeldItemTask.refusalText(refusal.get()));
            }
            HeldItemOrder.Sample captured =
                    ((HeldItemOrder.Result.Planned) live).plan().sample();
            sample = captured;
            int requested = args.has("count") && !args.get("count").isJsonNull()
                    ? args.get("count").getAsInt()
                    : captured.shownCount();
            ItemMatcher matcher = ItemMatcher.parse(captured.itemId())
                    .orElseThrow(() -> new IllegalArgumentException("unknown item: " + captured.itemId()));
            ServerLevel level = companion.level() instanceof ServerLevel server ? server : null;
            BringHeldItemTask.StockPlan stock = BringHeldItemTask.planStock(companion, level, matcher);
            HeldItemOrder.Result planned = HeldItemOrder.plan(captured, requested, stock.stock(), captured.itemId());
            var plannedRefusal = HeldItemOrder.refusal(planned);
            if (plannedRefusal.isPresent()) {
                throw new IllegalArgumentException(BringHeldItemTask.refusalText(plannedRefusal.get()));
            }
            HeldItemOrder.Plan plan = ((HeldItemOrder.Result.Planned) planned).plan();
            if (plan.needsConfirmation() && !confirmed) {
                throw new IllegalArgumentException("bringing "
                        + plan.desiredCount()
                        + " "
                        + captured.itemId()
                        + " needs owner confirmation to craft or obtain a shortfall of "
                        + plan.shortfall()
                        + "; ask the owner and call again with confirmed:true");
            }
            return new BringHeldItemTask(captured, requested, confirmed, obtainFactory);
        }
        int requested = args.has("count") && !args.get("count").isJsonNull()
                ? args.get("count").getAsInt()
                : sample.shownCount();
        return new BringHeldItemTask(sample, requested, confirmed, obtainFactory);
    }

    private static String itemId(String text) {
        Identifier id = Identifier.tryParse(text.strip());
        if (id == null || !BuiltInRegistries.ITEM.containsKey(id)) {
            throw new IllegalArgumentException("unknown item: " + text);
        }
        return id.toString();
    }

    private static TaskToolDefinition task(
            String name, String description, JsonObject schema, TaskToolDefinition.Factory factory) {
        return new TaskToolDefinition(name, description, schema, factory, true, metadata(name));
    }

    private static Tool<CompanionEntity> inventoryTool(
            String name, String description, JsonObject schema, Action action) {
        return new Tool<>() {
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
            public ToolResult execute(CompanionEntity companion, JsonObject args) {
                return action.run(companion, args);
            }
        };
    }

    private static ToolMeta metadata(String name) {
        return switch (name) {
            case "get_inventory" -> new ToolMeta(name, ToolGroup.CORE, true, "", List.of(), Cost.LOW);
            case "give_items" ->
                new ToolMeta(
                        name,
                        ToolGroup.INVENTORY,
                        false,
                        "- Give items only to the authenticated owner. For an order set, use one exact item per step"
                                + " with count=<owner share>, retain=<companion share>, and strict=true. When you finish"
                                + " a job that was for the owner, give them the items it produced: their request is the"
                                + " permission, so never ask whether to hand them over. A hand-over is not storage: use"
                                + " store_items for a container and drop_items to drop at your feet.",
                        List.of(),
                        Cost.LOW);
            case "drop_items", "equip_item", "write_book", "sign_book" ->
                new ToolMeta(name, ToolGroup.INVENTORY, false, "", List.of(), Cost.LOW);
            case "bring_like_held" ->
                new ToolMeta(
                        name,
                        ToolGroup.INVENTORY,
                        false,
                        "- Use bring_like_held when the owner says to bring more of the item in their hand. It"
                                + " samples the live main hand and never brings more than that stack; a shortfall"
                                + " requires confirmed:true after the owner agrees to craft or obtain it.",
                        List.of(),
                        Cost.MEDIUM);
            case "request_owner_item" ->
                new ToolMeta(
                        name,
                        ToolGroup.INVENTORY,
                        false,
                        "- Use request_owner_item when a task needs an item the owner can hand over; it waits for"
                                + " the owner's real drop or inventory transfer and clears on timeout or stop.",
                        List.of(),
                        Cost.LOW);
            case "pickup_items" ->
                new ToolMeta(
                        name,
                        ToolGroup.GATHERING,
                        false,
                        "- To pick up what fell around a block you placed, pass placed:true; the round is centred on that block, not on you.",
                        List.of(),
                        Cost.HIGH);
            case "throw_item" -> new ToolMeta(name, ToolGroup.INTERACTION, false, "", List.of(), Cost.MEDIUM);
            default -> throw new IllegalArgumentException("unknown inventory tool metadata: " + name);
        };
    }

    private static Task throwItem(CompanionEntity companion, JsonObject args) {
        ItemMatcher matcher = matcher(args.get("item").getAsString());
        int count = args.has("count") ? args.get("count").getAsInt() : 1;
        Supplier<Vec3> aim = null;
        String label = "";
        Entity targetEntity = null;
        if (args.has("target")) {
            targetEntity = named(companion, args.get("target").getAsString());
            if (targetEntity instanceof Piglin && matcher.test(new ItemStack(Items.GOLD_INGOT))) {
                throw new IllegalArgumentException(
                        "generic tools cannot initiate piglin barter; a dedicated explicit bounded barter order is required");
            }
            Entity exactTarget = targetEntity;
            aim = () -> exactTarget.isAlive() && !exactTarget.isRemoved() ? exactTarget.getEyePosition() : null;
            label = EntityTargets.label(targetEntity);
        } else if (args.has("x") && args.has("y") && args.has("z")) {
            Vec3 fixed = new Vec3(
                    args.get("x").getAsDouble(),
                    args.get("y").getAsDouble(),
                    args.get("z").getAsDouble());
            if (matcher.test(new ItemStack(Items.GOLD_INGOT))
                    && !companion
                            .level()
                            .getEntitiesOfClass(Piglin.class, AABB.ofSize(fixed, 2.0, 2.0, 2.0), Entity::isAlive)
                            .isEmpty()) {
                throw new IllegalArgumentException(
                        "generic tools cannot initiate piglin barter; a dedicated explicit bounded barter order is required");
            }
            aim = () -> fixed;
            label = (int) Math.floor(fixed.x) + " " + (int) Math.floor(fixed.y) + " " + (int) Math.floor(fixed.z);
        }
        return new ThrowItemTask(matcher, count, aim, label, targetEntity);
    }

    private static Entity named(CompanionEntity companion, String name) {
        return EntityTargets.find(companion, name)
                .orElseThrow(() -> new IllegalArgumentException("I can't see any " + name));
    }

    private static ItemMatcher matcher(String idOrTag) {
        return ItemMatcher.parse(idOrTag)
                .orElseThrow(() -> new IllegalArgumentException("unknown item or tag: " + idOrTag));
    }

    private static Item item(String text) {
        Identifier id = Identifier.tryParse(text);
        if (id == null || !BuiltInRegistries.ITEM.containsKey(id)) {
            throw new IllegalArgumentException("unknown item: " + text);
        }
        return BuiltInRegistries.ITEM.getValue(id);
    }

    private static EquipmentSlot slot(JsonObject args) {
        if (!args.has("slot") || args.get("slot").isJsonNull()) return null;
        return switch (args.get("slot").getAsString()) {
            case "mainhand" -> EquipmentSlot.MAINHAND;
            case "offhand" -> EquipmentSlot.OFFHAND;
            case "head" -> EquipmentSlot.HEAD;
            case "chest" -> EquipmentSlot.CHEST;
            case "legs" -> EquipmentSlot.LEGS;
            case "feet" -> EquipmentSlot.FEET;
            default ->
                throw new IllegalArgumentException(
                        "unknown slot: " + args.get("slot").getAsString());
        };
    }

    @FunctionalInterface
    private interface Action {
        ToolResult run(CompanionEntity companion, JsonObject args);
    }
}
