package dev.friendai.features.instructions;

import dev.friendai.features.memory.CompanionDescription;
import java.util.*;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

/** Bounded plain text, with no evaluation, addresses or known credentials. */
public final class SkillText {
    private static final Pattern UNSAFE = Pattern.compile(
            "(?im)(```|^[ \\t]*(?:/|\\$ |powershell |cmd /|bash |curl |wget )|[a-z][a-z0-9+.-]*://|www\\.|"
                    + "\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b|\\b(?:api[_ -]?key|authorization|password|token|secret)\\s*[:=]|"
                    + "\\b(?:[a-z0-9-]+\\.)+[a-z]{2,63}\\b|(?<![a-z0-9])(?:[0-9a-f]{0,4}:){2,}[0-9a-f:.]{0,39}|"
                    + "\\b(?:sk-[A-Za-z0-9_-]{12,}|[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\\b)");

    private SkillText() {}

    public static String body(String raw, UnaryOperator<String> redact) {
        return clean(raw, SkillLimits.BODY, true, redact, "body");
    }

    public static String clean(String raw, int max, boolean multiline, UnaryOperator<String> redact) {
        return clean(raw, max, multiline, redact, "text");
    }

    private static String clean(String raw, int max, boolean multiline, UnaryOperator<String> redact, String field) {
        if (raw == null || raw.length() > max) {
            throw new IllegalArgumentException(field + " must be at most " + max + " characters.");
        }
        if (!raw.equals(redact.apply(raw))) {
            throw new IllegalArgumentException(field + " must not contain a secret value.");
        }
        String value = CompanionDescription.plain(raw, max, multiline);
        if (UNSAFE.matcher(value).find()) {
            throw new IllegalArgumentException(field + " must be plain instructions, not code, links or secrets.");
        }
        return value;
    }

    public static SkillDraft validate(SkillDraft draft, UnaryOperator<String> redact) {
        String name = clean(draft.name() == null ? "" : draft.name(), SkillLimits.NAME, false, redact, "name");
        if (name.isBlank()) throw new IllegalArgumentException("name is required.");
        String body = body(draft.body() == null ? "" : draft.body(), redact);
        if (body.isBlank()) throw new IllegalArgumentException("body is required.");
        return new SkillDraft(
                name,
                clean(
                        draft.description() == null ? "" : draft.description(),
                        SkillLimits.DESCRIPTION,
                        false,
                        redact,
                        "description"),
                body,
                draft.enabled(),
                draft.alwaysOn(),
                draft.turnKinds(),
                terms(draft.triggers(), redact, "triggers"),
                terms(draft.tags(), redact, "tags"),
                draft.includeProfile());
    }

    private static List<String> terms(List<String> values, UnaryOperator<String> redact, String field) {
        if (values.size() > SkillLimits.TERMS) {
            throw new IllegalArgumentException(field + " may contain at most " + SkillLimits.TERMS + " entries.");
        }
        List<String> result = new ArrayList<>();
        for (String value : values) {
            String text = clean(value, SkillLimits.TERM, false, redact, field + " entry");
            if (text.isBlank()) {
                throw new IllegalArgumentException(field + " entries must not be blank.");
            }
            if (!result.contains(text)) result.add(text);
        }
        return List.copyOf(result);
    }
}
