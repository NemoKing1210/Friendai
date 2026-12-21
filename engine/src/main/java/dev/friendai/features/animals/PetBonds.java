package dev.friendai.features.animals;

import dev.friendai.foundation.companion.CompanionId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * Pure companion-owned pet bonds for one cat, dog and parrot: stable entity UUID, owner, dimension, last-seen
 * position, follow/sit/stay/home state and timestamps. Stray detection never adopts a player-owned pet, and bait
 * selection/consumption only spends a real carried item on an actual attempt.
 */
public final class PetBonds {
    public static final int MAX_PER_OWNER = 3;
    public static final int FORMAT_VERSION = 1;

    public enum Kind {
        CAT,
        DOG,
        PARROT;

        public static Kind parse(String raw) {
            return switch (raw == null ? "" : raw.strip().toLowerCase(Locale.ROOT)) {
                case "cat" -> CAT;
                case "dog", "wolf" -> DOG;
                case "parrot" -> PARROT;
                default -> throw new IllegalArgumentException("pet must be cat, dog or parrot");
            };
        }
    }

    public enum State {
        FOLLOW,
        SIT,
        STAY,
        HOME
    }

    public record Bond(
            Kind kind,
            UUID entityUuid,
            UUID owner,
            CompanionId companionId,
            String dimension,
            int x,
            int y,
            int z,
            State state,
            long updatedAtMillis) {
        public Bond {
            if (kind == null || entityUuid == null || owner == null) {
                throw new IllegalArgumentException("kind, entity and owner are required");
            }
            dimension = dimension == null ? "" : dimension;
            state = state == null ? State.FOLLOW : state;
        }

        public Bond(
                Kind kind,
                UUID entityUuid,
                UUID owner,
                String dimension,
                int x,
                int y,
                int z,
                State state,
                long updatedAtMillis) {
            this(kind, entityUuid, owner, null, dimension, x, y, z, state, updatedAtMillis);
        }

        public Bond withPosition(String dimension, int x, int y, int z, long now) {
            return new Bond(kind, entityUuid, owner, companionId, dimension, x, y, z, state, now);
        }

        public Bond withState(State next, long now) {
            return new Bond(kind, entityUuid, owner, companionId, dimension, x, y, z, next, now);
        }

        public Bond withCompanionId(CompanionId id) {
            return new Bond(kind, entityUuid, owner, id, dimension, x, y, z, state, updatedAtMillis);
        }
    }

    private PetBonds() {}

    /** True only for a wild animal with no owner; a player-owned pet is left alone. */
    public static boolean isStray(UUID existingOwner, UUID companionOwner) {
        return existingOwner == null || existingOwner.equals(companionOwner) && false;
    }

    public static Optional<String> baitFor(Kind kind) {
        return switch (kind) {
            case CAT -> Optional.of("cod or salmon");
            case DOG -> Optional.of("bone");
            case PARROT -> Optional.of("seeds");
        };
    }

    /** Picks the first carried bait suitable for the kind; empty when the companion has none. */
    public static Optional<String> selectBait(Kind kind, List<String> carried) {
        if (carried == null) return Optional.empty();
        for (String item : carried) {
            if (matchesBait(kind, item)) return Optional.of(item);
        }
        return Optional.empty();
    }

    /**
     * Whether one carried item is the bait for this kind. The id must name the bait itself: a substring match would
     * accept bone meal for a dog and cooked fish for a cat, which the animals refuse.
     */
    static boolean matchesBait(Kind kind, String item) {
        if (item == null) return false;
        String id = item.toLowerCase(Locale.ROOT);
        int colon = id.indexOf(':');
        String name = colon < 0 ? id : id.substring(colon + 1);
        return switch (kind) {
            case CAT -> name.equals("cod") || name.equals("salmon");
            case DOG -> name.equals("bone");
            case PARROT -> name.equals("seeds") || name.endsWith("_seeds") || name.equals("pitcher_pod");
        };
    }

    /** Spends one selected item only when the attempt really happened. */
    public static List<String> consumeBait(List<String> carried, String selected, boolean attempted) {
        List<String> next = new ArrayList<>(carried == null ? List.of() : carried);
        if (attempted && selected != null) next.remove(selected);
        return List.copyOf(next);
    }

    /** Adds a new bond for one kind, replacing an old bond of that kind and capping at one per kind. */
    public static List<Bond> adopt(List<Bond> current, Bond bond) {
        if (bond == null) throw new IllegalArgumentException("bond is required");
        List<Bond> next = new ArrayList<>();
        for (Bond existing : current == null ? List.<Bond>of() : current) {
            if (existing.kind() != bond.kind()) next.add(existing);
        }
        next.add(bond);
        while (next.size() > MAX_PER_OWNER) next.removeFirst();
        return List.copyOf(next);
    }

    public static Optional<Bond> byKind(List<Bond> bonds, Kind kind) {
        if (bonds == null) return Optional.empty();
        return bonds.stream().filter(b -> b.kind() == kind).findFirst();
    }

    public static List<Bond> forget(List<Bond> bonds, Kind kind) {
        if (bonds == null) return List.of();
        return bonds.stream().filter(b -> b.kind() != kind).toList();
    }

    public static Optional<Bond> command(List<Bond> bonds, Kind kind, State state, long now) {
        Optional<Bond> found = byKind(bonds, kind);
        if (found.isEmpty() || state == null) return Optional.empty();
        List<Bond> next = new ArrayList<>();
        Bond updated = found.get();
        for (Bond b : bonds) next.add(b.kind() == kind ? b.withState(state, now) : b);
        return next.stream().filter(b -> b.kind() == kind).findFirst();
    }

    public static Optional<String> location(Bond bond) {
        if (bond == null) return Optional.empty();
        return Optional.of(bond.kind().name().toLowerCase(Locale.ROOT) + " at " + bond.x() + " " + bond.y() + " "
                + bond.z() + " in " + bond.dimension());
    }
}
