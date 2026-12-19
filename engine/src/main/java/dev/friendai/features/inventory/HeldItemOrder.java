package dev.friendai.features.inventory;

import java.util.Optional;

/**
 * Pure "bring more like the item in my hand" sample: captures the live owner main-hand item id and showed count at
 * call time (bounded by the shown stack and max stack size), plans stock priority carried bag, then containers, then
 * nearby ground, and requires explicit confirmation before crafting or obtaining any shortfall. A changed/empty hand
 * or offline/out-of-range owner is refused with a typed reason.
 */
public final class HeldItemOrder {
    public static final int MAX_STACK = 64;

    public enum Refusal {
        EMPTY_HAND,
        OWNER_OFFLINE,
        OUT_OF_RANGE,
        INVALID_COUNT,
        STALE_HAND
    }

    public enum Source {
        CARRIED,
        CONTAINER,
        GROUND,
        CRAFT_OR_OBTAIN
    }

    public record Sample(String itemId, int shownCount, long capturedAtMillis) {
        public Sample {
            if (itemId == null || itemId.isBlank()) throw new IllegalArgumentException("item id required");
        }
    }

    public record Stock(int carried, int containers, int ground) {
        public Stock {
            carried = Math.max(0, carried);
            containers = Math.max(0, containers);
            ground = Math.max(0, ground);
        }
    }

    public record Plan(
            Sample sample,
            int desiredCount,
            int fromCarried,
            int fromContainers,
            int fromGround,
            int shortfall,
            boolean needsConfirmation,
            Source shortfallSource) {}

    public interface Result {
        record Planned(Plan plan) implements Result {}

        record Refused_(Refusal reason) implements Result {}
    }

    private HeldItemOrder() {}

    /** Reads the live hand values; never invents a count the owner did not show. */
    public static Result sample(
            String liveItemId, int liveStackCount, boolean ownerOnline, boolean ownerInRange, long nowMillis) {
        if (!ownerOnline) return new Result.Refused_(Refusal.OWNER_OFFLINE);
        if (!ownerInRange) return new Result.Refused_(Refusal.OUT_OF_RANGE);
        if (liveItemId == null || liveItemId.isBlank() || liveStackCount <= 0) {
            return new Result.Refused_(Refusal.EMPTY_HAND);
        }
        return new Result.Planned(new Plan(
                new Sample(liveItemId.strip(), Math.min(MAX_STACK, liveStackCount), nowMillis),
                Math.min(MAX_STACK, liveStackCount),
                0,
                0,
                0,
                Math.min(MAX_STACK, liveStackCount),
                true,
                Source.CRAFT_OR_OBTAIN));
    }

    /** Plans against real stock in carried/container/ground priority order; shortfall needs confirmation. */
    public static Result plan(Sample sample, int requestedCount, Stock stock, String liveHandItemId) {
        if (sample == null || stock == null) throw new IllegalArgumentException("sample and stock required");
        if (liveHandItemId == null || !liveHandItemId.strip().equals(sample.itemId())) {
            return new Result.Refused_(Refusal.STALE_HAND);
        }
        if (requestedCount <= 0) return new Result.Refused_(Refusal.INVALID_COUNT);
        int desired = Math.min(MAX_STACK, Math.min(requestedCount, sample.shownCount()));
        int remaining = desired;
        int carried = Math.min(remaining, stock.carried());
        remaining -= carried;
        int containers = Math.min(remaining, stock.containers());
        remaining -= containers;
        int ground = Math.min(remaining, stock.ground());
        remaining -= ground;
        Source source = remaining > 0 ? Source.CRAFT_OR_OBTAIN : null;
        return new Result.Planned(
                new Plan(sample, desired, carried, containers, ground, remaining, remaining > 0, source));
    }

    public static Optional<Refusal> refusal(Result result) {
        return result instanceof Result.Refused_(Refusal refusal) ? Optional.of(refusal) : Optional.empty();
    }
}
