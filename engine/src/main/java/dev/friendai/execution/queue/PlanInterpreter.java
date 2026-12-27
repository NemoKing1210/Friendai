package dev.friendai.execution.queue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Deterministic pure interpreter for bounded conditional plans. */
public final class PlanInterpreter {
    private static final int MAX_CONTROL_TRANSITIONS_PER_ADVANCE = 256;

    private PlanInterpreter() {}

    public sealed interface ActionResult permits ActionResult.None, ActionResult.Succeeded, ActionResult.Failed {
        record None() implements ActionResult {}

        record Succeeded() implements ActionResult {}

        record Failed(String summary) implements ActionResult {
            public Failed {
                summary = summary == null || summary.isBlank() ? "action failed" : summary;
            }
        }
    }

    public sealed interface Event permits Event.EmitAction, Event.Complete, Event.Failed, Event.Undecided {
        record EmitAction(QueuedStep step, String path) implements Event {}

        record Complete() implements Event {}

        record Failed(String path, String reason) implements Event {}

        /** A condition on the path needs evidence the facts do not carry; the cursor keeps its place. */
        record Undecided(String path, String reason) implements Event {}
    }

    public record Transition(PlanCursor cursor, Event event) {}

    /**
     * How many actions a plan still has to emit, and whether that number is the whole truth.
     *
     * <p>{@code exact} is false when the count is a lower bound: a conditional or repeat whose guard the snapshot
     * cannot settle, a path that fails on the way, or no facts at all to evaluate a guard with.
     */
    public record Remaining(int actions, boolean exact) {
        public Remaining {
            actions = Math.max(0, actions);
        }
    }

    /** A flat plan has no conditional path: its pending jobs are exactly the work left. */
    public static Remaining remaining(int pendingJobs) {
        return new Remaining(pendingJobs, true);
    }

    /**
     * How many actions a stored plan still has, keyed on the right shape. A flat plan stores a definition but no
     * cursor, so its pending jobs are the whole truth; a structured plan has a cursor and counts its committed path
     * from it. The definition alone cannot tell the two apart.
     */
    public static Remaining remaining(PlanRecord plan, int pendingJobs, GuardFacts facts) {
        if (plan == null || plan.definition() == null || plan.cursor() == null) return remaining(pendingJobs);
        return remaining(plan.definition(), plan.cursor(), facts);
    }

    /**
     * Counts the actions the plan would emit from {@code cursor} if every step succeeded, by driving the same
     * {@link #advance} the queue uses. The input cursor is never mutated. Without facts no guard can be settled, so
     * only the leading unconditional actions are counted and the answer is a lower bound.
     */
    public static Remaining remaining(PlanDefinition plan, PlanCursor cursor, GuardFacts facts) {
        if (plan == null) return new Remaining(0, false);
        PlanCursor from = cursor == null ? PlanCursor.start(0, 0) : cursor;
        if (facts == null) return withoutFacts(plan, from);
        int actions = from.pendingActionPath().isEmpty() ? 0 : 1;
        PlanCursor walk = from;
        ActionResult result =
                from.pendingActionPath().isEmpty() ? new ActionResult.None() : new ActionResult.Succeeded();
        for (int transitions = 0; transitions <= MAX_CONTROL_TRANSITIONS_PER_ADVANCE; transitions++) {
            Transition transition = advance(plan, walk, facts, result);
            if (transition.event() instanceof Event.Complete) return new Remaining(actions, true);
            if (transition.event() instanceof Event.Failed) return new Remaining(actions, false);
            if (transition.event() instanceof Event.Undecided) return new Remaining(actions, false);
            actions++;
            if (transition.cursor().equals(walk)) return new Remaining(actions, false);
            walk = transition.cursor();
            result = new ActionResult.Succeeded();
        }
        return new Remaining(actions, false);
    }

    /**
     * True when the plan, started now, would finish without running a single action: every condition skips its steps
     * and every repeat's {@code until} already holds. Such a plan does nothing while reporting success, so a caller
     * queuing work for an order refuses it instead. Without facts nothing can be settled and the answer is false.
     */
    public static boolean finishesIdle(PlanDefinition plan, GuardFacts facts) {
        return finishesIdle(plan, facts, 0, 0);
    }

    /**
     * The same check for a plan that would start at the given queue frame: elapsed conditions are measured from that
     * prospective start, not from zero, so an unrelated early clock cannot make a future wait look already done.
     */
    public static boolean finishesIdle(PlanDefinition plan, GuardFacts facts, long startTick, long startDistance) {
        if (plan == null || facts == null) return false;
        return advance(plan, PlanCursor.start(startTick, startDistance), facts, new ActionResult.None())
                        .event()
                instanceof Event.Complete;
    }

