package dev.friendai.agent.chat;

import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Recognizes an order the owner addresses to the whole crew rather than to one companion.
 *
 * <p>A team order has to be explicit. "Come here" spoken to the nearest companion stays that companion's order; the
 * team forms below name more than one body in words — "everyone", "all of you", "team", "both of you" — and are the
 * only lines this grammar claims. What it returns is the order with the crew address removed, so the brain that
 * interprets it reads work and not a receiver list.
 */
public final class TeamOrders {
    /** Words that address the whole crew; matched case-insensitively and only as the opening whole word(s). */
    private static final Set<String> ADDRESSES = Set.of(
            "everyone",
            "everybody",
            "all of you",
            "both of you",
            "you all",
            "team",
            "crew",
            "guys",
            "все",
            "все вместе",
            "обе",
            "оба",
            "ребята",
            "команда",
            "экипаж");

    private static final String[] POLITE_PREFIXES = {
        "please ", "please, ", "пожалуйста ", "пожалуйста, ", "can you all ", "could you all "
    };

    private TeamOrders() {}

    /**
     * The order a team utterance carries, or empty when the line is not addressed to the crew.
     *
     * @param text the cleaned player line, with any typed prefix or leading companion name already removed
     */
    public static Optional<String> parse(String text) {
        if (text == null) {
            return Optional.empty();
        }
        String stripped = stripPolite(text.strip());
        String lower = stripped.toLowerCase(Locale.ROOT);
        for (String address : ADDRESSES) {
            if (!lower.startsWith(address)) {
                continue;
            }
            String rest = stripped.substring(address.length());
            if (!rest.isEmpty() && !startsWithSeparator(rest)) {
                // "Everyday" opens with "every" but not with the word "everyone"; only the whole word addresses the
                // crew.
                continue;
            }
            String order = stripSeparators(rest);
            return order.isEmpty() ? Optional.empty() : Optional.of(order);
        }
        return Optional.empty();
    }

    /** Whether a line opens by addressing the crew at all, with or without an order after it. */
    public static boolean isTeamAddress(String text) {
        return text != null && opensWithTeamAddress(stripPolite(text.strip()));
    }

    private static boolean opensWithTeamAddress(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        for (String address : ADDRESSES) {
            if (lower.startsWith(address)) {
                String rest = text.substring(address.length());
                if (rest.isEmpty() || startsWithSeparator(rest)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String stripPolite(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        for (String polite : POLITE_PREFIXES) {
            if (lower.startsWith(polite)) {
                return text.substring(polite.length()).strip();
            }
        }
        return text;
    }

    private static boolean startsWithSeparator(String text) {
        char first = text.charAt(0);
        return Character.isWhitespace(first) || first == ',' || first == ':' || first == '!' || first == '-';
    }

    private static String stripSeparators(String text) {
        int start = 0;
        while (start < text.length()) {
            char c = text.charAt(start);
            if (!Character.isWhitespace(c) && ",:!-".indexOf(c) < 0) {
                break;
            }
            start++;
        }
        return text.substring(start).strip();
    }
}
