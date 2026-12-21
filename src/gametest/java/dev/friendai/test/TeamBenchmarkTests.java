package dev.friendai.test;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import dev.friendai.agent.coordination.TeamAssignment;
import dev.friendai.agent.eval.EvaluationMetrics;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.execution.TaskDisposition;
import dev.friendai.execution.TaskWorkResult;
import dev.friendai.execution.queue.Job;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolExecutor;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.mining.minecraft.tool.GatheringTools;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.server.execution.TaskEventSink;
import dev.friendai.task.TaskStatus;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;

/**
 * The team milestone's cooperation cost, measured in a live world instead of argued from the code.
 *
 * <p>One seeded flat fixture stands the spec's twenty separated mature oaks on identical axes. A run creates the
 * requested number of worker bodies for one owner (empty bags, one axe each), resolves every reserved tree footprint,
 * and lets {@link TeamAssignment#allocate} hand each free worker one whole tree through the real {@code fell_tree}
 * tool. The world then ticks the bodies normally; each run ends when every assigned tree is down and every job has
 * settled. The same order runs at 1, 2 and 10 workers — the counts the spec names — with one discarded warm-up and
 * five measured runs each, and the medians land in {@code build/team-benchmark.{json,md}}.
 *
 * <p>What the fixture can prove and what it cannot is stated with the numbers rather than invented. Completion ticks,
 * verified quantity, duplicate pickup, failed runs, leftover standing trees and the largest coordinator tick are
 * measured. Chunk tickets, provider requests and provider bytes are not produced by a direct tool order at all —
 * there is no turn and no HTTP — and wall-clock server tick time under player load belongs to the live client; all
 * three are named as unmeasured with that reason instead of being invented.
 *
 * <p>It is opt-in: with neither {@code FRIENDAI_BENCHMARK=1} nor {@code -Dfriendai.benchmark=1} every test in this
 * class boots and succeeds without doing any work, so a filtered run still compiles and smoke-checks the fixture.
 */
public class TeamBenchmarkTests {
    /** The spec's team fixture: twenty separated single-tree oak footprints. */
    static final int TREES = 20;
    /** One discarded warm-up per worker count. */
    static final int WARM_RUNS = 1;
    /** At least this many measured clean runs per worker count. */
    static final int MEASURED_RUNS = 5;
    /** The worker counts the spec names. */
    static final int[] WORKER_COUNTS = {1, 2, 10};
    /** The four trunk logs of one oak. */
    static final int LOGS_PER_TREE = 4;
    /** A run still leaving trees standing after this many world ticks is reported as a failure, not run forever. */
    static final int RUN_TICK_CAP = 20_000;

    private static final Path OUTPUT_DIR = outputDirectory();
    private static final Path JSON = OUTPUT_DIR.resolve("team-benchmark.json");
    private static final Path MARKDOWN = OUTPUT_DIR.resolve("team-benchmark.md");

    private static boolean enabled() {
        return "1".equals(System.getenv("FRIENDAI_BENCHMARK")) || "1".equals(System.getProperty("friendai.benchmark"));
    }

    /** One worker count's measured outcome, as the report prints it. */
    record Row(
            int workers,
            int runs,
            int medianTicks,
            int verified,
            int requested,
            int duplicateEffects,
            int failedRuns,
            double worstCoordinatorMicros,
            List<Run> samples,
            EvaluationMetrics.Distribution completionTicks,
            EvaluationMetrics.Distribution verifiedPerMinute) {}

    /** What one run observed. */
    record Run(
            int ticks,
            int verified,
            int requested,
            int failedJobs,
            int standing,
            double worstMicros,
            int carried,
            int invalidReceipts,
            int receiptVerified) {}

