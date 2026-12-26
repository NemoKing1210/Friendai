package dev.friendai.features.navigation.minecraft.tool;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.friendai.agent.tools.Cost;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.agent.tools.ToolMeta;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.SchemaBuilder;
import dev.friendai.execution.tool.Tool;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.navigation.minecraft.task.FollowTask;
import dev.friendai.features.navigation.minecraft.task.GoToTask;
import dev.friendai.features.navigation.minecraft.task.JumpTask;
import dev.friendai.features.navigation.minecraft.task.NavigationCheckpoints;
import dev.friendai.features.navigation.minecraft.task.ReadNavigationItemTask;
import dev.friendai.features.navigation.minecraft.task.RideVehicleTask;
import dev.friendai.features.navigation.minecraft.task.StayTask;
import dev.friendai.features.navigation.minecraft.task.TravelThroughPortalTask;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.movement.PaceMode;
import dev.friendai.server.execution.tools.FeatureToolContributor;
import dev.friendai.server.execution.tools.FeatureToolRegistry;
import dev.friendai.server.execution.tools.TaskToolDefinition;
import dev.friendai.task.Task;
import java.util.List;
import java.util.UUID;
import net.minecraft.world.phys.Vec3;

/** Where the companion goes: following, staying put, walking somewhere. */
public final class MovementTools implements FeatureToolContributor {
    private static final String SET_PACE_HINT =
            "- To change how fast you travel, call set_pace: run when asked to hurry or run, walk when asked to slow down, auto to go back to the default.";
    private static final String FOLLOW_HINT =
            "- Use follow_player when the owner asks you to come along and keep up; use go_to for one named destination.";
    private static final String STAY_HINT =
            "- Use stay to wait where you are; it ends early when queued work is ready, and it is not a way to refuse following.";
    private static final String GO_TO_HINT =
            "- Use go_to for one destination the owner named; it may dig and bridge, crosses a wide water barrier with a carried boat when a safe landing exists, stays in your dimension, and reports a failure when no route exists.";
    private static final String PORTAL_HINT =
            "- Use travel_through_portal to go to the nether, the end or back to the overworld. It walks into a lit"
                    + " portal within 16 blocks or a remembered one, builds and lights a nether portal from 10 obsidian"
                    + " and flint and steel when none is near (never for the End), and records the portal before leaving.";
    private static final String RIDE_HINT =
            "- Use ride_to to row a real boat (from carried stock or an empty boat nearby) or ride a minecart to the destination and dismount safely; it launches from the bank, docks and retrieves your own boat, and refuses an occupied seat or a landlocked goal. Use role=passenger to take a free seat in the boat the owner is rowing.";
    private static final String JUMP_HINT =
            "- Use jump for a single hop; put several jump steps in one plan for repeats.";

    public MovementTools() {}

