package dev.friendai.agent.autonomy;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Durable free-time development plan for one companion. It selects one milestone at a time from the existing shared
 * {@link BaseAgenda} facilities and the personal {@link ProgressionLadder} gear stage, keeps that commitment across
 * short shifts and recomputes the next concrete step and completion from live world facts. A milestone already claimed
 * by a sibling is never picked twice, construction permissions filter building steps, and an unavailable prerequisite
 * keeps a bounded concrete reason instead of silently switching work.
 */
public final class DevelopmentPlan {
    public static final int MAX_NEXT = 160;
    public static final int MAX_BLOCKER = 120;
    /** How many upcoming milestones the planner-facing roadmap names. */
    public static final int MAX_ROADMAP = 3;

    /**
     * Facts read on the server thread for one decision.
     *
     * @param gearStage the ladder stage currently missing gear, or the final stage once every gear requirement is met
     * @param missingGear item ids still missing for that stage; empty means the stage gear is complete
     * @param allowBuilding whether autonomous construction and placement are permitted
     */
    public record Facts(
            BaseAgenda.Facilities facilities,
            int crewSize,
            String gearStage,
            List<String> missingGear,
            boolean allowBuilding,
            boolean hasCraftingTable,
            boolean hasFurnace,
            long nowMillis,
            FreeTimePriority priority,
            String homeBuildBlocker) {
        public Facts {
            gearStage = gearStage == null ? "" : gearStage;
            missingGear = missingGear == null ? List.of() : List.copyOf(missingGear);
            priority = priority == null ? FreeTimePriority.NONE : priority;
            homeBuildBlocker = homeBuildBlocker == null ? "" : homeBuildBlocker.strip();
        }

        /** The shape before the protected-home placement fact was added. */
        public Facts(
                BaseAgenda.Facilities facilities,
                int crewSize,
                String gearStage,
                List<String> missingGear,
                boolean allowBuilding,
                boolean hasCraftingTable,
                boolean hasFurnace,
                long nowMillis,
                FreeTimePriority priority) {
            this(
                    facilities,
                    crewSize,
                    gearStage,
                    missingGear,
                    allowBuilding,
                    hasCraftingTable,
                    hasFurnace,
                    nowMillis,
                    priority,
                    "");
        }

        public boolean homePlacementBlocked() {
            return !homeBuildBlocker.isBlank();
        }

        public Facts(
                BaseAgenda.Facilities facilities,
                int crewSize,
                String gearStage,
                List<String> missingGear,
                boolean allowBuilding,
                boolean hasCraftingTable,
                boolean hasFurnace,
                long nowMillis) {
            this(
                    facilities,
                    crewSize,
                    gearStage,
                    missingGear,
                    allowBuilding,
                    hasCraftingTable,
                    hasFurnace,
                    nowMillis,
                    FreeTimePriority.NONE,
                    "");
        }
    }

    /** One concrete milestone with its measurable completion condition and bounded material target. */
    public record Milestone(
            String id,
            NeedKind need,
            String goal,
            List<String> criteria,
            String nextStep,
            String targetItem,
            int targetCount,
            boolean building,
            boolean sharedFacility) {
        public Milestone {
            criteria = criteria == null ? List.of() : List.copyOf(criteria);
            nextStep = nextStep == null ? "" : nextStep;
            targetItem = targetItem == null ? "" : targetItem;
            targetCount = Math.max(0, targetCount);
        }
    }

    /** The small durable part kept per companion across shifts and reloads. */
    public record State(String milestoneId, long startedMillis, String nextStep, String blocker) {
        public State {
            milestoneId = milestoneId == null ? "" : milestoneId.strip();
            nextStep = nextStep == null ? "" : FreeTime.cut(nextStep.strip(), MAX_NEXT);
            blocker = blocker == null ? "" : FreeTime.cut(blocker.strip(), MAX_BLOCKER);
        }

        public boolean active() {
            return !milestoneId.isBlank();
        }
    }

    /**
     * Result of one resolution. {@code state} is the value to persist (or clear when null); {@code milestone} is the
     * active milestone, {@code completed} is true when the previously stored milestone just finished.
     */
    public record Resolution(State state, Milestone milestone, String nextStep, String blocker, boolean completed) {}

