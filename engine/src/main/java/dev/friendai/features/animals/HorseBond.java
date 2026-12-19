package dev.friendai.features.animals;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * One stable companion-owned horse bond (entity UUID, owner, dimension, last-seen position, saddle state) with
 * saddle accounting and bounded mounted-route/jump decisions. Pure: persistence and vanilla riding stay adapters.
 */
public final class HorseBond {
    public static final int MAX_BONDS = 1;
    public static final int FORMAT_VERSION = 1;

    public record Bond(
            UUID entityUuid, UUID owner, String dimension, int x, int y, int z, boolean saddled, long updatedAtMillis) {
        public Bond {
            if (entityUuid == null || owner == null) throw new IllegalArgumentException("entity and owner required");
            dimension = dimension == null ? "" : dimension;
        }

        public Bond withPosition(String dimension, int x, int y, int z, boolean saddled, long now) {
            return new Bond(entityUuid, owner, dimension, x, y, z, saddled, now);
        }
    }

    public enum MountDecision {
        RIDE,
        JUMP,
        DISMOUNT_AND_WALK,
        REFUSE
    }

    public record RideFacts(
            boolean tamed,
            boolean saddled,
            boolean companionOwnsBond,
            boolean inWater,
            boolean takingDamage,
            boolean ownerTooFar,
            int obstacleHeight,
            boolean riderHeadroom,
            boolean onGround,
            boolean stopped) {}

    private HorseBond() {}

    /** Replaces the single bond so reload/respawn never creates a duplicate. */
    public static List<Bond> adopt(List<Bond> current, Bond bond) {
        if (bond == null) throw new IllegalArgumentException("bond is required");
        return List.of(bond);
    }

    public static Optional<Bond> bond(List<Bond> bonds) {
        return bonds == null || bonds.isEmpty() ? Optional.empty() : Optional.of(bonds.getLast());
    }

    /** Real saddle accounting: returns the remaining inventory and whether the saddle was equipped. */
    public record SaddleResult(List<String> remaining, boolean equipped) {}

    public static SaddleResult useSaddle(List<String> carried, boolean alreadySaddled) {
        List<String> next = new java.util.ArrayList<>(carried == null ? List.of() : carried);
        if (alreadySaddled) return new SaddleResult(List.copyOf(next), true);
        for (int i = 0; i < next.size(); i++) {
            String item = next.get(i);
            if (item != null && item.toLowerCase(Locale.ROOT).contains("saddle")) {
                next.remove(i);
                return new SaddleResult(List.copyOf(next), true);
            }
        }
        return new SaddleResult(List.copyOf(next), false);
    }

    /** Picks one mounted action from bounded local facts; water, damage, stop and distance fall back on foot. */
    public static MountDecision decide(RideFacts facts) {
        if (facts == null || !facts.tamed() || !facts.saddled() || !facts.companionOwnsBond()) {
            return MountDecision.REFUSE;
        }
        if (facts.inWater() || facts.takingDamage() || facts.ownerTooFar() || facts.stopped()) {
            return MountDecision.DISMOUNT_AND_WALK;
        }
        if (facts.obstacleHeight() > 0) {
            if (facts.onGround()
                    && facts.obstacleHeight() <= 1
                    && facts.riderHeadroom()
                    && facts.obstacleHeight() < 2) {
                return MountDecision.JUMP;
            }
            return facts.obstacleHeight() > 1 ? MountDecision.DISMOUNT_AND_WALK : MountDecision.REFUSE;
        }
        return MountDecision.RIDE;
    }

    public static Optional<String> location(Bond bond) {
        if (bond == null) return Optional.empty();
        return Optional.of("horse at " + bond.x() + " " + bond.y() + " " + bond.z() + " in " + bond.dimension()
                + (bond.saddled() ? " (saddled)" : ""));
    }
}
