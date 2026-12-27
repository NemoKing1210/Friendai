package dev.friendai.infrastructure.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.autonomy.FreeTimeSettings;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class ServerConfigFreeTimeTest {
    @Test
    void defaultsMatchSpec() {
        assertEquals(FreeTimeSettings.DEFAULTS, new ServerConfig().freeTime.toSettings());
    }

    @Test
    void clampsOutOfRange() {
        ServerConfig config = new ServerConfig();
        config.freeTime.idleMinutes = 0;
        config.freeTime.resumeAfterSec = 1;
        config.freeTime.shiftMinutes = 500;
        config.freeTime.maxShiftsPerHour = 0;
        config.freeTime.offlineShiftsPerHour = -1;
        config.freeTime.failCooldownMin = 9_999;
        List<String> keep = new ArrayList<>();
        keep.add("not an id!");
        for (int i = 0; i < 40; i++) {
            keep.add("minecraft:item_" + i);
        }
        config.freeTime.keepItems = keep;
        List<String> problems = config.validate();
        assertEquals(1, config.freeTime.idleMinutes);
        assertEquals(10, config.freeTime.resumeAfterSec);
        assertEquals(120, config.freeTime.shiftMinutes);
        assertEquals(1, config.freeTime.maxShiftsPerHour);
        assertEquals(0, config.freeTime.offlineShiftsPerHour);
        assertEquals(240, config.freeTime.failCooldownMin);
        assertEquals(32, config.freeTime.keepItems.size());
        assertEquals("minecraft:item_0", config.freeTime.keepItems.get(0));
        assertTrue(problems.stream().anyMatch(p -> p.contains("freeTime.keepItems")));
        assertTrue(problems.stream().anyMatch(p -> p.contains("freeTime.idleMinutes")));
    }

    @Test
    void missingKeepItemsGetDefaults() {
        ServerConfig config = new ServerConfig();
        config.freeTime.keepItems = null;
        config.validate();
        assertEquals(FreeTimeSettings.DEFAULT_KEEP, config.freeTime.keepItems);
    }
}
