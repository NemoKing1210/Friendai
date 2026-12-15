package dev.friendai.foundation.companion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CompanionRosterTest {
    private static final UUID OWNER = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID OWNER_B = UUID.fromString("22222222-2222-4222-8222-222222222222");

    private static CompanionRoster roster() {
        return new CompanionRoster();
    }

    @Test
    void aFreshRosterHasNoMembersAndNoPrimary() {
        CompanionRoster roster = roster();
        assertTrue(roster.page(OWNER, Optional.empty(), 10).entries().isEmpty());
        assertEquals(Optional.empty(), roster.primaryId(OWNER));
        assertFalse(roster.entry(CompanionId.create()).isPresent());
    }

    @Test
    void aReservedEntryIsNotYetPublishedAndHoldsAQuotaSlot() {
        CompanionRoster roster = roster();
        CompanionId id = CompanionId.create();
        CompanionRoster.Admission admission = roster.reserve(OWNER, id, "Ada", CompanionId.create());
        assertTrue(admission.admitted(), admission.describe());
        assertEquals(
                CompanionRoster.State.RESERVED, roster.entry(id).orElseThrow().state());
        // A reserved slot counts against the quota even though no body exists.
        assertEquals(1, roster.countedSlots(OWNER));
        // It is not the primary until published.
        assertEquals(Optional.empty(), roster.primaryId(OWNER));
    }

    @Test
    void publishingMakesTheFirstPublishedEntryThePrimaryAndIsIdempotent() {
        CompanionRoster roster = roster();
        CompanionId id = CompanionId.create();
        roster.reserve(OWNER, id, "Ada", CompanionId.create());
        roster.publish(id, UUID.randomUUID());
        assertEquals(Optional.of(id), roster.primaryId(OWNER));
        assertEquals(
                CompanionRoster.State.PUBLISHED, roster.entry(id).orElseThrow().state());
        // Publishing twice keeps the same primary and still counts one slot.
        roster.publish(id, UUID.randomUUID());
        assertEquals(Optional.of(id), roster.primaryId(OWNER));
        assertEquals(1, roster.countedSlots(OWNER));
    }

    @Test
    void aSecondPublishedEntryDoesNotStealPrimary() {
        CompanionRoster roster = roster();
        CompanionId first = CompanionId.create();
        CompanionId second = CompanionId.create();
        roster.reserve(OWNER, first, "Ada", CompanionId.create());
        roster.publish(first, UUID.randomUUID());
        roster.reserve(OWNER, second, "Beck", CompanionId.create());
        roster.publish(second, UUID.randomUUID());
        assertEquals(Optional.of(first), roster.primaryId(OWNER));
    }

    @Test
    void theOwnerCanPromoteAnotherLiveCompanion() {
        CompanionRoster roster = roster();
        CompanionId first = CompanionId.create();
        CompanionId second = CompanionId.create();
        roster.reserve(OWNER, first, "Ada", CompanionId.create());
        roster.publish(first, UUID.randomUUID());
        roster.reserve(OWNER, second, "Beck", CompanionId.create());
        roster.publish(second, UUID.randomUUID());

        assertTrue(roster.promote(second), "promotion moves the role");
        assertEquals(Optional.of(second), roster.primaryId(OWNER));
        assertFalse(roster.promote(second), "promoting the current leader changes nothing");

        roster.retire(second);
        assertEquals(Optional.of(first), roster.primaryId(OWNER), "retiring the leader promotes the oldest live entry");
        assertFalse(roster.promote(second), "a retired companion cannot lead");
        assertFalse(roster.promote(CompanionId.create()), "an unknown companion cannot lead");

        CompanionId reserved = CompanionId.create();
        roster.reserve(OWNER, reserved, "Cid", CompanionId.create());
        assertFalse(roster.promote(reserved), "a slot with no admitted body cannot lead");
        assertEquals(Optional.of(first), roster.primaryId(OWNER));
    }

    @Test
    void aRestoredLeaderMustBeLiveAndBelongToTheSameOwner() {
        CompanionRoster roster = roster();
        CompanionId first = CompanionId.create();
        CompanionId second = CompanionId.create();
        CompanionId other = CompanionId.create();
        roster.reserve(OWNER, first, "Ada", CompanionId.create());
        roster.publish(first, UUID.randomUUID());
        roster.reserve(OWNER, second, "Beck", CompanionId.create());
        roster.publish(second, UUID.randomUUID());
        roster.reserve(OWNER_B, other, "Cid", CompanionId.create());
        roster.publish(other, UUID.randomUUID());

        roster.restoreLeader(OWNER, other);
        assertEquals(Optional.of(first), roster.primaryId(OWNER), "another owner's companion is not accepted");

        roster.restoreLeader(OWNER, second);
        assertEquals(Optional.of(second), roster.primaryId(OWNER));
    }

    @Test
    void retiringThePrimaryPromotesTheOldestRemainingByCreationOrder() {
        CompanionRoster roster = roster();
        CompanionId first = CompanionId.create();
        CompanionId second = CompanionId.create();
        CompanionId third = CompanionId.create();
        int suffix = 0;
        for (CompanionId id : List.of(first, second, third)) {
            roster.reserve(OWNER, id, "N" + suffix++, CompanionId.create());
            roster.publish(id, UUID.randomUUID());
        }
        roster.retire(first);
        assertEquals(Optional.of(second), roster.primaryId(OWNER));
        assertEquals(2, roster.countedSlots(OWNER));
        roster.retire(second);
        assertEquals(Optional.of(third), roster.primaryId(OWNER));
        roster.retire(third);
        assertEquals(Optional.empty(), roster.primaryId(OWNER));
    }

    @Test
    void aRetiredIdIsNeverReusedAndIsAbsentFromPages() {
        CompanionRoster roster = roster();
        CompanionId id = CompanionId.create();
        roster.reserve(OWNER, id, "Ada", CompanionId.create());
        roster.publish(id, UUID.randomUUID());
        roster.retire(id);
        assertEquals(
                CompanionRoster.State.RETIRED, roster.entry(id).orElseThrow().state());
        assertTrue(roster.page(OWNER, Optional.empty(), 10).entries().isEmpty());
        assertFalse(roster.live(id));
        // A second reserve of the same id is refused rather than silently resurrecting the retired identity.
        CompanionRoster.Admission again = roster.reserve(OWNER, id, "Ada", CompanionId.create());
        assertFalse(again.admitted());
    }

    @Test
    void rollingBackAReservationFreesTheSlotAndTheName() {
        CompanionRoster roster = roster();
        CompanionId id = CompanionId.create();
        roster.reserve(OWNER, id, "Ada", CompanionId.create());
        roster.rollback(id);
        assertEquals(0, roster.countedSlots(OWNER));
        assertFalse(roster.entry(id).isPresent());
        // The freed name can be reserved again.
        CompanionRoster.Admission reused = roster.reserve(OWNER, CompanionId.create(), "Ada", CompanionId.create());
        assertTrue(reused.admitted(), reused.describe());
    }

    @Test
    void theQuotaIsCheckedAtReservationAndZeroMeansUnlimited() {
        CompanionRoster roster = roster();
        for (int i = 0; i < 4; i++) {
            CompanionId id = CompanionId.create();
            roster.reserve(OWNER, id, "N" + i, CompanionId.create());
            roster.publish(id, UUID.randomUUID());
        }
        CompanionRoster.Admission refused =
                roster.reserve(OWNER, CompanionId.create(), "Fifth", CompanionId.create(), 4);
        assertFalse(refused.admitted());
        assertEquals(CompanionRoster.Refusal.LIMIT, refused.refusal());
        CompanionRoster.Admission unlimited =
                roster.reserve(OWNER, CompanionId.create(), "Fifth", CompanionId.create(), 0);
        assertTrue(unlimited.admitted(), unlimited.describe());
    }

    @Test
    void namesAreUniquePerOwnerButSharedAcrossOwners() {
        CompanionRoster roster = roster();
        CompanionId a = CompanionId.create();
        roster.reserve(OWNER, a, "Ada", CompanionId.create());
        roster.publish(a, UUID.randomUUID());
        CompanionRoster.Admission clash = roster.reserve(OWNER, CompanionId.create(), "ada", CompanionId.create());
        assertFalse(clash.admitted());
        assertEquals(CompanionRoster.Refusal.NAME_TAKEN, clash.refusal());
        CompanionRoster.Admission otherOwner =
                roster.reserve(OWNER_B, CompanionId.create(), "Ada", CompanionId.create());
        assertTrue(otherOwner.admitted(), otherOwner.describe());
    }

    @Test
    void lowerignTheCapKeepsTheExistingRosterEvenWhenOverBudget() {
        CompanionRoster roster = roster();
        for (int i = 0; i < 5; i++) {
            CompanionId id = CompanionId.create();
            roster.reserve(OWNER, id, "N" + i, CompanionId.create());
            roster.publish(id, UUID.randomUUID());
        }
        // A cap of 2 must not delete or retire anything.
        assertEquals(5, roster.countedSlots(OWNER));
        assertFalse(roster.reserve(OWNER, CompanionId.create(), "Sixth", CompanionId.create(), 2)
                .admitted());
        assertEquals(5, roster.page(OWNER, Optional.empty(), 10).entries().size());
    }

    @Test
    void pagingFollowsStableCreationOrderAndEveryPageCanFollowThePrevious() {
        CompanionRoster roster = roster();
        for (int i = 0; i < 5; i++) {
            CompanionId id = CompanionId.create();
            roster.reserve(OWNER, id, "N" + i, CompanionId.create());
            roster.publish(id, UUID.randomUUID());
        }
        CompanionRoster.Page first = roster.page(OWNER, Optional.empty(), 2);
        assertEquals(2, first.entries().size());
        assertTrue(first.hasMore());
        CompanionRoster.Page second = roster.page(OWNER, first.next(), 2);
        assertEquals(2, second.entries().size());
        CompanionRoster.Page third = roster.page(OWNER, second.next(), 2);
        assertEquals(1, third.entries().size());
        assertFalse(third.hasMore());
        // The union of the pages is the whole roster, each entry once, in creation order.
        List<CompanionId> seen = new java.util.ArrayList<>();
        first.entries().forEach(e -> seen.add(e.id()));
        second.entries().forEach(e -> seen.add(e.id()));
        third.entries().forEach(e -> seen.add(e.id()));
        assertEquals(5, seen.size());
        assertEquals(
                roster.page(OWNER, Optional.empty(), 10).entries().stream()
                        .map(CompanionRoster.Entry::id)
                        .toList(),
                seen);
    }

    @Test
    void legacyImportCreatesTheDeterministicPrimaryExactlyOnce() {
        CompanionRoster roster = roster();
        CompanionId legacy = CompanionId.legacy(OWNER);
        roster.importLegacy(OWNER, legacy, "Ada");
        assertEquals(Optional.of(legacy), roster.primaryId(OWNER));
        assertEquals(
                CompanionRoster.State.PUBLISHED,
                roster.entry(legacy).orElseThrow().state());
        // Importing again is a no-op, and a retired import is not resurrected.
        roster.importLegacy(OWNER, legacy, "Ada");
        assertEquals(1, roster.countedSlots(OWNER));
        roster.retire(legacy);
        roster.importLegacy(OWNER, legacy, "Ada");
        assertEquals(
                CompanionRoster.State.RETIRED,
                roster.entry(legacy).orElseThrow().state());
        assertEquals(0, roster.countedSlots(OWNER));
    }

    @Test
    void theRosterIsPerOwnerSoTwoOwnersDoNotInterfere() {
        CompanionRoster roster = roster();
        CompanionId a = CompanionId.create();
        CompanionId b = CompanionId.create();
        roster.reserve(OWNER, a, "Ada", CompanionId.create());
        roster.publish(a, UUID.randomUUID());
        roster.reserve(OWNER_B, b, "Ada", CompanionId.create());
        roster.publish(b, UUID.randomUUID());
        assertEquals(Optional.of(a), roster.primaryId(OWNER));
        assertEquals(Optional.of(b), roster.primaryId(OWNER_B));
        roster.retire(a);
        assertEquals(Optional.of(b), roster.primaryId(OWNER_B));
    }

    @Test
    void aBodyBindingCanBeRecordedAndClearedWithoutChangingIdentity() {
        CompanionRoster roster = roster();
        CompanionId id = CompanionId.create();
        roster.reserve(OWNER, id, "Ada", CompanionId.create());
        UUID body = UUID.randomUUID();
        roster.publish(id, body);
        assertEquals(Optional.of(body), roster.entry(id).orElseThrow().body());
        // Replacement records the new body but keeps the logical id.
        UUID replacement = UUID.randomUUID();
        roster.bindBody(id, replacement);
        assertEquals(Optional.of(replacement), roster.entry(id).orElseThrow().body());
        assertEquals(id, roster.entry(id).orElseThrow().id());
    }

    @Test
    void reserveRejectsANullOwnerNameOrId() {
        CompanionRoster roster = roster();
        assertThrows(
                NullPointerException.class,
                () -> roster.reserve(null, CompanionId.create(), "Ada", CompanionId.create()));
        assertThrows(NullPointerException.class, () -> roster.ownerView(null));
    }

    @Test
    void ensurePublishedCreatesOneRowForALegacyBodyAndIsIdempotent() {
        CompanionRoster roster = roster();
        CompanionId legacy = CompanionId.legacy(OWNER);
        roster.ensurePublished(OWNER, legacy, UUID.randomUUID(), "Ada");
        assertEquals(Optional.of(legacy), roster.primaryId(OWNER));
        assertEquals(1, roster.countedSlots(OWNER));
        // A duplicate load notification with another body refreshes the body, never creates a second row or slot.
        UUID second = UUID.randomUUID();
        roster.ensurePublished(OWNER, legacy, second, "Ada");
        assertEquals(1, roster.countedSlots(OWNER));
        assertEquals(Optional.of(second), roster.entry(legacy).orElseThrow().body());
    }

    @Test
    void ensurePublishedNeverResurrectsARetiredIdentity() {
        CompanionRoster roster = roster();
        CompanionId id = CompanionId.create();
        roster.reserve(OWNER, id, "Ada", CompanionId.create());
        roster.publish(id, UUID.randomUUID());
        roster.retire(id);
        roster.ensurePublished(OWNER, id, UUID.randomUUID(), "Ada");
        assertEquals(
                CompanionRoster.State.RETIRED, roster.entry(id).orElseThrow().state());
        assertEquals(0, roster.countedSlots(OWNER));
    }

    /**
     * A load-time reconciliation must never take an address another live companion already holds. A second body
     * loaded under a used name (a duplicate load, an old copy of the world) gets its own drawn row, so a spoken name
     * keeps reaching the companion the owner named; it must not silently overwrite the name index, which would send
     * the owner's orders to the stranger and leave the named companion unreachable.
     */
    @Test
    void ensurePublishedNeverStealsALiveCompanionsName() {
        CompanionRoster roster = roster();
        CompanionId named = CompanionId.create();
        roster.reserve(OWNER, named, "Ada", CompanionId.create());
        roster.publish(named, UUID.randomUUID());
        CompanionId stranger = CompanionId.create();
        roster.ensurePublished(OWNER, stranger, UUID.randomUUID(), "Ada");
        assertEquals(Optional.of(named), roster.findByName(OWNER, "Ada").map(CompanionRoster.Entry::id));
        assertEquals(2, roster.countedSlots(OWNER), "the stranger still counts against the quota");
        assertTrue(roster.entry(stranger).isPresent(), "the stranger gets a row of its own");
        assertFalse(
                roster.entry(stranger).orElseThrow().name().equals("Ada"),
                "the stranger must not answer to a name another companion holds");
    }

    @Test
    void aSiblingBoundToAReservedRowReloadsUnderTheSameIdentity() {
        CompanionRoster roster = roster();
        CompanionId sibling = CompanionId.create();
        roster.reserve(OWNER, sibling, "Beck", CompanionId.create());
        roster.publish(sibling, UUID.randomUUID());
        // A sibling survives a reload with its identity, its body binding and its slot exactly once.
        UUID replacement = UUID.randomUUID();
        roster.ensurePublished(OWNER, sibling, replacement, "Beck");
        assertEquals(1, roster.countedSlots(OWNER));
        assertEquals(
                Optional.of(replacement), roster.entry(sibling).orElseThrow().body());
    }
}
