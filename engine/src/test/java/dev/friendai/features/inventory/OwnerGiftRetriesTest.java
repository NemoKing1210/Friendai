package dev.friendai.features.inventory;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class OwnerGiftRetriesTest {
    private static final String APPLE_64 = "minecraft:apple:64";
    private static final String APPLE_63 = "minecraft:apple:63";

    @Test
    void aFreshDropIsTriedOnlyWhenTheBagHasRoom() {
        OwnerGiftRetries retries = new OwnerGiftRetries();
        assertFalse(
                retries.mayAttempt(UUID.randomUUID(), APPLE_64, 0, false),
                "a full bag makes even the first errand pointless");
        assertTrue(retries.mayAttempt(UUID.randomUUID(), APPLE_64, 0, true));
    }

    @Test
    void aFailedDropWaitsForTheCooldownAndRoomBeforeTryingAgain() {
        OwnerGiftRetries retries = new OwnerGiftRetries();
        UUID drop = UUID.randomUUID();
        retries.failed(drop, APPLE_64, 200);

        assertFalse(retries.mayAttempt(drop, APPLE_64, 201, true), "no retry during the cooldown");
        assertFalse(
                retries.mayAttempt(drop, APPLE_64, 200 + OwnerGiftRetries.DEFAULT_COOLDOWN_TICKS - 1, true),
                "cooldown boundary is exclusive");
        assertFalse(
                retries.mayAttempt(drop, APPLE_64, 200 + OwnerGiftRetries.DEFAULT_COOLDOWN_TICKS, false),
                "no retry while the bag has no room");
        assertTrue(
                retries.mayAttempt(drop, APPLE_64, 200 + OwnerGiftRetries.DEFAULT_COOLDOWN_TICKS, true),
                "one retry after the cooldown once room is back");
    }

    @Test
    void aChangedStackStartsFreshImmediately() {
        OwnerGiftRetries retries = new OwnerGiftRetries();
        UUID drop = UUID.randomUUID();
        retries.failed(drop, APPLE_64, 100);

        assertTrue(retries.mayAttempt(drop, APPLE_63, 101, true), "a changed stack signature resets the wait");
        assertTrue(retries.mayAttempt(drop, APPLE_64, 101, true), "the old record was dropped");
    }

    @Test
    void aChangedStackStillWaitsForRoomInTheBag() {
        OwnerGiftRetries retries = new OwnerGiftRetries();
        UUID drop = UUID.randomUUID();
        retries.failed(drop, APPLE_64, 100);

        assertFalse(
                retries.mayAttempt(drop, APPLE_63, 101, false),
                "a changed stack with no room must not start a doomed errand");
        assertTrue(
                retries.mayAttempt(drop, APPLE_63, 101, true),
                "the stale record was cleared, so room allows the retry");
    }

    @Test
    void anUnchangedDropStopsAfterTheBoundedAttempts() {
        OwnerGiftRetries retries = new OwnerGiftRetries(10, 2);
        UUID drop = UUID.randomUUID();
        retries.failed(drop, APPLE_64, 0);
        assertTrue(retries.mayAttempt(drop, APPLE_64, 10, true));

        retries.failed(drop, APPLE_64, 10);
        assertFalse(retries.mayAttempt(drop, APPLE_64, 1_000, true), "the attempt bound is reached");
        assertTrue(retries.mayAttempt(drop, APPLE_63, 1_000, true), "a changed drop may still be tried");
    }

    @Test
    void forgetAndPruneRemoveEntries() {
        OwnerGiftRetries retries = new OwnerGiftRetries();
        UUID gone = UUID.randomUUID();
        UUID forgotten = UUID.randomUUID();
        retries.failed(gone, APPLE_64, 50);
        retries.failed(forgotten, APPLE_64, 50);

        retries.forget(forgotten);
        assertTrue(retries.mayAttempt(forgotten, APPLE_64, 51, true));

        retries.prune(id -> !id.equals(gone));
        assertTrue(retries.mayAttempt(gone, APPLE_64, 51, true));
    }

    @Test
    void onlyTheBoundedNumberOfDropsIsRemembered() {
        OwnerGiftRetries retries = new OwnerGiftRetries();
        UUID first = UUID.randomUUID();
        retries.failed(first, APPLE_64, 0);
        for (int i = 1; i < OwnerGiftRetries.MAX_TRACKED; i++) {
            retries.failed(UUID.randomUUID(), APPLE_64, 0);
        }
        assertFalse(retries.mayAttempt(first, APPLE_64, 1, true), "the first entry is still tracked");

        retries.failed(UUID.randomUUID(), APPLE_64, 0);
        assertTrue(retries.mayAttempt(first, APPLE_64, 1, true), "the oldest entry was evicted");
    }
}
