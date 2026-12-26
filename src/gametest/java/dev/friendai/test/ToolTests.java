package dev.friendai.test;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.llm.model.ToolSpec;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolExecutor;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.construction.blueprint.Blueprint;
import dev.friendai.features.construction.blueprint.BlueprintParser;
import dev.friendai.features.construction.blueprint.ParseResult;
import dev.friendai.features.construction.blueprint.PartKind;
import dev.friendai.features.construction.minecraft.build.BlueprintResolver;
import dev.friendai.features.construction.minecraft.build.BlueprintStore;
import dev.friendai.features.construction.minecraft.task.BuildTask;
import dev.friendai.features.cooking.minecraft.FurnaceJob;
import dev.friendai.features.crafting.Station;
import dev.friendai.features.navigation.minecraft.task.StayTask;
import dev.friendai.foundation.companion.CompanionName;
import dev.friendai.server.agent.tools.FriendaiTools;
import dev.friendai.server.runtime.ServerRuntime;
import dev.friendai.world.food.Food;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.scores.PlayerTeam;

public class ToolTests {
    private static ToolResult run(ToolExecutor tools, String name, String json) {
        JsonObject args = JsonParser.parseString(json).getAsJsonObject();
        return tools.execute(new ToolCall("1", name, args, json, null));
    }

    private static ToolExecutor tools(CompanionEntity c) {
        return GameTestToolRegistry.create(c, () -> 32).bind(c);
    }

