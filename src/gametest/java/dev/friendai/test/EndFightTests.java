package dev.friendai.test;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.execution.queue.CommittedEvent;
import dev.friendai.features.combat.minecraft.task.FightDragonTask;
import dev.friendai.features.navigation.minecraft.task.TravelThroughPortalTask;
import dev.friendai.mixin.EnderDragonFightAccessor;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.server.execution.TaskEventSink;
import dev.friendai.task.EndPresence;
import dev.friendai.task.TaskStatus;
import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.dimension.end.EnderDragonFight;
import net.minecraft.world.level.levelgen.feature.EndSpikeFeature;

/** Real End dimension dragon fight checks, including a zero-player expedition and its return. */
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

    private static void waiting(GameTestHelper h, String what) {
        h.assertTrue(false, "waiting for " + what);
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 30000)
    public void fight_dragon_defeats_live_vanilla_dragon_and_opens_exit_portal(GameTestHelper h) {
        ServerLevel end = h.getLevel().getServer().getLevel(Level.END);
        if (end == null) {
            h.fail("the test server has no End level");
            return;
        }
        GameTestSupport.runtime(h);
        EnderDragonFight fight = end.getDragonFight();
        if (fight == null) {
            h.fail("the End level has no vanilla dragon fight");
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
        int minChunkX = Math.floorDiv(Math.min(cx, 0) - 24, 16);
        int maxChunkX = Math.floorDiv(Math.max(cx, 0) + 24, 16);
        int minChunkZ = Math.floorDiv(Math.min(cz, 0) - 24, 16);
        int maxChunkZ = Math.floorDiv(Math.max(cz, 0) + 24, 16);
        for (int chunkX = minChunkX; chunkX <= maxChunkX; chunkX++) {
            for (int chunkZ = minChunkZ; chunkZ <= maxChunkZ; chunkZ++) {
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
        // The owner approves the expedition from the overworld; no real player is present in the End.
        var observing = GameTestSupport.onlinePlayer(h, "dragon-observer", 2, 3, 2);
        observing.player().getAbilities().invulnerable = true;
        observing.player().onUpdateAbilities();
        observing.player().setNoGravity(true);
        boolean previouslyKilledBefore = fight.hasPreviouslyKilledDragon();

        CompanionEntity c = FriendaiEntities.COMPANION.create(end, EntitySpawnReason.COMMAND);
        c.setOwner(observing.id());
        c.snapTo(cx + 0.5, 70.0, cz + 7.5, 180.0F, 0.0F);
        c.inventory().addItem(new ItemStack(Items.BOW));
        for (int stack = 0; stack < 8; stack++) {
            c.inventory().addItem(new ItemStack(Items.ARROW, 64));
        }
        c.inventory().addItem(new ItemStack(Items.DIAMOND_SWORD));
        c.inventory().addItem(new ItemStack(Items.DIAMOND_PICKAXE));
        c.inventory().addItem(new ItemStack(Items.DIAMOND_HELMET));
        c.inventory().addItem(new ItemStack(Items.DIAMOND_CHESTPLATE));
        c.inventory().addItem(new ItemStack(Items.DIAMOND_LEGGINGS));
        c.inventory().addItem(new ItemStack(Items.DIAMOND_BOOTS));
        c.inventory().addItem(new ItemStack(Items.COBBLESTONE, 64));
        c.inventory().addItem(new ItemStack(Items.COOKED_BEEF, 32));
        // A stationary scripted companion is exposed to vanilla dragon contact damage for the whole encounter;
        // enough health keeps the fight deterministic while all damage to the dragon still uses the real Player hands.
        c.getAttribute(Attributes.MAX_HEALTH).setBaseValue(200.0);
        c.setHealth(200.0F);
        end.addFreshEntity(c);
        CompanionManager.get(h.getLevel().getServer()).register(c);
        c.executionCoordinator().setPaused(true);

        Result result = new Result();
        ExecutionCoordinator runner = new ExecutionCoordinator(c, () -> 900, () -> false);
        runner.setEventSink(result);
        FightDragonTask[] task = {new FightDragonTask()};
        Result travelResult = new Result();
        ExecutionCoordinator travelRunner = new ExecutionCoordinator(c, () -> 1800, () -> false);
        travelRunner.setEventSink(travelResult);
        int[] phase = {0};
        UUID[] rejectedDragon = {null};
        ServerPlayer[] firstParticipant = {null};
        runner.start(task[0], "fight_dragon");

        h.succeedWhen(() -> {
            switch (phase[0]) {
                case 0 -> {
                    runner.tick();
                    if (result.status == TaskStatus.FAILED) {
                        h.fail("dragon fight failed while waiting for the first dragon: " + result.summary);
                    }
                    h.assertTrue(
                            result.status == null || result.status == TaskStatus.RUNNING,
                            "unexpected fight status while waiting: " + result.status);
                    List<ServerPlayer> participants = EndPresence.participants(end);
                    if (participants.isEmpty()) {
                        waiting(h, "an approved End expedition presence");
                    }
                    firstParticipant[0] = participants.getFirst();
                    ServerBossEvent boss = ((EnderDragonFightAccessor) fight).friendai$dragonEvent();
                    if (!boss.getPlayers().contains(firstParticipant[0])) {
                        waiting(h, "the expedition participant to join vanilla's boss event");
                    }
                    h.assertTrue(observing.player().level() != end, "the owner stays outside the End");
                    h.assertTrue(end.players().isEmpty(), "no real player is present in the End: " + end.players());
                    UUID id = fight.dragonUUID();
                    if (id == null) {
                        waiting(h, "the live vanilla dragon");
                    }
                    Entity entity = end.getEntity(id);
                    if (!(entity instanceof EnderDragon dragon) || !dragon.isAlive()) {
                        waiting(h, "the live vanilla dragon");
                    }
                    rejectedDragon[0] = id;
                    phase[0] = 1;
                    waiting(h, "the foreign removal step");
                }
                case 1 -> {
                    // The companion sees the live dragon; another actor removes it before any companion hit.
                    runner.tick();
                    EnderDragon live = (EnderDragon) end.getEntity(rejectedDragon[0]);
                    if (live != null) {
                        live.discard();
                    }
                    phase[0] = 2;
                    waiting(h, "the fight refusal after a foreign removal");
                }
                case 2 -> {
                    runner.tick();
                    if (result.status == null || result.status == TaskStatus.RUNNING) {
                        waiting(h, "the fight refusal after a foreign removal");
                    }
                    h.assertTrue(result.status == TaskStatus.FAILED, "a foreign removal must fail, not win");
                    h.assertTrue(
                            result.summary.contains("disappeared before I defeated it"),
                            "the refusal names the foreign removal: " + result.summary);
                    h.assertTrue(!fight.hasPreviouslyKilledDragon(), "a discard must not count as a dragon kill");
                    h.assertTrue(
                            EndPresence.participants(end).isEmpty(),
                            "a failed expedition releases its End presence lease");
                    phase[0] = 3;
                    waiting(h, "the released participant to leave the boss event");
                }
                case 3 -> {
                    ServerBossEvent boss = ((EnderDragonFightAccessor) fight).friendai$dragonEvent();
                    if (boss.getPlayers().contains(firstParticipant[0])) {
                        waiting(h, "the released participant to leave the boss event");
                    }
                    // A fresh explicit task reacquires the lease while vanilla waits to respawn the missing dragon.
                    result.status = null;
                    result.summary = "";
                    task[0] = new FightDragonTask();
                    runner.start(task[0], "fight_dragon");
                    phase[0] = 4;
                    waiting(h, "the vanilla respawned dragon");
                }
                case 4 -> {
                    runner.tick();
                    if (result.status == TaskStatus.FAILED) {
                        h.fail("waiting for the respawned dragon failed: " + result.summary);
                    }
                    h.assertTrue(
                            result.status == null || result.status == TaskStatus.RUNNING,
                            "unexpected status while waiting for the respawned dragon: " + result.status);
                    UUID id = fight.dragonUUID();
                    if (id == null || id.equals(rejectedDragon[0])) {
                        waiting(h, "a fresh vanilla dragon after the removal");
                    }
                    Entity entity = end.getEntity(id);
                    if (!(entity instanceof EnderDragon dragon) || !dragon.isAlive()) {
                        waiting(h, "a fresh live vanilla dragon after the removal");
                    }
                    h.assertTrue(
                            !EndPresence.participants(end).isEmpty(),
                            "the restarted task reacquired the End presence lease");
                    // Simulate a server/integration restart during the encounter: stop releases the participant.
                    runner.stop("simulated expedition restart");
                    h.assertTrue(
                            EndPresence.participants(end).isEmpty(),
                            "stopping the task revokes the End presence lease");
                    phase[0] = 5;
                    waiting(h, "the stopped participant to leave the boss event");
                }
                case 5 -> {
                    ServerBossEvent boss = ((EnderDragonFightAccessor) fight).friendai$dragonEvent();
                    if (boss.getPlayers().contains(firstParticipant[0])) {
                        waiting(h, "the stopped participant to leave the boss event");
                    }
                    result.status = null;
                    result.summary = "";
                    task[0] = new FightDragonTask();
                    runner.start(task[0], "fight_dragon");
                    phase[0] = 6;
                    waiting(h, "the restarted expedition to finish the fight");
                }
                case 6 -> {
                    runner.tick();
                    if (result.status == TaskStatus.FAILED) {
                        h.fail("dragon fight failed after " + task[0].describe() + ": " + result.summary);
                    }
                    if (result.status != TaskStatus.SUCCESS) {
                        List<ServerPlayer> participants = EndPresence.participants(end);
                        if (participants.isEmpty()) {
                            waiting(h, "the restarted expedition presence");
                        }
                        ServerBossEvent boss = ((EnderDragonFightAccessor) fight).friendai$dragonEvent();
                        if (!boss.getPlayers().contains(participants.getFirst())) {
                            waiting(h, "the restarted expedition participant in the boss event");
                        }
                        waiting(h, "the genuine vanilla dragon defeat");
                    }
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
                    BlockPos exitPortal = EndPresence.activeExitPortal(end);
                    h.assertTrue(
                            exitPortal != null && end.getBlockState(exitPortal).is(Blocks.END_PORTAL),
                            "the real vanilla exit portal opened");
                    if (!previouslyKilledBefore) {
                        h.assertTrue(
                                nearbyBlock(end, exitPortal, Blocks.DRAGON_EGG, 4, 8),
                                "the first genuine vanilla kill placed the dragon egg");
                    }
                    h.assertTrue(task[0].workResult().isPresent(), "victory carries a typed work result");
                    List<CommittedEvent> events = task[0].workResult().get().committedEvents();
                    h.assertTrue(
                            events.stream().anyMatch(event -> event.kind() == CommittedEvent.Kind.DRAGON_DEFEATED),
                            "victory carries the committed dragon event: " + events);
                    h.assertTrue(result.summary.contains("defeated the Ender Dragon"), result.summary);
                    h.assertTrue(
                            EndPresence.participants(end).isEmpty(),
                            "victory releases the approved End presence lease");

                    // Shutdown clears any live expedition presence without waiting for a task tick.
                    EndPresence.Lease shutdownLease = EndPresence.acquire(end, c);
                    h.assertTrue(
                            shutdownLease != null && shutdownLease.isActive(),
                            "an approved companion in the End can hold a presence lease");
                    EndPresence.releaseAll(h.getLevel().getServer());
                    h.assertTrue(
                            shutdownLease.isReleased() && !shutdownLease.isActive(),
                            "world shutdown revokes the End presence lease");
                    h.assertTrue(
                            EndPresence.participants(end).isEmpty(),
                            "world shutdown clears every End expedition participant");

                    prepareReturn(end, c, exitPortal);
                    travelRunner.start(new TravelThroughPortalTask("minecraft:overworld"), "travel_through_portal");
                    phase[0] = 7;
                    waiting(h, "the return through the opened exit portal");
                }
                case 7 -> {
                    travelRunner.tick();
                    if (travelResult.status == TaskStatus.FAILED) {
                        h.fail("return through the exit portal failed: " + travelResult.summary);
                    }
                    if (travelResult.status != TaskStatus.SUCCESS) {
                        waiting(h, "the return through the opened exit portal");
                    }
                    h.assertTrue(
                            travelResult.summary.startsWith("arrived in minecraft:overworld at "),
                            "the return reports the overworld arrival: " + travelResult.summary);
                    CompanionEntity home = CompanionManager.get(h.getLevel().getServer())
                            .find(observing.id())
                            .orElse(null);
                    h.assertTrue(home != null, "the returning body should be indexed for its owner");
                    h.assertTrue(
                            home.level().dimension().identifier().toString().equals("minecraft:overworld"),
                            "returned to " + home.level().dimension().identifier());
                    h.assertTrue(
                            EndPresence.participants(end).isEmpty(),
                            "the returned expedition left no End presence behind");
                    return;
                }
                default -> h.fail("unexpected end fight test phase " + phase[0]);
            }
        });
    }

    private static boolean nearbyBlock(
            ServerLevel level, BlockPos center, Block block, int horizontalRadius, int verticalRadius) {
        for (int dx = -horizontalRadius; dx <= horizontalRadius; dx++) {
            for (int dz = -horizontalRadius; dz <= horizontalRadius; dz++) {
                for (int dy = 0; dy <= verticalRadius; dy++) {
                    BlockPos pos = center.offset(dx, dy, dz);
                    if (level.hasChunkAt(pos) && level.getBlockState(pos).is(block)) return true;
                }
            }
        }
        return false;
    }

    /**
     * Places the returning companion on a lit platform twenty blocks from the opened exit portal, farther than the
     * direct sixteen-block search, so the trip must discover the podium portal through the fight's recorded exit
     * location and walk into the real portal.
     */
    private static void prepareReturn(ServerLevel level, CompanionEntity companion, BlockPos portal) {
        int dx = companion.blockPosition().getX() - portal.getX();
        int dz = companion.blockPosition().getZ() - portal.getZ();
        double length = Math.sqrt(dx * dx + dz * dz);
        if (length < 1.0E-3) return;
        double ux = dx / length;
        double uz = dz / length;
        int startX = portal.getX() + (int) Math.round(ux * 20.0);
        int startZ = portal.getZ() + (int) Math.round(uz * 20.0);
        int endX = portal.getX() + (int) Math.round(ux * 4.0);
        int endZ = portal.getZ() + (int) Math.round(uz * 4.0);
        int steps = Math.max(1, Math.max(Math.abs(endX - startX), Math.abs(endZ - startZ)));
        for (int i = 0; i <= steps; i++) {
            double t = i / (double) steps;
            int x = (int) Math.round(startX + (endX - startX) * t);
            int z = (int) Math.round(startZ + (endZ - startZ) * t);
            for (int ox = -1; ox <= 1; ox++) {
                for (int oz = -1; oz <= 1; oz++) {
                    BlockPos floor = new BlockPos(x + ox, portal.getY() - 1, z + oz);
                    level.setChunkForced(Math.floorDiv(floor.getX(), 16), Math.floorDiv(floor.getZ(), 16), true);
                    level.getChunk(Math.floorDiv(floor.getX(), 16), Math.floorDiv(floor.getZ(), 16));
                    level.setBlockAndUpdate(floor, Blocks.END_STONE.defaultBlockState());
                    level.setBlockAndUpdate(
                            new BlockPos(x + ox, portal.getY(), z + oz), Blocks.AIR.defaultBlockState());
                    level.setBlockAndUpdate(
                            new BlockPos(x + ox, portal.getY() + 1, z + oz), Blocks.AIR.defaultBlockState());
                }
            }
        }
        companion.withdrawMovement();
        companion.snapTo(startX + 0.5, portal.getY(), startZ + 0.5, 0.0F, 0.0F);
        companion.setDeltaMovement(net.minecraft.world.phys.Vec3.ZERO);
    }

    private static EndCrystal spawnCrystal(ServerLevel level, int x, int y, int z) {
        EndCrystal crystal = EntityTypes.END_CRYSTAL.create(level, EntitySpawnReason.COMMAND);
        crystal.snapTo(x + 0.5, y, z + 0.5, 0.0F, 0.0F);
        level.addFreshEntity(crystal);
        return crystal;
    }
}
