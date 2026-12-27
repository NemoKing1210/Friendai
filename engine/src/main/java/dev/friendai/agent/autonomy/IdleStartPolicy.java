package dev.friendai.agent.autonomy;

import dev.friendai.agent.turn.AgentSettings.Initiative;

/** Decides when a companion left without work starts free time by itself. */
public final class IdleStartPolicy {
    /** An autonomous companion does not wait the full owner-order idle spell before starting its own work. */
    public static final int AUTONOMOUS_IDLE_MINUTES = 2;

    private IdleStartPolicy() {}

    /**
     * @param queueIdle nothing runs and nothing is queued
     * @param lastFreeTimeEndMillis when free time last ended; an idle restart needs a fresh full idle period
     */
    public static boolean shouldStart(
            FreeTime state,
            FreeTimeSettings s,
            Initiative ceiling,
            boolean ownerGoalActive,
            boolean queueIdle,
            boolean inCombatOrPaused,
            boolean ownerOnline,
            long nowMillis,
            long lastOwnerActivityMillis,
            long lastFreeTimeEndMillis) {
        if (state.on() || !s.enabled() || !s.idleStart() || ceiling == Initiative.PASSIVE) {
            return false;
        }
        if (ownerGoalActive || !queueIdle || inCombatOrPaused || (!ownerOnline && !s.whileOffline())) {
            return false;
        }
        long quietSince = Math.max(lastOwnerActivityMillis, lastFreeTimeEndMillis);
        long idleMinutes = s.idleMinutes();
        if (ceiling == Initiative.AUTONOMOUS) {
            idleMinutes = Math.min(idleMinutes, AUTONOMOUS_IDLE_MINUTES);
        }
        return nowMillis - quietSince >= idleMinutes * 60_000L;
    }
}
