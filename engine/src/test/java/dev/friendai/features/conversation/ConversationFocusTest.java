package dev.friendai.features.conversation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.conversation.CompanionPicker.Candidate;
import dev.friendai.features.conversation.ConversationFocus.Check;
import dev.friendai.features.conversation.ConversationFocus.Key;
import dev.friendai.features.conversation.ConversationFocus.Status;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.conversation.Audience;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ConversationFocusTest {
    private static final UUID S = UUID.fromString("00000000-0000-0000-0000-0000000000f0");
    private static final UUID X = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final CompanionId A = CompanionId.legacy(X);
    private static final CompanionId B = CompanionId.create();
    private static final CompanionId F = CompanionId.create();
    private static final Key PUBLIC = new Key(S, Audience.PUBLIC);
    private static final Key PRIVATE = new Key(S, Audience.PRIVATE);

    private static Candidate c(CompanionId id, UUID owner, boolean dim, double distance, boolean online) {
        return new Candidate(id, owner, id.toString(), dim, distance, online);
    }

    private static Candidate own(CompanionId id, double distance) {
        return c(id, S, true, distance, true);
    }

    @Test
    void aFocusExpiresAfterInactivity() {
        ConversationFocus focus = new ConversationFocus(100, 100);
        focus.openIndividual(PUBLIC, A, "overworld", 1_000);
        Check live = focus.check(PUBLIC, List.of(own(A, 2)), 16, true, "overworld", 1_050);
        assertTrue(live.valid());
        assertEquals(A, live.live().getFirst());

        Check expired = focus.check(PUBLIC, List.of(own(A, 2)), 16, true, "overworld", 1_101);
        assertEquals(Status.EXPIRED, expired.status());
        assertFalse(focus.has(PUBLIC));
    }

    @Test
    void aPendingTurnKeepsTheFocusAliveForABoundedWindow() {
        ConversationFocus focus = new ConversationFocus(100, 300);
        focus.openIndividual(PUBLIC, A, "overworld", 1_000);
        // Past the inactivity window but inside the in-flight one: the delayed answer still belongs to A.
        Check inFlight = focus.check(PUBLIC, List.of(own(A, 2)), 16, true, "overworld", 1_250);
        assertTrue(inFlight.valid());
        // The addressed reply arrives late and starts a fresh inactivity window for the follow-up.
        assertTrue(focus.recordReply(A, PUBLIC, 1_280));
        assertTrue(focus.check(PUBLIC, List.of(own(A, 2)), 16, true, "overworld", 1_370)
                .valid());
        // Without a reply the in-flight window itself is bounded.
        focus.openIndividual(PUBLIC, A, "overworld", 2_000);
        assertEquals(
                Status.EXPIRED,
                focus.check(PUBLIC, List.of(own(A, 2)), 16, true, "overworld", 2_301)
                        .status());
    }

    @Test
    void anAcceptedContinuationRefreshesAndASwitchReplaces() {
        ConversationFocus focus = new ConversationFocus(100, 300);
        focus.openIndividual(PUBLIC, A, "overworld", 1_000);
        long now = 1_080;
        assertTrue(focus.refresh(PUBLIC, new ConversationFocus.Individual(A), "overworld", now));
        // Still alive after the original expiry.
        assertEquals(
                Status.VALID,
                focus.check(PUBLIC, List.of(own(A, 2), own(B, 3)), 16, true, "overworld", 1_150)
                        .status());
        focus.openIndividual(PUBLIC, B, "overworld", 1_160);
        Check switched = focus.check(PUBLIC, List.of(own(A, 2), own(B, 3)), 16, true, "overworld", 1_170);
        assertEquals(List.of(B), switched.live());
    }

    @Test
    void channelsAndSpeakersDoNotShareAFocus() {
        ConversationFocus focus = new ConversationFocus(100, 300);
        focus.openIndividual(PRIVATE, A, "overworld", 1_000);
        assertEquals(
                Status.NONE,
                focus.check(PUBLIC, List.of(own(A, 2)), 16, true, "overworld", 1_010)
                        .status());
        Key other = new Key(UUID.randomUUID(), Audience.PRIVATE);
        assertEquals(
                Status.NONE,
                focus.check(other, List.of(own(A, 2)), 16, true, "overworld", 1_010)
                        .status());
    }

    @Test
    void aGoneOrOutOfRangeRecipientAsksInsteadOfFallingThrough() {
        ConversationFocus focus = new ConversationFocus(100, 300);
        focus.openIndividual(PUBLIC, A, "overworld", 1_000);
        Check outOfRange = focus.check(PUBLIC, List.of(own(A, 40), own(B, 2)), 16, true, "overworld", 1_010);
        assertEquals(Status.RECIPIENT_GONE, outOfRange.status());
        assertTrue(focus.has(PUBLIC), "the focus stays so the next line cannot silently reach B");

        Check unloaded = focus.check(PUBLIC, List.of(own(B, 2)), 16, true, "overworld", 1_020);
        assertEquals(Status.RECIPIENT_GONE, unloaded.status());
        assertTrue(focus.has(PUBLIC));
    }

    @Test
    void aDimensionChangeInvalidatesTheFocus() {
        ConversationFocus focus = new ConversationFocus(100, 300);
        focus.openIndividual(PUBLIC, A, "overworld", 1_000);
        Check changed = focus.check(PUBLIC, List.of(own(A, 2)), 16, true, "the_nether", 1_010);
        assertEquals(Status.DIMENSION_CHANGED, changed.status());
        assertFalse(focus.has(PUBLIC));
    }

    @Test
    void aCrewFocusPrunesMembersWhoLeaveAndKeepsOwnOnly() {
        ConversationFocus focus = new ConversationFocus(100, 300);
        focus.openCrew(PUBLIC, List.of(A, B), "overworld", 1_000);
        Check pruned = focus.check(
                PUBLIC,
                List.of(own(A, 2), c(B, S, false, 2, true), c(F, X, true, 2, true)),
                16,
                true,
                "overworld",
                1_010);
        assertTrue(pruned.valid());
        assertEquals(List.of(A), pruned.live());
        Check stored = focus.check(PUBLIC, List.of(own(A, 3), own(B, 30)), 16, true, "overworld", 1_020);
        assertEquals(List.of(A), stored.live(), "the departed member is not re-admitted later");
    }

    @Test
    void aAforeignGuestFocusNeedsGuestsAndAnOnlineOwner() {
        ConversationFocus focus = new ConversationFocus(100, 300);
        focus.openIndividual(PUBLIC, F, "overworld", 1_000);
        assertEquals(
                Status.RECIPIENT_GONE,
                focus.check(PUBLIC, List.of(c(F, X, true, 2, true)), 16, false, "overworld", 1_010)
                        .status());
        assertEquals(
                Status.VALID,
                focus.check(PUBLIC, List.of(c(F, X, true, 2, true)), 16, true, "overworld", 1_010)
                        .status());
        assertEquals(
                Status.RECIPIENT_GONE,
                focus.check(PUBLIC, List.of(c(F, X, true, 2, false)), 16, true, "overworld", 1_010)
                        .status());
    }

    @Test
    void clearSpeakerAndPruneKeepTheMapBounded() {
        ConversationFocus focus = new ConversationFocus(100, 300);
        for (int i = 0; i < ConversationFocus.MAX_FOCUSES + 5; i++) {
            focus.openIndividual(new Key(UUID.randomUUID(), Audience.PUBLIC), A, "overworld", 1_000);
        }
        assertEquals(ConversationFocus.MAX_FOCUSES, focus.size());
        focus.openIndividual(PUBLIC, A, "overworld", 1_000);
        focus.clearSpeaker(S);
        assertFalse(focus.has(PUBLIC));
        focus.openIndividual(PUBLIC, A, "overworld", 1_000);
        focus.prune(2_000);
        assertEquals(0, focus.size());
    }
}
