package dev.friendai.agent.routine;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** One owner's bounded routines, keyed by distinct routine name. Records stay independent per owner. */
public interface RoutineRepository {
    List<Routine> all(UUID owner);

    void saveAll(UUID owner, List<Routine> values);

    /** The first routine, kept for older single-routine readers. */
    default Optional<Routine> state(UUID owner) {
        return all(owner).stream().findFirst();
    }

    /** Adds a routine or replaces the one with the same name, leaving the other routines untouched. */
    default void save(UUID owner, Routine value) {
        List<Routine> next = new ArrayList<>(all(owner));
        boolean replaced = false;
        for (int i = 0; i < next.size(); i++) {
            if (next.get(i).name().equalsIgnoreCase(value.name())) {
                next.set(i, value);
                replaced = true;
                break;
            }
        }
        if (!replaced) next.add(value);
        saveAll(owner, next);
    }

    default void clear(UUID owner) {
        saveAll(owner, List.of());
    }
}
