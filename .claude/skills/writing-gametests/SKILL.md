---
name: writing-gametests
description: Use when adding or changing a Fabric GameTest in the Friendai checkout, when a GameTest hangs, fails only in a full run, or when a new test class must be registered in the shard map.
---

# Writing GameTests

`AGENTS.md` "Testing" states the rules. This skill is the mechanics: arenas, chunks, deterministic ticking, tracing, batching and shard registration. Read `AGENTS.md` "Rules that keep it working" and the matching flow in `ARCHITECTURE.md` for the behavior you are exercising.

## What a test must prove

- Test behavior, boundaries, state transitions, precedence and error paths — not translation wording, a fake's own input, or incidental defaults.
- New behavior gets a test that fails without the change; a bug gets a regression test. A check that passed on its first run proves nothing until you have seen it fail for the right reason — break the guarded line once inside the batch, watch the red, then restore it.
- A failure that is not the one you are testing hides the truth: a missing floor, an unregistered class or a throwing fixture makes a green run meaningless. Fix that first.
- Never weaken, skip or delete an existing test to go green; if it pins behavior your change moves, that is a Gate 2 regression-watch finding (`executing-todo-items`), not an obstacle.
- If a GameTest fails only in a full or unfiltered run, suspect cross-test interference in the shared world before suspecting the code under test; reproduce with the class filter or `scripts/run-gametest-shard.sh --class <class_id>`.

## Isolation

GameTests share one world and run in parallel.

- Never rely on global state. Give each test its own block type (`MineBlocksTests` uses a different log per test) and filter item/entity counts by type.
- Build a floor with `GameTestSupport.platform(h, size)` or `platformAt(...)`; these also load the floor and its margins.
- Use `GameTestSupport.mockPlayerAt(...)`: mock players log in at the world origin, in an unloaded area.
- Load extra chunks explicitly when entities must move farther. Add `GameTestSupport.enclose(h, y, size, height)` when a hurt or fleeing mob could run off the edge.
- A test that changes server settings needs its own `friendai-gametest:config` environment resource under `src/gametest/resources/data/friendai-gametest/test_environment/`. Minecraft restores saved configuration at batch teardown, including after a failure. Assert on the test's own entity, owner or chunk ticket.

## Arena and coordinates

- Choose the smallest `GameTestArenas` template that contains the fixture and its movement range. Structure grid spacing uses these dimensions, and the shared floor and wall helpers reject a fixture wider than its template.
- Start fixtures at nonnegative relative X and Z.
- Call `h.absolutePos(...)` or `h.absoluteVec(...)` before passing a relative position to a level or entity API.

## Deterministic ticking

Drive an `ExecutionCoordinator` yourself inside `h.succeedWhen(() -> { coordinator.tick(); ... })`; do not wait on server time for task logic. Set `@GameTest(maxTicks = ...)` for slow tests. Use a bare `h.succeedWhen` only for deterministic coordinator-driven tests that cannot stall; for any task that can hang or fail, use `TaskTrace` below.

## Tracing a hanging task

Use `TaskTrace.of(h, runner, companion).succeedWhen(() -> { … })` instead of a bare `h.succeedWhen(...)` whenever a task could hang or fail: it records one line per tick — position, active task with its `debugStatus()`, queued jobs, sight backlog and how much the companion currently sees.

- It prints the last twelve ticks every six hundred failed ticks, at most twice.
- A task that fails and leaves the coordinator idle prints its last sixty ticks right then; an unexpected exception does the same.
- A green test prints nothing; a flaky one leaves the whole timeline in `build/gametest-shards/<class>.log`, which CI uploads when a shard fails.
- Do not add ad-hoc `System.out.println` probes to product code for a test.

## Batching boots and build discipline

Every `runGameTest` boots a Minecraft server, so batch: write the whole fixture slice first, then compile and boot once.

- Gradle needs JDK 25; prefix `JAVA_HOME="<jdk-25 path>"` when `java -version` is older (`sh ./gradlew …` on this Windows checkout). Redirect noisy output to a file and grep for `error:`, `FAILURE`, `failed`, `GAME TESTS`, `passed`.
- One `./gradlew compileGametestJava` per batch of edits (not per edit); read every error, fix in one pass, rerun once.
- Format after the last edit and before the covering test run: `./gradlew spotlessApply -PspotlessFiles=<comma-separated root-relative paths>`; never a bare `spotlessApply` in a shared checkout.
- Filter while debugging: `./gradlew runGameTest -Dfabric-api.gametest.filter='friendai-gametest:<test_name>'`.
- The filter is one glob where `*` matches any text (`friendai-gametest:hunger_tests_*` runs the class); no negation, no pattern list.
- Run the affected class first; when a full run fails in an unrelated, timing-sensitive test, re-run only that test filtered instead of repeating the whole suite. Never run full `build`, `check` or a bare `runGameTest` "to be safe" during development; finish with `./gradlew assemble verifyModArtifact` and the covering test group (`AGENTS.md`, "Test scope").

## Registering a new class

1. Add the class to the `fabric-gametest` entrypoint list in `src/gametest/resources/fabric.mod.json`, or it does not run.
2. Add it to exactly one shard in `.github/gametest-shards.json`.
3. Run `./gradlew verifyGametestShards`; `CI gate` does this before any shard starts and fails a class that is missing, listed twice or unknown.

## Scripted gates

`CompanionSessions` exposes `setGatewayOverride` and `setSpeakerWrapper` so tests script the LLM without touching the network.

## Red flags — STOP

| Thought | Reality |
|---|---|
| "It passed on the first run, so the test is good" | It proves nothing until you have seen it fail without the guarded change. |
| "The class is written, it will run" | An unregistered class does not run; add it to `fabric.mod.json` and exactly one shard, then `verifyGametestShards`. |
| "I'll add a println to the product code to see where it stalls" | Use `TaskTrace`; product code stays free of debug probes. |
| "The full suite will be faster than debugging the filter" | It is 9+ minutes, holds the shared lock and hides cross-test interference; run the class filter. |
| "This existing test blocks my change, I'll re-pin it" | It may be guarding behavior you are about to regress; stop and report it. |
| "I'll boot the game after each small edit to check" | One filtered boot per completed batch; per-edit boots turn a short task into hours. |