    private DevelopmentPlan() {}

    /** Resolves the companion's milestone from live facts, keeping an unfinished commitment and skipping claims. */
    public static Resolution resolve(Facts facts, State stored, Set<String> claimedByOthers, Set<String> unavailable) {
        if (facts == null || facts.facilities() == null) {
            return new Resolution(
                    stored != null && stored.active()
                            ? new State(
                                    stored.milestoneId(),
                                    stored.startedMillis(),
                                    "",
                                    "base facilities are in an unloaded site")
                            : null,
                    null,
                    "",
                    "base facilities are in an unloaded site",
                    false);
        }
        Set<String> claimed = claimedByOthers == null ? Set.of() : claimedByOthers;
        Set<String> blocked = unavailable == null ? Set.of() : unavailable;
        String homeBlocker = facts.homeBuildBlocker();
        boolean completed = false;
        boolean activeBlocked = false;
        State activeBlockedState = null;
        Milestone blockedMilestone = null;
        if (stored != null && stored.active()) {
            Milestone active = milestone(stored.milestoneId(), facts);
            if (active == null || isComplete(active.id(), facts)) {
                completed = active != null;
            } else if (blocked.contains(active.id())) {
                // Park only this milestone and look for another eligible one; when nothing else fits, keep the
                // original commitment visible with its concrete blocker.
                activeBlocked = true;
                blockedMilestone = active;
                activeBlockedState =
                        new State(active.id(), stored.startedMillis(), "", "prerequisite unavailable: " + active.id());
            } else if (!facts.allowBuilding() && active.building()) {
                State state = new State(active.id(), stored.startedMillis(), "", "construction is disabled");
                return new Resolution(state, active, "", state.blocker(), false);
            } else if (!homeBlocker.isEmpty() && needsHomePlacement(active.id())) {
                State state = new State(active.id(), stored.startedMillis(), "", homeBlocker);
                return new Resolution(state, active, "", homeBlocker, false);
            } else if (active.sharedFacility() && claimed.contains(active.id())) {
                // A duplicate claim cannot survive: release it and choose another permitted milestone.
            } else {
                if (facts.priority().active() && !facts.priority().favorsMilestone(active.id())) {
                    Milestone favored = favoredCandidate(facts, claimed, blocked);
                    if (favored != null) {
                        State state = new State(favored.id(), facts.nowMillis(), favored.nextStep(), "");
                        return new Resolution(state, favored, favored.nextStep(), "", false);
                    }
                }
                State state = new State(active.id(), stored.startedMillis(), active.nextStep(), "");
                return new Resolution(state, active, active.nextStep(), "", false);
            }
        }
        boolean sawBuilding = false;
        boolean sawClaimed = false;
        boolean sawUnavailable = false;
        boolean sawHomeBlocked = false;
        Milestone homeBlockedMilestone = null;
        for (Milestone candidate : FreeTimePriority.orderMilestones(candidates(facts), facts.priority())) {
            if (isComplete(candidate.id(), facts)) continue;
            if (!homeBlocker.isEmpty() && needsHomePlacement(candidate.id())) {
                sawHomeBlocked = true;
                if (homeBlockedMilestone == null) homeBlockedMilestone = candidate;
                continue;
            }
            if (candidate.sharedFacility() && claimed.contains(candidate.id())) {
                sawClaimed = true;
                continue;
            }
            if (blocked.contains(candidate.id())) {
                sawUnavailable = true;
                continue;
            }
            if (candidate.building() && !facts.allowBuilding()) {
                sawBuilding = true;
                continue;
            }
            State state = new State(candidate.id(), facts.nowMillis(), candidate.nextStep(), "");
            return new Resolution(state, candidate, candidate.nextStep(), "", completed);
        }
        if (activeBlocked && activeBlockedState != null) {
            return new Resolution(activeBlockedState, blockedMilestone, "", activeBlockedState.blocker(), completed);
        }
        if (sawHomeBlocked && !sawBuilding && !sawClaimed && !sawUnavailable && homeBlockedMilestone != null) {
            State blockedState = new State(
                    homeBlockedMilestone.id(),
                    stored != null && stored.milestoneId().equals(homeBlockedMilestone.id())
                            ? stored.startedMillis()
                            : facts.nowMillis(),
                    "",
                    homeBlocker);
            return new Resolution(blockedState, homeBlockedMilestone, "", homeBlocker, completed);
        }
        String reason;
        if (sawBuilding) {
            reason = "construction is disabled";
        } else if (sawClaimed) {
            reason = "every eligible development milestone is already claimed";
        } else if (sawUnavailable) {
            reason = "development prerequisites are unavailable";
        } else {
            reason = "base and gear development complete";
        }
        return new Resolution(null, null, "", reason, completed);
    }

