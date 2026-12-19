package dev.friendai.features.construction.foundation;

import dev.friendai.foundation.spatial.Pos;

/** Why a foundation cannot be graded on the requested rectangle. */
public sealed interface FoundationRefusal {
    Pos pos();

    String describe();

    default String cause() {
        return switch (this) {
            case HighSlope r -> "high slope";
            case WaterAbove r -> "water above";
            case Flooding r -> "fluid flooding";
            case ForeignBlock r -> "foreign block";
            case PlacedBlock r -> "placed block";
            case Protected r -> "protected";
            case Unloaded r -> "unloaded";
        };
    }

    default String remedy() {
        return switch (this) {
            case HighSlope r -> "choose a flatter site or raise the target surface";
            case WaterAbove r -> "drain or move away from the water above the site";
            case Flooding r -> "choose a dry site or fill the water first";
            case ForeignBlock r -> "clear the foreign block or choose another site";
            case PlacedBlock r -> "clear the companion's old block or choose another site";
            case Protected r -> "choose a site outside protection";
            case Unloaded r -> "move closer so the site chunks are loaded";
        };
    }

    record HighSlope(Pos pos, int delta, int limit) implements FoundationRefusal {

        @Override
        public String describe() {
            return coords(pos) + " is " + (delta < 0 ? "too deep by " + (-delta) : "too high by " + delta)
                    + " blocks (limit " + limit + ")";
        }
    }

    record WaterAbove(Pos pos, int waterY) implements FoundationRefusal {

        @Override
        public String describe() {
            return coords(pos) + " has water above the target surface at y=" + waterY;
        }
    }

    record Flooding(Pos pos) implements FoundationRefusal {

        @Override
        public String describe() {
            return coords(pos) + " is flooded deeper than the grade limit";
        }
    }

    record ForeignBlock(Pos pos, String blockId) implements FoundationRefusal {

        @Override
        public String describe() {
            return coords(pos) + " holds foreign " + blockId;
        }
    }

    record PlacedBlock(Pos pos, String blockId) implements FoundationRefusal {

        @Override
        public String describe() {
            return coords(pos) + " holds my own placed " + blockId;
        }
    }

    record Protected(Pos pos) implements FoundationRefusal {

        @Override
        public String describe() {
            return coords(pos) + " is protected";
        }
    }

    record Unloaded(Pos pos) implements FoundationRefusal {

        @Override
        public String describe() {
            return coords(pos) + " is in a chunk that is not loaded";
        }
    }

    private static String coords(Pos pos) {
        return pos.x() + " " + pos.y() + " " + pos.z();
    }
}
