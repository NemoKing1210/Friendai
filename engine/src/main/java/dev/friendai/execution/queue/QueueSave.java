package dev.friendai.execution.queue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Bounded queue snapshot codec. The enclosing execution document owns format versioning. */
public final class QueueSave {
    public static final int MAX_SAVE_CHARS = 1_000_000;
    public static final int MAX_FIELD_CHARS = 8_192;

    private QueueSave() {}

    public record Decoded(
            JobQueue queue, List<Long> activeJobIds, Map<Long, Long> jobSources, Map<Long, Long> planSources) {
        public Decoded {
            activeJobIds = activeJobIds == null ? List.of() : List.copyOf(activeJobIds);
            jobSources = jobSources == null ? Map.of() : Map.copyOf(jobSources);
            planSources = planSources == null ? Map.of() : Map.copyOf(planSources);
        }

        public Decoded(JobQueue queue, List<Long> activeJobIds) {
            this(queue, activeJobIds, Map.of(), Map.of());
        }

        /** The one-activation form every caller that predates several running rows still uses. */
        public Decoded(JobQueue queue, long activeJobId) {
            this(queue, activeJobId == 0 ? List.of() : List.of(activeJobId), Map.of(), Map.of());
        }

        /** The first active job, for the one-activation paths that predate several running rows. */
        public long activeJobId() {
            return activeJobIds.isEmpty() ? 0 : activeJobIds.getFirst();
        }
    }

    /**
     * Encodes the queue and the jobs whose activations are live: the active one, every parked one and every restored
     * one waiting for its owner. A save that carries several is what lets a reload bring each held job back with its
     * own checkpoint; a queue with no live activation writes an empty list, which an older reader still understands as
     * "no active job".
     */
    public static JsonObject encode(JobQueue queue, List<Long> activeJobIds) {
        JsonObject root = new JsonObject();
        root.addProperty("clock", queue.clock());
        root.addProperty("nextJob", queue.nextJobId());
        root.addProperty("nextPlan", queue.nextPlanId());
        root.addProperty("nextOrder", queue.nextOrder());
        root.addProperty("travelled", queue.travelledDistance());
        JsonObject sources = new JsonObject();
        JsonObject jobSources = new JsonObject();
        queue.jobSources().forEach((id, source) -> jobSources.addProperty(Long.toString(id), source));
        JsonObject planSources = new JsonObject();
        queue.planSources().forEach((id, source) -> planSources.addProperty(Long.toString(id), source));
        sources.add("jobs", jobSources);
        sources.add("plans", planSources);
        root.add("sources", sources);
        JsonArray plans = new JsonArray();
        for (PlanRecord p : queue.plans()) {
            JsonObject o = new JsonObject();
            o.addProperty("id", p.id());
            o.addProperty("goal", bounded(p.goal(), 300));
            o.addProperty("priority", p.priority());
            o.addProperty("added", p.addedTick());
            o.addProperty("deadline", p.deadlineTick());
            o.addProperty("onFailure", p.onFailure().name());
            o.addProperty("autoRepair", p.autoRepair());
            if (p.definition() != null) o.add("definition", PlanCodec.toJson(p.definition()));
            if (p.cursor() != null) o.add("cursor", cursorJson(p.cursor()));
            plans.add(o);
        }
        root.add("plans", plans);
        JsonArray jobs = new JsonArray();
        for (Job j : queue.jobs()) {
            JsonObject o = new JsonObject();
            o.addProperty("id", j.id());
            o.addProperty("plan", j.planId());
            o.addProperty("tool", bounded(j.tool(), 128));
            o.add("args", j.args());
            o.addProperty("priority", j.priority());
            o.addProperty("explicit", j.priorityExplicit());
            o.addProperty("order", j.order());
            o.addProperty("state", j.state().name());
            o.addProperty("onUnmet", j.onUnmet().name());
            o.addProperty("onFailure", j.onFailure().name());
            o.addProperty("maxAttempts", j.maxAttempts());
            o.addProperty("attempts", j.attempts());
            o.addProperty("result", bounded(j.result(), 200));
            o.addProperty("retryAt", j.retryAtTick());
            // A known baseline of zero is a baseline; only -1 means the queue never recorded one.
            if (j.queuedTick() >= 0) o.addProperty("queued", j.queuedTick());
            if (j.queuedDistance() >= 0) o.addProperty("queuedDistance", j.queuedDistance());
            if (j.principal() != null) o.addProperty("principal", j.principal().toString());
            if (!j.creativeSensitive()) o.addProperty("creativeSensitive", false);
            if (!j.team().isBlank()) o.addProperty("team", bounded(j.team(), Job.MAX_TEAM_TOKEN));
            JsonArray guards = new JsonArray();
            j.guards().forEach(g -> guards.add(g.toJson()));
            o.add("guards", guards);
            JsonArray after = new JsonArray();
            j.after().forEach(after::add);
            o.add("after", after);
            jobs.add(o);
        }
        root.add("jobs", jobs);
        JsonArray archives = new JsonArray();
        for (PlanArchive a : queue.archives()) {
            JsonObject o = new JsonObject();
            o.addProperty("id", a.id());
            o.addProperty("goal", bounded(a.goal(), 300));
            o.addProperty("success", a.success());
            o.addProperty("steps", a.stepCount());
            o.addProperty("summary", bounded(a.summary(), 200));
            o.addProperty("finished", a.finishedTick());
            archives.add(o);
        }
        root.add("archives", archives);
        JsonArray holds = new JsonArray();
        for (Map.Entry<HoldKey, QueueHold> entry : queue.holds().entrySet()) {
            QueueHold hold = entry.getValue();
            JsonObject o = new JsonObject();
            o.addProperty("scope", entry.getKey().scope().name());
            o.addProperty("id", entry.getKey().id());
            o.addProperty("kind", hold.kind().name());
            o.addProperty("reason", bounded(hold.reason(), QueueHold.MAX_REASON));
            o.addProperty("remaining", Math.min(hold.remaining(queue.clock()), QueueHold.MAX_DELAY_TICKS));
            if (hold.until() != null) o.add("until", hold.until().toJson());
            holds.add(o);
        }
        root.add("holds", holds);
        root.addProperty("active", activeJobIds.isEmpty() ? 0 : activeJobIds.getFirst());
        JsonArray running = new JsonArray();
        for (long id : activeJobIds) running.add(id);
        root.add("running", running);
        String result = root.toString();
        if (result.getBytes(StandardCharsets.UTF_8).length > MAX_SAVE_CHARS)
            throw new IllegalStateException("queue save exceeds size limit");
        return root;
    }

