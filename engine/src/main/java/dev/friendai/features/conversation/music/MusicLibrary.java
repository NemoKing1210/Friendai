package dev.friendai.features.conversation.music;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Pure music-library rules for a campfire evening: mood number 0-999 leading an OGG filename, a title derived only
 * from the filename, bounded folder scanning, duplicate rejection and next/mood/vanilla track selection without a
 * repeat until the list wraps. Bundled track names are supplied by the wrapper; no title is invented.
 */
public final class MusicLibrary {
    public static final int MAX_TRACKS = 128;
    public static final int MAX_MOOD = 999;
    public static final String VANILLA = "vanilla";

    public record Track(String path, String title, int mood) {
        public Track {
            path = path == null ? "" : path;
            title = title == null ? "" : title.strip();
            mood = Math.max(0, Math.min(MAX_MOOD, mood));
        }
    }

    public record Selection(Track track, int nextIndex, boolean ended) {}

    private MusicLibrary() {}

    /** Parses one filename: leading 0-999 mood number, else mood 0; title keeps the remaining filename stem. */
    public static Optional<Track> parse(String path) {
        if (path == null) return Optional.empty();
        String clean = path.replace('\\', '/').strip();
        if (clean.isEmpty() || !clean.toLowerCase(Locale.ROOT).endsWith(".ogg")) return Optional.empty();
        if (clean.contains("..") || clean.startsWith("/")) return Optional.empty();
        String file = clean.substring(clean.lastIndexOf('/') + 1);
        String stem = file.substring(0, file.length() - 4).strip();
        if (stem.isEmpty()) return Optional.empty();
        int mood = 0;
        String title = stem;
        java.util.regex.Matcher matcher =
                java.util.regex.Pattern.compile("^(\\d{1,3})[ _.-]+(.+)$").matcher(stem);
        if (matcher.matches()) {
            int parsed = Integer.parseInt(matcher.group(1));
            if (parsed <= MAX_MOOD) {
                mood = parsed;
                title = matcher.group(2).replace('_', ' ').strip();
            }
        }
        return Optional.of(new Track(clean, title.isEmpty() ? stem : title, mood));
    }

    /** Builds a bounded sorted library from candidate paths, dropping duplicates and malformed files. */
    public static List<Track> scan(List<String> paths) {
        if (paths == null) return List.of();
        List<Track> tracks = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (String path : paths) {
            if (tracks.size() >= MAX_TRACKS) break;
            parse(path).ifPresent(track -> {
                if (seen.add(track.path().toLowerCase(Locale.ROOT))) tracks.add(track);
            });
        }
        tracks.sort(
                Comparator.comparingInt(Track::mood).thenComparing(Track::title).thenComparing(Track::path));
        return List.copyOf(tracks);
    }

    /** Picks the next track by mood direction, "another"/next, or vanilla; a repeat waits until the list wraps. */
    public static Optional<Selection> select(List<Track> tracks, int currentIndex, String request) {
        if (tracks == null || tracks.isEmpty()) return Optional.empty();
        String mood = request == null ? "another" : request.strip().toLowerCase(Locale.ROOT);
        if (VANILLA.equals(mood)) return Optional.empty();
        int size = tracks.size();
        int current = Math.floorMod(currentIndex, size);
        if ("sadder".equals(mood)) {
            int best = -1;
            for (int index = 0; index < size; index++) {
                if (index != current
                        && tracks.get(index).mood() < tracks.get(current).mood()
                        && (best < 0
                                || tracks.get(index).mood() > tracks.get(best).mood())) best = index;
            }
            return best < 0 ? Optional.empty() : Optional.of(new Selection(tracks.get(best), best, false));
        }
        if ("happier".equals(mood)) {
            int best = -1;
            for (int index = 0; index < size; index++) {
                if (index != current
                        && tracks.get(index).mood() > tracks.get(current).mood()
                        && (best < 0
                                || tracks.get(index).mood() < tracks.get(best).mood())) best = index;
            }
            return best < 0 ? Optional.empty() : Optional.of(new Selection(tracks.get(best), best, false));
        }
        int next = Math.floorMod(currentIndex + 1, size);
        return Optional.of(new Selection(tracks.get(next), next, next == 0 && currentIndex >= 0));
    }
}
