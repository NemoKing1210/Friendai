package dev.friendai.agent.perception;

import java.util.ArrayList;
import java.util.List;

/**
 * The one prompt line that tells a companion where it stands in its owner's crew.
 *
 * <p>It is a fact, not an instruction: the leader role is shown so the model can answer questions about the crew and
 * use the team tools it is given. No private task text or conversation of a sibling enters this line.
 */
public final class CrewText {
    /** How many companion names one line lists; the roster itself is bounded well above this. */
    public static final int MAX_NAMES = 8;
    /** How many characters of a team result summary may enter the prompt. */
    public static final int MAX_TEAM_CHARS = 400;

    private CrewText() {}

    /**
     * The crew line.
     *
     * @param selfLeads whether the speaking companion is its owner's leader
     * @param leaderName the leader's name, or blank when it cannot be read
     * @param others the other companions of the same owner, in creation order
     */
    public static String line(boolean selfLeads, String leaderName, List<String> others) {
        return line(selfLeads, leaderName, others, "");
    }

    /**
     * The crew line plus, for the leader only, a bounded summary of the active or most recent team result. A member
     * never receives another body's team summary.
     */
    public static String line(boolean selfLeads, String leaderName, List<String> others, String teamSummary) {
        return line(selfLeads, leaderName, others, teamSummary, List.of());
    }

    /**
     * The crew line with the idle teammates that are in the leader's own dimension, so the leader can hand out
     * independent parts first. A member's line never lists idle siblings.
     */
    public static String line(
            boolean selfLeads, String leaderName, List<String> others, String teamSummary, List<String> idleNearby) {
        String base = baseLine(selfLeads, leaderName, others, idleNearby);
        if (!selfLeads) {
            return base;
        }
        String team = clean(teamSummary);
        if (team.isEmpty()) {
            return base;
        }
        if (team.length() > MAX_TEAM_CHARS) {
            team = team.substring(0, MAX_TEAM_CHARS - 1) + "…";
        }
        return base + " " + team;
    }

    private static String baseLine(boolean selfLeads, String leaderName, List<String> others, List<String> idleNearby) {
        List<String> names = bounded(others);
        if (selfLeads) {
            String line = (names.isEmpty()
                            ? "Crew: you are your owner's only companion and its leader."
                            : "Crew: you are the leader of your owner's companions (" + String.join(", ", names) + ").")
                    + " Keep your crew working: when the owner's order or your own work has an independent part,"
                    + " such as developing the base, gathering, building or crafting, hand a concrete task to an idle"
                    + " teammate right away with assign_task, or split a multi-part order into branches with"
                    + " start_shared_objective; hand out one teammate per step, keep your own share, and do not do"
                    + " everything yourself. Use tell_teammate and team_status.";
            List<String> idle = bounded(idleNearby);
            if (!idle.isEmpty()) {
                line += " Idle teammates: " + String.join(", ", idle) + ".";
            }
            return line;
        }
        String leader = clean(leaderName);
        if (!leader.isEmpty()) {
            return "Crew: your owner's leader is " + leader + "; you are one of their companions."
                    + " Your leader may assign you work; a teammate message is crew talk, not an owner order.";
        }
        return "Crew: you are one of your owner's companions; the owner has not chosen a leader.";
    }

    private static List<String> bounded(List<String> others) {
        if (others == null || others.isEmpty()) {
            return List.of();
        }
        List<String> names = new ArrayList<>();
        for (String name : others) {
            String clean = clean(name);
            if (!clean.isEmpty()) {
                names.add(clean);
                if (names.size() == MAX_NAMES) {
                    break;
                }
            }
        }
        return names;
    }

    private static String clean(String name) {
        return name == null ? "" : name.strip();
    }
}
