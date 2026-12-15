package dev.friendai.agent.perception;

import dev.friendai.foundation.companion.CompanionId;
import java.util.List;
import java.util.Locale;

/**
 * One other companion of the same owner, as far as this companion can see it.
 *
 * <p>Only facts a loaded body already publishes are collected: the logical identity, the name it answers to, its
 * distance and a short activity word. A sibling's private task text never enters this view, because a teammate is
 * something the companion perceives, not a channel for another companion's conversation.
 *
 * @param id the teammate's stable identity, so a follow-up order can address it
 * @param name its addressable name
 * @param distance distance in blocks from the observing body, always finite and non-negative
 * @param activity one of {@code idle}, {@code working}, {@code paused} or {@code down}
 * @param observedTick the game tick the observation was captured, so a stale entry can be dropped
 * @param leader whether this teammate is the owner's leader companion
 */
public record TeammateView(
        CompanionId id, String name, double distance, String activity, long observedTick, boolean leader) {

    /** A teammate entry from before the leader role existed; it is simply not the leader. */
    public TeammateView(CompanionId id, String name, double distance, String activity, long observedTick) {
        this(id, name, distance, activity, observedTick, false);
    }

    /** The most teammates one snapshot lists; the execution contract asks for at most eight visible entries. */
    public static final int MAX_VISIBLE = 8;

    public TeammateView {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("a teammate needs a name to be addressable");
        }
        if (!Double.isFinite(distance) || distance < 0) {
            throw new IllegalArgumentException("distance must be finite and non-negative");
        }
    }

    /** The prompt line for this teammate: name, distance, what it is doing and its role, nothing it said. */
    public String toPromptText() {
        return name + " (" + String.format(Locale.ROOT, "%.1f", distance) + " blocks, " + activity
                + (leader ? ", leader" : "") + ")";
    }

    /**
     * Keeps the nearest {@link #MAX_VISIBLE} teammates and drops the rest.
     *
     * <p>The order is by distance, then identity, so two runs over the same world produce the same list: a prompt
     * that reshuffles itself turn after turn defeats the provider cache and reads as change to the model.
     */
    public static List<TeammateView> visible(List<TeammateView> all) {
        if (all == null || all.isEmpty()) {
            return List.of();
        }
        return all.stream()
                .sorted(java.util.Comparator.comparingDouble(TeammateView::distance)
                        .thenComparing(TeammateView::id))
                .limit(MAX_VISIBLE)
                .toList();
    }
}
