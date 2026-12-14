package dev.friendai.foundation.companion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The quota and name decisions an explicit Create makes, pinned without a world.
 *
 * <p>These are the plan's Task 2 cases: the default quota counts unloaded and dead slots, a failed creation frees
 * its reservation, a lowered cap keeps the roster, and the name pool stays addressable when the curated names are
 * used up.
 */
class CompanionCreationPolicyTest {
    private static final UUID OWNER = UUID.randomUUID();
    private static final UUID OTHER_OWNER = UUID.randomUUID();

    /** A roster with the same setup an adapter would use: reserve a slot and publish it. */
    private static CompanionRoster rosterWith(UUID owner, int published) {
        CompanionRoster roster = new CompanionRoster();
        for (int i = 0; i < published; i++) {
            CompanionId id = CompanionId.create();
            assertTrue(
                    roster.reserve(owner, id, "Slot" + i, id, 0).admitted(),
                    "precondition: a slot under the unlimited cap");
            roster.publish(id, UUID.randomUUID());
        }
        return roster;
    }

    @Test
    void defaultQuotaCountsUnloadedAndDeadSlots() {
        // Ten published companion identities: an eleventh create must be refused by the default quota of ten.
        CompanionRoster roster = rosterWith(OWNER, 10);
        CompanionCreationPolicy.Decision refused =
                CompanionCreationPolicy.decide(roster, OWNER, null, 10, new Random(1), false);
        assertEquals(CompanionCreationPolicy.Outcome.LIMIT, refused.outcome());
        assertFalse(refused.admitted());
        // The slot count includes every published entry even when no body is loaded: nothing here is loaded.
        assertEquals(10, roster.countedSlots(OWNER));
        // A reserved-but-unpublished slot counts too, so an in-flight create cannot be exceeded by a second one.
        CompanionRoster withReservation = rosterWith(OWNER, 9);
        CompanionRoster.Admission inFlight =
                withReservation.reserve(OWNER, CompanionId.create(), "Pending", CompanionId.create(), 10);
        assertTrue(inFlight.admitted());
        assertEquals(10, withReservation.countedSlots(OWNER));
        assertEquals(
                CompanionCreationPolicy.Outcome.LIMIT,
                CompanionCreationPolicy.decide(withReservation, OWNER, null, 10, new Random(1), false)
                        .outcome());
    }

    @Test
    void unlimitedCapAdmitsTwelveSlotsAndRefusesANameTheOwnerAlreadyUses() {
        CompanionRoster roster = rosterWith(OWNER, 12);
        // Cap 0 is unlimited: a thirteenth is still admitted.
        CompanionCreationPolicy.Decision admitted =
                CompanionCreationPolicy.decide(roster, OWNER, null, 0, new Random(2), false);
        assertTrue(admitted.admitted(), admitted.outcome().name());
        assertTrue(CompanionCreationPolicy.belowCap(roster, OWNER, 0), "0 always has room");
        // A requested name that is already reserved for this owner is refused and takes no slot.
        int before = roster.countedSlots(OWNER);
        CompanionCreationPolicy.Decision clash =
                CompanionCreationPolicy.decide(roster, OWNER, "slot0", 0, new Random(2), false);
        assertEquals(CompanionCreationPolicy.Outcome.NAME_TAKEN, clash.outcome());
        assertEquals(before, roster.countedSlots(OWNER), "a refused name must not consume a slot");
    }

    @Test
    void aFailedCreateReleasesReservedSlotAndName() {
        CompanionRoster roster = new CompanionRoster();
        CompanionCreationPolicy.Decision decision =
                CompanionCreationPolicy.decide(roster, OWNER, "Milo", 10, new Random(3), false);
        assertTrue(decision.admitted(), decision.outcome().name());
        assertEquals(1, roster.countedSlots(OWNER));
        assertTrue(roster.holdsName(OWNER, "Milo"));
        // The adapter rolls back when the world refuses insertion or finds no safe standing cell.
        roster.rollback(decision.id());
        assertEquals(0, roster.countedSlots(OWNER));
        assertFalse(roster.holdsName(OWNER, "Milo"), "the name is free for a retry");
        assertFalse(roster.entry(decision.id()).isPresent(), "the identity is gone, not retired");
        // The same name can be admitted again, so a retry after a world failure is not permanently blocked.
        CompanionCreationPolicy.Decision retry =
                CompanionCreationPolicy.decide(roster, OWNER, "Milo", 10, new Random(4), false);
        assertTrue(retry.admitted(), retry.outcome().name());
        assertNotEquals(decision.id(), retry.id(), "a retry gets a fresh identity");
    }

