package dev.friendai.features.construction.base;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.spatial.Pos;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class BasePlannerTest {
    private static final class FlatTerrain implements BasePlanner.Terrain {
        final List<Pos> protectedCells = new ArrayList<>();
        final List<Pos> occupiedCells = new ArrayList<>();
        final List<Pos> waterCells = new ArrayList<>();
        boolean loaded = true;

        @Override
        public boolean loaded(Pos pos) {
            return loaded;
        }

        @Override
        public int surfaceY(int x, int z) {
            return 64;
        }

        @Override
        public boolean water(Pos pos) {
            return waterCells.contains(pos);
        }

        @Override
        public boolean protectedAt(Pos pos) {
            return protectedCells.contains(pos);
        }

        @Override
        public boolean occupied(Pos pos) {
            return occupiedCells.contains(pos);
        }
    }

    private static BasePlanner.Request request() {
        return new BasePlanner.Request(
                "Riverside",
                "minecraft:overworld",
                new Pos(0, 64, 0),
                8,
                2,
                8,
                "oak",
                "oak_stairs",
                "oak_log",
                true,
                true,
                true,
                List.of());
    }

    @Test
    void plansFurnishedHomeFarmMineAndConnectedRoads() {
        FlatTerrain terrain = new FlatTerrain();
        terrain.waterCells.add(new Pos(10, 64, 10));
        BasePlanner.Result result = BasePlanner.plan(request(), terrain);
        assertTrue(result.ok(), result.errors().toString());
        BasePlan plan = result.plan();
        assertEquals(3, plan.facilities().size(), plan.facilities().toString());
        assertTrue(plan.facility(BasePlan.FacilityKind.HOME).isPresent());
        assertTrue(plan.facility(BasePlan.FacilityKind.FARM).isPresent());
        assertTrue(plan.facility(BasePlan.FacilityKind.MINE).isPresent());
        assertEquals(2, plan.corridors().size(), plan.corridors().toString());
        assertTrue(BasePlanner.validate(plan, terrain).isEmpty(), plan.toString());

        Map<String, Integer> materials = BaseStages.materials(plan, state -> true);
        assertTrue(materials.getOrDefault("minecraft:red_bed", 0) >= 2, materials.toString());
        assertTrue(materials.getOrDefault("minecraft:chest", 0) >= 1, materials.toString());
        assertTrue(materials.getOrDefault("minecraft:crafting_table", 0) >= 1, materials.toString());
        assertTrue(materials.getOrDefault("minecraft:farmland", 0) >= 1, materials.toString());
        assertTrue(materials.getOrDefault("minecraft:stone_bricks", 0) >= 1, materials.toString());
    }

    @Test
    void rejectsOverlappingFootprintsBlockedEntrancesDisconnectedRoadsAndTinyRooms() {
        FlatTerrain terrain = new FlatTerrain();
        BasePlan.Facility home = new BasePlan.Facility(
                "home",
                BasePlan.FacilityKind.HOME,
                new Pos(0, 64, 0),
                7,
                7,
                6,
                "south",
                BasePlan.Stage.PLANNED,
                "house",
                "");
        BasePlan.Facility farm = new BasePlan.Facility(
                "farm",
                BasePlan.FacilityKind.FARM,
                new Pos(3, 64, 3),
                5,
                5,
                2,
                "south",
                BasePlan.Stage.PLANNED,
                "farm",
                "");
        BasePlan overlap = new BasePlan(
                0,
                "bad",
                "minecraft:overworld",
                new Pos(0, 64, 0),
                20,
                2,
                8,
                "oak",
                "oak_stairs",
                "oak_log",
                List.of(home, farm),
                List.of(),
                0);
        assertTrue(BasePlanner.validate(overlap, terrain).stream().anyMatch(e -> e.contains("overlap")));

        BasePlan.Facility tiny = new BasePlan.Facility(
                "tiny",
                BasePlan.FacilityKind.HOME,
                new Pos(0, 64, 0),
                3,
                3,
                4,
                "south",
                BasePlan.Stage.PLANNED,
                "house",
                "");
        BasePlan tooSmall = new BasePlan(
                0,
                "bad",
                "minecraft:overworld",
                new Pos(0, 64, 0),
                20,
                2,
                8,
                "oak",
                "oak_stairs",
                "oak_log",
                List.of(tiny),
                List.of(),
                0);
        assertTrue(BasePlanner.validate(tooSmall, terrain).stream().anyMatch(e -> e.contains("cannot fit")));

        BasePlan.Facility alone = new BasePlan.Facility(
                "home",
                BasePlan.FacilityKind.HOME,
                new Pos(0, 64, 0),
                7,
                7,
                6,
                "south",
                BasePlan.Stage.PLANNED,
                "house",
                "");
        BasePlan blocked = new BasePlan(
                0,
                "bad",
                "minecraft:overworld",
                new Pos(0, 64, 0),
                20,
                2,
                8,
                "oak",
                "oak_stairs",
                "oak_log",
                List.of(alone),
                List.of(),
                0);
        terrain.protectedCells.add(alone.entranceApproach());
        assertTrue(BasePlanner.validate(blocked, terrain).stream().anyMatch(e -> e.contains("blocked entrance")));
        terrain.protectedCells.clear();

        BasePlan disconnected = new BasePlan(
                0,
                "bad",
                "minecraft:overworld",
                new Pos(0, 64, 0),
                20,
                2,
                8,
                "oak",
                "oak_stairs",
                "oak_log",
                List.of(alone),
                List.of(new BasePlan.Corridor(
                        "far road", new Pos(15, 64, 15), new Pos(18, 64, 18), 2, BasePlan.Stage.PLANNED)),
                0);
        assertTrue(BasePlanner.validate(disconnected, terrain).stream().anyMatch(e -> e.contains("disconnected")));
    }

    @Test
    void rejectsAProtectedOrUnloadedTerritory() {
        FlatTerrain terrain = new FlatTerrain();
        terrain.protectedCells.add(new Pos(0, 64, 0));
        BasePlanner.Result protectedResult = BasePlanner.plan(request(), terrain);
        assertTrue(protectedResult.ok(), protectedResult.errors().toString());
        assertFalse(
                protectedResult.plan().facilities().stream().anyMatch(f -> f.contains(new Pos(0, 64, 0))),
                "a protected center must not be built over");
        for (int x = -12; x <= 12; x++) {
            for (int z = -12; z <= 12; z++) {
                terrain.protectedCells.add(new Pos(x, 64, z));
            }
        }
        assertFalse(BasePlanner.plan(request(), terrain).ok(), "a fully protected territory is refused");

        FlatTerrain unloaded = new FlatTerrain();
        unloaded.loaded = false;
        BasePlanner.Result unloadedResult = BasePlanner.plan(request(), unloaded);
        assertFalse(unloadedResult.ok());
        assertTrue(unloadedResult.errors().getFirst().contains("not fully loaded"));
    }

    @Test
    void offersASecondLayoutWhenWaterAndWalkingTradeOff() {
        FlatTerrain terrain = new FlatTerrain();
        terrain.waterCells.add(new Pos(10, 64, 10));
        List<BasePlanner.Option> options = BasePlanner.planOptions(request(), terrain);
        assertEquals(2, options.size(), "water access and shorter walk are materially different options");
        assertTrue(options.getFirst().priority().contains("water"), options.toString());
        assertTrue(options.get(1).priority().contains("walk"), options.toString());
        assertTrue(
                options.getFirst().walkingDistance() >= options.get(1).walkingDistance(),
                "the water option is not a shorter walk: " + options);
        assertFalse(
                options.getFirst()
                        .plan()
                        .facility(BasePlan.FacilityKind.FARM)
                        .orElseThrow()
                        .anchor()
                        .equals(options.get(1)
                                .plan()
                                .facility(BasePlan.FacilityKind.FARM)
                                .orElseThrow()
                                .anchor()),
                "the two options place the farm differently");

        FlatTerrain dry = new FlatTerrain();
        List<BasePlanner.Option> single = BasePlanner.planOptions(request(), dry);
        assertEquals(1, single.size(), "a single viable layout produces one option");
    }

    @Test
    void comparesAnUphillNearFarmWithAFartherWaterFarm() {
        BasePlanner.Terrain uphill = new BasePlanner.Terrain() {
            @Override
            public boolean loaded(Pos pos) {
                return true;
            }

            @Override
            public int surfaceY(int x, int z) {
                return 64 + (x > 0 ? 2 : 0);
            }

            @Override
            public boolean water(Pos pos) {
                return pos.x() == 10 && pos.z() == 10;
            }

            @Override
            public boolean protectedAt(Pos pos) {
                return false;
            }

            @Override
            public boolean occupied(Pos pos) {
                return false;
            }
        };
        List<BasePlanner.Option> options = BasePlanner.planOptions(request(), uphill);
        assertEquals(2, options.size(), options.toString());
        assertTrue(options.getFirst().walkingDistance() >= options.get(1).walkingDistance(), options.toString());
        assertTrue(options.getFirst().terrainWork() >= 0 && options.get(1).terrainWork() >= 0, options.toString());
        assertTrue(options.getFirst().priority().contains("water"), options.toString());
        assertTrue(options.get(1).priority().contains("walk"), options.toString());
    }

    @Test
    void reusesAnExistingFacilityAndAvoidsAProtectedPlotAndWater() {
        FlatTerrain terrain = new FlatTerrain();
        terrain.waterCells.add(new Pos(10, 64, 10));
        terrain.protectedCells.add(new Pos(5, 64, 5));
        BasePlan.Facility existingHome = new BasePlan.Facility(
                "old home",
                BasePlan.FacilityKind.HOME,
                new Pos(-3, 64, -3),
                5,
                5,
                5,
                "south",
                BasePlan.Stage.VERIFIED,
                "house",
                "already built");
        BasePlanner.Request request = new BasePlanner.Request(
                "Riverside",
                "minecraft:overworld",
                new Pos(0, 64, 0),
                12,
                2,
                8,
                "oak",
                "oak_stairs",
                "oak_log",
                true,
                true,
                true,
                List.of(existingHome));
        BasePlanner.Result result = BasePlanner.plan(request, terrain);
        assertTrue(result.ok(), result.errors().toString());
        BasePlan plan = result.plan();
        assertEquals(
                "old home",
                plan.facility(BasePlan.FacilityKind.HOME).orElseThrow().name(),
                "the existing usable home is reused instead of duplicated");
        assertTrue(
                plan.facilities().stream().noneMatch(f -> f.contains(new Pos(5, 64, 5))),
                "the protected plot is not built over");
        assertTrue(plan.facility(BasePlan.FacilityKind.FARM).isPresent());
        assertTrue(plan.facility(BasePlan.FacilityKind.MINE).isPresent());
    }

    @Test
    void revisingTheFarmKeepsTheApprovedHomeAndStyle() {
        BasePlanner.Result result = BasePlanner.plan(request(), new FlatTerrain());
        assertTrue(result.ok(), result.errors().toString());
        BasePlan plan = result.plan();
        BasePlan.Facility home = plan.facility(BasePlan.FacilityKind.HOME).orElseThrow();
        BasePlan.Facility farm = plan.facility(BasePlan.FacilityKind.FARM).orElseThrow();
        BasePlan revised = plan.withFacility(farm.withAnchor(farm.anchor().offset(2, 0, 0)));
        assertEquals(home, revised.facility(BasePlan.FacilityKind.HOME).orElseThrow(), "the approved home stays");
        assertEquals(plan.wood(), revised.wood(), "the base wood style stays");
        assertEquals(plan.roof(), revised.roof(), "the base roof style stays");
        assertEquals(plan.trim(), revised.trim(), "the base trim style stays");
        assertEquals(
                farm.anchor().offset(2, 0, 0),
                revised.facility(BasePlan.FacilityKind.FARM).orElseThrow().anchor(),
                "only the farm site moves");
    }

    @Test
    void stagesPutTheUsableShelterFirstAndResumeTheNextStage() {
        BasePlanner.Result result = BasePlanner.plan(request(), new FlatTerrain());
        assertTrue(result.ok(), result.errors().toString());
        BasePlan plan = result.plan();
        List<BaseStages.StageGroup> groups = BaseStages.groups(plan);
        assertEquals(
                List.of(1, 2, 3, 4),
                groups.stream().map(BaseStages.StageGroup::number).toList());
        assertEquals(1, BaseStages.nextStage(plan));
        Map<String, Integer> first = BaseStages.stageMaterials(plan, 1, state -> true);
        assertTrue(first.getOrDefault("minecraft:red_bed", 0) >= 2, first.toString());
        assertTrue(first.getOrDefault("minecraft:chest", 0) >= 1, first.toString());
        assertTrue(first.getOrDefault("minecraft:crafting_table", 0) >= 1, first.toString());
        assertFalse(first.containsKey("minecraft:farmland"), first.toString());

        BasePlan firstDone = plan.withStage(1, BasePlan.Stage.VERIFIED);
        assertEquals(2, BaseStages.nextStage(firstDone));
        BasePlan secondDone = firstDone.withStage(2, BasePlan.Stage.VERIFIED);
        assertEquals(3, BaseStages.nextStage(secondDone));
        BasePlan thirdDone = secondDone.withStage(3, BasePlan.Stage.VERIFIED);
        assertEquals(4, BaseStages.nextStage(thirdDone));
        assertEquals(0, BaseStages.nextStage(thirdDone.withStage(4, BasePlan.Stage.VERIFIED)));
    }
}
