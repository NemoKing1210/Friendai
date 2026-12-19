package dev.friendai.features.construction.foundation;

import dev.friendai.foundation.spatial.Pos;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Pure grading plan for one foundation rectangle: cells to clear, fill and place, plus typed refusals. */
public record FoundationPlan(
        FoundationSpec spec, List<Pos> toClear, List<Pos> toFill, List<Pos> toPlace, List<FoundationRefusal> refusals) {
    public FoundationPlan {
        Objects.requireNonNull(spec, "spec");
        toClear = List.copyOf(toClear);
        toFill = List.copyOf(toFill);
        toPlace = List.copyOf(toPlace);
        refusals = List.copyOf(refusals);
    }

    public boolean feasible() {
        return refusals.isEmpty();
    }

    /** Bounded material cost: every filled support cell and every top-layer cell uses one block. */
    public int materialCount() {
        return toFill.size() + toPlace.size();
    }

    public static FoundationPlan plan(FoundationSpec spec, List<FoundationProbe> probes) {
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(probes, "probes");
        if (probes.size() != spec.cellCount()) {
            throw new IllegalArgumentException(
                    "foundation needs " + spec.cellCount() + " columns, got " + probes.size());
        }
        Map<Long, FoundationProbe> grid = new HashMap<>();
        for (FoundationProbe probe : probes) {
            Objects.requireNonNull(probe, "probe");
            if (probe.x() < 0 || probe.x() >= spec.width() || probe.z() < 0 || probe.z() >= spec.depth()) {
                throw new IllegalArgumentException("foundation column outside the rectangle: " + probe);
            }
            long key = ((long) probe.z() << 32) | (probe.x() & 0xffffffffL);
            if (grid.put(key, probe) != null) {
                throw new IllegalArgumentException("duplicate foundation column: " + probe.x() + "," + probe.z());
            }
        }
        List<Pos> clear = new ArrayList<>();
        List<Pos> fill = new ArrayList<>();
        List<Pos> place = new ArrayList<>();
        List<FoundationRefusal> refusals = new ArrayList<>();
        int topY = spec.origin().y();
        int maxGrade = spec.maxGradeDepth();
        List<FoundationProbe> ordered = new ArrayList<>(grid.values());
        ordered.sort(Comparator.comparingInt(FoundationProbe::z).thenComparingInt(FoundationProbe::x));
        for (FoundationProbe probe : ordered) {
            int worldX = spec.origin().x() + probe.x();
            int worldZ = spec.origin().z() + probe.z();
            Pos target = new Pos(worldX, topY, worldZ);
            if (probe.satisfied()) {
                continue;
            }
            if (probe.unloaded()) {
                refusals.add(new FoundationRefusal.Unloaded(target));
                continue;
            }
            if (probe.protectedCell()) {
                refusals.add(new FoundationRefusal.Protected(target));
                continue;
            }
            if (probe.owned()) {
                refusals.add(new FoundationRefusal.PlacedBlock(target, probe.blockId()));
                continue;
            }
            if (probe.foreign()) {
                refusals.add(new FoundationRefusal.ForeignBlock(target, probe.blockId()));
                continue;
            }
            if (probe.fluidTopY() != FoundationProbe.NO_FLUID && probe.fluidTopY() > topY) {
                refusals.add(new FoundationRefusal.WaterAbove(target, probe.fluidTopY()));
                continue;
            }
            int delta = probe.terrainTopY() - topY;
            if (delta > 0) {
                refusals.add(new FoundationRefusal.HighSlope(target, delta, maxGrade));
                continue;
            }
            int drop = -delta;
            if (drop > maxGrade) {
                boolean fluidAtOrAbove = probe.fluidTopY() != FoundationProbe.NO_FLUID && probe.fluidTopY() >= topY;
                refusals.add(
                        fluidAtOrAbove
                                ? new FoundationRefusal.Flooding(target)
                                : new FoundationRefusal.HighSlope(target, delta, maxGrade));
                continue;
            }
            if (delta == 0) {
                clear.add(target);
                place.add(target);
            } else {
                for (int y = probe.terrainTopY() + 1; y < topY; y++) {
                    fill.add(new Pos(worldX, y, worldZ));
                }
                place.add(target);
            }
        }
        return new FoundationPlan(spec, clear, fill, place, refusals);
    }

    public String describe() {
        if (!feasible()) {
            return refusals.stream()
                    .map(FoundationRefusal::describe)
                    .reduce((a, b) -> a + "; " + b)
                    .orElse("");
        }
        return "foundation " + spec.width() + "x" + spec.depth() + " "
                + spec.material().key() + " at "
                + spec.origin().x() + " " + spec.origin().y() + " "
                + spec.origin().z() + ": clear "
                + toClear.size() + ", fill " + toFill.size() + ", place " + toPlace.size() + ", material "
                + materialCount();
    }
}
