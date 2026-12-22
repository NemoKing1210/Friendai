package dev.friendai.features.animals.minecraft.tool;

import com.google.gson.JsonObject;
import dev.friendai.agent.tools.Cost;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.agent.tools.ToolMeta;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.ArgValidator;
import dev.friendai.execution.tool.SchemaBuilder;
import dev.friendai.features.animals.PetBonds;
import dev.friendai.features.animals.minecraft.task.AdoptPetTask;
import dev.friendai.features.animals.minecraft.task.BreedTask;
import dev.friendai.features.animals.minecraft.task.FishCheckpoints;
import dev.friendai.features.animals.minecraft.task.FishTask;
import dev.friendai.features.animals.minecraft.task.HoneyTask;
import dev.friendai.features.animals.minecraft.task.HorseStatusTask;
import dev.friendai.features.animals.minecraft.task.LeadTask;
import dev.friendai.features.animals.minecraft.task.MilkTask;
import dev.friendai.features.animals.minecraft.task.MountedFollowTask;
import dev.friendai.features.animals.minecraft.task.PetOrderTask;
import dev.friendai.features.animals.minecraft.task.PetStatusTask;
import dev.friendai.features.animals.minecraft.task.RideMountTask;
import dev.friendai.features.animals.minecraft.task.ShearTask;
import dev.friendai.features.animals.minecraft.task.TameTask;
import dev.friendai.server.execution.tools.FeatureToolContributor;
import dev.friendai.server.execution.tools.FeatureToolRegistry;
import dev.friendai.server.execution.tools.TaskToolDefinition;
import dev.friendai.task.Task;
import java.util.List;
import java.util.Locale;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import org.jetbrains.annotations.Nullable;

