package dev.friendai.features.social;

import dev.friendai.foundation.companion.CompanionId;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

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
    /** A chosen conversation pair keeps the floor for a short exchange before the rotation moves on. */
    public static final int PARTNER_EXCHANGE_TICKS = 600;

    private int nextAllowedAt;
    private int lastOwnerAt = Integer.MIN_VALUE / 2;
    private int lastWorkAt = Integer.MIN_VALUE / 2;
    private int backoff;
    private boolean awaitingAnswer;
    private boolean preferTeammate = true;
    private final Map<CompanionId, Integer> speakerTurns = new HashMap<>();
    private final Map<CompanionId, Integer> partnerTurns = new HashMap<>();
    private CompanionId activePartner;
    private int activePartnerUntil;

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
        // An awaited answer consumes the silence backoff this question raised; an unpaid question keeps it.
        if (awaitingAnswer) {
            backoff = 0;
        }
        awaitingAnswer = false;
        releasePartner();
    }

    /** Keeps ambient conversation quiet after the companion itself delivered a line. */
    public void companionSpoke(int tick) {
        lastOwnerAt = tick;
    }

    public boolean prefersTeammate() {
        return preferTeammate;
    }
    /** A possible conversation partner and how far it stands from the speaker. */
    public record Partner(CompanionId id, double distance) {}

    /**
     * Picks the eligible partner to address next: a pair already in a short exchange keeps the floor, otherwise the
     * partner who has received the fewest openings goes first, with distance and stable identity breaking ties. The
     * caller passes only currently available, in-earshot partners, so a busy or distant body is never chosen.
     */
    public Optional<CompanionId> choosePartner(List<Partner> eligible, int tick) {
        if (eligible == null || eligible.isEmpty()) {
            return Optional.empty();
        }
        if (activePartner != null && tick < activePartnerUntil) {
            for (Partner candidate : eligible) {
                if (candidate.id().equals(activePartner)) {
                    return Optional.of(activePartner);
                }
            }
        }
        activePartner = null;
        return eligible.stream()
                .min(Comparator.comparingInt((Partner p) -> partnerTurns.getOrDefault(p.id(), 0))
                        .thenComparingDouble(Partner::distance)
                        .thenComparing(p -> p.id()))
                .map(Partner::id);
    }

    /** Records one teammate opening to the chosen partner and holds the pair for a short exchange. */
    public void partnerSpoke(CompanionId partner, int tick) {
        if (partner == null) {
            return;
        }
        partnerTurns.merge(partner, 1, Integer::sum);
        activePartner = partner;
        activePartnerUntil = tick + PARTNER_EXCHANGE_TICKS;
    }

    /** Releases the reserved pair early, for example when the owner interrupts with a line. */
    public void releasePartner() {
        activePartner = null;
        activePartnerUntil = 0;
    }

    public Optional<CompanionId> activePartner(int tick) {
        return activePartner != null && tick < activePartnerUntil ? Optional.of(activePartner) : Optional.empty();
    }

    /** How many unprompted topics this companion has opened, for fair speaker rotation. */
    public int speakerTurns(CompanionId speaker) {
        return speaker == null ? 0 : speakerTurns.getOrDefault(speaker, 0);
    }

    /** Records that one companion opened a line, so the next opportunity can go to a quieter member. */
    public void speakerOpened(CompanionId speaker) {
        if (speaker != null) {
            speakerTurns.merge(speaker, 1, Integer::sum);
        }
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
