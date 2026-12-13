package dev.friendai.entity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.companion.CompanionRoster;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import org.junit.jupiter.api.Test;

/**
 * Pins the roster store's persistence contract without a world: a round trip keeps identity, name, state and the
 * primary; a newer format header is preserved rather than downgraded; an unreadable row leaves the store read-only.
 */
class CompanionRosterDataTest {
    private static final UUID OWNER = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa");

    private static Tag encode(CompanionRosterData data) {
        return CompanionRosterData.TYPE
                .codec()
                .encodeStart(NbtOps.INSTANCE, data)
                .result()
                .orElseThrow();
    }

    private static CompanionRosterData decode(Tag tag) {
        return CompanionRosterData.TYPE
                .codec()
                .parse(NbtOps.INSTANCE, tag)
                .result()
                .orElseThrow();
    }

    @Test
    void aRosterRoundTripsIdentityNameStateOrderAndBody() {
        CompanionRosterData data = new CompanionRosterData();
        CompanionId first = CompanionId.create();
        CompanionId second = CompanionId.create();
        data.reserve(OWNER, first, "Ada", CompanionId.create(), 0);
        UUID firstBody = UUID.randomUUID();
        data.publish(first, firstBody);
        data.reserve(OWNER, second, "Beck", CompanionId.create(), 0);
        data.publish(second, UUID.randomUUID());

        CompanionRosterData decoded = decode(encode(data));

        assertEquals(Optional.of(first), decoded.roster().primaryId(OWNER), "the first published stays primary");
        CompanionRoster.Entry restored = decoded.roster().entry(second).orElseThrow();
        assertEquals("Beck", restored.name());
        assertEquals(CompanionRoster.State.PUBLISHED, restored.state());
        assertEquals(
                Optional.of(firstBody),
                decoded.roster().entry(first).orElseThrow().body());
        assertEquals(
                2, decoded.roster().page(OWNER, Optional.empty(), 10).entries().size());
        assertFalse(decoded.readOnly(), "a row this build wrote is fully readable");
    }

    @Test
    void aRetiredIdentityStaysRetiredAndIsNotResurrectedByALoad() {
        CompanionRosterData data = new CompanionRosterData();
        CompanionId id = CompanionId.create();
        data.reserve(OWNER, id, "Ada", CompanionId.create(), 0);
        data.publish(id, UUID.randomUUID());
        data.retire(id);

        CompanionRosterData decoded = decode(encode(data));

        assertEquals(
                CompanionRoster.State.RETIRED,
                decoded.roster().entry(id).orElseThrow().state());
        assertTrue(decoded.roster().primaryId(OWNER).isEmpty());
        assertEquals(0, decoded.roster().countedSlots(OWNER));
    }

    @Test
    void aNewerFormatHeaderIsKeptAndTheStoreIsReadOnly() {
        CompoundTag newer = new CompoundTag();
        newer.putInt("version", CompanionRosterData.SAVE_VERSION + 1);

        CompanionRosterData future = decode(newer);

        assertTrue(future.readOnly(), "a newer format must not be written by this build");
        CompanionRoster.Admission refused = future.reserve(OWNER, CompanionId.create(), "Ada", CompanionId.create(), 0);
        assertFalse(refused.admitted(), "a read-only store must refuse a reservation rather than lose it");
        assertEquals(
                CompanionRosterData.SAVE_VERSION + 1,
                ((CompoundTag) encode(future)).getInt("version").orElse(0),
                "the newer version header must be kept");
    }

