package dev.friendai.features.social;

/**
 * The pace of unprompted lines: a per-scene gap with a little jitter, a quiet window after the owner speaks, a
 * silence while one question waits for an answer, and a backoff when a line drew no answer. Pure and cheap.
 */
public final class ConversationCadence {
    public enum Scene {
        BUSY,
        FREE,
        REST,
        COMBAT,
        AWAY
    }

    // The item's numbers: a calm companion speaks about every two minutes, never closer than a minute and a half.
    private static final int[] BASE_GAP = {3_600, 2_400, 4_800, 200, 6_000};
    private static final int[] JITTER = {600, 400, 800, 80, 1_000};
    private static final int QUIET_AFTER_OWNER = 100;

    /**
     * Ten seconds after work was reported: the companion first answers for the job it just did, in a turn of its own.
     * An opening that lands beside the report strips that turn of its tools, and "clear this sand" then ended with one
     * block removed and a question instead of the rest of the pile.
     */
    private static final int QUIET_AFTER_WORK = 200;

    private static final int MAX_BACKOFF = 3;

    private int nextAllowedAt;
    private int lastOwnerAt = Integer.MIN_VALUE / 2;
    private int lastWorkAt = Integer.MIN_VALUE / 2;
    private int backoff;
    private boolean awaitingAnswer;
    private boolean preferTeammate = true;

    public boolean maySpeak(Scene scene, int tick) {
        if (tick < nextAllowedAt || tick < lastOwnerAt + QUIET_AFTER_OWNER) {
            return false;
        }
        return !(scene == Scene.COMBAT && backoff > 0);
    }

    /**
     * Whether a subject of the companion's own may be opened now. News (a death, an advancement) is not held back by
     * work; small talk is, until the report of the job has had its turn.
     */
    public boolean mayOpenTopic(int tick) {
        return tick >= Math.max(lastWorkAt, lastOwnerAt) + QUIET_AFTER_WORK;
    }

    /** A job is running or its result was just reported. */
    public void workReported(int tick) {
        lastWorkAt = tick;
    }

    public boolean mayAskQuestion() {
        return !awaitingAnswer;
    }

    public void ownerSpoke(int tick) {
        lastOwnerAt = tick;
        awaitingAnswer = false;
    }

    /** Keeps ambient conversation quiet after the companion itself delivered a line. */
    public void companionSpoke(int tick) {
        lastOwnerAt = tick;
    }

    public boolean prefersTeammate() {
        return preferTeammate;
    }

    public void recordTopic(Scene scene, int tick, boolean ownerQuestion, boolean spokeToTeammate) {
        recordLine(scene, tick, ownerQuestion, false);
        preferTeammate = !spokeToTeammate;
    }

    public void recordLine(Scene scene, int tick, boolean question, boolean gotAnswer) {
        int gap = BASE_GAP[scene.ordinal()] + jitter(scene, tick);
        if (backoff > 0) {
            gap *= 1 << backoff;
        }
        nextAllowedAt = tick + gap;
        awaitingAnswer = question && !gotAnswer;
        backoff = gotAnswer || !question ? 0 : Math.min(MAX_BACKOFF, backoff + 1);
    }

    public int backoff() {
        return backoff;
    }

    public boolean awaitingAnswer() {
        return awaitingAnswer;
    }

    private static int jitter(Scene scene, int tick) {
        int spread = JITTER[scene.ordinal()];
        return Math.floorMod(tick * 31 + scene.ordinal() * 17, spread + 1);
    }
}
