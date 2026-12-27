package dev.friendai.task.autonomy;

import dev.friendai.agent.autonomy.AutonomyBounds;
import dev.friendai.foundation.places.Place;
import dev.friendai.foundation.places.PlaceProtection;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.task.TaskContext;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Keeps free time's hands off the places the owner cares about: an autonomous job never breaks a block inside a
 * known place, takes only from containers inside one, and never builds over one. Owner orders are not affected, and
 * a dig site the companion registered itself is a work area rather than owner property — see
 * {@link PlaceProtection}.
 */
public final class PlaceGuard {
    private PlaceGuard() {}

    /** True when the running autonomous job must not break the block at {@code pos}. */
    public static boolean protects(TaskContext c, BlockPos pos) {
        return protecting(c, pos) != null || !boundsRefusal(c, pos).isEmpty();
    }

    /**
     * Why the owner's approved autonomous places or free-time travel limit refuse an interaction at {@code pos}, or
     * an empty string when the point is allowed. Only autonomous work is checked; owner orders keep their access.
     */
    public static String boundsRefusal(TaskContext c, BlockPos pos) {
        if (!c.autonomous() || pos == null) return "";
        String baseRefusal = baseRefusal(c, pos);
        if (!baseRefusal.isEmpty()) return baseRefusal;
        var policy = AutonomyBounds.Policy.from(c.serverSettings().freeTime());
        if (!policy.restricted()) return "";
        var companion = c.companion();
        if (companion.ownerUuid() == null) return "";
        List<Place> all = c.placeService().book(companion).all();
        String refusal = AutonomyBounds.refusal(policy, all, dimension(c), toPos(pos), effectiveTool(c, pos));
        return refusal == null ? "" : refusal;
    }

    /** Why a named base zone or pause policy refuses autonomous work at {@code pos}, or empty when allowed. */
    public static String baseRefusal(TaskContext c, BlockPos pos) {
        if (!c.autonomous() || pos == null) return "";
        var companion = c.companion();
        if (companion.ownerUuid() == null) return "";
        String dimension = dimension(c);
        String activity = baseActivity(effectiveTool(c, pos));
        for (var base : c.placeService().book(companion).bases()) {
            if (!base.dimension().equals(dimension)) continue;
            if (!base.contains(toPos(pos))) continue;
            String refusal = base.activityRefusal(toPos(pos), activity);
            if (!refusal.isEmpty()) return refusal;
        }
        return "";
    }

    private static String baseActivity(String tool) {
        String name = tool == null ? "" : tool.toLowerCase(java.util.Locale.ROOT);
        if (name.startsWith("farm") || name.startsWith("establish_farm") || name.startsWith("tend_farm"))
            return "farming";
        if (name.startsWith("store")
                || name.startsWith("take_items")
                || name.startsWith("move_items")
                || name.startsWith("transfer_items")
                || name.startsWith("deposit")) return "delivery";
        if (name.startsWith("mine") || name.startsWith("excavate") || name.startsWith("fell")) return "mining";
        if (name.startsWith("gather") || name.startsWith("obtain") || name.startsWith("search")) return "gathering";
        if (name.startsWith("place")
                || name.startsWith("build")
                || name.startsWith("clear")
                || name.startsWith("fill")
                || name.startsWith("light")
                || name.startsWith("prepare")) return "construction";
        return "maintenance";
    }

    /** As {@link #boundsRefusal}, checking every corner and the centre of a blueprint or box footprint. */
    public static String boundsRefusalBox(TaskContext c, BlockPos min, BlockPos max) {
        if (!c.autonomous()) return "";
        var policy = AutonomyBounds.Policy.from(c.serverSettings().freeTime());
        if (!policy.restricted()) return "";
        int midX = (min.getX() + max.getX()) / 2;
        int midY = (min.getY() + max.getY()) / 2;
        int midZ = (min.getZ() + max.getZ()) / 2;
        for (int x : new int[] {min.getX(), midX, max.getX()}) {
            for (int y : new int[] {min.getY(), midY, max.getY()}) {
                for (int z : new int[] {min.getZ(), midZ, max.getZ()}) {
                    String refusal = boundsRefusal(c, new BlockPos(x, y, z));
                    if (!refusal.isEmpty()) return refusal;
                }
            }
        }
        return "";
    }

