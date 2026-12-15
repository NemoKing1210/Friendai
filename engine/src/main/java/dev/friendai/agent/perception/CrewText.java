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

    private CrewText() {}

    /**
     * The crew line.
     *
     * @param selfLeads whether the speaking companion is its owner's leader
     * @param leaderName the leader's name, or blank when it cannot be read
     * @param others the other companions of the same owner, in creation order
     */
    public static String line(boolean selfLeads, String leaderName, List<String> others) {
        List<String> names = bounded(others);
        if (selfLeads) {
            return (names.isEmpty()
                            ? "Crew: you are your owner's only companion and its leader."
                            : "Crew: you are the leader of your owner's companions (" + String.join(", ", names) + ").")
                    + " You may hand queued work to a teammate with assign_task and send a short message with"
                    + " tell_teammate.";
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
