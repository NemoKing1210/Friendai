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

- [ ] **469. Add a bounded change-since-last-look delta to perception.**

  **Evidence and entry points.** `PerceptionBuilder.build` is stateless apart from the one-tick `DETAILED` cache (`PerceptionBuilder.java:54-94`); every snapshot reports only current totals, so the model cannot tell that it took damage, lost an item, gained a threat or broke a block since its last observation.

  **Mini-plan.** Keep the previous snapshot per companion in the existing perception cache (weak map keyed by entity, no new store), compute a pure bounded delta (health/food change, threats added/removed, inventory changes, position move, key nearby block/entity changes) and render a short `Since last look:` line. Clear the baseline on death, dimension change, teleport and owner change, and bound retained state.

  **Done when.** Pure delta tests cover added/removed values and each reset condition; two consecutive builds for one companion show the delta once, the next unchanged build shows none, and prompt goldens are updated if fixtures are affected.

- [ ] **470. Give the planner and place queries vertical offset and compass side for known places.**

  **Evidence and entry points.** `PlaceService.promptBlock` (`src/main/java/dev/friendai/features/places/minecraft/PlaceService.java:134-161`) already gives trusted prompts `<n> blocks <compass>` from horizontal distance, and `find_place` shows coordinates plus horizontal distance (`PlaceText.java:113-140`). The planner section renders only absolute coordinates and dimension (`PlaceText.planner`, `PlaceText.java:53-70,106-111`), the prompt omits vertical difference, and `PlaceQuery.Result` (`PlaceQuery.java:54-57`; built at `:95-99`) has no y delta or compass side.

  **Mini-plan.** Add vertical delta (above/below) and compass side to the place-query result and render them in the planner and prompt lines without duplicating the place block; keep `PlaceText` pure and bounded and preserve the existing horizontal wording.

  **Done when.** `PlaceTextTest`/`PlaceQueryTest` pin same-level, higher and lower places; the planner line for a place includes compass/distance and vertical offset, and `promptBlock` gains the vertical offset consistently.

- [ ] **471. Tell the companion whether it is underground or on the surface.**

  **Evidence and entry points.** `SelfStatus` (`SelfStatus.java:9-22`) has `seesSky`, `lightLevel`, `underfoot` and `headroom`, and the snapshot carries absolute `position`/`dimension`, but nothing compares feet Y to the column surface. `MinecraftTerrainSource.sample` (`src/main/java/dev/friendai/features/cartography/minecraft/MinecraftTerrainSource.java:30-41`) already reads the surface height with `Heightmap.Types.MOTION_BLOCKING_NO_LEAVES`.

  **Mini-plan.** Add a pure surface/cave context to the snapshot: read the heightmap for the current column only when its chunk is already loaded, compute depth below surface and classify surface, shallow cave or deep cave using depth plus `seesSky`/light, without loading or generating chunks. Render one short line in the state block.

  **Done when.** Pure tests cover surface, shallow and deep classification and the unloaded-column case; a GameTest under a covered shelter or in a cave reports underground instead of surface and no chunk load is triggered.

- [ ] **472. Report when the companion stands inside a village or another known structure.**

  **Evidence and entry points.** Perception has no structure awareness: `LandmarkScanner` scans only lava, water, bed, crafting_table, furnace, anvil and chest (`src/main/java/dev/friendai/features/knowledge/minecraft/LandmarkScanner.java:21-27`), and `find_target kind=structure` discovers structures only by seeing marker blocks during a search (`SearchTargets.resolveStructure`, `TargetKind.Structure`). A companion standing in a village or fortress knows only the individual blocks around it.

  **Mini-plan.** Extend existing structure/marker knowledge instead of adding a parallel system: after checking the 26.3 structure API in decompiled sources, decide whether a bounded query over already-loaded chunks is cheap enough for snapshot build; otherwise derive a conservative hint from observed landmarks and remembered structure sites in the knowledge/search ledger. Render one `Structure:` line only when confident, and never scan or load chunks.

  **Done when.** A test with a structure fixture/start reports the structure name and a test outside structures reports none; per-snapshot cost stays bounded and no chunk load is triggered.

