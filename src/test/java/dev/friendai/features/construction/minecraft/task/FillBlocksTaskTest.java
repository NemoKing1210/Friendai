package dev.friendai.features.construction.minecraft.task;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.inventory.minecraft.tool.ToolContract;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

class FillBlocksTaskTest {
    @Test
    void fillAndHollowModesProduceTheExpectedCells() {
        ToolContract.Box box = new ToolContract.Box(0, 0, 0, 2, 2, 2);
        assertEquals(27, FillBlocksTask.cells(box, FillBlocksTask.Mode.FILL).size());
        var shell = FillBlocksTask.cells(box, FillBlocksTask.Mode.HOLLOW);
        assertEquals(26, shell.size());
        assertFalse(shell.contains(new BlockPos(1, 1, 1)), "the hollow interior is untouched");
        assertTrue(shell.contains(new BlockPos(0, 0, 0)));
        assertTrue(shell.contains(new BlockPos(2, 2, 2)));
    }
}
