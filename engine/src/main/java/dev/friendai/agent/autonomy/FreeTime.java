package dev.friendai.agent.autonomy;

import dev.friendai.foundation.companion.CompanionId;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * One owner's free-time state. Immutable; {@link FreeTimeService} replaces it on every change.
 *
 * @param origin why free time is on; meaningless while it is off
 * @param wish the owner's optional hint, like "focus on food"
 * @param shift the shift in progress, or null
 * @param awaitingChoice a director turn was asked to choose an activity and has not done so yet
 * @param history finished shifts, newest first
 * @param lessons what failed shifts taught, oldest first
 * @param cooldownUntil needs that recently failed, with the time they may come back
 * @param away lines saved for an owner who was not there to hear them, oldest first
 */
public record FreeTime(
        boolean on,
        Origin origin,
        String wish,
        long sinceMillis,
        Shift shift,
        boolean awaitingChoice,
        long nextShiftId,
        List<ShiftRecord> history,
        List<String> lessons,
        Map<NeedKind, Long> cooldownUntil,
        List<String> away,
        Map<CompanionId, Shift> companionShifts,
        Set<CompanionId> awaitingCompanions,
        Map<CompanionId, Map<NeedKind, Long>> companionCooldowns,
        Map<CompanionId, DevelopmentPlan.State> development,
        FreeTimePriority priority) {

    public static final int MAX_HISTORY = 5;
    public static final int MAX_LESSONS = 5;
    public static final int MAX_LESSON = 160;
    public static final int MAX_WISH = 160;
    public static final int MAX_AWAY = 8;

    public static final FreeTime OFF =
            new FreeTime(false, Origin.COMMAND, "", 0, null, false, 1, List.of(), List.of(), Map.of(), List.of());

    /** The single-companion shape: one legacy shift and no per-companion map. */
    public FreeTime(
            boolean on,
            Origin origin,
            String wish,
            long sinceMillis,
            Shift shift,
            boolean awaitingChoice,
            long nextShiftId,
            List<ShiftRecord> history,
            List<String> lessons,
            Map<NeedKind, Long> cooldownUntil,
            List<String> away) {
        this(
                on,
                origin,
                wish,
                sinceMillis,
                shift,
                awaitingChoice,
                nextShiftId,
                history,
                lessons,
                cooldownUntil,
                away,
                Map.of(),
                Set.of(),
                Map.of(),
                Map.of(),
                FreeTimePriority.NONE);
    }

    /** The roster shape without per-companion cooldowns. */
    public FreeTime(
            boolean on,
            Origin origin,
            String wish,
            long sinceMillis,
            Shift shift,
            boolean awaitingChoice,
            long nextShiftId,
            List<ShiftRecord> history,
            List<String> lessons,
            Map<NeedKind, Long> cooldownUntil,
            List<String> away,
            Map<CompanionId, Shift> companionShifts,
            Set<CompanionId> awaitingCompanions) {
        this(
                on,
                origin,
                wish,
                sinceMillis,
                shift,
                awaitingChoice,
                nextShiftId,
                history,
                lessons,
                cooldownUntil,
                away,
                companionShifts,
                awaitingCompanions,
                Map.of(),
                Map.of(),
                FreeTimePriority.NONE);
    }

    /** The roster shape with per-companion cooldowns but no stored development milestones yet. */
    public FreeTime(
            boolean on,
            Origin origin,
            String wish,
            long sinceMillis,
            Shift shift,
            boolean awaitingChoice,
            long nextShiftId,
            List<ShiftRecord> history,
            List<String> lessons,
            Map<NeedKind, Long> cooldownUntil,
            List<String> away,
            Map<CompanionId, Shift> companionShifts,
            Set<CompanionId> awaitingCompanions,
            Map<CompanionId, Map<NeedKind, Long>> companionCooldowns) {
        this(
                on,
                origin,
                wish,
                sinceMillis,
                shift,
                awaitingChoice,
                nextShiftId,
                history,
                lessons,
                cooldownUntil,
                away,
                companionShifts,
                awaitingCompanions,
                companionCooldowns,
                Map.of(),
                FreeTimePriority.NONE);
    }

    /** The stored development map without an explicit owner preference yet. */
    public FreeTime(
            boolean on,
            Origin origin,
            String wish,
            long sinceMillis,
            Shift shift,
            boolean awaitingChoice,
            long nextShiftId,
            List<ShiftRecord> history,
            List<String> lessons,
            Map<NeedKind, Long> cooldownUntil,
            List<String> away,
            Map<CompanionId, Shift> companionShifts,
            Set<CompanionId> awaitingCompanions,
            Map<CompanionId, Map<NeedKind, Long>> companionCooldowns,
            Map<CompanionId, DevelopmentPlan.State> development) {
        this(
                on,
                origin,
                wish,
                sinceMillis,
                shift,
                awaitingChoice,
                nextShiftId,
                history,
                lessons,
                cooldownUntil,
                away,
                companionShifts,
                awaitingCompanions,
                companionCooldowns,
                development,
                FreeTimePriority.NONE);
    }

    /** Why free time began. */
    public enum Origin {
        COMMAND,
        IDLE
    }

    public FreeTime {
        origin = origin == null ? Origin.COMMAND : origin;
        wish = cut(wish == null ? "" : wish.strip(), MAX_WISH);
        nextShiftId = Math.max(1, nextShiftId);
        history = history == null ? List.of() : List.copyOf(history.subList(0, Math.min(history.size(), MAX_HISTORY)));
        lessons = lessons == null
                ? List.of()
                : lessons.stream()
                        .skip(Math.max(0, lessons.size() - MAX_LESSONS))
                        .map(lesson -> cut(lesson, MAX_LESSON))
                        .toList();
        cooldownUntil =
                cooldownUntil == null || cooldownUntil.isEmpty() ? Map.of() : Map.copyOf(new EnumMap<>(cooldownUntil));
        away = away == null ? List.of() : List.copyOf(away.subList(Math.max(0, away.size() - MAX_AWAY), away.size()));
        Map<CompanionId, Shift> shifts = new LinkedHashMap<>();
        if (companionShifts != null) {
            companionShifts.forEach((companion, value) -> {
                if (companion != null && value != null) {
                    shifts.put(companion, value);
                }
            });
        }
        if (shift != null && shift.companion() != null) {
            shifts.putIfAbsent(shift.companion(), shift);
        }
        companionShifts = Collections.unmodifiableMap(shifts);
        Set<CompanionId> choices = new LinkedHashSet<>();
        if (awaitingCompanions != null) {
            for (CompanionId companion : awaitingCompanions) {
                if (companion != null) choices.add(companion);
            }
        }
        awaitingCompanions = Collections.unmodifiableSet(choices);
        // Keep a total order inside each need map so equality and saved JSON are stable.
        Map<CompanionId, Map<NeedKind, Long>> byBody = new LinkedHashMap<>();
        if (companionCooldowns != null) {
            companionCooldowns.forEach((companion, cooldowns) -> {
                if (companion != null && cooldowns != null && !cooldowns.isEmpty()) {
                    Map<NeedKind, Long> sorted = new EnumMap<>(NeedKind.class);
                    sorted.putAll(cooldowns);
                    byBody.put(companion, Collections.unmodifiableMap(sorted));
                }
            });
        }
        companionCooldowns = Collections.unmodifiableMap(byBody);
        Map<CompanionId, DevelopmentPlan.State> milestones = new LinkedHashMap<>();
        if (development != null) {
            development.forEach((companion, state) -> {
                if (companion != null && state != null && state.active()) milestones.put(companion, state);
            });
        }
        development = Collections.unmodifiableMap(milestones);
        priority = priority == null ? FreeTimePriority.NONE : priority;
    }

    /** The durable development milestone for one companion, or null when none is active. */
    public DevelopmentPlan.State developmentFor(CompanionId companion) {
        return companion == null ? null : development.get(companion);
    }

    /** The milestone shown by owner status: the active shift body's, else the first stored one. */
    public DevelopmentPlan.State activeDevelopment() {
        for (Shift active : companionShifts.values()) {
            if (active.companion() != null && development.containsKey(active.companion())) {
                return development.get(active.companion());
            }
        }
        return development.isEmpty() ? null : development.values().iterator().next();
    }

    /** The shift owned by one companion, falling back to the legacy single shift. */
    public Shift shiftFor(CompanionId companion) {
        if (companion != null) {
            Shift own = companionShifts.get(companion);
            if (own != null) return own;
        }
        if (shift != null && (companion == null || shift.companion() == null || companion.equals(shift.companion()))) {
            return shift;
        }
        return null;
    }

    /** Whether one companion is waiting for a director choice; a legacy direct choice applies when none is named. */
    public boolean awaitingChoiceFor(CompanionId companion) {
        if (companion != null && awaitingCompanions.contains(companion)) {
            return true;
        }
        return awaitingChoice && awaitingCompanions.isEmpty();
    }

    /**
     * The cooldowns that apply to one companion: its own failures when body-scoped cooldowns exist, or the legacy
     * owner-wide map for a pre-scope save or a single-body state.
     */
    public Map<NeedKind, Long> cooldownFor(CompanionId companion) {
        if (companion != null && companionCooldowns.containsKey(companion)) {
            return companionCooldowns.get(companion);
        }
        if (companionCooldowns.isEmpty()) return cooldownUntil;
        return Map.of();
    }

    /** A policy view of this state for one companion: its own shift, choice and cooldowns standing in the slots. */
    public FreeTime forCompanion(CompanionId companion) {
        return new FreeTime(
                on,
                origin,
                wish,
                sinceMillis,
                shiftFor(companion),
                awaitingChoiceFor(companion),
                nextShiftId,
                history,
                lessons,
                cooldownFor(companion),
                away,
                companionShifts,
                awaitingCompanions,
                companionCooldowns,
                development,
                priority);
    }

    /** Every active shift, in insertion order, for owner-wide stop and reporting. */
    public List<Shift> activeShifts() {
        return List.copyOf(companionShifts.values());
    }

    /**
     * The active shift with this id, whichever companion owns it. A shift id is unique per owner record, so planning
     * a sibling's shift by id must not resolve the owner's newest shift and then fail its identity check.
     */
    public Shift shiftById(long shiftId) {
        if (shiftId <= 0) return null;
        for (Shift active : companionShifts.values()) {
            if (active.id() == shiftId) return active;
        }
        if (shift != null && shift.id() == shiftId) return shift;
        return null;
    }

    static String cut(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max);
    }
}
