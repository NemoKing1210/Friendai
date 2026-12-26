package dev.friendai.agent.chat;

import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Short owner phrases that steer an active boat cruise locally without a model round trip. Only a single short
 * addressed line matches; ambiguous, multi-clause or guest lines return empty and reach the model.
 */
public final class BoatCruiseIntents {
    public enum Type {
        LEFT,
        RIGHT,
        HARD_LEFT,
        HARD_RIGHT,
        FOLLOW_COAST,
        PAUSE,
        CONTINUE,
        DOCK
    }

    public record Command(Type type, double value) {}

    private static final Set<String> NEGATIONS = Set.of("don't", "do not", "not", "never", "no", "не", "не надо");
    private static final Set<String> PAUSE =
            Set.of("pause", "pause cruise", "hold", "hold position", "wait here", "пауза", "подожди");
    private static final Set<String> CONTINUE = Set.of("continue", "resume", "go on", "keep going", "продолжай");
    private static final Set<String> DOCK = Set.of("dock", "dock here", "dock now", "land", "причаль", "пристань");

    private BoatCruiseIntents() {}

    public static Optional<Command> parse(String text, String companionName, String prefix) {
        if (text == null) return Optional.empty();
        String raw = text.strip();
        if (raw.isEmpty() || raw.length() > 64 || raw.contains("\n") || raw.contains(";")) return Optional.empty();
        if (prefix != null && !prefix.isEmpty() && raw.startsWith(prefix)) {
            raw = raw.substring(prefix.length()).stripLeading();
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        if (companionName != null && !companionName.isBlank()) {
            String name = companionName.toLowerCase(Locale.ROOT);
            if (lower.startsWith(name)) {
                lower = lower.substring(name.length()).stripLeading();
                while (lower.startsWith(",") || lower.startsWith(":") || lower.startsWith("-")) {
                    lower = lower.substring(1).stripLeading();
                }
            } else if (lower.endsWith(" " + name)) {
                lower = lower.substring(0, lower.length() - name.length()).strip();
            }
        }
        lower = lower.strip();
        if (lower.endsWith("?") || lower.endsWith("!") || lower.endsWith(".")) {
            lower = lower.substring(0, lower.length() - 1).strip();
        }
        if (lower.isEmpty() || lower.contains(",") || lower.contains("?") || lower.length() > 40) {
            return Optional.empty();
        }
        if (lower.contains(" and ") || lower.contains(" but ")) return Optional.empty();
        for (String negation : NEGATIONS) {
            if (lower.equals(negation) || lower.startsWith(negation + " ")) return Optional.empty();
        }
        if (lower.split("\\s+").length > 7) return Optional.empty();
        if (PAUSE.contains(lower)) return Optional.of(new Command(Type.PAUSE, 0));
        if (CONTINUE.contains(lower)) return Optional.of(new Command(Type.CONTINUE, 0));
        if (DOCK.contains(lower)) return Optional.of(new Command(Type.DOCK, 0));
        switch (lower) {
            case "hard left", "turn hard left" -> {
                return Optional.of(new Command(Type.HARD_LEFT, 45));
            }
            case "hard right", "turn hard right" -> {
                return Optional.of(new Command(Type.HARD_RIGHT, 45));
            }
            default -> {}
        }
        java.util.regex.Matcher turn = java.util.regex.Pattern.compile(
                        "^(?:turn\\s+)?(left|right)(?:\\s+(\\d{1,2})(?:\\s*(?:degrees?|deg))?)?$")
                .matcher(lower);
        if (turn.matches()) {
            double degrees = turn.group(2) == null ? 15 : Double.parseDouble(turn.group(2));
            if (degrees <= 0 || degrees > 90) return Optional.empty();
            return Optional.of(new Command("left".equals(turn.group(1)) ? Type.LEFT : Type.RIGHT, degrees));
        }
        java.util.regex.Matcher coast = java.util.regex.Pattern.compile(
                        "^(?:follow|keep|stay)\\s+(?:(?:this|the)\\s+)?coast(?:\\s+(?:at\\s+)?offset\\s+(\\d{1,2}))?$")
                .matcher(lower);
        if (coast.matches()) {
            double offset = coast.group(1) == null ? 3 : Double.parseDouble(coast.group(1));
            if (offset < 1 || offset > 8) return Optional.empty();
            return Optional.of(new Command(Type.FOLLOW_COAST, offset));
        }
        return Optional.empty();
    }
}
