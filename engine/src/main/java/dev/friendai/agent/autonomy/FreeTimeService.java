package dev.friendai.agent.autonomy;

import dev.friendai.foundation.companion.CompanionId;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongPredicate;
import java.util.function.UnaryOperator;

/**
 * One cached {@link FreeTime} per owner, loaded and saved through {@link FreeTimeRepository} so free time outlives
 * the companion entity and restarts. Every mutation saves. Server thread only.
 */
public final class FreeTimeService {
    /** The summary recorded when a saved shift's execution plan did not come back. */
    static final String ORPHANED_SHIFT = "the saved work plan was not restored";

    private final FreeTimeRepository repository;
    private final Map<UUID, FreeTime> states = new HashMap<>();
    private final Map<UUID, Long> lastEnd = new HashMap<>();

    public FreeTimeService(FreeTimeRepository repository) {
        this.repository = repository;
    }

    /** The owner's state, loaded by the repository on first use; a missing or broken save is {@link FreeTime#OFF}. */
    public FreeTime state(UUID owner) {
        return states.computeIfAbsent(owner, repository::state);
    }

    /** Turns free time on; when it is already on, only the wish changes. */
    public FreeTime start(UUID owner, FreeTime.Origin origin, String wish, long now) {
        return update(owner, s -> {
            if (s.on()) {
                return with(
                        s,
                        s.on(),
                        s.origin(),
                        wish,
                        s.sinceMillis(),
                        s.shift(),
                        s.awaitingChoice(),
                        s.nextShiftId(),
                        s.history(),
                        s.cooldownUntil(),
                        s.companionShifts(),
                        s.awaitingCompanions());
            }
            return with(
                    s,
                    true,
                    origin,
                    wish,
                    now,
                    null,
                    false,
                    s.nextShiftId(),
                    s.history(),
                    s.cooldownUntil(),
                    Map.of(),
                    Set.of());
        });
    }

    /** Turns free time off, closing every shift in progress as failed with {@code reason}. */
    public FreeTime stop(UUID owner, String reason, long now) {
        return stop(owner, reason, now, ShiftStopWhen.OWNER_SPOKE);
    }

    /** As above, recording the stop condition the audit keeps for the closed shift. */
    public FreeTime stop(UUID owner, String reason, long now, ShiftStopWhen stopWhen) {
        lastEnd.put(owner, now);
        return update(owner, s -> {
            List<ShiftRecord> history = new ArrayList<>();
            for (Shift shift : s.activeShifts()) {
                history.add(record(shift, false, reason, now, stopWhen));
            }
            if (s.shift() != null && s.companionShifts().isEmpty()) {
                history.add(record(s.shift(), false, reason, now, stopWhen));
            }
            history.addAll(s.history());
            return with(
                    s,
                    false,
                    s.origin(),
                    "",
                    0,
                    null,
                    false,
                    s.nextShiftId(),
                    history,
                    s.cooldownUntil(),
                    Map.of(),
                    Set.of());
        });
    }

    /**
     * Ends only one companion's shift, leaving every sibling shift open. The owner's stop or dismissal of that body is
     * scoped to it: another companion's free time keeps running, and a shift elsewhere is not reported as ended.
     */
    public FreeTime stopShift(UUID owner, CompanionId companion, String reason, long now, ShiftStopWhen stopWhen) {
        return update(owner, s -> {
            Shift current = s.shiftFor(companion);
            if (current == null) return s;
            Map<CompanionId, Shift> shifts = new LinkedHashMap<>(s.companionShifts());
            if (companion != null) {
                shifts.remove(companion);
            } else {
                // A legacy single shift with no per-companion map is the one the owner addressed.
                return with(
                        s,
                        s.on(),
                        s.origin(),
                        "",
                        s.sinceMillis(),
                        null,
                        false,
                        s.nextShiftId(),
                        prependRecord(s, current, false, reason, now, stopWhen),
                        s.cooldownUntil(),
                        Map.of(),
                        s.awaitingCompanions());
            }
            boolean anyLeft = !shifts.isEmpty();
            return with(
                    s,
                    anyLeft && s.on(),
                    s.origin(),
                    s.wish(),
                    s.sinceMillis(),
                    lead(shifts),
                    s.awaitingChoice(),
                    s.nextShiftId(),
                    prependRecord(s, current, false, reason, now, stopWhen),
                    s.cooldownUntil(),
                    shifts,
                    s.awaitingCompanions());
        });
    }

