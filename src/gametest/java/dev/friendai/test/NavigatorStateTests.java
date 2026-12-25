package dev.friendai.test;

import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.FriendaiEntities;
import dev.friendai.execution.log.TaskLogEvent;
import dev.friendai.foundation.diagnostics.LogEventData;
import dev.friendai.foundation.diagnostics.LogEvents;
import dev.friendai.foundation.spatial.GoalPoint;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.server.execution.TaskEventSink;
import dev.friendai.task.Task;
import dev.friendai.task.TaskContext;
import dev.friendai.task.TaskStatus;
import dev.friendai.world.movement.Navigator;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * The navigator's own state machine, driven directly so one case costs a few ticks: a new goal that is already reached,
 * and a route that was stopped on purpose. Both used to be masked by the executor of the previous route.
 */
public class NavigatorStateTests {

    /** A companion whose pathing may not leave the platform that starts at {@code base}. */
    private static CompanionEntity platformWalker(GameTestHelper h, int base, int x, int z) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, x, base + 1, z);
        c.setPathBounds(
                new AABB(h.absoluteVec(new Vec3(-1, base - 1, -1)), h.absoluteVec(new Vec3(17, base + 12, 17))));
        return c;
    }

    private static CompanionEntity walker(GameTestHelper h, float x, float y, float z) {
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, x, y, z);
        // Several GameTests share one world: the search and the walk must stay inside this structure. The box is
        // relative to the planted platform, not to the structure floor, because these tests build at a raised Y.
        c.setPathBounds(new AABB(h.absoluteVec(new Vec3(-2, y - 3.0, -2)), h.absoluteVec(new Vec3(18, y + 12.0, 18))));
        return c;
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void aReachedNewGoalEndsNavigationWithoutWalkingTheOldRoute(GameTestHelper h) {
        GameTestSupport.platformAt(h, 300, 16);
        CompanionEntity c = walker(h, 2, 301, 2);
        TaskContext context = new TaskContext(c, h.getLevel());
        Navigator navigator = new Navigator(context, true);
        Vec3 far = h.absoluteVec(new Vec3(12.5, 301, 12.5));
        navigator.setGoal(new GoalPoint(far.x, far.y, far.z, 1.0, 2.0));

        boolean[] reaimed = {false};
        int[] ticksSinceReaim = {0};
        h.succeedWhen(() -> {
            navigator.tick(context);
            if (!reaimed[0]) {
                h.assertTrue(
                        navigator.plan() != null,
                        "wait for the first route: " + navigator.state() + " " + navigator.lastSearch());
                // The body already stands inside the new goal, so the search can answer it at once with an empty
                // route. Walking the old route to its end first is the defect this pins.
                navigator.setGoal(new GoalPoint(c.getX(), c.getY(), c.getZ(), 1.0, 2.0));
                reaimed[0] = true;
                navigator.tick(context);
            }
            ticksSinceReaim[0]++;
            String state = navigator.state().name();
            h.assertTrue(
                    ticksSinceReaim[0] <= 6,
                    "a goal the body already stands in must not wait for the old route: still " + state + " after "
                            + ticksSinceReaim[0] + " ticks " + navigator.lastSearch());
            h.assertTrue(
                    "ARRIVED".equals(state),
                    "a goal the body already stands in must arrive at once, not finish the old route: " + state + " "
                            + navigator.lastSearch());
            h.assertTrue(navigator.plan() == null, "the abandoned route must not keep driving the body");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aStoppedNavigatorParksWithoutSearching(GameTestHelper h) {
        GameTestSupport.platformAt(h, 305, 16);
        CompanionEntity c = walker(h, 2, 306, 2);
        TaskContext context = new TaskContext(c, h.getLevel());
        Navigator navigator = new Navigator(context, true);
        Vec3 far = h.absoluteVec(new Vec3(12.5, 306, 12.5));
        navigator.setGoal(new GoalPoint(far.x, far.y, far.z, 1.0, 2.0));

        boolean[] stopped = {false};
        String[] stateAfterStop = {""};
        h.succeedWhen(() -> {
            navigator.tick(context);
            if (!stopped[0]) {
                h.assertTrue(
                        navigator.plan() != null,
                        "wait for the route: " + navigator.state() + " " + navigator.lastSearch());
                navigator.stop(context);
                stateAfterStop[0] = navigator.state().name();
                stopped[0] = true;
            }
            h.assertTrue(
                    "SEARCHING".equals(stateAfterStop[0]),
                    "a stopped navigator must not claim to be moving: " + stateAfterStop[0]);
            h.assertFalse(navigator.searching(), "a stopped navigator must not start a search");
            h.assertTrue(navigator.plan() == null, "a stopped navigator must not walk a route");
            h.assertFalse(c.pathing(), "a stopped navigator must leave pathing off");
            // The same goal must still wake a parked navigator: stop() leaves the state at SEARCHING, which must
            // not look like a search already in progress.
            navigator.setGoal(new GoalPoint(far.x, far.y, far.z, 1.0, 2.0));
            h.assertTrue(navigator.searching(), "a new goal must restart a stopped navigator");
        });
    }

    /**
     * Two companions searching in the same server tick share one slice: neither may spend the whole per-tick
     * allowance on its own route, and both keep making progress until each has its route.
     */
    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void twoCompanionsSearchOnOneSharedTickSlice(GameTestHelper h) {
        GameTestSupport.platformAt(h, 300, 16);
        CompanionEntity first = platformWalker(h, 300, 2, 2);
        CompanionEntity second = platformWalker(h, 300, 2, 12);
        TaskContext firstContext = new TaskContext(first, h.getLevel());
        TaskContext secondContext = new TaskContext(second, h.getLevel());
        Navigator firstNavigator = new Navigator(firstContext, true);
        Navigator secondNavigator = new Navigator(secondContext, true);
        Vec3 firstGoal = h.absoluteVec(new Vec3(11.5, 301, 2.5));
        Vec3 secondGoal = h.absoluteVec(new Vec3(11.5, 301, 12.5));
        firstNavigator.setGoal(new GoalPoint(firstGoal.x, firstGoal.y, firstGoal.z, 1.0, 2.0));
        secondNavigator.setGoal(new GoalPoint(secondGoal.x, secondGoal.y, secondGoal.z, 1.0, 2.0));

        boolean[] firstPlanned = {false};
        boolean[] secondPlanned = {false};
        java.util.concurrent.atomic.AtomicInteger tickCount = new java.util.concurrent.atomic.AtomicInteger();
        h.succeedWhen(() -> {
            tickCount.incrementAndGet();
            firstNavigator.tick(firstContext);
            secondNavigator.tick(secondContext);
            firstPlanned[0] |= firstNavigator.plan() != null || firstNavigator.state() == Navigator.State.ARRIVED;
            secondPlanned[0] |= secondNavigator.plan() != null || secondNavigator.state() == Navigator.State.ARRIVED;
            // A shared slice that starved one search would show up as a companion that never got a route at all.
            h.assertTrue(
                    firstPlanned[0] && secondPlanned[0],
                    "both companions must get a route from the shared slice at tick " + tickCount.get() + ": "
                            + firstNavigator.state() + "/" + secondNavigator.state() + " ["
                            + firstNavigator.lastSearch() + "] | [" + secondNavigator.lastSearch() + "]");
            h.assertTrue(
                    firstNavigator.state() == Navigator.State.ARRIVED
                            && secondNavigator.state() == Navigator.State.ARRIVED,
                    "both shared companions must arrive: " + firstNavigator.state() + "/" + secondNavigator.state()
                            + " " + firstNavigator.lastSearch() + " | " + secondNavigator.lastSearch());
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void startsARouteAfterLanding(GameTestHelper h) {
        int floor = 290;
        GameTestSupport.platformAt(h, floor, 16);
        CompanionEntity companion = walker(h, 2, floor + 1, 8);
        Vec3 airborne = h.absoluteVec(new Vec3(2, floor + 12, 8));
        companion.teleportTo(airborne.x, airborne.y, airborne.z);
        Vec3 goal = h.absoluteVec(new Vec3(12.5, floor + 1, 8.5));
        TaskContext context = new TaskContext(companion, h.getLevel());
        Navigator navigator = new Navigator(context, false);
        navigator.setGoal(new GoalPoint(goal.x, goal.y, goal.z, 0.5, 0.5));

        h.succeedWhen(() -> {
            Navigator.State state = navigator.tick(context);
            h.assertTrue(state == Navigator.State.ARRIVED, "navigation: " + state + " " + navigator.lastSearch());
            h.assertTrue(companion.position().distanceTo(goal) <= 1.0, "arrived away from the goal");
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 400)
    public void aDirectlyDrivenRouteStillSprintsIntoALeap(GameTestHelper h) {
        int base = 240;
        GameTestSupport.platformAt(h, base, 16);
        // A two-block trench across the whole platform: the jump is the only way over, and it needs a run-up.
        for (int z = 0; z < 16; z++) {
            for (int y = base - 4; y <= base; y++) {
                h.setBlock(new BlockPos(8, y, z), Blocks.AIR);
                h.setBlock(new BlockPos(9, y, z), Blocks.AIR);
            }
        }
        CompanionEntity c = walker(h, 2, base + 1, 8);
        TaskContext context = new TaskContext(c, h.getLevel());
        Navigator navigator = new Navigator(context, true);
        Vec3 goal = h.absoluteVec(new Vec3(13.5, base + 1, 8.5));
        navigator.setGoal(new GoalPoint(goal.x, goal.y, goal.z, 1.0, 2.0));

        h.succeedWhen(() -> {
            navigator.tick(context);
            h.assertFalse(
                    navigator.state() == Navigator.State.UNREACHABLE,
                    "the gap must still be walkable: " + navigator.lastSearch());
            // Sprinting is what pays for the leap: a walking jump costs 0.05 exhaustion, a running one 0.2.
            h.assertTrue(
                    c.hunger().exhaustion() > 0.15f,
                    "a route driven by its own navigator must still sprint into the leap: " + navigator.state()
                            + " exhaustion " + c.hunger().exhaustion());
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void routeTelemetryMeasuresActualDistanceAndOutcome(GameTestHelper h) {
        GameTestSupport.platformAt(h, 310, 16);
        CompanionEntity c = walker(h, 2, 311, 8);
        TaskContext context = new TaskContext(c, h.getLevel());
        Navigator navigator = new Navigator(context, false);
        Vec3 goal = h.absoluteVec(new Vec3(12.5, 311, 8.5));
        navigator.setGoal(new GoalPoint(goal.x, goal.y, goal.z, 0.5, 0.5));

        h.succeedWhen(() -> {
            Navigator.State state = navigator.tick(context);
            h.assertTrue(state == Navigator.State.ARRIVED, "navigation: " + state + " " + navigator.lastSearch());
            h.assertTrue(navigator.routeAttempts() >= 1, "a found route must be counted as an attempt");
            h.assertTrue("found".equals(navigator.lastRouteOutcome()), "outcome=" + navigator.lastRouteOutcome());
            h.assertTrue(navigator.routeTravelled() >= 5.0, "moved=" + navigator.routeTravelled());
            h.assertTrue(navigator.routeTelemetry().contains("moved="), navigator.routeTelemetry());
            h.assertTrue(navigator.routeTelemetry().contains("left=0.0"), navigator.routeTelemetry());
        });
    }

    private static final class RouteLog implements TaskEventSink {
        final List<TaskLogEvent> events = new ArrayList<>();
        final List<String> debug = new ArrayList<>();

        List<TaskLogEvent> routeDecisions() {
            return events.stream()
                    .filter(event -> event.event().equals(LogEvents.RESOURCE_DECISION)
                            && "navigation_route".equals(event.facts().get("reason")))
                    .toList();
        }

        @Override
        public void onFinished(int id, String toolName, TaskStatus status, String summary) {}

        @Override
        public void onCancelled(int id, String toolName, String reason) {}

        @Override
        public void onDiagnostic(TaskLogEvent event) {
            events.add(event);
        }

        @Override
        public void onDebug(String text) {
            debug.add(text);
        }
    }

    private static final class RouteProbe implements Task {
        private final Vec3 target;
        private final boolean mayPlace;
        Navigator navigator;

        RouteProbe(Vec3 target, boolean mayPlace) {
            this.target = target;
            this.mayPlace = mayPlace;
        }

        @Override
        public String type() {
            return "go_to";
        }

        @Override
        public void start(TaskContext c) {
            navigator = new Navigator(c, mayPlace);
            navigator.setGoal(new GoalPoint(target.x, target.y, target.z, 0.5, 0.5));
        }

        @Override
        public TaskStatus tick(TaskContext c) {
            return switch (navigator.tick(c)) {
                case ARRIVED -> TaskStatus.SUCCESS;
                case UNREACHABLE -> TaskStatus.FAILED;
                default -> TaskStatus.RUNNING;
            };
        }

        @Override
        public void stop(TaskContext c) {
            if (navigator != null) navigator.stop(c);
        }

        @Override
        public String describe() {
            return "route probe";
        }

        @Override
        public String resultSummary() {
            return "route probe";
        }
    }

    private static ExecutionCoordinator runner(CompanionEntity c, RouteLog log) {
        ExecutionCoordinator runner = new ExecutionCoordinator(c, () -> 300, () -> false);
        runner.setEventSink(log);
        return runner;
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 300)
    public void aCleanFirstFoundRouteStaysOutOfTheDecisionLog(GameTestHelper h) {
        GameTestSupport.platformAt(h, 300, 16);
        CompanionEntity c = walker(h, 2, 301, 8);
        Vec3 goal = h.absoluteVec(new Vec3(12.5, 301, 8.5));
        RouteLog log = new RouteLog();
        ExecutionCoordinator runner = runner(c, log);
        RouteProbe probe = new RouteProbe(goal, false);
        runner.start(probe, "follow");

        h.succeedWhen(() -> {
            runner.tick();
            h.assertTrue(probe.navigator != null, "the route probe has not started");
            h.assertTrue(
                    probe.navigator.routeAttempts() >= 1,
                    "wait for a finished search: " + probe.navigator.lastSearch());
            h.assertTrue(
                    "found".equals(probe.navigator.lastRouteOutcome()),
                    "the route must be a clean FOUND: " + probe.navigator.lastSearch());
            h.assertTrue(
                    log.routeDecisions().isEmpty(),
                    "a clean first-attempt FOUND route must not emit an INFO decision: " + log.routeDecisions());
            h.assertTrue(
                    log.debug.stream().anyMatch(line -> line.contains("path ") && line.contains("FOUND")),
                    "the detailed debug line must still record the clean route: " + log.debug);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void aNoPathRouteStillReportsItsDecisionAtInfo(GameTestHelper h) {
        GameTestSupport.platformAt(h, 230, 16);
        CompanionEntity c = walker(h, 2, 231, 2);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                for (int y = 231; y <= 233; y++) {
                    h.setBlock(new BlockPos(2 + dx, y, 2 + dz), Blocks.BEDROCK);
                }
            }
        }
        Vec3 goal = h.absoluteVec(new Vec3(12.5, 231, 12.5));
        RouteLog log = new RouteLog();
        ExecutionCoordinator runner = runner(c, log);
        RouteProbe probe = new RouteProbe(goal, false);
        runner.start(probe, "follow");

        h.succeedWhen(() -> {
            runner.tick();
            List<TaskLogEvent> decisions = log.routeDecisions();
            h.assertTrue(!decisions.isEmpty(), "a no-path route must still report its decision: " + log.events);
            TaskLogEvent decision = decisions.getFirst();
            Map<String, String> data = LogEventData.build(decision.context(), decision.facts());
            h.assertTrue("no_path".equals(data.get("outcome")), "wrong outcome: " + data);
            h.assertTrue("navigation_route".equals(data.get("reason")), "reason dropped by the record bound: " + data);
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 200)
    public void blockedRouteReportsNoPathWithoutCountingMovement(GameTestHelper h) {
        GameTestSupport.platformAt(h, 230, 16);
        CompanionEntity c = walker(h, 2, 231, 2);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                for (int y = 231; y <= 233; y++) {
                    h.setBlock(new BlockPos(2 + dx, y, 2 + dz), Blocks.BEDROCK);
                }
            }
        }
        TaskContext context = new TaskContext(c, h.getLevel());
        Navigator navigator = new Navigator(context, false);
        Vec3 goal = h.absoluteVec(new Vec3(12.5, 231, 12.5));
        navigator.setGoal(new GoalPoint(goal.x, goal.y, goal.z, 0.5, 0.5));

        h.succeedWhen(() -> {
            Navigator.State state = navigator.tick(context);
            h.assertTrue(state == Navigator.State.UNREACHABLE, "navigation: " + state + " " + navigator.lastSearch());
            h.assertTrue(
                    navigator.routeAttempts() >= 1,
                    "the failed search must be counted: state=" + state + " last=" + navigator.lastSearch()
                            + " outcome=" + navigator.lastRouteOutcome());
            h.assertTrue("no_path".equals(navigator.lastRouteOutcome()), "outcome=" + navigator.lastRouteOutcome());
            h.assertTrue(navigator.routeTravelled() == 0.0, "a blocked target must not count movement");
            h.assertTrue(navigator.routeTelemetry().contains("moved=0.0"), navigator.routeTelemetry());
        });
    }

    private static final class DryTunnel {
        int floor;
        BlockPos mouth;
        CompanionEntity companion;
        TaskContext context;
        Navigator navigator;
        Vec3 target;
    }

    private static DryTunnel dryTunnel(GameTestHelper h, int floor) {
        GameTestSupport.platformAt(h, floor, 16);
        for (int x = 3; x <= 9; x++) {
            h.setBlock(new BlockPos(x, floor + 2, 8), Blocks.STONE);
            h.setBlock(new BlockPos(x, floor + 1, 7), Blocks.STONE);
            h.setBlock(new BlockPos(x, floor + 1, 9), Blocks.STONE);
            h.setBlock(new BlockPos(x, floor + 2, 7), Blocks.STONE);
            h.setBlock(new BlockPos(x, floor + 2, 9), Blocks.STONE);
        }
        DryTunnel tunnel = new DryTunnel();
        tunnel.floor = floor;
        tunnel.mouth = new BlockPos(2, floor + 2, 8);
        tunnel.companion = h.spawn(FriendaiEntities.COMPANION, 2, floor + 1, 8);
        tunnel.companion.setPathBounds(
                new AABB(h.absoluteVec(new Vec3(-1, floor - 1, 6)), h.absoluteVec(new Vec3(17, floor + 8, 11))));
        tunnel.context = new TaskContext(tunnel.companion, h.getLevel());
        tunnel.navigator = new Navigator(tunnel.context, true);
        tunnel.target = h.absoluteVec(new Vec3(11.5, floor + 1, 8.5));
        tunnel.navigator.setGoal(new GoalPoint(tunnel.target.x, tunnel.target.y, tunnel.target.z, 1.0, 2.0));
        return tunnel;
    }

    private static net.minecraft.world.level.block.state.BlockState openHatch(boolean topHalf) {
        return Blocks.OAK_TRAPDOOR
                .defaultBlockState()
                .setValue(net.minecraft.world.level.block.TrapDoorBlock.OPEN, true)
                .setValue(
                        net.minecraft.world.level.block.TrapDoorBlock.HALF,
                        topHalf
                                ? net.minecraft.world.level.block.state.properties.Half.TOP
                                : net.minecraft.world.level.block.state.properties.Half.BOTTOM);
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 700)
    public void crawlsThroughAOneBlockTunnelAndStandsBackUpWithATrapdoor(GameTestHelper h) {
        int floor = 268;
        GameTestSupport.platformAt(h, floor, 16);
        for (int x = 3; x <= 9; x++) {
            h.setBlock(new BlockPos(x, floor + 2, 8), Blocks.STONE);
            h.setBlock(new BlockPos(x, floor + 1, 7), Blocks.STONE);
            h.setBlock(new BlockPos(x, floor + 1, 9), Blocks.STONE);
            h.setBlock(new BlockPos(x, floor + 2, 7), Blocks.STONE);
            h.setBlock(new BlockPos(x, floor + 2, 9), Blocks.STONE);
        }
        BlockPos hatch = new BlockPos(2, floor + 2, 8);
        h.setBlock(hatch, openHatch(true));
        CompanionEntity c = h.spawn(FriendaiEntities.COMPANION, 2, floor + 1, 8);
        c.setPathBounds(
                new AABB(h.absoluteVec(new Vec3(-1, floor - 1, 6)), h.absoluteVec(new Vec3(17, floor + 8, 11))));
        TaskContext context = new TaskContext(c, h.getLevel());
        Navigator navigator = new Navigator(context, true);
        Vec3 target = h.absoluteVec(new Vec3(11.5, floor + 1, 8.5));
        navigator.setGoal(new GoalPoint(target.x, target.y, target.z, 1.0, 2.0));
        boolean[] crawled = {false};
        h.succeedWhen(() -> {
            navigator.tick(context);
            if (c.body().crawling()) crawled[0] = true;
            if ("ARRIVED".equals(navigator.state().name())) {
                h.assertTrue(crawled[0], "the route must actually crawl through the low tunnel");
                h.assertFalse(c.body().crawling(), "the body must stand back up after leaving the tunnel");
                h.assertFalse(
                        h.getBlockState(hatch).getValue(net.minecraft.world.level.block.TrapDoorBlock.OPEN),
                        "the hatch was closed over the body for the entry");
                h.assertTrue(
                        c.position().distanceTo(target) <= 3.0,
                        "reached the far end, distance=" + c.position().distanceTo(target));
            }
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 700)
    public void dryOpeningWithoutATrapdoorTakesALegalDetourUpright(GameTestHelper h) {
        DryTunnel tunnel = dryTunnel(h, 110);
        boolean[] crawled = {false};
        h.succeedWhen(() -> {
            Navigator.State state = tunnel.navigator.tick(tunnel.context);
            if (tunnel.companion.body().crawling()) crawled[0] = true;
            if (state == Navigator.State.ARRIVED || state == Navigator.State.UNREACHABLE) {
                h.assertFalse(crawled[0], "a dry opening without a hatch never starts a crawl");
                if (state == Navigator.State.ARRIVED) {
                    h.assertTrue(
                            tunnel.companion.position().distanceTo(tunnel.target) <= 3.0,
                            "the upright detour reaches the far side: " + tunnel.companion.position());
                }
            }
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 700)
    public void aMisplacedTrapdoorCannotLowerTheBodyIntoADryPassage(GameTestHelper h) {
        DryTunnel tunnel = dryTunnel(h, 130);
        h.setBlock(tunnel.mouth, openHatch(false));
        boolean[] crawled = {false};
        h.succeedWhen(() -> {
            Navigator.State state = tunnel.navigator.tick(tunnel.context);
            if (tunnel.companion.body().crawling()) crawled[0] = true;
            if (state == Navigator.State.ARRIVED || state == Navigator.State.UNREACHABLE) {
                h.assertFalse(crawled[0], "a bottom-half hatch cannot lower the body from above");
                h.assertTrue(
                        h.getBlockState(tunnel.mouth).getValue(net.minecraft.world.level.block.TrapDoorBlock.OPEN),
                        "the misplaced hatch was left open");
            }
        });
    }

    @GameTest(structure = GameTestArenas.ARENA_16, maxTicks = 700)
    public void aProtectedTrapdoorCannotLowerTheBodyIntoADryPassage(GameTestHelper h) {
        DryTunnel tunnel = dryTunnel(h, 150);
        h.setBlock(tunnel.mouth, openHatch(true));
        BlockPos absoluteMouth = h.absolutePos(tunnel.mouth);
        tunnel.companion.hands().overrideProtection(absoluteMouth::equals);
        boolean[] crawled = {false};
        h.succeedWhen(() -> {
            Navigator.State state = tunnel.navigator.tick(tunnel.context);
            if (tunnel.companion.body().crawling()) crawled[0] = true;
            if (state == Navigator.State.ARRIVED || state == Navigator.State.UNREACHABLE) {
                h.assertFalse(crawled[0], "a protected hatch is never interacted with or lowered");
                h.assertTrue(
                        h.getBlockState(tunnel.mouth).getValue(net.minecraft.world.level.block.TrapDoorBlock.OPEN),
                        "the protected hatch stays open");
            }
        });
    }
}