- [ ] **473. Attribute kills correctly and keep danger-time commentary restrained, flexible and human.**

  **Evidence and entry points.** False kill credit: `CombatController.endFight` and `abandonFight` set `lastFightKilled = confirmedDead(target)` and add to `kills` without checking who actually killed the target (`src/main/java/dev/friendai/features/combat/minecraft/CombatController.java:1722-1726,1755-1759,1751-1753`). `endNotice()` then reports `fight over: killed 1 zombie` (`:1791-1806`) and `HuntTask.tick` accepts `controller.lastFightKilled()` as a confirmed kill toward its quota (`src/main/java/dev/friendai/features/combat/minecraft/task/HuntTask.java:88-96`). If the owner or another actor lands the killing blow on a mob the companion was fighting, the companion both believes it killed it and can tell the owner so. `FightDragonTask.java:183-187` already checks `getLastHurtByPlayer() == c.companion().hands().player()` for its own fatal-hit receipt, so the attribution pattern exists; melee, arrows (`ProjectileUtil.getMobArrow(companion, ...)`, `CombatController.java:1666-1697`) and splash potions (`ThrownSplashPotion(level, companion, ...)`, `:1603-1617`) all need correct credit.

  Excess combat chatter: `startNotice`/`endNotice`/`retreating`/`out of arrows` are posted as `BrainEvent.WorldNotice` turns (`CombatController.java:942,1736,1775`, `CompanionSessions.java:2092-2095`), so each auto-defense fight start and end burns a model turn and invites a spoken comment. `SocialDirector.dangerFact` (`src/main/java/dev/friendai/server/agent/social/SocialDirector.java:419-422,461-473`) emits one `I see a <mob> very close to me.` fact per entity UUID, so a group of mobs produces one line after another; `ConversationCadence` gives `Scene.COMBAT` a base gap of only 200 ticks (`engine/src/main/java/dev/friendai/features/social/ConversationCadence.java:23-25`) while `free()` blocks openings whenever the companion has a target (`SocialDirector.java:770-772,753-761`). Existing controls that must be extended, not duplicated: `chat.ambientSpeech` (`engine/src/main/java/dev/friendai/infrastructure/config/ServerConfig.java:170-171`), per-owner routine speech and `set_companion_chatter` (`SocialDirector.java:91-102`, `engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:391,2423-2427`), the speech rules (`engine/src/main/java/dev/friendai/agent/prompt/DefaultSections.java:11-27`) and the `[silent]` convention for event turns (`DefaultSections.java:176-177`).

  **Mini-plan.** First record who dealt the fatal blow (using the vanilla last-hurt/kill-credit facts or a narrow death callback; verify 26.3 API names in decompiled sources) and credit a kill only when the companion's own melee, arrow or potion caused the death. Separate outcomes in the notice and state: own kill, target already dead by someone else (no possession claim), and target merely gone; make `lastFightKilled()` mean "the companion killed it" and keep `HuntTask` quotas honest. Second, add a pure combat-commentary policy beside the existing cadence instead of a new queue or store: coalesce routine fight-start/end and danger observations into bounded episode-level news (one line for an ambush or a group, not per mob and not per kill), delay or drop routine notices after lulls, and allow short urgent lines (real danger to the owner/companion, retreating, a notable boss kill) plus an occasional in-character reaction so companions still feel alive. Honor the owner's quiet/chatter settings and keep `[silent]` natural; do not blanket-silence all event turns or hard-code a robotic "no talk in combat" rule.

  **Done when.** A GameTest where the owner lands the killing blow on a zombie the companion was fighting produces no "killed" claim in notices or state, leaves `lastFightKilled()` false, and does not advance a `HuntTask` quota, while a companion melee, arrow or potion kill still counts. A cadence/director test with several mobs or consecutive fights in one encounter yields at most one routine danger/outcome line within the window while an urgent warning still gets through; `chat.ambientSpeech=false` or `set_companion_chatter enabled=false` suppresses unprompted combat lines, and the speech prompt/goldens and `CHANGELOG.md` are updated for the player-visible behavior.