    private static Remaining withoutFacts(PlanDefinition plan, PlanCursor cursor) {
        int actions = cursor.pendingActionPath().isEmpty() ? 0 : 1;
        if (cursor.stack().isEmpty()) return new Remaining(actions, false);
        PlanCursor.Frame frame = cursor.stack().getLast();
        List<PlanNode> sequence;
        try {
            sequence = resolveSequence(plan, frame.route());
        } catch (RuntimeException e) {
            return new Remaining(actions, false);
        }
        for (int index = frame.nextIndex(); index < sequence.size(); index++) {
            if (!(sequence.get(index) instanceof PlanNode.Action)) break;
            actions++;
        }
        return new Remaining(actions, false);
    }

    public static Transition advance(PlanDefinition plan, PlanCursor cursor, GuardFacts facts, ActionResult result) {
        if (plan == null || cursor == null || facts == null || result == null)
            throw new IllegalArgumentException("interpreter input");
        long startTick = cursor.startTick();
        long startDistance = cursor.startDistance();
        Mutable state = new Mutable(cursor);
        if (!cursor.pendingActionPath().isEmpty()) {
            if (result instanceof ActionResult.Failed failed) {
                return failed(state, cursor.pendingActionPath(), failed.summary());
            }
            if (result instanceof ActionResult.None) {
                return new Transition(cursor, new Event.EmitAction(cursor.pendingAction(), cursor.pendingActionPath()));
            }
            state.pendingPath = "";
            state.pendingAction = null;
            state.pendingJobId = 0;
        } else if (!(result instanceof ActionResult.None)) {
            return failed(state, "plan", "received an action result while no action was pending");
        }

        int transitions = 0;
        while (!state.stack.isEmpty()) {
            if (++transitions > MAX_CONTROL_TRANSITIONS_PER_ADVANCE) {
                return failed(state, "plan", "interpreter advancement limit exceeded");
            }
            PlanCursor.Frame frame = state.stack.getLast();
            List<PlanNode> sequence = resolveSequence(plan, frame.route());
            if (frame.nextIndex() >= sequence.size()) {
                state.stack.removeLast();
                if (frame.repeatBody()) {
                    PlanNode.Repeat repeat = (PlanNode.Repeat) nodeAtRoute(plan, frame.route());
                    int iteration = state.repeatIterations.getOrDefault(frame.ownerPath(), 1);
                    Guard.Truth until = repeat.until().evaluate(facts, startTick, startDistance);
                    if (until == Guard.Truth.UNKNOWN) {
                        // Missing evidence neither ends the loop nor starts another pass: put the frame back.
                        state.stack.add(frame);
                        return undecided(state, frame.ownerPath() + " → repeat → until", repeat.until());
                    }
                    if (until == Guard.Truth.TRUE) continue;
                    if (iteration >= repeat.maxIterations()) {
                        return failed(
                                state,
                                frame.ownerPath() + " → repeat → until",
                                "repeat limit reached at " + iteration + "/" + repeat.maxIterations() + " before "
                                        + repeat.until().describe());
                    }
                    state.repeatIterations.put(frame.ownerPath(), iteration + 1);
                    state.stack.add(repeatFrame(frame.route(), frame.ownerPath(), repeat));
                }
                continue;
            }

            int index = frame.nextIndex();
            PlanNode node = sequence.get(index);
            String nodePath = nodePath(frame, index + 1);
            if (node instanceof PlanNode.Conditional conditional) {
                Guard.Truth condition = conditional.condition().evaluate(facts, startTick, startDistance);
                if (condition == Guard.Truth.UNKNOWN) {
                    // No branch is selected from missing data; the cursor stays on this node.
                    return undecided(state, nodePath, conditional.condition());
                }
                state.replaceLast(withNext(frame, index + 1));
                boolean selectedThen = condition == Guard.Truth.TRUE;
                state.selectedBranches.put(nodePath, selectedThen);
                List<PlanNode> selected = selectedThen ? conditional.thenNodes() : conditional.elseNodes();
                if (!selected.isEmpty()) {
                    int kind = selectedThen ? 1 : 2;
                    state.stack.add(new PlanCursor.Frame(
                            appendRoute(frame.route(), index, kind),
                            0,
                            nodePath + (selectedThen ? " → then" : " → else"),
                            nodePath,
                            false));
                }
                continue;
            }
            if (node instanceof PlanNode.Repeat repeat) {
                Guard.Truth until = repeat.until().evaluate(facts, startTick, startDistance);
                if (until == Guard.Truth.UNKNOWN) return undecided(state, nodePath + " → until", repeat.until());
                state.replaceLast(withNext(frame, index + 1));
                if (until == Guard.Truth.TRUE) {
                    state.repeatIterations.put(nodePath, 0);
                    continue;
                }
                state.repeatIterations.put(nodePath, 1);
                state.stack.add(repeatFrame(appendRoute(frame.route(), index, 3), nodePath, repeat));
                continue;
            }
            PlanNode.Action action = (PlanNode.Action) node;
            state.replaceLast(withNext(frame, index + 1));
            state.pendingPath = nodePath;
            state.pendingAction = action.step();
            state.pendingJobId = 0;
            return new Transition(state.freeze(), new Event.EmitAction(action.step(), nodePath));
        }
        return new Transition(state.freeze(), new Event.Complete());
    }