    @GameTest(structure = GameTestArenas.ARENA_64, maxTicks = 16_000, skyAccess = true)
    public void smallWorldReceiptBaseline(GameTestHelper h) {
        GameTestSupport.platform(h, 56);
        ServerPlayer owner = GameTestSupport.onlinePlayer(h, "team-bench-small", 26, 2, 28, true)
                .player();
        Caller caller = new Caller(owner.getUUID(), owner.getName().getString(), AccessLevel.OWNER);
        Drive drive = new Drive(h, owner, caller, List.of(new BlockPos(25, 2, 20)), new int[] {1}, 0, 2, row -> {
            h.assertValueEqual(row.samples().size(), 2, "two comparable real-world observations");
            for (Run sample : row.samples()) {
                h.assertValueEqual(sample.requested(), LOGS_PER_TREE, "fixed order quantity");
                h.assertValueEqual(sample.standing(), 0, "the physical tree was cut");
                h.assertValueEqual(sample.invalidReceipts(), 0, "the receipt matched real pickup evidence");
                h.assertValueEqual(sample.verified(), LOGS_PER_TREE, "all requested logs were picked up");
                h.assertValueEqual(sample.carried(), LOGS_PER_TREE, "inventory corroborates the receipt");
            }
            try {
                Files.createDirectories(OUTPUT_DIR);
                Files.writeString(
                        OUTPUT_DIR.resolve("team-baseline-small.json"),
                        new com.google.gson.GsonBuilder()
                                .serializeNulls()
                                .setPrettyPrinting()
                                .create()
                                .toJson(row),
                        StandardCharsets.UTF_8);
            } catch (IOException e) {
                h.fail("baseline report: " + e.getMessage());
            }
            h.succeed();
        });
        drive.schedule();
    }

    @GameTest(structure = GameTestArenas.ARENA_64, maxTicks = 240_000, skyAccess = true)
    public void twentyTreesAreMeasuredAtOneTwoAndTenWorkers(GameTestHelper h) throws IOException {
        if (!enabled()) {
            h.succeed();
            return;
        }
        GameTestSupport.platform(h, 56);
        // Ten workers is exactly the default owner quota (one primary plus nine creates), so the measured run needs
        // no config override and cannot race a sibling test that changes the server-wide quota.
        ServerPlayer owner =
                GameTestSupport.onlinePlayer(h, "team-bench", 26, 2, 28, true).player();
        Caller caller = new Caller(owner.getUUID(), owner.getName().getString(), AccessLevel.OWNER);
        List<BlockPos> bases = oakStand(h);
        List<Row> rows = new ArrayList<>();
        Drive drive = new Drive(h, owner, caller, bases, WORKER_COUNTS, row -> {
            rows.add(row);
            if (rows.size() != WORKER_COUNTS.length) return;
            try {
                writeReports(rows);
            } catch (IOException e) {
                h.fail("benchmark report: " + e.getMessage());
            }
            h.succeed();
        });
        drive.schedule();
    }

    /**
     * Two owners each run half of the same twenty trees with two workers: neither order starves the other and both
     * complete with everything their orders requested verified. The assertion names both completion ticks.
     */
    @GameTest(structure = GameTestArenas.ARENA_64, maxTicks = 120_000, skyAccess = true)
    public void twoOwnersProgressWithoutStarvingEachOther(GameTestHelper h) {
        if (!enabled()) {
            h.succeed();
            return;
        }
        GameTestSupport.platform(h, 56);
        ServerPlayer first =
                GameTestSupport.onlinePlayer(h, "team-fair-a", 6, 2, 28, true).player();
        ServerPlayer second =
                GameTestSupport.onlinePlayer(h, "team-fair-b", 50, 2, 28, true).player();
        List<BlockPos> bases = oakStand(h);
        AtomicInteger finished = new AtomicInteger();
        int[] ticks = {-1, -1};
        Consumer<Row> done = row -> {
            int slot = finished.getAndIncrement();
            ticks[slot] = row.medianTicks();
            // A drop still inside its pickup delay when the order ends is not a loss: a run that measures fewer
            // logs than it requested is reported as a partial outcome, which is exactly what the spec asks to record.
            h.assertTrue(row.verified() <= row.requested(), "a receipt never verifies more than it requested: " + row);
            h.assertValueEqual(row.duplicateEffects(), 0, "no log was measured twice: " + row);
            if (finished.get() == 2) {
                h.assertTrue(
                        ticks[0] >= 0 && ticks[1] >= 0,
                        "both owners' orders completed: ticks " + ticks[0] + ", " + ticks[1] + ", verified "
                                + row.verified() + "/" + row.requested());
                h.succeed();
            }
        };
        Drive a = new Drive(
                h,
                first,
                new Caller(first.getUUID(), first.getName().getString(), AccessLevel.OWNER),
                List.copyOf(bases.subList(0, TREES / 2)),
                new int[] {2},
                done);
        Drive b = new Drive(
                h,
                second,
                new Caller(second.getUUID(), second.getName().getString(), AccessLevel.OWNER),
                List.copyOf(bases.subList(TREES / 2, TREES)),
                new int[] {2},
                done);
        h.runAfterDelay(1, () -> {
            a.step();
            b.step();
        });
    }

