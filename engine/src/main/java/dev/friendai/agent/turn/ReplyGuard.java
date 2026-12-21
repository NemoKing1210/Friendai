package dev.friendai.agent.turn;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Turns the model's assistant text into the text the player should see. Pure Java: no Minecraft
 * types, and it never throws.
 */
public final class ReplyGuard {
    /** The model's control token for "say nothing this turn". */
    public static final String SILENT = "[silent]";

    private static final Pattern SENTINEL = Pattern.compile("(?i)[`*]*\\[\\s*silent\\s*\\][`*]*");
    private static final Pattern TASK_ID = Pattern.compile("(?i)\\btask\\s*#?\\s*\\d+\\b");
    private static final Pattern NAMESPACE = Pattern.compile("\\bminecraft:");
    private static final Pattern PAREN_TRIPLE = Pattern.compile("\\(\\s*-?\\d+(?:[ ,]+-?\\d+){2}\\s*\\)");
    private static final Pattern CONTEXT_TRIPLE =
            Pattern.compile("(?iu)(?<![\\p{L}\\d])(?:at|near|around|в|на|около)\\s+-?\\d+(?:[ ,]+-?\\d+){2}(?![\\d])");
    private static final Pattern XYZ_TRIPLE =
            Pattern.compile("(?iu)\\bx\\s*=\\s*-?\\d+\\s*[,;]?\\s*y\\s*=\\s*-?\\d+\\s*[,;]?\\s*z\\s*=\\s*-?\\d+");
    private static final Pattern LABEL_TRIPLE = Pattern.compile("(?iu)(?<![\\p{L}])"
            + "(?:(?:your|my|тво\\p{L}*|мо\\p{L}*)\\s+)?"
            + "(?:coordinates?|coords?|position|location|координат\\p{L}*|позици\\p{L}*)"
            + "(?:\\s+\\p{L}{1,12}){0,3}\\s*:?\\s*"
            + "-?\\d+(?:[ ,]+-?\\d+){2}[.!?]?(?![\\d])");
    private static final Pattern EMPTY_BRACKETS = Pattern.compile("\\(\\s*\\)");
    private static final Pattern MULTI_SPACE = Pattern.compile("\\s{2,}");
    private static final Pattern SPACE_BEFORE_PUNCT = Pattern.compile("\\s+([,.!?;:])");
    private static final Pattern LEADING_PUNCT = Pattern.compile("^[\\s,;:.!?]+");
    private static final Pattern PUNCT_ONLY = Pattern.compile("[\\s\\p{Punct}]*");
    private static final Pattern COORDINATE_CUES =
            Pattern.compile("(?iu)(?<![\\p{L}])(?:where|coords|coordinates|location|locate|position)(?![\\p{L}])"
                    + "|(?<![\\p{L}])где(?![\\p{L}])|координат|местоположен");
    /**
     * The tag names of the function-call dialects some models write into the message body instead of the call
     * channel: {@code <tool_calls><invoke name=..><parameter name=..>}, its {@code antml:} spelling and the
     * {@code <function=name>} form. A dialect nobody wrote is simply never matched.
     */
    private static final String TOOL_TAG =
            "(?:tool_calls?|function_calls?|function|tool_use|tool_result|invoke|parameter|antml:invoke|antml:parameter)";
    /** The fullwidth vertical line (U+FF5C) DeepSeek DSML uses around its marker and control tokens. */
    private static final String FULLWIDTH_PIPE = String.valueOf((char) 0xFF5C);
    /**
     * The DSML marker wrapping a tag name, as in a fullwidth-pipe DSML {@code invoke} element. DeepSeek has emitted
     * it with one or two fullwidth pipes on each side, so any run of pipes is accepted; a space may follow the
     * marker before the tag name.
     */
    private static final String DSML_MARKER = FULLWIDTH_PIPE + "+DSML" + FULLWIDTH_PIPE + "+\\s*";
    /** DSML tag names: the DSML {@code calls} wrapper plus the generic call dialect names. */
    private static final String DSML_TAG = "(?:calls|" + TOOL_TAG + ")";
    /** A complete leaked call: the outer element and everything it wraps. */
    private static final Pattern TOOL_MARKUP_BLOCK = Pattern.compile("(?is)<(" + TOOL_TAG + ")\\b[^>]*>.*?</\\1\\s*>");
    /**
     * A leaked opening tag with no close: the model kept writing markup to the end of its message, so the rest is
     * markup too and cannot be salvaged as a sentence.
     */
    private static final Pattern TOOL_MARKUP_OPEN_TO_END = Pattern.compile("(?is)<" + TOOL_TAG + "\\b[^>]*>.*\\z");
    /** A bare opening or closing tag left over from a partly stripped call. */
    private static final Pattern TOOL_MARKUP_TAG = Pattern.compile("(?is)</?" + TOOL_TAG + "\\b[^>]*>");
    /**
     * The same three shapes in DeepSeek's DSML dialect, whose tag names follow the fullwidth-pipe {@code DSML}
     * marker rather than an ASCII element name.
     */
    private static final Pattern DSML_MARKUP_BLOCK =
            Pattern.compile("(?is)<" + DSML_MARKER + "(" + DSML_TAG + ")\\b[^>]*>.*?</" + DSML_MARKER + "\\1\\s*>");