    @Test
    void loweringTheCapKeepsTheExistingRoster() {
        CompanionRoster roster = rosterWith(OWNER, 10);
        // Two consecutive creates at count 9: the first is admitted and fills the cap, the second is refused.
        CompanionRoster nine = rosterWith(OWNER, 9);
        CompanionCreationPolicy.Decision first =
                CompanionCreationPolicy.decide(nine, OWNER, null, 10, new Random(5), false);
        assertTrue(first.admitted(), first.outcome().name());
        CompanionCreationPolicy.Decision second =
                CompanionCreationPolicy.decide(nine, OWNER, null, 10, new Random(6), false);
        assertEquals(CompanionCreationPolicy.Outcome.LIMIT, second.outcome());
        assertEquals(10, nine.countedSlots(OWNER), "the first create still holds its slot");

        // Reloading the quota to 2 never retires a member: every one of the ten still counts and still pages.
        assertEquals(10, roster.countedSlots(OWNER));
        assertEquals(
                10, roster.page(OWNER, java.util.Optional.empty(), 32).entries().size());
        assertFalse(CompanionCreationPolicy.belowCap(roster, OWNER, 2));
        assertEquals(
                CompanionCreationPolicy.Outcome.LIMIT,
                CompanionCreationPolicy.decide(roster, OWNER, null, 2, new Random(7), false)
                        .outcome());
        // Retiring down to the cap reopens creation, so the owner is never permanently stuck.
        while (!CompanionCreationPolicy.belowCap(roster, OWNER, 2)) {
            roster.retire(roster.page(OWNER, java.util.Optional.empty(), 1)
                    .entries()
                    .getFirst()
                    .id());
        }
        assertEquals(1, roster.countedSlots(OWNER), "retirement released exactly the slots above the cap");
        assertTrue(CompanionCreationPolicy.decide(roster, OWNER, null, 2, new Random(8), false)
                .admitted());
    }

    @Test
    void namePoolCollisionAndExhaustionRemainAddressable() {
        // Two owners may hold the same name: the address is per owner, not per world.
        CompanionRoster roster = new CompanionRoster();
        CompanionCreationPolicy.Decision mine =
                CompanionCreationPolicy.decide(roster, OWNER, "Ada", 0, new Random(9), false);
        CompanionCreationPolicy.Decision theirs =
                CompanionCreationPolicy.decide(roster, OTHER_OWNER, "Ada", 0, new Random(9), false);
        assertTrue(mine.admitted() && theirs.admitted(), "the same name under two owners is fine");

        // One owner's pool: every draw is distinct, and once the curated names are gone the suffix is deterministic.
        CompanionRoster oneOwner = new CompanionRoster();
        Set<String> chosen = new HashSet<>();
        for (String curated : CompanionNamePool.curated()) {
            chosen.add(CompanionNamePool.normalize(curated));
        }
        String first =
                CompanionNamePool.next(name -> chosen.contains(CompanionNamePool.normalize(name)), new Random(11));
        assertEquals(CompanionNamePool.curated().getFirst() + " 2", first);
        String second = CompanionNamePool.next(
                name -> chosen.contains(CompanionNamePool.normalize(name))
                        || name.equals(CompanionNamePool.normalize(first)),
                new Random(11));
        assertEquals(CompanionNamePool.curated().getFirst() + " 3", second);
        assertTrue(
                oneOwner.reserve(OTHER_OWNER, CompanionId.create(), first, CompanionId.create(), 0)
                        .admitted(),
                "the suffix stays a valid roster name");
    }

    @Test
    void anUnreadableRosterStoreRefusesWithoutReservingAnything() {
        CompanionRoster roster = new CompanionRoster();
        CompanionCreationPolicy.Decision refused =
                CompanionCreationPolicy.decide(roster, OWNER, "Ada", 10, new Random(1), true);
        assertEquals(CompanionCreationPolicy.Outcome.READ_ONLY, refused.outcome());
        assertEquals(0, roster.countedSlots(OWNER), "a read-only refusal must not reserve a slot");
        assertFalse(roster.entry(refused.id()).isPresent());
    }

    @Test
    void anEmptyRequestDrawsANameAndWhitespaceOnlyStaysMalformed() {
        // The menu's plus button sends Create("") to mean "choose a name for me"; the wire record normalises a null
        // name to the same empty string, so a create that refused it would refuse every menu create.
        CompanionRoster roster = new CompanionRoster();
        CompanionCreationPolicy.Decision drawn =
                CompanionCreationPolicy.decide(roster, OWNER, "", 10, new Random(1), false);
        assertTrue(drawn.admitted(), "an empty request draws a name instead of being refused");
        assertFalse(drawn.name().isBlank(), "a drawn name is a real address");
        assertTrue(roster.holdsName(OWNER, drawn.name()), "the drawn name is reserved on the roster");
        // A name made only of whitespace is still a malformed request: the owner typed something, and nothing in
        // it can be an address.
        CompanionCreationPolicy.Decision malformed =
                CompanionCreationPolicy.decide(roster, OWNER, "   ", 10, new Random(1), false);
        assertEquals(CompanionCreationPolicy.Outcome.INVALID_NAME, malformed.outcome());
        assertEquals(1, roster.countedSlots(OWNER), "the malformed request took no slot");
    }

    @Test
    void aCreateRefusesANameThatRenameWouldRefuse() {
        CompanionRoster roster = new CompanionRoster();
        for (String bad : Set.of("§cBob", "   ", "a".repeat(CompanionName.MAX_LENGTH + 1))) {
            CompanionCreationPolicy.Decision refused =
                    CompanionCreationPolicy.decide(roster, OWNER, bad, 10, new Random(1), false);
            assertEquals(
                    CompanionCreationPolicy.Outcome.INVALID_NAME,
                    refused.outcome(),
                    "a name the tag and the roster page cannot carry is refused: " + bad);
            assertEquals(0, roster.countedSlots(OWNER), "a refused create takes no slot");
        }
        // The same text through the parser is admitted and normalised, so the pool never receives a raw string.
        CompanionCreationPolicy.Decision ok =
                CompanionCreationPolicy.decide(roster, OWNER, "  Ada   Lovelace ", 10, new Random(1), false);
        assertTrue(ok.admitted(), "a plain name is still admitted");
        assertEquals("Ada Lovelace", ok.name(), "runs of whitespace are collapsed like rename does");
    }
}