- [ ] **474. Fix streamed speech crash and leaked speech streams from the liveliness audit.**

  **Evidence and entry points.** `SpeechStreamBuffer.Sentence` rejects `text.length() > MAX_TEXT` (`1_000`) with `IllegalArgumentException` (`engine/src/main/java/dev/friendai/agent/llm/stream/SpeechStreamBuffer.java:20-38`), while `CompanionSpeechProtocolViewCodec.MAX_TEXT_BYTES = 2_000` (`engine/src/main/java/dev/friendai/protocol/speech/CompanionSpeechProtocolViewCodec.java:15`) and `CompanionSpeaker.streamSentence` clamps only bytes (`src/main/java/dev/friendai/server/agent/chat/CompanionSpeaker.java:282-317`). `SpeechRuntime.onCompanionStreamSentence` constructs `new Sentence(...)` without a catch on a client-thread task (`src/client/java/dev/friendai/client/tts/SpeechRuntime.java:360-367`), and `CompanionBrain.deliverSpeech` sends the whole final reply as one frame when `earlySequence == 0` (`engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:2098-2112`). Separately, early streams are not closed on provider error/empty (`:2172-2180`), `StopIncomplete` (`:2032-2040`), or a suppressed final reply; incomplete client streams cannot be evicted and `MAX_STREAMS = 16` then rejects every new stream (`SpeechStreamBuffer.java:156-172`). `CompanionSpeaker.streamSentence` also returns before sending `last=true` when the recipient list is empty (`:294-297`).

  **Mini-plan.** Align `SpeechStreamBuffer.MAX_TEXT` with the protocol bound, catch/drop malformed client frames with a diagnostic instead of throwing on the client thread, and split long final replies into ordered bounded frames. Close any early stream (`last=true`) from `endTurn` and on every early failure path, and deliver the closing frame even when the nearby recipient list changes. Audit: `docs/superpowers/audits/2026-12-19-codebase.md` F01, F04.

  **Done when.** A streamed reply longer than 1,000 characters (including a 1,500-character final sentence) speaks without a client exception; two early-sentence-then-error turns leave no incomplete client stream and 16 such turns do not exhaust `SpeechStreamBuffer`; the closing frame reaches the addressee after the speaker walks out of range.

- [ ] **475. Restore a real conversational turn mode and early streamed speech.**

  **Evidence and entry points.** `TurnRouter.route` returns only `RECOVERY`, `EVENT` or `ACTION` (`engine/src/main/java/dev/friendai/agent/route/TurnRouter.java:55-74`); no server path assigns `TurnMode.CHAT`. `CompanionBrain.releaseEarly` requires `decision.mode() == TurnMode.CHAT` (`CompanionBrain.java:2004-2022`), and `PromptAssembler.forMode`/`DefaultSections.chat()` plus the `trade_item` hiding branch are likewise unreachable (`PromptAssembler.java:29-31`, `DefaultSections.java:57-76`, `CompanionBrain.java:2292`). `ARCHITECTURE.md:234` says greetings use the chat route.

  **Mini-plan.** Decide the intended contract: either have `TurnRouter` produce a typed conversational `CHAT` mode (tool-free/small catalogue turns) or replace the `mode != CHAT` gate with an explicit conversational condition, then make the lighter prompt reachable and update `ARCHITECTURE.md`. Add a `CompanionBrain`/streaming test proving the first sentence is released before completion and the chat section set is used. Audit F02.

  **Done when.** A plain conversation turn streams its first safe sentence before the provider finishes and carries the lighter chat prompt; a work order still routes to `ACTION` with the full catalogue; existing prompt goldens are updated deliberately.

- [ ] **476. Make social taste learning and cadence answer-aware.**

  **Evidence and entry points.** `SocialDirector` declares `pendingTopic` and reads it in `ownerSpoke`/`expireAnswers` (`src/main/java/dev/friendai/server/agent/social/SocialDirector.java:83,112-121,476-486`) but never writes it; `TopicTaste.answered`/`ignored` never run in production, so the companion never learns preferred subjects. `ConversationCadence.recordTopic` calls `recordLine(scene, tick, ownerQuestion, false)` and `ownerSpoke` clears `awaitingAnswer` without resetting `backoff` (`engine/src/main/java/dev/friendai/features/social/ConversationCadence.java:147-160`); all eight `TopicBank` openers are questions, so answered questions still raise backoff (after three, the `FREE` gap is `2400 × 8` ticks and `maySpeak(COMBAT)` stays false while `backoff > 0`).

  **Mini-plan.** After posting an owner-facing question in `tickOpenings`, store `new PendingTopic(topic.text(), now)` (keyed by text as `TopicTaste` expects), clear it for non-questions, and reset backoff when `ownerSpoke` consumes an awaited answer; test answer vs silence through the director path, not only direct `recordLine(..., true)`. Audit F06, F07.

  **Done when.** An owner answer within `ANSWER_WINDOW_TICKS` marks the subject liked and prevents backoff growth; a matched silence marks it ignored; an answered question clears `backoff`; director/cadence tests cover the production path.

