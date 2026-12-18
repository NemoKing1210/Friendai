package dev.friendai.task;

import dev.friendai.features.navigation.minecraft.task.TravelThroughPortalTask;

/** Creates a portal trip for features that must not name another feature's task class directly. */
public final class PortalTrips {
    private PortalTrips() {}

    public static Task toDimension(String dimension, boolean ownerApproved) {
        return new TravelThroughPortalTask(dimension, ownerApproved);
    }
}
