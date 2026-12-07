package dev.friendai.features.inventory;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * JSON payload for a {@link DeliveredLedger}, embedded in the companion entity save. Bounded and versioned: a
 * document from another version, one larger than {@link #MAX_INPUT} or one with a malformed entry is rejected whole
 * rather than half-read, so a broken record never claims a delivery that did not happen.
 */
public final class DeliveredLedgerSave {
    public static final int VERSION = 1;
    static final int MAX_INPUT = 16 * 1024;

    private DeliveredLedgerSave() {}

    public static String encode(DeliveredLedger ledger) {
        JsonObject root = new JsonObject();
        root.addProperty("version", VERSION);
        JsonArray entries = new JsonArray();
        for (DeliveredLedger.Entry entry : ledger.entries()) {
            JsonObject e = new JsonObject();
            e.addProperty("item", entry.itemId());
            e.addProperty("count", entry.count());
            e.addProperty("tick", entry.tick());
            e.addProperty("drop", entry.drop().toString());
            e.addProperty("owner_before", entry.ownerBefore());
            entries.add(e);
        }
        root.add("entries", entries);
        return root.toString();
    }

    /** The ledger, or empty when the text is missing, from another version, oversized or malformed. */
    public static Optional<DeliveredLedger> decode(String saved) {
        if (saved == null || saved.isBlank() || saved.length() > MAX_INPUT) {
            return Optional.empty();
        }
        try {
            JsonObject root = JsonParser.parseString(saved).getAsJsonObject();
            if (!root.has("version")
                    || !root.get("version").isJsonPrimitive()
                    || root.get("version").getAsInt() != VERSION) {
                return Optional.empty();
            }
            if (!root.has("entries") || !root.get("entries").isJsonArray()) {
                return Optional.empty();
            }
            List<DeliveredLedger.Entry> entries = new ArrayList<>();
            for (JsonElement element : root.getAsJsonArray("entries")) {
                if (!element.isJsonObject()) {
                    return Optional.empty();
                }
                JsonObject e = element.getAsJsonObject();
                String item = e.get("item").getAsString();
                int count = e.get("count").getAsInt();
                long tick = e.get("tick").getAsLong();
                UUID drop = UUID.fromString(e.get("drop").getAsString());
                int ownerBefore = e.has("owner_before") ? e.get("owner_before").getAsInt() : 0;
                if (item.isBlank() || count <= 0 || tick < 0 || ownerBefore < 0) {
                    return Optional.empty();
                }
                entries.add(new DeliveredLedger.Entry(item, count, tick, drop, ownerBefore));
            }
            if (entries.size() > DeliveredLedger.MAX_REFERENCED_ENTRIES) {
                return Optional.empty();
            }
            return Optional.of(DeliveredLedger.restore(entries));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }
}
