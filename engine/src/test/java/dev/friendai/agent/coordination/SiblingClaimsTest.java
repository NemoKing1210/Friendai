package dev.friendai.agent.coordination;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SiblingClaimsTest {
    private static final UUID A = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID B = UUID.fromString("00000000-0000-0000-0000-000000000002");

    @Test
    void claimedTargetsExcludeSelfAndOtherTools() {
        var claims = List.of(
                new SiblingClaims.Claim(B, "mine_blocks", "iron_1"),
                new SiblingClaims.Claim(B, "fell_tree", "oak_2"),
                new SiblingClaims.Claim(A, "mine_blocks", "iron_3"));
        assertEquals(Set.of("iron_1"), SiblingClaims.claimedTargets(claims, A, "mine_blocks"));
    }

    @Test
    void candidateSelectionSkipsClaimedTargetsAndReturnsEmptyWhenOnlyClaimedRemain() {
        Set<String> claimed = Set.of("tree_a");
        assertEquals(Optional.of("tree_b"), SiblingClaims.choose(List.of("tree_a", "tree_b"), value -> value, claimed));
        assertTrue(
                SiblingClaims.choose(List.of("tree_a"), value -> value, claimed).isEmpty());
    }

    @Test
    void blankTargetsAreNotClaims() {
        var claims = List.of(new SiblingClaims.Claim(B, "mine_blocks", " "));
        assertTrue(SiblingClaims.claimedTargets(claims, A, "mine_blocks").isEmpty());
    }
}