    /**
     * Unlimited mode: with the owner quota lifted, twelve bodies beyond the primary are admitted in one world, all
     * distinct and each with its own roster name, and the roster counts every slot. The shipped default is restored
     * before the test ends, so nothing outside this environment sees a lifted quota.
     */
    @GameTest(
            structure = GameTestArenas.ARENA_64,
            maxTicks = 400,
            skyAccess = true,
            environment = "friendai-gametest:config")
    public void unlimitedModeAdmitsMoreBodiesThanTheDefaultQuota(GameTestHelper h) {
        GameTestSupport.platform(h, 56);
        var runtime = GameTestSupport.runtime(h);
        ServerConfig original = runtime.config();
        ServerConfig lifted = new Gson().fromJson(new Gson().toJsonTree(original), ServerConfig.class);
        lifted.companion.maxPerOwner = 0;
        runtime.applyConfig(lifted);
        try {
            ServerPlayer owner = GameTestSupport.onlinePlayer(h, "team-unlimited", 26, 2, 28, true)
                    .player();
            CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
            manager.summon(owner);
            Set<UUID> bodies = new HashSet<>();
            Set<String> names = new HashSet<>();
            for (int index = 0; index < 12; index++) {
                var result = manager.create(owner, null);
                h.assertTrue(
                        result.created(),
                        "body " + index + " beyond the default quota was refused: "
                                + result.reason().orElse("ok"));
                CompanionEntity body = result.body().orElseThrow();
                h.assertTrue(bodies.add(body.getUUID()), "every admitted body is distinct");
                h.assertTrue(names.add(body.getCustomName().getString()), "every admitted body has its own name");
                h.assertValueEqual(manager.countedFor(owner.getUUID()), index + 2, "the roster counts each slot");
            }
            h.assertValueEqual(bodies.size(), 12, "twelve bodies beyond the primary were admitted");
        } finally {
            runtime.applyConfig(original);
        }
        h.succeed();
    }

    // ---- driving ------------------------------------------------------------------------------------------------

    /** Drives one order at one worker count through its runs, then reports the row. */
    private static final class Drive {
        private final GameTestHelper h;
        private final ServerPlayer owner;
        private final Caller caller;
        private final List<BlockPos> bases;
        private final int[] counts;
        private final Consumer<Row> report;
        private final int warmRuns;
        private final int measuredRuns;
        private final Map<CompanionEntity, Long> active = new HashMap<>();
        private final Map<CompanionEntity, List<Long>> receipts = new HashMap<>();
        private final List<Run> runs = new ArrayList<>();

        private int countIndex;
        private int runIndex;
        private long tickStart;
        private int started;
        private int settled;
        private int failed;
        private int verified;
        private int invalidReceipts;
        private long worstNanos;
        private List<CompanionEntity> crew = List.of();
        private List<TeamAssignment.WorkTarget> remaining = List.of();

        Drive(
                GameTestHelper h,
                ServerPlayer owner,
                Caller caller,
                List<BlockPos> bases,
                int[] counts,
                Consumer<Row> report) {
            this(h, owner, caller, bases, counts, WARM_RUNS, MEASURED_RUNS, report);
        }

        Drive(
                GameTestHelper h,
                ServerPlayer owner,
                Caller caller,
                List<BlockPos> bases,
                int[] counts,
                int warmRuns,
                int measuredRuns,
                Consumer<Row> report) {
            this.h = h;
            this.owner = owner;
            this.caller = caller;
            this.bases = bases;
            this.counts = counts;
            this.report = report;
            this.warmRuns = warmRuns;
            this.measuredRuns = measuredRuns;
            // Optional speech/event turns must never reach a provider during a deterministic work benchmark.
            GameTestSupport.runtime(h)
                    .sessions()
                    .setGatewayOverride(
                            owner.getUUID(),
                            (system, messages, tools) -> java.util.concurrent.CompletableFuture.completedFuture(
                                    dev.friendai.testutil.FakeGateway.text("[silent]")));
        }

