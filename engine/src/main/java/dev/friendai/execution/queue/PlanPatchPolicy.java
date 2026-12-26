package dev.friendai.execution.queue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Safety rule for editing a queued job. A flat plan's pending step can be replaced by the existing queue edit; a
 * structured plan whose interpreter cursor already holds a frame must not be rewritten behind the cursor, because the
 * path, branch selection and repeat counters would no longer describe the edited tree.
 */
public final class PlanPatchPolicy {
    private PlanPatchPolicy() {}

    public static Optional<String> reject(JobQueue queue, long jobId) {
        if (queue == null) return Optional.of("queue is unavailable");
        Job job = queue.job(jobId).orElse(null);
        if (job == null) return Optional.of("unknown job #" + jobId);
        if (job.state() == JobState.RUNNING) {
            return Optional.of("job #" + jobId + " is running; let it finish before patching");
        }
        if (job.planId() == 0) {
            return JobQueue.terminal(job)
                    ? Optional.of(terminalRefusal(job, 0L))
                    : Optional.of("job #" + jobId + " is not part of a plan");
        }
        PlanRecord plan = queue.plan(job.planId()).orElse(null);
        if (plan == null) return Optional.of("unknown plan #" + job.planId());
        if (plan.cursor() == null) {
            if (JobQueue.terminal(job) && job.state() != JobState.FAILED && job.state() != JobState.CANCELLED) {
                return Optional.of(terminalRefusal(job, plan.id()));
            }
            return Optional.empty();
        }
        if (replaceableStartedAction(plan, job)) return Optional.empty();
        if (JobQueue.terminal(job)) return Optional.of(terminalRefusal(job, plan.id()));
        return insideFrame(plan.cursor()) ? Optional.of(frameRefusal(plan.id())) : Optional.empty();
    }

    /**
     * Whether this failed job is the current action of a started flat plan, the one case a started plan can still be
     * repaired in place. The plan stores its steps as a tree even when they are plain actions; patching the failed
     * action and rewinding the cursor lets the interpreter run its replacement and then continue the remaining steps,
     * where a conditional or repeat frame keeps its existing protection.
     */
    public static boolean replaceableStartedAction(PlanRecord plan, Job job) {
        if (plan == null || plan.cursor() == null || plan.definition() == null || job == null) return false;
        if (job.state() != JobState.FAILED) return false;
        PlanCursor cursor = plan.cursor();
        if (cursor.pendingActionPath().isEmpty()
                || cursor.pendingJobId() != job.id()
                || cursor.stack().size() != 1
                || cursor.pendingAction() == null) {
            return false;
        }
        if (!plan.definition().nodes().stream().allMatch(PlanNode.Action.class::isInstance)) return false;
        return cursor.pendingAction().tool().equals(job.tool());
    }

    /**
     * A terminal step cannot be replaced in place: its state is settled and, once the plan has started, the tree
     * cannot be rewritten behind the cursor. The refusal names the action that still works instead of only repeating
     * that the step is over — {@code queue_edit action=retry} for a failed step, {@code skip} for a cancelled one —
     * and says whether a replacement is possible at all.
     */
    private static String terminalRefusal(Job job, long planId) {
        String id = "#" + job.id();
        String state = job.state().name().toLowerCase(Locale.ROOT);
        String inPlan = planId > 0 ? " in plan #" + planId : "";
        return switch (job.state()) {
            case FAILED ->
                id + " is already FAILED, so it cannot be replaced in place" + inPlan
                        + ". Use queue_edit action=retry to run it again.";
            case CANCELLED ->
                id + " was CANCELLED, so it cannot be replaced in place" + inPlan
                        + ". Use queue_edit action=skip to move past it, or queue the work again.";
            default ->
                id + " already finished (" + state + "), so there is nothing to replace"
                        + (planId > 0 ? " in plan #" + planId : "")
                        + "; queue the work again if you need it.";
        };
    }

    /**
     * The same rule for a repair that has not chosen a job yet, asked before a planner consultation is spent. It answers
     * whether a proposal for this plan could be applied at all. A whole structured tree that never started is replaced
     * as a tree; otherwise the answer follows {@link #repairTarget}, so the preflight cannot drift from the patch it
     * guards.
     */
    public static Optional<String> rejectPlan(JobQueue queue, long planId) {
        if (queue == null) return Optional.of("queue is unavailable");
        PlanRecord plan = queue.plan(planId).orElse(null);
        if (plan == null) return Optional.of("unknown plan #" + planId);
        List<Job> jobs = queue.jobsOfPlan(planId);
        if (jobs.isEmpty()) {
            // Nothing has started: the whole tree is replaced, which is the one path that works without a job. The
            // cursor still has to accept the rewrite, so a tree whose conditions already advanced it is refused for
            // the same reason the patch itself would refuse.
            if (plan.definition() == null) return Optional.of("plan #" + planId + " has no step to repair");
            if (plan.cursor() != null) {
                try {
                    PlanPatch.cursorFor(plan.cursor(), List.of());
                } catch (IllegalArgumentException refused) {
                    return Optional.of(refused.getMessage());
                }
            }
            return Optional.empty();
        }
        if (repairTarget(queue, planId).isPresent()) return Optional.empty();
        for (Job job : jobs) {
            Optional<String> refusal = reject(queue, job.id());
            if (refusal.isPresent()) return refusal;
        }
        return Optional.of("plan #" + planId + " has no step a repair can replace");
    }

