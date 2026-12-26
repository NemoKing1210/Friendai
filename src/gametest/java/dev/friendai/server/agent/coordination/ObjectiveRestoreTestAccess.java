package dev.friendai.server.agent.coordination;

import dev.friendai.server.runtime.ServerRuntime;
import java.util.UUID;

/** Drops the runtime's in-memory objective between a save and its restore in GameTests. */
public final class ObjectiveRestoreTestAccess {
    private ObjectiveRestoreTestAccess() {}

    public static void forgetLoaded(ServerRuntime runtime, UUID owner) {
        runtime.coordination().forgetLoadedObjectiveForRestoreTest(owner);
    }
}
