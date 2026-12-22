package dev.friendai.test;

import com.google.gson.JsonParser;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.acquisition.minecraft.task.ExploreEndCityTask;
import dev.friendai.features.acquisition.minecraft.task.ExploreOceanMonumentTask;
import dev.friendai.features.acquisition.minecraft.task.ObtainTask;
import dev.friendai.features.construction.minecraft.task.SpecialStructureTask;
import dev.friendai.features.construction.special.Offset;
import dev.friendai.features.construction.special.SpecialStructure;
import dev.friendai.features.construction.special.StructureBook;
import dev.friendai.features.construction.special.StructureSnapshot;
import dev.friendai.features.navigation.minecraft.task.TravelThroughPortalTask;
import dev.friendai.features.places.PlaceFile;
import dev.friendai.features.places.PlaceRegistry;
import dev.friendai.foundation.places.Place;
import dev.friendai.foundation.places.PlaceKind;
import dev.friendai.foundation.places.PlaceLimits;
import dev.friendai.foundation.places.PlaceSource;
import dev.friendai.foundation.places.PlaceValues;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.server.execution.TaskEventSink;
import dev.friendai.server.execution.tools.MinecraftObtainSubtaskFactory;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.structure.StructureIndex;
import dev.friendai.task.structure.StructureSite;
import dev.friendai.task.structure.StructureSnapshotBuilder;
import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.phys.Vec3;

public class StructureTests {
    private static SpecialStructure structure(String id) {
        return StructureBook.withBuiltins().get(id).orElseThrow();
    }

    private static StructureSnapshot snapshot(GameTestHelper h, CompanionEntity c, String id, int max) {
        StructureSite site = new StructureSite(h.absolutePos(new BlockPos(2, 2, 2)), Rotation.NONE);
        return StructureSnapshotBuilder.build(h.getLevel(), c, structure(id), site, max);
    }

