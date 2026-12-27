package dev.friendai.test;

import com.google.gson.JsonParser;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.execution.TaskWorkResult;
import dev.friendai.execution.tool.ToolExecutor;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.cooking.minecraft.task.CollectStationTask;
import dev.friendai.features.crafting.Ingredient;
import dev.friendai.features.crafting.Recipe;
import dev.friendai.features.crafting.Station;
import dev.friendai.features.crafting.StationPolicy;
import dev.friendai.features.crafting.minecraft.RecipeIndex;
import dev.friendai.features.crafting.minecraft.Stations;
import dev.friendai.features.crafting.minecraft.task.CraftTask;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.server.execution.TaskEventSink;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;

public class CraftingTests {
    private static final class Result implements TaskEventSink {
        TaskStatus status;
        String summary;

        @Override
        public void onFinished(int id, String toolName, TaskStatus status, String summary) {
            this.status = status;
            this.summary = summary;
        }

        @Override
        public void onCancelled(int id, String toolName, String reason) {}
    }

    private static ExecutionCoordinator craft(CompanionEntity c, Result result, String item, int count) {
        return craft(c, result, item, count, StationPolicy.AUTO);
    }

    private static ExecutionCoordinator craft(
            CompanionEntity c, Result result, String item, int count, StationPolicy policy) {
        ExecutionCoordinator runner = new ExecutionCoordinator(c, () -> 300, () -> false);
        runner.setEventSink(result);
        runner.start(new CraftTask(item, count, policy), "craft_item");
        return runner;
    }

    // One height per station test, at least 24 blocks apart, outside the vertical reach of the station scan.
    private static final int WOODEN_DECK = 24;
    private static final int BASE_DECK = 48;
    private static final int TAKE_BASE_DECK = 72;
    private static final int KEEP_DECK = 96;
    private static final int EXISTING_DECK = 120;
    private static final int STONECUTTER_DECK = 144;
    private static final int SMITHING_DECK = 168;
    private static final int CAKE_DECK = 192;
    private static final int TAKE_FAIL_DECK = 216;
    private static final int REUSE_DECK = 240;
    private static final int COLLECT_DECK = 264;
    private static final int PIT_DECK = 288;
    private static final int CANOPY_DECK = -24;
    private static final int UNREACHABLE_DECK = 310;
    private static final int TRIM_DECK = -48;
    private static final int PLACE_STATION_DECK = 312;

    /**
     * Station scenes live on separate stone decks away from the shared test grid, each at its own height, so no
     * test's ±16 station scan can see another test's ground-level or deck-level station blocks.
     */
    private static void deck(GameTestHelper h, int size, int y) {
        for (int x = 0; x < size; x++) {
            for (int z = 0; z < size; z++) {
                h.setBlock(x, y, z, Blocks.STONE);
                for (int above = y + 1; above <= y + 5; above++) {
                    h.setBlock(x, above, z, Blocks.AIR);
                }
            }
        }
    }

