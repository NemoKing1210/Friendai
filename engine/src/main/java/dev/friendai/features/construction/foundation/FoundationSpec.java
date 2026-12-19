package dev.friendai.features.construction.foundation;

import dev.friendai.foundation.spatial.Pos;
import java.util.Objects;

/**
 * One rectangular foundation request: the top layer occupies {@code width × depth} cells with its minimum corner at
 * {@code origin}, and shallow dips may be built up by at most {@code maxGradeDepth} blocks below that surface.
 */
public record FoundationSpec(Pos origin, int width, int depth, FoundationMaterial material, int maxGradeDepth) {
    public static final int MIN_SIDE = 2;
    public static final int MAX_SIDE = 35;
    public static final int MIN_GRADE_DEPTH = 1;
    public static final int MAX_GRADE_DEPTH = 4;
    public static final int DEFAULT_GRADE_DEPTH = MAX_GRADE_DEPTH;

    public FoundationSpec {
        origin = Objects.requireNonNull(origin, "origin");
        if (width < MIN_SIDE || width > MAX_SIDE || depth < MIN_SIDE || depth > MAX_SIDE) {
            throw new IllegalArgumentException(
                    "foundation sides must be between " + MIN_SIDE + " and " + MAX_SIDE + " blocks");
        }
        material = Objects.requireNonNull(material, "material");
        if (maxGradeDepth < MIN_GRADE_DEPTH || maxGradeDepth > MAX_GRADE_DEPTH) {
            throw new IllegalArgumentException(
                    "max_grade_depth must be between " + MIN_GRADE_DEPTH + " and " + MAX_GRADE_DEPTH);
        }
    }

    public FoundationSpec(Pos origin, int width, int depth, String material, int maxGradeDepth) {
        this(origin, width, depth, FoundationMaterial.parse(material), maxGradeDepth);
    }

    public FoundationSpec(Pos origin, int width, int depth, FoundationMaterial material) {
        this(origin, width, depth, material, DEFAULT_GRADE_DEPTH);
    }

    public int cellCount() {
        return width * depth;
    }
}