    private static Milestone favoredCandidate(Facts facts, Set<String> claimed, Set<String> blocked) {
        for (Milestone candidate : candidates(facts)) {
            if (!facts.priority().favorsMilestone(candidate.id())) continue;
            if (isComplete(candidate.id(), facts)) continue;
            if (facts.homePlacementBlocked() && needsHomePlacement(candidate.id())) continue;
            if (candidate.sharedFacility() && claimed.contains(candidate.id())) continue;
            if (blocked.contains(candidate.id())) continue;
            if (candidate.building() && !facts.allowBuilding()) continue;
            return candidate;
        }
        return null;
    }

    /** Milestones whose concrete next step places a facility at or near home. */
    private static boolean needsHomePlacement(String milestoneId) {
        return "STORAGE".equals(milestoneId) || "WORKSHOP".equals(milestoneId);
    }

    /** Every milestone that may be needed from these facts, in the early-survival order. */
    public static List<Milestone> candidates(Facts facts) {
        List<Milestone> list = new ArrayList<>();
        if (facts == null || facts.facilities() == null) return List.copyOf(list);
        BaseAgenda.Plan plan = BaseAgenda.plan(facts.facilities(), facts.crewSize());
        Set<String> ids = new LinkedHashSet<>();
        for (BaseAgenda.Step step : plan.remaining()) ids.add(step.milestone().name());
        if (!facts.facilities().sheltered() && !ids.contains("SHELTER")) ids.add("SHELTER");
        for (String id : ids) list.add(milestone(id, facts));
        if (!facts.missingGear().isEmpty() && !facts.gearStage().isBlank()) {
            Milestone gear = milestone("GEAR_" + facts.gearStage(), facts);
            if (gear != null) list.add(gear);
        }
        return List.copyOf(list);
    }

