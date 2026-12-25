package dev.friendai.features.social;

import java.util.List;

/**
 * Structured subject intents the companion may raise when it has nothing grounded to report. The model phrases the
 * chosen subject in its own words and in the owner's learned language; no pre-written line reaches the player. Each
 * intent keeps a stable id so the topic ring and the learned taste remember it without depending on wording.
 *
 * <p>Pure: the list is built once and returned as it is.
 */
public final class TopicBank {
    /** Intents per bank. Small on purpose: a subject repeated in a session is worse than a quiet hour. */
    public static final int MAX_OPENERS = 8;

    /** Longest intent descriptor, characters. A line built on it still fits a chat message. */
    public static final int MAX_LENGTH = 120;

    /** The language an unknown code falls back to. */
    public static final String DEFAULT_CODE = "en";

    /** Latin and full-width question marks; Spanish also opens a question with an inverted one. */
    private static final char[] QUESTION_MARKS = {'?', '？'};

    /** One structured subject: a stable id and a short English descriptor for the model to phrase. */
    public record Intent(String id, String prompt) {}

    /**
     * Every intent asks one neutral question about plans, preferences or work. None states a past event, a definite
     * place or object, or anything the companion could not have observed.
     */
    private static final List<Intent> INTENTS = List.of(
            new Intent("bank:next_work", "ask the owner what they would like to work on next"),
            new Intent("bank:offer_help", "ask the owner whether there is anything they would like help with"),
            new Intent("bank:next_plan", "ask the owner what you should do next, if anything"),
            new Intent("bank:go_together", "ask the owner whether they would like to head out somewhere together"),
            new Intent("bank:favorite_work", "ask the owner what kind of work they enjoy most"),
            new Intent("bank:postponed_job", "ask the owner whether there is a job they have been putting off"),
            new Intent(
                    "bank:gather_while_out",
                    "ask the owner whether they would like anything gathered while you" + " are out"),
            new Intent("bank:better_day", "ask the owner what would make today go better for them"));

    /**
     * Teammate-answerable fallbacks: a short remark or a question the addressed teammate can answer from its own
     * observations and knowledge, never an owner-bank question or a request to relay work to the owner.
     */
    private static final List<Intent> TEAMMATE_INTENTS = List.of(
            new Intent("crew:day_remark", "share one short remark about the current daylight or weather"),
            new Intent("crew:base_remark", "share one short remark about the base or surroundings you can see"),
            new Intent("crew:carrying", "ask the teammate what they are carrying or working with"),
            new Intent("crew:recent_work", "ask the teammate how their last piece of work went"),
            new Intent("crew:nearby_blocks", "share one short observation about a nearby block or feature"));

    private TopicBank() {}

    /** Stable topic id used when an idle companion asks its leader for a concrete task. */
    public static final String WORK_REQUEST_ID = "crew:ask_work";

    /** The leader-facing work request topic; the leader may answer with one authorized assignment. */
    public static final String WORK_REQUEST_TOPIC = "ask for work or a next task";

    /** Owner-facing fallback topic when no leader is available. */
    public static final String WORK_REQUEST_OWNER_TOPIC = "ask the owner what work to do next";

    /** Every structured subject intent the addressed teammate can answer, in rotation order. */
    public static List<Intent> teammateIntents() {
        return TEAMMATE_INTENTS;
    }

    /** Every structured subject intent, in rotation order. */
    public static List<Intent> intents() {
        return INTENTS;
    }

    /** Whether a text carries a question mark, Latin or full-width. */
    public static boolean asks(String text) {
        if (text == null) {
            return false;
        }
        for (char mark : QUESTION_MARKS) {
            if (text.indexOf(mark) >= 0) {
                return true;
            }
        }
        return false;
    }
}
