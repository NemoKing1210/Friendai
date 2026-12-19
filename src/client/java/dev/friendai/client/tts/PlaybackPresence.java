package dev.friendai.client.tts;

/**
 * How the client tick treats a playing reply whose companion body is looked up. Only a spatial reply comes from the
 * companion's position, so only it stops when the body dies, unloads or leaves the client's tracking range; a centred
 * reply keeps playing at full volume regardless.
 */
final class PlaybackPresence {
    enum Action {
        /** The spatial source is gone: stop the reply. */
        STOP,
        /** A centred reply does not depend on the companion body. */
        KEEP_CENTRED,
        /** A spatial reply continues and its mix should be recomputed from the live body. */
        TRACK_SPATIAL
    }

    private PlaybackPresence() {}

    static Action tickAction(boolean spatial, boolean companionPresent) {
        if (!spatial) {
            return Action.KEEP_CENTRED;
        }
        return companionPresent ? Action.TRACK_SPATIAL : Action.STOP;
    }
}