    /** The concrete definition of one milestone id for these live facts, or null for an unknown id. */
    public static Milestone milestone(String id, Facts facts) {
        if (id == null || id.isBlank() || facts == null || facts.facilities() == null) return null;
        int people = Math.max(1, Math.max(facts.crewSize(), facts.facilities().crewSize()));
        BaseAgenda.Facilities facilities = facts.facilities();
        if ("SHELTER".equals(id)) {
            return new Milestone(
                    id,
                    NeedKind.BUILD,
                    "build a safe roofed shelter",
                    List.of("a house place is remembered near the base"),
                    "build a small house with build_structure and remember it as home",
                    "minecraft:oak_planks",
                    24,
                    true,
                    true);
        }
        if ("BEDS".equals(id)) {
            int missing = Math.max(1, people - facilities.beds());
            return new Milestone(
                    id,
                    NeedKind.BUILD,
                    "place beds for the whole crew",
                    List.of(people + " usable bed(s) near home"),
                    "craft or obtain " + missing + " bed(s) and place them at home",
                    "minecraft:white_bed",
                    missing,
                    true,
                    true);
        }
        if ("FOOD".equals(id)) {
            int missing = Math.max(1, people * 2 - facilities.foodServings());
            return new Milestone(
                    id,
                    NeedKind.FOOD,
                    "secure enough food for the crew",
                    List.of((people * 2) + " food servings in crew stock"),
                    "grow, cook or gather " + missing + " more food serving(s)",
                    "minecraft:bread",
                    missing,
                    false,
                    true);
        }
        if ("LIGHTING".equals(id)) {
            int missing = Math.max(1, people - facilities.lightSources());
            return new Milestone(
                    id,
                    NeedKind.LIGHT,
                    "light the base and its paths",
                    List.of(people + " light source(s) near home"),
                    "craft torches and place " + missing + " around home",
                    "minecraft:torch",
                    missing,
                    true,
                    true);
        }
        if ("STORAGE".equals(id)) {
            return new Milestone(
                    id,
                    NeedKind.STORAGE,
                    "add storage for shared stock",
                    List.of((people * 4) + " storage slots in a remembered storage place"),
                    facts.homePlacementBlocked() ? "" : "craft and place a chest at home and remember it as storage",
                    "minecraft:chest",
                    1,
                    true,
                    true);
        }
        if ("WORKSHOP".equals(id)) {
            String item = !facts.hasCraftingTable()
                    ? "minecraft:crafting_table"
                    : !facts.hasFurnace() ? "minecraft:furnace" : "minecraft:crafting_table";
            return new Milestone(
                    id,
                    NeedKind.BUILD,
                    "set up a usable workshop",
                    List.of("two usable crafting or smelting stations near home"),
                    facts.homePlacementBlocked() ? "" : "craft or obtain " + item + " and place it near home",
                    item,
                    1,
                    true,
                    true);
        }
        if (id.startsWith("GEAR_")) {
            String stage = id.substring("GEAR_".length());
            String missing = facts.missingGear().isEmpty()
                    ? "gear for stage " + stage
                    : String.join(
                            ", ",
                            facts.missingGear()
                                    .subList(0, Math.min(4, facts.missingGear().size())));
            String target = facts.missingGear().isEmpty()
                    ? "minecraft:wooden_pickaxe"
                    : facts.missingGear().getFirst();
            return new Milestone(
                    id,
                    NeedKind.GEAR,
                    "improve personal gear to " + stage,
                    List.of("worn or carried gear meets stage " + stage),
                    "obtain or craft the missing gear for " + stage + ": " + missing,
                    target,
                    1,
                    false,
                    false);
        }
        return null;
    }

    /** Whether the milestone's measurable completion condition is satisfied by these live facts. */
    public static boolean isComplete(String id, Facts facts) {
        if (id == null || id.isBlank() || facts == null || facts.facilities() == null) return false;
        BaseAgenda.Facilities facilities = facts.facilities();
        int people = Math.max(1, Math.max(facts.crewSize(), facilities.crewSize()));
        if ("SHELTER".equals(id)) return facilities.sheltered();
        if ("BEDS".equals(id)) return facilities.beds() >= people;
        if ("FOOD".equals(id)) return facilities.foodServings() >= people * 2;
        if ("LIGHTING".equals(id)) return facilities.lightSources() >= Math.max(1, people);
        if ("STORAGE".equals(id)) return facilities.storageSlots() >= people * 4;
        if ("WORKSHOP".equals(id)) return facilities.craftingStations() >= 2;
        if (id.startsWith("GEAR_")) {
            String stage = id.substring("GEAR_".length());
            return !stage.equals(facts.gearStage()) || facts.missingGear().isEmpty();
        }
        return false;
    }

    /**
     * The next few development milestones in order, starting with the active commitment, so the planner can see
     * several steps ahead instead of only the current step. Complete, disallowed and home-blocked milestones are
     * omitted; one blocked requirement never hides independent useful work.
     */
    public static List<String> roadmap(Facts facts, State stored) {
        if (facts == null || facts.facilities() == null) return List.of();
        List<String> goals = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        if (stored != null && stored.active()) {
            Milestone active = milestone(stored.milestoneId(), facts);
            if (active != null
                    && !isComplete(active.id(), facts)
                    && allowedForRoadmap(active, facts)
                    && seen.add(active.id())) {
                goals.add(active.goal());
            }
        }
        for (Milestone candidate : FreeTimePriority.orderMilestones(candidates(facts), facts.priority())) {
            if (goals.size() >= MAX_ROADMAP) break;
            if (isComplete(candidate.id(), facts) || !allowedForRoadmap(candidate, facts)) continue;
            if (seen.add(candidate.id())) goals.add(candidate.goal());
        }
        return List.copyOf(goals);
    }

