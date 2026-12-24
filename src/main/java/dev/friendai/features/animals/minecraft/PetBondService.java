package dev.friendai.features.animals.minecraft;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.features.animals.PetBondBook;
import dev.friendai.features.animals.PetBonds;
import dev.friendai.features.animals.PetBonds.Bond;
import dev.friendai.features.animals.PetBonds.Kind;
import dev.friendai.features.animals.PetBonds.State;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.level.Level;

/**
 * Server-thread runtime for companion-owned pets: owner-scoped bond books plus the bounded tick that keeps a bonded
 * pet attached to its companion and applies its stored sit/stay/home/follow state. The service never takes a pet
 * owned by a player or another companion, and a missing chunk only leaves the stored bond untouched.
 */
public final class PetBondService {
    private final Function<UUID, PetBondBook> books;

    public PetBondService(Function<UUID, PetBondBook> books) {
        this.books = Objects.requireNonNull(books, "books");
    }

    public PetBondBook book(UUID owner) {
        return books.apply(owner);
    }

    public List<Bond> bonds(UUID owner) {
        return owner == null ? List.of() : book(owner).bonds();
    }

    public Optional<Bond> bond(UUID owner, Kind kind) {
        if (owner == null || kind == null) return Optional.empty();
        return book(owner).byKind(kind);
    }

    /** Records or replaces the one bond of its kind through {@link PetBonds#adopt}. */
    public Bond record(UUID owner, Bond bond, long now) {
        if (owner == null || bond == null) throw new IllegalArgumentException("owner and bond are required");
        return book(owner).adopt(bond, now);
    }

    public Optional<Bond> command(UUID owner, Kind kind, State state, long now) {
        if (owner == null || kind == null || state == null) return Optional.empty();
        return book(owner).command(kind, state, now);
    }

    public boolean forget(UUID owner, Kind kind) {
        if (owner == null || kind == null) return false;
        return book(owner).forget(kind);
    }

    public boolean place(UUID owner, Kind kind, String dimension, int x, int y, int z, long now) {
        if (owner == null || kind == null) return false;
        return book(owner).place(kind, dimension, x, y, z, now);
    }

    /**
     * Periodic bounded maintenance: at most one passed cat, dog and parrot. Rebinds a stale pair to the current
     * companion body when the pet has no other owner, applies its stored state and refreshes the last-seen position.
     */
    public void tick(CompanionEntity companion) {
        if (companion == null
                || companion.ownerUuid() == null
                || companion.level().isClientSide()
                || !(companion.level() instanceof ServerLevel level)
                || !companion.isAlive()) {
            return;
        }
        UUID owner = companion.ownerUuid();
        PetBondBook book = book(owner);
        if (book.isEmpty()) return;
        long now = System.currentTimeMillis();
        for (Bond bond : List.copyOf(book.bonds())) {
            ServerLevel petLevel = levelFor(level, bond.dimension());
            if (petLevel == null) continue;
            Entity found = petLevel.getEntity(bond.entityUuid());
            if (!(found instanceof TamableAnimal pet) || !pet.isAlive() || pet.isRemoved()) continue;
            if (!ensureAttached(companion, pet, bond)) continue;
            applyState(pet, bond.state());
            if (bond.state() != State.HOME) {
                BlockPos pos = pet.blockPosition();
                book.see(
                        bond.entityUuid(),
                        petLevel.dimension().identifier().toString(),
                        pos.getX(),
                        pos.getY(),
                        pos.getZ(),
                        now);
            }
        }
    }

    /**
     * Confirms the pet belongs to this companion, rebinding only a stale link from a previous body of the same
     * companion. A pet owned by a player and a missing companion identity are refused.
     */
    public static boolean ensureAttached(CompanionEntity companion, TamableAnimal pet, Bond bond) {
        LivingEntity current = pet.getOwner();
        if (current == companion) return true;
        if (current != null) return false;
        if (!pet.isTame()) return false;
        var reference = pet.getOwnerReference();
        var companionId = bond.companionId();
        if (companionId != null
                && companion.companionId().filter(companionId::equals).isEmpty()) {
            return false;
        }
        if (reference == null) {
            pet.setOwner(companion);
            return true;
        }
        if (companionId == null) return false;
        // A stale owner link from a previous body of this same companion is rebound; a player's UUID never is.
        if (bond.owner().equals(reference.getUUID())) return false;
        pet.setOwner(companion);
        return true;
    }

    private static void applyState(TamableAnimal pet, State state) {
        switch (state) {
            case FOLLOW -> {
                if (pet.isOrderedToSit()) pet.setOrderedToSit(false);
                if (pet.isInSittingPose()) pet.setInSittingPose(false);
            }
            case SIT, STAY, HOME -> {
                if (!pet.isOrderedToSit()) pet.setOrderedToSit(true);
                if (!pet.isInSittingPose() && pet.onGround()) pet.setInSittingPose(true);
                pet.getNavigation().stop();
            }
        }
    }

    /** Resolves the bonded animal in the dimension recorded on the bond, regardless of the acting body's level. */
    public static @org.jetbrains.annotations.Nullable TamableAnimal findPet(ServerLevel current, Bond bond) {
        if (current == null || bond == null) return null;
        ServerLevel petLevel = levelFor(current, bond.dimension());
        if (petLevel == null) return null;
        Entity found = petLevel.getEntity(bond.entityUuid());
        return found instanceof TamableAnimal pet && pet.isAlive() && !pet.isRemoved() ? pet : null;
    }

    private static ServerLevel levelFor(ServerLevel current, String dimension) {
        String here = current.dimension().identifier().toString();
        if (here.equals(dimension)) return current;
        Identifier id = Identifier.tryParse(dimension == null ? "" : dimension);
        if (id == null) return null;
        ResourceKey<Level> key = ResourceKey.create(Registries.DIMENSION, id);
        return current.getServer().getLevel(key);
    }
}
