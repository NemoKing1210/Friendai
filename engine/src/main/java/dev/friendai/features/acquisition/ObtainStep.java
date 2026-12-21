package dev.friendai.features.acquisition;

import java.util.UUID;

/** One step of an obtain plan, in the order the tasks should run it. */
public sealed interface ObtainStep {
    /** Take items from a nearby container. */
    record Take(String item, int count) implements ObtainStep {
        public Take {
            if (count <= 0) {
                throw new IllegalArgumentException("take count must be positive");
            }
        }
    }

    /** Walk to and pick up {@code count} of an item already lying on the ground nearby. */
    record Pickup(String item, int count) implements ObtainStep {
        public Pickup {
            if (count <= 0) {
                throw new IllegalArgumentException("pickup count must be positive");
            }
        }
    }

    /** Craft items; the crafting task plans its own intermediates. */
    record Craft(String item, int count) implements ObtainStep {
        public Craft {
            if (count <= 0) {
                throw new IllegalArgumentException("craft count must be positive");
            }
        }
    }

    /** Smelt or cook {@code count} of {@code input} into {@code output}. */
    record Smelt(String input, int count, String output) implements ObtainStep {
        public Smelt {
            if (count <= 0) {
                throw new IllegalArgumentException("smelt count must be positive");
            }
        }
    }

    /** Mine {@code count} blocks of {@code block}. */
    record Mine(String block, int count, ToolNeed tool) implements ObtainStep {
        public Mine {
            if (count <= 0) {
                throw new IllegalArgumentException("mine count must be positive");
            }
        }
    }

    /** Travel to a remembered site, then verify it before replanning against actual observations. */
    record VisitResource(long siteId, String dimension, String block) implements ObtainStep {}

    /** Kill {@code count} mobs. */
    record Hunt(String mob, int count) implements ObtainStep {
        public Hunt {
            if (count <= 0) {
                throw new IllegalArgumentException("hunt count must be positive");
            }
        }
    }

    /** Harvest {@code count} mature crop blocks. */
    record Harvest(int count, String crop) implements ObtainStep {
        public Harvest {
            if (count <= 0) {
                throw new IllegalArgumentException("harvest count must be positive");
            }
        }
    }

    /**
     * Shear {@code count} animals of one type; {@code variant} accepts only that kind (a sheep's wool colour), or
     * every ready animal of the type when null.
     */
    record Shear(String mob, int count, String variant) implements ObtainStep {
        public Shear {
            if (count <= 0) {
                throw new IllegalArgumentException("shear count must be positive");
            }
            variant = variant == null || variant.isBlank() ? null : variant;
        }

        public Shear(String mob, int count) {
            this(mob, count, null);
        }
    }

    /** Fill {@code count} buckets with milk. */
    record Milk(int count) implements ObtainStep {
        public Milk {
            if (count <= 0) {
                throw new IllegalArgumentException("milk count must be positive");
            }
        }
    }

    /** Look for {@code block}, either on the surface or down at {@code depthY}. */
    record Explore(String block, boolean down, int depthY) implements ObtainStep {}

    /** Execute one captured, component-neutral merchant fill under an existing owner scope. */
    record Trade(UUID trader, String offerRef, long revision, int count, UUID scopeId) implements ObtainStep {
        public Trade {
            if (trader == null
                    || scopeId == null
                    || offerRef == null
                    || offerRef.isBlank()
                    || offerRef.length() > 160
                    || revision < 0
                    || count <= 0) {
                throw new IllegalArgumentException("invalid obtain trade step");
            }
        }
    }

    /**
     * Travel to another dimension through a real portal before the next step: the acquisition needs a resource the
     * current dimension does not yield. The task checks the destination is supported and the trip is authorized before
     * it leaves, and the next step plans from the facts of the new dimension after arrival.
     */
    record Travel(String dimension) implements ObtainStep {
        public Travel {
            if (dimension == null || dimension.isBlank()) {
                throw new IllegalArgumentException("a travel step needs a destination dimension");
            }
        }
    }

    /** The candidate quote is stale or ambiguous; inspect before planning a trade. */
    record InspectTrader(UUID trader) implements ObtainStep {
        public InspectTrader {
            if (trader == null) throw new IllegalArgumentException("trader is required");
        }
    }
}
