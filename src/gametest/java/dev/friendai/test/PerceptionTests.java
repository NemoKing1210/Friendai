package dev.friendai.test;

import dev.friendai.agent.perception.DayTime;
import dev.friendai.agent.perception.PerceptionSnapshot;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.features.acquisition.minecraft.search.SearchTargets;
import dev.friendai.features.acquisition.minecraft.task.ObtainTask;
import dev.friendai.features.knowledge.ResourceObservation;
import dev.friendai.features.knowledge.search.TargetKind;
import dev.friendai.perception.resource.ResourceObserver;
import dev.friendai.server.agent.perception.PerceptionBuilder;
import dev.friendai.server.agent.perception.PerceptionContext;
import dev.friendai.server.execution.tools.MinecraftObtainSubtaskFactory;
import dev.friendai.task.TaskContext;
import java.util.List;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

public class PerceptionTests {
    @GameTest(structure = GameTestArenas.ARENA_64)
    public void distantEntitySightingsRespectHeadDirectionAndExpire(GameTestHelper h) {
        GameTestSupport.platform(h, 60);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 8, 2, 8);
        companion.setOwner(GameTestSupport.mockPlayerAt(h, 6, 2, 6).getUUID());
        companion.setYHeadRot(-45.0F);
        companion.setXRot(0.0F);
        var visible = h.spawn(EntityTypes.COW, 36, 2, 36);
        var behind = h.spawn(EntityTypes.SHEEP, 3, 2, 3);
        var hidden = h.spawn(EntityTypes.PIG, 13, 2, 48);
        visible.setNoAi(true);
        behind.setNoAi(true);
        hidden.setNoAi(true);
        for (int x = 8; x <= 14; x++) {
            for (int y = 2; y <= 5; y++) h.setBlock(x, y, 28, Blocks.BRICKS);
        }
        var context = new TaskContext(companion, h.getLevel());
        var observer = context.observations().observer(companion);
        long now = h.getLevel().getServer().overworld().getGameTime();
        observer.scheduleSweep(now);
        observer.tick(32, 4096, Long.MAX_VALUE);
        var sightings = observer.recentEntitySightings(now);
        h.assertTrue(
                sightings.stream().anyMatch(s -> s.entity().equals(visible.getUUID())),
                "the distant mob in the head direction should be seen: " + sightings);
        h.assertTrue(
                sightings.stream().noneMatch(s -> s.entity().equals(behind.getUUID())),
                "the cone must skip the mob behind: " + sightings);
        h.assertTrue(
                sightings.stream().noneMatch(s -> s.entity().equals(hidden.getUUID())),
                "the opaque wall must hide the pig: " + sightings);
        var cowTarget = new TargetKind.Entity("minecraft:cow", 32);
        h.assertTrue(SearchTargets.found(context, cowTarget, 64), "the entity search should use the distant sighting");
        visible.discard();
        h.assertTrue(!SearchTargets.found(context, cowTarget, 64), "a departed mob is no longer at its sighting");
        companion.setYHeadRot(135.0F);
        h.assertTrue(
                observer.recentEntitySightings(now + 1).stream()
                        .anyMatch(s -> s.entity().equals(visible.getUUID())),
                "turning preserves the recent sighting");
        h.assertTrue(
                observer.recentEntitySightings(now + 201).stream()
                        .noneMatch(s -> s.entity().equals(visible.getUUID())),
                "old sightings expire");
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_64, maxTicks = 1200)
    public void obtainsWoodFromADistantTreeSeenInTheCone(GameTestHelper h) {
        GameTestSupport.platform(h, 48);
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 5, 2, 5);
        companion.setOwner(GameTestSupport.mockPlayerAt(h, 4, 2, 4).getUUID());
        companion.inventory().addItem(new ItemStack(Items.IRON_AXE));
        companion.setYHeadRot(-45.0F);
        companion.setXRot(0.0F);
        for (int y = 2; y <= 4; y++) h.setBlock(34, y, 34, Blocks.BIRCH_LOG);
        h.setBlock(
                34,
                5,
                34,
                Blocks.BIRCH_LEAVES
                        .defaultBlockState()
                        .setValue(net.minecraft.world.level.block.LeavesBlock.PERSISTENT, true));
        h.setBlock(5, 3, 2, Blocks.OBSIDIAN);
        var context = new TaskContext(companion, h.getLevel());
        long now = h.getLevel().getServer().overworld().getGameTime();
        var screened = new ResourceObserver(companion, () -> 64);
        for (int y = 2; y <= 5; y++) h.setBlock(18, y, 18, Blocks.BRICKS);
        screened.scheduleSweep(now);
        h.assertTrue(
                !seesBlock(screened.tick(32, 4096, Long.MAX_VALUE), "minecraft:birch_log"),
                "an opaque wall must hide the trunk");
        for (int y = 2; y <= 5; y++) h.setBlock(18, y, 18, Blocks.AIR);
        var observer = new ResourceObserver(companion, () -> 64);
        observer.scheduleSweep(now);
        var sight = observer.tick(32, 4096, Long.MAX_VALUE);
        h.assertTrue(seesBlock(sight, "minecraft:birch_log"), "the head-directed rays should see the distant trunk");
        h.assertTrue(seesBlock(sight, "minecraft:obsidian"), "the original sweep should still see behind the head");
        for (ResourceObservation observation : sight.observations()) {
            context.resources().observe(companion, observation);
        }
        h.assertTrue(
                context.ownerKnowledge().snapshot().records().stream()
                        .anyMatch(record -> record.blockId().equals("minecraft:birch_log")),
                "the visible trunk should be retained in the resource book");
        // Use the body's runner so its automatic activity cannot compete with the wood order for movement.
        var runner = companion.executionCoordinator();
        var task = new ObtainTask(
                "minecraft:birch_log",
                1,
                false,
                false,
                4,
                1_000,
                32,
                32,
                400,
                "local",
                null,
                null,
                new MinecraftObtainSubtaskFactory());
        runner.start(task, "obtain_item");
        TaskTrace.of(h, runner, companion).succeedWhen(() -> {
            h.assertTrue(
                    companion.inventory().countItem(Items.BIRCH_LOG) >= 1,
                    "the companion should collect wood: " + task.resultSummary());
            h.assertTrue(
                    !h.getBlockState(new BlockPos(34, 3, 34)).is(Blocks.BIRCH_LOG), "the distant tree should be cut");
            h.assertTrue(
                    companion.blockPosition().distSqr(h.absolutePos(new BlockPos(34, 2, 34))) < 64,
                    "the companion should walk to the tree");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void storageEvidenceObservesCurrentStockAndHidesInaccessibleCounts(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        var owner = GameTestSupport.mockPlayerAt(h, 1, 2, 1);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(owner.getUUID());
        h.setBlock(new BlockPos(5, 2, 5), Blocks.CHEST);
        BlockPos chestPos = h.absolutePos(new BlockPos(5, 2, 5));
        var chest = (net.minecraft.world.Container) h.getLevel().getBlockEntity(chestPos);
        chest.setItem(0, new ItemStack(Items.COAL, 3));
        chest.setChanged();
        dev.friendai.task.interact.ContainerAccess.recordContents(new TaskContext(c, h.getLevel()), chestPos, chest);

        String present = brief(c).toPromptText();
        h.assertTrue(present.contains("Storage evidence:"), present);
        h.assertTrue(
                present.contains("chest at " + chestPos.getX() + " " + chestPos.getY() + " " + chestPos.getZ()
                        + ": observed now: minecraft:coal×3"),
                present);

        chest.setItem(0, ItemStack.EMPTY);
        chest.setChanged();
        String empty = brief(c).toPromptText();
        h.assertTrue(empty.contains("observed now: empty"), empty);
        h.assertTrue(!empty.contains("minecraft:coal×3"), "a removed stock is not reported: " + empty);

        chest.setItem(0, new ItemStack(Items.COAL, 3));
        chest.setChanged();
        c.hands().overrideProtection(chestPos::equals);
        String inaccessible = brief(c).toPromptText();
        h.assertTrue(inaccessible.contains("unknown, cannot inspect now"), inaccessible);
        h.assertTrue(!inaccessible.contains("minecraft:coal×3"), "inaccessible stock stays unknown: " + inaccessible);
        h.succeed();
    }

    private static boolean seesBlock(ResourceObserver.ObservationBatch batch, String blockId) {
        return batch.observations().stream()
                .anyMatch(observation -> observation.blockId().equals(blockId));
    }

    private static PerceptionSnapshot brief(CompanionEntity companion) {
        var state = GameTestSupport.runtime(companion.level().getServer());
        return PerceptionBuilder.brief(
                companion,
                new PerceptionContext(
                        state.resourceCandidates(),
                        state.settings(),
                        state.freeTime(),
                        dev.friendai.server.agent.perception.TeammateSource.managers(),
                        dev.friendai.server.agent.perception.PlayerRelation.of(state.trustAccess())));
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void selfReportsWhatItStandsOn(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOnGround(true);
        PerceptionSnapshot p = brief(c);
        h.assertTrue(p.self() != null, "no self status");
        h.assertTrue(p.self().underfoot().startsWith("stone at "), p.toPromptText());
        h.assertTrue(p.self().onGround(), p.toPromptText());
        h.assertTrue(p.self().lightLevel() >= 0 && p.self().lightLevel() <= 15, p.toPromptText());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void selfAndLookAroundReportOwnFacing(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setYRot(-90.0F);
        h.assertTrue(brief(c).toPromptText().contains("Facing: east"), brief(c).toPromptText());
        var owner = GameTestSupport.mockPlayerAt(h, 4.5, 2, 2.5);
        c.setOwner(owner.getUUID());
        var tools = GameTestToolRegistry.create(c, () -> 32).bind(c);
        var caller = new dev.friendai.execution.tool.Caller(
                owner.getUUID(), "owner", dev.friendai.execution.tool.AccessLevel.OWNER);
        var result = tools.execute(
                new dev.friendai.agent.llm.model.ToolCall(
                        "1", "look_around", new com.google.gson.JsonObject(), "{}", null),
                caller);
        h.assertTrue(!result.error(), result.content());
        h.assertTrue(result.content().contains("Facing: east"), result.content());
        c.setYRot(180.0F);
        h.assertTrue(brief(c).toPromptText().contains("Facing: north"), brief(c).toPromptText());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void nearbyPlayersShowNamesAndRelationsInPerception(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        var state = GameTestSupport.runtime(h.getLevel().getServer());
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        var ownerOnline = GameTestSupport.onlinePlayer(h, "nearby-owner", 4, 2, 2, true);
        var trustedOnline = GameTestSupport.onlinePlayer(h, "nearby-trusted", 2, 2, 5, true);
        var guestOnline = GameTestSupport.onlinePlayer(h, "nearby-guest", 5, 2, 5, true);
        var strangerOnline = GameTestSupport.onlinePlayer(h, "nearby-stranger", 6, 2, 4, true);
        var distantOnline = GameTestSupport.onlinePlayer(h, "nearby-distant", 14, 2, 14, true);
        var owner = ownerOnline.player();
        c.setOwner(owner.getUUID());
        state.memory()
                .book(owner.getUUID())
                .setTrusted(trustedOnline.id(), trustedOnline.player().getName().getString(), true, h.getTick());
        state.memory()
                .book(owner.getUUID())
                .ensurePlayer(guestOnline.id(), guestOnline.player().getName().getString());

        var context = new PerceptionContext(
                state.resourceCandidates(),
                state.settings(),
                state.freeTime(),
                dev.friendai.server.agent.perception.TeammateSource.managers(),
                dev.friendai.server.agent.perception.PlayerRelation.of(state.trustAccess()));
        String text = PerceptionBuilder.brief(c, owner.getUUID(), context).toPromptText();
        String ownerName = owner.getName().getString();
        String trustedName = trustedOnline.player().getName().getString();
        String guestName = guestOnline.player().getName().getString();
        String strangerName = strangerOnline.player().getName().getString();
        String distantName = distantOnline.player().getName().getString();
        h.assertTrue(text.contains("Players nearby: "), text);
        h.assertTrue(text.contains(trustedName + " (trusted, "), text);
        h.assertTrue(text.contains(guestName + " (guest, "), text);
        h.assertTrue(text.contains(strangerName + " (stranger, "), text);
        h.assertTrue(!text.contains(ownerName + " ("), "speaker must not be listed twice: " + text);
        h.assertTrue(!text.contains(distantName), "a distant player must be absent: " + text);
        h.assertTrue(text.contains("Nearby entities: player×"), text);

        var list = h.getLevel().getServer().getPlayerList();
        list.remove(owner);
        list.remove(trustedOnline.player());
        list.remove(guestOnline.player());
        list.remove(strangerOnline.player());
        list.remove(distantOnline.player());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void aMenuRefreshDoesNotConsumeTheModelTurnDelta(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        var runtime = GameTestSupport.runtime(h);
        var context = new dev.friendai.server.agent.perception.PerceptionContext(
                runtime.resourceCandidates(),
                runtime.settings(),
                runtime.freeTime(),
                dev.friendai.server.agent.perception.PlayerRelation.of(runtime.trustAccess()));
        // Establish both baselines, then change the world.
        brief(c);
        dev.friendai.server.agent.perception.PerceptionBuilder.detailed(c, context);
        c.setHealth(12.0F);

        // The menu opening is not the world change: a refresh must not erase what the next model turn would report.
        // A different relationship context forces the menu path to rebuild instead of reading this tick's cache.
        var otherContext = new dev.friendai.server.agent.perception.PerceptionContext(
                context.resources(),
                context.settings(),
                context.freeTime(),
                dev.friendai.server.agent.perception.PlayerRelation.UNKNOWN);
        dev.friendai.server.agent.perception.PerceptionBuilder.detailed(c, otherContext);
        String model = brief(c).toPromptText();

        h.assertTrue(model.contains("Since last look: "), model);
        h.assertTrue(model.contains("health 20/20 -> 12/20"), model);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void aRareGoalItemStaysBesideTenBulkStacks(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        // Ten bulk stacks fill a plain top-ten inventory, plus one rare goal ingredient and one rare missing item.
        for (var bulk : java.util.List.of(
                Items.COBBLESTONE,
                Items.STONE,
                Items.DIRT,
                Items.SAND,
                Items.GRAVEL,
                Items.OAK_LOG,
                Items.OAK_PLANKS,
                Items.IRON_ORE,
                Items.COAL,
                Items.TORCH)) {
            c.inventory().addItem(new ItemStack(bulk, 64));
        }
        c.inventory().addItem(new ItemStack(Items.NETHERITE_INGOT, 1));
        var state = GameTestSupport.runtime(c.level().getServer());
        var context = new PerceptionContext(
                state.resourceCandidates(),
                state.settings(),
                state.freeTime(),
                dev.friendai.server.agent.perception.TeammateSource.managers(),
                dev.friendai.server.agent.perception.PlayerRelation.of(state.trustAccess()));

        String plain = PerceptionBuilder.brief(c, null, context).toPromptText();
        String goalAware = PerceptionBuilder.brief(
                        c,
                        null,
                        context,
                        java.util.Optional.empty(),
                        java.util.Set.of("minecraft:netherite_ingot", "minecraft:diamond"))
                .toPromptText();

        h.assertTrue(!plain.contains("netherite_ingot") || !plain.contains("diamond"), plain);
        h.assertTrue(goalAware.contains("netherite_ingot×1"), "the carried goal item stays visible: " + goalAware);
        h.assertTrue(
                goalAware.contains("diamond×0"),
                "a goal item the companion lacks is shown as zero, not omitted: " + goalAware);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void perceptionReportsChangesSinceLastLookOnce(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        String first = brief(c).toPromptText();
        h.assertTrue(!first.contains("Since last look:"), "first look must have no delta: " + first);
        c.setHealth(14.0F);
        c.hunger().load(16, 0.0F, 0.0F);
        String second = brief(c).toPromptText();
        h.assertTrue(second.contains("Since last look: "), second);
        h.assertTrue(second.contains("health 20/20 -> 14/20"), second);
        h.assertTrue(second.contains("food 20 -> 16"), second);
        String third = brief(c).toPromptText();
        h.assertTrue(!third.contains("Since last look:"), "unchanged look must have no delta: " + third);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void selfReportsDayPhaseAndNextTransition(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        PerceptionSnapshot p = brief(c);
        String expected = "Time: " + DayTime.describe(h.getLevel().getDefaultClockTime()) + ", weather:";
        h.assertTrue(p.toPromptText().contains(expected), p.toPromptText());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void selfReportsCanonicalBiomeWithTraits(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        PerceptionSnapshot p = brief(c);
        String id = h.getLevel()
                .getBiome(c.blockPosition())
                .unwrapKey()
                .map(key -> key.identifier().toString())
                .orElseThrow();
        h.assertTrue(p.toPromptText().contains("biome: " + id + " ("), p.toPromptText());
        h.assertTrue(
                p.toPromptText().matches("(?s).*biome: minecraft:[a-z0-9_/]+ \\([a-z]+, [a-z]+, [a-z]+\\).*"),
                p.toPromptText());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void lookAroundShowsHeldToolWear(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        var owner = GameTestSupport.mockPlayerAt(h, 4.5, 2, 2.5);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(owner.getUUID());
        c.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.IRON_PICKAXE));
        var tools = GameTestToolRegistry.create(c, () -> 32).bind(c);
        var caller = new dev.friendai.execution.tool.Caller(
                owner.getUUID(), "owner", dev.friendai.execution.tool.AccessLevel.OWNER);
        boolean[] first = {false};
        h.succeedWhen(() -> {
            var result = tools.execute(
                    new dev.friendai.agent.llm.model.ToolCall(
                            "1", "look_around", new com.google.gson.JsonObject(), "{}", null),
                    caller);
            h.assertTrue(!result.error(), result.content());
            if (!first[0]) {
                h.assertTrue(
                        result.content().contains("holding: iron_pickaxe;"),
                        "fresh tool should stay terse: " + result.content());
                c.getMainHandItem().hurtAndBreak(10, c, EquipmentSlot.MAINHAND);
                first[0] = true;
                return;
            }
            int damaged = c.getMainHandItem().getDamageValue();
            int max = c.getMainHandItem().getMaxDamage();
            int remaining = max - damaged;
            int percent = (int) Math.round(remaining * 100.0 / max);
            String wear = "holding: iron_pickaxe (" + percent + "% " + remaining + "/" + max + ")";
            h.assertTrue(result.content().contains(wear), "expected " + wear + " in: " + result.content());
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void lookAroundNamesNearbyDropsAndPickupDelay(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        var level = h.getLevel();
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setYRot(0.0F);
        h.setBlock(2, 2, 6, Blocks.STONE);
        h.setBlock(2, 3, 6, Blocks.STONE);
        drop(h, level, 5, 2, 2, new ItemStack(Items.OAK_LOG, 3), 0);
        drop(h, level, 3, 2, 5, new ItemStack(Items.OAK_LOG, 2), 0);
        drop(h, level, 2, 2, 5, new ItemStack(Items.WHEAT_SEEDS, 2), 100);
        drop(h, level, 2, 2, 8, new ItemStack(Items.APPLE, 1), 0);

        PerceptionSnapshot p = brief(c);
        String text = p.toPromptText();
        h.assertTrue(text.contains("Nearby entities: item×3"), text);
        h.assertTrue(text.contains("Drops: "), text);
        h.assertTrue(text.contains("oak_log×5 "), text);
        h.assertTrue(text.contains("wheat_seeds×2 "), text);
        h.assertTrue(text.matches("(?s).*wheat_seeds×2 [0-9.]+ blocks [a-z-]+ \\(pickup delay\\).*"), text);
        h.assertTrue(!text.contains("apple"), "a hidden drop must stay unseen: " + text);

        var owner = GameTestSupport.mockPlayerAt(h, 4.5, 2, 2.5);
        c.setOwner(owner.getUUID());
        var tools = GameTestToolRegistry.create(c, () -> 32).bind(c);
        var result = tools.execute(
                new dev.friendai.agent.llm.model.ToolCall(
                        "1", "look_around", new com.google.gson.JsonObject(), "{}", null),
                new dev.friendai.execution.tool.Caller(
                        owner.getUUID(), "owner", dev.friendai.execution.tool.AccessLevel.OWNER));
        h.assertTrue(!result.error(), result.content());
        h.assertTrue(result.content().contains("oak_log×5 "), result.content());
        h.assertTrue(result.content().contains("wheat_seeds×2 "), result.content());
        h.succeed();
    }

    private static void drop(
            GameTestHelper h,
            net.minecraft.server.level.ServerLevel level,
            int x,
            int y,
            int z,
            ItemStack stack,
            int pickupDelay) {
        BlockPos pos = h.absolutePos(new BlockPos(x, y, z));
        ItemEntity entity = new ItemEntity(level, pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, stack);
        entity.setPickUpDelay(pickupDelay);
        level.addFreshEntity(entity);
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void selfReportsAWaterBlockAtItsFeet(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        h.setBlock(2, 2, 2, Blocks.WATER);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        // isInWater() reads the fluid state cached by the entity's tick, not the block grid.
        h.succeedWhen(() -> {
            PerceptionSnapshot p = brief(c);
            h.assertTrue(p.self().inWater(), p.toPromptText());
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void threatsAreNamedWithTarget(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        var zombie = h.spawn(net.minecraft.world.entity.EntityTypes.ZOMBIE, 6, 2, 2);
        zombie.setTarget(c);
        PerceptionSnapshot p = brief(c);
        h.assertTrue(p.threats().size() == 1, p.toPromptText());
        h.assertTrue(p.threats().get(0).type().equals("zombie"), p.toPromptText());
        h.assertTrue(p.threats().get(0).target().equals("me"), p.toPromptText());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void threatsAreCappedAtThree(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        for (int i = 0; i < 4; i++) {
            h.spawn(net.minecraft.world.entity.EntityTypes.ZOMBIE, 5 + i, 2, 5);
        }
        PerceptionSnapshot p = brief(c);
        h.assertTrue(p.threats().size() == 3, "threats: " + p.toPromptText());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void treesAreListedWithTheirKind(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        for (int y = 2; y <= 6; y++) {
            h.setBlock(5, y, 2, Blocks.CHERRY_LOG);
        }
        h.setBlock(
                5,
                7,
                2,
                Blocks.CHERRY_LEAVES
                        .defaultBlockState()
                        .setValue(net.minecraft.world.level.block.LeavesBlock.PERSISTENT, true));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        for (int y = 2; y <= 6; y++) {
            h.assertTrue(
                    GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(5, y, 2))),
                    "tree log should be directly visible at y=" + y);
        }
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(5, 7, 2))),
                "tree leaves should be directly visible");
        PerceptionSnapshot p = brief(c);
        h.assertTrue(
                p.toPromptText().contains("Trees: minecraft:cherry_log 3 blocks east (5 logs, height 5, standing)"),
                p.toPromptText());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void landmarksFindStationsNearby(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        h.setBlock(6, 2, 2, Blocks.CRAFTING_TABLE);
        h.setBlock(2, 2, 6, Blocks.FURNACE);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(6, 2, 2))),
                "crafting table should be directly visible");
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(2, 2, 6))),
                "furnace should be directly visible");
        PerceptionSnapshot p = brief(c);
        h.assertTrue(p.landmarks().stream().anyMatch(l -> l.block().equals("crafting_table")), p.toPromptText());
        h.assertTrue(p.landmarks().stream().anyMatch(l -> l.block().equals("furnace")), p.toPromptText());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void landmarksAtTheWorldFloorDoNotThrow(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        var list = dev.friendai.features.knowledge.minecraft.LandmarkScanner.scan(
                h.getLevel(), new net.minecraft.core.BlockPos(0, h.getLevel().getMinY(), 0));
        h.assertTrue(list.size() <= 5, "landmarks: " + list.size());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void landmarksAreCappedAtFive(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        h.setBlock(1, 2, 1, Blocks.LAVA);
        h.setBlock(1, 2, 6, Blocks.WATER);
        h.setBlock(6, 2, 1, Blocks.CRAFTING_TABLE);
        h.setBlock(11, 2, 6, Blocks.FURNACE);
        h.setBlock(6, 2, 11, Blocks.ANVIL);
        h.setBlock(11, 2, 11, Blocks.CHEST);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 6, 2, 6);
        for (BlockPos landmark : List.of(
                new BlockPos(1, 2, 1),
                new BlockPos(1, 2, 6),
                new BlockPos(6, 2, 1),
                new BlockPos(11, 2, 6),
                new BlockPos(6, 2, 11),
                new BlockPos(11, 2, 11))) {
            h.assertTrue(
                    GameTestSupport.observeVisible(h, c, h.absolutePos(landmark)),
                    "landmark should be directly visible at " + landmark);
        }
        PerceptionSnapshot p = brief(c);
        h.assertTrue(p.landmarks().size() == 5, "landmarks: " + p.toPromptText());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void surveyAreaShowsWhatIsVisibleAndHidesWhatIsNot(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        for (int x = 0; x < 8; x++) h.setBlock(x, 3, 5, Blocks.STONE);
        h.setBlock(4, 3, 6, Blocks.STONE);
        var owner = GameTestSupport.mockPlayerAt(h, 4.5, 2, 2.5);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(owner.getUUID());
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(3, 3, 5))),
                "wall should be directly visible");
        var tools = GameTestToolRegistry.create(c, () -> 32).bind(c);
        var caller = new dev.friendai.execution.tool.Caller(
                owner.getUUID(), "owner", dev.friendai.execution.tool.AccessLevel.OWNER);
        var result = tools.execute(
                new dev.friendai.agent.llm.model.ToolCall(
                        "1", "survey_area", new com.google.gson.JsonObject(), "{}", null),
                caller);
        h.assertTrue(!result.error(), result.content());
        String[] lines = result.content().lines().toArray(String[]::new);
        h.assertTrue(lines[0].startsWith("map at "), lines[0]);
        String grid = String.join("\n", java.util.Arrays.copyOfRange(lines, 1, lines.length));
        java.util.function.BiFunction<Integer, Integer, Character> glyph =
                (dx, dz) -> grid.lines().toArray(String[]::new)[dz + 8].charAt(dx + 8);
        h.assertTrue(glyph.apply(1, 3) == '#', "visible wall should be #: " + grid);
        h.assertTrue(glyph.apply(2, 4) == '?', "hidden block must stay unseen: " + grid);
        h.assertTrue(glyph.apply(0, 0) == '@', "self should be @: " + grid);
        h.spawn(net.minecraft.world.entity.EntityTypes.ZOMBIE, new BlockPos(6, 2, 2));
        var after = tools.execute(
                new dev.friendai.agent.llm.model.ToolCall(
                        "2", "survey_area", new com.google.gson.JsonObject(), "{}", null),
                caller);
        String[] afterLines = after.content().lines().toArray(String[]::new);
        String afterGrid = String.join("\n", java.util.Arrays.copyOfRange(afterLines, 1, afterLines.length));
        java.util.function.BiFunction<Integer, Integer, Character> afterGlyph =
                (dx, dz) -> afterGrid.lines().toArray(String[]::new)[dz + 8].charAt(dx + 8);
        h.assertTrue(afterGlyph.apply(4, 0) == 'Z', "visible hostile should be Z: " + afterGrid);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void surveyUndergroundNamesVisibleOreAndLavaByRelativeDirection(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        for (int x = 0; x < 12; x++) {
            for (int z = 0; z < 12; z++) {
                h.setBlock(x, 5, z, Blocks.STONE);
            }
        }
        h.setBlock(new BlockPos(5, 2, 8), Blocks.IRON_ORE);
        // A floor cell: the surrounding stone keeps the lava from flowing before the snapshot is taken.
        h.setBlock(new BlockPos(8, 1, 5), Blocks.LAVA);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 5, 2, 5);
        c.setYRot(0.0F);
        c.setOwner(java.util.UUID.randomUUID());
        var tools = GameTestToolRegistry.create(c, () -> 32).bind(c);
        var caller = new dev.friendai.execution.tool.Caller(
                c.ownerUuid(), "owner", dev.friendai.execution.tool.AccessLevel.OWNER);
        h.succeedWhen(() -> {
            var result = tools.execute(
                    new dev.friendai.agent.llm.model.ToolCall(
                            "1", "survey_underground", new com.google.gson.JsonObject(), "{}", null),
                    caller);
            h.assertTrue(!result.error(), result.content());
            h.assertTrue(result.content().contains("Underground at Y="), result.content());
            h.assertTrue(result.content().contains("facing south"), result.content());
            h.assertTrue(
                    result.content().contains("iron_ore 3 blocks ahead"),
                    "the visible ore should be named ahead: " + result.content());
            h.assertTrue(
                    result.content().contains("lava 3 blocks left"),
                    "the visible lava should be named left: " + result.content());
            h.succeed();
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void surveyAreaShowsSelfWallAndSpeaker(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        for (int x = 0; x < 8; x++) {
            h.setBlock(x, 3, 6, Blocks.STONE);
        }
        var owner = GameTestSupport.mockPlayerAt(h, 4.5, 2, 2.5);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        c.setOwner(owner.getUUID());
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(2, 3, 6))),
                "wall should be directly visible");
        var tools = GameTestToolRegistry.create(c, () -> 32).bind(c);
        var call = new dev.friendai.agent.llm.model.ToolCall(
                "1", "survey_area", new com.google.gson.JsonObject(), "{}", null);
        var result = tools.execute(
                call,
                new dev.friendai.execution.tool.Caller(
                        owner.getUUID(), "owner", dev.friendai.execution.tool.AccessLevel.OWNER));
        h.assertTrue(!result.error(), result.content());
        h.assertTrue(result.content().contains("@"), result.content());
        h.assertTrue(result.content().contains("#"), result.content());
        h.assertTrue(result.content().contains("O"), result.content());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void perceptionReportsStructureFromVisibleMarkers(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        String plain = brief(c).toPromptText();
        h.assertTrue(!plain.contains("Structure:"), "plain arena must report no structure: " + plain);
        h.setBlock(5, 2, 2, Blocks.BELL);
        h.assertTrue(
                GameTestSupport.observeVisible(h, c, h.absolutePos(new BlockPos(5, 2, 2))),
                "bell marker should be visible");
        String text = brief(c).toPromptText();
        h.assertTrue(text.contains("Structure: village"), text);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void selfReportsSurfaceUnderOpenSky(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        String text = brief(c).toPromptText();
        h.assertTrue(text.contains("Surface: on the surface"), text);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void selfReportsUndergroundUnderARoof(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        for (int x = 0; x < 5; x++) {
            for (int z = 0; z < 5; z++) {
                h.setBlock(x, 5, z, Blocks.STONE);
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        // canSeeSky() reads propagated sky light, which the light engine settles after a tick.
        h.succeedWhen(() -> {
            PerceptionSnapshot p = brief(c);
            h.assertTrue(!p.self().seesSky(), p.toPromptText());
            h.assertTrue(p.toPromptText().contains("Surface: underground"), p.toPromptText());
            h.assertTrue(!p.toPromptText().contains("Surface: on the surface"), p.toPromptText());
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16)
    public void selfReportsNoSkyUnderARoof(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        for (int x = 0; x < 5; x++) {
            for (int z = 0; z < 5; z++) {
                h.setBlock(x, 5, z, Blocks.STONE);
            }
        }
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, 2, 2);
        // canSeeSky() reads propagated sky light, which the light engine settles after a tick.
        h.succeedWhen(() -> {
            PerceptionSnapshot p = brief(c);
            h.assertTrue(!p.self().seesSky(), p.toPromptText());
        });
    }

    private static void placeAt(CompanionEntity companion, GameTestHelper h, int x, int y, int z) {
        var pos = h.absolutePos(new net.minecraft.core.BlockPos(x, y, z));
        companion.snapTo(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, 0, 0);
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void teammatesAreTheOwnersOtherBodiesInThisDimension(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        var owner =
                GameTestSupport.onlinePlayer(h, "teammate-owner", 2, 2, 2, true).player();
        var manager = dev.friendai.entity.CompanionManager.get(h.getLevel().getServer());
        CompanionEntity first = manager.summon(owner);
        CompanionEntity near = manager.create(owner, null).body().orElseThrow();
        CompanionEntity far = manager.create(owner, null).body().orElseThrow();
        placeAt(near, h, 8, 2, 2);
        placeAt(far, h, 2, 2, 8);
        var other = GameTestSupport.onlinePlayer(h, "teammate-stranger", 12, 2, 12, true)
                .player();
        CompanionEntity stranger = manager.summon(other);
        placeAt(stranger, h, 3, 2, 3);

        PerceptionSnapshot p = brief(first);
        java.util.List<String> names = p.teammates().stream()
                .map(dev.friendai.agent.perception.TeammateView::name)
                .toList();
        h.assertValueEqual(names.size(), 2, "only the owner's two siblings are teammates: " + names);
        h.assertTrue(!names.contains(stranger.getName().getString()), "another owner's companion is not a teammate");
        h.assertTrue(p.toPromptText().contains("Teammates: "), p.toPromptText());
        h.succeed();
    }

    /**
     * Teammates are the owner's loaded bodies in this dimension, nearest first. A sibling in another dimension, a
     * roster slot with no body and another owner's companion are all outside the view.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void onlyNearbyLoadedSiblingsInThisDimensionBecomeTeammates(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        var owner =
                GameTestSupport.onlinePlayer(h, "teammate-scope", 2, 2, 2, true).player();
        var manager = dev.friendai.entity.CompanionManager.get(h.getLevel().getServer());
        CompanionEntity first = manager.summon(owner);
        CompanionEntity near = manager.create(owner, null).body().orElseThrow();
        CompanionEntity far = manager.create(owner, null).body().orElseThrow();
        placeAt(near, h, 5, 2, 2);
        placeAt(far, h, 10, 2, 2);
        // A roster slot with no loaded body must never appear, even though it belongs to the owner.
        var reserved = dev.friendai.foundation.companion.CompanionId.create();
        h.assertTrue(
                manager.roster()
                        .reserve(owner.getUUID(), reserved, "Dormant", reserved, 0)
                        .admitted(),
                "the isolated roster slot is admitted");
        var nether = h.getLevel().getServer().getLevel(net.minecraft.world.level.Level.NETHER);
        if (nether != null) {
            // A body standing elsewhere is not visible to a body here, whatever its owner.
            CompanionEntity away = dev.friendai.entity.FriendaiEntities.COMPANION.create(
                    nether, net.minecraft.world.entity.EntitySpawnReason.COMMAND);
            away.setOwner(owner.getUUID());
            away.snapTo(4.5, 70.0, 4.5, 0, 0);
            nether.addFreshEntity(away);
            manager.register(away);
            h.assertTrue(away.level() == nether, "the away sibling stays in its own dimension");
        }
        var other = GameTestSupport.onlinePlayer(h, "teammate-outsider", 11, 2, 11, true)
                .player();
        CompanionEntity stranger = manager.summon(other);

        PerceptionSnapshot p = brief(first);
        List<String> names = p.teammates().stream()
                .map(dev.friendai.agent.perception.TeammateView::name)
                .toList();
        h.assertValueEqual(names.size(), 2, "only the two loaded siblings are teammates: " + names);
        h.assertTrue(!names.contains(stranger.getName().getString()), "another owner's companion is not a teammate");
        h.assertTrue(!names.contains("Dormant"), "a reserved slot with no body is not a teammate");
        h.assertTrue(names.getFirst().equals(near.getName().getString()), "the nearest sibling comes first: " + names);
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aTeammateLineCarriesNoPrivateTaskText(GameTestHelper h) {
        GameTestSupport.platform(h, 12);
        var owner = GameTestSupport.onlinePlayer(h, "teammate-private", 2, 2, 2, true)
                .player();
        var manager = dev.friendai.entity.CompanionManager.get(h.getLevel().getServer());
        CompanionEntity first = manager.summon(owner);
        CompanionEntity sibling = manager.create(owner, null).body().orElseThrow();
        sibling.executionCoordinator()
                .start(
                        new dev.friendai.features.navigation.minecraft.task.StayTask(),
                        "stay",
                        null,
                        false,
                        dev.friendai.server.execution.ExecutionCoordinator.ORIGIN_COMMAND);
        PerceptionSnapshot p = brief(first);
        h.assertTrue(p.teammates().size() == 1, p.toPromptText());
        h.assertValueEqual(p.teammates().getFirst().activity(), "working", "a queued order shows as work");
        h.assertTrue(
                !p.teammates()
                        .getFirst()
                        .toPromptText()
                        .toLowerCase(java.util.Locale.ROOT)
                        .contains("stay"),
                "the sibling's own order never enters the observer's prompt: "
                        + p.teammates().getFirst().toPromptText());
        h.succeed();
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 100)
    public void perceptionReportsRememberedHouseInterior(GameTestHelper h) {
        GameTestSupport.platform(h, 16);
        var owner = GameTestSupport.onlinePlayer(h, "perception-house", 1, 2, 1, true)
                .player();
        for (int x = 5; x <= 9; x++) {
            for (int z = 5; z <= 9; z++) {
                boolean edge = x == 5 || x == 9 || z == 5 || z == 9;
                if (edge) {
                    for (int y = 2; y <= 3; y++) h.setBlock(x, y, z, Blocks.STONE_BRICKS);
                } else {
                    for (int y = 2; y <= 3; y++) h.setBlock(x, y, z, Blocks.AIR);
                }
                h.setBlock(x, 4, z, Blocks.STONE_BRICKS);
            }
        }
        CompanionEntity companion = h.spawn(FriendaiEntities.COMPANION, 4, 2, 4);
        companion.setOwner(owner.getUUID());
        BlockPos anchor = h.absolutePos(new BlockPos(6, 2, 6));
        GameTestSupport.runtime(h)
                .placeService()
                .book(companion)
                .remember(
                        new dev.friendai.foundation.places.PlaceValues(
                                "cottage",
                                dev.friendai.foundation.places.PlaceKind.HOUSE,
                                "",
                                h.getLevel().dimension().identifier().toString(),
                                new dev.friendai.foundation.spatial.Pos(anchor.getX(), anchor.getY(), anchor.getZ()),
                                4,
                                java.util.Set.of(),
                                dev.friendai.foundation.places.PlaceSource.MANUAL,
                                owner.getUUID(),
                                ""),
                        h.getLevel().getGameTime());
        String text = brief(companion).toPromptText();
        h.assertTrue(text.contains("Interior at "), "the remembered house interior is described: " + text);
        h.assertTrue(text.contains("ground floor"), "the floor label is present: " + text);
        h.succeed();
    }
}