    private static ToolResult runAs(ToolExecutor tools, String name, String json, Caller caller) {
        JsonObject args = JsonParser.parseString(json).getAsJsonObject();
        return tools.execute(new ToolCall("1", name, args, json, null), caller);
    }
    /** A mock player with a unique name, because the stock helper names every player "test-mock-player". */
    private static ServerPlayer mockPlayerNamed(GameTestHelper h, String name, double x, double y, double z) {
        return GameTestSupport.onlinePlayer(h, name, x, y, z).player();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void jumpToolStartsTask(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolResult r = run(tools(c), "jump", "{}");
        h.assertTrue(!r.error() && r.content().startsWith("task #"), "result was " + r.content());
        h.assertTrue(
                c.executionCoordinator()
                        .current()
                        .map(task -> task.type().equals("jump"))
                        .orElse(false),
                "jump task should be current");
        h.succeed();
    }

    @GameTest
    public void mineToolStartsTask(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolResult r = run(tools(c), "mine_blocks", "{\"block\":\"oak_log\",\"count\":3}");
        h.assertTrue(!r.error() && r.content().startsWith("task #"), "result was " + r.content());
        h.assertTrue(
                c.executionCoordinator().current().get().type().equals("mine_blocks"), "mine task should be current");
        h.succeed();
    }

    @GameTest
    public void mineToolRejectsUnknownBlock(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolResult r = run(tools(c), "mine_blocks", "{\"block\":\"nonsense:block\",\"count\":3}");
        h.assertTrue(
                r.error() && r.content().equals("unknown block or tag: nonsense:block"), "result was " + r.content());
        h.succeed();
    }

    @GameTest
    public void craftToolRejectsUnknownItem(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolResult r = run(tools(c), "craft_item", "{\"item\":\"nonsense:x\",\"count\":1}");
        h.assertTrue(r.error() && r.content().equals("unknown item: nonsense:x"), "result was " + r.content());
        h.succeed();
    }

    @GameTest
    public void craftToolStartsTask(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.OAK_LOG));
        ToolResult r = run(tools(c), "craft_item", "{\"item\":\"oak_planks\",\"count\":4}");
        h.assertTrue(!r.error() && r.content().startsWith("task #"), "result was " + r.content());
        h.assertTrue(
                c.executionCoordinator().current().get().type().equals("craft_item"), "craft task should be current");
        h.succeed();
    }

    @GameTest
    public void smeltToolRejectsNonFuel(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolResult r = run(
                tools(c), "smelt_items", "{\"item\":\"minecraft:raw_iron\",\"count\":1,\"fuel\":\"minecraft:dirt\"}");
        h.assertTrue(r.error() && r.content().equals("minecraft:dirt is not a fuel"), "result was " + r.content());
        h.succeed();
    }

    @GameTest
    public void smeltToolStartsTask(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.RAW_IRON));
        ToolResult r = run(tools(c), "smelt_items", "{\"item\":\"minecraft:raw_iron\",\"count\":1}");
        h.assertTrue(!r.error() && r.content().startsWith("task #"), "result was " + r.content());
        h.assertTrue(
                c.executionCoordinator().current().get().type().equals("smelt_items"), "smelt task should be current");
        h.succeed();
    }

    @GameTest
    public void getFoodToolStartsTask(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolResult r = run(tools(c), "get_food", "{}");
        h.assertTrue(!r.error() && r.content().startsWith("task #"), "result was " + r.content());
        h.assertTrue(
                c.executionCoordinator().current().get().type().equals("get_food"), "get_food task should be current");
        h.succeed();
    }

    @GameTest
    public void goToNeedsTarget(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolResult r = run(tools(c), "go_to", "{}");
        h.assertTrue(r.error() && r.content().equals("need x,y,z or target=owner"), "result was " + r.content());
        ToolResult ok = run(tools(c), "go_to", "{\"x\":5,\"y\":64,\"z\":5}");
        h.assertTrue(!ok.error() && ok.content().startsWith("task #"), "result was " + ok.content());
        h.succeed();
    }

    @GameTest
    public void stopReturnsToFollow(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolExecutor tools = tools(c);
        run(tools, "stay", "{}");
        h.assertTrue(c.executionCoordinator().current().get().type().equals("stay"), "should be staying");
        ToolResult r = run(tools, "stop", "{}");
        h.assertTrue(!r.error() && r.content().equals("stopped"), "result was " + r.content());
        h.assertTrue(c.executionCoordinator().current().get().type().equals("follow"), "should be following again");
        h.succeed();
    }

    @GameTest
    public void stopToolScopes(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolExecutor tools = tools(c);
        run(tools, "stay", "{}");
        ToolResult plain = run(tools, "stop", "{}");
        h.assertTrue(!plain.error() && plain.content().equals("stopped"), "plain stop was " + plain.content());

        run(tools, "stay", "{}");
        ToolResult miss = run(tools, "stop", "{\"what\":\"mine_blocks\"}");
        h.assertTrue(
                miss.error() && miss.content().startsWith("not running: mine_blocks; current task: staying in place"),
                "miss was " + miss.content());
        h.assertTrue(
                c.executionCoordinator().current().get().type().equals("stay"),
                "a missed name must leave the task alone");

        c.executionCoordinator().start(new StayTask(), "mine_blocks");
        ToolResult spaced = run(tools, "stop", "{\"what\":\"Mine Blocks\"}");
        h.assertTrue(
                !spaced.error() && spaced.content().equals("stopped staying in place"),
                "named stop was " + spaced.content());
        h.assertTrue(c.executionCoordinator().current().get().type().equals("follow"), "should be following again");

        run(tools, "stay", "{}");
        c.furnaceJobs()
                .add(new FurnaceJob(
                        h.absolutePos(new BlockPos(5, 2, 5)),
                        h.getLevel().dimension().identifier().toString(),
                        Station.FURNACE,
                        "minecraft:raw_gold",
                        "minecraft:gold_ingot",
                        1,
                        false));
        ToolResult all = run(tools, "stop", "{\"what\":\"all\"}");
        h.assertTrue(!all.error() && all.content().startsWith("stopped everything: "), "all was " + all.content());
        h.assertTrue(
                all.content().contains("staying in place") && all.content().contains("dropped 1 furnace job"),
                "all was " + all.content());
        h.assertTrue(!all.content().contains("fight"), "no fight was running, all was " + all.content());
        h.assertTrue(c.furnaceJobs().all().isEmpty(), "furnace jobs should be cleared");
        h.assertTrue(
                c.executionCoordinator().current().get().type().equals("follow"),
                "should be back on the default activity");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void lookAroundListsNearbyLogs(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        List<BlockPos> logs =
                List.of(new BlockPos(4, 2, 3), new BlockPos(5, 2, 7), new BlockPos(8, 2, 4), new BlockPos(10, 2, 8));
        logs.forEach(pos -> h.setBlock(pos, Blocks.OAK_LOG));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        for (BlockPos relative : logs) {
            h.assertTrue(
                    GameTestSupport.observeVisible(h, c, h.absolutePos(relative)),
                    "fixture log should be visible at " + relative);
        }
        ToolResult r = run(tools(c), "look_around", "{}");
        h.assertTrue(r.content().contains("oak_log"), "result was " + r.content());
        h.succeed();
    }

    @GameTest(maxTicks = 100)
    public void pointingAtASelectedChestRefusesAReplacement(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        h.setBlock(5, 2, 2, Blocks.CHEST);
        h.setBlock(6, 2, 2, Blocks.CHEST);
        ToolExecutor tool = tools(c);
        BlockPos selected = h.absolutePos(new BlockPos(5, 2, 2));
        JsonObject args = new JsonObject();
        args.addProperty("x", selected.getX() + 0.5);
        args.addProperty("y", selected.getY() + 0.5);
        args.addProperty("z", selected.getZ() + 0.5);
        args.addProperty("expect", "minecraft:chest");
        ToolResult ok = runArgs(tool, "point_at", args);
        h.assertFalse(ok.error(), "a chest still there is pointed at: " + ok.content());

        h.setBlock(5, 2, 2, Blocks.STONE);
        ToolResult replaced = runArgs(tool, "point_at", args);
        h.assertTrue(replaced.error(), "a replaced target is refused");
        h.assertTrue(
                replaced.content().contains("stone"), "the refusal names the current block: " + replaced.content());

        BlockPos other = h.absolutePos(new BlockPos(6, 2, 2));
        JsonObject second = new JsonObject();
        second.addProperty("x", other.getX() + 0.5);
        second.addProperty("y", other.getY() + 0.5);
        second.addProperty("z", other.getZ() + 0.5);
        second.addProperty("expect", "minecraft:chest");
        h.assertFalse(runArgs(tool, "point_at", second).error(), "the other chest is still pointed at");
        h.succeed();
    }

    @GameTest(maxTicks = 100)
    public void setNameRenamesCompanionAndUpdatesPrompt(GameTestHelper h) {
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var server = h.getLevel().getServer();
        ServerRuntime state = GameTestSupport.runtime(server);
        CompanionEntity companion = CompanionManager.get(server).summon(owner);

        ToolResult renamed = runAs(
                tools(companion),
                "set_name",
                "{\"name\":\"  Bob  \"}",
                new Caller(owner.getUUID(), owner.getName().getString(), AccessLevel.OWNER));
        h.assertTrue(
                !renamed.error() && renamed.content().equals("my name is now Bob"), "result was " + renamed.content());
        h.assertTrue(
                companion.getName().getString().equals("Bob"),
                "tag name was " + companion.getName().getString());
        h.assertTrue(companion.isCustomNameVisible(), "the name tag must be visible");
        h.assertTrue(
                state.profiles().profile(owner.getUUID()).name().equals("Bob"),
                "the name should be kept in the owner's profile");

        var prompt = state.sessions().currentPrompt(owner.getUUID());
        h.assertTrue(prompt.isPresent() && prompt.get().contains("You are Bob"), "prompt: " + prompt);

        h.assertTrue(CompanionManager.get(server).dismiss(owner), "the companion should be dismissed");
        CompanionEntity again = CompanionManager.get(server).summon(owner);
        h.assertTrue(again.getName().getString().equals("Bob"), "the name should survive a dismiss");
        h.succeed();
    }

    @GameTest
    public void setNameRejectsBadNamesAndGuests(GameTestHelper h) {
        ServerPlayer owner = GameTestSupport.mockPlayerAt(h, 2, 2, 2);
        var server = h.getLevel().getServer();
        CompanionEntity companion = CompanionManager.get(server).summon(owner);
        ToolExecutor tools = tools(companion);

        ToolResult blank = runAs(
                tools,
                "set_name",
                "{\"name\":\"   \"}",
                new Caller(owner.getUUID(), owner.getName().getString(), AccessLevel.OWNER));
        h.assertTrue(
                blank.error() && blank.content().equals("Invalid name. " + CompanionName.PROBLEM),
                "result was " + blank.content());

        ToolResult tooLong = runAs(
                tools,
                "set_name",
                "{\"name\":\"" + "x".repeat(CompanionName.MAX_LENGTH + 1) + "\"}",
                new Caller(owner.getUUID(), owner.getName().getString(), AccessLevel.OWNER));
        h.assertTrue(tooLong.error(), "an over-long name must be rejected");

        ToolResult guest = runAs(
                tools, "set_name", "{\"name\":\"Bob\"}", new Caller(owner.getUUID(), "guest", AccessLevel.TRUSTED));
        h.assertTrue(guest.error() && guest.content().contains("not available"), "result was " + guest.content());
        h.assertTrue(!companion.getName().getString().equals("Bob"), "a guest must not rename the companion");
        h.succeed();
    }

    @GameTest
    public void getInventoryListsItems(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolExecutor tools = tools(c);
        h.assertTrue(
                run(tools, "get_inventory", "{}")
                        .content()
                        .equals(
                                "Inventory is empty\nWearing: nothing; holding: nothing; combat: bodyguard/balanced; hunger 20/20; experience 0 levels (0 points)"),
                "should start empty");
        c.inventory().addItem(new ItemStack(Items.OAK_LOG, 5));
        c.addExperience(20);
        ToolResult r = run(tools, "get_inventory", "{}");
        h.assertTrue(
                r.content()
                        .equals(
                                "Inventory: oak_log×5\nWearing: nothing; holding: nothing; combat: bodyguard/balanced; hunger 20/20; experience 2 levels (20 points)"),
                "result was " + r.content());
        h.succeed();
    }

    @GameTest
    public void invalidArgumentsNeverStartTasks(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolResult r = run(tools(c), "mine_blocks", "{\"block\":\"oak_log\",\"count\":500}");
        h.assertTrue(r.error(), "count over the maximum must be rejected");
        h.succeed();
    }

    @GameTest
    public void obtainToolRejectsUnknown(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolResult r = run(tools(c), "obtain_item", "{\"item\":\"nonsense:x\",\"count\":1}");
        h.assertTrue(r.error() && r.content().equals("unknown item: nonsense:x"), "result was " + r.content());
        h.succeed();
    }

    @GameTest
    public void registryIncludesFeatureContributions(GameTestHelper h) {
        List<String> names = FriendaiTools.create(() -> 32).specs().stream()
                .map(ToolSpec::name)
                .toList();
        Set<String> expected = Set.of(
                "follow_player",
                "stay",
                "go_to",
                "ride_to",
                "cruise_boat",
                "glide_to",
                "jump",
                "set_pace",
                "fell_tree",
                "mine_blocks",
                "mine_block_at",
                "pickup_items",
                "give_items",
                "bring_like_held",
                "request_owner_item",
                "sort_chests",
                "enter_room",
                "replant_sapling",
                "feed_composter",
                "collect_eggs",
                "strip_log",
                "find_cave_exit",
                "read_terrain",
                "remember_sighting",
                "terrain_sightings",
                "guide_to_sighting",
                "owner_deaths",
                "forget_death_place",
                "guide_to_death_place",
                "build_cobblestone_generator",
                "prepare_foundation",
                "drop_items",
                "get_inventory",
                "place_block",
                "furnish_room",
                "use_block",
                "light_area",
                "clear_area",
                "store_items",
                "take_items",
                "sweep_structure_containers",
                "loot_containers",
                "check_container",
                "check_containers",
                "deposit_items",
                "find_stored_item",
                "move_items",
                "craft_item",
                "get_recipe",
                "smelt_items",
                "cook_food",
                "collect_smelted",
                "enchant_item",
                "anvil_item",
                "grindstone_item",
                "attack",
                "attack_player",
                "defend_village",
                "trigger_raid",
                "defeat_wither",
                "fight_dragon",
                "activate_end_portal",
                "complete_trial_chamber",
                "configure_beacon",
                "open_vault",
                "get_combat_settings",
                "set_combat_settings",
                "equip_item",
                "eat",
                "get_food",
                "allow_food",
                "forbid_food",
                "reset_food_rule",
                "get_food_rules",
                "farm",
                "establish_farm",
                "plan_farm",
                "tend_farm",
                "use_bonemeal",
                "breed_animals",
                "shear",
                "milk",
                "tame_animal",
                "ride_mount",
                "lead_animals",
                "harvest_honey",
                "fish",
                "obtain_item",
                "plan_obtain",
                "search_resource",
                "find_target",
                "search_hint",
                "known_resources",
                "explore_ocean_monument",
                "explore_end_city",
                "remember_place",
                "find_place",
                "go_to_place",
                "rename_place",
                "forget_place",
                "blueprint_help",
                "preview_structure",
                "build_structure",
                "save_blueprint",
                "list_blueprints",
                "build_special",
                "plan_special",
                "find_trees",
                "look_around",
                "find_blocks",
                "find_placed",
                "player_view",
                "describe_block",
                "survey_area",
                "survey_underground",
                "trust_player",
                "untrust_player",
                "show_inventory",
                "set_name",
                "set_follow_mode",
                "stop",
                "find_traders",
                "inspect_trader",
                "refresh_trades",
                "wait_for_restock",
                "level_trader",
                "barter",
                "known_trades",
                "plan_trade",
                "trade_item",
                "queue_add",
                "plan_help",
                "plan_validate",
                "queue_show",
                "queue_edit",
                "look_at",
                "point_at",
                "turn",
                "sneak",
                "emote",
                "sit",
                "stand",
                "wait",
                "swap_hands",
                "set_idle_behavior",
                "set_follow_distance",
                "step",
                "back_away",
                "approach",
                "circle",
                "interact_entity",
                "read_navigation_item",
                "mount",
                "dismount",
                "fill_bottle",
                "handle_spawner",
                "place_end_crystal",
                "charge_respawn_anchor",
                "cure_villager",
                "brush_block",
                "empty_decorated_pot",
                "use_cauldron",
                "use_bucket",
                "redstone_mechanism",
                "sleep",
                "throw_item",
                "extinguish_fire",
                "create_item",
                "fly_to",
                "execute_command",
                "set_goal",
                "update_goal",
                "finish_goal",
                "use_skill",
                "list_skills",
                "skill_help",
                "manage_skill",
                "request_tools",
                "request_plan",
                "start_free_time",
                "end_free_time",
                "choose_activity",
                "recover_drops",
                "forget_drops",
                "dropped_items",
                "excavate",
                "obtain_items",
                "brew_potion",
                "plan_brew",
                "plan_patch",
                "replan_plan",
                "search_structure",
                "find_structure",
                "travel_through_portal",
                "set_routine",
                "list_routines",
                "cancel_routine",
                "request_help",
                "accept_help",
                "decline_help",
                "offer_handoff",
                "accept_handoff",
                "start_shared_objective",
                "set_leader",
                "lead_follow",
                "tell_teammate",
                "assign_task",
                "team_status",
                "share_items",
                "request_team_item",
                "swap_items",
                "collect_leftovers");
        Set<String> actual = new HashSet<>(names);
        h.assertTrue(
                actual.equals(expected),
                "registry tool set differs: missing=" + difference(expected, actual) + ", unexpected="
                        + difference(actual, expected));
        h.assertValueEqual((long) names.size(), names.stream().distinct().count(), "tool names are unique");
        h.succeed();
    }

    private static Set<String> difference(Set<String> left, Set<String> right) {
        Set<String> difference = new HashSet<>(left);
        difference.removeAll(right);
        return difference;
    }

    @GameTest
    public void guestSeesOnlyLookAround(GameTestHelper h) {
        List<String> names =
                FriendaiTools.create(() -> 32).specs(dev.friendai.execution.tool.AccessLevel.GUEST).stream()
                        .map(ToolSpec::name)
                        .toList();
        h.assertTrue(names.equals(List.of("look_around")), "names were " + names);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void standToolLetsSitTaskFinish(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolExecutor tools = tools(companion);

        ToolResult sit = run(tools, "sit", "{}");
        h.assertTrue(!sit.error(), "sit result was " + sit.content());
        h.assertTrue(companion.body().sitting(), "companion did not sit");
        h.assertTrue(
                companion
                        .executionCoordinator()
                        .current()
                        .map(task -> task.type().equals("sit"))
                        .orElse(false),
                "sit task should be current");

        ToolResult stand = run(tools, "stand", "{}");
        h.assertTrue(!stand.error(), "stand result was " + stand.content());
        h.assertFalse(companion.body().sitting(), "stand tool left the companion sitting");
        h.succeedWhen(() -> h.assertTrue(
                companion
                        .executionCoordinator()
                        .current()
                        .map(task -> !task.type().equals("sit"))
                        .orElse(true),
                "sit task did not finish after stand"));
    }

    @GameTest
    public void queueAddAcceptsTaskTools(GameTestHelper h) {
        ToolSpec spec = FriendaiTools.create(() -> 32).specs().stream()
                .filter(s -> s.name().equals("queue_add"))
                .findFirst()
                .orElseThrow();
        JsonArray allowed = spec.parametersSchema()
                .getAsJsonObject("properties")
                .getAsJsonObject("steps")
                .getAsJsonObject("items")
                .getAsJsonObject("properties")
                .getAsJsonObject("tool")
                .getAsJsonArray("enum");
        List<String> names = new java.util.ArrayList<>();
        allowed.forEach(entry -> names.add(entry.getAsString()));
        for (String tool :
                List.of("place_block", "use_block", "light_area", "store_items", "take_items", "check_container")) {
            h.assertTrue(names.contains(tool), tool + " missing from " + names);
        }
        h.succeed();
    }

    @GameTest
    public void mineAtOutsideHeightIsRejected(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolResult r = run(tools(c), "mine_block_at", "{\"x\":0,\"y\":100000,\"z\":0}");
        // The schema bounds y before the tool sees it, so the height the model asked for is refused as an argument.
        h.assertTrue(
                r.error() && r.content().startsWith("Invalid arguments for mine_block_at: 'y'"),
                "result was " + r.content());
        h.succeed();
    }

    @GameTest
    public void placeToolRejectsNonBlockAndPartialCoords(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolResult nonBlock = run(tools(c), "place_block", "{\"block\":\"minecraft:stick\"}");
        h.assertTrue(
                nonBlock.error() && nonBlock.content().equals("minecraft:stick is not a block"),
                "result was " + nonBlock.content());
        ToolResult partial = run(tools(c), "place_block", "{\"block\":\"minecraft:stone\",\"x\":1}");
        h.assertTrue(
                partial.error() && partial.content().equals("give all of x, y, z or none"),
                "result was " + partial.content());
        h.succeed();
    }

    private static String coords(BlockPos p) {
        return p.getX() + " " + p.getY() + " " + p.getZ();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void findBlocksListsNearestFirst(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(9, 2, 2, Blocks.IRON_BLOCK);
        h.setBlock(5, 2, 2, Blocks.IRON_BLOCK);
        h.setBlock(12, 2, 2, Blocks.IRON_BLOCK);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 4);
        for (BlockPos relative : List.of(new BlockPos(5, 2, 2), new BlockPos(9, 2, 2), new BlockPos(12, 2, 2))) {
            h.assertTrue(
                    GameTestSupport.observeVisible(h, c, h.absolutePos(relative)),
                    "fixture iron block should be directly visible at " + relative);
        }
        ToolResult r = run(tools(c), "find_blocks", "{\"block\":\"minecraft:iron_block\",\"limit\":2}");
        h.assertTrue(!r.error(), "error: " + r.content());
        h.assertTrue(
                r.content().startsWith("2 minecraft:iron_block nearest first (2 observed, 0 remembered): "),
                "content was " + r.content());
        h.assertTrue(r.content().contains("observed now"), "evidence is not named: " + r.content());
        String nearest = coords(h.absolutePos(new BlockPos(5, 2, 2))) + " (";
        String second = coords(h.absolutePos(new BlockPos(9, 2, 2))) + " (";
        String cut = coords(h.absolutePos(new BlockPos(12, 2, 2))) + " (";
        int nearestAt = r.content().indexOf(nearest);
        int secondAt = r.content().indexOf(second);
        h.assertTrue(nearestAt >= 0 && secondAt > nearestAt, "order was " + r.content());
        h.assertTrue(!r.content().contains(cut), "the far block must be cut by the limit: " + r.content());
        h.succeed();
    }

    /**
     * A live session: "break the cactus near us" was answered "I see no cactus" because the model asked for 8 blocks
     * and the cactus stood 11 away. An empty answer now names the nearest known block past the radius.
     */
    @GameTest(structure = GameTestArenas.ARENA_16)
    public void findBlocksNamesTheNearestBlockJustPastTheRadius(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos far = new BlockPos(13, 2, 4);
        h.setBlock(far, Blocks.CHISELED_RESIN_BRICKS);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 4);
        h.assertTrue(GameTestSupport.observeVisible(h, c, h.absolutePos(far)), "fixture block should be visible");
        ToolResult r = run(tools(c), "find_blocks", "{\"block\":\"minecraft:chiseled_resin_bricks\",\"radius\":8}");
        h.assertTrue(!r.error(), "error: " + r.content());
        h.assertTrue(
                r.content()
                                .startsWith(
                                        "no minecraft:chiseled_resin_bricks observed or remembered within 8 blocks, but the nearest")
                        && r.content().contains(coords(h.absolutePos(far))),
                "content was " + r.content());
        h.succeed();
    }

    /**
     * "Mine that diamond" right after a summon: the passive sweeps had not reached the ore in plain view yet and the
     * companion said it saw none. A deliberate look now finds it, while ore sealed inside stone stays unseen.
     */
    @GameTest(structure = GameTestArenas.ARENA_16)
    public void findBlocksLooksForAVisibleBlockItHasNotSeenYet(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos inView = new BlockPos(10, 2, 4);
        h.setBlock(inView, Blocks.DIAMOND_ORE);
        BlockPos sealed = new BlockPos(10, 3, 11);
        for (int x = 9; x <= 11; x++) {
            for (int y = 2; y <= 4; y++) {
                for (int z = 10; z <= 12; z++) h.setBlock(x, y, z, Blocks.STONE);
            }
        }
        h.setBlock(sealed, Blocks.DIAMOND_ORE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 4);
        c.setOwner(java.util.UUID.randomUUID());
        ToolResult r = run(tools(c), "find_blocks", "{\"block\":\"minecraft:diamond_ore\",\"radius\":16}");
        h.assertTrue(!r.error() && r.content().contains(coords(h.absolutePos(inView))), "content was " + r.content());
        h.assertTrue(
                !r.content().contains(coords(h.absolutePos(sealed))), "sealed ore must stay unseen: " + r.content());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_32, maxTicks = 100)
    public void findBlocksReportsAnIncompleteFocusedLook(GameTestHelper h) {
        GameTestSupport.platform(h, 32);
        for (int x = 4; x < 20; x++) {
            for (int y = 1; y < 17; y++) {
                for (int z = 4; z < 20; z++) {
                    boolean shell = x == 4 || x == 19 || y == 1 || y == 16 || z == 4 || z == 19;
                    h.setBlock(x, y, z, shell ? Blocks.STONE : Blocks.CHISELED_TUFF_BRICKS);
                }
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(java.util.UUID.randomUUID());
        ToolResult r = run(tools(c), "find_blocks", "{\"block\":\"minecraft:chiseled_tuff_bricks\",\"radius\":32}");
        h.assertTrue(
                !r.error()
                        && r.content().contains("focused look")
                        && r.content().contains("incomplete"),
                "a bounded search must disclose an incomplete look: " + r.content());
        h.succeed();
    }

    @GameTest
    public void findBlocksNone(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolResult r = run(tools(c), "find_blocks", "{\"block\":\"minecraft:sponge\",\"radius\":8}");
        h.assertTrue(
                !r.error()
                        && r.content()
                                .equals(
                                        "no minecraft:sponge observed or remembered within 8 blocks; "
                                                + "use search_resource to search for it, or look_around for a visible exposure"),
                "content was " + r.content());
        h.succeed();
    }

    @GameTest
    public void queueAddRejectsInvalidSteps(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolResult nonPlannable = run(tools(c), "queue_add", "{\"steps\":[{\"tool\":\"stay\"}]}");
        h.assertTrue(nonPlannable.error(), "result was " + nonPlannable.content());
        ToolResult badArgs = run(
                tools(c),
                "queue_add",
                "{\"steps\":[{\"tool\":\"drop_items\",\"args\":\"{\\\"item\\\":\\\"minecraft:dirt\\\"}\"}]}");
        h.assertTrue(
                badArgs.error() && badArgs.content().equals("Invalid plan: step 1: missing required argument 'count'"),
                "result was " + badArgs.content());
        h.succeed();
    }

    @GameTest
    public void queueAddAcceptsArgsObject(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolResult r = run(
                tools(c),
                "queue_add",
                "{\"steps\":[{\"tool\":\"drop_items\",\"args\":{\"item\":\"minecraft:dirt\",\"count\":1}}]}");
        h.assertFalse(r.error(), "an object args step is accepted: " + r.content());
        h.assertTrue(r.content().startsWith("plan #"), "result was " + r.content());
        h.succeed();
    }

    @GameTest
    public void queueAddStartsPlan(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        UUID owner = UUID.randomUUID();
        c.setOwner(owner);
        c.inventory().addItem(new ItemStack(Items.DRIPSTONE_BLOCK, 1));
        ToolResult r = runAs(
                tools(c),
                "queue_add",
                "{\"goal\":\"tidy\",\"steps\":[{\"tool\":\"drop_items\",\"args\":\"{\\\"item\\\":\\\"minecraft:dripstone_block\\\",\\\"count\\\":1}\"}]}",
                new Caller(owner, "owner", AccessLevel.OWNER));
        h.assertTrue(!r.error() && r.content().startsWith("plan #"), "result was " + r.content());
        var queue = c.executionCoordinator().queue();
        h.assertTrue(
                queue.planCount() == 1,
                "the plan should be in the queue: jobs=" + queue.jobCount() + ", plans=" + queue.plans() + ", archive="
                        + queue.archives());
        h.succeed();
    }

    @GameTest
    public void farmToolRejectsStick(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolResult r = run(tools(c), "farm", "{\"crop\":\"minecraft:stick\"}");
        h.assertTrue(
                r.error() && r.content().contains("minecraft:stick is not something I can plant"),
                "result was " + r.content());
        h.succeed();
    }

    @GameTest
    public void breedToolRejectsHorse(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolResult r = run(tools(c), "breed_animals", "{\"target\":\"minecraft:horse\",\"pairs\":1}");
        h.assertTrue(r.error() && r.content().equals("I can't breed minecraft:horse"), "result was " + r.content());
        h.succeed();
    }

    @GameTest
    public void attackToolRefusals(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolExecutor tools = tools(c);
        ToolResult villager = runAs(
                tools,
                "attack",
                "{\"target\":\"minecraft:villager\",\"count\":1}",
                new Caller(UUID.randomUUID(), "Trusted", AccessLevel.TRUSTED));
        h.assertTrue(
                villager.error() && villager.content().equals("I won't attack minecraft:villager"),
                "a trusted player's order must not lift the rule: " + villager.content());
        ToolResult player = run(tools, "attack", "{\"target\":\"minecraft:player\",\"count\":1}");
        h.assertTrue(
                player.error() && player.content().equals("use attack_player for players"),
                "result was " + player.content());
        ToolResult unknown = run(tools, "attack", "{\"target\":\"nonsense:mob\",\"count\":1}");
        h.assertTrue(
                unknown.error() && unknown.content().equals("unknown mob: nonsense:mob"),
                "result was " + unknown.content());
        h.succeed();
    }

    @GameTest
    public void ownerOrderAttacksProtectedSpecies(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        // The queued job re-reads the caller against the companion's owner, so the fixture must have one: with an
        // ownerless companion an accepted owner order becomes a guest call when the job starts.
        java.util.UUID owner = java.util.UUID.randomUUID();
        c.setOwner(owner);
        Caller ownerCaller = new Caller(owner, "", AccessLevel.OWNER);
        ToolExecutor tools = tools(c);
        ToolResult golem = runAs(tools, "attack", "{\"target\":\"minecraft:iron_golem\",\"count\":1}", ownerCaller);
        h.assertTrue(
                !golem.error() && golem.content().startsWith("task #"),
                "the owner's order should start the hunt: " + golem.content());
        h.assertTrue(
                c.executionCoordinator()
                        .current()
                        .map(task -> task.type().equals("attack"))
                        .orElse(false),
                "the hunt task should be running");
        c.executionCoordinator().stop("test");
        ToolResult companion = runAs(
                tools,
                "attack",
                "{\"target\":\"" + BuiltInRegistries.ENTITY_TYPE.getKey(FriendaiEntities.COMPANION) + "\",\"count\":1}",
                ownerCaller);
        h.assertTrue(companion.error(), "a companion must stay off limits: " + companion.content());
        h.succeed();
    }

    @GameTest
    public void setCombatSettingsTool(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolResult r = run(tools(c), "set_combat_settings", "{\"protection\":\"guard\"}");
        h.assertTrue(!r.error() && r.content().contains("protection guard"), "result was " + r.content());
        h.assertValueEqual(
                c.combatSettings().protection(),
                dev.friendai.features.combat.ProtectionPolicy.GUARD,
                "protection policy");
        h.succeed();
    }

    @GameTest
    public void combatSettingsToolsRequireOwner(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolExecutor tools = tools(c);
        List<String> trustedSpecs = tools.specs(AccessLevel.TRUSTED).stream()
                .map(spec -> spec.name())
                .toList();
        h.assertFalse(trustedSpecs.contains("set_combat_settings"), "TRUSTED sees set_combat_settings");
        h.assertTrue(
                tools.specs(AccessLevel.OWNER).stream()
                        .anyMatch(spec -> spec.name().equals("set_combat_settings")),
                "OWNER lacks set_combat_settings");

        Caller trusted = new Caller(null, "", AccessLevel.TRUSTED);
        Caller guest = new Caller(null, "", AccessLevel.GUEST);
        for (Caller caller : List.of(trusted, guest)) {
            ToolResult set = runAs(tools, "set_combat_settings", "{\"protection\":\"self_only\"}", caller);
            h.assertTrue(set.error(), caller.access() + " changed settings: " + set.content());
        }
        h.assertValueEqual(
                c.combatSettings(),
                dev.friendai.features.combat.CombatSettings.defaults(),
                "unauthorized calls changed settings");
        h.succeed();
    }

    @GameTest
    public void setCombatSettingsRejectsInvalidFieldsAtomically(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolExecutor tools = tools(c);
        Caller owner = new Caller(null, "", AccessLevel.OWNER);
        ToolResult bad = runAs(tools, "set_combat_settings", "{\"protection\":\"guard\",\"pursuit_limit\":99}", owner);
        h.assertTrue(bad.error(), "out-of-range pursuit was accepted: " + bad.content());
        h.assertValueEqual(
                c.combatSettings().protection(),
                dev.friendai.features.combat.ProtectionPolicy.BODYGUARD,
                "the valid field was applied despite the invalid one");

        ToolResult unknown = runAs(tools, "set_combat_settings", "{\"protection\":\"friendship\"}", owner);
        h.assertTrue(unknown.error(), "unknown label was accepted: " + unknown.content());
        h.assertValueEqual(
                c.combatSettings(),
                dev.friendai.features.combat.CombatSettings.defaults(),
                "settings changed after a rejected request");
        h.succeed();
    }

    @GameTest
    public void setCombatSettingsPreservesUnspecifiedFields(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolExecutor tools = tools(c);
        Caller owner = new Caller(null, "", AccessLevel.OWNER);
        ToolResult set = runAs(
                tools,
                "set_combat_settings",
                "{\"style\":\"ranged\",\"splash_potions\":true,\"pursuit_limit\":40,\"retreat\":\"conservative\"}",
                owner);
        h.assertFalse(set.error(), "valid settings failed: " + set.content());
        ToolResult update = runAs(tools, "set_combat_settings", "{\"protection\":\"avoid_combat\"}", owner);
        h.assertFalse(update.error(), "partial settings update failed: " + update.content());
        h.assertValueEqual(
                c.combatSettings().protection(),
                dev.friendai.features.combat.ProtectionPolicy.AVOID_COMBAT,
                "protection");
        h.assertValueEqual(c.combatSettings().style(), dev.friendai.features.combat.FightingStyle.RANGED, "style");
        h.assertTrue(c.combatSettings().allowSplashPotions(), "partial update reset potion allowance");
        h.assertValueEqual(c.combatSettings().pursuitLimitBlocks(), 40, "partial update reset pursuit limit");
        h.assertValueEqual(
                c.combatSettings().retreatPreference(),
                dev.friendai.features.combat.RetreatPreference.CONSERVATIVE,
                "partial update reset retreat preference");
        h.succeed();
    }

    @GameTest
    public void getCombatSettingsReportsPersistentPolicy(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolExecutor tools = tools(c);
        Caller owner = new Caller(null, "", AccessLevel.OWNER);
        runAs(tools, "set_combat_settings", "{\"protection\":\"self_only\",\"style\":\"ranged\"}", owner);
        ToolResult get = runAs(tools, "get_combat_settings", "{}", owner);
        h.assertFalse(get.error(), "get failed: " + get.content());
        h.assertTrue(get.content().contains("protection self_only"), "result was " + get.content());
        h.assertTrue(get.content().contains("style ranged"), "result was " + get.content());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void attackPlayerFollowsOwnerConsentAndTeams(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        String ownerName = "friendai-owner-" + UUID.randomUUID().toString().substring(0, 8);
        ServerPlayer owner = mockPlayerNamed(h, ownerName, 2, 2, 2);
        ServerPlayer target = mockPlayerNamed(
                h, "friendai-target-" + UUID.randomUUID().toString().substring(0, 8), 5, 2, 2);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 2, 2);
        c.setOwner(owner.getUUID());
        ToolExecutor tools = tools(c);

        ToolResult own = runAs(
                tools,
                "attack_player",
                "{\"name\":\"" + ownerName + "\"}",
                new Caller(owner.getUUID(), ownerName, AccessLevel.OWNER));
        h.assertTrue(
                !own.error() && own.content().startsWith("task #"),
                "the owner asking for it should start the fight: " + own.content());
        h.assertTrue(
                c.executionCoordinator()
                        .current()
                        .map(task -> task.type().equals("attack_player"))
                        .orElse(false),
                "the attack task should be running");

        ToolResult stranger = runAs(
                tools,
                "attack_player",
                "{\"name\":\"" + ownerName + "\"}",
                new Caller(UUID.randomUUID(), "Mallory", AccessLevel.OWNER));
        h.assertTrue(
                stranger.error() && stranger.content().equals("I won't attack you"),
                "another caller must not target the owner: " + stranger.content());

        PlayerTeam team = h.getLevel()
                .getScoreboard()
                .addPlayerTeam("friendai_test_"
                        + UUID.randomUUID().toString().replace("-", "").substring(0, 10));
        team.setAllowFriendlyFire(false);
        h.getLevel().getScoreboard().addPlayerToTeam(owner.getName().getString(), team);
        h.getLevel().getScoreboard().addPlayerToTeam(target.getName().getString(), team);
        ToolResult friendly =
                run(tools, "attack_player", "{\"name\":\"" + target.getName().getString() + "\"}");
        h.assertTrue(
                friendly.error()
                        && friendly.content()
                                .equals("I can't hurt " + target.getName().getString() + " here"),
                "result was " + friendly.content());
        h.getLevel().getScoreboard().removePlayerTeam(team);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void ownerOrderedFightHitsTheOwner(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        String ownerName = "friendai-hit-owner-" + UUID.randomUUID().toString().substring(0, 8);
        ServerPlayer owner = mockPlayerNamed(h, ownerName, 2, 2, 2);
        owner.setGameMode(net.minecraft.world.level.GameType.SURVIVAL);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 2, 2);
        c.setOwner(owner.getUUID());
        c.inventory().addItem(new ItemStack(Items.STONE_SWORD));
        ToolResult r = runAs(
                tools(c),
                "attack_player",
                "{\"name\":\"" + ownerName + "\"}",
                new Caller(owner.getUUID(), ownerName, AccessLevel.OWNER));
        h.assertTrue(!r.error(), "result was " + r.content());
        h.succeedWhen(() -> h.assertTrue(
                owner.getHealth() < owner.getMaxHealth(),
                "the owner's health is still " + owner.getHealth() + " (mode " + owner.gameMode() + ", state "
                        + c.combatController().state() + ", distance " + c.distanceTo(owner) + ", task "
                        + c.executionCoordinator()
                                .current()
                                .map(task -> task.type())
                                .orElse("none") + ")"));
    }

    @GameTest
    public void attackPlayerIsOwnerOnly(GameTestHelper h) {
        List<String> trusted = FriendaiTools.create(() -> 32).specs(AccessLevel.TRUSTED).stream()
                .map(ToolSpec::name)
                .toList();
        List<String> owner = FriendaiTools.create(() -> 32).specs(AccessLevel.OWNER).stream()
                .map(ToolSpec::name)
                .toList();
        h.assertTrue(!trusted.contains("attack_player"), "trusted tools were " + trusted);
        h.assertTrue(owner.contains("attack_player"), "owner tools were " + owner);
        h.succeed();
    }

    private static ToolResult runArgs(ToolExecutor tools, String name, JsonObject args) {
        return tools.execute(new ToolCall("1", name, args, args.toString(), null));
    }

    private static JsonObject buildArgs(String generator, BlockPos at) {
        JsonObject args = new JsonObject();
        args.addProperty("generator", generator);
        args.addProperty("x", at.getX());
        args.addProperty("y", at.getY());
        args.addProperty("z", at.getZ());
        return args;
    }

    private static JsonObject blueprintArgs(String blueprint, BlockPos at) {
        JsonObject args = new JsonObject();
        args.addProperty("blueprint", blueprint);
        args.addProperty("x", at.getX());
        args.addProperty("y", at.getY());
        args.addProperty("z", at.getZ());
        return args;
    }

    private static Blueprint parseBlueprint(String json) {
        ParseResult result = BlueprintParser.parse(json, BlueprintResolver.knownState());
        if (result.blueprint().isEmpty()) {
            throw new IllegalArgumentException("could not parse: " + result.errors());
        }
        return result.blueprint().get();
    }

    /** Every cell the blueprint would place at this origin, rotated 0°. */
    private static List<BlockPos> cellsOf(Blueprint blueprint, BlockPos origin) {
        List<BlockPos> cells = new java.util.ArrayList<>();
        for (var spec : blueprint.blocks()) {
            cells.add(origin.offset(spec.x(), spec.y(), spec.z()));
        }
        return cells;
    }

    /** The record a build leaves behind: its site, options, parts and the cells it still has to place. */
    private static void saveResumeRecord(
            GameTestHelper h,
            Blueprint blueprint,
            BlockPos origin,
            boolean clearSite,
            Set<PartKind> parts,
            List<BlockPos> remaining,
            String id) {
        BlueprintStore.forLevel(h.getLevel())
                .saveInProgress(
                        id,
                        blueprint,
                        origin,
                        net.minecraft.world.level.block.Rotation.NONE,
                        clearSite,
                        false,
                        List.of(),
                        parts,
                        remaining,
                        "",
                        h.getLevel().dimension().identifier().toString());
    }

    /** The terminal status and summary of the task the entity's coordinator ran. */
    private static final class TaskOutcome implements dev.friendai.server.execution.TaskEventSink {
        dev.friendai.task.TaskStatus status;
        String summary = "";

        @Override
        public void onFinished(int id, String toolName, dev.friendai.task.TaskStatus status, String summary) {
            this.status = status;
            this.summary = summary == null ? "" : summary;
        }

        @Override
        public void onCancelled(int id, String toolName, String reason) {}
    }

    private static final String PLATFORM_3 =
            "{\"type\":\"platform\",\"width\":3,\"depth\":3,\"block\":\"minecraft:stone\"}";
    /** A three-cell pad with a name of its own, so its resume records cannot match another test's blueprint. */
    private static final String PAD_127 = """
            {"name":"pad127",
             "palette":{"S":"minecraft:stone"},
             "ops":[{"op":"box","from":[0,0,0],"to":[2,0,0],"block":"S"}]}
            """;
    /** HOUSE_5 under another name, so its resume records stay this test's own. */
    private static final String HUT_127 = """
            {"name":"hut127",
             "palette":{"C":"minecraft:cobblestone","P":"minecraft:oak_planks","R":"minecraft:oak_slab"},
             "ops":[{"op":"box","from":[0,0,0],"to":[4,0,4],"block":"C"},
                    {"op":"walls","from":[0,1,0],"to":[4,2,4],"block":"P"},
                    {"op":"roof","from":[0,3,0],"to":[4,3,4],"style":"flat","block":"R"}]}
            """;

    private static final String PAD_127_ID = "127a127a127a127a127a127a127a127a";
    private static final String PAD_127_FRESH_ID = "127b127b127b127b127b127b127b127b";
    private static final String PAD_127_PREVIEW_ID = "127c127c127c127c127c127c127c127c";
    private static final String HUT_127_ID = "127d127d127d127d127d127d127d127d";

    private static final String HOUSE_5 = """
            {"name":"hut",
             "palette":{"C":"minecraft:cobblestone","P":"minecraft:oak_planks","R":"minecraft:oak_slab"},
             "ops":[{"op":"box","from":[0,0,0],"to":[4,0,4],"block":"C"},
                    {"op":"walls","from":[0,1,0],"to":[4,2,4],"block":"P"},
                    {"op":"roof","from":[0,3,0],"to":[4,3,4],"style":"flat","block":"R"}]}
            """;

    @GameTest
    public void helpMentionsOpsAndGenerators(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolResult r = run(tools(c), "blueprint_help", "{}");
        h.assertTrue(!r.error(), "error: " + r.content());
        h.assertTrue(r.content().contains("\"ops\""), "content was " + r.content());
        h.assertTrue(r.content().contains("house"), "content was " + r.content());
        h.assertTrue(r.content().contains("tower"), "content was " + r.content());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void previewText(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.STONE, 9));
        BlockPos at = h.absolutePos(new BlockPos(4, 2, 4));
        ToolResult r = runArgs(tools(c), "preview_structure", buildArgs(PLATFORM_3, at));
        h.assertTrue(!r.error(), "error: " + r.content());
        h.assertTrue(r.content().contains("blocks to place"), "content was " + r.content());
        h.assertTrue(r.content().contains("materials:"), "content was " + r.content());
        h.assertTrue(r.content().contains("site: clear"), "content was " + r.content());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void previewBillsOnlyMissingBlocks(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.STONE, 9));
        BlockPos at = h.absolutePos(new BlockPos(4, 2, 4));
        h.setBlock(4, 2, 4, Blocks.STONE);
        ToolResult r = runArgs(tools(c), "preview_structure", buildArgs(PLATFORM_3, at));
        h.assertTrue(!r.error(), "error: " + r.content());
        h.assertTrue(r.content().contains("8 blocks to place"), "content was " + r.content());
        h.assertTrue(r.content().contains("1 already placed"), "content was " + r.content());
        h.assertTrue(r.content().contains("materials: 8 × minecraft:stone"), "content was " + r.content());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void previewDescribesOnlyTheSelectedParts(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        BlockPos at = h.absolutePos(new BlockPos(2, 2, 2));
        JsonObject args = blueprintArgs(HOUSE_5, at);
        args.add("parts", JsonParser.parseString("[\"roof\"]"));
        ToolResult r = runArgs(tools(c), "preview_structure", args);
        h.assertTrue(!r.error(), "error: " + r.content());
        h.assertTrue(r.content().contains("25 blocks to place"), "content was " + r.content());
        h.assertTrue(r.content().contains("parts: roof 25"), "content was " + r.content());
        h.assertTrue(r.content().contains("25 × minecraft:oak_slab"), "content was " + r.content());
        h.assertFalse(r.content().contains("minecraft:oak_planks"), "walls were not selected: " + r.content());
        h.assertFalse(r.content().contains("minecraft:cobblestone"), "the floor was not selected: " + r.content());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void previewWithoutClearingReportsTheRefusal(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        BlockPos at = h.absolutePos(new BlockPos(4, 2, 4));
        h.setBlock(4, 2, 4, Blocks.DIRT);
        JsonObject kept = buildArgs(PLATFORM_3, at);
        kept.addProperty("clear_site", false);
        ToolResult refused = runArgs(tools(c), "preview_structure", kept);
        h.assertTrue(!refused.error(), "error: " + refused.content());
        h.assertTrue(
                refused.content().contains("the site isn't clear: minecraft:dirt"), "content was " + refused.content());
        h.assertFalse(refused.content().contains("site: clear"), "content was " + refused.content());
        ToolResult clearing = runArgs(tools(c), "preview_structure", buildArgs(PLATFORM_3, at));
        h.assertTrue(!clearing.error(), "error: " + clearing.content());
        h.assertTrue(clearing.content().contains("1 to clear"), "content was " + clearing.content());
        h.assertTrue(clearing.content().contains("site: clear"), "content was " + clearing.content());
        h.succeed();
    }

    @GameTest
    public void previewPartsThatMatchNothingFails(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        BlockPos at = h.absolutePos(new BlockPos(4, 2, 4));
        JsonObject args = buildArgs(PLATFORM_3, at);
        args.add("parts", JsonParser.parseString("[\"roof\"]"));
        ToolResult r = runArgs(tools(c), "preview_structure", args);
        h.assertTrue(r.error(), "should be an error: " + r.content());
        h.assertTrue(
                r.content().contains("the blueprint has no roof; omit parts to build all of it"),
                "content was " + r.content());
        h.succeed();
    }

    @GameTest
    public void previewErrorsListed(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        JsonObject args = new JsonObject();
        args.addProperty("blueprint", """
                {
                  "palette": { "C": "minecraft:not_a_block" },
                  "ops": [ { "op": "box", "from": [0,0,0], "to": [1,0,1], "block": "C" } ]
                }
                """);
        ToolResult r = runArgs(tools(c), "preview_structure", args);
        h.assertTrue(r.error(), "should be an error: " + r.content());
        h.assertTrue(r.content().contains("unknown block minecraft:not_a_block"), "content was " + r.content());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void saveFromLastPreview(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.STONE, 9));
        BlockPos at = h.absolutePos(new BlockPos(4, 2, 4));
        ToolResult preview = runArgs(tools(c), "preview_structure", buildArgs(PLATFORM_3, at));
        h.assertTrue(!preview.error(), "preview: " + preview.content());
        String name =
                "preview_hut_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        ToolResult saved = run(tools(c), "save_blueprint", "{\"name\":\"" + name + "\"}");
        h.assertTrue(!saved.error(), "error: " + saved.content());
        h.assertTrue(
                saved.content().equals("saved blueprint " + name + " (9 blocks)"), "content was " + saved.content());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void listShowsSaved(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        String name =
                "listed_tower_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        JsonObject save = new JsonObject();
        save.addProperty("name", name);
        save.addProperty("blueprint", """
                {
                  "palette": { "C": "minecraft:cobblestone" },
                  "ops": [ { "op": "box", "from": [0,0,0], "to": [1,1,1], "block": "C" } ]
                }
                """);
        ToolResult saved = runArgs(tools(c), "save_blueprint", save);
        h.assertTrue(!saved.error(), "save: " + saved.content());
        ToolResult listed = run(tools(c), "list_blueprints", "{\"query\":\"" + name + "\"}");
        h.assertTrue(!listed.error(), "list: " + listed.content());
        h.assertTrue(listed.content().contains(name), "content was " + listed.content());
        h.assertTrue(listed.content().contains("2×2×2"), "content was " + listed.content());
        h.succeed();
    }

    @GameTest
    public void listIncludesTemplates(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolResult r = run(tools(c), "list_blueprints", "{\"query\":\"plains_small\"}");
        h.assertTrue(!r.error(), "error: " + r.content());
        h.assertTrue(
                r.content().contains("minecraft:village/plains/houses/plains_small_house_1"),
                "content was " + r.content());
        h.succeed();
    }

    @GameTest
    public void listLimit30(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolResult r = run(tools(c), "list_blueprints", "{}");
        h.assertTrue(!r.error(), "error: " + r.content());
        long ids = java.util.regex.Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+")
                .matcher(r.content())
                .results()
                .count();
        h.assertTrue(ids > 0 && ids <= 30, "counted " + ids + " template ids in " + r.content());
        h.succeed();
    }

    @GameTest
    public void helpMentionsStructure(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolResult r = run(tools(c), "blueprint_help", "{}");
        h.assertTrue(!r.error(), "error: " + r.content());
        h.assertTrue(r.content().contains("structure"), "content was " + r.content());
        h.assertTrue(r.content().contains("gather"), "content was " + r.content());
        h.succeed();
    }

    @GameTest
    public void ownerEatOfRefusedFoodAllowsIt(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(UUID.randomUUID());
        c.inventory().addItem(new ItemStack(Items.ROTTEN_FLESH));
        ToolResult r = run(tools(c), "eat", "{\"item\":\"minecraft:rotten_flesh\"}");
        h.assertTrue(!r.error(), "result was " + r.content());
        h.assertTrue(c.foodRule("minecraft:rotten_flesh").orElse(false), "the owner naming it should allow it");
        h.assertTrue(
                c.executionCoordinator()
                        .current()
                        .map(task -> task.type().equals("eat"))
                        .orElse(false),
                "the eat task should be running");
        h.succeed();
    }

    @GameTest
    public void trustedPlayerCannotChangeFoodRules(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(UUID.randomUUID());
        c.inventory().addItem(new ItemStack(Items.ROTTEN_FLESH));
        Caller guest = new Caller(UUID.randomUUID(), "Bob", AccessLevel.TRUSTED);
        ToolResult eaten = runAs(tools(c), "eat", "{\"item\":\"minecraft:rotten_flesh\"}", guest);
        h.assertTrue(!eaten.error(), "eat result was " + eaten.content());
        h.assertTrue(
                c.foodRule("minecraft:rotten_flesh").isEmpty(), "a trusted player must not change the owner's rules");
        ToolResult allowed = runAs(tools(c), "allow_food", "{\"item\":\"minecraft:spider_eye\"}", guest);
        h.assertTrue(allowed.error(), "allow_food is owner-only, got " + allowed.content());
        h.succeed();
    }

    @GameTest
    public void foodRulesCanBeSetListedAndReset(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(UUID.randomUUID());
        ToolResult forbid = run(tools(c), "forbid_food", "{\"item\":\"minecraft:bread\"}");
        h.assertTrue(!forbid.error(), "forbid result was " + forbid.content());
        h.assertTrue(!Food.isSafe(c, new ItemStack(Items.BREAD), true), "forbidden bread must not be eaten");

        ToolResult allow = run(tools(c), "allow_food", "{\"item\":\"minecraft:spider_eye\"}");
        h.assertTrue(!allow.error(), "allow result was " + allow.content());
        h.assertTrue(Food.isSafe(c, new ItemStack(Items.SPIDER_EYE), false), "allowed spider eye must be eaten");

        ToolResult listed = run(tools(c), "get_food_rules", "{}");
        h.assertTrue(
                listed.content().contains("minecraft:bread") && listed.content().contains("minecraft:spider_eye"),
                "rules text was " + listed.content());

        ToolResult reset = run(tools(c), "reset_food_rule", "{\"item\":\"minecraft:bread\"}");
        h.assertTrue(!reset.error(), "reset result was " + reset.content());
        h.assertTrue(c.foodRule("minecraft:bread").isEmpty(), "bread should be back to the default");
        h.assertTrue(Food.isSafe(c, new ItemStack(Items.BREAD), true), "bread is safe by default");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void buildToolJoinsACrewPartAtAnActiveSite(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        ServerPlayer ownerPlayer = GameTestSupport.onlinePlayer(h, "crew-build-owner", 2, 2, 2, true)
                .player();
        java.util.UUID owner = ownerPlayer.getUUID();
        CompanionEntity first = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        CompanionEntity second = h.spawn(FriendaiEntities.COMPANION, 2, 2, 8);
        for (CompanionEntity body : List.of(first, second)) {
            body.setOwner(owner);
            body.bindCompanionId(dev.friendai.foundation.companion.CompanionId.create());
            dev.friendai.entity.CompanionManager.get(h.getLevel().getServer()).register(body);
            body.inventory().addItem(new ItemStack(Items.COBBLESTONE, 64));
        }
        String hut = """
                {"name":"crew_hut_tool","palette":{"C":"minecraft:cobblestone"},"ops":[
                  {"op":"box","from":[0,0,0],"to":[2,0,2],"block":"C"},
                  {"op":"walls","from":[0,1,0],"to":[2,2,2],"block":"C"},
                  {"op":"box","from":[0,3,0],"to":[2,3,2],"block":"C"}]}
                """;
        BlockPos at = h.absolutePos(new BlockPos(4, 2, 4));
        JsonObject floorArgs = blueprintArgs(hut, at);
        com.google.gson.JsonArray floorParts = new com.google.gson.JsonArray();
        floorParts.add("floor");
        floorArgs.add("parts", floorParts);
        ToolResult started = runArgs(tools(first), "build_structure", floorArgs);
        h.assertTrue(!started.error() && started.content().startsWith("task #"), "first part: " + started.content());
        BuildTask firstTask = (BuildTask) first.executionCoordinator().current().orElseThrow();
        Blueprint blueprint = BlueprintResolver.resolve(floorArgs, h.getLevel(), owner)
                .blueprint()
                .orElseThrow();
        BlueprintStore.forLevel(h.getLevel())
                .saveInProgress(
                        firstTask.buildId(),
                        blueprint,
                        at,
                        net.minecraft.world.level.block.Rotation.NONE,
                        true,
                        false,
                        List.of(),
                        Set.of(PartKind.FLOOR),
                        List.of(at),
                        "",
                        h.getLevel().dimension().identifier().toString());
        JsonObject wallArgs = blueprintArgs(hut, at);
        com.google.gson.JsonArray wallParts = new com.google.gson.JsonArray();
        wallParts.add("walls");
        wallArgs.add("parts", wallParts);
        ToolResult joined = runArgs(tools(second), "build_structure", wallArgs);
        h.assertTrue(!joined.error() && joined.content().startsWith("task #"), "crew join: " + joined.content());
        BuildTask secondTask =
                (BuildTask) second.executionCoordinator().current().orElseThrow();
        h.assertTrue(
                !secondTask.buildId().equals(firstTask.buildId()),
                "the joining companion gets its own record instead of resuming the active one");
        h.assertTrue(
                secondTask.saveData().contains("walls"),
                "the crew part keeps its requested parts: " + secondTask.saveData());
        h.assertTrue(
                secondTask.describe().contains("at " + at.getX() + " " + at.getY() + " " + at.getZ()),
                "the crew part builds at the active site: " + secondTask.describe());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void buildToolStartsTask(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.STONE, 9));
        BlockPos at = h.absolutePos(new BlockPos(4, 2, 4));
        ToolResult r = runArgs(tools(c), "build_structure", buildArgs(PLATFORM_3, at));
        h.assertTrue(!r.error() && r.content().startsWith("task #"), "result was " + r.content());
        h.assertTrue(
                c.executionCoordinator().current().get().type().equals("build_structure"),
                "build task should be current");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void buildUsesThePreviewedSite(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.STONE, 9));
        // No origin: the site is picked in front of the companion, and the preview must pin it.
        JsonObject args = new JsonObject();
        args.addProperty("generator", PLATFORM_3);
        ToolResult preview = runArgs(tools(c), "preview_structure", args);
        h.assertTrue(!preview.error(), "preview: " + preview.content());
        int start = preview.content().indexOf(" at ") + 4;
        String site = preview.content().substring(start, preview.content().indexOf(" facing", start));
        // The companion walks before ordering the build; the preview must still pin the site it showed.
        c.snapTo(c.getX() + 6.5, c.getY(), c.getZ() + 6.5, 0, 0);
        ToolResult built = run(tools(c), "build_structure", "{\"use_preview\":true}");
        h.assertTrue(!built.error() && built.content().startsWith("task #"), "result was " + built.content());
        var task = c.executionCoordinator().current().orElseThrow();
        h.assertTrue(
                task.describe().contains("at " + site),
                "the build must start at the previewed site " + site + ": " + task.describe());
        h.succeed();
    }

    @GameTest
    public void buildUsePreviewRefusesExtraArguments(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        BlockPos at = h.absolutePos(new BlockPos(4, 2, 4));
        JsonObject args = buildArgs(PLATFORM_3, at);
        args.addProperty("use_preview", true);
        ToolResult r = runArgs(tools(c), "build_structure", args);
        h.assertTrue(r.error(), "should be an error: " + r.content());
        h.assertTrue(
                r.content().contains("preview_structure with the new options first"), "content was " + r.content());
        h.assertTrue(c.executionCoordinator().current().isEmpty(), "no task may start");
        h.succeed();
    }

    @GameTest
    public void buildUsePreviewWithoutAPreviewRefuses(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolResult r = run(tools(c), "build_structure", "{\"use_preview\":true}");
        h.assertTrue(r.error(), "should be an error: " + r.content());
        h.assertTrue(r.content().contains("no preview to build"), "content was " + r.content());
        h.assertTrue(c.executionCoordinator().current().isEmpty(), "no task may start");
        h.succeed();
    }

    @GameTest
    public void buildUsePreviewRefusesAnotherDimension(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        BlockPos at = h.absolutePos(new BlockPos(4, 2, 4));
        c.rememberPreview(new dev.friendai.features.construction.minecraft.build.PreviewIntent(
                new dev.friendai.features.construction.blueprint.Blueprint(
                        "platform",
                        3,
                        1,
                        3,
                        List.of(
                                new dev.friendai.features.construction.blueprint.BlockSpec(0, 0, 0, "minecraft:stone"),
                                new dev.friendai.features.construction.blueprint.BlockSpec(1, 0, 0, "minecraft:stone"),
                                new dev.friendai.features.construction.blueprint.BlockSpec(
                                        2, 0, 0, "minecraft:stone"))),
                at,
                net.minecraft.world.level.block.Rotation.NONE,
                true,
                false,
                Set.of(),
                "minecraft:the_nether"));
        ToolResult r = run(tools(c), "build_structure", "{\"use_preview\":true}");
        h.assertTrue(r.error(), "should be an error: " + r.content());
        h.assertTrue(r.content().contains("the preview was in minecraft:the_nether"), "content was " + r.content());
        h.assertTrue(c.executionCoordinator().current().isEmpty(), "no task may start");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 800)
    public void buildResumesAnUnfinishedBuild(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.STONE, 9));
        Blueprint pad = parseBlueprint(PAD_127);
        BlockPos origin = h.absolutePos(new BlockPos(5, 2, 5));
        h.setBlock(5, 2, 5, Blocks.STONE);
        saveResumeRecord(
                h, pad, origin, true, Set.of(), List.of(origin.offset(1, 0, 0), origin.offset(2, 0, 0)), PAD_127_ID);
        ToolResult r = runArgs(tools(c), "build_structure", blueprintArgs(PAD_127, origin));
        h.assertTrue(!r.error() && r.content().startsWith("task #"), "result was " + r.content());
        BuildTask task = (BuildTask) c.executionCoordinator().current().orElseThrow();
        h.assertTrue(task.saveData().startsWith(PAD_127_ID), "the build must resume its record: " + task.saveData());
        h.succeedWhen(() -> {
            for (int x = 5; x <= 7; x++) {
                h.assertTrue(
                        h.getBlockState(new BlockPos(x, 2, 5)).is(Blocks.STONE),
                        "missing the resumed cell at " + x + ",2,5: " + h.getBlockState(new BlockPos(x, 2, 5)));
            }
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void buildRevisionAppliesClearSiteToAResumedBuild(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.STONE, 9));
        TaskOutcome outcome = new TaskOutcome();
        c.executionCoordinator().setEventSink(outcome);
        Blueprint pad = parseBlueprint(PAD_127);
        BlockPos origin = h.absolutePos(new BlockPos(5, 2, 5));
        h.setBlock(6, 2, 5, Blocks.DIRT);
        // The record allowed clearing; the new call refuses it, and that must reach the resumed build.
        saveResumeRecord(h, pad, origin, true, Set.of(), cellsOf(pad, origin), PAD_127_ID);
        JsonObject args = blueprintArgs(PAD_127, origin);
        args.addProperty("clear_site", false);
        ToolResult r = runArgs(tools(c), "build_structure", args);
        h.assertTrue(!r.error() && r.content().startsWith("task #"), "result was " + r.content());
        h.succeedWhen(() -> {
            h.assertTrue(outcome.status != null, "the refused build must report");
            h.assertTrue(outcome.status == dev.friendai.task.TaskStatus.FAILED, "summary was " + outcome.summary);
            h.assertTrue(
                    outcome.summary.contains("the site isn't clear: minecraft:dirt"), "summary was " + outcome.summary);
            h.assertTrue(h.getBlockState(new BlockPos(6, 2, 5)).is(Blocks.DIRT), "the dirt must stay");
            h.assertTrue(h.getBlockState(new BlockPos(5, 2, 5)).isAir(), "nothing may be built");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1600)
    public void buildRevisionNarrowsTheRemainingParts(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        // Only the floor is carried: a build of every part would stop for planks and place nothing.
        c.inventory().addItem(new ItemStack(Items.COBBLESTONE, 25));
        TaskOutcome outcome = new TaskOutcome();
        c.executionCoordinator().setEventSink(outcome);
        Blueprint hut = parseBlueprint(HUT_127);
        BlockPos origin = h.absolutePos(new BlockPos(3, 2, 3));
        saveResumeRecord(h, hut, origin, true, Set.of(), cellsOf(hut, origin), HUT_127_ID);
        JsonObject args = blueprintArgs(HUT_127, origin);
        args.add("parts", JsonParser.parseString("[\"floor\"]"));
        ToolResult r = runArgs(tools(c), "build_structure", args);
        h.assertTrue(!r.error() && r.content().startsWith("task #"), "result was " + r.content());
        h.succeedWhen(() -> {
            h.assertTrue(outcome.status != null, "the revised build must report");
            h.assertTrue(outcome.status == dev.friendai.task.TaskStatus.SUCCESS, "summary was " + outcome.summary);
            for (int x = 3; x <= 7; x++) {
                for (int z = 3; z <= 7; z++) {
                    h.assertTrue(
                            h.getBlockState(new BlockPos(x, 2, z)).is(Blocks.COBBLESTONE),
                            "missing the floor at " + x + ",2," + z + ": " + h.getBlockState(new BlockPos(x, 2, z)));
                }
            }
            h.assertTrue(h.getBlockState(new BlockPos(4, 3, 3)).isAir(), "the walls were not selected");
            h.assertTrue(h.getBlockState(new BlockPos(4, 5, 4)).isAir(), "the roof was not selected");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void buildRevisionRefusesANewFacingAfterProgress(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.STONE, 18));
        Blueprint pad = parseBlueprint(PAD_127);
        BlockPos started = h.absolutePos(new BlockPos(4, 2, 5));
        h.setBlock(4, 2, 5, Blocks.STONE);
        saveResumeRecord(
                h, pad, started, true, Set.of(), List.of(started.offset(1, 0, 0), started.offset(2, 0, 0)), PAD_127_ID);
        JsonObject turning = blueprintArgs(PAD_127, started);
        turning.addProperty("facing", "east");
        ToolResult refused = runArgs(tools(c), "build_structure", turning);
        h.assertTrue(refused.error(), "turning a started build must be refused: " + refused.content());
        h.assertTrue(refused.content().contains("already has blocks facing south"), "content was " + refused.content());
        h.assertTrue(c.executionCoordinator().current().isEmpty(), "no task may start");
        // Nothing placed yet: the same call may turn the record and continue with the new facing.
        BlockPos fresh = h.absolutePos(new BlockPos(9, 2, 9));
        saveResumeRecord(h, pad, fresh, true, Set.of(), cellsOf(pad, fresh), PAD_127_FRESH_ID);
        JsonObject freshTurning = blueprintArgs(PAD_127, fresh);
        freshTurning.addProperty("facing", "east");
        ToolResult startedTask = runArgs(tools(c), "build_structure", freshTurning);
        h.assertTrue(
                !startedTask.error() && startedTask.content().startsWith("task #"),
                "result was " + startedTask.content());
        BuildTask task = (BuildTask) c.executionCoordinator().current().orElseThrow();
        h.assertTrue(task.saveData().contains(",east,"), "the untouched record turns: " + task.saveData());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void previewBuildAppliesThePreviewedRevision(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.STONE, 9));
        TaskOutcome outcome = new TaskOutcome();
        c.executionCoordinator().setEventSink(outcome);
        Blueprint pad = parseBlueprint(PAD_127);
        BlockPos origin = h.absolutePos(new BlockPos(5, 2, 5));
        h.setBlock(6, 2, 5, Blocks.DIRT);
        saveResumeRecord(h, pad, origin, true, Set.of(), cellsOf(pad, origin), PAD_127_PREVIEW_ID);
        JsonObject args = blueprintArgs(PAD_127, origin);
        args.addProperty("clear_site", false);
        ToolResult preview = runArgs(tools(c), "preview_structure", args);
        h.assertTrue(!preview.error(), "preview: " + preview.content());
        h.assertTrue(
                preview.content().contains("the site isn't clear: minecraft:dirt"), "content was " + preview.content());
        ToolResult built = run(tools(c), "build_structure", "{\"use_preview\":true}");
        h.assertTrue(!built.error() && built.content().startsWith("task #"), "result was " + built.content());
        h.succeedWhen(() -> {
            h.assertTrue(outcome.status != null, "the previewed build must report");
            h.assertTrue(outcome.status == dev.friendai.task.TaskStatus.FAILED, "summary was " + outcome.summary);
            h.assertTrue(outcome.summary.contains("minecraft:dirt"), "summary was " + outcome.summary);
            h.assertTrue(h.getBlockState(new BlockPos(6, 2, 5)).is(Blocks.DIRT), "the dirt must stay");
            h.assertTrue(h.getBlockState(new BlockPos(5, 2, 5)).isAir(), "nothing may be built");
        });
    }

    private static void giveSorterMaterials(CompanionEntity c, int diamonds) {
        if (diamonds > 0) c.inventory().addItem(new ItemStack(Items.DIAMOND, diamonds));
        c.inventory().addItem(new ItemStack(Items.STICK, 4));
        c.inventory().addItem(new ItemStack(Items.DIRT, 1));
        c.inventory().addItem(new ItemStack(Items.COBBLESTONE, 5));
        c.inventory().addItem(new ItemStack(Items.HOPPER, 3));
        c.inventory().addItem(new ItemStack(Items.CHEST, 3));
        c.inventory().addItem(new ItemStack(Items.COMPARATOR, 1));
        c.inventory().addItem(new ItemStack(Items.REPEATER, 1));
        c.inventory().addItem(new ItemStack(Items.REDSTONE_TORCH, 1));
        c.inventory().addItem(new ItemStack(Items.REDSTONE, 3));
    }

    private static String sorterRequest(BlockPos anchor) {
        return "{\"kind\":\"sorter\",\"item\":\"minecraft:diamond\",\"x\":" + anchor.getX() + ",\"y\":" + anchor.getY()
                + ",\"z\":" + anchor.getZ() + ",\"facing\":\"south\"}";
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1400)
    public void sorterToolRoutesMatchingAndOverflowItems(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 8);
        giveSorterMaterials(c, 43);
        TaskOutcome outcome = new TaskOutcome();
        c.executionCoordinator().setEventSink(outcome);
        BlockPos anchor = h.absolutePos(new BlockPos(8, 3, 8));
        ToolResult r = runArgs(
                tools(c),
                "redstone_mechanism",
                JsonParser.parseString(sorterRequest(anchor)).getAsJsonObject());
        h.assertTrue(!r.error() && r.content().startsWith("task #"), "result was " + r.content());
        h.succeedWhen(() -> {
            h.assertTrue(outcome.status != null, "the sorter task must report");
            h.assertTrue(outcome.status == dev.friendai.task.TaskStatus.SUCCESS, "summary was " + outcome.summary);
            BlockPos outputChest = anchor.below().east();
            BlockPos overflowChest = anchor.above().south();
            var output = dev.friendai.task.interact.ContainerAccess.at(h.getLevel(), outputChest)
                    .orElseThrow();
            var overflow = dev.friendai.task.interact.ContainerAccess.at(h.getLevel(), overflowChest)
                    .orElseThrow();
            h.assertValueEqual(countOf(output, Items.DIAMOND), 1, "matching chest holds the test diamond");
            h.assertValueEqual(countOf(output, Items.DIRT), 0, "matching chest has no overflow item");
            h.assertValueEqual(countOf(overflow, Items.DIRT), 1, "overflow chest holds the nonmatching item");
            h.assertValueEqual(countOf(overflow, Items.DIAMOND), 0, "overflow chest has no matching item");
            h.assertTrue(h.getLevel().getBlockState(anchor).is(Blocks.HOPPER), "filter hopper placed");
            var filter = dev.friendai.task.interact.ContainerAccess.at(h.getLevel(), anchor)
                    .orElseThrow();
            h.assertValueEqual(countOf(filter, Items.DIAMOND), 41, "filter keeps its baseline diamond stack");
            h.assertValueEqual(countOf(filter, Items.STICK), 4, "filter keeps its filler");
            h.assertValueEqual(
                    countOf(c.inventory(), Items.DIAMOND),
                    0,
                    "the filter and the two test diamonds came from the carried stock");
            h.assertValueEqual(countOf(c.inventory(), Items.STICK), 0, "the filler came from the carried stock");
            h.assertValueEqual(
                    countOf(c.inventory(), Items.DIRT), 0, "the overflow test item came from the carried stock");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void sorterToolRefusesMissingMaterialsWithoutChangingTheSite(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 8);
        giveSorterMaterials(c, 10);
        TaskOutcome outcome = new TaskOutcome();
        c.executionCoordinator().setEventSink(outcome);
        BlockPos anchor = h.absolutePos(new BlockPos(8, 3, 8));
        ToolResult r = runArgs(
                tools(c),
                "redstone_mechanism",
                JsonParser.parseString(sorterRequest(anchor)).getAsJsonObject());
        h.assertTrue(!r.error() && r.content().startsWith("task #"), "result was " + r.content());
        h.succeedWhen(() -> {
            h.assertTrue(outcome.status != null, "the sorter task must report");
            h.assertTrue(outcome.status == dev.friendai.task.TaskStatus.FAILED, "summary was " + outcome.summary);
            h.assertTrue(outcome.summary.contains("diamond"), "summary was " + outcome.summary);
            h.assertTrue(h.getLevel().getBlockState(anchor).isAir(), "the occupied filter cell must stay empty");
            h.assertTrue(h.getLevel().getBlockState(anchor.below().east()).isAir(), "no chest may be placed");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void sorterToolRefusesProtectedAndOccupiedFootprints(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 8);
        giveSorterMaterials(c, 43);
        BlockPos anchor = h.absolutePos(new BlockPos(8, 3, 8));
        c.hands().overrideProtection(anchor.below()::equals);
        TaskOutcome protectedOutcome = new TaskOutcome();
        c.executionCoordinator().setEventSink(protectedOutcome);
        ToolResult protectedRun = runArgs(
                tools(c),
                "redstone_mechanism",
                JsonParser.parseString(sorterRequest(anchor)).getAsJsonObject());
        h.assertTrue(
                !protectedRun.error() && protectedRun.content().startsWith("task #"),
                "result was " + protectedRun.content());
        h.succeedWhen(() -> {
            h.assertTrue(protectedOutcome.status != null, "the protected sorter task must report");
            h.assertTrue(
                    protectedOutcome.status == dev.friendai.task.TaskStatus.FAILED,
                    "summary was " + protectedOutcome.summary);
            h.assertTrue(protectedOutcome.summary.contains("protected"), "summary was " + protectedOutcome.summary);
            h.assertTrue(h.getLevel().getBlockState(anchor).isAir(), "nothing may be placed on a protected site");
            h.assertTrue(h.getLevel().getBlockState(anchor.below()).isAir(), "the protected cell stays empty");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void sorterToolRefusesOccupiedFootprintWithoutChangingTheSite(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 8);
        giveSorterMaterials(c, 43);
        BlockPos anchor = h.absolutePos(new BlockPos(8, 3, 8));
        h.getLevel().setBlockAndUpdate(anchor, Blocks.STONE.defaultBlockState());
        TaskOutcome outcome = new TaskOutcome();
        c.executionCoordinator().setEventSink(outcome);
        ToolResult r = runArgs(
                tools(c),
                "redstone_mechanism",
                JsonParser.parseString(sorterRequest(anchor)).getAsJsonObject());
        h.assertTrue(!r.error() && r.content().startsWith("task #"), "result was " + r.content());
        h.succeedWhen(() -> {
            h.assertTrue(outcome.status != null, "the occupied sorter task must report");
            h.assertTrue(outcome.status == dev.friendai.task.TaskStatus.FAILED, "summary was " + outcome.summary);
            h.assertTrue(outcome.summary.contains("occupied"), "summary was " + outcome.summary);
            h.assertTrue(h.getLevel().getBlockState(anchor).is(Blocks.STONE), "the occupied cell must stay");
            h.assertTrue(
                    h.getLevel().getBlockState(anchor.below().east()).isAir(), "no chest may be placed on a refusal");
        });
    }

    private static int countOf(net.minecraft.world.Container container, net.minecraft.world.item.Item item) {
        int count = 0;
        for (int slot = 0; slot < container.getContainerSize(); slot++) {
            ItemStack stack = container.getItem(slot);
            if (stack.is(item)) count += stack.getCount();
        }
        return count;
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void describeBlockReportsToolNeed(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        h.setBlock(6, 2, 2, Blocks.IRON_ORE);
        CompanionEntity c = h.spawn(dev.friendai.entity.FriendaiEntities.COMPANION, 2, 2, 2);
        var pos = h.absolutePos(new net.minecraft.core.BlockPos(6, 2, 2));
        h.assertTrue(GameTestSupport.observeVisible(h, c, pos), "iron ore fixture should be visible");
        var tools = GameTestToolRegistry.create(c, () -> 32).bind(c);
        var args = "{\"x\":" + pos.getX() + ",\"y\":" + pos.getY() + ",\"z\":" + pos.getZ() + "}";
        var call = new dev.friendai.agent.llm.model.ToolCall(
                "1",
                "describe_block",
                com.google.gson.JsonParser.parseString(args).getAsJsonObject(),
                args,
                null);
        var result = tools.execute(
                call,
                new dev.friendai.execution.tool.Caller(
                        java.util.UUID.randomUUID(), "owner", dev.friendai.execution.tool.AccessLevel.OWNER));
        h.assertTrue(!result.error(), result.content());
        h.assertTrue(result.content().contains("needs a proper tool (you have none)"), result.content());

        c.inventory().addItem(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.IRON_PICKAXE));
        var withTool = tools.execute(
                call,
                new dev.friendai.execution.tool.Caller(
                        java.util.UUID.randomUUID(), "owner", dev.friendai.execution.tool.AccessLevel.OWNER));
        h.assertTrue(withTool.content().contains("you have iron_pickaxe"), withTool.content());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void describeBlockReportsAVisibleMechanismState(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        // A mature wheat crop and a powered repeater, both visible, must be distinguishable by their state line.
        // Farmland under the wheat and a solid floor keep both fixtures standing and visible from the companion.
        h.setBlock(3, 2, 3, Blocks.FARMLAND);
        h.setBlock(
                3, 3, 3, Blocks.WHEAT.defaultBlockState().setValue(net.minecraft.world.level.block.CropBlock.AGE, 7));
        h.setBlock(4, 2, 3, Blocks.STONE);
        h.setBlock(
                4,
                3,
                3,
                Blocks.REPEATER
                        .defaultBlockState()
                        .setValue(net.minecraft.world.level.block.RepeaterBlock.POWERED, true)
                        .setValue(net.minecraft.world.level.block.RepeaterBlock.DELAY, 3));
        CompanionEntity c = h.spawn(dev.friendai.entity.FriendaiEntities.COMPANION, 2, 2, 2);
        var tools = GameTestToolRegistry.create(c, () -> 32).bind(c);
        var caller = new dev.friendai.execution.tool.Caller(
                java.util.UUID.randomUUID(), "owner", dev.friendai.execution.tool.AccessLevel.OWNER);

        var cropPos = h.absolutePos(new net.minecraft.core.BlockPos(3, 3, 3));
        h.assertTrue(GameTestSupport.observeVisible(h, c, cropPos), "wheat fixture should be visible");
        String cropArgs = "{\"x\":" + cropPos.getX() + ",\"y\":" + cropPos.getY() + ",\"z\":" + cropPos.getZ() + "}";
        var crop = tools.execute(
                new dev.friendai.agent.llm.model.ToolCall(
                        "1",
                        "describe_block",
                        com.google.gson.JsonParser.parseString(cropArgs).getAsJsonObject(),
                        cropArgs,
                        null),
                caller);
        h.assertTrue(!crop.error(), crop.content());
        h.assertTrue(crop.content().contains("mature=true"), "the crop reads as ripe: " + crop.content());
        h.assertTrue(crop.content().contains("age=7"), "the crop's age is shown: " + crop.content());

        var repeaterPos = h.absolutePos(new net.minecraft.core.BlockPos(4, 3, 3));
        h.assertTrue(GameTestSupport.observeVisible(h, c, repeaterPos), "repeater fixture should be visible");
        String repeaterArgs =
                "{\"x\":" + repeaterPos.getX() + ",\"y\":" + repeaterPos.getY() + ",\"z\":" + repeaterPos.getZ() + "}";
        var repeater = tools.execute(
                new dev.friendai.agent.llm.model.ToolCall(
                        "2",
                        "describe_block",
                        com.google.gson.JsonParser.parseString(repeaterArgs).getAsJsonObject(),
                        repeaterArgs,
                        null),
                caller);
        h.assertTrue(!repeater.error(), repeater.content());
        h.assertTrue(
                repeater.content().contains("powered=true"), "the repeater reads as powered: " + repeater.content());
        h.assertTrue(repeater.content().contains("delay=3"), "the repeater's delay is shown: " + repeater.content());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void describeBlockDescribesAir(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        CompanionEntity c = h.spawn(dev.friendai.entity.FriendaiEntities.COMPANION, 2, 2, 2);
        var pos = h.absolutePos(new net.minecraft.core.BlockPos(4, 2, 4));
        var tools = GameTestToolRegistry.create(c, () -> 32).bind(c);
        var args = "{\"x\":" + pos.getX() + ",\"y\":" + pos.getY() + ",\"z\":" + pos.getZ() + "}";
        var call = new dev.friendai.agent.llm.model.ToolCall(
                "1",
                "describe_block",
                com.google.gson.JsonParser.parseString(args).getAsJsonObject(),
                args,
                null);
        var result = tools.execute(
                call,
                new dev.friendai.execution.tool.Caller(
                        java.util.UUID.randomUUID(), "owner", dev.friendai.execution.tool.AccessLevel.OWNER));
        h.assertTrue(!result.error(), result.content());
        h.assertTrue(result.content().contains("unknown at "), result.content());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void describeBlockSeesAnOffhandTool(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        h.setBlock(6, 2, 2, Blocks.IRON_ORE);
        CompanionEntity c = h.spawn(dev.friendai.entity.FriendaiEntities.COMPANION, 2, 2, 2);
        c.setItemSlot(
                net.minecraft.world.entity.EquipmentSlot.OFFHAND,
                new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.IRON_PICKAXE));
        var pos = h.absolutePos(new net.minecraft.core.BlockPos(6, 2, 2));
        h.assertTrue(GameTestSupport.observeVisible(h, c, pos), "iron ore fixture should be visible");
        var tools = GameTestToolRegistry.create(c, () -> 32).bind(c);
        var args = "{\"x\":" + pos.getX() + ",\"y\":" + pos.getY() + ",\"z\":" + pos.getZ() + "}";
        var call = new dev.friendai.agent.llm.model.ToolCall(
                "1",
                "describe_block",
                com.google.gson.JsonParser.parseString(args).getAsJsonObject(),
                args,
                null);
        var result = tools.execute(
                call,
                new dev.friendai.execution.tool.Caller(
                        java.util.UUID.randomUUID(), "owner", dev.friendai.execution.tool.AccessLevel.OWNER));
        h.assertTrue(!result.error(), result.content());
        h.assertTrue(result.content().contains("you have iron_pickaxe"), result.content());
        h.succeed();
    }

    /**
     * "This block" from a player who left must not be answered with the owner's target: without coordinates the
     * call is refused, while the same order from the online owner still describes the ore.
     */
    @GameTest(structure = GameTestArenas.ARENA_16)
    public void describeBlockDoesNotBorrowTheOwnersLook(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        h.setBlock(8, 3, 2, Blocks.IRON_ORE);
        ServerPlayer owner = mockPlayerNamed(h, "look-owner", 2.5, 2, 2.5);
        owner.setYRot(-90F);
        owner.setYHeadRot(-90F);
        owner.setXRot(0F);
        ServerPlayer guest = mockPlayerNamed(h, "look-guest", 2.5, 2, 2.5);
        guest.setYRot(-90F);
        guest.setYHeadRot(-90F);
        guest.setXRot(0F);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 7);
        c.setOwner(owner.getUUID());
        var tools = GameTestToolRegistry.create(c, () -> 32).bind(c);
        java.util.UUID guestId = guest.getUUID();
        h.getLevel().getServer().getPlayerList().remove(guest);

        ToolResult refused = tools.execute(
                new ToolCall("1", "describe_block", new JsonObject(), "{}", null),
                new Caller(guestId, "guest", AccessLevel.TRUSTED));
        h.assertTrue(refused.error(), "a gone speaker has no view to describe: " + refused.content());
        h.assertTrue(refused.content().contains("no block in view"), refused.content());

        ToolResult ownerLook = tools.execute(
                new ToolCall("2", "describe_block", new JsonObject(), "{}", null),
                new Caller(owner.getUUID(), "owner", AccessLevel.OWNER));
        h.assertTrue(!ownerLook.error(), "the online owner's look still works: " + ownerLook.content());
        h.assertTrue(ownerLook.content().contains("iron_ore"), ownerLook.content());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void describeBlockHandlesUnbreakableBlocks(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        h.setBlock(6, 2, 2, Blocks.BEDROCK);
        CompanionEntity c = h.spawn(dev.friendai.entity.FriendaiEntities.COMPANION, 2, 2, 2);
        var pos = h.absolutePos(new net.minecraft.core.BlockPos(6, 2, 2));
        h.assertTrue(GameTestSupport.observeVisible(h, c, pos), "bedrock fixture should be visible");
        var tools = GameTestToolRegistry.create(c, () -> 32).bind(c);
        var args = "{\"x\":" + pos.getX() + ",\"y\":" + pos.getY() + ",\"z\":" + pos.getZ() + "}";
        var call = new dev.friendai.agent.llm.model.ToolCall(
                "1",
                "describe_block",
                com.google.gson.JsonParser.parseString(args).getAsJsonObject(),
                args,
                null);
        var result = tools.execute(
                call,
                new dev.friendai.execution.tool.Caller(
                        java.util.UUID.randomUUID(), "owner", dev.friendai.execution.tool.AccessLevel.OWNER));
        h.assertTrue(result.content().contains("cannot be broken"), result.content());
        h.succeed();
    }

    @GameTest
    public void farmToolsAreRegistered(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolExecutor tools = tools(c);
        h.assertTrue(tools.specs().stream().anyMatch(spec -> spec.name().equals("plan_farm")), "plan_farm missing");
        ToolResult r = run(tools, "farm", "{\"bonemeal\":true}");
        h.assertTrue(!r.error(), "farm refused bonemeal: " + r.content());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void clearAreaToolUsesTheGivenCoordinates(GameTestHelper h) {
        GameTestSupport.platform(h, 15);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        // A queued job re-reads the caller, so an anonymous caller becomes a guest and the job is cancelled before it
        // starts; give the fixture an owner and run as it, as queueAddStartsPlan does.
        UUID owner = UUID.randomUUID();
        c.setOwner(owner);
        BlockPos center = h.absolutePos(new BlockPos(3, 2, 3));
        ToolResult r = runAs(
                tools(c),
                "clear_area",
                "{\"radius\":1,\"x\":" + center.getX() + ",\"y\":" + center.getY() + ",\"z\":" + center.getZ() + "}",
                new Caller(owner, "owner", AccessLevel.OWNER));
        h.assertTrue(!r.error() && r.content().startsWith("task #"), "result was " + r.content());
        h.assertTrue(r.content().endsWith("clearing the area around " + coords(center)), "result was " + r.content());
        h.succeed();
    }

    @GameTest
    public void clearAreaToolRejectsPartialCoordinates(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolResult r = run(tools(c), "clear_area", "{\"x\":1}");
        h.assertTrue(r.error() && r.content().equals("give all of x, y, z or none"), "result was " + r.content());
        h.succeed();
    }

    @GameTest
    public void lightAreaToolDefaultsToEightBlocks(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        UUID owner = UUID.randomUUID();
        c.setOwner(owner);
        ToolResult r = runAs(tools(c), "light_area", "{}", new Caller(owner, "owner", AccessLevel.OWNER));
        h.assertTrue(!r.error() && r.content().startsWith("task #"), "result was " + r.content());
        h.assertTrue(r.content().endsWith("lighting up the area within 8 blocks"), "result was " + r.content());
        h.succeed();
    }

    @GameTest
    public void placeBlockToolRequiresTheBlockName(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolResult r = run(tools(c), "place_block", "{}");
        h.assertTrue(
                r.error() && r.content().contains("missing required argument 'block'"), "result was " + r.content());
        h.succeed();
    }
}
