package dev.friendai.agent.perception;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.companion.CompanionId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TeammateViewTest {

    private static CompanionId id(int n) {
        return CompanionId.legacy(new UUID(0L, n));
    }

    /** A raw identity, so the expected order does not depend on how {@link CompanionId#legacy} hashes its owner. */
    private static CompanionId raw(int n) {
        return new CompanionId(new UUID(0L, n));
    }

    @Test
    void theNearestEightTeammatesReachThePrompt() {
        List<TeammateView> many = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            many.add(new TeammateView(id(i), "mate" + i, 20 - i, "idle", 100));
        }
        List<TeammateView> visible = TeammateView.visible(many);
        assertEquals(TeammateView.MAX_VISIBLE, visible.size(), "the visible list is bounded");
        assertEquals("mate19", visible.getFirst().name(), "the nearest teammate comes first");
        assertTrue(
                visible.stream().allMatch(teammate -> teammate.distance() <= 13),
                "the far half of the list is dropped: " + visible);
    }

    @Test
    void equalDistancesKeepAStableOrder() {
        List<TeammateView> first = List.of(
                new TeammateView(raw(2), "second", 5, "idle", 1), new TeammateView(raw(1), "first", 5, "idle", 1));
        List<TeammateView> once = TeammateView.visible(first);
        List<TeammateView> twice = TeammateView.visible(new ArrayList<>(first.reversed()));
        assertEquals(once, twice, "the same teammates render in the same order whatever order they arrived in");
        assertEquals("first", once.getFirst().name(), "identity breaks an equal distance");
    }

    @Test
    void aTeammateLineCarriesOnlyWhatWasObserved() {
        TeammateView teammate = new TeammateView(id(3), "Ember", 12.25, "working", 40);
        assertEquals("Ember (12.3 blocks, working)", teammate.toPromptText());
    }

    @Test
    void aLeaderIsMarkedInTheTeammateLine() {
        TeammateView leader = new TeammateView(id(3), "Ember", 12.25, "working", 40, true);
        assertEquals("Ember (12.3 blocks, working, leader)", leader.toPromptText());
        TeammateView member = new TeammateView(id(3), "Ember", 12.25, "working", 40);
        assertEquals("Ember (12.3 blocks, working)", member.toPromptText(), "an older entry is not a leader");
    }

    @Test
    void publicTeamJobAndBlockerAppearWithoutPrivateProseAndStaleViewsAreDropped() {
        TeammateView busy =
                new TeammateView(id(3), "Ember", 12.25, "working", 40, false, "mine blocks", "waiting for planks");
        assertEquals(
                "Ember (12.3 blocks, working, doing mine blocks, blocked by waiting for planks)", busy.toPromptText());
        TeammateView old = new TeammateView(id(4), "Old", 2, "idle", 40 - TeammateView.MAX_AGE_TICKS - 1);
        List<TeammateView> fresh = TeammateView.fresh(List.of(busy, old), 40);
        assertEquals(List.of(busy), fresh, "a stale teammate observation is dropped");
        assertTrue(
                TeammateView.fresh(List.of(busy), 500).isEmpty(),
                "an observation older than the freshness window is dropped");
    }

    @Test
    void anUnaddressableOrImpossibleTeammateIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> new TeammateView(id(4), " ", 1, "idle", 1));
        assertThrows(IllegalArgumentException.class, () -> new TeammateView(id(4), "Ok", -1, "idle", 1));
        assertThrows(IllegalArgumentException.class, () -> new TeammateView(id(4), "Ok", Double.NaN, "idle", 1));
    }

    @Test
    void aSnapshotWithoutTeammatesRendersNoTeammateLine() {
        PerceptionSnapshot snapshot = new PerceptionSnapshot(
                "0 64 0",
                "overworld",
                20,
                20,
                20,
                "day",
                "plains",
                "clear",
                4.0,
                java.util.Map.of(),
                java.util.Map.of(),
                java.util.Map.of(),
                "none",
                "none",
                null,
                null,
                List.of(),
                List.of(),
                List.of(),
                0,
                false);
        assertTrue(
                snapshot.toPromptText().lines().noneMatch(line -> line.startsWith("Teammates:")),
                "a companion alone in the world says nothing about teammates");
    }
}