    @Override
    public void register(FeatureToolRegistry registry) {
        registry.registerTask(task(
                        "follow_player",
                        "Follow the owner and stay close to them, or with name a named same-owner teammate such as the"
                                + " leader, and turn following back on for later. Use it when the owner asks you to"
                                + " follow or come along, not to answer a message.",
                        SchemaBuilder.object()
                                .string(
                                        "name",
                                        "Optional same-owner teammate name, or 'leader' for the crew's leader; omit to"
                                                + " follow the owner")
                                .build(),
                        (c, a) -> {
                            FollowChoice choice = followTarget(c, a);
                            if (choice == null) {
                                c.setFollowMode(true);
                                c.setFollowTarget(dev.friendai.agent.chat.FollowTargetSetting.OWNER_SETTING);
                                return new FollowTask(false);
                            }
                            c.setFollowTarget(
                                    choice.leaderRole()
                                            ? dev.friendai.agent.chat.FollowTargetSetting.LEADER_SETTING
                                            : dev.friendai.agent.chat.FollowTargetSetting.named(choice.id()));
                            return new FollowTask(false, choice.id(), choice.leaderRole());
                        },
                        false,
                        new TaskToolDefinition.QueueTraits(true, null),
                        FOLLOW_HINT)
                .withCheckpoint("follow", NavigationCheckpoints::follow));
        registry.registerTask(task(
                        "stay",
                        "Wait where you are until the wait ends or until queued work is ready. Not for 'don't follow me': "
                                + "that is set_follow_mode with mode=off, which leaves your work running.",
                        SchemaBuilder.object().build(),
                        (c, a) -> new StayTask(),
                        false,
                        new TaskToolDefinition.QueueTraits(true, null),
                        STAY_HINT)
                .withCheckpoint("stay", NavigationCheckpoints::stay)
                .asCreativeSafe());
        registry.registerTask(task(
                        "go_to",
                        "Walk to the given coordinates, or to where the owner stands right now with target=owner. To keep "
                                + "following them, use follow_player instead. It cannot cross dimensions: use "
                                + "travel_through_portal when the owner is in another world.",
                        SchemaBuilder.object()
                                .number("x", "Target X coordinate")
                                .number("y", "Target Y coordinate")
                                .number("z", "Target Z coordinate")
                                .enumeration("target", "Use 'owner' to walk to the owner", "owner")
                                .bool("sneak", "Crouch while walking, for quiet or careful movement")
                                .build(),
                        MovementTools::goTo,
                        true,
                        new TaskToolDefinition.QueueTraits(true, null),
                        GO_TO_HINT)
                .withCheckpoint("go_to", NavigationCheckpoints::goTo));
        registry.registerTask(task(
                        "travel_through_portal",
                        "Travel to another dimension through a portal. Enter a lit nether portal or an "
                                + "active End portal within 16 blocks or a remembered portal place, or "
                                + "build and light a nether portal from 10 obsidian and flint and steel when "
                                + "none is near; a build without those materials fails plainly. The trip "
                                + "records its portal before leaving and never teleports you directly.",
                        SchemaBuilder.object()
                                .enumeration("dimension", "Destination", "the_nether", "overworld", "the_end")
                                .required("dimension")
                                .build(),
                        MovementTools::portal,
                        false,
                        new TaskToolDefinition.QueueTraits(true, null),
                        PORTAL_HINT,
                        AccessLevel.OWNER)
                .withCheckpoint("travel_through_portal", NavigationCheckpoints::travelThroughPortal));
        registry.registerTask(task(
                        "ride_to",
                        "Travel by boat or minecart to the destination. A boat can be launched from carried stock on "
                                + "a nearby bank or boarded empty nearby, is rowed along a real water route, docks "
                                + "through vanilla rules and is broken and picked up again after landing; the "
                                + "passenger role takes only a free seat in the boat the owner is rowing. A "
                                + "landlocked goal is refused with a typed no-water-route reason.",
                        SchemaBuilder.object()
                                .number("x", "Destination X coordinate")
                                .number("y", "Destination Y coordinate")
                                .number("z", "Destination Z coordinate")
                                .enumeration("vehicle", "Kind of vehicle to board", "boat", "minecart")
                                .enumeration(
                                        "role",
                                        "helm rows the vessel; passenger rides in the boat the owner rows",
                                        "helm",
                                        "passenger")
                                .required("x", "y", "z")
                                .build(),
                        MovementTools::rideTo,
                        false,
                        new TaskToolDefinition.QueueTraits(true, null),
                        RIDE_HINT)
                .withCheckpoint("ride_to", NavigationCheckpoints::rideTo));
        registry.registerTask(task(
                        "cruise_boat",
                        "Take the helm of a free two-seat boat or launch a carried boat on nearby water, wait for the owner to board and start an interactive cruise. The owner steers it with short local commands (left, right, hard left, hard right, follow this coast at offset N, pause, continue, dock); stop cancels and releases controls. Uses the same launch, boarding, docking and owned-boat retrieve path as ride_to and refuses a landlocked or occupied boat. Set coast_offset to start while already following a coast at that distance.",
                        SchemaBuilder.object()
                                .number(
                                        "coast_offset",
                                        "Optional coast distance to hold from land while cruising, 1 to 8 blocks")
                                .build(),
                        MovementTools::cruiseBoat,
                        false,
                        new TaskToolDefinition.QueueTraits(true, null),
                        "- Use cruise_boat when the owner wants to ride together and steer a boat by short spoken commands; use ride_to for one fixed destination.",
                        AccessLevel.OWNER)
                .withCheckpoint("cruise_boat", NavigationCheckpoints::cruiseBoat));
        registry.registerTask(task(
                        "jump",
                        "Jump once from the ground. Use it when the player asks you to jump or hop; for several jumps in a row, put several jump steps in one plan.",
                        SchemaBuilder.object().build(),
                        (c, a) -> new JumpTask(),
                        true,
                        TaskToolDefinition.QueueTraits.DEFAULT,
                        JUMP_HINT)
                .asCreativeSafe()
                .withCheckpoint("jump", NavigationCheckpoints::jump));
        registry.registerTool(
                new Tool<>() {
                    @Override
                    public String name() {
                        return "set_pace";
                    }

                    @Override
                    public String description() {
                        return "Set how fast the companion travels: auto (runs when the owner is far ahead, walks otherwise), walk (never sprint), run (sprint whenever it can).";
                    }

                    @Override
                    public JsonObject schema() {
                        return SchemaBuilder.object()
                                .enumeration("mode", "Pace mode", "auto", "walk", "run")
                                .required("mode")
                                .build();
                    }

                    @Override
                    public ToolResult execute(CompanionEntity companion, JsonObject args) {
                        PaceMode mode = PaceMode.parseStrict(args.get("mode").getAsString());
                        companion.setPaceMode(mode);
                        return ToolResult.ok("pace: " + mode.label());
                    }
                },
                metadata("set_pace", SET_PACE_HINT));
        registry.registerTask(task(
                        "read_navigation_item",
                        "Read a carried navigation item into bounded facts: compass (direction and distance to the world"
                                + " spawn in the overworld), clock (day or night), spyglass, or the presence of a filled"
                                + " map. Never invents a target the item cannot tell.",
                        SchemaBuilder.object()
                                .enumeration(
                                        "item",
                                        "Which carried navigation item to read; omit to read the first one carried",
                                        "compass",
                                        "clock",
                                        "spyglass",
                                        "filled_map")
                                .build(),
                        MovementTools::readNavigation,
                        false,
                        new TaskToolDefinition.QueueTraits(true, null),
                        "- Use read_navigation_item when the owner asks about the compass or clock, or which way home"
                                + " is, instead of guessing.")
                .asCreativeSafe());
    }