    private static List<ShiftRecord> prependRecord(
            FreeTime s, Shift shift, boolean success, String summary, long now, ShiftStopWhen stopWhen) {
        List<ShiftRecord> history = new ArrayList<>();
        history.add(record(shift, success, summary, now, stopWhen));
        history.addAll(s.history());
        return history;
    }

    /** When free time last ended in this server run; zero when it has not. */
    public long lastEndMillis(UUID owner) {
        return lastEnd.getOrDefault(owner, 0L);
    }

    /** A director turn was asked to choose an activity; no companion is named, so it applies to any legacy choice. */
    public FreeTime awaitChoice(UUID owner) {
        return update(
                owner,
                s -> with(
                        s,
                        s.on(),
                        s.origin(),
                        s.wish(),
                        s.sinceMillis(),
                        s.shift(),
                        true,
                        s.nextShiftId(),
                        s.history(),
                        s.cooldownUntil(),
                        s.companionShifts(),
                        s.awaitingCompanions()));
    }

    /** A specific companion was asked to choose an activity. */
    public FreeTime awaitChoice(UUID owner, CompanionId companion) {
        return update(owner, s -> {
            Set<CompanionId> choices = new LinkedHashSet<>(s.awaitingCompanions());
            if (companion != null) choices.add(companion);
            return with(
                    s,
                    s.on(),
                    s.origin(),
                    s.wish(),
                    s.sinceMillis(),
                    s.shift(),
                    !choices.isEmpty(),
                    s.nextShiftId(),
                    s.history(),
                    s.cooldownUntil(),
                    s.companionShifts(),
                    choices);
        });
    }

    /** The director turn ended without a choice on any companion (legacy owner-wide clear). */
    public FreeTime clearChoice(UUID owner) {
        return update(
                owner,
                s -> with(
                        s,
                        s.on(),
                        s.origin(),
                        s.wish(),
                        s.sinceMillis(),
                        s.shift(),
                        false,
                        s.nextShiftId(),
                        s.history(),
                        s.cooldownUntil(),
                        s.companionShifts(),
                        Set.of()));
    }

    /** One companion's director turn ended; siblings' pending choices stay intact. */
    public FreeTime clearChoice(UUID owner, CompanionId companion) {
        return update(owner, s -> {
            Set<CompanionId> choices = new LinkedHashSet<>(s.awaitingCompanions());
            if (companion != null) choices.remove(companion);
            return with(
                    s,
                    s.on(),
                    s.origin(),
                    s.wish(),
                    s.sinceMillis(),
                    s.shift(),
                    !choices.isEmpty(),
                    s.nextShiftId(),
                    s.history(),
                    s.cooldownUntil(),
                    s.companionShifts(),
                    choices);
        });
    }

    public FreeTime beginShift(
            UUID owner,
            String goal,
            List<String> criteria,
            String why,
            NeedKind need,
            boolean reflex,
            long now,
            long deadline) {
        return beginShift(owner, null, goal, criteria, why, need, reflex, now, deadline);
    }