    private static final Pattern DSML_MARKUP_OPEN_TO_END =
            Pattern.compile("(?is)<" + DSML_MARKER + DSML_TAG + "\\b[^>]*>.*\\z");
    private static final Pattern DSML_MARKUP_TAG = Pattern.compile("(?is)</?" + DSML_MARKER + DSML_TAG + "\\b[^>]*>");
    /**
     * Bracketed pseudo-calls a model writes into its message body, such as {@code [call team_status]} or
     * {@code [tool team_status {...}]}. The name must be an identifier; a snake_case name may carry arguments,
     * while a single-word name must close the bracket or be followed by call-like syntax so ordinary bracketed
     * prose such as {@code [call me later]} stays. Nested brackets inside arguments are allowed one level deep.
     */
    private static final Pattern BRACKET_TOOL_CALL = Pattern.compile("(?iu)\\[\\s*(?:call|tool)\\s+(?:"
            + "[A-Za-z_][A-Za-z0-9_]*_[A-Za-z0-9_]*"
            + "|[A-Za-z_][A-Za-z0-9_]*(?=\\s*(?:[\\]\"'`(\\[{:=]|[-+]?\\d))"
            + ")(?:[^\\[\\]\\r\\n]|\\[[^\\[\\]\\r\\n]*\\])*\\]");
    /** Chat-template control tokens such as {@code <|im_end|>} in ASCII or fullwidth pipes that leak the same way. */
    private static final Pattern CONTROL_TOKEN =
            Pattern.compile("<[|" + FULLWIDTH_PIPE + "][^|" + FULLWIDTH_PIPE + "<>]{1,40}[|" + FULLWIDTH_PIPE + "]>");
    /**
     * Explicit internal machinery words that must never reach a player: a planner/replan reference, internal queue
     * tool names, or a plan/job number. Ordinary talk about a plan or repairing something is not matched.
     */
    private static final Pattern INTERNAL_JARGON = Pattern.compile("(?iu)(?<!\\p{L})("
            + "planner|planificateur|planificador|planejador|planer"
            + "|replan(?:ned|ning|s)?|replanif\\p{L}*|перепланир\\p{L}*|переплан\\p{L}*"
            + "|планировщик\\p{L}*|планувальник\\p{L}*"
            + "|queue_(?:edit|add|show|pause|resume|optimize)|plan_patch|replan_plan"
            + "|plan\\s*#\\s*\\d+|job\\s*#\\s*\\d+"
            + "|(?:план|задани[ея]|задач[аи])\\s*#\\s*\\d+"
            + ")(?!\\p{L})");

    private static final Pattern SENTENCE_BREAK = Pattern.compile("(?<=[.!?])\\s+");
    /** Compiled underscore tool-name patterns, bounded because one turn's vocabulary is small and stable. */
    private static final java.util.Map<String, Pattern> TOOL_NAME_PATTERNS =
            new java.util.concurrent.ConcurrentHashMap<>();

    private ReplyGuard() {}

    /**
     * @param reply              the model's assistant text
     * @param coordinatesAllowed whether this turn may mention coordinates
     * @param lastSpoken         the last text spoken in this conversation, or null
     * @param internalNames      tool names available in this turn; only underscored ones are removed
     * @return the text to speak, or empty for silence
     */
    public static Optional<String> filter(
            String reply, boolean coordinatesAllowed, String lastSpoken, Set<String> internalNames) {
        return filter(reply, coordinatesAllowed, lastSpoken == null ? List.of() : List.of(lastSpoken), internalNames);
    }

    /**
     * @param recentSpoken the lines the player just heard, newest first; a reply that only restates one of
     *                     them is dropped
     */
    public static Optional<String> filter(
            String reply, boolean coordinatesAllowed, List<String> recentSpoken, Set<String> internalNames) {
        return filterDetailed(reply, coordinatesAllowed, recentSpoken, internalNames)
                .text();
    }

    /** Why a reply produced no line for the player. */
    public enum Silence {
        SENTINEL,
        TOOL_MARKUP,
        INTERNAL,
        EMPTY,
        REPEAT;

        /** The short English token the diagnostics log records. */
        public String token() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    /** The line to speak, or the reason there is none. */
    public record Filtered(Optional<String> text, Silence silence) {
        static Filtered spoken(String text) {
            return new Filtered(Optional.of(text), null);
        }

        static Filtered silent(Silence reason) {
            return new Filtered(Optional.empty(), reason);
        }
    }

