package dev.friendai.features.survival.minecraft;

import dev.friendai.FriendaiMod;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.survival.SleepTogetherPolicy;
import dev.friendai.features.survival.minecraft.task.SleepTask;
import dev.friendai.features.survival.minecraft.task.SleepTogetherTask;
import dev.friendai.world.targeting.Threats;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.ItemStack;

/**
 * Notices when the owner starts sleeping nearby and lets a free companion join once per owner sleep. The pure
 * {@link SleepTogetherPolicy} decides eligibility and where the bed comes from; the task owns the real walk, craft,
 * placement and cleanup. Diagnostics go to the log only, never to chat.
 */
public final class SleepTogetherReflex {
    public static final String TOOL = "sleep_together";
    private static final int CHECK_INTERVAL = 10;
    private static final double THREAT_RADIUS = 8.0;

    private final CompanionEntity companion;
    private boolean tried;
    private int checkTicks;

    public SleepTogetherReflex(CompanionEntity companion) {
        this.companion = companion;
    }

    public void tick() {
        if (!companion.isAlive() || !(companion.level() instanceof ServerLevel level)) {
            tried = false;
            return;
        }
        if (++checkTicks < CHECK_INTERVAL) {
            return;
        }
        checkTicks = 0;
        Optional<ServerPlayer> owner = companion.owner().filter(player -> player.level() == level);
        if (owner.isEmpty() || !owner.get().isSleeping()) {
            tried = false;
            return;
        }
        if (tried || !companion.freeForAutomaticErrand()) {
            return;
        }
        ServerPlayer sleeper = owner.get();
        boolean night = SleepTask.isNight(level);
        boolean bedDimension = SleepTask.bedsWork(level)
                && SleepTogetherPolicy.bedAllowedDimension(
                        level.dimension().identifier().toString());
        boolean threatNearby = !Threats.dangersNear(level, companion.position(), THREAT_RADIUS, companion)
                .isEmpty();
        double radius = SleepTogetherPolicy.BED_SEARCH_RADIUS;
        boolean withinRadius = companion.distanceToSqr(sleeper) <= radius * radius;
        SleepTogetherPolicy.Eligibility eligibility =
                new SleepTogetherPolicy.Eligibility(true, night, true, bedDimension, threatNearby, withinRadius, tried);
        Optional<SleepTogetherPolicy.Refusal> refusal = eligibility.refusal();
        if (refusal.isPresent()) {
            return;
        }
        List<BlockPos> beds = SleepTask.findNearbyBeds(level, companion.blockPosition());
        SleepTogetherPolicy.Inventory inventory = new SleepTogetherPolicy.Inventory(
                matchingWool(companion), planks(companion), carriesBed(companion), !beds.isEmpty());
        Optional<SleepTogetherPolicy.BedSource> source = SleepTogetherPolicy.chooseBed(inventory);
        if (source.isEmpty()) {
            tried = true;
            log("refused: no bed or bed materials nearby");
            return;
        }
        tried = true;
        SleepTogetherPolicy.BedSource chosen = source.get();
        BlockPos preferred =
                chosen == SleepTogetherPolicy.BedSource.EXISTING && !beds.isEmpty() ? beds.getFirst() : null;
        companion.taskExecution().interrupt(new SleepTogetherTask(chosen, preferred), TOOL);
        log("joining the owner's sleep from " + chosen.name().toLowerCase(java.util.Locale.ROOT));
    }

    private static int matchingWool(CompanionEntity companion) {
        java.util.Map<String, Integer> counts = new java.util.LinkedHashMap<>();
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (!stack.isEmpty() && stack.is(ItemTags.WOOL)) {
                String id = net.minecraft.core.registries.BuiltInRegistries.ITEM
                        .getKey(stack.getItem())
                        .toString();
                counts.merge(id, stack.getCount(), Integer::sum);
            }
        }
        int best = 0;
        for (int count : counts.values()) {
            best = Math.max(best, count);
        }
        return best;
    }

    private static int planks(CompanionEntity companion) {
        int total = 0;
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (!stack.isEmpty() && stack.is(ItemTags.PLANKS)) {
                total += stack.getCount();
            }
        }
        return total;
    }

    private static boolean carriesBed(CompanionEntity companion) {
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (!stack.isEmpty() && stack.is(ItemTags.BEDS)) {
                return true;
            }
        }
        return false;
    }

    private void log(String message) {
        FriendaiMod.LOGGER.info("Sleep together for {}: {}", companion.getName().getString(), message);
    }
}
