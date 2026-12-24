package dev.friendai.features.acquisition;

/** A way an item enters the world: a block drop, a mob drop, a harvest, shearing or milking. */
public sealed interface Source {
    /**
     * Mining a block; {@code perBlock} is the expected yield of one block. {@code searchable} is false when the
     * search strategies have no way to look for this block (for example a placed wall torch), so a shortage must not
     * spend an exploration budget on it.
     */
    record Mine(String block, ToolNeed tool, double perBlock, boolean surface, int depthY, boolean searchable)
            implements Source {
        public Mine {
            if (perBlock <= 0) {
                throw new IllegalArgumentException("mine yield must be positive: " + block);
            }
        }

        /** An indexed source whose block is assumed searchable when no strategy check was supplied. */
        public Mine(String block, ToolNeed tool, double perBlock, boolean surface, int depthY) {
            this(block, tool, perBlock, surface, depthY, true);
        }
    }

    /** Killing a mob; {@code perKill} is the expected yield of one kill. */
    record Hunt(String mob, double perKill) implements Source {
        public Hunt {
            if (perKill <= 0) {
                throw new IllegalArgumentException("hunt yield must be positive: " + mob);
            }
        }
    }

    /** Harvesting a mature crop block. */
    record Harvest(String crop, double perBlock) implements Source {
        public Harvest {
            if (perBlock <= 0) {
                throw new IllegalArgumentException("harvest yield must be positive: " + crop);
            }
        }
    }

    /**
     * Shearing an animal. {@code variant} narrows which animals supply the item — a sheep's wool colour — and null
     * accepts any shearable animal of the type.
     */
    record Shear(String mob, double perAnimal, String variant) implements Source {
        public Shear {
            if (perAnimal <= 0) {
                throw new IllegalArgumentException("shear yield must be positive: " + mob);
            }
            variant = variant == null || variant.isBlank() ? null : variant;
        }

        public Shear(String mob, double perAnimal) {
            this(mob, perAnimal, null);
        }
    }

    /** Milking an animal into a bucket. */
    record Milk(String mob) implements Source {}
}