    /** The old single-id encoding, kept for callers that carry exactly one active job. */
    public static JsonObject encode(JobQueue queue, long activeJobId) {
        return encode(queue, activeJobId == 0 ? List.of() : List.of(activeJobId));
    }

    public static Optional<Decoded> decode(JsonObject root, QueueLimits limits) {
        if (root == null || root.toString().getBytes(StandardCharsets.UTF_8).length > MAX_SAVE_CHARS)
            return Optional.empty();
        try {
            JsonArray planRows = root.getAsJsonArray("plans"),
                    jobRows = root.getAsJsonArray("jobs"),
                    archiveRows = root.getAsJsonArray("archives");
            if (planRows == null || jobRows == null || archiveRows == null) return Optional.empty();
            List<JsonObject> planObjects = new ArrayList<>();
            for (var e : planRows) {
                // One non-object or corrupt plan row must not discard the whole queue document.
                if (e != null && e.isJsonObject()) planObjects.add(e.getAsJsonObject());
            }
            Set<Long> blockedPlans = new LinkedHashSet<>();
            List<Job> jobs = new ArrayList<>();
            for (var e : jobRows) {
                try {
                    if (e == null || !e.isJsonObject()) continue;
                    jobs.add(readJob(e.getAsJsonObject()));
                } catch (RuntimeException badJobRow) {
                    // Skip only that job; a plan continuing it is poisoned below when its link is missing.
                }
            }
            List<PlanRecord> plans = new ArrayList<>();
            Set<Long> plannedPoisoned = new LinkedHashSet<>();
            for (JsonObject p : planObjects) {
                try {
                    long id = p.get("id").getAsLong();
                    PlanDefinition definition =
                            p.has("definition") ? PlanCodec.fromJson(p.getAsJsonArray("definition")) : null;
                    PlanCursor cursor = null;
                    boolean poisoned = false;
                    if (p.has("cursor")) {
                        if (definition == null) throw new IllegalArgumentException("a saved cursor has no definition");
                        try {
                            cursor = readCursor(p.getAsJsonObject("cursor"));
                            // A decoded cursor must describe the tree it continues: a corrupted or half-migrated save
                            // would otherwise throw inside the interpreter on every tick. The plan is isolated below.
                            String invalid = PlanCursorValidator.problem(definition, cursor);
                            if (invalid != null) {
                                poisoned = true;
                                cursor = null;
                            }
                        } catch (RuntimeException malformed) {
                            poisoned = true;
                            cursor = null;
                        }
                    }
                    if (poisoned) plannedPoisoned.add(id);
                    plans.add(new PlanRecord(
                            id,
                            field(p, "goal"),
                            p.get("priority").getAsInt(),
                            p.get("added").getAsLong(),
                            p.get("deadline").getAsLong(),
                            FailurePolicy.valueOf(p.get("onFailure").getAsString()),
                            definition,
                            cursor,
                            !p.has("autoRepair") || p.get("autoRepair").getAsBoolean()));
                } catch (RuntimeException badPlanRow) {
                    // Skip only this plan row; every other plan, job and archive stays loadable.
                }
            }
            for (int planIndex = 0; planIndex < plans.size(); planIndex++) {
                PlanRecord plan = plans.get(planIndex);
                PlanCursor cursor = plan.cursor();
                if (cursor == null || cursor.pendingActionPath().isEmpty()) continue;
                Job linked = jobs.stream()
                        .filter(job -> job.id() == cursor.pendingJobId() && job.planId() == plan.id())
                        .findFirst()
                        .orElse(null);
                if (linked == null) {
                    // The pending step's job is gone: isolate this plan instead of discarding the whole queue.
                    blockedPlans.add(plan.id());
                    continue;
                }
                QueuedStep pending = cursor.pendingAction();
                if (!linked.tool().equals(pending.tool())) {
                    // The continuation no longer describes the job it points at; no supported edit path produces
                    // this, so the plan is poisoned while every other queued job stays loadable.
                    blockedPlans.add(plan.id());
                    continue;
                }
                if (!linked.args().equals(pending.args())) {
                    // A save written before an edit reached its waiting step carries the job's live arguments and the
                    // cursor's original ones; the admitted job is authoritative, so the queue loads instead of being
                    // dropped whole. The same rule applies to the requester it recorded.
                    plans.set(
                            planIndex,
                            plan.withCursor(new PlanCursor(
                                    cursor.stack(),
                                    cursor.selectedBranches(),
                                    cursor.repeatIterations(),
                                    cursor.startTick(),
                                    cursor.startDistance(),
                                    cursor.pendingActionPath(),
                                    new QueuedStep(
                                            pending.tool(),
                                            linked.args(),
                                            pending.priority(),
                                            pending.guards(),
                                            pending.onUnmet(),
                                            pending.onFailure(),
                                            pending.maxAttempts(),
                                            pending.afterSteps(),
                                            linked.principal(),
                                            linked.creativeSensitive()),
                                    cursor.pendingJobId())));
                }
            }
            List<PlanArchive> archives = new ArrayList<>();
            for (var e : archiveRows) {
                try {
                    if (e == null || !e.isJsonObject()) continue;
                    JsonObject a = e.getAsJsonObject();
                    archives.add(new PlanArchive(
                            a.get("id").getAsLong(),
                            field(a, "goal"),
                            a.get("success").getAsBoolean(),
                            a.get("steps").getAsInt(),
                            field(a, "summary"),
                            a.get("finished").getAsLong()));
                } catch (RuntimeException badArchiveRow) {
                    // Skip only that history row.
                }
            }
            int argumentChars =
                    jobs.stream().mapToInt(j -> j.argsJson().length()).sum();
            // Work admitted under a larger configuration must still load after the owner lowers a bound: the capacity
            // check uses the widest limits a save can come from, and the live queue applies the current settings
            // right after restore. Only the history bound is enforced as written, with live references exempt.
            QueueLimits loadLimits = limits.restoreLimits();
            long clock = root.get("clock").getAsLong();
            Set<Long> planIds = new HashSet<>();
            for (PlanRecord plan : plans) planIds.add(plan.id());
            Set<Long> jobIds = new HashSet<>();
            for (Job job : jobs) jobIds.add(job.id());
            Map<HoldKey, QueueHold> holds = new LinkedHashMap<>();
            List<String> holdNotices = new ArrayList<>();
            if (root.has("holds")) {
                for (var e : root.getAsJsonArray("holds")) {
                    // Holds are independent rows too: a corrupt one is skipped instead of discarding the document.
                    if (!(e instanceof JsonObject)) continue;
                    try {
                        JsonObject h = e.getAsJsonObject();
                        long id = h.get("id").getAsLong();
                        long remaining = Math.max(0, h.get("remaining").getAsLong());
                        Guard until = h.has("until")
                                ? Guard.parse(h.getAsJsonObject("until")).orElseThrow()
                                : null;
                        QueueHold hold = new QueueHold(
                                QueueHold.Kind.valueOf(h.get("kind").getAsString()),
                                field(h, "reason"),
                                clock + Math.min(remaining, QueueHold.MAX_DELAY_TICKS),
                                until);
                        if (h.has("scope")) {
                            HoldKey key = new HoldKey(
                                    HoldKey.Scope.valueOf(h.get("scope").getAsString()), id);
                            if (key.isPlan() ? planIds.contains(id) : jobIds.contains(id)) holds.put(key, hold);
                            continue;
                        }
                        // A hold saved before holds carried a scope names a bare number. Attribute it to the one target
                        // that number can mean; when both a plan and a job carry it, keep both held and say so, because
                        // guessing would either resume paused work or stall unrelated work.
                        boolean plan = planIds.contains(id);
                        boolean job = jobIds.contains(id);
                        if (plan) holds.put(HoldKey.plan(id), hold);
                        if (job) holds.put(HoldKey.job(id), hold);
                        if (plan && job)
                            holdNotices.add(
                                    "saved hold on #" + id + " could not be attributed after reload; plan #" + id
                                            + " and job #" + id
                                            + " both carry it, so resume the one you meant");
                    } catch (RuntimeException corruptHold) {
                        // A hold naming an unknown kind, scope or an unparsable guard is dropped; the queue itself and
                        // every other hold still load.
                    }
                }
            }
            // Archives a live guard or plan still asks about may outlive the history bound, exactly as the queue keeps
            // them in memory; counting only the unreferenced ones keeps that work loadable across the bound.
            Set<Long> referencedArchives = new HashSet<>();
            for (Job job : jobs) for (Guard guard : job.guards()) referencedArchives.addAll(guard.referencedPlanIds());
            for (PlanRecord plan : plans) {
                if (plan.definition() != null)
                    referencedArchives.addAll(plan.definition().referencedPlanIds());
            }
            // A deferral's own condition may name a prerequisite plan; the archive answering it must be counted as
            // referenced before the bound check, exactly as a live guard's is.
            for (QueueHold hold : holds.values()) referencedArchives.addAll(hold.referencedPlanIds());
            long unreferencedArchives = archives.stream()
                    .filter(a -> !referencedArchives.contains(a.id()))
                    .count();
            if (jobs.size() > loadLimits.maxJobs()
                    || plans.size() > loadLimits.maxPlans()
                    || unreferencedArchives > loadLimits.maxArchives()
                    || argumentChars > loadLimits.maxQueueArgsChars()
                    || jobs.stream().anyMatch(j -> j.argsJson().length() > loadLimits.maxArgsChars()))
                return Optional.empty();
            if (holds.size() > JobQueue.MAX_HOLDS) return Optional.empty();
            // Which jobs carry a live activation. A save written before a body could keep several names one under
            // "active"; a later save also lists every one under "running", so a reload can bring each back with its
            // own checkpoint instead of discarding the queue because two rows are RUNNING.
            List<Long> activeJobIds = new ArrayList<>();
            Set<Long> runningIds = new HashSet<>();
            for (Job job : jobs) if (job.state() == JobState.RUNNING) runningIds.add(job.id());
            long active = root.get("active").getAsLong();
            if (active != 0 && runningIds.contains(active) && !activeJobIds.contains(active)) {
                activeJobIds.add(0, active);
            }
            if (root.has("running")) {
                for (var e : root.getAsJsonArray("running")) {
                    long id = e.getAsLong();
                    if (runningIds.contains(id) && !activeJobIds.contains(id)) activeJobIds.add(id);
                }
            } else if (activeJobIds.isEmpty() && runningIds.size() == 1) {
                // A document written before a body could keep several live activations but that lost its id: the one
                // RUNNING row is the active work, so it is restored rather than the queue being dropped whole.
                activeJobIds.addAll(runningIds);
            }
            Map<Long, Long> decodedJobSources = new LinkedHashMap<>();
            Map<Long, Long> decodedPlanSources = new LinkedHashMap<>();
            if (root.has("sources") && root.get("sources").isJsonObject()) {
                JsonObject sources = root.getAsJsonObject("sources");
                readSources(sources, "jobs", decodedJobSources);
                readSources(sources, "plans", decodedPlanSources);
            }
            JobQueue q = JobQueue.restore(
                    loadLimits,
                    root.get("clock").getAsLong(),
                    root.get("nextJob").getAsLong(),
                    root.get("nextPlan").getAsLong(),
                    root.get("nextOrder").getAsLong(),
                    plans,
                    jobs,
                    archives,
                    holds,
                    root.has("travelled") ? root.get("travelled").getAsLong() : 0);
            for (long planId : plannedPoisoned) blockedPlans.add(planId);
            for (long planId : blockedPlans) {
                // Only the poisoned plan and its own steps are withdrawn; every other job and plan stays.
                q.cancelPlan(planId);
                q.archivePlan(planId, false, "saved continuation did not match its job");
                holdNotices.add("saved plan #" + planId
                        + (plannedPoisoned.contains(planId)
                                ? " could not be continued: its saved cursor did not fit its definition;"
                                : " could not be continued: its saved step no longer matched the job it pointed at;")
                        + " other queued work was kept");
            }
            // A poisoned plan may have withdrawn the row that carried an activation; the list names only live rows.
            activeJobIds.removeIf(id -> q.job(id).isEmpty());
            for (String notice : holdNotices) q.addHoldNotice(notice);
            q.adoptSources(decodedJobSources, decodedPlanSources);
            return Optional.of(new Decoded(q, activeJobIds, q.jobSources(), q.planSources()));
        } catch (RuntimeException ignored) {
            return Optional.empty();
        }
    }

