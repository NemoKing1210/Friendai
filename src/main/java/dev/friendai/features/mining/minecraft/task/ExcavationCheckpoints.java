package dev.friendai.features.mining.minecraft.task;

import dev.friendai.features.mining.excavation.ExcavationDirection;
import dev.friendai.features.mining.excavation.ExcavationGeometry;
import dev.friendai.features.mining.excavation.ExcavationProgress;
import dev.friendai.features.mining.excavation.ExcavationShape;
import dev.friendai.features.mining.excavation.ExcavationSpec;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskState;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jetbrains.annotations.Nullable;

/**
 * Versioned checkpoint for {@link ExcavateTask}; the deterministic order is rebuilt from the spec. The trailing
 * fallback-descent counter is optional: a payload written before it existed stops at {@link #BASE_FIELDS} and reads
 * as zero descents, so an in-progress excavation survives that update instead of being rejected as unsupported.
 */
public final class ExcavationCheckpoints {
    private static final String VERSION = "v1";
    /** Fields of the original v1 payload, ending with the taken-item map. */
    private static final int BASE_FIELDS = 27;
    /** Current payload: the base fields plus the trailing fallback-descent counter. */
    private static final int FIELDS = 28;
    /** Payload with a block filter: the 28 fields plus block and comma-joined exclude labels. */
    private static final int FILTER_FIELDS = 30;

    private static final int MAX_HORIZONTAL = 30_000_000;
    private static final int MAX_VERTICAL = 2048;
    private static final int MAX_TAKEN_ENTRIES = 64;
    private static final int MAX_ITEM_ID_LENGTH = 128;

    private ExcavationCheckpoints() {}

    static String encode(ExcavateTask task) {
        ExcavationSpec spec = task.spec();
        ExcavationGeometry g = spec.geometry();
        StringBuilder text = new StringBuilder(VERSION);
        append(text, g.shape().name());
        append(text, g.direction() == null ? "-" : g.direction().name());
        append(text, g.x1()).append('|').append(g.y1()).append('|').append(g.z1());
        append(text, g.x2()).append('|').append(g.y2()).append('|').append(g.z2());
        append(text, g.length()).append('|').append(g.width()).append('|').append(g.height());
        append(text, g.branches()).append('|').append(g.spacing()).append('|').append(g.branchLength());
        append(text, spec.count());
        append(text, spec.untilItem() == null ? "-" : spec.untilItem());
        append(text, spec.untilCount());
        append(text, spec.collect())
                .append('|')
                .append(spec.containers())
                .append('|')
                .append(spec.allowLiquids());
        append(text, spec.requireTool()).append('|').append(spec.reserveDurability());
        append(text, task.nextIndex());
        append(text, task.progress().broken())
                .append('|')
                .append(task.progress().skipped());
        StringBuilder taken = new StringBuilder();
        int entries = 0;
        for (Map.Entry<String, Integer> entry : task.progress().taken().entrySet()) {
            if (entries++ >= 64) {
                break;
            }
            if (taken.length() > 0) {
                taken.append(',');
            }
            taken.append(entry.getKey()).append('=').append(entry.getValue());
        }
        text.append('|').append(taken);
        append(text, task.fallbackDescents());
        if (spec.hasFilter()) {
            append(text, spec.block());
            append(text, String.join(",", spec.exclude()));
        }
        return text.toString();
    }

    private static StringBuilder append(StringBuilder text, Object value) {
        return text.append('|').append(value);
    }

