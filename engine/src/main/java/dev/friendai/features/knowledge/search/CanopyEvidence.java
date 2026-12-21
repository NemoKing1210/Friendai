package dev.friendai.features.knowledge.search;

import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * When a wood search sees leaves but no trunk, the tree is close but not yet confirmed: leaves are approach evidence,
 * not the target block. Naming that in the failure summary turns a bare "not found" into something the companion (and
 * the planner) can act on — walk under the canopy and mine the trunk — without ever claiming a tree was found that was
 * not seen as a block.
 */
public final class CanopyEvidence {
    private CanopyEvidence() {}

    /**
     * The note a failed wood search adds when it saw leaves without a trunk, or empty when the family is not wood or no
     * leaves were seen. Pure: it only reads the ids the search already gathered.
     */
    public static Optional<String> approachNote(String family, Set<String> seenBlockIdsNoDuplicates) {
        if (family == null || !ResourceFamily.isWood(family) || seenBlockIdsNoDuplicates == null) {
            return Optional.empty();
        }
        boolean leaves = seenBlockIdsNoDuplicates.stream().anyMatch(CanopyEvidence::isLeaf);
        // A trunk seen means the search already has its target block, so this is not the "close but unconfirmed" case.
        boolean trunk = seenBlockIdsNoDuplicates.stream().anyMatch(ResourceFamily::isWoodBlock);
        if (!leaves || trunk) return Optional.empty();
        return Optional.of("saw leaves but not a trunk: the tree is near, walk under the canopy and mine it there");
    }

    /** The same note from a map of position to block id, keeping only the ids. */
    public static Optional<String> approachNote(String family, Map<?, String> seenBlocks) {
        if (seenBlocks == null || seenBlocks.isEmpty()) return Optional.empty();
        return approachNote(family, Set.copyOf(seenBlocks.values()));
    }

    static boolean isLeaf(String blockId) {
        if (blockId == null) return false;
        String path = blockId.indexOf(':') >= 0 ? blockId.substring(blockId.indexOf(':') + 1) : blockId;
        return path.endsWith("_leaves") || path.equals("leaves");
    }
}
