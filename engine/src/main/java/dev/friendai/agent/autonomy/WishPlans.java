package dev.friendai.agent.autonomy;

import dev.friendai.agent.route.IntentVocabulary;
import dev.friendai.agent.tools.ToolGroup;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * How an owner's own wish is read for a free-time shift. The wish's {@link NeedKind} is still whatever the general
 * agenda calls most urgent, so a template chosen for that need would answer a different request: the owner said "build
 * a tower" and the companion went off to cook. This class therefore only names the tool groups the words themselves
 * describe, read from the same intent vocabulary the turn router uses, and renders the one honest refusal line a
 * shift ends with when the model did not draft a plan for those words. It deliberately plans nothing deterministically:
 * a guessed template from words let a paraphrase pick work the owner never asked for, so the model and planner own
 * the interpreting, and the offline path stops with the refusal instead of guessing.
 */
public final class WishPlans {
    /** Longest owner wish carried into the refusal line. */
    public static final int MAX_WISH = 120;
    /** Longest wish the vocabulary reads; the same cap the turn router applies to an owner line. */
    static final int MAX_TEXT = 2_000;

    private static final Pattern WORD_SEPARATOR = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final IntentVocabulary VOCABULARY = IntentVocabulary.load();

    private WishPlans() {}

    /**
     * The tool groups the owner's own words name, read by the same vocabulary {@code TurnRouter} routes a turn with,
     * so a wish is understood exactly the way the same sentence would be as an order.
     */
    public static Set<ToolGroup> groupsWanted(String wish) {
        if (wish == null || wish.isBlank()) return Set.of();
        String lower = wish.length() > MAX_TEXT
                ? wish.substring(0, MAX_TEXT).toLowerCase(Locale.ROOT)
                : wish.toLowerCase(Locale.ROOT);
        List<String> tokens = tokens(lower);
        Set<ToolGroup> groups = EnumSet.noneOf(ToolGroup.class);
        VOCABULARY.verbGroupsPerWord(tokens).forEach(groups::addAll);
        groups.addAll(VOCABULARY.topicGroupsIn(tokens));
        return Set.copyOf(groups);
    }

    private static List<String> tokens(String lower) {
        List<String> tokens = new ArrayList<>();
        for (String token : WORD_SEPARATOR.split(lower)) {
            if (!token.isEmpty()) tokens.add(token);
        }
        return tokens;
    }

    /** The one English line the shift's summary carries when no plan could be drafted for the owner's wish. */
    public static String refusal(String wish) {
        String said = wish == null ? "" : wish.strip();
        return said.isEmpty()
                ? "I could not plan the work you asked for"
                : "I could not plan the work you asked for: " + FreeTime.cut(said, MAX_WISH);
    }
}