    /**
     * The job a repair replaces: a failed step first, because that failure is what blocked the plan and replacing a
     * pending step behind it would leave the same work stuck; only when nothing failed is the first pending step the
     * target. Empty means no step of this plan can be replaced, which is exactly what the preflight refuses.
     */
    public static Optional<Job> repairTarget(JobQueue queue, long planId) {
        if (queue == null) return Optional.empty();
        List<Job> jobs = queue.jobsOfPlan(planId);
        for (Job job : jobs) {
            if (job.state() == JobState.FAILED && reject(queue, job.id()).isEmpty()) return Optional.of(job);
        }
        for (Job job : jobs) {
            if (job.state() == JobState.PENDING && reject(queue, job.id()).isEmpty()) return Optional.of(job);
        }
        return Optional.empty();
    }

    /**
     * A repair for a failed supply step often inserts its prerequisite (for example crafting a pickaxe before mining
     * ore) without repeating the failed step. When later steps still need what that failed step supplies, keep it
     * after the inserted steps so the dependent work cannot run before the supply is available again.
     */
    public static List<QueuedStep> stabilizedReplacement(
            QueuedStep failed, List<QueuedStep> replacement, List<QueuedStep> remaining) {
        if (failed == null || replacement == null || replacement.isEmpty()) {
            return replacement == null ? List.of() : List.copyOf(replacement);
        }
        Set<String> supplied = suppliedItems(failed);
        if (supplied.isEmpty()) return List.copyOf(replacement);
        List<QueuedStep> later = remaining == null ? List.of() : remaining;
        boolean neededLater = later.stream().anyMatch(step -> mentionsAny(step.argsView(), supplied));
        if (!neededLater) return List.copyOf(replacement);
        if (replacement.stream().anyMatch(step -> !java.util.Collections.disjoint(suppliedItems(step), supplied))) {
            return List.copyOf(replacement);
        }
        List<QueuedStep> out = new ArrayList<>(replacement);
        out.add(failed);
        return List.copyOf(out);
    }

    /** Concrete item ids a step promises to put in the companion's bag, read from its tool arguments. */
    public static Set<String> suppliedItems(QueuedStep step) {
        if (step == null || step.tool() == null) return Set.of();
        JsonObject args = step.argsView();
        if (args == null) return Set.of();
        Set<String> items = new LinkedHashSet<>();
        switch (step.tool()) {
            case "obtain_item", "craft_item", "smelt_items", "take_items", "pickup_items" ->
                addText(items, args.get("item"));
            case "obtain_items" -> {
                JsonElement rows = args.get("items");
                if (rows != null && rows.isJsonArray()) {
                    for (JsonElement row : rows.getAsJsonArray()) {
                        if (row != null && row.isJsonObject()) {
                            addText(items, row.getAsJsonObject().get("item"));
                        }
                    }
                }
            }
            default -> {}
        }
        return Set.copyOf(items);
    }

    private static void addText(Set<String> items, JsonElement value) {
        if (value == null
                || !value.isJsonPrimitive()
                || !value.getAsJsonPrimitive().isString()) return;
        String item = value.getAsString().strip();
        if (!item.isEmpty()) items.add(item);
    }

    private static boolean mentionsAny(JsonObject args, Set<String> items) {
        if (args == null || items.isEmpty()) return false;
        for (var entry : args.entrySet()) {
            if (mentions(entry.getValue(), items)) return true;
        }
        return false;
    }

