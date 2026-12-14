package dev.friendai.foundation.companion;

import java.util.Objects;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * The creation policy of the roster: whether a new companion may be admitted right now, under what name, and in
 * which lifecycle state.
 *
 * <p>{@link CompanionRoster} owns the ledger and can decide a single reservation; this type owns the decision an
 * explicit Create makes before any body is built: pick the quota, choose or validate the name, reserve the slot, and
 * describe the answer as a typed outcome. It is pure so the tests named by the plan — quota counted across unloaded
 * and dead slots, a lowered cap, and the name pool falling back to a deterministic suffix — run without a world, and
 * the Minecraft adapter's {@code create} is thin enough to read in one pass.
 *
 * <p>The policy never rolls back by itself: a reservation it returns is the caller's to publish or to roll back, so
 * the adapter's failure paths stay obvious.
 */
public final class CompanionCreationPolicy {

    /** The kind of answer a creation attempt received, exhaustive for every adapter. */
    public enum Outcome {
        ADMITTED,
        LIMIT,
        NAME_TAKEN,
        INVALID_NAME,
        READ_ONLY
    }

    /**
     * One decision.
     *
     * @param outcome the answer, never {@code null}
     * @param id the identity a successful decision reserved; a new one even on refusal, for the caller's logs
     * @param name the name reserved or asked for; the display form as given when it was valid
     * @param entry the reserved entry, present only for {@link Outcome#ADMITTED}
     */
    public record Decision(Outcome outcome, CompanionId id, String name, Optional<CompanionRoster.Entry> entry) {
        public boolean admitted() {
            return outcome == Outcome.ADMITTED;
        }
    }

    private CompanionCreationPolicy() {}

    /**
     * Decides one creation.
     *
     * @param roster the authoritative ledger
     * @param owner the owner the companion would belong to
     * @param requestedName the name the owner asked for, or {@code null}/blank to draw one
     * @param cap the owner's quota; 0 is unlimited
     * @param random the randomness for a drawn name, so a test can pin the pick
     * @param readOnly whether the roster store refuses writes; a refusal here keeps the roster untouched
     */
    public static Decision decide(
            CompanionRoster roster, UUID owner, String requestedName, int cap, Random random, boolean readOnly) {
        Objects.requireNonNull(roster, "roster");
        Objects.requireNonNull(owner, "owner");
        CompanionId id = CompanionId.create();
        if (readOnly) {
            return new Decision(Outcome.READ_ONLY, id, requestedName == null ? "" : requestedName, Optional.empty());
        }
        String name;
        if (requestedName == null || requestedName.isBlank()) {
            // An absent or empty request draws a name: the menu's create button sends the empty string to mean
            // "choose one", and the wire record normalises a null name to it. Only a name the owner actually typed
            // — whitespace with nothing in it — is malformed, because nothing in it can be an address.
            if (requestedName != null && !requestedName.isEmpty()) {
                return new Decision(Outcome.INVALID_NAME, id, "", Optional.empty());
            }
            name = pickFreeName(roster, owner, random);
        } else {
            // Creation draws the same address rules as a rename: an over-long, formatting-code or control-character
            // name would make the name tag and every roster page unusable, so it is refused before a slot is taken.
            Optional<String> parsed = CompanionName.parse(requestedName);
            if (parsed.isEmpty()) {
                return new Decision(Outcome.INVALID_NAME, id, requestedName.strip(), Optional.empty());
            }
            name = parsed.get();
        }
        CompanionRoster.Admission admission = roster.reserve(owner, id, name, id, cap);
        if (!admission.admitted()) {
            return new Decision(refusal(admission), id, name, Optional.empty());
        }
        return new Decision(Outcome.ADMITTED, id, name, roster.entry(id));
    }

    /** The free address a new companion gets: a random curated name, then a suffix once the pool is used up. */
    public static String pickFreeName(CompanionRoster roster, UUID owner, Random random) {
        Predicate<String> taken = name -> roster.holdsName(owner, name);
        return dev.friendai.foundation.companion.CompanionNamePool.next(taken, random);
    }

    /** The typed reason a reservation was refused, keeping the policy's vocabulary in one place. */
    public static Outcome refusal(CompanionRoster.Admission admission) {
        return switch (admission.refusal()) {
            case LIMIT -> Outcome.LIMIT;
            case NAME_TAKEN, INVALID_NAME -> Outcome.NAME_TAKEN;
            case READ_ONLY -> Outcome.READ_ONLY;
            case ID_EXISTS, NONE -> Outcome.LIMIT;
        };
    }

    /**
     * Whether a lowered quota still admits a create: a cap change never retires or rejects an existing slot, so a
     * roster above its cap keeps every member and only refuses new ones until room exists.
     */
    public static boolean belowCap(CompanionRoster roster, UUID owner, int cap) {
        return cap <= 0 || roster.countedSlots(owner) < cap;
    }

    /** The normalized addresses an owner already reserved, for diagnostics and tests. */
    public static Set<String> reservedAddresses(CompanionRoster roster, UUID owner) {
        return CompanionRoster.indexByName(owner, roster.all()).keySet();
    }
}
