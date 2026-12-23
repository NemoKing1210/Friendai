package dev.friendai.features.social;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Whether a companion may start a casual line to its owner, and which closed kind of line is eligible.
 *
 * <p>Pure policy beside {@link ConversationCadence}: the cadence stays the single rate, quiet-window and question
 * backoff owner, while this class decides whether the scene allows an owner-facing line at all (work and free-time
 * shifts included), which kinds the owner's {@link InteractionStyle} permits and how far apart two lines of the same
 * kind must be. It reads only the facts the caller supplies and keeps one small map of the last tick per kind, so it
 * costs nothing per tick and is deterministic in unit tests.
 */
public final class OwnerConversation {
    /** The closed set of casual line kinds a companion may open for its owner. */
    public enum Kind {
        /** A small observation grounded in verified surroundings or the companion's current work. */
        SMALL_OBSERVATION,
        /** A short useful tip tied to the current tool, need or verified nearby feature. */
        USEFUL_TIP,
        /** A light joke or playful line, invented for this moment and never claiming shared experience. */
        LIGHT_JOKE_OR_STORY,
        /** One short question grounded in verified context or the neutral topic bank. */
        QUESTION,
        /** A short casual remark grounded in verified surroundings or the companion's current work. */
        CASUAL_REMARK
    }

    /** Everything the policy needs to know; the adapter fills it from the live scene and configuration. */
    public record Context(
            ConversationCadence.Scene scene,
            boolean ownerOnline,
            boolean ownerFree,
            boolean activeJob,
            boolean freeTime,
            boolean freshWorkReport,
            boolean hasPendingWork,
            boolean ambientSpeech,
            boolean routineSpeech,
            boolean ownerEngagedRecently,
            InteractionStyle style) {
        public Context {
            scene = scene == null ? ConversationCadence.Scene.FREE : scene;
            style = style == null ? InteractionStyle.BALANCED : style;
        }
    }

    /** Joke and story lines keep the same three-minute gap as the story bank. */
    public static final int JOKE_OR_STORY_GAP_TICKS = 3_600;

    /** A useful tip is lighter than a story but still not repeated back to back. */
    public static final int TIP_GAP_TICKS = 1_200;

    /** A question gets its own small gap in addition to the cadence's answer backoff. */
    public static final int QUESTION_GAP_TICKS = 600;

    private final Map<Kind, Integer> lastOpenedAt = new EnumMap<>(Kind.class);

    /**
     * Whether the scene allows any owner-facing casual line right now: near and free owner, no fight or absence, both
     * speech switches on, no fresh work report or pending turn, no active owner conversation, and an idle, working or
     * free-time state.
     */
    public boolean allowed(Context context) {
        if (context == null) {
            return false;
        }
        if (!context.ambientSpeech() || !context.routineSpeech()) {
            return false;
        }
        if (!context.ownerOnline() || !context.ownerFree()) {
            return false;
        }
        ConversationCadence.Scene scene = context.scene();
        if (scene == ConversationCadence.Scene.COMBAT || scene == ConversationCadence.Scene.AWAY) {
            return false;
        }
        if (context.freshWorkReport() || context.hasPendingWork() || context.ownerEngagedRecently()) {
            return false;
        }
        return context.activeJob()
                || context.freeTime()
                || scene == ConversationCadence.Scene.FREE
                || scene == ConversationCadence.Scene.REST;
    }

    /**
     * Whether this style admits this kind. Concise speech keeps observations, remarks and an occasional question;
     * balanced speech adds a useful tip and a light joke or story; expressive speech admits every kind.
     */
    public static boolean styleAllows(InteractionStyle style, Kind kind) {
        if (kind == null) {
            return false;
        }
        InteractionStyle resolved = style == null ? InteractionStyle.BALANCED : style;
        return switch (kind) {
            case SMALL_OBSERVATION, CASUAL_REMARK, QUESTION -> true;
            case USEFUL_TIP, LIGHT_JOKE_OR_STORY -> resolved != InteractionStyle.CONCISE;
        };
    }

    /** The per-kind gap in ticks for this style; the shared cadence still enforces the scene rate. */
    public static int gapTicks(Kind kind, InteractionStyle style) {
        if (kind == null) {
            return 0;
        }
        return switch (kind) {
            case LIGHT_JOKE_OR_STORY -> JOKE_OR_STORY_GAP_TICKS;
            case USEFUL_TIP -> TIP_GAP_TICKS;
            case QUESTION -> QUESTION_GAP_TICKS;
            case SMALL_OBSERVATION, CASUAL_REMARK -> 0;
        };
    }

    /** Whether one kind may be chosen now: the scene allows it, the style admits it and its gap has passed. */
    public boolean mayOpen(Kind kind, Context context, int tick) {
        if (kind == null || !allowed(context) || !styleAllows(context.style(), kind)) {
            return false;
        }
        Integer last = lastOpenedAt.get(kind);
        if (last == null) {
            return true;
        }
        return tick >= last + gapTicks(kind, context.style());
    }

    /** Records that a line of this kind was actually posted; choosing alone changes nothing. */
    public void record(Kind kind, int tick) {
        if (kind == null) {
            return;
        }
        Integer last = lastOpenedAt.get(kind);
        if (last == null || tick > last) {
            lastOpenedAt.put(kind, tick);
        }
    }

    /** When this kind was last posted, or {@link Integer#MIN_VALUE} when never. */
    public int lastOpenedAt(Kind kind) {
        return lastOpenedAt.getOrDefault(kind, Integer.MIN_VALUE);
    }

    /**
     * The order in which the adapter tries kinds, so the style shapes what the companion sounds like: concise puts
     * the occasional question first, balanced leads with observations and tips, expressive leads with remarks and a
     * playful line. Questions are omitted when the cadence does not permit one.
     */
    public static List<Kind> preferredOrder(InteractionStyle style, boolean allowQuestion) {
        InteractionStyle resolved = style == null ? InteractionStyle.BALANCED : style;
        List<Kind> order = new ArrayList<>(5);
        switch (resolved) {
            case CONCISE -> {
                if (allowQuestion) order.add(Kind.QUESTION);
                order.add(Kind.SMALL_OBSERVATION);
                order.add(Kind.CASUAL_REMARK);
            }
            case BALANCED -> {
                order.add(Kind.SMALL_OBSERVATION);
                order.add(Kind.USEFUL_TIP);
                order.add(Kind.CASUAL_REMARK);
                if (allowQuestion) order.add(Kind.QUESTION);
                order.add(Kind.LIGHT_JOKE_OR_STORY);
            }
            case EXPRESSIVE -> {
                order.add(Kind.CASUAL_REMARK);
                order.add(Kind.SMALL_OBSERVATION);
                order.add(Kind.LIGHT_JOKE_OR_STORY);
                order.add(Kind.USEFUL_TIP);
                if (allowQuestion) order.add(Kind.QUESTION);
            }
        }
        return List.copyOf(order);
    }
}