    private static boolean mentions(JsonElement value, Set<String> items) {
        if (value == null) return false;
        if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
            return items.contains(value.getAsString().strip());
        }
        if (value.isJsonArray()) {
            for (JsonElement child : value.getAsJsonArray()) {
                if (mentions(child, items)) return true;
            }
        } else if (value.isJsonObject()) {
            for (var entry : value.getAsJsonObject().entrySet()) {
                if (mentions(entry.getValue(), items)) return true;
            }
        }
        return false;
    }

    /**
     * Removes acquisition steps a repair proposal would repeat from stock the companion already carries. Only
     * unguarded {@code obtain_item} and {@code obtain_items} rows are pruned; a guarded or conditioned row keeps its
     * meaning, and a batch keeps its unsupplied rows. Other steps and their order are preserved unchanged.
     */
    public static List<QueuedStep> withoutSatisfiedStock(List<QueuedStep> steps, GuardFacts facts) {
        if (steps == null || steps.isEmpty() || facts == null) return List.copyOf(steps == null ? List.of() : steps);
        List<QueuedStep> kept = new ArrayList<>(steps.size());
        List<Integer> keptOldIndices = new ArrayList<>(steps.size());
        for (int index = 0; index < steps.size(); index++) {
            QueuedStep step = steps.get(index);
            if (step == null) continue;
            if (!step.guards().isEmpty()) {
                kept.add(step);
                keptOldIndices.add(index + 1);
                continue;
            }
            if ("obtain_item".equals(step.tool())) {
                String item = stringArg(step.argsView(), "item");
                int count = intArg(step.argsView(), "count", 1);
                if (!item.isBlank() && count > 0 && facts.countItems(item) >= count) continue;
                kept.add(step);
                keptOldIndices.add(index + 1);
                continue;
            }
            if ("obtain_items".equals(step.tool())) {
                JsonObject args = step.argsView();
                JsonElement raw = args.get("items");
                if (raw == null || !raw.isJsonArray()) {
                    kept.add(step);
                    keptOldIndices.add(index + 1);
                    continue;
                }
                JsonArray remaining = new JsonArray();
                for (JsonElement element : raw.getAsJsonArray()) {
                    if (!element.isJsonObject()) continue;
                    JsonObject row = element.getAsJsonObject().deepCopy();
                    String item = stringArg(row, "item");
                    int count = intArg(row, "count", 1);
                    if (!item.isBlank() && count > 0 && facts.countItems(item) >= count) continue;
                    remaining.add(row);
                }
                if (remaining.isEmpty()) continue;
                if (remaining.size() == raw.getAsJsonArray().size()) {
                    kept.add(step);
                    keptOldIndices.add(index + 1);
                    continue;
                }
                JsonObject changed = args.deepCopy();
                changed.add("items", remaining);
                kept.add(copyStep(step, changed, step.afterSteps()));
                keptOldIndices.add(index + 1);
                continue;
            }
            kept.add(step);
            keptOldIndices.add(index + 1);
        }
        if (kept.isEmpty()) return List.copyOf(steps);
        int[] oldToNew = new int[steps.size() + 1];
        for (int newIndex = 0; newIndex < keptOldIndices.size(); newIndex++) {
            oldToNew[keptOldIndices.get(newIndex)] = newIndex + 1;
        }
        List<QueuedStep> remapped = new ArrayList<>(kept.size());
        for (int newIndex = 0; newIndex < kept.size(); newIndex++) {
            QueuedStep step = kept.get(newIndex);
            int oldIndex = keptOldIndices.get(newIndex);
            List<Integer> afterSteps = new ArrayList<>(step.afterSteps().size());
            for (int after : step.afterSteps()) {
                if (after < 1 || after >= oldIndex || after > steps.size()) {
                    throw new IllegalArgumentException("replacement step " + (newIndex + 1) + " depends on step "
                            + after + ", which is not an earlier step");
                }
                int mapped = oldToNew[after];
                if (mapped > 0) afterSteps.add(mapped);
            }
            remapped.add(afterSteps.equals(step.afterSteps()) ? step : copyStep(step, step.argsView(), afterSteps));
        }
        return List.copyOf(remapped);
    }

    private static QueuedStep copyStep(QueuedStep step, JsonObject args, List<Integer> afterSteps) {
        return new QueuedStep(
                step.tool(),
                args,
                step.priority(),
                step.guards(),
                step.onUnmet(),
                step.onFailure(),
                step.maxAttempts(),
                afterSteps,
                step.principal(),
                step.creativeSensitive());
    }

    private static String stringArg(JsonObject args, String name) {
        if (args == null) return "";
        JsonElement value = args.get(name);
        return value != null
                        && value.isJsonPrimitive()
                        && value.getAsJsonPrimitive().isString()
                ? value.getAsString().strip()
                : "";
    }

    private static int intArg(JsonObject args, String name, int fallback) {
        if (args == null) return fallback;
        JsonElement value = args.get(name);
        if (value == null || !value.isJsonPrimitive()) return fallback;
        try {
            return value.getAsInt();
        } catch (RuntimeException invalid) {
            return fallback;
        }
    }

    private static boolean insideFrame(PlanCursor cursor) {
        return cursor != null
                && (!cursor.stack().isEmpty() || !cursor.pendingActionPath().isEmpty());
    }

    private static String frameRefusal(long planId) {
        return "plan #" + planId + " is inside an active structured frame; let it stop or cancel it before patching";
    }
}
