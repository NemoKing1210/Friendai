package dev.friendai.features.construction.minecraft.task;

import dev.friendai.features.construction.blueprint.BlockSpec;
import dev.friendai.features.construction.blueprint.Blueprint;
import dev.friendai.features.construction.foundation.FoundationPlan;
import dev.friendai.features.construction.foundation.FoundationRefusal;
import dev.friendai.features.construction.foundation.FoundationSpec;
import dev.friendai.features.places.PlaceCandidate;
import dev.friendai.foundation.places.PlaceKind;
import dev.friendai.foundation.places.PlaceSource;
import dev.friendai.foundation.spatial.Pos;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Prepares a flat rectangular foundation: clears natural cover, grades shallow dips up to the spec limit and
 * places the requested top layer. The pure {@link FoundationPlan} decides the cells and refusals; execution reuses
 * the ordinary build engine and its queue, material supply, protection and checkpoint rules.
 */
public final class FoundationTask implements Task {
    public static final String TYPE = "prepare_foundation";

    private final FoundationSpec spec;
    private final boolean gather;
    private final BuildTask.ObtainFactory obtainFactory;
    private BuildTask inner;
    private FoundationSurvey.Survey survey;
    private boolean checked;
    private String summary = "";
    private String dimension = "";

    public FoundationTask(FoundationSpec spec) {
        this(spec, true, BuildTask.ObtainFactory.UNAVAILABLE);
    }

    public FoundationTask(FoundationSpec spec, boolean gather, BuildTask.ObtainFactory obtainFactory) {
        this.spec = Objects.requireNonNull(spec, "spec");
        this.gather = gather;
        this.obtainFactory = obtainFactory == null ? BuildTask.ObtainFactory.UNAVAILABLE : obtainFactory;
    }

    public FoundationSpec spec() {
        return spec;
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public boolean hasTimeout() {
        return false;
    }

    @Override
    public void start(TaskContext c) {
        dimension = c.level().dimension().identifier().toString();
    }

    @Override
    public TaskStatus tick(TaskContext c) {
        if (!checked) {
            if (survey == null) {
                survey = FoundationSurvey.start(c.level(), spec, c.companion(), c.placedService());
            }
            survey.step(FoundationSurvey.COLUMNS_PER_TICK);
            if (!survey.done()) {
                return TaskStatus.RUNNING;
            }
            checked = true;
            FoundationPlan plan = survey.finish();
            if (!plan.feasible()) {
                summary = plan.refusals().stream()
                        .map(FoundationRefusal::describe)
                        .collect(Collectors.joining("; "));
                return TaskStatus.FAILED;
            }
            if (plan.toClear().isEmpty()
                    && plan.toFill().isEmpty()
                    && plan.toPlace().isEmpty()) {
                summary = prepared();
                return TaskStatus.SUCCESS;
            }
            inner = buildTask();
            inner.start(c);
            return TaskStatus.RUNNING;
        }
        if (inner == null) {
            return TaskStatus.SUCCESS;
        }
        TaskStatus status = inner.tick(c);
        if (status == TaskStatus.RUNNING) {
            return status;
        }
        String childSummary = inner.resultSummary();
        inner.stop(c);
        inner = null;
        if (status == TaskStatus.FAILED) {
            summary = childSummary;
            return TaskStatus.FAILED;
        }
        summary = prepared();
        return status;
    }

    private BuildTask buildTask() {
        int maxGrade = spec.maxGradeDepth();
        List<BlockSpec> cells = new ArrayList<>(spec.cellCount() * (maxGrade + 1));
        for (int z = 0; z < spec.depth(); z++) {
            for (int x = 0; x < spec.width(); x++) {
                cells.add(new BlockSpec(x, 0, z, spec.material().blockId()));
                for (int y = 1; y <= maxGrade; y++) {
                    cells.add(new BlockSpec(x, y, z, "minecraft:air"));
                }
            }
        }
        Blueprint top = new Blueprint("foundation", spec.width(), maxGrade + 1, spec.depth(), cells);
        BlockPos origin =
                new BlockPos(spec.origin().x(), spec.origin().y(), spec.origin().z());
        BlockState fill = FoundationSurvey.wantedState(spec);
        return BuildTask.forFoundation(top, origin, gather, obtainFactory, fill);
    }

    private String prepared() {
        Pos origin = spec.origin();
        return "prepared a " + spec.width() + "x" + spec.depth() + " "
                + spec.material().key() + " foundation at " + origin.x() + " " + origin.y() + " " + origin.z();
    }

    @Override
    public void stop(TaskContext c) {
        if (inner != null) {
            inner.stop(c);
            inner = null;
        }
    }

    @Override
    public String saveData() {
        Pos o = spec.origin();
        return o.x() + "," + o.y() + "," + o.z() + "," + spec.width() + "," + spec.depth() + ","
                + spec.material().key() + "," + gather + "," + spec.maxGradeDepth();
    }

    @Override
    public String describe() {
        return "preparing a " + spec.width() + "x" + spec.depth() + " "
                + spec.material().key() + " foundation at " + spec.origin().x() + " "
                + spec.origin().y() + " " + spec.origin().z();
    }

    @Override
    public String resultSummary() {
        return summary;
    }

    @Override
    public List<dev.friendai.debug.DebugTarget> debugTargets() {
        return inner == null ? List.of() : inner.debugTargets();
    }

    @Override
    public List<BlockPos> workClaims() {
        return inner == null ? Task.super.workClaims() : inner.workClaims();
    }

    @Override
    public String debugStatus() {
        return inner == null ? debugStatusText() : inner.debugStatus();
    }

    private String debugStatusText() {
        return checked ? "foundation checked" : "checking foundation " + spec.cellCount();
    }

    @Override
    public PlaceCandidate placeCandidate() {
        if (dimension.isBlank()) {
            return null;
        }
        int radius = Math.clamp(Math.max(spec.width(), spec.depth()) / 2 + 1, 1, 16);
        Pos origin = spec.origin();
        return new PlaceCandidate(
                PlaceKind.HOUSE,
                "foundation",
                "foundation",
                dimension,
                new Pos(origin.x(), origin.y(), origin.z()),
                radius,
                PlaceSource.BUILD,
                spec.maxGradeDepth() + 1,
                2);
    }
}
