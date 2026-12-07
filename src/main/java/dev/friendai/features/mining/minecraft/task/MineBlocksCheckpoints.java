package dev.friendai.features.mining.minecraft.task;

import dev.friendai.features.mining.minecraft.mining.BlockFilter;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskState;
import dev.friendai.task.inventory.ItemMatcher;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;

/**
 * Versioned, bounded checkpoint for a {@link MineBlocksTask}. A count-mining job that already broke blocks cannot be
 * rebuilt from its call: the request asks for a number of blocks, so a replay would break the whole count twice. The
 * payload carries the request and the two counters, and a resumed job mines only what it still owes.
 *
 * <p>The readers here are what a test in another package asserts on: the payload is the job's own position in the
 * order, so a round trip is checked against the fields it claims to carry.
 */
public final class MineBlocksCheckpoints {
    private static final String VERSION = "v1";
    private static final int FIELDS = 17;
    private static final int MAX_EXCLUDES = 8;
    private static final int MAX_COUNT = 4096;
    private static final int MAX_RADIUS = 128;
    private static final int MAX_COORDINATE = 30_000_000;

    private MineBlocksCheckpoints() {}

    static String encode(MineBlocksTask task) {
        if (task.untilMatcher() != null && task.untilCount() < 1) {
            return null;
        }
        BlockFilter filter = task.filter();
        List<String> excludes = filter.excludeLabels();
        if (excludes.size() > MAX_EXCLUDES) {
            return null;
        }
        BlockPos origin = task.explicitOrigin();
        StringBuilder text = new StringBuilder(VERSION);
        append(text, filter.includeLabel());
        append(text, String.join(";", excludes));
        append(text, task.requestedCount());
        append(text, task.searchRadius());
        append(text, origin == null ? "" : Integer.toString(origin.getX()));
        append(text, origin == null ? "" : Integer.toString(origin.getY()));
        append(text, origin == null ? "" : Integer.toString(origin.getZ()));
        append(text, task.originIsPlace());
        append(text, task.collects());
        append(text, task.placedOnly());
        append(text, task.requiresTool());
        append(text, task.untilMatcher() == null ? "" : task.untilMatcher().label());
        append(text, task.untilCount());
        append(text, task.allNearbyMode());
        append(text, task.minedBlocks());
        append(text, task.untilTakenItems());
        return text.toString();
    }

    private static StringBuilder append(StringBuilder text, Object value) {
        return text.append('|').append(value);
    }

    public static Optional<Task> mine(TaskState state, TaskContext context) {
        if (state == null
                || !MineBlocksTask.TYPE.equals(state.type())
                || state.data().isBlank()) {
            return Optional.empty();
        }
        try {
            String[] p = state.data().split("\\|", -1);
            if (p.length != FIELDS || !VERSION.equals(p[0])) {
                return Optional.empty();
            }
            BlockFilter filter = BlockFilter.parse(p[1], excludes(p[2])).orElse(null);
            if (filter == null) {
                return Optional.empty();
            }
            int count = bounded(p[3], 1, MAX_COUNT);
            int radius = bounded(p[4], 1, MAX_RADIUS);
            boolean hasCoordinates = !(p[5].isEmpty() && p[6].isEmpty() && p[7].isEmpty());
            boolean hasAllCoordinates = !p[5].isEmpty() && !p[6].isEmpty() && !p[7].isEmpty();
            if (hasCoordinates != hasAllCoordinates) {
                return Optional.empty();
            }
            BlockPos origin = hasCoordinates ? origin(p[5], p[6], p[7]) : null;
            ItemMatcher until =
                    p[12].isEmpty() ? null : ItemMatcher.parse(p[12]).orElse(null);
            if (!p[12].isEmpty() && until == null) {
                return Optional.empty();
            }
            int untilCount = bounded(p[13], 0, MAX_COUNT);
            if ((until == null) != (untilCount == 0)) {
                return Optional.empty();
            }
            int mined = bounded(p[15], 0, count);
            int untilTaken = bounded(p[16], 0, untilCount);
            return Optional.of(MineBlocksTask.resumed(
                    filter,
                    count,
                    radius,
                    origin,
                    Boolean.parseBoolean(p[9]),
                    Boolean.parseBoolean(p[10]),
                    Boolean.parseBoolean(p[11]),
                    until,
                    untilCount,
                    Boolean.parseBoolean(p[8]),
                    Boolean.parseBoolean(p[14]),
                    mined,
                    untilTaken));
        } catch (RuntimeException invalid) {
            return Optional.empty();
        }
    }

    /** The request a restored job carries, for a test that checks a round trip field by field. */
    public record Request(
            String include,
            List<String> excludes,
            int count,
            int radius,
            BlockPos origin,
            boolean originIsPlace,
            boolean collect,
            boolean placedOnly,
            boolean requireTool,
            String untilItem,
            int untilCount,
            boolean allNearby,
            int mined,
            int untilTaken) {}

    /** The request and counters a restored job carries; empty when the payload is not this job's position. */
    public static Optional<Request> request(TaskState state) {
        return mine(state, null)
                .filter(MineBlocksTask.class::isInstance)
                .map(MineBlocksTask.class::cast)
                .map(task -> new Request(
                        task.filter().includeLabel(),
                        task.filter().excludeLabels(),
                        task.requestedCount(),
                        task.searchRadius(),
                        task.explicitOrigin(),
                        task.originIsPlace(),
                        task.collects(),
                        task.placedOnly(),
                        task.requiresTool(),
                        task.untilMatcher() == null ? null : task.untilMatcher().label(),
                        task.untilCount(),
                        task.allNearbyMode(),
                        task.minedBlocks(),
                        task.untilTakenItems()));
    }

    private static List<String> excludes(String text) {
        if (text.isBlank()) {
            return List.of();
        }
        List<String> excludes = new ArrayList<>();
        for (String part : text.split(";", -1)) {
            if (part.isBlank() || excludes.size() >= MAX_EXCLUDES) {
                throw new IllegalArgumentException("bad exclude list");
            }
            excludes.add(part);
        }
        return excludes;
    }

    private static BlockPos origin(String x, String y, String z) {
        return new BlockPos(
                bounded(x, -MAX_COORDINATE, MAX_COORDINATE),
                bounded(y, -2048, 2048),
                bounded(z, -MAX_COORDINATE, MAX_COORDINATE));
    }

    private static int bounded(String value, int min, int max) {
        int parsed = Integer.parseInt(value);
        if (parsed < min || parsed > max) {
            throw new IllegalArgumentException("value out of range: " + value);
        }
        return parsed;
    }
}