- [ ] **477. Apply bond rules and decay consistently.**

  **Evidence and entry points.** `CompanionEntity.hurtServer` calls `noteOwnerHit()` for every surviving owner hit without combat/cooldown checks (`src/main/java/dev/friendai/entity/CompanionEntity.java:937-946`), while `BondRules.ownerHitCounts` (`engine/src/main/java/dev/friendai/features/social/BondRules.java:17-20`) has no production caller. `BondLedger.hurtByOwner` checks the daily cap but never increments `awardedToday` (`BondLedger.java:101-109`). `BondLedger.advanceDay` runs only inside deed methods and `BondRules.forDay` is unused (`CompanionEntity.java:1361-1371,1554-1562`); `TeammateBonds` decay also runs only when another deed is credited (`SocialDirector.java:640-652`).

  **Mini-plan.** Track the last counted owner-hit tick on the entity, gate `noteOwnerHit` with `BondRules.ownerHitCounts(true, getTarget() != null, delta)`, charge `awardedToday` in `hurtByOwner`, and apply day decay before bond/teammate tier reads and persist when changed. Audit F08, F12.

  **Done when.** GameTests show hits during a mob fight and hits inside the 30-second cooldown leave the bond unchanged, daily hits respect the cap, and reading a saved ledger/teammate bond after idle game days returns the decayed tier without another deed.

- [ ] **478. Fix social text matching and memory fact hygiene.**

  **Evidence and entry points.** `SpeechCue.matches` and `BannedTopics.banned` use `String.contains` (`engine/src/main/java/dev/friendai/features/social/SpeechCue.java:50-57`, `BannedTopics.java:56-66`) despite whole-word intent: `"they are"` matches greeting `"hey"`, `"hi!"` misses `"hi "`, and `"завтрак"`/`"долго"`/`"studied"` are banned on `"рак"`/`"долг"`/`"died"`. `CompanionEntity.rememberRejection` passes `level().getGameTime()` ticks as the millisecond `createdAt` (`CompanionEntity.java:1480-1494`), while `MemoryAudit` computes age in milliseconds (`MemoryAudit.java:186,235-263`). `SocialDirector.nextFact` scans `journal.recent(6)` although `HappeningJournal.MAX_ENTRIES = 12` (`SocialDirector.java:424`, `HappeningJournal.java:12,28-48`). `ARCHITECTURE.md:691-695` and `MemoryRecord` Javadoc still describe format 6/5 while `MemoryRecord.FORMAT_VERSION = 7` (`MemoryRecord.java:13-41`).

  **Mini-plan.** Use Unicode letter-boundary matching for cues and banned terms with standalone greeting forms; use wall-clock milliseconds for rejection facts; scan all 12 journal entries; update persistence docs/Javadoc to format 7. Add regression tests for the quoted words, rejection age, seven-entry journal, and docs. Audit F13, F14, F15, F29.

  **Done when.** `SpeechCueTest`/`BannedTopicsTest` cover the substring traps and `"hi!"`; a rejection fact's age matches its creation time; an older seventh happening is announced after the newest six; docs and Javadoc state format 7.

- [ ] **479. Keep persona tone under disabled memory and honor quiet mode in fallbacks.**

  **Evidence and entry points.** `CompanionSessions.MemorySource.describe` returns `""` when `!config.memory.enabled` before computing continuity and the `InteractionStyle`/`BondPrompt` social block (`src/main/java/dev/friendai/server/agent/CompanionSessions.java:1561-1597`). `CompanionBrain.answerIdleGoal` emits `friendai.companion.goal_blocked` whenever the model is silent on a `GoalTick` without `canSpeakThisTurn()` or `rememberSpoken`/a stable dedupe key (`engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:2709-2719`), so `set_companion_chatter enabled=false` still produces chat and the line can repeat.

  **Mini-plan.** Build continuity and the style/bond/mood block regardless of `config.memory.enabled` (keep the existing memory-specific guards), ideally in a stable prompt section; gate `answerIdleGoal` on `canSpeakThisTurn()` and remember/dedupe its line. Add tests with memory off and with quiet routine speech. Audit F16, F21.

  **Done when.** A memory-disabled prompt still carries the owner's interaction style and bond/mood line; a silent `GoalTick` with quiet mode emits no automatic chat fallback and does not repeat across nudges.

