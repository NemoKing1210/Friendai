package dev.friendai.features.construction.blueprint;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The saved-blueprint file format, independent of the compact LLM format:
 * {@code {"name":"...","size":[w,h,d],"blocks":[[x,y,z,"state"],...]}}.
 */
public final class BlueprintJson {
    private BlueprintJson() {}

    public static String toJson(Blueprint blueprint) {
        JsonObject root = new JsonObject();
        root.addProperty("name", blueprint.name());
        JsonArray size = new JsonArray();
        size.add(blueprint.width());
        size.add(blueprint.height());
        size.add(blueprint.depth());
        root.add("size", size);
        JsonArray blocks = new JsonArray();
        for (BlockSpec spec : blueprint.blocks()) {
            JsonArray entry = new JsonArray();
            entry.add(spec.x());
            entry.add(spec.y());
            entry.add(spec.z());
            entry.add(spec.state());
            blocks.add(entry);
        }
        root.add("blocks", blocks);
        return root.toString();
    }

    public static Optional<Blueprint> fromJson(String json) {
        try {
            JsonElement element = JsonParser.parseString(json);
            if (!element.isJsonObject()) {
                return Optional.empty();
            }
            JsonObject root = element.getAsJsonObject();
            if (!root.has("name") || !root.has("size") || !root.has("blocks")) {
                return Optional.empty();
            }
            JsonArray size = root.getAsJsonArray("size");
            if (size.size() != 3) {
                return Optional.empty();
            }
            int width = size.get(0).getAsInt();
            int height = size.get(1).getAsInt();
            int depth = size.get(2).getAsInt();
            // Persisted blueprints are read back from disk and from another player's file: an unbounded size or block
            // list would allocate whatever the document asked for before anything validated it.
            if (width < 1
                    || height < 1
                    || depth < 1
                    || width > Blueprint.MAX_SIZE
                    || height > Blueprint.MAX_SIZE
                    || depth > Blueprint.MAX_SIZE) {
                return Optional.empty();
            }
            JsonArray blocks = root.getAsJsonArray("blocks");
            if (blocks.size() > Blueprint.MAX_BLOCKS) {
                return Optional.empty();
            }
            List<BlockSpec> specs = new ArrayList<>(blocks.size());
            for (JsonElement block : blocks) {
                JsonArray entry = block.getAsJsonArray();
                if (entry.size() != 4) {
                    return Optional.empty();
                }
                int x = entry.get(0).getAsInt();
                int y = entry.get(1).getAsInt();
                int z = entry.get(2).getAsInt();
                if (x < 0 || y < 0 || z < 0 || x >= width || y >= height || z >= depth) {
                    return Optional.empty();
                }
                specs.add(new BlockSpec(x, y, z, entry.get(3).getAsString()));
            }
            return Optional.of(new Blueprint(root.get("name").getAsString(), width, height, depth, specs));
        } catch (RuntimeException malformed) {
            return Optional.empty();
        }
    }
}
