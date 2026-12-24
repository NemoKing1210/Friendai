package dev.friendai.features.animals.minecraft.task;

import dev.friendai.features.animals.PetBonds;
import dev.friendai.features.animals.PetBonds.Bond;
import dev.friendai.features.animals.PetBonds.Kind;
import dev.friendai.features.animals.PetBonds.State;
import dev.friendai.features.animals.minecraft.PetBondService;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityReference;
import net.minecraft.world.entity.TamableAnimal;

/** Applies one owner order to a bonded companion pet: sit, stay, home, call, follow or forget. */
public final class PetOrderTask implements Task {
    private final Kind kind;
    private final String action;
    private boolean done;
    private TaskStatus terminal = TaskStatus.RUNNING;
    private String summary = "";

    public PetOrderTask(Kind kind, String action) {
        if (kind == null) throw new IllegalArgumentException("pet kind is required");
        this.kind = kind;
        this.action = action == null ? "" : action.strip().toLowerCase(Locale.ROOT);
        if (!this.action.equals("sit")
                && !this.action.equals("stay")
                && !this.action.equals("home")
                && !this.action.equals("call")
                && !this.action.equals("follow")
                && !this.action.equals("forget")) {
            throw new IllegalArgumentException("unknown pet action: " + action);
        }
    }

    @Override
    public String type() {
        return "tame_animal";
    }

    @Override
    public void start(TaskContext c) {}

    @Override
    public TaskStatus tick(TaskContext c) {
        if (done) return terminal;
        done = true;
        UUID owner = c.companion().ownerUuid();
        if (owner == null) return fail("I don't have an owner to manage a pet for");
        PetBondService service = c.petBonds();
        Optional<Bond> found = service.bond(owner, kind);
        if (found.isEmpty()) return fail("I don't have a " + label());
        Bond bond = found.get();
        if (action.equals("forget")) {
            TamableAnimal pet = c.level() instanceof ServerLevel level ? PetBondService.findPet(level, bond) : null;
            if (pet == null) {
                return fail("the " + label() + " is not here; " + PetBonds.location(bond));
            }
            var currentOwner = pet.getOwner();
            boolean alreadyReleased =
                    currentOwner == null || (currentOwner.getUUID() != null && owner.equals(currentOwner.getUUID()));
            if (!alreadyReleased) {
                boolean bondedCompanion = currentOwner instanceof dev.friendai.entity.CompanionEntity ownerBody
                        && (bond.companionId() == null
                                || bond.companionId()
                                        .equals(ownerBody.companionId().orElse(null)));
                if (!bondedCompanion) {
                    return fail("the " + label() + " belongs to someone else");
                }
                pet.setOrderedToSit(false);
                pet.setInSittingPose(false);
                pet.setOwnerReference(EntityReference.of(owner));
                var after = pet.getOwnerReference();
                if (after == null || !owner.equals(after.getUUID())) {
                    return fail("could not release the " + label() + " from my care");
                }
            }
            service.forget(owner, kind);
            summary = "forgot the " + label();
            terminal = TaskStatus.SUCCESS;
            return terminal;
        }
        TamableAnimal pet = livePet(c, bond);
        if (pet == null) {
            return fail("the " + label() + " is not here; " + PetBonds.location(bond));
        }
        if (!PetBondService.ensureAttached(c.companion(), pet, bond)) {
            return fail("the " + label() + " belongs to someone else");
        }
        long now = System.currentTimeMillis();
        switch (action) {
            case "sit" -> {
                service.command(owner, kind, State.SIT, now);
                sit(pet);
                summary = "told the " + label() + " to sit";
            }
            case "stay" -> {
                service.command(owner, kind, State.STAY, now);
                sit(pet);
                summary = "told the " + label() + " to stay";
            }
            case "home" -> {
                BlockPos pos = pet.blockPosition();
                String dimension = c.level().dimension().identifier().toString();
                service.place(owner, kind, dimension, pos.getX(), pos.getY(), pos.getZ(), now);
                service.command(owner, kind, State.HOME, now);
                sit(pet);
                summary = "left the " + label() + " at home at " + pos.getX() + " " + pos.getY() + " " + pos.getZ();
            }
            case "call", "follow" -> {
                service.command(owner, kind, State.FOLLOW, now);
                pet.setOrderedToSit(false);
                pet.setInSittingPose(false);
                if (pet.distanceToSqr(c.companion()) > 4.0) {
                    pet.getNavigation().moveTo(c.companion(), 1.1);
                }
                summary = action.equals("call") ? "called the " + label() : "told the " + label() + " to follow me";
            }
            default -> {
                return fail("unknown pet action: " + action);
            }
        }
        terminal = TaskStatus.SUCCESS;
        return terminal;
    }

    private static TamableAnimal livePet(TaskContext c, Bond bond) {
        if (!(c.level() instanceof ServerLevel level)) return null;
        String dimension = level.dimension().identifier().toString();
        if (!dimension.equals(bond.dimension())) return null;
        Entity entity = level.getEntity(bond.entityUuid());
        return entity instanceof TamableAnimal pet && pet.isAlive() && !pet.isRemoved() ? pet : null;
    }

    private static void sit(TamableAnimal pet) {
        pet.setOrderedToSit(true);
        if (pet.onGround()) {
            pet.setInSittingPose(true);
        }
        pet.getNavigation().stop();
    }

    private String label() {
        return kind.name().toLowerCase(Locale.ROOT);
    }

    private TaskStatus fail(String text) {
        summary = text;
        terminal = TaskStatus.FAILED;
        return terminal;
    }

    @Override
    public void stop(TaskContext c) {}

    @Override
    public String describe() {
        return action + " order for my " + label();
    }

    @Override
    public String resultSummary() {
        return summary;
    }
}
