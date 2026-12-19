package dev.friendai.server.agent.perception;

import dev.friendai.agent.perception.TeammateView;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.foundation.companion.CompanionId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.server.MinecraftServer;

/**
 * The other companions of the observing body's owner, as far as this body can see them.
 *
 * <p>Only already-loaded bodies of the same owner in the same dimension are collected, so the lookup is one owner
 * index and never a world or registry scan. The result is cached for a short tick window: two perception requests in
 * the same second (the menu and the {@code perceive} tool) read one observation, and a body that walks away is
 * refreshed on the next window rather than on every tick.
 *
 * <p>A teammate's own work text never enters this view. A sibling's conversation and order belong to that sibling;
 * the observer only learns that it exists, how far away it is and the coarse kind of thing it is doing.
 */
@FunctionalInterface
public interface TeammateSource {

    /** How many candidates one observation considers before the visible list is bounded to eight. */
    int MAX_CANDIDATES = 16;
    /** How many game ticks one observation stays usable; short enough to follow a body that walks off. */
    long CACHE_TICKS = 20;

    /** The teammates of {@code observer} in its own dimension, unbounded to the source; the snapshot bounds them. */
    List<TeammateView> near(CompanionEntity observer);

    /**
     * Reads the owner's loaded siblings through the world's companion index. The returned source is shared so its
     * {@link #CACHE_TICKS}-tick observation window is reused across perception contexts instead of being restarted
     * on every call; the cache is keyed weakly by observing body.
     */
    static TeammateSource managers() {
        return Shared.MANAGERS;
    }

    /** Lazily built shared default source; its cache lives as long as the observing bodies do. */
    final class Shared {
        private static final TeammateSource MANAGERS = new Caching(new ManagerSource());

        private Shared() {}
    }

    /** A fixed answer, for tests and for a world with no companion index. */
    static TeammateSource fixed(List<TeammateView> teammates) {
        List<TeammateView> copy = List.copyOf(teammates);
        return ignored -> copy;
    }

    /** The owner's loaded siblings, in the same dimension, nearest first, considered at most {@link #MAX_CANDIDATES}. */
    final class ManagerSource implements TeammateSource {
        @Override
        public List<TeammateView> near(CompanionEntity observer) {
            MinecraftServer server =
                    observer.level() == null ? null : observer.level().getServer();
            if (server == null || observer.level() == null) {
                return List.of();
            }
            CompanionManager manager = CompanionManager.get(server);
            var owner = observer.ownerUuid();
            if (owner == null) {
                return List.of();
            }
            CompanionId self = observer.companionId().orElse(null);
            if (self == null) {
                return List.of();
            }
            long tick = observer.level().getGameTime();
            CompanionId leader = manager.roster().roster().primaryId(owner).orElse(null);
            List<TeammateView> found = new ArrayList<>();
            for (CompanionEntity body : manager.loadedForOwner(owner)) {
                if (body == observer || !body.isAlive() || body.isRemoved() || body.level() != observer.level()) {
                    continue;
                }
                if (body.companionId().filter(known -> known.equals(self)).isPresent()) {
                    // The provisional legacy identity can name the observer itself before its body is registered.
                    continue;
                }
                if (body.getUUID() == observer.getUUID()) {
                    continue;
                }
                CompanionId id = body.companionId().orElse(null);
                if (id == null) {
                    continue;
                }
                found.add(new TeammateView(
                        id,
                        body.getName().getString(),
                        Math.sqrt(body.distanceToSqr(observer)),
                        activityOf(body),
                        tick,
                        id.equals(leader),
                        jobOf(body),
                        blockerOf(body)));
            }
            // Nearest first, and bounded: a body standing next to ten siblings still reads the eight closest.
            found.sort(java.util.Comparator.comparingDouble(TeammateView::distance));
            return found.size() <= MAX_CANDIDATES ? found : found.subList(0, MAX_CANDIDATES);
        }

        /** A coarse word, never the sibling's queue text: what a companion may know about another's work. */
        private static String activityOf(CompanionEntity body) {
            if (!body.isAlive()) {
                return "down";
            }
            var coordinator = body.executionCoordinator();
            if (coordinator.paused()) {
                return "paused";
            }
            return coordinator.hasWork() ? "working" : "idle";
        }

        /** The public team job currently running; an unrelated private order never enters this view. */
        private static String jobOf(CompanionEntity body) {
            if (!body.isAlive()) return "";
            for (var job : body.executionCoordinator().queue().jobs()) {
                if (!dev.friendai.execution.queue.JobQueue.terminal(job)
                        && !job.team().isBlank()) {
                    return job.tool().replace('_', ' ');
                }
            }
            return "";
        }

        /** A bounded hold or waiting reason already exposed on the coordination envelope. */
        private static String blockerOf(CompanionEntity body) {
            if (!body.isAlive()) return "";
            String reason = body.executionCoordinator().holdReason();
            return reason == null ? "" : reason.replace('_', ' ');
        }
    }

    /** Holds one observation per observing body for {@link #CACHE_TICKS}. */
    final class Caching implements TeammateSource {
        private record Cached(long expiresAtTick, List<TeammateView> teammates) {}

        private final TeammateSource delegate;
        private final Map<CompanionEntity, Cached> cache = new WeakHashMap<>();

        public Caching(TeammateSource delegate) {
            this.delegate = delegate;
        }

        @Override
        public List<TeammateView> near(CompanionEntity observer) {
            long tick = observer.level() == null ? 0L : observer.level().getGameTime();
            Cached cached = cache.get(observer);
            if (cached != null && tick < cached.expiresAtTick() && tick >= cached.expiresAtTick() - CACHE_TICKS) {
                return cached.teammates();
            }
            List<TeammateView> fresh = delegate.near(observer);
            cache.put(observer, new Cached(tick + CACHE_TICKS, fresh));
            return fresh;
        }
    }
}
