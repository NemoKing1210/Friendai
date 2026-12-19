package dev.friendai.features.construction.minecraft.build;

import dev.friendai.features.construction.board.BuildSiteBoardState;
import dev.friendai.foundation.spatial.Pos;
import java.util.List;
import net.minecraft.core.BlockPos;

/** Server-built view of one active build site board: identity, positions, state and material rows. */
public record BuildSiteBoard(
        String buildId,
        String blueprintName,
        Pos origin,
        String dimension,
        BlockPos boardPos,
        BlockPos chestPos,
        BuildSiteBoardState state,
        Status status,
        List<BuildSiteChest.Row> rows) {
    public enum Status {
        RUNNING,
        PAUSED,
        CANCEL_ARMED
    }

    public BuildSiteBoard {
        rows = List.copyOf(rows);
    }
}
