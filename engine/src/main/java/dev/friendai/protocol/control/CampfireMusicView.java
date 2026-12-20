package dev.friendai.protocol.control;

/** One positional campfire-music state: start or replace a track on a companion, or stop what is playing. */
public record CampfireMusicView(boolean playing, int companionEntityId, String path, String title, int mood) {
    /** Control view operation for campfire music; 133 keeps the existing control operations unchanged. */
    public static final int OPERATION = 133;

    public static final String CAPABILITY = "friendai:control.campfire_music";
    public static final int MAX_PATH_BYTES = 512;
    public static final int MAX_TITLE_BYTES = 160;
    public static final int MAX_FRAME_BYTES = 2_048;

    public CampfireMusicView {
        path = path == null ? "" : path.strip();
        title = title == null ? "" : title.strip();
        mood = Math.max(0, Math.min(999, mood));
        if (companionEntityId <= 0) throw new IllegalArgumentException("a music view needs a companion entity");
    }

    public static CampfireMusicView stop(int companionEntityId) {
        return new CampfireMusicView(false, companionEntityId, "", "", 0);
    }
}