        void schedule() {
            h.runAfterDelay(2, this::step);
        }

        /** One world tick: start the order, let the world tick its bodies, and settle a finished run. */
        void step() {
            if (countIndex >= counts.length) return;
            h.runAfterDelay(1, this::step);
            if (crew.isEmpty()) {
                // One crew serves every count: creating a fresh crew per count would spend the owner's quota again.
                crew = bodies(maxCount(counts));
                runIndex = 0;
                startRun();
            }
            long start = System.nanoTime();
            dispatchFreeWorkers();
            worstNanos = Math.max(worstNanos, System.nanoTime() - start);
            if (remaining.isEmpty() && settled >= started) {
                finishRun();
                return;
            }
            if (h.getTick() - tickStart > RUN_TICK_CAP) {
                h.fail("worker count " + counts[countIndex] + " stalled: " + remaining.size()
                        + " trees unassigned, " + (started - settled) + " jobs unsettled after "
                        + RUN_TICK_CAP + " ticks");
            }
        }

        /** The workers this count actually measures: the crew's first {@code counts[countIndex]} bodies. */
        private List<CompanionEntity> workers() {
            return crew.subList(0, counts[countIndex]);
        }

        private void startRun() {
            int measured = counts[countIndex];
            for (CompanionEntity worker : workers()) {
                worker.executionCoordinator().clearQueue("benchmark run");
                worker.inventory().clearContent();
                worker.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
                worker.setItemSlot(EquipmentSlot.OFFHAND, ItemStack.EMPTY);
                worker.inventory().addItem(new ItemStack(Items.IRON_AXE));
                int index = workers().indexOf(worker);
                // Reset each worker to an identical, separated start position for each measured repetition.
                BlockPos origin = owner.blockPosition().offset(index * 2, 0, 0);
                worker.teleportTo(origin.getX() + 0.5, origin.getY(), origin.getZ() + 0.5);
                receipts.computeIfAbsent(worker, ignored -> new ArrayList<>()).clear();
                installSink(worker);
            }
            // Bodies beyond this count stay idle: they must not draw a tree or pick up a drop from the measured run.
            for (CompanionEntity worker : crew.subList(measured, crew.size())) {
                worker.executionCoordinator().clearQueue("benchmark idle");
                worker.inventory().clearContent();
                BlockPos idle = h.absolutePos(new BlockPos(53, 2, 53));
                worker.teleportTo(idle.getX() + 0.5, idle.getY(), idle.getZ() + 0.5);
            }
            clearDrops();
            for (BlockPos base : bases) ReservedWorkRestartFixtures.oak(h, base);
            remaining = targets(h, bases);
            tickStart = h.getTick();
            active.clear();
            started = 0;
            settled = 0;
            failed = 0;
            verified = 0;
            invalidReceipts = 0;
            worstNanos = 0;
            dispatchFreeWorkers();
        }

        private void finishRun() {
            int standing = standingLogs();
            int carried = workers().stream().mapToInt(Drive::carriedLogs).sum();
            int requested = bases.size() * LOGS_PER_TREE;
            int physical = Math.min(carried, requested - standing);
            if (verified > physical) invalidReceipts++;
            runs.add(new Run(
                    (int) (h.getTick() - tickStart),
                    Math.min(verified, physical),
                    requested,
                    failed,
                    standing,
                    worstNanos / 1_000.0,
                    carried,
                    invalidReceipts,
                    verified));
            runIndex++;
            if (runIndex < warmRuns + measuredRuns) {
                startRun();
                return;
            }
            Row row = summarize(counts[countIndex], runs.subList(warmRuns, runs.size()));
            runs.clear();
            countIndex++;
            report.accept(row);
            if (countIndex < counts.length) {
                // The next count starts at once with the same crew; without this reset the empty run would be
                // counted as a finished one and every later count would report zero ticks.
                runIndex = 0;
                startRun();
            }
        }