    /** The bounded roadmap line for the planner, or empty when no permitted milestone remains. */
    public static String roadmapLine(Facts facts, State stored) {
        List<String> roadmap = roadmap(facts, stored);
        return roadmap.isEmpty() ? "" : "Development roadmap: " + String.join(" -> ", roadmap);
    }

    private static boolean allowedForRoadmap(Milestone milestone, Facts facts) {
        if (milestone.building() && !facts.allowBuilding()) return false;
        return !(facts.homePlacementBlocked() && needsHomePlacement(milestone.id()));
    }

    /** A short player/model-facing goal label for the milestone id. */
    public static String goal(String id) {
        if (id == null || id.isBlank()) return "";
        if (id.startsWith("GEAR_")) return "gear stage " + id.substring("GEAR_".length());
        return switch (id) {
            case "SHELTER" -> "build a safe roofed shelter";
            case "BEDS" -> "place beds for the whole crew";
            case "FOOD" -> "secure enough food for the crew";
            case "LIGHTING" -> "light the base and its paths";
            case "STORAGE" -> "add storage for shared stock";
            case "WORKSHOP" -> "set up a usable workshop";
            default -> id;
        };
    }

    /** One bounded line for the director prompt, status or structured log; empty without an active state. */
    public static String line(State state) {
        if (state == null || !state.active()) {
            return state != null && !state.blocker().isBlank() ? state.blocker() : "";
        }
        StringBuilder text = new StringBuilder("Milestone: ").append(goal(state.milestoneId()));
        if (!state.nextStep().isBlank()) text.append("; next: ").append(state.nextStep());
        if (!state.blocker().isBlank()) text.append("; blocked: ").append(state.blocker());
        return text.toString();
    }

    /**
     * The facts relevant to reconsidering one parked milestone: a changed station, bed, stock or permission wakes it
     * while unrelated progress elsewhere leaves it parked. Pure and stable so callers can compare snapshots.
     */
    public static String relevantEvidence(String milestoneId, Facts facts) {
        if (facts == null || facts.facilities() == null) return "";
        BaseAgenda.Facilities f = facts.facilities();
        int people = Math.max(1, Math.max(facts.crewSize(), f.crewSize()));
        if (milestoneId == null) milestoneId = "";
        if (milestoneId.startsWith("GEAR_")) {
            return "stage=" + facts.gearStage() + ";missing=" + String.join(",", facts.missingGear());
        }
        return switch (milestoneId) {
            case "WORKSHOP" ->
                "stations=" + f.craftingStations() + ";table=" + facts.hasCraftingTable() + ";furnace="
                        + facts.hasFurnace() + ";build=" + facts.allowBuilding() + ";home="
                        + facts.homeBuildBlocker();
            case "BEDS" -> "beds=" + f.beds() + ";crew=" + people;
            case "FOOD" -> "food=" + f.foodServings() + ";crew=" + people;
            case "LIGHTING" -> "lights=" + f.lightSources() + ";crew=" + people;
            case "STORAGE" -> "slots=" + f.storageSlots() + ";crew=" + people + ";home=" + facts.homeBuildBlocker();
            case "SHELTER" -> "sheltered=" + f.sheltered() + ";build=" + facts.allowBuilding();
            default ->
                "sheltered=" + f.sheltered() + ";beds=" + f.beds() + ";food=" + f.foodServings()
                        + ";lights=" + f.lightSources() + ";slots=" + f.storageSlots() + ";stations="
                        + f.craftingStations() + ";build=" + facts.allowBuilding() + ";gear=" + facts.gearStage();
        };
    }

    /** The bounded line for the model's free-time shift event. */
    public static String promptLine(State state) {
        return line(state);
    }

    /** All milestone ids referenced by the current facts, for claim bookkeeping. */
    public static List<String> ids(Facts facts) {
        return candidates(facts).stream().map(Milestone::id).toList();
    }
}
