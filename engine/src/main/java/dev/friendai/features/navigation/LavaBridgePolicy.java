package dev.friendai.features.navigation;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Pure narrow-gap bridging policy: permits a one- or two-cell horizontal lava/fire channel only when the landing cell
 * is safe and standable, each bridge cell has a solid side neighbor to place against, no flowing/overhead lava hazard
 * remains, the carried material is full/solid/non-falling and protected cells are not touched. Each cell costs one
 * real carried block, is placed through normal interaction before the body moves, and the bridge stays in place.
 */
public final class LavaBridgePolicy {
    public static final int MAX_GAP = 2;

    public enum Refusal {
        GAP_TOO_WIDE,
        LANDING_UNSAFE,
        NO_SUPPORT,
        NO_MATERIAL,
        PROTECTED_CELL,
        HAZARD_ABOVE,
        FLOWING_LAVA,
        WRONG_MATERIAL
    }

    public record Material(String itemId, boolean fullSolid, boolean falling, int count) {
        public Material {
            itemId = itemId == null ? "" : itemId.strip().toLowerCase(Locale.ROOT);
            count = Math.max(0, count);
        }
    }

    public record Facts(
            int gapWidth,
            boolean landingStandable,
            boolean landingLavaOrFire,
            boolean supportBesideBridge,
            boolean anyBridgeCellProtected,
            boolean lavaAboveOrFlowing,
            boolean hazardAboveLanding,
            boolean hasPlayerBridgeAllowed) {}

    public record Plan(List<int[]> cells, int cost) {
        public Plan {
            List<int[]> copy = new ArrayList<>();
            for (int[] cell : cells) copy.add(cell.clone());
            cells = List.copyOf(copy);
        }
    }

    public sealed interface Result permits Planned, Refused {}

    public record Planned(Plan plan) implements Result {}

    public record Refused(Refusal reason) implements Result {}

    private static final Set<String> FORBIDDEN_FALLING = Set.of("sand", "gravel", "anvil", "concrete_powder");

    private LavaBridgePolicy() {}

    public static Result plan(Facts facts, Material material) {
        if (facts == null) return new Refused(Refusal.LANDING_UNSAFE);
        if (facts.gapWidth() < 1 || facts.gapWidth() > MAX_GAP) return new Refused(Refusal.GAP_TOO_WIDE);
        if (facts.lavaAboveOrFlowing()) return new Refused(Refusal.FLOWING_LAVA);
        if (facts.hazardAboveLanding()) return new Refused(Refusal.HAZARD_ABOVE);
        if (!facts.landingStandable() || facts.landingLavaOrFire()) return new Refused(Refusal.LANDING_UNSAFE);
        if (facts.anyBridgeCellProtected()) return new Refused(Refusal.PROTECTED_CELL);
        if (!facts.supportBesideBridge()) return new Refused(Refusal.NO_SUPPORT);
        if (material == null || material.count() < facts.gapWidth()) return new Refused(Refusal.NO_MATERIAL);
        if (!material.fullSolid() || material.falling() || forbidden(material.itemId())) {
            return new Refused(Refusal.WRONG_MATERIAL);
        }
        List<int[]> cells = new ArrayList<>();
        // One block per gap cell: the far side is the landing, not another bridge cell.
        for (int x = 0; x < facts.gapWidth(); x++) cells.add(new int[] {x, 0, 0});
        return new Planned(new Plan(cells, facts.gapWidth()));
    }

    private static boolean forbidden(String itemId) {
        String id = itemId.replace("minecraft:", "");
        for (String bad : FORBIDDEN_FALLING) if (id.contains(bad)) return true;
        return id.contains("lava") || id.contains("fire") || id.contains("water");
    }

    public static boolean canMoveOnto(Planned planned, boolean bridgeBlockExists) {
        return planned != null && bridgeBlockExists;
    }

    /** The step starts only on a real placed bridge cell; never stand in lava before the block exists. */
    public static Optional<String> stepRefusal(Planned planned, boolean bridgeBlockExists) {
        if (planned == null) return Optional.of("no_bridge_plan");
        return bridgeBlockExists ? Optional.empty() : Optional.of("bridge_not_placed");
    }
}