    private static void readSources(JsonObject sources, String key, Map<Long, Long> target) {
        if (!sources.has(key) || !sources.get(key).isJsonObject()) return;
        for (var entry : sources.getAsJsonObject(key).entrySet()) {
            try {
                long id = Long.parseLong(entry.getKey());
                long source = entry.getValue().getAsLong();
                if (id > 0L && source > 0L) target.put(id, source);
            } catch (RuntimeException ignored) {
                // A garbled provenance row is dropped; the queue and the other rows stay valid.
            }
        }
    }

    private static Job readJob(JsonObject j) {
        List<Guard> guards = new ArrayList<>();
        for (var e : j.getAsJsonArray("guards"))
            guards.add(Guard.parse(e.getAsJsonObject()).orElseThrow());
        List<Long> after = new ArrayList<>();
        for (var e : j.getAsJsonArray("after")) after.add(e.getAsLong());
        return new Job(
                j.get("id").getAsLong(),
                j.get("plan").getAsLong(),
                field(j, "tool"),
                j.getAsJsonObject("args"),
                j.get("priority").getAsInt(),
                j.get("explicit").getAsBoolean(),
                j.get("order").getAsLong(),
                JobState.valueOf(j.get("state").getAsString()),
                guards,
                GuardAction.valueOf(j.get("onUnmet").getAsString()),
                FailurePolicy.valueOf(j.get("onFailure").getAsString()),
                j.get("maxAttempts").getAsInt(),
                j.get("attempts").getAsInt(),
                after,
                field(j, "result"),
                j.get("retryAt").getAsLong(),
                j.has("principal") ? java.util.UUID.fromString(field(j, "principal")) : null,
                !j.has("creativeSensitive") || j.get("creativeSensitive").getAsBoolean(),
                dev.friendai.foundation.diagnostics.LogContext.NONE,
                // A file written before the queue kept this tick does not pretend to know it: -1 is "unknown".
                j.has("queued") ? j.get("queued").getAsLong() : -1,
                j.has("queuedDistance") ? j.get("queuedDistance").getAsLong() : -1,
                j.has("team") ? field(j, "team") : "");
    }

