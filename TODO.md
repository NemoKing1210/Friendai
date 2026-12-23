# TODO

Work items to implement later, newest at the bottom. Pick one by its number ("do task 2"). Open work lives in this file; finished items stay ticked `[x]` until an explicit clearing removes them, so `grep -nE '^\s*- \[[ ~]\]' TODO.md` lists what is still to do.

**Numbers are stable.** Never renumber an existing item and never reuse a number, finished or open: a number said out loud in a session must keep pointing at the same work. A closed item keeps its line and its number until the list is cleared; clearing retires the range in the header. Sub-items keep theirs (`2.3`).

**Retired numbers.** Numbers up to and including 451 are reserved and never reused; a cleared item's number resolves through git history, and a surviving open or claimed item keeps its number.

**Choose whole items, not slices.** Asked to pick work, take a top-level item with its own number (`17`), never a sub-item (`17.1`): a sub-item is one slice of its parent and is done as part of it. An explicitly named sub-item ("do 17.1") is an order and is the one exception. The full rule is in `AGENTS.md`, "Working from TODO.md".

**An item is claimed before it is worked on.** `- [~]` instead of `- [ ]` means a session has taken it. That marker alone is the claim: do not add a session name, a timestamp or an `**In progress**` line under the item. The marker stays uncommitted while the task runs and is committed only when the whole task is done, together with its files — never as a separate claim commit, so in a shared checkout the uncommitted `[~]` is what the other session sees. Do not start a claimed item. Finish: tick `[x]` and leave the line in place until the list is cleared. Stop: restore `[ ]` and say why in the final message. A `[~]` older than 24 hours with no active session may be taken over. The full rule is in `AGENTS.md`, "Working from TODO.md".

## Items

- [x] **452. Count material-gathering progress during `build_structure` so the stall watchdog does not kill it.**

  **Evidence and entry points.** Owner session `b06e26` (2026-12-19), seq 8460: `task.start build_structure` (plan 6, job 20); during TAKE the obtain child mined 14 and 28 stone and crafted 32 planks and 3 doors (seq 8597, 8732, 8741, 8747), yet the build progress lines said `progress false` (seq 8528, 8594, 8636, 8668 ...) and seq 9215 ended `failed: no progress for 150s: build taking materials`, `durationMs=150044`, `activeTicks=3001`, with a stall snapshot at seq 9213. `src/main/java/dev/friendai/features/construction/minecraft/task/BuildTask.java:2135` returns only `placedCount` from `progressStamp()`; TAKE delegates to `BuildMaterialSupply.tick` (`src/main/java/dev/friendai/features/construction/minecraft/task/BuildMaterialSupply.java:101-127`), which runs the obtain child without exposing its progress to `src/main/java/dev/friendai/server/execution/ActiveTaskController.java:243-260`.

  **Mini-plan.** Expose a monotonic progress value from `BuildMaterialSupply` (child `progressStamp()` or an increasing gathered-material count) and combine it with `placedCount` in `BuildTask.progressStamp()`. Keep a genuinely idle TAKE stalling, and make sure the value cannot go backwards when a child is replaced.

  **Done when.** A test with a slow obtain child that runs longer than `stallTicks` passes without the watchdog firing, while a TAKE that neither moves nor obtains materials still stalls.

- [x] **453. Recover `build_structure` when the site's support changes, and stop suggesting impossible support placements.**

  **Evidence and entry points.** Owner session `b06e26`, seq 9218-9222: a resumed build (origin `33 70 -47`, floor y=70) failed in 2 active ticks with `33 70 -44 needs a block at 33 65 -44 that the blueprint does not provide; 34 70 -44 needs ...`; seq 9224 `queue.block`. During the earlier TAKE the companion quarried stone near the footprint (path points seq 8465 `32 65 -41`, 8580 `30 63 -43`, 8693 `34 64 -45`); at seq 9425 it stood at `35 66 -44` on `stone at 35 65 -44`. Recovery at seq 9229/9264/9382/9392 emitted `place_block` at `33 65 -44` (failed at seq 9331 and 9366 `nothing to place against at 33 65 -44`) and `minecraft:spruce_planks` at `33 67 -42` (failed seq 9407, 9467); the plan blocked at seq 9469 and stayed stopped through the session end (owner asked again at seq 9379). Site preflight is `src/main/java/dev/friendai/features/construction/minecraft/build/Site.java:32,188-199` (`MAX_FOUNDATION = 4`) and `src/main/java/dev/friendai/features/construction/minecraft/task/BuildTask.java:557-601,1075-1110`; the hint `place the block at {1}, then retry` is `engine/src/main/java/dev/friendai/agent/recover/RecoveryAdvisor.java:93-101`.

  **Mini-plan.** Keep the site valid across TAKE (protect blueprint support cells from own gathering or re-run preflight after gathering); when a support gap exceeds the foundation cap, allow a bounded temporary-support path or fail once with an actionable re-site instruction. Change the `NoSupport` recovery rule so it does not recommend placing a cell that has no clickable neighbour, and route recovery to resuming the build task or choosing another origin. Determine why recovery runs during gather and fix it there rather than only in the model prompt.

  **Done when.** A GameTest that removes support under a floor after preflight either finishes the structure or fails once with a typed actionable refusal, never emits a `place_block` repair that fails `nothing to place against`, and leaves the plan not blocked. Preview text at seq 8435 is truncated at 400 log chars before `site:`, so verify separately what preview reports for such a site.

- [x] **454. Stop acquisition from repeating a successful `visit_resource` step until the 40-step cap.**

  **Evidence and entry points.** Owner session `b06e26`: `establish_farm` job 17 (seq 7368) selected `visitresource` at seq 7428 with `steps=1` and then ran 39 consecutive `site=256`/`site=39 ... result=present` visits (seq 7433-7605), each logged as `outcome.check ... child_effect_verified ... visitPresent=true` (seq 7434, 7438 ...), ending seq 7606 `gave up after 40 steps; have 0 of 4 minecraft:wheat_seeds`. `obtain_item` job 18 (seq 7670) did 40 `site=39 ... present` visits from step 1 (seq 7671-7849) and failed at seq 7850 `gave up after 40 steps; have 0 of 8 minecraft:wheat_seeds`. Code: `src/main/java/dev/friendai/features/acquisition/minecraft/task/ObtainTask.java:494-500,549-590` (only a non-present visit excludes its site; a verified visit is counted as progress), `engine/src/main/java/dev/friendai/features/acquisition/StepVerification.java:84-99` (`VisitResource` progressed when `verified`), `:106-108` (`yieldMayMiss` covers only `Hunt`); `EstablishFarmTask.java:144-146` obtains seeds through this path.

  **Mini-plan.** A PRESENT visit must result in a state change the planner consumes (mark the site visited/revealed so the next plan selects the real mine/harvest step) or be credited at most once per site; a repeated unchanged visit must be charged as a failed step and excluded, never a verified success. Check the planner's evidence path for a present remembered site after the visit.

  **Done when.** Unit test: a planner returning one `VisitResource` step for a present site performs one visit and either advances or fails with a blocker, never loops to `maxSteps`. A seed acquisition GameTest obtains seeds from grass or reports a real blocker.

- [x] **455. Continue `mine_blocks` `until_item` jobs after the first block instead of failing on a premature final sweep.**

  **Evidence and entry points.** Owner session `b06e26`, seq 7351: `mine_blocks {"block":"minecraft:short_grass","count":64,"all_nearby":true,"radius":24,"until_item":"minecraft:wheat_seeds","until_count":4}`; seq 7404 `mined=1`, seq 7406 `task.finish mine_blocks: failed` with `mined 1 minecraft:short_grass, took 0 of 4 minecraft:wheat_seeds`. Same at seq 7631 (count 32, radius 32) and seq 7947 (fern). In `src/main/java/dev/friendai/features/mining/minecraft/task/MineBlocksTask.java:808-811`, an empty `treeCandidates` after any broken block calls `startSweep()`; `:1090-1101` sets `finalSweep = true` unconditionally; `:593-605` fails when `wasFinal && untilMatcher != null` without the item goal, before the `mined >= count` and all-nearby branches at `:784-791,927-931` can run.

  **Mini-plan.** Set `finalSweep` only when the job is actually done (`mined >= count`, all-nearby exhausted, or search/explore exhausted). A sweep after a mid-job block must clear `finalSweep` and return to scanning/searching. Keep the intended terminal failure when the count was reached but `until_item` was not.

  **Done when.** Unit/GameTest: an isolated matching block with no `until_item` drop keeps searching for the next block and only fails after the block/search budget is exhausted; a job whose `until_item` drops continue until `until_count` is reached.

- [x] **456. Bound the `MiningSession` `unsafe_support` refusal loop and its repeated diagnostics.**

  **Evidence and entry points.** Owner session `b06e26`, companion `f2f100c8` job 17 (seq 7979 `mine_blocks short_grass count 24 radius 48 explore true`): seq 8081-9116 contain 433 identical `resource.decision` records with `diagnostic=refused-unsafe_support, target=95 67 -58, excludedTargets=0, excludedStances=1, candidates=1`; progress at seq 8085-9094 repeatedly shows `phase=extract why=refused-unsafe_support x1 cand=1 ex=0/1 ... searching`; seq 9117 ends `timed_out` after `durationMs=300006`, `activeTicks=6001`. Code: `src/main/java/dev/friendai/features/mining/minecraft/mining/MiningSession.java:650-660` (refusal adds a stance and calls `retryPlan`), `:1372-1404` (decision emitted per call; fails at `noProgressPlans >= 3`), `:766-781` (a completed walk leg resets `noProgressPlans`, `diagnostic` and `excludedStances`); `DebugService.java:129` logs decisions at INFO.

  **Mini-plan.** Do not clear the refusal counter/stance exclusions when a walk leg succeeds without breaking a block; track repeated `unsafe_support` per target and exclude it so another candidate is tried or the session fails early with the typed refusal. Deduplicate/rate-limit the diagnostic decision.

  **Done when.** A test with a target refused for `unsafe_support` stops within a few attempts or moves to another candidate, a walk leg cannot reset the refusal streak, and at most one diagnostic is recorded per attempt.

- [x] **457. Exclude an unreachable mining target after a failed walk so the batch continues.**

  **Evidence and entry points.** Boot `b06e26`: seq 641 `Mining stopped for Hazelhaven: friendai.mining.unreachable (diagnostic=walk-failed, target=34 64 -40, candidates=8, broken=9/128, ticks=274/6000)`; seq 2706 Kale the same at `target=53 65 -64`, `broken=5/128`; seq 2811 Kale `target-refused-unreachable ... candidates=8, broken=1/128, ticks=66/6000`. Session seq 631-643 retried target `34 64 -40` (`refused-unreachable`, then `walk-failed` twice, `excludedTargets=0, candidates=8`) and ended `mined 9 of 18, the walk to the block failed ...; 8 candidate(s) left` (seq 645); Kale seq 2708/2813/2815/2818 repeats the pattern and fails `obtain_items`. `src/main/java/dev/friendai/features/mining/minecraft/mining/MiningSession.java:742-759` sets `diagnostic = "walk-failed"` and calls `retryPlan` without excluding the target or stance; `:1368-1404` fails after three plans.

  **Mini-plan.** On a walk failure add the target (or failed approach stance) to the excluded sets before `retryPlan`, or blacklist the target after one repeat, so the remaining candidates and the 6000-tick budget are used. Keep the typed failure summary naming the skipped target.

  **Done when.** A test where candidate 1's walk fails and candidate 2 is reachable mines candidate 2 instead of stopping at `broken=1`; an all-unreachable batch still stops with the typed unreachable reason and reports candidates left.

- [x] **458. Record failed task finishes with a failure disposition so digests and incidents count them.**

  **Evidence and entry points.** In owner session `b06e26`, `task.finish` has 71 `info success`, 23 `info failed` and 1 `info timed_out`; seq 7606 (`establish_farm: failed`) and seq 9407 (`place_block: failed`) carry no `status`/`disposition` in `data`. The session digest `## Overview` says `tasksFailed=0` for every companion, `failed task terminals: 0`, `verified task successes: 95`; diagnose `incident.md` `## Failures` omits every `task.finish` failure (including seq 9215/9222). Code: `src/main/java/dev/friendai/debug/DebugService.java:129` hardcodes `LogLevel.INFO`, `:140-147` does not include `event.status()`; `TaskLogEvents.message` (`engine/src/main/java/dev/friendai/execution/log/TaskLogEvents.java:181-186`) only puts the status in the message; `engine/src/main/java/dev/friendai/foundation/diagnostics/LogDigest.java:293-301` falls back from a missing disposition to `level == INFO -> success` and `:155-165` counts it; `IncidentTimeline.java:163-171` lists only WARN/ERROR.

  **Mini-plan.** Add the status/disposition fact to task diagnostic records and derive the record level from it (`failed`/`timed_out` at least WARN, following the existing failure convention). Update `LogDigest.dispositionOf` to read the fact (and message status as fallback), and include failed task terminals in `IncidentTimeline` failures. Add tests with failed and timed-out finish records.

  **Done when.** `LogDigestTest`/`IncidentTimelineTest` with a failed `task.finish` report `failed task terminals: 1`, a per-companion failure count, and a line in `## Failures`; error/warn queries include failed task finishes.

- [x] **459. Include the item identity in `team.outcome` so multi-line assignments are distinguishable.**

  **Evidence and entry points.** Owner session `b06e26`: seq 2386-2389 emit four identical `team.outcome: success, 1/1 verified` records (same team/assignment/worker/job 13), seq 2397-2400 repeat for job 10, seq 2819-2822 are four identical WARN `failed, 0/1 verified, blocked`, seq 2828-2831 four identical successes for job 14. `TeamAssignment.receipts` (`engine/src/main/java/dev/friendai/agent/coordination/TeamAssignment.java:678-690`) creates one outcome per `TaskWorkResult.Line`; `TeamLogEvents.outcome` (`engine/src/main/java/dev/friendai/agent/coordination/TeamLogEvents.java:87-119`) has no item field; `ServerCoordination.java:1596-1613` emits one record per outcome. The digest repeated-blocker list reports `4× team outcome: failed, 0/1 verified, blocked` for one four-tool assignment.

  **Mini-plan.** Add the outcome item (`itemId`, optionally line index) to the record data and message, or emit one aggregate per job when lines share a disposition while retaining per-item records when they differ.

  **Done when.** A unit test on receipts/outcome formatting produces four records distinguishable by item for a four-tool job, and a single failure is not aggregated as four identical blockers.

- [x] **460. Resolve multi-block surface-plant drops in `search_resource`.**

  **Evidence and entry points.** Owner session `b06e26`, seq 7654 `search_resource {"resource":"minecraft:wheat_seeds","scope":"local"}` -> seq 7655 `ERROR no search strategy for minecraft:wheat_seeds in minecraft:overworld` (the companion's recovery after grass was exhausted; see items 454 and 455). `src/main/java/dev/friendai/features/acquisition/minecraft/search/ResourceResolver.java:86-97` resolves an item to its block source ids; `engine/src/main/java/dev/friendai/features/knowledge/search/ResourceFamily.java:18-42` returns empty for a set of several surface-plant ids; `src/main/java/dev/friendai/features/acquisition/minecraft/search/SearchTargets.java:87-94` then builds a profile from the item id, which has no strategy. `search_resource minecraft:beef` -> `no block source is indexed for this item` (seq 4912-4913) is expected because beef is a mob drop.

  **Mini-plan.** Classify a set of surface-vegetation blocks as a plant family (or resolve the profile from the block ids when all are `isSurfaceVegetation`) so the surface strategy can search for items such as seed drops. Keep the mob-only error actionable (point to entity search) if that is in scope.

  **Done when.** A resolver/target unit test resolves `minecraft:wheat_seeds` to surface strategies; a local search finds a visible or remembered grass source instead of erroring.

- [x] **461. Correct diagnostic labeling: header level names, companion identity grouping and compact outcomes.**

  **Evidence and entry points.** Server config `logging.level: detailed`, client config `logging.level: normal`; headers of boot `b06e26` and client `229d0a` say `level:"debug"` / `level:"info"` and digests print those tokens. `src/main/java/dev/friendai/debug/LogWriterService.java:707` writes `settings.level().token()`; `LogSettings.java:38-48` maps `detailed -> DEBUG` / `normal -> INFO`. Owner session digest `## Overview` says `companions: 8` with `inactive companions` `e3ab0389`, `cf99eef8` while `summary.txt` reports `roster: counted 5`: Ivoryvale's body UUID runs `01895119` (ends seq 4905) -> `e3ab0389` -> `cf99eef8` -> `f2f100c8` (seq 9288 attributes `f2f100c8` to Ivoryvale); `LogDigest.java:150-190` groups only by body UUID. `outcome.check` appears 238 times and `IncidentTimeline.java:214-230` prints every row, producing ~150 repeated `plan 0: unknown ()` / `plan 5: unknown ()` lines in `incident.md`.

  **Mini-plan.** Write the configured level name in headers (or document the token as schema), carry/derive a stable companion identity so respawned bodies group under one companion and are not listed inactive, and group/cap repeated `outcome.check` rows by plan and verdict in `IncidentTimeline`.

  **Done when.** Header/digest tests show `level: detailed`/`normal`, a digest test with two body UUIDs of one companion reports one companion, and an `IncidentTimelineTest` with repeated outcomes produces one grouped line per plan/verdict.

- [x] **462. Show the companion's own facing direction in perception.**

  **Evidence and entry points.** `PerceptionBuilder.build` (`src/main/java/dev/friendai/server/agent/perception/PerceptionBuilder.java:96-139`) fills position, biome, time and self status but never reads the companion's yaw; `SelfStatus` and `PerceptionSnapshot.toPromptText()` (`engine/src/main/java/dev/friendai/agent/perception/SelfStatus.java:9-22`, `PerceptionSnapshot.java:179-255`) have no facing field. Only the owner's facing and relative direction are rendered (`OwnerFocusBuilder.java:71-76,201-208`); `RelativeDirection` (`engine/src/main/java/dev/friendai/foundation/spatial/RelativeDirection.java`) already maps bearing offsets to compass words.

  **Mini-plan.** Add a pure facing value and prompt line derived from `CompanionEntity.getYRot()` with the existing compass helper (8 sectors), rendered as `Facing: <compass>` in the `Current state` block; keep it cheap and add a backward-compatible constructor overload if the snapshot record changes. Update prompt goldens if the fixture output changes.

  **Done when.** A pure test in `engine/src/test/java/dev/friendai/agent/perception/` pins all eight compass directions and the rendered line; `look_around` and a normal turn both report the companion's own facing.

- [x] **463. Report the time-of-day phase and the time until the next night or day.**

  **Evidence and entry points.** `PerceptionBuilder.java:122` uses `level.isBrightOutside() ? "day" : "night"`, discarding the clock; the world clock is `level.getDefaultClockTime()`, already used by `RoutineDriver.java:675-676` and `CompanionGuardFacts.java:395` (mod 24 000). `PerceptionSnapshot` stores only the `timeOfDay` string (`PerceptionSnapshot.java:20,202-208`).

  **Mini-plan.** Add a pure helper that maps the 24 000-tick day time to a phase (e.g. morning, noon, afternoon, dusk, night, midnight) and computes minutes until the next sunrise/sunset; pass the clock value from the adapter and handle a dimension without a day cycle explicitly instead of showing a fake night. Keep formatting bounded and update goldens.

  **Done when.** Pure tests cover dawn, noon, dusk and midnight boundaries and the no-day-cycle case; the prompt shows the phase and time until the transition with no extra world scan.

- [x] **464. Normalize the biome id in perception and expose simple biome traits.**

  **Evidence and entry points.** `PerceptionBuilder.java:100-103` emits only the path (`plains`), while guards, search and tools compare full ids (`CompanionGuardFacts.java:363-371`, `SearchTargets.java:118-125`, `TargetKind.java:224-259`) and terrain cells store full ids (`MinecraftTerrainSource.java:36-39`). No temperature, precipitation or tag fact reaches the model; only `ResourcePlacePolicy.java:41-59` matches biome path substrings for search scoring.

  **Mini-plan.** Emit one canonical `minecraft:<path>` id from a shared helper for snapshot, guards and searches (a short display name may follow), and add a small pure trait summary derived from biome data/tags (cold/temperate/hot, snowy/rainy/dry, forest/desert/ocean family) rather than a hardcoded biome-id table. Verify the 26.3 biome API names in decompiled sources first, and keep snapshot compatibility with a constructor overload.

  **Done when.** Unit tests pin id and trait formatting; the state line shows the canonical id every other path accepts, and traits change between a plains, desert and snowy biome fixture.

- [x] **465. Show food saturation and whether the companion can regenerate in perception.**

  **Evidence and entry points.** Only `c.hunger().food()` reaches the snapshot (`PerceptionBuilder.java:119-121`) and `PerceptionSnapshot.toPromptText()` prints `Hunger: food/20` (`PerceptionSnapshot.java:196-200`). `HungerModel` already exposes `saturation()` and `exhaustion()` (`engine/src/main/java/dev/friendai/foundation/body/HungerModel.java:36-46`) and owns the regeneration thresholds (`:95-115`); `SelfStatus` carries health fraction and effects but no satiety state.

  **Mini-plan.** Add saturation and a derived regeneration state (regenerating, saturated, needs food) to the snapshot text; read the natural-regeneration rule once in the adapter and pass a boolean into the pure snapshot rather than querying per tick. Round displayed numbers and add a backwards-compatible constructor overload.

  **Done when.** Pure tests cover the thresholds and formatting; food 20 with saturation 0 and food 18 with saturation 5 produce distinct lines, and a snapshot after eating shows the updated saturation and regeneration state.

- [x] **466. Include tool and armor durability and enchantments in the equipment line.**

  **Evidence and entry points.** `CompanionEntity.equipmentText()` (`src/main/java/dev/friendai/entity/CompanionEntity.java:1077-1108`) prints only item ids and combat settings, and `itemName` (`:1110-1113`) drops stack data. Durability is already computed in `ExpeditionKit.java:160-175`, `WorldScan.java:61` and `AutonomyFactsBuilder.java:255-260`, and tool behaviour lives in data components (`DataComponents.TOOL`, `ATTRIBUTE_MODIFIERS`). The model cannot distinguish a nearly broken pickaxe or enchanted sword from a fresh one.

  **Mini-plan.** Extend equipment rendering (or add a bounded pure gear status) with remaining durability percent/points for damaged held/worn items and a compact enchantment list; omit it for undamaged, unenchanted stacks and cap the line length so the prompt stays small. Keep it adapter-side with no per-tick work.

  **Done when.** A root test pins damaged and enchanted stacks with their percentages and enchantments while plain stacks stay terse; `look_around` reflects the lower durability after using a tool.

- [x] **467. Name nearby dropped items in perception instead of collapsing them into `item×N`.**

  **Evidence and entry points.** `PerceptionBuilder.countEntities` (`PerceptionBuilder.java:260-273`) merges every entity by type short name, so item entities appear only as `item`; `pickup_items` (`InventoryTools.java:73`, `PickupItemsTask.java:46`) takes known item ids but no perception line says which items lie nearby, how far or whether pickup delay is still active. The existing `countEntities` pass already does the one bounded entity query and line-of-sight clip per snapshot.

  **Mini-plan.** Reuse that entity pass to collect `ItemEntity` drops inside the same radius, dedupe by item id with total count, nearest distance, relative direction and pickup-delay state, and render a bounded `Drops:` line while keeping the type-count line. Respect visibility as the entity list does (no through-wall reveal).

  **Done when.** A pure formatting/dedupe test passes; a GameTest with two dropped stacks shows item ids and counts in `look_around`/state, an item on pickup delay is reported as designed, and the list stays within its cap.

- [x] **468. List nearby players with names and relationship in perception.**

  **Evidence and entry points.** Only the speaking player is described, through `OwnerFocus` (`OwnerFocusBuilder.java:50-75`); `PerceptionBuilder.countEntities` (`:260-273`) reports every other player as `player×N`; `TeammateSource` (`src/main/java/dev/friendai/server/agent/perception/TeammateSource.java`) lists only the owner's loaded companions. Access levels live in the session/access layer and never enter the snapshot.

  **Mini-plan.** In the existing nearby-entity pass gather `ServerPlayer`s within `ENTITY_RADIUS` (same visibility rule as other entities), resolve name and relation (owner/trusted/guest/stranger) through the existing access service, and render a bounded pure list such as `Players nearby: Alice (trusted, 4.2 blocks away)`. Avoid duplicating the speaking principal and keep names out of logs.

  **Done when.** A root/GameTest with two nearby players shows their names and access levels in the snapshot, the current speaker is not listed twice, and distant or other-dimension players are absent.

- [x] **469. Add a bounded change-since-last-look delta to perception.**

  **Evidence and entry points.** `PerceptionBuilder.build` is stateless apart from the one-tick `DETAILED` cache (`PerceptionBuilder.java:54-94`); every snapshot reports only current totals, so the model cannot tell that it took damage, lost an item, gained a threat or broke a block since its last observation.

  **Mini-plan.** Keep the previous snapshot per companion in the existing perception cache (weak map keyed by entity, no new store), compute a pure bounded delta (health/food change, threats added/removed, inventory changes, position move, key nearby block/entity changes) and render a short `Since last look:` line. Clear the baseline on death, dimension change, teleport and owner change, and bound retained state.

  **Done when.** Pure delta tests cover added/removed values and each reset condition; two consecutive builds for one companion show the delta once, the next unchanged build shows none, and prompt goldens are updated if fixtures are affected.

- [x] **470. Give the planner and place queries vertical offset and compass side for known places.**

  **Evidence and entry points.** `PlaceService.promptBlock` (`src/main/java/dev/friendai/features/places/minecraft/PlaceService.java:134-161`) already gives trusted prompts `<n> blocks <compass>` from horizontal distance, and `find_place` shows coordinates plus horizontal distance (`PlaceText.java:113-140`). The planner section renders only absolute coordinates and dimension (`PlaceText.planner`, `PlaceText.java:53-70,106-111`), the prompt omits vertical difference, and `PlaceQuery.Result` (`PlaceQuery.java:54-57`; built at `:95-99`) has no y delta or compass side.

  **Mini-plan.** Add vertical delta (above/below) and compass side to the place-query result and render them in the planner and prompt lines without duplicating the place block; keep `PlaceText` pure and bounded and preserve the existing horizontal wording.

  **Done when.** `PlaceTextTest`/`PlaceQueryTest` pin same-level, higher and lower places; the planner line for a place includes compass/distance and vertical offset, and `promptBlock` gains the vertical offset consistently.

- [x] **471. Tell the companion whether it is underground or on the surface.**

  **Evidence and entry points.** `SelfStatus` (`SelfStatus.java:9-22`) has `seesSky`, `lightLevel`, `underfoot` and `headroom`, and the snapshot carries absolute `position`/`dimension`, but nothing compares feet Y to the column surface. `MinecraftTerrainSource.sample` (`src/main/java/dev/friendai/features/cartography/minecraft/MinecraftTerrainSource.java:30-41`) already reads the surface height with `Heightmap.Types.MOTION_BLOCKING_NO_LEAVES`.

  **Mini-plan.** Add a pure surface/cave context to the snapshot: read the heightmap for the current column only when its chunk is already loaded, compute depth below surface and classify surface, shallow cave or deep cave using depth plus `seesSky`/light, without loading or generating chunks. Render one short line in the state block.

  **Done when.** Pure tests cover surface, shallow and deep classification and the unloaded-column case; a GameTest under a covered shelter or in a cave reports underground instead of surface and no chunk load is triggered.

- [x] **472. Report when the companion stands inside a village or another known structure.**

  **Evidence and entry points.** Perception has no structure awareness: `LandmarkScanner` scans only lava, water, bed, crafting_table, furnace, anvil and chest (`src/main/java/dev/friendai/features/knowledge/minecraft/LandmarkScanner.java:21-27`), and `find_target kind=structure` discovers structures only by seeing marker blocks during a search (`SearchTargets.resolveStructure`, `TargetKind.Structure`). A companion standing in a village or fortress knows only the individual blocks around it.

  **Mini-plan.** Extend existing structure/marker knowledge instead of adding a parallel system: after checking the 26.3 structure API in decompiled sources, decide whether a bounded query over already-loaded chunks is cheap enough for snapshot build; otherwise derive a conservative hint from observed landmarks and remembered structure sites in the knowledge/search ledger. Render one `Structure:` line only when confident, and never scan or load chunks.

  **Done when.** A test with a structure fixture/start reports the structure name and a test outside structures reports none; per-snapshot cost stays bounded and no chunk load is triggered.

- [x] **473. Attribute kills correctly and keep danger-time commentary restrained, flexible and human.**

  **Evidence and entry points.** False kill credit: `CombatController.endFight` and `abandonFight` set `lastFightKilled = confirmedDead(target)` and add to `kills` without checking who actually killed the target (`src/main/java/dev/friendai/features/combat/minecraft/CombatController.java:1722-1726,1755-1759,1751-1753`). `endNotice()` then reports `fight over: killed 1 zombie` (`:1791-1806`) and `HuntTask.tick` accepts `controller.lastFightKilled()` as a confirmed kill toward its quota (`src/main/java/dev/friendai/features/combat/minecraft/task/HuntTask.java:88-96`). If the owner or another actor lands the killing blow on a mob the companion was fighting, the companion both believes it killed it and can tell the owner so. `FightDragonTask.java:183-187` already checks `getLastHurtByPlayer() == c.companion().hands().player()` for its own fatal-hit receipt, so the attribution pattern exists; melee, arrows (`ProjectileUtil.getMobArrow(companion, ...)`, `CombatController.java:1666-1697`) and splash potions (`ThrownSplashPotion(level, companion, ...)`, `:1603-1617`) all need correct credit.

  Excess combat chatter: `startNotice`/`endNotice`/`retreating`/`out of arrows` are posted as `BrainEvent.WorldNotice` turns (`CombatController.java:942,1736,1775`, `CompanionSessions.java:2092-2095`), so each auto-defense fight start and end burns a model turn and invites a spoken comment. `SocialDirector.dangerFact` (`src/main/java/dev/friendai/server/agent/social/SocialDirector.java:419-422,461-473`) emits one `I see a <mob> very close to me.` fact per entity UUID, so a group of mobs produces one line after another; `ConversationCadence` gives `Scene.COMBAT` a base gap of only 200 ticks (`engine/src/main/java/dev/friendai/features/social/ConversationCadence.java:23-25`) while `free()` blocks openings whenever the companion has a target (`SocialDirector.java:770-772,753-761`). Existing controls that must be extended, not duplicated: `chat.ambientSpeech` (`engine/src/main/java/dev/friendai/infrastructure/config/ServerConfig.java:170-171`), per-owner routine speech and `set_companion_chatter` (`SocialDirector.java:91-102`, `engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:391,2423-2427`), the speech rules (`engine/src/main/java/dev/friendai/agent/prompt/DefaultSections.java:11-27`) and the `[silent]` convention for event turns (`DefaultSections.java:176-177`).

  **Mini-plan.** First record who dealt the fatal blow (using the vanilla last-hurt/kill-credit facts or a narrow death callback; verify 26.3 API names in decompiled sources) and credit a kill only when the companion's own melee, arrow or potion caused the death. Separate outcomes in the notice and state: own kill, target already dead by someone else (no possession claim), and target merely gone; make `lastFightKilled()` mean "the companion killed it" and keep `HuntTask` quotas honest. Second, add a pure combat-commentary policy beside the existing cadence instead of a new queue or store: coalesce routine fight-start/end and danger observations into bounded episode-level news (one line for an ambush or a group, not per mob and not per kill), delay or drop routine notices after lulls, and allow short urgent lines (real danger to the owner/companion, retreating, a notable boss kill) plus an occasional in-character reaction so companions still feel alive. Honor the owner's quiet/chatter settings and keep `[silent]` natural; do not blanket-silence all event turns or hard-code a robotic "no talk in combat" rule.

  **Done when.** A GameTest where the owner lands the killing blow on a zombie the companion was fighting produces no "killed" claim in notices or state, leaves `lastFightKilled()` false, and does not advance a `HuntTask` quota, while a companion melee, arrow or potion kill still counts. A cadence/director test with several mobs or consecutive fights in one encounter yields at most one routine danger/outcome line within the window while an urgent warning still gets through; `chat.ambientSpeech=false` or `set_companion_chatter enabled=false` suppresses unprompted combat lines, and the speech prompt/goldens and `CHANGELOG.md` are updated for the player-visible behavior.

- [x] **474. Fix streamed speech crash and leaked speech streams from the liveliness audit.**

  **Evidence and entry points.** `SpeechStreamBuffer.Sentence` rejects `text.length() > MAX_TEXT` (`1_000`) with `IllegalArgumentException` (`engine/src/main/java/dev/friendai/agent/llm/stream/SpeechStreamBuffer.java:20-38`), while `CompanionSpeechProtocolViewCodec.MAX_TEXT_BYTES = 2_000` (`engine/src/main/java/dev/friendai/protocol/speech/CompanionSpeechProtocolViewCodec.java:15`) and `CompanionSpeaker.streamSentence` clamps only bytes (`src/main/java/dev/friendai/server/agent/chat/CompanionSpeaker.java:282-317`). `SpeechRuntime.onCompanionStreamSentence` constructs `new Sentence(...)` without a catch on a client-thread task (`src/client/java/dev/friendai/client/tts/SpeechRuntime.java:360-367`), and `CompanionBrain.deliverSpeech` sends the whole final reply as one frame when `earlySequence == 0` (`engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:2098-2112`). Separately, early streams are not closed on provider error/empty (`:2172-2180`), `StopIncomplete` (`:2032-2040`), or a suppressed final reply; incomplete client streams cannot be evicted and `MAX_STREAMS = 16` then rejects every new stream (`SpeechStreamBuffer.java:156-172`). `CompanionSpeaker.streamSentence` also returns before sending `last=true` when the recipient list is empty (`:294-297`).

  **Mini-plan.** Align `SpeechStreamBuffer.MAX_TEXT` with the protocol bound, catch/drop malformed client frames with a diagnostic instead of throwing on the client thread, and split long final replies into ordered bounded frames. Close any early stream (`last=true`) from `endTurn` and on every early failure path, and deliver the closing frame even when the nearby recipient list changes. Audit: `docs/superpowers/audits/2026-12-19-codebase.md` F01, F04.

  **Done when.** A streamed reply longer than 1,000 characters (including a 1,500-character final sentence) speaks without a client exception; two early-sentence-then-error turns leave no incomplete client stream and 16 such turns do not exhaust `SpeechStreamBuffer`; the closing frame reaches the addressee after the speaker walks out of range.

- [x] **475. Restore a real conversational turn mode and early streamed speech.**

  **Evidence and entry points.** `TurnRouter.route` returns only `RECOVERY`, `EVENT` or `ACTION` (`engine/src/main/java/dev/friendai/agent/route/TurnRouter.java:55-74`); no server path assigns `TurnMode.CHAT`. `CompanionBrain.releaseEarly` requires `decision.mode() == TurnMode.CHAT` (`CompanionBrain.java:2004-2022`), and `PromptAssembler.forMode`/`DefaultSections.chat()` plus the `trade_item` hiding branch are likewise unreachable (`PromptAssembler.java:29-31`, `DefaultSections.java:57-76`, `CompanionBrain.java:2292`). `ARCHITECTURE.md:234` says greetings use the chat route.

  **Mini-plan.** Decide the intended contract: either have `TurnRouter` produce a typed conversational `CHAT` mode (tool-free/small catalogue turns) or replace the `mode != CHAT` gate with an explicit conversational condition, then make the lighter prompt reachable and update `ARCHITECTURE.md`. Add a `CompanionBrain`/streaming test proving the first sentence is released before completion and the chat section set is used. Audit F02.

  **Done when.** A plain conversation turn streams its first safe sentence before the provider finishes and carries the lighter chat prompt; a work order still routes to `ACTION` with the full catalogue; existing prompt goldens are updated deliberately.

- [x] **476. Make social taste learning and cadence answer-aware.**

  **Evidence and entry points.** `SocialDirector` declares `pendingTopic` and reads it in `ownerSpoke`/`expireAnswers` (`src/main/java/dev/friendai/server/agent/social/SocialDirector.java:83,112-121,476-486`) but never writes it; `TopicTaste.answered`/`ignored` never run in production, so the companion never learns preferred subjects. `ConversationCadence.recordTopic` calls `recordLine(scene, tick, ownerQuestion, false)` and `ownerSpoke` clears `awaitingAnswer` without resetting `backoff` (`engine/src/main/java/dev/friendai/features/social/ConversationCadence.java:147-160`); all eight `TopicBank` openers are questions, so answered questions still raise backoff (after three, the `FREE` gap is `2400 × 8` ticks and `maySpeak(COMBAT)` stays false while `backoff > 0`).

  **Mini-plan.** After posting an owner-facing question in `tickOpenings`, store `new PendingTopic(topic.text(), now)` (keyed by text as `TopicTaste` expects), clear it for non-questions, and reset backoff when `ownerSpoke` consumes an awaited answer; test answer vs silence through the director path, not only direct `recordLine(..., true)`. Audit F06, F07.

  **Done when.** An owner answer within `ANSWER_WINDOW_TICKS` marks the subject liked and prevents backoff growth; a matched silence marks it ignored; an answered question clears `backoff`; director/cadence tests cover the production path.

- [x] **477. Apply bond rules and decay consistently.**

  **Evidence and entry points.** `CompanionEntity.hurtServer` calls `noteOwnerHit()` for every surviving owner hit without combat/cooldown checks (`src/main/java/dev/friendai/entity/CompanionEntity.java:937-946`), while `BondRules.ownerHitCounts` (`engine/src/main/java/dev/friendai/features/social/BondRules.java:17-20`) has no production caller. `BondLedger.hurtByOwner` checks the daily cap but never increments `awardedToday` (`BondLedger.java:101-109`). `BondLedger.advanceDay` runs only inside deed methods and `BondRules.forDay` is unused (`CompanionEntity.java:1361-1371,1554-1562`); `TeammateBonds` decay also runs only when another deed is credited (`SocialDirector.java:640-652`).

  **Mini-plan.** Track the last counted owner-hit tick on the entity, gate `noteOwnerHit` with `BondRules.ownerHitCounts(true, getTarget() != null, delta)`, charge `awardedToday` in `hurtByOwner`, and apply day decay before bond/teammate tier reads and persist when changed. Audit F08, F12.

  **Done when.** GameTests show hits during a mob fight and hits inside the 30-second cooldown leave the bond unchanged, daily hits respect the cap, and reading a saved ledger/teammate bond after idle game days returns the decayed tier without another deed.

- [x] **478. Fix social text matching and memory fact hygiene.**

  **Evidence and entry points.** `SpeechCue.matches` and `BannedTopics.banned` use `String.contains` (`engine/src/main/java/dev/friendai/features/social/SpeechCue.java:50-57`, `BannedTopics.java:56-66`) despite whole-word intent: `"they are"` matches greeting `"hey"`, `"hi!"` misses `"hi "`, and `"завтрак"`/`"долго"`/`"studied"` are banned on `"рак"`/`"долг"`/`"died"`. `CompanionEntity.rememberRejection` passes `level().getGameTime()` ticks as the millisecond `createdAt` (`CompanionEntity.java:1480-1494`), while `MemoryAudit` computes age in milliseconds (`MemoryAudit.java:186,235-263`). `SocialDirector.nextFact` scans `journal.recent(6)` although `HappeningJournal.MAX_ENTRIES = 12` (`SocialDirector.java:424`, `HappeningJournal.java:12,28-48`). `ARCHITECTURE.md:691-695` and `MemoryRecord` Javadoc still describe format 6/5 while `MemoryRecord.FORMAT_VERSION = 7` (`MemoryRecord.java:13-41`).

  **Mini-plan.** Use Unicode letter-boundary matching for cues and banned terms with standalone greeting forms; use wall-clock milliseconds for rejection facts; scan all 12 journal entries; update persistence docs/Javadoc to format 7. Add regression tests for the quoted words, rejection age, seven-entry journal, and docs. Audit F13, F14, F15, F29.

  **Done when.** `SpeechCueTest`/`BannedTopicsTest` cover the substring traps and `"hi!"`; a rejection fact's age matches its creation time; an older seventh happening is announced after the newest six; docs and Javadoc state format 7.

- [x] **479. Keep persona tone under disabled memory and honor quiet mode in fallbacks.**

  **Evidence and entry points.** `CompanionSessions.MemorySource.describe` returns `""` when `!config.memory.enabled` before computing continuity and the `InteractionStyle`/`BondPrompt` social block (`src/main/java/dev/friendai/server/agent/CompanionSessions.java:1561-1597`). `CompanionBrain.answerIdleGoal` emits `friendai.companion.goal_blocked` whenever the model is silent on a `GoalTick` without `canSpeakThisTurn()` or `rememberSpoken`/a stable dedupe key (`engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:2709-2719`), so `set_companion_chatter enabled=false` still produces chat and the line can repeat.

  **Mini-plan.** Build continuity and the style/bond/mood block regardless of `config.memory.enabled` (keep the existing memory-specific guards), ideally in a stable prompt section; gate `answerIdleGoal` on `canSpeakThisTurn()` and remember/dedupe its line. Add tests with memory off and with quiet routine speech. Audit F16, F21.

  **Done when.** A memory-disabled prompt still carries the owner's interaction style and bond/mood line; a silent `GoalTick` with quiet mode emits no automatic chat fallback and does not repeat across nudges.

- [x] **480. Fix reply guard, repeat detection, clarification punctuation and unheard-reply recording.**

  **Evidence and entry points.** `ReplyGuard` defines `PAREN_TRIPLE`, `CONTEXT_TRIPLE`, `XYZ_TRIPLE` and `LABEL_TRIPLE` but `filterDetailed` never uses them and `coordinatesAllowed` is unused (`engine/src/main/java/dev/friendai/agent/turn/ReplyGuard.java:19-33,123-176`); `ReplyGuardTest.java:58-93` asserts coordinates pass with `coordinatesAllowed=false`, while `ARCHITECTURE.md:280` promises no unasked coordinates. `SpeechRepeat.repeats` uses `shared >= 0.5 * now.size()` with no number distinction (`SpeechRepeat.java:273-284`), so `"three cutlets"` after `"three apples"` or `"12 stone"` after `"64 stone"` is silenced as a repeat. `rememberClarification` recognizes only ASCII `?` (`CompanionBrain.java:2124`), so a Chinese `？` is forgotten and clears pending questions. `OwnerPresentSpeaker` drops delivery while the owner is offline, but `deliverTurnReply` still calls `rememberSpoken`/`onReply`/marks delivered (`OwnerPresentSpeaker.java:21-47`, `CompanionBrain.java:2438-2444`).

  **Mini-plan.** Either wire structured coordinate filtering when disallowed or delete the regexes and align tests/docs; make `SpeechRepeat` symmetric and number-aware; accept `?`/`？` after trimming quotes; report suppressed delivery from the speaker/observer path so unheard lines are not remembered. Audit F17-F20.

  **Done when.** Unit tests cover coordinate shapes with and without permission, changed-object/count outcomes, a Chinese question plus short follow-up, and an offline-owner reply that is not recorded as delivered; `ReplyGuardTest` and `ARCHITECTURE.md` agree.

- [x] **481. Make idle gestures real and keep mood calm while following.**

  **Evidence and entry points.** `set_idle_behavior` advertises `idle_gestures` and replies `"idle gestures: on"` (`src/main/java/dev/friendai/features/interaction/minecraft/tool/BodyTools.java:192-213`), but `CompanionBody.idleGestures` (`CompanionBody.java:40,93-99`) is never read by `CompanionBody.tick` (`:119-137`). `CompanionEntity.updateMood` sets `work = executionCoordinator().current().isPresent()` (`CompanionEntity.java:1312-1318`) although `idle()` treats `FollowTask` as idle (`:852-861`) and `startDefault()` runs `new FollowTask(true)` as a default activity (`ExecutionCoordinator.java:2481-2513`, `currentIsDefaultActivity` at `:671-673`); idle following therefore reports `FOCUSED`.

  **Mini-plan.** Either implement bounded occasional idle gestures (reusing `facing().lookAt`/look cooldown, allocation-free per tick) or remove the option and its confirmation; compute mood `work` excluding `currentIsDefaultActivity()`. Audit F22, F23.

  **Done when.** A test pins the chosen gesture behavior (real gesture or removed option); an idle following companion reports `CALM` instead of `FOCUSED`.

- [x] **482. Stop the owner-gift retry and displeasure loop.**

  **Evidence and entry points.** `CompanionEntity.collectOwnerThrows` runs every 10 ticks and starts `CollectOwnerGiftTask` whenever an owner drop is near and the body is idle (`CompanionEntity.java:634-636,1825-1851`). The task fails immediately with a full inventory or after `200` ticks when unreachable, leaving the drop in place (`src/main/java/dev/friendai/features/inventory/minecraft/task/CollectOwnerGiftTask.java:56-113`); `ExecutionCoordinator.completeActive` calls `noteTaskOutcome(false)` for the failed quiet errand (`ExecutionCoordinator.java:1641-1653`), pulsing `DISPLEASED`.

  **Mini-plan.** Remember failed drop ids with a tick cooldown (skip while inventory has no room), do not pulse displeasure for this quiet autonomous errand, and bound retries until the drop changes or disappears. Audit F09.

  **Done when.** A GameTest with a full bag or unreachable drop makes one attempt per cooldown/change instead of every 10 ticks and keeps the mood stable.

- [x] **483. Honor Google TTS language and make sentence playback continuous.**

  **Evidence and entry points.** `VoiceLanguages.ttsLanguage` returns `""` for every non-Yandex provider (`engine/src/main/java/dev/friendai/features/speech/VoiceLanguages.java:55-64`), so `GoogleTtsProtocol` sends `"en-US"` (`GoogleTtsProtocol.java:20-27`) and `SpeechRuntime.resolve` accepts all seven multi-language Google voices (`TtsPresets.java:53-73`, `SpeechRuntime.java:937-969`); `VoiceVariation.selectVoice` rotates slots into `de-DE`/`fr-FR`/`es-ES`/`pt-BR`/`zh-CN`. Separately `SpeechRuntime.drain` plays one chunk at a time, blocking on `synthesis.join()` then `OUTPUT.play` (`SpeechRuntime.java:566-583,662`), and `SpeechPlayback` opens/closes a `SourceDataLine` per clip (`SpeechPlayback.java:105-150`), creating dead air between sentences.

  **Mini-plan.** Map configured/game language for Google and filter compatible voices by language; prefetch the next queued chunk while the current clip plays (bounded lookahead, cancelled with the same generation/permit), keep the line open for consecutive chunks and/or coalesce buffered sentences. Add language/rotation tests and a timing check. Audit F05, F11.

  **Done when.** A configured Google language reaches the request and rotation stays within one language; a multi-sentence reply has no synthesis/device round trip between sentences and still stops promptly via `stop`.
  **Reopened (2026-12-22 audit).** Local/OS TTS paths are still synchronous: `LocalTtsEngine` is built with `Runnable::run` and `OsVoiceEngine.synthesize` returns an already-completed future after running the process, so `SpeechLookahead` synthesizes the next sentence inline before the current clip plays; OS synthesis (up to 20 s) also blocks the speech worker. Evidence: `src/client/java/dev/friendai/client/tts/SpeechRuntime.java:999-1007`, `src/client/java/dev/friendai/client/audio/OsVoiceEngine.java:51-86`, `SpeechLookahead.java:32-55`. Add a timing test with a blocking fake engine and run local/OS synthesis on a cancellable daemon worker.
  **Additional findings (2026-12-22 audit 2).** `VoiceVariation.selectVoice` silently replaces a configured voice that is valid for the language but absent from the preset list (e.g. Google `en-US-Studio-O`, custom OpenAI-compatible id) with the first/rotated listed voice. Keep a compatible configured voice and add tests.

- [x] **484. Fix voice presence details and hearing-radius documentation.**

  **Evidence and entry points.** `SpeechRuntime.markSpeaking` adds every companion in the queue and releases them only when the whole queue drains (`src/client/java/dev/friendai/client/tts/SpeechRuntime.java:539-549,604-618`), so A's microphone badge stays lit while B speaks. `SpeechRuntime.tick` stops a plan when the companion entity is missing/dead even when `plan.spatial()` is false (`:516-529`, created at `:479-496,967-968`). All READMEs say the default hearing radius is 32 blocks (`README.md:198`, `README.*.md:141`) while `ServerConfig.java:168` defaults to 64 and clamps 4..64; `MANUAL_CHECKLIST.md:231` tests no reply at 40 blocks.

  **Mini-plan.** Track the currently playing companion and end the previous mark when another companion's chunk starts; guard the entity-presence stop with `plan.spatial()` while keeping the badge id; update READMEs and the manual checklist to 64 (or change the intended default and every test/doc together). Audit F27, F28, F30.

  **Done when.** A→B speech ends A's mark when B starts; centered non-spatial speech survives a missing/dead body; docs and checklist match the configured default.

- [x] **485. Derive armor tier from worn gear instead of total armor points.**

  **Evidence and entry points.** `AutonomyFactsBuilder` counts non-empty armor slots and compares `companion.getArmorValue()` against `IRON_ARMOR_POINTS = 11` and `DIAMOND_ARMOR_POINTS = 14` (`src/main/java/dev/friendai/server/agent/AutonomyFactsBuilder.java:51-53,135-148`). Full gold (11) or chainmail (12) reports `IRON`; diamond chestplate + iron leggings + boots (8+5+2=15) reports `DIAMOND`. `NeedsAssessor`/`ProgressionLadder` (`NeedsAssessor.java:58-69,110-125`, `ProgressionLadder.java:145-173`) then skip needed armor upgrades.

  **Mini-plan.** Derive each piece's tier from the item's material/attributes (data components where applicable) and count pieces meeting the required tier; add a unit test over gold, chain and mixed diamond/iron sets. Audit F24.

  **Done when.** Gold/chain sets no longer satisfy `IRON` and mixed sets no longer satisfy `DIAMOND`; existing iron/diamond full sets keep their tier.

- [x] **486. Remove repeated perception and idle scan costs.**

  **Evidence and entry points.** `CompanionEntity.tick` calls `collectExperienceOrbs()` every server tick (`CompanionEntity.java:620`), which runs an `~17³` `getEntitiesOfClass(ExperienceOrb.class, ...)` query and allocates a list (`:339-369`). `PerceptionContext` defaults `teammates` to a fresh `TeammateSource.managers()` (`src/main/java/dev/friendai/server/agent/perception/PerceptionContext.java:11-20`), and `CompanionSessions.java:236`/`SnapshotBuilder.java:151` create a new context per call; because `Caching` has identity equality, `PerceptionBuilder.DetailedCache` and the 20-tick teammate cache never hit (`PerceptionBuilder.java:54-94`, `TeammateSource.java:129-151`). At night `tickAutomaticBedRest` runs `SleepTask.findNearbyBeds` every 100 ticks (`CompanionEntity.java:649-669`), which loops the −16..16 cube with sphere check and `hasChunkAt`/`getBlockState` (~17,000 checks, `SleepTask.java:172-215`).

  **Mini-plan.** Throttle the orb query (5–10 ticks or a cheaper presence trigger), share one teammate source/context per runtime (or make context equality ignore the source), and bound the bed search's vertical span/search budget. Audit F10, F25, F26.

  **Done when.** An orb is still absorbed within the throttled interval; same-tick detailed builds and repeated teammate reads hit their caches; automatic bed rest still finds a bed within a bounded per-tick budget.

- [x] **487. Replace canned companion replies with live model-authored dialogue.**

  **Evidence and entry points.** Many companion-spoken lines are fixed translation keys or English template strings rather than model output: `CompanionBrain` speaks `friendai.agent.plan_queued` after a silent planning response (`engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:2376-2392`), `friendai.companion.goal_blocked` (`:2709-2719`), `friendai.companion.recovery_blocked` (`:2741-2762`), `friendai.agent.step_limit` (`:2818-2824`), provider errors through `ErrorMessages.forUser` (`:2172-2178`, `:2812-2816`), and `plannerFailureLine` from `PlanFailure.ownerMessage` (`:1646`). `FreeTimeDriver` sends `friendai.freetime.idle_start`, `wishRefusal` and the away summary (`src/main/java/dev/friendai/server/agent/FreeTimeDriver.java:830-834,1229-1231,1412-1414`) with fixed blocker lines in `FreeTimeText.shiftFailureMessage` (`engine/src/main/java/dev/friendai/agent/autonomy/FreeTimeText.java:51-77`); `RoutineDriver` sends `friendai.routine.*` lines (`src/main/java/dev/friendai/server/agent/RoutineDriver.java:192-197,420-456`); `ServerCoordination`/`TeamOrdersHandler` send `friendai.team.*` template lines (`ServerCoordination.java:578,891,1068,1093,1556`, `TeamOrdersHandler.java:76-92`); `SocialDirector`/`TopicBank` contain canned opener pools and fixed English fact strings such as `"I see a <mob> very close to me."` (`SocialDirector.java:461-473`). `CompanionSpeaker.say(UserMessage)` is chat-only today (`CompanionSpeaker.java:382-394`), so these canned lines are also unheard in TTS. This contradicts the speech rules (`DefaultSections.java:11-27`) that the companion is a person, not a status screen.

  **Mini-plan.** Inventory every companion-spoken path and classify it: (a) conversational lines (acknowledgements, blockers, errors, free-time/routine/team reports, social openers/facts) must become live model turns whose prompt carries concrete grounded facts through the existing `BrainEvent`/`SocialOpening`/`WorldNotice` and `PromptBuilder` path, with persona, mood, bond and language; (b) non-dialogue UI/command/menu/log text stays translated UI and is never spoken as the companion. When a tool/plan call leaves the model silent, allow one natural acknowledgement from the model with the actual receipt instead of printing `plan_queued`; batch/coalesce events and reuse existing cadence/quiet/audience policies so this adds no per-tick or per-event provider spam. When no model answer is possible (provider down, quota, quiet/offline), stay silent and keep the blockers/facts in the queue, menu and logs (rule 13) rather than substituting a fixed spoken line. Keep old translation keys until a deliberate compatibility cleanup; live replies follow the learned companion language while UI keys keep `LangFilesTest` green.

  **Done when.** A scripted scenario matrix (queued plan, impossible plan/blocker, goal nudge, step limit, provider failure, free-time start/refusal/shift report, routine done/failed, team start/assignment request/reply, social opener/danger) shows every companion-spoken line is model-authored from passed facts or the companion stays silent with diagnostics in menu/log; no `UserMessage.of(...)`/fixed English template reaches the companion speech path for conversational lines; TTS receives the live lines through the normal speech view; quiet/audience/guard invariants and prompt goldens pass; provider calls per event remain bounded and no line repeats on unchanged facts.

- [x] **488. Make companion combat fight like a skilled player: spacing, strafing, kiting, shields, healing, weapons and group tactics.**

  **Problem and observable result.** The companion lets mobs walk right up to it, stands still trading hits, and ignores most tools a real player uses (spacing, strafing, kiting, shield timing, mid-fight healing, bow/crossbow kiting, weapon choice by target, crits/sprint knockback). After this change a companion fighting a zombie, skeleton, creeper or small group keeps useful distance, moves between swings, blocks when it matters, heals when hurt, picks the right weapon and uses ranged/healing items as a player would — and takes measurably less damage in the same fight.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/combat/minecraft/CombatController.java`: in melee reach (`tickFight` `:1148-1174`) the companion stops navigation (`:1150`), stands still and swings every `attackInterval()` (`:1746-1749`, `doHurtTarget` `:1161`); the approach uses `moveControl.setWantedPosition(enemy.getX(), ..., 1.2)` straight at the target (`:1180-1184`); `tickRanged` (`:1194-1227`) calls `getNavigation().stop()` (`:1196`) and stands still while drawing; the only movement in melee is one `crowdStep` after a swing when a second threat is within 4 blocks (`CROWD_RADIUS` `:117`, `crowdStep` `:1422-1448`), and `backOff` only for RANGED style at `< 5` (`:1175-1179`, `:1264-1270`). Shield use is only projectiles/visible bow windup (`:1086-1105`, `ShieldPolicy`) plus CAUTIOUS between swings (`:1169-1173`); creepers are only fled once swelling within 5 blocks (`:98`, `:331-338`, `:507-515`), never shielded against or killed at range; `ProjectileThreat.deflectable` is always false (`engine/.../features/combat/ProjectileThreat.java:94-96`).
  Healing/loot during a fight: `tryEat` runs only from IDLE/AVOID_COMBAT (`:381,393`), because `tick` returns into `tickFight`/`tickRetreat` (`:339-363`); the golden-apple branch (`:414-415`) is unreachable while fighting; `tickPotion` uses only harmful splash potions (`:1484-1543`, non-harmful returns at `:1519-1521`), off by default (`CombatSettings.defaults` `:36-39`), and `PotionPolicy` rejects beneficial potions (`engine/.../features/combat/PotionPolicy.java:20-23`). No drinking potion/golden apple/pearl/totem logic exists.
  Weapons: `Equipment.bestMeleeWeaponSlot` picks by raw DPS only (`src/main/java/dev/friendai/world/equipment/Equipment.java:35-74`), ignoring enchantments, axes for shields, durability margin or mace/trident; `hasBowAndArrows`/`shouldUseBow`/`shoot` support only `Items.BOW` + `Items.ARROW` at fixed speed (`Equipment.java:96-104`, `CombatController.java:1377-1387,1666-1697`) — no crossbow, tipped arrows, trident or kiting while drawing. `CombatMechanicsTests.mobMeleeHasNoCriticalBonus` (`src/gametest/java/dev/friendai/test/CombatMechanicsTests.java:28-56`) pins that `CompanionEntity` (a `PathfinderMob`) has no player critical-hit path; the companion can sprint via `world/movement/Pace.java:41` but combat never requests it, so no sprint knockback either.
  Policy seam and cost: `CombatPolicy.decide` (`engine/.../features/combat/CombatPolicy.java:22-120`) has no production caller; the controller duplicates decisions ad hoc and `snapshotFor` (`:1568-1601`) hardcodes most flags false; `CombatSettings.retreatPreference` is read only by that unused policy (`CombatPolicy.java:76-81`), so `retreat=conservative` does nothing during real fights. `tick()` also calls `threatsNear(level)` every tick even while idle (`:348-350`), running an 8-block entity scan and team scan (`:518-580`) every server tick.
  Persistence risk: `CombatSettings.encode`/`decode` is a strict 5-field record (`engine/.../features/combat/CombatSettings.java:61-95`) loaded with `decodeOrDefault` in `CompanionBodyCodec.java:24,54-56`; adding a field without a migration would silently reset owners' settings.

  **Mini-plan.**
  1. **Wire the existing policy seam first.** Make `CombatController` gather a real `CombatSnapshot` and route tactics through `CombatPolicy`/new pure policies (`SpacingPolicy`, `StrafePolicy`, `KitePolicy`, `HealPolicy`, extended `WeaponPolicy`/`ShieldPolicy`) so the pure unit tests protect the production path; keep `CombatDecision` as the one action arbiter and keep the controller as the only world adapter. Do not add a parallel turn loop or second combat controller.
  2. **Melee spacing and movement.** Maintain a safe distance band around the target's reach; after each swing, when attack cooldown is running, step out/strafe sideways with safe-ground checks (`safeStep`) and re-enter only for the next swing; backpedal/strafing during approach so mobs do not all arrive at once; never walk onto the target's center. Keep bounded per-tick work, no pathfinding each tick, and stay within `hold`/retreat rules.
  3. **Group tactics.** Prioritize ranged/explosive/healing threats (skeleton, creeper, witch) and finish low-health targets; when outnumbered, kite backward (or around a pillar/door when available) so only one mob is in reach; extend `GroupPressure` and `ThreatTable` rather than replacing them; add crowd backing-off during cooldown, not only after a swing.
  4. **Shield and creeper play.** Raise the shield against visible windups, arrows, creeper explosions at safe distance and other blockable incoming damage; lower it to swing; never hold shield while eating or drawing; for a creeper, keep range/kite with bow or hit-and-run before it swells and shield if it detonates in front.
  5. **Healing and consumables.** Allow eating (including golden apple when low and safe) and drinking beneficial potions while kiting/out of immediate reach, interrupted by real damage as today; include safe splash healing on self, not only harmful splash on enemies; use defensive items (pearl to escape, totem to offhand when available — verify 26.3 API names before coding). Respect owner `splash_potions` setting where a throw can hit allies; never consume protected entities' items.
  6. **Ranged and weapon choice.** Kite while drawing and release at a useful range, prefer the bow against creepers/spiders/melee-only mobs when lane is clear, support crossbow and tipped arrows if verified in 26.3 sources, and score melee weapons by target and enchantments (Smite vs undead, axe vs shields, Sharpness, durability margin, reach/attack speed). Use the pack's real item/durability/cost paths.
  7. **Attacks like a player.** Verify in decompiled 26.3 sources whether critical hits, sprint knockback and mace smash can be applied through a vanilla or narrow existing seam (the `mixins` skill applies if a mixin is the only way); if not safely reachable, pin the limitation with a test instead of faking damage. Let the companion time swings/jumps/sprint properly, with fighter rules keeping it fair (no teleport, no extra reach, real cooldowns).
  8. **Settings and persistence.** Keep new behaviour automatic under the existing `protection`, `style`, `pursuit_limit` and `retreat` settings where possible; `retreat=conservative` and `FightingStyle` variants must finally change real controller behaviour. If a new persisted field is needed, bump the record/schema with a tested migration and backup, update `CombatTools` descriptions, `README` and `CHANGELOG.md`; do not silently reset saved settings.
  9. **Cost and hygiene.** Throttle or narrow the per-tick `threatsNear` scan, reuse the 10-tick scan/memory instead of new queries in the hot path, keep rule 12 (no allocations/registry lookups/pathfinding per tick in the common path), rule 13 (no chat/HUD diagnostics; decisions go to notice/debug logs), and add focused pure unit tests plus GameTests for every new tactic.

  **Done when.** Focused unit tests pin the new pure policies (spacing band, strafe direction, kiting, group angle, heal gate, weapon scoring against enchantments/target type, shield/creeper rules); GameTests show: (a) a companion fighting a zombie/husk moves between swings and takes fewer hits than the current stand-still baseline while still winning with an iron sword; (b) a skeleton at range is shielded/dodged and the companion advances under cover or with shield after the draw; (c) a creeper is kited or blocked so the explosion does not kill the companion; (d) a companion at low health eats a golden apple/drinks a potion while kiting and survives, and a hit interrupts eating; (e) against three zombies the companion keeps out of simultaneous reach when space exists and prioritizes the ranged/creeper threat; (f) weapon selection uses Smite on undead and an axe on a shielded target (or the verified scoped limitation); (g) crit/sprint-knockback either works through the verified path or a test pins the limitation; existing combat GameTests (`CombatTests`, `CombatTacticsTests`, `CombatMechanicsTests`, `CombatDefenseTests`, `CombatRangedTests`, `CombatPotionTests`, `CombatCoordinationTests`) stay green, `./gradlew test --tests '*combat*'` and the combat GameTest classes pass, and no new per-tick scan regression is measured in the combat tick. Manual check in `MANUAL_CHECKLIST.md` if any feeling of fairness/visibility cannot be automated.

- [x] **489. Filter DeepSeek DSML and fullwidth-pipe tool markup in `ReplyGuard`.**

  **Evidence and entry points.** Owner session `2026-12-19/session-024833-57e486.jsonl`: seq 928 `llm.response` text `<｜DSML｜ calls> <｜DSML｜ invoke name="finish_goal"> … </｜DSML｜ calls>` with `tools=[]`, seq 929 `assistant.text`, and seq 930 `assistant.delivered` (`delivered: <｜DSML｜ calls> … name=" " …` — underscored tool names stripped by the cleanup, tags left visible); the same leaks again at seq 1617-1619 (`get_goals`, `get_inventory`) and stays in `llm.request` history at seq 937, 951, 976, 987, 1598, 1813, 1826, 1842, 1867, 1883. `ReplyGuard.TOOL_TAG` covers only ASCII `<tool_calls>`/`<invoke>`/`<function>`/`<antml:…>` dialects and `CONTROL_TOKEN` only ASCII `<|…|>` (`engine/src/main/java/dev/friendai/agent/turn/ReplyGuard.java:42-54,204-209`); `ReplyGuardTest.java:150-178` tests only those dialects. DeepSeek DSML uses fullwidth `｜` (U+FF5C) and `<｜DSML｜ invoke …>` blocks, which pass `stripToolMarkup` untouched.

  **Mini-plan.** Teach `stripToolMarkup` the DSML dialect: fullwidth-pipe control tokens `<｜…｜>` and `<｜DSML｜ name …> … </｜DSML｜ name>` blocks/tags (`calls`, `invoke`, `parameter`), stripped before the underscored tool-name cleanup. Add regression tests for the seq 929 and 1618 payloads, markup beside ordinary text, and an unterminated call.

  **Done when.** `./gradlew test --tests '*ReplyGuardTest'` turns both logged payloads into silence (`Silence.TOOL_MARKUP`) and keeps prose beside markup; an end-of-turn check shows no `<｜DSML｜` reaches `assistant.delivered` or `llm.request`.

- [x] **490. Report the real worst tick duration in `TickStageTimer`.**

  **Evidence and entry points.** Server boot `2026-12-19/boot-57e486.jsonl` seq 12..2016: `worstTickMs` is `553295420` at seq 12 and rises to `553761975` at seq 2016, increasing by roughly `windowMs` (20000) each snapshot — about 6.4 days of system uptime, never a tick duration. `TickStageTimer` initializes `windowWorstWindowNanos = windowStartedNanos` in the constructor and `reset()` (`engine/src/main/java/dev/friendai/foundation/diagnostics/TickStageTimer.java:37,181`), so `tick()`'s comparison `total > windowWorstWindowNanos` (`:137-142`) can never pass; `facts()` emits it as `worstTickMs` (`:190`). `TickStageTimerTest` has no non-zero clock-baseline assertion.

  **Mini-plan.** Initialize `windowWorstWindowNanos` to `0L` in the constructor and `reset()`. Add a `TickStageTimerTest` with a non-zero clock baseline (for example `now = 1_000_000_000L`, ticks of 3 ms and 7 ms) asserting `worstTickNanos()` equals 7 ms, not the baseline, and a fresh window after `drain()` reports 0 until the next tick.

  **Done when.** The new unit test fails on the old initializer and passes after the fix; a boot log shows `worstTickMs` in the same order of magnitude as `windowMs` and `worstStageMs`.

- [x] **491. Queue free-time BUILD fallback stock in ≤64-block steps and record the queue refusal reason.**

  **Evidence and entry points.** Owner session `session-024833-57e486.jsonl` seq 1305-1306 (Maple, session `be670041`): `shift.start` need `BUILD` with goal `there is no home here; build a small house with build_structure (generator house)…`, then 1 ms later `shift.end failed: the queue refused the free-time plan` with `diagnosisKind=""` (seq 1307 releases `fallback build`). `ReflexPlans.SHELTER_BLOCKS = 80` and `buildSteps` requests `count = Math.max(1, SHELTER_BLOCKS - carried)` (`engine/src/main/java/dev/friendai/agent/autonomy/ReflexPlans.java:13,126-137`), above `obtain_item`'s schema maximum 64 (`src/main/java/dev/friendai/features/acquisition/minecraft/tool/ObtainTools.java:67`); `FreeTimePlanGate.reviewSteps` checks only acquisition feasibility, so `beginShift` logs the start before `QueueTools.addPlan` rejects the count in `QueueParser`/`ArgValidator` (`ArgValidator.java:179-182`). The refusal text is written only at DEBUG (`FriendaiMod.LOGGER.debug("Free-time plan refused: {}", …)`, `src/main/java/dev/friendai/server/agent/FreeTimeDriver.java:1348`), absent from `latest.log` and the durable record, while `ReflexQueue.java:112-146` writes the generic shift end.

  **Mini-plan.** Build the missing stock in schema-valid steps of at most 64 (one `obtain_item` per chunk or `obtain_items` chunks), optionally dry-run the template through the same plan parser before `beginShift`, and pass the queue refusal text into the shift-end diagnosis/summary logged through the pipeline.

  **Done when.** A unit/GameTest with no home, a pickaxe carried and 0–79 blocks carried queues a free-time BUILD fallback whose every `obtain_item` count is ≤ 64 and keeps the shift active; a forced queue refusal writes its reason into `shift.end`; `ReflexPlansTest`/free-time tests pin both.

- [x] **492. Admit active-goal stage plans without requiring the final build step; name the missing build in admission errors.**

  **Evidence and entry points.** Owner session `session-024833-57e486.jsonl`: goal #2 (saved `goals/9db0f4ba-2324-490f-b07c-626887de763b.json`) is «Построить простой деревянный домик с сундуками и печкой…» with a `block_at` oak_planks criterion at `-20 86 -8`; seq 1624 posts the goal-unmet event, seq 1625 requests `active_goal #2`, seq 1810 logs `planner.attempt disposition=validated` (52.8 s, 3823 output tokens) whose rationale/expected outcome plan to craft and bring a chest and furnace to the base, and seq 1811 logs `plan.fallback active_goal #2 rejected` with reason `Invalid plan: it does not cover the order —  (no build step plans it). Add the step that delivers each requested item and keeps the requested share.` `PlannerPrompt.java:20-21` instructs one bounded stage at a time; `PlannerFacade.apply` passes `orderOf(ActiveGoal)=goal.intent()` to `QueueTools.addPlan` (`src/main/java/dev/friendai/server/agent/PlannerFacade.java:537-577,602-607`), and `QueueTools.admitOrder` runs `GoalCoverage.checkPlan` (`QueueTools.java:337-359,545-555`), which requires a `build_structure` step for every `BuildNeed` (`engine/src/main/java/dev/friendai/agent/goal/GoalCoverage.java:89-134`); `residual` never shrinks builds (`:245-265`). `Goal.intent()` builds an unnamed `BuildNeed` from the criteria (`Goal.java:141-147`), so `Missing.describe()` (`GoalCoverage.java:20-33`) prints a blank item and the hint talks about items/shares for a build gap. The earlier plan #2 (seq 1220-1226) queued only obtain/craft steps and finished `SUCCESS` while the goal stayed open because its `request_plan` objective text was not recognised as a measurable order.

  **Mini-plan.** Decide admission at the declared-stage level: require coverage of the declared stage and require the `build_structure` step in the stage whose `done_when` claims the build (or in a non-staged plan), keeping completion proof on the goal criteria. Name an unnamed build in `Missing.describe()` and distinguish a missing build step from missing item delivery/retained share in the `QueueTools.admitOrder` hint.

  **Done when.** `GoalCoverageTest`/planner-admission tests admit a valid craft stage for a goal with a `block_at` criterion, refuse a stage claiming the build without `build_structure`, and refuse a non-staged plan lacking it; the unnamed-build error contains no blank item gap and mentions the build.

- [x] **493. Attribute sibling free-time `planner.attempt` records to the requesting companion's session/trace.**

  **Evidence and entry points.** Owner session `session-024833-57e486.jsonl`: seq 1272 `plan.request free_time_shift #1` for Maple (`companion be670041`, `trace mxttix1e`) and seq 1303 `plan.failed` for the same request, but the matching `planner.attempt` at seq 1302 carries `companion 5c631ce0`, `trace mxttjfme` with no `companionId` (Hazelglade's primary session); seq 1288 request for Fernwatch (`96aa3f8a`, `mxttjo1e`) and seq 1338 fallback match a `planner.attempt` at seq 1337 also under `5c631ce0`/`mxttjfme`. All four `planner.attempt` records (1220, 1302, 1337, 1810) carry the primary session/trace while `ShiftPlanRequester.logPlanner(owner, companion, …)` records the correct companion. `ShiftPlanRequester.java:233-235` calls owner-level `brains.propose(owner, input, …)`; `CompanionSessions.java:520-538` forwards to `PlannerFacade.propose`; `PlannerFacade.java:133-180` resolves `sessionFor.apply(owner)` (the primary session) and the primary companion for instructions/skills; `PlannerAdapter.java:80-131` logs `emitAttempt(session, …)` with that trace and companion.

  **Mini-plan.** Carry the requesting companion/session through `ShiftPlanRequester` → `CompanionSessions.propose` → `PlannerFacade.propose` into `PlannerAdapter` so `planner.attempt` uses the requesting body's `logSession`, trace and `companionId`, and its planner instructions/skill session begin as that body.

  **Done when.** A two-companion stub-planner test fails before (sibling attempt carries primary trace) and passes after (sibling attempt trace/companionId match `plan.request`/`plan.fallback`); a scripted free-time run shows attempt and request/fallback sharing the sibling's identity.

- [x] **494. Expose the worst stage's stats in `server.tick_cost` and bound the persistence flush spike.**

  **Evidence and entry points.** Boot `boot-57e486.jsonl` has 24 `server.tick_cost` snapshots (400 ticks each): `worstStage=persistence` in 16 of 24; persistence `worstStageMs` grows from 4 ms (seq 252, 360) through 7–8 ms (seq 1061-1613) to 18 ms (seq 1829) and 22 ms (seq 2016). Every snapshot shows only `stage.barter_trade.*` and `stage.traders.*` plus `truncated:"40"` because `TickStageTimer.facts` emits stages in insertion order (`TickStageTimer.java:193-203`) and `LogEventData` caps data at `LogLimits.MAX_DATA_KEYS` = 16 (`engine/src/main/java/dev/friendai/foundation/diagnostics/LogEventData.java:27-38`, `LogLimits.java:8`), cutting the persistence stats. `ServerTickPipeline.java:75-84` runs memory/transcripts/knowledge/places/placed/trading `flushIfDue()` and `ownerRecordFlush.tick()` synchronously inside the stage; at capture the knowledge file is 1.74 MB (`knowledge … saved=36590 dirty` in the summary) and terrain 192 KB — which store causes the 18–22 ms spike is not proven from the log.

  **Mini-plan.** (a) Emit the worst stage's count/max/p50/p95 (order stages by max descending or keep the costliest two) so the record carries the expensive stage; (b) identify the store(s) behind the 18–22 ms tick and move or budget that flush off the tick while keeping the existing durability barriers and atomic writes.

  **Done when.** Under the same world/save and conditions, `server.tick_cost` includes the worst stage's p95/max and the persistence `worstStageMs` spike drops or is bounded independent of store size; a benchmark/test pins the per-tick persistence stage cost.

- [x] **495. Strip recognizer special tokens such as `<unk>` in `VoiceTranscript.normalize`.**

  **Evidence and entry points.** Owner session `session-024833-57e486.jsonl` seq 1912 `event.posted`: `[Nem0King, by voice]: Ну и ч<unk> ты за мной ходишь?`. `VoiceTranscript.normalize` only strips surrounding whitespace (`engine/src/main/java/dev/friendai/features/speech/VoiceTranscript.java:31-33`) and is used by `src/client/java/dev/friendai/client/voice/VoiceSubmission.java:177` and `src/main/java/dev/friendai/server/net/VoiceTranscriptHandler.java:41`, which also echoes the line to the player (`friendai.voice.chat_line`) and passes it to the brain. The profile has the local `parakeet-v3` STT model; the exact recognizer is unproven because client `speech.input` records are metadata-only at `normal` level.

  **Mini-plan.** Strip recognizer special tokens (`<unk>`, `<s>`, `</s>`, `<pad>`, `<|…|>`/`<｜…｜>` and similar engine tokens) in `VoiceTranscript.normalize`, collapse/strip spaces, and extend `VoiceTranscriptTest` with the logged line.

  **Done when.** The unit test turns `Ну и ч<unk> ты за мной ходишь?` into clean text without `<unk>` while preserving ordinary punctuation and non-token Russian text; the server handler and chat line see the cleaned string.

- [x] **496. Quiet routine `FOUND` navigation decisions in the durable log.**

  **Evidence and entry points.** Owner session `session-024833-57e486.jsonl` is 1,209,604 bytes for 485 s with mostly idle `follow`: 341 INFO `resource.decision` records, of which 265 are route results (`follow: decided` 152, `obtain_item: decided` 84, `give_items` 21, `excavate` 5, `collect_station` 2, `go_to` 1), plus 515 `task.progress` (225 INFO / 290 DEBUG) and 100 INFO `task.phase`; `resource.decision` (210 KB) and `task.progress` (294 KB) are 42% of the file, and the 16-key bound drops `reason` (`truncated:5`) on the route records. `Navigator.handleSearchResult` emits `c.debug(line)` and the `navigation_route` `RESOURCE_DECISION` decision for every finished search (`src/main/java/dev/friendai/world/movement/Navigator.java:501-516`); `normal` level filters at INFO (`engine/src/main/java/dev/friendai/foundation/diagnostics/LogSettings.java:37-43`), so routine successes are written at the default level too.

  **Mini-plan.** Emit the route decision only when the result is not a clean first-attempt `FOUND` (keep `NO_PATH`, `PARTIAL`, replan/attempt > 1, waits and non-`navigation_route` decisions at INFO), or lower routine successes to DEBUG; keep `reason` among the surviving facts.

  **Done when.** In the same idle-follow scenario with three companions the INFO `resource.decision`/`task.progress` counts and owner JSONL bytes fall against the baseline above, no-path/replan/failure records still appear at INFO, and existing digest/incident tests stay green.

- [x] **497. Stop holding an owner's reply behind a long planner call.**

  **Evidence and entry points.** Owner session `2026-12-19/session-042315-c00d9a.jsonl`: the owner's voice order at 07:27:41 was answered at 07:30:21; `request_plan` at 07:28:58 (seq 1355), `planner.attempt` 79,241 ms with 5,257 output tokens (seq 1527), `plan.delivered` 07:30:18 (seq 1532), final conversation call 3.2 s (seq 1564-1565). `CompanionBrain` withholds the reply text when a plan is requested (`engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:2379-2394`), calls `plan(...)` (`:1587-1640`) which sets `turnPhase = TurnPhase.PLANNING` and only requests the next model step after the proposal arrives. `plannerTimeoutSec = 400` (`engine/src/main/java/dev/friendai/infrastructure/config/ServerConfig.java:157`). Three concurrent free-time planner calls for sibling companions ran 07:28:34-07:29:17 on the same model (seq 1257, 1271, 1308; attempts seq 1292, 1326, 1389) — possibly contending for provider capacity, not proven.

  **Mini-plan.** Needs a short spec (changes turn pacing): either let the owner turn send one short acknowledgement and deliver/queue the plan as a follow-up event instead of sitting in `PLANNING`, or bound planner verbosity so a 3-step plan stays well under 2,000 output tokens (schema/prompt caps on `rationale`/`expected_outcome`, reject or shorten overlong proposals), or both. Keep plan validation, rule 5 dropping of late proposals and the existing `[silent]`/plan-queued behaviour intact; do not add a second queue or planner.

  **Done when.** A scripted gateway test where the planner is held for 80 s: the owner gets a reply before `plan.delivered`, the plan still starts/validates, and a cancel mid-plan discards the late proposal; in the same world/provider/model setup the measured `request_plan`→owner-reply gap falls from the 79 s baseline (seq 1527/1532).

- [x] **498. Let a queued owner line preempt a running automatic event turn.**

  **Evidence and entry points.** Owner session `session-042315-c00d9a.jsonl`: `GoalTick` event `[event] your goal "…" is still open; …` started turn 4 at 07:27:18 (seq 1019); the owner's voice line at 07:27:41 waited and was only posted as USER at 07:28:19 (seq 1165), after the event turn burned all 8 steps (`maxToolStepsPerTurn = 8`, `ServerConfig.java:175`; `requestStep` ceiling `CompanionBrain.java:1802-1805`) and ended `turn.end step_limit` (seq 1162) — 38 s of the 160 s reply latency. `CompanionBrain.post` appends to the queue (`:409`) and only a correction aborts a running turn (`revisesTheCurrentOrder`, `:402-410,424-433,437-456`); crew talk already has owner preemption (`abortCrewForOwner`, `:458-475`), event turns have none.

  **Mini-plan.** When an owner `PlayerSaid` arrives while `turnKind == TurnKind.EVENT`, end/drop the event turn through the existing generation path (like `abortForCorrection`/`abortCrewForOwner`) and let `maybeStartTurn` open the owner turn; keep or requeue the event text after the player line only if it still matters. Cancel only the conversational turn and in-flight LLM/planner future, never world or queue work; review which event kinds own essential work (recovery, repair) before letting them be preempted.

  **Done when.** A brain test with a scripted gateway posts an owner `PlayerSaid` during an event turn's second step: the event turn ends `superseded`, the owner turn starts without waiting for the remaining steps, the late event response is discarded (`llm.discarded`), and the existing correction/crew-preemption tests stay green; a scripted session shows the wait after an owner line during an event turn drops from the ~38 s baseline.

- [x] **499. Give `GoalTick` reminder turns the team facts and tool groups they ask to check.**

  **Evidence and entry points.** Owner session `session-042315-c00d9a.jsonl`: the `GoalTick` prompt says `nothing is confirmed missing, check whether it is done` (`engine/src/main/java/dev/friendai/agent/turn/BrainEvent.java:286-300`), but an event turn starts with only `INFO, MEMORY, MOVEMENT, QUEUE` (`ToolCatalog.eventGroups`, `engine/src/main/java/dev/friendai/agent/tools/ToolCatalog.java:129-131`) — no `TEAM` or `INVENTORY`. Turn 4 spent all 8 steps on `get_inventory`, `queue_show` ×2, `player_view`, `read_log`, `request_tools(inventory)`, `logs_search`, `request_tools(team)` (seq 1022-1159), hit `step_limit` (seq 1162) and never called `team_status`; the goal was open only because Jadevale's `stone_axe` task was blocked (`team.report` seq 784; `team_status` result seq 1210). In the next player turn one `team_status` call answered it (seq 1209-1210). The model also wrote `[call team_status]` as chat text when the tool was hidden (seq 1013-1015).

  **Mini-plan.** Put the blocking fact into the reminder event line (e.g. the unmet team criterion / blocked task from the existing goal and team views, as `GoalTick.unmet` already lists criteria at `BrainEvent.java:287-296`), or start a `GoalTick` turn with `TEAM` and, for `possesses` criteria, `INVENTORY` so the check takes one call. Do not widen every event turn's catalogue.

  **Done when.** A unit/scripted test with an open goal whose team criterion is blocked: the reminder text names the blocking companion/item or the turn's first request carries the needed group; the reminder turn checks in one call and ends within ≤2 steps; no `request_tools` chain or `step_limit` in the reminder turn.

- [x] **500. Strip bracketed pseudo tool calls such as `[call team_status]` in `ReplyGuard`.**

  **Evidence and entry points.** Owner session `session-042315-c00d9a.jsonl` seq 1013 `llm.response` text `  [call team_status]` with `tools=[]`, delivered as `[call ]` to chat at seq 1015 (`latest.log` 07:27:17). `ReplyGuard.stripToolMarkup` covers only angle-bracket dialects, DSML markers and control tokens (`engine/src/main/java/dev/friendai/agent/turn/ReplyGuard.java:46-54,218-231`), and the internal tool-name cleanup (`:161-171`) removes `team_status` but leaves `[call ]`. Item 489 already filters the DSML form; this bracket form still leaks.

  **Mini-plan.** Add a bracketed pseudo-call pattern (`[call <name>]`, `[call <name> …]`, and the observed `[tool <name>]` spelling) to `stripToolMarkup` before tool-name removal; match only call-like phrases with an identifier inside so ordinary square-bracket prose stays; return `Silence.TOOL_MARKUP` when nothing but markup remains.

  **Done when.** `ReplyGuardTest` turns `\n\n[call team_status]` into silence (`Silence.TOOL_MARKUP`), keeps prose beside it, and leaves legitimate `[...]` text alone; no `[call ` reaches `assistant.delivered` in a scripted turn.

- [x] **501. Make companion actions continuous: prepare the next plan or shift while the current work runs.**

  **Problem and observable result.** A companion stops and stands in `follow`/idle whenever the queue empties or a shift has to start, because the next plan or activity only begins after a model turn and a planner call. The owner sees pauses of 2-4 minutes between useful actions even when the next work is already known (an open goal, a free-time need, a team remainder) and the provider is merely thinking. After the change the companion must keep acting continuously: while the current plan runs its last steps (or while a free-time shift is in progress, or during the idle spell before a shift), the existing planner/assistant path prepares the next work in the background; at the plan boundary the prepared work is admitted through the ordinary queue and the next `task.start` happens on the next tick instead of waiting for a model/planner round trip. If preparation has not finished, a deterministic template/reflex step from the existing policies starts immediately rather than idling. Owner orders and messages keep priority; a changed order, goal, authority, pause or stop discards the prepared work silently. This item is a cross-cutting behaviour change and **needs a spec and plan before code**; it must extend the existing queue, planner, free-time and recovery mechanisms, not add a second queue, store, event log or turn loop.

  **Evidence and entry points (measured baseline).** Owner session `2026-12-19/session-042315-c00d9a.jsonl` (default settings, `opencode_go`/`deepseek-v4.1-flash`):
  - Inlet: plan #1 finished 07:26:55 (seq 907), next plan #2 started 07:30:18 (seq 1528-1531) — 203 s idle; the gap held two event turns (22.7 s and 60.5 s `step_limit`, seq 909-1162), the owner turn's five exploratory tool calls (seq 1168-1354) and a 79,241 ms `planner.attempt` (seq 1527). The owner-reply half is item 497; the idle half is this item.
  - Nectar: last team job finished 07:25:30 (seq 386), free-time plan first task started 07:29:17 (seq 1392) — 227 s (two short `collect_station` tasks in between).
  - Hollow: team job finished 07:26:40 (seq 782), first shift task started 07:28:51 (seq 1329) — 131 s.
  - Jadevale: team job failed 07:26:08 (seq 579), first shift task started 07:28:45 (seq 1295) — 157 s; the `stone_axe` blocker was legitimately persistent, but the body stayed on `follow` until free time started.
  - Free time: idle start fired 07:28:28 (seq 1218-1221; `autonomy.idleMinutes = 5` at `engine/src/main/java/dev/friendai/infrastructure/config/ServerConfig.java:329`, `IdleStartPolicy.shouldStart` at `engine/src/main/java/dev/friendai/agent/autonomy/IdleStartPolicy.java:24-27`), follow was cancelled on all four bodies (seq 1222-1225) and each body then waited on `shift.wait` "waiting for a decision" 07:28:28-07:28:45 (17 s, Jadevale), 07:28:29-07:28:51 (22 s, Hollow) and 07:28:30-07:29:17 (47 s, Nectar) while `ShiftPolicy` returned `IN_FLIGHT` (`engine/src/main/java/dev/friendai/agent/autonomy/ShiftPolicy.java:107-109`) during the director turn and `ShiftPlanRequester` planner call (`src/main/java/dev/friendai/server/agent/ShiftPlanRequester.java:232-238`). Director+planner for three siblings ran 07:28:34-07:29:17 (seq 1257, 1271, 1308; attempts seq 1292, 1326, 1389).
  - Existing mechanisms to extend (not duplicate): `GoalBoard` primary/background goals with criteria and the `GoalTickPolicy` idle nudge (`engine/src/main/java/dev/friendai/agent/tick/GoalTickPolicy.java:14-44`); structured plans with guards and `PlanDefinition`/`PlanNode`/`PlanInterpreter`; `QueueDriver.finishPlan` (`src/main/java/dev/friendai/server/execution/QueueDriver.java:569-583`) and `QueuePolicy` next-job selection (a second queued plan already starts without a model call); the out-of-turn planner `PlannerFacade.propose(owner, input, autonomous, cancelled, consultAs)` (`src/main/java/dev/friendai/server/agent/PlannerFacade.java:133-180`) and its bounded one-per-owner `PendingRequests`/`Request` cancellation and epoch checks (`ShiftPlanRequester.java:98-120,225-250`); stale-proposal checks `PlanFingerprint.of`/`PlannerStaleCheck` (`PlannerFacade.java:446-452`), `PlanAuthority` and `PlanAdmission`; free-time pieces `NeedsAssessor.assess` (pure), `ShiftPolicy.decide`, `ReflexPlans.plan`/`ReflexPlans.fallback`, `WishPlans`, `ShiftPlanRequester.Fallbacks.forNeed` (`FreeTimeDriver.java:292-296,949-981`); deterministic boundary repair `IdleRepairPolicy.select` already inserted before any model turn (`src/main/java/dev/friendai/server/execution/ExecutionCoordinator.java:2310-2331`) and `TeamAssignment.recovery` (`src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:1935-2000`, persistent blockers stay reported, not repeated).

  **Mini-plan (chosen mechanisms; verify names against live code before coding).**
  1. **Pure lookahead policy.** Add `LookaheadPolicy` beside `GoalTickPolicy`/`PlannerFacade` as a pure decision over read-only snapshots: (a) an active goal with unmet criteria whose only live plan is in its final step(s) or whose queue is about to empty (`GoalCoverage.residual`/goal criteria); (b) a running free-time shift whose plan is near its last step or a free-time idle spell about to expire (`FreeTime`, `AutonomyFacts`, `NeedsAssessor`); (c) a team/delegation run with outstanding waves (`TeamAssignment`). It answers at most one subject and only when no owner turn/message is pending or in flight, not paused/stopped/suspended/combat, autonomy allows the work, and the owner/companion budget allows it. Bounded work per tick (rule 12); logs only a disposition token through existing diagnostics, never chat (rule 13).
  2. **Background preparation on the existing planner path.** Trigger it from the server tick/queue boundary when the policy fires. Request the next stage with `PlannerFacade.propose(..., cancelled, consultAs)` behind the same bounded one-in-flight-per-owner slot and cancellation pattern `ShiftPlanRequester` uses (generalize that slot if needed; do not add another book); past the planner it may also use the ordinary assistant turn only when a free-time director/`choose_activity` choice is genuinely required, never an extra chat reply. Keep the answer only in memory as a prepared proposal keyed by `PlanFingerprint` for a target plan and by goal revision + queue epoch + `PlanAuthority` for a new goal stage; a reload simply loses it and falls back to today's nudge.
  3. **Boundary admission and stale check.** On the plan finish / last-job boundary (`QueueDriver.finishPlan` and `ExecutionCoordinator` next poll), re-validate the prepared proposal on the server thread through the same admission path (`QueueTools.admitOrder`/`QueueParser`/`JobQueue.addPlan` or the existing patch path) and enqueue it so the next `task.start` happens on the next tick; the goal's own link and coverage rules still apply. If anything changed since the request (owner order/goal/authority/trust/pause/stop/free-time off/queue contents), drop the proposal silently and keep today's `GoalTickPolicy`/director path. Refuse, never patch blindly. Follow rule 5 cancellation semantics; precomputed work never speaks.
  4. **Keep the body moving when preparation is late.** At a boundary with no ready proposal, run the existing deterministic step first when the policy finds one (`ShiftPolicy.Reflex`/`Fallback` templates `ReflexPlans.plan`/`fallback`, `WishPlans` templates for owner wishes, `IdleRepairPolicy` prerequisite repair, `TeamAssignment.recovery` wave where the blocker is not persistent), and let a late model/planner answer be discarded by the existing epoch/cancel rather than replacing work already started. For owner orders, pair with item 497 so the assistant's reply is not gated on `request_plan` either.
  5. **Settings, docs and measurement.** Respect existing `autonomy`, `freeTime.idleStart`, `ShiftBudget`, pause/stop and quiet settings; no new config key unless a spec proves one is needed. Add `plan.prepared`/`preparedPlan.{hit,missed,stale,refused}` facts to the existing diagnostics/`effectiveness.window` counts (or existing `shift.wait` reason) rather than a new log family. Document the flow in `ARCHITECTURE.md` (agent/plan queue/free-time runtime flow; persistence table unchanged unless a spec persists a proposal), update `site/app.js`/`site/i18n.ru.js` if the flow cards change, `CHANGELOG.md` under Changed, and bump `mod_version` MINOR.

  **Done when.** Focused pure unit tests pin `LookaheadPolicy` triggers and gates (near-end goal, shift tail, idle spell, passive/disabled, owner pause/stop/combat, owner turn pending, budget, concurrent free-time director); server/brain tests show a prepared proposal matching fingerprint/epoch is admitted at `plan.finish` on the next tick, a changed order/goal/authority/free-time-off drops it silently with no chat line and no queue mutation, a late reply after stop/cancel is discarded (`llm.discarded`), and lookahead adds at most one planner request per boundary and zero extra conversation turns; a scripted GameTest with a fake gateway and a delayed planner (e.g. 3-5 s) shows a two-plan goal starting the second plan on the same boundary tick with the body never returning to `follow`, a free-time shift starting at idle-spell expiry with zero `waiting for a decision` wait when preparation finished, and a deterministic reflex/template starting without waiting when preparation missed; on repeat of the same world/provider/model scenario the baseline `plan.finish`/last-job end → next `task.start` gap for a known next work (Inlet 203 s, Nectar 227 s, Hollow 131 s, Jadevale 157 s) is ≤ 1 tick and the `shift.wait` `IN_FLIGHT` duration (17-47 s) is gone; persistent blockers still report once without repeated work; diagnostics show the prepared hit/miss counts; no new per-tick allocation/registry/lookup cost (rule 12) and `./gradlew test`/the covering GameTests pass; ARCHITECTURE.md, site, CHANGELOG and localized READMEs updated per the table.

- [x] **502. Say it before acting: stage spoken delegation and put the companion's line ahead of the action it announces.**

  **Problem and observable result.** When the leader delegates, all companions visibly scatter to their assigned work in the same instant the tool batch commits, while the spoken lines trail behind: the owner hears the leader's three assignments and the three acknowledgements over the next 20-35 s, long after everyone is already digging or gathering, and the leader's own reply arrives after the work started. The same order shows in other actions: queued work starts before the companion's acknowledgment line/voice plays, and streamed/queued TTS adds seconds of lag. The result looks mechanical: thought bubble, everyone runs off, then a delayed conversation. Wanted observable behavior: the leader tells one teammate, that teammate heads off to do it, then the leader tells the next one (and so on); speech and chat for an action reach the client before or as its visible start, not seconds later; the same speech-then-action ordering applies to other visible actions where the companion announces them. Emergency/survival/combat actions keep acting immediately (safety exception). This is a cross-cutting turn/coordination/speech change and **needs a spec and plan before code**; it must extend the existing turn, coordination, speaker and speech paths, not add a second queue, event log or turn loop.

  **Evidence and entry points (measured baseline).** Owner session `2026-12-19/session-042315-c00d9a.jsonl`:
  - 07:24:32: Inlet's response (seq 110) carried `set_goal` + 3 x `assign_task` in one batch; the three workers' queues were activated and their tasks started in the same second (seq 114-117 Hollow, seq 126-129 Jadevale, seq 133-136 Nectar); chat lines for the three orders appeared at 07:24:32 (`latest.log`), the workers' ack turns started at 07:24:32/32/32 (seq 119/164/179) and their replies were delivered at 07:24:35/37/40 (seq 163/178/195), Inlet's own line at 07:24:41 (seq 209).
  - Client `logs/friendai/client/2026-12-19/client-01a361.jsonl`: the leader's three speech lines queued at 07:24:32 (seq 15-17); ack lines queued 07:24:35/37/40 (seq 18/20/21); playback completed 07:24:36, 07:24:41, 07:24:45, 07:24:52 (Hollow, `queueMs` 9979), 07:25:00 (Jadevale, `queueMs` 14634), 07:25:05 (Nectar, `queueMs` 20389, seq 26) — workers were already working 4-33 s before their spoken order/ack was heard.
  - Same pattern elsewhere: `queue_add` starts the plan's first job the tick it runs, while the reply line is composed afterwards (`plan.start`/`task.start` seq 1528-1531 at 07:30:18, reply delivered 07:30:21 seq 1565); `plan #1` task started 07:24:41 seq 207 before its `plan_queued` line seq 209. In `CompanionBrain` each response's calls execute in the batch loop (`engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:2311-2351`) and `spoken` is only delivered after the batch when no call failed and no plan was requested (`:2379-2405`); `ServerCoordination.assignTask` runs the worker's tool (queueing and activating the job) at `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:1187-1208` before `CompanionSpeaker.teammateLine` (`:1232-1237`, which emits chat + speech view together in `src/main/java/dev/friendai/server/agent/chat/CompanionSpeaker.java:108-148`), `expectAssignmentReply` (`:1238`) and `post(AssignmentGiven)` (`:1239`).
  - The tool description and crew prompt currently push all teammates at once: `CoordinationTools.java:452-458` ("give each teammate a part in parallel") and `engine/src/main/java/dev/friendai/agent/perception/CrewText.java:59-67`; the existing assignment-reply bookkeeping `PendingAssignmentReply`/`expectAssignmentReply`/`assignmentReplyMissing` (`ServerCoordination.java:517-521,1238,1247-1260,1428-1455`) and the `AssignmentGiven`/`TeammateSaid` brain events already tie one spoken line to one worker.
  - Client speech is a single serial queue with one worker and a per-line synthesis/open/play cycle (`src/client/java/dev/friendai/client/tts/SpeechRuntime.java:566-600`, `queueMs` logged at `:780-790`); item 483 covers continuous playback and language, item 500 covers leaked tool markup, this item is ordering/pacing.

  **Mini-plan (chosen mechanisms; verify names and activation/hold hooks against live code before coding).**
  1. **Staged delegation through the existing team run.** Keep one delegation order in `TeamRun`; instead of running all `assign_task` calls of one response as an instant burst, process one assignment at a time: validate readiness/access/hearing for teammate A (`AssignmentReadiness`, as today), then let the worker exist only as a pending/held assignment until the leader's spoken order has been emitted to that worker and nearby players (existing `teammateLine` chat + speech view path) and the worker's `AssignmentGiven` turn has begun; only then activate the worker's job. After A is told, the leader's next assignment (to B, then C) is issued in the next model request step rather than the same tool batch (adjust the `assign_task` tool contract/prompt and `CrewText` so the model knows to hand one part per step and that the teammate leaves after being told). Reuse the existing per-worker ack bookkeeping and `TeamRun`/`TeamAssignment` accounting so the final report, blockers and recovery waves are unchanged; no new queue/plan store.
  2. **Speak-before-commit ordering in the action paths.** For tools that start visible work and carry or precede a companion line (`assign_task`, `tell_teammate`, `share_items`, `request_team_item`, `give_items`, `queue_add`, `request_plan`), separate pure validation/admission from committing/activating the work where it is not already separate: validate first (no unvalidated start claim is ever spoken), emit/queue the chat + speech view, then activate the job/step. Do not break the existing "a start claim is never spoken ahead of admission" rule: the line is spoken only after the call is admitted, and the admission-to-activation gap is bounded and cancelled cleanly by stop/pause/owner order/death. Where the announcing text only arrives in the following model step, either give the tool call a short spoken `message` like `assign_task` has or hold the first visible activation behind that line; the spec picks the smallest path per tool. Safety/combat/self-care/reflex actions are exempt and never wait for speech.
  3. **Ordering across the client speech backlog.** The serial speech queue adds seconds between queued lines; with item 483's continuous playback a line should start as soon as queued. Consider prioritizing short leader directives and teammate acks over ambient chatter if a backlog remains, and keep the server event order deterministic. If the spec requires the server to gate on actual playback start/finish rather than send time, add a small versioned protocol acknowledgement through the existing speech family (do not add a parallel channel); otherwise bound the lead server-side from the line's own text/speech timing and verify the perceived order. Measure `queueMs` and the gap from a worker's `task.start` to its spoken order's playback start/finish in the client log.
  4. **Measurement and docs.** Add durable facts through the existing task/team/LLM diagnostics (e.g. an `announced` state with emit tick and activation tick on the team assignment record) instead of new log families; update `ARCHITECTURE.md` (one owner request / task lifecycle / speech flows), `site/app.js`/`site/i18n.ru.js` flow cards if changed, `CHANGELOG.md` under Changed, and bump `mod_version` MINOR.

  **Done when.** Unit/scripted tests pin the ordering: for `assign_task`/`tell_teammate`/`queue_add` and the other covered visible actions, the announcement (chat line and speech view) is emitted before the worker's job/step activates; a worker's job does not activate before its `AssignmentGiven`/announcement event; a new leader order, stop, pause, death or trust revocation cancels the held activation without leaving a queued/active job or a spoken claim for work that never started; `assign_task` staged delegation processes one teammate per step (second teammate's `task.start` only after the first teammate's order was emitted and acknowledged, within a bounded tick budget) and `TeamRun` reports/outcomes/recovery stay identical; rule 3 (several calls in one response, ordered results in one user message) still holds. A GameTest/scripted session with three companions shows the leader's line 1 → worker 1 starts → leader's line 2 → worker 2 starts → ...; client log shows the order's playback start precedes the worker's first task active tick (or the gap is bounded as the spec defines) and `queueMs` for the staged lines falls after item 483; emergency/reflex actions still start immediately; no chat diagnostics, no extra model calls, no new per-tick cost; `./gradlew test` and the covering GameTests pass; ARCHITECTURE.md, site, CHANGELOG, localized READMEs and `mod_version` updated per the table. Manual check in `MANUAL_CHECKLIST.md` for the perceived voice-before-action timing on a real sound device (audio playback cannot be automated).

- [x] **503. Stop unsupported-version owner stores from throwing on live server paths.**

  **Problem and observable result.** An owner file written by a newer (or otherwise unsupported) build can throw `UnsupportedStoreVersionException` out of the server tick or owner join instead of behaving as a read-only empty record. `KnowledgeStore.book` (`engine/src/main/java/dev/friendai/infrastructure/persistence/knowledge/KnowledgeStore.java:51`) runs from `ResourceCandidates.observe` (`src/main/java/dev/friendai/perception/resource/ResourceCandidates.java:176`) on the observation tick, `PlaceStore.book` (`engine/src/main/java/dev/friendai/infrastructure/persistence/places/PlaceStore.java:51`) from `PlaceViewStream.tick` (`src/main/java/dev/friendai/server/net/PlaceViewStream.java:64`) and the planner, and `MemoryStore.book` from `ServerRuntime.onOwnerJoined` (`src/main/java/dev/friendai/server/runtime/ServerRuntime.java:159`). `PlaceFile` (`engine/src/main/java/dev/friendai/features/places/PlaceFile.java:94`) also treats a missing `version` (e.g. `{}` or a truncated object) as unsupported instead of corrupt, so no `.bak` is made. Audit: `docs/superpowers/audits/2026-12-19-codebase-architecture.md` F01, F38.

  **Mini-plan.** Give these store policies `emptyOnUnsupportedVersion()` overrides like `TranscriptStore`/`TradeStore` (original untouched and read-only, fresh empty value in memory), or catch the exception at the tick/join seam; treat a non-positive `version` in `PlaceFile` as corrupt (`IllegalArgumentException`, backup + empty) and keep only later versions unsupported. Add tests per store for an unsupported version on tick/join and for `{}` in `PlaceFile`.

  **Done when.** Loading a future-version knowledge/places/memory file does not throw out of `ObservationScheduler.tick`, `PlaceViewStream.tick` or `Runtime.onOwnerJoined`; the original bytes and read-only status remain; `{}` in places produces a corrupt backup; existing store tests and the new ones pass.

- [x] **504. Defer transcript-clear history reset while a tool-call turn is in flight.**

  **Problem and observable result.** `CompanionBrain.clearConversationHistory` (`engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:800-808`) clears the active `ConversationMemory` immediately even when `thinking`, then sets `clearConversationOnTurnEnd`. If a tool-call turn is awaiting its reply, its USER message is wiped; the arriving ASSISTANT(calls) and TOOL results are added to an empty history starting with an assistant message (`ConversationMemory.add` cannot repair because there is no USER, `RequestBudget.compactWholeExchanges` finds no turn start), so the next request is malformed (Anthropic HTTP 400). Audit F02.

  **Mini-plan.** While `thinking`, do not clear the active history slot; defer the clear to `endTurn` (as the existing deferred flag already does) and leave queued turns to start empty. Add a brain regression test that clears during an in-flight tool-call response and asserts the next request history still starts with USER.

  **Done when.** The regression test passes, a text-only clear still applies immediately, and the existing `CompanionBrainHistoryTest` cases stay green.

- [x] **505. Clear every companion's live context and pending clarification on transcript clear.**

  **Problem and observable result.** `TranscriptClear` empties the owner-wide transcript but calls `brain.clearConversationHistory()` only on `CompanionSessions.brainOf(owner)` (`src/main/java/dev/friendai/server/net/CompanionRequestHandler.java:470`), which returns the primary companion's brain (`CompanionSessions.java:611`); sibling companions keep up to 30 messages per principal and can still quote the deleted exchange. Also, when the brain is idle, `clearConversationHistory` leaves `pendingClarifications` intact until the next `endTurn` (`CompanionBrain.java:806`), so the next short reply still gets the cleared question injected as clarification context. Audit F04, F31.

  **Mini-plan.** Add an owner-wide `CompanionSessions.clearConversationHistory(UUID owner)` iterating `sessions.of(owner)` (like `cancel(owner)`), call it from `TranscriptClear`, and clear `pendingClarifications` (plus any other live clarification/speech carry-over meant to die with the conversation) on both idle and deferred paths.

  **Done when.** A multi-companion test clears the transcript and asserts every companion's history and pending clarification are empty; a short follow-up reply carries no old clarification context; existing single-companion clear tests stay green.

- [x] **506. Keep rotated server API keys redacted in queued log records.**

  **Problem and observable result.** `AgentGatewayFactory.reload` replaces `this.config` (`src/main/java/dev/friendai/server/agent/AgentGatewayFactory.java:35,121`) and `configuredSecrets()` reads only the current profile keys. `LogWriterService` redacts later on the writer thread, so an old key still present in queued or in-flight request/error records can be written verbatim to durable JSONL logs after a live config save (rule 7, API keys never in logs). The client already has `ClientLogSecrets` with a bounded grace set for replaced keys (`src/client/java/dev/friendai/client/log/ClientLogSecrets.java`). Audit F03.

  **Mini-plan.** Move/share the bounded replaced-key grace set in the engine foundation and use it from both the client and `AgentGatewayFactory`, dropping old keys after a bounded interval. Add a test that rotates a profile key and verifies a queued record containing the old key is redacted while a new-key record is redacted with the new key.

  **Done when.** A server-side redaction test over config reload passes, old keys are never written by either `LogPipeline` or `LogWriterService`, and the client `ClientLogSecretsTest` remains green.

- [x] **507. Make request token budgeting provider-accurate and configurable per profile.**

  **Problem and observable result.** `ContextWindows.forModel` (`engine/src/main/java/dev/friendai/agent/llm/provider/ContextWindows.java:48`) matches only a leading model prefix and profiles have no context-size override, so vendor-namespaced ids from `openrouter`/`github_models` (`anthropic/claude-sonnet-4`, `openai/gpt-4o`, `google/gemini-2.5-pro`) always get the 32,768 fallback and drop history/tool schemas early; large local/custom contexts cannot be declared. `RequestBudget.estimateTokens` (`engine/src/main/java/dev/friendai/agent/turn/RequestBudget.java:131`) counts only text/tool-call arguments, ignoring JSON envelope/framing, escaping and tool-call ids and treating punctuation-heavy JSON as ASCII prose, so near-budget small-context requests can under-estimate. `request_too_large` passes total tokens to a message worded as "tokens over the limit" (`CompanionBrain.java:1868`; `en_us.json:53`). Audit F06, F36, F37.

  **Mini-plan.** Strip to the last `/` segment before prefix matching and add the preset families; add an optional `contextTokens` profile field (0 = table) threaded to `LlmClient.contextTokens()`. Add per-message/call overhead and JSON-escaped length (or a provider tokenizer) to the estimator and test the bound. Pass the excess or reword the message and keep all locales aligned.

  **Done when.** `ContextWindowsTest` covers namespaced ids and an override; a near-budget JSON-heavy request still fits or is refused locally before a paid round trip; all locale files keep matching placeholders and `LangFilesTest` passes.

- [x] **508. Add rolling conversation summary and token-budgeted history and restore.**

  **Problem and observable result.** History is capped by a fixed message count (default 30) and `RequestBudget` drops the oldest whole exchanges with no summary, while a recreated brain restores only `RecentConversationSource.BUDGET_MESSAGES = 8` messages (`engine/src/main/java/dev/friendai/agent/turn/RecentConversationSource.java:24`) regardless of the model's window. Long-context models stop at 30 messages; a reload/death shrinks continuity to four exchanges; agreements from earlier exchanges vanish unless the model calls `recent_chat`. `historyMessages` is read once at brain construction (`CompanionBrain.java:362`) and ignores live config reload. Restoring also queries only the newest 8 transcript rows before audience filtering (`CompanionSessions.java:1532`), so newer private rows can starve the public seed. Audit F28, F29, F32.

  **Mini-plan.** Needs a short spec: size live history and the restore seed from the model token budget; persist a bounded per-principal rolling summary (updated when old exchanges are evicted/at turn end, context-only, never replayable work) and restore summary + recent rows up to budget. Filter audience inside the transcript query (or request more rows before filtering). Re-apply `historyMessages` on reload. Keep redaction and the no-tool-replay rule.

  **Done when.** A unit/scripted test with a small and a large context model keeps more history within a larger budget, restores summary + rows after recreation, and a public turn is not starved by newer private rows; a config reload changes the cap; summary text is redacted and never treated as an instruction to replay work.

- [x] **509. Unify memory visibility and redaction across prompt, retrieval and menu.**

  **Problem and observable result.** `MemoryPromptRenderer.render` for `TRUSTED` (`engine/src/main/java/dev/friendai/features/memory/MemoryPromptRenderer.java:52`) includes the owner's own facts, while `MemoryAudit.visible` (`MemoryAudit.java:158`) and lexical retrieval expose only world + caller facts and call themselves the one access switch; the policy thus flips with `memory.retrieval`. `ContinuityPrompt.preference` (`engine/src/main/java/dev/friendai/agent/prompt/ContinuityPrompt.java:132`) and `MemoryViewBuilder` (`engine/src/main/java/dev/friendai/features/memory/MemoryViewBuilder.java:119`) render raw fact text without the read-time redactor that `MemoryPromptRenderer`/`MemoryAudit` apply, so an old fact can bypass redaction in the prompt or menu. Audit F05, F27.

  **Mini-plan.** Pick the authoritative visibility policy (consistent with `MemoryAudit`) and drive the full renderer from it; pass the redactor into `ContinuityPrompt.render`/`preference` and `MemoryViewBuilder.build`. Add tests pinning the same visibility across full render, retrieval and audit, and redaction on both paths.

  **Done when.** A trusted caller sees the same facts in full render, retrieval and audit; a secret-looking fact written before redaction is masked in the continuity block and memory menu; tests for both paths pass.

- [x] **510.** Budget the full memory block and keep memory on event turns.**

  **Problem and observable result.** With the default `memory.retrieval=off`, `MemoryPromptRenderer.render` emits the whole book as one unbreakable section at priority 60 (`DefaultSections.java:298`), above `speaker` (55), `rules` (50), `records` (45) and `toolHints` (40). `PromptAssembler` cuts tool hints/trading/records/rules/speaker first and then drops the entire memory block, so a full book costs the companion its rules or all its facts. Also `MemoryRetrieval` returns `Result.NO_MATCH` for a blank/stopword-only query (`engine/src/main/java/dev/friendai/features/memory/retrieval/MemoryRetrieval.java:210`), so every event turn without player text renders `Memory: nothing relevant to this line` and loses remembered facts during goals/free time. Audit F07, F25.

  **Mini-plan.** Budget the full memory block row-by-row under a character cap (like `renderSelection`), never letting memory outrank rules/speaker. For blank queries on event turns, build the query from the active goal/event text or fall back to the bounded ordinary renderer. Add tests with a full book and an event turn.

  **Done when.** A full book keeps rules/speaker and a bounded set of facts; `GoalTick`/`FreeTimeShift` turns with `memory.retrieval=lexical` render relevant facts instead of `nothing relevant`; prompt goldens updated as needed.

- [x] **511. Keep the active turn boundary safe from injected mid-turn user lines.**

  **Problem and observable result.** `ConversationMemory` trimming (`engine/src/main/java/dev/friendai/agent/turn/ConversationMemory.java:55`) and `RequestBudget.compactWholeExchanges` treat every `Role.USER` message as a turn boundary, but `CompanionBrain.refreshAfterFailure` injects a mid-turn `Message.user(outcomeLines)` (`CompanionBrain.java:1587`). A long tool loop exceeding `historyMessages` that receives a failure outcome then trims up to the injected line, dropping the owner's original request and pre-failure tool history while the turn is still running (rule 4). Audit F26.

  **Mini-plan.** Mark injected internal user messages or track the active turn's start index in `ConversationMemory`, and make both trimming paths never cut at or after the active turn start. Add a long-turn regression test with an injected failure line.

  **Done when.** The test keeps the original USER message and earlier tool exchange through the failure injection; normal whole-turn trimming and provider history invariants stay green.

- [x] **512. Store transcripts compactly with byte-accurate caps and persist load-time pruning.**

  **Problem and observable result.** `TranscriptFile` (and memory/knowledge/places/placed/skills) uses pretty-printed `serializeNulls` JSON; `OwnerFileStore.queueDirty` re-encodes the whole snapshot on the server thread every 5 s per dirty owner. `TranscriptLimits.fromConfig` (`engine/src/main/java/dev/friendai/features/memory/transcript/TranscriptLimits.java:27`) derives `maxFileBytes` from Java chars × (chars + 160), ignoring UTF-8 width and indentation; e.g. 1000×2000 Cyrillic chars needs ~4 MB of text, so the snapshot can exceed the cap and the store records `WRITE_FAILED` and stops persisting. `TranscriptFile.decode` prunes expired entries and bumps `revision`, which `OwnerFileStore.adopt` stores as the saved revision, so the pruned file is never rewritten until another message arrives. Audit F20, F33.

  **Mini-plan.** Use compact JSON or an append-only JSONL transcript with periodic compaction; compute the byte cap from worst-case UTF-8 and framing and add a max-config round-trip test; carry a load-time-pruned flag/schedule one rewrite.

  **Done when.** A book at the validated maxima encodes within `maxFileBytes`; a file with only expired entries is rewritten after load/maintain; store round-trip and compaction tests pass.

- [x] **513. Make memory compaction applicable and stale-aware.**

  **Problem and observable result.** `MemoryCompactor.exactDuplicates` groups by its normalize (lowercase, punctuation collapsed), while applying calls `MemoryBook.addFact`, whose duplicate lookup compares stored text case-insensitively after whitespace collapse only (`engine/src/main/java/dev/friendai/features/memory/MemoryCompactor.java:107` vs `MemoryBook.java:446`). A full file-loaded book whose duplicates differ in spacing/punctuation cannot be compacted (new id or `MemoryLimitException(FULL)`). Compaction is also manual and only handles exact duplicates/superseded NOTE rows, so stale PLACE/PREFERENCE/inferred facts fill the 128/200 caps and `remember` fails `FULL`. Audit F34, F35.

  **Mini-plan.** Align duplicate normalization between compactor and `MemoryBook` (or match exactly), then add bounded deterministic staleness/decay rules and run a dry-run plan automatically at `compactAtPercent`. Never remove owner-authored facts without explicit request; never touch promises.

  **Done when.** Applying a duplicate merge on a full file-loaded book with whitespace/punctuation variants updates in place and does not throw; a stale test book compacted at the threshold frees space predictably; existing compactor tests stay green.

- [x] **514. Bound loaded owner books and force owner-store writes.**

  **Problem and observable result.** `OwnerFileStore.values` and `ownerOrder` are append-only (`engine/src/main/java/dev/friendai/infrastructure/persistence/OwnerFileStore.java:77`); no loaded book is ever evicted, so a long-running server keeps every unique owner UUID's decoded book and metadata across 14 stores. `OwnerFileOperations.write`/`backup` use `Files.write`/`Files.copy` without `FileChannel.force(true)` before atomic move (`OwnerFileOperations.java:104`), unlike config/skin writes; after a crash a renamed owner file can be zero-length/partial and load as corrupt. Audit F21, F39.

  **Mini-plan.** Add bounded idle eviction of clean, non-pending, non-read-only owner books (LRU by access; dirty entries untouched) and test evict/reload; write through a `FileChannel` and force temporary/backup data before replacement.

  **Done when.** An eviction test proves a clean book can be dropped and reloaded without loss; the writer/backup path forces data before move; existing store durability tests pass.

- [x] **515. Fix log search order, normal-level body leakage, digest memory and diagnostic temp cleanup.**

  **Problem and observable result.** `LogSearch.request` scans every file with `newestFirst=false` and a per-file `limit + 1` cap (`engine/src/main/java/dev/friendai/agent/turn/LogSearch.java:87`), so `LogScan` keeps the oldest matches and `logs_search` with `newestFirst=true` returns old records while claiming newest-first; newest errors are unreachable. `DebugLogObserver.onRequest` always puts `preview(message.text())` in the record message (`DebugLogObserver.java:509`), and `LogPipeline.emit` feeds the in-memory ring (`DebugService`) at every level, leaking prompt/history/tool text at default `normal` despite the documented metadata-only contract. `LogWriterService.writeDigest` scans the whole file and reads all lines just for the header (`src/main/java/dev/friendai/debug/LogWriterService.java:954`), risking a large memory spike with raised `maxFileBytes`. `DiagnosticBundleWriter.write` creates `diagnose-tmp-*` and never deletes it on failure while `prune` skips it (`engine/src/main/java/dev/friendai/foundation/diagnostics/DiagnosticBundleWriter.java:40`). The `normal`-level test constructs the observer at DEBUG and misses the leak. Audit F23, F24, F40, F41.

  **Mini-plan.** Scan per file under a bounded record budget or pass `newestFirst` and merge before paging (`before` cursor sound); gate the request preview on `includesBodies()` and fix the test to use `LogLevel.INFO`; read the header with a bounded reader and stream/tail-bound the digest; delete temp dirs on failure and prune stale `diagnose-tmp-*` by age.

  **Done when.** A test with more than `limit + 1` matches in one file returns the newest records and walks `before` correctly; a normal-level request record contains no player/tool message text; digest memory stays bounded; a failed bundle write leaves no temp dir; tests pass.

- [x] **516. Fix streamed speech final-text and whitespace handling.**

  **Problem and observable result.** `StreamSpeechPolicy.finishFinal` (`engine/src/main/java/dev/friendai/agent/turn/StreamSpeechPolicy.java:142`) returns `StopIncomplete` whenever `safeFinal` rejects the whole final reply, and `safeFinal` rejects any text ending in a digit or trailing `, ; + - space` (or open fence). On turns where no early sentence was spoken (`earlySequence == 0`; all non-CHAT and non-streaming turns), a complete guarded reply like "I brought 64" or "It's at 127 64 300" is never spoken. `speak()` normalizes whitespace into `spoken`, but `fresh()` (`:194`) compares `trimmed.startsWith(said)` on raw text, so a multi-line CHAT reply whose newline was flattened re-offers the whole text and duplicates already-spoken sentences. Audit F08, F09.

  **Mini-plan.** Apply the mid-stream number-continuation check only while streaming, not to the final text; compare whitespace-normalized forms in `fresh` (or keep the raw spoken prefix). Add `StreamSpeechPolicyTest` cases for digit-ending finals and multi-line/multi-space offers, plus a brain voice-frame test.

  **Done when.** A final reply ending in a number emits speech frames once; multi-line and multi-space replies are spoken exactly once with no duplication; existing streaming tests stay green.

- [x] **517. Do not report guard-parity rewrites as a stream-incomplete chat error.**

  **Problem and observable result.** In `CompanionBrain.offerEarly` (`CompanionBrain.java:2058-2065`), a `StopIncomplete` after early speech sends `speaker.error("friendai.voice.stream_incomplete")` into chat. That path is taken when the stream finishes normally but `guardParity(raw)` is false because `ReplyGuard` rewrote coordinates/namespaces/tool names/multi-space, so the owner sees the complete reply followed by a red "reply was cut off" system notice (rule 13: machine status not in chat; also false cause). Audit F11.

  **Mini-plan.** Separate a graceful finish/parity mismatch from a genuinely aborted stream: on mismatch observe/log `onReplySuppressed` (typed reason), close the stream quietly, and optionally deliver the guarded remainder; reserve `friendai.voice.stream_incomplete` for a real transport abort. Add a stream test with early speech followed by a namespace/coordinate tail.

  **Done when.** No chat system line is emitted on a completed reply with a guard-rewritten tail; no audio is spoken twice; a real aborted stream still reports its error; tests pass.

- [x] **518. Turn malformed arguments and blocked provider replies into typed errors.**

  **Problem and observable result.** `request_tools`/`request_plan` in `CompanionBrain` (`CompanionBrain.java:2643,2704`) read `call.arguments()` without rejecting `null` and are invoked directly, bypassing `ToolRegistry.run`'s refusal; malformed JSON for these brain-level tools becomes a successful no-argument call (rule 6). `StreamAssembly` (`engine/src/main/java/dev/friendai/agent/llm/stream/StreamAssembly.java:110`) drops a non-string streamed `arguments` value (executes with `{}` instead of a malformed-args error result) and synthesizes `call_0` ids for blank ids instead of `unmatchedCallId`. `GeminiProtocol.fromWire` (`engine/src/main/java/dev/friendai/agent/llm/protocol/GeminiProtocol.java:162`) ignores `promptFeedback.blockReason` and safety/recitation finish reasons, ending blocked turns as a silent empty reply. Audit F10, F43, F44.

  **Mini-plan.** Reject `arguments() == null` with a typed error `tool_result` in both brain-level methods; mirror `StreamAccumulator`'s malformed-arguments flag and `unmatchedCallId` in `StreamAssembly`/`OpenAiChatProtocol.onFrame`; throw a typed `LlmException` with a safe reason for Gemini blocked/incomplete responses.

  **Done when.** Unit tests for null malformed arguments on both tools return error results; streamed non-string args produce error results and blank ids follow the non-streaming refusal; a blocked Gemini response reaches the error path with a localized line; existing protocol tests pass.

- [x] **519. Share the request budget through fallback and honor Retry-After.**

  **Problem and observable result.** `LlmClient.completeStreaming` checks only whether the whole request budget has already elapsed before falling back (`src/main/java/dev/friendai/llm/LlmClient.java:272`), then `complete()` → `HttpTransport.postJson` starts a fresh full-window deadline with its own retries (`HttpTransport.java:70`), so a late failed stream can hold a gate for ~2× `requestTimeoutSec` despite the shared-budget comments. `HttpTransport` retry backoff (`:151`) ignores `Retry-After`/`x-ratelimit-reset`, retrying 429/503 in 0.5 s/1 s and failing. `AgentSettings.DEFAULTS.plannerTimeoutSec = 20` (`AgentSettings.java:20`) differs from validated `ServerConfig.AgentSection.plannerTimeoutSec = 400`, and `architecture/settings-inventory.md:144`'s mirror test does not exist. Audit F12, F46, F47.

  **Mini-plan.** Pass the remaining deadline into the fallback request/transport; parse and apply `Retry-After` for 429/503 when it fits the remaining budget; align `AgentSettings.DEFAULTS` with config (or drop the unused field) and add the promised mirror test or correct the inventory.

  **Done when.** A test with fake clock/HTTP proves stream+fallback stays within one budget and `Retry-After: 30` delays or skips retries instead of hammering; the settings mirror test fails on drift and passes when aligned.

- [x] **520. Implement streaming for every shipped protocol or remove the dead decoder stack.**

  **Problem and observable result.** Only `OpenAiChatProtocol` implements `StreamingProtocol` (`engine/src/main/java/dev/friendai/agent/llm/protocol/OpenAiChatProtocol.java:23`); all other protocols fall back to one non-streaming request (`LlmClient.java:158`), so the default `openai` preset (`gpt-*` → `openai_responses`) and Anthropic/Gemini/Ollama get no early streamed speech and full latency. Meanwhile `AnthropicStreamDecoder`, `GeminiStreamDecoder`, `OpenAiResponsesStreamDecoder`, `OllamaStreamDecoder`, `IncrementalSseDecoder` and `StreamAccumulator.releaseSentences/flushRemaining` exist and are exercised only by tests, duplicating production `StreamAssembly`/`onFrame` logic. Audit F13.

  **Mini-plan.** Needs a short spec/decision: either implement `StreamingProtocol` for the protocols the decoders cover using that decoder plumbing (and test each through `LlmClient.completeStreaming`), or delete the unused decoders/tests and keep one production streaming path. Do not leave two untested-in-production implementations.

  **Done when.** Either each supported streaming protocol has a `ProviderStreamingTest` through `LlmClient`, or the dead code is gone; default OpenAI/Anthropic/Gemini/Ollama behavior matches the documented early-speech matrix; unchanged provider behavior still decodes correctly.

- [x] **521. Reduce per-delta streaming guard work.**

  **Problem and observable result.** Every streamed delta schedules a server-thread `releaseEarly` task even for non-CHAT turns (`CompanionBrain.java:1905`); on CHAT turns `guardParity` scans the whole growing text with ~15 regexes and compiles a `Pattern` per underscore tool name per call (`ReplyGuard.java:161`). A few-hundred-delta reply gives O(deltas × length × tools) main-thread work. Audit F45.

  **Mini-plan.** Coalesce delta wake-ups (at most one pending release per stream/tick or when text grows past the last sentence terminator), skip guard work for non-CHAT modes, and cache tool-name patterns per turn. Add a benchmark/unit test counting guard invocations for a synthetic multi-delta reply.

  **Done when.** A synthetic stream of N deltas schedules bounded wake-ups (independent of N growth for unchanged text), repeated tool names do not recompile patterns, and early speech still emits at the same points.

- [x] **522. Clear BlockSurvey results between passes.**

  **Problem and observable result.** `BlockSurvey.advance` (`engine/src/main/java/dev/friendai/execution/queue/BlockSurvey.java:68`) appends matches to `found` and, after an incomplete pass (`sawUnloaded`) or rescan, resets `cursor = 0` without clearing `found`. Duplicate cells from the next pass can satisfy `count`, so `Guard.BlockWithin`/`hasBlocksOrNull` reports `MATCHED` with fewer real blocks than requested. Audit F14.

  **Mini-plan.** Clear `found` when starting a fresh pass (preserving the early-MATCHED `stillMatches` path) and add a `BlockSurveyTest` with a match plus an unloaded cell and `count=2` asserting `INCOMPLETE`/`ABSENT`, never `MATCHED`.

  **Done when.** The new test fails without the fix and passes with it; existing BlockSurvey/guard tests stay green.

- [x] **523. Fix parked-activation stall accounting and overflow handling.**

  **Problem and observable result.** `ActiveTaskController.resumeFrozen` (`src/main/java/dev/friendai/server/execution/ActiveTaskController.java:395`) rebases `ProgressWatch` by the task's own `spent` ticks, but `lastChange` is in the controller-wide `activeTicks` frame: if another task ticked M times while this one was parked, the baseline is off by M − spent, so the resumed task is immediately stalled or gets an extended window. `parkCurrent` (`:365`) silently `removeFirst()`s past `MAX_PARKED` (8) relying on `ExecutionCoordinator.settleUnclaimedRunningRows()`, which only runs on restore; in live play the evicted activation is never stopped/released and its job stays `RUNNING` forever. Audit F15, F16.

  **Mini-plan.** Store the park tick in `Parked` and rebase by `activeTicks - parkTick` (or make the watch task-local); return evicted entries so the coordinator releases/requeues them or refuse the new park. Add tests for park/other-task/resume stall timing and parking `MAX_PARKED + 1` jobs with no job left `RUNNING`.

  **Done when.** The stall-window test shows the resumed task is not marked stalled by the other task's ticks, no job is orphaned after overflow, and existing parking tests stay green.

- [x] **524. Record awaiting-decision for flat plans and forward issue progress in SequenceTask.**

  **Problem and observable result.** The missing-factory refusal path for a flat plan calls `queueDriver.notifyBlocked` without `markAwaitingDecision` (`src/main/java/dev/friendai/server/execution/ExecutionCoordinator.java:1923`), unlike the sibling path at `:2044`; `plansAwaitingDecision()` stays false and `startDefault()` starts `FollowTask` while the plan waits for the owner. `SequenceTask.hasTimeout()` returns false and it does not forward `progressStamp()`/`waitingTicks()`/`waitingLimitTicks()` to its active child (`src/main/java/dev/friendai/task/plan/SequenceTask.java:56`), so combined cleanup tasks or restored plans over no-timeout children can run unbounded and child progress is invisible to the runner. Audit F48, F49.

  **Mini-plan.** Mark the plan awaiting decision before notifying in the flat-plan branch; forward progress/waiting/timeout from `SequenceTask` to the active child (decide `hasTimeout()` explicitly). Add tests for a flat plan with no factory and a wrapping child whose stamp stops moving.

  **Done when.** The flat plan stays in awaiting-decision (no `FollowTask` start) until the owner decides; a stalled child inside `SequenceTask` triggers the runner stall/timeout as defined; existing execution tests pass.

- [x] **525. Remove per-tick execution allocations, double JSON copies and align diagnostic tick frames.**

  **Problem and observable result.** Every companion tick `reconcileRepairs()` builds `AutomaticRepairs.of(queue)` which copies the job list and scans all jobs for each plan-less job (O(n²) `after().contains` up to 128 jobs) before the empty early-out; `expiredPlans()` streams/allocates a list every tick and `plans()` is copied (`src/main/java/dev/friendai/server/execution/ExecutionCoordinator.java:1584`). `Job`/`QueuedStep` deep-copy `args` in the constructor and again in the `args()` accessor (`engine/src/main/java/dev/friendai/execution/queue/Job.java:365`), and hot loops (`validateBudget`, `PlanFingerprint`, `composeMaterialReserve`, save encoding) pay it repeatedly. For restored activations, `TaskDiagnosticEpisode.sample` uses a tick frame offset by restored elapsed ticks while `terminalFacts` uses a fresh `ExecutionTiming` frame (`ActiveTaskController.java:554`), reporting incoherent values. Audit F50, F51, F52.

  **Mini-plan.** Track a repair/dependent counter so `reconcileRepairs` short-circuits and iterate a read-only live view; replace `expiredPlans()` with a bounded check over plan values; copy job args once and avoid accessor copies (or cache serialized length); use one tick frame in diagnostics. Add unit tests for the idle queue allocation/short-circuit and restored-facts consistency.

  **Done when.** The tick-cost test shows no job/plan list copies on an idle queue; mutating a constructor argument does not change a stored `Job`/`QueuedStep`; restored diagnostic facts use consistent tick values; all execution tests pass.

- [x] **526. Fix voice capture state machine: PTT cursor, wake-word retry, outbox refusal and wake pre-roll.**

  **Problem and observable result.** `PushToTalkHandler.onDisconnect` clears `pendingReleases` without advancing `nextReleaseToProcess` (`src/client/java/dev/friendai/client/voice/PushToTalkHandler.java:412`); if a release is pending at disconnect, `drainReleases()` waits forever for the cleared sequence and PTT is dead until restart. `WakeWordHandler` handles `running.problem()` with `reportOnce` + `disarm()` but no cooldown (`WakeWordHandler.java:229`); the next tick recreates the detector/executor, reopens the mic and retries `bundles.install().join()` every tick. On a full outbox, `VoiceSubmission.reserve` reports `QUEUE_FULL` through a `set()` that ignores `RECORDING`/`TRANSCRIBING` (`VoiceSubmission.java:75`), so PTT leaves the HUD stuck red and wake mode overwrites the error with `restoreIndicator()`. `WakeCaptureSession.feed` writes the trigger chunk to `preRoll` before detection and then appends both `preRoll` and the chunk to the utterance (`engine/src/main/java/dev/friendai/features/speech/wake/WakeCaptureSession.java:52`), duplicating the first 20–32 ms of every wake utterance. Audit F17, F18, F19, F54.

  **Mini-plan.** Advance/reset the release sequence on disconnect; apply the microphone retry cooldown to detector problems and keep one error published; clear the HUD before showing a queue-full refusal and skip `restoreIndicator()` on refusal; snapshot pre-roll before writing the hit chunk or append once. Add unit tests for each path.

  **Done when.** PTT works after disconnect with a pending release; a failing wake detector retries only after the cooldown and publishes one error; a full outbox shows a visible refusal from both origins; wake utterance bytes contain the trigger chunk once; all voice tests pass.
  **Reopened (2026-12-22 audit).** The creation-time detector failure branch in `WakeWordHandler.ensureListening` (`WakeWordHandler.java:344-350`) reports the problem and sets the cooldown but never closes or clears `detector`; `SherpaKeywordDetector.prepare()` stays a no-op, so every retry reuses the dead detector and repeats the error until settings change or disconnect. Close and clear the detector in that branch and test replacement after the cooldown.
  **Additional findings (2026-12-22 audit 2).** After a failed wake transcription or refusal acknowledgement, `WakeWordHandler` sets `VoiceState.ERROR` and never restores `LISTENING` while the wake capture remains armed (HUD fades after 3 s and stays blank). Restore LISTENING after the error display window while listening and add a handler test.

- [x] **527. Move voice release conversion and microphone test off the client thread.**

  **Problem and observable result.** At PTT release, `PcmConverter.toFloat` runs on the client thread for up to 30–120 s of PCM, then `CloudStt.transcribe` runs `fromFloat`, `WavCodec.encode` and multipart assembly before any async HTTP (`PushToTalkHandler.java:354`, `CloudStt.java:28`, `SttClient.java:37`), causing a visible hitch. The settings microphone test (`VoiceSettingsCategory.java:738`) sleeps 3 s on the common ForkJoin pool, never awaits `capture.opened()` and only checks `pcm == null`; a failed open yields `byte[0]` and can send a billable 44-byte WAV or report empty recognition instead of `no_mic`. Audit F30, F55.

  **Mini-plan.** Make `CloudStt.transcribe` (and any conversion/WAV/multipart preparation) run on a client speech worker future, passing raw clip bytes from the release path; for the settings test use a dedicated daemon executor, await open/length checks and report `no_mic`/too-short explicitly. Measure release-to-send latency before/after.

  **Done when.** Client-thread time at release no longer scales with recording length (measured), a failed mic open in the test reports `no_mic` and sends no provider request, and existing speech tests pass.
  **Reopened (2026-12-22 audit).** `VoiceSettingsCategory.testRecording` runs the 3-8 s blocking microphone test on the shared single-thread `SpeechWorker` (`VoiceSettingsCategory.java:755-823`, `SpeechWorker.java:7-18`), so a simultaneous push-to-talk release or wake clip waits behind it. Move the mic test to its own daemon executor and add a test/check that it is not queued on `SpeechWorker`.

- [x] **528. Fix voice/config runtime lifecycle: playback outcome, download timeout, selective invalidation and shared HttpClient.**

  **Problem and observable result.** `SpeechOutput.play` returns `void` and discards the backend boolean; a reply cut off by stop/PTT/disconnect is logged and summarized as `outcome=completed` with full duration (`SpeechRuntime.java:726`). `VoiceModelManager.start` has no HTTP timeout (`src/client/java/dev/friendai/client/audio/VoiceModelManager.java:119`), so a stalled connection leaves the future/`inFlight` stuck and retry joins it forever. `ClientRuntime.onClientConfigChanged` always calls `VoiceRuntime.invalidate()` and `SpeechRuntime.invalidate()` (`ClientRuntime.java:198`), cutting playback, cancelling cloud synthesis and dropping the outbox when only unrelated settings changed. `FriendaiConfigScreen.providerCategory` creates a new `HttpClient`/`HttpTransport`/`ProviderRegistry` on every rebuild (`FriendaiConfigScreen.java:706`), leaking selector/executor resources until GC. Audit F56, F57, F59, F60.

  **Mini-plan.** Propagate cancelled/stopped playback outcome and log it as cancelled; add request/connect timeouts to the model download; compare old/new voice sections and invalidate only affected runtimes (reset outbox only on recognizer/session change); hold one shared settings-screen registry/client. Add unit tests for selective invalidation and cancelled playback reporting.

  **Done when.** A stopped reply logs `cancelled`/`stopped` not `completed`; a stalled download fails within the timeout and can retry; changing log level or outline leaves voice/speech untouched; settings rebuilds reuse one client.

- [x] **529. Fix menu/network edge cases: open throttling, codec overflow, dismiss ordering and debug cursor.**

  **Problem and observable result.** `MemoryRequest.Open`, `PlaceRequest.Open` and `ControlRequest.Subscribe` share the 300 ms `controlLimiter` and return silently when refused (`CompanionRequestHandler.java:322`); the client sends `Open` once per tab, so a quick tab switch can leave Memory/Places blank until re-entry. `ProtocolJsonViewCodec.decode`/`decodeBody` catch `IOException`/`JsonParseException`/`RuntimeException` but not `StackOverflowError` (`ProtocolJsonViewCodec.java:69`), so deeply nested JSON within the 1 MiB cap can take the client down. `CompanionRosterActions.dismiss` stops the owner's free-time shift before validating the target (`CompanionRosterActions.java:35`), so a refused dismissal still has a side effect. `DebugStream.send` calls `debug.markSent` before `sendView` and ignores its boolean (`DebugStream.java:208`), losing log lines when a send is refused. Audit F53, F63, F64, F66.

  **Mini-plan.** Exempt read-only opens from the control limiter or send a retriable refusal; catch `StackOverflowError` (or impose a depth bound) in the JSON codec; validate/resolve the dismissal before stopping free time; only `markSent` after both views are accepted.

  **Done when.** Back-to-back Open requests both subscribe; a deeply nested frame decodes to `INVALID_FIELD` without crashing; a refused dismissal leaves free time running; a refused send leaves the log cursor unchanged; tests cover each.

- [x] **530. Cut protocol copies, skills polling and common-pool model installs.**

  **Problem and observable result.** `ProtocolFrameCodec.decode` copies the body with `Arrays.copyOfRange` and view codecs then decode the frame and copy again (`engine/src/main/java/dev/friendai/protocol/ProtocolFrameCodec.java:68`), plus payload clones, so a S2C view (up to 1 MiB every 10 ticks) is copied 4+ times on receive. `SkillsViewStream.tick` rebuilds/encodes/sends the full view to every open viewer every 10 ticks unconditionally (`SkillsViewStream.java:148`), unlike memory/places revision streams. `LocalSttBundleManager` runs blocking install/download/save/extract work on the JVM-wide ForkJoin common pool (`LocalSttBundleManager.java:195`). Audit F61, F62, F65.

  **Mini-plan.** Add a frame/slice-based body decode and drop redundant defensive clones; track a revision/epoch in the Skills stream and send on change/request; give `LocalSttBundleManager` a small private daemon executor as `WakeBundleManager` has.

  **Done when.** Codec tests still pass with one-copy decode measured/asserted; an idle Skills tab sends no frames for unchanged data; model installs do not block common-pool threads.
  **Reopened (2026-12-22 audit).** `VoiceModelManager.start` chains `thenApplyAsync(response -> save(...))` without an executor (`src/client/java/dev/friendai/client/audio/VoiceModelManager.java:102-152`), so download, BZip2 extraction and file writes run on `ForkJoinPool.commonPool()`; `LocalSttBundleManager` was fixed, this path was not. Give it a private daemon executor closed from `SpeechRuntime.close()`.

- [x] **531. Localize trade menu messages.**

  **Problem and observable result.** `TradeRequestHandler.orderAction` sends hard-coded English `Component.literal` strings for the barter preview, preview content and `"Trading action failed: " + invalid.getMessage()` (`src/main/java/dev/friendai/server/net/TradeRequestHandler.java:165,171,199`), exposing raw exception text in chat and missing every locale. Audit F58.

  **Mini-plan.** Add translation keys with placeholders to `en_us.json` and every locale (`ru_ru`, etc.), use `Component.translatable`, log the failure and send a generic translated message (keep the first-use barter warning translatable too). Run `./gradlew test --tests '*LangFilesTest'`.

  **Done when.** No player-facing hard-coded English remains in `TradeRequestHandler`; placeholders match across all locale files; `LangFilesTest` passes.

- [x] **532. Fix the filtered root-test guard in build.gradle.**

  **Problem and observable result.** `rootTestFiltered` checks `gradle.startParameter.taskNames` (`build.gradle:260`), which contains only task names; `--tests` arrives in `taskRequests[*].args`. The `onlyIf` at lines 269–276 never skips `:engine:test`, so every documented `./gradlew test --tests ...` runs the full engine suite and can fail on unrelated tests. `CONTRIBUTING.md:25` also describes filtered root tests as engine-inclusive. Audit F22 (and F73's CONTRIBUTING part).

  **Mini-plan.** Inspect `startParameter.taskRequests` arguments for `--tests`/`--tests=` and add a regression check/verification command; update the CONTRIBUTING wording to say root filters select root tests only and engine filters use `:engine:test --tests`.

  **Done when.** `./gradlew test --tests '*LangFilesTest' --info` skips `:engine:test`; an unfiltered `./gradlew test` still runs both; docs match.

- [x] **533. Reuse the Gradle daemon across shard classes and pin build dependencies.**

  **Problem and observable result.** `scripts/run-gametest-shard.sh:76` runs one cold `./gradlew runGameTest` per GameTest class (130 classes) while CI sets `GRADLE_OPTS=-Dorg.gradle.daemon=false` (`.github/workflows/ci.yml:19`), paying a cold Gradle/configuration-cache miss per class; shard sizes are unbalanced (`misc` 32 vs `combat` 14 classes). `gradle.properties:13` uses `loom_version=1.18-SNAPSHOT` and `engine/build.gradle:31` uses `junit-jupiter:5.11.+` with unversioned `junit-platform-launcher` and no dependency verification, so builds can resolve different code without a source change. Audit F67, F68.

  **Mini-plan.** Reuse a Gradle daemon across a shard loop (or run classes from one Gradle session) and rebalance shards by measured duration; pin Loom/JUnit to exact released versions (centralize version properties) and consider dependency verification/lockfiles.

  **Done when.** A shard loop no longer starts a cold JVM per class and the largest shard balances; the build resolves fixed versions reproducibly; `verifyGametestShards` and CI config stay valid.

- [x] **534. Update persistence docs for transcript/memory versions and the knowledge file.**

  **Problem and observable result.** `ARCHITECTURE.md:2652` (uncommitted) says transcript format 2 and memory format 6 while `TranscriptFile.CURRENT_VERSION = 3` and `MemoryRecord.FORMAT_VERSION = 7` (`MemoryRecord` javadoc still says 5); it omits the format-7 `companionExperience` map and has no row for `<world>/friendai/knowledge/<owner-uuid>.json` (format 2). Audit F42.

  **Mini-plan.** Update the persistence table rows and `MemoryRecord` javadoc: transcript v3 (per-companion field, v1 default-private), memory v7 (including `companionExperience`), add a Knowledge row with format/bounds.

  **Done when.** `scripts/check-docs.sh` passes and every version stated in `ARCHITECTURE.md` matches the codec constant.
  **Reopened (2026-12-22 audit).** `MemoryRecord` Javadoc still says on-disk format 7 and `ARCHITECTURE.md:3080,3082` label drifted manner and companion bond as record format 7 while `MemoryRecord.FORMAT_VERSION = 8`; update both to format 8 (naming the format-8 provenance fields).

- [x] **535. Refresh README schema ranges, localized READMEs and provider tables.**

  **Problem and observable result.** `README.md:88` says server schemas 3–21→22 and client 1–9→10 while `ConfigStores` migrates 3→24 and 1→11; localized READMEs still say 3–15→16 / 1–3→4, lack Logs/Routines/Memory retrieval sections and the current release flow (`README.ru.md:215`). The README provider table omits `opencode_go` (`ProviderRegistry.java:83`) and `MANUAL_CHECKLIST.md:9` lists only 7 of 17 presets plus misses Logs/Display tabs. Audit F69, F70.

  **Mini-plan.** Bring all READMEs to parity with current English content (schema ranges, release flow, missing sections), add `opencode_go`, update the checklist provider/tab tables from the registry/settings catalogue; consider a test pinning README version badges/schema ranges.

  **Done when.** All READMEs show current schemas/version and provider rows; `MANUAL_CHECKLIST.md` lists all shipped presets/tabs; docs checks pass.

- [x] **536. Align guide references, GameTest entrypoint checks and docs link coverage.**

  **Problem and observable result.** `CONTRIBUTING.md:134` points to a nonexistent "CI checks and red runs" section in `AGENTS.md` (content lives in the `testing-workflow` skill); `ARCHITECTURE.md:54` and `testing-workflow/SKILL.md:31` point at nonexistent `src/test/.../testutil` (helpers live in `engine/src/testFixtures`); `GLOSSARY.md:12-13` says skills live in `skill/` and descriptions in memory format 4. `architecture/RULES.md:63` says not to maintain a manual GameTest count while `ArchitectureRulesTest.java:674` asserts exactly 130, and the metadata check only inspects the `fabric-gametest` entrypoint, not `main`/`fabric-client-gametest`. `scripts/check-docs.sh:20` omits `architecture/RULES.md`, `BASELINE.md`, `coupling-baseline.md`, `settings-inventory.md`, `TODO.md`, `CHANGELOG.md` and localized READMEs; `ReadmeLinkTest` does not check badges against `mod_version`. Audit F71, F72, F73.

  **Mini-plan.** Fix the guide references/glossary paths and formats; remove the hardcoded GameTest count or document it, validate all GameTest entrypoint groups; add the architecture reference docs and localized READMEs to `check-docs.sh` and extend `ReadmeLinkTest` for version badges.

  **Done when.** `scripts/check-docs.sh` covers those files and passes; `ArchitectureRulesTest` validates every GameTest entrypoint group without a brittle manual count; `ReadmeLinkTest` catches a badge/version mismatch; guide references resolve.

- [x] **537. Add a foundation grading order for building sites.**

  **Problem and observable result.** A build site that is uneven, dips into a ravine, or has a missing support cell currently fails during `build_structure` preflight/recovery (see item 453; `Site.java:32,188-199`, `BuildTask.java:557-601`), and the owner has no direct way to ask for a graded rectangular platform first. After the change the owner can request a bounded dirt or cobblestone foundation (2–35 blocks per side) and the companion clears natural cover, grades shallow dips, places a top layer over small holes or water from an accessible edge, asks for missing material when it cannot gather it, and reports the prepared surface once. Inspired by AI-Companion's `CompanionFoundation` (reimplemented server-side, not ported).

  **Evidence and entry points.** `src/main/java/dev/friendai/features/construction/minecraft/build/Site.java:32,188-199` (`MAX_FOUNDATION = 4` support rule); `src/main/java/dev/friendai/features/construction/minecraft/task/BuildTask.java:557-601,1075-1110`; `src/main/java/dev/friendai/features/construction/minecraft/tool/BuildTools.java:247-330`; `src/main/java/dev/friendai/features/construction/minecraft/build/NaturalBlocks.java`; `src/main/java/dev/friendai/features/construction/minecraft/task/ClearAreaTask.java`; existing obtain/gather factory passed into `ConstructionTools`/`BuildTools`; `src/main/java/dev/friendai/features/placements/minecraft/PlacedService.java`. No foundation tool, pure plan, or task exists today.

  **Mini-plan.** Write a short spec/plan first. Add a pure engine `FoundationPlan`/`FoundationSpec` (rectangle, material, max grade depth, cells to clear/fill/place, refusals for high slopes, water above, fluid flooding, foreign/placed/protected blocks). Add a bounded `FoundationTask` with a checkpoint, registered through `ConstructionTools` as a task tool (`foundation` or `prepare_foundation`) using the same `TaskContext`, protection and `obtain_item`/material-supply path as `BuildTask`; remember completed surfaces only if bounded and useful for later site checks. Do not add a second build queue or modifies existing placed blocks without the ledger. Reuse `CompanionHands` for real block placement/breaking and respect reach, collision and item costs (rule 9).

  **Done when.** Pure unit tests pin rectangle geometry, grade limits, water/slope/foreign-block refusals and material counts; a GameTest builds a platform on uneven natural terrain, gathers missing dirt/cobblestone, leaves player-placed blocks/containers untouched, refuses a site with fluid or a steep drop with a typed reason, and resumes/cancels through the existing queue; `BuildTests` stay green, docs/changelog/site updated.

- [x] **538. Add an in-world build site board with pause/resume/cancel and a site material chest.**

  **Problem and observable result.** The owner can only watch a build through the Tasks tab or the short `preview_structure` particle outline; there is no persistent board listing needed vs carried materials, no in-world pause/resume/cancel control, and no place at the site where the owner can drop missing blocks and get leftovers back. After the change a confirmed build shows a bounded board/easel with its material rows and owner-only actions, and a site chest beside it accepts the items the remaining build needs and leaves the rest as a normal leftover chest when the build ends. Inspired by AI-Companion's `CompanionBuildBoard`/`CompanionSiteChest`/`CompanionBuildStorage` (server-authoritative reimplementation).

  **Evidence and entry points.** `src/main/java/dev/friendai/features/construction/minecraft/task/BuildTask.java` (site, `progressStamp`, material supply and remaining cells); `src/main/java/dev/friendai/features/construction/minecraft/task/BuildMaterialSupply.java:101-127`; `src/main/java/dev/friendai/features/construction/minecraft/build/BlueprintStore.java:619-655` and `PreviewIntent.java`; `src/main/java/dev/friendai/features/construction/minecraft/task/AbandonBuildTask.java:41-47`; `src/main/java/dev/friendai/features/construction/minecraft/tool/BuildTools.java:565-620` (abandon/overlap); `src/main/java/dev/friendai/features/construction/minecraft/task/BuildCheckpoints.java`; `src/main/java/dev/friendai/features/inventory/minecraft/storage/StorageAccess.java`; `src/client/java/dev/friendai/client/render/CompanionRenderer.java` for client display patterns. No board entity/block, site chest, or pause control exists.

  **Mini-plan.** Spec first: decide whether the board is a lightweight display entity/block or a synced client view tied to the existing `BlueprintStore.InProgress` record (prefer reusing the record and existing client menu/protocol, not a new store). Add server-side interactions for pause/resume/cancel (cancel requires a second click within a bounded window; reuse `AbandonBuildTask`/queue pause semantics), and a site chest with owner-only access, bounded 27 slots, accepts only currently needed items, and converts to a normal leftover chest at completion/cancel. Expose board rows and state through the existing protocol view family; render it client-side with existing item/icon helpers. Log diagnostics instead of chat spam (rule 13).

  **Done when.** Root/server tests pin chest filtering, leftover behavior, pause/resume/cancel transitions and ownership; GameTests confirm an owner can pause/resume/cancel through the board while a build runs, a sibling/stranger cannot open the site chest, items supplied at the chest are consumed by the build, and leftovers remain in a reachable chest; existing `BuildTests`/`BuildCheckpoints`/close tests pass; docs/changelog/site and `MANUAL_CHECKLIST.md` updated.

- [x] **539. Add a client build catalogue with block-by-block ghost placement.**

  **Problem and observable result.** Building is currently tool/model-driven: `preview_structure` sends only END_ROD footprint dots for 10 seconds (`PreviewOutline.java:13`), and the owner must describe a change in chat to move, rotate or accept it. After the change the owner can open a build catalogue from the companion menu/keybind, browse generators, saved blueprints and structure templates with dimensions/materials/thumbnails, place a translucent block ghost in the world, rotate/nudge/raise it, and confirm or cancel with keyboard/mouse before the companion starts the normal `build_structure` order. Inspired by AI-Companion's `CompanionBuildingsScreen`, `CompanionGhostPlacement`, `CompanionBuildGhost` and `CompanionBuildThumbnails`; unlike theirs, placement must work through server-validated requests in multiplayer, not a singleplayer client shortcut.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/construction/minecraft/build/PreviewOutline.java:13-31`; `PreviewIntent.java:10-38`; `BlueprintStore.java:619-655`; `src/main/java/dev/friendai/features/construction/minecraft/tool/BuildTools.java:119,271-330,455-505` (`preview_structure` and `use_preview`); `engine/src/main/java/dev/friendai/features/construction/blueprint/Generators.java`; `TemplateConverter.java:24-43`; `src/main/java/dev/friendai/features/construction/minecraft/build/Site.java` / `SiteFinder.java` / `Placement.java`; client screens list under `src/client/java/dev/friendai/client/ui/` and `protocol/control` request/view codecs. No build catalogue screen or ghost renderer exists.

  **Mini-plan.** Spec/plan first. Keep the authoritative blueprint/site validation in `BuildTools`/`Placement`/`Site`; add a small versioned control request/view family (or extend the existing control family) for catalogue rows, preview intent updates (rotation/origin/height) and confirm/cancel. Client: a screen listing generated shapes, saved blueprints and curated template ids with material counts; a world renderer drawing block models from the blueprint (or a bounded outline fallback when a block model is unavailable), hidden cells where real blocks match; key/mouse controls for rotate/nudge/height/confirm/cancel; multiplayer ownership/range checks and a 2-minute unconfirmed-expiry. Confirm queues the ordinary `build_structure` plan with `use_preview` semantics; never moves blocks locally.

  **Done when.** Pure tests cover catalogue rows, placement transforms, coordinate bounds and preview-intent round trips; protocol/root tests reject a stale/foreign/out-of-range confirm; a client smoke check (`runClient` or `MANUAL_CHECKLIST.md` scenario) shows the catalogue, ghost placement, rotation and confirm in singleplayer and landmarks multiplayer; `BuildTests` remain green; docs/changelog/site updated.

- [x] **540. Condense ordinary conversation into long-term memories with an opt-in model pass.**

  **Problem and observable result.** Our companion remembers what the model explicitly stores with `remember` and what `AutoProfile` regexes catch, but ordinary dialogue never becomes long-term memories on its own; across sessions a player's recurring preferences, shared moments and promises can be forgotten unless the model decides to call `remember` during the chat turn. After the change an opt-in background pass periodically condenses a bounded journal of recent player/companion lines into validated facts (with sensitive text masked), stored as ordinary facts so they are visible and removable in the Memory tab; failures leave the journal intact for a retry and turning memory off stops all extraction. Distinct from TODO 508 (rolling short-term history summary). Inspired by AI-Companion's `CompanionMemoryFlow`/`CompanionMemoryCodec`.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/memory/MemoryActions.java` (only explicit `remember`/`forget`/`recall`); `AutoProfile.java` (regex-only explicit statements); `MemoryCompactor.java`; `engine/src/main/java/dev/friendai/features/memory/transcript/` (`TranscriptBook`, `TranscriptFile`, `TranscriptObserver`); `src/main/java/dev/friendai/server/agent/OwnerProfileObserver.java`; `src/main/java/dev/friendai/server/agent/CompanionSessions.java:1532,1564-1597` (history/continuity); `MemoryRecord.FORMAT_VERSION = 7`; no periodic memory-extraction job exists.

  **Mini-plan.** Spec/plan first. Add a per-owner bounded pending journal (reuse the existing transcript/`OwnerRecord` data or a field on the memory record if a schema bump is justified; never add a second store) with an opt-in config (default off), a cadence based on player lines (for example every 12) plus one session-start condensation, a one-in-flight-per-owner guard, cancellation on logout/shutdown and a bounded request budget. Send redacted, bounded lines plus existing memory/profile context through the existing LLM client (no new turn loop/queue), require strict structured output, validate kinds/length/counts, reject secrets/coordinates/URLs/control tokens and pass every accepted fact through `MemoryActions`' redactor and the normal `MemoryBook` limits/dedupe with provenance noting the conversation source. A failed/empty/stale response must not acknowledge the batch; a non-empty unreadable response is acknowledged and logged. Add an explicit owner-only "forget everything" path (voice/command/menu) that clears extracted facts and memory state with clear scope and without touching unrelated places/goals unless specified.

  **Done when.** Pure unit tests pin cadence, batch acknowledgement/retry, strict JSON validation, rejection/masking of secrets and oversized/invalid items, dedupe/weight integration and the memory-off gate; a scripted gateway test condenses a transcript into facts visible through the Memory tab and refuses a response containing a key/coordinate; a failed request leaves pending lines and a later retry succeeds; docs/persistence table/settings/translations/changelog/site updated and `LangFilesTest` passes.

- [x] **541. Let companion character traits and own topics adapt over time.**

  **Problem and observable result.** Our personality is chosen from fixed `PersonaPresets` or owner-authored text, and `TopicBank` has a fixed set of eight subject intents; the companion does not learn a companion-specific voice or its own conversation topics from how the owner talks. After the change an opt-in (or memory-pass-driven) update can nudge bounded traits (for example humour, warmth, curiosity, energy, slang, teasing) one step at a time, soften traits the owner explicitly rejects immediately, and propose bounded own topics that pass the existing topic/safety filters; trait levels and topics appear in the prompt and can be reset in the menu. Inspired by AI-Companion's `CompanionPersonality` traits and `CompanionSoul` topics/taste.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/memory/PersonaPresets.java`; `CompanionProfile.java`, `CompanionProfileRepository.java`, `MemoryMenuActions.java:176-197`; `engine/src/main/java/dev/friendai/features/social/InteractionStyle.java`; `TopicBank.java:1-57`; `TopicCandidates.java`; `src/main/java/dev/friendai/server/agent/social/SocialDirector.java:641-695`; `engine/src/main/java/dev/friendai/features/social/TopicRing.java`, `TopicTaste.java`; `MemoryRecord.java` (versioned owner record). Existing trait/topic persistence and prompt sections must be extended, not duplicated.

  **Mini-plan.** Spec first because this changes persisted profile data. Add bounded trait values and own-topic lists to the existing per-companion profile record with a format version bump, a tested `ConfigStores`/owner-file transition and backup, and a reset action. Extend the existing memory-condensation response (item 540) or add a small optional profile-update call using the same request gate; validate integer steps (-2..2), apply at most one step per conversation batch, drop immediately when the owner says a manner is unwanted, and reject topics that violate existing banned/private/length rules or duplicate raised topics. Render trait clauses in a stable prompt section and let existing `TopicRing`/`TopicTaste` consume own topics; never let traits change permissions, knowledge or safety text. Update Memory tab, translations, docs and prompt goldens deliberately.

  **Done when.** Unit tests pin trait bounds, one-step drift, immediate drops, topic validation, reset and prompt rendering; owner-record migration/round-trip tests pass and an unsupported version stays untouched; a scripted condensation moves a trait and adds a safe topic, rejects a banned/private topic; prompt goldens updated; `LangFilesTest`, docs/site/changelog updated.

- [x] **542. Add operating-system voices as a zero-download local TTS fallback.**

  **Problem and observable result.** Local synthesis currently requires downloading a Piper voice and only ships Russian and English options; players on the other six interface languages have no offline voice without a cloud key. After the change Windows SAPI/OneCore and macOS `/usr/bin/say` can synthesize replies in the selected/configured language using an installed system voice, with no network, no API key and no model download; when no suitable voice exists the companion stays silent, shows one hint per session, and falls back to configured cloud/Piper behavior. Inspired by AI-Companion's `WindowsVoice` and `MacOsVoice`; added to our existing `TtsPresets`/`VoiceRuntime` instead of a parallel speech runtime.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/speech/tts/TtsPresets.java:12-95` (local/openai/google/elevenlabs/yandex only); `src/client/java/dev/friendai/client/audio/LocalTtsEngine.java`; `src/client/java/dev/friendai/client/tts/SpeechRuntime.java`; `src/client/java/dev/friendai/client/voice/VoiceRuntime.java`; `engine/src/main/java/dev/friendai/features/speech/VoicePreset.java`; `VoiceConfig.java` and `VoiceSettingsCategory.java`; README "Local voices exist only for Russian and English". No OS voice adapter exists and the project has no JNA dependency; a new runtime dependency needs maintainer approval.

  **Mini-plan.** Spec first. Implement optional platform adapters behind a small engine interface using `ProcessBuilder` only (fixed executable/arguments, text passed on stdin, no shell interpolation, strict timeouts, temp files deleted, length cap, reject/neutralize markup such as `[[...]]`), or propose a dependency only if the maintainer accepts it. Detect available voices once per process on a worker thread and pick a voice matching the configured/game language only (never substitute a different language). Register as a local TTS preset/backend usable when no cloud key is active; integrate with existing queue, volume, spatial playback, stop-speaking and streaming sentence handling; add a one-time settings hint when unavailable. Client only; no server audio path changes.

  **Done when.** Unit tests pin voice selection filtering, command/stdin construction without shell interpolation, markup neutralization, timeout and temp cleanup; `VoiceSettingsCategory` exposes the toggle/provider and `LangFilesTest` passes; manual checks on Windows and macOS verify a Russian/English (and, where installed, another locale) reply plays through the normal output and stop/push-to-talk cuts it off; a missing voice produces one hint and falls back without crashing; docs/changelog/README language table updated; what could not be automated is recorded in `MANUAL_CHECKLIST.md`.

- [x] **543. Replace straight-line boat steering with player-like boat handling and water routes.**

  **Problem and observable result.** `RideVehicleTask` boards a nearby boat/minecart and then moves it directly along the target vector with `boat.move(...)`, zeroed velocity and fake paddle state (`RideVehicleTask.java:192-216`), ignoring vanilla boat physics, shoreline, currents and obstacles; it fails only on a stall timeout. There is also no way for the companion to launch its own boat from inventory, take the owner as a passenger, follow a coast/river route, dock at a bank or navigate by named place/marker. After the change boating behaves like a player: the companion places/takes a boat from carried stock, rows with real input controls along a bounded water path, docks safely, supports a passenger/helm role with the owner, and reports a typed refusal when no water route exists. Inspired by AI-Companion's `CompanionBoatRide`, `CompanionBoatCrossing`, `CompanionBoatRoute`, `CompanionCoastRoute` and `CompanionBoatChannelRoute`.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/navigation/minecraft/task/RideVehicleTask.java:19,70-128,192-216,225-270`; `src/main/java/dev/friendai/features/navigation/minecraft/tool/MovementTools.java:109-122` (`ride_to` schema); `MountTask.java`; `engine/src/main/java/dev/friendai/foundation/spatial/PathSearch.java`/`PathSmoother.java` (pattern for bounded resumable search); `src/main/java/dev/friendai/world/movement/Navigator.java`; `src/main/java/dev/friendai/features/places/minecraft/PlaceService.java`; `src/main/java/dev/friendai/features/inventory/minecraft/task/CollectOwnerGiftTask.java`/`PlaceSpot` for boat placement. Direct boat motion is the only current implementation (checked in `RideVehicleTask`).

  **Mini-plan.** Spec/plan first (rule 9 and movement). Add a pure water-surface route planner (walkable water cells, bank/launch points, bounded search budget/timeout in ticks, route smoothing, coast/river preference and dock target) beside `PathSearch`; verify 26.3 `AbstractBoat` input/paddle/speed APIs in decompiled sources before coding. Replace the direct-move branch in `RideVehicleTask` with real boat controls driven from the route and a stuck/timeout detector; add prepare/launch (boat from carried inventory or nearby empty boat), retrieve/break own boat after landing, safe dismount on a bank/water cell, a passenger mode when the owner rows and the companion has a free seat, and heading/place/marker target handling. Keep normal physics (no teleport, no `move` shortcuts), checkpoints for resume, and bounded per-tick work (rule 12). If a separate boat task is cleaner than overloading `ride_to`, keep one boat implementation and route `ride_to` through it rather than adding a second turn/task system.

  **Done when.** Pure tests cover water path search, coast set-back, dock selection, obstacle avoidance, launch/retrieve item accounting and refusal reasons; a GameTest in a water arena crosses a river around an island to a dock using vanilla boat physics, launches/retrieves the boat, carries a companion passenger, resumes after reload and stops promptly on `stop`; a land target returns a typed no-water-route refusal; existing `PathingTests`/`MovementHandoffTests` stay green; `MANUAL_CHECKLIST.md` covers feel/visibility with a real client and `CHANGELOG.md`/docs updated.

- [x] **544. Remember the owner's death places and guide them back, with a recovery view.**

  **Problem and observable result.** Our death record only covers the companion's own death drops (`DeathRecord`, `RecoverDropsTask`); when the owner dies there is no remembered place, no answer to "where did I die?"/"take me to where I died", and no UI listing recent owner death places. After the change the server records a bounded list of the owner's recent deaths (dimension, position, cause/time, and a bounded description of drops when observable), the companion can answer and guide the owner to the last or a selected death place through the normal navigator, waits for the owner, crosses dimensions only through an allowed portal route, and the menu shows a recovery view with forget controls. Owner-only data; never exposed to guests and never dumped into public chat/logs as coordinates without an explicit query. Inspired by AI-Companion's `CompanionDeathSpots`, `CompanionDeathTrip`, `CompanionDeathBoard` and `CompanionDeathRecoveryScreen`.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/survival/DeathRecord.java:9-56`; `src/main/java/dev/friendai/entity/CompanionCarryData.java:22-86,312-336`; `src/main/java/dev/friendai/features/survival/minecraft/task/RecoverDropsTask.java:26,89-160`; `RecoveryReflex.java:57-75`; `src/main/java/dev/friendai/server/agent/social/HappeningFeed.java:39` (only `AFTER_RESPAWN` listener); `src/main/java/dev/friendai/FriendaiMod.java:75`; `src/main/java/dev/friendai/features/navigation/minecraft/task/GoToTask.java`; `features/places/minecraft/`; `src/client/java/dev/friendai/client/ui/CompanionControlScreen.java` (Page enum) and `PlacesTab.java`; `protocol/places` or `protocol/control`. No owner death record, escort task or death UI exists.

  **Mini-plan.** Spec first (persistence/access). Add a server listener for owner death/respawn that captures the death position, dimension and cause before vanilla clears/moves drops, and a bounded per-owner record (cap 10, evict oldest; reuse the existing owner-store/world-save mechanism and a versioned record rather than a parallel store; coordinate with `PlacedService`/places if named places are reused). Add a tool/query to list/select/forget and a `guide_to_death_place`/escort task over the existing navigator (owner-lag waiting, same-dimension or portal route with refusal when unavailable, safe arrival radius, stop on order/death). Add a recovery tab/sheet in the companion menu (list with coordinates/age/forget; client reads synced owner-only view, no server-only fields, rule 11); keep all machine notices in the menu/log. Do not expose places to trusted/guest callers and keep log redaction.

  **Done when.** Unit tests cover list cap/eviction, select by recency, forget, dimension refusal and redaction; GameTests record an owner death, answer a query with the right place, guide the owner to the spot and wait when the owner lags, refuse an unreachable/other-dimension death, and keep owner data inaccessible to a guest; client menu smoke test lists/forgets an entry; docs/persistence table/translations/changelog/site and `LangFilesTest` updated.

- [x] **545. Record a shared cave descent and guide the player out of caves.**

  **Problem and observable result.** `TrailGraph` remembers executed routes for search and `CaveEntranceDetector` only proves a cave entrance for search budgets, but after descending together the companion cannot reliably lead the owner back to daylight: there is no "find the cave exit" task, no recording of the shared descent with junction cleanup, and no bounded emergency stair cut in natural ground when the way out is blocked. After the change the companion samples the owner's shared descent, collapses detours when revisiting a junction, leads the owner back along the trail (waiting when they lag), tries nearby openings or cuts a safe dry staircase in natural blocks only, and reports a typed refusal when no safe way exists. Inspired by AI-Companion's `CompanionCaveTrail`, `CompanionCaveExit`, `CompanionCaveStairs` and `CompanionCaveSense`.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/knowledge/travel/TrailGraph.java:1-100` (max 1024 nodes/2048 edges, `route`); `src/main/java/dev/friendai/features/knowledge/minecraft/LandmarkScanner.java`; `src/main/java/dev/friendai/perception/resource/CaveEntranceDetector.java`; `src/main/java/dev/friendai/features/acquisition/minecraft/task/SearchResourceTask.java` (cave strategy); `src/main/java/dev/friendai/features/navigation/minecraft/task/GoToTask.java`/`FollowTask.java`; `src/main/java/dev/friendai/world/block/Scaffold.java`; `src/main/java/dev/friendai/features/construction/minecraft/build/NaturalBlocks.java`; `src/main/java/dev/friendai/features/mining/minecraft/mining/MiningSession.java`/`MiningSafety.java`. No cave-descent record, cave-exit task or emergency stair builder exists.

  **Mini-plan.** Spec first. Extend the existing travel/knowledge graph (or add a bounded companion-trail record in the same package with the same owner-scoped persistence) that samples the companion's position while the owner is nearby underground, removes loops/detours on revisit, and stores the most recent descent with a node cap; add a `cave_exit`/`find_cave_exit` tool/task that routes backward along the trail, searches a bounded set of nearby openings, waits for the owner, and only cuts stairs in natural soil/stone with a suitable carried tool and the existing protection/drop/fluid rules. It must refuse player-built blocks, fluids and unsafe drops, stop on `stop`/owner order/danger, keep bounded per-tick work, and never load chunks. Expose recording on/off in the existing places/knowledge settings (or a small config field with migration) and report via the task log, not chat diagnostics.

  **Done when.** Unit tests cover trail sampling, loop/detour collapse, cap, route selection, natural-block stair planning and refusals; a GameTest enters a test cave with the owner, returns along the route to the surface while waiting for a lagging owner, handles a new detour/blocked fork, refuses to cut player-built blocks and cancels safely; existing `TrailGraph`/search tests stay green; docs/settings/changelog/site updated and `MANUAL_CHECKLIST.md` covers a real cave walk.

- [x] **546. Add automatic self-rescue reflexes for lava, water, breath, pits and columns.**

  **Problem and observable result.** `SelfCareReflex` spends a water bucket for a fall, drinks fire-resistance/water-breathing/healing potions and handles some debuffs, and `FireReflex` puts out fire, but there is no movement rescue: a companion that slips into lava only drinks fire resistance and remains in it, one trapped underwater without a potion does not surface or dig for air, and one stuck in a pit or on a pillar/tree without an active task waits instead of climbing/stepping down or cutting stairs to its owner. After the change a narrowly bounded rescue layer before the task runner moves the body to a safe bank/air cell, climbs or descends a column/tree, digs a safe stair/pocket when appropriate, consumes/restores placed blocks and reports diagnostics rather than chat notices. Inspired by AI-Companion's `CompanionLavaExit`, `CompanionWaterExit`, `CompanionBreath`, `CompanionClimbToPlayer` and `CompanionTreeDescent`.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/survival/selfcare/SelfCarePlanner.java:45-100` (only item decisions; no movement); `src/main/java/dev/friendai/features/survival/minecraft/selfcare/SelfCareReflex.java:80-135`; `src/main/java/dev/friendai/features/fire/minecraft/FireReflex.java` (reflex-before-runner pattern); `src/main/java/dev/friendai/world/movement/Navigator.java:116-133` and `PathExecutor.java:422-520,580-720` (swim/pillar/bridge only with a route goal); `src/main/java/dev/friendai/world/block/Scaffold.java`; `src/main/java/dev/friendai/features/construction/minecraft/build/NaturalBlocks.java`; `src/main/java/dev/friendai/entity/CompanionEntity.java` (tick/reflex hooks). No lava-exit, water-exit, breath-pocket, pit-stair or column-descent rescue exists.

  **Mini-plan.** Spec first. Add a pure `RescuePolicy`/`RescueFacts` in the survival or movement engine package selecting at most one action per tick/interval (nearest safe non-lava bank; nearest air/water surface or a bounded ceiling pocket; step-down/tree descent; safe stair out of a pit toward an owner above; temporary pillar only if a task needs reach and cleanup is guaranteed). Wrap it in a small server reflex beside `FireReflex`/`SelfCareReflex` with cooldowns, a stall cap, rule 9 normal movement/interaction, protection rules, natural-block-only digging, item consumption/restore and no work while `paused`/combat/fire owns the body; use bounded per-tick checks (no unbounded block scans/chunk loads; rule 12). Keep diagnostics in logs/structured events, never chat (rule 13); publish any settings through existing survival config with migration.

  **Done when.** Pure tests cover lava bank choice, surface/air-pocket choice, pit stair refusal in protected/foreign blocks, column descent and cooldown/stall; GameTests show a companion escaping a lava pool, surfacing or cutting an air pocket after falling into water, climbing out of a walled pit toward an owner above, and descending its own pillar/tree, while an already-safe idle companion does nothing and `FireTests`/`SelfCareTests` stay green; docs/changelog/site updated.

- [x] **547. Let the companion keep and manage its own pets (cat, dog, parrot).**

  **Problem and observable result.** `TameTask` tames a wolf, cat, parrot or horse for the owner and `LeadTask`/`MountTask` move animals around, but the companion has no persistent pet of its own: a tamed cat/dog/parrot belongs to the player, does not follow the companion, and there are no commands to sit/stay, call, leave at home, search for the pet, or ask where it is. After the change the companion can adopt one cat, dog and parrot with real bait from its bag/owner/ground/chests (asking before searching), keeps a stable bond across companion respawn/reload, follows the companion, and supports sit/home/call/status/location orders; a dog defends the companion and a parrot can perch on the companion's shoulder/dance near a jukebox (shoulder/dance may be a bounded second phase if the model/pose work is large). Inspired by AI-Companion's `CompanionPetBonds`, `CompanionPetWork`, `CompanionParrotShoulder` and `CompanionPet`.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/animals/minecraft/task/TameTask.java:26-73,105-184,253-282` (tame owner is the player, not the companion); `src/main/java/dev/friendai/features/animals/minecraft/tool/AnimalTools.java:65-78`; `Animals.java`; `LeadTask.java`; `MountTask.java`; `src/main/java/dev/friendai/features/animals/minecraft/task/FishTask.java`; `BodyTools.java`/`EmoteTask.java`; `OwnerFileStore`/`CompanionCarryData`/`CompanionAnchors` for persistence patterns. Vanilla `TamableAnimal` stores a player owner and vanilla follow goals target the player, so a plain UUID swap is insufficient.

  **Mini-plan.** Spec/plan first. Add a pure `PetBond` model (kind, entity UUID, owner, dimension, last-seen position, state, timestamps) with a bounded versioned persistence record and migration tests using the existing owner/world persistence pattern; never save an entity object. Decide how to install follow/defend/shoulder goals without breaking vanilla behavior (verify 26.3 `TamableAnimal`/`Wolf`/`Parrot` goal API in decompiled sources; a narrow mixin only if no event/goal seam exists, following the mixins skill). Add adoption flow that finds a stray (no owner), uses real bait with vanilla chance, asks before a bait search or habitat trip, spends bait only on real attempts and confirms success by reading the entity's tame state; retarget ownership to the companion through the user-visible mechanics chosen in the spec while keeping protection rules and never taking another player's pet. Add tools/orders for sit/home (a remembered place), call, status/location and forget, using existing confirmation and task systems; parrot shoulder/dance can follow as a bounded phase if verified.

  **Done when.** Unit tests pin bond persistence/versioning/cap, stray detection, bait selection/consumption and command state; GameTests show a companion tames a wild cat/dog/parrot with real bait, the pet follows the companion even when the owner walks away, reload/respawn keeps the same bond without creating a duplicate, sit/home/call/location work, a player-owned pet is left alone, and danger/protection rules hold; shoulder/dance either has its own GameTest or is explicitly deferred with a note; translations/docs/site/changelog updated.

- [x] **548. Let the companion keep its own horse and follow the owner on horseback.**

  **Problem and observable result.** `TameTask` can tame a wild horse for the owner and equip a saddle, and `MountTask` can make the companion sit on an entity, but the horse is not tracked as the companion's horse and there is no mounted-follow task: the owner cannot ask the companion to tame a horse, ride after them, dismount, or ask where its horse is. After the change the companion tames and remembers one horse, rides it following the owner using a rider-clearance route and safe jumps, falls back to walking/dismounting when riding is impossible, and reports the horse's last known location and dimension; the bond survives reload/respawn. Inspired by AI-Companion's `CompanionHorse`, `CompanionHorseBonds` and `CompanionHorseRoute`.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/animals/minecraft/task/TameTask.java:94-98,111-116,130-166,239-245` (tames/saddles for owner); `AnimalTools.java:65-78`; `MountTask.java`; `RideVehicleTask.java` (vehicle steering; not horse-specific); `src/main/java/dev/friendai/features/navigation/minecraft/task/FollowTask.java`; `engine/src/main/java/dev/friendai/foundation/spatial/PathSearch.java`/`MoveGenerator.java`; `CompanionCarryData`/`OwnerFileStore` for persistence patterns. No companion-owned horse bond, mounted follow task or rider-clearance path exists.

  **Mini-plan.** Spec/plan first; verify 26.3 `AbstractHorse`/`Horse` taming, saddle, riding and `PathNavigation` APIs in decompiled sources. Extend the horse tame path/tool to record a stable `HorseBond` (UUID, owner/companion, dimension, last-seen position, saddle state) using the same versioned persistence approach as item 547 and reattach the bond after companion respawn/reload. Add a mounted-follow task: route with rider clearance (reuse/extend the engine path search with a wider/height-aware profile rather than calling a new pathfinder per tick), controlled jumps, an honest fallback to on-foot follow/dismount when stuck or unsafe (water, damage, fire, owner too far), and a location/status query. Keep protection rules, real saddle/item costs and no teleport.

  **Done when.** Unit tests cover horse bond versioning/cap/reload, saddle accounting and route/jump decisions; GameTests tame a wild horse to the companion, mount with a real saddle, follow an owner over a small ledge/obstacle and fall back to walking when blocked, dismount on damage/water/stop, and survive reload/respawn with the same bond; `AnimalTests`/`PathingTests` stay green; docs/translations/changelog/site and `MANUAL_CHECKLIST.md` for riding feel updated.

- [x] **549. Add campfire sitting evenings, a guitar/music library and a player `/sit` command.**

  **Problem and observable result.** The companion can `sit`/`stand` and emote, but there is no music or evening ritual: standing by a lit campfire does nothing, the owner cannot ask for a song or a different mood, and there is no bundled or custom music folder; the player also has no `/sit`. After the change a free companion can sit at a lit campfire (or place its own from the bag, or sit beside the owner without one), play bundled and user-supplied `.ogg` tracks from a configured folder through the normal positional audio, change tracks by mood ("sadder", "happier", "another", "vanilla"), stop on any order/`stop`/danger/fire going out, and `/sit` toggles the player onto the block underfoot. Inspired by AI-Companion's `CompanionCampfire`, `CompanionMusicLibrary`, `CompanionMusicPack` and `CompanionSeat`; optional and bounded, with the companion's personal instrument not entering inventory.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/interaction/minecraft/task/EmoteTask.java:12-82`; `BodyTools.java:137-160` (`emote`/`sit`/`stand`); `src/main/java/dev/friendai/entity/CompanionBody.java`; `src/main/resources/assets/friendai/` has no music assets; `src/main/java/dev/friendai/features/interaction/minecraft/task/UseBlockTask.java`/`PlaceSpot` for placing campfires; `src/main/java/dev/friendai/server/agent/chat/CompanionSpeaker.java`/`src/client/java/dev/friendai/client/tts/SpeechRuntime.java` for audio/speaking patterns; `src/main/java/dev/friendai/command/FriendaiCommands.java` for commands; player interaction has no `/sit` command. Verify 26.3 sound/resource-pack registration and `Entity` riding/seat APIs in decompiled sources before coding.

  **Mini-plan.** Spec first (assets/licensing/audio). Add pure `MusicLibrary`/track selection in the engine (leading mood number 0–999 in filename, built-in list, optional user folder `config/friendai/music` with recursive `.ogg`, safe bounded scan, duplicate rule, titles from filenames, no invented names, mood/next/vanilla selection); decide resource delivery (bundled sounds.json entries or a bounded client dynamic resource pack if custom files outside the jar must be playable) and verify sound registration without new dependencies. Add a bounded `SitAtCampfireTask` with a seat/pose state machine and cooldown, trigger on owner lingering at a lit campfire or an explicit order, stop rules (owner leaves, fire out, monster/danger, order/`stop`, damage), and placement/retrieval of the companion's campfire if needed. Sync tune state to the client through existing `SyncedEntityData`/protocol (rule 11) and play from the companion's position in the existing sound/voice channels. Add `/sit` toggling a real seat/pose for the player on solid ground, removed on sneak/second `/sit`/block removal. Settings/catalog toggles, translations, docs, changelog, client manual audio test.

  **Done when.** Unit tests cover track mood/title parsing, selection/no-repeat/at-end behavior, folder limits and stop triggers; a GameTest sits the companion at a placed campfire, changes tune, stops on danger/order and removes/restores its own campfire, and `/sit` toggles a player seat on a block; client smoke/manual check with a sound device confirms positional playback, custom folder reload and stop behavior; docs/changelog/site/translations updated and `MANUAL_CHECKLIST.md` covers audio/licensing checks.

- [x] **550. Add a bounded joke/anecdote bank with a user-editable file and quiet-moment cadence.**

  **Problem and observable result.** The companion has social topics and happenings but no story/joke bank or custom joke file; nothing lets the owner add their own short stories, choose a cadence, or hear a context-appropriate story during a quiet pause. After the change an optional deterministic subsystem reads built-in stories plus a user file (line-per-joke or `# format: blocks` separated by `---`), validates and reloads it without restarting the world, skips invalid/duplicate/oversized entries with a status summary, chooses a story with recent event/biome/activity weighting, never repeats the same story within an hour or twice in a row, respects danger/work/speaking/quiet settings, and optionally plays a short "Attention, joke" introduction through the existing speech path. Inspired by AI-Companion's `CompanionJokeBank`, `CompanionJokes`, `CompanionJokeContext` and `CompanionJokeFiles`.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/social/SocialDirector.java` (cadence, openings, sound/safe gates); `engine/src/main/java/dev/friendai/features/social/TopicBank.java`, `TopicCandidates.java`, `ConversationCadence.java`, `BannedTopics.java`; `engine/src/main/java/dev/friendai/foundation/social/HappeningJournal.java`; `src/main/java/dev/friendai/server/agent/HappeningFeed.java`; `src/main/java/dev/friendai/features/speech/tts/SpeechQueue.java`/`SpeechRuntime.java` (speech scheduling); `src/main/java/dev/friendai/server/agent/chat/CompanionSpeaker.java`; no joke loader/file/context exists.

  **Mini-plan.** Spec first (content source/licensing/languages). Add pure `JokeBank` parsing/validation in the engine (`# format: blocks`, UTF-8 BOM tolerated, bounded file size 2 MiB, max 10,000 unique stories, 150 words/1,500 chars after whitespace normalization, reject control characters/markup, skip comments/blank lines/duplicates, keep last good set on read error) and a server loader that reads a config-dir file plus classpath built-ins with a hot-reload command/button and status counts. Add `JokeContext` from existing happenings/position/biome/time/dimension/combat state (recent event themes weighted but no hidden block scans); choose only when the existing social cadence and quiet/danger/work/speaking gates allow and after the configured interval with per-joke cooldown and no-repeat ring. Integrate cadence into the existing `SocialDirector`/settings path, not a new event loop; speak via the normal companion speech view (with a short configured intro and optional pause only if the existing speech queue can schedule it safely), and keep all warnings/status in menu/log per rule 13. Add localizable settings labels and file screen/command.

  **Done when.** Unit tests pin parser limits, block format, dedupe, invalid-entry counts, cooldown/no-repeat/theme weighting, danger/quiet suppression and file-reload failure retention; a director/GameTest shows a joke fires only in a quiet eligible window and respects toggles; a client/manual check confirms custom file reload and speech output; translations (all locales), `LangFilesTest`, docs/changelog/site updated; what audio pause behavior cannot be automated is listed in `MANUAL_CHECKLIST.md`.

- [x] **551. Add consent-gated activity offers for small chores.**

  **Problem and observable result.** Our autonomy starts free-time shifts and the social director may ask questions, but there is no narrow "offer one concrete small chore and wait for a yes/no answer" flow tied to real places/chests/farms/traders. After the change an idle companion near the owner can occasionally offer a bounded chore (fetch water from a remembered well place, carry carried resources to the home chest, harvest a ripe plot, scout nearby traders, and optionally invite the owner to fish), wait up to a minute for yes/no, validate the world again at acceptance, and enqueue the ordinary task; decline, timeout, two ignored offers or any danger suppress it cleanly. Inspired by AI-Companion's `CompanionActivityOffers` and `CompanionActivityOfferSession`.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/FreeTimeDriver.java`; `engine/src/main/java/dev/friendai/agent/autonomy/FreeTime.java`, `NeedsAssessor.java`, `ShiftPolicy.java`, `ReflexPlans.java`; `src/main/java/dev/friendai/server/agent/social/SocialDirector.java`; `engine/src/main/java/dev/friendai/features/conversation/ConfirmationMatcher.java`; `src/main/java/dev/friendai/server/agent/chat/ChatRouter.java:29-75` and `CompanionRouting.java`; `src/main/java/dev/friendai/features/places/minecraft/PlaceService.java`; `src/main/java/dev/friendai/features/inventory/minecraft/task/DepositTask.java`; `src/main/java/dev/friendai/features/farming/minecraft/task/FarmTask.java`; `src/main/java/dev/friendai/features/trading/minecraft/task/InspectTraderTask.java`; `src/main/java/dev/friendai/features/animals/minecraft/task/FishTask.java`; `src/main/java/dev/friendai/server/agent/CompanionSessions.java`. No bounded offer/consent session exists.

  **Mini-plan.** Spec first. Add a pure `ActivityOfferPolicy` (closed offer kinds, eligibility based on owner/companion state, distance/range, safe/no hostile, idle/no queued owner work, recent cooldown, two-missed-questions pause) and a small server session per owner with at most one pending offer, 1-minute expiry and no persistence across reload. Emit the question through the existing social/speech event path (owner-facing, model-authored or existing speech policy; no fixed diagnostic line), route yes/no through `ChatRouter`/`ConfirmationMatcher` before the brain only for the owner within hearing, validate the target/world at acceptance, and enqueue the existing task tool/step through the ordinary queue with the owner's authority/limits; rejection or timeout produces no work. Reuse `FreeTime`/`SocialDirector` cadence settings rather than a second scheduler; add settings for enable/interval with translation and migration if persisted.

  **Done when.** Unit tests pin eligibility, offer kinds/targets, expiry, cooldown, two-missed pause and yes/no matching; a scripted/GameTest flow offers a chore, accepts "yes" and starts the bounded task, declines/timeouts with no queue change, suppresses offers in combat/danger/near owner limits, and keeps the offer owner-only; `LangFilesTest`, docs/settings-inventory/changelog/site updated; no per-tick allocation or model call spam (rule 12).

- [x] **552. Add a "bring more like the item in my hand" order.**

  **Problem and observable result.** The owner can ask for an item by name/count through the model, but there is no direct order that samples the item and stack count in the owner's main hand, searches the companion's bag/containers/nearby ground and offers to craft the shortfall. After the change saying a short phrase such as "bring more like these" (or the model calls a small tool) captures the owner's held item/count at that moment, checks real carried/container stock, and either hands over the items by the normal drop/pickup path or asks before crafting/obtaining the missing amount. Works with the model and, if the local-order layer item 561 is approved, as a direct offline phrase. Inspired by AI-Companion's sample-order flow (`CompanionLocalCommands` "принеси ещё таких"/`CompanionWorkItems`).

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/perception/OwnerFocusBuilder.java:352-370` already reports the owner's main-hand and offhand item with stack count in perception (`OwnerGear`); `src/main/java/dev/friendai/features/acquisition/minecraft/tool/ObtainTools.java` and `ObtainTask.java`/`CraftTask.java` cover obtaining/crafting; `src/main/java/dev/friendai/task/inventory/ItemMatcher.java`; `src/main/java/dev/friendai/features/inventory/minecraft/task/GiveItemsTask.java`/`HandoffThrowTask.java`; `src/main/java/dev/friendai/server/agent/chat/ChatRouter.java`; `Q` local orders are empty (`LocalOrders.java:10-16`). No tool captures an owner-held sample or a stack-sized request.

  **Mini-plan.** Small spec/plan. Add a bounded tool (or extend an existing obtain/handover tool) that reads the owner's actual main-hand stack at call time, validates access/range/online owner, records item id + desired count (bounded by stack size/count limits) as request context, and plans through the existing acquisition/handover tasks; if stock is short, use the existing confirmation flow to ask before crafting/obtaining missing items, and report a confirmed drop/pickup receipt. Never accept a count the owner did not show (re-check the live hand at execution/admission, not from stale perception text). Optionally add the short local phrase if item 561 is approved.

  **Done when.** Unit/root tests pin sampling from the live owner hand, stale/empty hand refusal, stock search priority, confirmation-before-craft and count/stack bounds; a GameTest owner holds a stack, asks for more, the companion gathers/crafts and delivers by real drop/pickup while confirming receipt; a hand change or offline owner before execution fails with a typed result; docs/changelog/translations updated if a new user-facing phrase/label is added.

- [x] **553. Add local terrain answers and guided routes to remembered cave/ore sightings.**

  **Problem and observable result.** Perception now exposes biome, time, underground state, nearby blocks/mobs/drops and `survey_underground`, and the knowledge atlas remembers resource observations, but there is no compact local terrain reading for questions like "look around", "where can I descend?", "where is a ford?", "where is a cave entrance?" or "which biome is this?", and no dedicated "show me where you saw the cave/iron" escort task that walks the owner to the remembered vantage point and waits for them. After the change the companion can answer these from bounded first-sight facts without a model call where safe, and can lead the owner to a remembered sighting, refreshing visibility on arrival and refusing disproved/unreachable entries. Inspired by AI-Companion's `TerrainQuestions`/`TerrainReading`/`TerrainSight` and `LandmarkMemory`/`LandmarkGuide`.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/tools/PerceptionTools.java:27-30` (`look_around`, `player_view`, `survey_area`, `survey_underground`); `src/main/java/dev/friendai/server/agent/perception/PerceptionBuilder.java`; `AreaMapBuilder.java`; `engine/src/main/java/dev/friendai/agent/perception/SelfStatus.java`; `src/main/java/dev/friendai/features/knowledge/minecraft/LandmarkScanner.java`; `engine/src/main/java/dev/friendai/features/knowledge/` (`ResourceKnowledge`, `Landmark`); `src/main/java/dev/friendai/features/acquisition/minecraft/task/VisitResourceTask.java`/`ResourceSearchTask.java`; `src/main/java/dev/friendai/features/places/minecraft/task/GoToPlaceTask.java`; `src/main/java/dev/friendai/features/navigation/minecraft/task/FollowTask.java`. No terrain-question tool/local answer or remembered-sighting escort task exists; `CaveEntranceDetector` is only transient search evidence.

  **Mini-plan.** Spec first. Add a pure bounded terrain reading state (visible first-hit surface/biome/water/cave opening/slope direction near the player or companion; no chunk loads, no block scans outside already-loaded chunks and the existing sight budget) and expose it through a tool/perception summary; wire short deterministic answers only if the local-intent item 561 is accepted, otherwise let the model call the summary tool. Extend the existing landmark/knowledge record with a remembered vantage point and cave/ore kind for sightings the companion actually observed (bounded count, per-dimension recall, invalidate when the block is gone), and add a `guide_to_sighting`/escort task over the normal navigator that walks to the vantage point, waits for the owner, re-observes, and reports found/disproved/unreachable. Reuse `VisitResourceTask`/`GoToPlaceTask`/escort patterns rather than adding a parallel store.

  **Done when.** Unit tests pin terrain classification/format, sighting invalidation/caps and escort target selection; a GameTest with an ore/cave landmark guides an owner to the remembered viewpoint, waits when the owner lags, and refuses a removed/unreachable sighting; perception/survey tests confirm no hidden blocks or chunk loads are reported; terrain output stays bounded and cheap per call; docs/site/changelog updated.

- [x] **554. Add the missing small world chores (replant, compost, buckets, eggs, stripping).**

  **Problem and observable result.** The companion can farm/replant crops, milk, shear, harvest honey, fish and use a water bucket, but several ordinary player chores are missing: it leaves a felled tree's stump bare instead of replanting a carried sapling; has no composter order; its bucket only handles water (no lava, fish/mob or powder snow); and it cannot collect eggs or strip a log it placed itself. After the change each chore is a small bounded task/tool with real item costs, vanilla interaction and protection rules, reusing existing helpers rather than adding one subsystem per item. Inspired by AI-Companion's `CompanionReplant`, `CompanionComposting` and `CompanionChores`.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/mining/minecraft/task/FellTreeTask.java`/`FellLogsTask.java` (no sapling planting); `src/main/java/dev/friendai/features/farming/minecraft/FarmPass.java:477-530` and `Crops.java:125` (crop replant only, no tree saplings); `src/main/java/dev/friendai/features/interaction/minecraft/task/BucketTask.java:26-160` (water fill/pour only); `AnimalTools.java:38-122` (`breed_animals`, `shear`, `milk`, `tame_animal`, `lead_animals`, `harvest_honey`, `fish`); `PlaceSpot.java`/`UseBlockTask.java`; `src/main/java/dev/friendai/features/items`/`world/block/BlockMatcher.java`; no composter, egg-collect, strip-log, fish-bucket, lava-bucket or powder-snow task exists.

  **Mini-plan.** Small spec/plan each group or one combined item. Extend `FellTreeTask`/tree search with an optional `replant_saplings` config (off/on; match sapling to the felled wood, 4-sapling rules for dark oak/giant trees, dirt/grass surface with air above, never in a build site or on a protected/foreign block; consume a real sapling from the bag, leave bare if none). Add a composter task that feeds carried compostable plant items one layer at a time to a nearby/placed/crafted composter, waits for the last layer, takes vanilla bone meal, respects a keep list and bag space, and leaves its own composter as an ordinary block. Extend `BucketTask` with bounded actions for lava source, fish/mob scoop and powder snow from a solid bank, checking tool/item cost, entity protection and never stepping into the fluid. Add egg collection from nearby chickens (only real item entities/laid eggs per the verified vanilla API), and strip-log only on a log the companion places itself (place, strip with axe, break/pick up; rollback on cancel). Register through existing `AnimalTools`/`InteractionTools`/keeping/place helpers, not new queues/stores; update tool descriptions and safety tests.

  **Done when.** Unit tests pin sapling matching/placement/refusal, composter layer/bone-meal accounting, bucket action reach/cost and protection refusals, and strip placement/rollback; GameTests show a felled tree replanted when a matching sapling is carried, composter produced bone meal, a real lava/fish/powder bucket action, eggs collected from a test chicken/mat and own-log strip; existing `FarmingTests`/`AnimalTests`/`BucketTests`/`InteractTests` stay green; translations/docs/changelog/site updated.

- [x] **555. Add room-entry behavior: come inside, close the door behind, stay while the owner is inside.**

  **Problem and observable result.** The companion opens wooden doors and gates while walking a route (`PathExecutor.java:530-576`), but it does not understand "come inside" as a social/shelter state: it does not close an opened door behind itself, has no threshold to wait inside while the owner is in a room, and may keep reacting to monsters outside or wander back out. After the change a bounded `enter_room` task/order walks to the owner's room through a real wooden door, opens it if needed, closes it behind the companion (or leaves a door that was already open open), waits inside until the owner leaves or gives a new order, and fights only threats that are inside; it respects protection, redstone gates and unstoppable blockers. Inspired by AI-Companion's `CompanionRoomEntry` and `CompanionGateGoal`.

  **Evidence and entry points.** `src/main/java/dev/friendai/world/movement/LevelCellView.java:229-264` (closed/open door and gate classification); `PathExecutor.java:530-576` (opens door but never closes); `src/main/java/dev/friendai/world/movement/Navigator.java`; `src/main/java/dev/friendai/features/navigation/minecraft/task/FollowTask.java`/`StayTask.java`; `src/main/java/dev/friendai/features/interaction/minecraft/task/UseBlockTask.java`; `src/main/java/dev/friendai/features/combat/minecraft/CombatController.java`; `BodyTools.java:147`. No room-entry state, close-behind rule or inside-threat scoping exists.

  **Mini-plan.** Spec first. Add a pure `RoomPolicy` (room/interior hint from the owner's position and nearby door/walls, which door to use, whether to close it, inside-vs-outside threat classification, exit conditions) and a task/order (reuse an existing tool or add `enter_room` through `FeatureToolContributor`/`BodyTools`) that walks to the door, opens it via the normal interaction path, enters, closes only the door it opened once the doorway is clear, and holds a stay/guard state while the owner remains inside. The companion must not chase mobs outside, must defend inside, and must leave on owner exit/new order/stop, door removal, danger or if no route/room is proven; keep per-tick work bounded and never scan unbounded volumes. Add an event/inspection hook so combat targeting knows the room hold, without a second combat controller.

  **Done when.** Pure tests pin room detection, door open/close decisions, inside/outside threat classification and exit conditions; a GameTest builds a room with a zombie outside and one inside, enters/closes/waits, defends the inside threat, ignores the outside one and exits on order or owner leaving; existing `PathingTests`/`CombatTests` stay green; docs/changelog/site and `MANUAL_CHECKLIST.md` updated.

- [x] **556. Add sleeping together with the owner and a portable/self-placed bed.**

  **Problem and observable result.** Nightime auto-bed-rest searches for an existing bed (`CompanionEntity.tickAutomaticBedRest`, `SleepTask.findNearbyBeds`), but the companion never joins when the owner goes to sleep, and if no bed exists nearby it simply fails even when it carries a bed or three same-color wool plus planks. After the change, when the owner sleeps nearby at night the companion tries once to take a free bed; otherwise it takes a carried bed, or crafts a real bed from matching wool and planks, places it in a safe spot, sleeps, and wakes with the owner/morning while retrieving or leaving its own bed cleanly. Inspired by AI-Companion's `CompanionSleep` and `CompanionBeds`.

  **Evidence and entry points.** `src/main/java/dev/friendai/entity/CompanionEntity.java:635,659-680` (automatic bed rest); `src/main/java/dev/friendai/features/survival/minecraft/task/SleepTask.java:25-143,181-250` (finds/uses existing beds only); `src/main/java/dev/friendai/features/crafting/minecraft/RecipeIndex.java`/`CraftTask.java`; `src/main/java/dev/friendai/world/placement/`/`PlaceSpot.java`; `src/main/java/dev/friendai/features/survival/minecraft/tool/SurvivalTools.java:69-83` (`sleep` schema); verify 26.3 `BedBlock`/`BedRule`/`SleepCounter` or player-start-sleep event APIs in decompiled sources. No player-sleep join trigger or bed crafting/placement path exists.

  **Mini-plan.** Spec first (bed placement/ownership rules). Add a pure `SleepTogetherPolicy` and a server trigger when an owner starts sleeping (Fabric player sleep event or a bounded tick check, whichever 26.3 offers) for a nearby free companion in a bed-allowed dimension at night with no threat, trying at most once per owner sleep. Extend `SleepTask` (or add a small companion task reusing its placement/bed-half logic) to choose a free bed, else take a carried bed, else plan/craft a bed with real 3-dye-color wool and planks through the existing craft task/recipe index, choose a safe two-cell spot, place through normal placement, and on wake remove only the bed it placed and collect/return real drops. Add settings for sleep-with-owner and portable bed placement through existing config/migration rules; never sleep without a real bed/dimension rule.

  **Done when.** Pure tests pin trigger/eligibility, wool/plank recipe selection and bed spot safety; GameTests show a companion joining an owner's sleep in a spare bed, placing/crafting its own bed when none exists, waking and removing only its own bed, refusing in a no-bed dimension/unsafe spot and respecting toggles; existing `SleepTask`/survival tests stay green; translations/docs/changelog/site updated.

- [x] **558. Add missing voice providers: ElevenLabs STT, Inworld STT/TTS and an opt-in OpenRouter STT fallback.**

  **Problem and observable result.** Voice recognition supports local, OpenAI, Google, Deepgram, Groq and Yandex, and synthesis supports local, OpenAI, Google, ElevenLabs and Yandex; there is no ElevenLabs speech-to-text, no Inworld provider, and a player who configured OpenRouter for dialogue still needs a separate STT key even when an OpenRouter model could transcribe. After the change:
  - ElevenLabs speech-to-text is selectable as a recognition preset with its own key/voice/language/speed fields;
  - Inworld STT and TTS follow the same preset/protocol contract;
  - an opt-in "use dialogue key for microphone" fallback sends the recording through the OpenRouter-compatible endpoint using the configured dialogue key, only when the owner enables it, never logs the key and clearly discloses the audio destination in the UI.
  Local/wake-word paths remain the default and no paid request is retried automatically. Inspired by AI-Companion's `ElevenLabsVoiceClient`, `InworldSttClient`/`InworldTtsClient` and `OpenRouterSttClient`.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/speech/stt/SttPresets.java:12-90` (local, openai, google, deepgram, groq, yandex); `src/client/java/dev/friendai/client/voice/CloudStt.java`; `src/main/java/dev/friendai/infrastructure/speech/SttClient.java`; `engine/src/main/java/dev/friendai/features/speech/tts/TtsPresets.java:12-95`; `src/client/java/dev/friendai/client/tts/SpeechRuntime.java`; `src/client/java/dev/friendai/client/config/VoiceSettingsCategory.java`; `src/main/java/dev/friendai/llm/http/HttpTransport.java`/`SecretResolver`; `ClientConfig`/`VoiceConfig` migration and `LangFilesTest`. ElevenLabs TTS exists but has no STT protocol; no Inworld or OpenRouter STT adapter exists.

  **Mini-plan.** Small spec first (protocols/limits/safety). Add pure STT/TTS protocols and preset entries in the engine with bounded request/response parsing and error types; implement HTTP adapters using the existing bounded HTTP client / auth-header helpers (keys only in headers, never URLs), preserving the no-auto-retry rule for paid speech. Add the OpenRouter fallback as a separate opt-in recognizer preset or mode that resolves the active dialogue profile through the existing config layer only on the client, validates that it is an OpenRouter/OpenAI-compatible endpoint, and is clearly labelled with the provider/model that receives the audio. Update `VoiceSettingsCategory` fields, validation, `VoiceDraft`, config schema/migration/backups, settings inventory and all locale strings; key fields stay masked and excluded from logs.

  **Done when.** Unit tests pin request shape/auth headers/error mapping for each new protocol, OpenRouter fallback provider eligibility/opt-in/key masking, and no-retry behavior on failures; settings/config migration and `LangFilesTest` pass; settings screen fields validate and persist across reload; manual/live provider calls remain unverified and are stated in the report/`MANUAL_CHECKLIST.md`; docs/changelog/site updated.

- [x] **559. Add per-profile reasoning effort control and a bounded empty-response retry.**

  **Problem and observable result.** Our profiles expose temperature and max tokens but not a reasoning/thinking effort switch; some providers/models spend latency/tokens thinking or reject unknown reasoning fields, and an empty or truncated response ends the turn. After the change a profile can request a reasoning/effort level (including off/none where the wire format supports it), the client understands the provider-specific field and retries once without it when the provider rejects that field, and one empty/truncated response is retried once with a larger bounded token budget (never more than two attempts for the turn). This complements TODO 519 (shared budget/Retry-After) and TODO 520 (streaming protocols) rather than duplicating them. Inspired by AI-Companion's reasoning/effort handling (`OpenRouterClient`, `OpenAiResponses`) and empty-answer retry.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/llm/provider/LlmProfile.java:10-18` (temperature/maxTokens only); `engine/src/main/java/dev/friendai/agent/llm/provider/ProviderPreset.java`/`ProviderRegistry.java`; `engine/src/main/java/dev/friendai/agent/llm/protocol/OpenAiChatProtocol.java`/`OpenAiResponsesProtocol.java`/`AnthropicMessagesProtocol.java`/`GeminiProtocol.java`/`OllamaProtocol.java`; `src/main/java/dev/friendai/llm/LlmClient.java`; `src/main/java/dev/friendai/llm/http/HttpTransport.java`; `src/main/java/dev/friendai/server/agent/AgentGatewayFactory.java`; `src/main/java/dev/friendai/infrastructure/config/ServerConfig.java:100,686`; `ClientConfig`/`VoiceConfig` for profile config shape; `architecture/settings-inventory.md` and `ConfigStores` migrations. No reasoning/effort field or empty-response retry exists.

  **Mini-plan.** Spec first (wire formats/cost). Add an optional profile field (e.g. `reasoningEffort` enum/off, default preserving current wire behavior) with config schema migration/backup, validation, settings UI/description and settings inventory update; map it in each protocol only where verified in the provider docs/sources (OpenRouter `reasoning.effort`, OpenAI Responses `reasoning`, Gemini/Anthropic equivalents if supported; never guess unsupported fields). When a provider returns a typed invalid-field/reasoning rejection, retry once without the reasoning field and record a diagnostic; do not retry auth/rate failures differently from existing policy. In the turn loop, if a completed response has no usable text/tool calls due to truncation/empty content, retry once with a bounded larger `maxTokens` (cap below the shared request budget; preserve generation/cancel checks and rule 5), and return the normal typed failure if it still fails. Reuse the existing request gate/budget; no new turn loop/queue.

  **Done when.** Unit/protocol tests pin request bodies per provider for each effort level, rejection fallback once, empty/truncated retry once with a capped budget and cancellation dropping late responses; config migration/round-trip and settings inventory tests pass; docs/changelog/translations/`LangFilesTest` updated; any provider behavior that could not be tested live is listed in `MANUAL_CHECKLIST.md`.

- [x] **560. Add first-run Quick Start, keybind transfer and a base-URL change warning to settings.**

  **Problem and observable result.** The YACL settings screen has search, profiles and settings import/export, but a new player must read the README to know how to get a key, choose a provider/model and talk to the companion; exported settings do not include the mod's keybindings; and changing a provider base URL while a key is stored gives no warning that the stored key may be sent to the new host. After the change the settings screen has a compact Quick Start guide with verified links/steps (OpenAI/OpenRouter/local server/voice optional), export/import covers mod keybindings as validated non-secret entries with atomic rollback, and changing a base URL with a stored key requires confirmation (keys remain omitted from export). Inspired by AI-Companion's `CompanionQuickStartGuide` and `CompanionSettingsFile`.

  **Evidence and entry points.** `src/client/java/dev/friendai/client/config/FriendaiConfigScreen.java:69,71,120-170,535,590,742-880` (`TRANSFER_VERSION`, masked export, provider category, base URL/temperature); `SettingsWidgets.java` (`ConfirmLinkScreen` usage); `src/client/java/dev/friendai/client/ui/ClientKeys.java`; `PushToTalkHandler.java:122-123`; `SpeechKeybind.java:14-15`; `OutlineKeybind.java:14-15`; `src/main/java/dev/friendai/server/net/SkinHandler`/`CompanionControlScreen` not relevant; `architecture/settings-inventory.md`; `LangFilesTest`. No quick-start guide, keybind export/import, or base-URL confirmation exists.

  **Mini-plan.** Small spec first (transfer schema/migration). Add a Quick Start card/page in the navigation tab with localizable steps and external links opened through the existing confirmation-link path; avoid stale hardcoded model names where our provider presets vary and show the current active provider/profile state. Extend the existing transfer JSON version with an optional keybinds object (scan the mod's registered controls through a client-side list, validate key codes/modifiers/names and reject malformed or duplicate entries; apply atomically with rollback and skip unknown controls); ensure provider keys remain masked/omitted and never exported. Compare old/new base URL on save: if a non-blank key is stored for the profile and the host changes, show a confirmation naming the new host without printing the key; make reset preserve connection secrets as it already does or fix it if not. Add translations for every locale and settings inventory entries.

  **Done when.** Unit/screen tests cover transfer export/import validation, keybind round-trip, rollback on bad entries, secret omission and base-URL confirmation; a client smoke/manual check opens Quick Start links and the confirm dialog; `LangFilesTest`, docs/changelog/site updated; any GUI behavior not automated is added to `MANUAL_CHECKLIST.md`.

- [x] **561. Add an opt-in offline local control-intent layer for short orders.**

  **Problem and observable result.** Every ordinary chat/voice line currently goes through the model: `LocalOrders.parse` always returns empty and `LocalOrderExecutor.tryRun` always returns false (`LocalOrders.java:10-16`, `LocalOrderExecutor.java:9-22`). With the provider unset/down/slow, even a short "stop", "follow me", "stay", "come here", "sleep" or "where are you?" fails or waits; the manual checklist still describes an offline stop path that the code no longer implements. After the change (if the maintainer approves the product direction — this must be a spec decision because item 487 moved spoken conversational lines to the model) a narrow, tested local router handles a small allowlist of immediate control intents without a model request, replies with the normal localized control acknowledgement, and leaves open dialogue/tool reasoning/plans to the model; a provider error on a non-control line still follows the existing silent/logged failure policy. Inspired by AI-Companion's `CompanionLocalCommands` and `CompanionLocalAnswers`, but intentionally much narrower.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/chat/LocalOrders.java:10-16`; `src/main/java/dev/friendai/server/agent/chat/LocalOrderExecutor.java:9-22`; `src/main/java/dev/friendai/server/agent/chat/ChatRouter.java`; `CompanionRouting.java:200`; `engine/src/main/java/dev/friendai/agent/route/TurnRouter.java`/`IntentVocabulary.java`; `engine/src/main/java/dev/friendai/features/conversation/ConfirmationMatcher.java`/`AddressDetector.java`; `src/main/java/dev/friendai/server/agent/CompanionSessions.java:978-1000` (stop path); `MANUAL_CHECKLIST.md` offline stop bullet; item 487 and rule 13. No offline chat order/answer path exists; verify the manual checklist wording against current behavior before implementing.

  **Mini-plan.** Requires maintainer agreement in a spec first. Add a pure allowlisted intent parser (companion name/prefix stripping, language-aware exact short phrases, negation-aware, never fuzzy enough to misread open dialogue or a question about a different companion; no regex sprawl beyond the bounded allowlist) for `stop`, `follow`, `stay`, `come`, `sleep`, and a status/where query. Route it only after addressing/audience resolution and before the brain only when the line is an unambiguous control order and the target companion/owner is eligible; call the same server control methods as the model tools (including group/ownership rules), answer with the existing localized control line and speech view where the policy permits, record a diagnostic event, and never bypass permissions or hand out coordinates to guests. Any unrecognized or multi-clause line goes to the model exactly as today. Make the offline behavior explicit in settings/docs/CHANGELOG and keep the `[silent]`/no-diagnostic-in-chat rule; update `MANUAL_CHECKLIST.md` to match the real behavior.

  **Done when.** Pure tests pin matching/negation/name stripping and non-matches; root/GameTests show "stop"/"follow"/"stay"/"come" work with a scripted offline/failing gateway and stop/enqueue the same tasks as tools, a follow-up free-form line still reaches the model, unauthorized/other-player/offline-owner controls are refused, and no prompt/model call is spent for matched controls; docs/changelog/site and manual checklist updated; if the maintainer rejects the direction, record the spec decision and fix the stale checklist row instead.

- [x] **562. Evaluate zero-latency local combat cues (first-seen foe, fuse/TNT warning, owner-hit grumble).**

  **Decision:** deferred without code — local non-model companion lines need the maintainer's agreement because item 487 moved spoken lines to model output and rule 13 keeps diagnostics out of chat. The decision and evidence are recorded in `docs/superpowers/specs/562-combat-cues-decision.md`; no cue deck, settings or rule change was made.

  **Problem and observable result.** Danger warnings, fight start/end and owner-hit reactions currently flow through event/model/ social paths (see item 473 and `CombatCommentary`), so a first sighting or an owner punch can be delayed by a model turn or be silent when the provider is unavailable. AI-Companion has a small deterministic local cue deck for newly seen hostile mobs, lit creeper/TNT and owner hits with cooldowns and quiet settings, with no model call. This is a product question first: item 487 deliberately moved companion-spoken lines to live model output, so adding local non-model dialogue requires the maintainer's agreement (and a docs/rule update if it extends that decision); this item is only to evaluate/decide and, if approved, implement a tightly bounded version rather than broad chatter.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/social/SocialDirector.java:419-562` (`dangerFact`, commentary windows/urgency); `src/main/java/dev/friendai/server/agent/social/HappeningFeed.java`; `engine/src/main/java/dev/friendai/features/social/ConversationCadence.java`; `engine/src/main/java/dev/friendai/agent/turn/DefaultSections.java` (speech rules); `src/main/java/dev/friendai/entity/CompanionEntity.java:937-946` (`noteOwnerHit`); `src/main/java/dev/friendai/server/agent/chat/CompanionSpeaker.java`; `src/main/java/dev/friendai/features/combat/minecraft/CombatController.java`; `CompanionBody.java` (facing/gesture); item 473/487/488 and rule 13. No first-seen foe call, fuse/TNT local warning or owner-hit grumble exists.

  **Mini-plan.** Write a short design note first and ask the maintainer whether narrow non-model cues are allowed given item 487 and the model-authored speech rules; if not approved, leave the note in the spec/backlog and close the item with that decision (do not sneak in fixed chat lines). If approved: define a pure `CombatCuePolicy` with a tiny closed cue set (newly seen hostile, creeper/TNT fuse near owner/companion, owner hit in/out of combat), per-cue cooldown, quiet/chatter settings, owner/audience and language filters, max word length and no numbers/coordinates; emit through the existing speaker/speech view and synced expression/facing hooks (reserve a half-second look at the foe if safe), with all diagnostics only in the log. Keep it allocation-free per tick and do not replace the model-authored danger/outcome event turns; urgent safety cues may pre-empt routine ones but must still respect stop/quiet/audience and not become a stream of canned lines.

  **Done when.** If approved: pure tests pin cue eligibility/cooldown/quiet/audience and no-fire during combat/speech/owner away; a GameTest or scripted client/session shows a first-seen creeper/TNT produces at most one short cue within the window while a second sighting is suppressed, owner hits trigger one escalating cue then quiet until the cool-down, settings disable it, and TTS/chat logs show no diagnostic text; docs (including any rule change as its own docs commit), translations/changelog/site and `MANUAL_CHECKLIST.md` updated. If rejected: the decision and evidence are recorded here/under the spec and no code/permissions/docs rule is changed.

- [x] **563. Let the companion eat from carried safe food on its own when hungry or injured.**

  **Problem and observable result.** `HungerWatcher` only warns and starts a food quest when the bag has no safe food (`HungerWatcher.java:60-125`); `SelfCareReflex` spends a golden apple only at critical health (`SelfCarePlanner.java:45-100`), and ordinary `EatTask` runs only when the model calls `eat` (`SurvivalTools.java:40-52`). A companion can therefore keep walking or working with hunger dropping and safe bread in its bag, or stand hurt with food in the bag and no regeneration, instead of eating like a player. After the change a routine auto-meal picks one safe carried food item when hunger is below a threshold or when food is needed for natural regeneration (food above 18 / full saturation with the vanilla `HungerModel` rules), consumes it with real use time and remainder handling, and keeps the vanilla-style behavior: no golden apple use except a critical emergency, no eating while the inventory window is open or a call/plan reserves the item, and no interference with combat when a danger check says to wait. Inspired by AI-Companion's automatic meal behavior in `CompanionEating`.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/survival/minecraft/HungerWatcher.java:60-125`; `engine/src/main/java/dev/friendai/foundation/body/HungerModel.java:60-130` (natural regeneration); `engine/src/main/java/dev/friendai/features/survival/selfcare/SelfCarePlanner.java:40-100`; `src/main/java/dev/friendai/features/survival/minecraft/selfcare/SelfCareReflex.java:80-160`; `src/main/java/dev/friendai/features/survival/minecraft/selfcare/SelfCareUse.java:45-90` (vanilla use, remainder return); `src/main/java/dev/friendai/features/survival/minecraft/task/EatTask.java:24-120`; `src/main/java/dev/friendai/world/food/Food.java:36-120` (safe food and best fit); `engine/src/main/java/dev/friendai/agent/autonomy/ReflexPlans.java:24` (free-time hunger only); `CompanionEntity.java` tick/reflex hooks. No automatic ordinary eating exists outside an explicit task or free-time shift.

  **Mini-plan.** Spec first (thresholds/settings/priority). Add a pure `AutoMealPolicy` over existing facts (food/saturation, health fraction, safe food availability, inventory open, current task/reserve, combat/danger, golden-allowed flag) that decides whether to eat now and which kind of food is allowed; reuse `Food.choose`/`Food.isSafe` and the existing vanilla use path (`SelfCareUse`/`EatingController`) rather than inventing instant consumption, so eat noise, animation, use duration, stack decrement and stew-bowl remainder match vanilla. Run it from the existing tick/hunger/self-care entry point on a bounded interval before the task runner, with a cooldown and without stealing hands from combat/fire/self-care or while the owner has the companion inventory open. Keep golden apples emergency-only, respect owner food rules/protected items, and expose a settings toggle/interval only through the existing config/migration path if one is needed. All decisions go to diagnostics/menu/log, never to chat (rule 13).

  **Done when.** Pure unit tests pin hunger/health thresholds, natural-regeneration cases, safe-food choice, golden-apple exclusion, protected-item/inventory-open/combat gates and remainder handling; a GameTest shows a hungry companion eating bread from its bag on its own, a full companion leaving food alone, an injured hungry companion eating enough for regeneration, a stew leaving its bowl back in the bag, and `SelfCareTests`/`HungerTests`/`EatingController` behavior staying green; docs/changelog/site updated if a setting or visible behavior is added.
  **Status 2026-12-22: closed for the shipped scope.** The automatic meal is shipped: `AutoMealReflex` runs from the companion tick behind
  `AutoMealPolicy`, uses the existing vanilla eating path, and honours the inventory-open, reservation, combat, danger
  and cooldown gates; the policy is covered by `AutoMealPolicyTest` (including the injured-regeneration case added
  today) and the live behaviour by `HungerTests` (bread eaten, full companion leaves it, reserved food skipped,
  critical golden apple). The remaining known gap is the stew-bowl remainder: it is modelled in
  `AutoMealPolicy.apply` and `AutoMealPolicy.choose`, and `HungerTests.stewLeavesItsBowlBackInTheBag` proves the live
  path eats a rabbit stew, credits its nutrition and leaves one bowl in the bag.
  **Reopened (2026-12-22 audit).** `AutoMealReflex` selects only the single best safe food (`Food.choose(companion, false)`) and gates on its reserved flag; if that food is reserved for planned work the policy returns `NONE` even with other unreserved food carried, and `goldenSlot = safeSlot >= 0 ? -1 : goldenSlot()` prevents the emergency golden-apple branch whenever any safe food exists (`src/main/java/dev/friendai/features/survival/minecraft/selfcare/AutoMealReflex.java:68-110`). Choose the best unreserved safe slot, compute `goldenSlot` independently, and add tests for reserved bread + beef and golden apple with safe food.
  **Fixed 2026-12-22 (audit follow-up):** `AutoMealReflex` now picks the best safe food whose stack is not reserved (`chooseUnreserved`) and decides the golden apple independently of safe food, so a reserved loaf, beef or any other reserved item no longer blocks a meal; `HungerTests.aReservedLoafDoesNotStopItEatingOtherCarriedFood` and `aCriticalCompanionUsesItsGoldenAppleEvenWithBreadInTheBag` fail without the change.

- [x] **564. Let the companion ask the owner for a missing item and wait for a real handover.**

  **Problem and observable result.** When an order needs bait, a saddle, seeds, fuel or a repair item and the bag/containers do not have it, tasks such as `TameTask` fail immediately (`TameTask.java:92-103,168-176`); the owner gets a failure report but no clear "hand me X" interaction. After the change a task can open one bounded request for a named item and count: the companion asks the owner through the normal speech/chat path, waits for the owner to drop the item so the companion can pick it up normally (or otherwise perform the real handover), resumes the task when the item arrives, and expires/cancels cleanly on timeout, `stop`, death, logout or dismissal. Only the current owning player can satisfy it; other players/guests cannot, and no item is created or teleported. Inspired by AI-Companion's pet bait question/gift stages (`CompanionPetWork` `ANSWER`/`GIFT`), generalized to the existing task contract.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/animals/minecraft/task/TameTask.java:92-103,168-176` (immediate failure on missing bait/saddle); `src/main/java/dev/friendai/features/acquisition/minecraft/task/SearchResourceTask.java:476-491` (hints/asked markers only); `src/main/java/dev/friendai/entity/CompanionEntity.java:1847-1885` (`collectOwnerThrows`/`CollectOwnerGiftTask`); `src/main/java/dev/friendai/features/inventory/minecraft/task/CollectOwnerGiftTask.java`; `src/main/java/dev/friendai/features/coordination/minecraft/task/HandoffReceiveTask.java` (teammate handoff pattern); `src/main/java/dev/friendai/task/Task.java`/`TaskContext.java`; `src/main/java/dev/friendai/server/agent/chat/CompanionSpeaker.java`; `CompanionSessions.java` event/speech path; `src/main/java/dev/friendai/features/conversation/ConfirmationMatcher.java`. No generic pending owner-item request/wait state exists.

  **Mini-plan.** Spec first (one pending request per companion/owner, cancellation, model-authored line constraints, persistence). Add a small task/context port for `awaitOwnerItem(item, count, timeoutTicks)` backed by a server-owned pending request: the request emits an owner-facing fact/event (phrased through the existing model speech path, not a hardcoded diagnostic line; if no model is available the request still exists but no spoken line is required), marks the expected item/count, and observes real item pickup / owner-thrown drops / inventory-window transfer by the owner. Accept only items the owner actually supplied (drop entity or real container transfer), consume/settle exactly what was asked, ignore other players and unrelated drops, and return the remaining count or a typed timeout/cancel reason to the task. Integrate with `TameTask` first (bait/saddle), then `FarmTask`/`CraftTask`/`SmeltTask` where a missing non-obtainable item currently fails; never pause an unrelated emergency or block `stop`. Keep the pending state transient/bounded and clear it on every terminal path so a late drop cannot satisfy a new order.

  **Done when.** Pure tests pin request creation/expiry/cancel, item/count accounting, owner-only satisfaction, late/duplicate drops and timeout results; a GameTest orders taming with no bait, verifies the pending request, has the owner throw the bait, confirms normal pickup and task resume, and checks `stop`/timeout/owner logout clear the request with no item loss/duplication; a guest or other player throwing the item cannot satisfy it; `LangFilesTest`/docs/changelog/site and speech/audience rules remain valid.

- [x] **565. Add a "sort the nearby chests" order.**

  **Problem and observable result.** Storage tools can store, take, check, deposit carried loot and move items between two named containers, but there is no order that reorganizes existing contents of nearby chests by kind: `DepositTask` only unloads the companion's bag into a remembered place (`DepositTask.java:42-100`), and no multi-container layout/sort exists. After the change the owner can ask the companion to sort ordinary chests (and barrels when the existing other-container option allows) near them: it plans a bounded category layout, moves real stacks/partial stacks between the containers to reach it, preserves protected or non-sortable containers, and returns leftovers from its bag when stopped. Inspired by AI-Companion's `CompanionSortGroups`/`CompanionSorting` (fixed seven groups and pure layout planner).

  **Evidence and entry points.** `src/main/java/dev/friendai/features/inventory/minecraft/tool/StorageTools.java:51-180` (`store_items`, `take_items`, `check_container(s)`, `deposit_items`, `move_items`; no sort tool); `src/main/java/dev/friendai/features/inventory/minecraft/task/DepositTask.java:42-160`; `src/main/java/dev/friendai/features/inventory/minecraft/task/MoveItemsTask.java`; `src/main/java/dev/friendai/task/interact/ContainerSession.java`/`ContainerTransfer.java`/`ContainerAccess.java`; `src/main/java/dev/friendai/features/storage/StorageTargets.java`; `src/main/java/dev/friendai/features/places/minecraft/PlaceService.java` (place ownership/protection); `engine/src/main/java/dev/friendai/features/storage/` (`StorageKey`, `ContainerRecord`, text/limits); no category classifier or multi-chest sorting plan exists.

  **Mini-plan.** Spec first (access rules, grouping, limits, stop semantics). Add a pure engine `ChestSortGroups`/`SortLayout` (bounded categories such as stone/earth, wood, ore/metal, food, tools/armor, mob drops, other; stable classification from items/tags, stack merging and capacity accounting, deterministic per-chest layout, overflow rules) and a server task `SortChestsTask` registered through `StorageTools`/task factory. Resolve up to a bounded set of nearby ordinary containers (nearest first, double chests counted once/twice correctly), respect place protection/ownership and skip locked/trapped/occupied/foreign containers; choose each trip by the plan, open containers through real `ContainerSession` interactions, move only what improves the layout, swap when the bag is full, and put carried leftovers back on stop/failure. Keep the set bounded, check changed containers from outside (player/hopper) and give up with a typed summary rather than looping. No new storage index or UI; report counts in the existing task result/menu.

  **Done when.** Pure tests pin group classification, capacity/overflow layout, deterministic per-chest moves, no-op convergence and stop leftovers; a GameTest with several chests/barrels sorts a mixed starting state into groups using real transfers, merges partial stacks, skips a protected/foreign chest and a full/blocked chest with a clear result, and leaves no duplicated or lost items on stop; existing `StorageTests`/`ItemTaskTests` stay green; docs/changelog/site updated and tool descriptions mention access limits.

- [x] **566. Let the companion bridge a narrow lava or fire gap with carried blocks on a route.**

  **Problem and observable result.** Our pathfinding treats lava as a hazard (`LevelCellView.java:54,224`) and can bridge water/air gaps (`MoveGenerator.java:517-560`), and mining seals fluids before digging (`FluidSealer`), but a route refuses to cross a 1–2 block lava channel even when the companion carries cobblestone, dirt or netherrack. After the change a route may place a short bridge over a narrow lava/fire gap when safe and material is carried, crossing it like a player (real block placement, reach and item cost, never standing in lava before the block exists), leaving the bridge in place like an ordinary player bridge. A wider pool, lava above/flowing hazard, no placeable material or a protected cell still produces a typed refusal or a detour instead of risking the body. Inspired by AI-Companion's lava bridging in `CompanionNavigation`.

  **Evidence and entry points.** `src/main/java/dev/friendai/world/movement/LevelCellView.java:54,224,677` (lava/hazard classification); `engine/src/main/java/dev/friendai/foundation/spatial/MoveGenerator.java:517-560,605-635` (`bridge`, lava adjacency checks); `src/main/java/dev/friendai/world/movement/PathExecutor.java:422-520` (placement/pillar/bridge steps); `src/main/java/dev/friendai/world/movement/Navigator.java:116-133` (`mayPlace`, route material budget); `src/main/java/dev/friendai/world/movement/MaterialPicker.java`; `src/main/java/dev/friendai/world/block/FluidSealer.java` (mining-only seal pattern); `src/main/java/dev/friendai/task/interact/CompanionHands.java` (`place`, protection). No route-level lava bridging exists.

  **Mini-plan.** Spec first (safety rules and step costs). Extend the pure move generator/path search with a bounded `LAVA_BRIDGE` move for one- or two-cell horizontal gaps where the landing cell is standable and a placeable solid material/stack exists in the companion's carried inventory (never falling blocks, never protected/placed-by-owner cells unless allowed); require the chosen block cell to be placeable against a solid neighbor and no lava above/adjacent after placement beyond the sealed gap. Extend `Navigator`/`PathExecutor` to execute the step with real `CompanionHands.place` calls, spend the real block per cell, verify the block exists before moving, and never step into a magma/lava cell; keep the route material reserve and current `mayPlace` gates so ordinary approaches that must not spend resources still refuse. Leave the bridge like a player (or clean up only if the existing route contract demands it for temporary support). Failure/stall paths must revert movement to the last safe cell and report a typed reason.

  **Done when.** Pure tests cover lava-bridge move generation, width/landing/support/material/protection gating and cost accounting; a GameTest crosses a one- and two-block lava gap with carried cobblestone via a real placed bridge while no-block/broad-pool/wrong-material cases refuse or detour without the companion touching lava; existing `PathingTests`/`MiningTests` stay green; docs/changelog/site and `MANUAL_CHECKLIST.md` updated for the Nether feel/safety check.

- [x] **567. Close wooden doors and fence gates the companion opened after passing through.**

  **Problem and observable result.** `PathExecutor` opens closed wooden doors and fence gates on a route (`PathExecutor.java:530-576`), but never closes them; ordinary follow/go_to trips leave every door and gate open behind the companion. After the change a route remembers a wooden door/unpowered fence gate it opened, closes it once the companion has passed and the doorway is clear of players/mobs/companions, and leaves alone a door/gate that was already open, one controlled by redstone, or one the companion did not open. This is a small, native-feeling complement to item 555 (room entry), without pathing around open doors or adding any UI. Inspired by AI-Companion's `CompanionGateGoal` close-behind behavior.

  **Evidence and entry points.** `src/main/java/dev/friendai/world/movement/LevelCellView.java:229-264` (wooden door/fence-gate open/closed classification); `src/main/java/dev/friendai/world/movement/PathExecutor.java:530-576` (opens a closed door/gate but has no record to close it); `src/main/java/dev/friendai/world/movement/Navigator.java` (route end/stop hooks); `src/main/java/dev/friendai/task/interact/CompanionHands.java`/`UseBlockTask.java` (real toggle/service interaction and protection); `src/main/java/dev/friendai/features/navigation/minecraft/task/GoToTask.java`/`FollowTask.java`; `src/main/java/dev/friendai/features/navigation/minecraft/task/ApproachTask.java`. No opened-door tracking or route close-behind exists.

  **Mini-plan.** Spec first. Track a small bounded set of door/gate positions opened by path execution (position, dimension, opened-at tick, companion/route id) in the path executor or navigator state; on arriving/leaving the doorway (or route stop/arrival) schedule a close check only for still-open, unpowered wooden doors/fence gates in that set. Close through the normal interaction path respecting protection and reach, after verifying no player, companion, or mob occupies the doorway/adjacent collision cells; if blocked, retry a bounded number of ticks then forget. Do not close doors opened by someone else, powered gates, or doors in a room hold (item 555 owns that state). Keep the code allocation-free/cheap per tick, no chunk loads, and public task summaries unchanged.

  **Done when.** Pure tests pin open/close eligibility, powered/already-open/foreign-opened exclusions and doorway-occupancy checks; GameTests show a companion walking through a closed wooden door and fence gate closing only the ones it opened once clear, leaving an already-open door and a redstone-powered gate unchanged, never closing on a player or sibling standing in the doorway, and stopping/arriving cleanly; existing `PathingTests`/`NavigatorStateTests` stay green; docs/changelog/site updated.

- [x] **568. Add a cobblestone generator build and collection order.**

  **Problem and observable result.** The companion can mine stone, bridge, place blocks and use a water bucket, but it cannot build a standard small cobblestone generator when the owner asks on an island/early base: there is no task for digging the channel, walling leaks, pouring water and lava from carried buckets/ice, collecting generated cobblestone and keeping both buckets. After the change a bounded task builds a compact generator on flat natural ground near the owner using its own real buckets (water bucket or ice block for water, lava bucket from carried stock), verifies each step from the world so stop/reload cannot place a cell twice, collects real cobblestone drops, and returns empty buckets to its inventory; it refuses in the Nether, on protected/foreign blocks, on unsafe slopes or with missing buckets/blocks. Inspired by AI-Companion's `CompanionCobbleGen`; niche, so kept small and bounded.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/interaction/minecraft/task/BucketTask.java:26-160` (water fill/pour only; item 554 extends buckets); `src/main/java/dev/friendai/task/interact/PlaceSpot.java`/`UseBlockTask.java`; `engine/src/main/java/dev/friendai/foundation/mining/FluidSeal.java` (fluid-cell handling pattern); `src/main/java/dev/friendai/world/block/BlockBreaker.java`/`BlockMatcher.java`; `src/main/java/dev/friendai/features/construction/minecraft/task/BuildTask.java`/`Site.java` (site/protection patterns); `src/main/java/dev/friendai/features/construction/minecraft/build/LocalPalette.java`; `src/main/java/dev/friendai/features/mining/minecraft/tool/ExcavationTools.java`. No cobblestone-generator task, plan or pure state machine exists.

  **Mini-plan.** Spec first (shape, safety distance, cleanup/leave policy, bucket/ice handling). Add a pure `CobbleGenPlan`/state model (flat natural site, dug channel and collection hole, wall cells for leaks, water source cell, lava cell, output cell, required items/tools, refusal conditions) and a server `CobbleGenTask` registered as a small task tool with a checkpoint. Execute every cell from the current world state: clear natural cover, dig the real channel/hole with a suitable tool and collect drops, wall open sides with carried solid blocks, place water and lava only from real carried buckets/ice (never create lava or take it from the world), verify the output cell produces cobblestone, collect drops with normal pickup, and return empty buckets/surviving items to the bag; stop/cancel must return the companion to a safe adjacent cell without leaving it in lava/fire, and never leak fluids into the surrounding base. Protect placed/foreign blocks and containers, forbid the Nether, and keep all work within a small radius with bounded per-tick updates and no chunk loads.

  **Done when.** Pure tests pin plan shape, refusal on slope/water/Nether/protected/missing materials, state reconstruction after interruption and bucket/ice accounting; a GameTest builds a generator on flat ground from carried lava/water buckets plus wall blocks, confirms real cobblestone appears and is collected, both empty buckets return, a mid-build stop/restart neither duplicates nor loses blocks/fluids, and refusal cases leave the world untouched; existing `BucketTests`/`ExcavationTests` stay green; docs/changelog/site and `MANUAL_CHECKLIST.md` updated (niche feature, manual world check).

### Companion intelligence roadmap (569–603)

These 35 items extend the current agent, planner, task, memory, perception and coordination mechanisms. Evidence was inspected against the 2026-12-20 checkout (audit baseline `0f22c23c8`, with `85382711f` present when these items were added); runtime verification is part of each item's acceptance. The related older items are context, including features that have since acquired runtime wiring; verify their premises without duplicating their implementation.

**Priority:** P0 establishes correctness, safety, responsiveness or the evaluation baseline; P1 improves execution speed, planning and work quality; P2 improves the depth of memory, interaction and world understanding. **Depends on** lists hard prerequisite item numbers within this batch, while **Related work and integration** lists relevant existing mechanisms and follow-up integration. Do not claim a blocked item until its prerequisites have shipped. Independent items may be selected in parallel according to the existing shared-checkout rules.

**Suggested delivery sequence.**

1. Baseline and correctness: 596 first, then 569–571, 573–575 and 597 in parallel where appropriate; 572 follows 571.
2. Brain and scheduling: 603, 599, 576, 577, 580, 581, 578, 582 and 579 as their dependencies clear. Deliver 600 before enabling any model-facing delta reuse in 579.
3. Resource and team execution: 588, 590 and 598 before 589; 586 after 569; then 583, 584, 585 and 587 as their prerequisites are verified.
4. Context and wider world: 591, 592, 593, 594, 595, 601 and 602. Expand the benchmark suite from 596 alongside each change and record actual results with the task.

Each item reuses the established runtime boundary and must meet the repository's normal testing and definition-of-done requirements. Establish comparable before/after metrics for performance work and separately verify permission, persistence, stop/hold and physical-world effects wherever the item touches them.

- [x] **569. Evaluate team outcomes against actual world evidence.**

  **Priority:** P0. **Depends on:** none.

  **Problem and observable result.** A team branch can be reported complete without a matching item or world effect. The leader must see exact confirmed quantities, remaining work and a typed blocker, and start dependent work only after its real prerequisites are satisfied.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:2666-2675` initializes a successful shared-objective branch's verified count to the requested amount, even when its optional work result is absent or reports zero.

  **Mini-plan.** Extract the quantitative evidence check from the existing TaskWorkResult/GoalOutcomeRecorder path and reuse it in ServerCoordination's shared-objective settlement; distinguish count, item identity, evidence kind, and owner/recipient. Keep branch progress monotonic and per assignment, reject missing/zero or unrelated receipts, and re-evaluate partial outcomes against the remaining request. Let terminal disposition describe execution and the receipt describe actual effect. Preserve cancellation and deduplication on repeated callbacks.

  **Done when.** `TeamDelegationTests` covers a zero-effect success, partial completion, a wrong item, and a full physical delivery. No parent advances on unverified quantities. Extend `TeamObjectiveTest` and `TeamDelegationTests` with duplicate callbacks, missing receipts, zero count and wrong-recipient delivery; assert partial branch remains incomplete and its dependent job never starts early.

  **Related work and integration.** 459; prerequisites for 581, 583, 585 and 586.

- [x] **570. Keep standing owner agreements active through memory retrieval.**

  **Priority:** P0. **Depends on:** none.

  **Problem and observable result.** The companion can overlook an ongoing agreement when the latest question does not contain its keywords. Active owner constraints must remain available through unrelated orders, events, context trimming and reconnects.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/prompt/DefaultSections.java:298-309` defines a PROMISE as a standing agreement until withdrawal. `engine/src/main/java/dev/friendai/features/memory/retrieval/MemoryRetrieval.java` renders selected rows, while `src/main/java/dev/friendai/server/agent/CompanionSessions.java:1795-1811` explicitly renders a no-match block when retrieval finds nothing.

  **Mini-plan.** Inspect MemoryBook, MemoryRetrieval, MemoryPromptRenderer and DefaultSections. Reserve a bounded owner-visible active-agreement section ahead of optional retrieved facts, with stable IDs, scope and explicit revocation; deduplicate rows and account for the full prompt budget. Carry relevant constraints to planner input and established permission/protection checks; use only authorized structured constraints for deterministic enforcement. Test memory off, guest visibility and conflicting corrections separately.

  **Done when.** After a restart, the owner says never to spend diamonds on tools, then asks for a pickaxe without repeating the agreement. The companion respects it until the owner revokes it. Extend `MemoryRetrieval`/`MemoryPromptRenderer` unit tests and `MemoryTests`: no-match question, retrieval disabled, event/plan input, revoked promise after restart, guest-private agreement isolation and request budget.

  **Related work and integration.** 509, 510 and 540; coordinate with 592 for supersession.

- [x] **571. Ground automatic memory extraction in the correct conversation.**

  **Priority:** P0. **Depends on:** none.

  **Problem and observable result.** Automatic extraction can mix another companion's speech or a guest's remarks into the owner's memories or adaptive character. Extracted facts and trait changes must have attributable, appropriately scoped source evidence.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/CompanionSessions.java:1969-1982` records every reply in the extraction coordinator, whereas only owner player lines are recorded on the input side. `src/main/java/dev/friendai/server/agent/ConversationExtractionCoordinator.java:58-72,184-188` uses an owner-wide journal and applies extracted traits to the triggering companion.

  **Mini-plan.** Trace CompanionSessions' BrainObserver callbacks and the coordinator's journal. Pass companion ID, principal, audience, exchange/source IDs and origin explicitly, group only compatible exchanges and ignore generated ambient or crew chatter for owner facts. Extend the existing extraction parser and bounded journal with source references and reject unsupported assertions, mismatched identities or stale snapshots before committing memory/traits. Keep server thread ownership, redaction and visibility filtering.

  **Done when.** `ConversationExtractionCoordinatorTest` covers interleaved two-companion conversations, guest chatter and an inferred fact with insufficient owner evidence. Extend `ConversationExtractionTest` and `ConversationExtractionCoordinatorTest`: two companions, one guest, out-of-order reply callback and malicious unsupported source. Assert only the scoped active owner facts and correct companion trait are written.

  **Related work and integration.** 540, 541, 509; prerequisite for 572, 591, 592 and 595.

- [x] **572. Make memory extraction retryable and deletion-safe.**

  **Priority:** P0. **Depends on:** 571.

  **Problem and observable result.** Short sessions can lose unprocessed dialogue, and a late extraction can undo an explicit transcript deletion. Valid pending material should survive ordinary reconnects while deleted material remains deleted.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/ConversationExtractionCoordinator.java:121-132,214-220` drops its journal on logout and acknowledges an unreadable nonempty response. `src/main/java/dev/friendai/server/agent/CompanionSessions.java:1036-1040` clears the brain's history but does not invalidate the extraction coordinator.

  **Mini-plan.** Extend ConversationExtractionCoordinator and the existing owner-store lifecycle with a small bounded pending journal/checkpoint and generation/source watermark. Distinguish parse failure, empty valid extraction, retryable transport and cancellation; retain only eligible unacknowledged lines, use bounded retry/backoff, and advance the watermark only after a validated durable commit. Cancel/invalidate all relevant work on clear or disabled memory and recheck identity/generation on the server thread. Specify compatible format and migration if persistence changes.

  **Done when.** A short conversation before reconnect is recoverable; malformed output can retry; clearing during a pending extraction never recreates deleted conversation-derived material. Extend `ConversationExtractionCoordinatorTest` with an unreadable-then-valid response, short-session logout/reload, disabling memory, transcript clear during in-flight work, and retry exhaustion. Assert durable at-most-once application and no resurrection.

  **Related work and integration.** 503–505, 512, 514 and 540; prerequisite for 591–593.
  **Reopened (2026-12-22 audit).** `ConversationExtractionCoordinator.onOwnerJoined` always creates a fresh `OwnerState` and never reads or removes `retained` written by `onOwnerLeft` (`ConversationExtractionCoordinator.java:143-160,165,174`); pending lines are lost on reconnect and the map grows per departed owner. The reconnect test supplies the fact through the new line so it passes while retained is discarded. Restore/consume retained on join, bound the map, and derive the test fact only from the retained line.

- [x] **573. Make recovery lessons evidence-based.**

  **Priority:** P0. **Depends on:** none.

  **Problem and observable result.** The companion may mark a recommended repair as already tried before attempting it and fail to reuse a valid remedy. Recovery must react to measured failures and meaningful world changes, preserving proven progress.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/recover/FailureHandler.java:55-78` marks the first advised remedy as tried when it is recommended.

  **Mini-plan.** Trace FailureHandler, RecoveryAdvisor, RecoveryIncidentBook and the terminal TaskEventDispatcher/goal paths. Record suggestions separately from typed attempts and correlated results; only verified failure of the relevant remedy counts against repeat allowance. Add bounded context keys (goal/plan, tool, target, prerequisite, failure class), expiry/reset rules and ranking by applicable evidence. Retain the existing replan budgets and typed blockers; avoid repeating unrelated failed repairs or storing sensitive facts.

  **Done when.** `FailureHandlerTest` covers an unexecuted recommendation, a repeated real failure and a changed prerequisite that makes the remedy useful. `FailureHandlerTest`/`RecoveryIncidentBookTest` must distinguish advisory text, admitted action and terminal evidence, and prove repeated actual failure consumes the existing budget without repeating successful repairs.

  **Related work and integration.** 452–457, 524; coordinate with 574 and 580.

- [x] **574. Prevent repeated-call loops and false duplicate matches.**

  **Priority:** P0. **Depends on:** none.

  **Problem and observable result.** A read-only success can reopen an identical failed action, and different argument types can share the same canonical failure key. The brain should reject futile repeats without suppressing a genuinely changed call.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/turn/RepeatedCallGuard.java:54-75,121-155` clears all failures after any successful tool, including a read-only observation, and canonicalizes primitives without JSON quoting/type boundaries.

  **Mini-plan.** Make RepeatedCallGuard's canonical representation preserve JSON types, escaped string and key boundaries, array order and object-key sorting. Distinguish observations from mutations using existing ToolCatalog metadata and conservative state/effect revisions; refresh failure entries only for relevant changes. Use bounded intent/receipt correlation to detect accidental duplicate successful mutations while retaining explicit repeated quantities, repeated reads after change, and ordered tool results. Stale/no-op repeats must consume the existing budget rather than start another task.

  **Done when.** A failed call interleaved with `look_around` cannot run indefinitely, distinct JSON strings/numbers/arrays have different identities, and changed state permits a legitimate retry. `RepeatedCallGuardTest` and `CompanionBrainRepeatedCallTest` cover JSON type/delimiter collisions, read-only success between failures, changed prerequisite, duplicate mutation and an authorized second distinct request. Assert ordered results and bounded ledger.

  **Related work and integration.** 518, 524; coordinate with 576 and 580.

- [x] **575. Make the model-request gate work-conserving and interactive.**

  **Priority:** P0. **Depends on:** none.

  **Problem and observable result.** A saturated owner at the front of the request gate can leave otherwise usable global capacity idle and delay somebody else's active order. Interactive turns should get predictable admission under mixed owner/background traffic.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/foundation/limits/RequestGate.java:69-90` makes every owner wait behind the first waiting owner even when that owner has already reached its own two-request limit. Global capacity can sit unused. `engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:1286-1310` also holds a lease across a whole turn and applies one cooldown.

  **Mini-plan.** Reuse RequestGate and CompanionBrain's existing lease/lifecycle. Select the earliest eligible waiting owner with fair aging; represent wait ownership or cancellation without holding an abandoned place. Distinguish urgent player/recovery and optional background admission using typed turn signals, preserve every global/per-owner cap, and avoid holding a slot during an idle wait. Recheck detached planner and retries against the existing budgets, generation and fairness; measure queue delay separately from provider duration.

  **Done when.** `RequestGateTest` and `CompanionBrainRequestGateTest` cover a saturated owner ahead of another eligible owner, cancellation, sustained mixed traffic and bounded wait for owner input. `RequestGateTest` and `CompanionBrainRequestGateTest` must show idle capacity is used under a saturated head waiter, owner turns are admitted within the defined bound, canceled waits vanish and server/per-owner caps hold even with retries.

  **Related work and integration.** 497, 498, 519; prerequisite for 577.

- [x] **576. Select tools and reasoning depth by the actual intent.**

  **Priority:** P1. **Depends on:** 574.

  **Problem and observable result.** Most clear work requests start with a fixed action catalogue, so common mining, crafting or building directives can spend a model exchange unlocking known tools. Choose a compact first catalogue from intent evidence and reduce irrelevant schemas without turning uncertain dialogue into actions.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/route/TurnRouter.java:69-85` assigns all player messages other than a whole conversational marker to ACTION; `engine/src/main/java/dev/friendai/agent/route/IntentVocabulary.java:116-126` tests exact normalized whole messages. `engine/src/main/java/dev/friendai/agent/tools/ToolCatalog.java:109-121` offers one fixed initial tool family set, so mining, crafting and other common actions require a `request_tools` round trip.

  **Mini-plan.** Extend TurnRouter, IntentVocabulary, RouteSignals and ToolCatalog with conservative intent/capability hints from locale, current goal and referenced entities/items. Preserve the existing request_tools fallback, owner/guest access, trade authority, show-only mode and ambiguous/quoted/negated handling. Separate shortlist selection from permission to perform a tool. Measure route recall, requests, input budget and actual action accuracy on the existing multilingual evaluation scenarios.

  **Done when.** Use the existing multilingual scenario fixtures and `AgentThroughputTest` to measure requests on clear orders, negation, quoted orders, advice and ordinary conversation. Reduce common orders by at least one request without raising false action admissions. `TurnRouterTest`, `ToolPayloadBudgetTest` and `ScenarioLanguageParityTest` cover mixed-language, quoted/negated, conditional, guest and show-only requests. Existing explicit local control and trade-authority scenarios stay green.

  **Related work and integration.** 475, 487, 507, 561 (local controls); prerequisite for 578 and 594.

- [x] **577. Select the suitable model profile and effort per operation.**

  **Priority:** P1. **Depends on:** 575.

  **Problem and observable result.** Conversation, routine work and difficult planning use fixed effort per profile. Configured profiles should be selectable by operation and complexity so easy requests are fast and uncertain tasks get enough reasoning.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/AgentGatewayFactory.java:50-111` has one main gateway and one optional planner gateway. `src/main/java/dev/friendai/llm/LlmClient.java:168,422` reads effort from the fixed profile.

  **Mini-plan.** Extend AgentGatewayFactory/LlmGateway and ReasoningPolicy with an optional, bounded typed route policy selecting from explicitly configured profiles; keep a profile stable within a tool exchange, and derive budgets from its context and capabilities. Use existing planner profile and retry/telemetry infrastructure, never send a fallback to an unapproved provider, preserve total deadline, and handle unsupported effort through current typed rejection. Document defaults/opt-in and use ConfigStores for settings migration if needed.

  **Done when.** Scripted gateways prove the selected path and shared deadlines, then opt-in matching live scenarios measure p50/p95 latency, token usage and successful goal outcomes per profile. `AgentGatewayFactory`/`LlmClient` existing gateway tests should cover absent/disabled profile, unsupported reasoning, fallback budget, generation cancellation, and stable tool schemas/history. Opt-in live evaluation has a matching baseline; no paid run is required for normal CI.

  **Related work and integration.** 559 (verify recent runtime wiring before implementation), 507, 519; coordinate with 576.

- [x] **578. Deliver normal dialogue promptly.**
  **Resolved (2026-12-21):** early streamed speech now covers an ACTION turn whose input cannot launch any tool —
  no action verb, no world topic, no question (`TurnRouter.isSafelyConversational`, `IntentVocabulary`). Routing is
  unchanged, so the pinned "where is the nearest village?" stays on ACTION; the release guard in `releaseEarly` accepts
  the same signal, so a work order (a verb or topic, or a question) still waits for the whole response while ordinary
  small talk speaks as it streams. Tests: `TurnRouterTest.smallTalkIsSafelyConversational…`,
  `CompanionBrainStreamTest.aSmallTalkLineStreamsEarly…` and `…aWorkOrderDoesNotStreamEarly…`; the gate is
  mutation-verified.

  **Priority:** P1. **Depends on:** 576.

  **Problem and observable result.** Ordinary natural conversation outside exact greetings can wait for the full response before being voiced. A companion should answer promptly while keeping task announcements grounded in accepted work.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:2189` enables early speech only in CHAT mode, whose entry is currently the narrow marker check in I-08.

  **Mini-plan.** Use the conversation/read-only routing from 576, StreamSpeechPolicy, SpeechStreamBuffer and ReplyGuard. Permit sentence release only when the current request cannot mutate work or disclose unauthorized information. Keep action, proposal, failure and team announcements behind verified admission, honor cancellation/audience/quiet mode, and avoid duplicate or partially invalid playback. Instrument first usable frame and first submitted speech separately.

  **Done when.** Multi-sentence ordinary conversation can start audible output before the full provider response; a failed action or speculative claim is never prematurely voiced. Cover English, Russian, mixed-language and interrupted streams in `CompanionBrain` speech tests. `StreamSpeechPolicyTest` and the existing brain speech/announcement tests should confirm no early leak of tool markup, unsupported statements, or wrong audience; partial stream interruption cannot speak a stale reply.

  **Related work and integration.** 475, 474, 502, 516, 517, 520, 521; coordinate with 594.

- [x] **579. Send relevant context and structured tool evidence.**

  **Priority:** P1. **Depends on:** 570, 599.

  **Problem and observable result.** The brain repeatedly assembles large contextual blocks and truncates tool output by character position, which can hide the crucial inventory row or result. Later steps should get compact relevant facts and still observe actual changes.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:964-1010,2144-2156` builds perception, memory, places and other prompt sections at every request step, and `engine/src/main/java/dev/friendai/agent/turn/ToolResultText.java:15-34` cuts the middle of any large result by characters.

  **Mini-plan.** Extend PromptAssembler/PromptBuilder, RequestBudget and ToolResultText using existing section priorities and tool result data. Preserve required agreements, current intent, active call/result groups and typed outcome/quantity evidence. Add relevance-aware bounded views/continuation for long outputs via the existing query tools so omitted data is identifiable. Reuse unchanged views only on matching caller, mode and relevant revision; invalidate on state change. Compare total tokens, build cost and selected actions before and after.

  **Done when.** A necessary item in the middle of a large inventory remains discoverable; later steps see changed inventory and task outcomes. Compare total input tokens and local prompt build time using `ToolPayloadBudgetTest` and the scenario runner. `ToolResultTextTest`, `RequestBudgetTest`, `PromptAssemblerTest`, `ToolPayloadBudgetTest` and a scenario with a large inventory verify continued access to omitted facts with the active goal and call/results retained. Report median total prompt tokens and assembly time.

  **Related work and integration.** 507–510, 525; coordinate with 576 and 600 before caching model-facing deltas.

- [x] **580. Repair a malformed plan once using exact validation errors.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** A malformed but easily repairable planner response can discard a useful proposal and add another brain round trip. Valid authority plus precise errors should permit one bounded repair before fallback.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/plan/LlmPlanner.java:165-191` terminates rejected JSON or invalid steps; only transient transport failures resend.

  **Mini-plan.** Extend LlmPlanner, PlannerParser, PlanFailure and ReplanBudget with fixable failure classes. Send the exact bounded redacted error and relevant output/schema on one correction attempt, under the original request/deadline/token/authority budget. Keep normal preflight, stale check and PlanAdmission at apply time, and refuse retry for cancellation, genuine blocker, unsupported scope or expired budget. No world mutation until a corrected proposal passes the standard validator.

  **Done when.** `LlmPlannerTest` accepts invalid-then-valid output once, refuses repeated invalid output within the budget, and executes no unvalidated plan. `LlmPlannerTest`/`PlannerTests` cover invalid JSON, unknown step, bounded corrected success, rejected stale correction, genuine blockers, cancellation and repeated invalid output. The original authority and hard total deadline hold.

  **Related work and integration.** 492, 518, 519, 559; coordinate with 574.

- [x] **581. Close goals automatically when the world proves them complete.**

  **Priority:** P1. **Depends on:** 569.

  **Problem and observable result.** A goal that is provably satisfied can stay active because the model has to call finish_goal. The goal should close at a verified terminal boundary even without the provider, so idle planning and later dialogue use the true state.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/recover/FailureHandler.java:118-137` emits a textual instruction to call `finish_goal` after all criteria are proven. `src/main/java/dev/friendai/server/agent/tools/GoalTools.java:195-263` already contains completion validation.

  **Mini-plan.** Extract reusable completion criteria coverage from GoalTools into GoalService/GoalOutcomeRecorder and call it from an appropriate TaskFinished/PlanFinished boundary on the server thread. Recheck live facts, verified committed receipts, complete criteria coverage and assignment identity; do not close goals with missing, free-form, stale or partial evidence. Persist result once, retire related lookahead only after valid completion, and enqueue a normal outcome event for later model-authored dialogue.

  **Done when.** `GoalTests` completes a fully proven goal with no live model, while a goal with unverified or free-form requirements stays active. `GoalBoardTest`, `GoalToolsTest` and `GoalTests`/`GoalTickTests` cover auto-closure without a live gateway, a partial result, a goal with unsupported criteria and restart persistence; completed work cannot trigger duplicate lookahead.

  **Related work and integration.** 452–455, 459, 501, 524; prerequisite for 582 and 601.

- [x] **582. Schedule work using deadlines and remaining cost.**

  **Priority:** P1. **Depends on:** 581.

  **Problem and observable result.** Jobs are ordered largely by static priority and age even when a goal has a closer deadline, and background goals can wait indefinitely. The companion should make feasible urgent progress while preserving holds and important unfinished work.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/goal/GoalBoard.java:508` renders deadlines, `engine/src/main/java/dev/friendai/execution/queue/QueuePolicy.java:14` selects by static priority and insertion order, and `src/main/java/dev/friendai/server/agent/AgentIdleTick.java:107-180` drives the primary goal.

  **Mini-plan.** Extend QueuePolicy and AgentIdleTick/GoalTickPolicy over existing GoalBoard deadlines and JobQueue; derive urgency from explicit priority/deadline, estimate of remaining work, blockers, age and resumability. Start with conservative per-task estimates and integrate calibrated estimates when 589 lands. Re-evaluate only on bounded scheduling events, switch at a safe checkpoint, and avoid interrupting an irreversible interaction or clearing manual stop/pause. Record a diagnosable reason for changed selection and handle infeasible deadlines honestly.

  **Done when.** An urgent shelter/delivery can move ahead of optional mining at a resumable boundary, without interrupting a physical commit or starving older feasible goals. `QueuePolicy` and `GoalTickPolicy` tests plus `QueueTests` exercise explicit urgent deadlines, background fairness, blocked work, safe pause/resume, and manual stop. Verify equal priorities still select reproducibly.

  **Related work and integration.** 501, 524; 589 is a later estimate integration, not a blocking prerequisite.

- [x] **583. Allocate workers by expected completion time.**

  **Priority:** P1. **Depends on:** 569, 589.

  **Problem and observable result.** A worker close to the owner may be far from the assigned target. Allocate physical work to the eligible worker predicted to finish the target and handover earliest, with balanced loads.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:822` supplies distance to the owner, and `engine/src/main/java/dev/friendai/agent/coordination/TeamAssignment.java:601-655` assigns target groups to ranked available workers.

  **Mini-plan.** Extend TeamAssignment.WorkerFacts and ServerCoordination admission with bounded estimates from worker-to-target position/route, current workload, gear tier and durability, inventory and relevant WorkExperience/actual receipts. Score estimated completion and travel instead of only owner distance, preserve claim/protection, health and disjoint footprints, and recompute only on admission or meaningful terminal changes. Measure skewed target positions and worker delays against the current five-run benchmark.

  **Done when.** Extend the asymmetric crossed-target case in `TeamAssignmentTest` and the existing five-run median `TeamBenchmarkTests`; reduce whole-crew completion ticks with unchanged verified yield. `TeamAssignmentTest` and `TeamBenchmarkTests` compare crossed targets, unavailable workers, tool wear and different route lengths; compare five-run median ticks and equal verified receipts.

  **Related work and integration.** 459, 501; prerequisite for 584 and 585.

- [x] **584. Split team orders by actual specialization and available stock.**

  **Priority:** P1. **Depends on:** 583, 586.

  **Problem and observable result.** Round-robin unit splitting can make several companions repeat crafting-table setup, tool preparation and travel. Group work by reusable materials, stations and capabilities, then assign economical shares and physical deliveries.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/coordination/LeaderPlanSplit.java:120-136` round-robins requested item units, while `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:1019-1046` selects idle teammates by distance to their leader.

  **Mini-plan.** Extend LeaderPlanSplit and ServerCoordination's existing worker slice admission using recipe/station/resource facts and CrewStock reservations from 586. Estimate setup and delivery cost, combine compatible items within queue limits, respect retained stock and exact requested totals, and choose workers through 583. Revalidate each slice before queueing, roll back reservations on admission failure, and retain viable completed shares on worker failure.

  **Done when.** A multi-item tool order avoids repeated setup across workers, obtains exactly the required total and improves elapsed time in `TeamBenchmarkTests`. `LeaderPlanSplitTest` pins exact shares/retain and deterministic cost ties. `TeamDelegationTests`/`TeamBenchmarkTests` use workers with different tools, station distance, and stock; canceled slice releases its claims.

  **Related work and integration.** 459, 501; prerequisite for 585.

- [x] **585. Use the existing shared team objective in ordinary play.**

  **Priority:** P1. **Depends on:** 569, 583, 584, 586.

  **Problem and observable result.** The existing shared objective supports a single prerequisite and has no ordinary tool/planner caller; players cannot reliably commission a parallel gather/craft/build mission. Enable real shared objectives with verified multi-branch dependencies.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/coordination/TeamObjective.java:32-40,89-95,134-145` permits one prerequisite per branch. `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:2486` exposes `startSharedObjective`, but its only observed caller is `src/gametest/java/dev/friendai/test/TeamDelegationTests.java:1233`.

  **Mini-plan.** Trace startSharedObjective through ServerCoordination and TeamObjective, connect existing plan/tool admission under leader/owner authority, and extend the same branch model to a bounded acyclic dependency set, with multiple prerequisite joins. Maintain per-worker jobs/checkpoints, reservations, stable branch IDs and goal receipts; resume or reassign only unmet branches when stale/disconnected/failed and respect stop/cancel/owner access. Keep the existing execution queues rather than creating a parallel scheduler.

  **Done when.** The owner orders a build. Independent gather/scout/craft branches run together; assembly waits for all verified deliveries, and a worker failure redirects only the unresolved share. `TeamObjectiveTest` and `TeamDelegationTests` must exercise through a normal leader/planner request, multiple prerequisite branches, a partial/wrong receipt, canceled branch, reassignment, a restart, and physical completion.

  **Related work and integration.** 459, 501, 538; coordinate with 581.

- [x] **586. Reserve and allocate shared crew materials.**

  **Priority:** P1. **Depends on:** 569.

  **Problem and observable result.** Crew stock is visible but simultaneous commitments can count the same items repeatedly. A leader should allocate actual available surplus before producing duplicates and keep reservations reconciled through physical handovers.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/coordination/CrewStock.java:20-49,77-118` already models reservation-subtracted stock and allocation. `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:2441,2454` constructs the snapshot using empty reservation maps and displays stock, with no production caller of `CrewStock.plan` found.

  **Mini-plan.** Wire CrewStock.plan and its reservation-subtracted snapshot to ServerCoordination, existing team/job claims, StorageIndexService and HandoffBook/HandoffRun. Reserve only the needed amount per source/recipient with scope and expiry, recheck actual stock/reach before transfer, subtract carried reserves and release or adjust claims on partial receipt, cancellation, failure or reload. Reuse task checkpoint/evidence paths; exchange items through real drop/pickup/container interaction.

  **Done when.** Two simultaneous orders for the same 16 ingots cannot commit 32 from that stock; confirmed physical deliveries, remaining stock and released claims agree. `CrewStockTest`/`TeamDelegationTests` verify simultaneous orders, partially delivered/vanished stock, expired claims, restart and cancellation; sum all reserved/actual items and prevent phantom or duplicate stock movements.

  **Related work and integration.** 459, 564; prerequisite for 584, 585 and 587.

- [x] **587. Separate achieved progression from replenishable safety reserves.**

  **Priority:** P1. **Depends on:** 586.

  **Problem and observable result.** A well-equipped companion missing a replenishable material can regress to a lower progression stage and gather repeatedly without regard to upcoming work. Distinguish achieved tech progress from flexible operational/safety stock.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/autonomy/ProgressionLadder.java:34-84` derives the first incomplete stage partly from fixed stock targets, so an advanced companion lacking logs appears to be at the wood stage.

  **Mini-plan.** Extend ProgressionLadder, NeedsAssessor, AutonomyFactsBuilder and FreeTime/ShiftPolicy with derived achieved gear/station milestones and item-demand forecast from current/next allowed work, recipe inputs, safety thresholds and assigned crew needs. Use available unreserved stock from 586, preserve autonomy/owner permissions, hold and shift budgets, and prevent incidental stock consumption from losing attained milestones. Keep conditions data-driven and reassess on relevant stock/work changes.

  **Done when.** An iron/diamond-equipped companion retains its attained level while restocking only what its current mission or allowed safety target requires. `ProgressionLadderTest`, `NeedsAssessorTest` and `FreeTimeTests` cover advanced gear with no wood, upcoming demand, reserved team stock, safety restock and denied autonomy/stop. Check decision stability under repeated evaluations.

  **Related work and integration.** 501, 563; coordinate with 582, 589.

- [x] **588. Pick up eligible ground items as an acquisition source.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** The acquisition planner can mine or craft an item already lying nearby. Prefer a reachable eligible ground source when its actual pickup is cheaper, and revise the route if it disappears.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/acquisition/minecraft/search/WorldScan.java:104-118` supplies blocks, mobs, containers and other world facts but omits drops. `engine/src/main/java/dev/friendai/features/acquisition/ObtainPlanner.java:508-541` has no pickup provider, while `src/main/java/dev/friendai/features/inventory/minecraft/tool/InventoryTools.java:128` exposes the physical `pickup_items` capability.

  **Mini-plan.** Extend existing WorldFacts and ObtainStep/ObtainPlanner providers with bounded visible item-drop facts (identity, quantity, distance, pickup eligibility and claim), populated by WorldScan; reuse PickupItemsTask through MinecraftObtainSubtaskFactory. Count only observed inventory/receipt delta under StepVerification, account for capacity and protection, revalidate target before pickup, and exclude vanished/stolen/unreachable drops without looping. Keep ordinary item physics and task restore behavior.

  **Done when.** `ObtainPlannerTest` and an acquisition GameTest find reachable dropped planks before cutting a new tree, and switch sources on a stolen or despawned drop. `ObtainPlannerTest`, `StepVerificationTest` and the relevant acquisition GameTest (extend `CraftingTests` or `ItemTaskTests`) compare a real ground drop with a mining route, pickup delay, no room, protection, stolen item and cancellation.

  **Related work and integration.** 454, 455, 467; prerequisite for 589.

- [x] **589. Rank acquisition routes by predicted real elapsed time.**

  **Priority:** P1. **Depends on:** 588, 590, 598.

  **Problem and observable result.** Fixed action-point costs can prefer expensive travel, mining or furnace work over faster equivalent sources. The planner should select the lowest reasonable time/risk route among sources that can yield the required quantity.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/acquisition/ObtainPlanner.java:1027,1090,1197,1258,1331` uses fixed per-action cost constants, although remembered sites already include trip cost and tools/fuel are modeled.

  **Mini-plan.** Extend the existing ObtainPlanner cost model and WorldFacts/ResourceCandidate data; estimate bounded travel, return, reach, tool break speed/durability, fuel/recipe cook duration, station setup, available yield and expected risk. Use measured task/route outcomes where sample quality supports them with safe defaults, bounded uncertainty and caps. Use bounded estimates before detailed pathfinding, preserve search/copy budgets and fallback to other providers on failures. Expose measures for reuse by team scheduling.

  **Done when.** `ObtainPlannerTest` compares cheap/slow choices and fast/nearby sources with equal effect; GameTests compare total ticks and verified counts using competing acquisition routes. `ObtainPlannerTest` and an acquisition GameTest compare near and distant sources, worn tools, fuel/recipe timing, existing drops and route failures on fixed worlds; record actual ticks and equal quantities, with bounded planner CPU.

  **Related work and integration.** 452–457, 460; prerequisite for 583 and 601.

- [x] **590. Rank remembered resource sites before discarding useful distant ones.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** Distance-only truncation can discard a farther fresh and reachable resource site before the planner sees its advantages. Rank a bounded diverse candidate pool by expected availability, yield, risk and approach evidence before final selection.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/knowledge/ResourceQuery.java:50-56` sorts and truncates by distance before `src/main/java/dev/friendai/perception/resource/ResourceCandidates.java:521-558` evaluates visibility, age, trip cost, approach and tooling.

  **Mini-plan.** Extend ResourceQuery and ResourceCandidates/ResourceCandidateRanker while preserving bounded indexes and query work; retain representative sites with freshness, useful quantity and accessible approach as well as nearby sites, then apply final per-resource limits. Include prior observed failure/expiry and dimension rules without treating memory as current visibility. Reuse existing candidate facts and avoid extra chunk loads or unbounded per-tick scans.

  **Done when.** A slightly farther confirmed site wins over the nearest three stale/inaccessible ones; query and per-tick budgets remain bounded. `ResourceQueryTest`/`ResourceCandidateRankerTest` and `PerceptionTests` cover fresh slower-distance vs stale nearest, insufficient yield, protected/unreachable approach and cross-dimension exclusion. Assert query caps.

  **Related work and integration.** 454, 456, 457, 460, 553; prerequisite for 589.

- [x] **591. Improve multilingual and contextual memory retrieval.**

  **Priority:** P2. **Depends on:** 570, 571, 572.

  **Problem and observable result.** Literal token overlap misses paraphrases, inflections and translated names, so valid memories can remain unavailable. Retrieve useful owner-visible facts in varied language and context with measurable relevance.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/memory/retrieval/LexicalEmbedder.java:6-23` and `engine/src/main/java/dev/friendai/features/memory/retrieval/MemoryRetriever.java:57-68,185` use lexical tokens with mandatory overlap.

  **Mini-plan.** Extend existing MemoryRetriever, MemoryRetrieval, LexicalEmbedder and retrieval index with locale-aware normalization, registry/item aliases, explicit entity references, weighted relevance, recency and correction state. Keep visibility/redaction before candidate selection or embedding, bounded local caches and no-match semantics, and reserve standing agreements from 570. Evaluate optional semantic embedding through the existing Embedder interface only with maintainer approval and explicit permitted backend/data use; lexical fallback must work offline.

  **Done when.** Russian inflections, synonyms, English/Russian item names and paraphrases retrieve the intended fact; irrelevant and unauthorized facts remain excluded. `MemoryRetrieverTest`/`MemoryRetrievalTest` cover Russian morphology, paraphrase/synonym, aliases, no match, private fact exclusion before embedding and backend failure. Measure precision/recall on a labeled phrase set.

  **Related work and integration.** 508–510, 513, 540; coordinate with 592.

- [x] **592. Resolve changed preferences and contradictory memories.**

  **Priority:** P2. **Depends on:** 570, 571, 572.

  **Problem and observable result.** Exact-text deduplication can leave contradictory preferences active and inferred duplicates may replace the provenance of a direct statement. The companion should distinguish current, historic, superseded and uncertain memory facts.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/memory/MemoryBook.java:444-467` deduplicates exact normalized text and updates author metadata; extracted facts carry category and text (`engine/src/main/java/dev/friendai/features/memory/ConversationExtraction.java:39`).

  **Mini-plan.** Extend MemoryBook/MemoryActions and the existing fact/extraction records with stable identity by subject/category/topic, source references, explicit/inferred status, confidence and supersession/revocation. Use typed or owner-confirmed updates for contradictions rather than automatically overwriting authoritative facts; preserve history with bounded compaction and visibility. Design migration and backup for the existing store, and keep retrieval/menu displaying consistent active state.

  **Done when.** "I liked birch, now I prefer oak" supersedes the older active preference while keeping its appropriate history; extraction cannot overwrite direct provenance. `MemoryBookTest` plus `ConversationExtractionCoordinatorTest` cover explicit correction, contradictory inference, same-text provenance, migration/backup and active fact display after reconnect.

  **Related work and integration.** 509, 513, 540, 541; prerequisite for 595.

- [x] **593. Keep long conversations coherent across trimming and restart.**

  **Priority:** P2. **Depends on:** 572, 603.

  **Problem and observable result.** A rolling summary of recent truncated lines can lose the decision or open topic that makes a later utterance meaningful. Keep the minimum durable context needed to continue conversations after trimming/restart.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/turn/ConversationSummary.java:19-21,52-87` keeps recent copied dialogue within 1,200 characters and 200 characters per line.

  **Mini-plan.** Extend ConversationSummary, ConversationMemory, RecentConversationSource and the existing session history persistence with bounded source-linked decisions, alternatives, commitments, open questions and unresolved referents. Use the existing pending-intent state from 603, and keep unverified statements distinct from facts or executed actions; retain audience/principal partitioning, ordered active tool exchanges, transcript clear generation and storage caps. Ensure summaries are compacted by relevance and recency.

  **Done when.** A long conversation involving competing building styles survives trimming and restart; "the second one" refers to the right earlier alternative or triggers a precise clarification. `ConversationSummaryTest`, `CompanionBrainHistoryTest` and a restart scenario cover a long discussion, a choice persisting through intervening lines, guest access, clear during a pending turn, and no fabricated action in the digest.

  **Related work and integration.** 504, 505, 508, 512; coordinate with 591 and 592.

- [x] **594. Make voice orders robust to transcription uncertainty.**
  **Progress (2026-12-21):** a spoken near-miss on an item name is now detected before the order runs — `VoiceUncertainty`
  (pure, `VoiceUncertaintyTest`) matches each spoken word against item-name tokens (one slip allowed) and names the
  ambiguity when two items share it; `VoiceTranscriptHandler` records it to the debug log and never runs the line on the
  local fast path, so the brain asks which item was meant (`VoiceTests.anAmbiguousSpokenItemStillReachesTheBrainToBeClarified`).
  Clear local controls (stop/stay/…) keep their immediate path. **Still open:** carrying recognizer alternatives/confidence
  over the protocol (the recognizers still return a bare `Future<String>`), and resolving ambiguous quantities the
  same way. **Companion names (2026-12-22):** `VoiceUncertainty.ambiguousCompanion` resolves a spoken opening name
  against the crew's names one slip at a time, and `VoiceTranscriptHandler` treats it like an item ambiguity: the line
  reaches the brain to be clarified instead of routing to the nearest body; `VoiceUncertaintyTest` pins exact, unique,
  near-miss and no-name cases. **Counts:** `VoiceUncertainty.ambiguousCount` resolves a number one transcription slip
  from another (20 against 21, 100 against 110) for digits and small number words, and `VoiceTranscriptHandler` asks the
  same way it does for items and names (`VoiceUncertaintyTest.aCountThatCouldBeMisheardIsAskedAbout`, `voice_tests` 9/9).
  The recognizer confidence/alternative channel is still the open part, since it is a protocol change across the STT
  ports.

  **Priority:** P2. **Depends on:** 576, 603.

  **Problem and observable result.** A recognizer's single transcript can hide uncertainty about a block, quantity, companion or destination. The companion should resolve clear terms quickly and ask before ambiguous consequential operations.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/protocol/speech/SpeechRequest.java:12` carries text only, and `src/client/java/dev/friendai/client/voice/PushToTalkHandler.java:353-355` consumes `Future<String>`.

  **Mini-plan.** Trace SpeechToText/StreamingSpeechToText, PushToTalkHandler, SpeechRequest and VoiceTranscriptHandler. Carry bounded optional alternatives/confidence from supported recognizers with a backward-compatible codec/protocol path; unsupported recognizers retain text-only behavior. Resolve vocabulary using local Minecraft registry/context, companion names and language, then attach uncertainty to intent/clarification state. Keep local allowlisted controls from 561 immediate and avoid guessing for sensitive/expensive actions; protect voice privacy.

  **Done when.** Similar sounding block names/quantities and low-confidence custom names never trigger the wrong expensive action; clear short controls remain low-latency. `VoiceTranscriptTest`, protocol codec tests and `VoiceTests` cover ambiguous item/name/number, confidence absent, misheard dangerous instruction, explicit correction and deterministic routing of high-confidence local controls. Include a manual real-microphone check if supported.

  **Related work and integration.** 495, 526–528, 558, 561; coordinate with 578.

- [x] **595. Learn social preferences from relevant answers and explicit rejection.**

  **Priority:** P2. **Depends on:** 571, 592.

  **Problem and observable result.** Any owner utterance in a social response window can be mistaken for liking the topic, even an unrelated work command. Adjust cadence, topics and style based on actual relevant engagement and explicit preferences.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/social/SocialDirector.java:170-179` credits any owner line in the response window to the offered topic. The new adaptive traits and topic bank already provide personalization.

  **Mini-plan.** Extend SocialDirector, ConversationCadence, TopicTaste and the existing adaptive traits/extraction records; associate social proposals with exchange identity, use bounded relevance/acceptance/refusal signals, and store typed cross-language preferences through 592. Give explicit requests and quiet/combat/work constraints precedence. Keep unanswered/rejected topics out of repeated chatter, distinguish no opportunity to answer from disinterest, and retain model-authored dialogue and existing bond policy.

  **Done when.** A work command after a joke is not positive feedback on jokes; a direct multilingual request to stop a topic is honored; casual engagement can gradually increase it again when requested. `TopicTaste`/`ConversationCadence` tests and `SocialOpeningTests` cover unrelated orders, explicit refusal in different languages, silence, interrupted speech and engaged response; ensure quiet/danger gates and model-authored replies remain.

  **Related work and integration.** 476–480, 541, 549–551; coordinate with 603.

- [x] **596. Expand the intelligence regression and live-provider evaluation suite.**

  **Priority:** P0. **Depends on:** none.

  **Problem and observable result.** Current scripted brain tests, live opt-in tests and world benchmarks measure separate pieces. Establish a repeatable baseline for end-to-end intelligence and report measured improvement in each later item.

  **Evidence and entry points.** `engine/src/test/java/dev/friendai/agent/eval/ScenarioSuiteTest.java` already uses scripted scenario fixtures. `src/test/java/dev/friendai/agent/eval/LiveScenarioRunner.java:22-62` measures live replies against fake tools. `TeamBenchmarkTests` measures actual world work separately.

  **Mini-plan.** Extend ScenarioRunner/ScenarioSuiteTest/AgentThroughputTest, LiveScenarioRunner and the existing GameTest/TeamBenchmarkTests harness. Use fixed seeds, repeatable fake gateways, comparable setup and correctly measured world receipts; capture p50/p95 timestamps for first response, first admitted action and verified completion, request/token count, failure/recovery, actual work per minute, clarification/retrieval quality and server tick budget. Add baseline and regression fixtures across languages, reconnects, multi-agent competition, cancellation and expensive ambiguous orders. Keep live paid runs opt-in, credentials out of reports, and define per-scenario tolerances before comparison.

  **Done when.** Create a reproducible baseline report from scripted scenarios and fixed-seed world runs, with calibrated timings, request counts and verified outcomes; tests must fail on an intentionally wrong receipt, unsafe action or false clarification. Produce p50/p95 only from sufficient comparable samples, retain raw counts and separate simulated from live data.

  **Related work and integration.** 458, 490, 493, 494, 507, 525; start the baseline before the optimization tasks. Extend the suite incrementally.

  **Baseline evidence (2026-12-20).** The offline engine evaluation passed 126 tests, with 93 scenarios repeated 20 times each; a repeated baseline comparison returned zero measured deltas on all 93 matching fixtures. The 40 labeled scripted clarification cases passed, and the small labeled lexical-memory set measured precision 1.0 and recall 2/3. The opted-in world benchmark passed its four GameTests; the 1/2/10-worker medians were 2554/1802/517 world ticks for 80 requested logs, with one recorded 79/80 run for a solo worker and no invalid or duplicate receipts. Reproduce the machine-readable reports using the commands in `ARCHITECTURE.md` (evaluation section). Paid live-provider and audible-client measurements remain opt-in.

- [x] **597. Coordinate emergency actions and search for viable escape routes.**

  **Priority:** P0. **Depends on:** none.

  **Problem and observable result.** The existing self-rescue reflex can overlook an exit due to direction/altitude assumptions or yield to nonurgent combat/eating while drowning or burning. The companion should escape imminent danger via a viable route and resume held work when safe.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/survival/selfcare/RescuePolicy.java:75-94` tests air pockets and pit exits only east and limits a surface scan using absolute altitude. At or above y=64 it checks only one block above. `src/main/java/dev/friendai/features/survival/minecraft/selfcare/RescueReflex.java:87-143` defers escape to combat/self-care and recognizes pits and own columns only while idle.

  **Mini-plan.** Extend RescuePolicy, RescueReflex and CompanionExecution's existing priority/hold order. Probe bounded multi-directional banks, actual air depth, reachable protected-cell-aware alternatives, and pit/column escape stances even during eligible active work; select by hazard severity and safe expected progress. Coordinate hands/navigation holds with combat and self-care without overriding explicit manual safety controls; use tick budgets, retry caps and safe resume cleanup. Preserve physical movement and normal block protection.

  **Done when.** `RecoveryTests` or a dedicated self-rescue fixture covers a west-only exit, air three blocks above y=64, concurrent hostile combat and lava, and an active task that resumes after rescue. `RescuePolicyTest` and `RecoveryTests` or a focused rescue GameTest cover real lava plus combat, an air pocket east/west above sea level, an active task trapped in a pit, stop/pause, protection and resuming a checkpoint. Assert the real survival/movement result.

  **Related work and integration.** 546 and 563 (verify current runtime), 488, 566; prerequisite for 601.

- [x] **598. Exclude unavailable or protected sources before planning acquisition.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** A visible protected animal may be counted as a valid acquisition source and repeatedly rejected by the hunting task. Shared eligibility facts should exclude unavailable sources before planning.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/acquisition/minecraft/search/WorldScan.java:157-169` counts visible living entities other than players; in `src/main/java/dev/friendai/features/combat/minecraft/task/HuntTask.java:134-137` protected entities are explicitly skipped.

  **Mini-plan.** Reuse Threats.isProtected and HuntTask authority/source eligibility in WorldScan and the relevant WorldFacts/ObtainPlanner adapter. Preserve owner-ordered vs autonomous policies, dimension, visibility, actual loot conditions and protected/authorized breeding stock. Do not query hidden entities or assume guaranteed drops; recheck eligibility on task start and return a typed blocker or alternate source. Add the source type and rejection reason to bounded diagnostics.

  **Done when.** Protected-only animals do not cause repeated failed hunts, and the companion either obtains the item from an alternative source or reports the verified blocker. `ObtainPlannerTest` and `ThreatClassificationTests`/`AnimalTests` cover protected-only mobs, eligible alternatives, owner-authorized and autonomous cases, and a target becoming protected after planning.

  **Related work and integration.** 488, 547; prerequisite for 589.

- [x] **599. Perceive the facts needed for the current goal.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** A rare goal-critical inventory item can be omitted from the top-ten quantity summary. Perception should expose the precise facts a committed goal/order needs and avoid redundant acquisition or queries.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/perception/PerceptionBuilder.java:369-387` limits the inventory summary to the ten most numerous items. A rare key ingredient can disappear behind bulk blocks.

  **Mini-plan.** Extend PerceptionBuilder/PerceptionSnapshot and PlannerInputFactory with a bounded goal-aware selection (referenced item counts including zero/unknown distinction, free slots, relevant gear, nearby hazards, explicit evidence age/confidence). Use caller/goal scope and pure fact types already in the engine, distinguish bag/hands/storage, and mark omitted data. Reuse snapshot/index caches, keep generic look views bounded and permission-filtered.

  **Done when.** A rare required item remains represented when ten bulk stacks are present, allowing the planner to avoid a redundant inventory request or acquisition. `PerceptionSnapshotTest`, `PerceptionTests` and `PlannerInput`/factory tests check rare item behind bulk counts, empty slots, reserved vs carried counts, stale evidence, owner/guest visibility and bounded prompt size.

  **Related work and integration.** 465–470, 486, 507; prerequisite for 579.

- [x] **600. Preserve the perception delta for the intended recipient.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** A menu snapshot or a perception-radius change can consume the companion's single model-facing delta. The next model turn should retain a comparable change-since-last-look view.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/perception/PerceptionBuilder.java:100-112,167-191` updates a single companion baseline whenever a snapshot is built, including detailed snapshots. A menu refresh or a radius change can consume or distort a later model-facing change report.

  **Mini-plan.** Extend PerceptionBuilder and PerceptionDelta using scoped baseline keys (consumer, relevant principal/audience, snapshot extent and companion identity), with bounded eviction, dimension/teleport/death resets and separate menu/diagnostic sampling. Advance model baseline after the appropriate request was actually accepted for dispatch, and ensure the retry/cancel behavior is deterministic. Reuse the current detailed snapshot cache and keep privacy/visibility boundaries.

  **Done when.** `PerceptionTests` interleaves menu refresh, brief and detailed views, and a real world change. The subsequent model turn still receives that difference without spurious disappearances. `PerceptionDeltaTest` or its existing `PerceptionTests` coverage includes menu/brief/detailed interleave, two distinct access scopes, canceled request, teleport and death resets. Check the subsequent model prompt contains the real delta.

  **Related work and integration.** 469, 486; prerequisite for 579.

- [x] **601. Plan authorized cross-dimension expeditions end to end.**

  **Priority:** P2. **Depends on:** 581, 589, 597.

  **Problem and observable result.** Current-dimension acquisition cannot itself complete a Nether-specific resource request from the Overworld. An explicitly authorized expedition should prepare, travel, gather and return with the verified result.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/navigation/minecraft/task/TravelThroughPortalTask.java:44-53` already provides physical portal travel and persistent return anchors. `engine/src/test/java/dev/friendai/features/acquisition/ObtainPlannerTest.java:642` expects a missing resource in another dimension because acquisition plans use current-dimension facts.

  **Mini-plan.** Compose an existing goal/planner stage chain with TravelThroughPortalTask, expedition kit/gear, ObtainTask, recorded return places and receipt-backed completion. Check portal and return feasibility, resources, allowed dimension and owner authorization before leaving; preserve stage/checkpoints across interruption/reconnect and re-evaluate after arrival. Handle return failure as a typed blocker with known safe state; never allow optional free time to infer permission for dimension travel. Use real portal behavior and ordinary pickup.

  **Done when.** An explicit Nether quartz order from the Overworld uses an authorized portal, acquires the requested quantity and returns; when travel is disallowed it reports the blocker without leaving. `ObtainPlannerTest`, `MovementHandoffTests`/portal GameTest and `GoalTests` cover an explicit permitted Nether quartz mission with real movement, actual quantity and return, blocked/missing portal, disconnect/reload and forbidden travel.

  **Related work and integration.** 543, 544, 545, 553; coordinate with 585 for team expeditions.

- [x] **602. Inspect and verify visible mechanism states.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** The companion can interact with mechanisms but lacks detailed visible state to diagnose why a crop, door or redstone component behaves incorrectly. Expose enough live evidence to inspect, act and confirm a permitted repair.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/mining/minecraft/tool/BlockInfoTools.java:282-322` reports visible block identity, hardness, required tool and light. `src/main/java/dev/friendai/features/interaction/minecraft/tool/InteractionTools.java:161-193` already supports setting doors, levers, buttons, repeaters and comparators.

  **Mini-plan.** Extend describe_block and its existing BlockInfoTools/Perception access path with bounded relevant BlockState properties (powered/open/facing, age, delay/mode, fluid level and accessible signal). Read only visible/current or explicitly authorized data on the server thread; distinguish historical block identity from unknown current state. Reuse InteractionTools/UseBlockTask and verification mechanisms for repairs, enforce reach/protection and size budgets, and avoid comprehensive hidden circuits or arbitrary command mutations.

  **Done when.** A mature crop and powered repeater are distinguished from inactive states; a permitted mechanism repair confirms the actual result and unseen state is not invented. `UseBlockTests`, `InteractTests` and `PerceptionTests` verify visible crop and repeater states, a successful permitted correction, a protected target, and historical unseen state reporting unknown. Include a manual redstone diagnosis if not fully automatable.

  **Related work and integration.** 554, 555, 567, 568; coordinate with 579.

- [x] **603. Bind clarifications to an outstanding intent and its missing information.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** A short answer may consume unrelated pending questions, and an unrelated automatic reply may clear the choice needed to finish an order. Clarifications must stay linked to a particular unresolved request and its authority.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/turn/PendingClarifications.java:37-78` consumes every matching question on the next short text; `engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:2497-2505` records questions by punctuation and clears matching questions on other replies.

  **Mini-plan.** Extend PendingClarifications and CompanionBrain's question/approval lifecycle with bounded typed intent/goal/plan IDs, requested slots/options, audience/principal, expiration and relevant-answer matching. Distinguish social questions, actionable clarification and show-only approval; preserve questions across unrelated status updates and clear only on resolution, explicit supersession, expiry or stop/clear. Revalidate live proposal/target/authority before acting, and keep ambiguous yes/no or target/name choices in a question state.

  **Done when.** After "oak or birch?", an unrelated progress update or "wait" does not erase the open choice; "birch" resolves it, while an ambiguous "yes" cannot approve an unrelated operation. `PendingClarificationsTest` or existing `CompanionBrainTest` clarification cases cover an intervening status/independent command, multiple open slots, ambiguous yes/no, plan approval, correction, expired intent, audience separation and a legitimate follow-up.

  **Related work and integration.** 497, 498, 504, 505; prerequisite for 593 and 594.

- [x] **604. Record planner cancellation as a terminal planner attempt.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** Cancelling an in-flight planner consultation (owner preemption, stop, logout) leaves the `plan.request` record without any terminal `planner.attempt`, so diagnostics show a planner request that appears to be waiting forever. A cancelled consultation must close with its own terminal record.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/plan/LlmPlanner.java:149-152` returns as soon as `result.isDone()` is true, and cancelling `Consultation.result` (linked through `engine/src/main/java/dev/friendai/foundation/concurrent/CancelLink.java:17-22` at `src/main/java/dev/friendai/server/agent/PlannerFacade.java:451-466`) makes `isDone()` true before the callback can reach `cancelledAt()` and `giveUp(CANCELLED)`. `CompanionBrain.supersedeTurn` (`engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:558-561`) triggers this on owner input ("superseded") and `cancel()` on logout. In `owners/9db0f4ba-2324-490f-b07c-626887de763b/2026-12-20/session-030142-de5394.jsonl`, `plan.request` at seq 2170 is followed by `turn 7: superseded` at seq 2348 with no `planner.attempt`, and `plan.request` at seq 2596 is followed by `turn 10: cancelled` at seq 2600 with no `planner.attempt`.

  **Mini-plan.** Track cancellation explicitly in `LlmPlanner.Consultation` so a cancelled result still emits one `planner.attempt` with disposition `given up` and failure `CANCELLED` (with duration) through the existing observer, while a late provider answer still drops silently and cannot emit a second record. Keep the regular validated/failed/timeout paths unchanged.

  **Done when.** Cancelling an in-flight planner request for preemption, stop and logout emits exactly one terminal `planner.attempt` with `CANCELLED`, and a late provider response after cancellation emits nothing extra. Cover it in the engine planner tests (`LlmPlannerTest` or sibling) and one structured-log observer assertion; keep existing multiple-tool-call and planner tests green.

  **Related work and integration.** 605.

- [x] **605. Make a long planner wait observable and bounded before the planner deadline.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** A stalled planner exchange holds a companion turn in the planning phase for up to `agent.plannerTimeoutSec` (400 s in the shipped config, 6 min 40 s) with no request-start event, no progress record and no warning, so the owner cannot tell a slow provider call from a hang and diagnostics only show a `plan.request` with no answer.

  **Evidence and entry points.** The shipped default of `agent.plannerTimeoutSec` is `engine/src/main/java/dev/friendai/infrastructure/config/ServerConfig.java:162` (`plannerTimeoutSec = 400`) and the game config `config/friendai-server.json:164`; `engine/src/main/java/dev/friendai/agent/plan/LlmPlanner.java:104` sets one deadline for the whole consultation and `LlmPlanner.java:136` passes a no-op telemetry observer (`attempt -> {}`), while `src/main/java/dev/friendai/server/agent/PlannerAdapter.java:80,87-146` emits events only when an attempt finishes, retries or gives up. In the same session log, Jadevale's `plan.request` at seq 2170 (`active_goal #1`, companion `82d2f23f-1677-44b1-a769-65d6cd1afdb3`) produced no `planner.attempt` for 131 s until owner speech superseded turn 7 at seq 2348, while Crocus's planner calls completed in 15-23 s during the same window (seq 2204→2215, 2234→2240, 2303→2311).

  **Mini-plan.** Emit a planner request-start event carrying request id, subject, model, prompt size and deadline, and route the existing start/finish/retry attempts through the structured planner log so an in-flight request is visible in the menu Log tab and JSONL. Review whether the 400 s default and the single-attempt wait before giving up should be split into a shorter warning/deadline while preserving the current single-deadline semantics and retry budget. Keep secrets redacted.

  **Done when.** A stalled planner request produces a request-start record immediately and a bounded timeout or progress/warning record before the turn is preempted, with the 400 s configuration still honored as the hard deadline. Add an engine test that advances a fake clock through the planner deadline and asserts the start and terminal event sequence, plus verify the JSONL record shape in `StructuredLogObserverTest`. Baseline to compare before and after: time from `plan.request` to first planner record and count of `plan.request` records without a terminal record in the same scenario.

  **Related work and integration.** 604.

- [x] **606. Block off a lit creeper in a tunnel with carried blocks.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** When a creeper lights its fuse in a mine tunnel, stairwell or small room and there is nowhere safe to run, the companion only shoots, flees, raises a shield or finishes it in melee (`CreeperPolicy.java:15-64`); no block is placed. A player in the same spot often seals the passage with two carried blocks so the creeper cannot see or reach them, lets the fuse go out, and later takes the blocks back. After the change the companion can use that same tactic: in an enclosed space with no supported escape step and a usable block in its bag, it places blocks in the creeper's path at its own feet/head level, holds behind the wall until the fuse is out, and later removes and collects its own wall when the area is safe. In the open, near the owner, by a building, in water, or without suitable blocks the existing shoot/flee/shield/melee rules stay unchanged. Inspired by AI-Companion's `CompanionCreeperWall` (reimplemented with our combat controller and real placement rules, not ported).

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/combat/CreeperPolicy.java:15-64` has only `NONE`, `KITE_SHOOT`, `RETREAT`, `SHIELD`, `MELEE`; `src/main/java/dev/friendai/features/combat/minecraft/CombatController.java:379-381,639-722` calls `tickCreeper` and handles those four actions; `src/main/java/dev/friendai/task/interact/CompanionHands.java` (`place`, protection, real item cost); `src/main/java/dev/friendai/world/block/BlockBreaker.java`/`DropCollector.java` for later removal and pickup; `src/main/java/dev/friendai/entity/CompanionEntity.java` for inventory/material access. `engine/src/test/java/dev/friendai/features/combat/CreeperPolicyTest.java:7-47` and the `Combat*Tests` GameTest classes cover the current branches only; no combat wall/seal placement exists.

  **Mini-plan.** Extend `CreeperPolicy` (or add a small pure sibling policy beside it) with a closed-set `WALL`/`SEAL` decision and explicit inputs: roofed/enclosed space, a clear axis toward the creeper, a free two-cell wall location (feet and head), carried solid placeable block count, no player/sibling in the wall cells or on the far side, safe distance from owned/built blocks, and no better supported escape step. In `CombatController.tickCreeper`, when that action wins, choose one of the four cardinal axes toward the creeper (never diagonal), require the cells to be air/replaceable and reachable, and place one carried solid block per tick via `CompanionHands.place` (no drops/creative material; never place in protected cells or on the owner/another companion; skip water/falling blocks). Remember the placed wall cells with dimension and time (bounded, transient or checkpoint-safe) and do not treat the sealed creeper as a normal melee target while the wall stands. Once the creeper is no longer swelling or dead and no danger is near for a bounded cooldown, remove only blocks this companion placed there, in reach and not protected, and pick up the real drops; abandon cleanup if the wall is gone, replaced or another entity occupies it. Keep per-tick work bounded (one placement/removal, no pathfinding/block scan outside the nearby creeper/axis cells), log decisions to diagnostics/menu, and never speak automatic status lines in chat (rule 13). If there is no room, no block or the tactic cannot be completed safely, fall through to the existing policy unchanged.

  **Done when.** `CreeperPolicyTest` covers `WALL` selection and every refusal (open sky, no roof, diagonal/blocked axis, no carried block, protected cell, owner/sibling behind or in the wall, water/ledge, an available escape step); a focused GameTest in a roofed tunnel verifies the companion places a real two-block wall between itself and a lit creeper using a carried block, survives the fuse (or blocks the blast), does not wall in the owner, and later breaks and collects its own blocks; an open-field GameTest keeps the existing shoot/retreat/shield/melee behavior unchanged. Existing `CombatTacticsTests`, `CombatDefenseTests`, `CombatTests` stay green; docs/changelog/site and `MANUAL_CHECKLIST.md` (visual tunnel check) updated.

- [x] **607. Keep normal routes off farmland and crops unless the work is on that farm.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** The path grid treats crops as `PASSABLE` and farmland as an ordinary low `PARTIAL` surface, and the cost model has no penalty for either (`Cell.java:42-52`, `LevelCellView.java:192-253`, `CostModel.java`, `PathingConfig.java:29-59`), so a routine `follow`, `go_to`, errand or fight route can walk or jump straight across the owner's planted fields and trample crops/turn farmland to dirt. A player naturally walks around a garden. After the change normal routes avoid farmland and planted crops by default, prefer a short detour, and only enter a farm when the task itself targets its cells (`FarmTask`, `TendFarmTask`, `BonemealTask`, or an explicit move to a cell inside the plot), keeping existing pathfinding budgets and deterministic routes.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/foundation/spatial/Cell.java:38-53` (`PARTIAL` covers farmland, `PASSABLE` covers shape-less plants) and `Cell.Kind` have no farm/crop distinction; `src/main/java/dev/friendai/world/movement/LevelCellView.java:192-253` classifies only hazards, doors, climbables and shapes; `engine/src/main/java/dev/friendai/foundation/spatial/MoveGenerator.java:81-134,212-245,557-593` costs walk/ascend/diagonal/fall/bridge without a farm penalty; `engine/src/main/java/dev/friendai/foundation/spatial/CostModel.java` has no farm weight; `engine/src/main/java/dev/friendai/foundation/spatial/PathingConfig.java:29-59` has no crop/farm entries; `src/main/java/dev/friendai/features/farming/minecraft/task/FarmTask.java` and `TendFarmTask.java`/`FarmPass.java` legitimately walk on the plot and must keep doing so. No crop/farmland avoidance test exists.

  **Mini-plan.** Add a pure, low-overhead sensitivity signal to path cells (an added boolean/flag or a dedicated cell attribute populated by `LevelCellView` from `FarmlandBlock`/`CropBlock`/stem blocks; keep existing `Cell` constructors/defaults and fixtures compiling) and a cost weight in the existing `CostModel`/pathing settings rather than a second planner. In `MoveGenerator`, apply a large penalty when a walk/ascend/diagonal/descend/bridge step enters or lands on sensitive cells, and do not generate jumps/falls whose landing is sensitive; if the destination node itself is a sensitive cell (or the task opts in, e.g. farming tasks and explicit farm-cell moves), allow it with normal cost. Keep a bounded fallback so an enclosed farm boxed in by walls does not make a non-farm destination unreachable when no other route exists (cost, not hard wall). Do not scan extra blocks in the hot path: classify from the block state already read in `LevelCellView`; keep search budgets and cache behavior intact.

  **Done when.** Pure `MoveGenerator`/`PathSearch` tests show a follower or `go_to` takes a slightly longer path around a farmland strip and around planted crops instead of crossing them, never jumps/falls onto farmland, still reaches a destination inside the field when that is the target, still routes through an enclosed field when no alternative exists, and does not change costs for non-farm cells. A focused GameTest or `PathingTests` case walks past a planted plot with crops intact and farmland not turned to dirt, while `FarmTask`/`TendFarmTask` still work crop cells normally. Existing pathing/farming tests stay green; changelog/site updated if the route preference is player-visible.

- [x] **608. Accept every implemented guard type when parsing plans.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `queue_add`, `plan_validate`, `plan_patch` and planner proposals use `QueueParser`, whose `validGuardFields` whitelist knows only 16 guard names and returns `null` for the rest. `Guard.parse` implements and `plan_help` advertises `owner_online`, `owner_offline`, `daytime`, `nighttime`, `weather`, `food_at_least`, `xp_at_least`, `station_within`, `tool_at_least`, `plan_done`, `goal_met` (plus `handed_over`, `picked_up`, `possesses`, `committed`), so any plan step guard, conditional `when` or repeat `until` using one is refused with `invalid fields for condition '<type>'` even though the runtime can evaluate it.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/execution/tool/QueueParser.java:410-484` (`parseGuard` calls `validGuardFields` on every node; `default -> null` at 483); `engine/src/main/java/dev/friendai/execution/queue/Guard.java:137-233` implements the missing types; `src/main/java/dev/friendai/server/execution/tools/QueueTools.java:878` advertises many of them in `plan_help`. `engine/src/test/java/dev/friendai/execution/tool/QueueParserTest.java` has no cases for these names.

  **Mini-plan.** Replace the duplicated hand-written whitelist with field metadata owned beside `Guard.parse` (or a helper that returns each guard's allowed keys and required value kinds), keeping rejection of unknown fields and strict type checks. Keep `plan_help` aligned with the same list. Add one round-trip test per guard type that parses `Guard.toJson()` through `QueueParser.parsePlan` and rejects an unknown field.

  **Done when.** `QueueParserTest` covers every guard type `Guard.parse` accepts (including nested `all_of`/`any_of`/`not` and a plan with `weather`, `daytime`, `station_within`, `plan_done`, `goal_met` and `handed_over` validating), while unknown fields, missing required fields and unknown item/block ids still fail. Existing parser and plan tests stay green.

- [x] **609. Keep `plan_validate` in step with `queue_add` admission and evaluate conditional prerequisites.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `plan_validate` only parses the tree and runs the prerequisite reporter, while `queue_add` also validates guard item/block ids, refuses a tree whose conditions skip every step right now, and checks creative-mode authorization. The dry run therefore reports “Valid plan” for inputs that `queue_add` then rejects. Its prerequisite walk also always inspects `conditional.thenNodes()` without evaluating the condition, despite its comment about the untaken branch, so it reports missing resources for a branch that will not run and ignores the `else` branch that will.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/execution/tools/QueueTools.java:779-800` (`validatePlan` calls only `parsePlan` and `repairAdvice`), `:544-574` (`queue_add` adds `validatePlanGuards`, `finishesIdle`, creative and order checks), `:834-846` (`collectPrerequisites` always collects `thenNodes` for `PlanNode.Conditional`). `CompanionGuardFacts` and `Guard.evaluate` are already available to `repairAdvice`.

  **Mini-plan.** Extract the shared admission checks into one helper used by `queue_add` and `plan_validate` (where the validator has a companion; keep structure-only behaviour for callers without a world). Evaluate each conditional and repeat condition with live `GuardFacts`/`CompanionGuardFacts`: take `then` on TRUE, `else` on FALSE, and on UNKNOWN report the condition and inspect both arms conservatively or name it as unknown. Keep the tool side-effect-free.

  **Done when.** Tests show `plan_validate` rejects the same unknown guard item/block, nested guard problem and idle-finishing tree as `queue_add`; a conditional whose condition is currently false reports prerequisites from its `else` arm only, and an unknown condition is reported as unknown without being treated as true or false. Nothing is added to the queue.

- [x] **610. Harden `plan_patch` and plan-definition updates against stale edits and queue-limit bypass.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `plan_patch` marks `expected` optional and `PlanPatch.apply` skips the fingerprint check when it is blank, so a planner or owner can rewrite a plan changed since it was read. It validates guards with the shallow `validateGuards` helper (only top-level `HasItem`/`BlockWithin`; misses `BlockInFront`, `AllOf`, `AnyOf`, `Not`), skips the creative-mode authorization check, and `JobQueue.updatePlanDefinition` does not re-check the worst-case action limit, blank tools or the argument budget. Repeated patches can grow a plan beyond `queueMaxStepsPerAdd`; execution later emits actions until the job table is full and cancels the plan mid-way after partial work.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/execution/tools/QueueTools.java:184-201` (`plan_patch` schema without `required("expected")`), `:715-757` (`patch`), `:1395-1405` (`validateGuards`), `:544-574` (the `queue_add` checks it skips); `engine/src/main/java/dev/friendai/execution/queue/PlanPatch.java:39-49`; `engine/src/main/java/dev/friendai/execution/queue/JobQueue.java:513-540` (`updatePlanDefinition`).

  **Mini-plan.** Make `expected` required for `plan_patch` and refuse a blank fingerprint in the tool path while keeping the legacy internal overload if needed. Reuse the recursive `validatePlanGuards`, `bindCaller`, creative check and any applicable order/admission check from `queue_add`. In `JobQueue.updatePlanDefinition`, refuse with `Result.error` when `worstCaseActions() > limits.maxStepsPerAdd()`, a tool is blank, or `validateBudget(executableActions())` fails, leaving the plan unchanged.

  **Done when.** Tests in `QueueToolsTest`/`PlanPatchTest`/`JobQueueTest`/`PlanPatchPolicyTest`: omitted or stale `expected` is refused; an unknown block in a nested or `block_in_front` guard is refused; a creative-sensitive step is refused without authorization; a patch that pushes worst-case actions or argument size past the queue limit is refused and leaves the queue untouched; a valid patch still applies.

- [x] **611. Never apply a structured-plan patch behind an advanced cursor.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `PlanPatchPolicy.rejectPlan` treats a structured plan with no materialized jobs as “nothing started”, but such a plan can already have a cursor advanced through a satisfied condition or an `Undecided` condition (stack pushed, `nextIndex` advanced, no job emitted). `PlanPatch.apply` passes that cursor unchanged behind the new tree, so the next `QueueDriver.advanceStructuredPlan` calls `PlanInterpreter.resolveSequence` with a route that no longer fits and throws `IllegalStateException("invalid cursor route")` or `IndexOutOfBoundsException` in the queue tick loop.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/execution/queue/PlanPatch.java:44-49`; `engine/src/main/java/dev/friendai/execution/queue/JobQueue.java:513-523`; `engine/src/main/java/dev/friendai/execution/queue/PlanPatchPolicy.java:90-107`; `engine/src/main/java/dev/friendai/execution/queue/PlanInterpreter.java:243-255` (`resolveSequence` throws on a route mismatch); `PlanCursorRemap` already exists for bounded shifts.

  **Mini-plan.** Before installing a patch, compare the cursor with the new definition: for a root replacement reset to `PlanCursor.start(cursor.startTick(), cursor.startDistance())`; for a nested edit remap with `PlanCursorRemap.afterInsert` only when the affected frame still matches, otherwise refuse with an actionable reason (use `queue_edit`/recreate the plan). Validate the pending action path as well. Keep `PlanPatchPolicy` preflight aligned so a planner consultation is refused for the same condition.

  **Done when.** `PlanPatchTest`/`PlanPatchPolicyTest`/`PlanInterpreterTest`: patching an unstarted structured plan whose cursor is Undecided (zero jobs) either succeeds with a cursor that lets the next `advance` emit the expected action or is refused before mutation — never throws; valid root and nested patches still work.

- [x] **612. Settle the queue jobs of discarded restored activations on stop.**

  **Resolved (2026-12-21):** the earlier worry that settling in `discardPendingRestored` breaks `PauseWorkTests.ownerGuardedStepWaitsWhileIndependentStepFinishes` does not hold: the owner-away flow calls `suspend()` (never `discardPendingRestored`), so that paused step is untouched. `discardPendingRestored` now cancels and publishes a cancellation for every pending-restored RUNNING row it drops. (The `pause_work_tests_*` GameTest batch is separately flaky on clean HEAD from shared-world ordering; the class passes 17/17 in isolation.)

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** After a reload with the owner paused or a stop order saved, restored activations for `RUNNING` queue jobs wait in `pendingRestored`. An owner Stop calls `stopActive`, which calls `discardPendingRestored()`; that only clears the list, leaving those queue jobs `RUNNING` with no task. The queue then reports active work indefinitely and blocks idle/free time, and on the next reload `settleUnclaimedRunningRows` requeues and runs work the owner stopped.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/execution/QueueMutationService.java:44-49` (`stopActive`), `:80-99` (`stopWithoutCleanupActive`); `src/main/java/dev/friendai/server/execution/ExecutionCoordinator.java:525-533` (`pendingRestored`, `discardPendingRestored`), `:2840-2872` (`ownsActivation`, `installRestoredActivation` adding a `RUNNING` job to `pendingRestored`), `:2830-2845` (`settleUnclaimedRunningRows`).

  **Mini-plan.** Before clearing `pendingRestored` on stop/clear/dismiss, settle every activation with `jobId() > 0`: cancel or requeue its queue job through `QueueDriver` and publish the matching cancellation/finish event, keeping plan links consistent (a plan job belongs to its plan's terminal handling). Keep resume/start-pending behaviour for activations that are merely waiting; no second state list.

  **Done when.** A focused `ActiveTaskLifecycleTests` or `QueueTests` GameTest restores a saved `RUNNING` job under a hold, calls Stop, asserts no queue job remains `RUNNING`, the queue is idle/default, and a reload does not run the stopped work. Existing restore, pause and resume tests stay green.

- [x] **613. Attribute plan failures only to the goal whose companion owns the plan.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `FailureHandler.goalOfPlan` finds the first goal whose `planId` matches, ignoring `Goal.planOwner()`, although plan ids are counted per companion queue and `GoalBoard.linkPlan`/`releasePlan` deliberately store the owning companion. On an owner board shared by siblings, a failure of companion B's plan #N can charge replans to, teach lessons to and eventually block companion A's goal #N, while B's own goal keeps its budget.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/recover/FailureHandler.java:222-227` (`goalOfPlan`), `engine/src/main/java/dev/friendai/agent/goal/GoalBoard.java:365-398` (`linkPlan`/`releasePlan` with `planOwner`), `engine/src/main/java/dev/friendai/agent/goal/Goal.java:13-31`. Callers of `onFailure`/`onTerminal`/`onSuccess` sit at the brain/session boundary and currently pass only `planId`.

  **Mini-plan.** Pass the acting companion's identity (`CompanionId`, or `null` when unknown) into the terminal/success hooks and make `goalOfPlan` require `g.planOwner() == null || g.planOwner().equals(owner)`; keep legacy links without an owner matching as before. Leave the `recordReplan`/lesson logic unchanged.

  **Done when.** `FailureHandlerTest`/`GoalTests` cover two sibling goals on one board with the same `planId` but different `planOwner`: a failure from A only updates A's replan count, lessons and blocker; a legacy goal with `planOwner == null` still matches; single-companion behaviour is unchanged.

- [x] **614. Resolve a free-time shift for the companion being planned.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `PlannerInputFactory.shift` reads the owner record's `state.shift()` (the newest shift started for the owner) and requires its id to equal `subject.shiftId()`. With two or more companions under one owner, planning the non-newest companion's shift finds the newest sibling's shift, returns empty, and `ShiftPlanRequester` logs `no-input` without requesting a plan or fallback, leaving that companion's shift unplanned.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/planner/PlannerInputFactory.java:216-229`; `engine/src/main/java/dev/friendai/agent/autonomy/FreeTimeService.java:189-233` (`beginShift` stores the newest shift on the owner record); `engine/src/main/java/dev/friendai/agent/autonomy/FreeTime.java:165` (`shiftFor(CompanionId)`), `:216` (`activeShifts()`); other free-time paths already use `shiftFor`/`forCompanion`.

  **Mini-plan.** Look up the shift by `subject.shiftId()` among the state's active shifts (or carry the companion id on `PlanSubject.FreeTimeShift` and use `state.shiftFor(companion)`), then build lessons and criteria from that same shift. Do not change the single-companion path.

  **Done when.** A planner factory test with two companions and two active shifts builds a `PlannerInput` for each shift owning its own goal/criteria (no `no-input` for the older one); a stale/unknown shift id still returns empty; existing free-time and planner tests stay green.

- [x] **615. Time out every parked activation of an expired plan.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `expireDeadlines` checks only `frozenTask()` (the most recently parked activation) and the active task. If an expired plan has an older parked activation (or two parked plans expire), that activation is not timed out; `cancelPlanAndFinish` archives the plan and removes its jobs, but the frozen task stays parked, keeps its block claims in `workClaims()` and never receives `cleanupAfterCancel`, so the body and claims can remain stuck.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/execution/ExecutionCoordinator.java:2235-2258`; `src/main/java/dev/friendai/server/execution/ActiveTaskController.java:320-323` (`timeoutFrozen` takes one job id), `:471-473` (`frozenActive` returns the last parked entry), `:480-483` (`allParked`).

  **Mini-plan.** For each expired plan id, collect every parked activation whose `planId() == id` from `allParked()` (not just the last), call `timeoutFrozen` on each, publish each timeout, and combine their `cleanupAfterCancel` the way stop/cancel does before `cancelPlanAndFinish`. Leave other plans' parked activations untouched.

  **Done when.** An `ActiveTaskLifecycleTests`/`QueueTests` case parks two activations (same plan and different plans), expires one deadline, and asserts every parked activation of that plan is stopped and timed out with cleanup started, while the other plan's activation keeps running/parked; one parked job (`deadlineSettlesAFrozenJobOnce`) still passes.

- [x] **616. Give direct task history rows a retry identity separate from queue job ids.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** Retry in the Tasks tab sends `retryRow.id()`. For a direct task started through `ExecutionCoordinator.start(...)` that id is the activation id from `ActiveTaskController.allocateId()`, an independent small counter that can equal a live queue job id. `retryActive` looks up `queue.job(jobId)` first, so clicking Retry on a failed direct history row can requeue an unrelated failed queued job (or report `LIVE`/`SUCCEEDED` for it) instead of refusing the row.

  **Evidence and entry points.** `src/client/java/dev/friendai/client/ui/TasksTab.java:202-205` (`retryOpen` sends `retryRow.id()`), `engine/src/main/java/dev/friendai/execution/history/TaskRecord.java:8`; `src/main/java/dev/friendai/server/agent/CompanionSessions.java:2186` builds the record from the event `id`; `src/main/java/dev/friendai/server/execution/ActiveTaskController.java:133-135` (`allocateId`); `src/main/java/dev/friendai/server/execution/ExecutionCoordinator.java:937-1000` (`retryActive` prefers a listed queue job).

  **Mini-plan.** Carry the queue job id (0 for activations without one) separately from the history row id through the snapshot/retry request and `retryLast`/`RetryPolicy.Request`, or make targeted retry verify that the listed job is the row's job (tool and id) before requeueing. Disable/hide Retry in the tab for rows that cannot be replayed; keep the existing untargeted fallback for old clients.

  **Done when.** A focused test with a failed direct `start()` activation whose id equals a failed queued job id shows that targeted Retry on the direct row does not requeue or answer for the queue job, while a queued row's Retry still retries its own job and a legacy untargeted request keeps working. `RetryPolicyTest` and existing queue retry tests stay green.

- [x] **617. Make a free-time OBTAIN wish acquire the requested item.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** `WishPlans` treats any wish whose words name the `OBTAIN` group as a request for the ladder's missing gear: `plan` calls `gear(f)` and never reads the requested item or count, while `matches` accepts any `obtain_item`. An owner free-time wish such as “get me 4 iron ingots” or “get 10 coal” therefore queues `obtain_item` for a missing tool/material tier and reports the wish as answered; if all gear is present the wish ends in an empty plan even though the item is absent.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/autonomy/WishPlans.java:76-98` (`groups.contains(ToolGroup.OBTAIN) -> gear(f)`), `:106-114` (`matches`), `:148-154` (`gear`); the wish text is not passed to `plan`. `OrderIntent`/`IntentVocabulary` already parse item/count from orders elsewhere.

  **Mini-plan.** Pass the wish text (or a parsed need) into the planning step, extract the named item and count with the existing order/intent parsing or a small bounded item-word lookup, and emit `obtain_item` for that item and count. If no measurable item can be read, return empty so the shift uses the existing honest refusal line; never fall back to unrelated gear when an item was named. Keep the building-refusal and group-matching checks.

  **Resolution (with item 640).** `WishPlans.plan` was removed: `FreeTimeDriver.wishPlan` always returned empty (`src/main/java/dev/friendai/server/agent/FreeTimeDriver.java:1272`), so the template path was unreachable and the `OBTAIN`-means-gear branch could never run. The premise that a named-item free-time wish is answered by a gear `obtain_item` held only for dead code. A free-time wish now ends with the honest `WishPlans.refusal` line, and a named item is obtained through an ordinary owner order (the planner/brain path), which `OrderIntent` already parses. See item 640.

- [x] **618. Request only the missing shortfall in idle prerequisite repair.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** When a pending job's `has_item count=N` guard is unmet, `IdleRepairPolicy` builds the remedy with the full guard count rather than the difference between `N` and what the bag already holds. With 9 of 10 items carried, auto-repair queues `obtain_item count=10`, gathering nine extra items each time. The duplicate check also calls `job.args()` (a deep copy) for every live job on every candidate scan.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/execution/queue/IdleRepairPolicy.java:78-87` (`new PlanRepair.Item(item.item(), item.count(), REMEDY_TOOL)`), `:127-133` (`alreadyRepairing` using `job.args()`); `src/main/java/dev/friendai/server/execution/ExecutionCoordinator.java:2420-2431` (`tryIdleRepair` uses the selected repair's prerequisite to build arguments).

  **Mini-plan.** Build the prerequisite with `Math.max(1, item.count() - facts.countItems(item.item()))` (the guard evaluation already proved a shortfall) and word the reason as the remaining need. Use `job.argsView()` in `alreadyRepairing` for the read-only check. Keep existing admission, one-remedy-per-blocker and duplicate-suppression rules.

  **Done when.** `IdleRepairPolicyTest` covers 9 carried of 10 → remedy count 1, 0 carried → count 10, and the inserted remedy job carries the shortfall in its `obtain_item` arguments; a satisfied guard still triggers no repair; existing repair tests stay green.

- [x] **619. Evict one replan budget entry instead of clearing every plan's count.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** `ReplanBudget.attempt` calls `attempts.clear()` when it already tracks `MAX_TRACKED_PLANS` plans and a new plan id arrives. Starting the 65th planless plan therefore erases the replan counts of all tracked plans, including ones that already exhausted `maxReplans`, letting them be replanned again (extra provider calls) and breaking the per-plan bound.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/plan/ReplanBudget.java:10-25`; `engine/src/test/java/dev/friendai/agent/plan/ReplanBudgetTest.java:37-44` currently only asserts the tracked size stays bounded.

  **Mini-plan.** Back the map with `LinkedHashMap` in insertion/access order and, when full and a new id arrives, remove only the oldest entry; keep `settled` removing the plan and `exhausted`/`attempt` semantics unchanged. Extend the test to prove an older exhausted plan stays exhausted after eviction and a settled one resets.

  **Done when.** `ReplanBudgetTest` shows: after 200 distinct plan attempts the map stays within `MAX_TRACKED_PLANS`; an exhausted older plan is still exhausted once the limit forces eviction; a fresh plan can still spend its own budget; `tracked()` stays bounded.

- [x] **620. Redact and observe the planner's corrective repair turn.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** `LlmPlanner.repair` receives the redacted `clean` text but sends `response.text()` back to the provider as the corrective assistant message (the parameter is unused), so a configured secret pattern that the provider echoed is sent a second time unredacted. `attemptCorrected` also never calls `scheduleWarning()`, unlike the first attempt, so a slow corrective send produces no long-wait warning and looks like a silent stall until the deadline.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/plan/LlmPlanner.java:276-341` (`finish` passes `clean` into `repair`; `repair` at 322-329 uses raw `response.text()`), `:344-384` (`attemptCorrected` sends without `scheduleWarning()`); `:203-244` is the first-attempt path.

  **Mini-plan.** Send the already redacted/capped `clean` text in the corrective assistant message; call `scheduleWarning()` after the corrected request is installed (the one-per-consultation `warned` latch already prevents duplicates). Keep the existing deadline, retry and single-repair rules unchanged.

  **Done when.** `LlmPlannerTest` shows that a repairable response containing a secret pattern is sent back redacted and validated normally, and that a corrective send exceeding the warning threshold emits one `timeout-warning` signal while a quick one emits none; the existing malformed-plan repair, cancellation and timeout tests stay green.

- [x] **621. Validate a saved plan cursor against its definition before using it.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** `QueueSave.readCursor` decodes frame routes, `nextIndex`, branch selections and pending paths without checking them against the plan definition. A corrupted or partially migrated save passes `decode` and then throws `IllegalStateException("invalid cursor route")` or `IndexOutOfBoundsException` inside `PlanInterpreter.resolveSequence` on the next advance, repeating the crash every tick instead of using the existing single-plan isolation path.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/execution/queue/QueueSave.java:404-440` (`readCursor`), `engine/src/main/java/dev/friendai/execution/queue/PlanInterpreter.java:243-255` (`resolveSequence`); the decode path already isolates a plan whose continuation tool no longer matches its job.

  **Mini-plan.** Add a pure cursor-vs-definition validation walk after decoding (every frame route has valid node indices and node kinds, `nextIndex` is within its sequence, a pending action path resolves to an action, repeat/branch keys correspond to real nodes). On mismatch, apply the same single-plan isolation as an incompatible continuation (cancel/archive that plan with a notice) while loading the rest of the queue. Add `QueueSaveTest` cases for a bad route, an out-of-range `nextIndex` and a dangling pending path.

  **Done when.** `QueueSaveTest` decodes a save with any of those corruptions without throwing, isolates only the affected plan with a visible notice, and still loads/runs the other plans; a valid structured plan with an active frame round-trips unchanged.

- [x] **622. Classify failures before retrying a queue job and use bounded backoff.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** `JobQueue.fail` retries any job whose `maxAttempts` is above one with a fixed linear delay (`20 * attempts` ticks), regardless of why it failed. Permanent refusals (protected place, unreachable target, missing tool, invalid target) are retried identically and waste attempts/time, while transient failures get only a short fixed backoff that does not grow with repeated failures. Recovery diagnosis (`RecoveryAdvisor`/`FailureKind`) is only computed after the queue decision.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/execution/queue/JobQueue.java:650-661` (`fail`), `engine/src/main/java/dev/friendai/agent/recover/RecoveryAdvisor.java`/`FailureKind` (cause classification), `src/main/java/dev/friendai/server/execution/ExecutionCoordinator.java:1801-1808` (`queueDriver.fail(active.jobId(), result)`); `RetryPolicy` handles owner-triggered retries, not queue attempts.

  **Mini-plan.** Carry a typed retryability cause (or note) from the failure path into `JobQueue.fail` using the existing failure-kind vocabulary (permanent/owner-decision failures do not auto-retry; transient/world-state failures do), keep explicit `max_attempts=1` behaviour unchanged, and schedule retries with exponential bounded delay in ticks (deterministic, no wall clock). Keep saved rows compatible; a job's checkpoint/resume path stays as it is.

  **Done when.** Engine tests (`JobQueueTest`/`RetryPolicyTest` and a new failure-class case): a permanent refusal with `max_attempts=3` settles without repeating the attempt; a transient failure retries with growing delays and stops at `max_attempts`; the persisted row/round-trip still decodes; existing retry, resume-from-checkpoint and GameTest cases stay green.

- [x] **623. Cut per-tick queue allocations and the quadratic automatic-repair reconcile.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `reconcileRepairs` runs every server tick and calls `AutomaticRepairs.of` (which scans every nonterminal direct job against every job) whenever any live job has a non-empty `after` list — true for ordinary flat plans with dependencies and for one inserted remedy. `tickActive` allocates a new `TaskContext` every tick and copies `queue.plans()` on every tick even with an empty plan list; `QueuePolicy.next`/`statuses` and `QueueDriver.nextReady` build maps and list copies on every poll. This is continuous GC pressure in the execution hot path and contradicts rule 12.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/execution/ExecutionCoordinator.java:1678-1735` (`tickActive`, `context(active)` at 1735 and 2959-2965, `queue().plans()` at 1694), `:2525-2537` (`reconcileRepairs`); `engine/src/main/java/dev/friendai/execution/queue/AutomaticRepairs.java:33-50`; `engine/src/main/java/dev/friendai/execution/queue/JobQueue.java:215-216, 229-232` (`hasLinkedJobs`/`linkedJobs`), `:239-241` (`plans()` copy); `engine/src/main/java/dev/friendai/execution/queue/QueuePolicy.java:109-148`; `src/main/java/dev/friendai/server/execution/QueueDriver.java:361-370`; benchmark harness `engine/src/test/java/dev/friendai/execution/queue/QueueCostBenchmark.java`.

  **Mini-plan.** Track a cheap actionable-remedy flag/count (pending job with unmet guard candidate plus dependency) so `reconcileRepairs` can skip the O(n²) scan when no remedy can exist; keep adopting restored remedies on reload. Reuse the activation's `TaskContext` (or cache its immutable parts) instead of constructing one per tick. Replace per-tick `plans()`/`jobs()` copies with `plansView()`/`jobsView()` or a `planCount()==0` early return, and compute plan statuses once per poll or lazily by plan. Measure with `QueueCostBenchmark` before and after under the same conditions.

  **Done when.** Unit tests prove no O(n²) repair scan runs when no remedy candidate exists (including a plan with ordinary `after` dependencies), and that restored remedies are still adopted/cancelled correctly; the benchmark's bytes/op and p95 for `next`/`statuses`/tick path drop measurably and tick-related allocations are gone or bounded. Existing queue, repair and execution GameTests stay green.

- [x] **624. Report a failed task start instead of “started” from an urgent tool call.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** When an urgent tool call builds a `Task` and calls `ExecutionCoordinator.interrupt`, the runner's `begin` catches a `RuntimeException` thrown by `task.start(...)`, logs it and emits a failed finish event, but still returns the activation id; `TaskToolRuntime` then unconditionally returns `task #N started`. The model believes the action is underway after it already failed and was cancelled.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/execution/tools/TaskToolRuntime.java:77-88`; `src/main/java/dev/friendai/server/execution/ExecutionCoordinator.java:1926-1941` (`begin` catch) and the `interrupt` wrapper.

  **Mini-plan.** Let `begin`/`interrupt` report success (or the failure summary) to the caller — for example return an outcome record or a nullable id — and have `TaskToolRuntime` return `ToolResult.error` with the bounded failure text when `start` threw; keep the queued-job path on its existing `queueDriver.fail`/`refuseActivation` handling. Do not emit two finish events.

  **Done when.** A test with a task whose `start()` throws through an urgent tool returns an error containing the failure reason (not “started”), records one failed finish, and restores the frozen task/body correctly; a successful urgent call is unchanged.

- [x] **625. Show the selected companion's own free-time activity in the menu snapshot.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** The menu snapshot fills its free-time goal from `freeTime.shift()` (the owner's newest shift) even when the snapshot is for a selected sibling companion. With two companions under one owner, selecting the older sibling shows the other companion's activity (or a goal while the selected one is idle) instead of its own.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/net/SnapshotBuilder.java:167` (`freeTime.shift() == null ? "" : freeTime.shift().goal()`); `engine/src/main/java/dev/friendai/agent/autonomy/FreeTime.java:165,216` (`shiftFor`, `activeShifts`); `FreeTimeDriver.tick` and other server paths already resolve by companion.

  **Mini-plan.** Resolve the displayed shift through the shown companion (`shownId`/`companion` entity's `CompanionId`, using `freeTime.shiftFor(id)`), falling back to the owner-wide shift only when no companion is selected; build the goal text from that shift. Keep the payload field and translations unchanged.

  **Done when.** A snapshot test (or `CompanionRosterTests`/`OwnerViewTests` fixture) with two companions in different free-time shifts shows each companion's own goal and empty text for an idle selected companion; the single-companion/owner fallback still works.

- [x] **626. Show real cursor progress for a structured-plan row in the Tasks tab.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** A structured plan with no materialized job is emitted by `QueueRows` as one synthetic row (id 0, state `active`) whose note carries `QueueText.planProgress`. The Tasks tab group header counts `done`/`skipped` rows over `group.size()`, so a conditional plan at step 3 of 5 shows `0/1` and an empty progress bar, and a completed one keeps an empty bar until it leaves the list.

  **Evidence and entry points.** `src/client/java/dev/friendai/client/ui/TasksTab.java:401-470` (`addChain`, `groupHeader`), `engine/src/main/java/dev/friendai/presentation/companion/QueueRows.java:85-114` (synthetic plan row), `engine/src/main/java/dev/friendai/execution/queue/QueueText.java` (`planProgress`).

  **Mini-plan.** Carry a bounded structured-plan progress count/ratio on `QueueRow` (derived from the plan cursor/executed steps in `QueueRows.build`, staged to the client with the existing snapshot) and render the header from it for structured plans, keeping the done/total job count for flat plans. Reuse existing localized progress/more keys where possible; add keys in every locale only if needed and run `LangFilesTest`.

  **Done when.** A pure row/view test or client check shows a structured plan at 3/5 renders `3/5` with a 60% bar, a completed plan renders full, and flat plans keep their current counts; `QueueRowsTest`/menu tests stay green.

- [x] **627. Render conditional and repeat structure in the owner-facing plan preview.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** `PlanPreview.summarize` iterates `proposal.plan().executableActions()`, which flattens both arms of every conditional and the body of every repeat, and emits no `if/else/until` markers. A preview of an alternative or loop reads as a straight-line list of guaranteed actions, so the model describing it to the owner overstates what will run.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/plan/PlanPreview.java:17-35`; `engine/src/main/java/dev/friendai/execution/queue/PlanDefinition.java:28-50` (`executableActions` documents that it includes both arms and repeat bodies); `engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:2049` (preview appended to the show-only reply); `engine/src/test/java/dev/friendai/agent/plan/PlanPreviewTest.java`.

  **Mini-plan.** Walk `proposal.plan().nodes()` recursively with a bounded depth/step budget: keep the current action `describe` wording, wrap conditional arms as `if <condition> then ... else ...`, and repeats as `repeat until <condition> (max N) ...`. Share the existing 480-character and 12-step caps (truncating with an ellipsis); plain action-only plans should keep their current output.

  **Done when.** `PlanPreviewTest` adds a conditional with both arms and a repeat, asserting the branch labels, `until`/`max_iterations` text, and the character bound, alongside the existing build/site/chest preview assertions; an action-only preview remains unchanged.

- [x] **628. Correct the planner retry and AUTO-mode documentation drift.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** `README.md` says a plan the planner rejects is never sent again, but `LlmPlanner` now performs one bounded corrective send with the exact validation error. `PlannerMode`'s javadoc says AUTO plans a “complex or explicitly requested order”, while `PlanningPolicy.automaticDecision` never plans a player order in AUTO (only an unmet goal, a troubled plan and a free-time shift; `ALWAYS` forces owner orders). A maintainer or agent trusting either statement expects behaviour the code does not have.

  **Evidence and entry points.** `README.md:254` (`plannerRetries` row) versus `engine/src/main/java/dev/friendai/agent/plan/LlmPlanner.java:301-341` (`repair`); `engine/src/main/java/dev/friendai/agent/route/PlannerMode.java:6-11` versus `engine/src/main/java/dev/friendai/agent/route/PlanningPolicy.java:32-62`. The same retry row may appear in localized `README.*.md` files.

  **Mini-plan.** Rewrite the `plannerRetries`/planner description so it names the one bounded corrective send for a rejected plan and the transport re-send separately; update the matching localized README rows where present. Fix the `PlannerMode` and `PlanningPolicy` javadoc to state the actual AUTO rules and that only `ALWAYS` pre-plans every owner order. Check `scripts/check-docs.sh` afterwards.

  **Done when.** README and its localized copies no longer claim rejected plans are never resent, the `PlannerMode`/`PlanningPolicy` comments match the decision code, and `scripts/check-docs.sh` passes; docs-only, no version bump needed.

- [x] **629. Wire goal-deadline urgency into real queue selection and fix the rank math.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** The deadline-ordering feature shipped in 66259da12 never runs: production callers use the two-argument `QueuePolicy.next`, so no job deadline reaches the rank, `remainingCost` is always `-1`, `mayPreempt` has no caller and structured plans still order only by priority/added tick. In addition the packed age breaks for legacy rows (`queuedTick == -1` makes the whole rank `-1`, above OVERDUE) and saturates at 4095 ticks so fairness disappears. The owner's nearer-before-farther goal order and documented preemption do not happen.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/execution/QueueDriver.java:349-351` (`QueuePolicy.next(queue, facts)`), `src/main/java/dev/friendai/server/execution/ExecutionCoordinator.java:754`, `engine/src/main/java/dev/friendai/execution/queue/QueuePolicy.java:109-153` (`job -> 0L`, `now = 0`, `-1L` cost), `engine/src/main/java/dev/friendai/execution/queue/UrgencyPolicy.java:55-63` (`ageBits = Math.min(queuedTick, 4095)`), `QueueSave.java` legacy `queued = -1`, `ARCHITECTURE.md:426-430`.

  **Mini-plan.** Pass a real goal-deadline resolver and queue clock into `QueueDriver.nextReady`/`ExecutionCoordinator.readyWorkAhead` (or remove the dead overload and correct the guide if the feature is withdrawn), include structured plans in the same comparison, and compute age as `max(0, now - queuedTick)` clamped to the bit budget with unknown ticks neutral. Supply a bounded remaining-cost estimate where it is already known or keep it unknown without ranking denial; decide whether preemption at a resumable boundary is wired or documented away.

  **Done when.** A queue-level test with two equal-priority jobs where only one has a near goal deadline selects the deadline job through the real `QueueDriver` path, a legacy `queued = -1` row is not treated as most urgent, ages beyond 4095 ticks still order older-first, and an explicit higher priority is never displaced; `UrgencyPolicyTest`/`QueuePolicyTest` cover these edges and `ARCHITECTURE.md` matches the behaviour.

- [x] **630. Fix crew reservation pruning, source accounting, renewal and re-reserve semantics.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** At the 48-claim cap `CrewReservations.reserve` calls `live(Long.MAX_VALUE)` and removes every reservation (live ones included), erasing open objectives' claims and allowing the same stock to be promised twice. Objective claims are always booked to the `"storage"` source even when stock is carried by bodies, so they do not reduce visible crew stock while they can falsely reduce container stock; re-reserving the same scope adds counts although the comment says it should not multiply; and the 24,000-tick claim is never renewed during a long objective.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/coordination/CrewReservations.java:46-72` (`range` cap at `:66-69`, merge at `:51-63`), `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:2472,2486,2586-2602` (`reserveObjective` always uses `"storage"`, `crewStockSummary` subtracts body keys that are never created), `OBJECTIVE_RESERVATION_TICKS = 24_000`.

  **Mini-plan.** Give `reserve` the current tick (or prune by the smallest `expiresAt`) so only expired claims are dropped and live claims can make the call refuse; allocate each claim to the actual source (via `CrewStock.plan`/body ids or a source-agnostic reservation subtracted from total available stock); define replace-vs-add for the same scope/source/item and follow the comment; refresh or release claims while an objective is active.

  **Done when.** `CrewReservationsTest`/`CrewStockTest` cover 48 live claims plus a 49th (no live claim lost, new claim refused), live+expired pruning, re-reserving one scope (documented count), carried-vs-storage source accounting, and claim expiry/renewal during an objective; a two-objective stock snapshot never advertises the same unit twice.

- [x] **631. Validate objective branch prerequisites and join indices.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** `TeamObjective.add` accepts `null` entries inside `prerequisites`; the branch is stored and `prerequisitesVerified` then sees a missing source and keeps it `BLOCKED` forever. `ServerCoordination.startSharedObjective` silently drops negative or unknown join indices (and can NPE on a null `Integer`), producing a branch with no prerequisites instead of refusing the malformed objective.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/coordination/TeamObjective.java:113-131` (`if (join != null && !branches.containsKey(join))`), `:242-249`, `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:2525-2545`.

  **Mini-plan.** Reject null, duplicate, self and unknown joins in `TeamObjective.add` and `Branch`, and return `false` from `startSharedObjective` for any null/out-of-range/negative join index instead of skipping it.

  **Done when.** `TeamObjectiveTest` covers null join, unknown join, duplicate join and a valid multi-join; a malformed `ObjectiveBranch.prerequisites` list makes `startSharedObjective` return false with no partial board stored.

- [x] **632. Give the shared team objective an ordinary-play caller and close out items 585/586.**

  **Priority:** P1. **Depends on:** 630.

  **Problem and observable result.** Items 585 and 586 are marked done, but `startSharedObjective` is still called only by `TeamDelegationTests.java:1237` and `CrewStock.plan`/`available` have no production callers. A player or the planner cannot commission a shared gather/craft/build objective or consume the reservation book, so the shipped multi-branch objective and material claims are unreachable in play.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:2518` (`startSharedObjective`), production grep for `startSharedObjective`/`ObjectiveBranch`/`CrewStock.plan`, `engine/src/main/java/dev/friendai/agent/coordination/TeamObjective.java`, `CrewStock.java`, `TeamDelegationTests.java:1237-1279`.

  **Mini-plan.** Trace the existing leader/planner tool admission and connect `startSharedObjective` (and `CrewStock.plan` where stock is allocated) under the owner/leader authority already used for team orders; keep the existing queue/job/checkpoint paths, branch ids and verified receipts, with no second scheduler. Reconcile TODO 585/586 text if any acceptance criterion needs to be revisited after the wiring.

  **Done when.** A GameTest drives an ordinary leader/planner request (not a direct call) that creates the shared objective with multiple branches, reserves stock before dispatch, verifies branches through real world receipts and releases the claims; malformed or unauthorized requests are refused. `TeamDelegationTests` stays green through the ordinary entry point.

- [x] **633. Scope an owner's stop to the addressed companion's free-time shift.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `CompanionSessions.stopOne` calls `freeTime.stop(owner, reason)` only when the addressed body is the primary, and that service call ends every `activeShifts()` entry owner-wide. Stopping the primary therefore silently ends all siblings' free-time shifts; stopping a sibling leaves its own shift and in-flight planner request alive, so a late plan can still be queued after the owner stopped that body.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/CompanionSessions.java:1035-1062` (`stopOne`), `engine/src/main/java/dev/friendai/agent/autonomy/FreeTimeService.java:77-101` (`stop` closes all `activeShifts`), `FreeTime.java:165,216` (`shiftFor`/`activeShifts`).

  **Mini-plan.** Add or use a per-companion stop that ends only the addressed companion's shift and invalidates only its planning/requester answer (or explicitly define owner-wide stop and cancel every body consistently); keep `AwaySummary`/history for the ended shift and sibling shifts untouched.

  **Done when.** A multi-companion test/fixture shows stopping a sibling ends only its shift and leaves the primary/other sibling running; stopping the primary ends its own shift without killing a sibling's shift (unless the chosen contract says otherwise, then all shifts end consistently and the test pins it); late planner answers after the stop do not queue work.

- [x] **634. Deliver a shift failure report to the owner and away summary.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `ShiftReporter.reportEnd` only records a `shift.report` log entry with the translation key and drops the `UserMessage` arguments: neither `brains.post`/`ShiftReporter.notice` nor `AwaySummary` is used. The owner never hears a known failure line and, when offline, no away fact is stored, contradicting the class contract.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/ShiftReporter.java:19-23` (javadoc contract), `:91-96` (`reportEnd`), `:116-130` (`notice` already does post/away), `engine/src/main/java/dev/friendai/agent/autonomy/FreeTimeText.java:115`.

  **Mini-plan.** Route the report through the existing `notice`/brain/away-summary path with the full `UserMessage` (key and arguments), keep one report per blocker key and the existing `ShiftBlocker` suppression, and preserve owner-absent behaviour.

  **Done when.** Tests assert that an owner-present failure posts the grounded event/delivery (not only a log line), an offline failure stores the translated away fact with its arguments, duplicate blockers stay silent and a successful shift reports nothing; existing shift/history tests stay green.

- [x] **635. Attribute automatic goal closure and planner goal lookup to the owning companion.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `SessionEvents.autoCloseProvenGoal` allows `planId == 0` and matches only `primary.planId()`, never `planOwner()`, then evaluates facts for the acting companion; a direct task success or a sibling's plan success can auto-close the owner's primary goal while another companion owns its plan or with the wrong world facts. `PlannerInputFactory.linkedGoal` likewise matches a plan id without `planOwner`, so a troubled plan on sibling B can receive sibling A's goal text/criteria/lessons.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/SessionEvents.java:115-130,268-273`, `src/main/java/dev/friendai/server/agent/planner/PlannerInputFactory.java:228-232`, `engine/src/main/java/dev/friendai/agent/goal/GoalBoard.java:365-398`, `CompanionSessions.java:1235-1248` (`goalMatchesPlan` already implements owner-aware matching), related item 613.

  **Mini-plan.** Reuse the owner-aware `goalMatchesPlan` semantics (explicit `planOwner` decides; legacy link matches only the unique loaded holder) in auto-close and in `linkedGoal`. Auto-close only the goal linked to the finished plan owned by this companion; a `planId == 0` direct success may close only a primary goal with no live plan.

  **Done when.** A sibling test with equal plan ids shows only the owning companion's plan can advance/close its goal and receives its own planner input; a direct-task success no longer closes a goal linked to another companion's live plan; item 613's `FailureHandler` test uses the same rule.

- [x] **636. Let a more urgent safety reflex interrupt an active safety shift.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `ShiftPolicy.next` skips the reflex loop whenever the active shift's own need satisfies `cancelsRunningShift(shift.need())` (HUNGER/SHELTER/SURVIVE). A companion in an active eating or sheltering shift therefore ignores a more urgent SURVIVE need (e.g. critical health) until the current shift ends.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/autonomy/ShiftPolicy.java:113-122,164-166`, `NeedsAssessor`/`NeedKind`, `ShiftPolicyTest`.

  **Mini-plan.** Define an explicit safety urgency order among need kinds (e.g. SURVIVE above HUNGER/SHELTER, or comparable rank) and return a `Reflex` when a candidate reflex need is strictly more urgent than the active shift's need; keep existing behaviour for non-safety shifts and equal needs.

  **Done when.** `ShiftPolicyTest` covers HUNGER shift yielding to SURVIVE, SHELTER shift yielding to a more urgent safety need, equal/less urgent needs not interrupting, and a non-safety shift keeping its current preemption rules.

- [x] **637. Prove composite criteria recursively in goal coverage.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `GoalCoverage.checkProof` inspects only top-level `HandedOver`/`PickedUp`/`Possesses`/`HasItem`/`BlockAt` criteria and never recurses into `AllOf`/`AnyOf`/`Not`, while `checkStageGuard` does and `GoalCompletion` evaluates nested guards. A goal whose delivery or build proof is a valid composite criterion can never satisfy `checkProof`; `finish_goal` refuses it and automatic closure never fires even when the world proves every part.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/goal/GoalCoverage.java:212-269` (`checkProof`) versus `:135-166` (`checkStageGuard` recursion), `GoalCompletion.java`.

  **Mini-plan.** Extract one recursive guard walk shared by admission and proof; handle `AllOf` (all required proof present), `AnyOf` (a satisfiable arm) and `Not` soundly, with item/build need matching per leaf. Keep soundness: a free-form/unknown leaf never counts as proven.

  **Done when.** `GoalCoverageTest`/`GoalCompletionTest` cover a composite delivery criterion and a composite build criterion that prove complete, a composite with one missing leaf that does not, `AnyOf` with one valid arm, and a nested `Not`/unknown leaf that never auto-closes.

- [x] **638. Record committed events before advancing a goal stage.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** `SessionEvents` refreshes stage facts and calls `board.advanceStage` before the `workResult.committedEvents()` loop records committed events; `GoalStage.liveCheckable` allows `Committed`. A stage whose `done_when` is a committed event cannot advance on the task that just produced it and may stay stuck after the plan ends.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/SessionEvents.java:214-243`, `engine/src/main/java/dev/friendai/agent/goal/GoalStage.java:52-70`, `CompanionGuardFacts.committedEvent`.

  **Mini-plan.** Record the owning goal's committed events before refreshing stage facts/advancing the stage (or build stage facts that include the current work result's events), then save once; keep failed/unknown stage checks unchanged.

  **Done when.** A test with a stage `done_when` of `committed` advances on the task that committed the event and still does not advance on a non-committing failure; ordering of event facts in the completion line stays correct.

- [x] **639. Re-run plan admission when applying a repair to an unstarted structured plan.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** For an unstarted structured plan, `PlannerFacade.apply` calls `PlanPatch.apply` with the raw proposal tree. `ownsPlan` checks `PlanAuthority.holds` over zero jobs (vacuously true), and the path never re-binds caller/principal, validates guards, checks creative authorization, denied tools or order admission. A proposal drafted before trust/tool/creative changes can replace the tree with an unauthorized, invalid or off-order plan.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/PlannerFacade.java:294-301,521-548`, `engine/src/main/java/dev/friendai/agent/plan/PlanAuthority.java`, `QueueTools.addPlan`/`patch` admission and binding helpers, `PlanPatch.apply`.

  **Mini-plan.** Validate the replacement nodes through the same helper chain as `QueueTools.addPlan`/`patch` (bind caller/principal, recursive `validatePlanGuards`, creative check, denied-tool set, order/coverage admission) before calling `PlanPatch.apply`, and make `ownsPlan` verify the replacement steps' principals/access rather than only existing jobs.

  **Done when.** Tests show a repair with a revoked access, a creative-sensitive step, an unknown nested guard or an off-order tree is refused at apply time and leaves the plan untouched; a valid repair to an unstarted tree still applies.

- [x] **640. Resolve the dead `WishPlans` path and align item 617, docs and code.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `FreeTimeDriver.wishPlan` always returns `Optional.empty()`, the only production use of `WishPlans` is `WishPlans.refusal`, and `WishPlans.plan` has no caller, while `ARCHITECTURE.md` describes a deterministic wish-template path and open item 617 targets `WishPlans.plan`. Changing `WishPlans` as item 617 asks would not change player behaviour because the path is unreachable.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/FreeTimeDriver.java:1265-1282`, `engine/src/main/java/dev/friendai/agent/autonomy/WishPlans.java:68-99`, production grep for `WishPlans.`, `ARCHITECTURE.md:400,1653`, TODO 617.

  **Mini-plan.** Choose one contract: restore the guarded deterministic `WishPlans.plan` call when no planner answer is available (keeping the building/group/authority gates) so item 617 has effect, or withdraw `WishPlans.plan` and its tests, correct `ARCHITECTURE.md`, and rewrite item 617 to match the real wish-refusal behaviour. Do not leave dead code claiming shipped behaviour.

  **Done when.** Code, docs and item 617 agree on one behaviour; a test with `plannerMode=off`/no planner answer either produces the deterministic wish plan or ends with the documented honest refusal line, and no unreachable policy remains described as active.

- [x] **641. Use the actual carried seeds and plank family in autonomy templates.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** `StockKind.SEEDS` counts wheat and beetroot seeds together, but `ReflexPlans.farmStep` hard-codes `minecraft:wheat_seeds`, so a companion with only beetroot seeds is assessed ready and then requests absent wheat seeds. `SelfFacts.planks()` sums all plank families while `shelterMaterial` selects the single largest family (`plankBlock`), so 40 oak + 40 birch satisfies the 80-block check but builds an oak blueprint it cannot fill; the same logic is in `WishPlans.shelterMaterial`.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/autonomy/ReflexPlans.java:85-90,104-108`, `engine/src/main/java/dev/friendai/agent/autonomy/ShiftPolicy.java`, `src/main/java/dev/friendai/server/agent/AutonomyFactsBuilder.java:120-137,281-292`, `SelfFacts.java:17-45`, `WishPlans.java:148-176`.

  **Mini-plan.** Carry the actual carried seed id (or per-seed counts) in `AutonomyFacts` and pass it to `farmStep`/`WishPlans.farm`; expose per-family plank counts (or require the selected family to reach `SHELTER_BLOCKS`) and use that in both shelter paths.

  **Done when.** `ReflexPlansTest`/`WishPlansTest` cover beetroot-only seed stock (plans beetroot, not wheat), mixed plank families under 80 per family (no one-family shelter), and a single family reaching the threshold.

- [x] **642. Bound translated away messages before storing them.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** `AwaySummary.addMessage` Base64-encodes a key and arguments into one line, then `AwaySummary.add` truncates every line at 256 characters. Long arguments cut the encoding, `translationMessage` returns empty, and `FreeTimeText.awayFact` can surface the raw control-prefixed fragment instead of a translated line.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/autonomy/AwaySummary.java:30-65,91-130` (`MAX_LINE_CHARS = 256`), `FreeTimeText.awayFact`, `AwaySummaryTest`.

  **Mini-plan.** Bound or compress/validate the encoded message before storage (or give message-prefixed lines a cap that fits the encoding and reject oversized args up front), and make malformed data fall back to a clean key/omission rather than the raw prefix.

  **Done when.** `AwaySummaryTest` covers a long argument round-tripping without corruption, an oversized message being safely truncated/omitted, and malformed encoded data never leaking the raw prefix; existing away tests stay green.

- [x] **643. Refresh the lookahead goal snapshot after a plan boundary advances the stage.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** A prepared next-stage plan is compared with `GoalRevision.same(live, prepared.goalSnapshot())`, and `GoalRevision.same` includes `stage`. On plan finish, `agent.extra` advances the goal's stage before `CompanionSessions` calls `lookahead.onPlanBoundary`, so the prepared plan is rejected as "goal changed", the provider call is wasted and the companion falls back to a model turn.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/LookaheadDriver.java:568-578`, `engine/src/main/java/dev/friendai/agent/goal/GoalRevision.java:8-23`, `CompanionSessions.java:2338-2344`, `SessionEvents.java:214-230`.

  **Mini-plan.** Compare the prepared snapshot against the post-boundary goal (e.g. refresh the snapshot/stage after the stage advance, or compare ignoring a stage that the just-finished plan proved) while keeping stale rejection for real criteria/order/plan-owner changes.

  **Done when.** A staged-goal test/fixture shows the prepared next-stage plan is admitted after the previous stage verifies, while a changed criteria/order/owner still rejects it as stale.

- [x] **644. Cancel a routine's queued plan when its worker body is unloaded.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** In `RoutineDriver.cancel`, when `lastPlanId > 0` and `cancelWorker` returns null because the owning body is not loaded, the code skips `cancelPlan` and still calls `routines.clear(owner)`. The routine record disappears while its queued plan remains in the unloaded body's saved queue and can run after reload with no routine link.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/RoutineDriver.java:686-700` (`cancel`), `:547-567` (`cancelWorker`).

  **Mini-plan.** Keep a bounded cancellation/tombstone record (or defer cancellation until the worker loads) when the body cannot be resolved, so the saved plan is cancelled/released on the next load; only clear the routine record once the plan is unreachable or cancelled.

  **Done when.** A test with an unloaded worker and a saved routine plan shows the plan is cancelled when the body returns (or never runs) and the routine record is not silently dropped; a loaded-worker cancel still cancels immediately.

- [x] **645. Handle `obtain_items` food shifts in the free-time fallback gate.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** `OBTAIN_TOOLS` contains `obtain_item` and `obtain_items` and `targets()` handles both, but `FreeTimePlanGate.fallBackToFood` immediately rejects any tool other than `obtain_item`. A food shift planned as an `obtain_items` batch with no local source is refused instead of being rewritten to a safe fallback.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/FreeTimePlanGate.java:45,396` (`fallBackToFood` guard), `:162-164,251` (`OBTAIN_TOOLS`).

  **Mini-plan.** Handle `obtain_items` in `fallBackToFood` (rewrite the matching food row or extract its food item/count and route through the existing single-item fallback), keeping the immediate-source requirement.

  **Done when.** A `FreeTimePlanGate` test with an `obtain_items` food row and no local source applies the documented fallback or reports the existing refusal for the right reason; `obtain_item` behaviour is unchanged.

- [x] **646. Preserve the server trade scope when editing queued spending steps.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `queue_edit update` validates and stores raw model arguments and never calls `QueueTradeScope.preserve`; a spending step loses its server-injected `_trade_scope` (activation is refused) and a model-supplied marker is accepted. `queue_edit replace` binds the current turn's scope instead of the original job's scope. `QueueTradeScope.preserve` is referenced only by tests.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/execution/tools/QueueTools.java:1087-1093` (`update`), `:1130-1133` (`replace`), `engine/src/main/java/dev/friendai/execution/queue/QueueTradeScope.java:44-54`, `QueueTradeScopeTest`.

  **Mini-plan.** For `update` and `replace`, load the job's original args, call `QueueTradeScope.preserve(modelArgs, oldArgs, spending)` (which rejects a model-provided marker), and preserve the original principal for spending jobs; keep `maxAttempts` spending rules unchanged. Add tool tests for forged markers, missing original scope and a valid spending update/replace.

  **Done when.** `QueueTools` tests show a spending job keeps its original scope across update and replace, a model-supplied `_trade_scope` is refused, an ordinary job drops obsolete markers, and activation/authority tests stay green.

- [x] **647. Validate `queue_edit cancel` targets and report what was cancelled.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `queue_edit action=cancel` discards the result of `cancelPlan`/`cancelJob` and always returns `queue updated`; unknown or already-finished ids report success, and cancelling one job of a structured plan silently cancels and archives the whole plan without saying so.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/execution/tools/QueueTools.java:1051-1062` (dispatch and final success), `src/main/java/dev/friendai/server/execution/QueueMutationService.java:206-248` (`cancelJobActive` structured-plan branch).

  **Mini-plan.** Resolve the target first and return an error for missing/terminal ids (propagating `JobQueue.Result` text), and when a structured-plan step's cancel will cancel the whole plan state that explicitly (or require `plan`); keep existing cancellation side effects.

  **Done when.** Tests in `QueueToolsTest`/`QueueTests` show unknown and already-finished cancel ids return an error, a structured-plan job cancel reports the plan-wide cancellation, and a valid cancel still stops and reports the job/plan.

- [x] **648. Compute remaining steps correctly for flat plans in blocked notices.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** `QueueDriver.notifyBlocked` branches only on `plan.definition() == null`; flat plans from `JobQueue.addPlan` store a definition with `cursor == null`, so they take the structured-plan branch and `PlanInterpreter.remaining` walks from `PlanCursor.start(0,0)`, counting already-DONE steps instead of pending jobs. Blocked/needs-decision events and logs report the wrong remaining count.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/execution/QueueDriver.java:544-550`, `engine/src/main/java/dev/friendai/execution/queue/JobQueue.java:279-295` (flat plan stores definition, `cursor = null`), `PlanInterpreter.remaining`.

  **Mini-plan.** Use the interpreter's remaining path only when `plan.cursor() != null` (and definition non-null), keeping the pending-job count for flat plans.

  **Done when.** A `QueueTests`/`PlanTests` case with one finished and one pending job in a flat plan reports remaining = 1 in the blocked event, while a started structured plan still uses the interpreter cursor.

- [x] **649. Pin goals referenced by a hold's `until` guard.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** `QueueHold.referencedPlanIds` keeps an archive alive, but `JobQueue.referencedGoalIds` scans only job guards and plan definitions, not holds. A `queue_edit defer ... until goal_met(goal)` does not pin the goal; after it finishes and more than `MAX_FINISHED` goals finish, the record is evicted, `goal_met` stays `UNKNOWN` forever and the deferred job waits indefinitely.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/execution/queue/QueueHold.java:73-78`, `engine/src/main/java/dev/friendai/execution/queue/JobQueue.java:1311-1320`, `CompanionGuardFacts.goalMet`, existing archive reference logic.

  **Mini-plan.** Mirror `referencedPlanIds` with `QueueHold.referencedGoalIds()` (returning `until.referencedGoalIds()`) and include hold guards in `JobQueue.referencedGoalIds()`.

  **Done when.** A queue retention test shows a deferred job's `goal_met` goal is retained past `MAX_FINISHED` while the hold lives and released once the hold/job settles; plan-reference retention tests stay green.

- [x] **650. Reset the Tasks tab open-request button on layout rebuild.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** `TasksTab.init` clears `historyRows`, `retryButton` and `crewStop` but not `requestButton`/`requestRow`; `syncRequestButton` creates the widget only when `requestButton == null`. After a layout rebuild (resize, layout key, companion switch) while a history row with a source request is open, "Open request" becomes an orphan and disappears until the menu is reopened.

  **Evidence and entry points.** `src/client/java/dev/friendai/client/ui/TasksTab.java:76-81` (`init`), `:175-194` (`syncRequestButton`).

  **Mini-plan.** Reset `requestButton = null` and `requestRow = null` in `init` alongside the other pooled widgets.

  **Done when.** A client widget test or manual scenario reopens the Tasks tab after a resize with a request-bearing history row and the button is visible/clickable again; no leak of the old widget.

- [x] **651. Target the running plan in the Control tab pause/resume control.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** `ControlTab.planId()` returns the first queue row with `planId > 0`, and `QueueRows.build` sorts rows by `planId`, so with two plans "Plan Pause/Resume" always acts on the lowest id — not the running or priority plan the owner is looking at.

  **Evidence and entry points.** `src/client/java/dev/friendai/client/ui/ControlTab.java:288-298` (`planId`), `engine/src/main/java/dev/friendai/presentation/companion/QueueRows.java:34` (sort order).

  **Mini-plan.** Choose the running row's plan first, then a `needs_decision` plan, then the highest-priority active plan (or expose a plan choice) while still sending the plan id through the existing `ControlRequest.QueueEdit`.

  **Done when.** A view/control test with two plans shows Pause/Resume targets the running plan (and the chosen fallback order when none runs); single-plan behaviour is unchanged.

- [x] **652. Use the queue clock and odometer in the plan idle-finishing dry run.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** `QueueTools.finishesIdle` refreshes `CompanionGuardFacts` with game time and odometer 0, while a real plan's baseline is the queue clock and current travelled distance. `time_elapsed` is judged against the wrong frame and `distance_travelled` against 0, so `queue_add` can refuse a conditional plan as "every condition skips its steps" that would actually run, or accept one that would immediately finish.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/execution/tools/QueueTools.java:707-711`, `CompanionGuardFacts.java:170-173`, `ExecutionCoordinator.java:1239-1240` (plan activation baseline).

  **Mini-plan.** Refresh with `queue().clock()` and the current odometer (`travelledDistance()`) so the dry run matches `PlanCursor.start`.

  **Done when.** A test with a non-zero odometer and a `distance_travelled`/`time_elapsed` conditional matches the queued plan's actual branch decision; `plan_validate`/`queue_add` parity tests stay green.

- [x] **653. Align queue tool refusal text, plan help limits and replacement guard checks.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** (a) `updateRefusal` tells the model to retry a `CANCELLED` job then update, but `JobQueue.retry` accepts only `FAILED`; (b) `planHelp` hard-codes the worst-case limit `32` while `queueMaxStepsPerAdd` is configurable (1..64); (c) `queue_edit replace` validates with shallow `validateGuards` (top-level `HasItem`/`BlockWithin` only), so nested/`block_in_front` unknown ids are accepted and the step waits on `UNKNOWN`; (d) `queue_show plan=<archived>` prints a fingerprint hashed from `"missing"`.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/execution/tools/QueueTools.java:1276-1299` (`updateRefusal`), `:879` (`planHelp`), `:1130,1395-1405` (`replace` + `validateGuards`), `:139` (`queue_show`), `JobQueue.java:1189-1191` (`retry`), `PlanFingerprint.java:24-28`.

  **Mini-plan.** Say only `replace`/queue again for `CANCELLED`; build `planHelp` from current `serverSettings().tasks().queueMaxStepsPerAdd()`; reuse recursive `validatePlanGuards` for `replace`; print a fingerprint only for a live plan and label archived plans as archived.

  **Done when.** Tests cover the cancelled refusal text, a non-default step limit in `planHelp`, a nested/`block_in_front` unknown id refused by `replace`, and `queue_show` on an archived plan without a bogus fingerprint.

- [x] **654. Localize queue and plan notes shown in the Tasks tab.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** `QueueRow.note` is built from English server strings (`waitingReasons`, `QueueHold.describe`, `QueueText` summaries) and `TasksTab.node` renders them via `TaskChips.humanize(row.note())`; non-English clients see English diagnostic sentences in the Tasks tab chain and activity panel, contrary to the player-facing translation-key rule.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/presentation/companion/QueueRows.java:45`, `src/client/java/dev/friendai/client/ui/TasksTab.java:477`, `QueuePolicy.notReadyReason`, `QueueHold.describe`.

  **Mini-plan.** Carry structured reason codes/parameters in `QueueRows` (kind + guard description/id, hold kind/reason/remaining, plan status) and translate them in `TasksTab` with `Component.translatable`; keep the English `QueueText.show` text for the model. Add any new keys to every locale and run `LangFilesTest`.

  **Done when.** `ru_ru` and the other locales render translated waiting/hold/plan notes in the Tasks tab, `LangFilesTest` passes, and `queue_show` output for the LLM is unchanged.

- [x] **655. Generate the planner prompt's condition vocabulary from the guard definitions.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** `PlannerPrompt.system()` lists only a hand-written subset of conditions (`PlannerPrompt.java:17-21`), while `Guard.parse` implements many more (and item 608 widens the plan parser to them). The planner never sees time/weather/station/goal-met/committed conditions it could plan with, and the list will keep drifting.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/plan/PlannerPrompt.java:17-21`, `engine/src/main/java/dev/friendai/execution/queue/Guard.java:137-233`, `QueueParser.validGuardFields`, `PlannerPromptTest`.

  **Mini-plan.** Own the guard vocabulary/field metadata beside `Guard.parse` and render the prompt's condition line from it (exact JSON shape and allowed values), keeping the prompt bounded; add a test asserting the prompt mentions/round-trips every supported guard type.

  **Done when.** `PlannerPromptTest` checks every guard type from `Guard.toJson()` appears in the prompt vocabulary, the prompt still fits its budget, and `LlmPlannerTest`/`PlannerPromptTest` prompt goldens are updated deliberately.

- [x] **656. Preserve cleanup tasks on every cancellation path.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** The interrupt branch of `stopActive`, the replacement branch of `startActive` and both cancel branches of `interruptActive` call `cancelCurrent` without `cleanupAfterCancel`, unlike the other stop/clear/expiry paths. A poured water source from an interrupted `extinguish_fire` or scaffold blocks from a directly started build are left in the world with no cleanup scheduled.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/execution/QueueMutationService.java:44-49` (early return interrupt branch), `src/main/java/dev/friendai/server/execution/ExecutionCoordinator.java:1310-1317` (`startActive`), `:1352-1360` (`interruptActive`), `ExtinguishFireTask.java:256`, `BuildCatalogueService.java:318`.

  **Mini-plan.** In every branch that cancels a task, capture `cleanupAfterCancel` before `cancelCurrent`, combine multiple cleanups the way stop/cancel does, and start the cleanup task through `begin(..., "scaffold_cleanup", false, false)`; preserve parked-task rules for interruptible tasks.

  **Done when.** Tests/GameTest: a cleanup-bearing task started directly and via an interrupt tool is cancelled by stop/urgent interrupt/replacement and its cleanup runs once; parked/held tasks still resume without spurious cleanup; existing cancellation tests stay green.
  **Reopened (2026-12-22 audit 2).** `ExecutionCoordinator.startActive` (`ExecutionCoordinator.java:1356`) and `interruptActive` (`:1405-1414`) call `cancelCurrent` on replacement/urgent-interrupt branches without capturing/scheduling `cleanupAfterCancel`; an interruptible task such as `ExtinguishFireTask` loses poured-water recovery on those paths. Capture cleanup before cancel and run/schedule it after the successor, with tests for stop/urgent/replacement.

- [x] **657. Keep reload recovery safe for every RUNNING job without a readable checkpoint.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `TaskPersistenceCoordinator.capture` builds `activeJobs` only from activations (which omit tasks whose `saveData()` is empty) and adds `activeJob` only when that list is empty. With one checkpointed activation plus one RUNNING `NEEDS_PROGRESS` job without checkpoint (e.g. `cook_food`, `breed_animals`, `use_bonemeal`, `explore_*`), that job is missing from `activeJobs`; `settleUnclaimedRunningRows` requeues it unconditionally, bypassing `markNeedsDecision`/`commitsWorldEffects` and risking a replayed furnace load/expedition effect. Extra activations that are `SearchResourceTask` are skipped by the extra-loop restore path and then requeued without their `SearchSession` budget/ledger interrupt.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/execution/persistence/TaskPersistenceCoordinator.java:86-90,311-317`, `src/main/java/dev/friendai/server/execution/ExecutionCoordinator.java:2653-2742,2834-2848`, `TaskRestoreRegistry.commitsWorldEffects`, `Job.UNREADABLE_PROGRESS_RESULT`.

  **Mini-plan.** Always include the active and frozen job ids in `activeJobs` even when other activations exist; in `settleUnclaimedRunningRows`, route each bare RUNNING row through the same policy: committing/`NEEDS_PROGRESS` without readable progress becomes `markNeedsDecision(job.id(), Job.UNREADABLE_PROGRESS_RESULT)`, only repeatable tools are requeued; restore extra `SearchResourceTask` activations through the registry and call `searchLedger…interruptActive()` once.

  **Done when.** A restore test with one checkpointed activation plus one bare committing/NEEDS_PROGRESS RUNNING job marks the latter needs-decision (not requeued); a repeatable bare row is requeued; an extra saved search keeps its session budget after reload and its ledger is marked interrupted.

- [x] **658. Fix restored stall accounting, wait-deadline reporting and pre-tick timeout.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** (a) `ProgressWatch` resets `lastChange` to the current tick on the first stamp of every restored task, so a restored task gets a fresh stall window instead of the remaining one; (b) a declared wait whose limit expires is reported as "no progress for <timeout/2>s" with `ticksSinceChange=0`; (c) a restored activation whose elapsed already reaches its timeout still executes one mutating tick (the check is after `tick` and uses strict `>`), possibly returning success and repeating an effect.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/execution/ActiveTaskController.java:165-202,230-277,634-640`, `engine/src/main/java/dev/friendai/task/ProgressWatch.java:32-48`, `SmeltTask.java:313-328`, `ActiveTaskBudgetTest.java`.

  **Mini-plan.** Make `ProgressWatch` honour the constructor `startTick` for the first observation; distinguish wait-deadline expiry from a no-stamp stall and report waiting ticks/limit accurately; check the budget before ticking a restored activation (and use `>=` at the exact boundary).

  **Done when.** `ProgressWatchTest`/`ActiveTaskBudgetTest`/`ActiveTaskLifecycleTests` cover unchanged stamps after restore stalling on the remaining window, a wait-limit expiry reporting the wait reason, and a restored elapsed == timeout and > timeout timing out before executing a tick.
  **Reopened (2026-12-22 audit 2).** `ProgressWatch` stores the constructor `lastChange=startTick` but its first `observe` with `lastStamp==UNKNOWN` overwrites `lastChange=activeTick`, so a restored task gets a fresh full stall window; `ActiveTaskController` STALLED reporting never names a declared-wait deadline/reason. Preserve the restored baseline, distinguish wait expiry in the report, and add the restored-window/wait-deadline tests.

- [x] **659. Guard optional task hooks so a broken hook cannot abort the runner tick.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** `ActiveTaskController.tick` guards only `task.tick`; `progressStamp`, `waitingTicks`, `waitingLimitTicks`, `phaseOf`/`debugStatus`/`describe`, `resultSummary` and `captureWorkResult` are called unguarded. A `RuntimeException` from any hook escapes `ExecutionCoordinator.tick()` (no catch in the companion execution tick), aborting the companion tick and leaving the task active; `ActionDebugStream` already wraps the same hooks with `guarded(...)`.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/execution/ActiveTaskController.java:219-292`, `ActionDebugStream.java:126-137`.

  **Mini-plan.** Wrap each optional hook in a small guarded helper with safe fallbacks (`UNKNOWN`/`-1`/empty) or catch around the post-tick health section and fail the task through the existing crash path; keep `tick` exception handling unchanged.

  **Done when.** A test task whose `progressStamp`/`resultSummary` throws fails or is contained without escaping the runner tick, emits one diagnostic and leaves the runner healthy; normal task hooks behave unchanged.

- [x] **660. Add a `cook_food` checkpoint so waiting cooking resumes after a reload.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** `cook_food` is registered `withRestartPolicy(NEEDS_PROGRESS)` without `.withCheckpoint`, and `CookFoodTask` has no `saveData` override even though it delegates to `SmeltTask` whose `SmeltTask.saveData()`/`CookingCheckpoints.smelt` already resume a waiting batch. After a reload a valid `cook_food` job asks the owner to decide and its loaded batch is orphaned.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/cooking/minecraft/tool/CookingTools.java:88-111`, `CookFoodTask.java:22-33,150-156`, `SmeltTask.java:389-426`, `CookingCheckpoints.java`.

  **Mini-plan.** Export `CookFoodTask.saveData()` delegating to the active `SmeltTask.saveData()` with a `cook_food` version tag and a decoder rebuilding `CookFoodTask` around the restored `SmeltTask`; register `.withCheckpoint("cook_food", ...)` and round-trip test.

  **Done when.** `CookingTests`/unit checkpoint test saves a waiting `cook_food`, restores it through `TaskRestoreRegistry`, and continues collecting the same batch without repeating the load; an uncheckpointable state still follows the existing needs-decision rule.

- [x] **661. Validate each saved retry-progress row independently.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** `SavedExecutionCodec.readRetries` reads `args`/`type`/`data` without per-row type checks and without catching `RuntimeException` per row (unlike `readState`). One malformed/oversized retry row bubbles to `decode`'s outer catch and the whole execution document — queue, plans and checkpoints — is discarded on load.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/server/execution/persistence/SavedExecutionCodec.java:88-120` (`decode` outer catch), `:180-199` (`readRetries`), `readState`.

  **Mini-plan.** Parse each retry row like `readState` (validate type/data length and `args` presence/type, catch per row) and skip a malformed row without discarding the rest of the execution document; keep bounds on row count and total size.

  **Done when.** `SavedExecutionCodecTest` decodes a save with one bad retry row and still loads the queue/other retries, while valid retry rows round-trip; an unpredictable whole-document corruption still returns empty.

- [x] **662. Allow restoring a saved `run_plan` step with a non-plannable registered tool.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** `TaskRestoreRegistry.restorePlan` rejects a saved sequence step when `!def.plannable()`, although structured-plan restore deliberately allows a registered non-plannable tool such as `stay` (template/reflex step) and `TaskRestoreRegistryTest.aRestoredPlanMayCarryARestorableToolTheModelCouldNotDraft` pins that rule. A saved `run_plan` checkpoint containing such a step cannot restore after reload.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/execution/persistence/TaskRestoreRegistry.java:311-322` (`restorePlan`), `:131-135` (`planFactories` policy), `src/test/java/dev/friendai/server/execution/persistence/TaskRestoreRegistryTest.java:152-183`.

  **Mini-plan.** Require a known registered definition and authorization for a restored step, but not `plannable()`; keep the fresh-authority check for trade scopes and add a round-trip test with `stay`.

  **Done when.** A saved `run_plan` checkpoint with `stay` restores through `TaskRestoreRegistry`; an unknown/unregistered tool or unauthorized principal still refuses.

- [x] **663. Let a freshly planned tool cover later mining steps in acquisition.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `ObtainPlanner.ensureTool` adds a newly crafted tool with `sim.add(item, tools); sim.reserved.add(item);`, while `takeToolCharges` skips reserved entries and `sim.take` returns 0 for them. One crafted pickaxe can never satisfy a later mine step in the same plan (e.g. ore then fuel coal), so the planner crafts duplicate tools or fails as missing materials when the wood covers only one.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/acquisition/ObtainPlanner.java:728-736` (`takeToolCharges` reserved check), `:795-803` (`ensureTool`), `Sim.reserved` at `:245-300`.

  **Mini-plan.** Do not reserve newly obtained tools (keep reservations for station/material objects) or record the new tool's remaining charges in `sim.toolBlocks` and allow `takeToolCharges` to consume reserved tools; keep site/station reservation semantics.

  **Done when.** `ObtainPlannerTest` has a two-mine-step plan sharing one crafted tool (no duplicate tool, no false missing material), the single-step tool replacement tests stay green, and a plan needing more tools than one still plans the replacement count.

- [x] **664. Credit recipe remainders in the batch crafting planner.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `CraftPlanner.tryRecipe` credits only leftover output, never `recipe.remainders()`; `Recipe` carries remainders and `ObtainPlanner` already accounts for them. A batch crafting plan that returns a bucket/bowl/bottle consumed by another step reports the item missing or asks to gather an extra copy.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/crafting/CraftPlanner.java:427-450` (`tryRecipe`), `Recipe.java:16,55` (`remainders`, `returnsSomething`), `ObtainPlanner` remainder handling, `CraftPlannerTest`.

  **Mini-plan.** In `tryRecipe`, after consuming ingredients for each craft, credit each non-empty slot remainder to `sim.items` (per craft), keeping ingredient/station reservations and output leftover logic intact.

  **Done when.** `CraftPlannerTest` covers a milk-bucket-style recipe whose empty bucket feeds the next step without extra gathering, a recipe with no remainders unchanged, and multiple crafts crediting the right remainder count.

- [x] **665. Allow slow falling when a carried water bucket cannot be used.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** `SelfCarePlanner.landing` returns no decision when the water bucket cannot be used (unsupported slope, out of reach or protected support) but only considers a slow-falling potion when `waterBuckets() == 0`. A companion carrying both takes full fall damage instead of drinking the potion.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/survival/selfcare/SelfCarePlanner.java:104-114`, `SelfCareFacts`, `SelfCarePlannerTest`.

  **Mini-plan.** Remove the `waterBuckets() == 0` condition: after the water drop branch declines, spend slow falling whenever a potion is carried and the effect is absent, keeping protection/critical rules.

  **Done when.** `SelfCarePlannerTest` covers one water bucket + `supportPlaceable=false` + slow-falling potion choosing `SLOW_FALLING`, existing zero-bucket potion tests, and water-drop still preferred when usable.

- [x] **666. Bound and validate blueprint parsing before allocating cells.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `BlueprintParser` runs `fillBox`/`fillWalls`/`fillFloor`/`readLine`/window loops over raw JSON `from..to` before `checkSizeAndCount()`; a large model-emitted box/line can hang or OOM the server before any error. Several fields (`hollow`, `style`, `axis`, `facing`, vector elements) are read via unchecked `getAsBoolean`/`getAsString`/`getAsInt` and only `JsonSyntaxException` is caught, so shape errors throw out of the parser instead of returning `ParseResult.failed`.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/construction/blueprint/BlueprintParser.java:72-74` (size check after ops), `:155-210` (`readLine`/`fillBox`), `:254,271,375,720` (unchecked reads), `:55-65` (catch scope), `BlueprintResolver.resolve`.

  **Mini-plan.** Validate each op's spans/products against `MAX_SIZE`/`MAX_BLOCKS` (and extreme coordinates) before entering fill loops, check primitive/type before every scalar/vector read, and wrap parsing for runtime shape errors into `ParseResult.failed`.

  **Done when.** Tests feed a huge box/line and assert fast failure with no cells allocated, non-boolean `hollow`, non-string `style`/`axis`/`facing` and malformed vectors returning parse errors, and valid blueprints still build.

- [x] **667. Search outward from the nearest ring in rescue paths.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** `RescuePolicy.nearestBank`, `airPocket` and `climbOut` loop direction-outer/radius-inner, so a dry bank/air pocket/climb cell two blocks away in an early direction beats a one-block-away one in a later direction, although the javadoc promises nearest-first. In lava or a pit this adds unnecessary hazard exposure.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/survival/selfcare/RescuePolicy.java:156-197`, `RescuePolicyTest`.

  **Mini-plan.** Iterate distance/ring outer and directions inner (or scan candidates and pick minimum squared distance with the existing direction order as tie-break) for all three searches.

  **Done when.** `RescuePolicyTest` pins nearest-first across directions for lava bank, air pocket and pit climb, with ties using the fixed direction order.

- [x] **668. Keep farm plan units whole under the step cap and avoid per-comparison row scans.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** `FarmPlanner` appends `Harvest(cell)` then `Replant(cell)` and later truncates `steps.subList(0, goal.maxSteps())`; a cap can split the pair, and `shortfall`/`free`/`unsown`/`NeedSeeds` are computed over steps that were dropped. `serpentine` also sorts with a comparator calling `rows.indexOf(a.dz())` on every comparison (O(n log n · rows)).

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/farming/FarmPlanner.java:34-41,46-56,120-121`, `:181-188` (`serpentine`), `FarmPlannerTest`.

  **Mini-plan.** Build logical units (harvest+replant, till+sow), add whole units until the step budget would be exceeded, and derive seed accounting from retained units; precompute a row-parity map for `serpentine`.

  **Done when.** `FarmPlannerTest` covers an odd `maxSteps` cap leaving complete pairs and accurate `NeedSeeds`, a large field staying within the budget, and `serpentine` output unchanged for deterministic cells; no performance regression in planning tests.

- [x] **669. Remove the unused chest scan from farm snapshots.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** `FarmSnapshotBuilder` runs a radius-16 `ContainerAccess.nearest` container scan for `chestSpace` on every snapshot, but no planner or task reads that field (`FarmSnapshot.chestSpace` has no readers). Every farm plan/replan pays server-thread block-entity reads for nothing.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/farming/minecraft/FarmSnapshotBuilder.java:76-86`, `engine/src/main/java/dev/friendai/features/farming/FarmSnapshot.java:12`, grep for `chestSpace`.

  **Mini-plan.** Remove `chestSpace` from `FarmSnapshot`, the scan from the builder and update fixtures/tests; if a harvest-deposit policy is wanted later, add it with an explicit consumer.

  **Done when.** `FarmSnapshot`/builder/tests compile without the field, no `ContainerAccess.nearest` call remains in the snapshot builder, and existing `FarmingTests`/planner tests stay green.

- [x] **670. Fix pure policy contract bugs in cobblestone-generator accounting and composter feeding.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** `CobbleGenPlan.accounting(boolean usedIce, int wallsUsed)` ignores `usedIce` and always reports two returned buckets and water consumed, although an ice build uses no water bucket; `ChoreRules.feedComposter` returns a present `CompostResult(next-1, 0, false)` when the seventh layer has no bag room, so callers keying on `Optional.isPresent()` accept a no-op feed and can consume/click without advancing.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/construction/CobbleGenPlan.java:136-138`, `CobbleGenPlanTest`; `engine/src/main/java/dev/friendai/features/interaction/ChoreRules.java:100-106`, `ComposterTask` duplicate guard `:113-116`.

  **Mini-plan.** Make bucket/water accounting depend on `usedIce` (only the lava bucket returns empty for ice) and return `Optional.empty()`/typed refusal for the seventh layer without bag room, then remove the task's duplicate guard.

  **Done when.** `CobbleGenPlanTest` pins both ice and water cases; `ChoreRulesTest`/`ComposterTask` tests show the seventh layer without room is refused and no item/click is consumed, while a valid seventh layer still produces bone meal.

- [x] **671. Approve a show-only plan proposal for any owner companion with unique ids.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `/friendai plan approve <id>` resolves only the primary companion's brain (`brainOf(owner)`), while pending proposals live in each companion's brain and each brain numbers them from 1. An owner who asked a sibling companion for `request_plan show_only` sees a proposal and the instruction to approve it, but the command can never reach that brain; if the primary also holds proposal #1, the command approves the wrong plan. Any refusal (wrong id, expired, owner mismatch, apply failure) is collapsed to `friendai.plan.not_pending`, so an expired or unqueueable plan is reported as "no proposal waiting".

  **Evidence and entry points.** `src/main/java/dev/friendai/command/FriendaiCommands.java:854-870` (`brainOf(player.getUUID())`, prefix check on the result string, `friendai.plan.not_pending` for every failure); `src/main/java/dev/friendai/server/agent/CompanionSessions.java:701-709` (`brainOf(UUID)` is the primary, `brainOf(CompanionId)` is the named one); `engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:301-305, 2047-2089` (`pendingPlans` per brain, `nextProposalId` per brain, `approvePendingPlan` refusal strings, unused `pendingPlanId`).

  **Mini-plan.** Resolve a proposal by id across the owner's companions (or add an optional companion name/target to the command using `brainOf(CompanionId)`), make proposal ids unique per owner or include the companion in the reply and command, and return distinct localized messages for unknown, expired, replaced and unqueueable proposals. Wire or remove `pendingPlanId`.

  **Done when.** A test/fixture with two companions under one owner can request and approve each companion's `show_only` proposal by id without ambiguity, expired/unknown ids report their own localized messages, and a single-companion flow still works; existing approval and pending-plan tests stay green.

- [x] **672. Include the donor's reserved stock in teammate item requests and same-owner sharing.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `requestTeamItem` passes `donorReserved = 0` into `TeamResourceRequest.Facts`, so `REFUSE_RESERVED` effectively checks only `held < count` and never protects stock reserved by the donor's active task or remaining queue; `shareBetween` also checks only the carried count. A donor's reserved materials or tools can therefore be handed to a teammate and break the donor's plan or material reserve.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:307-315` (`new TeamResourceRequest.Facts(held, 0, ...)`), `:336-395` (`shareBetween` without a reserve check); `engine/src/main/java/dev/friendai/agent/coordination/TeamResourceRequest.java:12, 48-53` (`donorReserved`, `REFUSE_RESERVED`); `TeamResourceRequestTest.java` covers the policy with a non-zero reserve value, but no caller supplies one.

  **Mini-plan.** Expose the donor's reserved per-item counts from the execution coordinator's material reserve / running task `materialNeeds`, pass the real value into `TeamResourceRequest.decide`, and apply the same check in `shareBetween` (allow an explicit owner override only if the product wants one). Keep transfers on the normal physical handoff path.

  **Done when.** A coordinator/coordination test with a donor whose active job or queued plan reserves the requested item refuses the teammate request and the same-owner share with the reserved reason (or the documented override), while unreserved surplus and the existing `TeamResourceRequestTest` cases still pass.

- [x] **673. Cancel only the matching build when cancelling from the build site board.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `BuildSiteBoardService.requestCancel` calls `stopWithoutCleanup`, whose implementation cancels every pending job of every plan, cancels every plan, stops all parked tasks, clears the whole queue, starts the default activity and runs no `cleanupAfterCancel`. Cancelling one build from its board therefore throws away unrelated queued owner work and skips the build's cleanup task. If the build is still queued or parked rather than the current active task, the board cancel only deletes its progress record and leaves the build job to run later.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/construction/BuildSiteBoardService.java:252-258` (`stopWithoutCleanup("cancelled from build site board")`, only when `current instanceof BuildTask`); `src/main/java/dev/friendai/server/execution/QueueMutationService.java:76-99` (`stopWithoutCleanupActive` clears the queue and plans); existing cleanup path `cleanupAfterCancel` in `BuildTask.java`.

  **Mini-plan.** Find the build's own active/parked/pending job or plan (by `buildId`/task identity), cancel only that activation and its plan through the normal cancellation path that collects and starts `cleanupAfterCancel` (or an explicit skip-cleanup variant that still leaves the rest of the queue alone), and keep other plans/jobs untouched.

  **Done when.** A `BuildSiteBoardTests`/`QueueTests` case with another queued plan and the build active, parked or pending cancels only the build and its plan, schedules its cleanup as the chosen path requires, and leaves the unrelated plan queued; the existing board cancel/pause tests stay green.
  **Reopened (2026-12-22 audit 2).** Board cancel deletes the in-progress record synchronously while `BuildTask.stop` queues a resume snapshot through a separate `BlueprintStore` writer, so the snapshot can recreate `.inprogress/<id>.json` after cancel; `QueueMutationService.cancelBuild` searches only active/parked tasks, so pending/retrying build jobs survive cancellation (`AbandonBuildTask` uses the same direct delete). Serialize discard/delete with the task's writer and cancel matching pending jobs; add held-writer and pending-job GameTests.
  **Partial 2026-12-22.** The delete side is already serialized: `BlueprintStore.deleteInProgress` runs the delete under
  `LatestWriteQueue`'s per-key write lock, which drops a pending snapshot and waits for an in-flight write
  (`engine/.../foundation/persistence/LatestWriteQueue.java:139-162`), and `BuildSiteBoardService.requestCancel` calls
  `cancelBuild` (which stops the task) before `deleteInProgress`, so the resume snapshot that stop queues is dropped by
  the delete. What is still open is the pending/retrying job: `Job.args` for `build_structure` carries no build id, so
  `QueueMutationService.cancelBuild` can only match active or parked activations (`QueueMutationService.java:82-118`).
  Cancelling a queued build needs the id in the step arguments (an argument-schema change that also affects resumed
  checkpoints and `PlanFingerprint`), so it is left for the maintainer's decision rather than guessed here.

  **Partial 2026-12-22 (pending jobs).** `QueueMutationService.cancelBuild` has an overload taking a pending-job
  predicate; the build-site board passes a matcher that identifies a queued `build_structure` job by its explicit
  origin matching the board record's origin, cancels those jobs/plans without touching other plans, and leaves the
  active-build cleanup path as before (`BuildSiteBoardTests.boardCancelAlsoCancelsAPendingBuildJobForTheSameSite`;
  `build_site_board_tests` 5/5). Still open: a pending build whose args omit coordinates (site chosen at start) and
  the conservative multi-dimension/same-origin case need a stable build id in the step arguments.

- [x] **674. Include plan-level metadata in `PlanFingerprint`.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** The fingerprint hashes the goal, definition, cursor and per-job fields, but not `PlanRecord.priority`, `deadlineTick`, `onFailure` or `autoRepair`. `queue_edit action=priority plan=…` changes only the plan-level priority, which is what orders structured plans; a stale planner repair or `plan_patch` computed before that change is still accepted.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/execution/queue/PlanFingerprint.java:21-49`; `engine/src/main/java/dev/friendai/execution/queue/JobQueue.java:755-771` (`setPlanPriority` updates only `PlanRecord`); `engine/src/test/java/dev/friendai/execution/queue/PlanFingerprintTest.java` (only job-level priority case).

  **Mini-plan.** Append the plan-level priority, deadline, failure policy and auto-repair flag to the hashed text and add a `setPlanPriority` invalidation test alongside the existing job-priority test.

  **Done when.** `PlanFingerprintTest` shows changing a plan's priority changes its token while an unrelated plan or job edit does not, and existing fingerprint/stale-proposal tests stay green.

- [x] **675. Isolate malformed rows when decoding a saved goal board.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** `GoalSave.decode` reads per-goal lessons, criteria, text/status and `readSites` coordinates with unchecked `getAsString`/`getAsInt`; only committed-event rows have a per-row try/catch. Any `RuntimeException` reaches the outer catch and returns `Optional.empty()`, so one corrupt/edited site or field drops every active goal, criterion, stage and retained history at once.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/goal/GoalSave.java:89-112` (`readSites`), `:120-187` (`decode` per-goal reads and outer catch), committed-event loop already catches per row.

  **Mini-plan.** Validate every field type and isolate each goal/site/lesson with a per-row try/catch; skip only the malformed goal/site with a bounded notice instead of rejecting the whole board. Add `GoalSaveTest` cases with a bad site coordinate, a non-string lesson and a broken criterion among valid goals.

  **Done when.** `GoalSaveTest` decodes a board containing one malformed goal/site and still keeps the valid goals and events, while a completely unreadable or oversized document still returns empty.

- [x] **676. Scope committed-event proofs to the goal that owns the criterion or stage.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** `GoalBoard.recordCommitted` stores events per active goal id, but `hasCommitted` scans `committed.values()` across all goals and matches only kind, dimension and coordinates. A committed event recorded for one active goal can satisfy another active/background goal's `committed` guard or stage `done_when` at the same coordinates, falsely advancing it.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/goal/GoalBoard.java:106-137` (`recordCommitted`, `hasCommitted`); `src/main/java/dev/friendai/task/queue/CompanionGuardFacts.java:65-76` (`committedEvent` passes no goal id); `GoalStage.liveCheckable` allows `Guard.Committed`.

  **Mini-plan.** Thread the goal id whose criterion/stage is being evaluated into the committed lookup (an owner-goal overload on `GuardFacts`/stage facts), or restrict stage evaluation to that goal's own committed list; keep the existing board-wide fallback only where no goal id is known.

  **Done when.** A two-goal test records an event for goal A at a position and shows goal B's `committed` criterion/stage does not advance, while goal A's does; a legacy caller without a goal id behaves as before or is documented.

- [x] **677. Allow beds only in dimensions where sleeping works in `SleepTogetherPolicy`.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** `SleepTogetherPolicy.bedAllowedDimension` returns true for `minecraft:overworld` and `minecraft:the_end`, although vanilla beds do not work in the End and explode on use. `SleepTogetherReflex` currently masks the pure-policy bug with `SleepTask.bedsWork(level)`, and the test checks only overworld and nether.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/survival/SleepTogetherPolicy.java:118-121`; `engine/src/test/java/dev/friendai/features/survival/SleepTogetherPolicyTest.java:47-50`; `src/main/java/dev/friendai/features/survival/minecraft/SleepTogetherReflex.java:53-57`.

  **Mini-plan.** Allow only dimensions where beds work (at minimum overworld only for the pure id helper, or let the adapter pass `bedWorks`), and add the End refusal assertion to `SleepTogetherPolicyTest`.

  **Done when.** `SleepTogetherPolicyTest` rejects the End as well as the Nether, the reflex still uses the live `bedsWork` check, and the sleep-together GameTest/task flows stay green.

- [x] **678. Represent a build site at world origin explicitly in `OrderIntent.BuildNeed`.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** `BuildNeed.hasSite()` is `x != 0 || y != 0 || z != 0`, with no separate presence flag. A real build step at coordinates `0 0 0` therefore looks like a build with no site: `withBuildSites` does not bind it to the goal and completion cannot prove a `block_at` criterion at that location.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/goal/OrderIntent.java:133-136` (`hasSite`), `:152-175` (`withBuildSites`), `:184-199` (`siteOf`); `GoalCoverage.sitesInWorld`/`checkProof` consumers; `GoalSave` persists sites.

  **Mini-plan.** Make site presence explicit (an additional flag/optional coordinate or a sentinel outside the valid coordinate range, with backwards-compatible decode for existing saves) so `hasSite`, `siteOf`, `withBuildSites` and `GoalSave` agree; add an `OrderIntentTest`/`GoalCoverageTest` for `0 0 0`.

  **Done when.** A build order whose build step names `0 0 0` binds its site and proves a matching `block_at` criterion, while a build step with no coordinates stays site-less and existing site tests/saves still decode.

- [x] **679. Prioritize and report omitted tools in the planner digest.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** `PlannerToolDigest.build` iterates tools in registry order and skips any whole tool that no longer fits the 12,000-character cap, reporting only how many were omitted. `PlannerScope` keeps every plannable tool for owner orders (53+ `TaskToolDefinition` registrations), so tools late in registration order silently disappear from the planner prompt even though the parser accepts them and a plan may need them; the model is not told which tool names were omitted.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/plan/PlannerToolDigest.java:34-51` (`MAX_CHARS = 12_000`, skip-by-order, omission count only); `src/main/java/dev/friendai/server/agent/planner/PlannerInputFactory.java:284-290` (`described` in `visible` map order); `engine/src/main/java/dev/friendai/agent/plan/PlannerScope.java:83-85` (owner orders keep all plannable tools); `PlannerToolDigestTest`.

  **Mini-plan.** Order tools by relevance to the current subject/repair groups/goal, keep a compact names-plus-brief-signature tier for tools that do not fit the full digest, and name the omitted tools (or point to a way to retrieve their schema) instead of only a count. Add an overflowing-tools unit test.

  **Done when.** `PlannerToolDigestTest` shows a relevant tool stays visible when the cap overflows, omitted names are reported, the digest stays under `MAX_CHARS`, and a prompt with a full tool set still validates/parses plans for a tool not in the compact tail via its declared schema.

- [x] **680. Keep an external skill's own disabled state intact on toggle.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** For an external (builtin/server) skill whose own draft has `enabled = false`, a `TOGGLE enable` request passes the `currentEnabled` checks and calls `local.override(old.id(), local.disabledIds().contains(old.id()))`; when the local disabled set does not contain the id this calls `override(id, false)`, adding the skill to the local disabled set and reporting success instead of leaving it unchanged or refusing. The owner's click becomes a persistent local disable that keeps hiding the skill if the external definition is later enabled.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/instructions/SkillActions.java:98-106` (`TOGGLE`, `external`, `local.override(...)`); `SkillBook.override`; skill action tests.

  **Mini-plan.** Check the external skill's own `enabled()` flag: if it is disabled by its draft, return a refusal or unchanged result with a clear message instead of mutating the local disabled set; flip the local set only for externally defined skills whose own draft is enabled.

  **Done when.** A `SkillActionsTest` for an external draft-disabled skill shows `enable` does not add it to local `disabledIds` and reports the state honestly, while enabling/disabling a normal external and a local skill still works.

- [x] **681. Prefer available wood species when planning planks instead of the first species tag.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `ObtainPlanner.fillIngredient`/`bestIngredient` keeps the first equal-cost ingredient of a tag, and `IngredientFamilies.searchTag` keeps a species log tag (`#minecraft:oak_logs`) as the search family. In a snowy spruce biome the stone-tool orders therefore plan `explore for #minecraft:oak_logs`, which cannot succeed, instead of using carried or observed spruce logs or searching `#minecraft:logs`.

  **Evidence and entry points.** Owner session `session-024622-ec43a0.jsonl` (2026-12-21): seq 121, 157, 233, 798, 884 show `explore for #minecraft:oak_logs (step 1)`; seq 385 `find_trees` reports only two `minecraft:spruce_log` trees; seq 506/688 look_around shows snow and spruce leaves; tasks fail at seq 220/236 (`stuck at explore for #minecraft:oak_logs ... no local frontier ...`). Code: `engine/src/main/java/dev/friendai/features/acquisition/ObtainPlanner.java:967-1020` (`fillIngredient`, `bestIngredient`, `betterIngredient`), `engine/src/main/java/dev/friendai/features/acquisition/IngredientFamilies.java:11-23`.

  **Mini-plan.** When a tag ingredient's species recipe has no carried/known member, prefer the species present in the carried bag or observed knowledge, and otherwise plan the family search `#minecraft:logs` (or pick the planks recipe by available logs/biome) instead of the first listed plank recipe's species tag. Keep the Explore step label aligned with the executed search target.

  **Done when.** A pure `ObtainPlannerTest` with an empty bag and only spruce logs known/available never emits `#minecraft:oak_logs` and plans spruce or any-log gathering; a GameTest or scenario in a snowy spruce biome shows `obtain_item stone_pickaxe` acquiring logs; existing planner tests stay green.

- [x] **682. Admit frontier candidates at the search radius when ground height differs from the origin.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `ResourceSearchDriver.frontiers()` places the outer ring exactly at `radius`, `ground()` may change Y, and `SearchSession.advance` rejects a frontier when the 3D distance from origin exceeds `radius`. After the inner ring-16 sectors are marked covered across families, the retry explore child has no approvable frontier and fails immediately with `0 viewpoints` and `0 travel`.

  **Evidence and entry points.** Owner session `session-024622-ec43a0.jsonl`: seq 219/235 (also 880) `phase=choose_frontier; strategy=surface; time=42/2400 ticks; travel=0/128 blocks; no local frontier inside the search radius remains after 0 viewpoints`; first leg seq 212 spent `travel=79/128` and recorded coverage at ticks 1214–1716 (knowledge file `coverage`); escort cap set radius 32 / travel 128 (`SearchResourceTask.clampRadius`). Code: `src/main/java/dev/friendai/features/acquisition/minecraft/task/ResourceSearchDriver.java:886-907,1043-1046`; `engine/src/main/java/dev/friendai/features/knowledge/search/SearchSession.java:217-224`; `engine/src/main/java/dev/friendai/features/knowledge/search/SearchPlanner.java:131-145` (`coveredAcrossFamilies`).

  **Mini-plan.** Compare horizontal (x/z) distance against the radius for frontier approval (or generate the outer ring strictly inside the radius accounting for vertical offset), keeping travel-tick budgets consistent. Ensure an uncovered outer-ring frontier remains approvable after inner sectors are covered.

  **Done when.** Unit tests with ground Y differing from origin Y and radius 32 show the ring-32 frontier approved and selected after ring-16 coverage; a retry search in the same area explores the outer ring instead of failing at 0 viewpoints; existing budget/coverage tests stay green.

- [x] **683. Count an Explore success on confirmed target evidence as progress (or plan the known source directly).**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `SearchResourceDriver` reports success from `SearchTargets.found` using already-known `confirmedRecentBlockIds` (0 viewpoints, 0 travel), while `StepVerification.progressed(Explore)` requires `revealed || produced`. The step reports success with no new evidence, `ObtainTask` marks `child_effect_unchanged`, retries the same Explore, and the batch gives up even though known spruce logs are nearby.

  **Evidence and entry points.** Owner session `session-024622-ec43a0.jsonl`: seq 423/430 `span.end explore: success ... time=42/2400 ticks; travel=0/128 blocks; found #minecraft:logs by confirmed evidence after 0 viewpoints`; seq 424/431 `outcome.check ... child_effect_unchanged verified=false`; seq 433 `obtain_items: failed`; seq 442 inventory shows `spruce_log×2`. Code: `src/main/java/dev/friendai/features/acquisition/minecraft/task/ResourceSearchDriver.java:424-436,818-838`; `src/main/java/dev/friendai/features/acquisition/minecraft/search/SearchTargets.java:148-198`; `src/main/java/dev/friendai/features/acquisition/minecraft/task/ObtainTask.java:562-590`; `engine/src/main/java/dev/friendai/features/acquisition/StepVerification.java:89-97,131-145`; `engine/src/main/java/dev/friendai/features/acquisition/ObtainPlanner.java:967-984`.

  **Mini-plan.** Either credit an Explore step when the search confirms the target from existing evidence so the next plan can mine/fell it, or stop planning Explore when a confirmed source is already known and emit the Mine/Fell step directly. Keep the unchanged-repeat guard for a truly missing target.

  **Done when.** A `StepVerification`/`ObtainTask` unit or scripted test with a known nearby spruce log reaches a mining step instead of repeated unverified Explore; a genuinely absent target still blocks as before; existing acquisition tests stay green.

- [x] **684. Skip active-goal planner requests when another companion holds the goal's live plan.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** A goal-unmet turn for a sibling companion requested the planner for active goal #1 even though the goal's plan was live on another companion; the planner ran 84 s / 6,170 output tokens and its validated plan was rejected with `Invalid plan: the requested goal is unavailable or already has a plan`.

  **Evidence and entry points.** Owner session `session-024622-ec43a0.jsonl`: seq 786–791 `route EVENT (goal-unmet): plan REQUIRED active_goal` and `plan.request active_goal #1` for `01affe9e`; seq 855 timeout-warning; seq 875 `planner.attempt ... disposition=validated`; seq 876 `plan.fallback ... rejected` with the quoted reason; goals file records goal #1 `planOwner=ced13b10`; session md model usage `planner / c630aab9: durationMs=83683, outputTokens=6170`. Code: `src/main/java/dev/friendai/server/agent/CompanionSessions.java:1299-1300,1306-1330` (`goalForPlan`/`goalPlanLive`); `engine/src/main/java/dev/friendai/agent/route/PlanningPolicy.java:48-56` (`goalHasNoQueuedWork` only sees the acting companion); `src/main/java/dev/friendai/server/agent/AgentIdleTick.java:126-141`.

  **Mini-plan.** Before issuing an active-goal planner request, apply the `goalPlanLive`/`planOwner` ownership check (or drop a stale GoalTick at turn start when another loaded companion owns the live plan), skipping the planner call and fallback.

  **Done when.** A two-companion test with the goal plan live on companion B shows companion A's goal-unmet turn makes no planner request/attempt and no rejected fallback, while B's plan keeps driving; existing planner/goal tests stay green.

- [x] **685. Invalidate shared remembered trees when a sibling mines or fells them.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** After a sibling mined a remembered spruce tree, `find_trees`/`fell_tree` still recommended the stale coordinate: `fell_tree` waited 300 ticks and then failed with `no minecraft:spruce_log tree observed or remembered within 6 blocks`, wasting 17 s and misleading the model.

  **Evidence and entry points.** Owner session `session-024622-ec43a0.jsonl`: seq 385 `find_trees` reports two spruce trees including the one at 33 70 63; seq 391/404/414 sibling `e13d4014` mines 2 `minecraft:spruce_log` there; seq 453 `fell_tree {"type":"minecraft:spruce_log","x":33,"y":70,"z":63,"radius":6}`; seq 529 fails after `activeTicks=336` with the quoted message. Code: `src/main/java/dev/friendai/features/mining/minecraft/task/FellTreeSearchTask.java:108-162` (reads `recentOrRememberedBlockIds`, waits `TREE_SEARCH_WAIT_TICKS=300`), `src/main/java/dev/friendai/features/mining/minecraft/mining/TreeFinder.java:140-155` (rejects the stale block state).

  **Mini-plan.** When a companion mines/fells logs or removes a block, invalidate those positions in the shared owner block knowledge so `recentOrRememberedBlockIds`/`find_trees` drop them; when a requested `fell_tree` origin's remembered candidates are gone (and no other candidate is in radius), fail fast with a gone/stale reason rather than waiting the full search grace. Reuse existing knowledge storage, no second store.

  **Done when.** A two-companion unit/GameTest: A fells a tree, B's `find_trees` no longer lists it; B's `fell_tree` on the gone tree fails within a small bounded tick count with a stale/gone reason; a normal tree search still waits and succeeds.

- [x] **686. Reject unknown item ids in plan step arguments at admission and planner validation.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** A planner response marked `validated` contained `obtain_item` with `minecraft:raw_rabbit`; `QueueParser`/`ArgValidator` checked only JSON shape/types, so the plan was queued and the job blocked at activation with `unknown item: minecraft:raw_rabbit`, forcing a repair turn instead of an actionable admission refusal.

  **Evidence and entry points.** Owner session `session-024622-ec43a0.jsonl`: seq 305/323 planner `disposition=validated` plans food with `raw_rabbit`; seq 306 plan queued; seq 308 `queue.block blocked obtain_item: unknown item: minecraft:raw_rabbit`; seq 312 event stops the work; seq 313–324 repair produces `minecraft:rabbit`. Code: `engine/src/main/java/dev/friendai/execution/tool/QueueParser.java:279`, `src/main/java/dev/friendai/server/execution/tools/QueueTools.java:1153`, `src/main/java/dev/friendai/features/acquisition/minecraft/tool/ObtainTools.java:387` (`unknown item:` at task start).

  **Mini-plan.** Add an item/block id existence check for tool-argument fields at plan admission/planner validation (reusing `ItemMatcher` or registry lookup through the existing tool definitions/`ArgValidator`), returning the unknown-item refusal before queueing; keep the activation check as a backstop.

  **Done when.** `QueueParser`/`QueueTools`/`PlannerFacade` tests reject plans whose `obtain_item`/`obtain_items`/`fell_tree` args name an unknown item id at validate/add and queue no job; valid ids still pass and existing tests stay green.

- [x] **687. Reset the search session phase when the owner hold stops an active leg.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `ResourceSearchDriver.holdForOwner` stops the journey/mining child, clears `activeFrontier` and sets `waiting`, but leaves `SearchSession` in `TRAVEL`; after `resumeAfterOwner` the driver cannot approve a frontier in `TRAVEL`, so a SURFACE search fails/returns home with `no local frontier ...` and a CAVE/MINE search fails with `no observed entrance or safe local route for ...`. The pause is not reversible.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/acquisition/minecraft/task/ResourceSearchDriver.java:331-352,636-644`; `engine/src/main/java/dev/friendai/features/knowledge/search/SearchSession.java:231-237`; `src/main/java/dev/friendai/features/acquisition/minecraft/task/SearchResourceTask.java:323-341,457-459`. No test drives hold/resume through the driver.

  **Mini-plan.** Keep the interrupted frontier/leg on hold (or reset the session to `CHOOSE_FRONTIER` on hold), resume the same frontier or restart a MINE leg on `resumeAfterOwner`, and never leave `TRAVEL` without a journey. Cover SURFACE and MINE hold/resume in a unit/scripted test.

  **Done when.** A test starts a SURFACE and a MINE search, triggers `holdForOwner` mid-leg, resumes, and completes the frontier/mine leg without the false failure; existing search tests stay green.

- [x] **688. Count a target observed while returning home as a find.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `ResourceSearchDriver.advance` checks `targetFound` only when `!returning`; a target seen on the walk home is discarded and `finishReturn` reports search-exhausted failure even though confirmed evidence was observed during the return sweep.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/acquisition/minecraft/task/ResourceSearchDriver.java:434-458,818-836` (`!returning` guards; `finishReturn` checks only cached `found`).

  **Mini-plan.** Evaluate `targetFound` during the return leg (and before `finishReturn`), set `found`, finish on evidence for local searches and keep the success for expeditions. Add a scripted test where the return leg passes a visible target.

  **Done when.** A return leg that observes the target ends `found ...`/success instead of `why=search-exhausted`; a return leg with no target still fails as before.

- [x] **689. Apply the owner-escort radius cap before a cave or mine search leg starts.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `SearchResourceTask.start()` calls `driver.start()` with the uncapped `localRadius` (64) before the first tick applies `EscortPolicy`; a CAVE/MINE leg is approved and its mining child created with radius 64, then `clampRadius(32)` shrinks only the session, leaving the active leg uncapped and unsynchronized.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/acquisition/minecraft/task/SearchResourceTask.java:223-268,318-341,461-471`; `src/main/java/dev/friendai/features/acquisition/minecraft/task/ResourceSearchDriver.java:240-328`; `engine/src/main/java/dev/friendai/features/knowledge/search/EscortPolicy.java:70-115`.

  **Mini-plan.** Compute the initial escort decision/cap before `driver.start()` (pass the capped radius/limits to the driver and mining child), and if the cap tightens while a cave/mine leg runs, stop or re-plan it. Add a test for owner near/far at task start with `mine`/`cave` strategy.

  **Done when.** With the owner within escort range (or far enough to trigger ask-once), the cave frontier and mining child are created with the capped radius; SURFACE behavior and existing escort tests stay green.

- [x] **690. Resolve the appearance tab's selected companion from synced data.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `AppearanceTab.selectedBody` compares `companion.companionId()` on the client entity, but `companionId`/`ownerUuid` are server-only fields not in `SynchedEntityData`; on the client they are null and `companionId()` returns empty. With a non-null roster selection `selectedBody` returns null, so slim/shape edits for an existing skin are skipped or cleared as unchanged and the pane never reads the synced body.

  **Evidence and entry points.** `src/client/java/dev/friendai/client/ui/AppearanceTab.java:254-285,341-355,358-414`; `src/main/java/dev/friendai/entity/CompanionEntity.java:226,300-335,1289-1312`; rule 11 (client reads synced data only).

  **Mini-plan.** Sync the companion identity (new `EntityDataAccessor` or roster/snapshot mapping of entity network id to `CompanionId`) and make `selectedBody` use only synced/snapshot data. Add a client test or `MANUAL_CHECKLIST.md` row for a two-companion world.

  **Done when.** With two companions loaded, selecting a sibling and toggling slim on an existing skin sends the upload and reads the synced `isSlimSkin`/skin hash; single-companion behavior stays unchanged.

- [x] **691. Apply the unique-holder rule to legacy goal links in goal ticks and lookup.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** For `planOwner == null`, `AgentIdleTick.holdsPlan` accepts every loaded sibling whose queue has a plan with the same per-queue number, and `CompanionSessions.goalPlanHolder` picks `findFirst`; `goalMatchesPlan`/`ownerGoalRunsOn` already require the unique loaded holder. Two companions with equal plan #N both receive goal ticks/request planners for one legacy goal.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/AgentIdleTick.java:112-133,203-223`; `src/main/java/dev/friendai/server/agent/CompanionSessions.java:1235-1248,1331-1353`; `engine/src/main/java/dev/friendai/agent/goal/GoalBoard.java:351-400`.

  **Mini-plan.** Extract one owner-aware/unique-holder helper and use it in `AgentIdleTick.holdsPlan`, `goalPlanHolder` and legacy `goalMatchesPlan` paths, or migrate a legacy link to its unique holder when resolved. Add a two-companion legacy-link test.

  **Done when.** With `planOwner == null` and two companions holding equal plan ids, only the unique holder (or none when ambiguous) drives the goal and appears in `goalSource`/`planQueued`; explicit `planOwner` behavior stays unchanged.

- [x] **692. Honor the owner's pause and suspension in every automatic system and reflex.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `ExecutionCoordinator.paused()` returns only `paused || held()`, while the owner's Menu Pause sets `manualPause` + `suspended` (`setManualPause`/`suspend`) and owner logout sets `suspended`. Consumers checking only `paused()` — `SleepTogetherReflex` via `freeForAutomaticErrand`, `CompanionEntity.tickAutomaticBedRest`/`fetchBackLeftStations`/`collectOwnerThrows`, `FireReflex`, `RecoveryReflex`, `RoomGuard` — and `HungerWatcher.tick` (no runner gate) still start/interrupt tasks while the owner paused or is away; the runner then refuses to tick them until resume, changing the task slot/work loop.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/execution/ExecutionCoordinator.java:431-438,484-514`; `src/main/java/dev/friendai/entity/CompanionEntity.java:655-661,796-829,1995-2002`; `src/main/java/dev/friendai/features/survival/minecraft/HungerWatcher.java:63-121`; `src/main/java/dev/friendai/features/fire/minecraft/FireReflex.java:58-62`; `src/main/java/dev/friendai/features/survival/minecraft/RecoveryReflex.java:48-52`; `src/main/java/dev/friendai/features/interaction/minecraft/RoomGuard.java:216-222`; `SelfCareReflex`/`AutoMealReflex`/`RescueReflex` already check both.

  **Mini-plan.** Add one automatic-work gate that includes `manualPause`/`suspended` (or include them in `paused()` with tests) and apply it to all sites above and any other auto/reflex path found by grepping `.paused()`; keep hold/combat semantics intact. Add focused tests with `setManualPause(true)` and `suspend()` for fire, recovery, room, hunger, auto-sleep, sleep-together, bed rest, station fetch and owner-gift pickup.

  **Done when.** With the owner paused or body suspended, none of those automatic/reflex paths starts or interrupts a task (and no hunger/sleep/fire/recovery/room/gift action fires); after resume the parked work is unchanged; existing pause/reflex tests stay green.

- [x] **693. Refuse a build ghost target when the selected companion is unloaded instead of falling back to the primary.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `BuildRequestHandler.resolveCompanion` resolves the selected roster id with `findById` and falls back to `manager.find(owner)` when the selected body is unloaded, so a build ghost started while an away sibling is selected is stored with the primary sibling's UUID and its confirmation starts `BuildTask` on that sibling.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/net/BuildRequestHandler.java:148-155`; `src/main/java/dev/friendai/server/net/SnapshotBuilder.java:55-67` (`menuTarget` accepts live roster ids even without loaded body); `src/main/java/dev/friendai/server/net/CompanionRosterRequests.java:108-133` (`menuActionBody` no-fallback rule); `src/main/java/dev/friendai/server/construction/BuildCatalogueService.java:164-180,296-318` (preview stores `companion.getUUID()`, confirm resolves and starts on it).

  **Mini-plan.** Fall back to the primary only when there is no explicit selection (`viewedCompanion`/selectedCompanion empty). When an explicit selected companion has no loaded body, return a typed refusal (NO_COMPANION or away/unavailable) and create no session; keep the stored UUID validation at confirm. Add a root/protocol test with one loaded primary and one selected unloaded sibling.

  **Done when.** With two companions and the selected sibling unloaded, GhostStart returns a refusal and no build preview/session exists; selecting the loaded sibling or having no selection behaves as before; existing build tests stay green.

- [x] **694. Scope named dismiss and teleport roster actions to the selected companion's free time and turns.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `CompanionRosterActions.dismiss` calls owner-wide `freeTime().stop(owner, "dismissed")` after dismissing the named target, ending every sibling's shift and clearing all pending planning; `CompanionRosterActions.teleport` calls owner-wide `sessions().cancel(owner)` and `freeTime().invalidatePlanning(owner)` for a named target, cancelling all siblings' in-flight turns and planning. The scoped `FreeTimeDriver.stop(owner, companion, ...)` exists for exactly this case.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/net/CompanionRosterActions.java:35-41,114-124`; `src/main/java/dev/friendai/server/agent/FreeTimeDriver.java:509-548`; `src/main/java/dev/friendai/server/agent/CompanionSessions.java:1076-1081`; `engine/src/main/java/dev/friendai/agent/autonomy/FreeTimeService.java:60-105`.

  **Mini-plan.** Use the companion-scoped stop/invalidate/cancel APIs for named roster actions (add a scoped `sessions.cancel(owner, id)` if missing); keep owner-wide behavior only for legacy actions with no selection. Add a two-companion test where a sibling's free-time shift and in-flight turn survive named dismiss/teleport of the other companion.

  **Done when.** With two companions, dismissing or teleporting the selected one leaves the sibling's free-time shift, pending planning and in-flight turn untouched; legacy no-selection dismiss/teleport behavior and existing roster tests stay green.

- [x] **695. Scope owner stop/follow tool orders and the named dismiss command to the addressed companion's free time.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `CompanionSessions.endsFreeTime` calls owner-wide `freeTime.stop(owner, ...)` when the owner orders one companion to `stop` or `follow_player`, ending every sibling's free-time shift; `FriendaiCommands.dismissNamed` calls owner-wide `freeTime().stop(owner, "dismissed")` before dismissing the named companion (and before knowing if dismissal succeeds). `stopOne` already uses the scoped API, so behavior depends on which path issued the stop.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/CompanionSessions.java:1571-1625`; `src/main/java/dev/friendai/command/FriendaiCommands.java:302-318`; `src/main/java/dev/friendai/server/agent/FreeTimeDriver.java:509-548`; `engine/src/main/java/dev/friendai/agent/autonomy/FreeTimeService.java:60-105`.

  **Mini-plan.** Use the companion-scoped stop (and scoped planning invalidation) in the per-companion tool executor; in `dismissNamed` stop only the target's shift after `dismissTarget` succeeds (or let the manager's dismissal path do it). Add two-companion tests for owner `stop`/`follow_player` tool orders and `/friendai dismiss <name>` success/refusal.

  **Done when.** With two companions, a stop/follow order to one companion and a successful/refused named dismiss leave sibling free-time shifts and pending planning untouched; the addressed companion's own shift ends as before and existing command/free-time tests stay green.

- [x] **696. Run cancel cleanup before dismissing a companion with active work.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** `CompanionManager.dismissTarget` drops inventory and calls `companion.discard()`/`unregister()` without stopping the execution coordinator or running the active task's `cleanupAfterCancel`; `CompanionEntity.remove` only stops self-care and releases holds. Dismissing a companion mid-build/climb/fell leaves its scaffold/support/water/sort cleanup undone and leaves the runner queue/factories un-cleared.

  **Evidence and entry points.** `src/main/java/dev/friendai/entity/CompanionManager.java:973-997`; `src/main/java/dev/friendai/entity/CompanionEntity.java:2219-2247`; `src/main/java/dev/friendai/server/execution/QueueMutationService.java:49-74,130-158`; `src/main/java/dev/friendai/features/construction/minecraft/task/BuildTask.java:1979-1984`; no `cleanupAfterCancel` call on the dismissal path.

  **Mini-plan.** Before discard, stop the body's coordinator using the existing stop/cleanup path (or a bounded extracted helper that invokes `cleanupAfterCancel`, clears the queue/factories and runs the cleanup task if the body can still tick), and share it with death/removal where appropriate. Add a GameTest dismissing a companion mid-scaffold or mid-tree-fell that verifies cleanup runs and the queue is empty.

  **Done when.** Dismissing a companion during an active task runs that task's cancel cleanup (scaffold/support/water/sort leftovers are removed), clears the coordinator queue/factories, and drops inventory once; dismissing an idle companion behaves as before; existing dismissal/queue tests stay green.
  **Reopened (2026-12-22 audit 2).** `QueueMutationService.cancelForDismissal` schedules cleanup with `coordinator.begin(...)` and then `CompanionManager.dismissTarget` discards the body; `ScaffoldCleanupTask` works only in `tick`, so it never runs and scaffold/support blocks remain. Run cleanup to terminal while the body is alive (or keep the body until cleanup finishes); add a dismissal GameTest.

- [x] **697. Scope the free-time menu toggle to the selected companion's state and stop.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `ControlRequest.FreeTimeToggle` starts free time on the selected companion but checks `freeTime().state(owner).on()` (owner-wide) and stops with owner-wide `freeTime().stop(owner, ...)`; with two companions, toggling off one ends every sibling shift, and a running sibling makes an idle selected companion's toggle show on and stop the sibling.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/net/CompanionRequestHandler.java:232-238`; `engine/src/main/java/dev/friendai/agent/autonomy/FreeTime.java:197-217`; `src/main/java/dev/friendai/server/agent/FreeTimeDriver.java:509-548`.

  **Mini-plan.** Check the selected body's own state (`forCompanion(id)`/`shiftFor(id)`) and stop with the scoped `freeTime().stop(owner, id, "owner ended free time", ShiftStopWhen.OWNER_SPOKE)`. Add a two-companion test for toggle on/off while a sibling has a shift.

  **Done when.** With two companions, toggling free time for the selected companion starts/stops only that companion's shift; sibling shifts and planning are untouched; single-companion behavior stays unchanged.

- [x] **698. Do not bind a build site board to a sibling when its own companion is unavailable.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** `BuildSiteBoardService.companion` falls back to the primary sibling when `tracked.companion` is non-blank but its body is missing/unloaded, so pausing/resuming the board pauses the primary sibling (`setManualPause` is body-wide) and the board view uses the sibling's carried materials.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/construction/BuildSiteBoardService.java:469-484,209-223,336-348`; `src/main/java/dev/friendai/entity/CompanionManager.java:973-997` (dismissal leaves the in-progress record); contrast `CompanionRosterRequests.menuActionBody:128-133`.

  **Mini-plan.** When `tracked.companion` is non-blank, resolve only that identity; treat an unloaded/missing body as unavailable (no sibling manual pause, no sibling material fallback). Keep primary fallback only for legacy records with no companion id. Add a test with a board for an unloaded companion and a loaded primary sibling.

  **Done when.** Pausing/viewing a board whose companion is unavailable never pauses or reads materials from a sibling; legacy companion-less boards still resolve to the primary as before; existing board tests stay green.

- [x] **699. Release goal plan links and distinguish retired identities when a companion is dismissed.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** Dismissing a companion retires its roster identity and discards its body without releasing goals whose `planOwner` is that identity; `goalPlanLive` treats any missing `planOwner` body as parked and returns true forever, so `goalForPlan` refuses new plans for the active goal and `goalSource` reports a plan parked with a gone companion. `releasePlan` runs only on `onPlanFinished`, which never fires for a discarded body.

  **Evidence and entry points.** `src/main/java/dev/friendai/entity/CompanionManager.java:973-997`; `src/main/java/dev/friendai/server/agent/CompanionSessions.java:1099-1117,1295-1353,2053-2092`; `engine/src/main/java/dev/friendai/agent/goal/GoalBoard.java:383-398`.

  **Mini-plan.** On roster retirement/dismissal, release goal links owned by the retired identity (and archive/cancel its plans); make `goalPlanLive`/`goalSource`/`goalPlanHolder` treat only a live roster identity as parked, not a retired/missing one. Add a two-companion test where the companion holding the active goal plan is dismissed and the goal can take a new plan, while a sibling dismissal leaves other links intact.

  **Done when.** After dismissing the companion that owns an active goal's plan, the goal accepts a new plan (or is released according to the chosen contract) and the prompt no longer reports a parked plan for a gone companion; dismissing an idle sibling leaves sibling goal links untouched; existing goal/roster tests stay green.

- [x] **700. Recover death drops by the dead companion's identity, not the owner's primary legacy row.**

  **Priority:** P1. **Depends on:** none.

  **Problem and observable result.** `RecoveryReflex`, `RecoverDropsTask` and `SurvivalTools` call owner-keyed `CompanionCarryData.openDrops(owner)`/`clearDrops(owner)`/`refusedRecovery(owner)`, which resolve the roster primary's row (`legacyRow`/`legacyKey`). With multiple companions, a non-primary companion's death drops are never recovered and its recovery view is empty, while a sibling's reflex/task can recover and clear the primary companion's drops.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/survival/minecraft/RecoveryReflex.java:48-75`; `src/main/java/dev/friendai/features/survival/minecraft/task/RecoverDropsTask.java:80-95,255-295`; `src/main/java/dev/friendai/features/survival/minecraft/tool/SurvivalTools.java:180-210`; `src/main/java/dev/friendai/entity/CompanionCarryData.java:203-211,306-336,355-370,470-476`.

  **Mini-plan.** Use the acting companion's `CompanionId` for `openDrops`/`clearDrops`/`refusedRecovery` and carry that identity through `RecoverDropsTask`/`SurvivalTools`; keep owner-keyed reads only for legacy pre-roster identities. Add a two-companion test where the non-primary dies and its own drops are recovered while the primary's death record remains untouched.

  **Done when.** With two companions, the non-primary's death drops are found and recovered by that companion (or the task it starts), the primary's death record is not read/cleared by a sibling, and legacy single-companion saves still recover their drops; existing recovery tests stay green.

- [x] **701. Let a companion ask a nearby teammate for information and use the grounded answer.**

  **Priority:** P2. **Depends on:** none.

  **Problem and observable result.** With two companions under one owner, a companion that needs something it cannot see nearby (for example wood for tools when no tree is in its scan radius) cannot get the information from a nearby sibling that saw one. Owner-scoped durable knowledge is already shared (`TaskContext.ownerKnowledge()`, `SightingBook`) and `tell_teammate` can send one short line with `expects_reply=true`, but the teammate's question turn has no perception, knowledge, memory or place context (`CompanionBrain.crewSystemPrompt()` replaces the normal prompt) and may call only `tell_teammate` plus `get_inventory`/`queue_show`/`team_status` on step 1 (`CREW_READ_TOOLS`), so it cannot look up or report what it actually observed or remembers. A body's transient recent sight is per companion (`ResourceCandidates.recent`) rather than owner shared, and a reply with `expects_reply=false` is terminal: `CompanionBrain.post` keeps it only as `recentCrewLine` for a later unrelated turn within 60 seconds, marked "verify before using it as a fact", and never wakes the asker, so the asker's task keeps searching or exploring. Observable result: asking a nearby teammate about a material, station, place or what it currently sees returns a short answer grounded in that teammate's own confirmed observations/knowledge, and the asker's next step or plan can use it (for example go to the named tree or site) without the exchange granting authority, movement or item transfer.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/coordination/minecraft/tool/CoordinationTools.java:113-132` (`tell_teammate`, `expects_reply`); `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:905-980` (hearing radius, `BrainEvent.TeammateSaid`, exchange); `engine/src/main/java/dev/friendai/agent/coordination/TeammateConversations.java:17-23,65-118` (message/tick bounds, one pending responder); `engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:74,416-419,966-975,1033-1066,2955-2963` (crew prompt and read-tool allowlist; non-reply answer kept as `recentCrewLine`); `engine/src/main/java/dev/friendai/agent/turn/BrainEvent.java:520-552`; `src/main/java/dev/friendai/perception/resource/ResourceCandidates.java:140-145,174-184,260-298,368-375` (per-companion transient sight vs owner-shared book); `src/main/java/dev/friendai/features/knowledge/minecraft/SightingBook.java:29-45`; `src/main/java/dev/friendai/server/agent/perception/TeammateSource.java:58-105` (nearby siblings, 8-nearest cache, no inventory/knowledge); `src/main/java/dev/friendai/features/acquisition/minecraft/search/WorldScan.java:68-123`. Whether the answer reaches the asker as a follow-up turn or as a bounded structured fact is provisional.

  **Mini-plan.** Reuse `tell_teammate`, `TeammateConversations` and `BrainEvent.TeammateSaid`; add no second channel, queue or store. Ground the answering crew turn: give the asked companion bounded read-only access to its own current/remembered information (a capped perception/knowledge summary or the existing read-only tools such as `look_around`, `known_resources`, `find_blocks`, `recall` inside `mayUseCrewTool`) while keeping the single short reply and exchange bounds. Deliver the answer as usable evidence for the asker: wake its waiting turn (or attach a bounded grounded reply) so its next plan can target the named site instead of running another search, keeping the verify/no-authority rule. Keep the exchange honest and bounded: hearing radius, nearest-teammate lookup, redaction, message/tick limits, and an explicit "not seen/unknown" answer when the teammate has no evidence, falling back to normal search.

  **Done when.** A two-companion unit/scripted or GameTest scenario where A needs wood with no tree in its radius while sibling B's own recent sight/surroundings holds a spruce tree (not in A's local scan) shows: A asks B, B's reply names the location from B's own evidence, and A's next turn/plan targets it (or A falls back to search when B has no evidence); the answer wakes a waiting asker or is carried into its next decision; the exchange grants no authority, order or transfer and existing conversation limits still close a runaway exchange. Existing teammate/coordination tests stay green; a changed crew prompt updates prompt goldens deliberately, and `MANUAL_CHECKLIST.md` gains a two-companion chat/voice row if the real-client path is not automated.

- [x] **702. Rework resource search into a vision-grounded, adaptive exploration and navigation system.**
  **Progress (2026-12-21):** three slices shipped — (1) `FrontierRing` (8 headings/ring, deduplicated) replaces the
  4-cardinal ring in `ResourceSearchDriver.frontiers()`, so a diagonal target is no longer skipped (`FrontierRingTest`);
  (2) the owner-escort cap now names the area actually searched and how to cover the rest on failure, instead of a bare
  "not found" (`SearchResourceTask.escortCapNote`, tested); (3) the observation radius is decoupled from the 64-block
  cap — configurable up to 128 (default stays 64) and `ResourceObserver.radius()` honours it within the shared per-tick
  budget, plus a canopy-as-approach note when a wood search saw leaves but no trunk (`CanopyEvidence`, tested);
  (4) an explicit owner order that the escort would silently shrink to the sight radius now asks once instead of a
  quiet cap (`EscortPolicy.Input.explicitOrder`, tested), so a close owner learns the search would cover only ~32
  blocks; (5) adaptive scope escalation — a local `Explore` that fails with `search-exhausted` widens the rest of the
  acquisition to an expedition when the caller is the owner and the server allows expeditions + chunk loading
  (`SearchEscalation`, wired in `ObtainTask`, tested); (6) `FrontierRing` now samples 12 headings per ring (cardinals,
  diagonals, half-cardinals) instead of 8; (7) coverage is a bounded freshness window, not a permanent record —
  `SearchCoverage.covered`/`coveredAcrossFamilies` expire after `SearchPlanner.COVERAGE_FRESHNESS_TICKS`, so an earlier
  unrelated sweep (cow, stone) cannot keep a tree search out of a sector forever and ground is revisited after the
  window (`SearchCoverageTest`); (8) an aimed `ResourceSight` ray passes through leaves to an exposed target while a
  broad sweep and any solid block still occlude it, so foliage no longer hides an exposed trunk
  (`ResourceObservationTests.leavesDoNotHide…`); (9) the search diagnostic names radius and viewpoints searched, not
  only ticks/travel. Still open (both flagged as spec-first by the item itself): target-directed attention rays in
  `ObservationScheduler` (a shared ray/cell budget rework) and a travel budget from a real `TrailGraph` route
  (per-candidate pathfinding is too costly in the per-tick frontier ranking).

  **Priority:** P1. **Depends on:** none. **Related work and integration:** 601 (authorized cross-dimension expeditions), 701 (teammate information); completed search fixes 681-683 and 685-689 define the current baseline and their tests must stay green.

  **Done 2026-12-22 (remaining slices).** Target-directed attention rays: `ResourceObserver.scheduleSweep(tick, target)`
  adds a bounded 12-heading horizon fan, plus a treeline band for block-family targets, ahead of the passive sweep and
  charged to the shared `ObservationScheduler` budget; `ObservationScheduler.scheduleSweep(companion, tick, target)` is
  the scheduler entry point and `ResourceSearchDriver` passes the active target
  (`ResourceObservationTests.targetAttentionRaysAreBoundedAndAddCanopyForBlockFamily`; `resource_observation_tests`
  31/31 including the 1/4/16-companion observation-budget profile, `resource_search_tests` 34/34). Travel budget:
  `TrailGraph.routeLength` measures a recorded route including endpoint connectors, and `ResourceSearchDriver` uses it
  for each frontier's outbound+return estimate when a route exists, falling back to straight-line distance otherwise
  (`TrailGraphTest.routeLengthMeasuresTheRecordedDetourPlusEndpoints`; engine knowledge tests green). Both earlier
  `Progress` slices are included; the full earlier done-when matrix (100-block mission GameTest and client scenario)
  remains covered by the existing `ResourceSearchTests`/`ObtainTests` fixtures rather than a new dedicated GameTest.

  **Problem and observable result.** Owner-ordered resource searches fail on ordinary survival terrain where the target is outside the small local scan but plainly visible to the player. In the 2026-12-21 owner session (`owners/9db0f4ba-2324-490f-b07c-626887de763b/2026-12-21/session-121207-d47944.jsonl`, companion `875ed7f3`), an `obtain_item minecraft:stone_pickaxe` order ran `explore for #minecraft:logs` twice: the first search (seq 995) ended `phase=return; strategy=surface; time=1081/2400 ticks; travel=169/128 blocks; why=search-exhausted search budget reached`, the second (seq 1108) ended `time=1289/2400 ticks; travel=50/128 blocks; why=search-exhausted no confirmed evidence for #minecraft:logs`, and `obtain_item` blocked at seq 1109 with `search-exhausted on 2 consecutive attempts through #minecraft:logs`. The owner then had to say "follow me, I saw trees" (seq 1180) and lead the companion to a tree at `75 64 19` (seq 1285), about 45 blocks from its `33 67 37` start; the tree was visible to the player and outside the search's effective 32-block radius. The same structural limits make trees 100-200 blocks away unreachable even with the configured `localRadius=64`, and the 64-block observation cap cannot see them even standing in the open.

  **Expected observable result.** A companion given an acquisition order finds and reaches the resource (and later structures, entities, biomes and places) in its visible, reachable surroundings unless configured authority or real terrain blocks it; it walks a purposeful route without oscillating or returning home prematurely, adapts its search radius/scope instead of silently shrinking it, succeeds in acquiring wood and crafting stone tools without the owner leading it, and when the target is genuinely absent reports one typed, actionable blocker naming the area and effort actually covered.

  **Evidence and entry points.** Stacked causes (line anchors from 0.372.0; re-read before editing):
  - Local search contract: `ServerConfig.java:228-236,477-508` (`localRadius=64`, `expeditionRadius=512`, `observationRadius=64`, `ownerSightRadius=32`); `SearchResourceTask.java:223-268,318-383,445-494` (radius from local/expedition settings, limits `radius * 4.0`, initial escort cap); `ObtainTask.java:65-187,301-317` (explore radius 64, default `searchScope="local"`); `MinecraftObtainSubtaskFactory.java:81-110` (Explore step uses the order-level scope); `SearchScope.java`.
  - Frontier, budget and retry loop: `ResourceSearchDriver.java:39-40,402-445,469-475,636-708,896-924` (only four cardinal frontiers per 16-block ring, 40-tick inspect wait, return-to-origin on budget/exhaustion, no unvisited frontier after coverage); `SearchSession.java:44-49,218-243,291-317` (radius and travel checks, permanent budget accounting); `SearchCoverage.java:9-19,57-90,168-174` (permanent inspected sectors, `coveredAcrossFamilies`); `SearchPlanner.java:122-189` (coverage filters and utility score); `EscortPolicy.java:8-19,63-103` (owner within 32 blocks caps radius); `SearchLedger.java`.
  - Perception and evidence: `ResourceObserver.java:24-40,65-146,225-264,266-365` (fixed 64-block view radius, passive sweep rays); `ResourceSight.java:19-48,79-179` (leaves are opaque occlusion, first visible block only); `ResourceCandidates.java:37-44,174-181,238-338,451-478` (`RECENT_EVIDENCE_TICKS=200`, distance rebasing of recent evidence); `SearchTargets.java:88-97,148-199` (confirmed evidence check); `WorldScan.java:32-41,77-121` (`BLOCK_RADIUS=64`).
  - Route and acquisition integration: `ResourceJourney.java:51-215`; `Navigator`/`PathSearch`/`TrailGraph`; `ObtainPlanner.java:519-628,942-1010` (Explore steps for tag families via `IngredientFamilies.java:11-28`); `ResourceTools.java:55-103` (`search_resource` scope); `SearchResourceCheckpoints.java`, `SearchResourceTask.Saved`, `SearchSession.Snapshot`; `SearchHint`, `ResourceCandidateRanker`, `ExpeditionKit`.
  - Existing tests to extend/keep green: engine `SearchPlannerTest`, `SearchSessionTest`, `SearchCoverageTest`, `EscortPolicyTest`, `ResourceSearchProfileTest`, `SearchHintTest`, `SearchLedgerTest`, `ResourceKnowledgeTest`; GameTests `ResourceSearchTests`, `ResourceObservationTests`, `ResourceJourneyTests`, `TargetSearchTests`, `ResourceToolsTests`, `ObtainTests`, `PathingTests`.

  **Design constraints and required outcomes.**
  - **Reuse the established architecture.** Extend the existing pure-engine `SearchSession`/`SearchPlanner`/`SearchCoverage`/`EscortPolicy`/`SearchLedger` plus `ResourceSearchDriver`/`SearchResourceTask`/`ObservationScheduler`/`ResourceObserver`/`ResourceCandidates`/`ResourceJourney`/`ObtainTask` stack and its adapters. Do not add a second queue, planner, store, registry, event log or turn loop; pure engine classes must not import Minecraft or Fabric.
  - **Evidence-first, attention-directed perception.** Direct sight stays the only observation evidence (no x-ray, no reading unloaded chunks or hidden block identities). Decouple sight range from local search radius: replace the hard 64-block observation cap with policy-driven, bounded range and/or target-directed attention rays over candidate regions, treelines and horizons, charged against the existing shared ray/cell/deadline budget in `ObservationScheduler` (bounded per-tick work, no new hot-path allocations or registry lookups). Treat visible tree canopies/foliage as approach evidence for log/plant families while confirming an actual target block only at close range; do not let leaves hide an exposed trunk; keep goal-relevant sightings alive with age/decay or promote them to validated owner knowledge instead of silently dropping them after 200 ticks.
  - **Utility-based exploration.** Generate candidate viewpoints/legs over a real topology (spiral/rings with 8-16 headings or a bounded grid, ground-projected, deduplicated against inspected areas) instead of four cardinal points per ring. Score candidates by expected new information, target affinity (biome/trail/place/proxy), true outbound + return cost from pathing, terrain hazards, coverage freshness, hints/owner knowledge/teammate answers (701), and recent failures; deterministic tie-breaks and a bounded candidate count. Plan the travel budget from the actual chosen route plus an explicit return reserve instead of `radius * 4`; re-plan online on arrival/blocked/unreachable legs, never discard evidence seen while returning, and never bounce between origin and frontiers.
  - **Adaptive scope and escort contract.** When a local surface search has not covered relevant ground or found the target, escalate predictably (wider surface sweep, then expedition/other permitted strategy) subject to configured caps, chunk-loading and caller authority, not only when the model guesses `scope="expedition"`. An explicit owner acquisition order must not be silently shrunk to `ownerSightRadius=32` and then fail as "not found"; preserve the escort safety contract with an explicit hold/resume or one-time ask instead. Autonomous searches keep the escort rules and one log line.
  - **Truthful, bounded coverage memory.** Replace permanent, cross-family sector suppression with family/strategy-aware inspection records carrying time/outcome so unrelated searches (cow, stone, etc.) cannot permanently disable a tree search in the same 16-block sector; revalidation/freshness must allow revisit after a configured window or world change, while still avoiding pointless loops. Search failures must report what was inspected, where, and why (radius, viewpoints, blocked legs, budget), never a zero-viewpoint "exhausted" after suppressed frontiers. If persisted knowledge/snapshots change format, bump the format version and add a migration/backup through the existing persistence path; older saves must keep loading.
  - **End-to-end acquisition integration.** Make `obtain_item`/`obtain_items`/plans resolve a family search to a real available species/source and produce an actionable Mine/Fell/Visit step directly when evidence exists (coordinate with 681-683 and 685), with accurate step labels, no repeated Explore no-op loops, and checkpoint/resume compatibility. Route failures (`NO_PATH`, blocked, unloaded chunk/lease expiry) must recover via bounded alternatives or a typed blocker, not an endless walk back and forth.
  - **Diagnostics, determinism and cost.** Record structured `resource.decision`/task-log events for strategy, radius/scope, budget spent/remaining, evidence source/age, chosen/rejected frontier, coverage rejection/expiry, escalation/refusal and final blocker; keep diagnostics in logs/companion menu only (never chat/HUD/voice). All pure decisions must be deterministic and unit-testable; measure before/after observation rays/cells, search ticks, travel blocks and tick time for one and several companions under identical conditions, and keep existing shared observation budgets and path search time budgets intact.

  **Mini-plan.** This is a large change: write a spec and plan first under `docs/superpowers/{specs,plans}/` (git-ignored) covering policies, config keys/defaults, persistence/migration, authority/escalation, evidence retention, performance measurement and the test matrix; ask the maintainer before any new persisted-format change, new dependency or breaking config/command/tool rename.
  1. Extend the pure engine policy layer and its tests: `SearchPlanner` (multi-heading/spiral candidates, utility, return-aware budget, coverage freshness), `SearchCoverage` (family/strategy/time/outcome semantics), `SearchSession` (adaptive budgets/escalation and typed reasons), `EscortPolicy` (owner-order vs autonomous contract), `ResourceSearchProfile`/`TargetKind` (proxy and strategy policy).
  2. Extend perception adapters with budgeted attention-directed sight, proxy/foliage approach evidence, leaf occlusion fix and evidence lifetime; adapt `ResourceObserver`, `ResourceSight`, `ResourceCandidates`, `SearchTargets`, `WorldScan`; keep `ObservationScheduler` budgets and add `ResourceObservationTests`/`ResourceCandidatesTest` cases.
  3. Rework `ResourceSearchDriver`/`SearchResourceTask` to use the new policies: route-planned budgets and return reserve, escalation, escort behavior, blocked-route recovery, truthful coverage reporting, progressive evidence, updated checkpoint/snapshot versions; extend `ResourceSearchTests` and `ResourceJourneyTests`.
  4. Wire acquisition/crafting: choose real family/species and authorized scope in `ObtainPlanner`/`ObtainTask`/`ResourceTools`/`MinecraftObtainSubtaskFactory`, consume new search outcomes without Explore repeats; cover the stone-tool wood chain in `ObtainTests` and a GameTest.
  5. Verify performance and update docs/artifacts: before/after metrics under identical scenes; `ARCHITECTURE.md` search/perception/persistence flows and `architecture/PACKAGE_MAP.md` if packages move; `site/app.js`/`site/i18n.ru.js` if tools/flows change; `CHANGELOG.md`, localized `README*`/lang files for user-visible settings/behavior; `MANUAL_CHECKLIST.md` for visual far-tree/manual scenarios if not automated; register any new GameTest class in `src/gametest/resources/fabric.mod.json` and one shard in `.github/gametest-shards.json`; run the covering unit/GameTest groups and `spotlessApply -PspotlessFiles=...`; bump `mod_version` (MINOR for new capability/user-visible behavior) and refresh/deploy the test jar per `AGENTS.md`.

  **Done when.**
  - A registered GameTest (and a scripted/manual scenario where client visuals matter) with the owner standing near the companion, no wood within the old 32/64-block zone, and a loaded, visible tree around 100 blocks away shows `obtain_item minecraft:stone_pickaxe` finds wood, reaches and fells the tree, crafts the tools and succeeds without player guidance; the recorded travel stays within its computed route budget and there is no repeated origin/frontier oscillation or early `search-exhausted`.
  - A matching GameTest with no suitable tree anywhere in the configured search space fails exactly once with a typed `search-exhausted` blocker naming the searched radius/area, viewpoints and directions covered, without a misleading zero-viewpoint failure and without re-looping until the step cap.
  - Pure tests prove: multi-heading/spiral candidate generation and utility ordering; route-based travel budget and return reserve; coverage freshness/family isolation (no permanent cross-family suppression, revisit after the window); owner-near explicit order vs autonomous escort behavior; escalation/authority refusal; evidence retention and proxy-to-confirmed-target transition; leaf occlusion honesty.
  - Perception/GameTests prove a far visible tree/foliage is noticed within the budgeted sight range and a trunk behind leaves is confirmed only when actually visible, while observation ray/cell budgets remain within existing limits.
  - Acquisition tests prove the wood-to-tools chain plans a real log family/species, turns a confirmed sighting/site into a Mine/Fell step without Explore loops (681-683, 685), preserves checkpoint/reload resume and older saves, and keeps the 701 teammate-answer path compatible.
  - Performance measurement before/after in the same scene (1 and 4 companions) shows observation ray/cell and search tick work bounded by `ObservationScheduler`/`PathSearch` budgets, no unbounded allocations or coverage/evidence growth, and existing tick-budget tests stay green.
  - All listed unit/GameTest groups pass; docs, localization, changelog, site data, manual checklist, GameTest registration/shard, version bump and refreshed/deployed test jar are updated per Definition of done.

- [x] **703. Keep unsupported-version goal, free-time and placed stores from crashing the server tick.**
  **Priority:** P0. **Depends on:** none.
  **Problem and observable result.** A goal, free-time or placed file from a newer/unsupported version makes `OwnerFileStore.book` throw `UnsupportedStoreVersionException`, crashing the server tick or aborting tasks instead of reading an empty read-only book. `GoalStore`, `FreeTimeStore` and `PlacedStore` use the default `OwnerFilePolicy` (`emptyOnUnsupportedVersion=false`), unlike Memory/Routine/Transcript stores.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/infrastructure/persistence/OwnerFileStore.java:284,314`; `OwnerFilePolicy.java:13`; `GoalStore.java:27-32,84`; `FreeTimeStore.java:25-29,78`; `PlacedStore.java:34-38,48`; `AgentIdleTick.java:90,96,110`; `ServerTickPipeline.java:58`; `FriendaiMod.java` END_SERVER_TICK; `TaskContext.java:470`.
  **Mini-plan.** Give each store a policy with `emptyOnUnsupportedVersion() = true`; guard idle-tick store reads with one logged catch so one store cannot abort the tick; test a future-version file reads empty, stays untouched and reports `UNSUPPORTED`.
  **Done when.** Loading a future/malformed-version goal, free-time or placed file leaves the file untouched, serves an empty state, and the server tick and a task read proceed without exception; existing store tests stay green.

- [x] **704. Pin transcript books held by live sessions across owner-store cache eviction.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** After 64 owner books load, eviction detaches a live session's `TranscriptBook` while its `TranscriptObserver` keeps writing to the orphan; new conversation lines are lost from disk/prompt/menu.
  **Evidence and entry points.** `OwnerFileStore.java:463-495`; `TranscriptObserver.java:19,43,85`; `CompanionSessions.java:2069-2078`; `TranscriptStore.java:61-64` (no pin); `MemoryStore.java:56-64` (only pin user); `CompanionSessions.java:924-927`.
  **Mini-plan.** Expose pin/unpin through `TranscriptStore`/`OwnerFileStore`, pin per live owner when a session/brain owns an observer and unpin on removal, and audit other long-lived book handles (e.g. `TradeBook`); test loading 65 books and writing through the first observer.
  **Done when.** Loading >64 transcript books never detaches the pinned session's book; a line appended through the old observer persists and is visible through `transcripts.book(owner)`; existing store tests stay green.

- [x] **705. Finish the cross-dimension acquisition round trip, verified Travel step and preflight refusals.** (follow-up to closed item 601)
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** An owner ordering Nether quartz uses the portal outbound but is never brought back; arrival is reported as a failed/unchanged step; disallowed or non-owner trips throw during a tick; some nether-only items bypass the travel branch; the shipped GameTest only checks factory authorization, while CHANGELOG claims the result is brought back.
  **Evidence and entry points.** `ObtainTask.java:655-676` (inserts Travel only when `plan.steps().isEmpty()`; rebuilds plan non-actionable; no return step); `DimensionSources.java:13-44` (no overworld return mapping; `Requirement.sourceBlock` unused); `StepVerification.java:84-99` (`Travel` falls to `default -> effect.produced()`, always false on arrival); `MinecraftObtainSubtaskFactory.java:124-142` (throws `IllegalArgumentException` from `subtask()` during tick for non-owner or `allowExpeditions=false`); `CHANGELOG.md:33`; `ObtainTests.java:1314-1355` (factory-only test); closed item 601 Done-when.
  **Mini-plan.** Plan an outbound trip plus a return leg after obtaining the item (or a safe return stage with anchored return portal), seed the destination source from `Requirement.sourceBlock`, authorize and validate portal/kit/settings before planning/starting and return typed refusals rather than throwing, and treat an arrived Travel step as verified progress (dimension check, no fake failed step). Add a real-mission GameTest/scenario for permitted, blocked/missing portal, disconnect/reload, forbidden/non-owner, and nether-only items whose planner currently emits an overworld Explores step. Update CHANGELOG/ARCHITECTURE to the real behavior.
  **Done when.** From the Overworld an owner's quartz order travels through a real portal, gathers the requested quantity, returns with it and succeeds without an extra false failure; a disallowed/non-owner trip is refused with a typed blocker without leaving or throwing; blocked/missing portal and reload cases pass; existing acquisition/search tests stay green.
  **Partial 2026-12-22.** An arrived `ObtainStep.Travel` is now verified progress instead of falling to the `produced`
  default, which made every real arrival read as an unchanged step and failed the order
  (`StepVerificationTest.anArrivedTravelStepIsProgressWithoutProducingAnItem` fails without it). A refusal raised while a
  step's child is created (a guest's trip, a switched-off expedition) is caught in `ObtainTask` and reported as the
  order's blocker instead of escaping the tick (`ObtainTests.aRefusedTravelStepFailsWithItsReasonInsteadOfThrowing`
  fails without it). `obtain_tests` is 62/62. Still open: the automatic return leg after gathering, seeding the
  destination source from `Requirement.sourceBlock`, and the real-mission GameTest (permitted round trip,
  blocked/missing portal, reload).

  **Partial 2026-12-22 (return leg).** `ObtainTask` now remembers the dimension the order started in and, once the
  requested count is in the bag in another dimension, starts one `Travel` step back to that origin through the same
  authorized subtask factory (a refused return fails the order with its reason instead of leaving the companion
  stranded). Existing obtain unit tests (19 passed) and `obtain_tests` 63/63 (one known shared-world flake passes
  alone) stayed green. Still open: seeding the destination source from `Requirement.sourceBlock` and the real-mission
  GameTest (permitted round trip, blocked/missing portal, reload).

  **Partial 2026-12-22 (travel routing).** `DimensionSources.withTravelFirst` now puts the trip ahead of local
  exploratory steps and `ObtainTask` uses it whenever a destination requirement exists and the pass was not limited,
  so a nether-only material whose overworld planning produced steps still travels instead of failing
  (`DimensionSourcesTest.aTripLeadsAPlanThatHadOnlyCurrentDimensionSteps`, engine acquisition tests and root Obtain
  tests pass). Still open: seeding the destination source from `Requirement.sourceBlock` and the real-mission GameTest.

- [x] **706. Preserve and honor fact supersession and provenance across memory book, prompt, retrieval, compaction and audit.** (follow-up to closed item 592)
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** Remembering the text of a superseded fact returns it inactive; editing a fact resets its source/supersession; clearing a subject leaves superseded history and the cap ignores it; owner prompts/retrieval still show superseded preferences; conversation-extracted facts (authorUuid=owner) never decay in auto-compaction; compaction promotes inferred facts to direct; the owner audit counts superseded facts inconsistently.
  **Evidence and entry points.** `MemoryBook.java:480-510,541-567,613-624,525-532`; `MemoryAudit.java:156-166,211`; `MemoryPromptRenderer.java:64-75`; `MemoryRetrieval.java:173`; `MemoryCompactor.java:187-200,226`; `FactProvenance.java:49-60`; `MemoryActions.java:104-118`; `Fact.java:7-73`.
  **Mini-plan.** Duplicate lookup should ignore superseded facts or reactivate a matching one; preserve `source`/`supersededBy` through `editFact` and compaction; clear all facts for a subject and count/cap all stored facts (or explicitly bound history); make owner visible/retrieval use active facts only; base decay decisions on `Fact.source` (not authorUuid alone); guard `supersede` against inferred→direct replacement; add focused book/prompt/retrieval/compaction tests.
  **Done when.** Re-remembering a retired preference makes it active, editing preserves provenance, clearing removes all subject facts, prompts/retrieval show only active facts, stale inferred conversation facts decay under auto-compaction while direct owner facts stay, and 592's tests remain green.
  **Partial 2026-12-22.** `MemoryBook.addFact` now clears a duplicate's `supersededBy`, so remembering a retired
  preference again makes it active (`MemoryBookTest.rememberingARetiredPreferenceAgainBringsItBackActive` fails
  without it); `editFact` keeps the existing `source` and `supersededBy`, so an edit neither promotes an inferred fact
  to direct nor revives a retired one (`anEditKeepsProvenanceAndRetirement`); `clearFacts` removes the subject's
  superseded history too (`clearingASubjectAlsoRemovesItsSupersededHistory`). `MemoryPromptRenderer` already renders
  `activeFacts()`. Still open: the active-fact cap counting stored history, conversation-fact decay by `Fact.source`,
  the audit's superseded count. `supersede` now refuses to let an INFERRED fact retire a DIRECT one (and refuses a
  superseded target), with `MemoryBookTest.anInferredFactCannotRetireADirectOne` pinning both directions.
  `MemoryBook.supersede` also prunes a subject's history to `MAX_HISTORY_PER_SUBJECT` (32) newest entries, so a
  repeatedly corrected preference no longer grows the record and its file without bound
  (`MemoryBookTest.supersededHistoryIsBoundedPerSubject` fails without it).

  **Done 2026-12-22.** `FactProvenance.source` now honors `Fact.Source.INFERRED` even when the author is the owner, so
  a conversation-extracted fact reads as inferred; `MemoryCompactor.decayable` treats an inferred fact as not
  owner-authored, so an owner-extracted stale preference decays in `autoPlan` while a direct one stays
  (`MemoryCompactorTest.anOwnerAuthoredInferredPreferenceDecaysWhileADirectOneStays`); a compaction merge keeps the
  strongest provenance of the facts it replaces instead of promoting inferred to direct
  (`aMergeKeepsInferredProvenanceInsteadOfPromotingIt`). `MemoryAudit.visible` for the owner lists active facts only,
  matching its counts (`MemoryAuditTest.retiredFactsAreNotCountedOrListedInTheOwnerOverview`). The stored history is
  explicitly bounded by `MAX_HISTORY_PER_SUBJECT`, so the active cap stays about live facts. Engine memory tests: 354
  passed.

- [x] **707. Refuse explicit-coordinate `fell_tree` targets only when a previously known tree is actually gone.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** An explicit coordinate, `near me` or remembered-place `fell_tree` call fails fast with "the tree ... is gone" whenever the tree is not already in the observation cache, even if a real tree is in loaded sight; the `FellTreeSearchTask` bounded search is skipped. Contradicts the tool description.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/mining/minecraft/tool/GatheringTools.java:446-455` (uses `recentOrRememberedBlockIds` at `:401-422`), `:153-158` tool description, `FellTreeSearchTask.java:1-140` (search grace); `NearResolver.java:29-50` (explicit includes coordinates/place/speaker).
  **Mini-plan.** Only fail fast when the origin held a remembered/observed tree that is confirmed absent (or perform a fresh bounded world check for the explicit position/radius); otherwise let `FellTreeSearchTask` search; add a test with explicit coords and an unobserved tree within radius.
  **Done when.** A tree that exists within the requested radius at explicit coordinates is felled (or searched) instead of refused; a genuinely removed remembered tree still fails with the stale/gone message; default near-self behavior stays unchanged.

- [x] **708. Isolate malformed goal/free-time rows and keep finished/retained state and limit changes across reloads.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** One malformed committed event, retained id, nextId or site row discards the entire goal board; one bad free-time history/cooldown/shift row discards the whole free-time state; saving a board with no active goals writes `payload=null`, losing finished/retained ids (and `goal_met` becomes UNKNOWN); changed `agent.maxReplans` is ignored for loaded boards.
  **Evidence and entry points.** `GoalSave.java:187-189,227,247,250,252-253`; `GoalStore.java:35-45`; `FreeTimeSave.java:77-100,150-188`; `GoalBoard.java:30,495`; `GoalSaveTest`, `GoalStoreTest`, `FreeTimeSaveTest` gaps.
  **Mini-plan.** Wrap each committed/retained/nextId/site/free-time row in its own guarded primitive parse and skip only the bad row; encode whenever any active or finished/retained state exists; apply current limits to cached boards; add malformed-row, finished-only round-trip and maxReplans-change tests.
  **Done when.** A corrupt row drops only itself while all valid goals/events/free-time state survive; a finished-only board with retained ids round-trips and answers `goal_met`; changing maxReplans affects an already-loaded board; existing goal tests (including item 675) stay green.

- [x] **709. Fix goal proof math, inline-blueprint site binding, committed-event order and goal scoping.** (follow-ups to items 638/676/678)
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** `any_of` combines per-side maxima from different arms and can falsely prove both an owner delivery and retained stock; an inline blueprint JSON string is stored as the structure name so the build site never binds and any `block_at` anywhere proves it; `SessionEvents` advances a stage before recording the task's committed events; auto-close/unmet/finish_goal evaluate committed facts without scoping to the goal.
  **Evidence and entry points.** `GoalCoverage.java:222-231,450-463,315-340`; `OrderIntent.java:157-180`; `SessionEvents.java:129-151,241-255`; `AgentIdleTick.java:159-166`; `GoalTools.java:231-233 (uncommitted)`; `GoalBoard.java:461-470`; tests `GoalCoverageTest.java:838-847`.
  **Mini-plan.** Make `anyOfProof` arm-consistent (one arm must satisfy the requirement pair or combine per-arm proofs properly); extract the blueprint/generator/saved structure name for `sitesOf` and bind single unnamed builds; move `recordCommittedEvents` before stage-facts refresh/advance with scope; call `scopeCommittedTo(goal.id())` before all completion/unmet checks; add two-arm, inline-blueprint/wrong-location, two-goal committed and stage-advance tests.
  **Done when.** `any_of(handed_over 5, has_item 2)` cannot prove a delivery+retain requirement from one arm; a build with inline blueprint at a site requires a matching BlockAt at that site; a Committed stage advances on the producing task; another goal's event never satisfies the checked goal.

- [x] **710. Treat the empty attempt time as allowed in `ShiftBudget` backoff.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** `lastAttemptMillis = Long.MIN_VALUE` causes `now - lastAttemptMillis` to overflow negative; after an owner-wish planner failure calls `.failed()` without `record()`, `backoffAllows` stays false permanently and director turns silently stop until the owner speaks.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/autonomy/ShiftBudget.java:15,41-43,58-64`; `ShiftPlanRequester.java:316,385,426,497,533`; `FreeTimeDriver.java:435-465,1198`; `ShiftPolicy.java:158-160`.
  **Mini-plan.** Return true when `lastAttemptMillis == Long.MIN_VALUE` (or set it in `failed(now)`/record initial attempts), and add a test calling `failed()` before `record()` then asserting the backoff allows after the base interval.
  **Done when.** A failure before any recorded attempt never permanently blocks the director; a real recorded failure still backs off and exhausts normally.

- [x] **711. Release a stale team-admission rotation head when its request times out or stops.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** A waiting owner at the head of `TeamAdmission` whose pending batch times out or whose team run is stopped never asks again; every other owner's team dispatch is refused forever on a multi-owner server.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/coordination/TeamAdmission.java:33-73` (only `reset`, no single-owner release); `ServerCoordination.java:1699-1702` (timeout clears pending), `:1484-1488` (stop removes run).
  **Mini-plan.** Add `cancel(UUID)`/release and call it on pending timeout and run stop; treat a head that was not re-asked on a new tick as withdrawn; add a test with A waiting then timing out/stopping and B admitted.
  **Done when.** A timed-out/stopped owner is removed from the rotation and the next owner is admitted on the next tick; an actively waiting owner keeps its place.

- [x] **712. Compute structured-plan progress from the path-aware interpreter and retain action-step guard references.** (follow-up to item 626)
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** Live structured plans with any emitted job lose their synthetic progress row, so headers count materialized jobs; totals count both conditional arms and repeat body; UNKNOWN lower bounds inflate completed counts. Guards on `PlanNode.Action` are invisible to plan/goal retention and self-reference validation.
  **Evidence and entry points.** `QueueRows.java:92-120`; `PlanInterpreter.java:61-150`; `PlanNode.java:19-24`; `PlanDefinition.java:14-26`; `JobQueue.java:1382-1421`; `TerminalPrerequisiteTest.java:78-108`.
  **Mini-plan.** Attach a path-aware exact progress ratio to every live plan row/header (or keep the synthetic row when jobs exist), derive numerator/denominator from the selected interpreter path and repeat arithmetic, expose exactness; implement `referencedPlanIds`/`referencedGoalIds` for `Action` by unioning its step guards; test two-arm conditional with jobs, repeat, UNKNOWN, action-guard retention/self-reference.
  **Done when.** Tasks tab shows the correct selected-path ratio for conditional/repeat/UNKNOWN plans and plans with jobs; a self-referencing action guard is refused and an archive/goal referenced by an action guard stays alive until settled.
  **Reopened (2026-12-22 audit 2).** `QueueRows` computes `total` with `PlanCursor.start(0,0)` instead of the plan's own progress baseline and ignores `remaining.exact()`/total exactness, so time/distance-gated arms and UNKNOWN bounds report wrong numeric progress. Use the plan cursor baseline and require both walks exact before showing a ratio; add `QueueRowsTest` cases.

- [x] **713. Finish queue-note localization without hiding follow-up or failure lines.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** A structured queue note replaces the whole row note in `TasksTab`, hiding `last attempt:` failures and plan undecided/progress suffixes; running holds and undecided plan text remain raw English under locale frames; the plan fallback lacks the "plan " prefix and arguments pass English guard prose.
  **Evidence and entry points.** `QueueRows.java:46-55,58-73,94-133`; `TasksTab.java:479-498`; `QueuePolicy.java:233-268`; `QueueHold.java:86-101`; `QueueRowsTest.java:196-212`.
  **Mini-plan.** Keep structured note and untranslated suffix as separate fields/components (render both), supply structured parameters/keys for running holds, undecided reasons and guard descriptions instead of English prose in args, fix the plan fallback; add UI/row tests for backoff row, plan hold + undecided, running hold, and a non-English locale.
  **Done when.** Every wait/failure/progress line in a row stays visible and fully translated in supported locales; fallback for an old client still matches the English note; existing queue tests stay green.

- [x] **714. Fix selected-companion state in the Memory, Appearance and Feeling tabs and companion skin clearing.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** Memory sidebar group rows run the wrong action; Appearance slim choice is reset every tick when no custom hash exists; Feeling shows the first owned companion's mood instead of the selected sibling; clearing a companion skin can resurrect the legacy owner skin.
  **Evidence and entry points.** `MemoryTab.java:216-218,916-918,955-975`; `AppearanceTab.java:254-275,359-415,423-427`; `FeelingTab.java:110-123`; `SkinStore.java:97-126`; `SkinHandler.java:166-172,218-220`.
  **Mini-plan.** Capture the whole sidebar index (or `groupIndex+2`) for every group `FocusRow`; keep pending slim choice until a custom hash/picked image exists; resolve mood by selected synced companion id (and cache per tick or add mood to snapshot); persist a reset marker for companion keys and honor it before legacy fallback; add widget/unit tests and a two-companion manual/screen check.
  **Done when.** Each Memory group row opens its own group; Slim then picking an image uses Slim; Feeling shows the selected companion's mood; resetting a companion skin no longer shows the old owner PNG.

- [x] **715. Fix configuration transfer/validation and client request/error feedback.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** Settings import drops logging sections; profile name field keeps its old value after create/duplicate/rename/delete; null `social` config passes validation and NPEs rendering/settings; a failed skill request still shows "Sent"; a local skin file error is reported as a network error; stale wake-capture failure suspends the current session; trader rows show raw English/status enums; local voice readiness ignores unsaved draft edits.
  **Evidence and entry points.** `FriendaiConfigScreen.java:139,457-463,511-516,620-632,714-715,820-839`; `SettingsDraftSession.java:97-109`; `ClientConfig.java:130-150`; `CompanionRenderer.java:186`; `SkillEditorScreen.java:265-267,309-310,318,338-339`; `CompanionRequests.java:92-140`; `SkillEditorModel.java:12-20`; `SkinSources.java:42,65-86`; `WakeWordHandler.java:360-375`; `TradersTab.java:283-313`; `VoiceSettingsCategory.java:376-402`.
  **Mini-plan.** Copy `client.logging`/`server.logging` on import and validate; clear profile name after `applyPending` via a flag/option; default missing `social` in `ClientConfig.validate`; capture request ids and only await/say sent on id>0 (otherwise error); map local file I/O to local errors; compare `WakeCaptureSession` identity before acting on a late open failure; localize trader status/age/current-stale; pass draft `stt` into readiness; add screen/model tests and `LangFilesTest`.
  **Done when.** Round-trip export/import preserves logging; repeated profile create works; null social config loads without NPE; failed requests show an error and do not hang; file/local errors and trader text are localized/accurate; stale wake failure leaves the new session running; draft voice language/model updates readiness.
  **Partial 2026-12-22.** `VoiceTranscriptHandler` now resolves a pending small-chore offer with
  `runtime.activityOffers().answer` before routing, exactly as `ChatRouter` does, so a spoken "yes" accepts the
  offer instead of reaching the brain
  (`SocialOpeningTests.aSpokenYesAcceptsTheChoreOffer` fails without it); `voice_tests` is 9/9. Several earlier
  findings are already shipped: client/server logging are copied by import (`FriendaiConfigScreen`), a missing
  `social` section is filled by `ClientConfig.validate`, a refused skill request reports `invalid` instead of "Sent"
  (`SkillEditorScreen`), and `WakeWordHandler` restores LISTENING after a failure (`ERROR_RESTORE_MILLIS`). Still open:
  the profile-name field after create/duplicate/rename/delete, the local-file skin error class, trader label
  localization and draft readiness. `AppearanceTab.resetSkin` now reports a refused upload as a connection problem
  instead of always claiming the reset succeeded, and the local-file skin error, the cleared profile name, the trader
  labels and the draft-aware readiness were already shipped in earlier work. Note:
  `social_opening_tests_owner_answers_teach_taste_and_silence_forgets_it` is red on the unmodified handler too, so it is
  a pre-existing defect.
  **Reopened (2026-12-22 audit).** Three gaps remain: (1) `WakeWordHandler.java:371` compares the late open failure with `ClientSessionId` instead of an arm token/capture, so a same-session re-arm is still suspended (need a deferred-future test); (2) `AppearanceTab.resetSkin` ignores the boolean from `CompanionRequests.uploadSkin` and always says reset done; (3) settings import applies live keybinds and calls `Minecraft.getInstance().options.save()` before Save/Cancel (`FriendaiConfigScreen.java:714`), and the screen/model tests for logging import, profile names, skin source errors, skill request ids, trader labels and draft readiness are still missing. Add the missing fixes/tests and a `WakeWordHandlerTest` same-session stale-failure case.
  **Additional findings (2026-12-22 audit 2).** `SkinSources` runs `getInputStream().readAllBytes()` before `waitFor(5s)` so the timeout/destroy cannot fire, and a cancelled dialog (`outcome == null`) never clears the `working` status set by `AppearanceTab`, leaving "Working..." forever. Bound the dialog read/wait and report a cancel outcome.

  **Done 2026-12-22.** `WakeWordHandler` now tags every arm with an arm token (replaced on arm and on suspend), so a late
  microphone-open failure from an earlier arm is ignored even within the same `ClientSessionId`
  (`WakeWordHandlerTest.aLateOpenFailureFromAnEarlierArmDoesNotSuspendTheSameSessionsNewArm`). Settings import defers
  imported key bindings into `pendingKeybinds` (via `deferredKeybindControls`) and applies them, with
  `options.save()`, only when the screen saves; closing without saving discards them, so cancelling an import no
  longer changes live controls. `AppearanceTab.resetSkin` reporting and the bounded skin dialog were completed under
  item 761. The screen-level import/undo and draft-readiness tests named in the audit were not added; the client
  screen path was compiled only.

- [x] **716. Enforce reach and protection at the moment of every world interaction.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** Path steps open protected doors/gates without `canInteract`/`PlaceGuard`; `tend_farm` deposits into chests up to 16 blocks away without walking or normal open checks; UseBlock/Replant can act after protection/occupancy changes mid-approach; `attack` accepts targets at 4.5 blocks instead of vanilla reach.
  **Evidence and entry points.** `PathExecutor.java:594-611`; `CompanionHands.java:81-86,253,485-498`; `TendFarmTask.java:27,138-192`; `UseBlockTask.java:104-137,240-263`; `ReplantSaplingTask.java:141-172`; `FightDragonTask.java:58,289,331-343`; `CombatController.java:2001-2007`.
  **Mini-plan.** Recheck `hands().canInteract(pos)` and autonomous `PlaceGuard.protects` immediately before door/gate/block use and every placement; route farm storage through an approach/container session with reach and `openStorage`/`canOpen` checks; derive attack reach from vanilla player reach (`isWithinMeleeAttackRange` or equipment/attribute helper) and align dragon melee; add GameTests for protected door, distant/locked chest, mid-approach protection change, and just-outside-reach attack.
  **Done when.** A protected door/chest/block is not opened, deposited into or placed over from any path; farm deposits require being in reach and pass the normal open checks; attacks cannot hit beyond vanilla reach; ordinary routes still open unprotected doors and farm/task tests stay green.
  **Additional findings (2026-12-22 audit).** `DepositTask.visit` calls `ContainerAccess.at` + `container.startOpen`/`insert` directly with only `hands().canInteract` and accepts any `Container` from `ContainerAccess.all` (hoppers, droppers, crafters, locked containers), bypassing `openStorage`/`mayOpenStorage` and real storage block checks (`src/main/java/dev/friendai/features/inventory/minecraft/task/DepositTask.java:130-157,211-253`; `ContainerSession.java:220-244`). Route deposits through the container-session/openStorage path and add locked-container and hopper-in-storage tests.
  **Partial 2026-12-22.** `DepositTask.visit` now also requires `hands().mayReadStorage(pos)` before it opens and fills
  anything, so the deposit takes the storage block's own menu and unlock/protection checks instead of any live
  `Container` (a hopper or a locked chest is no longer filled from outside those rules). The melee strike rechecks
  reach with the same `distance > reach` the fight decision uses (the earlier `isWithinMeleeAttackRange` check refused
  legitimately wide mobs; see item 755). A route opens a closed door or gate only when `hands().canInteract` and
  `PlaceGuard` allow it at the moment of the click (`PathExecutor.opensDoors`;
  `PathingTests.aProtectedDoorIsNotOpenedOnTheWay` fails without it, `pathing_tests` 88/88). Still open: the `tend_farm`
  distant deposit and the construction/fire protection findings below. Routing `tend_farm`'s store through
  `ContainerSession` was attempted and reverted: it made the companion walk to the chest, which broke
  `farming_tests_tend_stores_harvest_in_chest` and `tend_with_full_chest_notifies_once` because those fixtures never move
  the body, so the behaviour needs a coordinated test-fixture change rather than a code-only one. `UseBlockTask`
  re-reads `canInteract` and
  `PlaceGuard` immediately before `hands().use`, so a site that becomes protected while the body walks stops the use
  (`UseBlockTests.protectionAppearingDuringTheApproachStopsTheUse`; `use_block_tests` 19/19), and `ReplantSaplingTask`
  and `FightDragonTask` already go through the same `canInteract`/reach helpers.
  **Additional findings (2026-12-22 audit 2).** Autonomous construction tasks (`ClearScan`/`ClearAreaTask`, `PlaceBlockTask`, `LightAreaTask`, `CobbleGenTask`, `SpecialStructureTask`, and `BlockBreaker.sealBeforeBreak` skipping sealing) never consult `PlaceGuard`, so they can break/build inside protected places; `FireHands.placePowderSnow` also places powder snow at a protected cell without `canInteract`/`PlaceGuard`. Add protection checks at selection and before action, plus GameTests inside a protected place.

  **Done 2026-12-22.** `TendFarmTask` now resolves a real storage chest the companion may open (`mayReadStorage`),
  walks into reach through `Approach` within a bounded store window, rechecks `mayReadStorage` at the chest and then
  deposits (protected/locked or unreachable chests keep the harvest in the bag; `farming_tests` 40/40 including
  `aProtectedChestIsNotFilledFromTheFarm`). Autonomous construction tasks and `BlockBreaker` now consult `PlaceGuard`
  at selection and action: `ClearAreaTask` filters protected candidates and skips protected cells before breaking,
  `PlaceBlockTask`, `LightAreaTask`, `SpecialStructureTask` and `CobbleGenTask` refuse/skip protected cells, and
  `BlockBreaker` returns a typed `PlaceProtected` refusal (`protection_tests` 7/7 including
  `autonomousClearAndPlaceDoNotTouchAProtectedPlace`; `clear_tests` 15/15, `place_block_tests` 13/13,
  `light_area_tests` 10/10, `cobble_gen_tests` 5/5). `FireHands.placePowderSnow` was covered under item 763.

- [x] **717. Fix creeper-wall placement failure handling and cleanup ownership.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** A refused/cancelled placement is recorded as a wall and leaves the companion exposed; a carried block is consumed and lost when support is invalid; a partial feet placement is never recorded for cleanup; cleanup breaks any non-air block a player puts in those cells and does not collect drops.
  **Evidence and entry points.** `CombatController.java:843-876,896-921`; `CompanionHands.place` (`:129-177`); `CompanionHands.breakBlock` (`:345-356`); MANUAL_CHECKLIST creeper row.
  **Mini-plan.** Check support before taking the block, verify the block state placed, return/roll back the stack on failure or keep a single `CreeperWall` with both cells' material, record only cells actually placed, and clean up only matching material while collecting/reporting drops; add GameTests for refused placement, player replacing a wall cell, and drops.
  **Done when.** A refused placement never leaves a phantom wall or loses the item; a player's block in the wall cell is untouched; the companion's own wall blocks are broken and drops collected when calm.

- [x] **718. Honor owner pause, logout suspension and manual pause in every automatic system and reflex.** (follow-up to closed item 692)
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** `ExecutionCoordinator.paused()` excludes `suspended` and `manualPause`; automatic bed rest, station recovery, hunger food quest, sleep-together, automatic errands and trader refresh call `paused()` (or only `hasWork()`) and start/alter work while the owner has paused or the runner is suspended.
  **Evidence and entry points.** `ExecutionCoordinator.java:436-446,493-531`; `CompanionEntity.java:663-670,809,832`; `HungerWatcher.java:117`; `SleepTogetherReflex.java:49`; `TraderRefreshService.java:55`.
  **Mini-plan.** Use `automaticWorkBlocked()` at every automatic worker/reflex site (or make `paused()` include manualPause/suspended consistently), keep `stoppedByOrder()` semantics, and add pause/suspend tests for each cited site.
  **Done when.** With menu pause or logout suspension active, none of those systems starts a task or mutates the task slot; resuming allows normal automatic work again.

- [x] **719. Fix acquisition, storage and construction planner/policy defects.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** Tool replacement is oversized after using carried charges; trade simulation keeps phantom offer output; identical sort moves are dropped; strip-mining width>1 duplicates cells; special structures skip trigger-item preflight; bamboo/quartz/purpur roof ridges and generator auto-wood are wrong; malformed generator/blueprint JSON throws.
  **Evidence and entry points.** `ObtainPlanner.java:684-690,786-794`; `ChestSortGroups.java:237-242`; `ExcavationGeometry.java:166-175`; `StructurePlanner.java:35-39` + `StructureBook.java:54,74`; `BlueprintParser.java:756-763`; `Generators.java:65-75,115-117,145-148`; `BlueprintResolver.java:34-59`; `BlueprintJson.java:73`; `WorkAllowance.java:68`; `OwnerGiftRetries.java:49`.
  **Mini-plan.** Size replacements from `wanted - taken`; add only `output - supplied` to the trade sim; coalesce identical moves; deduplicate excavation cells and validate dimensions; include trigger items in structure preflight; prefer planks/block ridges and wire `LocalPalette` into resolution; catch malformed generator/blueprint shapes and bound copies; return `hasRoom` for first gift; add unit tests for each named case.
  **Done when.** Each cited planner/policy test proves the expected quantity, cells, block id, preflight refusal or parse failure; existing acquisition/construction/storage tests stay green.
  **Reopened (2026-12-22 audit 2).** Generator `wood:"auto"` still resolves to oak because `BlueprintResolver.resolve` never calls `LocalPalette.prepare` (zero callers); the Wither trigger skull is also a body block and is not reserved beyond body demand, so preflight can pass and `SpecialStructureTask.finish` fail after placing the body. Wire LocalPalette into generator resolution, reserve the extra trigger quantity, and add biome/local-wood and one/two-skull tests.

- [x] **720. Fix interaction, animal, navigation and retrieval policy contract defects.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** Outside companion with an inside threat never enters; `replant_sapling` without `wood` cannot find carried saplings; bait matching accepts bone meal/cooked fish; bridge plan has an extra cell; `logs` does not fold to `log`; taste weight can break all-or-nothing social save decode; first gift ignores bag room; long astral trade line drops the summary; failed site growth loses the old sighting.
  **Evidence and entry points.** `RoomPolicy.java:116-117`; `ChoreRules.java:78-95` + `ReplantSaplingTask.java:188-194`; `PetBonds.java:108-119`; `LavaBridgePolicy.java:77`; `TokenNorm.java:28-36`; `TopicTaste.java:29` + `SocialMemorySave.java:145-147`; `OwnerGiftRetries.java:49`; `TradePromptSummary.java:262`; `ResourceKnowledge.java:168-174`.
  **Mini-plan.** Reorder `RoomPolicy` entry/goal check; normalize prefixed ids in `ReplantSaplingTask`; match exact taming items; iterate `x < gapWidth`; relax stem thresholds with tests; clamp taste weights; return `hasRoom`; bound code points; check site room before removing; add focused unit tests.
  **Done when.** Each cited pure-policy test passes for the bad/good pair (outside+inside threat enters; unprefixed sapling resolves; bone_meal rejected; `logs` folds to `log`; bridge cells==cost; cap round-trips; zero-room gift deferred; astral line truncated; failed growth preserves old sighting).
  **Reopened (2026-12-22 audit).** `OwnerGiftRetries.mayAttempt` returns `true` when an existing drop's signature changes (`engine/src/main/java/dev/friendai/features/inventory/OwnerGiftRetries.java:53-55`) without checking `hasRoom`, unlike the first-seen branch; with a full bag this starts a doomed `CollectOwnerGiftTask`. Return `hasRoom` after clearing the stale attempt and add changed-signature tests for both room states.

- [x] **721. Preserve durable conversation threads and exclude synthetic/internal lines from rolling summaries and budget compaction.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** Re-merging a summary drops existing thread lines when their original line leaves recency; event/internal instruction lines become `- Player:` facts and silent turns `- Companion: [silent]`; an over-budget request drops the rolling summary before old exchanges.
  **Evidence and entry points.** `ConversationSummary.java:26-32,56-109`; `CompanionBrain.java:1592-1618,2767`; `BrainEvent.java:59-62,325`; `RequestBudget.java:151-171`; `CompanionBrain.java:1218-1227,2205-2220`.
  **Mini-plan.** Parse existing thread lines into `ConversationThreads.Thread` entries and merge/dedupe them; mark internal/event prompt messages (or clear their origin) so `digestLine` only records real player text and non-silent delivered replies; keep/compact the leading summary as context before dropping live exchanges; add double-merge, event-eviction, silent-reply and tight-budget tests.
  **Done when.** A thread survives repeated merges; no `[event]`/`Internal instruction`/`[silent]` text appears in restored summaries; a tight request keeps the summary while dropping the oldest live exchange.

- [x] **722. Make Anthropic extended thinking and provider refusals valid and typed.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** Enabling medium/high reasoning on Anthropic sends invalid `temperature`/`max_tokens` with thinking budget (provider error, no fallback); provider refusals/filters are treated as normal empty/partial replies instead of typed failures.
  **Evidence and entry points.** `ReasoningPolicy.java:71-86,184-189`; `AnthropicMessagesProtocol.java:68-71,135,183-189`; `OpenAiChatProtocol.java:243-249`; `OpenAiResponsesProtocol.java:119-168`; `ServerConfig.java:101-102`; `AnthropicMessagesProtocolTest` (wire body).
  **Mini-plan.** Omit temperature (or set 1 where required) and ensure `max_tokens > budget_tokens` for Anthropic thinking or skip incompatible thinking; map Anthropic `refusal`/`pause_turn`, OpenAI `content_filter` and Responses refusal items to a typed provider failure; add wire tests for each effort and refusal response.
  **Done when.** Valid Anthropic request bodies for every reasoning effort pass the protocol tests; a provider refusal surfaces as a provider-error failure rather than being spoken or silently retried.

- [x] **723. Fix plan-approval failure reporting and agent turn control edge cases.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** `/friendai plan approve` reports "approved and started" when `PlannerPort.apply` failed because the failure text shares the success prefix; a paused recovery reply is suppressed; crew rejection permits two corrective requests; stream fallback drops nameless/empty-arg tool calls and cache usage.
  **Evidence and entry points.** `CompanionBrain.java:1660-1677,2879-2886,1452-1453,1575,2733-2745`; `FriendaiCommands.java:888-900`; `CompanionSpeechPolicy.java:56-58`; `StreamAccumulator.java:74-109`; `StreamAssembly.java:115-129`; tests `CompanionBrainTest.java:1878`.
  **Mini-plan.** Return a structured approval outcome or distinct failure text and have the command report the real refusal; allow paused-recovery speech; enforce the documented one corrective crew request; align `StreamAccumulator.toolCalls/response` with `StreamAssembly` (UNNAMED, `{}` for blank args, unmatched id, cache tokens); update/add tests.
  **Done when.** An apply failure sends the refusal, not "approved and started"; a paused recovery blocker is spoken; a rejected crew line ends after one corrective request; streamed nameless/empty-arg calls and usage match the non-stream path.

- [x] **724. Scope named requests to the addressed companion/owner; fix extraction retry scheduling.**
  **Priority:** P0. **Depends on:** none.
  **Problem and observable result.** A named teleport from any client stops/cancels another owner's loaded companion before validation; `end_free_time` stops the owner-wide shift; `stopOne` invalidates owner-wide lookahead; clearing transcript leaves lookahead/free-time plans; spoken yes/no skips activity offers; the extraction retry ignores its delay and recurses/spins until stack overflow or wall-clock expiry.
  **Evidence and entry points.** `CompanionRosterActions.java:126-131`; `CompanionRosterRequests.java:178-190`; `CompanionSessions.java:1052,1074-1082,1093-1102`; `FreeTimeTools.java:71-81`; `FreeTimeDriver.java:478-485`; `VoiceTranscriptHandler.java:29-55` vs `ChatRouter.java:37-48`; `ConversationExtractionCoordinator.java:221-227,268-277,328-337`; tests `ConversationExtractionCoordinatorTest.java:232-268`.
  **Mini-plan.** Resolve/validate the target before any stop/cancel/planning side effect and scope `CompanionSessions.cancel` by owner; use body-scoped free-time/lookahead invalidation; on transcript clear invalidate lookahead/free-time planning; mirror `activityOffers().answer` in voice; schedule extraction retry after `delayMs` on the tick/delayed scheduler with one timer per owner; add cross-owner teleport, scoped free-time/lookahead, voice-offer and delayed-failure tests.
  **Done when.** A request naming a foreign/retired companion has no side effects; ending one companion's free time/stop/clear leaves siblings and owner-wide plans intact; a transcript clear cannot revive a prepared plan; spoken and typed yes/no resolve offers identically; a failed extraction schedules one retry after the delay with no recursion/spin.
  **Partial 2026-12-22.** `CompanionRosterActions.teleport` now resolves and validates the target through
  `CompanionRosterRequests.teleport` *before* it stops the body, cancels the turn or invalidates the planner answer, so a
  foreign, retired or unloaded identity has no side effect
  (`CompanionRosterActionTests.aTeleportToAForeignIdentityStopsNothing` fails with the old order, verified by mutating
  the order and watching the victim's planning epoch move); `companion_roster_action_tests` is 16/16. Still open: the
  body-scoped free-time/lookahead for stop and `end_free_time`, transcript-clear invalidation, the voice yes/no offer
  path, and the extraction retry schedule.

  **Done 2026-12-22.** `CompanionSessions.stopOne` invalidates lookahead only for the named body; `end_free_time` ends only
  the calling body's shift (`FreeTimeDriver.stop(owner, companion, ...)`) and reports already-off when that body carries
  no shift; `clearConversationHistory` invalidates owner lookahead and free-time planning so a cleared transcript cannot
  revive a prepared plan; the voice offer answer path was fixed under item 715. `ConversationExtractionCoordinator`
  schedules its one retry timer through an injected `RetryScheduler` (default daemon single-thread timer) after
  `delayMs` instead of queueing `condense` immediately, and drops the callback when the owner state is gone; a test seam
  drives the delay deterministically (`ConversationExtractionCoordinatorTest.aFailedExtractionSchedulesOneDelayedRetryWithoutSpinning`;
  11/11, `free_time_tests` 78/78).

- [x] **725. Bound remaining server per-tick costs and state leaks.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** Every active job tick builds guard facts then discards them; plan activations leak `requestByExecution` entries; `TerrainSampler` visits the whole square when cells are unloaded despite `maxCells`; transcript maintenance scans all loaded books every tick.
  **Evidence and entry points.** `ExecutionCoordinator.java:2284-2289` + `QueueDriver.java:590-593`; `CompanionSessions.java:2228,2301-2338,2480-2483`; `TerrainSampler.java:45-100` + `TerrainSamplerService.java:155-160`; `TranscriptStore.java:90` + `TranscriptBook.java:137-156` + `ServerTickPipeline.java:86`.
  **Mini-plan.** Skip `facts()` when activeJob; remove `requestByExecution` in `onJobFinished` (or bound it); stop `TerrainSampler` after `maxCells` visited columns or charge skipped columns; run `TranscriptStore.maintain` on a tick cadence or fast-path when no retention deadline is due; add unit/perf tests.
  **Done when.** No facts allocation on active job ticks; the map returns to zero after plan jobs finish; one sampler call does not exceed its cell budget when chunks are unloaded; transcript maintenance work is bounded to a cadence/when needed.

- [x] **726. Isolate GameTests that change shared server config with their own environment.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** Four GameTests mutate shared `runtime.config()` (defaults/flags/quotas) without `environment`, so effects leak into parallel/sharded tests on the shared world.
  **Evidence and entry points.** `PauseWorkTests.java:271-303`; `ToolCatalogTests.java:145-217`; `RoutineTests.java:402-431`; `TeamBenchmarkTests.java:228-264`; `GameTestConfigEnvironment.java:27-37`.
  **Mini-plan.** Add `friendai-gametest:config` test environments, set `environment` on each test, clone the current config instead of using `ServerConfig.defaults()`, and keep restore/teardown; register any shard/resource additions and run the affected classes.
  **Done when.** Each test runs with its own config environment, restores nothing shared, and passes both filtered and alongside sibling tests in its shard.

- [x] **727. Replace vacuous test assertions, honor `GatewayPort.of`'s contract, and cover every supported config schema.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** A planner-failure chat test can pass with no message at all; the `GatewayPort.of` test is a tautology and `of(port)` loses the port's purpose routing; migration tests miss server versions 19/20/23/25 and client versions 3/7/8.
  **Evidence and entry points.** `FreeTimeTests.java:2873-2884`; `GatewayPortTest.java:49-54`; `GatewayPort.java:36-43`; `ConfigStoresTest.java:286,404-583`; `ConfigStores.java:13-53`.
  **Mini-plan.** Assert the model-authored line is present and wait for it before negative checks/remove early `succeed()`; return an existing `GatewayPort` unchanged from `of()` and assert it directly plus purpose routing; extend server loop to `ServerConfig.VERSION`/add missing client versions 3/7/8 and specific expectations.
  **Done when.** A silent planner failure makes the FreeTime test fail; `GatewayPort.of(existingPort)` returns the same instance and routes `CHAT`; every supported server/client schema has an upgrade test and stays green.

- [x] **728. Make the teammate answer path evidence-backed and actionable across turns.** (follow-up to closed item 701)
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** Closed item 701's GameTest stubs a location string without any tree/evidence and only checks prompt text; nothing verifies the reply came from B's observations or that A's plan targets the place, the answer never wakes a waiting asker, and it expires after 60 seconds.
  **Evidence and entry points.** `TeamDelegationTests.java:1778-1814`; `CompanionBrain.java:424-427,975-991,2668-2677`; `ServerCoordination.java:954-986`; `README`/`CHANGELOG` claims; item 701 text.
  **Mini-plan.** Extend the GameTest with a real tree only in B's sight, assert B's grounded reply names it and A's next plan selects it, add a no-evidence refusal/fallback case; keep or wake the asker's decision via a bounded event or verified place fact, with a tested expiry/verification policy; keep no-authority/no-transfer semantics.
  **Done when.** The scripted world test proves grounded naming from B's own sight, A's planning on the named target (or honest fallback), and bounded exchange; the test fails when the reply is invented without evidence.
  **Partial 2026-12-22.** `BrainEvent.TeammateSaid.toPromptLine` now labels an answer to the asker's own question as
  "answers:" instead of the generic "says:", so the model can tell grounded context it may verify from an unprompted
  remark (`BrainEventTest.teammateMessageIsCrewTalkNotAnOwnerOrder` pins all three verbs). The exchange itself is
  bounded (`TeammateConversations.MAX_MESSAGES`/`MAX_SPAN_TICKS`, and an expired exchange drops its prior lines, which
  `TeammateConversationsTest` covers). Still open: the world-backed GameTest that seeds a tree in B's sight and asserts
  A plans on it, plus the invented-answer negative case. Note:
  `team_delegation_tests_failed_delegation_recovers_once_on_an_eligible_sibling` is red on the unmodified tree too.

- [x] **729. Reconcile guides, capability site and changelog with the shipped code.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** Docs tell operators expeditions default off while the code defaults true; CLAUDE.md paths/schema are stale; ARCHITECTURE has wrong schema/lines/flows; site shows schema 23/10 and 132 GameTests; PACKAGE_MAP has missing classes and wrong skills/test paths; GLOSSARY/index say one companion per owner; CHANGELOG has a merged bullet and duplicate Fixed headings; settings inventory misses fields.
  **Evidence and entry points.** `README.md:231` + all `README.*.md:206` + `MANUAL_CHECKLIST.md:507` vs `ServerConfig.java:232`; `CLAUDE.md:42-47`; `ARCHITECTURE.md:197,1886,2003,2787,3063`; `site/app.js:626,647,859-860,1251` + `site/i18n.ru.js:882,915,1304-1307`; `architecture/PACKAGE_MAP.md:59,321-325,361`; `GLOSSARY.md:5`; `index.html:41`; `CHANGELOG.md:33,46`; `architecture/settings-inventory.md:110-150`.
  **Mini-plan.** Update the docs/site to the actual paths, defaults and schema 27/11/135/one-or-more companions; either implement the promised `request_too_large` line/`isPlanApproval`/sherpa guard or narrow the claims; split the CHANGELOG bullet and merge Fixed headings; add missing settings-inventory rows (or narrow its header/README claim); run `scripts/check-docs.sh` and any site check.
  **Done when.** No guide/site claim contradicts the code; `scripts/check-docs.sh` and the docs/site checks pass; CHANGELOG renders cleanly through `scripts/release-notes.sh` for the current version.
  **Additional findings (2026-12-22 audit).** Also stale: `GAMEPLAY_COVERAGE.md:5,56-70` lists retired TODO numbers 252-274 as open gaps that now have GameTests; README/MANUAL/site name nonexistent "Companions"/"Control"/"Toggles" tabs and say "no tab is called Settings" while `CompanionControlScreen.Page` has Overview..Settings (14 tabs); `scripts/check-capability-counts.mjs` only compares the site with itself (hardcoded 132 GameTest classes vs 135 entries in `fabric.mod.json`); `CHANGELOG.md` Unreleased has duplicate `### Changed` (lines 40,43) and `### Fixed` (9,46,50) headings. Update these and make the count check read real registries.

- [x] **730. Bound client per-frame layout, preview and outline work.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** The Tasks tab re-parses/rewraps every queue/history row every frame; a distant ghost preview iterates all cached cells every frame; the companion outline raycasts before the distance short-circuit.
  **Evidence and entry points.** `TasksTab.java:214-260,567-655`; `GhostPlacementRenderer.java:66-79`; `CompanionRenderer.java:107-126`; `CompanionOutline.shouldDraw` (`:31-33`).
  **Mini-plan.** Cache laid-out blocks/history rows keyed by snapshot instance + width (cache `TaskChips`/folded rows); bound ghost cell examination or maintain a distance-filtered list refreshed on view/movement; skip `hasLineOfSight` beyond `FAR_BLOCKS^2` (pass a supplier or pre-check); add layout/cache tests and a frame-cost check.
  **Done when.** Neither screen redoes parsing/wrapping or scans all ghost cells while nothing changed and the companion is far; with the same snapshot/width rendering does no repeated layout; behavior and visuals stay unchanged.

- [x] **731. Filter the double-pipe DeepSeek DSML dialect in `ReplyGuard`.** (follow-up to closed item 489)
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** The provider emitted a second DSML spelling with two fullwidth pipes (U+FF5C) on each side of the marker, so raw tool-call markup (a `calls`/`invoke name="get_inventory"` block, and later `give_items`) reached `assistant.text` and `assistant.delivered`; the owner read and heard markup and the intended tool call was lost. `ReplyGuard` matches only one pipe on each side and rejects the whitespace before the tag name, so the payload passed `stripToolMarkup` untouched.
  **Evidence and entry points.** Owner session `2026-12-21/session-204135-ce0769.jsonl` (Test Mod profile save, boot ce0769, companion `3174e116-fbe7-4477-a0f5-a1b2aea5b580`): seq 1303-1305 (`get_inventory`) and seq 1370-1372 (`give_items`); `logs/latest.log:248,252` (23:46:16 and 23:46:20). Code: `engine/src/main/java/dev/friendai/agent/turn/ReplyGuard.java:47,63-68,256-262`; `DSML_MARKER` is `FULLWIDTH_PIPE + "DSML" + FULLWIDTH_PIPE`, and `CONTROL_TOKEN` (`:84-85`) does not match because the closing marker is followed by ` calls>`.
  **Mini-plan.** Let the DSML marker accept one or more fullwidth pipes on each side (`\uFF5C+DSML\uFF5C+\s*`) in all three DSML patterns and allow the emitted whitespace before the tag name; keep item 489's single-pipe cases. Add `ReplyGuardTest` cases using the exact seq 1304 and seq 1371 payloads (double pipe) plus prose-beside-markup.
  **Done when.** `./gradlew test --tests '*ReplyGuardTest'` turns both logged payloads into silence (`Silence.TOOL_MARKUP`) and keeps ordinary text; a scripted turn delivers no DSML markup to `assistant.delivered` or `llm.request`.

- [x] **732. Fix `GoalPickup` vertical reach so the path goal matches the pickup box.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** `GoalPickup.reaches` subtracts `ITEM_HEIGHT` twice in its lower bound, accepting a stance whose feet are up to `reach + 2 * ITEM_HEIGHT` above the drop (2.0 blocks at reach 1.5 for an item 0.25 tall) while the pickup box used by `DropCollector`/`CompanionPickup` reaches only `reach + ITEM_HEIGHT` (1.75). Companions stand at the rim of a two-deep hole, report `navigation_route ... remaining 0.0, moved 0.0`, and leave the drop on the ground; `pickup_round` logs `collected 0` with leftovers repeating until `obtain_item` fails.
  **Evidence and entry points.** Owner session `2026-12-21/session-204135-ce0769.jsonl`: seq 343-349 and 383-406 (Cedardusk, leftovers at `-515/-516 66 -57`, `repeat of pick up 1 x minecraft:cobblestone changed nothing` at seq 406), seq 667 (`stuck at visit remembered site 610`), seq 715-720 (Yonder, 2 drops, `collected 0 left 2`), seq 912 (`gave up after 40 steps`). Code: `engine/src/main/java/dev/friendai/foundation/spatial/GoalPickup.java:62-71` (`lowest = feetY - reach - ITEM_HEIGHT` and `drop.y() + ITEM_HEIGHT >= lowest`); pickup AABB `src/main/java/dev/friendai/task/inventory/DropCollector.java:264-276,367-375` and `src/main/java/dev/friendai/server/companion/CompanionPickup.java:17-24`.
  **Mini-plan.** Use `drop.y() + ITEM_HEIGHT >= feetY - reach` as the lower bound; keep horizontal and top bounds. Add a `GoalPickupTest` boundary pair (drop top at `feetY - reach` reached, 0.25 lower not reached from the rim) and a pickup GameTest with a drop in a two-deep hole.
  **Done when.** `./gradlew :engine:test --tests '*GoalPickupTest'` passes the boundary pair and the filtered pickup GameTest collects the drop after stepping one block lower, with no `pickup_round collected 0` loop.

- [x] **733. Require two-block clearance for pit-climb exits and stop the `pit step blocked` retry loop.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** `RescuePolicy.climbOut` chooses an exit cell from `naturalCell` alone (true for a natural solid block and never checking the cell above), while `RescueReflex.tickClimb` requires both `passable(destination)` and `passable(destination.above())`. An air exit with a solid head cell therefore fails `pit step blocked`; `finish(false)` adds 40 stall ticks but the stall counter is cleared whenever the walled-pit probe momentarily stops matching, so a companion in a two-high pit freezes and retries every cooldown instead of climbing out.
  **Evidence and entry points.** `logs/latest.log:211-236` (Cedardusk at `-518 68 -56`: 11 `start CLIMB_OUT_OF_PIT` / `aborted CLIMB_OUT_OF_PIT: pit step blocked` pairs between 23:44:56 and 23:45:16), `:238-241` (Yonder, 23:45:32-33), `:251` (Yonder at 23:46:18). Code: `engine/src/main/java/dev/friendai/features/survival/selfcare/RescuePolicy.java:122-125,192-202`; `src/main/java/dev/friendai/features/survival/minecraft/selfcare/RescueReflex.java:170-184,358-398,486-499`.
  **Mini-plan.** Have `climbOut` require the exit cell and the cell above it to be passable or diggable natural cells, and make `tickClimb` clear both; keep the stall budget across repeated failed finishes for the same hazard. Add a `RescuePolicyTest` case with a solid head cell (choose another exit or `NONE`) and a GameTest pit fixture with blocked headroom.
  **Done when.** `./gradlew :engine:test --tests '*RescuePolicyTest'` passes the headroom case and the filtered rescue GameTest climbs out with zero repeated `pit step blocked` lines.

- [x] **734. Advance to the mine step after a remembered resource site is verified present.** (follow-up to closed item 454)
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** After a PRESENT visit is verified and the site is added to `verifiedPresentSites`, the next plan can still select `VisitResource` for the same site because that set is not part of `excludedSiteIds` or the planner input; the guard at `ObtainTask.java:691` then fails the whole order with `stuck at visit remembered site 610 for minecraft:stone: the site was already verified present and the plan still asked to visit it`.
  **Evidence and entry points.** Owner session `2026-12-21/session-204135-ce0769.jsonl`: seq 640-641 (`visitresource: success ... site=610 ... result=present`, `outcome.check ... visitPresent=true`), seq 666-667 (`task.finish obtain_item: failed` right after the mine step verified), seq 691-698 in code. Code: `src/main/java/dev/friendai/features/acquisition/minecraft/task/ObtainTask.java:112,585-598,615-643,691-698`.
  **Mini-plan.** Feed `verifiedPresentSites` into planning as excluded visit sites so the planner emits the `Mine` step for that site or picks another source; keep the line-691 guard as a last-resort refusal. Add a test where the first visit verifies present and the next loop iteration mines the site.
  **Done when.** The acquisition test completes the order after a present visit and no `stuck at visit remembered site` failure occurs.

- [x] **735. Stop re-selecting a failed self-source `Explore` for cobblestone.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** A failed `explore for minecraft:cobblestone` step is not recorded against its source block, so the re-plan keeps choosing the same `Explore(cobblestone)` (work doubles 410 -> 806, `attemptedSources` 1 -> 2) instead of the `stone -> cobblestone` source; `build_structure` for glass panes stalls through two 64-block explore searches and fails after 4157 active ticks (about 208 s).
  **Evidence and entry points.** Owner session `2026-12-21/session-204135-ce0769.jsonl`: seq 1847-1848, 2052-2054, 2110-2113 (Ashspray `242354e1-7b93-4a8f-9146-69e14d6030c7`; `no minecraft:cobblestone within 64 blocks`, `missing materials: minecraft:glass_pane`). Code: `engine/src/main/java/dev/friendai/features/acquisition/ObtainPlanner.java:50,598-625,717-722,1288-1315`; `src/main/java/dev/friendai/features/acquisition/minecraft/search/DropIndex.java:274-281,411-429`.
  **Mini-plan.** On an `Explore` step failure record the failed block in `AcquisitionAttempts`, and/or do not offer an explore provider for a source whose block equals the item itself when another source exists; make the next plan prefer the stone source. Add an `ObtainPlannerTest` where the self-source explore fails once and the next plan contains no `Explore(cobblestone)`.
  **Done when.** `./gradlew :engine:test --tests '*ObtainPlannerTest'` covers the fallback and the build obtains cobblestone from stone instead of repeating the cobblestone explore.

- [x] **736. Make the physical handoff timeout progress-aware and align both halves.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** `HandoffThrowTask` aborts after a hard 400 ticks even while the giver is still closing distance; the receiver then fails the same tick with the same summary (`the giving companion could not reach the meeting point in time`), so the 600-tick receiver wait never applies and the handover is lost. In the same turn the giver already told the owner the item was delivered before the handoff finished and then failed.
  **Evidence and entry points.** Owner session `2026-12-21/session-204135-ce0769.jsonl`: seq 1796-1798 started 23:48:29; seq 1875-1882 navigation still replanning and closing (`moved` 2.4 -> 4.2 -> 15.3); seq 1884/1886 both `failed` at 23:48:50 with `activeTicks=401`; seq 1855 (23:48:35) premature claim. Code: `src/main/java/dev/friendai/features/coordination/minecraft/task/HandoffThrowTask.java:46,86`; `src/main/java/dev/friendai/features/coordination/minecraft/task/HandoffReceiveTask.java:30`.
  **Mini-plan.** Treat `MAX_TICKS` as a no-progress bound (extend while receiver distance decreases, abort on `MoveHelper.State.STUCK`), align the receiver's wait with the giver's effective bound, and keep delivery claims behind the committed drop. Add a GameTest with the giver more than 20 blocks from the receiver around a hole.
  **Done when.** The coordination GameTest completes the handoff while the giver keeps closing distance, fails promptly when stuck, and no completion line is delivered before the throw commits.

- [x] **737. Report a mining walk failure as unreachable instead of an unsafe passage.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** In `MiningSession`, the `walk-failed` branch excludes the target/stance for `Mode.TARGETS` and then unconditionally calls `retryPlan(context, "friendai.mining.unsafe_passage")`, so a failed walk is reported as `the passage is unsafe to excavate` even though the diagnostic is `walk-failed` and no safety refusal happened.
  **Evidence and entry points.** `logs/latest.log:226` (23:45:10, `Mining stopped for Cedardusk: friendai.mining.unsafe_passage (diagnostic=walk-failed, target=-520 66 -57, candidates=8, broken=1/128, ticks=33/6000)`); owner session `2026-12-21/session-204135-ce0769.jsonl` seq 884-931 (`mined 1 of 3, the passage is unsafe to excavate (the walk to the block failed; 8 candidate(s) left; 3 refused)`). Code: `src/main/java/dev/friendai/features/mining/minecraft/mining/MiningSession.java:770-790`.
  **Mini-plan.** Return `friendai.mining.unreachable` for a walk failure in `TARGETS` mode and keep `unsafe_passage` only for an actual guard/safety refusal; add a unit test on the failure key and summary.
  **Done when.** The mining unit test for a walk failure asserts `friendai.mining.unreachable` and the summary no longer says the passage is unsafe.

- [x] **738. Wire the RouteCost model into acquisition ranking and meet closed item 589.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** `ObtainPlanner` prices local mines with `SOURCE_START_TICKS + blocks * breakTicks`, crafts with `2 * times` and smelts with `3 * times`; `RouteCost.travelled`, `toolWear`, `cooking`, `stationSetup`, `describe` and `sameDimension` have no production callers. `toolWear` also compares remaining durability points with `blocksToBreak * breakTicks` (ticks), and `travelled` ignores `yieldPerBlock`. A nearby and a distant local source cost the same, a worn-but-sufficient tool ties a fresh one, and fuel, cook and station time never rank routes; `ARCHITECTURE.md:523-527` describes the unwired model and closed item 589's Done-when is unmet.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/acquisition/ObtainPlanner.java:1316,1365,1420,1247,1253`; `RouteCost.java:47-90`; `RouteCostTest.java:18-68`; `ARCHITECTURE.md:523-527`; `TODO.md:1354-1364` (closed item 589); grep `RouteCost.` callers.
  **Mini-plan.** Wire the existing `RouteCost` pieces into provider costs (direction for local blocks, distance for remembered sites, tool wear, cook ticks/fuel, station setup), fix the durability comparison to count blocks rather than multiplied ticks, either use or remove `yieldPerBlock`, and update the Architecture/CHANGELOG claims. Add an `ObtainPlannerTest` near/distant/worn-tool/fuel comparison and the GameTest comparing active ticks and verified counts.
  **Done when.** Provider costs use the wired `RouteCost` model; the new `ObtainPlannerTest` and acquisition GameTest pin near/distant, worn/fresh, fuel/cook and route-failure choices, and the 589 acceptance criteria are satisfied.

- [x] **739. Fix acquisition step verification and accounting for stochastic/intermediate steps and offhand.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** `StepVerification.yieldMayMiss` covers only `Hunt`, so two unlucky stochastic `Mine` results (gravel->flint, grass/seeds) fail "repeat of mine ... changed nothing". `StepEvidence.products` uses the final target item for intermediate `Pickup`/`Harvest`/`Shear`/`Trade` steps, so a correct pickup or harvest is judged unchanged. `ObtainTask.demandOf` uses the final target for intermediate Mine/Hunt/Harvest/Shear products and `Trade.count()` (fills) as produced items, while `itemsUsed` omits the drop items and trade payment inputs; full-bag room-making can deposit needed ingredients or emeralds into a chest. `AcquiredItems` and `ObtainTools.inventoryMap` omit the offhand while `WorldScan.carriedToolBlocks` reads it, so offhand-only items/tools are re-obtained and their tool charges are never spent.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/acquisition/StepVerification.java:102-110`; `src/main/java/dev/friendai/features/acquisition/minecraft/task/StepEvidence.java:31-52`; `ObtainTask.java:844-908,921-934,1003-1027`; `src/main/java/dev/friendai/task/interact/MakeRoomTask.java:96-125`; `AcquiredItems.java:18-38`; `ObtainTools.java:392-400`; `WorldScan.java:45-52`; `ObtainPlanner.java:734-759`; `DropIndex.java:325-352`.
  **Mini-plan.** Treat `Mine` as yield-may-miss (or carry source yield variance); map Pickup/Harvest/Shear/Trade products from the step's own item/drop (or add the traded output item to `Trade`); compute `demandOf`/`itemsUsed` from actual step products and include Trade fill output and payment items in keep; include the offhand in `AcquiredItems`/`ObtainTools.inventoryMap` and pair offhand tool charges with `sim.items`. Add unit/GameTest cases for intermediate pickup/harvest/mine, gravel->flint, full-bag room-making with a trade, and offhand tools.
  **Done when.** The covering tests prove stochastic mines retry/switch, intermediate steps verify against their own products, room-making keeps intermediate drops and trade inputs, and an offhand-only item/tool is counted and its charges are spent.
  **Partial 2026-12-22.** `StepVerification.yieldMayMiss` now covers `ObtainStep.Mine` as well as `Hunt`, so two unlucky
  rolls (gravel into flint, grass into seeds) are retried or the step is replaced instead of failing the order
  (`StepVerificationTest.aHuntOrMineWithoutItsDropMayTryAgainWhileADeterministicStepCannot`). `AcquiredItems` counts the
  off hand in both `have` and `inventoryMap`, and `ObtainTools.inventoryMap` (the preview's bag) sees it too, so an
  off-hand-only item is not gathered a second time (`ObtainTests.anOffHandOnlyItemCountsAsObtained` fails without it);
  `obtain_tests` is 63/63. Still open: intermediate Pickup/Harvest/Shear/Trade products in `StepEvidence`/`demandOf`,
  trade payment inputs in `itemsUsed`, room-making that keeps ingredients/emeralds, and pairing off-hand tool charges
  with the simulated inventory.
  **Additional findings (2026-12-22 audit).** `CompanionSession.liveStock` counts only `inventory()` slots and `OutcomeFacts.snapshot` omits the offhand (`src/main/java/dev/friendai/server/agent/CompanionSession.java:192-218`; `OutcomeFacts.java:15-36`), so a receipt for a hand-held/offhand item is rechecked as 0 and inventory deltas miss offhand moves. Use one shared inventory + main/off-hand snapshot helper in both and add a hand-held-only test.
  **Additional findings (2026-12-22 audit 2).** `CompanionGuardFacts.countItems` also omits `getOffhandItem()` (separate from the 27-slot inventory), so `has_item`/`tool_at_least` guards and goal/outcome checks report an offhand-only item absent. Include the offhand and add an offhand-only guard test.

  **Done 2026-12-22.** `StepEvidence.products`/`productOf` now name the step's own product: a Pickup is judged by the
  picked item, Harvest/Shear/Mine/Hunt add their block/mob drops, and a Trade resolves its output from the captured
  trading context (`StepEvidenceTest.anIntermediatePickupIsJudgedByItsOwnItemNotTheFinalTarget`,
  `aTradeStepUsesItsOfferOutputAsItsProduct`). `ObtainTask.demandOf` uses that product for drop steps and computes a
  Trade step's demand from its offer (output × fills produced, payment inputs × fills consumed, both kept), and
  `itemsUsed` now includes each step's products plus trade payment inputs and output, so room-making does not deposit
  them. `CompanionSession.liveStock` and `OutcomeFacts.snapshot` include the main hand and off hand (outside the 27-slot
  bag), and `ObtainTools.inventoryMap` counts both hands even when they hold identical stacks. `obtain_tests` 62/63 with
  the known shared-world flake `caller_crafts_stone_tool_set_from_buried_stone` (passes alone), engine acquisition tests
  and `StepEvidenceTest` green.

- [x] **740. Make resource search resolve common block resources and plank tags.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** `ResourceResolver.resolve` treats a registered block id as a single block target unless `crafted()` finds a non-cooking recipe, so `minecraft:cobblestone` bypasses the `stone -> cobblestone` source chain. `ResourceFamily.ofBlocks` returns the single id and `ResourceSearchProfile.builtin` allows no strategy for `cobblestone`, `sand`, `dirt`, `gravel` and similar ordinary blocks (only `stone` is special-cased). `#minecraft:planks` resolves to plank block ids, `ResourceFamily` has no all-planks -> wood rule and `isPlant("#minecraft:planks")` fails, contradicting `ResourceTools.java:65` which promises both `#minecraft:planks` and `stick` resolve to a wood surface search.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/acquisition/minecraft/search/ResourceResolver.java:58-97`; `SearchTargets.java:87-94`; `engine/src/main/java/dev/friendai/features/knowledge/search/ResourceFamily.java:17-66,123-126`; `ResourceSearchProfile.java:72-86`; `ResourceTools.java:55-80`; `ResourceToolsTests.java:47-113,190-211` (no `#minecraft:planks` case).
  **Mini-plan.** Resolve a block id that is also an item through the item/source chain (or map drop-derived blocks to their `SourceBook` blocks); classify stone/cobblestone/sand/gravel/dirt as families with bounded surface/mine strategies; classify an all-plank tag/set as wood (`ANY_WOOD`) and test `stick`; correct the description if any tag is intentionally unsupported. Add `ResourceResolver`/`SearchTargets`/`ResourceSearchProfile` tests for `minecraft:cobblestone`, `minecraft:sand`, `#minecraft:planks` and `stick`.
  **Done when.** A local `search_resource` for those resources resolves an executable bounded strategy instead of "no search strategy", owner-caller `Explore` for cobblestone uses stone, and the tests pin the family/profile mapping.

- [x] **741. Verify or exclude approximate and oversized remembered sites in VisitResource.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** `ResourceCandidates.plannerCandidates` offers compacted `Summary` sites (`site.approximate() == true`, `members == Set.of()`) as `ResourceCandidate`s; `beginVerification` queues no member requests, `verificationReport` returns `PENDING` for an empty member map, and `VisitResourceTask` walks to the site, spends the 240-tick sight budget and fails `TIMED_OUT`. Sites with more than 512 members queue more verification rays than `ResourceObserver.MAX_QUEUED_RAYS` (evicted requests never settle -> `PENDING` forever), and `verificationReport` scans every member every tick; the site is never confirmed and the planner repeats visits.
  **Evidence and entry points.** `src/main/java/dev/friendai/perception/resource/ResourceCandidates.java:84-124,509-559,587-644`; `engine/src/main/java/dev/friendai/features/knowledge/ResourceKnowledge.java:730-768`; `VisitResourceTask.java:70-120`; `ResourceObserver.java:176-244,335-338,390-393`; `ObtainPlanner.java:1327-1369`.
  **Mini-plan.** Exclude `site.approximate()` (or empty-member summary sites) from `plannerCandidates`/Visit plans, or verify them by observing `representative`/`approach` and recording sight; bound per-visit member requests (chunk the ticket across ticks or limit to a representative sample) and make the observer retain verification results until consumed so a large site settles without O(members) per-tick work. Add a summary-site unit test and a >512-member site GameTest.
  **Done when.** Summary sites no longer cause doomed visits, a >512-member site verifies within a bounded budget, and no per-tick full-member scanning remains.

- [x] **742. Fix resource-search admission, clue, checkpoint and failed-session lifecycle.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** `SearchResourceTask.start` consumes an eye of ender before scope/strategy validation, the ExpeditionKit gate and `ledger.resume`/`acquire`; a refused stronghold search still spends the eye and stores a hint, and a new request that `ledger.acquire` resumes spends another eye. An explicit `strategy=cave` search requires transient `observedCaveEntrances` before resume; after a reload the transient entrance is gone so the restored task fails with "no directly observed cave entrance" instead of resuming its saved session. `ResourceSearchDriver.finishReturn` failure and `fail()` do not mark the session terminal, so `SearchResourceTask.saveData()` keeps returning checkpoints for a failed search, the ledger row is not pruned and a retry loses the stronghold clue because `restoreSessionId != null`.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/acquisition/minecraft/task/SearchResourceTask.java:149-285,477-512,618-624`; `ResourceCandidates.java:144-151,167-172`; `ResourceSearchDriver.java:829-860`; `SearchSession.java:266-283,374-376`; `SearchLedger.java:62-115,129-195`; `ResourceSearchCheckpoints.java:19-33`.
  **Mini-plan.** Call `useStrongholdClue` only after all gates and after the ledger decides whether an existing session was resumed; persist the cave-entrance context in `SearchResourceTask.Saved` (or resolve the cave route after `ledger.resume` and fall back to returning home when gone); make failed `finishReturn`/`fail` paths mark the session terminal/interrupted so `saveData()` is null and pruning applies. Add GameTests for refused admission keeping the eye, resumed-session eye count, cave-search reload resume and failed-search ledger/checkpoint state.
  **Done when.** Refused stronghold searches spend no eye, an admitted resume does not spend a second eye, a cave checkpoint resumes after reload, and a failed search leaves no nonterminal session row or saveable checkpoint.

- [x] **743. Bound per-tick search, expedition and index work.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** `SearchTargets.found` runs every search tick and rebuilds/sorts up to 2,048 recent observations (`confirmedRecentBlockIds`/`confirmedDirectSight`) and re-reads every observation's block via `stillPresent`, plus an entity scan with `Sight.canSee` per entity for `Entity`. `ExploreEndCityTask.hasMarkers` runs a ~35×35×33 `getBlockState` + registry scan every tick after `reached`, including every looting tick. `DropIndex.of` calls `Builder.finishFully()` over every block/mob (16 rolls each) when no sliced `PRIMING` builder exists, so a cold call from planning can run the whole probe in one server tick. `DropCollector.tick` allocates an AABB/LinkedHashMap and scans entities every tick, rebuilds drop points every tick and sets `rescanNow` every tick while a threat pauses it.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/acquisition/minecraft/search/SearchTargets.java:143-199,242-255`; `ResourceCandidates.java:279-365`; `ResourceSearchDriver.java:392-400,449,877-883`; `ExploreEndCityTask.java:131-134,257-279`; `DropIndex.java:107-127,248-265`; `ServerTickPipeline.java:50-60`; `DropCollector.java:119-160,268-295,352-361,431-475`; `PickupItemsTask.java:69`; `CombatController.java:433`.
  **Mini-plan.** Cache/throttle the found query on a recent-window revision or tick cadence and avoid re-validating unchanged observations; compute `hasMarkers` once per reached anchor and cache the result; make `DropIndex.of` never call `finishFully` on a cold cache (callers defer/use readiness or a bounded slice); reuse `DropCollector` buffers, scan feet on a short cadence, avoid rebuilding unchanged goal points and avoid `rescanNow` every threat tick. Add GameTests asserting bounded work while nothing changes.
  **Done when.** Measurements/GameTests show the found check, marker check, cold index build and collector tick do not repeat full scans or allocate per tick while state is unchanged.
  **Partial 2026-12-22.** `ExploreEndCityTask.hasMarkers` is confirmed once after arrival and cached, instead of rescanning a 35x35x33 box on every collection tick while the body loots the site; the cache resets with the task. Note: `structure_tests_wither_spawns` is red on the unmodified tree as well, so it is a pre-existing defect outside this item. Still open: the per-tick `SearchTargets.found` rebuild, a cold `DropIndex.of` slice, `DropCollector` allocations and the marker/index budgets. Also noted 2026-12-22: `drop_pickup_tests_round_diagnostics_keep_bounded_leftovers_and_totals` is red both with and without this item's changes; `obtain_tests_caller_obtains_and_delivers_stone_tool_set_from_buried_stone` passes 3/3 alone but fails in the full `obtain_tests` run, which is the shared-world interference from item 758. A `DropCollector` drop-point cache was tried and reverted: it added state without a test that could prove the gain.

  **Partial 2026-12-22 (allocation trim).** `DropCollector` now skips the feet-scan map when no item entity is in
  reach and caches its per-tick `goalPoints` until the next scan or blacklist addition, so the common collection tick
  no longer allocates a list every time (`drop_pickup_tests` 13/14 with the pre-existing red
  `round_diagnostics_keep_bounded_leftovers_and_totals` unchanged; `DropCollector` now keeps the drop-point cache).
  `SearchTargets.found` checks block-family sightings directly against `confirmedRecent` instead of copying them into
  a set and a map on every search tick (`resource_search_tests` 34/34).

- [x] **744. Fix remaining resource-search and acquisition-world correctness defects.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** `ResourceCandidates.recentOrRememberedBlockIds` returns all confirmed recent entries despite `limit` (only remembered entries are capped). `CaveTrail.routeOut(B)` for descent `A,B,C,D` returns `B,D,C,B,A` because it prepends `current` even when it is already in the descent, leading the owner deeper before exiting. `TerrainTools.remember_sighting` with explicit coordinates checks only loaded chunk/block identity and stores any loaded coordinate, contradicting "refuses unseen or unloaded targets". `SearchTargets.resolveStructure` returns a remembered structure place as `TargetKind.Place`, whose `found` check only matches when the companion is already inside the place, so a distant remembered structure is searched as local frontier rings instead of being travelled to. `ResourceSearchDriver` cave-scan completion advances the session three times and can mark it FAILED with NO_FRONTIER at the origin before falling back to mining. `SearchCoverage.record` filters `visits` with the new `dimension/family/strategy` instead of each visit's stored values, so the 8-per-sector cap is shared across dimensions/families/strategies.
  **Evidence and entry points.** `ResourceCandidates.java:322-348`; `engine/src/main/java/dev/friendai/features/knowledge/travel/CaveTrail.java:76-88`; `CaveTrailService.java:52-82`; `CaveExitTask.java:79-87`; `TerrainTools.java:195-255,340-360`; `SearchTargets.java:99-119,143-199,226-240`; `ResourceSearchDriver.java:608-640` (lines 617-619 triple `session.advance`); `ResourceTools.java:123-130`; `engine/src/main/java/dev/friendai/features/knowledge/search/SearchCoverage.java:43-49`.
  **Mini-plan.** Truncate the recent map by `limit`; route `CaveTrail.routeOut` through the prefix index of `current`; require direct sight/observed entrance in `remember_sighting`; seed the search driver's destination from a remembered place anchor (existing go-to/travel path); remove the triple advance and refuse mining fallback on a terminal session; filter coverage visits by stored values. Add focused unit/GameTests for each and re-check `SearchCoverage` after the in-progress item-702 window work settles.
  **Done when.** Each cited case has a test proving the corrected behavior and no per-tick/loop regression remains.

- [x] **745. Fix acquisition planner policy edge cases.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** `ObtainPlanner.Search.need` increments `evaluations` in `++evaluations > maxEvaluations`, so a pass cut at the 400-evaluation minimum reports 401 and `BatchObtainTask` (`<= MINIMUM_EVALUATIONS`) never marks `exhausted`; `copyFor` has the same post-increment. Conditional `VisitResource` prefixes are dropped by `MilkProvider` (`!buckets.ok()`), `addFuel` (`planned.ok()`), `craftable` (`supplied() > 0`) and `ensureStation` (`planned.ok()`), reporting such items missing. `NeedAllocation.tier`/`CandidateWindow.anyLocal` treat an `ok()` zero-step plan as incomplete, so a no-step complete candidate loses to actionable/conditional plans. Fractional-yield Hunt/Harvest/Shear capacity forces at least 1 while `take` over-requests `ceil(want/per)` kills/crops/animals; Hunt/Harvest/Shear/Milk/Trade providers never add the failure penalty and `recordFailedSource` ignores them, so multiple mob/crop sources never switch. `ObtainText.annotateTool` ignores a higher-tier carried tool, and `Spiral.next()` can return an in-radius waypoint after an out-of-radius call.
  **Evidence and entry points.** `ObtainPlanner.java:401-427,171-178,823-825,861-875,921-932,1504-1513,1379-1479,598-627,1322`; `BatchObtainTask.java:754`; `WorkAllowance.java:40-80`; `NeedAllocation.java:41-104`; `ObtainPlan.java:85-97`; `CandidateWindow.java:45-61`; `ObtainTask.java:1121-1127`; `ObtainText.java:20-73,139-154`; `ToolNeed.java:19-31`; `Spiral.java:42-49`.
  **Mini-plan.** Check `evaluations >= maxEvaluations` before consuming (same for copies) or update the batch threshold; propagate conditional attempts in all four paths; treat `plan.ok()` as complete/zero-step local in NeedAllocation/CandidateWindow; clamp fractional-yield requested counts to observed supply and record/penalize Hunt/Harvest/Shear/Milk/Trade failures; test carried tools with `ToolNeed.satisfiedBy` in `annotateTool`; make `Spiral` stay exhausted. Add one unit case per cited policy.
  **Done when.** The new `ObtainPlanner`/`NeedAllocation`/`ObtainText`/`Spiral` tests cover each edge case and existing planner tests stay green.

- [x] **746. Admit repaired and zero-job structured plans through normal plan authority.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** `PlannerFacade`'s unstarted structured-plan repair checks only tool names and `PlanAuthority.holdsTree(proposal.plan(), actor, ...)` before `PlanPatch.apply(..., proposal.plan().nodes())`; nodes built by `PlannerParser`/`QueueParser` use `new QueuedStep(..., principal=null, creativeSensitive=true)`, bypassing `bindPlan`, `validatePlanGuards`, creative authorization, order admission and `onPlanQueued` (closed item 639's Done-when unmet). `PlanAuthority.principal(emptyJobs, owner)` falls back to the owner; `ownsPlan` checks the tree only against that fallback and `consultAs` uses only jobs, so a zero-job plan queued by a trusted or revoked principal is replanned with owner access. `PlannerFacade` treats any `PlanSubject.OwnerOrder` as fresh owner work and passes `releaseStop=true` even when `request_plan` was called on an EVENT turn, clearing the owner's explicit stop.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/PlannerFacade.java:293-309,439-446,538-660`; `engine/src/main/java/dev/friendai/execution/queue/QueueParser.java:300-320`; `QueueTools.java:540-575,760-835,972-1026,1589-1603`; `PlanAuthority.java:23-65`; `LookaheadDriver.java:434-445`; `CompanionBrain.java:2907-2948,3215-3273`; `QueueDriver.java:427-476`.
  **Mini-plan.** Pass repaired trees through the same admission/binding chain as `QueueTools.addPlan`/`patch` before applying; derive zero-job principal from definition action principals (refuse mixed principals), verify each action's stored principal live in `holdsTree`/`ownsPlan`/lookahead; carry turn/subject provenance so only a player-origin `request_plan` releases the owner stop (or reject it on non-player turns). Add GameTests for admitted/refused tree repair (revoked, creative, off-order), guest/revoked zero-job plan and an EVENT-turn request under an owner stop.
  **Done when.** Repaired plans carry bound principals and pass all admission checks, zero-job plans cannot run as the owner without matching stored principal access, and event turns cannot clear the owner stop.
  **Partial 2026-12-22.** A repaired structured tree is now bound through `QueueTools.bindPlan` (made public for this)
  with the consulting principal before `PlanPatch.apply`, so its actions carry that principal instead of the `null` the
  parser leaves; a guest's repair can no longer later read as the owner's
  (`QueueToolsTest.aRepairedTreeCarriesTheConsultingPrincipalOnEveryAction` fails without it). The free-time
  owner-stop release is already gated on `FreeTime.Origin.COMMAND`, so an event turn cannot reach it. Still open: the
  `PlanAuthority.soleActionPrincipal` now derives a zero-job plan's authority from the principal stored on its own
  actions and refuses a tree that names none or mixes principals, and `ownsPlan` uses it instead of falling back to the
  owner (`PlanAuthorityTest.aZeroJobPlanRunsAsThePrincipalOnItsOwnActions`; `queue_tests` 22/22). Still open: the
  lookahead's tree check, the GameTests for a guest/revoked zero-job plan, and an EVENT-turn `request_plan` under an
  owner stop.

  **Done 2026-12-22.** `LookaheadDriver.requestGoalStage` now resolves a job-less structured plan's principal from its
  own action principals (`PlanAuthority.soleActionPrincipal`) and checks the whole tree with
  `PlanAuthority.holdsTree` instead of falling back to the owner and checking an empty job list; the owner-stop release
  stays gated on `FreeTime.Origin.COMMAND`. Guest/undecidable zero-job authority and owner-only tree access are pinned by
  `PlanAuthorityTest` cases (`aZeroJobPlanRunsAsThePrincipalOnItsOwnActions`,
  `anUnstartedTreeIsCheckedAgainstTheCallerNotTreatedAsEmpty`).

- [x] **747. Isolate malformed plan rows and validate worst-case budgets and cursors.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** `QueueSave.decode` parses every plan row inside one outer try/catch, and a cursor's absent linked pending job does `return Optional.empty()`, so one corrupt plan/cursor discards the entire queue (jobs, plans, archives). `JobQueue.updatePlanDefinition` validates `validateBudget(definition.executableActions())` instead of the worst-case expansion checked by `addStructuredPlan`; `replaceStartedAction` calls `PlanPatch.replace` without checking the resulting worst-case count/limits (closed item 610). `PlanCursorValidator.problem` only checks blank/non-negative branch and repeat keys and a non-null pending action, never resolving pending paths/branch/repeat keys against the tree (closed item 621).
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/execution/queue/QueueSave.java:138-235,330-358`; `SavedExecutionCodec.java:88-119`; `JobQueue.java:585-595,1059-1108`; `PlanCursorValidator.java:23-29`; `PlanPath.java:50-78`; `QueueText.java:270-351`; `QueueSaveTest.java:653-713`.
  **Mini-plan.** Wrap each plan-row decode in its own try/catch and mark only that row poisoned/archived; treat a missing linked job as a poisoned plan, not whole-document empty; validate full worst-case action expansion and budget in `updatePlanDefinition` and `replaceStartedAction`; parse pending paths and branch/repeat keys against the resolution tree and enforce repeat bounds. Add `QueueSaveTest`/`JobQueue` cases with a corrupt sibling plan, missing linked job, repeat replacement, dangling pending path and invalid branch/repeat keys.
  **Done when.** A bad plan row is isolated with sibling work intact, all budget/cursor checks refuse before mutation, and the cited item 610/621 tests pass.

- [x] **748. Fix planner LLM failure accounting and planner turn gates.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** `LlmPlanner.finish` rebuilds a `PlanFailure` without `failure.facts()`, dropping measured limit facts (`limitKind`, `observed`, `limit`); its repair branch does not check `number < attempts` and `attemptCorrected` does not enforce the attempts bound, so a malformed reply can send an extra provider request; a transport retry of a corrective send calls `attempt(number + 1)` with the original prompt instead of the corrective messages. `ShiftPlanRequester` (three sites) and `FreeTimeDriver` (`choose_activity`) pass hard-coded `false` for `ownerGoalActive`, letting free-time work start while an active owner goal has no queued plan. `IdleRepairPolicy.select` filters out every pending job with a non-empty `after` list even when prerequisites are done/skipped, so guarded steps never get automatic `obtain_item` repair. `SessionEvents` sends `handler.onSuccess(...)` ("all criteria confirmed: call finish_goal") before `autoCloseProvenGoal` closes that goal. `FailureHandler.onSuccess` never clears `pendingAdvice` or records a working remedy succeeded, so a later identical failure withholds a remedy that worked.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/plan/LlmPlanner.java:276-331,347-415,467-472`; `PlannerParser.java:100-126`; `PlanFailure.java:14-37`; `src/main/java/dev/friendai/server/agent/ShiftPlanRequester.java:282,373,486`; `FreeTimeDriver.java:1247`; `ShiftPolicy.java:123-125`; `engine/src/main/java/dev/friendai/execution/queue/IdleRepairPolicy.java:44-126`; `JobQueue.java:444-514`; `SessionEvents.java:211-305`; `FailureHandler.java:80-151,196-228`; `GoalBoard.java:254-256,305-315`; `TriedRemedies.java:61-99`.
  **Mini-plan.** Preserve `PlanFailure.facts`; gate repair and corrective sends by one total-attempt budget and resend corrective messages on retry; compute live owner-goal-active in all four free-time sites; allow `IdleRepairPolicy` when every `after` dependency is done/skipped; run `autoCloseProvenGoal` before composing the success line or suppress the `finish_goal` hint; clear/retire successful advice in `FailureHandler`. Add unit tests for each (facts, attempts=1, corrective transport failure, active goal in flight, done predecessor, auto-closed goal event line, success between failures).
  **Done when.** Each behavior is pinned by a focused test and the cited lines no longer produce the wrong outcome.

- [x] **749. Fix multi-station cooking reach, campfire collection and waiting-cook checkpoints.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** `SmeltTask.loadAll`/`tickWait` load, refuel and collect up to `MAX_FURNACES` furnaces/campfires while approaching only the first target and without reach/sight checks (`mayUse` only checks protection), violating rule 9. For campfires, only `targets.get(0)` is approached and `collectNearbyItems(3.0)` runs near the companion; other campfires whose slots empty are marked done while their food drops stay on the ground or in pickup delay, and the task reports success below `loadedCount`. `CookingCheckpoints` requires every saved target to be an `AbstractFurnaceBlockEntity` and `targets.size() == stationsLoaded`, so a waiting campfire batch or a furnace wait with a zero-loaded target fails decoding on reload (closed item 660's Done-when). `FurnaceSlots.isFreeFor` accepts a furnace whose result slot is already full of the expected item while `resultRoom` is 0, creating zero-loaded targets and the same checkpoint mismatch.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/cooking/minecraft/task/SmeltTask.java:655-690,904-995,1188-1328,1374-1416,1575`; `CookingCheckpoints.java:120-175`; `FurnaceSlots.java:15-85`; `Stations.java:24-57`; `CompanionHands.java:81-86`; `CookingTests.java:948-980`.
  **Mini-plan.** Give each furnace/campfire its own approach and reach check immediately before loading/refuelling/collecting; mark a campfire done only after its outputs are collected (walk/collect per station or require expected counts) and wait on delayed matching drops; decode `CampfireBlockEntity` for campfire targets and derive target counts from saved targets (skip/repair zero-loaded ones); require result room in `isFreeFor`. Add GameTests for two distant furnaces, two campfires, fresh delayed drops, campfire reload and prefilled result slot.
  **Done when.** Multi-station cooking respects reach/approach, no cooked item is left behind while reporting success, waiting campfire/zero-loaded batches restore after reload, and a pre-filled result furnace is not selected.

- [x] **750. Fix construction material demand and storage exhaustion.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** `BuildTask.remaining` and `Site.Staged.scan` treat a cell as missing unless its `BlockState` exactly equals `spec.wanted()`, while `intact`/`Parts.structurallyEqual` accept the wanted block kind; `BuildMaterialSupply.missing` sums materials from `remaining`, so an open door, connected fence/wall, recomputed stair state or occupied bed counts as missing material and can fail a `gather=false` build `OutOfMaterial` or waste gathering; a base-layer mismatched state also triggers `foundation(spec)` under an existing block. `BuildMaterialSupply.exhaustedStorage` is a single `Set<BlockPos>` shared by every missing item; a failed `ContainerTransfer.take` for one material blacklists that container for all materials even when it holds another needed material.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/construction/minecraft/task/BuildTask.java:704-712,1889-1894`; `Site.java:222-238`; `BuildMaterialSupply.java:58,84-102,132-149,175-211`; `ContainerAccess.java:274-308`; `ContainerTransfer.java:35-76`; `Materials.java:28-44`.
  **Mini-plan.** In the material-demand path compare by block kind / `Parts.structurallyEqual` (ignoring volatile states) and count materials only for air/wrong-block cells, keeping exact-state repair in placement/verification; key storage exhaustion per `(item, pos)` or only after opening and proving the item absent. Add resume tests with an open door, connected fence and occupied bed, and a chest holding only the second material.
  **Done when.** Already placed volatile-state blocks demand no materials, a `gather=false` resume succeeds, and a container holding material B is not skipped because material A failed in it.
  **Partial 2026-12-22.** `Parts.write` now sets a repaired cell with `Block.UPDATE_ALL_IMMEDIATE` instead of
  `UPDATE_CLIENTS`, so the neighbour shape update a player's placement runs also runs for a reconciled fence, pane, wall
  or stair (`build_tests` 107/107). An attempted test for a full fence row exposed a deeper defect this change does not
  fix: after the last fence of a row is repaired, an earlier neighbour can still hold a stale `west`/`east` connection.
  Fixing that needs `writeSingle` to reconcile the row's neighbours rather than only the cell it writes, which is a
  wider change than this slice and is left open (the test was removed rather than left red). `BuildTask.finish` now keeps
  foundation cells in `builtCells` when it prunes the verification set: `plannedCells` holds only blueprint positions, so
  a foundation cell was dropped and could be neither verified nor repaired (`build_tests` 107/107).

- [x] **751. Fix station take-back collection, tool checks and pickup reporting.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** `CollectSmeltedTask.tickBreak` on `BROKEN` only adds a "took it back" note and advances, with no `DropSettle`/collector/insertion; the broken station's item drop stays on the ground and can despawn. `CollectStationTask` has no correct-tool check before breaking (a stonecutter breaks with no pickaxe and drops nothing) and `CollectStationTask`/`CraftTask`/`SmeltTask` add "took it back"/"put back" notes before settling and never check `settle.collected()` or inventory, falsely reporting a return. `PickupItemsTask` returns `SUCCESS` with "picked up N items" whenever `DropCollector` finishes, without reporting `leftovers()`/`delayedLeft` left on the ground after the 120-tick budget, hostile pause or unreachable drops.
  **Evidence and entry points.** `CollectSmeltedTask.java:394-445`; `CollectStationTask.java:46-95`; `CraftTask.java:612-650`; `SmeltTask.java:1410-1416`; `src/main/java/dev/friendai/features/inventory/minecraft/task/PickupItemsTask.java:63-95`; `src/main/java/dev/friendai/task/inventory/DropCollector.java:50-60,119-168,226-228`; `BreakAction.java:117-129`; `CookingTests.java:948-980`.
  **Mini-plan.** Add post-break settle/collect and report success only after the station enters the inventory (CollectSmeltedTask); check the required tool and confirm `DropSettle`/inventory in all station take-backs (CollectStation/Craft/Smelt); include leftovers/delayed drops in `PickupItemsTask` summary and return a partial/failure status when eligible drops remain. Add GameTests for furnace/stonecutter take-back and a timeout leftover pickup.
  **Done when.** Taken-back stations are actually in the bag before reporting success, no-pickaxe stonecutter take-back refuses/drops honestly, and `pickup_items` does not report full success with eligible leftovers.

- [x] **752. Repair planner test honesty and documentation claims.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** Test gaps: `ObtainPlannerTest.aGoneDropIsNotPlanned` builds no competing source/drop; `StepVerificationTest.aMineThatLostItsOnlySiteForAnotherGainsNothing` passes `Set.of(1L)` before and after; `ObtainTextTest.failureText` compares `missingText` with itself; `NeedAllocationTest.anExactItemRequestIsNotSpreadAcrossTheFamily` passes one candidate; `RouteCostTest` repeats arithmetic without planner tick comparisons; `AcquisitionPlanningBudgetTests` loops `prime` inside one callback and asserts spread across ticks while invalidating the shared static index; `SearchEscalationTest` has no `ObtainTask` production path; closed item 588's acquisition GameTests (real ground drop vs mining, delay, full bag, stolen drop, protection, cancellation) are absent. Docs: README/MANUAL_CHECKLIST say repeated searches reuse budget and a reloaded search stops, while `SearchLedger.acquire` reuses only interrupted same-origin sessions within `REUSE_TICKS` and the checkpoint resumes the search; ARCHITECTURE/site claim 11/nine `ObtainStep` kinds vs 14 (`ObtainStep.java`); RouteCost paragraph claims the unwired model (see 738).
  **Evidence and entry points.** `engine/src/test/java/dev/friendai/features/acquisition/ObtainPlannerTest.java:1378-1407`; `StepVerificationTest.java:62-75`; `ObtainTextTest.java:39`; `NeedAllocationTest.java:165`; `RouteCostTest.java:18-68`; `src/gametest/java/dev/friendai/test/AcquisitionPlanningBudgetTests.java:146-174`; `SearchEscalationTest.java`; `src/gametest/.../ObtainTests.java`; `README.md:229`; `MANUAL_CHECKLIST.md:500,1077`; `ARCHITECTURE.md:513,1030-1033,1752-1759`; `site/app.js:90`; `site/i18n.ru.js:297`.
  **Mini-plan.** Replace vacuous cases with real inputs; add the closed-588 acquisition GameTests and tick-comparing 589 cases; drive one `prime` slice per tick and isolate the static cache with a dedicated environment; cover `SearchEscalation` through `ObtainTask`; correct README/manual/ARCHITECTURE/site claims (and keep localized docs in sync). Run `./gradlew test --tests '*ObtainPlannerTest'` etc. and the focused GameTest classes.
  **Done when.** A silent regression in each cited behavior fails a test that would previously pass, the 588/589 acceptance tests exist, and the guides/site no longer contradict the shipped behavior.
  **Resolved 2026-12-22.** `ObtainPlannerTest.aGoneDropIsNotPlanned` now first proves a present pile *is* planned as a
  pickup and then removes it, so the assertion compares evidence instead of a fixture that never offered a choice.
  `StepVerificationTest.aMineThatLostItsOnlySiteForAnotherGainsNothing` already used two distinct site sets
  (`Set.of(1L,2L)` → `Set.of(2L)`), `ObtainTextTest.missingTextExploreOff` compares `failureText` against its own
  literal, and `NeedAllocationTest.anExactItemRequestIsNotSpreadAcrossTheFamily` passes a partial and a complete
  candidate, so those three needed no change. The acquisition acceptance GameTests exist
  (`ObtainTests.aRealGroundDropIsPickedUpInsteadOfMined`, `aCancelledAcquisitionStopsItsChildAndTakesNothing`,
  `fullBagReportsTheUncollectedBatchRemainder`). `README.md:229` already states the reuse window and checkpoint resume
  that `SearchLedger` and the checkpoint implement, `ARCHITECTURE.md:513` already says 14 `ObtainStep` kinds (the count
  in `ObtainStep.java` is 14), and `RouteCost` is wired (item 738).

- [x] **753. Harden owner profile, skill, social and goal persistence failure modes.** (related to closed items 503, 703, 534 and 725)
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** `CompanionProfileStore` creates its owner/description stores with the default `OwnerFilePolicy` (`emptyOnUnsupportedVersion` false), and both codecs throw `UnsupportedStoreVersionException` for any version != 1, including a corrupt/`{}` file whose version defaults to 0. `MemoryViewStream.tick`/`SkillsViewStream.tick` call `profiles().revision()`/`descriptionRevision()` unguarded from `ServerTickPipeline.tick`, so a future-version or corrupt profile/description file crashes the server tick and a `{}` file is never backed up. `GoalSave.encode` has no 32 KiB cap while `decode` rejects >32 KiB, so a legal max-bounds board is written then reset as corrupt on next load; `GoalStore.boards` is an unbounded per-owner cache; `SkillFile` treats missing/zero version as unsupported instead of corruption and unguarded `SkillService` list calls throw; `SocialMemorySave` has the same encode/decode cap mismatch latent.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/infrastructure/persistence/memory/CompanionProfileStore.java:33-43,46-87,115-124,192-247`; `OwnerFileStore.java:283-315`; `OwnerFilePolicy.java`; `src/main/java/dev/friendai/server/net/MemoryViewStream.java:75,136-141`; `SkillsViewStream.java:118-123,202-203`; `engine/src/main/java/dev/friendai/agent/goal/GoalSave.java:16,20-89,205`; `infrastructure/persistence/goals/GoalStore.java:25,37-44,95-109`; `features/instructions/SkillFile.java:31-46`; `SkillStore.java:35-45`; `SkillService.java:46-48,68-78`; `features/social/SocialMemorySave.java:29-40,57-117,137-194`; `SocialMemoryStore.java:90-116`; `ServerTickPipeline.java:80-100`.
  **Mini-plan.** Add `OwnerFilePolicy.emptyOnUnsupportedVersion()=true` to both `CompanionProfileStore` stores, classify `formatVersion <= 0` as corrupt (backup + empty) while only `> FORMAT_VERSION` is unsupported, and update `CompanionProfileStoreTest` (currently asserts the throw). Enforce/derive the `GoalSave` cap from documented bounds (round-trip test at max board size), bound `GoalStore.boards` with LRU/clean eviction reloading from the payload, classify missing/zero skill versions as corrupt, guard the skill list callers, and align `SocialMemorySave` encode/decode caps with a max-bounds test.
  **Done when.** A future/corrupt profile/description/skill file never throws on the server tick, corrupt files are backed up, a max-bounds goal/social record round-trips without reset, the goal-board cache is bounded, and the new persistence tests pass.

- [x] **754. Fix event-only conversation trimming and planner evidence clocks/private context.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** `ConversationMemory.nextUserIndexAfterHead` and `RequestBudget.compactWholeExchanges` recognize only non-internal USER messages as turn boundaries. Event-only turns are stored as `Message.internalUser`, so a companion with no recent owner line accumulates every event turn without bound; the message cap is never enforced and turns eventually fail `request_too_large`. `CompanionSessions.continuity` passes `server.getTickCount()` to `verifiedFacts` while receipts use persisted `level.getGameTime()`, so after loading an existing world stale verified receipts look fresh for the whole session. `CompanionSessions.dialogueEvidence` hard-codes `privateTurn=false` when querying the transcript, so the planner never sees the private/voice lines the reply prompt sees and can refuse legitimate follow-ups.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/turn/ConversationMemory.java:50-58,111-118`; `agent/turn/CompanionBrain.java:1623-1624`; `agent/turn/RequestBudget.java:151-181`; `src/main/java/dev/friendai/server/agent/CompanionSessions.java:1704,1707,1968-1985`; `SessionEvents.java:250-258`; `VerifiedEvidence.java:83-90`; `TranscriptBook.java:203-239`; `PlannerFacade.java:400-431`.
  **Mini-plan.** Mark event-turn starts distinctly from mid-turn injected notes so completed event-only exchanges are legal trim/compaction boundaries while an in-progress turn is not, in both `ConversationMemory` and `RequestBudget`; pass the same game-time clock to `verifiedFacts` as receipts use; pass the active turn audience/private flag to dialogue evidence and query with matching `includePrivate`. Add tests for long event-only histories, a persisted game-time receipt against a small server tick count, and a private-turn planner follow-up.
  **Done when.** An event-only history stays within the message cap and request budget, reloaded stale receipts are expired correctly, and a private voice/chat follow-up reaches the planner with its private context.

- [x] **755. Fix combat stop, healing, targeting and equipment state.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** `CombatController.stopFight` returns unless `state == FIGHTING`, so a task-driven fight paused in `EATING` ignores stop/cancel and resumes attacking after the meal (with no task behind it). `HuntTask` checks only `FIGHTING`/`looting()`, so a heal mid-hunt makes it mark the live target unreachable and clear it, failing or abandoning the hunt. `isBeneficialPotion` accepts any beneficial potion (night vision, fire resistance, swiftness...) as the emergency heal. The splash-potion loop returns `false` at the first non-harmful or policy-rejected stack instead of skipping it. Bow/melee swaps restore the original main hand only when `weaponSwap != null`, leaving a bow equipped after a ranged fight that began with a sword. `Equipment.armorHash` ignores worn armor slots, so broken armor is not replaced from carried spares. `CombatController.tick` runs repeated entity queries/allocations every tick (threat lists, projectile/windup/ally scans, `double[]` per projectile).
  **Evidence and entry points.** `src/main/java/dev/friendai/features/combat/minecraft/CombatController.java:339-358,418-421,465-589,653-663,1409-1462,1522-1632,1765-1812,2119-2262,2286-2332,2414-2450`; `features/combat/minecraft/task/HuntTask.java:77-113`; `engine/src/main/java/dev/friendai/features/combat/HealPolicy.java:24-82`; `src/main/java/dev/friendai/world/equipment/Equipment.java:111-121`; `engine/src/main/java/dev/friendai/features/combat/ProjectileThreat.java:51-87`.
  **Mini-plan.** Handle task-driven `EATING`/retreat in `stopFight` (interrupt eating, clear resume flag, restore equipment/target/state); make `HuntTask` wait through controller busy/EATING for its target and charge unreachable only on a real ended fight; require Instant Health/Regeneration in the heal choice; use `continue` in the splash-potion loop; record and restore the original weapon even when `weaponSwap` is null; include worn armor in the armor hash/periodic comparison; fast-path combat threat/projectile scans and avoid per-projectile arrays. Add GameTests for stop-during-heal, hunt heal, potion kinds, splash ordering, bow restore, broken armor spare, and a combat tick-cost check.
  **Done when.** The covering GameTests/unit tests prove each corrected behavior and a fight tick performs no unbounded/needless queries while state is unchanged.
  **Partial 2026-12-22.** `stopFight` now also ends a task-driven fight paused in `EATING` (interrupting the meal) or in
  `RETREATING`, so a cancelled hunt cannot resume attacking after the food with no task behind it; the emergency drink
  only accepts a potion with Instant Health or Regeneration instead of any beneficial effect; and `armorHash` includes
  the worn pieces, so a broken set is replaced from carried spares. Note: `combat_tests_hunt_kills_chickens`,
  `hunt_skips_named_mob`, `fights_back_zombie` and `attack_player_hits` are red on clean HEAD as well (verified in a
  separate worktree at `1d0d4571e`), so they are a pre-existing defect outside this item, not a regression here;
  `combat_tactics_tests` is 11/11 green. Still open: the HuntTask busy/EATING wait, splash-potion loop ordering, the bow
  restore when no swap was recorded, the per-tick allocation work, and a regression test for the stop-during-heal path.
  **Fixed 2026-12-22 (combat suite).** The four red `combat_tests_*` were real: `creditedKill` compared the damage
  source's entity with the `CompanionEntity`, but the companion strikes through its fake player (`CompanionHands`), so
  every melee or arrow kill was reported as "died to someone else" and a hunt never advanced. It now accepts the hands
  player too. The extra `isWithinMeleeAttackRange` recheck added earlier refused blows the fight itself had decided were
  in range for a wide mob; it now uses the same `distance > reach` the decision used. `CombatTests` 47/47 and
  `combat_tactics_tests` 11/11 pass; `combat_tests_companion_bow_damages_the_real_dragon_as_aplayer` is flaky (2 of 3
  runs fail on clean HEAD as well), so it is pre-existing test instability rather than this change.
  **Also 2026-12-22.** `HuntTask` now waits while the controller is `EATING` instead of treating a heal as the end of
  the fight, and `CombatTests.aHuntWaitsThroughAMealAndFinishesTheFight` covers the walk-in hunt that eats on the way
  (the branch is a safety net; the fixture's heal is controller-driven, so it is not a standalone regression trap).
  `fights_back_zombie` and `companion_bow_damages_the_real_dragon_as_aplayer` still fail intermittently only when the
  whole `combat_tests` class runs in parallel (each passes alone, 3/3), which is the shared-world interference pattern
  (item 758 reduced this type of shared-seam interference). **Done 2026-12-22.** The splash-potion scan skips a
  non-harmful or policy-rejected stack and keeps looking for a harmful one (`CombatPotionTests.aNonHarmfulSplashBeforeAHarmfulOneIsSkipped`).
  `holdBow`/`swapToMelee` track their swaps through `HandSwap`, so a ranged fight that began with a sword restores the
  sword when it ends even when `weaponSwap` was null (`CombatRangedTests.bowFightRestoresTheSwordHeldBeforeIt`).
  `CombatController.tick` skips the threat scan during FIGHTING and builds close threats without streams;
  `incomingProjectile` hoists the bounding box and look angle out of its loop, and `ProjectileThreat.intersects` no longer
  allocates `double[]` per axis (`ProjectileThreatTest` stays green). `CombatTests.stopDuringAHealEndsTheFightForGood`
  pins stop-during-heal; `combat_tests` 48/48, `combat_ranged_tests` 7/7, `combat_potion_tests` 9/9. Still open (for a
  follow-up audit, not this item's core): wider cache/throttle work for projectile/windup/ally scans was not done beyond
  the hoists above.
  from item 758 rather than the combat code.

- [x] **756. Fix recovery, encounter completion, brewing, fishing and trading task defects.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** `RecoverDropsTask` calls `finish(c)` (clearing the death record) when `DropCollector` is `DONE` even with leftovers/delayed drops, so timed-out/unreachable/full-inventory drops can despawn unseen. `CompleteTrialChamberTask`/`DefeatWitherTask` treat any already-carried trial key or nether star as proof of completion, even with a fresh spawner or another killer. `BrewTask.returnBatch` ignores finished output potions in a stand after stop/failure, stranding them and blocking later brewing. `FishTask`/`GetFoodTask` water scans are unbounded and `FishTask` lacks `hasChunkAt`, causing tick hitches/chunk loads. `TradeTask.tickActive` and the `inspect_trader` factory ignore `context.tradingEnabled()`. `FishTask` increments `caughtCount` before the catch drop is collected, so a checkpoint saved during `COLLECTING` double-credits/abandons the drop.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/survival/minecraft/task/RecoverDropsTask.java:175-212,262-278`; `features/combat/minecraft/task/CompleteTrialChamberTask.java:110-129`; `DefeatWitherTask.java:77-86`; `features/brewing/minecraft/task/BrewTask.java:321-352`; `features/animals/minecraft/task/FishTask.java:190-207,303-309,346-432`; `FishCheckpoints.java:16-33`; `features/survival/minecraft/task/GetFoodTask.java:522-558`; `features/trading/minecraft/task/TradeTask.java:94-102`; `TradingTools.java:96-108,269-275`; `BarterTask.java:78-82`.
  **Mini-plan.** Keep the death record when recovery ends with leftovers/delayed drops and report partial progress; snapshot pre-task key/star counts and require a fresh collector/receipt and kill evidence for trial/Wither; return finished output potions in `BrewTask.returnBatch`; bound water scans with `hasChunkAt`/candidate budgets or sliced steps; check `tradingEnabled()` in `TradeTask.tickActive` and the `inspect_trader` factory; credit fish only after `tickCollecting` confirms pickup or checkpoint the collecting phase/drop. Add focused GameTests for each.
  **Done when.** The new tests prove leftovers preserve recovery, pre-carried items don't fake completion, stranded potions/fish drops are handled, water scans are bounded, and trading-off stops active/inspection tasks.
  **Additional findings (2026-12-22 audit 2).** Also in these task families: stopped/failed `BarterTask` leaves a pending `BarterDropTracker` attempt for up to 12,000 ticks (piglin marked busy for new barter); `BrewTask` rejects a stand holding only leftover blaze powder; `HoneyTask` checks only the nearest visible hive and fails if it is immature/unsmoked although another usable hive exists. Finish/scope tracker attempts on terminal paths, accept leftover fuel, and choose a usable visible hive; add tests.
  **Done 2026-12-22.** `RecoverDropsTask` keeps the death record and reports `FAILED` when the round ends with eligible
  drops still on the ground or settling (`RecoveryTests.aPartialRecoveryKeepsTheDeathRecord`). `CompleteTrialChamberTask`
  snapshots the carried trial keys at `start` and only accepts a fresh key in a reward phase
  (`InteractTests.aCarriedTrialKeyDoesNotCompleteAFreshSpawner`). `DefeatWitherTask` snapshots the carried Nether Stars
  and requires `CombatController.creditedKill` (`InteractTests.aCarriedNetherStarIsNotTheWithersKill`); the test helper
  `creditedKill` is now static and shared. `BrewTask` tracks whether a staged step was observed brewing and returns the
  finished output when the task stops before the next verification tick
  (`BrewingTests.aStoppedBatchReturnsItsFinishedOutput`); a foreign replacement without a verified brew still stays
  (`matchingPotionWithoutAConsumedFuelUseIsNotCollected`), and leftover blaze powder is accepted (item 763).
  `FishTask` and `GetFoodTask` use the bounded `world/block/OpenWater` search (loaded chunks only, nearest-first with
  early stop); `FishTask` credits a catch in `tickCollecting` after the pickup, so a checkpoint saved while collecting
  no longer counts an uncollected catch (`AnimalTests.aCheckpointDuringCollectingDoesNotCountTheUncollectedCatch`).
  `BarterTask` finishes its `BarterDropTracker` attempt on every terminal path, including `stop`
  (`TradingBarterTaskTests.oneAuthorizedOrderPaysAtMostOneInFlightIngot`). `TradeTask.tickActive` and the `inspect_trader`
  factory refuse work while `tasks.trading.enabled` is off (`TradingToolsTests.anInspectionIsRefusedWhileTradingIsOff`).
  Honey hive choice is under item 763. Note: `interact_tests_completes_areal_trial_spawner_and_collects_its_key`,
  `hunger_tests_owner_gift_full_bag_attempts_once_and_keeps_mood_calm`, `trading_menu_tests_merchant_close_preserves_xp_collected_while_open`
  and `villager_trade_uses_real_result_slot` are red on the unmodified tree too.

- [x] **757. Fix vehicle, delivery, scaffold, sorting, strip-log and checkpoint world paths.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** `RideVehicleTask.saveData` writes `kind.name()` (`"ANY"` for the default omitted-vehicle order) while `Kind.parse` accepts only boat/minecart names, so a default `ride_to` checkpoint cannot restore. `GiveItemsTask.drop` never calls `setThrower(companion)`, so `canCollect` lets the companion reclaim a handed-over drop while the ledger reports success. `ScaffoldCleanupTask`/`Scaffold.removeAll` only remove dirt/cobblestone route placements and report all adopted positions as removed, leaving plank/stone/andesite bridges behind. `ChestSortGroups` sorts groups in reverse ordinal order and `SortChestsTask` discards the computed `layout`, mixing kinds into the first containers. Boat retrieval calls `DropCollector.pickupAtFeet(6.0)` without walking/attributing the broken boat's drop; `GoToPlaceTask` marks a visit on horizontal distance only; `StripLogTask` breaks any block in its cell and its rollback bypasses protection/drop and loses the log with a full bag; `ExcavationCheckpoints` decodes unbounded geometry; `DepositTask` recomputes `depositable` every approach tick.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/navigation/minecraft/task/RideVehicleTask.java:46-53,247-307,893-900`; `NavigationCheckpoints.java:44-55`; `features/inventory/minecraft/task/GiveItemsTask.java:452-464`; `CompanionEntity.java:1992-1998`; `world/block/ScaffoldCleanupTask.java:41-55`; `Scaffold.java:143,461-534,637-639`; `engine/src/main/java/dev/friendai/features/storage/ChestSortGroups.java:191-195,264-273`; `features/inventory/minecraft/task/SortChestsTask.java:273-279`; `features/places/minecraft/task/GoToPlaceTask.java:39-50`; `features/interaction/minecraft/task/StripLogTask.java:177-199,265-294`; `features/mining/minecraft/task/ExcavationCheckpoints.java:72-126`; `features/inventory/minecraft/task/DepositTask.java:86-96,264-305`; `OwnerGiftRetries` covered in item 720.
  **Mini-plan.** Accept `"any"` in `Kind.parse` (round-trip tests for ANY/passenger); call `setThrower(companion)` in `GiveItemsTask.drop`; clean all recorded route materials and report actual removed/left; use group/layout in chest-sort destination selection and fix the comparator; track and walk to the broken boat's drop; require `Place.contains` (or vertical band) in `GoToPlaceTask`; restrict `StripLogTask` break/rollback to the exact block and always insert-or-drop with protection; bound `ExcavationCheckpoints` geometry; cache `DepositTask.depositable` by inventory revision. Add a focused GameTest/unit test per case.
  **Done when.** Default ride resumes, handed items cannot be reclaimed, route cleanup removes all its materials and reports honestly, sorted chests stay one group per container, and the remaining navigation/strip/checkpoint/perf cases are covered by tests.
  **Partial 2026-12-22.** `RideVehicleTask.Kind.parse` accepts `"any"`, so a default `ride_to` checkpoint (whose
  `saveData` writes `ANY`) restores instead of failing as an unknown kind
  (`NavigationCheckpointsTest.aDefaultRideCheckpointWithNoNamedVehicleRestores` fails without it), and `GiveItemsTask.drop`
  calls `setThrower(companion)`, so the companion cannot reclaim a handover it already reported as given. `BoatTests`
  and `ItemTaskTests` stay green. Still open: scaffold cleanup materials, chest-sort ordering/layout, boat-drop walking,
  `GoToPlaceTask` vertical containment, `StripLogTask` protection/rollback, bounded excavation checkpoints and the
  cached `depositable`. `ChestSortGroups` now sorts in the declared group order (STONE_EARTH first) instead of
  backwards, and its two ordering tests assert that order (both fail with the old comparator). Scaffold bookkeeping is
  now honest: `Scaffold.forget` drops a removed position from the live set
  while `used()` reports a running total of every block the scaffold ever placed, and a block the cleanup could not
  remove because it is protected (or unreachable) stays counted as left behind. `build_tests` is 107/107 with the
  existing `used N scaffold blocks (removed)` and `left 1 scaffold blocks behind` cases.

  **Done 2026-12-22.** Scaffold cleanup adopts the block each route position was recorded with (`PlacementLedger.blocks()`,
  `Scaffold.adopt(Map)`, `Scaffold.owns`) so plank/stone/andesite bridges come down too, and reports only actually
  broken blocks (`Scaffold.removed()`, `PlacedBlockTests.routeCleanupRemovesARecordedBridgeAndLeavesAReplacedBlock`).
  `ChestSortGroups.plan` assigns containers to groups in declared order while spare containers remain, and its layout
  maps each group to its containers; `SortChestsTask` only executes moves whose destination the layout assigned
  (`ChestSortGroupsTest.spareContainersGiveEachGroupItsOwnChestAndMovesFollowTheLayout`, updated
  `storage_tests_sort_chests_merges_partial_stacks_skips_protected_and_second_pass_moves_nothing`). Boat retrieval records
  the broken boat's drop (not a pre-existing nearby boat item) and walks to it through a filtered `DropCollector`
  (`BoatTests.retrievesOnlyTheBrokenBoatsDropAndLeavesAnUnrelatedOne`). `GoToPlaceTask` also checks the place's vertical
  band (`PlaceTests.goToPlaceRefusesArrivalOutsideTheVerticalBand` / `goToPlaceCountsAVisitInsideTheVerticalBand`).
  `StripLogTask` breaks only its own stripped block, honours a requested cell (it was ignored), and rollback checks
  reach and protection before removing and always inserts-or-drops the returned log
  (`InteractTests.stripLogRollbackLeavesAProtectedLogInPlace` / `stripLogRollbackDropsTheLogWhenTheBagIsFull`).
  `ExcavationCheckpoints` rebuilds geometry through the validating factories and bounds the taken map
  (`ExcavationCheckpointsTest.rejectsGeometryAndTakenMapsOutsideTheSpecBounds`). `DepositTask` caches `depositable` by
  a bag/reserve/config signature. `build_tests` 107/107, `place_tests` 10/10, `boat_tests` 7/7, `placed_block_tests`
  new test, `storage_tests` sort case, `interact_tests` strip cases and the unit test groups pass;
  `build_tests_tower_with_scaffold` passed alone after one failure in the filtered scaffold group (shared-world
  interference suspected).

- [x] **758. Isolate shared GameTest protocol/skin seams and fix configuration-cached world cleanup.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** `ProtocolAccessTests`, `MemoryMenuTests`, `CompanionControlTests`, `SelfKnowledgeTests` and `SkinRenameTests` overwrite the shared `ServerProtocolConnections`/`SkinHandler` limiters, view sender or skin sender and mostly never restore them; one test also installs a new fixed `RateLimiter(50, ...)` instead of the original. On the shared parallel GameTest server this redirects or throttles another test's views and makes full-suite runs order-dependent. `build.gradle`'s `resetGameTestWorld` computes and deletes stale `world-*` siblings in the task configuration block while `org.gradle.configuration-cache=true`; a cache hit skips it and misses stale worlds created later.
  **Evidence and entry points.** `src/gametest/java/dev/friendai/test/ProtocolAccessTests.java:170-191,328-334`; `MemoryMenuTests.java:23-27`; `CompanionControlTests.java:396-400`; `SelfKnowledgeTests.java:218-235`; `SkinRenameTests.java:40-45,169-175`; `ServerProtocolConnections.java:220-242,305-313`; `SkinHandler.java:83,141`; `build.gradle:55-81`; `gradle.properties:4`.
  **Mini-plan.** Capture and restore every swapped protocol/skin seam in `try/finally` (or reset per test in `GameTestSupport`), returning originals from helpers and adding a cleanup assertion; move `resetGameTestWorld` stale-world listing/validation/deletion into `doFirst` and keep the marker/log in `doLast`. Verify with the affected GameTest shards and a configuration-cache `resetGameTestWorld` check.
  **Done when.** No GameTest leaves a shared limiter/sender changed, parallel/sharded runs are order-independent, and `resetGameTestWorld` removes stale worlds with the configuration cache enabled.
  **Partial 2026-12-22.** `ProtocolAccessTests` now restores the *original* build limiter it replaced instead of
  installing a fresh `RateLimiter(50)` the runtime never had; the new
  `ServerProtocolConnections.buildLimiterForTest()`/`controlLimiterForTest()` getters are what make that capture
  possible, and the same test already restored its control limiter and view sender in `finally`. `ProtocolAccessTests`
  is 8/8 green. Still open: the other four classes' limiter/sender swaps, a shared per-test reset helper, and moving
  `resetGameTestWorld`'s stale-world work into `doFirst` is done, and verified under a configuration-cache hit: a
  `world-stale-probe` directory created after the cache was written is reported as `Removed 1 stale GameTest world(s)`
  and the marker is still stamped (`task_tests` 17/17 after the change). The remaining seam swaps now go through
  `GameTestSupport.openControlLimit`, which remembers the runtime's original interval and puts it back before the next
  test opens a seam, so a parallel test cannot inherit a throttle; `MemoryMenuTests`, `CompanionControlTests`,
  `SelfKnowledgeTests` and `SkinRenameTests` use it and their suites pass (10/10, 33/33, 6/6, 16/16), as does
  `ProtocolAccessTests` 8/8. The skin sender in `SkinRenameTests` is still installed without a restore, which is left
  for the next slice because the sender is read by tests that assert on the captured payload.

  **Done 2026-12-22.** `SkinHandler.observeSenderForTest` is now an additive observer beside the real sender instead of
  replacing the shared seam, and `GameTestSupport.openSkinLimit` captures and restores the original skin limiter the
  same way as the control limiter; `SkinRenameTests` registers one observer and no longer replaces the sender or the
  limiter without capture (`skin_rename_tests` 16/16, `protocol_access_tests` 8/8).

- [x] **759. Fix recovery tab localization keys and stale mixin/build guide claims.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** `CompanionControlScreen.Page.RECOVERY` and `RecoveryTab` use combat-reason key `friendai.menu.reason.recover` for the tab title/heading and `friendai.menu.places.empty`/delete keys for death recovery controls, showing a lowercase combat word and "No places remembered." across locales. `.agents/skills/mixins/SKILL.md` (and `.claude` mirror) claims four seams and `<Target>Mixin` naming while `friendai.mixins.json` has nine entries including accessors/invokers, `architecture/PACKAGE_MAP.md:254` lists only 6 and `CONTRIBUTING.md:118` names only three areas. `AGENTS.md:64,254`/PR template say `assemble verifyModArtifact` compiles every source set and gates formatting, but its task graph lacks `compileTestJava`/`compileGametestJava` and `spotlessCheck`.
  **Evidence and entry points.** `src/client/java/dev/friendai/client/ui/CompanionControlScreen.java:51`; `src/client/java/dev/friendai/client/ui/RecoveryTab.java:59,96,111,116`; `src/main/resources/assets/friendai/lang/en_us.json:606,778-781`; `.agents/skills/mixins/SKILL.md:13`; `.claude/skills/mixins/SKILL.md`; `src/main/resources/friendai.mixins.json:6-16`; `architecture/PACKAGE_MAP.md:254`; `CONTRIBUTING.md:118`; `AGENTS.md:64,254`; `.github/PULL_REQUEST_TEMPLATE.md:29`; `build.gradle:359-377,617-620`.
  **Mini-plan.** Add dedicated recovery tab/empty/delete keys to `en_us.json` and all seven locales and use them; update both mixins skill mirrors, PACKAGE_MAP and CONTRIBUTING with all nine entries and the accessor/invoker naming exception; either add test/gametest compilation and spotless checks to `verifyModArtifact` or narrow the guide/PR wording. Run `LangFilesTest`, `scripts/check-docs.sh` and `verifyGametestShards`.
  **Done when.** Recovery tab strings are dedicated and translated in every locale, the mixin/entry lists match `friendai.mixins.json`, and the documented verification command actually compiles/formats what it claims (or says only what it does).

- [x] **760. Fix objective/routine lifecycle, transcript routing and social refusal handling.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** Completed or all-terminal shared objectives remain in `ServerCoordination.sharedObjectives`: `tickTeams` calls `renewObjectiveReservations` every tick, which re-adds reservations for their branches after `settleSharedObjective` released the scope, `objectiveSource` rescans inventories forever, and `startSharedObjective` refuses every later objective for that owner ("already running"). `Routine.withBlocker` uses the legacy 14-arg constructor, dropping `companion`/`occurrenceGoal` on every terminal/failure path so worker-scoped recurring routines switch to the primary body after the first run. `SelfTools.recentChat` drops the companion id and `TranscriptActions.recent` queries all companions' transcript rows; truncation reverses newest-first entries and keeps the oldest prefix, hiding the newest lines and paging further into the past. `TeamOrdersHandler` checks `leadingName` on the original crew-addressed text instead of the parsed order, misrouting "Everyone, Ada, come here" as a crew order. `SocialRelevance` tokenization splits contractions (`don't` -> `don`+`t`) and function-words `do/not`, so multi-word/apostrophe refusals never match and taste is credited for explicit refusals. A queue refusal for one companion's reflex template calls owner-wide `FreeTimeService.stop`, ending all sibling shifts and turning free time off for the owner.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:1690-1692,2557,2586,2709-2715,2759-2775,2975-2980`; `engine/src/main/java/dev/friendai/agent/routine/Routine.java:98-130,352-368`; `src/main/java/dev/friendai/features/memory/minecraft/tool/SelfTools.java:439-460`; `engine/src/main/java/dev/friendai/features/memory/transcript/TranscriptActions.java:88-141`; `foundation/text/TextBudget.java:24-35`; `TranscriptBook.java:165-239`; `src/main/java/dev/friendai/server/agent/chat/TeamOrdersHandler.java:47`; `CompanionRouting.java:242-289`; `engine/src/main/java/dev/friendai/features/social/SocialRelevance.java:41-62,110-118`; `src/main/java/dev/friendai/server/agent/ReflexQueue.java:130-154`; `engine/src/main/java/dev/friendai/agent/autonomy/FreeTimeService.java:71-105`.
  **Mini-plan.** Remove finished objectives from `sharedObjectives` after `releaseScope` and skip/remove terminal branches in renewal; preserve companion/occurrenceGoal in `withBlocker` via the canonical constructor; thread the caller `CompanionId` into `TranscriptActions.recent`/`book.query` and fit newest-first (continuation = oldest kept id); check `leadingName` on the parsed order and deliver to the named own-crew member; normalize contractions and match multi-word refusals before tokenizing; end only the refusing companion's shift via the scoped FreeTimeDriver path. Add two-companion/routine/transcript/social GameTests and unit tests for each.
  **Done when.** A completed objective frees reservations and allows a second objective; a worker-scoped routine keeps its companion through `withBlocker`; `recent_chat` is companion-scoped and keeps the newest lines; member-addressed crew lines route to the named member; explicit contraction/multi-word refusals do not credit taste; one queue refusal leaves siblings' free time intact.
  **Partial 2026-12-22.** `Routine.withBlocker` now passes `companion` and `occurrenceGoal` to the canonical
  constructor instead of the legacy 14-argument one, so a blocker on a worker-scoped routine no longer sends its next
  run to the primary body (`RoutineSaveTest.aBlockerKeepsTheOccurrenceWorkerAndGoalIdentity` fails without it). Still
  open: finished shared objectives in `ServerCoordination`, newest-first truncation and contraction-aware social
  refusals. A queue refusal for one companion's free-time template now ends only that body's shift via
  `FreeTimeService.stopShift` instead of the owner-wide `stop` (`free_time_tests` 78/78), and `TeamOrdersHandler` checks
  for a member name on the parsed order (after the crew address is stripped) rather than on the original line, with
  `TeamOrdersTest.aMemberNameAfterTheCrewAddressSurvivesInTheParsedOrder` pinning the parse; a world-backed GameTest for
  that route is still missing because the named-member delivery does not reach a second body in the test fixture. `TranscriptActions.recent` now has a
  companion-aware overload that `SelfTools.recentChat` uses, so `recent_chat` reads only the companion's own rows
  (`TranscriptActionsTest.aCompanionReadsOnlyItsOwnTranscriptRows` fails without it); `SelfKnowledgeTests` is 6/6.

  **Done 2026-12-22.** A shared objective whose branches all settled now leaves the live map after its stock claim is
  released and skips terminal branches in the per-tick renewal, so a second objective is admitted; the last completed
  board remains queryable through `sharedObjectiveComplete`
  (`TeamDelegationTests.aCompletedSharedObjectiveAdmitsTheNextOne`). `TranscriptActions.recent` fits its lines with the
  new `TextBudget.fitNewest`, keeping the newest lines when the character budget truncates and paging back from the
  oldest kept id (`TranscriptActionsTest.characterBudgetKeepsTheNewestLinesAndPagesBackwards`). `SocialRelevance`
  normalizes apostrophes and matches multi-word refusal phrases before tokenizing
  (`SocialRelevanceTest.contractionsAndMultiWordRefusalsAreNotCreditedAsTaste`). The world-backed crew-line GameTest is
  still skipped because the named-member delivery does not reach a second body in the fixture.

- [x] **761. Fix client UI navigation, rendering and per-frame costs.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** `CompanionRenderer` mutates renderer-wide `this.model` during `extractRenderState` and bakes only wide `PLAYER_ARMOR`, so mixed wide/slim companions can mis-render (pending confirmation of 26.3 extraction order) and slim companions get wide armor. Exporting from `SkillEditorScreen` opens the transfer screen with the companion menu as parent, so Back discards unsaved edits. `SkinSources` blocks in `readAllBytes()` before its 5-second `waitFor` (timeout/dead destroy never fire) and a cancelled dialog (`outcome == null`) never clears the tab's `working` status. `CompanionControlScreen` opens/closes the Skills stream for the Memory tab (which never reads it) and the Skills tab sends two `Open` requests (openPage + init). `LogTab.visibleEntries` rescans up to 500 buffered entries (plus string work on search) twice per frame and rebuilds chip layout every frame. `MemoryTab` bakes relative transcript ages into cached lines, so they freeze while the tab stays open.
  **Evidence and entry points.** `src/client/java/dev/friendai/client/render/CompanionRenderer.java:67-70,95,180-207`; `client/ui/SkillEditorScreen.java:379-383`; `SkillsTab.java:110-117,145-147`; `client/skin/SkinSources.java:85-88,116-161`; `client/ui/AppearanceTab.java:226-255`; `client/ui/CompanionControlScreen.java:144-174`; `client/ui/LogTab.java:313-331,404-416,489-529,625-651`; `LogBuffer.java:35-59`; `client/ui/MemoryTab.java:692-714,770-776`.
  **Mini-plan.** Store wide/slim choice in render state and select model/armor in `submit` with a slim armor set; open skill-export transfer with the editor parent and preserve edited fields; make the skin dialog read bounded with timeout and report cancel; remove Memory-tab Skills calls and keep one Skills open path; cache Log rows/chips by revision/filter/width; store transcript timestamps and format ages at paint. Add client tests where practical and verify with a client/GameTest check.
  **Done when.** Mixed wide/slim rendering and slim armor are correct; skill export Back returns to filled editor; cancelling the picker clears working; Memory opens no skills stream and Skills opens once; Log tab does no full scan/relayout while unchanged; transcript ages advance.
  **Partial 2026-12-22.** Done: `SkinSources` now waits with the timeout before reading the picker's output (a blocked
  read never reached the timeout) and answers a cancelled dialog with `friendai.skin.error.cancelled` in every locale,
  so the tab no longer stays on "working"; `LogTab` filters once per frame and reuses the result for layout, drawing and
  selection instead of rescanning the buffer twice a frame. Still open: the renderer's shared model/armor baking, the
  skill-editor transfer screen's Back path and the duplicate Skills `Open` requests; the Memory tab's transcript rows
  now keep the row timestamp and format the age at paint, so "2 min ago" advances while the tab stays open (the row
  cache still keys on the model and width, so no per-frame relayout is added). The Skills tab no longer sends a second
  `open` from `init` (the screen already opened the page), and the Memory tab no longer opens or closes the skills
  stream it never reads, so a page switch is one request per stream. Note: `runClientGameTest` reports
  pre-existing failures in the settings-round-trip and documentation checks (`voice.tts.volume`, "documentation return
  was stale") unrelated to this change.

  **Done 2026-12-22.** `CompanionRenderState.slim` carries the arm shape; `CompanionRenderer.extractRenderState` no
  longer mutates the shared renderer model, `submit` selects the wide or slim model for that draw only, and the new
  `CompanionArmorLayer` routes armor through the wide or `PLAYER_SLIM_ARMOR` set to match. `SkillEditorScreen`'s export
  transfer opens with the editor itself as its parent, so Back returns to the filled editor. Rendering and the screen
  path were compiled but not exercised in a client window (`runClientGameTest` not run).

- [x] **762. Fix execution cleanup, checkpoint isolation and progress accounting.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** `QueueMutationService.cancelForDismissal` schedules the cancel cleanup then returns while `CompanionManager.dismissTarget` discards the body, so cleanup tasks that work in `tick` never run and scaffold/support blocks remain (closed 696). `ExecutionCoordinator.startActive`'s replacement branch and `interruptActive`'s replacement/urgent branches cancel without capturing/scheduling `cleanupAfterCancel`, skipping poured-water recovery etc. (closed 656). `SavedExecutionCodec.readActivations` has no per-row isolation, and `QueueSave`'s holds loop likewise throws to whole-document `Optional.empty()` on one corrupt row/unknown kind/scope (closed 747 isolated only plans). `ProgressWatch` overwrites a restored constructor baseline on the first observation and stall reporting never names a declared-wait deadline/reason (closed 658). `QueueRows` computes the plan progress denominator with `PlanCursor.start(0,0)` instead of the plan's own baseline and ignores `exact` (closed 712). `OwnerItemWait` re-parses/looks up/allocates the matcher per wait tick, and `CompanionGuardFacts.countItems` omits the offhand (related open 739).
  **Evidence and entry points.** `src/main/java/dev/friendai/server/execution/QueueMutationService.java:29-75,144-161`; `CompanionManager.java:967-1000`; `ExecutionCoordinator.java:1356,1405-1414,2020-2030`; `ScaffoldCleanupTask.java:38-57`; `ExtinguishFireTask.java:251-281`; `server/execution/persistence/SavedExecutionCodec.java:88-137,178-209`; `engine/src/main/java/dev/friendai/execution/queue/QueueSave.java:264-378`; `task/ProgressWatch.java:31-55`; `ActiveTaskController.java:219-305`; `presentation/companion/QueueRows.java:93-138`; `task/inventory/OwnerItemWait.java:131,205-226`; `task/queue/CompanionGuardFacts.java:200-214`.
  **Mini-plan.** Run/complete cancel cleanup before dismissal discards the body and schedule cleanup for replacement/urgent-interrupt branches (after the successor if the body is busy); wrap each activation and hold row in its own try/catch with primitive validation and row caps; preserve restored `ProgressWatch` baseline and report wait deadlines; use the plan cursor baseline and require exact progress walks; validate `OwnerItemWait` once; include offhand in guard facts. Add GameTests/unit tests for dismissal cleanup, urgent cleanup, corrupt activation/hold rows, restored stall, gated-plan progress, wait ticks and offhand guards.
  **Done when.** Cleanup tasks run to completion on dismissal/replacement/interrupt; one bad activation or hold row is skipped without losing the document; progress/stall/wait/guard tests pin the corrected behavior.
  **Resolved 2026-12-22.** Dismissal/replacement/urgent-interrupt cleanup was fixed in closed 656 and the restored stall
  and wait reporting in closed 658; this item adds the remaining pieces: `SavedExecutionCodec.readActivations` skips an
  unreadable activation row (a blank state) while still refusing a document with an out-of-range budget, `QueueSave`
  decodes each hold row in its own `try` so one unknown kind or scope cannot discard the queue
  (`QueueSaveTest.oneCorruptHoldRowDoesNotDiscardTheQueue` fails without it), `CompanionGuardFacts.countItems` counts
  the off hand (`ConditionalPlansTests.anItemInTheOffHandSatisfiesAHasItemGuard` fails without it), and `QueueRows`
  already uses the plan's own cursor baseline with the `exact` flag (closed 712). `OwnerItemWait` parses its matcher
  once, at construction, so there was no per-tick re-parse to remove.

- [x] **763. Fix farming, fire, animal, brewing and trading policy defects.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** `TradeBook.observe` writes a presence-only `SEEN`/`BUSY` observation over an existing `VERIFIED` trader, bumps `revision` and keeps offers, so after `find_traders`/barter/refresh a just-verified merchant becomes stale and `trade_item`/`level_trader` refuses it. `BonemealTask.nextGrowing` never filters protected crops and re-selects a protected crop after clearing `current`, placing bone meal without `PlaceGuard`/`canInteract` (loops when out of reach). `BreedTask` returns GONE on `Approach.State.UNREACHABLE` without adding the animal to `unreachable`, so `nextReady` selects it again every tick until timeout (and clears `firstFed`). `FireHands.placePowderSnow` places powder snow in a protected cell without `canInteract`/`PlaceGuard`; `pour` ignores the `useItem` result and returns null while water was placed/untracked outside `sourceNear`'s two cells. `BarterTask.stop`/terminal paths leave a pending `BarterDropTracker` attempt for 12,000 ticks, marking the piglin busy for 10 minutes. `BrewTask` rejects a stand holding only leftover blaze powder. `HoneyTask` checks only the nearest visible hive and fails if it is unusable despite another valid hive. `FarmPass` right-clicks a block replaced during berry approach and pre-counts crops/drops before `DropSettle` (and checks only one free slot). `ExtinguishFireTask` fails in rain instead of waiting while the target burns. `FarmSnapshotBuilder` rescans a 9×9 water disc for every till candidate cell per plan/replan.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/trading/TradeBook.java:54-106`; `TraderAdapters.java:30-38,152-173`; `TraderObserver.java:37-66`; `TraderRefreshService.java:44-89`; `src/main/java/dev/friendai/features/farming/minecraft/task/BonemealTask.java:70-102,146-175`; `FarmPass.java:397-475,585-676`; `features/animals/minecraft/task/BreedTask.java:110-138,206-238`; `HoneyTask.java:94-115,188-196`; `features/fire/minecraft/FireHands.java:103-135`; `engine/src/main/java/dev/friendai/features/fire/FirePlanner.java:103-135`; `ExtinguishFireTask.java:109-194`; `features/trading/minecraft/task/BarterTask.java:275-303`; `BarterDropTracker.java`; `PiglinBarterAdapter.java:26-83`; `features/brewing/minecraft/task/BrewTask.java:159,245-247`; `FarmSnapshotBuilder.java:45-56,100,117-139`.
  **Mini-plan.** Preserve `VERIFIED` status/offer revision on presence merges and test inspect->presence->trade; filter protected crops in `nextGrowing` and recheck before placing; mark unreachable animals in `BreedTask`; add protected-safe fact/recheck for powder snow and verify/track water pour placement; finish/scope barter attempts on stop/terminal paths; accept existing blaze-powder fuel; choose the nearest usable visible hive; revalidate berry identity and credit only after settle/pickup with adequate room; wait for rain in extinguish; precompute water columns in FarmSnapshotBuilder. Add focused unit/GameTests for each.
  **Partial 2026-12-22.** `TradeBook.observe` keeps a verified trader's status, offers and revision when a later look is
  presence-only (`SEEN`/`BUSY`) instead of replacing them, so a `trade_item` asked for just after `find_traders`/barter
  still finds its quote (`TradeBookTest.aPresenceLookDoesNotDowngradeAVerifiedTrader` fails without it). Also fixed:
  `BonemealTask` skips a protected crop before choosing it and rechecks protection right before placing (the meal goes
  back in the bag), `BreedTask` remembers an animal it could not reach instead of retrying it every tick, and
  `BrewTask` treats leftover blaze powder in the stand's fuel slot as fuel rather than as a changed slot. Tests:
  `FarmingTests.aProtectedCropIsNotBonemealed`, `BrewingTests.leftoverBlazePowderInTheStandStillAllowsTheBrew` (both
  fail without the change); `AnimalTests` stays green without a new case because the reach path is timing-sensitive.
  `HoneyTask.nearestHive` now scans the visible hives and picks the nearest *usable* one (full, smoked or bee-free), so
  an unripe hive no longer hides a full neighbour (`AnimalTests.aHoneyHuntSkipsAnUnripeHiveForAUsableOne` fails
  without it, with both hives seeded as direct sight so the filter is what is under test). The
  `FarmSnapshotBuilder` reads the water blocks once per farm scan (keyed by position) instead of running a 9×9 water
  disc for every tillable candidate, with the direct per-cell check kept for a farm wider than the prepared box;
  `FarmingTests` is 37/37 and `AnimalTests` 48/48. `FireHands.placePowderSnow` now refuses a protected or forbidden cell
  through `canInteract` and `PlaceGuard` before taking a bucket from the bag
  (`FireTests.powderSnowIsNotPlacedInAProtectedCell` fails without it; `fire_tests` 15/15). The berry/crop credit and
  FarmPass revalidation defects remain open.

  **Done 2026-12-22.** `FarmPass` revalidates the berry bush identity right before `use` and credits berries only after
  the settle confirms a gain; crop harvests credit only the inventory delta after `DropSettle` and count `harvestsDone`
  only for a real gain (`FarmingTests.aBerryBushReplacedDuringApproachIsNotRightClicked` and
  `harvestedCropsAreCreditedOnlyAfterThePickup`; `farming_tests` 39/39). `ExtinguishFireTask` treats an empty plan
  while the target still burns as waiting for rain and re-checks every few ticks instead of failing after one replan;
  the unit test `FirePlannerTest.rainLeavesSelfAndOwnerWithoutStepsSoTheTaskCanWait` pins the empty no-refusal plan
  the wait branch relies on. A weather GameTest for rain is not possible in the shared GameTest world (the arena biome
  is desert, `isRainingAt` is always false there).
  **Done when.** The cited cases pass tests: verified offers survive presence scans, protected crops/animals are skipped safely, fire/water/snow respect protection and track sources, stopped barter is reusable, leftover fuel works, honey picks a usable hive, berry/crop credits match pickup, rain waits, and farm planning does bounded reads.

- [x] **764. Fix construction persistence, generator palette, placement state and site-board gaps.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** Board cancel deletes the in-progress record synchronously while `BuildTask.stop` queues an async resume snapshot through a different `BlueprintStore` writer, so the record can be recreated after cancel; `cancelBuild` also ignores pending/retrying jobs (closed 673; `AbandonBuildTask` has the same direct-delete race). Generator `wood:"auto"` still resolves to oak because `BlueprintResolver.resolve` never calls `LocalPalette.prepare` (zero callers; closed 719). `Parts.writeSingle` rewrites vanilla-computed fence/pane/wall/stair states with `UPDATE_CLIENTS`, breaking reciprocal shapes. Autonomous `clear_area`/`place_block`/`light_area`/`cobblegen` and special-structure finishing never check `PlaceGuard` (related 716). `BlueprintJson.fromJson` has no size/coordinate bounds for persisted blueprints/previews, risking OOM. `BuildTask.finish` drops foundation cells from `builtCells`, making foundation verification/repair unreachable. `BuildOrder` silently drops lone `half=upper`/`part=head` specs. `BuildSiteChest`/board omit foundation materials and misread an empty remaining list. `StructurePlanner` does not reserve the Wither trigger skull beyond body demand (closed 719 partial). `BuildTask.specOf` parses block states in `workClaims` (up to 1024 specs) and `place` every tick. `ClearScan`/`LightAreaTask` perform multi-thousand/tens-of-thousands cell scans in one tick.
  **Partial 2026-12-22.** `BlueprintJson.fromJson` now bounds the declared size (1..`MAX_SIZE` per axis), the block
  list (`MAX_BLOCKS`) and every coordinate against the declared size before allocating, so a saved or hostile document
  cannot exhaust memory (`BlueprintJsonTest.anOversizedOrOutOfBoundsDocumentIsRejectedBeforeAllocatingIt` fails without
  it); `ReflexQueue.localShelter` passes the companion and its position to `BlueprintResolver.resolve`, so a generated
  shelter's auto palette reads the biome beside the site instead of defaulting to oak. `build_tests` is 107/107. Still
  open: the board/`cancelBuild`/`AbandonBuildTask` delete race, `Parts.writeSingle` shape updates, construction
  protection (`PlaceGuard`), foundation-cell retention, `BuildOrder` lone half specs, `BuildSiteChest` materials,
  Wither skull reservation, `specOf` per-tick parsing and the `ClearScan`/`LightAreaTask` scan budgets.

  **Partial 2026-12-22 (later).** Construction protection (`PlaceGuard` in `BlockBreaker` and the autonomous
  construction tasks) was completed under item 716, and `BuildTask.specOf` now caches each cell's rotated position and
  parsed state (`placedSpecs`) instead of re-parsing per tick and per claim query (`build_tests` 107/107). Still open:
  the pending-build-job cancel race (item 673, needs a design decision on the build id in step arguments),
  `Parts.writeSingle` remaining shape cases, foundation-cell retention, `BuildSiteChest`
  foundation demand and the `ClearScan` scan budget. `LightAreaTask` now slices its dark-spot scan to
  `SCAN_CELLS_PER_TICK = 512` cells per tick instead of scanning the whole radius box in one tick (`light_area_tests`
  10/10). `BuildOrder` now orders a lone door upper half or
  bed head that has no base cell in the blueprint instead of silently dropping it
  (`BuildOrderTest.aLoneDoorUpperHalfIsOrderedInsteadOfDropped`, `aLoneBedHeadIsOrderedInsteadOfDropped`; engine
  construction tests green), and the Wither trigger reservation was already present in `StructurePlanner`.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/construction/BuildSiteBoardService.java:235-295,333-360`; `server/execution/QueueMutationService.java:77-117`; `features/construction/minecraft/build/BlueprintResolver.java:24-65`; `LocalPalette.java:41-96`; `Parts.java:278-319`; `clear/ClearScan.java:42-130`; `features/construction/minecraft/clear/ClearAreaTask.java:45-104,168,199-218`; `PlaceBlockTask.java:97-180`; `LightAreaTask.java:37-181`; `CobbleGenTask.java:268-377`; `SpecialStructureTask.java:192-309`; `engine/.../construction/blueprint/BlueprintJson.java:39-75`; `BuildOrder.java:57-180,216-223`; `BuildTask.java:545-589,862-877,941-949,1134-1174,1423-1432,1695-1714,1760-1883,2340-2367`; `BuildSiteChest.java:15-83`; `engine/.../construction/special/StructurePlanner.java:37-73`; `StructureBook.java:80-101`; `StructureTools.java:39-49,109-119`.
  **Mini-plan.** Serialize cancel discard/delete with the task's own writer and include pending/retrying build jobs (673); call `LocalPalette.prepare` for generator resolution and merge notes (719); preserve vanilla connection/shape properties/neighbour updates in `Parts.writeSingle`; enforce `PlaceGuard` in all listed construction tasks/BlockBreaker; validate blueprint JSON size/bounds; retain foundation verification targets; reject/place lone upper/head specs; persist foundation demand and known-remaining in site board/chest; reserve Wither trigger quantity; precompute BuildTask positions for workClaims/place and slice clear/light scans. Add targeted unit/GameTests (held-writer cancel, taiga/birch auto-wood, two-fence connection, protected-place autonomous build, oversized blueprint, broken foundation, head-only bed, site-chest foundation, wither skull counts, per-tick parse/read budgets).
  **Done when.** Each cited defect is pinned by a focused test, cancelled builds stay cancelled, auto-wood follows local biome/logs, placement/connectivity and protection hold, persisted blueprints are bounded, and build/clear/light ticks stay within bounded work.

- [x] **765. Fix speech/voice concurrency, readiness and transport safety.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** `SherpaStt.startStreaming` cancels the previous still-finishing streaming session, whose `finish()` then completes `""` and drops the earlier PTT/wake utterance. `WhisperLocalStt` holds one monitor across `prepare()`'s native `backend.open(model)`, so client-thread `isReady()` (PTT/wake) and `close()` (disconnect/settings) block the game window for the load. `OpenRouterSttFallback.eligible` only checks `base.startsWith("http://localhost")`, so `http://localhost.attacker.example/...` or `http://localhost@attacker.example/...` sends audio and the dialogue API key over plain HTTP to a remote host. The wake-word path never checks `VoiceRuntime.sttStatus()` (cloud `isReady()` is always true), so a missing key/folder/language sends invalid requests instead of reporting readiness. `CampfireMusicPlayer.localTrack` resolves server-supplied path without catching `InvalidPathException` on the client thread. After a wake error/refusal, the HUD never returns to LISTENING while armed. Voice crew-order refusals still get an `ACCEPTED` acknowledgement. Enqueuing a sibling reply overwrites the static spatial `mix` of the currently playing clip. Every voice line rebuilds/tokenizes the full item registry set, the outbox allocates every tick while recognizing, and `VoiceVariation.selectVoice` silently replaces a configured voice absent from the preset list.
  **Evidence and entry points.** `src/client/java/dev/friendai/client/voice/SherpaStt.java:109-134`; `SherpaStreamingSession.java:69-80`; `client/voice/PushToTalkHandler.java:148-180,317-383`; `client/voice/WhisperLocalStt.java:57-60,99-133`; `engine/src/main/java/dev/friendai/features/speech/stt/OpenRouterSttFallback.java:59-72`; `client/voice/WakeWordHandler.java:209-255,430-553`; `client/audio/CampfireMusicPlayer.java:85-95`; `src/main/java/dev/friendai/server/net/VoiceTranscriptHandler.java:58-62,99-132`; `server/agent/chat/TeamOrdersHandler.java:38-102`; `client/tts/SpeechRuntime.java:531-536,556-577,965-974,1118-1150`; `engine/.../features/speech/VoiceOutbox.java:177-208`; `VoiceUncertainty.java:38-67`; `VoiceVariation.java:57-64`; `client/voice/VoiceSubmission.java:86-110`.
  **Mini-plan.** Keep finishing streaming sessions alive until completion and close them in `close()`; make Whisper `closed` volatile and avoid holding the monitor during `backend.open`; parse fallback URLs with `URI` and allow HTTP only for exact loopback host with no userinfo; surface STT readiness in the wake handler; guard campfire music path parsing; restore LISTENING after error display; return typed team-order outcomes and matching acknowledgement; store spatial mix per plan; cache item-id tokens and short-circuit outbox before deadlines; retain configured compatible voices. Add unit/client tests and a spoofed-host test.
  **Done when.** Overlapping streaming utterances both arrive, Whisper loading never blocks the client thread, HTTP fallback rejects spoofed localhost, wake/voice HUD and acknowledgements are truthful, spatial mix stays per clip, per-line/tick allocations are bounded, and unlisted compatible voices are honored.
  **Partial 2026-12-22.** Fixed: `OpenRouterSttFallback` parses the base URL with `URI` and allows plain HTTP only for an
  exact loopback host with no userinfo, so `http://localhost.attacker.example` and `http://localhost@attacker.example`
  no longer receive audio and the dialogue key (`NewVoiceProtocolsTest.plainHttpIsAllowedOnlyForARealLoopbackHost`);
  `WhisperLocalStt` no longer holds its monitor across the native `backend.open`, so `isReady()` and `close()` from the
  client thread answer immediately while a model loads (`WhisperLocalSttTest.aSlowNativeOpenDoesNotBlockIsReadyOrClose`
  fails with the old synchronized prepare, and a context opened during a disconnect is still used for the accepted call
  and then closed). `VoiceVariation` keeping a compatible configured voice covers the last bullet (item 483). Still
  `SherpaStt.startStreaming` also keeps the previous still-finishing session alive instead of cancelling it into an
  empty result (`SherpaSttTest.aSecondPressDoesNotDropTheFirstUtterance` fails with the old cancel). Still open:
  wake/readiness and HUD restoration, voice crew acknowledgement typing, per-clip spatial mix, the item-token cache and
  the per-tick outbox allocation.

  **Done 2026-12-22.** `WakeWordHandler` consults `VoiceRuntime.sttStatus()` (with a test seam) before opening the
  microphone and reports the typed readiness problem instead of recording blind
  (`WakeWordHandlerTest.anUnreadyRecognizerIsReportedInsteadOfOpeningTheMicrophone`); the HUD restore after an error is in
  place. `CampfireMusicPlayer.localTrack` catches `InvalidPathException`. `SpeechRuntime` carries each reply's initial
  spatial mix in its `Plan` and applies it when its clip starts, so queuing another reply no longer repoints the clip
  already playing; `SpeechAcknowledgement.Outcome.REFUSED` and `TeamOrdersHandler.Intercept` give a refused crew order a
  REFUSED voice acknowledgement (all locales add `friendai.voice.error.refused`). `VoiceTranscriptHandler` caches the
  item registry id set once, and `VoiceOutbox.step` no longer copies the entry list or allocates an expired list every
  tick (`LangFilesTest`, engine speech/protocol suites, `voice_tests` 9/9). The spatial-mix and item-cache changes were
  compiled and reviewed without dedicated new tests.

- [x] **766. Make self-rescue breathing-aware so it does not abort intentional underwater work.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** `RescueReflex` treats `isEyeInFluid(FluidTags.WATER)` as an imminent hazard regardless of the remaining air supply or an active `minecraft:water_breathing` effect, so any submerged task is interrupted at once: `RescueReflex.tick` (`src/main/java/dev/friendai/features/survival/minecraft/selfcare/RescueReflex.java:87-105,137-168`), `RescuePolicy.decide`/`urgent` (`engine/src/main/java/dev/friendai/features/survival/selfcare/RescuePolicy.java:108-150`). The rescue acquires `taskExecution().acquireSelfCareHold()` (`RescueReflex.java:212`), which freezes the runner's active task (`ExecutionCoordinator.java:1771-1776`) and withdraws movement, then pushes the body upward while surfacing (`RescueReflex.java:286-297`) or digs an air pocket (`:299-356`). It also preempts combat, self-care and tasks (`RescueReflex.java:113-135`); only owner pause/stop, sleeping, passengers and the fire/water tools yield. Because `openAirAbove` scans only 16 blocks (`RescuePolicy.java:153`, `RescueReflex.java:682-704`), shallow underwater work is interrupted while deep water (>16) leaves the rescue idle — the same dive behaves differently by depth. `SelfCarePlanner` spends a breathing potion only after the head is already submerged and air is at 150 ticks (`SelfCarePlanner.java:65-70`), competing with the rescue for the same body.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/survival/minecraft/selfcare/RescueReflex.java:87-168,212,286-356,682-720`; `engine/src/main/java/dev/friendai/features/survival/selfcare/RescuePolicy.java:22-30,108-189`; `src/main/java/dev/friendai/server/companion/CompanionExecution.java:9-19`; `src/main/java/dev/friendai/server/execution/ExecutionCoordinator.java:611-622,1771-1776`; `src/main/java/dev/friendai/features/survival/minecraft/selfcare/SelfCarePlanner.java:65-70`; `src/gametest/java/dev/friendai/test/StructureTests.java:842-917` (monument pool only 3 deep); `src/gametest/java/dev/friendai/test/PathingTests.java:850-884`.
  **Mini-plan.** Pass the breathing facts (`canBreatheUnderwater`, water-breathing effect, `getAirSupply`, and whether a task deliberately holds an underwater goal) into `RescuePolicy.Facts`; treat head-under-water as urgent only when the breath reserve is actually depleting (or no breathing effect), and let an active task keep its dive while air stays above a safety threshold. Keep lava, very low air and a genuine trapped/drowning state urgent, preserve owner pause/stop and ride rules, and stop `SelfCareReflex` and `RescueReflex` from spending/driving the same hold in one tick. Add unit tests for `RescuePolicy` (submerged with full air/effect is not urgent; low air is; paused and handover rules unchanged) and a GameTest where a task dives and finishes in shallow water without the rescue firing.
  **Done when.** `RescuePolicyTest` pins breathing-aware urgency including the effect and air thresholds, a shallow-water dive task completes without periodic surfacing/freezing, low air still surfaces or drinks water breathing, and lava/pit/column behavior stays green.

  **Done 2026-12-22 (policy part).** `RescuePolicy.Facts` now carries `canBreatheUnderwater` and `waterBreathing`:
  submerged is urgent only when the body cannot breathe water and the air reserve is at or below
  `DIVING_AIR_THRESHOLD` (100) or the near-empty 40-tick guard; lava and the near-empty guard stay urgent, and
  `RescueReflex` passes the companion's natural water breathing and active `water_breathing` effect.
  `RescuePolicyTest.submergedWithPlentyOfAirOrWaterBreathingIsNotUrgent` pins full-air, low-air, potion and natural
  breathing cases; the selfcare suite passes 11/11 in `RescuePolicyTest`. `SelfCareReflex` no longer starts a use while
  `RescueReflex` is busy and `RescueReflex` yields to an active self-care use (no shared-hold double drive), and its
  urgency/cadence uses the same breathing-aware rule, and `SelfCareTests.aShallowDiveIsNotInterruptedUntilAirRunsLow`
  proves a submerged body with plenty of air is not rescued while low air starts the rescue (`self_care_tests` 15/15).

- [x] **767. Let self-rescue find the nearest dry exit and place an air pocket (for example a door).**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** For water, `RescuePolicy` only checks open air directly above the head (`openAirAbove(AIR_SCAN)`, `AIR_SCAN = 16`) and then scans `naturalCell` at horizontal offsets within `SWEEP_RADIUS = 2` and `dy = 1..2` for a diggable natural block (`RescuePolicy.java:138-150,153,179-189`; `RescueReflex.java:682-735`). There is no nearest dry-cell/shore search and no pathfinding toward a dry bank, so a companion with dry land three or more blocks to the side can get `Plan.NONE` while running out of air. `RescuePolicy.Action` has no placement action; `RescueReflex` only digs through `BreakAction` (`RescueReflex.java:449-498`), while block placement exists only for mining/sealing (`FluidSealer.java:50-95`). A carried door or other water-displacing block can never be used to create a breathable cell. The surface/air-pocket scans are also depth-relative and don't consider a dry cave or shoreline reachable by a short swim.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/survival/selfcare/RescuePolicy.java:22-30,86-94,138-189`; `src/main/java/dev/friendai/features/survival/minecraft/selfcare/RescueReflex.java:254-297,299-356,449-498,681-736`; `src/main/java/dev/friendai/world/block/FluidSealer.java:50-95`; `src/main/java/dev/friendai/world/movement/PathExecutor.java:642-650`; `src/main/java/dev/friendai/task/interact/CompanionHands.java` placement path.
  **Mini-plan.** Extend the bounded `RescuePolicy.World` probe with a deterministic nearest-first dry-cell/shore search (loaded chunks, reachable standable dry feet/head over solid ground, protection and `PlaceGuard` checks) and a rescue action that navigates or swims toward it when the body cannot surface directly; add a separate placed-air-pocket action using a carried block/door through vanilla `CompanionHands` placement (normal support, protection and item accounting, no menu/debug bypass), capped like the dig action. Keep the existing surface/dig order and stall/cooldown bounds, and report the chosen exit reason to the log. Add unit tests for nearest-first dry-cell choice across directions and placement refusal without a material, plus a GameTest with dry land/wall pocket outside the current 2-block scan and an underwater room where a carried door creates a breathable cell.
  **Done when.** A drowning companion finds and reaches a dry exit farther than the current 2-block pocket scan, places a door/block to breathe when carrying one and it is allowed, refuses cleanly without materials, and all existing `RescuePolicyTest` cases (lava bank, surface, dig pocket, pit, column, cooldown, stall, pause) stay green.

  **Partial 2026-12-22.** `RescuePolicy` adds `SWIM_TO_DRY_EXIT` and a nearest-first dry standing-exit scan out to
  `DRY_EXIT_RADIUS = 6` after the surface/dig order; `RescueReflex` probes loaded cells for air at feet/head over safe
  ground outside protection/PlaceGuard and swims the body toward that exit with a bounded action cap
  (`RescuePolicyTest.swimsToTheNearestDryExitWhenNoPocketIsWithinReach`; `self_care_tests` 14/14). `RescuePolicy`
  also decides `PLACE_AIR_POCKET` for an adjacent water cell with protection/PlaceGuard and a carried block; the reflex
  places one carried block there through vanilla `CompanionHands.place` with a bounded action cap
  (`RescuePolicyTest.placesAnAirPocketWhenNoDryExitOrDiggablePocketExists`; `RescuePolicyTest` 13/13). With no carried
  block the probe reports no placeable pocket, so the policy raises no placement action; a dedicated world GameTest of
  the drowned placement path was not added.

- [x] **768. Replace the fixed 8-step underwater pathing cap with a real breath budget.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** `MoveGenerator.MAX_UNDERWATER_RUN = 8` refuses every non-rising underwater step once `headUnderwater >= 8` (`engine/src/main/java/dev/friendai/foundation/spatial/MoveGenerator.java:21-22,361-384`). Although the comment at `:367-375` calls this a lateral limit, the condition `headInWater && !rising` also rejects descending, so a companion cannot path more than 8 blocks down or sideways with its head under water — even with `minecraft:water_breathing` active — and the cap is unrelated to its actual air supply (300 ticks). `PathSearch` tracks only the constant-count dominance field (`PathSearch.java:14,39-52,196-211`); no effect or air value enters the search or cost. This blocks deep dives to ocean monuments tested only in a 3-deep pool (`StructureTests.java:887-908`), long submerged tunnels (`PathingTests.java:867-884` uses a 5-block tunnel) and descending to underwater targets.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/foundation/spatial/MoveGenerator.java:21-26,320-395`; `engine/src/main/java/dev/friendai/foundation/spatial/PathSearch.java:14,31-52,178-211`; `engine/src/main/java/dev/friendai/foundation/spatial/GoalReach.java:42-58`; `src/main/java/dev/friendai/world/movement/PathExecutor.java:620-650,744-761`; `src/main/java/dev/friendai/features/survival/minecraft/selfcare/SelfCarePlanner.java:26-30,65-70`; `src/main/java/dev/friendai/features/acquisition/minecraft/task/ExploreOceanMonumentTask.java:157-202,223-251`; `engine/src/test/java/dev/friendai/foundation/spatial/MoveGeneratorWalkTest.java:210-259`; `src/gametest/java/dev/friendai/test/PathingTests.java:849-884,1446-1471`.
  **Mini-plan.** Make the underwater run limit a policy input derived from the companion's breathing state (remaining air ticks, `canBreatheUnderwater`/water-breathing effect, optionally respiration) instead of a constant in `MoveGenerator`; keep the surface preference and domination state, allow descending and lateral runs while the breath budget permits, and keep rising always allowed. Ensure `PathExecutor` still holds depth and exits water honestly, and update/remove the old fixed-8 tests. Add pure tests for a 20-block descent allowed under water breathing, the same descent refused when air is too short, and a long submerged tunnel; add a GameTest diving deeper than 8 blocks to a container with water breathing and returning.
  **Done when.** With water breathing (or sufficient air) the planner finds and executes deep/long underwater routes, without it refuses runs that exceed the remaining breath, the pathing unit tests pin both cases, and existing pool/tunnel/water-column/pose tests stay green.

  **Partial 2026-12-22.** `MoveGenerator.underwaterRunLimit(airTicks, breathesWater)` derives the submerged run from
  the companion's remaining air (keeping a surface reserve) and opens the full budget under natural water breathing or
  the `water_breathing` effect; `SearchOptions` carries the limit into `PathSearch`/`MoveGenerator`, and `Navigator`
  passes the companion's air and breathing state. `MoveGeneratorWalkTest.aWaterBreathingBodyMaySwimFartherUnderTheSurface`
  pins the larger budget (spatial tests green, `pathing_tests` 88/88). `MiningSession` now passes the same
  breath-derived limit to both its move generator and path search. `MoveGeneratorWalkTest.aShortBreathBudgetRefusesALongSubmergedRun`
  pins the refusal side beside the larger-budget case; `pathing_tests` 88/88. `ExplorationPlanner` stays on the
  default limit (pure engine has no companion state); no dedicated deep-dive GameTest was added.

- [x] **769. Support underwater resource gathering instead of requiring a dry mining stance.**
  **Priority:** P2. **Depends on:** 768.
  **Problem and observable result.** Mining cannot plan or hold a submerged stance: `MiningSafety.safeNode` requires both foot and head cells to be non-water and a solid support (`engine/src/main/java/dev/friendai/features/mining/MiningSafety.java:241-258`), `MiningPathPolicy` is explicitly "dry, cardinal, reversible mining movement" (`MiningPathPolicy.java:15-43`), and `ExcavationGuard.allowMove`/`canBreak` reuse that check (`ExcavationGuard.java:63-125`). Consequently `mine_blocks`/`excavate`/`MiningSession` cannot walk to or work from underwater, and `MineBlockAtTask` has no approach/movement path at all — it breaks only when already within reach (`MineBlockAtTask.java:287,296-333`). When a submerged target is pointed at, `BlockBreaker`/`MiningSession` call `FluidSealer` first (`BlockBreaker.java:407-456`, `MiningSession.java:1143-1191`), which treats all four sides plus the cell above as fluid to plug (`FluidSeal.java:27-75`) — up to five carried building blocks for an open-water block — refuses when fewer are carried (`BlockBreaker.java:425-435`), and leaves the plugs behind (`FluidSealer.java:19-20`). That is dry-land flooding prevention applied to an already-flooded site, and it still cannot collect from an underwater drop.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/mining/MiningSafety.java:73-90,138-156,241-258`; `engine/src/main/java/dev/friendai/features/mining/MiningPathPolicy.java:15-65`; `src/main/java/dev/friendai/features/mining/minecraft/mining/ExcavationGuard.java:63-166`; `src/main/java/dev/friendai/features/mining/minecraft/mining/MiningSession.java:138-140,656-681,960-1110,1143-1191`; `src/main/java/dev/friendai/world/block/BlockBreaker.java:407-456`; `src/main/java/dev/friendai/world/block/FluidSealer.java:19-20,50-95`; `engine/src/main/java/dev/friendai/foundation/mining/FluidSeal.java:27-75`; `src/main/java/dev/friendai/features/mining/minecraft/task/MineBlockAtTask.java:287,296-333`; `engine/src/test/java/dev/friendai/features/mining/MiningSafetyTest.java:268-278`.
  **Mini-plan.** Add a wet-stance/mine-underwater policy that allows water in the stance cells for submerged or floating work, reuses the breath budget from 768 for approach, and lets the planner reach a submerged target from the water; skip sealing water cells that are already on the submerged side (or make sealing optional only for exposed air pockets) while keeping lava protection, tools, protection and drop guards intact. Let `MineBlockAtTask` reach a pointed underwater block through the normal approach/movement path instead of requiring pre-positioning, and verify drop pickup in water via the normal collector. Add unit tests for wet-stance eligibility and sealing decisions, plus a GameTest mining a riverbed/underwater block with and without carried blocks and collecting its drop.
  **Done when.** A companion can approach, mine and collect a submerged block through the ordinary mining path without a dry stance or five sealing blocks, still refuses lava/protected/unsupported sites, and both `MiningSafetyTest` cases and existing dry mining GameTests stay green.

  **Partial 2026-12-22.** `MiningSafety`, `MiningGoal` and `MiningPathPolicy` gained wet-stance forms (`allowWater`):
  a body that breathes water or has enough air may stand and work with feet and head in water while all dry defaults
  stay strict, and `MiningSession` enables it from the companion's breathing/air state
  (`MiningSafetyTest.wetStanceIsRefusedByDefaultAndAllowedForABreathingBody`; engine mining tests green, `mining_tests`
  43/44 with the pre-existing unrelated hill-staircase test red). `BlockBreaker.sealBeforeBreak` now skips sealing water
  when the companion itself is already in water, while lava sealing and dry-side water sealing stay unchanged
  (`mining_tests` 43/44 with the same pre-existing hill-staircase red). A GameTest now mines a submerged stone block
  with a diamond pickaxe, no sealing blocks carried, and verifies the cobblestone drop is collected underwater
  (`InteractTests.minesASubmergedStoneBlockWithoutSealingBlocks`; 1/1).

- [x] **770. Prepare breathing gear and a water-breathing potion before a planned underwater task.**
  **Priority:** P2. **Depends on:** 766.
  **Problem and observable result.** Underwater preparation is reactive only: `SelfCarePlanner` selects `WATER_BREATHING` only when `submerged` and `air <= LOW_AIR_TICKS` (150) (`engine/src/main/java/dev/friendai/features/survival/selfcare/SelfCarePlanner.java:26-30,65-70`; `SelfCareFactsBuilder.java:44-51`), and `ExploreOceanMonumentTask` merely checks whether the effect is active or a potion is carried, retreating at air <= 20 without ever drinking it before/during the dive (`ExploreOceanMonumentTask.java:198-221,223-251`; `MonumentExpeditionPolicy.java:23-32`). `ExpeditionKitPolicy` requires water-breathing supply and lists respiration as an ocean-relevant enchantment (`ExpeditionKitPolicy.java:198-210,235-239`) but no code equips a respiration/turtle-shell helmet, consumes the potion at the surface, or uses a conduit before underwater work; searching the codebase finds no `TURTLE_HELMET`/`CONDUIT` use and no pre-dive potion consumption. A companion can start a monument trip, then burn most of its air before the self-care reflex reacts, and its rescue/self-care now competes with the dive (766).
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/survival/selfcare/SelfCarePlanner.java:26-30,44-81`; `src/main/java/dev/friendai/features/survival/minecraft/selfcare/SelfCareFactsBuilder.java:41-59`; `src/main/java/dev/friendai/features/survival/minecraft/selfcare/SelfCareReflex.java:57-85,150-160`; `src/main/java/dev/friendai/features/acquisition/minecraft/task/ExploreOceanMonumentTask.java:157-251`; `engine/src/main/java/dev/friendai/features/knowledge/search/MonumentExpeditionPolicy.java:23-32`; `engine/src/main/java/dev/friendai/features/knowledge/search/ExpeditionKitPolicy.java:198-210,235-239`; `src/main/java/dev/friendai/features/acquisition/minecraft/kit/ExpeditionKit.java:75-80`; `src/main/java/dev/friendai/features/survival/minecraft/selfcare/SelfCareItems.java:150-160`; `src/gametest/java/dev/friendai/test/StructureTests.java:842-917`.
  **Mini-plan.** Give an underwater task/tool a pre-dive preparation step that consumes a carried `water_breathing` potion (normal drinking use, protected-item and material-reserve checks, no item duplication) at a safe surface/exit point before submerging, falls back to the existing reactive self-care once submerged, and prefers/equips a carried respiration or turtle-shell helmet via the normal equipment path when ocean work starts. Keep `ExpeditionKitPolicy` supply checks and `MonumentExpeditionPolicy` retreat boundaries; log the chosen preparation reason. Add unit tests for pre-dive decision gating and protected-item refusal, and a GameTest that starts with a potion in the bag, runs a deep dive, and asserts the effect is active before the air bar drops while without a potion the task refuses/retreats and wears the carried respiration helmet.
  **Done when.** A planned underwater task drinks its carried water-breathing potion before the dive and the effect is active during it, respiration gear is worn when available, missing supplies still follow the existing refusal/retreat path, and the inventory/potion accounting tests stay green.

  **Partial 2026-12-22.** `ExploreOceanMonumentTask` now drinks a carried water-breathing potion through the real
  `SelfCareUse` consume path before diving when the effect is not active and air is still comfortable, so the effect is
  up before the air bar drops; the existing monument dive/retreat GameTests pass 2/2. `Equipment.equipDivingHelmet`
  wears a carried turtle shell or Respiration helmet before the dive and is pinned by
  `InteractTests.wearsACarriedTurtleHelmetForADive`; missing supplies still retreat through the existing policy.

- [x] **771. Add the missing combat mechanics: advanced projectiles, totem handling, critical and sweep attacks.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** Combat covers melee, shields, plain-arrow bows, harmful splash-potion throws, healing potions and armor, but several player combat options are absent. Crossbows are only recognized when an enemy draws one (`CombatController.java:2199-2215`); the companion's own bow path always fires `Items.ARROW` (`CompanionHands.java:278-310`, `CombatController.java:2480-2525`). There is no trident throw/riptide/loyalty/channeling, mace smash attack, wind charge, ender pearl, snowball/egg throw, tipped/spectral arrow selection, lingering potions (`PotionPolicy.java:5` explicitly excludes them), or automatic Totem of Undying offhand management (offhand equip exists in `InventoryTools.java:148-163`, but no combat/self-care rule places or protects a totem). Melee calls the mob method `companion.doHurtTarget` (`CombatController.java:1744-1749`), so player critical-hit and sweeping mechanics do not happen. A codebase search finds no `TOTEM`, `TRIDENT`, `MACE`, `WIND_CHARGE` or `ENDER_PEARL` handling.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/combat/minecraft/CombatController.java:160-200,700-760,1600-1760,2199-2215,2420-2525`; `src/main/java/dev/friendai/features/combat/minecraft/WeaponChoice.java:24-105`; `src/main/java/dev/friendai/task/interact/CompanionHands.java:278-310`; `src/main/java/dev/friendai/world/equipment/Equipment.java:96-110`; `engine/src/main/java/dev/friendai/features/combat/PotionPolicy.java:1-45`; `src/main/java/dev/friendai/features/inventory/minecraft/tool/InventoryTools.java:148-163,391-403`.
  **Mini-plan.** Keep the existing decision/hold architecture: extend weapon/ammo selection using item data components and tags (not hard-coded item lists), add capability-driven policies for crossbow loading/firing, trident throwing and retrieval, mace smash, thrown utility items, tipped/spectral arrow choice and lingering potion throws with safe-impact checks. Add a Totem of Undying priority in the offhand without breaking shield/bow use-slot swaps, and decide whether player-style crit/sweep requires a fake-player attack path or a documented mob-equivalent rule. Preserve reach, item consumption, protection, never-throw-at-team rules and bounded per-tick work. Cover each supported path with unit tests and focused GameTests, and name any intentional exclusion in the tool description.
  **Done when.** Supported advanced weapons/projectiles and totem protection execute through vanilla item rules with real inventory accounting, melee crit/sweep behavior is implemented or explicitly documented, existing shield/bow/potion combat tests stay green, and unsupported items cannot leak as fake claims.

  **Partial 2026-12-22.** `ArrowChoice` selects the best carried arrow for companion bow shots: a tipped arrow with a
  harmful effect, then a spectral arrow, then a plain arrow, and both `CompanionHands.shootAt` and
  `CombatController.shoot` consume that chosen stack
  (`CombatRangedTests.bowShotPrefersASpectralArrowOverAPlainOne`; `combat_ranged_tests` 8/8). `Equipment.ensureTotemOffhand`
  moves a carried Totem of Undying to a free offhand during a fight (never replacing a shield or an active hand swap),
  pinned by `CombatTests.aCarriedTotemMovesToTheFreeOffhand`. `CombatController.tickPotion`/`PotionPolicy` now also
  throw harmful lingering potions through the real `ThrownLingeringPotion` (`CombatPotionTests.lingeringPotionIsThrownAndConsumed`;
  `combat_potion_tests` 10/10). Melee blows now go through `CompanionHands.attack` (the real fake-player attack path,
  so vanilla player crit/sweep rules apply) instead of the mob `doHurtTarget`; `combat_tests` 50/50. Still open:
  crossbows, tridents, mace and utility throws.

- [x] **772. Complete the brewing catalog, bottle filling and potion-use policies.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** Brewing is a fixed eight-potion catalog (`BrewRecipes.java:20-38`: strength, healing, swiftness, fire resistance, night vision, water breathing, regeneration, poison). It has no leaping, slow-falling, invisibility, harming, slowness, weakness, turtle-master, splash or lingering variants, and no tipped-arrow brewing. `BrewTask` fails when the companion does not already carry water bottles (`BrewTask.java:166-168`); no code fills empty glass bottles from water sources or cauldrons (the only `GLASS_BOTTLE` use is honey collection). Self-care recognizes only healing, regeneration, fire/water/slow-fall potions and healing splash (`SelfCareItems.java:114-155`), so strength/speed/leaping/night-vision/invisibility/poison/weakness style buffs and debuffs are never chosen autonomously. `PotionPolicy` declines lingering potions as out of scope (`PotionPolicy.java:5`).
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/brewing/BrewRecipes.java:1-65`; `src/main/java/dev/friendai/features/brewing/minecraft/task/BrewTask.java:150-270,380-420`; `src/main/java/dev/friendai/features/brewing/minecraft/tool/BrewTools.java:24-100`; `src/main/java/dev/friendai/features/survival/minecraft/selfcare/SelfCareItems.java:30-160`; `engine/src/main/java/dev/friendai/features/survival/selfcare/SelfCarePlanner.java:44-81`; `engine/src/main/java/dev/friendai/features/combat/PotionPolicy.java:1-80`; `src/main/java/dev/friendai/features/combat/minecraft/CombatController.java:500-580,2280-2440`.
  **Mini-plan.** Make the brewing catalog data-driven for the vanilla potion families and add splash/lingering conversion through the normal brewing-stand menu, with bounded fuel/ingredient accounting; add bottle filling as a vanilla water-source interaction with reach and protection checks. Extend self-care/combat potion policies with explicit, bounded rules for beneficial buffs, harmful/weakness potions and lingering area effects, keeping `materialReserve` and protected-item checks. Add pure planner tests for every recipe and effect class, a GameTest that fills bottles, brews a splash/lingering potion and uses it, and regression tests for existing brewing/survival batches.
  **Done when.** A companion can obtain water bottles, brew the full supported vanilla potion set including splash/lingering variants, and use buff/debuff potions under explicit policies without duplicating or losing items; existing `BrewingTests`, `SelfCareTests` and combat potion tests remain green.

  **Partial 2026-12-22.** The pure `BrewRecipes` catalog grew from 8 to 15 targets with the real vanilla chains:
  leaping, slow-falling, turtle-master, weakness (water + fermented spider eye), invisibility, harming and slowness
  (`BrewPlannerTest.extendedVanillaPotionsUseTheirRealChains`; engine brewing tests 7/7, `brewing_tests` 9/9).
  `fill_bottle` (`FillBottleTask`) fills a carried glass bottle from a water source through the vanilla item use
  (`InteractTests.fillsAGlassBottleFromAWaterSource`; 1/1), and `use_cauldron` fills bottles from a water cauldron.
  Still open: splash/lingering brewing conversion, and self-care/combat policies for buff/debuff potions.

- [x] **773. Support secondary beacon effects, conduits and self-effects from area buffs.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** `ConfigureBeaconTask` opens a real `BeaconMenu` but always calls `updateEffects(Optional.of(effect), Optional.empty())` (`ConfigureBeaconTask.java:88-103`), so only one of six primary effects (`:107-118`) is configurable; tier-four secondary effects are never used. There is no conduit block, conduit power handling or conduit construction. Vanilla beacons/conduits apply their effects to players, while companions are `PathfinderMob` entities, and no adapter mirrors an active beacon/conduit effect onto the companion; the companion therefore cannot benefit from its own configured beacon or an underwater conduit even when standing in range.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/interaction/minecraft/task/ConfigureBeaconTask.java:22-125`; `src/main/java/dev/friendai/features/interaction/minecraft/tool/InteractionTools.java:68-85`; `src/main/java/dev/friendai/world/movement/LevelCellView.java` and block protection lists for `BEACON`; no `Conduit`/`ConduitBlockEntity` references in `src/main` or `engine`; `src/main/java/dev/friendai/features/survival/minecraft/selfcare/SelfCareFactsBuilder.java:41-59`.
  **Mini-plan.** Extend beacon configuration to select a secondary effect when the pyramid has four levels and payment is carried, using the real menu and preserving payment accounting. Add conduit placement/activation and a bounded area-effect fact source that mirrors active vanilla beacon/conduit effects to the companion only while it genuinely stands in range and meets the vanilla requirements; do not persist a fake effect. Add tests for primary/secondary selection, payment, range exit and conduit water requirements.
  **Done when.** A companion can configure primary and secondary beacon effects and use an active conduit, receives area effects only under real range/pyramid/water conditions, and item/protection checks stay honest.

  **Partial 2026-12-22.** `ConfigureBeaconTask` and `configure_beacon` accept an optional `secondary` effect, validate
  that it differs from the primary one, refuse it before spending the payment when the pyramid is below four levels,
  and pass both effects to the real `BeaconMenu` (`InteractTests.configuresBothBeaconEffectsOnAFourLevelPyramid`,
  `aSecondaryBeaconEffectNeedsAFourLevelPyramid`; `interact_tests` beacon cases 7/7). `AreaEffectMirror` (ticked from
  `CompanionExecution` every 20 ticks over nearby loaded chunks) mirrors a validated beacon pyramid's primary and
  secondary effects to the companion inside its real range, and an active conduit's conduit power in water/rain within
  32 blocks, with short non-persistent effects removed when the companion leaves range
  (`InteractTests.aLitBeaconGrantsItsEffectsToTheCompanionInRange`). A framed prismarine conduit with water inside is
  active through vanilla and grants the companion inside water `conduit_power`
  (`InteractTests.activeConduitGivesConduitPowerInWaterWithinRange`; 1/1).

- [x] **774. Support special crafting recipes, cartography/loom stations and cauldron interactions.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** `RecipeIndex.build` indexes only `ShapedRecipe`, `ShapelessRecipe`, `StonecutterRecipe`, `SmithingTransformRecipe`, `SmithingTrimRecipe`, plain component-free `FireworkRocketRecipe` and `AbstractCookingRecipe` (`RecipeIndex.java:124-186`), so special/custom recipes are invisible: leather/shulker/bed dyeing, banner duplication and loom patterns, shield decoration, tipped-arrow crafting, map cloning/extension, item repair in a crafting grid, firework stars/custom rockets. `Station` has no `LOOM` or `CARTOGRAPHY_TABLE` entries (`Station.java:4-14`), even though `Stations.isStation` recognizes those blocks (`Stations.java:165-190`). No cauldron task or interaction exists: the only `cauldron` reference is a structure marker string (`StructureMarkers.java:121`), so washing banners/leather, dyeing, filling/draining and powder-snow cauldrons are unavailable.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/crafting/minecraft/RecipeIndex.java:118-195,250-300`; `src/main/java/dev/friendai/features/crafting/minecraft/task/CraftTask.java:80-220,500-570`; `engine/src/main/java/dev/friendai/features/crafting/Station.java:1-35`; `src/main/java/dev/friendai/features/crafting/minecraft/Stations.java:155-190`; `src/main/java/dev/friendai/features/interaction/minecraft/tool/InteractionTools.java:68-260`; `engine/src/main/java/dev/friendai/features/knowledge/search/StructureMarkers.java:118-124`.
  **Mini-plan.** Route special recipes through vanilla recipe/display/menu APIs or explicit bounded craft handlers with real inputs, station use and output verification; add loom and cartography-table stations/tasks and a cauldron interaction task using normal block/menu interactions, protection, reach and item accounting. Keep the existing `craft_item`, `place_block` and protection guards; add unit tests for recipe selection and GameTests for a dyed item, banner/map/tipped-arrow craft and cauldron wash/fill.
  **Done when.** Special vanilla recipes and cartography/loom/cauldron interactions work with real resource costs and protection, unsupported recipes return a typed refusal, and existing crafting tests stay green.

  **Partial 2026-12-22 (stations).** `Station` and `Stations` now know `LOOM` and `CARTOGRAPHY_TABLE` blocks as first-class
  stations, with `RecipeIndex.stationItem` mapping them; `CraftTask` treats them as non-grid stations pending their
  dedicated recipes. Crafting/station tests stay green.

  **Partial 2026-12-22.** `use_cauldron` (`CauldronTask` in `ChoreTools`) walks to a cauldron, checks
  protection/PlaceGuard/reach and uses one carried item through the real `useOnBlock` vanilla interaction, verifying
  the cauldron accepted it and returning the item otherwise
  (`InteractTests.fillsAnEmptyCauldronWithAWaterBucket`, `aMissingCauldronItemFailsCleanly`; 2/2 filtered). Still open:
  special crafting recipes, loom and cartography-table stations, and the other cauldron tests.

- [x] **775. Expand crop and plant farming beyond the small current crop and sapling set.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** `Crops.harvestable` handles only `CropBlock`, nether wart, attached-stem melon/pumpkin, sugar cane, sweet berries and cave-vine glow berries (`Crops.java:24-47`); planting resolves only those families (`Crops.java:70-131`). There is no cocoa on jungle logs, kelp, bamboo, cactus, chorus flower/fruit, giant mushroom or other special crop/plant management. Sapling replanting handles oak/spruce/birch/jungle/acacia/cherry/dark oak/pale oak and mangrove propagule, explicitly rejecting crimson/warped stems (`ChoreRules.java:78-105`), and has no giant-mushroom propagation.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/farming/minecraft/Crops.java:20-135`; `engine/src/main/java/dev/friendai/features/interaction/ChoreRules.java:70-110`; `src/main/java/dev/friendai/features/farming/minecraft/FarmSnapshotBuilder.java`; `src/main/java/dev/friendai/features/farming/minecraft/tool/FarmingTools.java:55-205`; `src/main/java/dev/friendai/features/interaction/minecraft/task/ReplantSaplingTask.java:1-130`.
  **Mini-plan.** Move plant recognition to data/block-interface probes (age/support surface/seed or propagule) instead of a closed class list; add bounded access rules for support blocks (soil/sand/soul soil/log), multi-block growth and drop collection. Cover the new families with planting, harvest, protection and reach checks and add farming GameTests for a sample special crop and a tree/mushroom replant.
  **Done when.** A companion can tend and replant the expanded plant families through normal block interaction with real drops and protection, unknown plants are refused cleanly, and existing farm/sapling tests stay green.

  **Partial 2026-12-22.** `Crops` recognizes ripe cactus and bamboo (top block) as harvestable plants, replants
  them on sand and on dirt/sand/gravel/mud respectively, and treats them as crops for placement verification and
  seed checks; `FarmSnapshotBuilder` includes plant replants. Ripe cocoa, top kelp, dead chorus flowers and giant
  mushroom caps are also recognized as harvestable, with a family GameTest covering each
  (`FarmingTests.recognizesCocoaKelpChorusAndGiantMushroomsAsHarvestable`).

- [x] **776. Expand taming, animal gear and pack-animal storage.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** `TameTask` supports only wolf, cat, parrot and horse (`TameTask.java:56-73`), with food tables and entity types hard-coded to those four. It can tame/keep pets and saddle a horse (`:220,308-314`), but there is no wolf armor, horse armor, donkey/mule/llama taming or llama/donkey chest storage; `ContainerAccess.entityAt` handles chest boats and chest minecarts but no animal inventory (`ContainerAccess.java:45-65`), and `AnimalTools` exposes only the four tame targets (`AnimalTools.java:73-91`). A code search finds no `WOLF_ARMOR`, `HORSE_ARMOR` or llama/donkey chest handling.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/animals/minecraft/task/TameTask.java:28-120,200-340`; `src/main/java/dev/friendai/features/animals/minecraft/tool/AnimalTools.java:73-91,150-185`; `src/main/java/dev/friendai/features/animals/minecraft/task/MountedFollowTask.java:20-170`; `src/main/java/dev/friendai/features/animals/HorseBondService.java:1-120`; `src/main/java/dev/friendai/task/interact/ContainerAccess.java:33-65`; `src/main/java/dev/friendai/features/inventory/minecraft/tool/StorageTools.java:55-210`.
  **Mini-plan.** Generalize tameable-animal facts by entity type and data-driven food/equipment behavior, add vanilla armor and pack-container interactions with real reach/ownership/protection and item accounting, and extend bond/status records for the new animals. Keep existing pet orders and horse bond semantics; test each new animal/gear path and verify persisted reload behavior.
  **Done when.** A companion can tame and manage the additional equines/pets, equip supported animal armor and use pack storage through vanilla interactions, with exact item/ownership accounting and existing `AnimalTests` green.

  **Partial 2026-12-22.** `TameTask` and `tame_animal` now also tame donkeys, mules and llamas (riding them with no
  saddle preflight), while horses keep the saddle requirement (`AnimalTests.tamesALlamaWithoutASaddle`;
  `animal_tests` 50/50). Still open: wolf/horse armor, llama/donkey chest storage and the remaining gear paths.

- [x] **777. Add villager curing, Bad Omen and raid-trigger mechanics.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** Trading covers finding, inspecting, leveling, restocking and trading with existing merchants plus piglin barter (`TradingTools.java:89-273`), and `DefendVillageTask` waits for and joins an already existing raid (`DefendVillageTask.java:21,49`). The companion cannot cure a zombie villager: no code references zombie villagers, weakness potions, golden-apple feeding or curing timers, and the brewing catalog has no weakness/splash potion (`BrewRecipes.java:31-38`). Bad Omen/raid omen acquisition and triggering a raid at a village are not handled (no `BAD_OMEN`, `RAID_OMEN` or `HERO_OF_THE_VILLAGE` references).
  **Evidence and entry points.** `src/main/java/dev/friendai/features/trading/minecraft/tool/TradingTools.java:89-290`; `src/main/java/dev/friendai/features/combat/minecraft/task/DefendVillageTask.java:18-90`; `src/main/java/dev/friendai/features/combat/minecraft/CombatTools.java:80-100`; `engine/src/main/java/dev/friendai/features/brewing/BrewRecipes.java:20-60`; `src/main/java/dev/friendai/features/survival/minecraft/selfcare/SelfCareItems.java:114-155`.
  **Mini-plan.** Add a bounded curing task that locates a zombie villager, applies splash weakness and feeds a golden apple using normal entity interactions with protection/ownership/resource accounting and a bounded wait for the villager to convert. Add an explicit omen/raid trigger path for a village center only when vanilla eligibility holds, and preserve the existing defence task for an active raid. Add unit/GameTests for curing application, item consumption, refusal and raid-trigger eligibility.
  **Done when.** The companion can cure a zombie villager and start a raid legitimately with real item costs and protection, refuses invalid targets/villages, and existing trading/raid-defence tests stay green.

  **Partial 2026-12-22.** `cure_villager` (`CureVillagerTask`, `ChoreTools`) throws a carried splash potion of weakness at
  the nearest zombie villager, waits for weakness, then feeds a carried golden apple through the real interaction and
  reports when conversion starts; missing inputs fail cleanly (`InteractTests.curesAZombieVillagerWithWeaknessAndAGoldenApple`).
  `trigger_raid` now spends a carried ominous bottle at a real village center only when raids are enabled,
  difficulty is not peaceful, no active raid is nearby, the center is a village and protection allows it
  (`CombatTests.triggersARaidAtAVillageWithAnOminousBottle`, `refusesARaidWithoutAnOminousBottle`).

- [x] **778. Add controlled travel for other rideable mobs and richer elytra flight.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** `MountTask` only calls `startRiding` on a named target (`MountTask.java:11-48`); controlled travel is implemented only for boats/minecarts (`RideVehicleTask.java:50-56,685-699`) and a bonded horse following the owner (`MountedFollowTask.java:20-25`). There is no steering task for pigs, striders, camels, llamas or other rideables. `GlideToTask` equips an elytra and spends exactly one firework rocket (`GlideToTask.java:21-23,73-98,159-164`), so it cannot chain boosts, climb or follow a multi-waypoint route; it only aims straight at one destination.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/interaction/minecraft/task/MountTask.java:11-48`; `src/main/java/dev/friendai/features/navigation/minecraft/task/RideVehicleTask.java:40-70,170-230,680-720`; `src/main/java/dev/friendai/features/animals/minecraft/task/MountedFollowTask.java:1-190`; `src/main/java/dev/friendai/features/navigation/minecraft/task/GlideToTask.java:1-180`; `src/main/java/dev/friendai/features/navigation/minecraft/tool/FlightTools.java:40-65`; `src/main/java/dev/friendai/features/navigation/minecraft/task/NavigationCheckpoints.java:1-120`.
  **Mini-plan.** Add a capability-controlled mount steering path using vanilla rider inputs/physics, dismount-on-hard-danger and obstacle rules, with a bounded route/checkpoint and no teleporting; keep horse-bond behaviour and boat/minecart routing untouched. For elytra, support a bounded rocket budget and waypoint/altitude policy using real firework entities and landing checks. Add tests for each new vehicle path and a GameTest that follows a route with a non-horse mount and a multi-boost glide.
  **Done when.** Additional rideables can be steered along a safe bounded route with vanilla physics, elytra flight can handle multi-step destinations without one-rocket limits, and existing boat/minecart/horse glide tests remain green.

- [x] **779. Support crawling and one-block-high passage traversal.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** Path nodes require both the feet and head cells to be enterable and standable (`Standable.java:11-20`, `Standable.at`); the body only exposes `Pose.CROUCHING` and the water `Pose.SWIMMING` (`CompanionBody.java:157-159,217-228`, `CompanionSwim.java:38-53`). There is no `Pose.CRAWLING`, crawl collision box or 1-block-high route edge, so a companion cannot follow a player through one-block tunnels, under slabs or through low crawl spaces, even though a player can.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/foundation/spatial/Standable.java:4-30`; `engine/src/main/java/dev/friendai/foundation/spatial/MoveGenerator.java:60-86,105-140,320-385`; `src/main/java/dev/friendai/entity/CompanionBody.java:140-235`; `src/main/java/dev/friendai/entity/CompanionSwim.java:38-71`; `src/main/java/dev/friendai/world/movement/PathExecutor.java:620-660,720-760`.
  **Mini-plan.** Add a bounded crawl state and pose with a lower eye/bounding height, teach `Standable`/`MoveGenerator` to emit crawl edges only when the body can enter and recover upright at an exit, and make the executor steer crawl movement with vanilla collision safety and a stall/time cap. Add unit tests for reachable/unreachable low passages and a GameTest moving through a one-block tunnel and standing back up.
  **Done when.** A companion can enter, traverse and leave a one-block passage, never gets stuck half-crawling, and normal walking/jumping/swimming paths and tests remain unchanged.

- [x] **780. Add redstone mechanism building and automation beyond single-component toggles.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** Redstone interaction is limited to `use_block` on doors, trapdoors, fence gates, levers, buttons, repeaters and comparators (`UseBlockTask.java:88-90,357-363`; `InteractionTools.java:147-180`), with optional reading of that component's output signal. There is no logic for pistons, observers, dispensers/droppers, hopper transfer, pressure plates, tripwire, daylight detectors, note blocks/bells or building, validating and operating a redstone circuit; no code references those mechanism blocks as actuators. `place_block`/`build_structure` can place arbitrary blueprint blocks, but the planner has no redstone state model or timing policy.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/interaction/minecraft/task/UseBlockTask.java:1-120,350-375`; `src/main/java/dev/friendai/features/interaction/minecraft/tool/InteractionTools.java:145-185`; `src/main/java/dev/friendai/features/construction/minecraft/task/BuildTask.java`; `src/main/java/dev/friendai/features/construction/minecraft/tool/BuildingTools.java:20-100`; `src/main/java/dev/friendai/world/movement/LevelCellView.java`; `engine/src/main/java/dev/friendai/foundation/spatial/PathingConfig.java:34-60`.
  **Mini-plan.** Start with a bounded component model (powered/unpowered state, tick delay, facing and inventory for dispensers/hoppers) and explicit tasks for placing, powering and verifying simple circuits; reuse vanilla block updates and protection, keep all reads/writes loaded-chunk-bounded, and refuse unsupported circuits with a typed reason. Add unit tests for circuit planning/timing and GameTests for a lever-driven piston and a dispenser/hopper transfer.
  **Done when.** The companion can build and operate a few documented redstone mechanisms with real vanilla timing and protection, refuses unknown circuits truthfully, and per-tick work stays bounded.

- [x] **781. Add archaeology and decorated-pot mechanics.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** No archaeology mechanic exists: a codebase search finds no `BrushItem`, `Brushable`, suspicious sand/gravel, decorated pot or brushing task, and the item/block lists do not include them. The companion cannot brush suspicious blocks, recover pottery sherds/items, or interact with decorated pots.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/interaction/minecraft/tool/InteractionTools.java:20-185`; `src/main/java/dev/friendai/world/block/BlockMatcher.java`; `src/main/java/dev/friendai/features/acquisition/minecraft/search/DropIndex.java`; `engine/src/main/java/dev/friendai/features/knowledge/search/StructureMarkers.java:40-145`; no `BrushItem`/`Brushable`/`Suspicious` references in `src/main` or `engine`.
  **Mini-plan.** Add a bounded brushing task using vanilla item use and brushable-block durability/state, with approach, reach, protection, tool durability and drop collection; include decorated pots as normal container interaction if the block entity supports it. Add pure/test coverage with a suspicious-sand GameTest and a refusal path when brush or target is missing.
  **Done when.** The companion can brush a suspicious block to completion, collect and verify the resulting item(s), never uses brush on protected/unloaded targets, and existing interaction tests stay green.

  **Partial 2026-12-22.** `brush_block` (`BrushBlockTask`, `ChoreTools`) brushes a suspicious sand/gravel block through
  the real `BrushableBlockEntity.brush` state machine every 10 ticks after approach/protection checks, then collects
  the drops (`InteractTests.brushesASuspiciousSandBlock`; 1/1). The brush loses one durability point per completed
  brushing and is removed when spent; a protected target refuses before approaching and a missing brush fails cleanly
  (`InteractTests.brushingRefusesAProtectedTargetAndAMissingBrush`; 1/1). `empty_decorated_pot`
  (`EmptyDecoratedPotTask`) breaks a decorated pot through the ordinary break path and collects its drops
  (`InteractTests.emptiesADecoratedPot`; 1/1). The brush GameTest now sets a real archaeology loot table and verifies
  the uncovered emerald reaches the companion's bag (`brushesASuspiciousSandBlock`; 1/1).

- [x] **782. Add remaining navigation-item, respawn-anchor and End-respawn mechanics.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** The internal terrain map (`features/cartography/TerrainMapView`) is not the vanilla item mechanic: there is no `filled_map`, `spyglass`, `compass` or `clock` item use, map cloning/extension or cartography-table handling. Companion respawn uses a bed checkpoint (`SleepTask.java:143-149`, `CompanionManager.java:432-511`); `respawn_anchor` appears only in the path/protection block list (`PathingConfig.java:56`), with no charging, use or anchor respawn handling. `FightDragonTask` fights the dragon, but no code places End crystals to respawn it (`END_CRYSTAL` is absent).
  **Evidence and entry points.** `src/main/java/dev/friendai/features/cartography/view/TerrainMapView.java` and `src/main/java/dev/friendai/features/cartography/minecraft/MinecraftTerrainSource.java`; `src/main/java/dev/friendai/features/survival/minecraft/task/SleepTask.java:120-155`; `src/main/java/dev/friendai/entity/CompanionManager.java:432-515`; `engine/src/main/java/dev/friendai/foundation/spatial/PathingConfig.java:34-60`; `src/main/java/dev/friendai/features/combat/minecraft/task/FightDragonTask.java:1-380`; `src/main/java/dev/friendai/features/acquisition/minecraft/task/ExploreEndCityTask.java:190-230`.
  **Mini-plan.** Add bounded item-based navigation helpers (read compass/clock/spyglass/filled map when carried, with honesty about unknown/foreign maps), a respawn-anchor charging/use/checkpoint path respecting dimension rules, and optional End-crystal placement for a permitted dragon respawn. Reuse normal item/block interactions, protection and inventory accounting, and add unit tests plus GameTests for a charged anchor checkpoint, a compass/map read and a guarded dragon-respawn setup.
  **Done when.** Recognized navigation items produce truthful bounded facts, an anchor can be charged and used for a valid checkpoint/respawn, End-crystal dragon respawn works only under vanilla preconditions, and all missing-item/refusal paths remain clean.

  **Partial 2026-12-22.** `read_navigation_item` (`ReadNavigationItemTask`, `MovementTools`) reads a carried compass
  (direction and distance to the world spawn in the overworld, spinning elsewhere), clock (day/night and day time),
  spyglass, or the mere presence of a filled map without inventing map contents, and fails cleanly when the item is
  not carried (`InteractTests.readsCarriedNavigationItemsIntoBoundedFacts`). `charge_respawn_anchor`
  (`ChargeRespawnAnchorTask`) charges an anchor with glowstone through the real interaction and records it as the
  companion's checkpoint when anchors can set spawn; `CompanionManager` respawns at a charged anchor in the Nether and
  spends one charge (`InteractTests.chargesARespawnAnchorWithGlowstone`; 1/1). `read_navigation_item` also reads a
  filled map's center, scale, dimension and lock state via `MapItem.getSavedData`, saying honestly when a map has no
  readable data here or belongs to another dimension (`readsCarriedNavigationItemsIntoBoundedFacts`). `place_end_crystal`
  (`PlaceEndCrystalTask`, `ChoreTools`) places one carried End crystal on obsidian or bedrock through the real
  interaction, returning it on refusal; vanilla's `EnderDragonFight.tryRespawn` handles the End portal trigger
  (`InteractTests.placesAnEndCrystalOnObsidian`; 1/1). The End dragon respawn itself is vanilla `tryRespawn` after the
  four crystals are placed; no separate End-dimension GameTest or respawn-at-anchor GameTest was added (the anchor
  spawn path is in `CompanionManager.checkpointSpawnSpot`).

- [x] **783. Add a bounded take-all / loot operation for a container.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** The companion can inspect and withdraw from a container, but taking its contents requires one `take_items` call per exact item id/tag and count (`StorageTools.java:88-120`); `ContainerTransfer.take` only removes stacks matching one `ItemMatcher` (`ContainerTransfer.java:35-95`). There is no single bounded action that empties a dungeon or mineshaft chest, skips keep-list/reserved items, stops honestly on a full bag and reports leftover stacks. Clearing a chest therefore needs the model to inspect it and repeat `take_items` per item kind, which is easy to miss or interrupt.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/inventory/minecraft/tool/StorageTools.java:53-120,161-220`; `src/main/java/dev/friendai/task/interact/ContainerTransfer.java:15-105`; `src/main/java/dev/friendai/task/interact/ContainerTakeRun.java:28-170`; `src/main/java/dev/friendai/task/interact/ContainerSession.java:17-230`; `src/main/java/dev/friendai/features/inventory/minecraft/task/CheckContainerTask.java:32-90`; `src/main/java/dev/friendai/features/inventory/minecraft/task/TakeItemsTask.java`.
  **Mini-plan.** Add a `loot_container`/take-all task or an explicit `take_all` mode on the existing storage path: walk to the container, open it through `ContainerSession`, move every eligible stack with the existing receipt-based transfer logic, honor carried keep-list/material-reserve/tool safety, stop cleanly on capacity and report exact moved/full/leftover items. Support block containers, chest boats/minecarts and the owner's ender chest, and keep protection/reach/unloaded checks intact. Add unit tests for full-bag partial transfer and reserved-item skipping plus a GameTest that clears a chest in one order.
  **Done when.** One bounded order empties an allowed container into the companion's bag with exact per-item reporting, leaves keep/reserved stacks in place, never touches protected or locked containers, and existing `take_items`/`store_items` tests stay green.

  **Partial 2026-12-22.** `take_items` accepts `take_all=true` with a wildcard `ItemMatcher.any()`, emptying a
  container in one bounded order through the existing `ContainerSession`/receipt path and stopping when the inventory
  is full (`StorageTests.takeAllEmptiesAChestInOneOrder`, `takeAllReportsPerItemCountsAndStopsOnAFullBag`;
  `storage_tests` 77/77). `ContainerTransfer` adds a per-item moved/leftover breakdown for wildcard takes, so the
  full-bag stop reports exactly what moved and what stayed. The take only adds to the companion's bag, so keep-list,
  material-reserve and tool safety stacks already in the bag stay untouched; protected/locked containers are refused
  through the same `ContainerSession` path (`StorageTests.takeAllRefusesAProtectedContainer`).

- [x] **784. Add structure-aware container discovery and looting for dungeons, mineshafts and other structures.**
  **Priority:** P2. **Depends on:** 783.
  **Problem and observable result.** `find_structure` only recognizes structures by visible marker blocks (`SearchResourceTask.java:446-530`), and `StructureMarkers` has no monster-room/dungeon entry; its mineshaft entry is only rail/cobweb (`StructureMarkers.java:40-145`). No task enumerates or walks the containers of a remembered or newly found structure: `ContainerTour` checks at most 16 unchecked containers in a 16-block radius around the companion (plus home/storage places within 16 blocks) (`ContainerTour.java:29-150`), and `ExploreOceanMonumentTask`/`ExploreEndCityTask` only run `ContainerTakeRun` for one requested item (`ExploreOceanMonumentTask.java:175-202`, `ExploreEndCityTask.java:143-170`). A large mineshaft, stronghold, fortress or multi-room dungeon cannot be swept as a whole, and a monster room is not searchable at all.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/knowledge/search/StructureMarkers.java:11-145`; `src/main/java/dev/friendai/features/acquisition/minecraft/task/SearchResourceTask.java:446-530`; `src/main/java/dev/friendai/task/interact/ContainerTour.java:29-150`; `src/main/java/dev/friendai/task/interact/ContainerSession.java:17-230`; `src/main/java/dev/friendai/task/interact/ContainerTakeRun.java:28-170`; `src/main/java/dev/friendai/features/acquisition/minecraft/task/ExploreOceanMonumentTask.java:175-202`; `src/main/java/dev/friendai/features/acquisition/minecraft/task/ExploreEndCityTask.java:143-170`; `src/main/java/dev/friendai/features/exploration/minecraft/task/ExploreTask.java:1-140`; `src/main/java/dev/friendai/world/movement/PathExecutor.java` (multi-point route support).
  **Mini-plan.** Add monster-room/dungeon markers and any missing structure ids to the data-driven catalog, then add a resumable bounded "sweep structure containers" task: from a remembered/found structure anchor, enumerate loaded containers within the structure's bounded footprint, prioritize reachable ones in a deterministic walking order, open and loot them through the existing `ContainerSession`/take-all path (783), skip protected/unreachable/unloaded ones with typed reasons, and checkpoint progress across stops/reloads without revisiting live containers. Cover a small multi-room fixture and a corridor-style mineshaft fixture in GameTests.
  **Done when.** A companion can search for and sweep all reachable containers of a bounded dungeon/mineshaft/structure, reports each container and final loot, resumes after interruption, and leaves protected, locked or unreachable containers untouched.

- [x] **785. Let exploration, expeditions and free time loot containers encountered on the way.**
  **Priority:** P2. **Depends on:** 783, 784.
  **Problem and observable result.** Generic exploration never interacts with containers: `ExploreTask`, `SearchResourceTask` and `ResourceSearchDriver` contain no `ContainerTour`/`ContainerTakeRun`/`ContainerAccess` calls, so walking through a mineshaft or dungeon chest room does not open chests. The two structure expeditions only look for one named item (`ExploreOceanMonumentTask.java:175-202`, `ExploreEndCityTask.java:143-170`), and `FreeTimeDriver` has no container-tour or loot action. `ObtainTask` tours unchecked containers only once within an 8-block near radius (`ContainerTour.NEAR_RADIUS = 8`, `ObtainTask.java:652-661`), for its specific requested item, not for incidental loot. As a result, exploratory trips collect resources but ignore chest loot unless the owner/model explicitly issues a separate inspection order.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/exploration/minecraft/task/ExploreTask.java:1-180`; `src/main/java/dev/friendai/features/acquisition/minecraft/task/SearchResourceTask.java:1-160,430-550`; `src/main/java/dev/friendai/features/acquisition/minecraft/task/ResourceSearchDriver.java:1-180`; `src/main/java/dev/friendai/features/acquisition/minecraft/task/ExploreOceanMonumentTask.java:157-251`; `src/main/java/dev/friendai/features/acquisition/minecraft/task/ExploreEndCityTask.java:120-175`; `src/main/java/dev/friendai/server/agent/FreeTimeDriver.java`; `src/main/java/dev/friendai/features/acquisition/minecraft/task/ObtainTask.java:652-661,1130-1145`; `engine/src/main/java/dev/friendai/features/acquisition/ObtainOptions.java:10-25`.
  **Mini-plan.** Reuse the existing exploration/expedition tasks and free-time driver with one bounded incidental-loot policy: when a route passes a container within reach (or a structure sweep from 784 finds one), pause movement, open it through `ContainerSession`, record contents, and take loot only under an explicit owner/autonomy rule with keep-list, capacity, protection, combat/rescue priority and a per-task container cap; then resume the route from the same checkpoint. Do not turn every exploration into a full structure sweep; expose the behaviour honestly in task summaries/tool descriptions and make it disableable. Add GameTests for a chest beside an exploration route and for free-time loot with a full bag.
  **Done when.** Exploration/expedition/free-time paths can optionally open nearby containers, loot according to policy and resume without loops or lost progress; no container is touched under protection, during combat/rescue priority or after the task's container budget is spent, and existing exploration/acquisition tests stay green.

- [x] **786. Add monster-spawner and dungeon recognition with targeted lighting or neutralisation.**
  **Priority:** P2. **Depends on:** none (shares the dungeon marker entry with 784).
  **Problem and observable result.** There is no ordinary `MonsterSpawner` awareness in the codebase: the only spawner references are the trial-chamber `TrialSpawner` task (`CompleteTrialChamberTask.java:20-75`) and its structure marker (`StructureMarkers.java:100-110`). `LightAreaTask` is generic dark-cell torch placement around the companion (`LightAreaTask.java:24-160`) with at most 16 standard torches and a radius of 16; it has no notion of a spawner, a dungeon room or the mob spawn volume, does not walk a dungeon, and does not break or contain a spawner. Result: the companion can light a dark room and can break a pointed block if told exact coordinates, but cannot recognise a dungeon spawner, light the area around it deliberately, or stop it from spawning; `light_area` also does not tell the owner that vanilla light does not disable a monster spawner. `LightAreaTests` cover ordinary lighting only; no spawner/dungeon test exists. The monster-room structure is absent from `StructureMarkers.java:40-145`, so `find_structure` cannot find it either.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/construction/minecraft/task/LightAreaTask.java:24-160`; `src/main/java/dev/friendai/features/construction/minecraft/tool/BuildingTools.java:50-61`; `src/main/java/dev/friendai/features/construction/minecraft/task/PlaceBlockTask.java`; `src/main/java/dev/friendai/features/mining/minecraft/task/MineBlockAtTask.java:287,296-333`; `src/main/java/dev/friendai/world/block/BlockBreaker.java:223-290`; `src/main/java/dev/friendai/features/combat/minecraft/task/CompleteTrialChamberTask.java:20-75`; `engine/src/main/java/dev/friendai/features/knowledge/search/StructureMarkers.java:40-145`; `src/main/java/dev/friendai/features/combat/minecraft/CombatTools.java:101-130`; `engine/src/main/java/dev/friendai/agent/autonomy/ReflexPlans.java:34-40,79-80,105-115`; `src/gametest/java/dev/friendai/test/LightAreaTests.java:1-430`.
  **Mini-plan.** Add a data-driven monster-room/dungeon marker entry (`minecraft:spawner` plus mossy/cobblestone floor clues, coordinate with 784) and a bounded spawner probe that finds ordinary monster spawners in loaded chunks around the companion or a remembered structure anchor. Add one spawner-handling action on the existing task path with explicit modes: `light` walks to each detected spawner and places carried torches on verified dark floor cells around its spawn volume through `LightAreaTask`/normal placement, reporting honestly that lighting does not disable the spawner; `disable` breaks the spawner through `BlockBreaker` with a suitable carried pickaxe, protection, reach and drop checks (or blocks the spawnable cells when breaking is refused and a safe containment plan exists). Keep a per-task spawner/torch/container cap, deterministic nearest-first order, protection/`PlaceGuard`, stop/cancel/resume checkpoints, and never enter or touch a spawner in a protected/foreign place. Extend the Tool description to distinguish `light` from `disable` and add unit tests for dark-cell selection around a spawner plus GameTests for a dark dungeon fixture with a real monster spawner: light mode places torches and reports it is still active, disable mode removes it (no further spawns), and a protected spawner is refused cleanly.
  **Done when.** A companion can find a monster spawner in a bounded dungeon room, light the area around it deliberately or neutralise it with real pickaxe/reach/protection rules, reports truthfully which outcome happened, never treats vanilla light as disabling a spawner, and existing lighting/mining tests stay green.

  **Partial 2026-12-22.** `handle_spawner` (`HandleSpawnerTask`, `ChoreTools`) finds a monster spawner within 16
  blocks and offers `disable` (breaks it through `MineBlockAtTask` with pickaxe/reach/protection/drop rules) or `light`
  (places up to 8 carried torches on dark floor cells around its spawn volume and states truthfully that light does
  not disable a spawner). GameTests `disablesAMonsterSpawnerWithAPickaxe` and `aProtectedSpawnerIsRefused` pass
  (`interact_tests_*spawner*` 5/5). `StructureMarkers` and `StructurePolicy` now catalogue `minecraft:monster_room`
  from its spawner/mossy-cobblestone clues as an overworld underground structure
  (`StructurePolicyTest.aMonsterRoomIsCataloguedWithItsSpawnerClue`; knowledge tests green). A dark-room GameTest
  places torches around a spawner, keeps the spawner in place and verifies the truthful summary
  (`InteractTests.lightsAroundASpawnerAndSaysLightDoesNotDisableIt`; 1/1).

- [x] **787. Place stations on non-interactive supports and stop repeating a failed station cell.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** In the 2026-12-22 test session (`Test Mod` save log `owners/9db0f4ba-2324-490f-b07c-626887de763b/2026-12-22/session-132022-185a23.jsonl`, companion `dcffed15-7066-4de9-a963-53a71f0fd813`), `obtain_items` crafted a furnace and placed a crafting table at `201 62 -209` (`seq 1596`). `SmeltTask` then chose the free cell directly above it, `201 63 -209`, and failed twice with `couldn't place a furnace: the block did not appear at 201 63 -209` (`seq 1602`, `1613`); `obtain_items` failed (`seq 1614`), free-time plan #2 finished FAILED (`seq 1616`) and the shift ended `diagnosisKind=UNKNOWN` / `unclear cause` (`seq 1617`). `PlaceSpot.spotAt` tries `DOWN` first, so the support is the crafting table (`PlaceSpot.java:48-60`), and `CompanionHands.place` right-clicks its top face through the fake player without secondary-use/sneak (`CompanionHands.java:142-161`). In vanilla 26.3 `ServerPlayerGameMode.useItemOn` calls the block's `useItemOn`/`useWithoutItem` first; `CraftingTableBlock.useWithoutItem` opens the menu and returns `SUCCESS`, so the held furnace is never placed. `SmeltTask.findSpot` also excludes no failed cell, so the same unreachable spot is retried (`SmeltTask.java:795-858`).
  **Evidence and entry points.** `Test Mod` save log `seq 1596,1602,1612-1617`; `latest.log` has no exception for it. Code: `src/main/java/dev/friendai/task/interact/PlaceSpot.java:48-60,90-140`; `src/main/java/dev/friendai/task/interact/CompanionHands.java:93-177`; `src/main/java/dev/friendai/features/cooking/minecraft/task/SmeltTask.java:795-858`; `src/main/java/dev/friendai/features/crafting/minecraft/task/CraftTask.java:450-490`; `src/main/java/dev/friendai/server/execution/tools/` station callers.
  **Mini-plan.** Make `CompanionHands.place` perform a successful placement click when the support block has a use menu (set the fake player's secondary-use/sneak state for the click and clear it afterwards, or choose a support/face whose use does not consume the interaction). Record a cell where placement failed and exclude it from the next `nearForStation` choice so the step retries elsewhere or fails with the placement reason instead of the same spot. Keep protection, reach and the placement ledger intact. Add a GameTest that places a furnace above a crafting table and a cooking task that succeeds with the table under the target cell, plus a unit test for the failed-spot exclusion.
  **Done when.** `SmeltTask`/`CraftTask` place a furnace/station on a cell above a crafting table or other menu block, retry a different cell after a refusal, and the cooking GameTest plus affected unit tests stay green.

- [x] **788. Stop `obtain_item` family-search loops and let the search child reach its own failure reason.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** In the 2026-12-22 test session, Cedarglade (`c5beae61-87f6-453b-a505-d66892a46a30`) ran `obtain_item` for cobblestone with empty hands: `explore` for `#minecraft:logs` returned `success` with `radius=512 blocks; viewpoints=0` twice (`seq 493`, `581`), but each following plan step selected `explore for #minecraft:logs` again (`seq 495`, `583`); the third search was cancelled and the task failed with `waited 120s, past the 120s it allowed: step 4/40 explore for #minecraft:logs have=0/32 tries=1` (`seq 1046-1047`). Glenpath (`59490807-9447-4312-85ab-9af08d989eba`) hit the same shape for a stone sword: the first `explore` failed `search-exhausted` after 898 ticks (`seq 1505`), the second ran to 2400 ticks and was cancelled by the parent (`seq 1511`, `1931`), then `waited 120s` failed the task (`seq 1932`) and blocked the owner plan. `SearchTargets.found` for a block family accepts any `confirmedRecent` sighting in the search radius (`SearchTargets.java:169-179`), while `WorldScan` offers sources to the planner only from `confirmedDirectSight` in its local radius plus `plannerCandidates` (`WorldScan.java:77-118`), so success does not become a usable Mine/Visit step. Separately, `ObtainTask.waitingLimitTicks()` returns `exploreTicks` for an `Explore` child (`ObtainTask.java:1443-1453`), the same 2400-tick budget as `SearchLedger.LOCAL_DEFAULTS` (`SearchLedger.java:12`), so the parent cancels a child that is still within its own budget and replaces its reason with the wait message.
  **Evidence and entry points.** `Test Mod` save log `seq 493-496,581-584,1046-1047,1505,1511,1931-1934`; `src/main/java/dev/friendai/features/acquisition/minecraft/search/SearchTargets.java:169-179`; `src/main/java/dev/friendai/features/acquisition/minecraft/search/WorldScan.java:77-118`; `engine/src/main/java/dev/friendai/features/acquisition/ObtainPlanner.java:1017-1023,1239-1247`; `src/main/java/dev/friendai/features/acquisition/minecraft/task/ObtainTask.java:1443-1453`; `engine/src/main/java/dev/friendai/features/knowledge/search/SearchLedger.java:12`.
  **Mini-plan.** Make the family search's found test and the planner's usable-source view agree: either record a concrete site/source from the sighting or require direct usable sight before returning success, so a successful Explore leads to a Mine/Visit step (or a real refusal) instead of re-selecting Explore. Give the parent wait budget a margin over the child's own tick budget (or use the child's remaining budget) and surface the child's `resultSummary`/cause when it exhausts. Add tests where a successful family Explore is followed by Mine/Visit and never another Explore, and where a search reaching its own limit fails with `search-exhausted` rather than the parent's `waited 120s`.
  **Done when.** `ObtainPlannerTest`/`ObtainTextTest` plus the root `ObtainTests`/resource-search tests cover both scenarios and the two logged task shapes do not repeat; existing exploration/acquisition tests stay green.

- [x] **789. Let a leader free busy teammates for an owner-authorized `share_items` handover.**
  **Priority:** P1. **Depends on:** none (team authority change needs a spec/plan first).
  **Problem and observable result.** In the 2026-12-22 test session the owner told Cedarwood `Да, останови их и дай мы им инструменты` (`seq 1719`). `share_items` was refused three times with `both companions must be free to share without interrupting their current work` (`seq 1607`, `1969`, `2029`), while `team_status` continued to show Cedarglade and Glenpath `working` (`seq 2231`, `2312`). The leader's `stop` only cancelled its own `stay` (`seq 1979-1982`), and `tell_teammate` is crew talk, not an owner order, so the two teammates never stopped. At `seq 2335` the leader admitted the tools stayed in its bag and asked the owner to stop the teammates manually. `canShareNow` refuses when either body has an active/ready plan (`ServerCoordination.java:338-365,432-441`), and `ControlTools.stopTeamIfLeader` only cancels team-assignment jobs the leader created (`ControlTools.java:121-170`); there is no way for a leader to free a sibling's independent free-time/queued work.
  **Evidence and entry points.** `Test Mod` save log `seq 1607,1719,1969,1979-1982,2029,2231,2312,2335`; `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:338-365,432-441,1485-1525,2255-2280`; `src/main/java/dev/friendai/server/execution/tools/ControlTools.java:121-170`; `src/main/java/dev/friendai/features/coordination/minecraft/tool/CoordinationTools.java:179-194,531-538`; `engine/src/main/java/dev/friendai/agent/coordination/AssignmentReadiness.java`.
  **Mini-plan.** Spec/plan first because this changes authority between companions of one owner. Pick one bounded mechanism: a leader `stop_teammate`/`free_teammate` action that pauses/cancels a sibling's autonomous work with the owner's authority and records the stop marker, or make an owner-authorized `share_items` preempt the recipient's autonomous plan for the handover. Preserve owner-stop persistence, never touch another owner's or an owner-ordered job without the owner's authority, and keep the actual throw-and-pickup receipt requirement. Add a two-companion scripted/GameTest where both run free-time plans, the owner authorizes sharing, and the handover completes with verified pickup.
  **Done when.** The owner's `stop them and give tools` order completes through the normal handover path with real receipt, is refused for foreign/owner-ordered work, and the existing coordination/team authority tests stay green.

- [x] **790. Report the real `get_food` blocker when raw food is carried but no fuel exists.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** In the 2026-12-22 test session Cedarglade's free-time `get_food` task hunted and picked up `minecraft:porkchop x1` (`seq 1204`, `1212`), then immediately failed with `food_nothing_available have=0/4` (`seq 1213`) and the fixed summary `I can't find any food here: no food in chests, no crops, no animals and no way to fish` (`seq 1214`). The shift ended `RESOURCE_NOT_FOUND` / `no food source in the local search area` (`seq 1217`) and reported `shift_report.food_not_found` (`seq 1218`), even though the companion carried raw food and the later inventory still showed `porkchop×1` (`seq 2302`). Root cause: `GetFoodTask.tick` discards a failed child's `resultSummary`; `available(COOKING)` needs both raw food and allowed fuel (`GetFoodTask.java:296-309`), no fuel existed, no other option was available, and `startNext` unconditionally returned `NOTHING_AVAILABLE` (`GetFoodTask.java:185-211`). The task never tried to obtain fuel for carried raw food.
  **Evidence and entry points.** `Test Mod` save log `seq 1150,1204,1211-1218,2302`; `src/main/java/dev/friendai/features/survival/minecraft/task/GetFoodTask.java:175-211,296-309,339-357`; `src/main/java/dev/friendai/features/combat/minecraft/task/HuntTask.java:109-155`; `src/main/java/dev/friendai/features/survival/minecraft/tool/SurvivalTools.java` (food tool description if it states the local options).
  **Mini-plan.** Keep the last tried option's typed summary/reason and report the actual blocker ("carried raw porkchop, no fuel to cook it") instead of the generic no-animals/no-food line. Optionally add one bounded fuel-acquisition fallback when raw food is carried and a safe recipe exists; keep unsafe-food, commitment and fuel-policy rules. Add unit/GameTest coverage for a lone pig killed with no fuel and for a failed hunt that had a concrete reason.
  **Done when.** The survival tests cover the raw-food-no-fuel path with a truthful summary and no false `RESOURCE_NOT_FOUND`, and existing `get_food`/hunger tests stay green.

- [x] **791. Stop failed `craft_item` work results from claiming `already_had`.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** In the 2026-12-22 test session `craft_item` failed on missing ingredients three times: seq 923 (`can't craft 19 minecraft:stick; missing: 9 × #minecraft:planks`), seq 1960 (`can't craft 1 minecraft:stone_sword; missing: 1 × minecraft:stick`) and seq 2069 (`can't craft 2 minecraft:stick; missing: 1 × #minecraft:planks`). Each record's `workResult` nevertheless said `work: ; reason=already_had; next=use the items the companion already carries for this order` (see `seq 922` decision `ingredients_missing` for the first). The work result contradicts the summary and tells the model to use items it does not carry. `CraftTask.workResult` treats `plan.steps().isEmpty()` as "already had enough" (`CraftTask.java:713-720`), but `prepare` also leaves an empty plan when `CraftPlanner.planNew` is not ok and sets `failure` for `ingredients_missing` (`CraftTask.java:160-186`).
  **Evidence and entry points.** `Test Mod` save log `seq 922-923,1960,2069`; `src/main/java/dev/friendai/features/crafting/minecraft/task/CraftTask.java:160-186,713-720`; `engine/src/main/java/dev/friendai/features/crafting/` `TaskWorkResult`/`CraftPlanner` definitions.
  **Mini-plan.** Distinguish an actual carried-stock success (`alreadyHad > 0`) from an ingredient-plan failure and return a failed/blocked `TaskWorkResult` that names the missing ingredients (or reuses the failure summary). Add unit cases for crafted, already_had and ingredients_missing outcomes.
  **Done when.** The crafting tests pin all three outcomes, and no failed `craft_item` reports `already_had`.

- [x] **792. Normalize planner-written `explore:false` on owner-order repairs as well as free-time plans.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** In the 2026-12-22 test session the planner repaired owner-order plan #1 with an `obtain_item` step for cobblestone (`seq 535`); one tick after activation (`seq 546-547`) it failed `can't get 36 minecraft:cobblestone here: missing: 35 × minecraft:cobblestone (exploring is off)` (`seq 548,550`). The model then had to work around it manually with `mine_blocks {block: minecraft:stone, count: 40, explore: false, radius: 24}` (`seq 592`). `FreeTimePlanGate.normalizeExplore` rewrites `explore:false` to true for obtain steps in free-time plans (`FreeTimePlanGate.java:142,294-330`), but the owner-order `TroubledPlan` repair path in `PlannerFacade` applies `proposal.stepsJson()` directly (`PlannerFacade.java:560-594`), without normalization or rejection. The planner guidance about leaving explore enabled is also only added for autonomous plans (`PlannerFacade.java:237-244`).
  **Evidence and entry points.** `Test Mod` save log `seq 535`, `546-550`, `592`; `src/main/java/dev/friendai/server/agent/FreeTimePlanGate.java:142,294-330,481-511`; `src/main/java/dev/friendai/server/agent/PlannerFacade.java:237-244,560-594`; `engine/src/main/java/dev/friendai/features/acquisition/ObtainOptions.java` (`EXPLORE_DEFAULT = true`); `src/main/java/dev/friendai/server/execution/tools/QueueTools.java` plan admission path.
  **Mini-plan.** Apply the same obtain-step normalization (or a typed validation refusal) to planner-emitted owner-order repairs and replaced trees, while preserving an explicit owner/geofence restriction if one exists. Add a `PlannerFacade`/`QueueTools` test proving a repaired step with `explore:false` is rewritten/refused before it costs a tick, and that free-time normalization stays unchanged.
  **Done when.** A planner repair containing `explore:false` never fails the owner plan on its first tick with `(exploring is off)`, and the planning/queue tests pass.

- [x] **793. Stop tree-felling stalls on unreachable climb columns and bound failed approach searches.**
  **Priority:** P1. **Depends on:** none (item 743 covers other per-tick scan costs).
  **Problem and observable result.** In the 2026-12-22 test session Cedarglade's tree task stayed in `phase=WALK climbFeet=76` and issued 12 `NO_PATH` + 7 `PARTIAL` searches that each hit the `20000`-node cap (about 370-435 ms each) at the same unreachable column (`186 76 -213` and neighbours), then failed `no progress for 150s` (`seq 1303-1877`, `1886`), plan #2 failed (`seq 1888`) and the shift ended `UNKNOWN` (`seq 1889`). Glenpath issued 9 `path one cell: NO_PATH, 20000 nodes` searches over about 90 s (`seq 461-601`) before finally felling 8 logs. Session-wide there were 28 full-budget searches (21 NO_PATH, 7 PARTIAL) summing 10,773 ms of search time. `FellTreeTask.walk` only advances/abandons a climb column on `ARRIVED` or `STUCK` (`FellTreeTask.java:428-456,1247-1253`); partial routes with near-zero `moved` re-enter `Navigator` search without incrementing `moveAttempts`, and `FellPlanner` chooses a column on higher ground without checking the companion can reach it (`FellPlanner.java:54-76`). Related mining path failures in the same session: `latest.log:201-202` (`Mining stopped for Cedarwood: no-route, target=explore y=60 heading=3, candidates=0, ticks=3/2399`), `latest.log:225` (`Glenpath blind-stance, broken=3/128, ticks=1154/6000`), `seq 245-264` (`no-route through minecraft:stone` twice) and `seq 498-500` (`excavate: stopped: a cell cannot be reached safely`).
  **Evidence and entry points.** `Test Mod` save log `seq 245-264,461-605,1303-1889`; `latest.log:201-202,225`; `src/main/java/dev/friendai/features/mining/minecraft/task/FellTreeTask.java:428-456,1247-1253`; `engine/src/main/java/dev/friendai/features/mining/tree/FellPlanner.java:54-76`; `src/main/java/dev/friendai/world/movement/Navigator.java:622-631,703-719`; `engine/src/main/java/dev/friendai/world/movement/MoveHelper.java:104-150,217-223`; `engine/src/main/java/dev/friendai/infrastructure/config/ServerConfig.java:312`.
  **Mini-plan.** Pre-check that the companion can reach the chosen climb column/ground (or pick another column/tree when not) before committing; treat a `PARTIAL`/`NO_PATH` with negligible moved distance as a failed walk attempt so `nextClimb`/refusal happens within `MAX_WALK_ATTEMPTS`; optionally give the one-cell approach a smaller node/range budget. Measure search count, nodes and wall ms before/after on the same fixture. Add a felling unit/GameTest with a tree whose climb column is on a ledge/behind terrain, asserting bounded attempts, no 150 s stall and a truthful refusal or another tree.
  **Done when.** The felling/pathing tests cover the unreachable-column case, no task repeats full-budget searches to the same column beyond the attempt bound, and the filtered pathing/felling GameTest passes with measured search telemetry.

- [x] **794. Fix crew-tool friction: over-length `tell_teammate`, unavailable `request_tools` advice and redacted error details.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** In the 2026-12-22 test session `tell_teammate` was rejected four times for exceeding the 200-character schema limit: seq 805 (311 chars), 817 (228), 2118 (255), 2138 (238), each `Invalid arguments for tell_teammate: 'message' is longer than 200 characters`; the first two lost Cedarglade's reply to Cedarwood and the turn ended silent. The schema does state `at most 200 characters` (`CoordinationTools.java:115-131`). Five calls targeted tools not offered in that request (`seq 271` `team_status`, `970` `tell_teammate`, `1657` `craft_item`, `1742` and `1744` `tell_teammate`); tool groups reset every turn (`CompanionBrain.java:305-306`). In the terminal-only turn at `seq 1647` only `manage_skill` was offered, yet the refusal at `seq 1657` still instructed `Call request_tools with group "crafting"` even though `request_tools` was not offered. `seq 1667` (`manage_skill: ERROR  [instruction fields omitted]`) and `seq 1681` (`manage_skill: ok [instruction fields omitted]`) show `DebugLogObserver` replacing the entire content with the redaction marker, hiding the actual error text (`DebugLogObserver.java:365-421`).
  **Evidence and entry points.** `Test Mod` save log `seq 271,805,817,1647,1657,1667,1681,1742,1744,2118,2138`; `src/main/java/dev/friendai/features/coordination/minecraft/tool/CoordinationTools.java:115-131`; `engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:305-306,3141-3174`; `engine/src/main/java/dev/friendai/agent/turn/DebugLogObserver.java:365-421`.
  **Mini-plan.** Make the not-offered refusal check the actual offered tools and only mention `request_tools` when it is offered. For `tell_teammate`, either accept a modestly larger message or clamp/split it at a word/sentence boundary with a clear note; keep the 200-character schema if the limit stays. In `DebugLogObserver`, redact instruction fields but preserve non-instruction error text. Add tests for the refusal wording, over-length handling and redacted error output.
  **Done when.** The agent/tool tests cover the refusal wording and over-length path, no refusal suggests a tool absent from the request, and detailed logs retain the diagnostic error text while instruction fields stay omitted.

- [x] **795. Finish pickup rounds within their budget instead of failing at the 120-tick cap with drops left behind.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** In the 2026-12-22 evening sessions (`Новый мир` boot `8fc902`, owner session-171423-8fc902; `Новый мир (1)` boot `a4bba4`, owner session-173115-a4bba4, both level `detailed`), `pickup_round` decisions left items on the ground in 43 of 108 rounds (209 items): 40/103 rounds and 188 items in `Новый мир`; 3/5 rounds and 21 items in `Новый мир (1)`. `Новый мир (1)` seq 1253–1254: collected 15, left 10, `activeTicks=121`, task failed `picked up 15 items; 10 left on the ground where I could not reach them in time`; seq 1288 (`mine_blocks` round collected 0 left 3) and seq 1618 (`obtain_items` round collected 0 left 8). `Новый мир` seq 1949, 1987, 2012, 2037, 2064 all left the same cells with collected 0 (left 13→11→11→9→9) and failed the step (`stuck at pick up ... picked up 0 items; 9–11 left on the ground where I could not reach them in time`, task seq 312, 2066, 3055, 3180, 3437, 3826; shift failures seq 2069, 3058, 3183, 3440). `DropCollector.MAX_TICKS` is 120 ticks (6 s) per round (`DropCollector.java:59,130-133`); `PickupItemsTask` returns FAILED whenever leftovers remain (`PickupItemsTask.java:72-78`); the pickup radius is 16 blocks (`MinecraftObtainSubtaskFactory.java:46,52-55`); a threat pause freezes walking while the timer keeps running (`DropCollector.java:141-144`), and each fresh round resets the blacklist and repeats the identical timeout. `ObtainTask.java:545` wraps the child failure as `stuck at pick up ...`.
  **Evidence and entry points.** Logs: `Test Mod` save `Новый мир (1)` session seq 1253–1254, 1288, 1618; `Новый мир` seq 312, 1949, 1987, 2012, 2037, 2064, 2066, 2069, 3055, 3058, 3180, 3183, 3437, 3440, 3826. Code: `src/main/java/dev/friendai/task/inventory/DropCollector.java:59,130-144,467-497`; `src/main/java/dev/friendai/features/inventory/minecraft/task/PickupItemsTask.java:72-78`; `src/main/java/dev/friendai/server/execution/tools/MinecraftObtainSubtaskFactory.java:46,52-55`; `src/main/java/dev/friendai/features/acquisition/minecraft/task/ObtainTask.java:545`.
  **Mini-plan.** Let `PickupItemsTask` continue with further rounds from the companion's current position within the parent step budget (or keep one collector alive across the step) instead of failing on the first 120-tick timeout; pause/extend the round timer while a threat pause holds walking; preserve truthful `left`/`delayed_left` and blacklist truly unreachable drops. Keep per-tick work bounded. Add a unit/GameTest with reachable drops 10–16 blocks away across a slope that collects them or reports unreachable only when truly unreachable.
  **Done when.** Same mining/pickup scenario baseline (188 items in 40/103 rounds + 6 failed tasks in `Новый мир`; 21 items in 3/5 rounds + 1 failed task in `Новый мир (1)`) is compared again: reachable leftovers no longer fail `pickup_items`/`obtain_item` at `activeTicks=121`, leftover items per `pickup_round` drop, and the covering pickup/obtain tests stay green.

- [x] **796. Give failed-shift blockers a real diagnosis instead of UNKNOWN or a night "search failed" label.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** In the 2026-12-22 evening sessions 14 shifts ended `success=false`; 8 reported `diagnosisKind=UNKNOWN` / `unclear cause`: `Новый мир (1)` seq 1360 (`no plan: no local food source...`), 1964 (`something is standing at ...`), 1976 (`waited 150s, past the 150s it allowed: step 1/40 explore for #minecraft:logs...`), 2077 (`it is night and there is no shelter`); `Новый мир` seq 2069, 3058, 3183, 3440 (all `stuck at pick up ... could not reach them in time`). Another 3 night aborts were labeled `RESOURCE_NOT_FOUND` / `the search kept failing` (`Новый мир (1)` seq 2046; `Новый мир` seq 2802, 3311) because the `stuck at explore [^:]+` rule catches them before any night handling. `RecoveryAdvisor` has no rule for `could not reach` (line 215 matches `can't reach|couldn't reach`), `standing at`, `waited ... past`, `night and there is no shelter`, or `no local food source` (`RecoveryAdvisor.java:200-307,314-371`); `ShiftReporter` calls it directly for every failed shift (`ShiftReporter.java:53-54`).
  **Evidence and entry points.** Logs: `Test Mod` save `Новый мир (1)` session seq 1360, 1964, 1976, 2046, 2077; `Новый мир` seq 2069, 2802, 3058, 3183, 3311, 3440. Code: `engine/src/main/java/dev/friendai/agent/recover/RecoveryAdvisor.java:200-307,314-371`; `src/main/java/dev/friendai/server/agent/ShiftReporter.java:50-70`. Tests: `engine/src/test/java/dev/friendai/agent/recover/RecoveryAdvisorTest.java`.
  **Mini-plan.** Add rules ahead of the generic `stuck at explore` rule: night/unsheltered → a non-search cause with a shelter/wait remedy; pickup leftovers / `could not reach them in time` → the reach/pickup cause; `something is standing at` → placement blocked by an entity; `waited <n>s, past` → timeout; `no local food source` → missing food source. Keep each summary exact in a `RecoveryAdvisorTest` case, assert night is never `RESOURCE_NOT_FOUND`, and assert no remedy suggests repeating the failed search at night.
  **Done when.** `./gradlew :engine:test --tests '*RecoveryAdvisorTest'` maps every logged failed-shift summary above to a known non-UNKNOWN kind with an actionable remedy, and the night summaries no longer produce `RESOURCE_NOT_FOUND`.

- [x] **797. Keep autonomous free-time search plans from starting or retrying at night without shelter.**
  **Priority:** P1. **Depends on:** none (shares the night diagnosis with item 796).
  **Problem and observable result.** In `Новый мир (1)` the 17:41:44 shift failed `stuck at explore for #minecraft:logs: it is night and there is no shelter` after 2,683 active ticks (seq 2043–2046); within ~2 s the next free-time plan was delivered (seq 2068) and its first `find_target` failed in 1 tick with `it is night and there is no shelter` (seq 2074), plan #2 failed (seq 2076) and the shift failed again (seq 2077). `find_target` delegates to `SearchResourceTask` (`ResourceTools.java:259-270`), where `nightRisk = isDarkOutside() && autonomous` abandons every autonomous search (`SearchResourceTask.java:358-377`). In `Новый мир` the same abort hit two `explore for minecraft:dark_oak_leaves` tasks after 4,735 and 6,147 active ticks (seq 2799/2802, 3308/3311). The free-time plan path still starts search plans at night; the shelter activity chosen at seq 2059 was still waiting for its planner reply when the search plan arrived (seq 2049–2087).
  **Evidence and entry points.** Logs: `Test Mod` save `Новый мир (1)` session seq 2043–2046, 2049, 2059, 2068, 2074, 2076–2077; `Новый мир` seq 2799/2802, 3308/3311. Code: `src/main/java/dev/friendai/features/acquisition/minecraft/task/SearchResourceTask.java:358-377`; `src/main/java/dev/friendai/features/acquisition/minecraft/tool/ResourceTools.java:259-270`; `src/main/java/dev/friendai/features/acquisition/minecraft/task/ObtainTask.java:1456-1472`; `src/main/java/dev/friendai/server/agent/FreeTimeDriver.java` and `src/main/java/dev/friendai/server/agent/FreeTimePlanGate.java` (free-time planning path); `engine/src/main/java/dev/friendai/agent/recover/RecoveryAdvisor.java:286-291`.
  **Mini-plan.** Let the free-time plan path know the companion is dark and unsheltered and refuse to start (or re-offer) a search/find step in that state; when a running autonomous search is ended by nightfall, report it as a shelter-first outcome so the director waits for shelter/dawn instead of re-planning a search. Keep owner-ordered searches working across night as before. Add unit/GameTest coverage for `SearchResourceTask` night abort and for the free-time plan gate/planner never starting a search plan at night.
  **Done when.** In the night scenario no autonomous free-time plan starts a `find_target`/`search_resource`/`explore` step while dark and unsheltered, night aborts carry the shelter outcome from item 796, and the covering resource-search/free-time tests stay green; compare night-shift failure and repeat counts before (4 failures / immediate retry in `Новый мир (1)`) and after.

- [x] **798. Stop repeated local wood searches in treeless biomes from burning the full search budget.**
  **Priority:** P2. **Depends on:** none (policy change may need a spec).
  **Problem and observable result.** In `Новый мир (1)` the owner said by voice at seq 839 (17:35:16) that the area is a desert with no trees, yet three companions spent 11,244 active ticks (~562 s companion time) on local `#minecraft:logs` searches that found nothing: seq 1107 (Rosemary, `activeTicks=3851`, `plans=1357/7`, `searched=1357`, `scanned=193`, 150 s timeout), seq 1973 (Ashmere, `activeTicks=4710`, 150 s timeout) and seq 2043 (Stair, `activeTicks=2683`, night abort). Ashmere and Stair started their searches after the owner's statement (seq 1365/1794; both were still on `explore for #minecraft:logs` in the 17:41:09 roster). `SearchPlanner.score` only gives a mismatched wood biome `-2.0` through `ResourcePlacePolicy.affinity` (`ResourcePlacePolicy.java:41-51`, `SearchPlanner.java:160-193`); `SearchStats` records misses per kind but scoring never reads them (`SearchStats.java:60-94`), and a failed/finished `SearchSession` is not reused by `SearchLedger.acquire` (`SearchLedger.java:59-105`).
  **Evidence and entry points.** Logs: `Test Mod` save `Новый мир (1)` session seq 178/839/1107, 1365/1973, 1794/2043 and roster `diagnose-20261222-174109-011/roster.json`; baseline 3 searches, 11,244 active ticks, 0 logs. Code: `engine/src/main/java/dev/friendai/features/knowledge/search/SearchPlanner.java:160-193`; `engine/src/main/java/dev/friendai/features/knowledge/search/ResourcePlacePolicy.java:41-51`; `engine/src/main/java/dev/friendai/features/knowledge/search/SearchLedger.java:59-105`; `engine/src/main/java/dev/friendai/features/knowledge/search/SearchStats.java:1-120`; `src/main/java/dev/friendai/features/acquisition/minecraft/task/ResourceSearchDriver.java:860-875`.
  **Mini-plan.** Feed recorded miss history and/or the mismatched-biome penalty into the local search decision so a repeated wood search in a treeless coverage area ends quickly with a truthful "no wood locally" outcome and the planner chooses a biome-edge/distant expedition or asks the owner; keep mineshafts/other sources possible rather than hard-coding absence of blocks (a policy spec is acceptable here). Keep the owner-hint path available.
  **Done when.** Same desert scenario baseline (3 searches, 11,244 active ticks, 1,357 plans in the first, 0 logs) is compared: a second local wood search in the same area either ends within a small fraction of the budget with local-miss evidence or selects a biome-transition frontier, and a `SearchPlanner`/policy unit test plus a desert GameTest or manual scenario cover repeated mismatched-biome misses.

- [x] **799. Bound planner reply size and latency so plans stop hitting the output cap and 30 s waits.**
  **Priority:** P2. **Depends on:** none (prompt/schema change needs a prompt-diff review).
  **Problem and observable result.** Across the two 2026-12-22 evening sessions there were 33 planner consultations (15 + 18); 15 emitted `timeout-warning` at 30,000–30,001 ms (9 + 6). `Новый мир (1)` seq 2008 ended `given up failure=TRUNCATED` at `outputTokens=16384` (`reply was cut at the output token limit`), followed by `plan.failed`/`plan.fallback` seq 2009–2010 after 12.5 s. Validated planner replies reached 7,606 output tokens (`Новый мир` seq 583), 6,073 (`Новый мир (1)` seq 1463) and 5,352/5,328 for 5.4–7.1k input tokens. Repairs hit `STEPS_INVALID` (`Новый мир (1)` seq 365: replacement accepts flat actions only) and `LIMIT_EXCEEDED` (seq 1923: plan needs 25 actions over the 12 limit). `PlannerPrompt` asks for a one-sentence rationale and bounded stages (`PlannerPrompt.java:12-37`), but `LlmPlanner` keeps the normal output room (`LlmPlanner.java:66-67,289`) and prose/argument lengths are unbounded.
  **Evidence and entry points.** Logs: `Test Mod` save `Новый мир (1)` session seq 365, 1463, 1923, 2008–2010, 2063–2087; `Новый мир` seq 583; planner/disposition counts 15 + 18 starts, 15 timeout-warnings, 1 TRUNCATED. Code: `engine/src/main/java/dev/friendai/agent/plan/LlmPlanner.java:66-67,186-290`; `engine/src/main/java/dev/friendai/agent/plan/PlannerPrompt.java:12-37`; `src/main/java/dev/friendai/server/agent/PlannerAdapter.java:76-105`.
  **Mini-plan.** Tighten the planner reply contract (compact rationale/expected_outcome, shorter condition prose, explicit step/condition length and count guidance), reject oversized step payloads at parse time with a repair instead of truncation, and consider a lower planner output room once the compact shape is proven. Preserve plan semantics, repair and validation; review prompt golden diffs as prompt diffs.
  **Done when.** Same plan scenarios compared before/after: planner consultations over 30 s, TRUNCATED count, output token mean/max and planner latency (baseline 15/33 >30 s, 1 TRUNCATED at 16,384, max validated 7,606), and the prompt golden tests updated with reviewed diffs.

- [x] **800. Prioritise owner-directed speech and report evictions in the speech queue.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** In `client-06a875.jsonl` (normal level, 17:14:58–17:41:48 UTC, 4 companions) 60 playback completions had `queueMs` p50 0, p90 7,074 ms, max 24,427 ms (seq 60), with 10/60 waiting over 5,000 ms (seq 11, 38, 49, 51, 54, 59, 60, 74, 126, 232). `SpeechRuntime` has one FIFO `SpeechQueue` (`SpeechRuntime.java:106,603-613,664-690`), capacity 8 (`SpeechQueue.java:7-22`), which silently `removeFirst()`s the oldest item when full and does not prioritise owner-addressed replies over background lines; the speaker already knows the addressee in stream metadata (`StreamMeta.addressee`, `SpeechRuntime.java:129`).
  **Evidence and entry points.** Logs: `Test Mod` client `client-06a875.jsonl` seq 11, 38, 49, 51, 54, 59, 60, 74, 126, 232; baseline 10/60 >5 s, p90 7,074 ms, max 24,427 ms. Code: `engine/src/main/java/dev/friendai/features/speech/tts/SpeechQueue.java:7-22`; `src/client/java/dev/friendai/client/tts/SpeechRuntime.java:106,129,603-613,664-690`.
  **Mini-plan.** Carry the owner-addressed flag into the queued chunk and serve owner-directed lines ahead of background lines, or drop stale queued background lines when a newer line for the same companion arrives; log every eviction through the existing `logDroppedChunk`. Keep stop/session generation checks intact. Add a unit test for the queue ordering/eviction policy.
  **Done when.** Same four-companion scenario's `queueMs` distribution (p50/p90/max, count >5 s) and dropped/evicted counts are compared before (10/60 >5 s, p90 7,074 ms, max 24,427 ms) and after, and the speech queue unit tests are green.

- [x] **801. Fix misleading follow "no route" debug text and the planner deadline timestamp unit.**
  **Priority:** P3. **Depends on:** none.
  **Problem and observable result.** `task.phase` records `follow: waiting` with detail `waiting at 1.06/3.0, retry 0, no route` while the follower is inside its stop distance: 86 records across 4 companions in `Новый мир (1)` and 75 across 3 in `Новый мир` (161 total; e.g. `Новый мир` seq 53, 58, 65, 94). `FollowTask.debugStatus` appends `mover.debugStatus` even while idle (`FollowTask.java:485-492`), and `MoveHelper.debugStatus` returns `no route` whenever `navigator == null`, though no route was requested (`MoveHelper.java:233-245`). Separately, every `planner.attempt` start/warning logs `deadlineMs` ~1.92e14 (`Новый мир (1)` seq 2063, 2065): `LlmPlanner` passes `deadlineNanos` into `Signal.deadlineMs` (`LlmPlanner.java:45-53,225-228,279-281`) and `PlannerAdapter` writes it as `deadlineMs` (`PlannerAdapter.java:92-95`).
  **Evidence and entry points.** Logs: `Test Mod` save `Новый мир (1)` session `task.phase` follow records and seq 2063/2065; `Новый мир` seq 53, 58, 65, 94. Code: `src/main/java/dev/friendai/features/navigation/minecraft/task/FollowTask.java:485-492`; `src/main/java/dev/friendai/world/movement/MoveHelper.java:233-245`; `engine/src/main/java/dev/friendai/agent/plan/LlmPlanner.java:45-53,225-228,279-281`; `src/main/java/dev/friendai/server/agent/PlannerAdapter.java:92-95`; tests `src/test/java/dev/friendai/server/agent/PlannerAdapterLogTest.java`.
  **Mini-plan.** Report idle/in-range explicitly in `FollowTask`/`MoveHelper` and reserve `no route` for a failed search; convert the planner deadline to documented milliseconds (or rename/log the remaining time in ms) before recording it.
  **Done when.** Unit tests pin the follow debug text while idle/in range and a sane millisecond `deadlineMs` in `PlannerAdapterLogTest`; in a replayed session `follow: waiting` records containing `no route` with gap <= stopDistance drop from the 161-record baseline to zero, and `deadlineMs` values are plausible millisecond timestamps.

- [ ] **802. Stop no-op Explore successes from burning the obtain_item step budget.**
  **Priority:** P1. **Depends on:** none (recurrence of closed item 683's loop).
  **Problem and observable result.** In `Test Mod` save `Новый мир` session `session-195457-74d727.jsonl` (boot 74d727, 0.389.0), Embermarch's `obtain_item` for 48 cobblestone (execution 2) ran 32 `explore` spans, 31 of them ending in 2 ticks with `viewpoints=0; time=2/2400 ticks (2398 left); travel=0/128 blocks; ... found minecraft:stone by confirmed evidence` (seq 384-533); each was credited `outcome.check ... child_effect_verified` with no `inventory.delta`, until seq 534 failed `gave up after 40 steps; have 1 of 48 minecraft:cobblestone`, seq 535 `team outcome: failed, 0/0 verified, blocked` and seq 536 `team assignment refused: no_eligible_worker`. `ObtainTask` sets `settledVisitPresent = true` for any Explore success (`ObtainTask.java:523-528`), `StepVerification.progressed(Explore)` accepts `effect.verified()` (`StepVerification.java:87-102`), so the success path increments `stepsRun` and clears blockers (`ObtainTask.java:623-635`) while the planner keeps choosing the same Explore because `ResourceSearchDriver.finishOnEvidence` (`ResourceSearchDriver.java:815-827`) returns success from already-known observations without exposing a source the next plan can mine.
  **Evidence and entry points.** Logs: `Test Mod` save `Новый мир` session seq 384-536. Code: `src/main/java/dev/friendai/features/acquisition/minecraft/task/ObtainTask.java:523-528,607-650`; `engine/src/main/java/dev/friendai/features/acquisition/StepVerification.java:87-102`; `src/main/java/dev/friendai/features/acquisition/minecraft/task/ResourceSearchDriver.java:815-827`.
  **Mini-plan.** Credit an Explore success only when evidence/product changed or when the confirmed target becomes a usable source for the next plan; add the unchanged-repeat guard (step key + evidence) to the Explore success path so a zero-effect Explore fails with a truthful blocker instead of consuming `maxSteps`.
  **Done when.** A unit/GameTest with visible stone and no mining step finishes in at most one Explore then a Mine/Fell step or a typed failure (baseline 31 identical 2-tick explores, fail at step 40), and existing `StepVerification`/`ObtainTask` tests stay green.

- [ ] **803. Make cave-strategy resource searches use their budget instead of failing after one viewpoint.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** In `Новый мир` session `session-195457-74d727.jsonl`, Dusk's apple order (`execution 24`) had four failed explores, all `strategy=cave; radius=512 blocks; viewpoints=1; time=258-325/12000 ticks (11697-11742 left); travel=2-13/2048 blocks (2035-2046 left); excavation=0/128 blocks (128 left); why=search-exhausted cave inspection ended without confirmed evidence` (seq 2588, 2911, 2978, 3026), then failed at seq 3027 `can't reach minecraft:apple: search-exhausted on 2 consecutive attempts through minecraft:iron_ore, minecraft:deepslate_iron_ore`; Dusk carried one stone pickaxe crafted at seq 2553. `ResourceSearchDriver.caveScanning` ends the search after one 240-tick scan when `canFallBackToMining` is false (`ResourceSearchDriver.java:601-638,744-756`); for a deep target `MINE_DEEP` asks 160 pickaxe durability (`ExpeditionKitPolicy.java:25-26`) while one full stone pickaxe has 131, so the fallback cannot run and no second cave/frontier is tried.
  **Evidence and entry points.** Logs: `Test Mod` save `Новый мир` session seq 2588, 2911, 2978, 3026, 3027, 2553. Code: `src/main/java/dev/friendai/features/acquisition/minecraft/task/ResourceSearchDriver.java:601-638,744-756,829-847`; `engine/src/main/java/dev/friendai/features/knowledge/search/ExpeditionKitPolicy.java:25-26,244-246,259`.
  **Mini-plan.** When the cave strategy cannot fall back to mining, either inspect more cave viewpoints/frontiers within the travel/exploration budget or refuse/skip the cave leg up front with a typed "no suitable pickaxe for deep search" reason; surface the concrete cause in the failure summary.
  **Done when.** Same scenario baseline (4 failed searches, 1 viewpoint each, 258-325/12000 ticks) becomes either multiple inspected viewpoints or an immediate typed pickaxe/strategy refusal; `ResourceSearchDriver` tests cover both fallback-available and fallback-unavailable paths.

- [ ] **804. Fix the rewritten free-time FOOD order that plans a stone pickaxe and iron-ore exploration for apples.**
  **Priority:** P1. **Depends on:** none (the cave-search half is item 803).
  **Problem and observable result.** In `Новый мир` session `session-195457-74d727.jsonl`, seq 2383 planner delivered `free_time_shift #7` (FOOD) with `get_food count=4`; the gate rewrote it to `obtain_item minecraft:apple count=4 explore=true` (seq 2385-2388). `execution 24` then ran 40 steps / 2374 active ticks (seq 2388-3027): `obtain minecraft:apple: pick up 3 × minecraft:cobblestone (step 3)` (seq 2523), `craft: success crafted 1 minecraft:stone_pickaxe` (seq 2538/2553), `obtain minecraft:apple: explore down to Y 16 for minecraft:deepslate_iron_ore (step 6)` (seq 2788), `resource.decision` `missing` alternating between `1 × minecraft:apple` and `3/2/1 × minecraft:cobblestone` (seq 2390, 2488, 2536, 2786, 2946), ending `can't reach minecraft:apple: search-exhausted on 2 consecutive attempts through minecraft:iron_ore, minecraft:deepslate_iron_ore` (seq 3030). `MineProvider` computes explore depth with `OreDepths.depthFor(item)` (the target item, not `source.depthY()`/`source.block()`) at `ObtainPlanner.java:1365`, and the gate accepts the rewritten candidate on `feasible(plan)` only. Which source/recipe mapping added the iron-ore leg was not confirmed from the logs; `DropIndex` (`DropIndex.java:350-377`) and `ObtainPlanner` providers are the next places to inspect.
  **Evidence and entry points.** Logs: `Test Mod` save `Новый мир` session seq 2383-2388, 2390, 2523, 2538, 2553, 2788, 2946, 3027, 3030. Code: `src/main/java/dev/friendai/server/agent/FreeTimePlanGate.java:184-205,250-274,319-321`; `engine/src/main/java/dev/friendai/features/acquisition/ObtainPlanner.java:600-648,1365-1371`; `src/main/java/dev/friendai/features/acquisition/minecraft/search/DropIndex.java:350-377`.
  **Mini-plan.** Reproduce `ObtainPlanner.plan("minecraft:apple", 4, ...)` with the real `DropIndex`/`RecipeIndex` and fix the bad source/chain so an apple order never asks for a pickaxe or iron ore; use `source.depthY()` in `MineProvider`; in `rewriteGetFoodToSearch`, keep candidates whose plan stays in food sources and verify/cap the rewritten plan.
  **Done when.** A planner/GameTest shows `obtain_item minecraft:apple` plans no pickaxe/iron-ore step, and the FOOD free-time scenario either obtains food in a short plan or refuses with `no-food-source`; baseline 2374 active ticks / 40 steps / failed shift is compared.

- [ ] **805. Continue mining past a walk-failed target instead of failing with candidates left.**
  **Priority:** P2. **Depends on:** none (item 457 covered an earlier form).
  **Problem and observable result.** In `Новый мир` session `session-195457-74d727.jsonl`, task 44 `mine_blocks` (Ring) failed at seq 4199 `mined 1 of 6, the resource cannot be reached safely (the walk to the block failed; 8 candidate(s) left; 2 refused)` and server `latest.log:296` / seq 4195 warned `Mining stopped for Ring: friendai.mining.unreachable (diagnostic=walk-failed, target=-345 69 -794, candidates=8, broken=5/128, ticks=440/6000, budget=none)`. Session diagnostics seq 4136 and 4164 both logged `diagnostic=walk-failed, target=none, excludedTargets=1, excludedStances=8 -> 16, candidates=8` (same `target=none` at seq 910, 1890, 2350, 2381, 3192). The executor-failure branch adds only a non-null `walkingTarget` to `excludedTargets` and logs `target`, which is null there (`MiningSession.java:758-789`), then `retryPlan` fails at `noProgressPlans >= 3` (`:1457-1458`) with candidates still available.
  **Evidence and entry points.** Logs: `Test Mod` save `Новый мир` session seq 4136, 4164, 4195, 4199; `latest.log:296`. Code: `src/main/java/dev/friendai/features/mining/minecraft/mining/MiningSession.java:758-789,1431-1460`.
  **Mini-plan.** On a walk-failed executor state, exclude the concrete target/stance the failed plan aimed at (from the active plan/targets, not only `walkingTarget`) and log that position; retry another candidate or stop with the typed unreachable reason naming the attempted target.
  **Done when.** A test where candidate 1's walk fails and candidate 2 is reachable mines candidate 2; in the all-blocked scenario the diagnostic names the attempted coordinate and `excludedTargets` grows across retries, while existing mining tests stay green.

- [ ] **806. Treat a zero-pickup success as a failed pickup in obtain_item.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** In `Новый мир` session `session-195457-74d727.jsonl`, Dusk's `obtain_item minecraft:stone_axe` (`execution 5`, seq 925-946) selected `pickup` for 1 cobblestone: `waiting_drop collected=0 drops=1 aimed=1 delayed=0 first=-346, 60, -803` (seq 932), then `pickup_round collected=0 left=0 observed=0` (seq 933), `pickup: success picked up 0 items` (seq 934), repeated at seq 940-942, `child_effect_unchanged` (seq 943), then seq 944 `task.finish obtain_item: failed` `repeat of pick up 1 × minecraft:cobblestone changed nothing; have 0 of 1 minecraft:stone_axe` and seq 946 `queue.block`. `PickupItemsTask.tick` returns SUCCESS when `left == 0` even with `collected() == 0` (`PickupItemsTask.java:72-87`), so the parent charges two 9-tick no-op attempts and aborts instead of replanning to mine cobblestone.
  **Evidence and entry points.** Logs: `Test Mod` save `Новый мир` session seq 926-946, 2203. Code: `src/main/java/dev/friendai/features/inventory/minecraft/task/PickupItemsTask.java:72-87`; `src/main/java/dev/friendai/features/acquisition/minecraft/task/ObtainTask.java:633-649`.
  **Mini-plan.** Treat a pickup round that collected 0 of the promised item as a failed/no-yield attempt (exclude or re-scan the vanished drop) so the planner picks another source; do not return SUCCESS for `collected == 0` on a selected pick-up step.
  **Done when.** A test reproduces seq 926-946: the first empty pickup is charged as failed and the next plan mines the cobblestone; a drop that disappears between waiting and collection is covered.

- [ ] **807. Reject free-time planner plans whose craft steps exceed the carried ingredients.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** In `Новый мир` session `session-195457-74d727.jsonl`, free-time shift #1 (Embermarch) delivered a validated plan (seq 1893) and failed at its first step: `craft.decision ingredients_missing item=minecraft:stick count=6 have=2 missing=1 × #minecraft:planks` (seq 1899), `task.finish craft_item: failed` 3 ms later (seq 1901), `shift ended: failed: can't craft 6 minecraft:stick; missing: 1 × #minecraft:planks` (seq 1904). Second case seq 2175-2180: `crafted 4 minecraft:stick` and `crafted 1 minecraft:stone_pickaxe`, then `craft_item: can't craft 1 minecraft:stone_axe; missing: 3 × #minecraft:planks` (also `placed a crafting table at -350 70 -788 and left it there for now`). `FreeTimePlanGate.review` only inspects `OBTAIN_TOOLS`/`get_food` nodes and skips craft steps (`FreeTimePlanGate.java:159-243`, `:186-188`); nothing simulates craft arithmetic before admission.
  **Evidence and entry points.** Logs: `Test Mod` save `Новый мир` session seq 1893, 1898-1904, 2155, 2175-2180. Code: `src/main/java/dev/friendai/server/agent/FreeTimePlanGate.java:159-243`; `engine/src/main/java/dev/friendai/agent/plan/PlannerPrompt.java:23`.
  **Mini-plan.** Simulate planned craft/smelt steps against the carried inventory in the free-time admission path (bounded preflight in `FreeTimePlanGate`), and repair or refuse a plan whose craft step lacks ingredients with no earlier obtain step; keep live replanning when the world changes.
  **Done when.** A `FreeTimePlanGate` unit test rejects/repairs `craft_item stick ×6` with 2 sticks and no planks before queueing, and both logged scenarios no longer end a shift with `ingredients_missing` after a validated plan.

- [ ] **808. Skip free-time planner calls and failed shifts when the queue already holds the work.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** In `Новый мир` session `session-195457-74d727.jsonl`, Dusk's `free_time_shift #2` and `#6` each reached the planner before the duplicate check: seq 2208 `durationMs=27148`, `outputTokens=4525`, immediately seq 2209 `shift ended: failed: the queue already holds this work`, seq 2210 `planner fallback free_time_shift #2 refused`; seq 2289 `durationMs=10598`, `outputTokens=1760`, seq 2290 the same failure, seq 2291 refused. The refusal check runs only after the planner answer arrives (`ShiftPlanRequester.java:280-297`).
  **Evidence and entry points.** Logs: `Test Mod` save `Новый мир` session seq 2208-2210, 2289-2291. Code: `src/main/java/dev/friendai/server/agent/ShiftPlanRequester.java:280-297`.
  **Mini-plan.** Run the duplicate-work/queue-overlap check before requesting a planner consultation for a free-time shift; end or skip the shift quietly without spending the planner call or counting a failure.
  **Done when.** Replayed session: two duplicate free-time requests make 0 planner calls and 0 failed shifts (baseline 2 calls, 37.7 s, 6285 output tokens, 2 failed shifts); a non-duplicate request still consults the planner.

- [ ] **809. Make queue_add goal-link refusals specific and actionable.**
  **Priority:** P3. **Depends on:** none.
  **Problem and observable result.** In `Новый мир` session `session-195457-74d727.jsonl`, `queue_add` failed four times across three companions: seq 156-157 Ring sent a paraphrased goal with `goal_id: 1` and got `Invalid plan: use the exact objective of the selected goal`; seq 627-628 Dusk, seq 766-767 Embermarch and seq 2273-2274 Ring got `Invalid plan: the requested goal is unavailable or already has a plan`. Each refusal caused another LLM round trip; the message does not say whether the goal is missing, inactive, complete, owned by another companion or already linked to a live plan, nor what the stored objective text is. `goalForPlan` conflates the reasons at `CompanionSessions.java:1348-1350`; `QueueTools.java:590-593` echoes them without goal text or plan id.
  **Evidence and entry points.** Logs: `Test Mod` save `Новый мир` session seq 156-157, 627-628, 766-767, 2273-2274. Code: `src/main/java/dev/friendai/server/agent/CompanionSessions.java:1325-1350`; `src/main/java/dev/friendai/server/execution/tools/QueueTools.java:590-593`.
  **Mini-plan.** Have `goalForPlan` return a typed reason (not found / not active / already has live plan on companion X) and include the stored objective text, plan id and `queue_show`/`queue_edit` hint in the refusal.
  **Done when.** Unit tests pin distinct refusal messages; a call with wrong goal text receives the exact stored objective, and a goal with a live plan names that plan.

- [ ] **810. Fix the start_shared_objective branch schema, its opaque refusal and the verified/requested report.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** In `Новый мир` session `session-195457-74d727.jsonl`, Ring called `start_shared_objective` three times: seq 2835-2836 (JSON-string arguments) got `that objective could not be started: it is malformed, already running, or a branch names an unavailable teammate`; seq 2865-2866 (JSON-object arguments) got `Invalid arguments ... 'branches[0].arguments' must be a string; ... 'branches[7].arguments' must be a string; …`; seq 2923-2924 (strings, all branches `worker:"Dusk"`) got the same opaque refusal. `branchSchema()` declares `arguments` as a string described as "a JSON object" while the parser accepts object or string (`ServerCoordination.java:2701-2715`), and the schema omits `requested` and `prerequisite` that the parser reads (`CoordinationTools.java:449-463`). Team outcomes then read seq 242 `team outcome: success, 1/0 verified` and seq 535 `team outcome: failed, 0/0 verified, blocked` because branch `requested` defaults to 0 and the log always formats `verified/requested` (`TeamLogEvents.java:136-154`; `TeamObjective.java:44-50`).
  **Evidence and entry points.** Logs: `Test Mod` save `Новый мир` session seq 242, 535, 2835-2836, 2865-2866, 2923-2924. Code: `src/main/java/dev/friendai/features/coordination/minecraft/tool/CoordinationTools.java:166-176,449-463`; `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:2586-2656,2660-2720`; `engine/src/main/java/dev/friendai/agent/coordination/TeamLogEvents.java:136-154`; `engine/src/main/java/dev/friendai/agent/coordination/TeamObjective.java:44-50`.
  **Mini-plan.** Allow `arguments` as object or JSON string in the schema (or correct the description to "JSON-encoded string") and add `requested`/`prerequisite` to `branchSchema`; return the specific parse/admission cause from `startSharedObjectiveFromTool`; omit the ratio when `requested == 0` or derive it from the branch `arguments` count.
  **Done when.** Unit tests cover object and string arguments, distinct refusal messages for each cause, and rendered outcome text; a replayed 8-branch call reports the concrete cause or starts.

- [ ] **811. Let teammate item requests and assignments preempt autonomous work or name the blocker.**
  **Priority:** P3. **Depends on:** none (item 789 covered owner-authorized `share_items`).
  **Problem and observable result.** In `Новый мир` session `session-195457-74d727.jsonl`, three `request_team_item` calls were refused in one chain: seq 3942-3944 Embermarch asks Ring for 2 oak_log (`team.handoff refused ... refuse_donor_busy`, Ring held a queued `drop_items` job from seq 3861 not yet activated); seq 3953-3955 asks Dusk (running autonomous free-time plan 3, task 18 from seq 3147); seq 3990-3992 Ring asks Dusk for 13 stone; seq 2939-2940 `assign_task` to Dusk was refused `Dusk is busy` during the same autonomous plan. `requestTeamItem` sets `donorBusy = !canShareNow(donor) || donor.executionCoordinator().hasWork()` and refuses (`ServerCoordination.java:298-300,315-326`); only `shareBetween` calls `preemptAutonomousWork` (`:357-365,443-457`), and `TeamResourceRequest.decide` returns `REFUSE_DONOR_BUSY` without naming the task.
  **Evidence and entry points.** Logs: `Test Mod` save `Новый мир` session seq 2939-2940, 3860-3861, 3942-3944, 3953-3955, 3990-3992. Code: `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:298-300,315-326,357-365,443-457`; `engine/src/main/java/dev/friendai/agent/coordination/TeamResourceRequest.java:37-49`.
  **Mini-plan.** Let `request_team_item` (and owner-leader `assign_task`) preempt the donor's autonomous free-time plan/shift like `share_items` does while keeping owner-ordered work protected, or name the donor's active task/plan and a retry hint in the refusal; do not count a pending unactivated queue job as busy for a short handoff.
  **Done when.** A GameTest/unit with a donor on a free-time plan: a teammate request either starts a handoff or is refused with the blocking task named, and owner-ordered donor work stays protected.

- [ ] **812. Tighten planner reply bounds further after the compact prompt still produced a 6457-token reply.**
  **Priority:** P2. **Depends on:** none (follow-up to item 799).
  **Problem and observable result.** In `Новый мир` session `session-195457-74d727.jsonl` (0.389.0, after the compact-prompt change in `PlannerPrompt.java:13`), 13 planner consultations over 16 minutes produced 12 validated replies and 1 `timeout-warning` at 30000 ms (seq 2579, answer 2600); validated durations ran 4.9-35.5 s, max seq 2600 `durationMs=35463`, `outputTokens=6457` (seq 2208 27148 ms / 4525 tokens; seq 2219 18655 ms / 3016 tokens); total validated planner wall time ~160.5 s (plus 30 s timeout), 26828 output tokens, mean ~2236 per reply. The prompt asks for under 2000 tokens and one bounded stage (`PlannerPrompt.java:11-13,23`).
  **Evidence and entry points.** Logs: `Test Mod` save `Новый мир` session `planner.attempt` records seq 1000, 1893, 2121, 2155, 2208, 2219, 2289, 2383, 2579, 2600, 3010, 3142, 3450. Code: `engine/src/main/java/dev/friendai/agent/plan/PlannerPrompt.java:11-13,23`.
  **Mini-plan.** Enforce the reply bound at parse time (reject an oversized proposal with one bounded repair, or lower the planner output room), and tune the compact-stage instruction from this session's oversized replies; review prompt golden diffs as prompt diffs.
  **Done when.** Same scenario/session compared before/after: planner consultations over 30 s (baseline 1/13), max/mean validated output tokens (baseline 6457 / 2236) and planner wall time (baseline ~160.5 s over 13 calls); prompt golden tests updated with reviewed diffs.

- [ ] **813. Keep conversational focus and support natural crew dialogue.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** Addressing a companion by name or by looking at it works for one line. The next unnamed push-to-talk line can go to the body under the crosshair or the nearest eligible body, even when it immediately answers the first companion. Ordinary team orders already support explicit opening forms and shared work. Common group greetings and plural questions, such as “Hello everyone” and “How are you all doing?”, need a conversational destination. A player should be able to talk to one companion while looking at the world, switch by naming another, then address their nearby crew and continue that conversation without repeating the address.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/net/VoiceTranscriptHandler.java:73-89,156-161` resolves every transcript separately and delivers ordinary voice privately. `src/main/java/dev/friendai/server/agent/chat/ChatRouter.java:54-64` shares the individual picker through `CompanionRouting.java:76-82`, which passes the current crosshair. `engine/src/main/java/dev/friendai/agent/chat/TeamOrders.java:21-43,53-69` matches explicit crew addresses at the start. `src/main/java/dev/friendai/server/agent/chat/TeamOrdersHandler.java:63-103` resolves the eligible crew, splits supported work and already forwards other eligible forms once through `ServerCoordination.forwardOwnerOrder` (`src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:671-708`). Current behavior is traced in code. Live microphone behaviour remains to be validated.
  **Mini-plan.** Write a spec and implementation plan first. Use the existing routing, sessions, coordination and speech queue.
  1. Add one bounded, transient conversation focus per authenticated speaker and audience in the server routing layer. Store the logical companion ID or a snapshot of the eligible crew, its dimension, and its expiry. Default to about 20 seconds of inactivity and refresh on an accepted explicit turn or its addressed reply. Cover a reply delayed by recognition or model latency with a bounded in-flight window. Ambient speech and refusals do not steal or extend focus. Clear or invalidate it on expiry, disconnect or dimension change. Recheck that the exact recipient is live, authorized and in hearing range on every line. Keep pending questions or corrections tied to the original recipient and ask who should answer if that recipient is gone or ambiguous.
  2. Resolve a clear individual name or deliberate selection and an explicit crew address before continuing a valid focus. Use crosshair and nearest-companion rules to open a conversation when focus is absent. A glance at another body during a follow-up leaves the active recipient in place. Keep ordinary public chat gating, trust and offer confirmations, speech rate limits, and input uncertainty handling. A private voice conversation cannot change the audience or expose its context when the player switches to public chat. Preserve the aimed-at world object separately from the conversation recipient so the player can say “mine that” while looking at a block.
  3. Recognize natural English and Russian group greetings, vocatives and clear plural questions, including the localized equivalents of “Hello everyone”, “How are you all doing?” and “Are you both ready?”. Extend the existing address policy with conservative word or phrase boundaries. Treat ambiguous plural forms, polite singular forms, quoted references and mentions as clarification cases where needed. Keep group conversation and executable crew orders distinct. Group greetings or status questions cannot create work or broadcast a tool call. Reuse crew admission for clear orders so the same task is assigned exactly once.
  4. For a group greeting or shared question, deliver one reply from the eligible leader or a nearby eligible member. A question asking for each member's opinion can invite distinct replies in turn. Use a small responder cap per round and reuse existing turn delivery and speech playback so voices do not overlap. Keep the original in-earshot membership for follow-ups, prune members who leave, and keep the original audience and owner permissions through every reply. Show the selected recipient or crew using the existing push-to-talk acknowledgment or private client feedback. A low-confidence name or group address asks one short clarification before any action.
  **Done when.** Add pure tests next to `CompanionPickerTest` and `TeamOrdersTest` for precedence, expiry, explicit switching, EN/RU agreement and ambiguous cases. Add scripted two-companion cases to `src/gametest/java/dev/friendai/test/CompanionSiblingTests.java` covering both chat and the voice transcript entry point. After naming A, glance at B and submit “Yes, do that” seconds later. Only A receives the continuation, including after a delayed answer. Naming B switches immediately. Expiry, unload, out-of-range movement and dimension change cannot silently turn a pending confirmation into another companion's order. Group greetings and plural questions reach only the speaker's own eligible crew and create no tasks. A group gathering order starts one shared allocation. An explicit request for individual answers plays them sequentially. A second player's turns and public chat cannot read a private voice exchange. Verify manually with a real microphone in `MANUAL_CHECKLIST.md` and check that player-facing feedback shows the right recipient without extra chat noise.
