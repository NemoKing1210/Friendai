package dev.friendai.agent.recover;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * What one goal has actually tried, and what it was only advised.
 *
 * <p>The advice a diagnosis prints is not evidence: a remedy the companion was told about, and never ran, must not
 * count against its repeat allowance. Only a remedy that was admitted and then genuinely failed is spent, and a
 * remedy whose prerequisite changed since that failure may be offered again. An observation tool never spends
 * anything, so looking around cannot exhaust a repair budget.
 *
 * <p>The ledger is bounded per goal and holds plain strings, so it can live beside the board without changing the
 * saved goal format. A goal that leaves the board is dropped by {@link #forget(long)} on the existing board paths.
 */
public final class TriedRemedies {
    /** How many goals keep a ledger at once; bounded so a long session cannot grow it. */
    static final int MAX_GOALS = 16;

    /** How many spent remedies one goal remembers. */
    static final int MAX_SPENT = 12;

    /** A remedy that failed, with the key of the situation it failed in. */
    public record Attempt(String remedy, String context) {}

    private record Ledger(Set<String> suggested, Map<String, String> spent) {}

    private final Map<Long, Ledger> goals = new LinkedHashMap<>();

    /** Notes what a diagnosis advised, without spending anything. */
    public void advised(long goalId, Iterable<String> remedies) {
        if (goalId <= 0 || remedies == null) return;
        Ledger ledger = ledger(goalId);
        for (String remedy : remedies) {
            String key = canonical(remedy);
            if (!key.isEmpty()) ledger.suggested().add(key);
        }
    }

    /**
     * Records a remedy the companion actually ran in {@code context} (the tool and the cause it was addressing) and
     * that failed. A remedy that was never advised is still spent: an admitted attempt is the strongest evidence.
     */
    public void failed(long goalId, String remedy, String context) {
        if (goalId <= 0 || remedy == null) return;
        String key = canonical(remedy);
        if (key.isEmpty()) return;
        Ledger ledger = ledger(goalId);
        ledger.suggested().add(key);
        ledger.spent().put(key, context == null ? "" : context);
        while (ledger.spent().size() > MAX_SPENT) {
            String eldest = ledger.spent().keySet().iterator().next();
            ledger.spent().remove(eldest);
        }
    }

    /** A remedy that succeeded is no longer a spent failure; a later identical problem may offer it again. */
    public void succeeded(long goalId, String remedy) {
        if (goalId <= 0 || remedy == null) return;
        Ledger ledger = goals.get(goalId);
        if (ledger != null) ledger.spent().remove(canonical(remedy));
    }

    /**
     * Whether {@code remedy} may be offered in {@code context}: it is not offered when it already failed in the same
     * situation, but a changed prerequisite (a different context key) makes it worth trying again.
     */
    public boolean mayOffer(long goalId, String remedy, String context) {
        return !failedInSameContext(goalId, remedy, context);
    }

    /**
     * True when this remedy did fail before, but in another situation, so the earlier failure no longer describes the
     * world. This is the only case where a remedy already recorded as tried may be offered again.
     */
    public boolean changedContext(long goalId, String remedy, String context) {
        Ledger ledger = goals.get(goalId);
        if (ledger == null) return false;
        String failedIn = ledger.spent().get(canonical(remedy));
        return failedIn != null && !failedIn.equals(context == null ? "" : context);
    }

    /** True when this remedy already failed in exactly this situation. */
    public boolean failedInSameContext(long goalId, String remedy, String context) {
        Ledger ledger = goals.get(goalId);
        if (ledger == null) return false;
        String failedIn = ledger.spent().get(canonical(remedy));
        return failedIn != null && failedIn.equals(context == null ? "" : context);
    }

    /** The remedies that actually failed here, for a lesson note; advice alone is never in this set. */
    public Set<String> spent(long goalId) {
        Ledger ledger = goals.get(goalId);
        return ledger == null ? Set.of() : Set.copyOf(ledger.spent().keySet());
    }

    /** Whether the remedy was ever advised or tried; distinct from having failed. */
    public boolean known(long goalId, String remedy) {
        Ledger ledger = goals.get(goalId);
        if (ledger == null) return false;
        String key = canonical(remedy);
        return ledger.suggested().contains(key) || ledger.spent().containsKey(key);
    }

    /** The context a remedy failed in, when it did. */
    public Optional<String> failedIn(long goalId, String remedy) {
        Ledger ledger = goals.get(goalId);
        if (ledger == null) return Optional.empty();
        return Optional.ofNullable(ledger.spent().get(canonical(remedy)));
    }

    /** Drops a goal that is no longer on the board. */
    public void forget(long goalId) {
        goals.remove(goalId);
    }

    private Ledger ledger(long goalId) {
        Ledger ledger = goals.get(goalId);
        if (ledger != null) {
            // Touch the entry so the least recently used goal is the one evicted first.
            goals.remove(goalId);
            goals.put(goalId, ledger);
            return ledger;
        }
        Ledger fresh = new Ledger(new LinkedHashSet<>(), new LinkedHashMap<>());
        goals.put(goalId, fresh);
        while (goals.size() > MAX_GOALS) {
            goals.remove(goals.keySet().iterator().next());
        }
        return fresh;
    }

    private static String canonical(String remedy) {
        return remedy == null ? "" : remedy.strip();
    }
}
