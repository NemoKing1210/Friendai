package dev.friendai.features.mining.minecraft.task;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.mining.excavation.ExcavationGeometry;
import dev.friendai.features.mining.excavation.ExcavationProgress;
import dev.friendai.features.mining.excavation.ExcavationSpec;
import dev.friendai.task.Task;
import dev.friendai.task.TaskState;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ExcavationCheckpointsTest {
    @Test
    void roundTripKeepsABlockFilter() {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        ExcavationSpec spec = ExcavationSpec.of(
                        ExcavationGeometry.box(0, 0, 0, 2, 1, 1).orElseThrow(),
                        5,
                        null,
                        0,
                        true,
                        false,
                        false,
                        true,
                        0,
                        "minecraft:stone",
                        java.util.List.of("minecraft:dirt"))
                .orElseThrow();
        ExcavateTask task = new ExcavateTask(spec, 1, progress(1, 1, "minecraft:cobblestone", 2), 1);

        Optional<Task> restored = ExcavationCheckpoints.excavate(new TaskState("excavate", task.saveData()), null);

        assertTrue(restored.isPresent());
        ExcavateTask resumed = (ExcavateTask) restored.get();
        assertEquals("minecraft:stone", resumed.spec().block());
        assertEquals(java.util.List.of("minecraft:dirt"), resumed.spec().exclude());
    }

    @Test
    void roundTripKeepsTheRegionIndexAndCounters() {
        ExcavationSpec spec = ExcavationSpec.of(
                        ExcavationGeometry.box(0, 0, 0, 2, 1, 1).orElseThrow(), 5, null, 0, true, false, false, true, 0)
                .orElseThrow();
        ExcavateTask task = new ExcavateTask(spec, 3, progress(2, 1, "minecraft:cobblestone", 4), 2);

        String data = task.saveData();
        Optional<Task> restored = ExcavationCheckpoints.excavate(new TaskState("excavate", data), null);

        assertTrue(restored.isPresent());
        ExcavateTask resumed = (ExcavateTask) restored.get();
        assertEquals(5, resumed.spec().count());
        assertEquals(3, resumed.nextIndex());
        assertEquals(2, resumed.progress().broken());
        assertEquals(1, resumed.progress().skipped());
        assertEquals(4, resumed.progress().taken().get("minecraft:cobblestone"));
        assertEquals(2, resumed.fallbackDescents());
    }

    @Test
    void aPayloadFromBeforeTheDescentCounterReadsZeroDescents() {
        ExcavationSpec spec = ExcavationSpec.of(
                        ExcavationGeometry.box(0, 0, 0, 2, 1, 1).orElseThrow(), 5, null, 0, true, false, false, true, 0)
                .orElseThrow();
        ExcavateTask task = new ExcavateTask(spec, 1, progress(1, 0, "minecraft:cobblestone", 2), 3);
        String data = task.saveData();
        assertEquals(28, data.split("\\|", -1).length);
        String beforeTheCounter = data.substring(0, data.lastIndexOf('|'));
        assertEquals(27, beforeTheCounter.split("\\|", -1).length);

        Optional<Task> restored = ExcavationCheckpoints.excavate(new TaskState("excavate", beforeTheCounter), null);

        assertTrue(restored.isPresent());
        ExcavateTask resumed = (ExcavateTask) restored.get();
        assertEquals(1, resumed.nextIndex());
        assertEquals(1, resumed.progress().broken());
        assertEquals(2, resumed.progress().taken().get("minecraft:cobblestone"));
        assertEquals(0, resumed.fallbackDescents());
    }

    @Test
    void rejectsAnUnknownVersionOrMalformedPayload() {
        assertTrue(ExcavationCheckpoints.excavate(new TaskState("excavate", "v2|box"), null)
                .isEmpty());
        assertTrue(ExcavationCheckpoints.excavate(new TaskState("excavate", "v1|box"), null)
                .isEmpty());
        assertFalse(ExcavationCheckpoints.excavate(new TaskState("excavate", ""), null)
                .isPresent());
    }

    @Test
    void roundTripKeepsAFreshTaskWithNoProgress() {
        ExcavationSpec spec = ExcavationSpec.of(
                        ExcavationGeometry.box(0, 0, 0, 2, 1, 1).orElseThrow(), 5, null, 0, true, false, false, true, 0)
                .orElseThrow();
        ExcavateTask task = new ExcavateTask(spec);

        Optional<Task> restored = ExcavationCheckpoints.excavate(new TaskState("excavate", task.saveData()), null);

        assertTrue(restored.isPresent());
        ExcavateTask resumed = (ExcavateTask) restored.get();
        assertEquals(0, resumed.nextIndex());
        assertEquals(0, resumed.progress().broken());
        assertEquals(0, resumed.progress().skipped());
        assertTrue(resumed.progress().taken().isEmpty());
        assertEquals(0, resumed.fallbackDescents());
    }

    @Test
    void rejectsFieldCountsBesideTheTwoSupportedShapes() {
        ExcavationSpec spec = ExcavationSpec.of(
                        ExcavationGeometry.box(0, 0, 0, 2, 1, 1).orElseThrow(), 5, null, 0, true, false, false, true, 0)
                .orElseThrow();
        ExcavateTask task = new ExcavateTask(spec, 1, progress(1, 0, "minecraft:cobblestone", 2), 1);
        String[] fields = task.saveData().split("\\|", -1);
        assertEquals(28, fields.length);

        String twentySix = String.join("|", java.util.Arrays.copyOf(fields, 26));
        String twentyNine = String.join("|", fields) + "|0";

        assertTrue(ExcavationCheckpoints.excavate(new TaskState("excavate", twentySix), null)
                .isEmpty());
        assertTrue(ExcavationCheckpoints.excavate(new TaskState("excavate", twentyNine), null)
                .isEmpty());
    }

    @Test
    void rejectsGeometryAndTakenMapsOutsideTheSpecBounds() {
        ExcavationSpec spec = ExcavationSpec.of(
                        ExcavationGeometry.box(0, 0, 0, 2, 1, 1).orElseThrow(), 5, null, 0, true, false, false, true, 0)
                .orElseThrow();
        ExcavateTask task = new ExcavateTask(spec, 1, progress(1, 0, "minecraft:cobblestone", 2), 1);
        String[] fields = task.saveData().split("\\|", -1);

        String[] overlong = fields.clone();
        overlong[6] = "5000";
        assertTrue(
                ExcavationCheckpoints.excavate(new TaskState("excavate", String.join("|", overlong)), null)
                        .isEmpty(),
                "a box outside the validation bound is refused");

        String[] overlongY = fields.clone();
        overlongY[4] = "999999";
        assertTrue(
                ExcavationCheckpoints.excavate(new TaskState("excavate", String.join("|", overlongY)), null)
                        .isEmpty(),
                "a coordinate outside the world bound is refused");

        StringBuilder many = new StringBuilder();
        for (int i = 0; i < 65; i++) {
            if (i > 0) many.append(',');
            many.append("minecraft:item").append(i).append("=1");
        }
        String[] tooManyTaken = fields.clone();
        tooManyTaken[26] = many.toString();
        assertTrue(
                ExcavationCheckpoints.excavate(new TaskState("excavate", String.join("|", tooManyTaken)), null)
                        .isEmpty(),
                "a taken map over the bounded entry count is refused");

        assertTrue(
                ExcavationCheckpoints.excavate(new TaskState("excavate", task.saveData()), null)
                        .isPresent(),
                "the valid round trip still restores");
    }

    private static ExcavationProgress progress(int broken, int skipped, String item, int count) {
        ExcavationProgress progress = new ExcavationProgress();
        for (int i = 0; i < broken; i++) {
            progress.markBroken();
        }
        for (int i = 0; i < skipped; i++) {
            progress.markSkipped("protected");
        }
        progress.addTaken(item, count);
        return progress;
    }
}