    private static JsonObject cursorJson(PlanCursor cursor) {
        JsonObject json = new JsonObject();
        json.addProperty("startTick", cursor.startTick());
        json.addProperty("startDistance", cursor.startDistance());
        JsonArray stack = new JsonArray();
        for (PlanCursor.Frame frame : cursor.stack()) {
            JsonObject f = new JsonObject();
            JsonArray route = new JsonArray();
            frame.route().forEach(route::add);
            f.add("route", route);
            f.addProperty("nextIndex", frame.nextIndex());
            f.addProperty("pathPrefix", frame.pathPrefix());
            f.addProperty("ownerPath", frame.ownerPath());
            f.addProperty("repeatBody", frame.repeatBody());
            stack.add(f);
        }
        json.add("stack", stack);
        JsonObject branches = new JsonObject();
        cursor.selectedBranches().forEach(branches::addProperty);
        json.add("branches", branches);
        JsonObject repeats = new JsonObject();
        cursor.repeatIterations().forEach(repeats::addProperty);
        json.add("repeats", repeats);
        json.addProperty("pendingPath", cursor.pendingActionPath());
        json.addProperty("pendingJob", cursor.pendingJobId());
        if (cursor.pendingAction() != null) json.add("pendingAction", PlanCodec.actionJson(cursor.pendingAction()));
        return json;
    }