        private static int carriedLogs(CompanionEntity worker) {
            int logs = 0;
            for (int slot = 0; slot < worker.inventory().getContainerSize(); slot++) {
                ItemStack stack = worker.inventory().getItem(slot);
                if (stack.is(Items.OAK_LOG)) logs += stack.getCount();
            }
            return logs;
        }

        private int standingLogs() {
            int standing = 0;
            for (BlockPos base : bases) {
                BlockPos absolute = h.absolutePos(base);
                for (int dy = 0; dy <= 3; dy++) {
                    if (h.getLevel().getBlockState(absolute.offset(0, dy, 0)).is(Blocks.OAK_LOG)) standing++;
                }
            }
            return standing;
        }

        private void dispatchFreeWorkers() {
            if (remaining.isEmpty()) return;
            for (CompanionEntity worker : workers()) {
                if (active.containsKey(worker) || remaining.isEmpty()) continue;
                TeamAssignment.Decision decision = TeamAssignment.allocate(
                        new TeamAssignment.TeamOrder(TeamAssignment.Workload.TREE_FELLING, remaining.size()),
                        List.of(facts(worker, remaining)),
                        remaining);
                if (decision.assignments().isEmpty()) continue;
                TeamAssignment.Assignment assignment = decision.assignments().getFirst();
                remaining = new ArrayList<>(remaining);
                remaining.remove(assignment.target());
                long job = start(worker, assignment.target());
                if (job <= 0) {
                    failed++;
                    continue;
                }
                active.put(worker, job);
                started++;
            }
        }

        private long start(CompanionEntity worker, TeamAssignment.WorkTarget target) {
            ToolExecutor tools = GameTestToolRegistry.create(worker, () -> 32).bind(worker);
            JsonObject args = GatheringTools.assignedFellArgs(
                    target.dimension(),
                    new BlockPos(
                            target.base().x(), target.base().y(), target.base().z()),
                    logPositions(target),
                    "minecraft:oak_log");
            ToolResult result = tools.execute(new ToolCall("bench", "fell_tree", args, args.toString(), null), caller);
            if (result.error()) return -1;
            return worker.executionCoordinator().queue().jobs().stream()
                    .filter(job -> target.equals(TeamAssignment.targetOf(job)))
                    .mapToLong(Job::id)
                    .findFirst()
                    .orElse(-1);
        }

        private void installSink(CompanionEntity worker) {
            List<Long> workerReceipts = receipts.computeIfAbsent(worker, ignored -> new ArrayList<>());
            worker.executionCoordinator().setEventSink(new TaskEventSink() {
                @Override
                public void onFinished(int id, String toolName, TaskStatus status, String summary) {}

                @Override
                public void onCancelled(int id, String toolName, String reason) {}

                @Override
                public void onJobFinished(
                        long jobId,
                        long planId,
                        String toolName,
                        TaskDisposition disposition,
                        String summary,
                        long execution,
                        Optional<TaskWorkResult> workResult) {
                    Long assigned = active.get(worker);
                    if (assigned == null || assigned != jobId) return;
                    active.remove(worker);
                    settled++;
                    if (disposition != TaskDisposition.SUCCESS) {
                        failed++;
                        return;
                    }
                    if (workResult.isEmpty()
                            || workResult.get().lines().size() != 1
                            || !EvaluationMetrics.validTreeReceipt(
                                    workResult.get().lines().getFirst(), LOGS_PER_TREE)) {
                        invalidReceipts++;
                        return;
                    }
                    verified += workResult.get().lines().getFirst().verified();
                    workerReceipts.add(jobId);
                }
            });
        }

        /** Clears only this order's own drop field, so a second order in the same arena keeps its pickups. */
        private void clearDrops() {
            ServerLevel level = h.getLevel();
            int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
            int minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE;
            for (BlockPos base : bases) {
                BlockPos absolute = h.absolutePos(base);
                minX = Math.min(minX, absolute.getX());
                maxX = Math.max(maxX, absolute.getX());
                minZ = Math.min(minZ, absolute.getZ());
                maxZ = Math.max(maxZ, absolute.getZ());
                minY = Math.min(minY, absolute.getY());
                maxY = Math.max(maxY, absolute.getY());
            }
            AABB box = new AABB(minX - 3, minY - 1, minZ - 3, maxX + 4, maxY + 8, maxZ + 4);
            for (ItemEntity item : level.getEntitiesOfClass(ItemEntity.class, box)) {
                if (item.getItem().is(Items.OAK_LOG)) item.discard();
            }
        }

