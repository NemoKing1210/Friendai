package dev.friendai.features.animals;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Mutable per-owner book of companion pet bonds with a monotonic revision for the owner file store. All bond rules
 * delegate to {@link PetBonds}; the book only records immutable snapshots and bumps {@code revision} on real changes.
 */
public final class PetBondBook {
    private List<PetBonds.Bond> bonds;
    private long revision;

    public PetBondBook() {
        this(List.of());
    }

    public PetBondBook(List<PetBonds.Bond> bonds) {
        this.bonds = List.copyOf(bonds == null ? List.of() : bonds);
    }

    public List<PetBonds.Bond> bonds() {
        return bonds;
    }

    public long revision() {
        return revision;
    }

    public boolean isEmpty() {
        return bonds.isEmpty();
    }

    public Optional<PetBonds.Bond> byKind(PetBonds.Kind kind) {
        return PetBonds.byKind(bonds, kind);
    }

    /** Adds or replaces the one bond for its kind, keeping the cap and returning the stored bond. */
    public PetBonds.Bond adopt(PetBonds.Bond bond, long now) {
        if (bond == null) throw new IllegalArgumentException("bond is required");
        PetBonds.Bond stamped = new PetBonds.Bond(
                bond.kind(),
                bond.entityUuid(),
                bond.owner(),
                bond.companionId(),
                bond.dimension(),
                bond.x(),
                bond.y(),
                bond.z(),
                bond.state(),
                now);
        List<PetBonds.Bond> next = PetBonds.adopt(bonds, stamped);
        if (!next.equals(bonds)) {
            bonds = next;
            revision++;
        }
        return stamped;
    }

    /** Applies a state command through {@link PetBonds#command}, or leaves the book unchanged when absent. */
    public Optional<PetBonds.Bond> command(PetBonds.Kind kind, PetBonds.State state, long now) {
        Optional<PetBonds.Bond> result = PetBonds.command(bonds, kind, state, now);
        if (result.isEmpty()) return Optional.empty();
        List<PetBonds.Bond> next = new ArrayList<>(bonds.size());
        for (PetBonds.Bond bond : bonds) {
            next.add(bond.kind() == kind ? bond.withState(state, now) : bond);
        }
        bonds = List.copyOf(next);
        revision++;
        return result;
    }

    public boolean forget(PetBonds.Kind kind) {
        List<PetBonds.Bond> next = PetBonds.forget(bonds, kind);
        if (next.size() == bonds.size()) return false;
        bonds = next;
        revision++;
        return true;
    }

    /** Moves one kind's stored position without changing its state; no revision when the position is unchanged. */
    public boolean place(PetBonds.Kind kind, String dimension, int x, int y, int z, long now) {
        String dim = dimension == null ? "" : dimension;
        List<PetBonds.Bond> next = new ArrayList<>(bonds.size());
        boolean changed = false;
        for (PetBonds.Bond bond : bonds) {
            if (bond.kind() == kind && !samePlace(bond, dim, x, y, z)) {
                next.add(bond.withPosition(dim, x, y, z, now));
                changed = true;
            } else {
                next.add(bond);
            }
        }
        if (!changed) return false;
        bonds = List.copyOf(next);
        revision++;
        return true;
    }

    /** Refreshes the last-seen place of one bonded entity; returns whether a stored row changed. */
    public boolean see(UUID entityUuid, String dimension, int x, int y, int z, long now) {
        if (entityUuid == null) return false;
        String dim = dimension == null ? "" : dimension;
        List<PetBonds.Bond> next = new ArrayList<>(bonds.size());
        boolean changed = false;
        for (PetBonds.Bond bond : bonds) {
            if (bond.entityUuid().equals(entityUuid) && !samePlace(bond, dim, x, y, z)) {
                next.add(bond.withPosition(dim, x, y, z, now));
                changed = true;
            } else {
                next.add(bond);
            }
        }
        if (!changed) return false;
        bonds = List.copyOf(next);
        revision++;
        return true;
    }

    private static boolean samePlace(PetBonds.Bond bond, String dimension, int x, int y, int z) {
        return bond.dimension().equals(dimension) && bond.x() == x && bond.y() == y && bond.z() == z;
    }
}
