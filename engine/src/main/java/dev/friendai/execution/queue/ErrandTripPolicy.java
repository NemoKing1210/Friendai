package dev.friendai.execution.queue;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Bounded policy that combines compatible nearby errands into one trip. Errands stay separate jobs with their own
 * identity and receipts; the policy only chooses a shared visiting order when the combined walking distance is lower
 * than running each errand from the same start independently and deadlines remain satisfiable.
 */
public final class ErrandTripPolicy {
    /** The largest errand set one comparison considers, so planning stays a constant small search. */
    public static final int MAX_ERRANDS = 4;
    /** Consecutive errand sites farther apart than this are separate trips, not one local run. */
    public static final double MAX_LEG_BLOCKS = 32.0;
    /** A combination must save at least this much walking to be worth ordering as a trip. */
    public static final double MIN_SAVING_BLOCKS = 1.0;
    /** A conservative walking cost used only to reject an ordering that would miss a known deadline. */
    public static final int TICKS_PER_BLOCK = 5;

    public enum Kind {
        PICKUP,
        DROP_OFF
    }

    /** One ready errand at its destination site. Ineligible errands never join a trip and stay independent work. */
    public record Errand(
            long jobId,
            Kind kind,
            double x,
            double y,
            double z,
            int priority,
            long order,
            long deadlineTick,
            boolean eligible) {
        public Errand {
            kind = kind == null ? Kind.PICKUP : kind;
        }
    }

    /** The chosen job order and the walking comparison that justified it. */
    public record Trip(List<Long> jobIds, double separateBlocks, double combinedBlocks) {
        public Trip {
            jobIds = jobIds == null ? List.of() : List.copyOf(jobIds);
        }

        public long firstJobId() {
            return jobIds.isEmpty() ? 0L : jobIds.getFirst();
        }

        public double savingBlocks() {
            return separateBlocks - combinedBlocks;
        }
    }

    private ErrandTripPolicy() {}

    /**
     * Chooses the best shared visiting order for these errands, or empty when no compatible trip saves travel.
     * Only errands of the highest priority present are compared, and each ordering must reach every positive deadline
     * within a conservative walking estimate.
     */
    public static Optional<Trip> plan(double startX, double startY, double startZ, List<Errand> errands, long now) {
        if (errands == null || errands.isEmpty()) return Optional.empty();
        List<Errand> eligible = errands.stream()
                .filter(errand -> errand != null && errand.eligible())
                .sorted(Comparator.comparingInt(Errand::priority).reversed().thenComparingLong(Errand::order))
                .limit(MAX_ERRANDS)
                .toList();
        if (eligible.size() < 2) return Optional.empty();
        int priority = eligible.getFirst().priority();
        List<Errand> group = eligible.stream()
                .filter(errand -> errand.priority() == priority)
                .toList();
        if (group.size() < 2) return Optional.empty();
        double separate = 0.0;
        for (Errand errand : group) {
            separate += distance(startX, startY, startZ, errand.x(), errand.y(), errand.z());
        }
        List<List<Errand>> orders = new ArrayList<>();
        permute(group, new ArrayList<>(), new boolean[group.size()], orders);
        Trip best = null;
        for (List<Errand> order : orders) {
            double x = startX;
            double y = startY;
            double z = startZ;
            double travelled = 0.0;
            boolean valid = true;
            for (Errand errand : order) {
                double leg = distance(x, y, z, errand.x(), errand.y(), errand.z());
                if (leg > MAX_LEG_BLOCKS) {
                    valid = false;
                    break;
                }
                travelled += leg;
                if (errand.deadlineTick() > 0 && now >= 0) {
                    long arrival = now + Math.round(travelled * TICKS_PER_BLOCK);
                    if (arrival > errand.deadlineTick()) {
                        valid = false;
                        break;
                    }
                }
                x = errand.x();
                y = errand.y();
                z = errand.z();
            }
            if (!valid || separate - travelled < MIN_SAVING_BLOCKS) continue;
            if (best == null || travelled < best.combinedBlocks() - 1.0e-6) {
                best = new Trip(order.stream().map(Errand::jobId).toList(), separate, travelled);
            }
        }
        return Optional.ofNullable(best);
    }

    private static void permute(List<Errand> source, List<Errand> prefix, boolean[] used, List<List<Errand>> out) {
        if (prefix.size() == source.size()) {
            out.add(List.copyOf(prefix));
            return;
        }
        for (int i = 0; i < source.size(); i++) {
            if (used[i]) continue;
            used[i] = true;
            prefix.add(source.get(i));
            permute(source, prefix, used, out);
            prefix.removeLast();
            used[i] = false;
        }
    }

    private static double distance(double ax, double ay, double az, double bx, double by, double bz) {
        double dx = ax - bx;
        double dy = ay - by;
        double dz = az - bz;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }
}
