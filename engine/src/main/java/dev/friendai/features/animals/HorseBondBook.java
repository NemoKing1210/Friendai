package dev.friendai.features.animals;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Mutable per-owner book of the single companion horse bond with a monotonic revision. All bond rules delegate to
 * {@link HorseBond}; the book records immutable snapshots and bumps {@code revision} only on real changes.
 */
public final class HorseBondBook {
    private List<HorseBond.Bond> bonds;
    private long revision;

    public HorseBondBook() {
        this(List.of());
    }

    public HorseBondBook(List<HorseBond.Bond> bonds) {
        this.bonds = List.copyOf(bonds == null ? List.of() : bonds);
    }

    public List<HorseBond.Bond> bonds() {
        return bonds;
    }

    public long revision() {
        return revision;
    }

    public boolean isEmpty() {
        return bonds.isEmpty();
    }

    public Optional<HorseBond.Bond> bond() {
        return HorseBond.bond(bonds);
    }

    /** Replaces the one horse bond, so reload or respawn never accumulates duplicates. */
    public HorseBond.Bond adopt(HorseBond.Bond bond, long now) {
        if (bond == null) throw new IllegalArgumentException("bond is required");
        HorseBond.Bond stamped = new HorseBond.Bond(
                bond.entityUuid(), bond.owner(), bond.dimension(), bond.x(), bond.y(), bond.z(), bond.saddled(), now);
        List<HorseBond.Bond> next = HorseBond.adopt(bonds, stamped);
        if (!next.equals(bonds)) {
            bonds = next;
            revision++;
        }
        return stamped;
    }

    /** Refreshes the last-seen place and saddle state of the bonded horse; unchanged facts do not bump. */
    public boolean see(UUID entityUuid, String dimension, int x, int y, int z, boolean saddled, long now) {
        Optional<HorseBond.Bond> current = bond();
        if (current.isEmpty() || entityUuid == null) return false;
        HorseBond.Bond found = current.get();
        if (!found.entityUuid().equals(entityUuid)) return false;
        String dim = dimension == null ? "" : dimension;
        if (found.dimension().equals(dim)
                && found.x() == x
                && found.y() == y
                && found.z() == z
                && found.saddled() == saddled) {
            return false;
        }
        bonds = HorseBond.adopt(bonds, found.withPosition(dim, x, y, z, saddled, now));
        revision++;
        return true;
    }
}