    /**
     * The same guard as {@link #filter}, with the reason a reply was dropped so the log can say why the owner heard
     * nothing.
     */
    public static Filtered filterDetailed(
            String reply, boolean coordinatesAllowed, List<String> recentSpoken, Set<String> internalNames) {
        try {
            if (reply == null) {
                return Filtered.silent(Silence.EMPTY);
            }
            String text = reply.strip();
            if (text.isEmpty()) {
                return Filtered.silent(Silence.EMPTY);
            }
            text = SENTINEL.matcher(text).replaceAll(" ").strip();
            if (text.isEmpty()) {
                return Filtered.silent(Silence.SENTINEL);
            }
            text = stripToolMarkup(text).strip();
            if (text.isEmpty()) {
                return Filtered.silent(Silence.TOOL_MARKUP);
            }

            text = TASK_ID.matcher(text).replaceAll(" ");
            text = NAMESPACE.matcher(text).replaceAll("");
            if (internalNames != null) {
                for (String name : internalNames) {
                    if (name == null || !name.contains("_")) {
                        continue;
                    }
                    Pattern namePattern = toolNamePattern(name);
                    text = namePattern.matcher(text).replaceAll(" ");
                }
            }
            if (INTERNAL_JARGON.matcher(text).find()) {
                text = stripInternalJargon(text);
                if (text.isEmpty()) {
                    return Filtered.silent(Silence.INTERNAL);
                }
            }
            if (!coordinatesAllowed) {
                // Structured triples only: a bare list of numbers or ordinary prose is never treated as a
                // coordinate, while the shapes the model actually reports are stripped from speech and history.
                text = PAREN_TRIPLE.matcher(text).replaceAll(" ");
                text = CONTEXT_TRIPLE.matcher(text).replaceAll(" ");
                text = LABEL_TRIPLE.matcher(text).replaceAll(" ");
                text = XYZ_TRIPLE.matcher(text).replaceAll(" ");
            }

            text = EMPTY_BRACKETS.matcher(text).replaceAll(" ");
            text = MULTI_SPACE.matcher(text).replaceAll(" ");
            text = SPACE_BEFORE_PUNCT.matcher(text).replaceAll("$1");
            text = LEADING_PUNCT.matcher(text).replaceAll("");
            text = text.strip();

            if (text.isEmpty() || PUNCT_ONLY.matcher(text).matches()) {
                return Filtered.silent(Silence.EMPTY);
            }
            if (recentSpoken != null && SpeechRepeat.repeatsAny(text, recentSpoken)) {
                return Filtered.silent(Silence.REPEAT);
            }
            return Filtered.spoken(text);
        } catch (RuntimeException e) {
            return Filtered.silent(Silence.EMPTY);
        }
    }

    private static Pattern toolNamePattern(String name) {
        Pattern existing = TOOL_NAME_PATTERNS.get(name);
        if (existing != null) return existing;
        if (TOOL_NAME_PATTERNS.size() >= 256) TOOL_NAME_PATTERNS.clear();
        Pattern created = Pattern.compile("(?<![\\w:])" + Pattern.quote(name) + "(?![\\w:])");
        Pattern raced = TOOL_NAME_PATTERNS.putIfAbsent(name, created);
        return raced == null ? created : raced;
    }

    /** Test hook: the cached pattern instance for one underscored tool name. */
    static Pattern toolNamePatternForTest(String name) {
        return toolNamePattern(name);
    }

    /**
     * Drops the sentences that talk about internal machinery and keeps the plain ones, so the player never hears a
     * planner, replan or plan/job reference; ordinary talk about plans or repairing stays intact.
     */
    private static String stripInternalJargon(String text) {
        String[] lines = text.split("\\r?\\n", -1);
        java.util.List<String> kept = new java.util.ArrayList<>();
        for (String line : lines) {
            StringBuilder lineKept = new StringBuilder();
            for (String sentence : SENTENCE_BREAK.split(line)) {
                if (INTERNAL_JARGON.matcher(sentence).find()) {
                    continue;
                }
                if (sentence.isBlank()) continue;
                if (lineKept.length() > 0) lineKept.append(' ');
                lineKept.append(sentence.strip());
            }
            if (lineKept.length() > 0) kept.add(lineKept.toString());
        }
        return String.join(" ", kept).strip();
    }

    /**
     * Removes a tool call the model typed into its message instead of returning it as a call. Nothing here executes:
     * the markup is dropped so the player never reads it, and a reply that was only markup becomes silence.
     */
    private static String stripToolMarkup(String text) {
        String out = TOOL_MARKUP_BLOCK.matcher(text).replaceAll(" ");
        out = TOOL_MARKUP_OPEN_TO_END.matcher(out).replaceAll(" ");
        out = TOOL_MARKUP_TAG.matcher(out).replaceAll(" ");
        out = DSML_MARKUP_BLOCK.matcher(out).replaceAll(" ");
        out = DSML_MARKUP_OPEN_TO_END.matcher(out).replaceAll(" ");
        out = DSML_MARKUP_TAG.matcher(out).replaceAll(" ");
        out = BRACKET_TOOL_CALL.matcher(out).replaceAll(" ");
        return CONTROL_TOKEN.matcher(out).replaceAll(" ");
    }

    /** True when the player's message asks where something is. */
    public static boolean playerAskedForCoordinates(String message) {
        return message != null
                && !message.isBlank()
                && COORDINATE_CUES.matcher(message).find();
    }
}