- [ ] **480. Fix reply guard, repeat detection, clarification punctuation and unheard-reply recording.**

  **Evidence and entry points.** `ReplyGuard` defines `PAREN_TRIPLE`, `CONTEXT_TRIPLE`, `XYZ_TRIPLE` and `LABEL_TRIPLE` but `filterDetailed` never uses them and `coordinatesAllowed` is unused (`engine/src/main/java/dev/friendai/agent/turn/ReplyGuard.java:19-33,123-176`); `ReplyGuardTest.java:58-93` asserts coordinates pass with `coordinatesAllowed=false`, while `ARCHITECTURE.md:280` promises no unasked coordinates. `SpeechRepeat.repeats` uses `shared >= 0.5 * now.size()` with no number distinction (`SpeechRepeat.java:273-284`), so `"three cutlets"` after `"three apples"` or `"12 stone"` after `"64 stone"` is silenced as a repeat. `rememberClarification` recognizes only ASCII `?` (`CompanionBrain.java:2124`), so a Chinese `？` is forgotten and clears pending questions. `OwnerPresentSpeaker` drops delivery while the owner is offline, but `deliverTurnReply` still calls `rememberSpoken`/`onReply`/marks delivered (`OwnerPresentSpeaker.java:21-47`, `CompanionBrain.java:2438-2444`).

  **Mini-plan.** Either wire structured coordinate filtering when disallowed or delete the regexes and align tests/docs; make `SpeechRepeat` symmetric and number-aware; accept `?`/`？` after trimming quotes; report suppressed delivery from the speaker/observer path so unheard lines are not remembered. Audit F17-F20.

  **Done when.** Unit tests cover coordinate shapes with and without permission, changed-object/count outcomes, a Chinese question plus short follow-up, and an offline-owner reply that is not recorded as delivered; `ReplyGuardTest` and `ARCHITECTURE.md` agree.

- [ ] **481. Make idle gestures real and keep mood calm while following.**

  **Evidence and entry points.** `set_idle_behavior` advertises `idle_gestures` and replies `"idle gestures: on"` (`src/main/java/dev/friendai/features/interaction/minecraft/tool/BodyTools.java:192-213`), but `CompanionBody.idleGestures` (`CompanionBody.java:40,93-99`) is never read by `CompanionBody.tick` (`:119-137`). `CompanionEntity.updateMood` sets `work = executionCoordinator().current().isPresent()` (`CompanionEntity.java:1312-1318`) although `idle()` treats `FollowTask` as idle (`:852-861`) and `startDefault()` runs `new FollowTask(true)` as a default activity (`ExecutionCoordinator.java:2481-2513`, `currentIsDefaultActivity` at `:671-673`); idle following therefore reports `FOCUSED`.

  **Mini-plan.** Either implement bounded occasional idle gestures (reusing `facing().lookAt`/look cooldown, allocation-free per tick) or remove the option and its confirmation; compute mood `work` excluding `currentIsDefaultActivity()`. Audit F22, F23.

  **Done when.** A test pins the chosen gesture behavior (real gesture or removed option); an idle following companion reports `CALM` instead of `FOCUSED`.

- [ ] **482. Stop the owner-gift retry and displeasure loop.**

  **Evidence and entry points.** `CompanionEntity.collectOwnerThrows` runs every 10 ticks and starts `CollectOwnerGiftTask` whenever an owner drop is near and the body is idle (`CompanionEntity.java:634-636,1825-1851`). The task fails immediately with a full inventory or after `200` ticks when unreachable, leaving the drop in place (`src/main/java/dev/friendai/features/inventory/minecraft/task/CollectOwnerGiftTask.java:56-113`); `ExecutionCoordinator.completeActive` calls `noteTaskOutcome(false)` for the failed quiet errand (`ExecutionCoordinator.java:1641-1653`), pulsing `DISPLEASED`.

  **Mini-plan.** Remember failed drop ids with a tick cooldown (skip while inventory has no room), do not pulse displeasure for this quiet autonomous errand, and bound retries until the drop changes or disappears. Audit F09.

  **Done when.** A GameTest with a full bag or unreachable drop makes one attempt per cooldown/change instead of every 10 ticks and keeps the mood stable.

