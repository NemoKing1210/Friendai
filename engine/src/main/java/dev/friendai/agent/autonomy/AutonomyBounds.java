package dev.friendai.agent.autonomy;

import dev.friendai.foundation.places.Place;
import dev.friendai.foundation.places.PlaceKind;
import dev.friendai.foundation.spatial.Pos;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Pure owner bounds for autonomous free-time work: optional named places approved for construction, wood gathering
 * and mining, plus an optional travel limit measured from the remembered base (or approved anchor). Owner orders are
 * never checked here. A policy with no approved places and no limit allows everything, so existing saves keep their
 * behavior.
 */
public final class AutonomyBounds {
    public enum WorkKind {
        CONSTRUCTION("construction"),
        GATHERING("gathering"),
        MINING("mining"),
        NONE("");

        private final String label;

        WorkKind(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /** Normalized configuration: place names are case-insensitive and the list order is kept for messages. */
    public record Policy(
            List<String> buildPlaces, List<String> gatherPlaces, List<String> minePlaces, int travelLimitBlocks) {
        public Policy {
            buildPlaces = normalize(buildPlaces);
            gatherPlaces = normalize(gatherPlaces);
            minePlaces = normalize(minePlaces);
            travelLimitBlocks = Math.max(0, travelLimitBlocks);
        }

        public static Policy from(AutonomySettings settings) {
            if (settings == null) return new Policy(List.of(), List.of(), List.of(), 0);
            return new Policy(
                    settings.approvedBuildPlaces(),
                    settings.approvedGatherPlaces(),
                    settings.approvedMinePlaces(),
                    settings.freeTimeTravelLimitBlocks());
        }

        public boolean restricted() {
            return travelLimitBlocks > 0 || !buildPlaces.isEmpty() || !gatherPlaces.isEmpty() || !minePlaces.isEmpty();
        }

        public List<String> placesFor(WorkKind kind) {
            return switch (kind) {
                case CONSTRUCTION -> buildPlaces;
                case GATHERING -> gatherPlaces;
                case MINING -> minePlaces;
                case NONE -> List.of();
            };
        }

        public List<String> allApprovedPlaces() {
            Set<String> all = new LinkedHashSet<>(buildPlaces);
            all.addAll(gatherPlaces);
            all.addAll(minePlaces);
            return List.copyOf(all);
        }
    }

    private AutonomyBounds() {}

    private static List<String> normalize(List<String> names) {
        if (names == null || names.isEmpty()) return List.of();
        Set<String> out = new LinkedHashSet<>();
        for (String name : names) {
            if (name == null) continue;
            String text = name.strip().toLowerCase(Locale.ROOT);
            if (!text.isEmpty()) out.add(text);
        }
        return List.copyOf(out);
    }

    /** Which approved-place list governs this autonomous tool, or {@link WorkKind#NONE} when unrestricted. */
    public static WorkKind workKind(String tool) {
        String name = tool == null ? "" : tool.strip().toLowerCase(Locale.ROOT);
        if (name.isEmpty()) return WorkKind.NONE;
        if (name.equals("place_block")
                || name.equals("place_blocks")
                || name.equals("clear_area")
                || name.equals("light_area")
                || name.startsWith("build")) {
            return WorkKind.CONSTRUCTION;
        }
        if (name.startsWith("fell")
                || name.startsWith("gather")
                || name.equals("chop_tree")
                || name.equals("cut_tree")) {
            return WorkKind.GATHERING;
        }
        if (name.startsWith("mine")
                || name.startsWith("excavate")
                || name.startsWith("dig")
                || name.startsWith("quarry")
                || name.equals("obtain_item")
                || name.equals("obtain_items")) {
            // A targetless acquisition chooses its own mine/fell candidates at run time; its block inspected by
            // PlaceGuard decides whether the gathering or mining approved-place list applies.
            return WorkKind.MINING;
        }
        return WorkKind.NONE;
    }

    /** Whether the place is named (by its name or an alias) in the owner's approved list for this tool's work kind. */
    public static boolean approvedPlace(Policy policy, Place place, String tool) {
        if (policy == null || place == null) return false;
        return named(place, Set.copyOf(policy.placesFor(workKind(tool))));
    }

    /**
     * Why the autonomous interaction at {@code target} is outside the owner's approved work places, or {@code null}
     * when it is allowed (or no place bound applies to this tool).
     */
    public static String placeRefusal(Policy policy, List<Place> places, String dimension, Pos target, String tool) {
        if (policy == null || places == null || target == null) return null;
        WorkKind kind = workKind(tool);
        List<String> approved = policy.placesFor(kind);
        if (approved.isEmpty()) return null;
        String here = dimension == null ? "" : dimension;
        Set<String> wanted = Set.copyOf(approved);
        boolean known = false;
        for (Place place : places) {
            if (place == null || !place.dimension().equals(here)) continue;
            if (!named(place, wanted)) continue;
            known = true;
            if (place.contains(target)) return null;
        }
        if (!known) {
            return "the approved " + kind.label() + " place \"" + approved.getFirst()
                    + "\" is not known in this dimension";
        }
        return "outside every approved " + kind.label() + " place (" + String.join(", ", approved) + ")";
    }

    /**
     * Why {@code at} is farther from the remembered base (or approved anchor) than the configured travel limit, or
     * {@code null} when no limit applies or it is inside the boundary.
     */
    public static String travelRefusal(Policy policy, List<Place> places, String dimension, Pos at) {
        if (policy == null || places == null || at == null || policy.travelLimitBlocks() <= 0) return null;
        String here = dimension == null ? "" : dimension;
        List<Place> anchors = new ArrayList<>();
        for (Place place : places) {
            if (place != null && place.dimension().equals(here) && place.kind() == PlaceKind.HOUSE) {
                anchors.add(place);
            }
        }
        if (anchors.isEmpty()) {
            Set<String> approved = Set.copyOf(policy.allApprovedPlaces());
            if (!approved.isEmpty()) {
                for (Place place : places) {
                    if (place != null && place.dimension().equals(here) && named(place, approved)) {
                        anchors.add(place);
                    }
                }
            }
        }
        if (anchors.isEmpty()) {
            return "no remembered base or approved anchor place is known in this dimension";
        }
        double limit = policy.travelLimitBlocks();
        double best = Double.POSITIVE_INFINITY;
        String nearest = "";
        for (Place anchor : anchors) {
            double dx = at.x() - anchor.anchor().x();
            double dy = at.y() - anchor.anchor().y();
            double dz = at.z() - anchor.anchor().z();
            double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (distance < best) {
                best = distance;
                nearest = anchor.name();
            }
        }
        if (best <= limit + 1e-6) return null;
        return String.format(
                Locale.ROOT,
                "outside the free-time travel limit of %.0f blocks from %s (%.1f blocks away)",
                limit,
                nearest,
                best);
    }

    /** Combines the approved-place and travel checks for one interaction point. */
    public static String refusal(Policy policy, List<Place> places, String dimension, Pos target, String tool) {
        String place = placeRefusal(policy, places, dimension, target, tool);
        if (place != null) return place;
        return travelRefusal(policy, places, dimension, target);
    }

    /** Whether the place goes by one of the approved names (its name or an alias, case-insensitive). */
    private static boolean named(Place place, Set<String> wanted) {
        if (wanted.isEmpty()) return false;
        if (wanted.contains(place.name().strip().toLowerCase(Locale.ROOT))) return true;
        for (String alias : place.aliases()) {
            if (alias != null && wanted.contains(alias.strip().toLowerCase(Locale.ROOT))) return true;
        }
        return false;
    }
}
