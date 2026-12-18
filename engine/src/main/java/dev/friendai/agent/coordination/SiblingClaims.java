package dev.friendai.agent.coordination;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Transient target claims derived from live sibling tasks. They are never stored: a claim exists while the sibling
 * still has the work, and disappears as soon as the task ends or the body unloads.
 */
public final class SiblingClaims {
    public record Claim(UUID sibling, String tool, String target) {
        public Claim {
            if (sibling == null) throw new IllegalArgumentException("sibling");
            tool = tool == null ? "" : tool;
            target = target == null ? "" : target;
        }
    }

    private SiblingClaims() {}

    /** Targets of {@code tool} claimed by any sibling other than {@code self}. */
    public static Set<String> claimedTargets(List<Claim> claims, UUID self, String tool) {
        Set<String> result = new LinkedHashSet<>();
        if (claims == null || tool == null) return result;
        for (Claim claim : claims) {
            if (claim == null || claim.sibling().equals(self) || !claim.tool().equals(tool)) continue;
            if (!claim.target().isBlank()) result.add(claim.target());
        }
        return Set.copyOf(result);
    }

    /**
     * The first candidate target not claimed by another sibling. An empty result means every alternative is already
     * being worked, so the caller must wait instead of walking to the same target or guessing.
     */
    public static <T> Optional<T> choose(
            List<T> candidates, java.util.function.Function<T, String> key, Set<String> claimed) {
        if (candidates == null || key == null) return Optional.empty();
        Set<String> taken = claimed == null ? Set.of() : claimed;
        for (T candidate : candidates) {
            if (candidate == null) continue;
            String value = key.apply(candidate);
            if (value != null && !value.isBlank() && !taken.contains(value)) return Optional.of(candidate);
        }
        return Optional.empty();
    }
}