    public static Optional<Task> excavate(TaskState state, TaskContext context) {
        if (state == null || !"excavate".equals(state.type()) || state.data().isBlank()) {
            return Optional.empty();
        }
        try {
            String[] p = state.data().split("\\|", -1);
            if ((p.length != BASE_FIELDS && p.length != FIELDS && p.length != FILTER_FIELDS) || !VERSION.equals(p[0])) {
                return Optional.empty();
            }
            ExcavationShape shape = ExcavationShape.parse(p[1]).orElse(null);
            if (shape == null) {
                return Optional.empty();
            }
            ExcavationDirection direction =
                    "-".equals(p[2]) ? null : ExcavationDirection.parse(p[2]).orElse(null);
            if (!"-".equals(p[2]) && direction == null) {
                return Optional.empty();
            }
            ExcavationGeometry geometry = geometry(shape, direction, p);
            if (geometry == null) {
                return Optional.empty();
            }
            String untilItem = "-".equals(p[16]) ? null : p[16];
            String block = p.length == FILTER_FIELDS && !"-".equals(p[28]) ? p[28] : null;
            List<String> exclude =
                    p.length == FILTER_FIELDS && !p[29].isBlank() ? List.of(p[29].split(",", -1)) : List.of();
            ExcavationSpec spec = ExcavationSpec.of(
                            geometry,
                            intValue(p[15]),
                            untilItem,
                            intValue(p[17]),
                            Boolean.parseBoolean(p[18]),
                            Boolean.parseBoolean(p[19]),
                            Boolean.parseBoolean(p[20]),
                            Boolean.parseBoolean(p[21]),
                            intValue(p[22]),
                            block,
                            exclude)
                    .orElse(null);
            if (spec == null) {
                return Optional.empty();
            }
            ExcavationProgress progress = new ExcavationProgress();
            progress.restore(intValue(p[24]), intValue(p[25]), taken(p[26]));
            int fallbackDescents = p.length == FIELDS ? intValue(p[BASE_FIELDS]) : 0;
            return Optional.of(ExcavateTask.resume(spec, intValue(p[23]), progress, fallbackDescents));
        } catch (RuntimeException invalid) {
            return Optional.empty();
        }
    }

    /**
     * Rebuilds the geometry through its validating factory: a payload can name any numbers, and only a shape the
     * spec factories would accept may become a live excavation region.
     */
    private static @Nullable ExcavationGeometry geometry(
            ExcavationShape shape, ExcavationDirection direction, String[] p) {
        int x = horizontal(p[3]);
        int y = vertical(p[4]);
        int z = horizontal(p[5]);
        int x2 = horizontal(p[6]);
        int y2 = vertical(p[7]);
        int z2 = horizontal(p[8]);
        int length = intValue(p[9]);
        int width = intValue(p[10]);
        int height = intValue(p[11]);
        int branches = intValue(p[12]);
        int spacing = intValue(p[13]);
        int branchLength = intValue(p[14]);
        return switch (shape) {
            case BOX -> ExcavationGeometry.box(x, y, z, x2, y2, z2).orElse(null);
            case TUNNEL ->
                direction == null
                        ? null
                        : ExcavationGeometry.tunnel(direction, x, y, z, length, width, height)
                                .orElse(null);
            case STAIR ->
                direction == null
                        ? null
                        : ExcavationGeometry.stair(direction, x, y, z, length, width, height)
                                .orElse(null);
            case SHAFT ->
                direction == null
                        ? null
                        : ExcavationGeometry.shaft(direction, x, y, z, length, width, height)
                                .orElse(null);
            case STRIP ->
                direction == null
                        ? null
                        : ExcavationGeometry.strip(
                                        direction, x, y, z, length, width, height, branches, spacing, branchLength)
                                .orElse(null);
        };
    }

    private static Map<String, Integer> taken(String text) {
        Map<String, Integer> taken = new LinkedHashMap<>();
        if (text.isBlank()) {
            return taken;
        }
        for (String part : text.split(",")) {
            int equals = part.lastIndexOf('=');
            if (equals <= 0 || equals == part.length() - 1 || equals > MAX_ITEM_ID_LENGTH) {
                throw new IllegalArgumentException("bad taken entry");
            }
            if (taken.size() >= MAX_TAKEN_ENTRIES) {
                throw new IllegalArgumentException("too many taken entries");
            }
            int count = intValue(part.substring(equals + 1));
            if (count <= 0) {
                throw new IllegalArgumentException("bad taken count");
            }
            taken.put(part.substring(0, equals), count);
        }
        return taken;
    }

    private static int horizontal(String value) {
        int parsed = intValue(value);
        if (parsed < -MAX_HORIZONTAL || parsed > MAX_HORIZONTAL) {
            throw new IllegalArgumentException("coordinate out of range");
        }
        return parsed;
    }

    private static int vertical(String value) {
        int parsed = intValue(value);
        if (parsed < -MAX_VERTICAL || parsed > MAX_VERTICAL) {
            throw new IllegalArgumentException("coordinate out of range");
        }
        return parsed;
    }

    private static int intValue(String value) {
        return Integer.parseInt(value);
    }
}