- [ ] **483. Honor Google TTS language and make sentence playback continuous.**

  **Evidence and entry points.** `VoiceLanguages.ttsLanguage` returns `""` for every non-Yandex provider (`engine/src/main/java/dev/friendai/features/speech/VoiceLanguages.java:55-64`), so `GoogleTtsProtocol` sends `"en-US"` (`GoogleTtsProtocol.java:20-27`) and `SpeechRuntime.resolve` accepts all seven multi-language Google voices (`TtsPresets.java:53-73`, `SpeechRuntime.java:937-969`); `VoiceVariation.selectVoice` rotates slots into `de-DE`/`fr-FR`/`es-ES`/`pt-BR`/`zh-CN`. Separately `SpeechRuntime.drain` plays one chunk at a time, blocking on `synthesis.join()` then `OUTPUT.play` (`SpeechRuntime.java:566-583,662`), and `SpeechPlayback` opens/closes a `SourceDataLine` per clip (`SpeechPlayback.java:105-150`), creating dead air between sentences.

  **Mini-plan.** Map configured/game language for Google and filter compatible voices by language; prefetch the next queued chunk while the current clip plays (bounded lookahead, cancelled with the same generation/permit), keep the line open for consecutive chunks and/or coalesce buffered sentences. Add language/rotation tests and a timing check. Audit F05, F11.

  **Done when.** A configured Google language reaches the request and rotation stays within one language; a multi-sentence reply has no synthesis/device round trip between sentences and still stops promptly via `stop`.

- [ ] **484. Fix voice presence details and hearing-radius documentation.**

  **Evidence and entry points.** `SpeechRuntime.markSpeaking` adds every companion in the queue and releases them only when the whole queue drains (`src/client/java/dev/friendai/client/tts/SpeechRuntime.java:539-549,604-618`), so A's microphone badge stays lit while B speaks. `SpeechRuntime.tick` stops a plan when the companion entity is missing/dead even when `plan.spatial()` is false (`:516-529`, created at `:479-496,967-968`). All READMEs say the default hearing radius is 32 blocks (`README.md:198`, `README.*.md:141`) while `ServerConfig.java:168` defaults to 64 and clamps 4..64; `MANUAL_CHECKLIST.md:231` tests no reply at 40 blocks.

  **Mini-plan.** Track the currently playing companion and end the previous mark when another companion's chunk starts; guard the entity-presence stop with `plan.spatial()` while keeping the badge id; update READMEs and the manual checklist to 64 (or change the intended default and every test/doc together). Audit F27, F28, F30.

  **Done when.** A→B speech ends A's mark when B starts; centered non-spatial speech survives a missing/dead body; docs and checklist match the configured default.

- [ ] **485. Derive armor tier from worn gear instead of total armor points.**

  **Evidence and entry points.** `AutonomyFactsBuilder` counts non-empty armor slots and compares `companion.getArmorValue()` against `IRON_ARMOR_POINTS = 11` and `DIAMOND_ARMOR_POINTS = 14` (`src/main/java/dev/friendai/server/agent/AutonomyFactsBuilder.java:51-53,135-148`). Full gold (11) or chainmail (12) reports `IRON`; diamond chestplate + iron leggings + boots (8+5+2=15) reports `DIAMOND`. `NeedsAssessor`/`ProgressionLadder` (`NeedsAssessor.java:58-69,110-125`, `ProgressionLadder.java:145-173`) then skip needed armor upgrades.

  **Mini-plan.** Derive each piece's tier from the item's material/attributes (data components where applicable) and count pieces meeting the required tier; add a unit test over gold, chain and mixed diamond/iron sets. Audit F24.

  **Done when.** Gold/chain sets no longer satisfy `IRON` and mixed sets no longer satisfy `DIAMOND`; existing iron/diamond full sets keep their tier.