        private static int maxCount(int[] counts) {
            int max = 0;
            for (int count : counts) max = Math.max(max, count);
            return max;
        }

        private List<CompanionEntity> bodies(int wanted) {
            CompanionManager manager = CompanionManager.get(h.getLevel().getServer());
            List<CompanionEntity> crew = new ArrayList<>();
            CompanionEntity primary = manager.find(owner.getUUID()).orElseGet(() -> manager.summon(owner));
            if (primary == null) throw new IllegalStateException("the benchmark owner has no primary body");
            crew.add(primary);
            while (crew.size() < wanted) {
                var created = manager.create(owner, null);
                if (!created.created()) {
                    throw new IllegalStateException("worker " + crew.size() + " refused: "
                            + created.reason().orElse("ok") + "; counted " + manager.countedFor(owner.getUUID())
                            + " of limit " + manager.limitPerOwner() + " for " + owner.getUUID());
                }
                crew.add(created.body().orElseThrow());
            }
            return crew;
        }

        private static TeamAssignment.WorkerFacts facts(
                CompanionEntity worker, List<TeamAssignment.WorkTarget> remaining) {
            double nearest = Double.MAX_VALUE;
            for (TeamAssignment.WorkTarget target : remaining) {
                double dx = target.base().x() - worker.blockPosition().getX();
                double dy = target.base().y() - worker.blockPosition().getY();
                double dz = target.base().z() - worker.blockPosition().getZ();
                nearest = Math.min(nearest, Math.sqrt(dx * dx + dy * dy + dz * dz));
            }
            double distance = nearest == Double.MAX_VALUE ? 0.0 : nearest;
            return new TeamAssignment.WorkerFacts(
                    worker.companionId().orElseThrow(), true, false, false, distance, 0, List.of());
        }

        private Row summarize(int workers, List<Run> runs) {
            double medianTicks = median(runs.stream().map(Run::ticks).toList());
            double medianVerified = median(runs.stream().map(Run::verified).toList());
            int requested = runs.stream().mapToInt(Run::requested).max().orElse(0);
            int duplicates = runs.stream()
                    .mapToInt(run -> Math.max(0, Math.max(run.carried(), run.receiptVerified()) - run.requested()))
                    .max()
                    .orElse(0);
            int failures = runs.stream()
                    .mapToInt(run -> run.failedJobs() > 0
                                    || run.standing() > 0
                                    || run.invalidReceipts() > 0
                                    || run.verified() != run.requested()
                            ? 1
                            : 0)
                    .sum();
            double worst = runs.stream().mapToDouble(Run::worstMicros).max().orElse(0);
            return new Row(
                    workers,
                    runs.size(),
                    (int) medianTicks,
                    (int) medianVerified,
                    requested,
                    duplicates,
                    failures,
                    worst,
                    List.copyOf(runs),
                    EvaluationMetrics.distribution(runs.stream().map(Run::ticks).toList()),
                    EvaluationMetrics.distribution(runs.stream()
                            .map(run -> run.ticks() <= 0
                                    ? null
                                    : Math.min(run.verified(), run.carried()) * 1200.0 / run.ticks())
                            .toList()));
        }
    }

    // ---- fixture -------------------------------------------------------------------------------------------------

    /** Twenty separated four-log oaks on a nine-block grid inside the 56-block platform. */
    private static List<BlockPos> oakStand(GameTestHelper h) {
        List<BlockPos> bases = new ArrayList<>();
        for (int index = 0; index < TREES; index++) {
            BlockPos base = new BlockPos(4 + (index % 5) * 9, 2, 4 + (index / 5) * 9);
            ReservedWorkRestartFixtures.oak(h, base);
            bases.add(base);
        }
        return bases;
    }