    private record FollowChoice(CompanionId id, boolean leaderRole) {}

    /** The same-owner companion named by follow_player, or null for ordinary owner following. */
    private static FollowChoice followTarget(CompanionEntity companion, JsonObject args) {
        String name = args.has("name") && !args.get("name").isJsonNull()
                ? args.get("name").getAsString().strip()
                : "";
        if (name.isEmpty()) {
            return null;
        }
        UUID owner = companion.ownerUuid();
        if (owner == null) {
            throw new IllegalArgumentException("I don't have an owner.");
        }
        var roster =
                CompanionManager.get(companion.level().getServer()).roster().roster();
        boolean leaderRole = name.equalsIgnoreCase("leader") || name.equalsIgnoreCase("the leader");
        CompanionId target;
        if (leaderRole) {
            target = roster.primaryId(owner)
                    .orElseThrow(() -> new IllegalArgumentException("the crew has no leader yet"));
        } else {
            var entry = roster.findByName(owner, name)
                    .orElseThrow(() -> new IllegalArgumentException("no companion of the owner is called " + name));
            target = entry.id();
        }
        if (target.equals(companion.companionId().orElse(null))) {
            throw new IllegalArgumentException("that is this companion");
        }
        CompanionEntity body = CompanionManager.get(companion.level().getServer())
                .findById(target)
                .orElse(null);
        if (body == null || !body.isAlive() || body.level() != companion.level()) {
            throw new IllegalArgumentException(name + " is not here right now");
        }
        return new FollowChoice(target, leaderRole);
    }

    private static Task readNavigation(CompanionEntity companion, JsonObject a) {
        return new ReadNavigationItemTask(
                a.has("item") && !a.get("item").isJsonNull() ? a.get("item").getAsString() : null);
    }

    private static TaskToolDefinition task(
            String name,
            String description,
            JsonObject schema,
            TaskToolDefinition.Factory factory,
            boolean plannable,
            TaskToolDefinition.QueueTraits queueTraits,
            String hint) {
        return task(name, description, schema, factory, plannable, queueTraits, hint, AccessLevel.TRUSTED);
    }

    /**
     * A task tool with an explicit minimum access. A trip that may build and cross a dimension is owner work, not
     * something a trusted guest's order should start.
     */
    private static TaskToolDefinition task(
            String name,
            String description,
            JsonObject schema,
            TaskToolDefinition.Factory factory,
            boolean plannable,
            TaskToolDefinition.QueueTraits queueTraits,
            String hint,
            AccessLevel minAccess) {
        return new TaskToolDefinition(
                name,
                description,
                schema,
                factory,
                null,
                plannable,
                minAccess,
                queueTraits,
                true,
                true,
                metadata(name, hint));
    }

