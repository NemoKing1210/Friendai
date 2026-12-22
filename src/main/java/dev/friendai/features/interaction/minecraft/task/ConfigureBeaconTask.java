package dev.friendai.features.interaction.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.movement.Approach;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.inventory.BeaconMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;

/** Configures a built beacon with a paid primary effect through the real BeaconMenu. */
public final class ConfigureBeaconTask implements Task {
    private static final List<ItemMatcher> PAYMENTS = List.of(
            matcher("minecraft:iron_ingot"),
            matcher("minecraft:gold_ingot"),
            matcher("minecraft:diamond"),
            matcher("minecraft:emerald"),
            matcher("minecraft:netherite_ingot"));

    private final BlockPos beacon;
    private final String effectName;
    private final String secondaryName;
    private Approach approach;
    private String summary = "";
    private boolean failed;
    private boolean done;
    private int waiting;

    public ConfigureBeaconTask(BlockPos beacon, String effectName) {
        this(beacon, effectName, null);
    }

    public ConfigureBeaconTask(BlockPos beacon, String effectName, String secondaryName) {
        this.beacon = beacon.immutable();
        this.effectName = effectName == null ? "" : effectName.strip().toLowerCase(Locale.ROOT);
        this.secondaryName = secondaryName == null ? "" : secondaryName.strip().toLowerCase(Locale.ROOT);
    }

    @Override
    public String type() {
        return "configure_beacon";
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        if (done || failed) return failed ? TaskStatus.FAILED : TaskStatus.SUCCESS;
        CompanionEntity companion = c.companion();
        if (!c.level().getBlockState(beacon).is(Blocks.BEACON)) {
            return fail("there is no beacon at " + coords());
        }
        Holder<MobEffect> effect = effect(effectName);
        if (effect == null) return fail("unknown beacon effect: " + effectName);
        Holder<MobEffect> secondary = secondaryName.isEmpty() ? null : effect(secondaryName);
        if (!secondaryName.isEmpty() && secondary == null) {
            return fail("unknown beacon effect: " + secondaryName);
        }
        if (secondary != null && secondary == effect) {
            return fail("the secondary beacon effect must differ from the primary one");
        }
        if (approach == null) approach = new Approach(beacon);
        switch (approach.tick(c)) {
            case UNREACHABLE -> {
                return fail("I can't reach the beacon at " + coords());
            }
            case MOVING -> {
                return TaskStatus.RUNNING;
            }
            case IN_REACH -> approach = null;
        }
        if (!companion.hands().canInteract(beacon)) {
            return fail("the beacon at " + coords() + " is protected");
        }
        ItemMatcher payment = null;
        for (ItemMatcher candidate : PAYMENTS) {
            if (InventoryOps.count(companion.inventory(), candidate) > 0) {
                payment = candidate;
                break;
            }
        }
        if (payment == null) return fail("I need a beacon payment item to configure the beacon");
        var menu = companion.hands().openMenu(beacon);
        if (!(menu instanceof BeaconMenu beaconMenu)) {
            companion.hands().closeMenu();
            return fail("the beacon at " + coords() + " could not be opened");
        }
        boolean updated;
        try {
            if (beaconMenu.getLevels() < 1) {
                companion.hands().closeMenu();
                if (++waiting < 100) return TaskStatus.RUNNING;
                return fail("the beacon at " + coords() + " has no pyramid levels");
            }
            if (secondary != null && beaconMenu.getLevels() < 4) {
                companion.hands().closeMenu();
                return fail("a secondary beacon effect needs a four-level pyramid");
            }
            List<ItemStack> taken = InventoryOps.remove(companion.inventory(), payment, 1);
            if (taken.isEmpty() || taken.get(0).isEmpty()) {
                companion.hands().closeMenu();
                return fail("I could not take the beacon payment item");
            }
            beaconMenu.getSlot(0).set(taken.get(0));
            updated = beaconMenu.updateEffects(
                    Optional.of(effect), secondary == null ? Optional.empty() : Optional.of(secondary));
        } finally {
            companion.hands().closeMenu();
        }
        if (!updated) return fail("the beacon at " + coords() + " rejected the " + effectName + " effect");
        summary = secondary == null
                ? "configured the beacon at " + coords() + " with " + effectName
                : "configured the beacon at " + coords() + " with " + effectName + " and " + secondaryName;
        done = true;
        return TaskStatus.SUCCESS;
    }

    private static ItemMatcher matcher(String id) {
        return ItemMatcher.parse(id).orElseThrow();
    }

    private static Holder<MobEffect> effect(String name) {
        return switch (name) {
            case "speed" -> MobEffects.SPEED;
            case "haste" -> MobEffects.HASTE;
            case "resistance" -> MobEffects.RESISTANCE;
            case "jump_boost" -> MobEffects.JUMP_BOOST;
            case "strength" -> MobEffects.STRENGTH;
            case "regeneration" -> MobEffects.REGENERATION;
            default -> null;
        };
    }

    private String coords() {
        return beacon.getX() + " " + beacon.getY() + " " + beacon.getZ();
    }

    private TaskStatus fail(String reason) {
        summary = reason;
        failed = true;
        return TaskStatus.FAILED;
    }

    @Override
    public void stop(TaskContext c) {
        if (approach != null) approach.stop(c);
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    @Override
    public String describe() {
        return "configuring the beacon at " + coords();
    }
}