    /**
     * The place that protects {@code pos} from this job, or null when none does. The caller uses the name and
     * kind in its refusal, so the model learns which place refused instead of a bare "protected".
     */
    public static Place protecting(TaskContext c, BlockPos pos) {
        if (!c.autonomous() || !enabled(c)) {
            return null;
        }
        String effective = effectiveTool(c, pos);
        Place blocked = PlaceProtection.blocker(placesHere(c), dimension(c), toPos(pos), effective, true)
                .orElse(null);
        if (blocked != null && c.autonomous() && approvedWorkplace(c, blocked, effective)) return null;
        return blocked;
    }

    /**
     * Whether this named place is explicitly approved for the concrete autonomous work kind at this position: an
     * approved quarry, grove or build site is a work area rather than a protected build.
     */
    public static boolean workplaceAllows(TaskContext c, BlockPos pos) {
        if (!c.autonomous() || pos == null) return false;
        String effective = effectiveTool(c, pos);
        List<Place> here = placesHere(c);
        for (Place place : here) {
            if (place.contains(toPos(pos)) && PlaceProtection.exempt(place, effective)) return true;
        }
        var policy = AutonomyBounds.Policy.from(c.serverSettings().freeTime());
        AutonomyBounds.WorkKind kind = AutonomyBounds.workKind(effective);
        if (kind == AutonomyBounds.WorkKind.NONE || policy.placesFor(kind).isEmpty()) return false;
        return AutonomyBounds.placeRefusal(policy, here, dimension(c), toPos(pos), effective) == null;
    }

    /** The owner explicitly approved this named place for the concrete autonomous work kind. */
    private static boolean approvedWorkplace(TaskContext c, Place place, String effectiveTool) {
        if (place == null) return false;
        var policy = AutonomyBounds.Policy.from(c.serverSettings().freeTime());
        AutonomyBounds.WorkKind kind = AutonomyBounds.workKind(effectiveTool);
        List<String> approved = policy.placesFor(kind);
        if (approved.isEmpty()) return false;
        String name = place.name().strip().toLowerCase(java.util.Locale.ROOT);
        if (approved.contains(name)) return true;
        for (String alias : place.aliases()) {
            if (alias != null && approved.contains(alias.strip().toLowerCase(java.util.Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    /** True when {@code pos} lies inside an owner-known place in the companion's dimension. */
    public static boolean insideAnyPlace(TaskContext context, BlockPos pos) {
        return placesHere(context).stream().anyMatch(place -> inside(place, pos));
    }

    /** The first known place the box from {@code min} to {@code max} touches, or null. */
    public static Place overlapping(TaskContext context, BlockPos min, BlockPos max) {
        String tool = tool(context);
        for (Place place : placesHere(context)) {
            if (PlaceProtection.exempt(place, tool)) {
                continue;
            }
            int r = place.radius();
            if (max.getX() >= place.anchor().x() - r
                    && min.getX() <= place.anchor().x() + r
                    && max.getY() >= place.anchor().y() - place.below()
                    && min.getY() <= place.anchor().y() + place.above()
                    && max.getZ() >= place.anchor().z() - r
                    && min.getZ() <= place.anchor().z() + r) {
                return place;
            }
        }
        return null;
    }

    /** Whether the server protects places from free time. */
    public static boolean enabled(TaskContext context) {
        return context.level().getServer() != null
                && context.serverSettings().freeTime().protectPlaces();
    }

    private static String tool(TaskContext context) {
        return context.execution() == null ? "" : context.execution().currentToolName();
    }

    /**
     * The concrete work kind for this position. A nested {@code obtain_item} step inherits its outer tool name in the
     * execution coordinator, so the target block itself decides whether it is tree gathering or mining.
     */
    private static String effectiveTool(TaskContext context, BlockPos pos) {
        String tool = tool(context);
        if (!tool.equals("obtain_item") && !tool.equals("obtain_items")) return tool;
        if (pos != null && context.level().hasChunkAt(pos)) {
            BlockState state = context.level().getBlockState(pos);
            if (state.is(BlockTags.LOGS)) return "fell_tree";
            if (state.is(BlockTags.LEAVES)) return "gather_wood";
        }
        return "mine_blocks";
    }

    private static String dimension(TaskContext context) {
        return context.level().dimension().identifier().toString();
    }

    private static java.util.List<Place> placesHere(TaskContext context) {
        var companion = context.companion();
        if (companion.ownerUuid() == null) {
            return java.util.List.of();
        }
        return context.placeService().book(companion).all().stream()
                .filter(p -> p.dimension().equals(dimension(context)))
                .toList();
    }

    private static Pos toPos(BlockPos pos) {
        return new Pos(pos.getX(), pos.getY(), pos.getZ());
    }

    private static boolean inside(Place place, BlockPos pos) {
        return place.contains(toPos(pos));
    }
}
