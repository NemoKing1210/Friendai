package dev.friendai.foundation.spatial;

/** Read-only view of the world as pathing cells. One view per search; implementations may cache. */
public interface CellView {

    Cell at(int x, int y, int z);

    default Cell at(Pos p) {
        return at(p.x(), p.y(), p.z());
    }

    /**
     * Extra ticks a step into this cell costs, for a soft obstacle such as another companion standing there. Zero by
     * default. A positive penalty is also a column a straight-line shortcut must not cut through.
     */
    default double penalty(int x, int y, int z) {
        return 0.0;
    }
}
