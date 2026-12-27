package dev.friendai.client.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.construction.base.BasePreview;
import dev.friendai.features.construction.catalogue.GhostPreview;
import dev.friendai.protocol.build.BuildGhostView;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

final class BuildGhostStateTest {
    private static final UUID SESSION = UUID.fromString("00000000-0000-0000-0000-000000000777");

    private static BuildGhostView active(long remainingMillis) {
        return new BuildGhostView(
                BuildGhostView.Outcome.ACTIVE,
                Optional.of(SESSION),
                "generator:house",
                "House",
                10,
                64,
                10,
                0,
                0,
                "minecraft:overworld",
                remainingMillis,
                List.of(),
                Optional.empty());
    }

    private static BuildGhostView refused(GhostPreview.ConfirmResult.Reason reason) {
        return new BuildGhostView(
                BuildGhostView.Outcome.REFUSED,
                Optional.of(SESSION),
                "",
                "",
                0,
                0,
                0,
                0,
                0,
                "",
                0,
                List.of(),
                Optional.of(reason));
    }

    @BeforeEach
    void reset() {
        BuildGhostState.reset();
    }

    @AfterEach
    void restoreClock() {
        BuildGhostState.useClockForTests(null);
        BuildGhostState.reset();
    }

    @Test
    void activeGhostExpiresAfterTheAdvertisedRemainingTwoMinutes() {
        BuildGhostState.useClockForTests(() -> 1_000L);
        BuildGhostState.onView(active(120_000L));
        assertTrue(BuildGhostState.active().isPresent());

        BuildGhostState.useClockForTests(() -> 120_999L);
        assertTrue(BuildGhostState.active().isPresent());

        BuildGhostState.useClockForTests(() -> 121_000L);
        assertTrue(BuildGhostState.active().isEmpty());
    }

    @Test
    void aRangeRefusalKeepsTheGhostWhileExpiryAndCancelClearIt() {
        BuildGhostState.useClockForTests(() -> 1_000L);
        BuildGhostState.onView(active(120_000L));
        BuildGhostState.onView(refused(GhostPreview.ConfirmResult.Reason.OUT_OF_RANGE));

        assertTrue(BuildGhostState.active().isPresent());
        assertEquals(Optional.of(GhostPreview.ConfirmResult.Reason.OUT_OF_RANGE), BuildGhostState.lastRefusal());

        BuildGhostState.onView(refused(GhostPreview.ConfirmResult.Reason.EXPIRED));
        assertTrue(BuildGhostState.active().isEmpty());

        BuildGhostState.onView(active(120_000L));
        BuildGhostState.onView(new BuildGhostView(
                BuildGhostView.Outcome.CANCELLED,
                Optional.empty(),
                "",
                "",
                0,
                0,
                0,
                0,
                0,
                "",
                0,
                List.of(),
                Optional.empty()));
        assertTrue(BuildGhostState.active().isEmpty());
        assertTrue(BuildGhostState.lastRefusal().isEmpty());
        assertFalse(BuildGhostState.notice().isEmpty());
    }

    @Test
    void anActiveBasePreviewKeepsItsVariantAndOutline() {
        BasePreview preview = new BasePreview(
                4,
                "Riverside",
                "minecraft:overworld",
                9,
                1,
                2,
                List.of(new BasePreview.Cell(1, 64, 1, BasePreview.Style.SITE, "HOME")));
        BuildGhostView view = new BuildGhostView(
                BuildGhostView.Outcome.ACTIVE,
                Optional.of(SESSION),
                "base:4",
                "Riverside",
                0,
                64,
                0,
                0,
                0,
                "minecraft:overworld",
                120_000L,
                List.of(),
                Optional.empty(),
                Optional.of(preview));
        BuildGhostState.useClockForTests(() -> 1_000L);
        BuildGhostState.onView(view);
        BuildGhostView active = BuildGhostState.active().orElseThrow();
        assertEquals(Optional.of(preview), active.basePreview());
        assertEquals("base:4", active.entryId());
        assertTrue(BuildGhostState.lastRefusal().isEmpty());
    }

    @Test
    void disconnectResetClearsActiveAndNotice() {
        BuildGhostState.onView(active(120_000L));
        BuildGhostState.onView(refused(GhostPreview.ConfirmResult.Reason.STALE));
        BuildGhostState.reset();

        assertTrue(BuildGhostState.active().isEmpty());
        assertTrue(BuildGhostState.notice().isEmpty());
    }
}