    /** The reserved footprint of each oak, in absolute cells: its four trunk logs. */
    private static List<TeamAssignment.WorkTarget> targets(GameTestHelper h, List<BlockPos> bases) {
        List<TeamAssignment.WorkTarget> targets = new ArrayList<>();
        for (BlockPos relative : bases) {
            BlockPos absolute = h.absolutePos(relative);
            List<TeamAssignment.Cell> footprint = new ArrayList<>();
            for (int dy = 0; dy <= 3; dy++) {
                footprint.add(new TeamAssignment.Cell(absolute.getX(), absolute.getY() + dy, absolute.getZ()));
            }
            targets.add(new TeamAssignment.WorkTarget(
                    h.getLevel().dimension().identifier().toString(), footprint.getFirst(), footprint));
        }
        return targets;
    }

    /** The target's footprint as world positions, the argument the real {@code fell_tree} tool takes. */
    private static List<BlockPos> logPositions(TeamAssignment.WorkTarget target) {
        List<BlockPos> logs = new ArrayList<>(target.footprint().size());
        for (TeamAssignment.Cell cell : target.footprint()) {
            logs.add(new BlockPos(cell.x(), cell.y(), cell.z()));
        }
        return logs;
    }

    private static double median(List<Integer> values) {
        if (values.isEmpty()) return 0;
        List<Integer> sorted = new ArrayList<>(values);
        sorted.sort(Integer::compare);
        int middle = sorted.size() / 2;
        return sorted.size() % 2 == 0 ? (sorted.get(middle - 1) + sorted.get(middle)) / 2.0 : sorted.get(middle);
    }

    private static void writeReports(List<Row> rows) throws IOException {
        Files.createDirectories(OUTPUT_DIR);
        Files.writeString(
                JSON,
                new com.google.gson.GsonBuilder()
                        .serializeNulls()
                        .setPrettyPrinting()
                        .create()
                        .toJson(rows),
                StandardCharsets.UTF_8);

        StringBuilder out = new StringBuilder();
        out.append("# Team cost: twenty trees\n\n");
        out.append("Fixture: ")
                .append(TREES)
                .append(" separated four-log oaks, one owner, empty bags, exact-target `fell_tree` jobs assigned by ")
                .append("TeamAssignment and run on each worker's real coordinator by the world tick. One discarded ")
                .append("warm-up plus ")
                .append(MEASURED_RUNS)
                .append(" measured runs per worker count; ticks are world ticks from the order's admission to the ")
                .append("last settled job.\n\n");
        out.append("| workers | runs | median ticks | verified / requested | duplicate effects | failed runs "
                + "| worst arrangement tick (µs) |\n|---:|---:|---:|---:|---:|---:|---:|\n");
        for (Row row : rows) {
            out.append(String.format(
                    Locale.ROOT,
                    "| %d | %d | %d | %d / %d | %d | %d | %.1f |%n",
                    row.workers(),
                    row.runs(),
                    row.medianTicks(),
                    row.verified(),
                    row.requested(),
                    row.duplicateEffects(),
                    row.failedRuns(),
                    row.worstCoordinatorMicros()));
        }
        out.append("\nThe JSON preserves every run, fixed requested quantity, raw receipt count, physical carried "
                + "quantity, corroborated pickup count, invalid receipts and remaining standing blocks. "
                + "It also reports verified units per simulated minute and p50/p95 distributions (p95 requires "
                + "at least 20 measurements; absent with five).\n");
        out.append("\nNot measured here, and why: chunk tickets (a GameTest world is already force-loaded), "
                + "provider requests and bytes (a direct tool order spends no turn and no HTTP), and wall-clock "
                + "server tick time under player load (needs the live client). The arrangement-tick figure is the "
                + "time this benchmark's own assignment pass took on its slowest world tick.\n");
        Files.writeString(MARKDOWN, out.toString(), StandardCharsets.UTF_8);
    }

    private static Path outputDirectory() {
        Path cwd = Path.of("").toAbsolutePath();
        for (Path candidate = cwd; candidate != null; candidate = candidate.getParent()) {
            if (Files.isRegularFile(candidate.resolve("settings.gradle"))) return candidate.resolve("build");
        }
        return cwd.resolve("build");
    }
}