    private static PlanCursor readCursor(JsonObject json) {
        List<PlanCursor.Frame> stack = new ArrayList<>();
        for (var e : json.getAsJsonArray("stack")) {
            JsonObject f = e.getAsJsonObject();
            List<Integer> route = new ArrayList<>();
            for (var part : f.getAsJsonArray("route")) route.add(part.getAsInt());
            stack.add(new PlanCursor.Frame(
                    route,
                    f.get("nextIndex").getAsInt(),
                    field(f, "pathPrefix"),
                    field(f, "ownerPath"),
                    f.get("repeatBody").getAsBoolean()));
        }
        Map<String, Boolean> branches = new java.util.LinkedHashMap<>();
        for (String key : json.getAsJsonObject("branches").keySet())
            branches.put(key, json.getAsJsonObject("branches").get(key).getAsBoolean());
        Map<String, Integer> repeats = new java.util.LinkedHashMap<>();
        for (String key : json.getAsJsonObject("repeats").keySet())
            repeats.put(key, json.getAsJsonObject("repeats").get(key).getAsInt());
        String pendingPath = field(json, "pendingPath");
        QueuedStep pending =
                json.has("pendingAction") ? PlanCodec.readAction(json.getAsJsonObject("pendingAction")) : null;
        long pendingJob = json.has("pendingJob") ? json.get("pendingJob").getAsLong() : 0;
        return new PlanCursor(
                stack,
                branches,
                repeats,
                json.get("startTick").getAsLong(),
                json.get("startDistance").getAsLong(),
                pendingPath,
                pending,
                pendingJob);
    }

    private static String bounded(String value) {
        return bounded(value, MAX_FIELD_CHARS);
    }

    private static String bounded(String value, int max) {
        return value == null ? "" : value.substring(0, Math.min(value.length(), max));
    }

    private static String field(JsonObject object, String name) {
        String value = object.get(name).getAsString();
        if (value.length() > MAX_FIELD_CHARS) throw new IllegalArgumentException("field too long");
        return value;
    }
}
