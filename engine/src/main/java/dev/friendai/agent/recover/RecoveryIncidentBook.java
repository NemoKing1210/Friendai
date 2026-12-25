package dev.friendai.agent.recover;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * The one blocked job a recovery episode belongs to, and the remedies already spent on it.
 *
 * <p>A plan that cannot continue opens an incident for the job it stopped at. Every later stand-alone failure is a
 * remedy of that incident, whatever tool started it and whatever the wording of the cause, so a chain of unrelated
 * jobs cannot reset the same blocker. The counter only takes account of facts that actually changed: the {@code
 * facts:} labels of an outcome are compared with digits erased, so a shifted coordinate or a different stack size
 * buys no new budget. After {@link #FAILURE_BUDGET} failures without progress the incident is paused and the turn
 * that carries it sends no tools, so the companion reports one blocker instead of trying again.
 *
 * <p>This is a runtime memory, not persisted state: a reload starts a fresh episode, and an owner line, a settled
 * plan, a cancellation or an applied repair ends the current one.
 */
public final class RecoveryIncidentBook {
    /** Failed or no-progress remedies allowed for one incident before the turn offers no tools. */
    public static final int FAILURE_BUDGET = 3;

    static final int MAX_INCIDENTS = 8;
    static final int MAX_REMEDIES = 6;
    private static final int MAX_SUGGESTIONS = 6;
    private static final int MAX_ADVICE = 12;
    private static final int MAX_DETAIL = 120;
    private static final Set<String> SUBJECT_STOP_WORDS =
            Set.of("the", "and", "for", "with", "from", "was", "were", "are", "this", "that", "then", "into", "near");
    private static final String FACTS_PREFIX = "facts: ";

    /** What the model and the owner line may read about the open incident. */
    public record View(long planId, long jobId, FailureKind kind, String detail, int failures, List<String> remedies) {
        public View {
            remedies = List.copyOf(remedies);
        }
    }

    private record Incident(
            long planId,
            long jobId,
            FailureKind kind,
            String detail,
            Set<String> evidence,
            int failures,
            List<String> remedies) {}

    /**
     * One verified workaround learned from a recovery episode: the typed cause and evidence that opened it, the tool
     * that actually succeeded, and the observed outcome that proved the intervention worked. Advice is scoped to the
     * condition's evidence and is retired when a later observation contradicts that evidence.
     */
    public record Advice(
            FailureKind kind,
            String detail,
            Set<String> conditionEvidence,
            String remedy,
            Set<String> outcomeEvidence) {
        public Advice {
            kind = kind == null ? FailureKind.UNKNOWN : kind;
            detail = detail == null ? "" : detail;
            conditionEvidence = Set.copyOf(conditionEvidence == null ? Set.of() : conditionEvidence);
            remedy = remedy == null ? "" : remedy;
            outcomeEvidence = Set.copyOf(outcomeEvidence == null ? Set.of() : outcomeEvidence);
        }
    }

    private final RecoveryAdvisor advisor;
    /** Insertion order is least recently touched first; re-touching an incident moves it to the end. */
    private final LinkedHashMap<String, Incident> incidents = new LinkedHashMap<>();
    /** Model-facing remedies each incident's diagnosis offered; an untried executable one keeps the turn open. */
    private final LinkedHashMap<String, Set<String>> suggestedRemedies = new LinkedHashMap<>();

    /** Bounded verified workarounds, kept across incident settlement and cancellation until contradicted. */
    private final List<Advice> advice = new ArrayList<>();

    private String activeKey;

    public RecoveryIncidentBook(RecoveryAdvisor advisor) {
        this.advisor = Objects.requireNonNull(advisor);
    }

    /**
     * A plan cannot continue at one job. Repeating the same blocked job charges the same incident; a block names the
     * episode even when the plan's own failure arrived after other work.
     */
    public void blocked(long planId, long jobId, String tool, String reason, String extra) {
        observed(extra);
        Diagnosis diagnosis = advisor.diagnose(tool, reason, Set.of());
        Incident active = activeIncident();
        // A second plan that blocks while the first one is still stuck is another failed remedy, not a new episode:
        // otherwise every replacement plan would buy a fresh budget and the chain would never stop.
        boolean anotherPlanOrJob =
                active != null && active.planId() > 0 && (active.planId() != planId || active.jobId() != jobId);
        if (anotherPlanOrJob) {
            noteSuggestions(activeKey, diagnosis);
            put(activeKey, charge(active, tool, evidenceOf(extra)));
            return;
        }
        String key = "plan:" + planId + ":" + jobId;
        Incident incident = incidents.getOrDefault(
                key, new Incident(planId, jobId, diagnosis.kind(), detail(diagnosis), Set.of(), 0, List.of()));
        noteSuggestions(key, diagnosis);
        put(key, charge(incident, tool, evidenceOf(extra)));
        activeKey = key;
    }

    /**
     * A task failed. While an incident is open this failure is one of its remedies; otherwise a typed cause opens an
     * incident of its own. An unclassifiable failure forms no incident, because grouping unrelated causes would gate
     * work that has nothing to do with the blocker.
     *
     * @param planId the queue plan that owned the task, or zero for a stand-alone job
     */
    public void failed(long planId, String tool, String summary, String extra) {
        observed(extra);
        Diagnosis diagnosis = advisor.diagnose(tool, summary, Set.of());
        Set<String> evidence = evidenceOf(extra);
        Incident active = activeIncident();
        // Everything that fails while a blocked plan is open is a remedy of that episode: the companion reaches for
        // another tool, another plan or another site, and none of it resets the blocker. A direct incident takes
        // only the same typed cause: another wording or shifted coordinates must not reset it, but a genuinely
        // different cause is a different trouble.
        boolean remedyOfTheOpenPlan = active != null && active.planId() > 0;
        boolean sameDirectCause = active != null
                && active.planId() == 0
                && planId == 0
                && diagnosis.kind() == active.kind()
                && normalize(diagnosis.detail()).equals(normalize(active.detail()));
        if (remedyOfTheOpenPlan || sameDirectCause) {
            String key = activeKey;
            noteSuggestions(key, diagnosis);
            put(key, charge(active, tool, evidence));
            activeKey = key;
            return;
        }
        if (diagnosis.kind() == FailureKind.UNKNOWN) {
            return;
        }
        String key = planId > 0
                ? "plan:" + planId + ":0"
                : "cause:" + diagnosis.kind().name() + ":" + normalize(diagnosis.detail());
        Incident incident = incidents.getOrDefault(
                key, new Incident(planId, 0, diagnosis.kind(), detail(diagnosis), Set.of(), 0, List.of()));
        noteSuggestions(key, diagnosis);
        put(key, charge(incident, tool, evidence));
        activeKey = key;
    }

    /** A tool started while the incident is open: one more remedy the owner can be told about. */
    public void attempted(String tool) {
        Incident active = activeIncident();
        if (active == null || tool == null || tool.isBlank()) {
            return;
        }
        put(
                activeKey,
                new Incident(
                        active.planId(),
                        active.jobId(),
                        active.kind(),
                        active.detail(),
                        active.evidence(),
                        active.failures(),
                        withRemedy(active.remedies(), tool)));
    }

    /** A planner consultation that produced nothing is as much a spent remedy as a task that failed. */
    public void noProgress(long planId) {
        String key = incidentKeyFor(planId);
        if (key == null) {
            return;
        }
        Incident incident = incidents.get(key);
        put(key, charge(incident, "planner", Set.of()));
        activeKey = key;
    }

    /** A repair was applied, so the incident starts its budget again even if the plan still has work left. */
    public void repaired(long planId) {
        String key = incidentKeyFor(planId);
        if (key == null) {
            return;
        }
        Incident incident = incidents.get(key);
        put(
                key,
                new Incident(
                        incident.planId(),
                        incident.jobId(),
                        incident.kind(),
                        incident.detail(),
                        Set.of(),
                        0,
                        List.of()));
        activeKey = key;
    }

    /** A task succeeded: the incident's own job settles, and progress elsewhere resets its budget. */
    public void succeeded(long planId) {
        succeeded(planId, "", "");
    }

    /**
     * A task succeeded with a known tool and outcome facts. A success of another tool that was actually attempted as
     * a remedy of the open incident is a verified workaround and records scoped advice; a success of an unrelated
     * tool only resets the budget, and the incident's own job settling removes it without claiming a detour.
     */
    public void succeeded(long planId, String tool, String extra) {
        observed(extra);
        Incident active = activeIncident();
        if (active == null) {
            return;
        }
        boolean attemptedRemedy = tool != null
                && !tool.isBlank()
                && active.remedies().size() > 1
                && active.remedies().contains(tool)
                && !tool.equals(active.remedies().getFirst());
        if (attemptedRemedy) {
            recordAdvice(active, tool, extra);
        }
        if (active.planId() == planId) {
            remove(activeKey);
            return;
        }
        String key = activeKey;
        put(
                key,
                new Incident(
                        active.planId(),
                        active.jobId(),
                        active.kind(),
                        active.detail(),
                        Set.of(),
                        0,
                        active.remedies()));
        activeKey = key;
    }

    /** One model-facing line naming verified workarounds, or empty when none is known. */
    public String adviceLine() {
        if (advice.isEmpty()) {
            return "";
        }
        StringBuilder line = new StringBuilder("[recovery] learned: ");
        int shown = 0;
        for (Advice entry : advice) {
            if (shown++ >= 2) break;
            if (shown > 1) line.append("; ");
            line.append("when ")
                    .append(entry.detail().isBlank() ? entry.kind().name().toLowerCase(Locale.ROOT) : entry.detail());
            if (!entry.conditionEvidence().isEmpty()) {
                line.append(" (")
                        .append(String.join(", ", entry.conditionEvidence()))
                        .append(')');
            }
            line.append(", ").append(entry.remedy()).append(" worked before");
            if (!entry.outcomeEvidence().isEmpty()) {
                line.append(" (")
                        .append(String.join(", ", entry.outcomeEvidence()))
                        .append(')');
            }
        }
        return line.toString();
    }

    /** Learned advice, bounded and read-only for diagnostics and tests. */
    public List<Advice> advice() {
        return List.copyOf(advice);
    }

    /**
     * A new world observation: advice whose condition evidence shares a subject word with a different fact is
     * contradicted and retired, so an opened route or repaired obstacle is not skipped for a stale detour.
     */
    public int observed(String extra) {
        Set<String> labels = evidenceOf(extra);
        if (labels.isEmpty() || advice.isEmpty()) {
            return 0;
        }
        int before = advice.size();
        advice.removeIf(entry -> entry.conditionEvidence().stream()
                .anyMatch(condition -> labels.stream().anyMatch(label -> contradicts(condition, label))));
        return before - advice.size();
    }

    private void recordAdvice(Incident active, String tool, String extra) {
        Set<String> evidence = active.evidence().isEmpty() ? Set.of(normalize(active.detail())) : active.evidence();
        Set<String> outcome = evidenceOf(extra);
        Advice entry = new Advice(active.kind(), active.detail(), evidence, tool, outcome);
        advice.removeIf(existing ->
                existing.kind() == active.kind() && normalize(existing.detail()).equals(normalize(active.detail())));
        if (advice.size() >= MAX_ADVICE) {
            advice.remove(0);
        }
        advice.add(entry);
    }

    private static boolean contradicts(String condition, String observation) {
        String normalizedCondition = normalize(condition);
        String normalizedObservation = normalize(observation);
        if (normalizedCondition.isEmpty()
                || normalizedObservation.isEmpty()
                || normalizedCondition.equals(normalizedObservation)) {
            return false;
        }
        Set<String> conditionWords = words(normalizedCondition);
        Set<String> observationWords = words(normalizedObservation);
        conditionWords.retainAll(observationWords);
        return !conditionWords.isEmpty();
    }

    private static Set<String> words(String normalized) {
        Set<String> words = new LinkedHashSet<>();
        for (String word : normalized.split("[^a-z0-9_]+")) {
            if (word.length() >= 3 && !SUBJECT_STOP_WORDS.contains(word)) {
                words.add(word);
            }
        }
        return words;
    }

    /** The plan that owned the incident ended, however it ended. */
    public void settled(long planId) {
        List<String> keys = new ArrayList<>();
        for (var entry : incidents.entrySet()) {
            if (entry.getValue().planId() == planId) {
                keys.add(entry.getKey());
            }
        }
        keys.forEach(this::remove);
    }

    /** The owner stopped the work: the episode is over and a later failure starts a fresh one. */
    public void cancelled() {
        incidents.clear();
        suggestedRemedies.clear();
        activeKey = null;
    }

    /** An explicit owner line makes another attempt eligible; it is the owner's decision, not the model's. */
    public void ownerSpoke() {
        Incident active = activeIncident();
        if (active == null) {
            return;
        }
        String key = activeKey;
        suggestedRemedies.remove(key);
        put(key, new Incident(active.planId(), active.jobId(), active.kind(), active.detail(), Set.of(), 0, List.of()));
        activeKey = key;
    }

    public Optional<View> active() {
        return Optional.ofNullable(activeIncident())
                .map(incident -> new View(
                        incident.planId(),
                        incident.jobId(),
                        incident.kind(),
                        incident.detail(),
                        incident.failures(),
                        incident.remedies()));
    }

    /** The open incident has spent its whole budget and has no untried local remedy left. */
    public boolean paused() {
        Incident active = activeIncident();
        return active != null
                && active.failures() >= FAILURE_BUDGET
                && untriedSuggestions(activeKey, active).isEmpty();
    }

    /** One model-facing line for a paused incident, or empty while the incident may still be worked on. */
    public String modelLine() {
        View view = active().filter(ignored -> paused()).orElse(null);
        if (view == null) {
            return "";
        }
        StringBuilder line = new StringBuilder("[recovery] stuck: ");
        line.append(view.detail()).append("; ").append(view.failures()).append(" attempts made no progress");
        if (!view.remedies().isEmpty()) {
            line.append(" (").append(String.join(", ", view.remedies())).append(')');
        }
        line.append(
                ". Do not start or change more work for it; say in one plain sentence what blocks you and which decision you need from the owner.");
        return line.toString();
    }

    /** The typed cause, short enough to be an argument of the owner-facing fallback line. */
    public String detail() {
        return active().map(View::detail).orElse("");
    }

    /** How many incidents are remembered; the bound keeps a long session from growing this book. */
    int size() {
        return incidents.size();
    }

    private Incident activeIncident() {
        return activeKey == null ? null : incidents.get(activeKey);
    }

    private String incidentKeyFor(long planId) {
        if (activeKey != null) {
            Incident active = incidents.get(activeKey);
            if (active != null && active.planId() == planId) {
                return activeKey;
            }
        }
        for (var entry : incidents.entrySet()) {
            if (entry.getValue().planId() == planId) {
                return entry.getKey();
            }
        }
        return null;
    }

    private void put(String key, Incident incident) {
        incidents.remove(key);
        incidents.put(key, incident);
        while (incidents.size() > MAX_INCIDENTS) {
            String eldest = incidents.keySet().iterator().next();
            incidents.remove(eldest);
            suggestedRemedies.remove(eldest);
            if (eldest.equals(activeKey)) {
                activeKey = null;
            }
        }
    }

    private void remove(String key) {
        incidents.remove(key);
        suggestedRemedies.remove(key);
        if (key.equals(activeKey)) {
            activeKey = null;
        }
    }

    /** Keeps the executable tool hints a diagnosis offered; prose remedies do not keep a recovery turn open. */
    private void noteSuggestions(String key, Diagnosis diagnosis) {
        if (key == null || diagnosis == null || diagnosis.remedies().isEmpty()) {
            return;
        }
        Set<String> suggested = suggestedRemedies.computeIfAbsent(key, ignored -> new LinkedHashSet<>());
        for (String remedy : diagnosis.remedies()) {
            if (suggested.size() >= MAX_SUGGESTIONS) break;
            suggested.add(remedy);
        }
    }

    /**
     * The suggested remedies that name a tool the incident has not tried. A tool hint is the first token when it
     * carries an underscore (all tool names do); a sentence such as "try a different target" cannot be executed by
     * the model from this book, so it neither pauses nor opens the turn forever.
     */
    private List<String> untriedSuggestions(String key, Incident incident) {
        Set<String> suggested = suggestedRemedies.getOrDefault(key, Set.of());
        List<String> untried = new ArrayList<>();
        for (String remedy : suggested) {
            String tool = executableTool(remedy);
            if (!tool.isEmpty() && !incident.remedies().contains(tool)) {
                untried.add(remedy);
            }
        }
        return untried;
    }

    private static String executableTool(String remedy) {
        if (remedy == null) return "";
        int space = remedy.indexOf(' ');
        String token = space < 0 ? remedy : remedy.substring(0, space);
        return token.indexOf('_') >= 0 ? token : "";
    }

    /**
     * One failure. A fact label this incident has not seen before is real progress and starts the budget again;
     * anything else is another attempt at the same blocker. The first failure only establishes the baseline, because
     * there is nothing yet to compare it with.
     */
    private static Incident charge(Incident incident, String tool, Set<String> evidence) {
        boolean newEvidence = !incident.evidence().isEmpty()
                && evidence.stream().anyMatch(label -> !incident.evidence().contains(label));
        Set<String> known = new LinkedHashSet<>(incident.evidence());
        known.addAll(evidence);
        int failures = newEvidence ? 1 : incident.failures() + 1;
        return new Incident(
                incident.planId(),
                incident.jobId(),
                incident.kind(),
                incident.detail(),
                known,
                failures,
                withRemedy(incident.remedies(), tool));
    }

    private static List<String> withRemedy(List<String> remedies, String tool) {
        if (tool == null || tool.isBlank() || remedies.contains(tool)) {
            return remedies;
        }
        List<String> next = new ArrayList<>(remedies);
        if (next.size() >= MAX_REMEDIES) {
            next.remove(0);
        }
        next.add(tool);
        return List.copyOf(next);
    }

    private static String detail(Diagnosis diagnosis) {
        String detail = diagnosis.detail() == null ? "" : diagnosis.detail().strip();
        if (detail.length() > MAX_DETAIL) {
            detail = detail.substring(0, MAX_DETAIL);
        }
        return detail.isEmpty() ? "unclear cause" : detail;
    }

    /**
     * The fact labels of an outcome: {@code facts: +2 cobblestone, empty slots 12 (was 15)} becomes {@code [+
     * cobblestone, empty slots (was )]}. Counts are erased so the same fact at a different size is not progress.
     */
    static Set<String> evidenceOf(String extra) {
        if (extra == null) {
            return Set.of();
        }
        int at = extra.indexOf(FACTS_PREFIX);
        if (at < 0) {
            return Set.of();
        }
        String facts = extra.substring(at + FACTS_PREFIX.length());
        int end = facts.indexOf("; ");
        if (end >= 0) {
            facts = facts.substring(0, end);
        }
        Set<String> labels = new LinkedHashSet<>();
        for (String fact : facts.split(",")) {
            String label = eraseCounts(fact).replaceAll("\\s+", " ").strip();
            if (!label.isEmpty()) {
                labels.add(label);
            }
        }
        return labels;
    }

    private static String normalize(String text) {
        return text == null
                ? ""
                : eraseCounts(text).replaceAll("\\s+", " ").strip().toLowerCase(Locale.ROOT);
    }

    /**
     * Erases a standalone number, so a shifted coordinate, a count or a stack size reads as the same text, while a
     * digit that is part of a name ({@code minecraft:item_3}, {@code oak_log2}) stays and keeps the names distinct.
     */
    private static String eraseCounts(String text) {
        return text.replaceAll("(?<!\\w)\\d+(?!\\w)", "");
    }
}
