package dev.friendai.agent.chat;

import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Recognizes an order the owner addresses to the whole crew rather than to one companion.
 *
 * <p>A team order has to be explicit. "Come here" spoken to the nearest companion stays that companion's order; the
 * team forms below name more than one body in words \u2014 "everyone", "all of you", "team", "both of you" \u2014 and are the
 * only lines this grammar claims. What it returns is the order with the crew address removed, so the brain that
 * interprets it reads work and not a receiver list.
 *
 * <p>Russian forms are written as unicode escapes so the repository stays English-only, the same way
 * {@code agent/intents_ru.json} carries its words.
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
            "\u0432\u0441\u0435",
            "\u0432\u0441\u0435 \u0432\u043c\u0435\u0441\u0442\u0435",
            "\u043e\u0431\u0435",
            "\u043e\u0431\u0430",
            "\u0440\u0435\u0431\u044f\u0442\u0430",
            "\u043a\u043e\u043c\u0430\u043d\u0434\u0430",
            "\u044d\u043a\u0438\u043f\u0430\u0436");

    private static final String[] POLITE_PREFIXES = {
        "please ",
        "please, ",
        "\u043f\u043e\u0436\u0430\u043b\u0443\u0439\u0441\u0442\u0430 ",
        "\u043f\u043e\u0436\u0430\u043b\u0443\u0439\u0441\u0442\u0430, ",
        "can you all ",
        "could you all "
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
        int addressLength = matchLength(stripped);
        if (addressLength < 0) {
            return Optional.empty();
        }
        String order = stripSeparators(stripped.substring(addressLength));
        return order.isEmpty() ? Optional.empty() : Optional.of(order);
    }

    /** Whether a line opens by addressing the crew at all, with or without an order after it. */
    public static boolean isTeamAddress(String text) {
        return text != null && matchLength(stripPolite(text.strip())) >= 0;
    }

    /**
     * The length of the crew address that opens {@code text}, or -1 when none does.
     *
     * <p>One address can begin another \u2014 Russian for "all" opens "all together" \u2014 and a set has no order, so the
     * longest opening whole address wins. Taking the shorter one would pass the rest of the longer address through
     * as the order (" together go home"), which reads as work the crew was never given.
     */
    private static int matchLength(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        int best = -1;
        for (String address : ADDRESSES) {
            if (address.length() <= best || !lower.startsWith(address)) {
                continue;
            }
            String rest = text.substring(address.length());
            // A longer word that merely starts with the address ("everyday", the Russian for "only") addresses
            // nobody; only the whole word, or punctuation right after it, does.
            if (rest.isEmpty() || startsWithSeparator(rest)) {
                best = address.length();
            }
        }
        return best;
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
