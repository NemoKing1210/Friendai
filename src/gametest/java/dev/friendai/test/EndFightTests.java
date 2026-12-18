package dev.friendai.test;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.execution.queue.CommittedEvent;
import dev.friendai.features.combat.minecraft.task.FightDragonTask;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.server.execution.TaskEventSink;
import dev.friendai.task.TaskStatus;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.dimension.end.EnderDragonFight;
import net.minecraft.world.level.levelgen.feature.EndSpikeFeature;

/** Real End dimension dragon fight checks. */
public class EndFightTests {
    private static final class Result implements TaskEventSink {
        TaskStatus status;
        String summary = "";

        @Override
        public void onFinished(int id, String toolName, TaskStatus status, String summary) {
            this.status = status;
            this.summary = summary;
        }

        @Override
        public void onCancelled(int id, String toolName, String reason) {}
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 12000)
    public void fight_dragon_defeats_live_vanilla_dragon_and_opens_exit_portal(GameTestHelper h) {
        ServerLevel end = h.getLevel().getServer().getLevel(Level.END);
        if (end == null) {
            h.succeed();
            return;
        }
        GameTestSupport.runtime(h);
        EnderDragonFight fight = end.getDragonFight();
        if (fight == null) {
            h.succeed();
            return;
        }
        fight.skipArenaLoadedCheck();
        end.setChunkForced(0, 0, true);
        end.getChunk(0, 0);
        EndSpikeFeature.EndSpike spike = EndSpikeFeature.getSpikesForLevel(end).stream()
                .max(java.util.Comparator.comparingInt(EndSpikeFeature.EndSpike::getRadius))
                .orElseThrow();
        int cx = spike.getCenterX();
        int cz = spike.getCenterZ();
        for (int x = cx - 8; x <= cx + 8; x += 16) {
            for (int z = cz - 8; z <= cz + 8; z += 16) {
                int chunkX = Math.floorDiv(x, 16);
                int chunkZ = Math.floorDiv(z, 16);
                end.setChunkForced(chunkX, chunkZ, true);
                end.getChunk(chunkX, chunkZ);
            }
        }
        // A flat arena in the chosen spike column, with one open and one caged vanilla crystal.
        for (int x = cx - 8; x <= cx + 8; x++) {
            for (int z = cz - 5; z <= cz + 9; z++) {
                end.setBlockAndUpdate(new BlockPos(x, 69, z), Blocks.END_STONE.defaultBlockState());
                for (int y = 70; y <= 118; y++) {
                    end.setBlockAndUpdate(new BlockPos(x, y, z), Blocks.AIR.defaultBlockState());
                }
            }
        }
        for (EndCrystal existing : end.getEntitiesOfClass(EndCrystal.class, spike.getTopBoundingBox())) {
            existing.discard();
        }
        EndCrystal cagedCrystal = spawnCrystal(end, cx - 2, 70, cz);
        EndCrystal openCrystal = spawnCrystal(end, cx + 3, 70, cz);
        int cageX = cx - 2;
        int cageY = 70;
        int cageZ = cz;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                for (int dy = 0; dy <= 3; dy++) {
                    boolean side = Math.abs(dx) == 2 || Math.abs(dz) == 2;
                    boolean top = dy == 3;
                    if (side || top) {
                        end.setBlockAndUpdate(
                                new BlockPos(cageX + dx, cageY + dy, cageZ + dz),
                                Blocks.IRON_BARS
                                        .defaultBlockState()
                                        .setValue(IronBarsBlock.NORTH, true)
                                        .setValue(IronBarsBlock.EAST, true)
                                        .setValue(IronBarsBlock.SOUTH, true)
                                        .setValue(IronBarsBlock.WEST, true));
                    }
                }
            }
        }
        // The observing owner is online in the End but deliberately never fights.
        var observing = GameTestSupport.onlinePlayer(h, "dragon-observer", 2, 3, 2);
        observing.player().getAbilities().invulnerable = true;
        observing.player().onUpdateAbilities();
        observing.player().setNoGravity(true);
        observing.player().teleportTo(end, 0.5, 95.0, 0.5, Set.of(), 0.0F, 0.0F, false);
        observing.player().setNoGravity(true);

        CompanionEntity c = FriendaiEntities.COMPANION.create(end, EntitySpawnReason.COMMAND);
        c.setOwner(observing.id());
        c.snapTo(cx + 0.5, 70.0, cz + 7.5, 180.0F, 0.0F);
        c.inventory().addItem(new ItemStack(Items.BOW));
        c.inventory().addItem(new ItemStack(Items.ARROW, 128));
        c.inventory().addItem(new ItemStack(Items.DIAMOND_SWORD));
        c.inventory().addItem(new ItemStack(Items.DIAMOND_PICKAXE));
        c.inventory().addItem(new ItemStack(Items.DIAMOND_HELMET));
        c.inventory().addItem(new ItemStack(Items.DIAMOND_CHESTPLATE));
        c.inventory().addItem(new ItemStack(Items.DIAMOND_LEGGINGS));
        c.inventory().addItem(new ItemStack(Items.DIAMOND_BOOTS));
        c.inventory().addItem(new ItemStack(Items.COBBLESTONE, 64));
        c.inventory().addItem(new ItemStack(Items.COOKED_BEEF, 32));
        c.setHealth(c.getMaxHealth());
        end.addFreshEntity(c);
        CompanionManager.get(h.getLevel().getServer()).register(c);
        c.executionCoordinator().setPaused(true);

        Result result = new Result();
        ExecutionCoordinator runner = new ExecutionCoordinator(c, () -> 900, () -> false);
        runner.setEventSink(result);
        FightDragonTask[] task = {new FightDragonTask()};
        int[] phase = {0};
        int[] ticks = {0};
        UUID[] rejectedDragon = {null};
        boolean[] started = {false};
        h.succeedWhen(() -> {
            ticks[0]++;
            switch (phase[0]) {
                case 0 -> {
                    UUID id = fight.dragonUUID();
                    if (id == null) return;
                    Entity entity = end.getEntity(id);
                    if (!(entity instanceof EnderDragon dragon) || !dragon.isAlive()) return;
                    rejectedDragon[0] = id;
                    started[0] = true;
                    runner.start(task[0], "fight_dragon");
                    phase[0] = 1;
                }
                case 1 -> {
                    // The companion saw the live dragon; now another actor/command removes it before any companion hit.
                    runner.tick();
                    EnderDragon live = (EnderDragon) end.getEntity(rejectedDragon[0]);
                    if (live != null) live.discard();
                    phase[0] = 2;
                }
                case 2 -> {
                    runner.tick();
                    if (result.status == null || result.status == TaskStatus.RUNNING) return;
                    h.assertTrue(result.status == TaskStatus.FAILED, "a foreign removal must fail, not win");
                    h.assertTrue(
                            result.summary.contains("disappeared before I defeated it"),
                            "the refusal names the foreign removal: " + result.summary);
                    h.assertTrue(!fight.hasPreviouslyKilledDragon(), "a discard must not count as a dragon kill");
                    phase[0] = 3;
                }
                case 3 -> {
                    // The vanilla fight notices the missing dragon and spawns a fresh one after its timeout.
                    UUID id = fight.dragonUUID();
                    if (id == null || id.equals(rejectedDragon[0])) return;
                    Entity entity = end.getEntity(id);
                    if (!(entity instanceof EnderDragon dragon) || !dragon.isAlive()) return;
                    result.status = null;
                    result.summary = "";
                    task[0] = new FightDragonTask();
                    runner.start(task[0], "fight_dragon");
                    phase[0] = 4;
                }
                case 4 -> {
                    runner.tick();
                    if (result.status == TaskStatus.FAILED) {
                        h.fail("dragon fight failed after " + ticks[0] + " ticks: " + result.summary);
                    }
                    if (result.status != TaskStatus.SUCCESS) return;
                    h.assertTrue(cagedCrystal.isRemoved(), "the caged spike crystal was destroyed");
                    h.assertTrue(openCrystal.isRemoved(), "the open spike crystal was destroyed");
                    boolean cageBroken = false;
                    for (int dx = -2; dx <= 2 && !cageBroken; dx++) {
                        for (int dz = -2; dz <= 2 && !cageBroken; dz++) {
                            for (int dy = 0; dy <= 3; dy++) {
                                BlockPos pos = new BlockPos(cageX + dx, cageY + dy, cageZ + dz);
                                if (!end.getBlockState(pos).is(Blocks.IRON_BARS)) {
                                    cageBroken = true;
                                    break;
                                }
                            }
                        }
                    }
                    h.assertTrue(cageBroken, "the caged crystal's real iron-bar cage was broken");
                    h.assertTrue(c.isAlive(), "the companion survived the dragon fight");
                    h.assertTrue(fight.hasPreviouslyKilledDragon(), "the real dragon fight records the kill");
                    h.assertTrue(activeExitPortal(end) != null, "the real exit portal opened");
                    h.assertTrue(task[0].workResult().isPresent(), "victory carries a typed work result");
                    List<CommittedEvent> events = task[0].workResult().get().committedEvents();
                    h.assertTrue(
                            events.stream().anyMatch(event -> event.kind() == CommittedEvent.Kind.DRAGON_DEFEATED),
                            "victory carries the committed dragon event: " + events);
                    h.assertTrue(result.summary.contains("defeated the Ender Dragon"), result.summary);
                }
            }
        });
    }

    private static EndCrystal spawnCrystal(ServerLevel level, int x, int y, int z) {
        EndCrystal crystal = EntityTypes.END_CRYSTAL.create(level, EntitySpawnReason.COMMAND);
        crystal.snapTo(x + 0.5, y, z + 0.5, 0.0F, 0.0F);
        level.addFreshEntity(crystal);
        return crystal;
    }

    private static BlockPos activeExitPortal(ServerLevel level) {
        BlockPos podium = EnderDragonFight.getPodiumLocation(new BlockPos(0, 0, 0));
        for (int dx = -4; dx <= 4; dx++) {
            for (int dz = -4; dz <= 4; dz++) {
                for (int dy = -12; dy <= 12; dy++) {
                    BlockPos pos = podium.offset(dx, dy, dz);
                    if (level.hasChunkAt(pos) && level.getBlockState(pos).is(Blocks.END_PORTAL)) return pos;
                }
            }
        }
        return null;
    }
}
