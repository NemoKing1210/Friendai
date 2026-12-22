package dev.friendai.features.instructions;

import com.google.gson.*;
import dev.friendai.foundation.persistence.StoreCodec;
import dev.friendai.foundation.persistence.UnsupportedStoreVersionException;
import java.util.*;
import java.util.function.UnaryOperator;

/** Versioned disk format; decoding enforces the same limits as writing. */
public final class SkillFile implements StoreCodec<SkillBook> {
    private static final Gson GSON = new GsonBuilder().create();
    private final SkillLimits limits;
    private final UnaryOperator<String> redact;
    private final InstructionSkill.Scope scope;

    public SkillFile(SkillLimits limits, UnaryOperator<String> redact, InstructionSkill.Scope scope) {
        this.limits = limits;
        this.redact = redact;
        this.scope = scope;
    }

    static final class Envelope {
        int version = 1;
        long revision, clockHighWater;
        List<InstructionSkill> skills = new ArrayList<>();
        Set<String> disabled = new TreeSet<>();
        List<Long> writes = new ArrayList<>();
        Map<String, Integer> outcomes = new LinkedHashMap<>();
    }

    @Override
    public SkillBook load(String json) {
        try {
            return decode(json);
        } catch (UnsupportedStoreVersionException e) {
            throw e;
        } catch (RuntimeException | StackOverflowError e) {
            throw new IllegalArgumentException("Invalid skill file.");
        }
    }

    private SkillBook decode(String json) {
        SkillBook book = new SkillBook(limits, redact, scope);
        if (json == null) return book;
        JsonObject raw = JsonParser.parseString(json).getAsJsonObject();
        // A newer file is unsupported and stays read-only; a missing or zero version is a truncated or hand-written
        // file, which is corruption and gets the normal backup-and-start-clean treatment.
        int version = raw.has("version") && raw.get("version").isJsonPrimitive()
                ? raw.get("version").getAsInt()
                : 0;
        if (version > 1) throw new UnsupportedStoreVersionException();
        if (version != 1) throw new IllegalArgumentException("Unsupported skill file version " + version);
        if (raw.has("skills"))
            for (var entry : raw.getAsJsonArray("skills")) {
                var row = entry.getAsJsonObject();
                for (String field : new String[] {"createdAt", "updatedAt"}) {
                    if (row.has(field) && row.getAsJsonPrimitive(field).isString())
                        row.addProperty(
                                field,
                                java.time.Instant.parse(row.get(field).getAsString())
                                        .toEpochMilli());
                }
            }
        Envelope file = GSON.fromJson(raw, Envelope.class);
        int max = scope == InstructionSkill.Scope.SERVER ? limits.serverCount() : limits.ownerCount();
        if (file.skills == null
                || file.skills.size() > max
                || file.disabled == null
                || file.disabled.size() > 128
                || file.writes == null
                || file.writes.size() > 60
                || file.outcomes == null
                || file.outcomes.size() > 128
                || file.revision < 0
                || file.clockHighWater < 0) throw new IllegalArgumentException("Invalid skill file.");
        long total = 0;
        for (InstructionSkill s : file.skills) {
            SkillText.validate(s.draft(), redact);
            if (s.scope() != scope
                    || s.source() == InstructionSkill.Source.BUILTIN
                    || s.author() == null
                    || book.records.putIfAbsent(s.id(), s) != null)
                throw new IllegalArgumentException("Invalid skill metadata.");
            total += SkillBook.textSize(s);
        }
        if (total > limits.totalChars()) throw new IllegalArgumentException("Skill file exceeds text limit.");
        for (String id : file.disabled)
            if (id == null || !id.matches("(?:builtin|server):[a-z0-9-]{1,80}"))
                throw new IllegalArgumentException("Invalid override.");
        for (Long t : file.writes) if (t == null || t < 0) throw new IllegalArgumentException("Invalid write ledger.");
        for (var e : file.outcomes.entrySet())
            if (e.getKey() == null
                    || e.getKey().length() > 120
                    || e.getValue() == null
                    || e.getValue() < 0
                    || e.getValue() > 2) throw new IllegalArgumentException("Invalid outcome ledger.");
        book.disabled.addAll(file.disabled);
        book.writes.addAll(file.writes);
        book.outcomes.putAll(file.outcomes);
        book.clockHighWater = file.clockHighWater;
        book.revision = file.revision;
        return book;
    }

    @Override
    public String save(SkillBook book) {
        Envelope file = new Envelope();
        file.skills = book.snapshot();
        file.disabled = book.disabledIds();
        file.revision = book.revision();
        file.clockHighWater = book.clockHighWater;
        file.writes = List.copyOf(book.writes);
        file.outcomes = Map.copyOf(book.outcomes);
        JsonObject json = GSON.toJsonTree(file).getAsJsonObject();
        for (var entry : json.getAsJsonArray("skills")) {
            var row = entry.getAsJsonObject();
            for (String field : new String[] {"createdAt", "updatedAt"})
                row.addProperty(
                        field,
                        java.time.Instant.ofEpochMilli(row.get(field).getAsLong())
                                .toString());
        }
        return GSON.toJson(json);
    }

    @Override
    public long revision(SkillBook book) {
        return book.revision();
    }

    @Override
    public long maxBytes() {
        return SkillLimits.FILE_BYTES;
    }
}