/** Animal work: breeding, shearing, milking, taming, leads, honey and fishing. */
public final class AnimalTools implements FeatureToolContributor {
    @Override
    public void register(FeatureToolRegistry registry) {
        registry.registerTask(task(
                "breed_animals",
                "Feed pairs of adult animals of a type so they breed.",
                SchemaBuilder.object()
                        .string("target", "Entity type id like minecraft:cow")
                        .integer("pairs", "How many pairs to feed", 1, 8)
                        .required("target", "pairs")
                        .build(),
                (c, a) -> breed(c, a.get("target").getAsString(), a.get("pairs").getAsInt())));
        registry.registerTask(task(
                "shear",
                "Shear sheep (or another shearable animal you name) and collect what drops.",
                SchemaBuilder.object()
                        .string("target", "Entity type id, sheep by default")
                        .integer("count", "How many animals to shear", 1, 16)
                        .required("count")
                        .build(),
                (c, a) -> shear(a, a.get("count").getAsInt())));
        registry.registerTask(task(
                "milk",
                "Fill empty buckets with milk from cows or goats. One call fills up to 16 buckets; give count for three cows instead of calling once per cow.",
                SchemaBuilder.object()
                        .integer("count", "How many buckets to fill", 1, 16)
                        .enumeration("from", "Which animal to milk", "cow", "goat")
                        .required("count")
                        .build(),
                (c, a) -> new MilkTask(a.get("count").getAsInt(), milkFrom(a))));
        registry.registerTask(task(
                "tame_animal",
                "Tame a wolf, cat, parrot or horse, or manage the pet or horse you keep. Tame a wolf, cat or parrot with carried food; keep:true adopts it as your own pet that follows you, otherwise it is tamed for the owner. A horse is tamed by riding it, a carried saddle is equipped and one horse is remembered. Use action sit, stay, home, call, follow, forget, status or location on a pet, and follow, status or location on your horse; follow on your horse rides after the owner.",
                SchemaBuilder.object()
                        .enumeration(
                                "target",
                                "Which animal to tame or manage",
                                "wolf",
                                "cat",
                                "parrot",
                                "horse",
                                "donkey",
                                "mule",
                                "llama")
                        .integer("count", "How many to tame with action tame", 1, 4)
                        .bool("keep", "Keep this cat, wolf or parrot as your own pet instead of the owner's")
                        .enumeration(
                                "action",
                                "What to do; default tame",
                                "tame",
                                "sit",
                                "stay",
                                "home",
                                "call",
                                "follow",
                                "forget",
                                "status",
                                "location")
                        .required("target")
                        .build(),
                AnimalTools::tameOrManage));
        registry.registerTask(task(
                        "ride_mount",
                        "Ride a nearby rideable animal to coordinates with its own movement physics: a saddled pig or strider, a tamed horse, donkey, mule, llama or camel. Provide target to pick the kind. Dismounts and refuses on water, lava, hurt, a tall obstacle or a stall.",
                        SchemaBuilder.object()
                                .string("target", "Optional mount type id like minecraft:pig")
                                .number("x", "Destination X coordinate")
                                .number("y", "Destination Y coordinate")
                                .number("z", "Destination Z coordinate")
                                .required("x", "y", "z")
                                .build(),
                        (c, a) -> new RideMountTask(
                                new net.minecraft.world.phys.Vec3(
                                        a.get("x").getAsDouble(),
                                        a.get("y").getAsDouble(),
                                        a.get("z").getAsDouble()),
                                a.has("target") && !a.get("target").isJsonNull()
                                        ? entityType(a.get("target").getAsString())
                                        : null))
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.REPEATABLE));
        registry.registerTask(task(
                "lead_animals",
                "Put leads on animals, walk them to a place, and tie them to a fence there or take the leads back.",
                SchemaBuilder.object()
                        .string("target", "Entity type id like minecraft:pig")
                        .integer("count", "How many animals to lead", 1, 8)
                        .integer("x", "Destination X coordinate")
                        .integer("y", "Destination Y coordinate")
                        .integer("z", "Destination Z coordinate")
                        .bool("tie", "Tie the animals to a fence at the destination")
                        .required("target", "count", "x", "y", "z")
                        .build(),
                (c, a) -> new LeadTask(
                        entityType(a.get("target").getAsString()),
                        a.get("count").getAsInt(),
                        new BlockPos(
                                a.get("x").getAsInt(),
                                a.get("y").getAsInt(),
                                a.get("z").getAsInt()),
                        a.has("tie")
                                && !a.get("tie").isJsonNull()
                                && a.get("tie").getAsBoolean())));
        registry.registerTask(task(
                        "harvest_honey",
                        "Collect honey from a full beehive or bee nest with a glass bottle, or honeycomb with shears. The hive must be smoked by a campfire below.",
                        SchemaBuilder.object()
                                .enumeration("using", "What to collect", "bottle", "shears")
                                .integer(
                                        "x",
                                        "Hive X coordinate. Supply x, y and z together.",
                                        Integer.MIN_VALUE,
                                        Integer.MAX_VALUE)
                                .integer("y", "Hive Y coordinate", Integer.MIN_VALUE, Integer.MAX_VALUE)
                                .integer("z", "Hive Z coordinate", Integer.MIN_VALUE, Integer.MAX_VALUE)
                                .required("using")
                                .build(),
                        (c, a) -> new HoneyTask(a.get("using").getAsString().equals("bottle"), optionalPos(a)))
                .withNormalizer(args -> ArgValidator.requireTogether(args, "x", "y", "z")));
        registry.registerTask(task(
                        "fish",
                        "Fish with a fishing rod at nearby open water.",
                        SchemaBuilder.object()
                                .integer("count", "How many catches", 1, 16)
                                .required("count")
                                .build(),
                        (c, a) -> new FishTask(a.get("count").getAsInt()))
                .withCheckpoint(FishTask.TYPE, FishCheckpoints::fish)
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.NEEDS_PROGRESS));
    }

    private static TaskToolDefinition task(
            String name, String description, JsonObject schema, TaskToolDefinition.Factory factory) {
        return new TaskToolDefinition(name, description, schema, factory, true, metadata(name))
                .withRestartPolicy(restartPolicy(name));
    }

    private static Task tameOrManage(CompanionEntity companion, JsonObject args) {
        String target = args.get("target").getAsString().strip().toLowerCase(Locale.ROOT);
        String action = args.has("action") && !args.get("action").isJsonNull()
                ? args.get("action").getAsString().strip().toLowerCase(Locale.ROOT)
                : "tame";
        int count = args.has("count") && !args.get("count").isJsonNull()
                ? args.get("count").getAsInt()
                : 1;
        if (target.equals("horse")) {
            return switch (action) {
                case "tame" -> new TameTask("horse", count);
                case "follow" -> new MountedFollowTask();
                case "status", "location" -> new HorseStatusTask();
                default -> throw new IllegalArgumentException("a horse supports tame, follow, status or location");
            };
        }
        if (target.equals("donkey") || target.equals("mule") || target.equals("llama")) {
            if (action.equals("tame")) return new TameTask(target, count);
            throw new IllegalArgumentException("a " + target + " supports only tame");
        }
        PetBonds.Kind kind = switch (target) {
            case "cat" -> PetBonds.Kind.CAT;
            case "wolf", "dog" -> PetBonds.Kind.DOG;
            case "parrot" -> PetBonds.Kind.PARROT;
            default -> throw new IllegalArgumentException("unknown tame target: " + target);
        };
        if (action.equals("tame")) {
            boolean keep = args.has("keep")
                    && !args.get("keep").isJsonNull()
                    && args.get("keep").getAsBoolean();
            return keep ? new AdoptPetTask(kind) : new TameTask(target, count);
        }
        return switch (action) {
            case "sit", "stay", "home", "call", "follow", "forget" -> new PetOrderTask(kind, action);
            case "status", "location" -> new PetStatusTask(kind);
            default -> throw new IllegalArgumentException("unknown animal action: " + action);
        };
    }

    /**
     * What a reload or a retry may do without a recorded step. Shearing, milking, leading and harvesting re-read the
     * animal or the hive before acting; feeding a pair and taming spend food per attempt and must ask.
     */
    private static TaskToolDefinition.RestartPolicy restartPolicy(String name) {
        return switch (name) {
            case "breed_animals", "tame_animal" -> TaskToolDefinition.RestartPolicy.NEEDS_PROGRESS;
            default -> TaskToolDefinition.RestartPolicy.REPEATABLE;
        };
    }

    private static ToolMeta metadata(String name) {
        return new ToolMeta(name, ToolGroup.ANIMALS, false, "", List.of(), Cost.MEDIUM);
    }

    private static BreedTask breed(CompanionEntity companion, String text, int pairs) {
        EntityType<?> type = entityType(text);
        String id = typeId(type);
        Entity probe = type.create(companion.level(), EntitySpawnReason.COMMAND);
        if (!(probe instanceof Animal)) throw new IllegalArgumentException(id + " is not an animal I can breed");
        if (probe instanceof AbstractHorse) throw new IllegalArgumentException("I can't breed " + id);
        return new BreedTask(type, pairs);
    }

    private static ShearTask shear(JsonObject args, int count) {
        String text = args.has("target") && !args.get("target").isJsonNull()
                ? args.get("target").getAsString()
                : "minecraft:sheep";
        EntityType<?> type = entityType(text);
        if (type != EntityTypes.SHEEP && type != EntityTypes.MOOSHROOM) {
            throw new IllegalArgumentException(typeId(type) + " is not something I can shear");
        }
        return new ShearTask(type, count);
    }

    private static @Nullable EntityType<?> milkFrom(JsonObject args) {
        if (!args.has("from") || args.get("from").isJsonNull()) return null;
        return switch (args.get("from").getAsString()) {
            case "cow" -> EntityTypes.COW;
            case "goat" -> EntityTypes.GOAT;
            default ->
                throw new IllegalArgumentException(
                        "unknown animal: " + args.get("from").getAsString());
        };
    }

    private static EntityType<?> entityType(String text) {
        Identifier id = Identifier.tryParse(text);
        if (id == null || !BuiltInRegistries.ENTITY_TYPE.containsKey(id)) {
            throw new IllegalArgumentException("unknown mob: " + text);
        }
        return BuiltInRegistries.ENTITY_TYPE.getValue(id);
    }

    private static String typeId(EntityType<?> type) {
        return BuiltInRegistries.ENTITY_TYPE.getKey(type).toString();
    }

    private static @Nullable BlockPos optionalPos(JsonObject args) {
        if (!args.has("x")
                || !args.has("y")
                || !args.has("z")
                || args.get("x").isJsonNull()
                || args.get("y").isJsonNull()
                || args.get("z").isJsonNull()) {
            return null;
        }
        return new BlockPos(
                args.get("x").getAsInt(),
                args.get("y").getAsInt(),
                args.get("z").getAsInt());
    }
}