    @GameTest
    public void book_matches_registries(GameTestHelper h) {
        var problems = StructureIndex.validate(StructureBook.withBuiltins());
        h.assertTrue(problems.isEmpty(), "registry problems: " + problems);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void snapshot_reports_free_site(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        StructureSnapshot snap = snapshot(h, c, "iron_golem", 4);
        h.assertTrue(snap.footprintFree(), "footprint should be free");
        h.assertFalse(snap.entityInFootprint(), "nobody stands there");
        h.assertFalse(snap.protectedArea(), "site is not protected");
        h.assertFalse(snap.inEnd(), "overworld");
        h.assertTrue(snap.correctBodyBlocks().isEmpty(), "nothing built yet");
        h.assertFalse(snap.outcomeAlreadyPresent(), "nothing finished yet");
        h.assertTrue(snap.nearbySpawned() == 0, "no golems yet, got " + snap.nearbySpawned());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void snapshot_sees_companion_in_footprint(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 3, 2, 2);
        StructureSnapshot snap = snapshot(h, c, "iron_golem", 4);
        h.assertTrue(snap.entityInFootprint(), "the companion stands in the footprint");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void snapshot_sees_player_in_footprint(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        GameTestSupport.mockPlayerAt(h, 3, 2, 2);
        StructureSnapshot snap = snapshot(h, c, "iron_golem", 4);
        h.assertTrue(snap.entityInFootprint(), "the player stands in the footprint");
        h.assertTrue(snap.blockers().contains("minecraft:player"), "blockers were " + snap.blockers());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void player_on_site_waits_instead_of_failing(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        c.inventory().addItem(new ItemStack(Items.IRON_BLOCK, 4));
        GameTestSupport.mockPlayerAt(h, 3, 2, 2);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(task(h, "iron_golem", 2, 2, 2), "special:iron_golem");
        int[] ticks = {0};
        h.succeedWhen(() -> {
            runner.tick();
            ticks[0]++;
            if (ticks[0] < 205) {
                h.assertTrue(
                        result.status == null,
                        "must wait for the player, failed at tick " + ticks[0] + ": " + result.summary);
                return;
            }
            h.assertTrue(result.status == TaskStatus.FAILED, "status " + result.status + ": " + result.summary);
            h.assertTrue(result.summary.contains("minecraft:player"), "summary was " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void snapshot_counts_nearby_golems(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        h.spawn(EntityTypes.IRON_GOLEM, 6, 2, 2);
        h.spawn(EntityTypes.IRON_GOLEM, 7, 2, 3);
        h.spawn(EntityTypes.SNOW_GOLEM, 6, 2, 3);
        StructureSnapshot snap = snapshot(h, c, "iron_golem", 4);
        h.assertTrue(snap.nearbySpawned() == 2, "expected 2 iron golems, got " + snap.nearbySpawned());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void snapshot_marks_matching_body_blocks(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        h.setBlock(3, 2, 2, net.minecraft.world.level.block.Blocks.IRON_BLOCK);
        StructureSnapshot snap = snapshot(h, c, "iron_golem", 4);
        h.assertTrue(
                snap.correctBodyBlocks().contains(new dev.friendai.features.construction.special.Offset(1, 0, 0)),
                "the iron block at offset 1,0,0 should count as built");
        h.assertTrue(snap.footprintFree(), "a correct body block does not block the footprint");
        h.succeed();
    }

    private static final class Result implements TaskEventSink {
        TaskStatus status;
        String summary = "";
        int cancelled;

        @Override
        public void onFinished(int id, String toolName, TaskStatus status, String summary) {
            this.status = status;
            this.summary = summary;
        }

        @Override
        public void onCancelled(int id, String toolName, String reason) {
            cancelled++;
        }

        @Override
        public void onNotice(String text) {}
    }

    private static ExecutionCoordinator runner(CompanionEntity companion, Result result) {
        return runner(companion, result, 600);
    }

    private static ExecutionCoordinator runner(CompanionEntity companion, Result result, int timeoutSec) {
        ExecutionCoordinator runner = new ExecutionCoordinator(companion, () -> timeoutSec, () -> false);
        runner.setEventSink(result);
        return runner;
    }

    /** An owner of its own, so a recorded place never collides with another test's book. */
    private static UUID owner(GameTestHelper h, CompanionEntity companion) {
        var player = GameTestSupport.onlinePlayer(h, "portal", 1, 2, 1, true);
        companion.setOwner(player.id());
        return player.id();
    }

    /** A lit portal frame at a test-relative site, with the blocks vanilla would have placed on ignition. */
    private static void litPortalAt(GameTestHelper h, int x, int y, int z) {
        StructureSite site = new StructureSite(h.absolutePos(new BlockPos(x, y, z)), Rotation.NONE);
        SpecialStructure portal = structure("nether_portal");
        for (var block : portal.body().blocks()) {
            h.getLevel()
                    .setBlock(
                            site.pos(portal, new Offset(block.x(), block.y(), block.z())),
                            Blocks.OBSIDIAN.defaultBlockState(),
                            3);
        }
        for (int dx = 1; dx <= 2; dx++) {
            for (int dy = 1; dy <= 3; dy++) {
                h.setBlock(x + dx, y + dy, z, Blocks.NETHER_PORTAL);
            }
        }
    }

    /**
     * GameTests share one world, so a portal an earlier test built in a neighbouring cell can sit inside the 16-block
     * search of this one. Clear those lit blocks; frames stay and nothing a later test owns has been built yet.
     */
    private static void clearStrayPortals(GameTestHelper h, CompanionEntity companion) {
        BlockPos origin = companion.blockPosition();
        var level = h.getLevel();
        for (int dx = -16; dx <= 16; dx++) {
            for (int dz = -16; dz <= 16; dz++) {
                if (!level.hasChunkAt(origin.offset(dx, 0, dz))) {
                    continue;
                }
                for (int dy = -4; dy <= 4; dy++) {
                    BlockPos at = origin.offset(dx, dy, dz);
                    if (level.getBlockState(at).is(Blocks.NETHER_PORTAL)) {
                        level.removeBlock(at, false);
                    }
                }
            }
        }
    }

    private static SpecialStructureTask task(GameTestHelper h, String id, int x, int y, int z) {
        return new SpecialStructureTask(structure(id), h.absolutePos(new BlockPos(x, y, z)), Rotation.NONE, 4);
    }

    private static int count(GameTestHelper h, net.minecraft.world.entity.EntityType<?> type) {
        return h.getLevel()
                .getEntities(type, h.getBounds().inflate(4), e -> true)
                .size();
    }

    private static ToolResult callTool(
            GameTestHelper h, CompanionEntity c, UUID caller, AccessLevel access, String name, String json) {
        ToolCall call = new ToolCall("1", name, JsonParser.parseString(json).getAsJsonObject(), json, null);
        return GameTestToolRegistry.create(c, () -> 32).bind(c).execute(call, new Caller(caller, "tester", access));
    }

    private static String siteArgs(GameTestHelper h, String kind, int x, int y, int z) {
        BlockPos pos = h.absolutePos(new BlockPos(x, y, z));
        return "{\"kind\":\"" + kind + "\",\"x\":" + pos.getX() + ",\"y\":" + pos.getY() + ",\"z\":" + pos.getZ()
                + ",\"facing\":\"south\"}";
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void tool_build_special_builds_snow_golem(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 8, 2, 8);
        // The job re-derives the caller's access when it activates, so the caller has to be the companion's owner.
        UUID owner = owner(h, c);
        c.inventory().addItem(new ItemStack(Items.SNOW_BLOCK, 2));
        c.inventory().addItem(new ItemStack(Items.CARVED_PUMPKIN, 1));
        ToolResult r = callTool(h, c, owner, AccessLevel.OWNER, "build_special", siteArgs(h, "snow_golem", 3, 2, 3));
        h.assertFalse(r.error(), "error: " + r.content());
        h.succeedWhen(() -> h.assertTrue(count(h, EntityTypes.SNOW_GOLEM) >= 1, "a snow golem should exist"));
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void tool_build_special_rejects_unknown_kind(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 8, 2, 8);
        ToolResult r =
                callTool(h, c, UUID.randomUUID(), AccessLevel.TRUSTED, "build_special", siteArgs(h, "dragon", 3, 2, 3));
        h.assertTrue(r.error(), "an unknown kind must be an error");
        h.assertTrue(r.content().contains("iron_golem"), "the error should list valid kinds: " + r.content());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void tool_plan_special_reports_missing_item(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 8, 2, 8);
        ToolResult r = callTool(
                h, c, UUID.randomUUID(), AccessLevel.TRUSTED, "plan_special", siteArgs(h, "nether_portal", 3, 2, 3));
        h.assertFalse(r.error(), "error: " + r.content());
        h.assertTrue(r.content().contains("minecraft:flint_and_steel"), "result was " + r.content());
        h.assertTrue(
                c.executionCoordinator().current().isEmpty()
                        || !c.executionCoordinator().current().get().type().startsWith("special:"),
                "planning must not start a task");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void tool_build_special_needs_the_finishing_block(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 8, 2, 8);
        c.inventory().addItem(new ItemStack(Items.SNOW_BLOCK, 2));
        ToolResult r = callTool(
                h, c, UUID.randomUUID(), AccessLevel.TRUSTED, "build_special", siteArgs(h, "snow_golem", 3, 2, 3));
        h.assertTrue(r.error(), "no pumpkin must be refused up front");
        h.assertTrue(r.content().contains("minecraft:carved_pumpkin"), "result was " + r.content());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void tool_build_special_guest_denied(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 8, 2, 8);
        ToolResult r = callTool(
                h, c, UUID.randomUUID(), AccessLevel.GUEST, "build_special", siteArgs(h, "snow_golem", 3, 2, 3));
        h.assertTrue(r.error(), "a guest must not build");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void snow_golem_spawns(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 8, 2, 8);
        c.inventory().addItem(new ItemStack(Items.SNOW_BLOCK, 2));
        c.inventory().addItem(new ItemStack(Items.CARVED_PUMPKIN, 1));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(task(h, "snow_golem", 3, 2, 3), "build_special");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "status " + result.status + ": " + result.summary);
            h.assertTrue(count(h, EntityTypes.SNOW_GOLEM) >= 1, "a snow golem should exist");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1600)
    public void iron_golem_spawns(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        c.inventory().addItem(new ItemStack(Items.IRON_BLOCK, 4));
        c.inventory().addItem(new ItemStack(Items.CARVED_PUMPKIN, 1));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(task(h, "iron_golem", 3, 2, 3), "build_special");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "status " + result.status + ": " + result.summary);
            h.assertTrue(count(h, EntityTypes.IRON_GOLEM) >= 1, "an iron golem should exist");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1600)
    public void wither_spawns(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        c.inventory().addItem(new ItemStack(Items.SOUL_SAND, 4));
        c.inventory().addItem(new ItemStack(Items.WITHER_SKELETON_SKULL, 3));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(task(h, "wither", 3, 2, 3), "build_special");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "status " + result.status + ": " + result.summary);
            var withers = h.getLevel()
                    .getEntitiesOfClass(
                            net.minecraft.world.entity.boss.wither.WitherBoss.class,
                            new net.minecraft.world.phys.AABB(h.absolutePos(new BlockPos(2, 2, 2))).inflate(12));
            h.assertTrue(!withers.isEmpty(), "a Wither should exist");
            withers.forEach(wither -> wither.kill(h.getLevel()));
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 4000)
    public void nether_portal_lights(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        c.inventory().addItem(new ItemStack(Items.OBSIDIAN, 10));
        c.inventory().addItem(new ItemStack(Items.COBBLESTONE, 16));
        c.inventory().addItem(new ItemStack(Items.FLINT_AND_STEEL, 1));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(task(h, "nether_portal", 3, 2, 3), "build_special");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "status " + result.status + ": " + result.summary);
            h.assertTrue(h.getBlockState(new BlockPos(4, 3, 3)).is(Blocks.NETHER_PORTAL), "the portal should be lit");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 5000)
    public void a_nether_portal_at_an_edge_site_transits(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        c.inventory().addItem(new ItemStack(Items.OBSIDIAN, 10));
        c.inventory().addItem(new ItemStack(Items.COBBLESTONE, 16));
        c.inventory().addItem(new ItemStack(Items.FLINT_AND_STEEL, 1));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(task(h, "nether_portal", 12, 2, 12), "build_special");
        boolean[] entered = {false};
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "status " + result.status + ": " + result.summary);
            BlockPos portal = null;
            for (BlockPos p : BlockPos.betweenClosed(new BlockPos(12, 3, 12), new BlockPos(15, 7, 15))) {
                if (h.getBlockState(p).is(Blocks.NETHER_PORTAL)) {
                    portal = h.absolutePos(p);
                    break;
                }
            }
            h.assertTrue(portal != null, "the built portal should exist");
            if (!entered[0]) {
                c.teleportTo(portal.getX() + 0.5, portal.getY(), portal.getZ() + 0.5);
                entered[0] = true;
                return;
            }
            h.assertTrue(
                    c.level().dimension().identifier().toString().equals("minecraft:the_nether"),
                    "still in " + c.level().dimension().identifier());
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 4000)
    public void a_lit_portal_transits_a_companion(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        c.inventory().addItem(new ItemStack(Items.OBSIDIAN, 10));
        c.inventory().addItem(new ItemStack(Items.COBBLESTONE, 16));
        c.inventory().addItem(new ItemStack(Items.FLINT_AND_STEEL, 1));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(task(h, "nether_portal", 3, 2, 3), "build_special");
        boolean[] entered = {false};
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "status " + result.status + ": " + result.summary);
            if (!entered[0]) {
                BlockPos portal = h.absolutePos(new BlockPos(4, 3, 3));
                h.assertTrue(h.getBlockState(new BlockPos(4, 3, 3)).is(Blocks.NETHER_PORTAL), "portal lit");
                c.teleportTo(portal.getX() + 0.5, portal.getY(), portal.getZ() + 0.5);
                entered[0] = true;
                return;
            }
            h.assertTrue(
                    c.level().dimension().identifier().toString().equals("minecraft:the_nether"),
                    "still in " + c.level().dimension().identifier() + " at " + c.blockPosition());
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 4000)
    public void a_portal_task_walks_through_the_lit_portal(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        owner(h, c);
        c.executionCoordinator().setPaused(true);
        clearStrayPortals(h, c);
        c.inventory().addItem(new ItemStack(Items.OBSIDIAN, 10));
        c.inventory().addItem(new ItemStack(Items.COBBLESTONE, 16));
        c.inventory().addItem(new ItemStack(Items.FLINT_AND_STEEL, 1));
        Result built = new Result();
        ExecutionCoordinator builder = runner(c, built);
        builder.start(task(h, "nether_portal", 3, 2, 3), "build_special");
        boolean[] started = {false};
        h.succeedWhen(() -> {
            if (!started[0]) {
                builder.tick();
                h.assertTrue(built.status == TaskStatus.SUCCESS, "portal build " + built.status + ": " + built.summary);
                started[0] = true;
                builder.start(new TravelThroughPortalTask("minecraft:the_nether"), "travel_through_portal");
                return;
            }
            builder.tick();
            h.assertTrue(
                    c.level().dimension().identifier().toString().equals("minecraft:the_nether"),
                    "still in " + c.level().dimension().identifier() + " at " + c.blockPosition());
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void blocked_by_stone(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        c.inventory().addItem(new ItemStack(Items.SNOW_BLOCK, 2));
        c.inventory().addItem(new ItemStack(Items.CARVED_PUMPKIN, 1));
        h.setBlock(3, 3, 3, Blocks.STONE);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(task(h, "snow_golem", 3, 2, 3), "build_special");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "status " + result.status);
            h.assertTrue(result.summary.contains("room"), "summary was " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void protected_area_fails_with_reason(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        c.inventory().addItem(new ItemStack(Items.SNOW_BLOCK, 2));
        c.inventory().addItem(new ItemStack(Items.CARVED_PUMPKIN, 1));
        c.hands().overrideProtection(pos -> true);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(task(h, "snow_golem", 3, 2, 3), "build_special");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "status " + result.status);
            h.assertTrue(result.summary.contains("protect"), "summary was " + result.summary);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void finishing_item_missing_names_item(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        c.inventory().addItem(new ItemStack(Items.OBSIDIAN, 10));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(task(h, "nether_portal", 3, 2, 3), "build_special");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "status " + result.status);
            h.assertTrue(result.summary.contains("flint_and_steel"), "summary was " + result.summary);
            h.assertTrue(h.getBlockState(new BlockPos(3, 3, 3)).isAir(), "nothing should be built without the item");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void existing_frame_skips_building(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        c.inventory().addItem(new ItemStack(Items.FLINT_AND_STEEL, 1));
        StructureSite site = new StructureSite(h.absolutePos(new BlockPos(3, 2, 3)), Rotation.NONE);
        SpecialStructure portal = structure("nether_portal");
        for (var block : portal.body().blocks()) {
            h.getLevel()
                    .setBlock(
                            site.pos(portal, new Offset(block.x(), block.y(), block.z())),
                            Blocks.OBSIDIAN.defaultBlockState(),
                            3);
        }
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(task(h, "nether_portal", 3, 2, 3), "build_special");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "status " + result.status + ": " + result.summary);
            h.assertTrue(h.getBlockState(new BlockPos(4, 3, 3)).is(Blocks.NETHER_PORTAL), "the portal should be lit");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 6000)
    public void portal_trip_builds_lights_and_records_the_return_anchor(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        // The runtime attaches the companion manager, which the trip needs to index the body it arrives in.
        var state = GameTestSupport.runtime(h);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        UUID ownerId = owner(h, c);
        c.executionCoordinator().setPaused(true);
        clearStrayPortals(h, c);
        c.inventory().addItem(new ItemStack(Items.OBSIDIAN, 10));
        c.inventory().addItem(new ItemStack(Items.COBBLESTONE, 16));
        c.inventory().addItem(new ItemStack(Items.FLINT_AND_STEEL, 1));
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result, 1800);
        runner.start(new TravelThroughPortalTask("the_nether"), "travel_through_portal");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.SUCCESS, "status " + result.status + ": " + result.summary);
            // Crossing a dimension replaces the body, so the body that matters is the one the owner index holds.
            CompanionEntity arrived =
                    CompanionManager.get(h.getLevel().getServer()).find(ownerId).orElse(null);
            h.assertTrue(arrived != null, "the arriving body should be indexed for its owner");
            h.assertTrue(
                    arrived.level().dimension().identifier().toString().equals("minecraft:the_nether"),
                    "still in " + arrived.level().dimension().identifier() + " at " + arrived.blockPosition());
            PlaceRegistry book = state.places().book(ownerId);
            Place anchor = book.find("return portal", "minecraft:overworld").orElse(null);
            h.assertTrue(
                    anchor != null && anchor.kind() == PlaceKind.PORTAL,
                    "the return anchor should be a portal place, got " + anchor);
            PlaceRegistry reloaded = PlaceFile.decode(PlaceFile.encode(book), PlaceLimits.DEFAULTS);
            h.assertTrue(
                    reloaded.find("return portal", "minecraft:overworld").isPresent(),
                    "the return anchor should survive a save and reload");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_32, maxTicks = 12000)
    public void obtainsFlintAndSteelFromScratchAndLightsADiscoveredPortal(GameTestHelper h) {
        GameTestSupport.platform(h, 32);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 16, 2, 16);
        UUID ownerId = owner(h, c);
        for (int i = 0; i < 4; i++) {
            BlockPos log = new BlockPos(4 + i * 2, 2, 10);
            h.setBlock(log, Blocks.OAK_LOG);
            h.assertTrue(GameTestSupport.observeVisible(h, c, h.absolutePos(log)), "log visible at " + log);
        }
        for (int i = 0; i < 14; i++) {
            BlockPos stone = new BlockPos(4 + i, 2, 6);
            h.setBlock(stone, Blocks.STONE);
            h.assertTrue(GameTestSupport.observeVisible(h, c, h.absolutePos(stone)), "stone visible at " + stone);
        }
        for (int i = 0; i < 2; i++) {
            BlockPos iron = new BlockPos(20 + i * 2, 2, 10);
            BlockPos coal = new BlockPos(24 + i * 2, 2, 10);
            h.setBlock(iron, Blocks.IRON_ORE);
            h.setBlock(coal, Blocks.COAL_ORE);
            h.assertTrue(GameTestSupport.observeVisible(h, c, h.absolutePos(iron)), "iron ore visible");
            h.assertTrue(GameTestSupport.observeVisible(h, c, h.absolutePos(coal)), "coal ore visible");
        }
        h.setBlock(new BlockPos(16, 2, 12), Blocks.CHEST);
        net.minecraft.world.Container chest = h.getLevel().getBlockEntity(h.absolutePos(new BlockPos(16, 2, 12)))
                        instanceof net.minecraft.world.Container container
                ? container
                : null;
        h.assertTrue(chest != null, "chest block entity");
        chest.setItem(0, new ItemStack(Items.FLINT, 1));
        chest.setChanged();
        StructureSite site = new StructureSite(h.absolutePos(new BlockPos(24, 2, 22)), Rotation.NONE);
        SpecialStructure portalStructure = structure("nether_portal");
        for (var block : portalStructure.body().blocks()) {
            h.getLevel()
                    .setBlock(
                            site.pos(portalStructure, new Offset(block.x(), block.y(), block.z())),
                            Blocks.OBSIDIAN.defaultBlockState(),
                            3);
        }
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result, 1800);
        runner.start(
                new ObtainTask("minecraft:flint_and_steel", 1, true, false, new MinecraftObtainSubtaskFactory()),
                "obtain_item");
        int[] phase = {0};
        h.succeedWhen(() -> {
            runner.tick();
            if (result.status == null || result.status == TaskStatus.RUNNING) return;
            if (phase[0] == 0) {
                h.assertTrue(result.status == TaskStatus.SUCCESS, "obtain " + result.status + " " + result.summary);
                h.assertValueEqual(c.inventory().countItem(Items.FLINT_AND_STEEL), 1, "flint and steel crafted");
                h.assertValueEqual(c.inventory().countItem(Items.OBSIDIAN), 0, "no obsidian was supplied");
                h.assertValueEqual(chest.countItem(Items.FLINT), 0, "the flint left the chest");
                int gathered = 0;
                for (int i = 0; i < 4; i++) {
                    if (!h.getBlockState(new BlockPos(4 + i * 2, 2, 10)).is(Blocks.OAK_LOG)) gathered++;
                }
                for (int i = 0; i < 14; i++) {
                    if (!h.getBlockState(new BlockPos(4 + i, 2, 6)).is(Blocks.STONE)) gathered++;
                }
                for (int i = 0; i < 2; i++) {
                    if (!h.getBlockState(new BlockPos(20 + i * 2, 2, 10)).is(Blocks.IRON_ORE)) gathered++;
                    if (!h.getBlockState(new BlockPos(24 + i * 2, 2, 10)).is(Blocks.COAL_ORE)) gathered++;
                }
                h.assertTrue(gathered >= 8, "the supplies had to be gathered from the world, changed=" + gathered);
                boolean worn = false;
                for (int slot = 0; slot < c.inventory().getContainerSize(); slot++) {
                    ItemStack stack = c.inventory().getItem(slot);
                    if (stack.isDamageableItem() && stack.getDamageValue() > 0) worn = true;
                }
                h.assertTrue(worn, "a gathered tool should show its actual wear");
                result.status = null;
                result.summary = "";
                phase[0] = 1;
                runner.start(task(h, "nether_portal", 24, 2, 22), "build_special");
                return;
            }
            if (phase[0] == 1) {
                h.assertTrue(result.status == TaskStatus.SUCCESS, "light " + result.status + " " + result.summary);
                h.assertTrue(h.getBlockState(new BlockPos(25, 3, 22)).is(Blocks.NETHER_PORTAL), "portal should be lit");
                result.status = null;
                result.summary = "";
                phase[0] = 2;
                runner.start(new TravelThroughPortalTask("the_nether"), "travel_through_portal");
                return;
            }
            h.assertTrue(result.status == TaskStatus.SUCCESS, "travel " + result.status + " " + result.summary);
            CompanionEntity arrived =
                    CompanionManager.get(h.getLevel().getServer()).find(ownerId).orElse(null);
            h.assertTrue(arrived != null, "the arriving body should be indexed for its owner");
            h.assertTrue(
                    arrived.level().dimension().identifier().toString().equals("minecraft:the_nether"),
                    "arrived in " + arrived.level().dimension().identifier());
            h.assertValueEqual(
                    arrived.inventory().countItem(Items.OBSIDIAN), 0, "the portal was lit from the ruined frame");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 3000)
    public void lootsAVerifiedEndCityAndReturnsToTheOuterIslandLanding(GameTestHelper h) {
        ServerLevel end = h.getLevel().getServer().getLevel(net.minecraft.world.level.Level.END);
        h.assertTrue(end != null, "the test server has an End level");
        int x = 200;
        int z = 200;
        int y = 65;
        int chunkX = Math.floorDiv(x, 16);
        int chunkZ = Math.floorDiv(z, 16);
        end.setChunkForced(chunkX, chunkZ, true);
        end.getChunk(chunkX, chunkZ);
        for (int dx = -4; dx <= 4; dx++) {
            for (int dz = -4; dz <= 4; dz++) {
                end.setBlock(new BlockPos(x + dx, y - 1, z + dz), Blocks.END_STONE.defaultBlockState(), 3);
                for (int dy = 0; dy <= 4; dy++) {
                    end.setBlock(new BlockPos(x + dx, y + dy, z + dz), Blocks.AIR.defaultBlockState(), 3);
                }
            }
        }
        end.setBlock(new BlockPos(x + 3, y, z + 2), Blocks.PURPUR_BLOCK.defaultBlockState(), 3);
        end.setBlock(new BlockPos(x + 3, y, z + 3), Blocks.PURPUR_PILLAR.defaultBlockState(), 3);
        BlockPos cityChest = new BlockPos(x + 2, y, z + 2);
        end.setBlock(cityChest, Blocks.CHEST.defaultBlockState(), 3);
        if (end.getBlockEntity(cityChest) instanceof net.minecraft.world.Container chest) {
            chest.setItem(0, new ItemStack(Items.GOLD_BLOCK, 1));
            chest.setChanged();
        }
        var ownerPlayer = GameTestSupport.onlinePlayer(h, "end-city", 1, 3, 1, true);
        UUID ownerId = ownerPlayer.id();
        CompanionEntity c =
                FriendaiEntities.COMPANION.create(end, net.minecraft.world.entity.EntitySpawnReason.COMMAND);
        c.setOwner(ownerId);
        c.snapTo(x + 0.5, y, z + 0.5, 0, 0);
        end.addFreshEntity(c);
        CompanionManager.get(h.getLevel().getServer()).register(c);
        c.executionCoordinator().setPaused(true);
        if (end.getBlockEntity(cityChest) instanceof net.minecraft.world.Container chest) {
            dev.friendai.task.interact.ContainerAccess.recordContents(
                    new dev.friendai.task.TaskContext(c, end), cityChest, chest);
        }
        var book = GameTestSupport.runtime(h).places().book(ownerId);
        book.remember(
                new PlaceValues(
                        "structure end_city",
                        PlaceKind.LANDMARK,
                        "",
                        "minecraft:the_end",
                        new Pos(x, y, z),
                        8,
                        java.util.Set.of(),
                        PlaceSource.STRUCTURE,
                        ownerId,
                        "seen by its purpur markers",
                        1,
                        4),
                end.getGameTime());
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result, 900);
        runner.start(new ExploreEndCityTask("end_city", "minecraft:gold_block", 1), "explore_end_city");
        h.succeedWhen(() -> {
            runner.tick();
            if (result.status == null || result.status == TaskStatus.RUNNING) return;
            h.assertTrue(result.status == TaskStatus.SUCCESS, "status " + result.status + " " + result.summary);
            h.assertValueEqual(c.inventory().countItem(Items.GOLD_BLOCK), 1, "brought back the real city loot");
            h.assertTrue(
                    c.level().dimension().identifier().toString().equals("minecraft:the_end"), "remained in the End");
            h.assertTrue(c.isAlive(), "returned alive to the outer-island landing");
        });
    }

    @GameTest(maxTicks = 900)
    public void gatewayReachesAVerifiedOuterIslandCityAndReturns(GameTestHelper h) {
        ServerLevel end = h.getLevel().getServer().getLevel(net.minecraft.world.level.Level.END);
        h.assertTrue(end != null, "the test server has an End level");
        int sourceX = -600;
        int sourceZ = 600;
        int outerX = -700;
        int outerZ = 600;
        int y = 65;
        int outerY = 70;
        for (int[] chunk : new int[][] {
            {Math.floorDiv(sourceX, 16), Math.floorDiv(sourceZ, 16)},
            {Math.floorDiv(outerX, 16), Math.floorDiv(outerZ, 16)}
        }) {
            end.setChunkForced(chunk[0], chunk[1], true);
            end.getChunk(chunk[0], chunk[1]);
        }
        for (int dx = -4; dx <= 4; dx++) {
            for (int dz = -4; dz <= 4; dz++) {
                end.setBlock(new BlockPos(sourceX + dx, y - 1, sourceZ + dz), Blocks.END_STONE.defaultBlockState(), 3);
                for (int dy = 0; dy <= 4; dy++) {
                    end.setBlock(new BlockPos(sourceX + dx, y + dy, sourceZ + dz), Blocks.AIR.defaultBlockState(), 3);
                }
                end.setBlock(
                        new BlockPos(outerX + dx, outerY - 1, outerZ + dz), Blocks.END_STONE.defaultBlockState(), 3);
                for (int dy = 0; dy <= 4; dy++) {
                    end.setBlock(
                            new BlockPos(outerX + dx, outerY + dy, outerZ + dz), Blocks.AIR.defaultBlockState(), 3);
                }
            }
        }
        BlockPos gatewayPos = new BlockPos(sourceX + 4, y, sourceZ);
        end.setBlock(gatewayPos, Blocks.END_GATEWAY.defaultBlockState(), 3);
        BlockPos landing = new BlockPos(outerX, outerY, outerZ);
        if (end.getBlockEntity(gatewayPos)
                instanceof net.minecraft.world.level.block.entity.TheEndGatewayBlockEntity gateway) {
            gateway.setExitPosition(landing, true);
        } else {
            throw new AssertionError("the_end gateway fixture has no block entity");
        }
        end.setBlock(new BlockPos(outerX + 3, outerY, outerZ), Blocks.PURPUR_BLOCK.defaultBlockState(), 3);
        end.setBlock(new BlockPos(outerX + 3, outerY, outerZ + 1), Blocks.PURPUR_PILLAR.defaultBlockState(), 3);
        BlockPos cityChest = new BlockPos(outerX + 2, outerY, outerZ);
        end.setBlock(cityChest, Blocks.CHEST.defaultBlockState(), 3);
        if (end.getBlockEntity(cityChest) instanceof net.minecraft.world.Container chest) {
            chest.setItem(0, new ItemStack(Items.GOLD_BLOCK, 1));
            chest.setChanged();
        }
        var ownerPlayer = GameTestSupport.onlinePlayer(h, "end-gateway", 1, 3, 1, true);
        UUID ownerId = ownerPlayer.id();
        CompanionEntity c =
                FriendaiEntities.COMPANION.create(end, net.minecraft.world.entity.EntitySpawnReason.COMMAND);
        c.setOwner(ownerId);
        c.snapTo(sourceX + 0.5, y, sourceZ + 0.5, 0, 0);
        end.addFreshEntity(c);
        CompanionManager.get(h.getLevel().getServer()).register(c);
        c.executionCoordinator().setPaused(true);
        if (end.getBlockEntity(cityChest) instanceof net.minecraft.world.Container chest) {
            dev.friendai.task.interact.ContainerAccess.recordContents(
                    new dev.friendai.task.TaskContext(c, end), cityChest, chest);
        }
        var book = GameTestSupport.runtime(h).places().book(ownerId);
        book.remember(
                new PlaceValues(
                        "structure end_city",
                        PlaceKind.LANDMARK,
                        "",
                        "minecraft:the_end",
                        new Pos(outerX + 2, outerY, outerZ),
                        8,
                        java.util.Set.of(),
                        PlaceSource.STRUCTURE,
                        ownerId,
                        "outer island city seen through the gateway",
                        1,
                        4),
                end.getGameTime());
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result, 900);
        runner.start(new ExploreEndCityTask("end_city", "minecraft:gold_block", 1), "explore_end_city");
        h.succeedWhen(() -> {
            runner.tick();
            if (result.status == null || result.status == TaskStatus.RUNNING) return;
            h.assertTrue(result.status == TaskStatus.SUCCESS, "status " + result.status + " " + result.summary);
            h.assertValueEqual(c.inventory().countItem(Items.GOLD_BLOCK), 1, "brought back the outer-island loot");
            h.assertTrue(
                    c.position().distanceTo(Vec3.atBottomCenterOf(landing)) <= 4.0,
                    "returned to the gateway landing at " + c.blockPosition());
            h.assertTrue(c.isAlive(), "survived the gateway crossing");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_32, maxTicks = 6000)
    public void divesAtAMonumentAndBringsBackItsLoot(GameTestHelper h) {
        GameTestSupport.platform(h, 32);
        buildMonumentPool(h);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 14, 2, 2);
        UUID ownerId = owner(h, c);
        c.inventory().addItem(PotionContents.createItemStack(Items.POTION, Potions.WATER_BREATHING));
        rememberMonument(h, c, ownerId, 14, 2, 4);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result, 1800);
        runner.start(new ExploreOceanMonumentTask("minecraft:gold_block", 1), "explore_ocean_monument");
        h.succeedWhen(() -> {
            runner.tick();
            if (result.status == null || result.status == TaskStatus.RUNNING) return;
            h.assertTrue(result.status == TaskStatus.SUCCESS, "status " + result.status + " " + result.summary);
            h.assertValueEqual(c.inventory().countItem(Items.GOLD_BLOCK), 1, "brought back the monument loot");
            h.assertTrue(
                    c.position().distanceTo(Vec3.atCenterOf(h.absolutePos(new BlockPos(14, 2, 2)))) <= 4.0,
                    "returned to the safe exit at " + c.blockPosition());
            h.assertTrue(c.isAlive(), "the companion survived the dive");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_32, maxTicks = 6000)
    public void monumentDiveRetreatsWhenBreathingSupplyIsMissing(GameTestHelper h) {
        GameTestSupport.platform(h, 32);
        buildMonumentPool(h);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 14, 2, 2);
        UUID ownerId = owner(h, c);
        rememberMonument(h, c, ownerId, 14, 2, 4);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result, 1800);
        runner.start(new ExploreOceanMonumentTask("minecraft:gold_block", 1), "explore_ocean_monument");
        h.succeedWhen(() -> {
            runner.tick();
            if (result.status == null || result.status == TaskStatus.RUNNING) return;
            h.assertTrue(result.status == TaskStatus.FAILED, "status " + result.status + " " + result.summary);
            h.assertTrue(result.summary.contains("retreated from the ocean monument"), "summary was " + result.summary);
            h.assertValueEqual(c.inventory().countItem(Items.GOLD_BLOCK), 0, "no loot was taken");
            h.assertTrue(
                    c.position().distanceTo(Vec3.atCenterOf(h.absolutePos(new BlockPos(14, 2, 2)))) <= 4.0,
                    "stayed at the safe exit at " + c.blockPosition());
        });
    }

    private static void buildMonumentPool(GameTestHelper h) {
        for (int x = 11; x <= 17; x++) {
            for (int z = 11; z <= 17; z++) {
                for (int y = 2; y <= 4; y++) {
                    h.setBlock(new BlockPos(x, y, z), Blocks.WATER);
                }
            }
        }
        for (int x = 10; x <= 18; x++) {
            for (int z = 10; z <= 18; z++) {
                boolean edge = x == 10 || x == 18 || z == 10 || z == 18;
                if (!edge) continue;
                for (int y = 2; y <= 5; y++) {
                    boolean opening = z == 10 && x >= 13 && x <= 15 && y <= 3;
                    if (!opening) h.setBlock(new BlockPos(x, y, z), Blocks.STONE);
                }
            }
        }
        h.setBlock(new BlockPos(12, 2, 13), Blocks.PRISMARINE);
        h.setBlock(new BlockPos(16, 2, 15), Blocks.PRISMARINE_BRICKS);
        h.setBlock(new BlockPos(14, 3, 16), Blocks.SEA_LANTERN);
        h.setBlock(new BlockPos(14, 2, 14), Blocks.CHEST);
        net.minecraft.world.Container chest = h.getLevel().getBlockEntity(h.absolutePos(new BlockPos(14, 2, 14)))
                        instanceof net.minecraft.world.Container container
                ? container
                : null;
        if (chest != null) {
            chest.setItem(0, new ItemStack(Items.GOLD_BLOCK, 1));
            chest.setChanged();
        }
    }

    private static void rememberMonument(GameTestHelper h, CompanionEntity c, UUID ownerId, int x, int y, int z) {
        BlockPos anchor = h.absolutePos(new BlockPos(x, y, z));
        GameTestSupport.runtime(h)
                .places()
                .book(ownerId)
                .remember(
                        new PlaceValues(
                                "structure ocean_monument",
                                PlaceKind.LANDMARK,
                                "",
                                "minecraft:overworld",
                                new Pos(anchor.getX(), anchor.getY(), anchor.getZ()),
                                16,
                                java.util.Set.of(),
                                PlaceSource.STRUCTURE,
                                ownerId,
                                "seen by its marker blocks",
                                1,
                                4),
                        h.getLevel().getGameTime());
    }

    /**
     * Builds a portal, crosses, walks out of the local portal search radius, reloads the owner's place book and
     * returns through the same paired portal without obsidian or the owner moving.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 6000)
    public void portal_trip_returns_through_the_paired_portal(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var state = GameTestSupport.runtime(h);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        UUID ownerId = owner(h, c);
        c.executionCoordinator().setPaused(true);
        clearStrayPortals(h, c);
        c.inventory().addItem(new ItemStack(Items.OBSIDIAN, 10));
        c.inventory().addItem(new ItemStack(Items.COBBLESTONE, 16));
        c.inventory().addItem(new ItemStack(Items.FLINT_AND_STEEL, 1));
        Result outbound = new Result();
        ExecutionCoordinator outboundRunner = runner(c, outbound, 1800);
        outboundRunner.start(new TravelThroughPortalTask("the_nether"), "travel_through_portal");
        Result homeward = new Result();
        ExecutionCoordinator[] returnRunner = {null};
        int[] ticks = {0};
        h.succeedWhen(() -> {
            if (returnRunner[0] == null) {
                outboundRunner.tick();
                if (outbound.status == TaskStatus.FAILED) h.fail("outbound trip failed: " + outbound.summary);
                if (outbound.status != TaskStatus.SUCCESS) return;
                CompanionEntity arrived = CompanionManager.get(h.getLevel().getServer())
                        .find(ownerId)
                        .orElse(null);
                h.assertTrue(arrived != null, "the arriving body should be indexed for its owner");
                h.assertTrue(
                        arrived.level().dimension().identifier().toString().equals("minecraft:the_nether"),
                        "still in " + arrived.level().dimension().identifier());
                h.assertValueEqual(
                        arrived.inventory().countItem(Items.OBSIDIAN), 0, "the built portal spent all obsidian");
                PlaceRegistry book = state.places().book(ownerId);
                Place arrival =
                        book.find("return portal", "minecraft:the_nether").orElse(null);
                h.assertTrue(
                        arrival != null && arrival.kind() == PlaceKind.PORTAL,
                        "the arrival portal is recorded in the nether, got " + arrival);
                ServerLevel nether = h.getLevel().getServer().getLevel(net.minecraft.world.level.Level.NETHER);
                BlockPos portal = TravelThroughPortalTask.nearestPortal(nether, arrived.blockPosition());
                h.assertTrue(portal != null, "the paired portal should stand near the arrival");
                // A corridor beside the frame, never through it, from the far end to a cell next to the portal.
                BlockPos far =
                        new BlockPos(portal.getX() + 24, arrived.blockPosition().getY(), portal.getZ() + 1);
                keepNetherPathLoaded(nether, portal, far);
                for (int x = portal.getX(); x <= far.getX(); x++) {
                    nether.setBlock(new BlockPos(x, far.getY() - 1, far.getZ()), Blocks.STONE.defaultBlockState(), 3);
                    nether.setBlock(new BlockPos(x, far.getY(), far.getZ()), Blocks.AIR.defaultBlockState(), 3);
                    nether.setBlock(new BlockPos(x, far.getY() + 1, far.getZ()), Blocks.AIR.defaultBlockState(), 3);
                }
                h.assertTrue(
                        TravelThroughPortalTask.nearestPortal(nether, far) == null,
                        "the far end must lie beyond the local portal search radius");
                arrived.teleportTo(far.getX() + 0.5, far.getY(), far.getZ() + 0.5);
                // Replace the live book with what a save and reload leaves: only the persisted records remain.
                PlaceRegistry reloaded = PlaceFile.decode(PlaceFile.encode(book), PlaceLimits.DEFAULTS);
                for (Place old : List.copyOf(book.all())) book.remove(old.id());
                for (Place kept : reloaded.all()) {
                    book.remember(
                            new PlaceValues(
                                    kept.name(),
                                    kept.kind(),
                                    kept.label(),
                                    kept.dimension(),
                                    kept.anchor(),
                                    kept.radius(),
                                    kept.aliases(),
                                    kept.source(),
                                    kept.author(),
                                    kept.note(),
                                    kept.below(),
                                    kept.above()),
                            kept.updatedTick());
                }
                h.assertTrue(
                        book.find("return portal", "minecraft:the_nether").isPresent(),
                        "the arrival anchor survives the reload");
                returnRunner[0] = runner(arrived, homeward, 1800);
                returnRunner[0].start(new TravelThroughPortalTask("minecraft:overworld"), "travel_through_portal");
                return;
            }
            returnRunner[0].tick();
            if (++ticks[0] > 5000 && homeward.status == null) {
                h.fail("return trip did not settle: " + homeward.summary);
            }
            if (homeward.status == TaskStatus.FAILED) h.fail("return trip failed: " + homeward.summary);
            if (homeward.status != TaskStatus.SUCCESS) return;
            CompanionEntity home =
                    CompanionManager.get(h.getLevel().getServer()).find(ownerId).orElse(null);
            h.assertTrue(home != null, "the returning body should be indexed for its owner");
            h.assertTrue(
                    home.level().dimension().identifier().toString().equals("minecraft:overworld"),
                    "returned to " + home.level().dimension().identifier());
            h.assertValueEqual(
                    home.inventory().countItem(Items.OBSIDIAN), 0, "the return used the paired portal, not obsidian");
            PlaceRegistry book = state.places().book(ownerId);
            h.assertTrue(
                    book.find("return portal", "minecraft:overworld").isPresent(),
                    "the outbound anchor stays in the overworld");
            h.assertTrue(
                    book.find("return portal", "minecraft:the_nether").isPresent(),
                    "the arrival anchor stays in the nether");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 6000)
    public void anOwnerQuartzOrderTravelsGathersAndReturns(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        var online = GameTestSupport.onlinePlayer(h, "quartz-owner", 1, 2, 1, true);
        var owner = online.player();
        c.setOwner(owner.getUUID());
        c.executionCoordinator().setPaused(true);
        clearStrayPortals(h, c);
        litPortalAt(h, 3, 2, 3);
        c.inventory().addItem(new ItemStack(Items.WOODEN_PICKAXE));
        ObtainTask task = new ObtainTask(
                "minecraft:quartz",
                1,
                false,
                true,
                12,
                6000,
                16,
                64,
                400,
                "local",
                new Caller(owner.getUUID(), owner.getName().getString(), AccessLevel.OWNER),
                null,
                new MinecraftObtainSubtaskFactory());
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result, 1200);
        runner.start(task, "obtain_item");
        boolean[] orePlaced = {false};
        h.succeedWhen(() -> {
            if (!orePlaced[0] && c.level().dimension().identifier().toString().equals("minecraft:the_nether")) {
                ServerLevel nether = (ServerLevel) c.level();
                BlockPos near = c.blockPosition().offset(2, 0, 0);
                nether.setChunkForced(near.getX() >> 4, near.getZ() >> 4, true);
                nether.setBlock(near, Blocks.NETHER_QUARTZ_ORE.defaultBlockState(), 3);
                orePlaced[0] = true;
            }
            runner.tick();
            if (result.status == TaskStatus.FAILED) h.fail("quartz order failed: " + result.summary);
            if (result.status != TaskStatus.SUCCESS) return;
            h.assertTrue(
                    c.level().dimension().identifier().toString().equals("minecraft:overworld"),
                    "the companion returned with the quartz, not in "
                            + c.level().dimension().identifier());
            h.assertTrue(c.inventory().countItem(Items.QUARTZ) >= 1, "quartz reached the bag");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void aQuartzOrderWithoutAPortalIsRefusedWhereItStands(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        var online = GameTestSupport.onlinePlayer(h, "quartz-no-portal", 1, 2, 1, true);
        var owner = online.player();
        c.setOwner(owner.getUUID());
        c.executionCoordinator().setPaused(true);
        clearStrayPortals(h, c);
        ObtainTask task = new ObtainTask(
                "minecraft:quartz",
                1,
                false,
                true,
                12,
                2400,
                16,
                64,
                200,
                "local",
                new Caller(owner.getUUID(), owner.getName().getString(), AccessLevel.OWNER),
                null,
                new MinecraftObtainSubtaskFactory());
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result, 600);
        runner.start(task, "obtain_item");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "missing portal refuses cleanly: " + result.summary);
            h.assertTrue(
                    result.summary.contains("obsidian") || result.summary.contains("flint_and_steel"),
                    "the refusal names the missing portal materials: " + result.summary);
            h.assertTrue(
                    c.level().dimension().identifier().toString().equals("minecraft:overworld"),
                    "a refused trip stays where it stands");
        });
    }

    /**
     * A remembered portal is only an approach hint: once the frame on the far side is gone, the return order refuses
     * plainly instead of treating the stale memory as a lit exit or spending obsidian it does not carry.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 6000)
    public void portal_return_refuses_when_the_paired_portal_is_gone(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        UUID ownerId = owner(h, c);
        c.executionCoordinator().setPaused(true);
        clearStrayPortals(h, c);
        c.inventory().addItem(new ItemStack(Items.OBSIDIAN, 10));
        c.inventory().addItem(new ItemStack(Items.COBBLESTONE, 16));
        c.inventory().addItem(new ItemStack(Items.FLINT_AND_STEEL, 1));
        Result outbound = new Result();
        ExecutionCoordinator outboundRunner = runner(c, outbound, 1800);
        outboundRunner.start(new TravelThroughPortalTask("the_nether"), "travel_through_portal");
        Result homeward = new Result();
        ExecutionCoordinator[] returnRunner = {null};
        h.succeedWhen(() -> {
            if (returnRunner[0] == null) {
                outboundRunner.tick();
                if (outbound.status == TaskStatus.FAILED) h.fail("outbound trip failed: " + outbound.summary);
                if (outbound.status != TaskStatus.SUCCESS) return;
                CompanionEntity arrived = CompanionManager.get(h.getLevel().getServer())
                        .find(ownerId)
                        .orElse(null);
                h.assertTrue(arrived != null, "the arriving body should be indexed for its owner");
                ServerLevel nether = h.getLevel().getServer().getLevel(net.minecraft.world.level.Level.NETHER);
                BlockPos portal = TravelThroughPortalTask.nearestPortal(nether, arrived.blockPosition());
                h.assertTrue(portal != null, "the paired portal should stand near the arrival");
                for (int dx = -2; dx <= 2; dx++) {
                    for (int dz = -2; dz <= 2; dz++) {
                        for (int dy = -1; dy <= 4; dy++) {
                            BlockPos at = portal.offset(dx, dy, dz);
                            if (nether.getBlockState(at).is(Blocks.NETHER_PORTAL)) {
                                nether.setBlock(at, Blocks.AIR.defaultBlockState(), 3);
                            }
                        }
                    }
                }
                h.assertValueEqual(
                        arrived.inventory().countItem(Items.OBSIDIAN), 0, "the outbound trip spent all obsidian");
                returnRunner[0] = runner(arrived, homeward, 1800);
                returnRunner[0].start(new TravelThroughPortalTask("minecraft:overworld"), "travel_through_portal");
                return;
            }
            returnRunner[0].tick();
            if (homeward.status == null || homeward.status == TaskStatus.RUNNING) return;
            h.assertTrue(homeward.status == TaskStatus.FAILED, "status " + homeward.status + " " + homeward.summary);
            h.assertTrue(
                    homeward.summary.contains("minecraft:obsidian"),
                    "a lost portal must refuse for missing materials: " + homeward.summary);
            CompanionEntity still =
                    CompanionManager.get(h.getLevel().getServer()).find(ownerId).orElse(null);
            h.assertTrue(still != null, "the body should still be indexed");
            h.assertTrue(
                    still.level().dimension().identifier().toString().equals("minecraft:the_nether"),
                    "a refused return stays in the nether, not "
                            + still.level().dimension().identifier());
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 6000)
    public void portal_return_refuses_an_obstructed_exit(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        UUID ownerId = owner(h, c);
        c.executionCoordinator().setPaused(true);
        clearStrayPortals(h, c);
        c.inventory().addItem(new ItemStack(Items.OBSIDIAN, 10));
        c.inventory().addItem(new ItemStack(Items.COBBLESTONE, 16));
        c.inventory().addItem(new ItemStack(Items.FLINT_AND_STEEL, 1));
        Result outbound = new Result();
        ExecutionCoordinator outboundRunner = runner(c, outbound, 1800);
        outboundRunner.start(new TravelThroughPortalTask("the_nether"), "travel_through_portal");
        Result homeward = new Result();
        ExecutionCoordinator[] returnRunner = {null};
        h.succeedWhen(() -> {
            if (returnRunner[0] == null) {
                outboundRunner.tick();
                if (outbound.status == TaskStatus.FAILED) h.fail("outbound trip failed: " + outbound.summary);
                if (outbound.status != TaskStatus.SUCCESS) return;
                CompanionEntity arrived = CompanionManager.get(h.getLevel().getServer())
                        .find(ownerId)
                        .orElse(null);
                h.assertTrue(arrived != null, "the arriving body should be indexed for its owner");
                BlockPos homeSite = h.absolutePos(new BlockPos(10, 2, 10));
                BlockPos overPortal = TravelThroughPortalTask.nearestPortal(h.getLevel(), homeSite);
                h.assertTrue(overPortal != null, "the overworld portal should have been built");
                for (int dx = -3; dx <= 3; dx++) {
                    for (int dz = -3; dz <= 3; dz++) {
                        for (int dy = -1; dy <= 4; dy++) {
                            BlockPos at = overPortal.offset(dx, dy, dz);
                            var state = h.getLevel().getBlockState(at);
                            if (!state.is(Blocks.NETHER_PORTAL)) continue;
                            var normal = state.getValue(net.minecraft.world.level.block.NetherPortalBlock.AXIS)
                                            == net.minecraft.core.Direction.Axis.X
                                    ? net.minecraft.core.Direction.NORTH
                                    : net.minecraft.core.Direction.EAST;
                            h.getLevel().setBlock(at.relative(normal), Blocks.OBSIDIAN.defaultBlockState(), 3);
                            h.getLevel().setBlock(at.relative(normal).above(), Blocks.OBSIDIAN.defaultBlockState(), 3);
                            h.getLevel()
                                    .setBlock(
                                            at.relative(normal.getOpposite()), Blocks.OBSIDIAN.defaultBlockState(), 3);
                            h.getLevel()
                                    .setBlock(
                                            at.relative(normal.getOpposite()).above(),
                                            Blocks.OBSIDIAN.defaultBlockState(),
                                            3);
                        }
                    }
                }
                returnRunner[0] = runner(arrived, homeward, 1800);
                returnRunner[0].start(new TravelThroughPortalTask("minecraft:overworld"), "travel_through_portal");
                return;
            }
            returnRunner[0].tick();
            if (homeward.status == null || homeward.status == TaskStatus.RUNNING) return;
            h.assertTrue(homeward.status == TaskStatus.FAILED, "status " + homeward.status + " " + homeward.summary);
            h.assertTrue(
                    homeward.summary.contains("minecraft:overworld is not safe"),
                    "an encased exit must be refused: " + homeward.summary);
            CompanionEntity still =
                    CompanionManager.get(h.getLevel().getServer()).find(ownerId).orElse(null);
            h.assertTrue(still != null, "the body should still be indexed");
            h.assertTrue(
                    still.level().dimension().identifier().toString().equals("minecraft:the_nether"),
                    "a refused crossing stays in the nether, not "
                            + still.level().dimension().identifier());
            h.assertValueEqual(still.inventory().countItem(Items.OBSIDIAN), 0, "the obstructed exit spent no obsidian");
        });
    }

    /**
     * Both legs use the game's real End portal blocks: an active End portal in the overworld puts the companion on
     * the vanilla End spawn platform, and the exit portal in the End returns it to the overworld spawn the game chose.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 6000)
    public void end_portal_trip_enters_and_returns_through_vanilla_portals(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var state = GameTestSupport.runtime(h);
        for (int x = 7; x <= 9; x++) {
            for (int z = 7; z <= 9; z++) {
                h.setBlock(new BlockPos(x, 1, z), Blocks.END_PORTAL);
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 8, 2, 5);
        UUID ownerId = owner(h, c);
        c.executionCoordinator().setPaused(true);
        Result outbound = new Result();
        ExecutionCoordinator outboundRunner = runner(c, outbound, 1800);
        outboundRunner.start(new TravelThroughPortalTask("the_end"), "travel_through_portal");
        Result homeward = new Result();
        ExecutionCoordinator[] returnRunner = {null};
        h.succeedWhen(() -> {
            if (returnRunner[0] == null) {
                outboundRunner.tick();
                if (outbound.status == TaskStatus.FAILED) h.fail("End entry failed: " + outbound.summary);
                if (outbound.status != TaskStatus.SUCCESS) return;
                h.assertTrue(
                        outbound.summary.startsWith("arrived in minecraft:the_end at "),
                        "the result reports the dimension and place: " + outbound.summary);
                CompanionEntity arrived = CompanionManager.get(h.getLevel().getServer())
                        .find(ownerId)
                        .orElse(null);
                h.assertTrue(arrived != null, "the arriving body should be indexed for its owner");
                h.assertTrue(
                        arrived.level().dimension().identifier().toString().equals("minecraft:the_end"),
                        "entered " + arrived.level().dimension().identifier());
                BlockPos landed = arrived.blockPosition();
                h.assertTrue(
                        landed.getX() >= 98 && landed.getX() <= 102 && landed.getZ() >= -2 && landed.getZ() <= 2,
                        "the companion should land on the vanilla spawn platform at " + landed);
                ServerLevel end = h.getLevel().getServer().getLevel(net.minecraft.world.level.Level.END);
                h.assertTrue(
                        end.getBlockState(new BlockPos(100, 48, 0)).is(Blocks.OBSIDIAN),
                        "the vanilla End spawn platform should exist under the arrival point");
                keepNetherPathLoaded(end, new BlockPos(98, 49, -2), new BlockPos(103, 49, 2));
                for (int x = 101; x <= 103; x++) {
                    for (int z = -1; z <= 1; z++) {
                        end.setBlock(new BlockPos(x, 48, z), Blocks.OBSIDIAN.defaultBlockState(), 3);
                        end.setBlock(new BlockPos(x, 49, z), Blocks.END_PORTAL.defaultBlockState(), 3);
                        end.setBlock(new BlockPos(x, 50, z), Blocks.AIR.defaultBlockState(), 3);
                        end.setBlock(new BlockPos(x, 51, z), Blocks.AIR.defaultBlockState(), 3);
                    }
                }
                returnRunner[0] = runner(arrived, homeward, 1800);
                returnRunner[0].start(new TravelThroughPortalTask("minecraft:overworld"), "travel_through_portal");
                return;
            }
            returnRunner[0].tick();
            if (homeward.status == TaskStatus.FAILED) h.fail("End exit failed: " + homeward.summary);
            if (homeward.status != TaskStatus.SUCCESS) return;
            h.assertTrue(
                    homeward.summary.startsWith("arrived in minecraft:overworld at "),
                    "the return reports the dimension and place: " + homeward.summary);
            CompanionEntity home =
                    CompanionManager.get(h.getLevel().getServer()).find(ownerId).orElse(null);
            h.assertTrue(home != null, "the returning body should be indexed for its owner");
            h.assertTrue(
                    home.level().dimension().identifier().toString().equals("minecraft:overworld"),
                    "returned to " + home.level().dimension().identifier());
            PlaceRegistry book = state.places().book(ownerId);
            h.assertTrue(
                    book.find(TravelThroughPortalTask.END_RETURN_PLACE, "minecraft:overworld")
                            .isPresent(),
                    "the overworld End portal is remembered as its own entrance");
            h.assertTrue(
                    book.find(TravelThroughPortalTask.END_RETURN_PLACE, "minecraft:the_end")
                            .isPresent(),
                    "the End exit portal is recorded before returning");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 6000)
    public void end_return_refuses_when_no_exit_portal_exists(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        for (int x = 7; x <= 9; x++) {
            for (int z = 7; z <= 9; z++) {
                h.setBlock(new BlockPos(x, 1, z), Blocks.END_PORTAL);
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 8, 2, 5);
        UUID ownerId = owner(h, c);
        c.executionCoordinator().setPaused(true);
        Result outbound = new Result();
        ExecutionCoordinator outboundRunner = runner(c, outbound, 1800);
        outboundRunner.start(new TravelThroughPortalTask("the_end"), "travel_through_portal");
        Result homeward = new Result();
        ExecutionCoordinator[] returnRunner = {null};
        h.succeedWhen(() -> {
            if (returnRunner[0] == null) {
                outboundRunner.tick();
                if (outbound.status == TaskStatus.FAILED) h.fail("End entry failed: " + outbound.summary);
                if (outbound.status != TaskStatus.SUCCESS) return;
                CompanionEntity arrived = CompanionManager.get(h.getLevel().getServer())
                        .find(ownerId)
                        .orElse(null);
                h.assertTrue(arrived != null, "the arriving body should be indexed for its owner");
                returnRunner[0] = runner(arrived, homeward, 1800);
                returnRunner[0].start(new TravelThroughPortalTask("minecraft:overworld"), "travel_through_portal");
                return;
            }
            returnRunner[0].tick();
            if (homeward.status == null || homeward.status == TaskStatus.RUNNING) return;
            h.assertTrue(homeward.status == TaskStatus.FAILED, "status " + homeward.status + " " + homeward.summary);
            h.assertTrue(
                    homeward.summary.contains("no active End portal"),
                    "a missing exit must be a typed refusal: " + homeward.summary);
            CompanionEntity still =
                    CompanionManager.get(h.getLevel().getServer()).find(ownerId).orElse(null);
            h.assertTrue(still != null, "the body should still be indexed");
            h.assertTrue(
                    still.level().dimension().identifier().toString().equals("minecraft:the_end"),
                    "a refused exit stays in the End, not "
                            + still.level().dimension().identifier());
            h.assertValueEqual(
                    still.inventory().countItem(Items.OBSIDIAN), 0, "no obsidian was spent on an End refusal");
        });
    }

    private static void keepNetherPathLoaded(ServerLevel level, BlockPos from, BlockPos to) {
        int minChunkX = Math.floorDiv(Math.min(from.getX(), to.getX()), 16);
        int maxChunkX = Math.floorDiv(Math.max(from.getX(), to.getX()), 16);
        int minChunkZ = Math.floorDiv(Math.min(from.getZ(), to.getZ()), 16);
        int maxChunkZ = Math.floorDiv(Math.max(from.getZ(), to.getZ()), 16);
        for (int chunkX = minChunkX; chunkX <= maxChunkX; chunkX++) {
            for (int chunkZ = minChunkZ; chunkZ <= maxChunkZ; chunkZ++) {
                level.setChunkForced(chunkX, chunkZ, true);
                level.getChunk(chunkX, chunkZ);
            }
        }
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 600)
    public void a_portal_build_without_materials_is_a_typed_refusal(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        owner(h, c);
        c.executionCoordinator().setPaused(true);
        clearStrayPortals(h, c);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new TravelThroughPortalTask("the_nether"), "travel_through_portal");
        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(result.status == TaskStatus.FAILED, "status " + result.status);
            h.assertTrue(result.summary.contains("minecraft:obsidian"), "summary was " + result.summary);
            h.assertTrue(
                    c.level().dimension().identifier().toString().equals("minecraft:overworld"),
                    "a refused trip must not move the companion to "
                            + c.level().dimension().identifier());
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 1200)
    public void a_cancelled_portal_trip_stops_without_a_turn(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 10, 2, 10);
        owner(h, c);
        c.executionCoordinator().setPaused(true);
        clearStrayPortals(h, c);
        litPortalAt(h, 3, 2, 3);
        Result result = new Result();
        ExecutionCoordinator runner = runner(c, result);
        runner.start(new TravelThroughPortalTask("the_nether"), "travel_through_portal");
        for (int tick = 0; tick < 5; tick++) {
            runner.tick();
        }
        runner.stop("cancelled by the test");
        h.assertValueEqual(result.cancelled, 1, "the running trip should be cancelled, not finished");
        h.assertTrue(result.status == null, "a cancelled task reports no finished status, got " + result.status);
        h.assertTrue(
                c.level().dimension().identifier().toString().equals("minecraft:overworld"),
                "the companion must stay in the overworld, now in "
                        + c.level().dimension().identifier());
        h.assertTrue(c.getNavigation().isDone(), "navigation should be stopped by the cancel");
        h.succeed();
    }
}
