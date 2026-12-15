package dev.friendai.features.conversation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.friendai.features.conversation.CompanionPicker.Candidate;
import dev.friendai.features.conversation.CompanionPicker.Reason;
import dev.friendai.foundation.companion.CompanionId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CompanionPickerTest {
    private static final UUID S = UUID.fromString("00000000-0000-0000-0000-0000000000f0");
    private static final UUID X = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID Y = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final CompanionId OWN = CompanionId.legacy(S);
    private static final CompanionId FIRST = CompanionId.legacy(X);
    private static final CompanionId SECOND = CompanionId.legacy(Y);
    private static final CompanionId SIBLING = CompanionId.create();

    private static Candidate c(
            CompanionId id, UUID owner, String name, boolean sameDimension, double distance, boolean online) {
        return new Candidate(id, owner, name, sameDimension, distance, online);
    }

    private static Candidate c(UUID owner, boolean sameDimension, double distance, boolean online) {
        CompanionId id = owner.equals(S) ? OWN : owner.equals(X) ? FIRST : SECOND;
        return c(id, owner, id.toString(), sameDimension, distance, online);
    }

    private static Optional<UUID> pick(UUID sender, List<Candidate> companions, double radius, boolean guests) {
        return CompanionPicker.pick(sender, companions, radius, guests);
    }

    @Test
    void ownWithinRadiusBeatsNearerForeign() {
        assertEquals(Optional.of(S), pick(S, List.of(c(S, true, 10, true), c(X, true, 2, true)), 16, true));
    }

    @Test
    void nearestForeignWhenOwnIsFar() {
        assertEquals(
                Optional.of(X),
                pick(S, List.of(c(S, true, 40, true), c(X, true, 5, true), c(Y, true, 9, true)), 16, true));
    }

    @Test
    void ownOutOfRangeIsNotHeard() {
        assertEquals(Optional.empty(), pick(S, List.of(c(S, true, 40, true), c(X, true, 30, true)), 16, true));
    }

    @Test
    void ownInAnotherDimensionIsNotHeard() {
        assertEquals(Optional.empty(), pick(S, List.of(c(S, false, 3, true)), 16, true));
    }

    @Test
    void foreignWithOfflineOwnerIsSkipped() {
        assertEquals(Optional.empty(), pick(S, List.of(c(X, true, 3, false)), 16, true));
    }

    @Test
    void otherDimensionIsNotWithinRadius() {
        assertEquals(Optional.empty(), pick(S, List.of(c(X, false, 3, true)), 16, true));
    }

    @Test
    void guestsDisabledStillNeedsOwnWithinHearing() {
        assertEquals(Optional.of(S), pick(S, List.of(c(S, true, 10, true), c(X, true, 2, true)), 16, false));
        assertEquals(Optional.empty(), pick(S, List.of(c(S, true, 40, true), c(X, true, 2, true)), 16, false));
        assertEquals(Optional.empty(), pick(S, List.of(c(X, true, 2, true)), 16, false));
    }

    @Test
    void radiusIsInclusive() {
        assertEquals(Optional.of(X), pick(S, List.of(c(X, true, 16, true)), 16, true));
    }

    @Test
    void equalDistanceTieBreaksByOwnerUuid() {
        assertEquals(Optional.of(X), pick(S, List.of(c(Y, true, 4, true), c(X, true, 4, true)), 16, true));
    }

    @Test
    void twoOfTheSameOwnerPickTheNearest() {
        // Two bodies of one owner must never be conflated: the identity chosen is the nearer one, not the owner.
        CompanionPicker.Pick pick = CompanionPicker.pick(
                S, List.of(c(FIRST, S, "Ada", true, 9, true), c(SIBLING, S, "Beck", true, 2, true)), 16, true, null);
        assertEquals(Optional.of(SIBLING), pick.id(), "the nearer sibling hears the line");
    }

    @Test
    void lookingAtACompanionAddressesItEvenWhenAnotherIsNearer() {
        CompanionPicker.Pick pick = CompanionPicker.pick(
                S,
                List.of(c(FIRST, S, "Ada", true, 2, true), c(SIBLING, S, "Beck", true, 12, true)),
                16,
                true,
                null,
                FIRST);
        assertEquals(Optional.of(FIRST), pick.id(), "the watched companion answers");
        assertEquals(Reason.PICKED, pick.reason());
    }

    @Test
    void aWatchedCompanionThatCannotHearIsIgnored() {
        assertEquals(
                Optional.of(SIBLING),
                CompanionPicker.pick(
                                S,
                                List.of(c(SIBLING, S, "Beck", true, 2, true), c(FIRST, S, "Ada", false, 4, true)),
                                16,
                                true,
                                null,
                                FIRST)
                        .id(),
                "another dimension falls back to the ordinary pick");
        assertEquals(
                Optional.of(SIBLING),
                CompanionPicker.pick(
                                S,
                                List.of(c(SIBLING, S, "Beck", true, 2, true), c(FIRST, S, "Ada", true, 40, true)),
                                16,
                                true,
                                null,
                                FIRST)
                        .id(),
                "out of hearing falls back to the ordinary pick");
    }

    @Test
    void aWatchedForeignCompanionNeedsGuestsAndAnOnlineOwner() {
        assertEquals(
                Optional.of(SIBLING),
                CompanionPicker.pick(
                                S,
                                List.of(c(SIBLING, S, "Beck", true, 2, true), c(FIRST, X, "Ada", true, 4, true)),
                                16,
                                false,
                                null,
                                FIRST)
                        .id(),
                "guests disabled keeps the sender's own companion");
        assertEquals(
                Optional.of(SIBLING),
                CompanionPicker.pick(
                                S,
                                List.of(c(SIBLING, S, "Beck", true, 2, true), c(FIRST, X, "Ada", true, 4, false)),
                                16,
                                true,
                                null,
                                FIRST)
                        .id(),
                "an offline foreign owner's companion is not addressed");
    }

    @Test
    void anExplicitNameStillBeatsTheWatchedCompanion() {
        CompanionPicker.Pick pick = CompanionPicker.pick(
                S,
                List.of(c(FIRST, S, "Ada", true, 12, true), c(SIBLING, S, "Beck", true, 2, true)),
                16,
                true,
                "beck",
                FIRST);
        assertEquals(Optional.of(SIBLING), pick.id());
    }

    @Test
    void anExplicitNameBeatsProximity() {
        CompanionPicker.Pick pick = CompanionPicker.pick(
                S, List.of(c(SIBLING, S, "Ada", true, 2, true), c(FIRST, S, "Beck", true, 9, true)), 16, true, "beck");
        assertEquals(Optional.of(FIRST), pick.id(), "the named companion answers, not the closer one");
        assertEquals(Reason.PICKED, pick.reason());
    }

    @Test
    void anAmbiguousNameIsNeverGuessed() {
        CompanionPicker.Pick pick = CompanionPicker.pick(
                S, List.of(c(SIBLING, S, "Ada", true, 2, true), c(FIRST, S, "Ada", true, 9, true)), 16, true, "Ada");
        assertEquals(Optional.empty(), pick.id());
        assertEquals(Reason.AMBIGUOUS, pick.reason());
    }

    @Test
    void anUnknownNameIsNotAPick() {
        CompanionPicker.Pick pick =
                CompanionPicker.pick(S, List.of(c(SIBLING, S, "Ada", true, 2, true)), 16, true, "Zoe");
        assertEquals(Optional.empty(), pick.id());
        assertEquals(Reason.NO_MATCH, pick.reason());
    }

    @Test
    void aNamedCompanionThatCannotHearIsUnavailable() {
        CompanionPicker.Pick far =
                CompanionPicker.pick(S, List.of(c(SIBLING, S, "Ada", true, 40, true)), 16, true, "Ada");
        assertEquals(Reason.UNAVAILABLE, far.reason());
        CompanionPicker.Pick elsewhere =
                CompanionPicker.pick(S, List.of(c(SIBLING, S, "Ada", false, 2, true)), 16, true, "Ada");
        assertEquals(Reason.UNAVAILABLE, elsewhere.reason());
    }

    @Test
    void aGuestsNameNeverReachesSomeoneElsesCompanionWhenGuestsAreOff() {
        CompanionPicker.Pick pick =
                CompanionPicker.pick(S, List.of(c(FIRST, X, "Ada", true, 2, true)), 16, false, "Ada");
        assertEquals(Reason.UNAVAILABLE, pick.reason());
    }

    @Test
    void aNamesakeThatCannotHearLeavesTheReachableOneAddressable() {
        CompanionPicker.Pick pick = CompanionPicker.pick(
                S, List.of(c(SIBLING, S, "Ada", true, 2, true), c(FIRST, X, "Ada", true, 40, true)), 16, true, "Ada");
        assertEquals(
                Optional.of(SIBLING), pick.id(), "only one namesake is a candidate, so no disambiguation is asked");
        assertEquals(Reason.PICKED, pick.reason());
    }
}
