package dev.friendai.agent.autonomy;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Whether free time may start a step that builds.
 *
 * <p>{@code autonomy.allowBuilding} reads as a promise to the owner: off means free time gathers, travels, crafts and
 * cooks, but never raises a structure or places the owner's blocks. Filtering the agenda and the deterministic
 * templates keeps most paths honest, but a planner answer, a step re-emitted from a structured plan, a job restored
 * after a reload and an owner turn that re-links an autonomous plan all reach the queue without passing through that
 * filter. Admission asks {@link #denied} before the planner sees a building tool, and the activation boundary asks
 * {@link #mayStart} before the step runs, so the switch holds on every path.
 *
 * <p>Lighting is not building. A torch in a dark shelter is self-care, and the shelter reflex already prefers it to
 * walls even when building is off, so {@code light_area} stays available; so do the tools that only use a block, such
 * as a door. Which tools count as building is decided where the tool is registered, next to its catalog group.
 */
public final class AutonomousWork {
    /** The goal prefix of a plan free time queued itself; it is the durable marker of autonomous work. */
    public static final String PLAN_PREFIX = "free time: ";

    private AutonomousWork() {}

    /**
     * Whether free time may start a step that builds.
     *
     * @param autonomous whether the job belongs to a plan free time started
     * @param buildingAllowed {@code autonomy.allowBuilding} as it is now, read when the step is about to start
     * @param builds whether this tool raises, places or clears construction
     */
    public static boolean mayStart(boolean autonomous, boolean buildingAllowed, boolean builds) {
        return !autonomous || buildingAllowed || !builds;
    }

    /** The refusal an autonomous building step gets once the switch is off. */
    public static String refusal(String tool) {
        return "autonomous building is switched off, so free time cannot run " + tool;
    }

    /**
     * The tools free time must not use now: its permanent rails, plus every building tool while the switch is off.
     * One list is used for the planner's tool set and for the enqueue that accepts its answer, so a tool the model was
     * never offered cannot arrive through a stale or re-emitted proposal.
     *
     * @param rails the tools free time never uses, whatever the settings say
     * @param buildingTools every plannable tool that builds
     * @param buildingAllowed {@code autonomy.allowBuilding} as it is now
     */
    public static Set<String> denied(Set<String> rails, Set<String> buildingTools, boolean buildingAllowed) {
        if (buildingAllowed || buildingTools.isEmpty()) return rails;
        Set<String> denied = new LinkedHashSet<>(rails);
        denied.addAll(buildingTools);
        return Set.copyOf(denied);
    }
}