    private static ToolMeta metadata(String name, String hint) {
        return new ToolMeta(name, ToolGroup.MOVEMENT, false, hint, List.of(), Cost.MEDIUM);
    }

    /**
     * A portal trip is checked before the walk: a destination the game cannot deliver must not send the companion into
     * a portal to find out, which would move it a world away from where the order expected it.
     */
    static Task portal(CompanionEntity companion, JsonObject args) {
        String dimension = args.get("dimension").getAsString();
        if (!TravelThroughPortalTask.isSupportedDestination(dimension)) {
            throw new IllegalArgumentException("destination must be the_nether, the_end or overworld");
        }
        String source = companion.level().dimension().identifier().toString();
        if (!TravelThroughPortalTask.isSupportedSource(source)) {
            throw new IllegalArgumentException(
                    "portal travel is not supported from " + source + "; only the overworld, the nether and the end");
        }
        return new TravelThroughPortalTask(dimension);
    }

    static Task rideTo(CompanionEntity companion, JsonObject args) {
        RideVehicleTask.Kind kind = args.has("vehicle") && !args.get("vehicle").isJsonNull()
                ? RideVehicleTask.Kind.parse(args.get("vehicle").getAsString())
                : RideVehicleTask.Kind.ANY;
        RideVehicleTask.Role role = args.has("role") && !args.get("role").isJsonNull()
                ? RideVehicleTask.Role.parse(args.get("role").getAsString())
                : RideVehicleTask.Role.HELM;
        if (role == RideVehicleTask.Role.PASSENGER && kind == RideVehicleTask.Kind.MINECART) {
            throw new IllegalArgumentException("role passenger is only for boats");
        }
        return new RideVehicleTask(
                point(args, companion.level().getMinY(), companion.level().getMaxY()), kind, role);
    }

    static Task cruiseBoat(CompanionEntity companion, JsonObject args) {
        double coastOffset = 0.0;
        if (args.has("coast_offset") && !args.get("coast_offset").isJsonNull()) {
            JsonElement value = args.get("coast_offset");
            if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
                throw new IllegalArgumentException("coast_offset must be a finite number");
            }
            coastOffset = value.getAsDouble();
            if (!Double.isFinite(coastOffset) || coastOffset < 0 || coastOffset > 8) {
                throw new IllegalArgumentException("coast_offset must be between 0 and 8");
            }
        }
        return RideVehicleTask.cruise(RideVehicleTask.Kind.BOAT, coastOffset);
    }

    static Task goTo(CompanionEntity companion, JsonObject args) {
        boolean sneak = args.has("sneak") && args.get("sneak").getAsBoolean();
        if (args.has("target")) {
            if (args.has("x") || args.has("y") || args.has("z")) {
                throw new IllegalArgumentException("give either target=owner or x,y,z, not both");
            }
            var owner = companion.owner().orElseThrow(() -> new IllegalArgumentException("the owner is not around"));
            String here = companion.level().dimension().identifier().toString();
            String there = owner.level().dimension().identifier().toString();
            // A queued or planned walk resolves the owner again when it activates: refusing here, before a task
            // exists, keeps the companion from walking those numbers in whatever world it happens to be in.
            if (!here.equals(there)) {
                throw new IllegalArgumentException("the owner is in " + there
                        + "; go_to cannot cross dimensions. Use travel_through_portal to get to them.");
            }
            return new GoToTask(owner.position(), sneak, here);
        }
        return new GoToTask(
                point(args, companion.level().getMinY(), companion.level().getMaxY()), sneak);
    }

    /**
     * The coordinate triple a walk asks for, checked before a task exists: a non-finite or out-of-world target would
     * otherwise spend a whole search budget, a material probe and a gathering round before failing.
     */
    static Vec3 point(JsonObject args, int minY, int maxY) {
        double x = coordinate(args, "x");
        double y = coordinate(args, "y");
        double z = coordinate(args, "z");
        if (y < minY || y > maxY) {
            throw new IllegalArgumentException(
                    "y must be within the current dimension height (" + minY + ".." + maxY + ")");
        }
        return new Vec3(x, y, z);
    }

    private static double coordinate(JsonObject args, String field) {
        JsonElement value = args.get(field);
        if (value == null) {
            throw new IllegalArgumentException("need x,y,z or target=owner");
        }
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            throw new IllegalArgumentException(field + " must be a finite number");
        }
        double number = value.getAsDouble();
        if (!Double.isFinite(number)) {
            throw new IllegalArgumentException(field + " must be a finite number");
        }
        return number;
    }
}
