package dev.friendai.features.combat.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.autonomy.PlaceGuard;
import dev.friendai.world.movement.Approach;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.PoiTypeTags;
import net.minecraft.world.Difficulty;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.raid.Raid;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.OminousBottleAmplifier;
import net.minecraft.world.level.gamerules.GameRules;

/**
 * Starts a vanilla raid at a real village center by spending one carried ominous bottle. Everything the game checks
 * for a player entering a village with Bad Omen is checked here first: raids enabled, non-peaceful difficulty, a
 * village point of interest, no active raid nearby, an environment that allows a raid, and protection. The bottle's
 * amplifier becomes the raid omen level through the vanilla {@code createOrExtendRaid} path.
 */
public final class TriggerRaidTask implements Task {
    private static final int VILLAGE_RADIUS = 64;
    private final BlockPos center;
    private Approach approach;
    private boolean done;
    private TaskStatus status = TaskStatus.RUNNING;
    private String summary = "";

    public TriggerRaidTask(BlockPos center) {
        this.center = center.immutable();
    }

    @Override
    public String type() {
        return "trigger_raid";
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        if (done) return status;
        CompanionEntity companion = c.companion();
        ServerLevel level = c.level();
        if (!level.hasChunkAt(center)) return fail("the village center is not loaded");
        if (!level.getGameRules().get(GameRules.RAIDS)) return fail("raids are disabled in this world");
        if (level.getDifficulty() == Difficulty.PEACEFUL) return fail("a raid cannot start on peaceful difficulty");
        if (PlaceGuard.protects(c, center)) return fail("the village center is protected");
        if (!isVillage(level, center)) return fail("there is no village at " + coords(center));
        Raid existing = level.getRaidAt(center);
        if (existing != null && !existing.isStopped()) return fail("a raid is already active at this village");
        if (!level.environmentAttributes().getValue(EnvironmentAttributes.CAN_START_RAID, center)) {
            return fail("a raid cannot start at " + coords(center));
        }
        int slot = ominousSlot(companion);
        if (slot < 0) return fail("I don't have an ominous bottle to start a raid");
        if (approach == null) approach = new Approach(center);
        switch (approach.tick(c)) {
            case MOVING -> {
                return TaskStatus.RUNNING;
            }
            case UNREACHABLE -> {
                return fail("can't reach the village center at " + coords(center));
            }
            case IN_REACH -> approach = null;
        }
        ItemStack stack = companion.inventory().getItem(slot);
        OminousBottleAmplifier amplifierComponent = stack.get(DataComponents.OMINOUS_BOTTLE_AMPLIFIER);
        int amplifier = amplifierComponent == null ? 0 : amplifierComponent.value();
        ItemStack one = stack.copyWithCount(1);
        stack.shrink(1);
        if (stack.isEmpty()) companion.inventory().setItem(slot, ItemStack.EMPTY);
        companion.inventory().setChanged();
        companion.addEffect(new MobEffectInstance(MobEffects.BAD_OMEN, 120000, amplifier, false, false, true));
        ServerPlayer player = companion.hands().player();
        player.addEffect(new MobEffectInstance(MobEffects.RAID_OMEN, 600, amplifier, false, false, true));
        player.setRaidOmenPosition(center);
        Raid raid = level.getRaids().createOrExtendRaid(player, center);
        player.clearRaidOmenPosition();
        player.removeEffect(MobEffects.RAID_OMEN);
        if (raid == null) {
            companion.inventory().addItem(one);
            return fail("the village refused to start a raid");
        }
        summary =
                "started a level " + raid.getRaidOmenLevel() + " raid at " + coords(center) + " with an ominous bottle";
        return finish(TaskStatus.SUCCESS);
    }

    private static boolean isVillage(ServerLevel level, BlockPos center) {
        if (level.isVillage(center)) return true;
        return !level.getPoiManager()
                .getInRange(type -> type.is(PoiTypeTags.VILLAGE), center, VILLAGE_RADIUS, PoiManager.Occupancy.ANY)
                .findAny()
                .isEmpty();
    }

    private static int ominousSlot(CompanionEntity companion) {
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (!stack.isEmpty() && stack.is(Items.OMINOUS_BOTTLE)) return slot;
        }
        return -1;
    }

    private TaskStatus fail(String reason) {
        summary = reason;
        return finish(TaskStatus.FAILED);
    }

    private TaskStatus finish(TaskStatus next) {
        status = next;
        done = true;
        return next;
    }

    private static String coords(BlockPos pos) {
        return pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }

    @Override
    public void stop(TaskContext c) {
        if (approach != null) approach.stop(c);
    }

    @Override
    public String describe() {
        return "starting a raid at " + coords(center);
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
