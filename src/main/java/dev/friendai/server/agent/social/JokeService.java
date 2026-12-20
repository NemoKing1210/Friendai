package dev.friendai.server.agent.social;

import dev.friendai.FriendaiMod;
import dev.friendai.features.social.JokeBank;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Loads the server's bounded joke/anecdote bank: classpath built-ins plus the user-editable
 * {@code config/friendai/jokes.txt}. A missing user file falls back to the built-ins; a read error or an oversized
 * file keeps the last good set. File I/O stays here and the pure parser/selector lives in {@link JokeBank}.
 */
public final class JokeService {
    public static final String RESOURCE = "/assets/friendai/jokes.txt";
    private static final long CHECK_INTERVAL_MILLIS = 1_000L;

    public record Load(
            int total,
            int userEntries,
            int skippedInvalid,
            int skippedDuplicate,
            boolean retainedPrevious,
            boolean failed) {}

    private final Path userFile;
    private final List<JokeBank.Entry> builtIns;
    private List<JokeBank.Entry> entries = List.of();
    private Load lastLoad = new Load(0, 0, 0, 0, false, false);
    private long lastModified = Long.MIN_VALUE;
    private long lastSize = Long.MIN_VALUE;
    private boolean lastExisted;
    private long lastCheckMillis;

    public JokeService(Path configDir) {
        this(configDir, readBuiltIns());
    }

    JokeService(Path configDir, String builtInBody) {
        this.userFile = configDir.resolve("friendai").resolve("jokes.txt");
        JokeBank.LoadResult parsed = JokeBank.parse(builtInBody, null);
        this.builtIns = parsed.entries();
        this.entries = builtIns;
        this.lastLoad = new Load(builtIns.size(), 0, parsed.skippedInvalid(), parsed.skippedDuplicate(), false, false);
        reload();
    }

    private static String readBuiltIns() {
        try (InputStream stream = JokeService.class.getResourceAsStream(RESOURCE)) {
            if (stream == null) return "";
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException unavailable) {
            FriendaiMod.LOGGER.warn("Built-in joke stories could not be read: {}", unavailable.getMessage());
            return "";
        }
    }

    public Path userFile() {
        return userFile;
    }

    public List<JokeBank.Entry> entries() {
        return entries;
    }

    public Load lastLoad() {
        return lastLoad;
    }

    /** Re-reads the user file when its size or modification time changed since the last check. */
    public void reloadIfChanged(long nowMillis) {
        if (nowMillis - lastCheckMillis < CHECK_INTERVAL_MILLIS) return;
        lastCheckMillis = nowMillis;
        try {
            boolean exists = Files.isRegularFile(userFile);
            long modified = exists ? Files.getLastModifiedTime(userFile).toMillis() : -1L;
            long size = exists ? Files.size(userFile) : -1L;
            if (exists == lastExisted && modified == lastModified && size == lastSize) return;
        } catch (IOException unreadable) {
            // Fall through to reload, which also records the failure and keeps the last good stories.
        }
        reload();
    }

    /** Forces a fresh read of the user file; failures keep the previous good set. */
    public void reload() {
        boolean exists;
        long modified;
        long size;
        try {
            exists = Files.isRegularFile(userFile);
            modified = exists ? Files.getLastModifiedTime(userFile).toMillis() : -1L;
            size = exists ? Files.size(userFile) : -1L;
        } catch (IOException unreadable) {
            lastLoad = new Load(entries.size(), lastLoad.userEntries(), 0, 0, true, true);
            FriendaiMod.LOGGER.warn("Joke file could not be stat-ed; keeping {} stories", entries.size());
            return;
        }
        lastExisted = exists;
        lastModified = modified;
        lastSize = size;
        if (!exists) {
            entries = builtIns;
            lastLoad = new Load(builtIns.size(), 0, 0, 0, false, false);
            return;
        }
        if (size < 0 || size > JokeBank.MAX_FILE_BYTES) {
            lastLoad = new Load(entries.size(), lastLoad.userEntries(), 0, 0, true, true);
            FriendaiMod.LOGGER.warn(
                    "Joke file {} is larger than {} bytes; keeping {} stories",
                    userFile,
                    JokeBank.MAX_FILE_BYTES,
                    entries.size());
            return;
        }
        String body;
        try {
            body = Files.readString(userFile, StandardCharsets.UTF_8);
        } catch (IOException unreadable) {
            lastLoad = new Load(entries.size(), lastLoad.userEntries(), 0, 0, true, true);
            FriendaiMod.LOGGER.warn("Joke file could not be read; keeping {} stories", entries.size());
            return;
        }
        JokeBank.LoadResult result = JokeBank.parse(body, builtIns);
        if (result.retainedPrevious()) {
            lastLoad = new Load(entries.size(), lastLoad.userEntries(), 0, 0, true, true);
            return;
        }
        List<JokeBank.Entry> combined = new java.util.ArrayList<>(builtIns);
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (JokeBank.Entry entry : builtIns) {
            seen.add(entry.text().toLowerCase(java.util.Locale.ROOT).replaceAll("\\s+", " "));
        }
        int duplicates = result.skippedDuplicate();
        for (JokeBank.Entry entry : result.entries()) {
            String key = entry.text().toLowerCase(java.util.Locale.ROOT).replaceAll("\\s+", " ");
            if (seen.add(key)) combined.add(entry);
            else duplicates++;
        }
        entries = List.copyOf(combined);
        int userEntries = Math.max(0, entries.size() - builtIns.size());
        lastLoad = new Load(entries.size(), userEntries, result.skippedInvalid(), duplicates, false, false);
        FriendaiMod.LOGGER.info(
                "Joke bank loaded: {} stories ({} user, {} invalid, {} duplicate skipped)",
                entries.size(),
                userEntries,
                result.skippedInvalid(),
                duplicates);
    }

    public java.util.Optional<JokeBank.Selection> choose(
            JokeBank.History history, String context, long nowMillis, long minGapMillis, boolean quietEligible) {
        return JokeBank.choose(entries, history, context, nowMillis, minGapMillis, quietEligible);
    }
}