    public FreeTime beginShift(
            UUID owner,
            CompanionId companion,
            String goal,
            List<String> criteria,
            String why,
            NeedKind need,
            boolean reflex,
            long now,
            long deadline) {
        return update(owner, s -> {
            Shift shift = new Shift(s.nextShiftId(), goal, criteria, why, 0, now, deadline, reflex, need)
                    .withCompanion(companion);
            Map<CompanionId, Shift> shifts = new LinkedHashMap<>(s.companionShifts());
            Set<CompanionId> choices = new LinkedHashSet<>(s.awaitingCompanions());
            if (companion != null) {
                shifts.put(companion, shift);
                choices.remove(companion);
            }
            return with(
                    s,
                    s.on(),
                    s.origin(),
                    s.wish(),
                    s.sinceMillis(),
                    shift,
                    !choices.isEmpty(),
                    s.nextShiftId() + 1,
                    s.history(),
                    s.cooldownUntil(),
                    shifts,
                    choices);
        });
    }

    /** Binds a legacy shift after the server found its plan on one unambiguous loaded body. */
    public FreeTime adoptShift(UUID owner, CompanionId companion) {
        return update(owner, s -> {
            Shift current = s.shift();
            if (current == null || companion == null || current.companion() != null) {
                return s;
            }
            Shift adopted = current.withCompanion(companion);
            Map<CompanionId, Shift> shifts = new LinkedHashMap<>(s.companionShifts());
            shifts.put(companion, adopted);
            return with(
                    s,
                    s.on(),
                    s.origin(),
                    s.wish(),
                    s.sinceMillis(),
                    adopted,
                    s.awaitingChoice(),
                    s.nextShiftId(),
                    s.history(),
                    s.cooldownUntil(),
                    shifts,
                    s.awaitingCompanions());
        });
    }

    public FreeTime linkPlan(UUID owner, long planId) {
        return update(owner, s -> {
            Shift current = s.shift();
            if (current == null) return s;
            Shift linked = current.withPlan(planId);
            Map<CompanionId, Shift> shifts = new LinkedHashMap<>(s.companionShifts());
            if (current.companion() != null) {
                shifts.put(current.companion(), linked);
            }
            return with(
                    s,
                    s.on(),
                    s.origin(),
                    s.wish(),
                    s.sinceMillis(),
                    linked,
                    s.awaitingChoice(),
                    s.nextShiftId(),
                    s.history(),
                    s.cooldownUntil(),
                    shifts,
                    s.awaitingCompanions());
        });
    }

    /** Links the plan to one companion's shift without touching a sibling's shift. */
    public FreeTime linkPlan(UUID owner, CompanionId companion, long planId) {
        return update(owner, s -> {
            Shift current = s.shiftFor(companion);
            if (current == null) return s;
            Shift linked = current.withPlan(planId);
            Map<CompanionId, Shift> shifts = new LinkedHashMap<>(s.companionShifts());
            if (companion != null) shifts.put(companion, linked);
            Shift legacy = companion != null && current.companion() != null && companion.equals(current.companion())
                    ? linked
                    : s.shift();
            return with(
                    s,
                    s.on(),
                    s.origin(),
                    s.wish(),
                    s.sinceMillis(),
                    legacy,
                    s.awaitingChoice(),
                    s.nextShiftId(),
                    s.history(),
                    s.cooldownUntil(),
                    shifts,
                    s.awaitingCompanions());
        });
    }

    /** Ends the current shift and records how it went; the work finished unless a caller says otherwise. */
    public FreeTime finishShift(UUID owner, boolean success, String summary, long now) {
        return finishShift(owner, success, summary, now, ShiftStopWhen.DONE);
    }

    /** As above, recording which stop condition ended the shift. */
    public FreeTime finishShift(UUID owner, boolean success, String summary, long now, ShiftStopWhen stopWhen) {
        return update(owner, s -> {
            Shift current = s.shift();
            if (current == null) return s;
            Map<CompanionId, Shift> shifts = new LinkedHashMap<>(s.companionShifts());
            if (current.companion() != null) shifts.remove(current.companion());
            List<ShiftRecord> history = new ArrayList<>();
            history.add(record(current, success, summary, now, stopWhen));
            history.addAll(s.history());
            return with(
                    s,
                    s.on(),
                    s.origin(),
                    s.wish(),
                    s.sinceMillis(),
                    lead(shifts),
                    s.awaitingChoice(),
                    s.nextShiftId(),
                    history,
                    s.cooldownUntil(),
                    shifts,
                    s.awaitingCompanions());
        });
    }

