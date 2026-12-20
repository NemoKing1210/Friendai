package dev.friendai.features.animals.minecraft.task;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.animals.PetBonds;
import dev.friendai.features.animals.PetBonds.Kind;
import dev.friendai.features.animals.PetBonds.State;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.world.movement.EntityApproach;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Adopts one wild cat, dog or parrot as the companion's own pet: approaches a stray, spends one matching carried
 * bait through the normal player interaction, confirms the tame state, retargets the pet to the companion and records
 * a stable bond. A pet owned by a player is never touched.
 */
public final class AdoptPetTask implements Task {
    private static final int RADIUS = 16;
    private static final int ATTEMPT_INTERVAL = 20;
    private static final double REACH = 2.5;

    private final Kind kind;
    private final Set<UUID> unreachable = new HashSet<>();
    private Vec3 origin;
    private boolean preflightDone;
    private boolean failed;
    private boolean finished;
    private String summary = "";
    private TamableAnimal animal;
    private EntityApproach approach;
    private int cooldown;

    public AdoptPetTask(Kind kind) {
        if (kind == null) throw new IllegalArgumentException("pet kind is required");
        this.kind = kind;
    }

    @Override
    public String type() {
        return "tame_animal";
    }

    @Override
    public void start(TaskContext c) {
        origin = c.companion().position();
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (failed) return TaskStatus.FAILED;
        if (finished) return TaskStatus.SUCCESS;
        if (!preflightDone) {
            preflightDone = true;
            if (c.companion().ownerUuid() == null) {
                return fail("I don't have an owner to keep a pet for");
            }
            if (PetBonds.selectBait(kind, carriedIds(c.companion())).isEmpty()) {
                return fail("I have no " + baitPhrase() + " to tempt a " + label());
            }
        }
        if (animal != null
                && (!animal.isAlive()
                        || animal.isRemoved()
                        || animal.level() != c.level()
                        || animal.getOwnerReference() != null)) {
            dropTarget(c);
        }
        if (animal == null) {
            boolean[] sawOwned = {false};
            animal = findTarget(c, sawOwned);
            if (animal == null) {
                return fail(
                        sawOwned[0]
                                ? "no stray " + label() + " nearby; owned pets are left alone"
                                : "no " + label() + " nearby");
            }
            approach = new EntityApproach(REACH);
            approach.reset(c);
            cooldown = 0;
        }
        if (cooldown > 0) {
            cooldown--;
            return TaskStatus.RUNNING;
        }
        EntityApproach.State state = approach.tick(c, animal);
        switch (state) {
            case MOVING -> {
                return TaskStatus.RUNNING;
            }
            case TARGET_GONE, UNREACHABLE -> {
                unreachable.add(animal.getUUID());
                dropTarget(c);
                return TaskStatus.RUNNING;
            }
            case REACHED -> {
                // fall through to one real attempt
            }
        }
        ItemStack bait = takeBait(c.companion());
        if (bait.isEmpty()) {
            return fail("ran out of " + baitPhrase() + " before the " + label() + " trusted me");
        }
        c.companion().hands().interact(animal, bait);
        cooldown = ATTEMPT_INTERVAL;
        if (!animal.isTame()) {
            return TaskStatus.RUNNING;
        }
        var reference = animal.getOwnerReference();
        UUID hands = c.companion().hands().player().getUUID();
        if (reference != null
                && reference.getUUID() != null
                && !reference.getUUID().equals(hands)) {
            dropTarget(c);
            return fail("the " + label() + " belongs to someone else");
        }
        animal.setOwner(c.companion());
        animal.setOrderedToSit(false);
        animal.setInSittingPose(false);
        animal.getNavigation().stop();
        recordBond(c, animal);
        summary = "adopted a " + label() + " as my own pet";
        finished = true;
        return TaskStatus.SUCCESS;
    }

    private void recordBond(TaskContext c, TamableAnimal pet) {
        UUID owner = c.companion().ownerUuid();
        long now = System.currentTimeMillis();
        BlockPos pos = pet.blockPosition();
        PetBonds.Bond bond = new PetBonds.Bond(
                kind,
                pet.getUUID(),
                owner,
                c.companion().companionId().orElse(null),
                c.level().dimension().identifier().toString(),
                pos.getX(),
                pos.getY(),
                pos.getZ(),
                State.FOLLOW,
                now);
        c.petBonds().record(owner, bond, now);
    }

    private TamableAnimal findTarget(TaskContext c, boolean[] sawOwned) {
        if (!(c.level() instanceof ServerLevel level) || origin == null) return null;
        UUID owner = c.companion().ownerUuid();
        List<TamableAnimal> candidates = level.getEntitiesOfClass(
                TamableAnimal.class,
                new AABB(origin, origin).inflate(RADIUS),
                candidate -> candidate.isAlive()
                        && !candidate.isRemoved()
                        && matches(candidate.getType())
                        && !unreachable.contains(candidate.getUUID()));
        candidates.sort(
                Comparator.comparingDouble(candidate -> candidate.position().distanceToSqr(origin)));
        for (TamableAnimal candidate : candidates) {
            UUID existing = ownerUuid(candidate);
            if (!PetBonds.isStray(existing, owner)) {
                sawOwned[0] = true;
                continue;
            }
            if (candidate.isBaby() || candidate.isVehicle() || candidate.hasCustomName()) continue;
            return candidate;
        }
        return null;
    }

    private boolean matches(EntityType<?> type) {
        return switch (kind) {
            case CAT -> type == EntityTypes.CAT;
            case DOG -> type == EntityTypes.WOLF;
            case PARROT -> type == EntityTypes.PARROT;
        };
    }

    private static UUID ownerUuid(TamableAnimal animal) {
        var reference = animal.getOwnerReference();
        return reference == null ? null : reference.getUUID();
    }

    private void dropTarget(TaskContext c) {
        if (approach != null) {
            approach.stop(c);
            approach = null;
        }
        animal = null;
    }

    private ItemStack takeBait(CompanionEntity companion) {
        List<String> carried = carriedIds(companion);
        Optional<String> selected = PetBonds.selectBait(kind, carried);
        if (selected.isEmpty()) return ItemStack.EMPTY;
        String wanted = selected.get();
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (!stack.isEmpty() && itemId(stack).equals(wanted)) {
                ItemStack one = stack.copyWithCount(1);
                stack.shrink(1);
                if (stack.isEmpty()) {
                    companion.inventory().setItem(slot, ItemStack.EMPTY);
                }
                companion.inventory().setChanged();
                return one;
            }
        }
        return ItemStack.EMPTY;
    }

    private static List<String> carriedIds(CompanionEntity companion) {
        List<String> ids = new ArrayList<>();
        for (int slot = 0; slot < companion.inventory().getContainerSize(); slot++) {
            ItemStack stack = companion.inventory().getItem(slot);
            if (!stack.isEmpty()) {
                ids.add(itemId(stack));
            }
        }
        return ids;
    }

    private static String itemId(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
    }

    private String label() {
        return kind.name().toLowerCase(Locale.ROOT);
    }

    private String baitPhrase() {
        return switch (kind) {
            case CAT -> "cod or salmon";
            case DOG -> "bone";
            case PARROT -> "seeds";
        };
    }

    private TaskStatus fail(String text) {
        summary = text;
        failed = true;
        return TaskStatus.FAILED;
    }

    @Override
    public void stop(TaskContext c) {
        if (approach != null) {
            approach.stop(c);
        }
    }

    @Override
    public String describe() {
        return "taming and adopting a " + label() + " as my own pet";
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
