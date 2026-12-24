package dev.friendai.agent.chat;

import java.util.List;
import java.util.Locale;

/**
 * Conservative bilingual grammar for "follow me", "follow the leader" and "follow &lt;name&gt;" orders.
 *
 * <p>It only claims a short line that opens with a follow verb after an optional polite word. Questions, quoted
 * names, mentions, an empty target, pronouns without a known focus and over-long or punctuated names become a
 * clarification instead of an order, and anything else is not a follow line at all. Pure and cheap.
 */
public final class FollowOrders {
    public enum ResultKind {
        NONE,
        ORDER,
        CLARIFY
    }

    public enum TargetKind {
        OWNER,
        LEADER,
        NAMED,
        FOCUSED
    }

    /** One classification: an order naming its target, a clarification, or not a follow line. */
    public record Parsed(ResultKind kind, TargetKind target, String name, String reason) {
        public static final Parsed NONE = new Parsed(ResultKind.NONE, null, "", "");

        public Parsed {
            kind = kind == null ? ResultKind.NONE : kind;
            name = name == null ? "" : name.strip();
            reason = reason == null ? "" : reason;
        }

        public boolean isOrder() {
            return kind == ResultKind.ORDER;
        }

        public boolean isClarify() {
            return kind == ResultKind.CLARIFY;
        }
    }

    private static final List<String> POLITE_PREFIXES =
            List.of("please, ", "please ", "пожалуйста, ", "пожалуйста ", "будь добр, ", "будь добра, ");

    private static final List<String> POLITE_SUFFIXES = List.of(", please", " please", ", пожалуйста", " пожалуйста");

    private static final List<String> OWNER_TARGETS =
            List.of("me", "myself", "мной", "мне", "меня", "за мной", "за мною", "ко мне", "со мной", "с нами");

    private static final List<String> LEADER_TARGETS = List.of(
            "the leader",
            "our leader",
            "leader",
            "лидер",
            "лидером",
            "за лидером",
            "лидера",
            "лидеру",
            "командир",
            "командира",
            "командиром",
            "глава",
            "главы",
            "главой");

    private static final List<String> FOCUSED_TARGETS =
            List.of("him", "her", "them", "this companion", "ним", "ней", "него", "её", "ее", "их", "ему", "ей");

    /** Follow verb openers, longest first; the matched prefix is cut and the rest is the target. */
    private static final List<String> VERBS = List.of(
            "come along with ",
            "come with ",
            "stay close to ",
            "follow ",
            "следуйте за ",
            "следуйте ",
            "следи за ",
            "следите за ",
            "следуй за ",
            "следуй ",
            "держитесь за ",
            "держитесь рядом",
            "держитесь ",
            "держись за ",
            "держись рядом",
            "держись ",
            "идите за ",
            "иди за ",
            "пойдемте за ",
            "пойдёмте за ",
            "пойдем за ",
            "пойдём за ");

    private FollowOrders() {}

    public static Parsed parse(String text) {
        if (text == null || text.isBlank()) {
            return Parsed.NONE;
        }
        String body = text.strip();
        boolean quoted = body.indexOf('"') >= 0
                || body.indexOf('\'') >= 0
                || body.indexOf('\u00ab') >= 0
                || body.indexOf('\u00bb') >= 0
                || body.indexOf('\u201c') >= 0
                || body.indexOf('\u201d') >= 0;
        boolean mention = body.indexOf('@') >= 0;
        return parseAfterAddress(body, quoted, mention);
    }

    private static Parsed parseAfterAddress(String body, boolean quoted, boolean mention) {
        String working = stripPolite(body);
        String lower = working.toLowerCase(Locale.ROOT);
        String remainder = null;
        for (String verb : VERBS) {
            if (lower.startsWith(verb)) {
                remainder = working.substring(verb.length());
                break;
            }
        }
        if (remainder == null) {
            for (String verb : VERBS) {
                if (verb.endsWith(" ") && lower.equals(verb.strip())) {
                    remainder = "";
                    break;
                }
            }
        }
        if (remainder == null && TeamOrders.classify(working).kind() == TeamOrders.CrewSpeechKind.ORDER) {
            String order = TeamOrders.classify(working).content();
            if (!order.equals(working)) {
                return parseAfterAddress(order, quoted, mention);
            }
        }
        if (remainder == null) {
            return Parsed.NONE;
        }
        if (quoted || mention) {
            return clarify("say the companion's name without quotes or mentions");
        }
        if (body.endsWith("?") || body.endsWith("\uff1f") || TeamOrders.looksLikeQuestion(body)) {
            return clarify("ask who should follow");
        }
        String target = stripTrailingPunctuation(remainder).strip();
        if (target.isEmpty()) {
            return clarify("say which companion to follow");
        }
        String key = target.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        if (OWNER_TARGETS.contains(key)) {
            return new Parsed(ResultKind.ORDER, TargetKind.OWNER, "", "");
        }
        if (LEADER_TARGETS.contains(key)) {
            return new Parsed(ResultKind.ORDER, TargetKind.LEADER, "", "");
        }
        if (FOCUSED_TARGETS.contains(key)) {
            return new Parsed(ResultKind.ORDER, TargetKind.FOCUSED, "", "");
        }
        if (target.length() > 40 || target.contains(",") || target.contains(";") || target.contains(":")) {
            return clarify("say one clear companion name");
        }
        return new Parsed(ResultKind.ORDER, TargetKind.NAMED, target, "");
    }

    private static String stripPolite(String text) {
        String result = text.strip();
        boolean changed = true;
        while (changed) {
            changed = false;
            String lower = result.toLowerCase(Locale.ROOT);
            for (String prefix : POLITE_PREFIXES) {
                if (lower.startsWith(prefix)) {
                    result = result.substring(prefix.length()).strip();
                    changed = true;
                    break;
                }
            }
        }
        lower:
        while (true) {
            String lower = result.toLowerCase(Locale.ROOT);
            for (String suffix : POLITE_SUFFIXES) {
                if (lower.endsWith(suffix)) {
                    result = result.substring(0, result.length() - suffix.length())
                            .strip();
                    continue lower;
                }
            }
            break;
        }
        return result;
    }

    private static String stripTrailingPunctuation(String text) {
        int end = text.length();
        while (end > 0 && ".!,;".indexOf(text.charAt(end - 1)) >= 0) {
            end--;
        }
        return text.substring(0, end);
    }

    private static Parsed clarify(String reason) {
        return new Parsed(ResultKind.CLARIFY, null, "", reason);
    }
}
