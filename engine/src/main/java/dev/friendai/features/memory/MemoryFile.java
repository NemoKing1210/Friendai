package dev.friendai.features.memory;

import java.util.ArrayList;
import java.util.List;

/** Version-1 on-disk shape of memory facts and owner player records. */
public final class MemoryFile {
    public int nextId = 1;
    /** Next identity for a pending review proposal, persisted so an old id is never reused. */
    public int nextPendingId = 1;

    public List<PlayerEntry> players = new ArrayList<>();
    public List<FactEntry> facts = new ArrayList<>();
    public List<PendingEntry> pending = new ArrayList<>();
    public List<FoodRuleEntry> foodRules = new ArrayList<>();

    public static final class PlayerEntry {
        public String uuid;
        public String lastName;
        public boolean trusted;
        public long lastSeen;
        /** The language the owner writes in, learned from their messages; null on an old file or before it is known. */
        public String language;
    }

    /** One inferred fact waiting for the owner's review, with optional transcript source entry ids. */
    public static final class PendingEntry {
        public int id;
        public String category;
        public String text;
        public java.util.List<Long> sourceEntryIds = new java.util.ArrayList<>();
        public long createdAt;
    }

    /** One food the owner allowed or forbade; {@code allowed} false means an explicit ban. */
    public static final class FoodRuleEntry {
        public String item;
        public boolean allowed;
    }

    public static final class FactEntry {
        public int id;
        public String subject;
        public String category;
        public String text;
        public String authorUuid;
        public String authorName;
        public long createdAt;
        /** DIRECT or INFERRED; a file from before format 8 has no value and reads as DIRECT. */
        public String source;
        /** The id of the fact that superseded this one, or 0 while it is active; absent means active. */
        public int supersededBy;
    }
}
