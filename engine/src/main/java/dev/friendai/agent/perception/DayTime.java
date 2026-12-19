package dev.friendai.agent.perception;

/**
 * Maps a Minecraft day clock (24 000 ticks per day, 20 real minutes) to a readable phase and the time until the
 * next sunset or sunrise. Pure text, no Minecraft types.
 */
public final class DayTime {
    /** One full Minecraft day in ticks. */
    public static final long DAY_TICKS = 24_000L;

    /** Ticks from sunrise (0) to sunset. */
    public static final long SUNSET_TICK = 12_000L;

    /** Ticks in one in-game minute of daylight. */
    public static final long TICKS_PER_MINUTE = 1_200L;

    /** Shown for a dimension without a day cycle. */
    public static final String NO_CYCLE = "no day cycle";

    private static final long NOON_START = 6_000L;
    private static final long AFTERNOON_START = 9_000L;
    private static final long DUSK_START = 12_000L;
    private static final long NIGHT_START = 13_500L;
    private static final long MIDNIGHT_START = 16_500L;
    private static final long NIGHT_RESUME = 19_500L;
    private static final long DAWN_START = 22_500L;

    private DayTime() {}

    /** The day phase for a clock value, normalized modulo one day. */
    public static String phase(long clockTicks) {
        long tick = tickOfDay(clockTicks);
        if (tick < NOON_START) {
            return "morning";
        }
        if (tick < AFTERNOON_START) {
            return "noon";
        }
        if (tick < DUSK_START) {
            return "afternoon";
        }
        if (tick < NIGHT_START) {
            return "dusk";
        }
        if (tick < MIDNIGHT_START) {
            return "night";
        }
        if (tick < NIGHT_RESUME) {
            return "midnight";
        }
        if (tick < DAWN_START) {
            return "night";
        }
        return "dawn";
    }

    /** The phase and minutes until the next sunset or sunrise, e.g. {@code morning, sunset in 10 min}. */
    public static String describe(long clockTicks) {
        long tick = tickOfDay(clockTicks);
        boolean beforeSunset = tick < SUNSET_TICK;
        long remaining = beforeSunset ? SUNSET_TICK - tick : DAY_TICKS - tick;
        long minutes = Math.max(1L, (remaining + TICKS_PER_MINUTE - 1L) / TICKS_PER_MINUTE);
        return phase(tick) + ", " + (beforeSunset ? "sunset" : "sunrise") + " in " + minutes + " min";
    }

    private static long tickOfDay(long clockTicks) {
        return Math.floorMod(clockTicks, DAY_TICKS);
    }
}
