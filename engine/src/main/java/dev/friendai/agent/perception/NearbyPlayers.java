package dev.friendai.agent.perception;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Nearby players with their name and relationship to the companion, rendered as one bounded prompt line. Pure data
 * and text: the adapter supplies already-visible players and this class decides the wording, order and caps.
 */
public final class NearbyPlayers {
    /** Most players named on one line; the rest is a remainder count. */
    public static final int MAX_PLAYERS = 5;

    /** Hard character cap for the whole line. */
    public static final int MAX_TEXT = 240;

    /** One visible player as observed by the adapter, with the relationship resolved by the access service. */
    public record Sighting(String name, String relation, double distance) {}

    /** One player as rendered: name, owner/trusted/guest/stranger relationship, and distance. */
    public record Player(String name, String relation, double distance) {
        public String toPromptText() {
            return name + " (" + relation + ", " + String.format(Locale.ROOT, "%.1f", distance) + " blocks away)";
        }
    }

    private NearbyPlayers() {}

    /** Keeps the nearest players first (ties by name) and caps the list at {@link #MAX_PLAYERS}. */
    public static List<Player> summarize(List<Sighting> sightings) {
        if (sightings == null || sightings.isEmpty()) {
            return List.of();
        }
        List<Player> players = new ArrayList<>();
        for (Sighting sighting : sightings) {
            if (sighting == null || sighting.name() == null || sighting.name().isBlank()) {
                continue;
            }
            String relation =
                    sighting.relation() == null || sighting.relation().isBlank() ? "stranger" : sighting.relation();
            players.add(new Player(sighting.name().strip(), relation, Math.max(0.0, sighting.distance())));
        }
        players.sort(Comparator.comparingDouble(Player::distance).thenComparing(Player::name));
        return players.size() <= MAX_PLAYERS ? List.copyOf(players) : List.copyOf(players.subList(0, MAX_PLAYERS));
    }

    /** The bounded {@code Players nearby: ...} line, or the empty string when nobody is nearby. */
    public static String promptLine(List<Player> players) {
        if (players == null || players.isEmpty()) {
            return "";
        }
        int shown = Math.min(MAX_PLAYERS, players.size());
        StringBuilder line = new StringBuilder("Players nearby: ");
        for (int i = 0; i < shown; i++) {
            if (i > 0) {
                line.append("; ");
            }
            line.append(players.get(i).toPromptText());
        }
        if (players.size() > shown) {
            line.append(" (+").append(players.size() - shown).append(" more)");
        }
        if (line.length() > MAX_TEXT) {
            line.setLength(MAX_TEXT - 3);
            line.append("...");
        }
        return line.toString();
    }
}
