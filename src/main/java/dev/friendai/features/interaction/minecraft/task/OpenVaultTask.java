package dev.friendai.features.interaction.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.task.inventory.InventoryOps;
import dev.friendai.task.inventory.ItemMatcher;
import dev.friendai.world.movement.Approach;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.VaultBlock;
import net.minecraft.world.level.block.entity.vault.VaultBlockEntity;
import net.minecraft.world.level.block.entity.vault.VaultState;
import net.minecraft.world.level.block.state.BlockState;

/** Opens an active vanilla vault with the matching carried trial key through a normal block interaction. */
public final class OpenVaultTask implements Task {
    private static final int ACTIVE_WAIT_TICKS = 100;
    private final BlockPos vault;
    private Approach approach;
    private int waiting;
    private String summary = "";
    private boolean failed;
    private boolean done;

    public OpenVaultTask(BlockPos vault) {
        this.vault = vault.immutable();
    }

    @Override
    public String type() {
        return "open_vault";
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        if (done || failed) return failed ? TaskStatus.FAILED : TaskStatus.SUCCESS;
        CompanionEntity companion = c.companion();
        BlockState state = c.level().getBlockState(vault);
        if (!state.is(Blocks.VAULT)) {
            return fail("there is no vault at " + coords());
        }
        VaultState phase = state.getValue(VaultBlock.STATE);
        if (phase == VaultState.UNLOCKING || phase == VaultState.EJECTING) {
            return fail("the vault at " + coords() + " is already in use");
        }
        if (phase == VaultState.INACTIVE) {
            if (++waiting > ACTIVE_WAIT_TICKS) {
                return fail("the vault at " + coords() + " is not active; someone must stand nearby");
            }
            return TaskStatus.RUNNING;
        }
        if (!(c.level().getBlockEntity(vault) instanceof VaultBlockEntity entity)) {
            return fail("the vault at " + coords() + " has no block entity");
        }
        boolean ominous = state.getValue(VaultBlock.OMINOUS);
        ItemStack configuredKey = entity.getConfig().keyItem();
        if (configuredKey.isEmpty()) {
            return fail("the vault at " + coords() + " has no configured key item");
        }
        String keyId = net.minecraft.core.registries.BuiltInRegistries.ITEM
                .getKey(configuredKey.getItem())
                .toString();
        ItemMatcher key = ItemMatcher.parse(keyId).orElseThrow();
        int needed = Math.max(1, configuredKey.getCount());
        if (InventoryOps.count(companion.inventory(), key) < needed) {
            return fail("I need a " + (ominous ? "ominous trial key" : "trial key") + " for the vault at " + coords());
        }
        if (approach == null) approach = new Approach(vault);
        switch (approach.tick(c)) {
            case UNREACHABLE -> {
                return fail("I can't reach the vault at " + coords());
            }
            case MOVING -> {
                return TaskStatus.RUNNING;
            }
            case IN_REACH -> approach = null;
        }
        if (!companion.hands().canInteract(vault)) {
            return fail("the vault at " + coords() + " is protected");
        }
        BlockState live = c.level().getBlockState(vault);
        if (!live.is(Blocks.VAULT)) return fail("the vault at " + coords() + " changed while approaching");
        if (!live.getValue(VaultBlock.STATE).equals(phase) || live.getValue(VaultBlock.OMINOUS) != ominous) {
            return fail("the vault at " + coords() + " changed while approaching");
        }
        List<ItemStack> taken = InventoryOps.remove(companion.inventory(), key, needed);
        if (taken.isEmpty() || taken.get(0).isEmpty()) {
            return fail("I could not take the trial key for the vault at " + coords());
        }
        companion.hands().useOnBlock(vault, taken.get(0));
        BlockState after = c.level().getBlockState(vault);
        VaultState next = after.is(Blocks.VAULT) ? after.getValue(VaultBlock.STATE) : VaultState.INACTIVE;
        if (next == VaultState.UNLOCKING || next == VaultState.EJECTING) {
            summary =
                    "opened the vault at " + coords() + (ominous ? " with an ominous trial key" : " with a trial key");
            done = true;
            return TaskStatus.SUCCESS;
        }
        return fail("the vault at " + coords() + " rejected the trial key");
    }

    private String coords() {
        return vault.getX() + " " + vault.getY() + " " + vault.getZ();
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
        return "opening the vault at " + coords();
    }
}