    /** Ends one companion's shift and records how it went; sibling shifts stay open. */
    public FreeTime finishShift(
            UUID owner, CompanionId companion, boolean success, String summary, long now, ShiftStopWhen stopWhen) {
        return update(owner, s -> {
            Shift current = s.shiftFor(companion);
            if (current == null) return s;
            Map<CompanionId, Shift> shifts = new LinkedHashMap<>(s.companionShifts());
            if (companion != null) shifts.remove(companion);
            List<ShiftRecord> history = new ArrayList<>();
            history.add(record(current, success, summary, now, stopWhen));
            history.addAll(s.history());
            return with(
                    s,
                    s.on(),
                    s.origin(),
                    s.wish(),
                    s.sinceMillis(),
                    lead(shifts),
                    s.awaitingChoice(),
                    s.nextShiftId(),
                    history,
                    s.cooldownUntil(),
                    shifts,
                    s.awaitingCompanions());
        });
    }

    public FreeTime cooldown(UUID owner, NeedKind need, long untilMillis) {
        return update(owner, s -> {
            Map<NeedKind, Long> cooldowns = new EnumMap<>(NeedKind.class);
            cooldowns.putAll(s.cooldownUntil());
            cooldowns.put(need, untilMillis);
            return with(
                    s,
                    s.on(),
                    s.origin(),
                    s.wish(),
                    s.sinceMillis(),
                    s.shift(),
                    s.awaitingChoice(),
                    s.nextShiftId(),
                    s.history(),
                    cooldowns,
                    s.companionShifts(),
                    s.awaitingCompanions());
        });
    }

    /** Records one companion's need cooldown, keeping the legacy owner map as a mirror for status and old readers. */
    public FreeTime cooldown(UUID owner, CompanionId companion, NeedKind need, long untilMillis) {
        return update(owner, s -> {
            Map<NeedKind, Long> legacy = new EnumMap<>(NeedKind.class);
            legacy.putAll(s.cooldownUntil());
            legacy.put(need, untilMillis);
            Map<CompanionId, Map<NeedKind, Long>> byBody = new LinkedHashMap<>();
            s.companionCooldowns().forEach((id, cooldowns) -> {
                Map<NeedKind, Long> copy = new EnumMap<>(NeedKind.class);
                copy.putAll(cooldowns);
                byBody.put(id, copy);
            });
            if (companion != null) {
                boolean migrateLegacy = s.companionCooldowns().isEmpty();
                Map<NeedKind, Long> own = byBody.computeIfAbsent(companion, id -> new EnumMap<>(NeedKind.class));
                if (migrateLegacy) own.putAll(s.cooldownUntil());
                own.put(need, untilMillis);
            }
            return new FreeTime(
                    s.on(),
                    s.origin(),
                    s.wish(),
                    s.sinceMillis(),
                    s.shift(),
                    s.awaitingChoice(),
                    s.nextShiftId(),
                    s.history(),
                    s.lessons(),
                    legacy,
                    s.away(),
                    s.companionShifts(),
                    s.awaitingCompanions(),
                    byBody,
                    s.development(),
                    s.priority());
        });
    }

    public FreeTime addLesson(UUID owner, String lesson) {
        return update(owner, s -> {
            List<String> lessons = new ArrayList<>(s.lessons());
            lessons.add(lesson);
            return new FreeTime(
                    s.on(),
                    s.origin(),
                    s.wish(),
                    s.sinceMillis(),
                    s.shift(),
                    s.awaitingChoice(),
                    s.nextShiftId(),
                    s.history(),
                    lessons,
                    s.cooldownUntil(),
                    s.away(),
                    s.companionShifts(),
                    s.awaitingCompanions(),
                    s.companionCooldowns(),
                    s.development(),
                    s.priority());
        });
    }

