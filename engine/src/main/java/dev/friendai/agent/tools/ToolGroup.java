package dev.friendai.agent.tools;

import java.util.Locale;
import java.util.Optional;

/** The families of tools; they mirror the {@code *Tools} classes so a new tool lands in an obvious group. */
public enum ToolGroup {
    CORE,
    /**
     * The work controls: queue and goal changes. Only a turn that may start work carries them, because a greeting
     * or a world notice answers from the queue context it already has.
     */
    QUEUE,
    /** Dry-run and plan-shape tools an ordinary action turn does not need; unlocked with {@code request_tools}. */
    PLANNING,
    MOVEMENT,
    GATHERING,
    INVENTORY,
    BUILDING,
    STORAGE,
    CRAFTING,
    COOKING,
    ENCHANT,
    COMBAT,
    SURVIVAL,
    FARMING,
    ANIMALS,
    OBTAIN,
    TRADING,
    RESOURCE,
    BLUEPRINT,
    STRUCTURE,
    INFO,
    MEMORY,
    TRUST,
    CONTROL,
    BODY,
    INTERACTION,
    PLACE,
    AUTONOMY,
    /** The owner's crew: who leads it and, later, how its members are given work. */
    TEAM,
    FIRE;

    /** The group named by the model, ignoring case; empty for anything unknown. */
    public static Optional<ToolGroup> parse(String text) {
        if (text == null) {
            return Optional.empty();
        }
        String normalized = text.strip().toUpperCase(Locale.ROOT);
        for (ToolGroup group : values()) {
            if (group.name().equals(normalized)) {
                return Optional.of(group);
            }
        }
        return Optional.empty();
    }
}