    /**
     * Whether the plan, from its saved cursor, is currently waiting for evidence it does not have, and the first
     * condition that asks for it. Well-defined on a persisted cursor, so a reload shows the same note.
     */
    public static java.util.Optional<String> undecided(PlanDefinition plan, PlanCursor cursor, GuardFacts facts) {
        if (plan == null || cursor == null || facts == null) return java.util.Optional.empty();
        // Walk a copy of the cursor: a pending action was already emitted, so it is settled, not undecided.
        Mutable walk = new Mutable(cursor);
        if (!walk.pendingPath.isEmpty()) {
            walk.pendingPath = "";
            walk.pendingAction = null;
            walk.pendingJobId = 0;
        }
        Transition transition = advance(plan, walk.freeze(), facts, new ActionResult.None());
        if (transition.event() instanceof Event.Undecided undecided) {
            return java.util.Optional.of(undecided.reason() + " at " + undecided.path());
        }
        return java.util.Optional.empty();
    }

    private static Transition undecided(Mutable state, String path, Guard guard) {
        return new Transition(state.freeze(), new Event.Undecided(path, guard.describe()));
    }

    private static PlanCursor.Frame repeatFrame(List<Integer> route, String path, PlanNode.Repeat repeat) {
        return new PlanCursor.Frame(route, 0, path + " → repeat", path, true);
    }

    private static PlanNode nodeAtRoute(PlanDefinition plan, List<Integer> route) {
        if (route.size() < 2 || route.getLast() != 3) throw new IllegalStateException("invalid repeat cursor route");
        List<PlanNode> sequence = resolveSequence(plan, route.subList(0, route.size() - 2));
        return sequence.get(route.get(route.size() - 2));
    }

    private static List<PlanNode> resolveSequence(PlanDefinition plan, List<Integer> route) {
        List<PlanNode> sequence = plan.nodes();
        for (int offset = 0; offset < route.size(); offset += 2) {
            PlanNode parent = sequence.get(route.get(offset));
            int kind = route.get(offset + 1);
            if (parent instanceof PlanNode.Conditional conditional && kind == 1) sequence = conditional.thenNodes();
            else if (parent instanceof PlanNode.Conditional conditional && kind == 2)
                sequence = conditional.elseNodes();
            else if (parent instanceof PlanNode.Repeat repeat && kind == 3) sequence = repeat.body();
            else throw new IllegalStateException("invalid cursor route");
        }
        return sequence;
    }

    private static String nodePath(PlanCursor.Frame frame, int index) {
        if (frame.pathPrefix().isEmpty()) return "step " + index;
        return frame.repeatBody() ? frame.pathPrefix() + " → step " + index : frame.pathPrefix() + " #" + index;
    }

    private static PlanCursor.Frame withNext(PlanCursor.Frame frame, int next) {
        return new PlanCursor.Frame(frame.route(), next, frame.pathPrefix(), frame.ownerPath(), frame.repeatBody());
    }

    private static List<Integer> appendRoute(List<Integer> route, int nodeIndex, int kind) {
        List<Integer> result = new ArrayList<>(route);
        result.add(nodeIndex);
        result.add(kind);
        return result;
    }

    private static Transition failed(Mutable state, String path, String reason) {
        return new Transition(state.freeze(), new Event.Failed(path, reason));
    }

    private static final class Mutable {
        private final List<PlanCursor.Frame> stack;
        private final Map<String, Boolean> selectedBranches;
        private final Map<String, Integer> repeatIterations;
        private final long startTick;
        private final long startDistance;
        private String pendingPath;
        private QueuedStep pendingAction;
        private long pendingJobId;

        private Mutable(PlanCursor cursor) {
            stack = new ArrayList<>(cursor.stack());
            selectedBranches = new HashMap<>(cursor.selectedBranches());
            repeatIterations = new HashMap<>(cursor.repeatIterations());
            startTick = cursor.startTick();
            startDistance = cursor.startDistance();
            pendingPath = cursor.pendingActionPath();
            pendingAction = cursor.pendingAction();
            pendingJobId = cursor.pendingJobId();
        }

        private void replaceLast(PlanCursor.Frame frame) {
            stack.set(stack.size() - 1, frame);
        }

        private PlanCursor freeze() {
            return new PlanCursor(
                    stack,
                    selectedBranches,
                    repeatIterations,
                    startTick,
                    startDistance,
                    pendingPath,
                    pendingAction,
                    pendingJobId);
        }
    }
}
