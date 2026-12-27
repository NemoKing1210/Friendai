package dev.friendai.features.inventory.minecraft.tool;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.execution.tool.SchemaBuilder;
import java.util.Locale;

/**
 * One documented contract for the target, item-selector and count arguments shared by world tools.
 *
 * <p><b>Target</b> ({@code target}): {@code self}, {@code me}, {@code place:<name>} or {@code x y z} (commas
 * accepted). The older {@code near} plus {@code x}/{@code y}/{@code z} form stays an alias; mixing the two is an
 * error so a call never silently picks one. Area tools additionally accept {@code box} with
 * {@code x1,y1,z1,x2,y2,z2} (object or comma string); bounds are inclusive and may be given in either corner order.
 *
 * <p><b>Item selector</b>: one {@code item}/{@code block}/{@code resource} id or {@code #tag}, a list of ids/tags
 * under {@code items}, or an {@code alternatives} list; {@code policy} is {@code any} (default, carried stock or
 * first candidate wins) or {@code all}. See {@link ItemSelectors}.
 *
 * <p><b>Count meaning</b>:
 * <ul>
 *   <li>{@code obtain_item}/{@code obtain_items}/{@code craft_item}: total to hold in the bag after the step for
 *       obtain, pieces still to craft for craft; optional {@code alternatives} are candidates for one member.
 *   <li>{@code give_items}/{@code store_items}/{@code transfer_items}: pieces to move, never more than carried.
 *   <li>{@code mine_blocks}/{@code fell_trees}/{@code fill_blocks}: pieces to act on; omitted means the whole area.
 *   <li>{@code keep} always names pieces left behind, and {@code all:true} means every matching piece.
 * </ul>
 */
public final class ToolContract {
    private ToolContract() {}

    /** Adds the canonical target arguments plus the legacy coordinate aliases. */
    public static SchemaBuilder targetSchema(SchemaBuilder builder) {
        return builder.string(
                        "target", "Where to work: self, me, place:<name>, or \"x y z\" (commas accepted); default self")
                .string("near", "Legacy alias of target: self, me or place:<name>")
                .integer("x", "Block X coordinate (legacy alias of target \"x y z\")")
                .integer("y", "Block Y coordinate (legend)")
                .integer("z", "Block Z coordinate (legend)");
    }

    /** Adds the canonical inclusive box argument. */
    public static SchemaBuilder boxSchema(SchemaBuilder builder) {
        return builder.string(
                "box", "Inclusive box: \"x1,y1,z1,x2,y2,z2\" or object with x1,y1,z1,x2,y2,z2; corners in any order");
    }

    /**
     * Converts a canonical {@code target} string into the legacy {@code near}/coordinate arguments the resolvers
     * read. Returns a copy; the input object is untouched. Mixing target with near or coordinates is refused.
     */
    public static JsonObject normalizeTarget(JsonObject args) {
        if (!args.has("target") || args.get("target").isJsonNull()) return args;
        if (args.has("near") || args.has("x") || args.has("y") || args.has("z")) {
            throw new IllegalArgumentException("give target or near/x,y,z, not both");
        }
        JsonElement raw = args.get("target");
        if (!raw.isJsonPrimitive() || !raw.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException("target must be self, me, place:<name> or \"x y z\"");
        }
        String text = raw.getAsString().strip();
        JsonObject copy = args.deepCopy();
        copy.remove("target");
        String lower = text.toLowerCase(Locale.ROOT);
        if (lower.equals("self") || lower.equals("me") || lower.startsWith("place:")) {
            copy.addProperty("near", text);
            return copy;
        }
        String[] parts = text.split("[\\s,]+");
        if (parts.length == 3) {
            try {
                copy.addProperty("x", Integer.parseInt(parts[0]));
                copy.addProperty("y", Integer.parseInt(parts[1]));
                copy.addProperty("z", Integer.parseInt(parts[2]));
                return copy;
            } catch (NumberFormatException ignored) {
                // fall through to the shared error
            }
        }
        throw new IllegalArgumentException("target must be self, me, place:<name> or \"x y z\"");
    }

    /** A parsed inclusive box. */
    public record Box(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        public boolean contains(int x, int y, int z) {
            return x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
        }

        public int volume() {
            long x = (long) maxX - minX + 1;
            long y = (long) maxY - minY + 1;
            long z = (long) maxZ - minZ + 1;
            return x * y * z > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) (x * y * z);
        }
    }

    /** Parses the canonical {@code box} argument, or returns null when absent. */
    public static Box parseBox(JsonObject args) {
        if (!args.has("box") || args.get("box").isJsonNull()) return null;
        JsonElement raw = args.get("box");
        int[] values = new int[6];
        if (raw.isJsonPrimitive() && raw.getAsJsonPrimitive().isString()) {
            String[] parts = raw.getAsString().strip().split("[\\s,]+");
            if (parts.length != 6) throw new IllegalArgumentException("box needs six integers: x1,y1,z1,x2,y2,z2");
            for (int i = 0; i < 6; i++) values[i] = parseInt(parts[i], "box");
        } else if (raw.isJsonObject()) {
            JsonObject box = raw.getAsJsonObject();
            String[] names = {"x1", "y1", "z1", "x2", "y2", "z2"};
            for (int i = 0; i < 6; i++) {
                if (!box.has(names[i]) || !box.get(names[i]).isJsonPrimitive()) {
                    throw new IllegalArgumentException("box object needs x1,y1,z1,x2,y2,z2");
                }
                try {
                    values[i] = box.get(names[i]).getAsInt();
                } catch (RuntimeException bad) {
                    throw new IllegalArgumentException("box needs integer " + names[i]);
                }
            }
        } else {
            throw new IllegalArgumentException("box must be \"x1,y1,z1,x2,y2,z2\" or an object with those fields");
        }
        return new Box(
                Math.min(values[0], values[3]),
                Math.min(values[1], values[4]),
                Math.min(values[2], values[5]),
                Math.max(values[0], values[3]),
                Math.max(values[1], values[4]),
                Math.max(values[2], values[5]));
    }

    private static int parseInt(String text, String field) {
        try {
            return Integer.parseInt(text.strip());
        } catch (NumberFormatException bad) {
            throw new IllegalArgumentException(field + " needs integers");
        }
    }

    /** A schema array item for one item selector: an item id or #tag. */
    public static JsonObject selectorItemSchema() {
        JsonObject item = new JsonObject();
        item.addProperty("type", "string");
        item.addProperty("description", "Item id or #tag");
        return item;
    }

    /** Parses a JSON argument that may be an object or a JSON-encoded object string. */
    public static JsonObject objectArg(JsonObject args, String name) {
        if (!args.has(name) || args.get(name).isJsonNull()) return null;
        JsonElement value = args.get(name);
        if (value.isJsonObject()) return value.getAsJsonObject();
        if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
            try {
                JsonElement parsed = JsonParser.parseString(value.getAsString());
                if (parsed.isJsonObject()) return parsed.getAsJsonObject();
            } catch (RuntimeException ignored) {
                // fall through
            }
        }
        throw new IllegalArgumentException(name + " must be a JSON object or a JSON object string");
    }
}