    @Test
    void anUnreadableRowKeepsTheStoreReadOnlyAndIsWrittenBack() {
        CompanionId good = CompanionId.create();
        CompoundTag tag = new CompoundTag();
        tag.putInt("version", CompanionRosterData.SAVE_VERSION);
        var rows = new net.minecraft.nbt.ListTag();
        CompoundTag readable = new CompoundTag();
        readable.putString("id", good.toString());
        readable.putString("owner", OWNER.toString());
        readable.putString("name", "Ada");
        readable.putString("state", "PUBLISHED");
        readable.putLong("order", 0L);
        rows.add(readable);
        CompoundTag garbage = new CompoundTag();
        // An id this build cannot parse is not a valid entry, so it is preserved as an opaque row.
        garbage.putString("id", "not-a-uuid");
        garbage.putString("owner", OWNER.toString());
        rows.add(garbage);
        tag.put("entries", rows);

        CompanionRosterData decoded = decode(tag);

        assertTrue(decoded.readOnly(), "one unreadable row makes the whole store read-only");
        assertTrue(decoded.roster().entry(good).isPresent(), "the readable row still loads");
        // The raw row must survive re-encoding, not vanish and not be invented back as an entry.
        var reencoded = (CompoundTag) encode(decoded);
        var written = reencoded.getList("entries").orElseThrow();
        assertEquals(2, written.size(), "the unreadable row is written back");
    }

    @Test
    void anEmptyRosterEncodesAndDecodesToNothing() {
        CompanionRosterData decoded = decode(encode(new CompanionRosterData()));
        assertFalse(decoded.readOnly());
        assertTrue(decoded.roster().page(OWNER, Optional.empty(), 10).entries().isEmpty());
        assertTrue(decoded.roster().primaryId(OWNER).isEmpty());
    }

    @Test
    void importLegacyProducesTheSameIdentityOnEveryLoad() {
        CompanionRosterData data = new CompanionRosterData();
        CompanionId legacy = CompanionId.legacy(OWNER);
        data.importLegacy(OWNER, legacy, "Ada");

        CompanionRosterData decoded = decode(encode(data));

        assertEquals(Optional.of(legacy), decoded.roster().primaryId(OWNER));
        CompanionId again = CompanionId.legacy(OWNER);
        assertEquals(legacy, again, "the import key is deterministic across restarts");
    }

    @Test
    void aRenameRoundTripsAndRefusesTheNameOfASibling() {
        CompanionRosterData data = new CompanionRosterData();
        CompanionId first = CompanionId.create();
        CompanionId second = CompanionId.create();
        data.reserve(OWNER, first, "Ada", CompanionId.create(), 0);
        data.publish(first, UUID.randomUUID());
        data.reserve(OWNER, second, "Beck", CompanionId.create(), 0);
        data.publish(second, UUID.randomUUID());

        assertTrue(data.rename(first, "Ada Prime").admitted());
        CompanionRoster.Admission clash = data.rename(second, "ada prime");
        assertFalse(clash.admitted(), "addresses are compared case-insensitively");
        assertEquals(CompanionRoster.Refusal.NAME_TAKEN, clash.refusal());

        CompanionRosterData decoded = decode(encode(data));
        assertEquals("Ada Prime", decoded.roster().entry(first).orElseThrow().name());
        assertTrue(decoded.roster().holdsName(OWNER, "ada prime"));
        assertEquals(
                Optional.of(first),
                decoded.roster().findByName(OWNER, "ADA PRIME").map(CompanionRoster.Entry::id));
    }

    @Test
    void publishingExpectedRefusesAnUnrelatedBody() {
        CompanionRosterData data = new CompanionRosterData();
        CompanionId id = CompanionId.create();
        UUID intended = UUID.randomUUID();
        data.reserve(OWNER, id, "Ada", id, 0);
        // Creation records the body it is about to insert, so a callback from another body cannot publish it.
        data.expectBody(id, intended);
        data.publishExpected(id, UUID.randomUUID());
        assertEquals(
                CompanionRoster.State.RESERVED,
                data.roster().entry(id).orElseThrow().state(),
                "a stale callback must not complete the creation");
        data.publishExpected(id, intended);
        assertEquals(
                CompanionRoster.State.PUBLISHED,
                data.roster().entry(id).orElseThrow().state());
        assertEquals(
                Optional.of(intended), data.roster().entry(id).orElseThrow().body());
    }
}