    /** Stores or clears one companion's durable development milestone. */
    public FreeTime setDevelopment(UUID owner, CompanionId companion, DevelopmentPlan.State state) {
        if (companion == null) return state(owner);
        return update(owner, s -> {
            if (java.util.Objects.equals(s.developmentFor(companion), state)) return s;
            Map<CompanionId, DevelopmentPlan.State> next = new LinkedHashMap<>(s.development());
            if (state == null || !state.active()) {
                next.remove(companion);
            } else {
                next.put(companion, state);
            }
            return new FreeTime(
                    s.on(),
                    s.origin(),
                    s.wish(),
                    s.sinceMillis(),
                    s.shift(),
                    s.awaitingChoice(),
                    s.nextShiftId(),
                    s.history(),
                    s.lessons(),
                    s.cooldownUntil(),
                    s.away(),
                    s.companionShifts(),
                    s.awaitingCompanions(),
                    s.companionCooldowns(),
                    next,
                    s.priority());
        });
    }

    /** Stores the lasting owner free-time preference; {@link FreeTimePriority#NONE} clears it. */
    public FreeTime setPriority(UUID owner, FreeTimePriority priority) {
        FreeTimePriority next = priority == null ? FreeTimePriority.NONE : priority;
        return update(owner, s -> {
            if (s.priority() == next) return s;
            return new FreeTime(
                    s.on(),
                    s.origin(),
                    s.wish(),
                    s.sinceMillis(),
                    s.shift(),
                    s.awaitingChoice(),
                    s.nextShiftId(),
                    s.history(),
                    s.lessons(),
                    s.cooldownUntil(),
                    s.away(),
                    s.companionShifts(),
                    s.awaitingCompanions(),
                    s.companionCooldowns(),
                    s.development(),
                    next);
        });
    }

    /** Applies a change and saves it through the repository. */
    public FreeTime update(UUID owner, UnaryOperator<FreeTime> change) {
        FreeTime next = change.apply(state(owner));
        states.put(owner, next);
        repository.save(owner, next);
        return next;
    }

    /**
     * Reconciles a bound shift only after its own queue has restored. A legacy shift can refer to any body's
     * queue, so the server will identify its companion once the loaded queues can be considered together.
     */
    public FreeTime reconcileRestoredPlan(
            UUID owner, CompanionId companion, LongPredicate restoredPlanExists, long nowMillis) {
        FreeTime current = state(owner);
        Shift shift = current.shiftFor(companion);
        if (shift == null
                || companion == null
                || !companion.equals(shift.companion())
                || shift.planId() != 0 && restoredPlanExists.test(shift.planId())) {
            return current;
        }
        return finishShift(owner, companion, false, ORPHANED_SHIFT, nowMillis, ShiftStopWhen.WORK_CONFLICTS);
    }

    private static Shift lead(Map<CompanionId, Shift> shifts) {
        return shifts.isEmpty() ? null : shifts.values().iterator().next();
    }

    private static ShiftRecord record(Shift shift, boolean success, String summary, long now, ShiftStopWhen stopWhen) {
        return new ShiftRecord(shift.id(), shift.goal(), shift.need(), success, summary, now, stopWhen);
    }

    private static FreeTime with(
            FreeTime s,
            boolean on,
            FreeTime.Origin origin,
            String wish,
            long since,
            Shift shift,
            boolean awaiting,
            long nextShift,
            List<ShiftRecord> history,
            Map<NeedKind, Long> cooldowns,
            Map<CompanionId, Shift> shifts,
            Set<CompanionId> awaitingCompanions) {
        return new FreeTime(
                on,
                origin,
                wish,
                since,
                shift,
                awaiting,
                nextShift,
                history,
                s.lessons(),
                cooldowns,
                s.away(),
                shifts,
                awaitingCompanions,
                s.companionCooldowns(),
                s.development(),
                s.priority());
    }
}