    /** True when the deck at {@code y} holds a block of the given type. */
    private static boolean hasBlock(GameTestHelper h, Block block, int size, int y) {
        for (int x = 0; x < size; x++) {
            for (int z = 0; z < size; z++) {
                for (int scan = y - 1; scan <= y + 4; scan++) {
                    if (h.getLevel()
                            .getBlockState(h.absolutePos(new BlockPos(x, scan, z)))
                            .is(block)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** The first block of the given type on the deck, in absolute coordinates, or null. */
    private static BlockPos stationAt(GameTestHelper h, Block block, int size, int y) {
        for (int x = 0; x < size; x++) {
            for (int z = 0; z < size; z++) {
                for (int scan = y - 1; scan <= y + 4; scan++) {
                    BlockPos pos = h.absolutePos(new BlockPos(x, scan, z));
                    if (h.getLevel().getBlockState(pos).is(block)) {
                        return pos;
                    }
                }
            }
        }
        return null;
    }

    private static ItemStack find(CompanionEntity c, Item item) {
        for (int slot = 0; slot < c.inventory().getContainerSize(); slot++) {
            ItemStack stack = c.inventory().getItem(slot);
            if (stack.is(item)) {
                return stack;
            }
        }
        return c.getMainHandItem().is(item) ? c.getMainHandItem() : ItemStack.EMPTY;
    }

    private static void addLogs(CompanionEntity c, Item log, int count) {
        for (int i = 0; i < count; i++) {
            c.inventory().addItem(new ItemStack(log));
        }
    }

    private static String inventoryText(CompanionEntity c) {
        StringBuilder text = new StringBuilder();
        for (int slot = 0; slot < c.inventory().getContainerSize(); slot++) {
            ItemStack stack = c.inventory().getItem(slot);
            if (!stack.isEmpty()) {
                text.append(stack.getCount())
                        .append('x')
                        .append(stack.getItem())
                        .append(';');
            }
        }
        return text.toString();
    }

    private static String coords(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }

    private static List<Recipe> producing(GameTestHelper h, String item) {
        return RecipeIndex.of(h.getLevel()).producing(item);
    }

    private static ToolResult tool(CompanionEntity c, String name, String json) {
        ToolExecutor tools = GameTestToolRegistry.create(c, () -> 32).bind(c);
        return tools.execute(
                new ToolCall("1", name, JsonParser.parseString(json).getAsJsonObject(), json, null));
    }

    @GameTest
    public void getRecipeForStick(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.OAK_PLANKS, 2));
        ToolResult r = tool(c, "get_recipe", "{\"item\":\"minecraft:stick\"}");
        h.assertTrue(!r.error(), "error: " + r.content());
        h.assertTrue(
                r.content().contains("minecraft:stick ×4 in the inventory from 2 × #minecraft:planks"),
                "content was " + r.content());
        h.assertTrue(
                java.util.Arrays.stream(r.content().split("\n"))
                        .anyMatch(line -> line.startsWith("can craft 1 minecraft:stick now")),
                "content was " + r.content());
        h.succeed();
    }

    @GameTest
    public void getRecipeShowsSmelting(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolResult r = tool(c, "get_recipe", "{\"item\":\"minecraft:iron_ingot\"}");
        h.assertTrue(!r.error(), "error: " + r.content());
        h.assertTrue(r.content().contains("in a furnace (10 s)"), "content was " + r.content());
        h.assertTrue(r.content().contains("in a blast furnace (10 s)"), "content was " + r.content());
        h.succeed();
    }

    @GameTest
    public void getRecipeForDiamond(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        ToolResult r = tool(c, "get_recipe", "{\"item\":\"minecraft:netherite_scrap\"}");
        h.assertTrue(!r.error(), "error: " + r.content());
        h.assertTrue(
                r.content()
                        .equals(
                                "minecraft:netherite_scrap ×1 in a furnace (10 s) from 1 × minecraft:ancient_debris\n"
                                        + "minecraft:netherite_scrap ×1 in a blast furnace (10 s) from 1 × minecraft:ancient_debris\n"
                                        + "can't craft 1 minecraft:netherite_scrap yet; missing: 1 × minecraft:netherite_scrap"),
                "content was " + r.content());
        h.succeed();
    }

    private static Recipe firstAt(GameTestHelper h, String item, Station station) {
        return producing(h, item).stream()
                .filter(recipe -> recipe.station() == station)
                .findFirst()
                .orElseThrow(() -> new AssertionError("no " + station + " recipe for " + item));
    }

    @GameTest
    public void indexHasInventoryAndTableRecipes(GameTestHelper h) {
        Recipe planks = firstAt(h, "minecraft:oak_planks", Station.INVENTORY);
        h.assertValueEqual("minecraft:oak_planks", planks.output(), "oak planks output");
        h.assertValueEqual(4, planks.outputCount(), "oak planks output count");
        h.assertTrue(
                planks.ingredients().stream()
                        .anyMatch(ingredient -> ingredient.items().contains("minecraft:oak_log")),
                "oak planks ingredient should accept oak logs: " + planks.ingredients());

        h.assertTrue(
                producing(h, "minecraft:iron_pickaxe").stream()
                        .anyMatch(recipe -> recipe.station() == Station.CRAFTING_TABLE),
                "iron pickaxe needs a crafting table recipe");

        firstAt(h, "minecraft:crafting_table", Station.INVENTORY);
        h.succeed();
    }

    @GameTest
    public void indexLabelsTags(GameTestHelper h) {
        List<Ingredient> ingredients =
                firstAt(h, "minecraft:stick", Station.INVENTORY).ingredients();
        h.assertTrue(
                ingredients.stream().anyMatch(ingredient -> "#minecraft:planks".equals(ingredient.label())),
                "stick recipe should be labelled with #minecraft:planks: " + ingredients);
        h.succeed();
    }

    @GameTest
    public void indexHasStonecutterAndSmithing(GameTestHelper h) {
        List<Recipe> stairs = producing(h, "minecraft:andesite_stairs");
        h.assertTrue(
                stairs.stream()
                                .filter(recipe -> recipe.station() == Station.CRAFTING_TABLE)
                                .count()
                        == 1,
                "andesite stairs crafting recipes: " + stairs);
        h.assertTrue(
                stairs.stream()
                                .filter(recipe -> recipe.station() == Station.STONECUTTER)
                                .count()
                        == 1,
                "andesite stairs stonecutter recipes: " + stairs);

        Recipe sword = firstAt(h, "minecraft:netherite_sword", Station.SMITHING_TABLE);
        h.assertValueEqual(3, sword.ingredients().size(), "netherite sword smithing ingredients: " + sword);
        h.succeed();
    }

    @GameTest
    public void indexSkipsSpecialAndTrims(GameTestHelper h) {
        List<Recipe> rockets = producing(h, "minecraft:firework_rocket");
        h.assertTrue(
                rockets.stream()
                        .anyMatch(recipe -> "minecraft:firework_rocket".equals(recipe.id())
                                && recipe.outputCount() == 3
                                && recipe.station() == Station.INVENTORY),
                "the plain firework rocket shape is indexed: " + rockets);
        h.assertTrue(
                producing(h, "minecraft:firework_star").isEmpty(),
                "special firework star recipes must be skipped: " + producing(h, "minecraft:firework_star"));
        h.assertTrue(
                producing(h, "minecraft:diamond_chestplate").stream()
                        .noneMatch(recipe -> recipe.station() == Station.SMITHING_TABLE),
                "smithing trims must be skipped: " + producing(h, "minecraft:diamond_chestplate"));
        h.assertTrue(
                RecipeIndex.of(h.getLevel())
                        .holder("minecraft:sentry_armor_trim_smithing_template_smithing_trim")
                        .isPresent(),
                "the sentry armor trim recipe is indexed by its inputs for smithing trims");
        h.assertTrue(
                producing(h, "minecraft:leather_boots").stream()
                        .noneMatch(recipe -> recipe.station() == Station.SMITHING_TABLE),
                "a smithing trim must not be filed under the item its display resolves to: "
                        + producing(h, "minecraft:leather_boots"));
        h.succeed();
    }

    @GameTest
    public void indexIsCached(GameTestHelper h) {
        h.assertTrue(
                RecipeIndex.of(h.getLevel()) == RecipeIndex.of(h.getLevel()),
                "RecipeIndex should be cached per RecipeManager");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void stationsFindsNearbyTable(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        h.setBlock(8, 2, 2, Blocks.CRAFTING_TABLE);
        BlockPos table = h.absolutePos(new BlockPos(8, 2, 2));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        h.assertTrue(GameTestSupport.observeVisible(h, c, table), "crafting table should be directly visible");

        h.assertValueEqual(
                Optional.of(table), Stations.nearby(c, Station.CRAFTING_TABLE), "the crafting table 6 blocks away");
        h.assertTrue(Stations.nearby(c, Station.STONECUTTER).isEmpty(), "no stonecutter is nearby");

        Set<Station> available = Stations.available(h.getLevel(), c);
        h.assertTrue(available.contains(Station.INVENTORY), "the inventory is always available: " + available);
        h.assertTrue(
                available.contains(Station.CRAFTING_TABLE), "available should find the crafting table: " + available);
        h.assertTrue(!available.contains(Station.STONECUTTER), "no stonecutter is available: " + available);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void baseNeedsTwoKinds(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        BlockPos pos = h.absolutePos(new BlockPos(8, 2, 8));
        h.setBlock(10, 2, 8, Blocks.CHEST);
        h.assertTrue(!Stations.looksLikeBase(h.getLevel(), pos), "one chest is not a base");

        h.setBlock(6, 2, 8, Blocks.BED.red());
        h.assertTrue(Stations.looksLikeBase(h.getLevel(), pos), "a bed and a chest look like a base");

        h.setBlock(6, 2, 8, Blocks.AIR);
        h.setBlock(12, 2, 8, Blocks.CHEST);
        h.assertTrue(!Stations.looksLikeBase(h.getLevel(), pos), "two chests are still one kind");

        h.setBlock(10, 2, 8, Blocks.AIR);
        h.setBlock(12, 2, 8, Blocks.AIR);
        h.setBlock(8, 2, 8, Blocks.CRAFTING_TABLE);
        h.setBlock(10, 2, 8, Blocks.CHEST);
        h.assertTrue(
                !Stations.looksLikeBase(h.getLevel(), pos),
                "the station at the position itself does not count as a second kind");
        h.succeed();
    }

    @GameTest(maxTicks = 200)
    public void craftsPlanksInInventory(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.CHERRY_LOG));
        Result result = new Result();
        ExecutionCoordinator runner = craft(c, result, "minecraft:cherry_planks", 4);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual("crafted 4 minecraft:cherry_planks", result.summary, "summary");
            h.assertValueEqual(0, c.inventory().countItem(Items.CHERRY_LOG), "logs left");
            h.assertValueEqual(4, c.inventory().countItem(Items.CHERRY_PLANKS), "planks");
        });
    }

    @GameTest(maxTicks = 300)
    public void craftsPlainFireworkRocketsWithFlightDuration(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.PAPER, 2));
        c.inventory().addItem(new ItemStack(Items.GUNPOWDER, 2));
        Result result = new Result();
        ExecutionCoordinator runner = craft(c, result, "minecraft:firework_rocket", 6);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(6, c.inventory().countItem(Items.FIREWORK_ROCKET), "six rockets");
            h.assertValueEqual(0, c.inventory().countItem(Items.PAPER), "each paper consumed once");
            h.assertValueEqual(0, c.inventory().countItem(Items.GUNPOWDER), "each gunpowder consumed once");
            for (int slot = 0; slot < c.inventory().getContainerSize(); slot++) {
                ItemStack stack = c.inventory().getItem(slot);
                if (!stack.isEmpty()) {
                    h.assertTrue(stack.is(Items.FIREWORK_ROCKET), "unexpected item " + stack);
                    var fireworks = stack.get(net.minecraft.core.component.DataComponents.FIREWORKS);
                    h.assertTrue(fireworks != null, "the rocket carries its fireworks component");
                    h.assertValueEqual(1, fireworks.flightDuration(), "plain rocket flight duration");
                }
            }
        });
    }

    @GameTest(maxTicks = 200)
    public void aRocketWithoutGunpowderIsRefusedByName(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.PAPER, 1));
        Result result = new Result();
        ExecutionCoordinator runner = craft(c, result, "minecraft:firework_rocket", 3);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "incomplete selection must fail: " + result.summary);
            h.assertTrue(
                    result.summary != null && result.summary.contains("gunpowder"),
                    "the refusal names the missing ingredient: " + result.summary);
            h.assertValueEqual(1, c.inventory().countItem(Items.PAPER), "the paper stays untouched");
        });
    }

    @GameTest(maxTicks = 200)
    public void craftsSticksThroughPlanks(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.MANGROVE_LOG));
        Result result = new Result();
        ExecutionCoordinator runner = craft(c, result, "minecraft:stick", 4);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(
                    "crafted 4 minecraft:stick (also crafted 4 minecraft:mangrove_planks)", result.summary, "summary");
            h.assertValueEqual(0, c.inventory().countItem(Items.MANGROVE_LOG), "logs left");
            h.assertValueEqual(4, c.inventory().countItem(Items.STICK), "sticks");
            h.assertValueEqual(2, c.inventory().countItem(Items.MANGROVE_PLANKS), "planks left over");
        });
    }

    @GameTest(maxTicks = 200)
    public void craftingTableFromLog(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.ACACIA_LOG));
        Result result = new Result();
        ExecutionCoordinator runner = craft(c, result, "minecraft:crafting_table", 1);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(
                    "crafted 1 minecraft:crafting_table (also crafted 4 minecraft:acacia_planks)",
                    result.summary,
                    "summary");
            h.assertValueEqual(0, c.inventory().countItem(Items.ACACIA_PLANKS), "planks left");
            h.assertValueEqual(1, c.inventory().countItem(Items.CRAFTING_TABLE), "crafting tables");
        });
    }

    /**
     * A carried stack of the target must not turn a craft into a no-op: the companion always carries a crafting
     * table it uses as a station, and "craft a crafting table" has to produce a new one.
     */
    @GameTest(maxTicks = 200)
    public void craftsTheTableItAlreadyCarries(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.CRAFTING_TABLE));
        c.inventory().addItem(new ItemStack(Items.OAK_PLANKS, 4));
        Result result = new Result();
        ExecutionCoordinator runner = craft(c, result, "minecraft:crafting_table", 1);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual("crafted 1 minecraft:crafting_table", result.summary, "summary");
            h.assertValueEqual(2, c.inventory().countItem(Items.CRAFTING_TABLE), "crafting tables");
            h.assertValueEqual(0, c.inventory().countItem(Items.OAK_PLANKS), "planks left");
        });
    }

    /** Nothing to craft, but the companion already carries what was asked for: say so instead of "crafted 0". */
    @GameTest(maxTicks = 200)
    public void alreadyCarriedPlanksNeedNoCraft(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.OAK_PLANKS, 4));
        Result result = new Result();
        ExecutionCoordinator runner = craft(c, result, "minecraft:oak_planks", 4);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual("already had 4 minecraft:oak_planks; crafted nothing", result.summary, "summary");
            h.assertValueEqual(4, c.inventory().countItem(Items.OAK_PLANKS), "planks");
        });
    }

    @GameTest
    public void getRecipeMentionsWhatIsAlreadyCarried(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.CRAFTING_TABLE));
        c.inventory().addItem(new ItemStack(Items.OAK_PLANKS, 4));
        ToolResult r = tool(c, "get_recipe", "{\"item\":\"minecraft:crafting_table\"}");
        h.assertTrue(!r.error(), "error: " + r.content());
        h.assertTrue(
                r.content().contains("already carries 1 × minecraft:crafting_table"), "content was " + r.content());
        h.succeed();
    }

    @GameTest
    public void missingMaterialsFails(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Result result = new Result();
        CraftTask task = new CraftTask("minecraft:stick", 1, StationPolicy.AUTO);
        ExecutionCoordinator runner = new ExecutionCoordinator(c, () -> 300, () -> false);
        runner.setEventSink(result);
        runner.start(task, "craft_item");
        runner.tick();
        h.assertTrue(result.status == TaskStatus.FAILED, "not failed: " + result.status + " " + result.summary);
        h.assertValueEqual("can't craft 1 minecraft:stick; missing: 2 × #minecraft:planks", result.summary, "summary");
        TaskWorkResult work = task.workResult().orElseThrow();
        h.assertTrue(
                !"already_had".equals(work.reasonCode()), "failed craft must not claim already_had: " + work.compact());
        h.assertValueEqual("blocked", work.reasonCode(), "failed craft reason");
        h.assertTrue(work.blocker().contains("missing"), "blocker names the missing ingredients: " + work.blocker());
        h.succeed();
    }

    @GameTest(maxTicks = 200)
    public void alreadyCarriedPlanksReportAlreadyHad(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.OAK_PLANKS, 4));
        Result result = new Result();
        CraftTask task = new CraftTask("minecraft:oak_planks", 4, StationPolicy.AUTO);
        ExecutionCoordinator runner = new ExecutionCoordinator(c, () -> 300, () -> false);
        runner.setEventSink(result);
        runner.start(task, "craft_item");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual("already_had", task.workResult().orElseThrow().reasonCode(), "already had reason");
        });
    }

    @GameTest
    public void noRecipeFails(GameTestHelper h) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        Result result = new Result();
        // 26.3 makes diamond craftable from diamond blocks; netherite scrap is smelting-only.
        ExecutionCoordinator runner = craft(c, result, "minecraft:netherite_scrap", 1);
        runner.tick();
        h.assertTrue(result.status == TaskStatus.FAILED, "not failed: " + result.status + " " + result.summary);
        h.assertValueEqual(
                "minecraft:netherite_scrap has no crafting, stonecutter or smithing recipe", result.summary, "summary");
        h.succeed();
    }

    @GameTest(maxTicks = 200)
    public void mainHandItemIsUsed(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DARK_OAK_LOG));
        Result result = new Result();
        ExecutionCoordinator runner = craft(c, result, "minecraft:dark_oak_planks", 4);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual("crafted 4 minecraft:dark_oak_planks", result.summary, "summary");
            h.assertTrue(c.getMainHandItem().isEmpty(), "the main hand must be empty, was " + c.getMainHandItem());
            h.assertValueEqual(4, c.inventory().countItem(Items.DARK_OAK_PLANKS), "planks");
        });
    }

    @GameTest(maxTicks = 200)
    public void inventoryChangedMidTask(GameTestHelper h) {
        GameTestSupport.platform(h, 8);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.inventory().addItem(new ItemStack(Items.PALE_OAK_LOG));
        Result result = new Result();
        ExecutionCoordinator runner = craft(c, result, "minecraft:stick", 4);
        boolean[] cleared = {false};
        h.succeedWhen(() -> {
            runner.tick();
            if (!cleared[0] && c.inventory().countItem(Items.PALE_OAK_PLANKS) > 0) {
                c.inventory().clearContent();
                cleared[0] = true;
            }
            h.assertTrue(cleared[0], "waiting for the planks to appear");
            h.assertTrue(result.status == TaskStatus.FAILED, "not failed: " + result.status + " " + result.summary);
            h.assertTrue(
                    result.summary != null && result.summary.startsWith("the inventory changed while crafting"),
                    "summary was " + result.summary);
        });
    }

    /**
     * One craft in the field: the table is kept out for a while, in case another craft follows, and the companion
     * comes back for it once nothing else was crafted.
     */
    @GameTest(maxTicks = 2000)
    public void woodenPickaxeFromLogsInField(GameTestHelper h) {
        deck(h, 16, WOODEN_DECK);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, WOODEN_DECK + 1, 2);
        addLogs(c, Items.JUNGLE_LOG, 3);
        Result result = new Result();
        ExecutionCoordinator runner = craft(c, result, "minecraft:wooden_pickaxe", 1);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(1, c.inventory().countItem(Items.WOODEN_PICKAXE), "pickaxes");
            h.assertTrue(result.summary.contains("placed a crafting table at "), "summary was " + result.summary);
            h.assertTrue(result.summary.contains("and left it there for now"), "summary was " + result.summary);
            // Nothing else is crafted, so the lease runs out and the companion fetches the table back.
            h.assertValueEqual(c.inventory().countItem(Items.CRAFTING_TABLE), 1, "crafting tables fetched back");
            h.assertFalse(hasBlock(h, Blocks.CRAFTING_TABLE, 16, WOODEN_DECK), "the placed table should be gone");
        });
    }

    @GameTest(maxTicks = 800)
    public void placesATableBesideItUnderTheCanopy(GameTestHelper h) {
        craftThroughStationCover(h, Blocks.SHORT_GRASS.defaultBlockState());
    }

    @GameTest(maxTicks = 800)
    public void placesATableAfterClearingLeavesFromItsCell(GameTestHelper h) {
        craftThroughStationCover(h, Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true));
    }

    @GameTest(maxTicks = 800)
    public void placesATableAfterClearingSnowFromItsCell(GameTestHelper h) {
        craftThroughStationCover(h, Blocks.SNOW.defaultBlockState().setValue(SnowLayerBlock.LAYERS, 3));
    }

    private static void craftThroughStationCover(GameTestHelper h, BlockState cover) {
        deck(h, 16, CANOPY_DECK);
        // Only an adjacent cell can hold the table, and the canopy surrounding it must stay in place.
        var canopy = Blocks.OAK_LEAVES.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true);
        for (int x = 3; x <= 11; x++) {
            for (int z = 3; z <= 11; z++) {
                h.setBlock(x, CANOPY_DECK + 1, z, Blocks.STONE);
                h.setBlock(x, CANOPY_DECK + 2, z, canopy);
            }
        }
        h.setBlock(7, CANOPY_DECK + 1, 7, Blocks.AIR);
        h.setBlock(7, CANOPY_DECK + 2, 7, Blocks.AIR);
        h.setBlock(8, CANOPY_DECK, 7, Blocks.GRASS_BLOCK);
        h.setBlock(8, CANOPY_DECK + 1, 7, cover);
        BlockPos aboveSlot = new BlockPos(8, CANOPY_DECK + 2, 7);
        h.assertTrue(h.getBlockState(aboveSlot).is(Blocks.OAK_LEAVES), "missing canopy in the fixture");
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 7.33f, CANOPY_DECK + 1, 7.5f);
        c.inventory().addItem(new ItemStack(Items.CRAFTING_TABLE));
        c.inventory().addItem(new ItemStack(Items.OAK_PLANKS, 3));
        c.inventory().addItem(new ItemStack(Items.STICK, 2));
        Result result = new Result();
        ExecutionCoordinator runner = craft(c, result, "minecraft:wooden_pickaxe", 1, StationPolicy.KEEP);

        TaskTrace.of(h, runner, c).succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "canopy craft failed: " + result.summary);
            h.assertValueEqual(1, c.inventory().countItem(Items.WOODEN_PICKAXE), "pickaxes");
            h.assertTrue(
                    h.getBlockState(new BlockPos(8, CANOPY_DECK + 1, 7)).is(Blocks.CRAFTING_TABLE),
                    "the adjacent free spot should hold the table: " + result.summary);
            h.assertTrue(
                    h.getBlockState(new BlockPos(9, CANOPY_DECK + 2, 7)).is(Blocks.OAK_LEAVES),
                    "placing the station should not require clearing the surrounding canopy");
        });
    }

    /**
     * A companion that mined a few blocks down places its table on the rim of the hole instead of reporting that
     * there is no free spot: at its own level the one-wide shaft offers none, while the ground it came from is right
     * above its head and the stair it dug leads back up.
     */
    @GameTest(maxTicks = 2000)
    public void placesTheTableOnTheRimOfItsOwnHole(GameTestHelper h) {
        for (int x = 3; x <= 13; x++) {
            for (int z = 3; z <= 13; z++) {
                for (int y = PIT_DECK - 2; y <= PIT_DECK; y++) h.setBlock(x, y, z, Blocks.STONE);
            }
        }
        // Two blocks down, with the stair back out: the companion stands on the floor of the shaft it dug.
        h.setBlock(8, PIT_DECK, 8, Blocks.AIR);
        h.setBlock(8, PIT_DECK - 1, 8, Blocks.AIR);
        h.setBlock(9, PIT_DECK, 8, Blocks.AIR);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 8, PIT_DECK - 1, 8);
        addLogs(c, Items.JUNGLE_LOG, 3);
        Result result = new Result();
        ExecutionCoordinator runner = craft(c, result, "minecraft:wooden_pickaxe", 1);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(1, c.inventory().countItem(Items.WOODEN_PICKAXE), "pickaxes");
            h.assertTrue(result.summary.contains("placed a crafting table at "), "summary was " + result.summary);
        });
    }

    /** The errand the companion runs later for a station it left out: walk back, break it, keep the drop. */
    @GameTest(maxTicks = 1200)
    public void unreachableLeasedStationFallsBackToCarriedTable(GameTestHelper h) {
        deck(h, 16, UNREACHABLE_DECK);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, UNREACHABLE_DECK + 1, 2);
        addLogs(c, Items.JUNGLE_LOG, 3);
        c.inventory().addItem(new ItemStack(Items.CRAFTING_TABLE));
        BlockPos table = new BlockPos(6, UNREACHABLE_DECK + 1, 2);
        h.setBlock(table, Blocks.CRAFTING_TABLE);
        for (int x = 5; x <= 7; x++) {
            for (int z = 1; z <= 3; z++) {
                for (int dy = 0; dy <= 1; dy++) {
                    BlockPos cell = new BlockPos(x, UNREACHABLE_DECK + 1 + dy, z);
                    if (!cell.equals(table)) h.setBlock(cell, Blocks.OBSIDIAN);
                }
            }
        }
        c.stationLease()
                .keep(
                        Station.CRAFTING_TABLE,
                        h.absolutePos(table).asLong(),
                        h.getLevel().getGameTime());
        Result result = new Result();
        ExecutionCoordinator runner = craft(c, result, "minecraft:wooden_pickaxe", 1, StationPolicy.KEEP);

        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(1, c.inventory().countItem(Items.WOODEN_PICKAXE), "pickaxes");
            h.assertBlockPresent(Blocks.CRAFTING_TABLE, table);
        });
    }

    @GameTest(maxTicks = 400)
    public void collectStationForgetsAnOutOfSightTable(GameTestHelper h) {
        deck(h, 16, UNREACHABLE_DECK);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, UNREACHABLE_DECK + 1, 10);
        BlockPos table = new BlockPos(12, UNREACHABLE_DECK + 1, 12);
        h.setBlock(table, Blocks.CRAFTING_TABLE);
        for (int x = 11; x <= 13; x++) {
            for (int z = 11; z <= 13; z++) {
                for (int dy = 0; dy <= 2; dy++) {
                    BlockPos cell = new BlockPos(x, UNREACHABLE_DECK + 1 + dy, z);
                    if (!cell.equals(table)) h.setBlock(cell, Blocks.STONE);
                }
            }
        }
        Task task = new CollectStationTask(Station.CRAFTING_TABLE, h.absolutePos(table));
        TaskContext ctx = new TaskContext(c, h.getLevel());

        h.succeedWhen(() -> {
            TaskStatus status = task.tick(ctx);
            h.assertTrue(status != TaskStatus.RUNNING, "still working: " + task.resultSummary());
            h.assertValueEqual(TaskStatus.SUCCESS, status, "an unreachable station is forgotten");
            h.assertTrue(
                    task.resultSummary().contains("left the crafting table"), "summary was " + task.resultSummary());
            h.assertBlockPresent(Blocks.CRAFTING_TABLE, table);
        });
    }

    @GameTest(maxTicks = 600)
    public void collectStationPutsTheTableBack(GameTestHelper h) {
        deck(h, 16, COLLECT_DECK);
        h.setBlock(6, COLLECT_DECK + 1, 2, Blocks.CRAFTING_TABLE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, COLLECT_DECK + 1, 2);
        BlockPos table = h.absolutePos(new BlockPos(6, COLLECT_DECK + 1, 2));
        Task task = new CollectStationTask(Station.CRAFTING_TABLE, table);
        TaskContext ctx = new TaskContext(c, h.getLevel());
        int[] ticks = {0};
        h.succeedWhen(() -> {
            ticks[0]++;
            boolean running = task.tick(ctx) == TaskStatus.RUNNING;
            h.assertTrue(
                    !running,
                    "still running after " + ticks[0] + " ticks; summary=" + task.resultSummary() + " at="
                            + c.blockPosition() + " slots=" + inventoryText(c));
            h.assertValueEqual(c.inventory().countItem(Items.CRAFTING_TABLE), 1, "tables back");
            h.assertBlockNotPresent(Blocks.CRAFTING_TABLE, h.relativePos(table));
            h.assertValueEqual(task.resultSummary(), "put the crafting table back", "summary");
        });
    }

    /** Two crafts in a row on the same deck: the table stays where it is instead of being taken back and replaced. */
    @GameTest(maxTicks = 2400)
    public void reusesTheTableForTheNextCraft(GameTestHelper h) {
        deck(h, 16, REUSE_DECK);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, REUSE_DECK + 1, 2);
        addLogs(c, Items.JUNGLE_LOG, 8);
        Result first = new Result();
        Result second = new Result();
        ExecutionCoordinator runner = craft(c, first, "minecraft:wooden_pickaxe", 1);
        boolean[] secondStarted = {false};
        BlockPos[] table = new BlockPos[1];
        h.succeedWhen(() -> {
            runner.tick();
            if (!secondStarted[0]) {
                h.assertTrue(first.status == TaskStatus.SUCCESS, "first craft: " + first.status + " " + first.summary);
                h.assertTrue(first.summary.contains("and left it there for now"), "summary was " + first.summary);
                table[0] = stationAt(h, Blocks.CRAFTING_TABLE, 16, REUSE_DECK);
                h.assertTrue(table[0] != null, "the table should still stand after the first craft");
                secondStarted[0] = true;
                runner.setEventSink(second);
                runner.start(new CraftTask("minecraft:wooden_axe", 1, StationPolicy.AUTO), "craft_item");
                return;
            }
            h.assertTrue(second.status == TaskStatus.SUCCESS, "second craft: " + second.status + " " + second.summary);
            h.assertValueEqual(c.inventory().countItem(Items.WOODEN_AXE), 1, "axes");
            h.assertFalse(second.summary.contains("placed a "), "the table must be reused: " + second.summary);
            h.assertTrue(
                    second.summary.contains("used the crafting table at " + coords(table[0])),
                    "summary was " + second.summary);
            h.assertBlockPresent(Blocks.CRAFTING_TABLE, h.relativePos(table[0]));
        });
    }

    @GameTest(maxTicks = 1200)
    public void leavesTableAtBase(GameTestHelper h) {
        deck(h, 16, BASE_DECK);
        h.setBlock(6, BASE_DECK + 1, 2, Blocks.CHEST);
        h.setBlock(2, BASE_DECK + 1, 6, Blocks.BED.white());
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, BASE_DECK + 1, 2);
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(6, BASE_DECK + 1, 2))),
                "base chest should be directly visible");
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(2, BASE_DECK + 1, 6))),
                "base bed should be directly visible");
        addLogs(c, Items.OAK_LOG, 3);
        Result result = new Result();
        ExecutionCoordinator runner = craft(c, result, "minecraft:wooden_pickaxe", 1);
        h.succeedWhen(() -> {
            GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(6, BASE_DECK + 1, 2)));
            GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(2, BASE_DECK + 1, 6)));
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(0, c.inventory().countItem(Items.CRAFTING_TABLE), "crafting tables");
            h.assertTrue(hasBlock(h, Blocks.CRAFTING_TABLE, 16, BASE_DECK), "the table should be left at the base");
            h.assertTrue(
                    result.summary.contains("and left it there (looks like a base)"), "summary was " + result.summary);
        });
    }

    /** A table auto-placed and kept by a craft answers the plan's following place_block for the same block. */
    @GameTest(maxTicks = 600)
    public void keptCraftingStationAnswersAFollowingPlaceBlock(GameTestHelper h) {
        deck(h, 16, PLACE_STATION_DECK);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, PLACE_STATION_DECK + 1, 2);
        addLogs(c, Items.JUNGLE_LOG, 3);
        Result first = new Result();
        Result place = new Result();
        ExecutionCoordinator runner = craft(c, first, "minecraft:wooden_pickaxe", 1);
        boolean[] placeStarted = {false};
        h.succeedWhen(() -> {
            runner.tick();
            if (!placeStarted[0]) {
                h.assertTrue(first.status == TaskStatus.SUCCESS, "craft: " + first.status + " " + first.summary);
                h.assertValueEqual(
                        0, c.inventory().countItem(Items.CRAFTING_TABLE), "the table was kept standing for reuse");
                h.assertTrue(
                        stationAt(h, Blocks.CRAFTING_TABLE, 16, PLACE_STATION_DECK) != null,
                        "the crafted table is standing on the deck");
                placeStarted[0] = true;
                runner.setEventSink(place);
                runner.start(
                        new dev.friendai.features.construction.minecraft.task.PlaceBlockTask(
                                (net.minecraft.world.item.BlockItem) Items.CRAFTING_TABLE, null),
                        "place_block");
                return;
            }
            h.assertTrue(
                    place.status == TaskStatus.SUCCESS,
                    "the standing table satisfies place_block: " + place.status + " " + place.summary);
            h.assertFalse(place.summary.contains("don't have"), place.summary);
            h.assertTrue(place.summary.contains("already standing"), place.summary);
            h.succeed();
        });
    }

    @GameTest(maxTicks = 1200)
    public void takePolicyOverridesBase(GameTestHelper h) {
        deck(h, 16, TAKE_BASE_DECK);
        h.setBlock(6, TAKE_BASE_DECK + 1, 2, Blocks.CHEST);
        h.setBlock(2, TAKE_BASE_DECK + 1, 6, Blocks.BED.white());
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, TAKE_BASE_DECK + 1, 2);
        addLogs(c, Items.DARK_OAK_LOG, 3);
        Result result = new Result();
        ExecutionCoordinator runner = craft(c, result, "minecraft:wooden_pickaxe", 1, StationPolicy.TAKE);
        boolean[] sawStationBreakTarget = {false};
        h.succeedWhen(() -> {
            runner.tick();
            runner.current().filter(task -> !task.debugTargets().isEmpty()).ifPresent(task -> {
                var target = task.debugTargets().getFirst();
                if (target.action() == dev.friendai.debug.DebugAction.BREAK) {
                    sawStationBreakTarget[0] = true;
                }
            });
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(sawStationBreakTarget[0], "craft cleanup should expose the station while taking it back");
            h.assertValueEqual(1, c.inventory().countItem(Items.CRAFTING_TABLE), "crafting tables");
            h.assertFalse(hasBlock(h, Blocks.CRAFTING_TABLE, 16, TAKE_BASE_DECK), "the table should be taken back");
            h.assertTrue(result.summary.contains("and took it back"), "summary was " + result.summary);
        });
    }

    @GameTest(maxTicks = 1200)
    public void keepPolicyInField(GameTestHelper h) {
        deck(h, 16, KEEP_DECK);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, KEEP_DECK + 1, 2);
        addLogs(c, Items.ACACIA_LOG, 3);
        Result result = new Result();
        ExecutionCoordinator runner = craft(c, result, "minecraft:wooden_pickaxe", 1, StationPolicy.KEEP);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(0, c.inventory().countItem(Items.CRAFTING_TABLE), "crafting tables");
            h.assertTrue(hasBlock(h, Blocks.CRAFTING_TABLE, 16, KEEP_DECK), "the table should be left in place");
            h.assertTrue(result.summary.contains("and left it there"), "summary was " + result.summary);
            h.assertFalse(result.summary.contains("looks like a base"), "summary was " + result.summary);
        });
    }

    @GameTest(maxTicks = 1200)
    public void usesExistingTable(GameTestHelper h) {
        deck(h, 16, EXISTING_DECK);
        h.setBlock(8, EXISTING_DECK + 1, 2, Blocks.CRAFTING_TABLE);
        BlockPos table = h.absolutePos(new BlockPos(8, EXISTING_DECK + 1, 2));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, EXISTING_DECK + 1, 2);
        h.assertTrue(GameTestSupport.observeVisible(h, c, table), "crafting table should be directly visible");
        c.inventory().addItem(new ItemStack(Items.SPRUCE_PLANKS, 3));
        c.inventory().addItem(new ItemStack(Items.STICK, 2));
        Result result = new Result();
        ExecutionCoordinator runner = craft(c, result, "minecraft:wooden_pickaxe", 1);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(1, c.inventory().countItem(Items.WOODEN_PICKAXE), "pickaxes");
            h.assertValueEqual(0, c.inventory().countItem(Items.CRAFTING_TABLE), "crafting tables");
            h.assertBlockPresent(Blocks.CRAFTING_TABLE, 8, EXISTING_DECK + 1, 2);
            h.assertTrue(
                    result.summary.contains("used the crafting table at " + coords(table)),
                    "summary was " + result.summary);
        });
    }

    @GameTest(maxTicks = 600)
    public void stonecutterStairs(GameTestHelper h) {
        deck(h, 16, STONECUTTER_DECK);
        h.setBlock(8, STONECUTTER_DECK + 1, 2, Blocks.STONECUTTER);
        h.setBlock(8, STONECUTTER_DECK + 1, 6, Blocks.CRAFTING_TABLE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, STONECUTTER_DECK + 1, 2);
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(8, STONECUTTER_DECK + 1, 2))),
                "stonecutter should be visible");
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(8, STONECUTTER_DECK + 1, 6))),
                "crafting table should be visible");
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(8, STONECUTTER_DECK + 1, 2))),
                "stonecutter should be visible");
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(8, STONECUTTER_DECK + 1, 6))),
                "crafting table should be visible");
        c.inventory().addItem(new ItemStack(Items.ANDESITE, 4));
        Result result = new Result();
        ExecutionCoordinator runner = craft(c, result, "minecraft:andesite_stairs", 4);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(4, c.inventory().countItem(Items.ANDESITE_STAIRS), "stairs");
            h.assertValueEqual(0, c.inventory().countItem(Items.ANDESITE), "andesite left");
            h.assertTrue(result.summary.contains("used the stonecutter at "), "summary was " + result.summary);
        });
    }

    @GameTest(maxTicks = 600)
    public void smithingKeepsEnchantment(GameTestHelper h) {
        deck(h, 16, SMITHING_DECK);
        h.setBlock(8, SMITHING_DECK + 1, 2, Blocks.SMITHING_TABLE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, SMITHING_DECK + 1, 2);
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(8, SMITHING_DECK + 1, 2))),
                "smithing table should be visible");
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(8, SMITHING_DECK + 1, 2))),
                "smithing table should be visible");
        Holder<Enchantment> sharpness = h.getLevel()
                .registryAccess()
                .lookupOrThrow(Registries.ENCHANTMENT)
                .getOrThrow(Enchantments.SHARPNESS);
        ItemStack sword = new ItemStack(Items.DIAMOND_SWORD);
        sword.enchant(sharpness, 3);
        c.inventory().addItem(sword);
        c.inventory().addItem(new ItemStack(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE));
        c.inventory().addItem(new ItemStack(Items.NETHERITE_INGOT));
        Result result = new Result();
        ExecutionCoordinator runner = craft(c, result, "minecraft:netherite_sword", 1);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(1, c.inventory().countItem(Items.NETHERITE_SWORD), "netherite swords");
            h.assertValueEqual(0, c.inventory().countItem(Items.DIAMOND_SWORD), "diamond swords left");
            h.assertValueEqual(0, c.inventory().countItem(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE), "templates left");
            h.assertValueEqual(0, c.inventory().countItem(Items.NETHERITE_INGOT), "netherite ingots left");
            ItemStack upgraded = find(c, Items.NETHERITE_SWORD);
            h.assertValueEqual(3, upgraded.getEnchantments().getLevel(sharpness), "sharpness on the upgraded sword");
            h.assertTrue(result.summary.contains("used the smithing table at "), "summary was " + result.summary);
        });
    }

    @GameTest(maxTicks = 1200)
    public void smithingTrimKeepsEnchantmentAndWear(GameTestHelper h) {
        deck(h, 16, TRIM_DECK);
        h.setBlock(8, TRIM_DECK + 1, 2, Blocks.SMITHING_TABLE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, TRIM_DECK + 1, 2);
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(8, TRIM_DECK + 1, 2))),
                "smithing table should be visible");
        Holder<Enchantment> protection = h.getLevel()
                .registryAccess()
                .lookupOrThrow(Registries.ENCHANTMENT)
                .getOrThrow(Enchantments.PROTECTION);
        ItemStack chestplate = new ItemStack(Items.DIAMOND_CHESTPLATE);
        chestplate.enchant(protection, 2);
        chestplate.setDamageValue(120);
        // Hold the armor in the main hand so the companion's combat tick cannot auto-equip it before the trim.
        c.setItemInHand(InteractionHand.MAIN_HAND, chestplate);
        c.inventory().addItem(new ItemStack(Items.SENTRY_ARMOR_TRIM_SMITHING_TEMPLATE));
        c.inventory().addItem(new ItemStack(Items.IRON_INGOT));
        Result result = new Result();
        ExecutionCoordinator runner = new ExecutionCoordinator(c, () -> 300, () -> false);
        runner.setEventSink(result);
        runner.start(
                new CraftTask(
                        "minecraft:diamond_chestplate",
                        1,
                        StationPolicy.AUTO,
                        "minecraft:sentry_armor_trim_smithing_template",
                        "minecraft:iron_ingot"),
                "craft_item");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(1, c.inventory().countItem(Items.DIAMOND_CHESTPLATE), "trimmed chestplate");
            h.assertValueEqual(0, c.inventory().countItem(Items.SENTRY_ARMOR_TRIM_SMITHING_TEMPLATE), "template used");
            h.assertValueEqual(0, c.inventory().countItem(Items.IRON_INGOT), "material used");
            ItemStack trimmed = find(c, Items.DIAMOND_CHESTPLATE);
            h.assertTrue(
                    trimmed.get(net.minecraft.core.component.DataComponents.TRIM) != null,
                    "the trimmed chestplate carries its trim component");
            h.assertValueEqual(2, trimmed.getEnchantments().getLevel(protection), "enchantment kept");
            h.assertValueEqual(120, trimmed.getDamageValue(), "wear kept");
            h.assertTrue(result.summary.contains("used the smithing table at "), "summary was " + result.summary);
        });
    }

    @GameTest(maxTicks = 600)
    public void cakeReturnsBuckets(GameTestHelper h) {
        deck(h, 16, CAKE_DECK);
        h.setBlock(8, CAKE_DECK + 1, 2, Blocks.CRAFTING_TABLE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, CAKE_DECK + 1, 2);
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(8, CAKE_DECK + 1, 2))),
                "crafting table should be visible");
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(8, CAKE_DECK + 1, 2))),
                "crafting table should be visible");
        for (int i = 0; i < 3; i++) {
            c.inventory().addItem(new ItemStack(Items.MILK_BUCKET));
        }
        c.inventory().addItem(new ItemStack(Items.SUGAR, 2));
        c.inventory().addItem(new ItemStack(Items.EGG));
        c.inventory().addItem(new ItemStack(Items.WHEAT, 3));
        Result result = new Result();
        ExecutionCoordinator runner = craft(c, result, "minecraft:cake", 1);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertValueEqual(1, c.inventory().countItem(Items.CAKE), "cakes");
            h.assertValueEqual(0, c.inventory().countItem(Items.MILK_BUCKET), "milk buckets left");
            h.assertValueEqual(3, c.inventory().countItem(Items.BUCKET), "returned buckets");
        });
    }

    @GameTest(maxTicks = 1200)
    public void takeBackFailsGracefully(GameTestHelper h) {
        deck(h, 16, TAKE_FAIL_DECK);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, TAKE_FAIL_DECK + 1, 2);
        addLogs(c, Items.ACACIA_LOG, 3);
        Result result = new Result();
        ExecutionCoordinator runner = craft(c, result, "minecraft:wooden_pickaxe", 1, StationPolicy.TAKE);
        boolean[] protectedOnce = {false};
        h.succeedWhen(() -> {
            runner.tick();
            if (!protectedOnce[0] && hasBlock(h, Blocks.CRAFTING_TABLE, 16, TAKE_FAIL_DECK)) {
                c.hands().overrideProtection(pos -> true);
                protectedOnce[0] = true;
            }
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(protectedOnce[0], "the table was never placed");
            h.assertTrue(result.summary.contains("but couldn't take it back: "), "summary was " + result.summary);
            h.assertTrue(hasBlock(h, Blocks.CRAFTING_TABLE, 16, TAKE_FAIL_DECK), "the protected table should remain");
        });
    }

    @GameTest(maxTicks = 600)
    public void specialRecipeImbuesTippedArrows(GameTestHelper h) {
        int y = 292;
        deck(h, 16, y);
        BlockPos table = h.absolutePos(new BlockPos(4, y + 1, 4));
        h.setBlock(new BlockPos(4, y + 1, 4), Blocks.CRAFTING_TABLE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, y + 1, 2);
        h.assertTrue(GameTestSupport.observeVisible(h, c, table), "crafting table should be visible");
        c.inventory()
                .addItem(net.minecraft.world.item.alchemy.PotionContents.createItemStack(
                        Items.LINGERING_POTION, net.minecraft.world.item.alchemy.Potions.STRONG_HEALING));
        c.inventory().addItem(new ItemStack(Items.ARROW, 8));
        Result result = new Result();
        ExecutionCoordinator runner = craft(c, result, "minecraft:tipped_arrow", 8, StationPolicy.KEEP);
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "not finished: " + result.status + " " + result.summary);
            h.assertTrue(
                    c.inventory().countItem(Items.TIPPED_ARROW) >= 8,
                    "tipped arrows were crafted: " + c.inventory().countItem(Items.TIPPED_ARROW));
            h.assertValueEqual(c.inventory().countItem(Items.ARROW), 0, "arrows were consumed");
        });
    }
}