- [ ] **486. Remove repeated perception and idle scan costs.**

  **Evidence and entry points.** `CompanionEntity.tick` calls `collectExperienceOrbs()` every server tick (`CompanionEntity.java:620`), which runs an `~17³` `getEntitiesOfClass(ExperienceOrb.class, ...)` query and allocates a list (`:339-369`). `PerceptionContext` defaults `teammates` to a fresh `TeammateSource.managers()` (`src/main/java/dev/friendai/server/agent/perception/PerceptionContext.java:11-20`), and `CompanionSessions.java:236`/`SnapshotBuilder.java:151` create a new context per call; because `Caching` has identity equality, `PerceptionBuilder.DetailedCache` and the 20-tick teammate cache never hit (`PerceptionBuilder.java:54-94`, `TeammateSource.java:129-151`). At night `tickAutomaticBedRest` runs `SleepTask.findNearbyBeds` every 100 ticks (`CompanionEntity.java:649-669`), which loops the −16..16 cube with sphere check and `hasChunkAt`/`getBlockState` (~17,000 checks, `SleepTask.java:172-215`).

  **Mini-plan.** Throttle the orb query (5–10 ticks or a cheaper presence trigger), share one teammate source/context per runtime (or make context equality ignore the source), and bound the bed search's vertical span/search budget. Audit F10, F25, F26.

  **Done when.** An orb is still absorbed within the throttled interval; same-tick detailed builds and repeated teammate reads hit their caches; automatic bed rest still finds a bed within a bounded per-tick budget.

- [ ] **487. Replace canned companion replies with live model-authored dialogue.**

  **Evidence and entry points.** Many companion-spoken lines are fixed translation keys or English template strings rather than model output: `CompanionBrain` speaks `friendai.agent.plan_queued` after a silent planning response (`engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:2376-2392`), `friendai.companion.goal_blocked` (`:2709-2719`), `friendai.companion.recovery_blocked` (`:2741-2762`), `friendai.agent.step_limit` (`:2818-2824`), provider errors through `ErrorMessages.forUser` (`:2172-2178`, `:2812-2816`), and `plannerFailureLine` from `PlanFailure.ownerMessage` (`:1646`). `FreeTimeDriver` sends `friendai.freetime.idle_start`, `wishRefusal` and the away summary (`src/main/java/dev/friendai/server/agent/FreeTimeDriver.java:830-834,1229-1231,1412-1414`) with fixed blocker lines in `FreeTimeText.shiftFailureMessage` (`engine/src/main/java/dev/friendai/agent/autonomy/FreeTimeText.java:51-77`); `RoutineDriver` sends `friendai.routine.*` lines (`src/main/java/dev/friendai/server/agent/RoutineDriver.java:192-197,420-456`); `ServerCoordination`/`TeamOrdersHandler` send `friendai.team.*` template lines (`ServerCoordination.java:578,891,1068,1093,1556`, `TeamOrdersHandler.java:76-92`); `SocialDirector`/`TopicBank` contain canned opener pools and fixed English fact strings such as `"I see a <mob> very close to me."` (`SocialDirector.java:461-473`). `CompanionSpeaker.say(UserMessage)` is chat-only today (`CompanionSpeaker.java:382-394`), so these canned lines are also unheard in TTS. This contradicts the speech rules (`DefaultSections.java:11-27`) that the companion is a person, not a status screen.

  **Mini-plan.** Inventory every companion-spoken path and classify it: (a) conversational lines (acknowledgements, blockers, errors, free-time/routine/team reports, social openers/facts) must become live model turns whose prompt carries concrete grounded facts through the existing `BrainEvent`/`SocialOpening`/`WorldNotice` and `PromptBuilder` path, with persona, mood, bond and language; (b) non-dialogue UI/command/menu/log text stays translated UI and is never spoken as the companion. When a tool/plan call leaves the model silent, allow one natural acknowledgement from the model with the actual receipt instead of printing `plan_queued`; batch/coalesce events and reuse existing cadence/quiet/audience policies so this adds no per-tick or per-event provider spam. When no model answer is possible (provider down, quota, quiet/offline), stay silent and keep the blockers/facts in the queue, menu and logs (rule 13) rather than substituting a fixed spoken line. Keep old translation keys until a deliberate compatibility cleanup; live replies follow the learned companion language while UI keys keep `LangFilesTest` green.

  **Done when.** A scripted scenario matrix (queued plan, impossible plan/blocker, goal nudge, step limit, provider failure, free-time start/refusal/shift report, routine done/failed, team start/assignment request/reply, social opener/danger) shows every companion-spoken line is model-authored from passed facts or the companion stays silent with diagnostics in menu/log; no `UserMessage.of(...)`/fixed English template reaches the companion speech path for conversational lines; TTS receives the live lines through the normal speech view; quiet/audience/guard invariants and prompt goldens pass; provider calls per event remain bounded and no line repeats on unchanged facts.
