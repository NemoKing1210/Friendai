package dev.friendai.features.construction.foundation;

/**
 * One world column of a foundation rectangle, described without Minecraft types. Coordinates are local column
 * offsets ({@code x} in width, {@code z} in depth); heights are absolute block Y.
 *
 * @param terrainTopY the highest natural ground block in the column, clipped below the grade limit when absent
 * @param fluidTopY the highest fluid block in the column, or {@link #NO_FLUID}
 * @param satisfied true when the requested top block already stands at the target surface
 */
public record FoundationProbe(
        int x,
        int z,
        int terrainTopY,
        int fluidTopY,
        boolean satisfied,
        boolean foreign,
        boolean owned,
        boolean protectedCell,
        boolean unloaded,
        String blockId) {
    public static final int NO_FLUID = Integer.MIN_VALUE;

    public FoundationProbe {
        blockId = blockId == null ? "" : blockId;
    }

    public static FoundationProbe natural(int x, int z, int terrainTopY) {
        return new FoundationProbe(x, z, terrainTopY, NO_FLUID, false, false, false, false, false, "");
    }

    public static FoundationProbe satisfied(int x, int z, int terrainTopY, String blockId) {
        return new FoundationProbe(x, z, terrainTopY, NO_FLUID, true, false, false, false, false, blockId);
    }

    public static FoundationProbe foreign(int x, int z, int terrainTopY, String blockId) {
        return new FoundationProbe(x, z, terrainTopY, NO_FLUID, false, true, false, false, false, blockId);
    }

    public static FoundationProbe owned(int x, int z, int terrainTopY, String blockId) {
        return new FoundationProbe(x, z, terrainTopY, NO_FLUID, false, false, true, false, false, blockId);
    }

    public static FoundationProbe protectedCell(int x, int z, int terrainTopY) {
        return new FoundationProbe(x, z, terrainTopY, NO_FLUID, false, false, false, true, false, "");
    }

    public static FoundationProbe unloaded(int x, int z) {
        return new FoundationProbe(x, z, 0, NO_FLUID, false, false, false, false, true, "");
    }

    public FoundationProbe withFluid(int fluidTopY) {
        return new FoundationProbe(
                x, z, terrainTopY, fluidTopY, satisfied, foreign, owned, protectedCell, unloaded, blockId);
    }
}
