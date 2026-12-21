package dev.friendai.agent.turn;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The durable threads of a conversation that trimming must not lose: a decision both sides settled on, a commitment
 * one of them made, an open question still waiting for an answer, and a referent an ordinal points back to ("the
 * second one"). A rolling digest of the newest lines alone can drop exactly the line that makes a later "build the
 * second one" meaningful.
 *
 * <p>This is a pure lexical extractor, conservative on purpose: it keeps a line only when it carries an explicit
 * marker of one of those kinds, and it never invents an action or a fact. It is the keeper set a summary renders
 * before its recency lines, so the minimum durable context survives.
 */
public final class ConversationThreads {
    /** The most threads a summary keeps; bounded so a long chat cannot grow the block without limit. */
    public static final int MAX_THREADS = 6;

    /** The most characters one thread line may take before it is clipped. */
    public static final int MAX_THREAD_CHARS = 160;

    /** The kinds of thread worth keeping beyond recency. */
    public enum Kind {
        /** A choice or decision: "let's go with oak". */
        DECISION,
        /** A commitment: "I'll bring the iron by night". */
        COMMITMENT,
        /** A question still open: "oak or birch?". */
        OPEN_QUESTION,
        /** A referent an ordinal will point at: "the first one is a hut". */
        REFERENT
    }

    /** One retained thread: its kind and the compact line. */
    public record Thread(Kind kind, String text) {
        public Thread {
            kind = kind == null ? Kind.REFERENT : kind;
            text = text == null ? "" : text.strip();
        }
    }

    private ConversationThreads() {}

    /** Reads one rendered thread line ({@code - [decision] text}) back, so a merged summary keeps it. */
    public static Thread parse(String line) {
        if (line == null) return null;
        String text = line.strip();
        if (!text.startsWith("- [")) return null;
        int close = text.indexOf(']');
        if (close < 0) return null;
        Kind kind = switch (text.substring(3, close).strip().toLowerCase(Locale.ROOT)) {
            case "decision" -> Kind.DECISION;
            case "commitment" -> Kind.COMMITMENT;
            case "open_question" -> Kind.OPEN_QUESTION;
            case "referent" -> Kind.REFERENT;
            default -> null;
        };
        if (kind == null) return null;
        String body = text.substring(close + 1).strip();
        if (body.isEmpty()) return null;
        if (body.length() > MAX_THREAD_CHARS) {
            body = body.substring(0, MAX_THREAD_CHARS - 1).strip() + "…";
        }
        return new Thread(kind, body);
    }

    /**
     * The durable threads among these lines, newest first, deduplicated and bounded. A blank or tool-only line, and a
     * line without a thread marker, contributes nothing.
     */
    public static List<Thread> extract(List<String> lines) {
        if (lines == null || lines.isEmpty()) return List.of();
        List<Thread> threads = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (int i = lines.size() - 1; i >= 0 && threads.size() < MAX_THREADS; i--) {
            Thread thread = classify(lines.get(i));
            if (thread == null) continue;
            String key = thread.kind() + "|" + thread.text().toLowerCase(Locale.ROOT);
            if (!seen.add(key)) continue;
            threads.add(thread);
        }
        return List.copyOf(threads);
    }

    /** The single strongest thread of one line, or null when the line carries no durable marker. */
    public static Thread classify(String line) {
        if (line == null) return null;
        String text = line.strip().replaceAll("\\s+", " ");
        if (text.isEmpty() || text.length() < 3) return null;
        String lower = text.toLowerCase(Locale.ROOT);
        String speaker = "";
        if (lower.startsWith("- player:")) {
            speaker = "Player";
            text = text.substring("- player:".length()).strip();
            lower = text.toLowerCase(Locale.ROOT);
        } else if (lower.startsWith("- companion:")) {
            speaker = "Companion";
            text = text.substring("- companion:".length()).strip();
            lower = text.toLowerCase(Locale.ROOT);
        }
        if (text.isEmpty()) return null;
        Kind kind = kindOf(lower);
        if (kind == null) return null;
        if (text.length() > MAX_THREAD_CHARS) {
            text = text.substring(0, MAX_THREAD_CHARS - 1).strip() + "…";
        }
        return new Thread(kind, speaker.isEmpty() ? text : speaker + ": " + text);
    }

    private static Kind kindOf(String lower) {
        // An open question is the clearest durable thread: it is still waiting for an answer.
        if (lower.endsWith("?") && !lower.startsWith("[earlier")) {
            return Kind.OPEN_QUESTION;
        }
        if (containsAny(
                lower,
                "let's ",
                "lets ",
                "we'll ",
                "we will ",
                "go with ",
                "i'll go with ",
                "choose ",
                "decided ",
                "settle on ",
                "давай ",
                "выберу ",
                "выбрали ",
                "возьмём ",
                "возьмем ")) {
            return Kind.DECISION;
        }
        if (containsAny(
                lower,
                "i'll ",
                "i will ",
                "i'm going to ",
                "i am going to ",
                "will bring ",
                "i promise ",
                "promise to ",
                "i can do ",
                "буду ",
                "принесу ",
                "обещаю ",
                "сделаю ")) {
            return Kind.COMMITMENT;
        }
        if (containsAny(
                lower,
                "the first one",
                "the second one",
                "the third one",
                "option a",
                "option b",
                "either one",
                "первый",
                "второй",
                "третий",
                "вариант ")) {
            return Kind.REFERENT;
        }
        return null;
    }

    private static boolean containsAny(String text, String... markers) {
        for (String marker : markers) {
            if (text.contains(marker)) return true;
        }
        return false;
    }

    /** Render the kept threads for a summary block, oldest of the kept first. */
    public static String render(List<Thread> threads) {
        if (threads == null || threads.isEmpty()) return "";
        StringBuilder out = new StringBuilder();
        for (int i = threads.size() - 1; i >= 0; i--) {
            Thread thread = threads.get(i);
            out.append("- [")
                    .append(thread.kind().name().toLowerCase(Locale.ROOT))
                    .append("] ")
                    .append(thread.text())
                    .append('\n');
        }
        return out.toString();
    }
}
