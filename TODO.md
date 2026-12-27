# TODO

Work items to implement later, newest at the bottom. Pick one by its number ("do task 2"). Open work lives in this file; finished items stay ticked `[x]` until an explicit clearing removes them, so `grep -nE '^\s*- \[[ ~]\]' TODO.md` lists what is still to do.

**Numbers are stable.** Never renumber an existing item and never reuse a number, finished or open: a number said out loud in a session must keep pointing at the same work. A closed item keeps its line and its number until the list is cleared; clearing retires the range in the header. Sub-items keep theirs (`2.3`).

**Retired numbers.** Numbers up to and including 819 are reserved and never reused; a cleared item's number resolves through git history, and a surviving open or claimed item keeps its number.

**Choose whole items, not slices.** Asked to pick work, take a top-level item with its own number (`17`), never a sub-item (`17.1`): a sub-item is one slice of its parent and is done as part of it. An explicitly named sub-item ("do 17.1") is an order and is the one exception. The full rule is in `AGENTS.md`, "Working from TODO.md".

**An item is claimed before it is worked on.** `- [~]` instead of `- [ ]` means a session has taken it. That marker alone is the claim: do not add a session name, a timestamp or an `**In progress**` line under the item. The marker stays uncommitted while the task runs and is committed only when the whole task is done, together with its files — never as a separate claim commit, so in a shared checkout the uncommitted `[~]` is what the other session sees. Do not start a claimed item. Finish: tick `[x]` and leave the line in place until the list is cleared. Stop: restore `[ ]` and say why in the final message. A `[~]` older than 24 hours with no active session may be taken over. The full rule is in `AGENTS.md`, "Working from TODO.md".

## Items

- [x] **802. Stop no-op Explore successes from burning the obtain_item step budget.**
  **Priority:** P1. **Depends on:** none (recurrence of closed item 683's loop).
  **Problem and observable result.** In `Test Mod` save `Новый мир` session `session-195457-74d727.jsonl` (boot 74d727, 0.389.0), Embermarch's `obtain_item` for 48 cobblestone (execution 2) ran 32 `explore` spans, 31 of them ending in 2 ticks with `viewpoints=0; time=2/2400 ticks (2398 left); travel=0/128 blocks; ... found minecraft:stone by confirmed evidence` (seq 384-533); each was credited `outcome.check ... child_effect_verified` with no `inventory.delta`, until seq 534 failed `gave up after 40 steps; have 1 of 48 minecraft:cobblestone`, seq 535 `team outcome: failed, 0/0 verified, blocked` and seq 536 `team assignment refused: no_eligible_worker`. `ObtainTask` sets `settledVisitPresent = true` for any Explore success (`ObtainTask.java:523-528`), `StepVerification.progressed(Explore)` accepts `effect.verified()` (`StepVerification.java:87-102`), so the success path increments `stepsRun` and clears blockers (`ObtainTask.java:623-635`) while the planner keeps choosing the same Explore because `ResourceSearchDriver.finishOnEvidence` (`ResourceSearchDriver.java:815-827`) returns success from already-known observations without exposing a source the next plan can mine.
  **Evidence and entry points.** Logs: `Test Mod` save `Новый мир` session seq 384-536. Code: `src/main/java/dev/friendai/features/acquisition/minecraft/task/ObtainTask.java:523-528,607-650`; `engine/src/main/java/dev/friendai/features/acquisition/StepVerification.java:87-102`; `src/main/java/dev/friendai/features/acquisition/minecraft/task/ResourceSearchDriver.java:815-827`.
  **Mini-plan.** Credit an Explore success only when evidence/product changed or when the confirmed target becomes a usable source for the next plan; add the unchanged-repeat guard (step key + evidence) to the Explore success path so a zero-effect Explore fails with a truthful blocker instead of consuming `maxSteps`.
  **Done when.** A unit/GameTest with visible stone and no mining step finishes in at most one Explore then a Mine/Fell step or a typed failure (baseline 31 identical 2-tick explores, fail at step 40), and existing `StepVerification`/`ObtainTask` tests stay green.

- [x] **803. Make cave-strategy resource searches use their budget instead of failing after one viewpoint.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** In `Новый мир` session `session-195457-74d727.jsonl`, Dusk's apple order (`execution 24`) had four failed explores, all `strategy=cave; radius=512 blocks; viewpoints=1; time=258-325/12000 ticks (11697-11742 left); travel=2-13/2048 blocks (2035-2046 left); excavation=0/128 blocks (128 left); why=search-exhausted cave inspection ended without confirmed evidence` (seq 2588, 2911, 2978, 3026), then failed at seq 3027 `can't reach minecraft:apple: search-exhausted on 2 consecutive attempts through minecraft:iron_ore, minecraft:deepslate_iron_ore`; Dusk carried one stone pickaxe crafted at seq 2553. `ResourceSearchDriver.caveScanning` ends the search after one 240-tick scan when `canFallBackToMining` is false (`ResourceSearchDriver.java:601-638,744-756`); for a deep target `MINE_DEEP` asks 160 pickaxe durability (`ExpeditionKitPolicy.java:25-26`) while one full stone pickaxe has 131, so the fallback cannot run and no second cave/frontier is tried.
  **Evidence and entry points.** Logs: `Test Mod` save `Новый мир` session seq 2588, 2911, 2978, 3026, 3027, 2553. Code: `src/main/java/dev/friendai/features/acquisition/minecraft/task/ResourceSearchDriver.java:601-638,744-756,829-847`; `engine/src/main/java/dev/friendai/features/knowledge/search/ExpeditionKitPolicy.java:25-26,244-246,259`.
  **Mini-plan.** When the cave strategy cannot fall back to mining, either inspect more cave viewpoints/frontiers within the travel/exploration budget or refuse/skip the cave leg up front with a typed "no suitable pickaxe for deep search" reason; surface the concrete cause in the failure summary.
  **Done when.** Same scenario baseline (4 failed searches, 1 viewpoint each, 258-325/12000 ticks) becomes either multiple inspected viewpoints or an immediate typed pickaxe/strategy refusal; `ResourceSearchDriver` tests cover both fallback-available and fallback-unavailable paths.

- [x] **804. Fix the rewritten free-time FOOD order that plans a stone pickaxe and iron-ore exploration for apples.**
  **Priority:** P1. **Depends on:** none (the cave-search half is item 803).
  **Problem and observable result.** In `Новый мир` session `session-195457-74d727.jsonl`, seq 2383 planner delivered `free_time_shift #7` (FOOD) with `get_food count=4`; the gate rewrote it to `obtain_item minecraft:apple count=4 explore=true` (seq 2385-2388). `execution 24` then ran 40 steps / 2374 active ticks (seq 2388-3027): `obtain minecraft:apple: pick up 3 × minecraft:cobblestone (step 3)` (seq 2523), `craft: success crafted 1 minecraft:stone_pickaxe` (seq 2538/2553), `obtain minecraft:apple: explore down to Y 16 for minecraft:deepslate_iron_ore (step 6)` (seq 2788), `resource.decision` `missing` alternating between `1 × minecraft:apple` and `3/2/1 × minecraft:cobblestone` (seq 2390, 2488, 2536, 2786, 2946), ending `can't reach minecraft:apple: search-exhausted on 2 consecutive attempts through minecraft:iron_ore, minecraft:deepslate_iron_ore` (seq 3030). `MineProvider` computes explore depth with `OreDepths.depthFor(item)` (the target item, not `source.depthY()`/`source.block()`) at `ObtainPlanner.java:1365`, and the gate accepts the rewritten candidate on `feasible(plan)` only. Which source/recipe mapping added the iron-ore leg was not confirmed from the logs; `DropIndex` (`DropIndex.java:350-377`) and `ObtainPlanner` providers are the next places to inspect.
  **Evidence and entry points.** Logs: `Test Mod` save `Новый мир` session seq 2383-2388, 2390, 2523, 2538, 2553, 2788, 2946, 3027, 3030. Code: `src/main/java/dev/friendai/server/agent/FreeTimePlanGate.java:184-205,250-274,319-321`; `engine/src/main/java/dev/friendai/features/acquisition/ObtainPlanner.java:600-648,1365-1371`; `src/main/java/dev/friendai/features/acquisition/minecraft/search/DropIndex.java:350-377`.
  **Mini-plan.** Reproduce `ObtainPlanner.plan("minecraft:apple", 4, ...)` with the real `DropIndex`/`RecipeIndex` and fix the bad source/chain so an apple order never asks for a pickaxe or iron ore; use `source.depthY()` in `MineProvider`; in `rewriteGetFoodToSearch`, keep candidates whose plan stays in food sources and verify/cap the rewritten plan.
  **Done when.** A planner/GameTest shows `obtain_item minecraft:apple` plans no pickaxe/iron-ore step, and the FOOD free-time scenario either obtains food in a short plan or refuses with `no-food-source`; baseline 2374 active ticks / 40 steps / failed shift is compared.

- [x] **805. Continue mining past a walk-failed target instead of failing with candidates left.**
  **Priority:** P2. **Depends on:** none (item 457 covered an earlier form).
  **Problem and observable result.** In `Новый мир` session `session-195457-74d727.jsonl`, task 44 `mine_blocks` (Ring) failed at seq 4199 `mined 1 of 6, the resource cannot be reached safely (the walk to the block failed; 8 candidate(s) left; 2 refused)` and server `latest.log:296` / seq 4195 warned `Mining stopped for Ring: friendai.mining.unreachable (diagnostic=walk-failed, target=-345 69 -794, candidates=8, broken=5/128, ticks=440/6000, budget=none)`. Session diagnostics seq 4136 and 4164 both logged `diagnostic=walk-failed, target=none, excludedTargets=1, excludedStances=8 -> 16, candidates=8` (same `target=none` at seq 910, 1890, 2350, 2381, 3192). The executor-failure branch adds only a non-null `walkingTarget` to `excludedTargets` and logs `target`, which is null there (`MiningSession.java:758-789`), then `retryPlan` fails at `noProgressPlans >= 3` (`:1457-1458`) with candidates still available.
  **Evidence and entry points.** Logs: `Test Mod` save `Новый мир` session seq 4136, 4164, 4195, 4199; `latest.log:296`. Code: `src/main/java/dev/friendai/features/mining/minecraft/mining/MiningSession.java:758-789,1431-1460`.
  **Mini-plan.** On a walk-failed executor state, exclude the concrete target/stance the failed plan aimed at (from the active plan/targets, not only `walkingTarget`) and log that position; retry another candidate or stop with the typed unreachable reason naming the attempted target.
  **Done when.** A test where candidate 1's walk fails and candidate 2 is reachable mines candidate 2; in the all-blocked scenario the diagnostic names the attempted coordinate and `excludedTargets` grows across retries, while existing mining tests stay green.

- [x] **806. Treat a zero-pickup success as a failed pickup in obtain_item.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** In `Новый мир` session `session-195457-74d727.jsonl`, Dusk's `obtain_item minecraft:stone_axe` (`execution 5`, seq 925-946) selected `pickup` for 1 cobblestone: `waiting_drop collected=0 drops=1 aimed=1 delayed=0 first=-346, 60, -803` (seq 932), then `pickup_round collected=0 left=0 observed=0` (seq 933), `pickup: success picked up 0 items` (seq 934), repeated at seq 940-942, `child_effect_unchanged` (seq 943), then seq 944 `task.finish obtain_item: failed` `repeat of pick up 1 × minecraft:cobblestone changed nothing; have 0 of 1 minecraft:stone_axe` and seq 946 `queue.block`. `PickupItemsTask.tick` returns SUCCESS when `left == 0` even with `collected() == 0` (`PickupItemsTask.java:72-87`), so the parent charges two 9-tick no-op attempts and aborts instead of replanning to mine cobblestone.
  **Evidence and entry points.** Logs: `Test Mod` save `Новый мир` session seq 926-946, 2203. Code: `src/main/java/dev/friendai/features/inventory/minecraft/task/PickupItemsTask.java:72-87`; `src/main/java/dev/friendai/features/acquisition/minecraft/task/ObtainTask.java:633-649`.
  **Mini-plan.** Treat a pickup round that collected 0 of the promised item as a failed/no-yield attempt (exclude or re-scan the vanished drop) so the planner picks another source; do not return SUCCESS for `collected == 0` on a selected pick-up step.
  **Done when.** A test reproduces seq 926-946: the first empty pickup is charged as failed and the next plan mines the cobblestone; a drop that disappears between waiting and collection is covered.

- [x] **807. Reject free-time planner plans whose craft steps exceed the carried ingredients.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** In `Новый мир` session `session-195457-74d727.jsonl`, free-time shift #1 (Embermarch) delivered a validated plan (seq 1893) and failed at its first step: `craft.decision ingredients_missing item=minecraft:stick count=6 have=2 missing=1 × #minecraft:planks` (seq 1899), `task.finish craft_item: failed` 3 ms later (seq 1901), `shift ended: failed: can't craft 6 minecraft:stick; missing: 1 × #minecraft:planks` (seq 1904). Second case seq 2175-2180: `crafted 4 minecraft:stick` and `crafted 1 minecraft:stone_pickaxe`, then `craft_item: can't craft 1 minecraft:stone_axe; missing: 3 × #minecraft:planks` (also `placed a crafting table at -350 70 -788 and left it there for now`). `FreeTimePlanGate.review` only inspects `OBTAIN_TOOLS`/`get_food` nodes and skips craft steps (`FreeTimePlanGate.java:159-243`, `:186-188`); nothing simulates craft arithmetic before admission.
  **Evidence and entry points.** Logs: `Test Mod` save `Новый мир` session seq 1893, 1898-1904, 2155, 2175-2180. Code: `src/main/java/dev/friendai/server/agent/FreeTimePlanGate.java:159-243`; `engine/src/main/java/dev/friendai/agent/plan/PlannerPrompt.java:23`.
  **Mini-plan.** Simulate planned craft/smelt steps against the carried inventory in the free-time admission path (bounded preflight in `FreeTimePlanGate`), and repair or refuse a plan whose craft step lacks ingredients with no earlier obtain step; keep live replanning when the world changes.
  **Done when.** A `FreeTimePlanGate` unit test rejects/repairs `craft_item stick ×6` with 2 sticks and no planks before queueing, and both logged scenarios no longer end a shift with `ingredients_missing` after a validated plan.

- [x] **808. Skip free-time planner calls and failed shifts when the queue already holds the work.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** In `Новый мир` session `session-195457-74d727.jsonl`, Dusk's `free_time_shift #2` and `#6` each reached the planner before the duplicate check: seq 2208 `durationMs=27148`, `outputTokens=4525`, immediately seq 2209 `shift ended: failed: the queue already holds this work`, seq 2210 `planner fallback free_time_shift #2 refused`; seq 2289 `durationMs=10598`, `outputTokens=1760`, seq 2290 the same failure, seq 2291 refused. The refusal check runs only after the planner answer arrives (`ShiftPlanRequester.java:280-297`).
  **Evidence and entry points.** Logs: `Test Mod` save `Новый мир` session seq 2208-2210, 2289-2291. Code: `src/main/java/dev/friendai/server/agent/ShiftPlanRequester.java:280-297`.
  **Mini-plan.** Run the duplicate-work/queue-overlap check before requesting a planner consultation for a free-time shift; end or skip the shift quietly without spending the planner call or counting a failure.
  **Done when.** Replayed session: two duplicate free-time requests make 0 planner calls and 0 failed shifts (baseline 2 calls, 37.7 s, 6285 output tokens, 2 failed shifts); a non-duplicate request still consults the planner.

- [x] **809. Make queue_add goal-link refusals specific and actionable.**
  **Priority:** P3. **Depends on:** none.
  **Problem and observable result.** In `Новый мир` session `session-195457-74d727.jsonl`, `queue_add` failed four times across three companions: seq 156-157 Ring sent a paraphrased goal with `goal_id: 1` and got `Invalid plan: use the exact objective of the selected goal`; seq 627-628 Dusk, seq 766-767 Embermarch and seq 2273-2274 Ring got `Invalid plan: the requested goal is unavailable or already has a plan`. Each refusal caused another LLM round trip; the message does not say whether the goal is missing, inactive, complete, owned by another companion or already linked to a live plan, nor what the stored objective text is. `goalForPlan` conflates the reasons at `CompanionSessions.java:1348-1350`; `QueueTools.java:590-593` echoes them without goal text or plan id.
  **Evidence and entry points.** Logs: `Test Mod` save `Новый мир` session seq 156-157, 627-628, 766-767, 2273-2274. Code: `src/main/java/dev/friendai/server/agent/CompanionSessions.java:1325-1350`; `src/main/java/dev/friendai/server/execution/tools/QueueTools.java:590-593`.
  **Mini-plan.** Have `goalForPlan` return a typed reason (not found / not active / already has live plan on companion X) and include the stored objective text, plan id and `queue_show`/`queue_edit` hint in the refusal.
  **Done when.** Unit tests pin distinct refusal messages; a call with wrong goal text receives the exact stored objective, and a goal with a live plan names that plan.

- [x] **810. Fix the start_shared_objective branch schema, its opaque refusal and the verified/requested report.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** In `Новый мир` session `session-195457-74d727.jsonl`, Ring called `start_shared_objective` three times: seq 2835-2836 (JSON-string arguments) got `that objective could not be started: it is malformed, already running, or a branch names an unavailable teammate`; seq 2865-2866 (JSON-object arguments) got `Invalid arguments ... 'branches[0].arguments' must be a string; ... 'branches[7].arguments' must be a string; …`; seq 2923-2924 (strings, all branches `worker:"Dusk"`) got the same opaque refusal. `branchSchema()` declares `arguments` as a string described as "a JSON object" while the parser accepts object or string (`ServerCoordination.java:2701-2715`), and the schema omits `requested` and `prerequisite` that the parser reads (`CoordinationTools.java:449-463`). Team outcomes then read seq 242 `team outcome: success, 1/0 verified` and seq 535 `team outcome: failed, 0/0 verified, blocked` because branch `requested` defaults to 0 and the log always formats `verified/requested` (`TeamLogEvents.java:136-154`; `TeamObjective.java:44-50`).
  **Evidence and entry points.** Logs: `Test Mod` save `Новый мир` session seq 242, 535, 2835-2836, 2865-2866, 2923-2924. Code: `src/main/java/dev/friendai/features/coordination/minecraft/tool/CoordinationTools.java:166-176,449-463`; `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:2586-2656,2660-2720`; `engine/src/main/java/dev/friendai/agent/coordination/TeamLogEvents.java:136-154`; `engine/src/main/java/dev/friendai/agent/coordination/TeamObjective.java:44-50`.
  **Mini-plan.** Allow `arguments` as object or JSON string in the schema (or correct the description to "JSON-encoded string") and add `requested`/`prerequisite` to `branchSchema`; return the specific parse/admission cause from `startSharedObjectiveFromTool`; omit the ratio when `requested == 0` or derive it from the branch `arguments` count.
  **Done when.** Unit tests cover object and string arguments, distinct refusal messages for each cause, and rendered outcome text; a replayed 8-branch call reports the concrete cause or starts.

- [x] **811. Let teammate item requests and assignments preempt autonomous work or name the blocker.**
  **Priority:** P3. **Depends on:** none (item 789 covered owner-authorized `share_items`).
  **Problem and observable result.** In `Новый мир` session `session-195457-74d727.jsonl`, three `request_team_item` calls were refused in one chain: seq 3942-3944 Embermarch asks Ring for 2 oak_log (`team.handoff refused ... refuse_donor_busy`, Ring held a queued `drop_items` job from seq 3861 not yet activated); seq 3953-3955 asks Dusk (running autonomous free-time plan 3, task 18 from seq 3147); seq 3990-3992 Ring asks Dusk for 13 stone; seq 2939-2940 `assign_task` to Dusk was refused `Dusk is busy` during the same autonomous plan. `requestTeamItem` sets `donorBusy = !canShareNow(donor) || donor.executionCoordinator().hasWork()` and refuses (`ServerCoordination.java:298-300,315-326`); only `shareBetween` calls `preemptAutonomousWork` (`:357-365,443-457`), and `TeamResourceRequest.decide` returns `REFUSE_DONOR_BUSY` without naming the task.
  **Evidence and entry points.** Logs: `Test Mod` save `Новый мир` session seq 2939-2940, 3860-3861, 3942-3944, 3953-3955, 3990-3992. Code: `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:298-300,315-326,357-365,443-457`; `engine/src/main/java/dev/friendai/agent/coordination/TeamResourceRequest.java:37-49`.
  **Mini-plan.** Let `request_team_item` (and owner-leader `assign_task`) preempt the donor's autonomous free-time plan/shift like `share_items` does while keeping owner-ordered work protected, or name the donor's active task/plan and a retry hint in the refusal; do not count a pending unactivated queue job as busy for a short handoff.
  **Done when.** A GameTest/unit with a donor on a free-time plan: a teammate request either starts a handoff or is refused with the blocking task named, and owner-ordered donor work stays protected.

- [x] **812. Tighten planner reply bounds further after the compact prompt still produced a 6457-token reply.**
  **Priority:** P2. **Depends on:** none (follow-up to item 799).
  **Problem and observable result.** In `Новый мир` session `session-195457-74d727.jsonl` (0.389.0, after the compact-prompt change in `PlannerPrompt.java:13`), 13 planner consultations over 16 minutes produced 12 validated replies and 1 `timeout-warning` at 30000 ms (seq 2579, answer 2600); validated durations ran 4.9-35.5 s, max seq 2600 `durationMs=35463`, `outputTokens=6457` (seq 2208 27148 ms / 4525 tokens; seq 2219 18655 ms / 3016 tokens); total validated planner wall time ~160.5 s (plus 30 s timeout), 26828 output tokens, mean ~2236 per reply. The prompt asks for under 2000 tokens and one bounded stage (`PlannerPrompt.java:11-13,23`).
  **Evidence and entry points.** Logs: `Test Mod` save `Новый мир` session `planner.attempt` records seq 1000, 1893, 2121, 2155, 2208, 2219, 2289, 2383, 2579, 2600, 3010, 3142, 3450. Code: `engine/src/main/java/dev/friendai/agent/plan/PlannerPrompt.java:11-13,23`.
  **Mini-plan.** Enforce the reply bound at parse time (reject an oversized proposal with one bounded repair, or lower the planner output room), and tune the compact-stage instruction from this session's oversized replies; review prompt golden diffs as prompt diffs.
  **Done when.** Same scenario/session compared before/after: planner consultations over 30 s (baseline 1/13), max/mean validated output tokens (baseline 6457 / 2236) and planner wall time (baseline ~160.5 s over 13 calls); prompt golden tests updated with reviewed diffs.

- [x] **814. Check build-order coverage on each executable plan path.**
  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** A plan for a house with a roof and an entrance passes admission when the `then` branch builds the roof and the `else` branch builds the entrance. The interpreter runs only one arm. A plan with a build in one arm and a jump in the other also passes for a plain house order. Both cases were reproduced against the Java engine. Admission should refuse a plan when a successful path leaves required construction undone.
  **Evidence and entry points.** `GoalCoverage.checkPlan` and `checkStage` flatten the action tree before checking builds (`engine/src/main/java/dev/friendai/agent/goal/GoalCoverage.java:99-132,262-284,514-530`), while delivery checks already use `PlanPathWalk`. `engine/src/main/java/dev/friendai/execution/queue/PlanInterpreter.java:176-187` selects one arm. `src/main/java/dev/friendai/server/execution/tools/QueueTools.java:364-387,633` uses coverage for admission, and `src/main/java/dev/friendai/server/agent/PlannerFacade.java:521-541` uses it for previews.
  **Mini-plan.** Reuse the bounded plan-tree traversal where practical. Accumulate build parts along a sequence, credit only coverage shared by alternative paths, and account for loops that can exit before building. Use the same rule for orders and stages that claim a build. Keep the existing admission path for preparatory stages.
  **Done when.** `GoalCoverageTest` refuses the split roof and entrance case and the build-or-jump case, accepts two complete alternatives and common construction after a branch, and keeps the preparatory-stage coverage green. A planner admission test confirms the incomplete preview is refused before it can be approved.

- [x] **815. Detect duplicate acquisition across single-item and batch tools.**
  **Priority:** P2. **Depends on:** none. Related to item 808.
  **Problem and observable result.** A running `obtain_items` batch containing an apple conflicts with another identical batch, but an `obtain_item` for the same apple passes the duplicate check. Both outcomes were reproduced against the Java engine. The autonomy guard should treat these forms as overlapping work when they target the same item.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/autonomy/WorkConflict.java:70-85,163-200` filters by exact tool name before comparing the requested item sets. `src/main/java/dev/friendai/server/agent/FreeTimeDriver.java:1164-1190` applies this check to the companion's queue and other companions' queues.
  **Mini-plan.** Compare `obtain_item` and `obtain_items` as one acquisition family using the existing item-set overlap check. Keep existing target and site rules for other tools. Reuse the same check for local and cross-companion queues.
  **Done when.** `WorkConflictTest` detects an overlapping item in either direction and across companions, allows disjoint item sets and ignores terminal jobs. Existing same-tool and site comparisons pass.

- [x] **816. Keep resource gathering from dismantling player and companion builds.**
  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** A companion that needs cobblestone or wood can treat matching blocks in the owner's house as potential resources, particularly when the house is outside a protected named place. A material request must leave the house intact and choose a safe source elsewhere or report why it cannot obtain the material. The risk is traced in code and the house scenario still needs reproduction in game.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/acquisition/minecraft/search/WorldScan.java:95-108` counts visible blocks that pass `MiningRefusal.check`, and `src/main/java/dev/friendai/features/mining/minecraft/task/MineBlocksTask.java:863-874` uses that check for candidates. `src/main/java/dev/friendai/world/block/MiningRefusal.java:57-96` checks server and named-place protection, tool and block safety. `src/main/java/dev/friendai/world/block/BlockBreaker.java:354-372` rechecks protection at execution. The existing `src/main/java/dev/friendai/features/placements/minecraft/PlacedService.java:50-76` records companion placements. `src/main/java/dev/friendai/features/acquisition/minecraft/task/CaveExitTask.java:358-366` has a local natural-ground heuristic, leaving general provenance for older player builds to be verified.
  **Mini-plan.** Reproduce ordinary acquisition next to a player-built cobblestone and log house outside named-place protection. Reuse existing place, placement and build-site evidence. Specify a conservative, bounded way to handle older or untracked builds, including cobblestone generators and real trees as valid sources. Apply the same resource-gathering rule during observation, target selection and just before a break, including felling and incidental route digging. Keep explicitly targeted demolition subject to existing protection rules and distinguish it from a generic material request.
  **Done when.** A focused acquisition GameTest requests cobblestone and logs with a house closer than valid sources. Every house block stays in place and the companion uses the valid sources. Repeat with the house as the only matching source and assert a truthful blocker with no house damage. Cover an untracked player-built house and a companion-recorded build, and keep the affected mining, felling and protection tests green.

- [x] **817. Let companions start casual conversation with the owner during work and free time.**
  **Priority:** P2. **Depends on:** none. Related to items 550, 551 and 813.
  **Problem and observable result.** Companions already start unprompted, model-phrased exchanges with a same-owner teammate during an active job, free time, the owner's absence or while the owner is offline (`SocialDirector.java:291-296,314-319,352-358`, `postLocalExchange` at `:419-469`), with a real question or short line and a bounded multi-turn reply (`TeammateConversations.java:14-24,65-121`, `CompanionBrain.java:1074-1084`). With the owner, an unprompted line only fires in a narrow idle window: no active job for the owner and free time off (`SocialDirector.java:304-305,352-359`), 10 s after work and about 2 min since the previous line on the FREE gap (`ConversationCadence.java:24-33,51-71`). Its subjects are limited to grounded owner facts, the eight fixed question intents in `TopicBank.java:32-42`, and a pre-written JokeBank story (`SocialDirector.java:676-708`) — so the companion never casually tells the owner a small observation, a useful tip about the current task or surroundings, a light joke in its own words, or a question while it is working or on a free-time shift. Desired observable result: during ordinary play a companion occasionally opens a short, in-character line to the owner in those same moments — a joke, a small grounded observation or useful piece of information, a short story, or a question — without turning into work, spam or diagnostics. The behavior is traced in code; the live feel and model phrasing across providers are not yet verified in game.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/social/SocialDirector.java:280-412` (per-owner owner-facing gates), `:419-469` (`postLocalExchange`), `:676-708` (`tellStoryIfEligible`), `:733-771` (`nextTopic`); `engine/src/main/java/dev/friendai/features/social/ConversationCadence.java:24-37,51-71,151-163`; `engine/src/main/java/dev/friendai/features/social/TopicBank.java:32-42`, `TopicCandidates.java`, `SocialTopics.java`, `OwnTopics.java`, `JokeBank.java`; `engine/src/main/java/dev/friendai/agent/turn/BrainEvent.java:489-525` (`SocialOpening`) and `:626-639` (`TeammateOpening`); `engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:1074-1084,1152-1180`; `engine/src/main/java/dev/friendai/agent/coordination/TeammateConversations.java:65-121`; `src/main/java/dev/friendai/server/agent/chat/ConversationFocusService.java:70-90,117-130` (focus opens only on accepted owner turns and delivered replies); `src/main/java/dev/friendai/server/agent/chat/ConversationRouter.java` (an answer to an unprompted owner-facing question has no pending-question or focus binding and falls back to crosshair/nearest selection); `engine/src/main/java/dev/friendai/infrastructure/config/ServerConfig.java:181` (`ambientSpeech`) and `SocialDirector.java:99-110` (`routineSpeech`); existing coverage in `src/gametest/java/dev/friendai/test/SocialOpeningTests.java`, `SocialBondTests.java` and `src/test/java/dev/friendai/server/agent/social/`. No open backlog item covers this; item 813 added crew dialogue and owner conversation focus, item 550 the story bank, item 551 activity offers.
  **Mini-plan.** Write a spec and plan first; extend the established SocialDirector/SocialOpening path and do not add a second scheduler, store, event log or turn loop.
  1. Add a pure owner-facing conversational policy beside `ConversationCadence`: closed line kinds (small observation, useful tip, light joke or story, question, casual remark), eligibility from scene, active job/free-time state, recent owner engagement and `InteractionStyle`, and cooldowns that allow an owner-facing line while working or during a free-time shift without exceeding the existing rate, quiet window after owner/work, combat/away safety gates or `ambientSpeech`/`routineSpeech` switches. Keep owner-facing and teammate openings on the one shared cadence so they do not double up.
  2. Let the model phrase every kind in its own words and the owner's language through the existing `BrainEvent.SocialOpening` event and prompt, choosing from pure intent descriptors (for example: a remark on the current biome, weather, time, health or what the companion is doing; a tip tied to the current tool, need or nearby verified feature; a playful line or a short bank story; one question). Ground useful facts only in already-verified context (perception snapshot, memory facts, happenings, task state, inventory, time/weather/biome); never invent places, events or shared experience. Keep words-only no-tool turns, `[silent]` refusal and rule 13 (no diagnostics in chat).
  3. Carry continuity for an unprompted owner-facing question: when the line is actually delivered, bind the pending question to that companion, owner and channel by reusing `PendingClarifications`/`ConversationFocusService` (or extending the existing adapter) rather than a new store, so a short answer reaches the asker and continues at most one bounded exchange like teammate dialogue; clear it on expiry, owner interruption, new order, stop/dismiss, dimension change or departure, and keep private voice and public chat audiences separate. Keep the existing topic ring and taste persisted through `SocialMemorySave`; do not change record schemas.
  4. Route new lines through the existing speaker and speech path with addressee metadata so they appear as normal companion dialogue (chat and voice as configured) without overlapping speech, and count them in the existing `SocialActivity` log window.
  5. Add tests: pure tests for the new policy and intents (eligibility, cooldowns, switches, grounded-only facts); `SocialDirector` unit tests and `SocialOpeningTests` GameTests for an owner-facing line while a job runs and during free time, a silent refusal, a question answered by the owner's short reply reaching the asker, and no duplicate owner and teammate lines; a `MANUAL_CHECKLIST.md` scenario for live feel and tone.
  **Done when.** In a scripted GameTest a companion with an active job and one with free time each post one model-phrased owner-facing line through the normal event and speech path, with no tools and no diagnostics, while ambient or routine speech off, combat, owner away and a fresh work report still suppress it; a companion's unprompted question followed by a short owner reply (chat and voice) reaches that companion and not a nearer sibling, expires cleanly and never leaks a private line into public chat; pure tests pin the policy bounds and grounded-only candidates; prompt goldens updated and reviewed as prompt diffs; `LangFilesTest` and the affected social, conversation and speech tests are green; the manual scenario and real-provider phrasing are checked and recorded in `MANUAL_CHECKLIST.md`.

- [x] **818. Let the owner and the leader make the crew follow the leader companion.**
  **Priority:** P2. **Depends on:** none. Related to items 789 and 813.
  **Problem and observable result.** Following currently targets only the owner: `FollowTask` resolves the followed body from `c.owner()` (`FollowTask.java:99,267`) and `follow_player` takes no target argument (`MovementTools.java:53-63`); the idle default also follows the owner (`DefaultActivityPolicy.shouldFollow`, `ExecutionCoordinator.startDefault` at `:2805-2835`), and crew formation only spaces siblings following that same player (`FollowTask.formationTarget` at `:297-360`, `CrewFormation.java`). Saying "everyone follow me", "everyone follow Ada" or "all of you follow the leader" goes through `TeamOrdersHandler.handle` ORDER (`TeamOrdersHandler.java:129-140`): `TeamWorkload.parse` (`TeamWorkload.java:92-120`) has no follow workload, so `handOffOrder` (`:236-263`) calls `ServerCoordination.forwardOwnerOrder` (`ServerCoordination.java:671-710`), which posts one `PlayerSaid` only to the coordinator (`speakerOf` at `:917-930`, the leader when it is in the crew). The siblings never hear it, and the leader's brain can only call `follow_player`, which follows the owner rather than the leader. An individual "follow Ada" has the same gap, and "follow the leader" or "follow him" resolves to nothing. The leader also cannot make siblings follow it: `tell_teammate` is crew talk only (`ServerCoordination.tellTeammate` at `:934+`, `TeammateConversations.java`), crew turns allow only `tell_teammate` and read tools (`CompanionBrain.java:73-91,3051-3058`), and `assign_task` (leader-only check at `ServerCoordination.java:1211-1225`) can only hand a queueable task whose follow tool still targets the owner. The leader itself exists as the roster primary (`CompanionManager.primaryId` at `:154-160`, `promote` at `:1115-1128`, `syncLeaderFlags` at `:283-292`; menu action `ControlTab.java:232-239`). Desired observable result: the owner can tell the crew or one companion to follow the leader (by name or as "the leader"/"follow me" for the owner), and every eligible follower actually trails that companion in formation while the leader keeps following the owner or doing its own work; the leader, when the owner has put it in charge, can tell nearby teammates to follow it and they really do; "follow me" and ordinary `follow_player` restore owner following; stop, dismiss, leader change, unload, dimension change and out-of-hearing targets are handled truthfully with no teleport, no wrong recipient and no chat diagnostics. The current behavior is traced in code; none of the follow-leader scenarios has been run in game.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/navigation/minecraft/task/FollowTask.java:99,267,297-360`; `src/main/java/dev/friendai/features/navigation/minecraft/tool/MovementTools.java:53-63`; `src/main/java/dev/friendai/features/navigation/minecraft/task/NavigationCheckpoints.java:14` and `src/main/java/dev/friendai/server/execution/persistence/TaskRestoreRegistry.java:47` (`follow` checkpoint); `engine/src/main/java/dev/friendai/agent/coordination/CrewFormation.java`; `engine/src/main/java/dev/friendai/agent/autonomy/DefaultActivityPolicy.java`; `src/main/java/dev/friendai/server/execution/ExecutionCoordinator.java:2805-2835`; `src/main/java/dev/friendai/entity/CompanionEntity.java:492-510` and `CompanionLifeData.java:25-36,126-133` (follow mode); `src/main/java/dev/friendai/entity/CompanionManager.java:154-160,283-292,1115-1128`; `engine/src/main/java/dev/friendai/agent/chat/TeamOrders.java`, `TeamWorkload.java:92-120`; `src/main/java/dev/friendai/server/agent/chat/TeamOrdersHandler.java:129-140,198-263`; `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:671-710,917-930,934+,1211-1225`; `src/main/java/dev/friendai/features/coordination/minecraft/tool/CoordinationTools.java:107-155,322-331,465+`; `engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:73-91,1074-1084,3051-3058`; client leader button `src/client/java/dev/friendai/client/ui/ControlTab.java:232-239`. Existing tests: `engine/src/test/java/dev/friendai/agent/chat/TeamOrdersTest.java`, `TeamWorkloadTest.java`, `engine/src/test/java/dev/friendai/agent/coordination/CrewFormationTest.java`, `src/test/java/dev/friendai/features/navigation/minecraft/tool/MovementToolsTest.java`, `NavigationCheckpointsTest.java`, and `src/gametest/java/dev/friendai/test/CompanionSiblingTests.java`. No open backlog item covers follow-leader; item 813 added crew conversation focus and item 789 let the leader free busy teammates for a handover.
  **Mini-plan.** Write a spec and plan first; extend `FollowTask`, the crew-order router and the existing leader coordination tools, with no second navigation system, queue, store or turn loop.
  1. Generalize the follow target. Let `FollowTask` follow either the owner or another same-owner companion identified by `CompanionId`, resolving the live body each tick and reusing the existing `MoveHelper` navigation, reach/regroup wait, `CrewFormation` slot spacing around the followed body, and follow checkpoint. Expose it as a queueable task/tool beside `follow_player` (for example `follow_companion` with an optional name defaulting to the roster leader, or a target on the existing follow tool), keeping `follow_player` as "follow the owner" and clearing any companion target. Include the target identity in the task checkpoint so restore and reload cannot silently turn it into owner-following. No teleport: normal pathing, collision and passage limits.
  2. Parse and dispatch the owner's crew follow order without a model hop. Add a small conservative multilingual grammar beside `TeamWorkload`/`TeamOrders` for "everyone follow <name>", "all of you follow the leader", focused "follow him/the leader/<name>" and the single-companion form, keeping questions, quoted mentions, ambiguous names and polite singular forms as clarifications. Resolve the target with the existing name and roster-leader rules: a named own companion, the roster primary for "the leader", the companion being addressed or the focus holder where applicable, and "me" = the owner (ordinary owner-following for all crew, which the current one-leader handoff does not deliver either). Assign the follow state to every in-earshot follower except the target, report the outcome through the existing localized acknowledgement, and treat it as a movement order like `follow_player`: it replaces the idle default walk, does not silently cancel unrelated queued owner work, and is cleared by `follow_player`, "follow me", `stay`, stop/all, dismiss or the follower's own new movement order.
  3. Let the leader order it too. Add one bounded leader action in the owner-authorized coordination tool family (same leader check, tool catalog/Team group, announcement hold and spoken message as `assign_task`) that tells one named teammate or every in-earshot teammate to follow the leader. It must be unavailable in crew-talk-only turns (`TeammateOpening`/`TeammateSaid`, where the prompt forbids accepting orders) and must work only for the owner's actual leader and same-owner siblings in range; a refusal names the missing companion, hearing or authority. Decide in the spec whether the leader needs an owner-granted prompt/order or may use it during its normal turns, and keep the line model-phrased with no fixed chat diagnostics.
  4. Bound the lifecycle and persistence. Decide where the per-companion follow target lives, reusing the existing companion-life/roster record or follow checkpoint rather than adding a store: survive reload/unload while the target is a known roster companion, fall back truthfully to owner following or stay when the target is dismissed, unloaded, in another dimension or too far, and define leader-change semantics (followers assigned to the role follow the new leader; followers assigned to a named companion keep that name). Keep owner-follow state and client indication synced through existing entity data/client views only, and handle stop, logout, dismissal, unload and dimension change without leaving a dangling target.
  5. Add tests and docs. Pure tests for the follow-order grammar in English and Russian, target resolution, follower set, role-versus-name targets, precedence over focus, question/ambiguous handling and checkpoint round-trip; `MovementTools`/`FollowTask` tests for a companion target and fallback; GameTest cases in `CompanionSiblingTests` (or the crew-order class) for the owner's crew follow order and the leader's action: followers trail the leader while the leader walks, "follow me" restores owner following, out-of-hearing, dismissed and leader-change cases hold; update translations, `LangFilesTest`, `ARCHITECTURE.md`/`PACKAGE_MAP.md` if the flow changes, `site/app.js` if the listed capability changes, `README.md`, `CHANGELOG.md`, and a `MANUAL_CHECKLIST.md` scenario.
  **Done when.** In a scripted GameTest the owner's "everyone follow <leader>" (chat and voice) makes all eligible same-owner followers trail that companion while the leader walks, without the siblings trailing the owner, and no other owner's companion or out-of-hearing body is affected; the leader's own action makes nearby teammates follow it and is refused outside the leader role; one companion can be told to follow the named leader; "follow me" and ordinary follow restore owner following; target dismissal, unload, dimension change, leader promotion, stop/all and reload leave no dangling or silently redirected follow; pure tests pin parsing, target resolution, follower bounds and checkpoint round-trip; the affected engine and root tests and focused GameTest are green with the GameTest line reported; `LangFilesTest`, docs, capability map and changelog are updated; the live scenario is recorded in `MANUAL_CHECKLIST.md`.

- [x] **819. Make companion item exchange one convenient approach-and-drop handover with bundles, swaps and relays.**
  **Priority:** P2. **Depends on:** none. Related to items 789 and 811.
  **Problem and observable result.** A physical exchange already exists in part: `share_items` has the giver walk within 2.5 blocks of a named sibling, throw the exact stack as ordinary world drops with vanilla pickup delay, and `HandoffReceiveTask` collects only those drops and reports a receipt (`ServerCoordination.java:237-261,340-410`; `HandoffThrowTask.java:36-40,80-140`; `HandoffReceiveTask.java:23-31,60-110`); `request_team_item` asks a sibling's surplus through `TeamResourceRequest`; `give_items` walks to the owner and drops at their feet; `request_owner_item` waits for the owner's real handover; cross-owner `offer_handoff`/`accept_handoff` uses the same physical run (`ServerCoordination.java:198-235`; `InventoryTools.java:58-185`; `RequestOwnerItemTask.java:75-90`). Existing tests cover a single stack in `TeamDelegationTests.java:555-700,1210-1260`. It is still inconvenient for ordinary exchange: every call names one exact item id and count 1..64 (item tags are refused at `ServerCoordination.java:294,378`; `HandoffRequest.java:21-22`), so handing over a mixed kit or swapping stacks takes several separate approaches and calls. A relay such as "take 3 logs from B and bring them to me" cannot be run as one flow because `request_team_item` refuses while the requester has any work (`requesterBusy` at `ServerCoordination.java:299-301`; `hasWork` at `ExecutionCoordinator.java:928-931` counts the receive task itself), and each handoff is its own start/cancel pair. Cross-owner exchange additionally requires a fixed meeting point and both bodies within 5 blocks of it before acceptance (`HandoffValidation.java:17-20,29-65`; `HandoffRequest` coordinates), so one companion cannot simply run up to the other owner's companion and drop the agreed items. When a drop bounces out of reach, the receiver moves on or its bag fills mid-pickup, the bounded collection fails and leaves the remainder on the ground with no follow-up collection or exact leftover report. Desired observable result: the owner or a companion can arrange a mixed-item transfer or a two-way swap that the giver carries over in one trip and drops at the receiver's feet, with everything validated before the approach and per-item receipts after real pickup; a "take from B and give to me/C" relay works as one bounded order; cross-owner handoff keeps both-owner consent but lets the giver approach the recipient's live position instead of a typed meeting point; any leftover drop is reported and can be collected. Rule 9 stays intact: the giver approaches, reaches within interaction reach, throws real items, the recipient waits out pickup delay, and barriers, collisions and capacity apply. The current behavior is traced in code; none of the bundle, swap, relay or live-position scenarios has been run in game.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:198-235,237-261,263-338,340-410,421-434,443-470`; `engine/src/main/java/dev/friendai/agent/coordination/HandoffRun.java:14-60`, `HandoffRequest.java:21-52`, `TeamResourceRequest.java:1-80`; `src/main/java/dev/friendai/features/coordination/minecraft/task/HandoffThrowTask.java:30-40,80-140`; `HandoffReceiveTask.java:23-31,60-110`; `src/main/java/dev/friendai/features/coordination/minecraft/tool/HandoffValidation.java:17-20,29-65`; `engine/src/main/java/dev/friendai/agent/coordination/HandoffBook.java`; `src/main/java/dev/friendai/features/coordination/minecraft/tool/CoordinationTools.java:74-102,179-208`; `src/main/java/dev/friendai/features/inventory/minecraft/tool/InventoryTools.java:58-185`, `GiveItemsTask.java:1-330,452-470`, `RequestOwnerItemTask.java:75-90`, `ThrowItemTask.java`; `src/main/java/dev/friendai/server/execution/ExecutionCoordinator.java:1358-1371,928-931`; existing GameTests `src/gametest/java/dev/friendai/test/TeamDelegationTests.java:555-700,1210-1260` and `MovementHandoffTests.java`, engine `TeamResourceRequestTest.java`, `HandoffRunTest.java`, `HandoffPaceTest.java`. No open backlog item covers bundles, swaps, relays or approaches to live positions; item 789 let a leader free busy teammates and item 811 targets preemption for teammate item requests.
  **Mini-plan.** Write a spec and plan first; extend `HandoffRun`, `HandoffThrowTask`/`HandoffReceiveTask`, `ServerCoordination` and the existing inventory/coordination tools, with no second queue, store or inventory path.
  1. Generalize one handoff to a bounded bundle: allow up to a small fixed number of item entries (exact ids, or a tag resolved at call time to the concrete carried stacks) in one `share_items`/cross-owner request, validate every entry's stock, donor reservation, receiver room and reach before the approach as one all-or-nothing admission, record every drop id and concrete item in `HandoffRun`, and have the receiver collect and report per-item received/partial counts. Keep one approach, one throw sequence and the real pickup path.
  2. Add a bounded two-way swap: both sides state what they give, validate both directions before either body moves (both free, room for the incoming set after outgoing, reservations and pickup eligibility), then both companions meet and each drops toward the other, with the same verified per-item receipt and an explicit refusal that changes no bag when any side cannot satisfy the exchange. Decide in the spec whether the swap is one tool call or a paired handoff run; keep same-owner owner authority and the two-owner consent rule for other owners.
  3. Support a relay order: "take X from B and bring it to me/C" runs as one owner-authorized flow that asks/receives from the donor, waits for the verified receipt, then approaches the destination and hands over only the received amount, without making the receive task itself block the requester and without a new store. Refuse with the concrete donor/target blocker when the donor is busy, short or reserved or the destination is out of room, and keep the existing protection for owner-ordered work and safety shifts.
  4. Make cross-owner handoff convenient while preserving consent: after both owners accept, let the giving companion walk to the receiving companion's live position instead of requiring both bodies at typed coordinates (keep dimensions, hearing/range refusal, ownership and consent checks), reuse the bundle and receiver collection, and expire/refuse honestly when either body leaves range or dimension. Keep existing same-owner handoff gating and refusal behavior intact.
  5. Harden receiver collection and leftover handling: after a throw, collect across all recorded drops, retry within a bounded budget, and report exact leftover item/count/location instead of a silent partial failure when a drop is out of reach, bounces or capacity fills; never credit unreceived items, never duplicate drops on retry, and let a follow-up collect order pick the recorded leftovers up.
  6. Add tests and docs: engine tests for bundle admission, swap all-or-nothing, relay state and per-item receipt/partials; root `InventoryTools`/coordination tests; GameTests in `TeamDelegationTests`/`MovementHandoffTests` for a mixed kit in one approach, a two-way swap, a request-then-deliver relay to the owner, cross-owner live-position approach, and a partial pickup leaving a reported leftover; keep the existing single-stack and owner-work-protection tests green. Update tool descriptions/catalog hints, translations and `LangFilesTest` for any new feedback, `README.md`, `CHANGELOG.md`, `ARCHITECTURE.md`/site capability map if the flow changes, and a `MANUAL_CHECKLIST.md` scenario.
  **Done when.** A focused GameTest hands over a mixed kit in one approach with exact per-item receipts and no immediate credit; a two-way swap transfers both directions only after both sides pass validation and leaves both bags unchanged on refusal; "take from B and bring to me" completes as one flow with the exact received amount; cross-owner exchange after mutual acceptance approaches the recipient's live position without typed meeting-point coordinates and refuses safely when the recipient moves away or changes dimension; a blocked or partial pickup reports the exact leftover and a follow-up collection retrieves it; the existing share/request/owner-protection GameTests and affected engine/root tests pass with reported counts and GameTest line; docs, tool descriptions, translations, capability map and changelog are updated; the live feel is recorded in `MANUAL_CHECKLIST.md`.

- [x] **820. Reject invalid build generator payloads before queuing a plan.**

  **Problem and observable result.** The plan passes validation and enters the queue with a build step that cannot start.

  **Evidence and entry points.** Test Mod, `session-220701-a5afef.jsonl`. Seq 826-828, cause 0. Planner validation and plan start immediately precede a blocked build_structure job with the reason "generator must be a JSON object". The raw nested argument is unavailable. Relevant code includes engine/src/main/java/dev/friendai/agent/plan/PlannerParser.java:109 | engine/src/main/java/dev/friendai/execution/tool/QueueParser.java:255-279 | src/main/java/dev/friendai/features/construction/minecraft/tool/BuildTools.java:143-145,250-257 | src/main/java/dev/friendai/features/construction/minecraft/build/BlueprintResolver.java:48-57.

  **Mini-plan.** Check the nested generator through the existing tool argument validation/normalization path before admission. Reuse the resolver shape check and preserve the supported JSON string form.

  **Done when.** A planner parser test and BuildTests cover malformed JSON, a valid JSON scalar and a valid generator object encoded as a string. Invalid proposals receive a repairable reason and leave no blocked job. The valid generator builds.

- [x] **821. Filter speculative mining by the available search strategy.**

  **Problem and observable result.** The drop index offers a source whose speculative search has no supported executor family. Build protection in 8867a9014 already guards structures and leaves this admission mismatch intact.

  **Evidence and entry points.** Test Mod, `session-220701-a5afef.jsonl`. Seq 1119, cause 914, and seq 1121, cause 0. A torch acquisition failed after 989 active ticks with an unsupported wall_torch exploration target, then blocked the queue. Relevant code includes src/main/java/dev/friendai/features/acquisition/minecraft/search/DropIndex.java:294-306 | engine/src/main/java/dev/friendai/features/acquisition/ObtainPlanner.java:636-642,764-769,1360-1364 | src/main/java/dev/friendai/features/acquisition/minecraft/search/SearchTargets.java:91-99.

  **Mini-plan.** Carry the existing search-family eligibility in the indexed source facts and gate speculative Mine/Explore on it. Keep reachable permitted sources and crafting available.

  **Done when.** In ObtainPlannerTest and ObtainTests, a torch shortage with no visible source never produces wall-torch exploration. A supported natural ore permits search and a valid recipe permits crafting. Compare rejected exploration attempts in the same fixture.

- [x] **822. Report the active material-supply step while a build is waiting.**

  **Problem and observable result.** The report points at placement while the build is gathering supplies. The log does not establish whether the child had declared a bounded wait at that time.

  **Evidence and entry points.** Test Mod, `session-220701-a5afef.jsonl`. Seq 730-731 starts the material-gathering child after build start 709. Seq 749-949 show stamp 4 and waitingTicks=-1. Seq 987/989, cause 709, report a placement-stance status after 3,157 active ticks, including a 3,000-tick stall, before any placement started. Relevant code includes src/main/java/dev/friendai/features/construction/minecraft/task/BuildMaterialSupply.java:108-121,175-178 | src/main/java/dev/friendai/features/construction/minecraft/task/BuildTask.java:2379-2382,2535-2559 | src/main/java/dev/friendai/features/acquisition/minecraft/task/ObtainTask.java:1500-1515,1537-1544.

  **Mini-plan.** In the TAKE phase, surface the current child, material and any declared deadline through the existing task diagnostics and wait hooks. Preserve missing-progress detection for a child with no declared wait.

  **Done when.** BuildTests verifies the acquisition stage and a real child wait deadline. A non-waiting stalled child fails normally and a placement stall retains placement details.

- [x] **823. Record expired declared task waits as timeouts.**

  **Problem and observable result.** The runner reserves TIMED_OUT for the separate task-duration branch, so a declared wait deadline counts as a generic failure.

  **Evidence and entry points.** Test Mod, `session-220701-a5afef.jsonl`. Seq 1140/1142, cause 564. The task exceeds its declared 150-second wait, but task.finish reports failed. Seq 1145 identifies a time limit and seq 1457-1459 report zero timed-out tasks. Relevant code includes src/main/java/dev/friendai/server/execution/ActiveTaskController.java:263-295 | engine/src/main/java/dev/friendai/agent/verify/LoopMetrics.java:110-117,158 | src/gametest/java/dev/friendai/test/ActiveTaskLifecycleTests.java:2675-2679.

  **Mini-plan.** Set the typed timeout disposition when a declared wait expires. Preserve the existing stop, result capture and queue decisions for a plain stall.

  **Done when.** ActiveTaskLifecycleTests verifies one timed_out task.finish and one tasks.timedOut increment after a declared wait expires. A no-progress stall without a deadline remains failed and queue behavior stays covered.

- [x] **824. Give planner consultations distinct request identifiers.**

  **Problem and observable result.** A new planner instance restarts its request counter. This loses latency and retry attribution for overlapping consultations.

  **Evidence and entry points.** Test Mod, `session-220701-a5afef.jsonl`. All 34 planner.attempt rows across 14 consultations reuse request=1000001. Starts 769/775 and warnings 805/806 overlap on the same trace | terminal records 826/871 cannot be joined by request ID. Repair attempt 2 starts at 904. All these records have cause 0. Relevant code includes src/main/java/dev/friendai/server/agent/PlannerAdapter.java:56-78 | engine/src/main/java/dev/friendai/agent/plan/LlmPlanner.java:82-83,152,228,404.

  **Mini-plan.** Allocate the consultation identity at the shared planner/request boundary. Carry it across starts, timeout warnings, repairs, cancellation and terminal records.

  **Done when.** LlmPlannerTest or a planner-adapter test interleaves two independently built planners for one companion. Each consultation receives a distinct ID and retains that ID through its repair and terminal records.

- [x] **825. Retain the reason a prepared plan becomes stale.**

  **Problem and observable result.** Goal changes, execution gates and queue/authority changes can produce the same reason. A safety discard cannot be distinguished from unnecessary lookahead churn.

  **Evidence and entry points.** Test Mod, `session-220701-a5afef.jsonl`. Seq 437, 589 and 1169, cause 0, report only stale for one active goal after 14,995, 66,964 and 25,291 ms. The rows do not identify the failed check or phase. Relevant code includes src/main/java/dev/friendai/server/agent/LookaheadDriver.java:347-362,519-540,579-638,791-809.

  **Mini-plan.** Carry a bounded reason and phase through the existing fallback event. Distinguish provider elapsed time from time spent holding a prepared plan and preserve revalidation.

  **Done when.** A focused lookahead test drives at least a changed goal and a changed execution gate or queue and sees distinct durable reasons and phases, with identical discard behavior.

- [x] **826. Carry typed planner failures into free-time shift diagnostics.**

  **Problem and observable result.** Plan failure has a known type, but the shift reporter infers a separate result from a generic task-style message. Finished item 812 caps requests and repairs, but does not preserve this diagnosis if a failure still occurs.

  **Evidence and entry points.** Test Mod, `session-220701-a5afef.jsonl`. Seq 872 reports TRUNCATED for free-time shift 5, followed immediately by seq 873 with diagnosisKind UNKNOWN, both cause 0. Relevant code includes src/main/java/dev/friendai/server/agent/ShiftPlanRequester.java:379-395,435-445 | src/main/java/dev/friendai/server/agent/ShiftReporter.java:48-69.

  **Mini-plan.** Carry the known planner failure code into the existing shift report. Keep task-text recovery classification for actual execution summaries and keep provider reply bodies out of the report.

  **Done when.** A scripted free-time test feeds a known failed planner outcome. Shift.end records the specific cause while no task is reported as started.

- [x] **827. Keep a started spoken reply together within bounded playback.**

  **Problem and observable result.** Two chunks became too old before playback in a busy exchange. The timer measures arrival age independently of whether a reply has started playing.

  **Evidence and entry points.** Test Mod, `client-7bb754.jsonl`. Seq 13-18 around stream 9 records multiple arrivals from one speaker and a completed 6,673 ms playback. Seq 19/20, cause 0, discard two same-speaker chunks as stale at 10,756 and 10,599 ms. The current drop event omits the reply group, so attribution to stream 9 is provisional. Relevant code includes src/client/java/dev/friendai/client/tts/SpeechRuntime.java:78,169-170,609-638,707-721,971-988 | engine/src/main/java/dev/friendai/features/speech/tts/SpeechQueue.java.

  **Mini-plan.** Carry a bounded reply/group ID in playback and drop diagnostics, then preserve continuation of a started reply within a finite playback budget. Keep the stale cutoff for unstarted replies and honor replacement and disconnect.

  **Done when.** A deterministic SpeechLookaheadTest/SpeechQueueTest sequence models a queued speaker followed by a multi-part reply. Compare lost continuations and first-play delay in ms under the same queue and clip timings. Verify the finite budget, supersession, and session change.

- [x] **828. Attribute session-stage tick spikes to the slow substage.**

  **Problem and observable result.** The aggregate stage contains both scheduled brain work and the idle pass. The largest stage observation and the largest measured pipeline tick may occur on different ticks.

  **Evidence and entry points.** Test Mod, `boot-a5afef.jsonl`. Seq 726 and 1098-1415, cause 0. Eight of 29 roughly 400-tick windows have a Friendai pipeline maximum of 68-164 ms, with the largest single stage observation in sessions (67-161 ms). The stored sessions p95 rounds to zero milliseconds in those eight windows. All 29 tick records report 45 omitted facts. Relevant code includes src/main/java/dev/friendai/server/runtime/ServerTickPipeline.java:56-59,101-130 | src/main/java/dev/friendai/server/agent/CompanionSessions.java:1578-1580 | src/main/java/dev/friendai/server/agent/AgentIdleTick.java:83-115 | engine/src/main/java/dev/friendai/foundation/diagnostics/TickStageTimer.java:185-216 | engine/src/main/java/dev/friendai/foundation/diagnostics/LogLimits.java:8.

  **Mini-plan.** Use the existing timer to attribute two bounded substages and preserve their worst samples under the record cap. Optimize only the path supported by a repeat measurement and preserve autonomy and safety timing.

  **Done when.** TickStageTimerTest and a log pipeline test preserve both substage identities under the payload bound. Compare max and p95 in ms and windows above 50 ms over the same three-companion world activity, log detail and 400-tick windows.

- [x] **829. Record how chat and voice select a companion.**

  **Problem and observable result.** The records identify which brain handled an accepted voice line but do not expose the recipient selection rationale or focus transition.

  **Evidence and entry points.** Test Mod, `client-7bb754.jsonl and session-220701-a5afef.jsonl`. Client speech.input records seven accepted turns. Owner logs have seven voice PlayerSaid records (seq 9, 362, 1157, 1302, 1331, 1368, 1436) and no input-routing decision. Existing route.decision is the model turn mode. This capture predates 4b2bc07e8. Relevant code includes src/main/java/dev/friendai/server/agent/chat/ConversationRouter.java:82-127,135-198 | src/main/java/dev/friendai/server/net/VoiceTranscriptHandler.java:80-100 | engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:1554.

  **Mini-plan.** Emit bounded metadata in the existing pipeline for deliberate address, focus continuation/loss, pending reply, crosshair, proximity or crew resolution. Carry channel and logical recipient or refusal reason. Keep input text and candidate positions out of the record.

  **Done when.** Existing chat and voice switch GameTests distinguish a deliberate switch, out-of-earshot fallback and protected confirmation in structured logs. Accepted and refused cases each have one attributable decision, up from zero in the reviewed voice sequence, without leaking transcript content.

- [x] **830. Give free-time shifts a development plan that carries across sessions.**

  **Problem and observable result.** Free time already has a gear ladder, ranked needs, and a separate shared base agenda. The free-time director still receives a fresh agenda and chooses a new shift goal in words. Shift history and cooldowns survive, but the next free-time shift has no durable commitment to finish the same development milestone. A companion should be able to answer what it is improving, what it has already verified, and which concrete action comes next. Start with a useful early-survival base and working equipment. Define the result through safe shelter, food, lighting, storage, workstations and appropriate tools, with the sequence chosen from actual facilities, inventory, accessible resources and permissions.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/autonomy/ProgressionLadder.java:77-108` computes gear progression from facts. `engine/src/main/java/dev/friendai/agent/autonomy/NeedsAssessor.java:69-145` ranks immediate needs. `engine/src/main/java/dev/friendai/agent/autonomy/BaseAgenda.java:34-64` sequences base facilities and is read by crew coordination at `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:3233-3237`. `src/main/java/dev/friendai/server/agent/FreeTimeDriver.java:1236-1329` passes the agenda, ladder, history and wish to the director, then starts a shift from its chosen goal and criteria. `engine/src/main/java/dev/friendai/agent/autonomy/ShiftOutcome.java:23-52` records outcomes and failure cooldowns. Existing unit coverage pins the base ordering, gear ladder, owner-work and safety precedence, and shift outcomes. The audit of boot a5afef exposed individual blocked shifts and repeated stale planning results. It did not establish that the absence of a cross-shift milestone caused those failures. Related open items 820-826 address specific admission, execution and diagnostic defects. No open item covers the development sequence itself.

  **Mini-plan.** Write a spec and plan that extend the existing autonomy policy and state. Reuse `BaseAgenda` for shared facilities, `ProgressionLadder` for personal gear, and `AutonomyFactsBuilder` for world evidence. Select one active milestone from those unmet needs with explicit prerequisites, a measurable completion condition and a bounded material target. For example, before promising a lit workshop, identify the missing usable station and its real ingredient shortfall, then use an existing craft or obtain plan to meet it. Keep the milestone across short shifts. Recompute the next step from verified placed blocks, usable stations, equipment or stock after each result and after reload. Store only the smallest milestone or blocker state that cannot be rebuilt from observations in the existing free-time persistence, with tested backward loading if the format changes. Feed the milestone and one admissible next step to `ShiftPolicy`, `FreeTimeDriver` and the existing queue/planner. Let the model choose a feasible method within the milestone. If prerequisites stay unavailable, keep a concrete reason and retry when facts change or choose independent useful work under existing cooldowns. Reuse existing queue and crew protections to avoid repeating completed facilities, collecting the same shortfall twice, or replacing owner orders. Keep self-care, danger, explicit orders and owner wishes ahead of regular progression. Respect offline and construction permissions. Expose the milestone, next step and blocker through the existing free-time status and structured log.

  **Done when.** Add pure autonomy tests for a bare base, an already equipped companion, partial verified progress, and a blocked or already reserved prerequisite. Add a scripted `FreeTimeTests` scenario spanning multiple shifts where one step supplies a real deficit, the next crafts or places the needed facility, and a later shift advances only after checking the world result. Interrupt with an owner order and reload between shifts. The same unfinished milestone resumes without recreating completed work. Two siblings do not claim the same shared facility. Disabled construction selects permissible work or waits with a concrete reason. Existing `BaseAgendaTest`, `ProgressionLadderTest`, `ShiftPolicyTest` and `ShiftOutcomeTest` stay green. Record a manual survival session for the pace and usefulness of the choices.

- [x] **831. Let the owner set a lasting free-time priority.**

  **Problem and observable result.** The owner can release a companion with a free-time wish, such as focusing on food. The wish is fed to the director as text. Let the owner explicitly set, inspect, change or clear a preference that continues across shifts and reloads. For example, a food-and-farming preference should favor eligible food work while a base and workshop preference should favor eligible facility work.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/tools/FreeTimeTools.java:157-178` passes the existing free-time wish. `engine/src/main/java/dev/friendai/agent/autonomy/FreeTime.java:16-28` holds it. `src/main/java/dev/friendai/server/agent/FreeTimeDriver.java:1236-1255` passes it and the agenda to the director. `engine/src/main/java/dev/friendai/agent/autonomy/ShiftPolicy.java:104-156` owns the precedence for safety, owner work and eligible needs. Item 830 owns milestone continuity.

  **Mini-plan.** Add a small set of explicit development priorities to the existing free-time state and owner controls. Apply the preference when ranking feasible milestones or picking among eligible shifts. Keep urgent needs, owner orders, existing wishes and activity permissions intact. Show the effective preference and any reason for temporarily doing other work in the existing free-time status. Migrate existing saves to the current behavior without guessing a preference from saved wish text.

  **Done when.** A pure autonomy test checks both preference orderings on identical facts. FreeTimeTests verifies persistence, changing or clearing the preference, resuming after hunger or an owner order, and leaving a prohibited activity unavailable. A live manual scenario verifies that a player can inspect and change the preference.

- [x] **832. Let owners bound autonomous work to approved places and travel distances.**

  **Problem and observable result.** Free time has an overall building permission and resource searches have distance budgets. Give the owner a way to approve particular places for autonomous construction, wood gathering and mining, and set how far a companion may go during free time. The owner can restrict construction to a base, tree gathering to a marked grove, and mining to an approved mine.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/autonomy/AutonomySettings.java:13-25` carries free-time permissions. `engine/src/main/java/dev/friendai/execution/settings/ResourceSearchSettings.java` and `src/main/java/dev/friendai/features/acquisition/minecraft/task/ResourceSearchDriver.java` own search scope, budgets and safe return. `engine/src/main/java/dev/friendai/foundation/places/PlaceProtection.java` owns place protection. `src/main/java/dev/friendai/server/agent/FreeTimePlanGate.java` and `src/main/java/dev/friendai/server/execution/ExecutionCoordinator.java` participate in autonomous plan admission and queued execution.

  **Mini-plan.** Use existing named places and their bounds, with an explicit optional policy for the relevant work types and the travel limit from an approved base or anchor. Check actual target, route and interaction bounds at planning and execution, including a settings change while work is queued or active. Reuse normal return and refusal paths. Preserve existing protection, permissions and owner-authorized tasks. Keep the existing behavior for saves with no limits configured.

  **Done when.** A policy test covers allowed and denied targets, dimensions and distance boundaries. FreeTimeTests exercises each approved work type and prevents a cross-boundary interaction even as a follow-up to a drafted plan. In a simulated limit change, a companion stops or returns through the existing safe path. A separate owner order retains its normal access checks.

- [x] **833. Protect owner-designated stock with autonomous spending floors.**

  **Problem and observable result.** Existing material reservations protect ingredients for queued work. Let the owner mark storage or selected resources as available for autonomous use and set minimum stock to keep. For example, an autonomous smelting run can use the surplus above 16 reserved coal in shared storage. This protects food, fuel and materials for a project that the owner has not queued yet.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/foundation/spatial/MaterialReserve.java` and `src/main/java/dev/friendai/server/execution/ExecutionCoordinator.java:1549-1619` already protect queued materials. Existing inventory tools and their physical take and store tasks handle container transfers. `src/main/java/dev/friendai/server/agent/AutonomyFactsBuilder.java:58-79` builds body-scoped inventory facts. Crew stock reservation lives in `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:2906`. Item 819 covers item handovers.

  **Mini-plan.** Define approved sources and the scope of each minimum, including carried stock where appropriate. Expose usable surplus through existing inventory and reservation facts. Apply both queued reservations and the owner floor in free-time admission and again before each real withdrawal or consumption. Share the existing reservation path across competing siblings and report the shortage through the existing status. Keep explicit owner work, item transfers, access checks and urgent self-care on their existing paths.

  **Done when.** A focused autonomy or reservation test computes usable surplus with and without a queued claim. A scripted world test makes two companions attempt the same surplus and confirms that an autonomous craft or smelt cannot consume below the floor, including after an inventory change or restart. Normal authorized owner access and urgent self-care remain covered.

- [x] **834. Give siblings complementary work on the same development milestone.**

  **Problem and observable result.** Team coordination already supports shared objectives, per-worker branches and stock reservations. Use that mechanism during authorized free time so siblings can advance different prerequisites of one development milestone. For example, one companion obtains the actual shortfall while another prepares the approved site, then the builder places the station once the supplies arrive.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:2643-2739,2906,3233-3237` owns shared objectives, leader admission, stock reservations and the existing crew base agenda. `engine/src/main/java/dev/friendai/agent/autonomy/BaseAgenda.java:34-64` supplies shared milestones. `src/main/java/dev/friendai/server/agent/FreeTimeDriver.java:997-1054` starts body-specific shifts. Item 830 prevents duplicate milestone work and item 819 covers physical handovers.

  **Mini-plan.** Extend the established shared-objective admission for authorized autonomous work. Admit complementary branches only for available companions. Bind dependencies to verified receipts or world state, reserve real material shortfalls, and put all work on the normal queues. Reassign or defer eligible unstarted parts when a sibling becomes unavailable. Preserve leader authority, owner orders, permissions and the existing stop and cancellation paths.

  **Done when.** TeamDelegationTests verifies two companions on distinct branches of one milestone and confirms that the dependent action waits for verified readiness. An unavailable worker leaves independent work runnable. Retrying, stopping or switching a worker creates no duplicate branch, material claim or facility.

- [x] **835. Maintain an established base from observed deterioration and shortages.**

  **Problem and observable result.** Free time already checks food, tends farms and collects completed furnace batches. Add bounded recurring maintenance for an established base. A companion should replenish a real measured food shortage, collect a finished batch, or restore a known damaged or unlit spot within an approved estate. It should finish that action and move on once the condition is resolved.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/autonomy/NeedsAssessor.java:80-145` already covers food, furnace collection and farm visits. `engine/src/main/java/dev/friendai/agent/autonomy/BaseAgenda.java:34-64` checks facility levels for base development. `src/main/java/dev/friendai/server/agent/AutonomyFactsBuilder.java:165-236` reads home, station and storage facts. Item 830 owns initial development, items 832 and 833 define the approved work areas and supplies.

  **Mini-plan.** Extend the existing needs assessment with bounded maintenance checks at known facilities. Use existing place, placement and observation evidence for lighting or damage, with unknown areas inspected before any repair. Reuse collection, farming, lighting and permitted repair tasks. Associate each action with a measured shortage or recorded site. Require live checks immediately before work, and apply existing cooldown and crew assignment protections.

  **Done when.** A FreeTimeTests fixture covers low food, a finished furnace and a known missing light or permitted damaged block. Each starts at most one bounded maintenance action and stops after the actual effect is verified. Full stock, an intact facility, a player's deliberate changes and unapproved work areas do not cause repeated rebuilding.

- [x] **836. Start routine free-time work from verified templates before asking the model.**

  **Problem and observable result.** Some reflexes and budget fallbacks already have deterministic templates. When the next development or maintenance step has an unambiguous recipe, target and stock, let the companion start it immediately. With all ingredients in hand it can craft the missing item, and with an approved furnace, ore and sufficient eligible fuel it can start a bounded smelting batch. A blocked or ambiguous case still uses the established planning path when appropriate.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/autonomy/ReflexPlans.java:43-54` already has templates for collection, stock, gear and smelting. `engine/src/main/java/dev/friendai/agent/autonomy/ShiftPolicy.java:113-156` selects reflexes, director or fallback. `src/main/java/dev/friendai/server/agent/FreeTimeDriver.java:997-1054,1236-1255` starts those decisions and calls the director. `src/main/java/dev/friendai/server/agent/FreeTimePlanGate.java` validates autonomous drafts. Item 830 supplies the active milestone and its next verified step.

  **Mini-plan.** Reuse the existing template and plan admission paths. Add conservative eligibility checks for one concrete recipe or station action, ingredient and fuel surplus, location, ownership and safety. Submit verified work through the normal shift and queue. Reread live facts before enqueue and execution, preserving planner and cooldown behavior when the case needs a choice. Keep the owner-wish path intact.

  **Done when.** FreeTimeTests compares the same ready-to-craft and ready-to-smelt scenarios before and after the change. Measure provider requests per verified milestone and milliseconds from an eligible shift to its first task. Both fixtures complete the expected work without a provider request after the change. Missing inputs, an invalid station, ambiguous choices and explicit wishes take their existing safe paths.

- [x] **837. Protect livestock in marked pens from autonomous hunting.**

  **Problem and observable result.** Companions can breed livestock and hunt for food. An unnamed farm animal can be selected as prey even inside a designated pen, because the target checks do not protect the pen itself. Let the owner mark a pen as off-limits to autonomous hunting. Breeding and collecting animal products inside remain available, and eligible wild animals outside can still be hunted.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/survival/minecraft/task/GetFoodTask.java:388-395,523-531` and `src/main/java/dev/friendai/features/combat/minecraft/task/HuntTask.java:121-145` choose prey using `src/main/java/dev/friendai/world/targeting/Threats.java:138-160`. `src/main/java/dev/friendai/features/animals/minecraft/task/BreedTask.java:167-178` limits breeding density. Item 832 defines approved work areas and travel bounds, without an animal-protection rule.

  **Mini-plan.** Extend the existing named-place protection and target eligibility mechanisms. Exclude animals inside a marked pen from autonomous food search, hunt planning and final attack eligibility, including when prey moves into the pen after selection. Use the same rule for animal source admission so an autonomous obtain plan cannot keep selecting a protected herd.

  **Done when.** Add a focused world test to `AnimalTests` or `ObtainTests` with two unnamed adult animals in the marked pen and an eligible wild animal outside. The autonomous food path leaves the herd untouched, can take the wild source, stops an attack if the target enters the pen, and still allows an authorized breeding or product-collection task inside.

- [x] **838. Link task history to the request that admitted the work.**

  **Problem and observable result.** The Tasks tab already opens a transcript line from a history row. The server currently derives the link from the latest visible owner line at task start or job settlement, so an unrelated later conversation can appear as the reason for an earlier order. A history row should open the actual initiating request, or show that the work has no player request link.

  **Evidence and entry points.** `src/client/java/dev/friendai/client/ui/TasksTab.java:195-212` opens the transcript by `sourceRequestId`. `src/main/java/dev/friendai/server/agent/CompanionSessions.java:139-153,2295-2297,2400-2406,2550-2555` derives it from recent transcript entries and execution callbacks. `engine/src/main/java/dev/friendai/execution/history/TaskRecord.java:8-48` already has an optional source ID.

  **Mini-plan.** Bind the initiating transcript reference when admitting a direct task or queued plan and carry it through the existing execution and restore paths. Preserve the reference on retry or resumed work whose source is known. Leave it absent for autonomous work, old records without a reliable reference, or non-chat entry points with no transcript source. Keep transcript ownership, visibility and retention checks on the existing read path.

  **Done when.** A focused plan or task-history GameTest queues work from one owner request, records a second unrelated line, and finishes the first task. The first history row opens the first line after delayed activation or reload. An autonomous run carries no unrelated owner line and an expired or invisible transcript reference follows the existing safe behavior.

- [x] **839. Give each companion its own respawn checkpoint.**

  **Problem and observable result.** Siblings respawn as distinct companions, but their saved bed or respawn anchor is shared through the owner's state. Two companions assigned separate beds should each return to their own checkpoint, including after reload. A legacy shared point should remain available as a fallback.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/survival/minecraft/task/SleepTask.java:141-149` and `src/main/java/dev/friendai/features/survival/minecraft/task/ChargeRespawnAnchorTask.java:91-100` write a point for the owner. `src/main/java/dev/friendai/entity/CompanionLifeData.java:70-77,107-117` reads and writes that field. `src/main/java/dev/friendai/entity/CompanionManager.java:432-450` receives the companion identity but reads the checkpoint by owner.

  **Mini-plan.** Extend the existing life state with a checkpoint keyed by logical `CompanionId`. Resolve the same personal checkpoint for the death record and actual respawn. Preserve the shared legacy data and the existing safe-spawn fallback when a checkpoint is unavailable or invalid. Keep vanilla bed and anchor validation at both write and use.

  **Done when.** `CompanionDeathTests` sets distinct beds for two siblings, reloads the relevant saved state and verifies that each respawns by its own bed. Removing one bed leaves the other sibling's point intact. Existing tests for shared legacy checkpoints, anchors and safe spawn still pass.

- [x] **840. Show the validated pending plan in the menu before approval.**

  **Problem and observable result.** The companion can present a proposed plan in dialogue and the owner can approve it by ID through a command. Give the owner a card in the companion menu that shows the actual validated steps and lets them approve or reject that exact proposal.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:2105-2174` stores and approves a bounded, expiring proposal. `src/main/java/dev/friendai/command/FriendaiCommands.java:865-887` resolves and sends command approval. `src/client/java/dev/friendai/client/ui/ControlTab.java:103-149` and `engine/src/main/java/dev/friendai/protocol/control/ControlRequest.java` expose other work controls but have no pending proposal view or action. Item 814 covers validation of build paths.

  **Mini-plan.** Project the existing proposal, including its identity and validated steps, into a typed owner-only view. Reuse approval checks, expiry and post-approval queue admission. Add a scoped rejection for the exact pending ID. A stale card should refresh or show the refusal from the existing authority model. Keep the command path compatible.

  **Done when.** Extend `CompanionBrainProposalTest` and the relevant menu fixture to show the actual structured steps, approve a proposal once, reject the exact displayed entry, and safely handle an expired or replaced card. An unauthorized player or a card belonging to another companion cannot act on the proposal.

- [x] **841. Keep several independent named routines per owner.**

  **Problem and observable result.** The owner can schedule a recurring set of steps, but only one routine fits in the owner's record. Morning feeding and evening torch replenishment should coexist. The owner should be able to list and cancel each routine independently.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/tools/RoutineTools.java:21-90` registers set, list and cancel. `engine/src/main/java/dev/friendai/infrastructure/persistence/routines/RoutineStore.java:33-50` reads and writes one routine per owner. `src/main/java/dev/friendai/server/agent/RoutineDriver.java:592-598,645-666` manages that entry. `RoutineTests` already covers a single recurring schedule and restart. Item 836 concerns free-time templates.

  **Mini-plan.** Extend the existing routine store and driver to a bounded collection with stable routine identities and distinct names. Load a legacy single routine as one entry. Resolve list, update and cancel against explicit routine identity, preserve the normal plan admission checks, and keep a predictable order for simultaneous due work. Maintain each routine's existing missed-window and at-most-once behavior on restart.

  **Done when.** `RoutineTests` runs dawn feeding and evening torch replenishment independently, cancels one without removing the other, and covers simultaneous due routines competing for a busy companion. Reload preserves separate due times and introduces no duplicate occurrence. An existing single-routine save still works.

- [x] **842. Pause, resume or defer one pending job from the menu.**

  **Problem and observable result.** The menu can pause or resume a whole plan and retry a selected history row. The owner should also be able to open the live queue and defer just one pending job, such as a smelting step, while unrelated eligible work continues. The action should work without an available model provider.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/protocol/control/ControlRequest.java:165-180` supports a job ID in queue edits. `src/main/java/dev/friendai/server/net/CompanionRequestHandler.java:267-283` handles resume, pause and defer through queue holds. `src/client/java/dev/friendai/client/ui/ControlTab.java:132-147` sends plan-level edits. `src/client/java/dev/friendai/client/ui/TasksTab.java:215-219` retries a history row.

  **Mini-plan.** Add a bounded live-job view and the existing pause, resume and defer actions by job ID. Show which job is held and the current delay or release state. Recheck the selected companion, identity and live job state before applying the existing hold operation. Keep plan-level controls and dependency semantics.

  **Done when.** A focused menu and queue fixture with the provider disabled defers only a pending smelt job, lets a separate eligible job run, and resumes the deferred job at the requested time or by explicit action. Clicking a stale row cannot affect a different job or another companion.

- [x] **843. Use a carried boat for a water leg within one ordinary travel order.**

  **Problem and observable result.** A companion can already follow an explicit boat trip. An ordinary order to a destination across a wide river should also work as one route that walks to shore, launches a carried boat, rows, docks, recovers the boat and continues on foot. Completion means reaching the destination on land.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/navigation/minecraft/tool/MovementTools.java:76-91,109-130,258-271` registers separate `go_to` and `ride_to` paths. `src/main/java/dev/friendai/features/navigation/minecraft/task/GoToTask.java:94-117` chooses a local mover or `src/main/java/dev/friendai/features/navigation/minecraft/nav/ResourceJourney.java`, without a vehicle handoff. `src/gametest/java/dev/friendai/test/BoatTests.java:91-121` covers the explicit launch and crossing path.

  **Mini-plan.** Add a bounded water-leg choice within the existing navigation and task lifecycle, requiring a usable landing and an eligible carried boat. Reuse `RideVehicleTask` and its normal approach, collision, boarding, docking and pickup behavior. Hand control back to the original land destination. On unsafe landing, interruption or unavailable boat, settle with an honest result and the existing safe cleanup. Do not select or break someone else's boat for the automatic leg.

  **Done when.** `BoatTests` starts a single `go_to` across a wide river and observes land approach, a real owned boat crossing, physical docking and travel beyond the far bank. Add cases for no viable landing and cancellation. A refusal or aborted leg cannot claim arrival, duplicate the boat or leave an active vehicle-control override.

- [x] **844. Offer optional owner review of inferred conversational memories.**

  **Problem and observable result.** The owner can edit or forget a fact after extraction stores it. Add an opt-in review mode that lets the owner approve or reject an inferred fact before it becomes active and can influence a reply. Explicit remember commands should still take effect immediately.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/ConversationExtractionCoordinator.java:425-449` writes supported proposals once filtered. `engine/src/main/java/dev/friendai/features/memory/MemoryActions.java:103-104` and `Fact.java:15-35` distinguish inferred provenance. `engine/src/main/java/dev/friendai/protocol/memory/MemoryRequest.java:7-16` and `src/client/java/dev/friendai/client/ui/MemoryTab.java:130-153,413-424` support existing fact management after insertion.

  **Mini-plan.** Reuse the memory store, provenance rules, extraction limits and owner menu. In opt-in review mode, retain a small bounded set of pending inferred proposals outside active retrieval, with safe source links when eligible transcript lines remain available. Let the owner approve or reject by stable identity. Approval inserts through the existing memory validation path. Respect transcript retention and clearing without restoring old content or exposing private lines. Keep current extraction behavior for owners who do not enable review.

  **Done when.** `ConversationExtractionCoordinatorTest` proves that unreviewed and rejected proposals never enter retrieval, approval admits only the chosen proposal, and direct facts still write immediately. `MemoryMenuTests` covers owner-only review, stale actions and a source cleared or no longer visible.

- [x] **845. Enforce approved places for autonomous mining and gathering.**

  **Priority.** Blocker. Audit A02 at `f2e591708`.

  **Problem and observable result.** An approved named quarry can be rejected as a build. A targetless or nested autonomous mine can break an unapproved block outside the named site while the companion stays within its travel radius.

  **Evidence and entry points.** `src/main/java/dev/friendai/world/block/PlayerBuilds.java:31`. The build classifier rejects every named place, including the companion dig site exempted by `PlaceProtection.java:69`. `MiningRefusal.java:98` and the scan call this classifier. At commit, `BlockBreaker.java:369` and `BreakAction.java` use the older place protection check without approved mining bounds. `FreeTimePlanGate.java:165` checks explicit targets, while `obtain_item` has no mining work kind in `AutonomyBounds`. `PlaceGuard.java:30` also ties positive bounds to the legacy protectPlaces switch, and at line 103 uses the outer tool name for nested actions. This includes nested tree gathering. Follow-up to items 816 and 832.

  **Mini-plan.** Give candidate selection and the final interaction the same concrete work-kind check. Keep actual construction evidence and dig-site exemptions. Apply approved-place limits independently of the older protection toggle.

  **Done when.** Extend `FreeTimeTests` with a working approved quarry, an unapproved target within the travel limit, and nested `obtain_item` mine and fell steps. Repeat with legacy `protectPlaces` off and cover an explicit owner order. Assert actual block changes and typed refusals.

- [x] **846. Protect recorded builds during incidental mining.**

  **Priority.** Blocker. Audit A21 at `f2e591708`.

  **Problem and observable result.** A resource-gathering route can dismantle a recorded player or companion block while approaching otherwise legal ore.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/mining/minecraft/mining/MiningSession.java:1343`. The mining session passes build protection to direct extraction. Its route creates `PathExecutor` with an `ExcavationGuard` lacking that check. `PathExecutor.java:405` creates a `BreakAction` with default build protection off. Follow-up to item 816.

  **Mini-plan.** Apply the existing build-refusal decision to both path evaluation and the committed incidental break. Preserve explicit demolition authorization.

  **Done when.** Add a mining GameTest with a reachable ore target behind a recorded wall and an available alternate route. Verify that gathering leaves the wall intact and actually mines the ore. Cover an explicitly authorized demolition as an independent control.

- [x] **847. Keep queued autonomous hunts out of marked pens.**

  **Priority.** Blocker. Audit A05 at `f2e591708`.

  **Problem and observable result.** An actual queued free-time `attack` can select livestock in a marked pen. Completed item 837 tests a directly constructed HuntTask without the factory's owner flag.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/combat/minecraft/task/HuntTask.java:145`. `FreeTimeDriver.java:1482` admits autonomous queue work using an owner principal. `CombatTools.java:67` converts owner authority to `ownerOrdered`. The pen exclusion in `HuntTask` depends on that flag. Follow-up to item 837.

  **Mini-plan.** Use the activation origin for explicit owner intent and check pen eligibility at target selection and before the strike.

  **Done when.** Extend `AnimalTests` through the real queued free-time `attack` factory. Verify a protected animal stays unharmed, including after it crosses into the pen, an eligible wild animal can be hunted, and an explicit owner hunt keeps its intended permission checks.

- [x] **848. Require physical contact for entity use and mounting.**

  **Priority.** Blocker. Audit A04 at `f2e591708`.

  **Problem and observable result.** A companion can interact with a nearby entity or mount across a solid barrier. The generic interaction can skip an applicable protection callback.

  **Evidence and entry points.** `src/main/java/dev/friendai/world/movement/EntityApproach.java:37`. Distance alone yields `REACHED` for interaction tasks. `CompanionHands.java:268` directly invokes fake-player use with a synthetic hit while the merchant path at line 795 calls Fabric's entity-use callback. Mount starts riding directly after the same approach.

  **Mini-plan.** Require usable line of contact during approach and again at action time. Route entity use through the existing callback pattern and preserve held items on refusal.

  **Done when.** Extend `ToolTests` with an animal and a boat behind a solid wall. Verify no item is spent and no mount starts before a valid approach. A canceled Fabric interaction preserves the held item and animal state.

- [x] **849. Keep plan previews read-only until approval.**

  **Priority.** Major. Audit A03 at `f2e591708`.

  **Problem and observable result.** A mixed tool batch can queue work with preview also requested. A follow-up generated to describe a draft can get mutating tools before approval.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:2884`. The preview guard excludes other tool names, but accepts a normal `request_plan` in the same response. The first request occupies `requestedPlan` at line 3354. Separately, asynchronous completion posts `PlanFollowUp` at line 2035, which starts a player turn at line 1465 with the preview flag reset at line 1561. Item 840 covers the approval interface.

  **Mini-plan.** Filter mixed batches by preview flag and carry the read-only preview status into its isolated follow-up.

  **Done when.** Extend `CompanionBrainProposalTest` with mixed preview and executable calls in both orders, and with an asynchronous preview followed by a mutating tool call. Assert no work is admitted until approval, then check one admission and ordered tool results.

- [x] **850. Restore the leader as the target of saved follow orders.**

  **Priority.** Major. Audit A01 at `f2e591708`.

  **Problem and observable result.** After reload a companion follows the owner while its description still names the leader. This breaks completed item 818.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/navigation/minecraft/task/FollowTask.java:136`. The v3 role checkpoint writes `leader` at line 644. `NavigationCheckpoints.java:26` restores a null target ID and a true role flag. The tick enters the owner branch before reading that flag. Follow-up to item 818.

  **Mini-plan.** Resolve the role before the owner path and match role followers by role for formation.

  **Done when.** Extend `CompanionSiblingTests` with a real checkpoint restore while the owner and leader are in different directions. Assert the follower moves toward the leader before and after a leader promotion and that role followers share their formation.

- [x] **851. Prevent one companion from revoking a sibling's route ticket.**

  **Priority.** Major. Audit A06 at `f2e591708`.

  **Problem and observable result.** Two companions of one owner can interrupt each other's routes. The displaced route can report blocked before its destination chunk has loaded.

  **Evidence and entry points.** `src/main/java/dev/friendai/entity/ExpeditionChunkHorizon.java:27`. `TaskContext.java:437` requests tickets by owner UUID. A new request closes the previous lease. `ResourceJourney.java:125` requests even for a loaded waypoint and handles a displaced lease as expired.

  **Mini-plan.** Skip requests for loaded waypoints and defer competing journeys within the existing per-owner ticket budget.

  **Done when.** Extend `ResourceJourneyTests` with two siblings, a held unloaded waypoint and a competing route to a loaded waypoint. The loaded leg leaves the first ticket intact and any competing unloaded leg progresses or settles within its declared wait.

- [x] **852. Let followers continue after the regroup deadline.**

  **Priority.** Major. Audit A11 at `f2e591708`.

  **Problem and observable result.** The close follower can repeatedly wait 200 ticks and receive one tick to adjust. A suspended long route can retain its ticket during the wait.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/navigation/minecraft/task/FollowTask.java:288`. After 200 ticks of regroup wait, the counter resets. Persistent lag near a stationary target then starts a new wait. The wait branch at line 195 stops the local mover and keeps a separate journey.

  **Mini-plan.** Latch the right to continue until the crew regroups or the target changes. Explicitly hold or release the long route during regroup.

  **Done when.** Extend `CompanionSiblingTests` with a stationary leader, a persistently delayed sibling and an adjacent follower with a pending formation move. Verify that the nearby follower resumes after one bounded wait and that an inactive long leg does not retain its ticket.

- [x] **853. Verify the final floor before reporting long-distance arrival.**

  **Priority.** Major. Audit A12 at `f2e591708`.

  **Problem and observable result.** A destination on another floor can be announced as reached from a lower floor.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/navigation/minecraft/task/GoToTask.java:128`. A journey beyond 64 blocks returns success directly from `ResourceJourney.ARRIVED`. The journey's `atTarget` at line 242 accepts a two-cell vertical difference.

  **Mini-plan.** Finish the long leg with the ordinary final destination check before reporting success.

  **Done when.** Add a `ResourceJourneyTests` case with an ordinary `go_to` from over 64 blocks away and two loaded floors at the same X/Z. Verify success on the intended floor and an honest refusal if that floor is unreachable.

- [x] **854. Keep progressing handoffs alive past the inactivity deadline.**

  **Priority.** Major. Audit A07 at `f2e591708`.

  **Problem and observable result.** A progressing long-distance handoff can be abandoned at tick 601.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/coordination/minecraft/task/HandoffReceiveTask.java:340`. The task waits up to 600 ticks since last progress and 2400 ticks total. The wait hook reports total ticks against the 600-tick deadline. `ActiveTaskController.java:259` expires that declared deadline and calls stop. Follow-up to item 819.

  **Mini-plan.** Publish ticks since last progress to the watchdog and keep the hard total limit separately.

  **Done when.** Extend `TeamDelegationTests` with a progressing approach longer than 600 ticks that ends in real pickup. Verify that actual inactivity and the absolute cap still settle cleanly.

- [x] **855. Honor a newer owner stop or order during a handoff.**

  **Priority.** Major. Audit A08 at `f2e591708`.

  **Problem and observable result.** An old exchange can resume after the owner stopped it or overwrite a newer order between legs.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:2394`. Swap and relay transitions at lines 2394 and 2493 check whether a handoff task is active, then start the next leg as a command. `ExecutionCoordinator.java:1391` releases the owner stop and can replace direct work. Follow-up to item 819.

  **Mini-plan.** Bind next-leg admission to the original activation and recheck owner stop and superseding work. Settle a partial transfer with exact receipts.

  **Done when.** Extend `TeamDelegationTests` with an owner stop and a newer direct order between swap or relay legs. Assert that the second leg does not take control and that the partial receipt remains accurate.

- [x] **856. Report owner relay outcomes from actual throw and pickup receipts.**

  **Priority.** Major. Audit A09 at `f2e591708`.

  **Problem and observable result.** A courier that throws the requested quantity and retains its own stock is reported as failed. Inventory absence alone also cannot prove what was thrown or what the owner picked up.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:2560`. Owner relay ignores the final task result, waits for the task type to disappear and infers completion from the absence of all requested item types in the courier inventory. `HandoffGiveOwnerTask.java:101` knows the actual committed throws. Follow-up to item 819.

  **Mini-plan.** Settle from activation-scoped per-item throw receipts and reserve receipt wording for confirmed pickup.

  **Done when.** Extend `TeamDelegationTests` with a courier that had some of the same item before the relay, a partial throw and a drop that stays on the ground. Assert exact per-item results for the throw and for any confirmed pickup.

- [x] **857. Settle worker jobs and outstanding quantities on team timeout.**

  **Priority.** Major. Audit A10 at `f2e591708`.

  **Problem and observable result.** A queued or paused worker can execute after the team run is reported finished. The terminal report also loses outstanding quantities.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:2647`. The time-limit path clears live job references and records requested and verified as zero. The explicit stop path at line 2134 shows targeted cancellation is available. The completion callback at line 2807 needs the live reference.

  **Mini-plan.** Settle timeout through the tracked jobs and retain requested and verified quantities. Ensure late job receipts cannot create a second terminal report.

  **Done when.** Extend `TeamDelegationTests` with a paused worker crossing a controlled deadline, an unrelated runnable job and a receipt arriving near settlement. Assert that only the expired run is settled, with accurate outstanding counts and one terminal report.

- [x] **858. Preflight autonomous crafting along executable plan branches.**

  **Priority.** Major. Audit A13 at `f2e591708`.

  **Problem and observable result.** A plan that can craft one batch in either branch is refused for imaginary double consumption. A repeat can pass preflight with supplies for one iteration only.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/FreeTimePlanGate.java:409`. At the audited commit, `collectActions` near line 661 concatenates both conditional branches and one copy of repeat bodies. `craftPreflight` applies that list to a single inventory. The interpreter executes one branch and can repeat a loop. Follow-up to item 807.

  **Mini-plan.** Check stock along bounded executable paths and share the existing control-flow limits. Preserve linear preflight and recheck real stock at execution.

  **Done when.** Extend `FreeTimePlanGateFallbackTest` with two mutually exclusive crafts that each fit the carried stock, a repeat that exceeds it, and the existing valid linear case.

- [x] **859. Report unsaved owner records during server shutdown.**

  **Priority.** Major. Audit A15 at `f2e591708`.

  **Problem and observable result.** The final memory, goals or transcript revision can remain unsaved without a shutdown health record for the affected store.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/infrastructure/persistence/OwnerFileStore.java:643`. Close stops after permanent write failure or the deadline. The failure and timeout paths update in-memory status only. `OwnerRecordFlush.java:69` reads health on periodic ticks and `ServerRuntime.java:565` closes resources after runtime work stops.

  **Mini-plan.** Publish a redacted final flush health result while logging is still available. Keep atomic replacement and the previous file on failure.

  **Done when.** Extend `OwnerStoreContractTest` and shutdown coverage for permanent failure and timeout on the final revision. Verify the last good file remains readable and the runtime records one redacted diagnostic identifying any unsaved store.

- [x] **860. Keep healthy speech replies queued after one playback failure.**

  **Priority.** Major. Audit A14 at `f2e591708`.

  **Problem and observable result.** A failed reply silences healthy pending replies, including another companion's response. Some discarded replies receive no drop classification.

  **Evidence and entry points.** `src/client/java/dev/friendai/client/tts/SpeechRuntime.java:663`. A single synthesis or playback failure clears the whole queue at lines 673 and 692. `SpeechLookahead.java:40` can already have removed the next reply from that queue. Follow-up to item 827.

  **Mini-plan.** Isolate failure to the affected reply group, preserve or retry eligible prefetched replies, and record a reason for each discarded group.

  **Done when.** Extend `SpeechLookaheadTest` and the client speech fixture with two different reply groups. When synthesis or playback fails for the first group, the second is still played or receives its own documented disposition.

- [x] **861. Bound model response ingestion and assembly.**

  **Priority.** Major. Audit A22 at `f2e591708`.

  **Problem and observable result.** A misconfigured provider can consume growing memory and excessive CPU before the time limit, despite a small configured output-token limit.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/infrastructure/llm/HttpStreamingTransport.java:146`. The stream requests unlimited publisher demand and `LlmClient.java:229` feeds each chunk to `SseFrames`. An incomplete line is retained and scanned again on each chunk. `StreamAssembly.java:43` retains text and arguments until settlement. The ordinary HTTP path at `src/main/java/dev/friendai/llm/http/HttpTransport.java:117` reads the whole body.

  **Mini-plan.** Bound transported bytes, partial SSE events and assembly size. Cancel and settle oversized replies once with a typed result.

  **Done when.** Extend `HttpStreamingTransportTest`, `SseFramesTest`, and provider transport coverage with oversized complete bodies, split oversized SSE events and a valid chunked reply. Measure peak buffered response bytes and parser time under identical chunking, and verify one typed failure and transport cancellation for an oversized response.

- [x] **862. Reuse crew membership across follower ticks.**

  **Priority.** Major. Audit A18 at `f2e591708`.

  **Problem and observable result.** Repeated same-owner list work scales at least quadratically across followers before sorting cost and there is no configured roster ceiling when its cap is zero.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/navigation/minecraft/task/FollowTask.java:369`. Each follower rebuilds and sorts formation membership before the sticky-slot check. Regroup and occupancy also call `CompanionManager.loadedForOwner`, which builds and sorts a fresh list at line 131.

  **Mini-plan.** Reuse one ordered crew membership view and retain live obstruction and position checks.

  **Done when.** Use a seeded crew fixture at the same small and large roster sizes before and after. Compare membership rebuilds per tick and movement-stage p95 and maximum milliseconds. Assert slot stability, obstruction checks and leader promotion in `CompanionSiblingTests`.

- [x] **863. Keep handoff drops recoverable when temporarily unobservable.**

  **Priority.** Minor. Audit A20 at `f2e591708`.

  **Problem and observable result.** A collection order in another dimension or with the drop chunk unloaded can erase the recovery record while the original items are still on the ground.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/coordination/minecraft/task/HandoffCollectTask.java:79`. `HandoffRun.java:32` stores a drop ID and coordinates without dimension. The recovery request selects by receiver body at `ServerCoordination.java:845`. Collection looks only in the current level and replaces the list with the drops it can resolve. Follow-up to item 819.

  **Mini-plan.** Track the originating dimension and keep unobservable drops recoverable until normal expiry. Remove entries only when settlement or a loaded check supplies evidence.

  **Done when.** Extend `TeamDelegationTests` with a live leftover while the receiving companion changes dimensions or the drop chunk unloads. The recovery record survives the inaccessible attempt and the actual drop remains collectible when reachable.

- [x] **864. Stop distant approaches to removed entities.**

  **Priority.** Minor. Audit A16 at `f2e591708`.

  **Problem and observable result.** A companion can keep walking toward a removed entity and request chunks for its old position.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/navigation/minecraft/task/ApproachEntityTask.java:42`. The long leg can begin before checks for death or removal. `EntityApproach.java:31` performs those checks only when the local approach takes over.

  **Mini-plan.** Validate the target before maintaining or opening the long leg.

  **Done when.** Add a `ResourceJourneyTests` fixture that removes the target from a different chunk beyond 64 blocks. Verify prompt termination and ticket release, and retain the normal approach for a live target.

- [x] **865. Keep playing speech when a push-to-talk press is ineligible.**

  **Priority.** Minor. Audit A17 at `f2e591708`.

  **Problem and observable result.** An ignored voice key press can cut off ongoing speech even when voice input is disabled.

  **Evidence and entry points.** `src/client/java/dev/friendai/client/voice/PushToTalkHandler.java:137`. The key handler stops speech and suspends the wake listener before checking current connection, open screen, player or STT enabled. The tick registration is unconditional.

  **Mini-plan.** Check capture eligibility before modifying audio or the wake listener. Retain the stop-before-open ordering for valid capture.

  **Done when.** Add a client fixture that presses the key with speech playing and speech input disabled or capture ineligible. Verify playback continues, then enable valid capture and verify speech stops before the microphone opens.

- [x] **866. Share a per-tick allowance for persistence snapshots.**

  **Priority.** Minor. Audit A19 at `f2e591708`.

  **Problem and observable result.** Due snapshots from multiple stores can accumulate in one tick. The existing per-store caps do not bound their combined server-thread capture.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/runtime/ServerTickPipeline.java:87`. Two separate rotations run on the same tick. The pipeline advances a periodic store and `OwnerRecordFlush.java:69` independently advances another. `CompanionProfileStore.java:143` can flush two more underlying maps through a single rotation entry.

  **Mini-plan.** Use one shared per-tick capture allowance across the existing rotations. Keep writer ownership and per-store fairness.

  **Done when.** Benchmark identical loaded-owner counts and due, dirty store populations before and after. Compare per-tick capture counts, captured bytes and persistence-stage p95 and maximum milliseconds, and check that all healthy stores eventually save.

- [x] **867. Keep fishing rod wear bound to the rod actually cast.**

  **Priority.** Blocker. Follow-up audit B01 at `f2e591708`.

  **Problem and observable result.** Removing a rod during the cast can leave a second rod after the reel. Replacing it with another rod can erase the replacement.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/animals/minecraft/task/FishTask.java:237`. Casting copies the bag rod at line 149. Reeling wears the fake player's copy, then replaces any rod found at the old slot or another slot, or inserts the copy if none is left. `CompanionInventoryMenu.java:52` exposes that bag.

  **Mini-plan.** Check the exact original rod before the irreversible reel, apply wear to that stack, and abort safely on slot change.

  **Done when.** AnimalTests. Remove the original rod or replace it with a differently enchanted rod during a deterministic cast. Neither an extra item nor a replacement is created. Cancellation and normal wear remain covered.

- [x] **868. Keep furnace recovery bound to the station that was loaded.**

  **Priority.** Blocker. Follow-up audit B02 at `f2e591708`.

  **Problem and observable result.** A stale furnace job can take fuel from a replacement and dismantle a furnace the companion never placed.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/cooking/minecraft/task/CollectSmeltedTask.java:302`. `FurnaceJob` records dimension, position and kind. The station check accepts a same-kind replacement with empty or matching output. Collection subsequently takes fuel and can break a replacement under the old portable flag.

  **Mini-plan.** Bind the live job to the station instance and verify permissions before mutating contents or recovering the block. Resolve stale or unverifiable claims without touching the replacement.

  **Done when.** CookingTests. Replace a tracked portable station with an identical block holding unrelated fuel, plus a case with matching products. Preserve that station and its slots.

- [x] **869. Recover only the boat and drop created by the companion.**

  **Priority.** Blocker. Follow-up audit B19 at `f2e591708`.

  **Problem and observable result.** A different boat entering the launch area can be treated as the companion's and broken later. An unrelated new drop can count as the companion's recovered boat.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/navigation/minecraft/task/RideVehicleTask.java:567`. The launch ignores the item-use result and later claims the nearest empty boat. At lines 266–304 the final recovery can attack that boat and collect any compatible drop newer than its baseline. Item 843 covers choosing a boat leg. This item covers ownership evidence during the existing launch and recovery.

  **Mini-plan.** Bind the actual launched entity and recovery item to confirmed world actions. Refuse an unverified launch or recovery.

  **Done when.** BoatTests. Introduce another boat between failed launch and lookup and introduce an unrelated matching drop during recovery. Neither may be claimed or broken by the task.

- [x] **870. Preserve death drops the world refuses to spawn.**

  **Priority.** Blocker. Follow-up audit B03 at `f2e591708`.

  **Problem and observable result.** If the world refuses a death drop, the exact stack leaves the body and its record can name an entity that never joined the world.

  **Evidence and entry points.** `src/main/java/dev/friendai/entity/CompanionEntity.java:2122`. Death clears bag and equipment slots before spawning their drops. In the local Minecraft 26.3 source, `Entity.spawnAtLocation` calls `ServerLevel.addFreshEntity` and returns the constructed entity without checking acceptance. Friendai's dismissal boundary at line 2196 already returns the actual acceptance.

  **Mini-plan.** Share a checked drop-commit path with dismissal. Preserve uncommitted stacks in the existing death carry and prevent committed stacks from being restored.

  **Done when.** CompanionDeathTests. Inject one refused equipment drop and one accepted bag drop. Check exact components, one copy, and a truthful death record across respawn.

- [x] **871. Require a verified return for cross-dimension acquisition.**

  **Priority.** Major. Follow-up audit B04 at `f2e591708`.

  **Problem and observable result.** A Nether acquisition can report completion while the companion remains stranded. Restart in the destination dimension can silently redefine home.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/acquisition/minecraft/task/ObtainTask.java:567`. The return-attempt flag is set before running the portal child. Its failure goes through general retry. The full bag then satisfies `succeed()` on the next tick without another return attempt. The checkpoint omits the original dimension, which `start` derives from the current body.

  **Mini-plan.** Carry the mission origin through the existing checkpoint and require verified home arrival or a typed failure that retains the collected items. Harden the existing success test.

  **Done when.** StructureTests. Verify the live companion identity after crossing, require a terminal assertion inside `succeedWhen`, and cover a disabled return portal and reload at the foreign site.

- [x] **872. Check death recovery hazards in the recorded dimension.**

  **Priority.** Major. Follow-up audit B05 at `f2e591708`.

  **Problem and observable result.** An unrelated lava block in the respawn world can erase recovery of intact items in another dimension. A blocked portal or unsafe destination can prevent a later legitimate retry.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/survival/minecraft/task/RecoverDropsTask.java:115`. Recovery checks lava or fire at death coordinates in the current level before reading the destination level. `abandon` clears the record. After portal arrival the hazardous target is not rechecked. Temporary route failures can also clear the record. Pair the destination checks with the live-leftover coverage in item 873.

  **Mini-plan.** Check the recorded dimension before sampling blocks. Recheck the loaded destination after travel and preserve recovery on temporary refusal.

  **Done when.** CompanionDeathTests. Safe drops in the destination, lava at corresponding source coordinates, a blocked portal and an unsafe destination. Verify the record and real drops remain available when appropriate.

- [x] **873. Keep unreachable live death drops in the recovery record.**

  **Priority.** Major. Follow-up audit B06 at `f2e591708`.

  **Problem and observable result.** Unreachable living drop entities can still be on the ground when recovery clears their record. This is a remaining edge of the earlier recovery fix.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/survival/minecraft/task/RecoverDropsTask.java:205`. Recovery considers an empty leftover list resolved. `DropCollector.java:446` excludes navigation-blacklisted live items from that list. A generic collector can ignore them for the current route, but the recovery record inherits that omission. Historical item 756 fixed ordinary leftovers. This follow-up covers blacklisted live drops and complements item 872.

  **Mini-plan.** Keep recovery completion tied to actually resolved attributed drop IDs. Treat navigation exclusions as blockers for one attempt only.

  **Done when.** CompanionDeathTests. Force a live drop to become unreachable during a retrieval round, then open a path and collect on retry.

- [x] **874. Skip settled furnaces while waiting for other batches.**

  **Priority.** Major. Follow-up audit B07 at `f2e591708`.

  **Problem and observable result.** While the companion waits for another furnace, it can walk back to a finished station and collect a new player batch outside the original order.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/cooking/minecraft/task/CollectSmeltedTask.java:514`. Every periodic wait sweep resets to the first target. At line 237 an already-settled target becomes an untracked station, so line 254 can take any new output. Item 868 tracks replacement station ownership. This item covers a new batch at a station the current order already settled.

  **Mini-plan.** Skip settled targets before the approach. Distinguish an explicit untracked station from a settled tracked job.

  **Done when.** CookingTests. Finish station A, leave B cooking and add a new output to A. The collector fetches B and leaves the new output in A.

- [x] **875. Keep villager leveling valid across its own completed trades.**

  **Priority.** Major. Follow-up audit B08 at `f2e591708`.

  **Problem and observable result.** A leveling order requiring multiple fills stops after the first child, even when the remaining authorized offer and budget are valid.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/trading/minecraft/tool/TradingTools.java:624`. All child orders use the same initial trader revision. The first filled order refreshes the trader book through `MerchantSession.java:291`. The next child has a separate order ID and is refused as stale by `MerchantAdapter.java:90`.

  **Mini-plan.** Carry the revision verified by the preceding fill into the next authorized child. Preserve checks for external revision, offer, price and available budget.

  **Done when.** TradingTaskTests. Require two different allowed offers to reach the next tier. Verify both fills and the shared cap, plus refusal after an external offer change.

- [x] **876. Preflight remaining merchant stock before exact trades.**

  **Priority.** Major. Follow-up audit B09 at `f2e591708`.

  **Problem and observable result.** An exact order can spend items on one fill even when live stock already shows the whole request cannot be met.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/trading/TradePolicy.java:44`. For exact orders, the policy computes all required fills and their total budget. It rejects exhausted offers but never compares required fills to currently remaining uses. A later short result preserves the earlier irreversible payment.

  **Mini-plan.** Reject known stock insufficiency before the first payment when partial delivery is disabled. Preserve actual receipts if stock changes after admission.

  **Done when.** TradingTaskTests. Need two fills with one live use remaining. Expect zero payment and use in exact mode and a verified one-fill receipt in partial mode.

- [x] **877. Verify live stock before reporting a restock.**

  **Priority.** Major. Follow-up audit B10 at `f2e591708`.

  **Problem and observable result.** The companion reports available stock even after the last live use was taken.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/trading/minecraft/task/WaitForRestockTask.java:74`. A cached quote with stock returns success before live inspection, prior to dimension or merchant validation. The tool and Traders menu enter the same task.

  **Mini-plan.** Require a current inspection of the exact offer and its available uses before success. Keep the cached quote for comparison only.

  **Done when.** TradingTaskTests. Cache an in-stock quote, exhaust it in the world, and issue restock via the real task factory. Success waits for verified available stock.

- [x] **878. Validate anvil rename results before spending items and experience.**

  **Priority.** Major. Follow-up audit B11 at `f2e591708`.

  **Problem and observable result.** The companion can spend XP and ingredients on a repair and report success for a repair-and-rename order whose rename was rejected.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/enchanting/minecraft/task/AnvilItemTask.java:81`. The task ignores the result of `AnvilMenu.setItemName`. Vanilla rejects an overlong filtered name. A simultaneous requested repair can still create an output that quick-move charges for at line 99.

  **Mini-plan.** Validate the name and verify the actual preview before taking output. Recognize an already-correct name without discarding a valid repair.

  **Done when.** AnvilSkillTests. Use a damaged pickaxe, one repair material and a name over the vanilla limit. Verify original name, damage, XP and material remain intact.

- [x] **879. Verify the requested crop before reporting a farm established.**

  **Priority.** Major. Follow-up audit B12 at `f2e591708`.

  **Problem and observable result.** Harvesting carrots can be reported as successful establishment of a wheat farm even when no wheat was planted or present in the worked plot.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/farming/minecraft/task/EstablishFarmTask.java:123`. Establishing a farm returns the generic FarmTask result. A generic farm pass treats unrelated harvesting or tilling as success, while the named crop limits sowing only.

  **Mini-plan.** Require a live verification of the requested crop within the actual worked plot before reporting establishment.

  **Done when.** FarmingTests. Use a plot with another crop and no viable wheat cell, then a plot with a valid wheat cell. Verify the real crop state and outcome.

- [x] **880. Try other reachable farm chests when the first cannot accept harvest.**

  **Priority.** Major. Follow-up audit B13 at `f2e591708`.

  **Problem and observable result.** A full or blocked near chest prevents unloading to an empty reachable one and can lead to repeated bag saturation.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/farming/minecraft/task/TendFarmTask.java:185`. The farm chooses the first accessible storage candidate. It ends the storage phase when that chest is unreachable or cannot accept items, without trying the next candidate.

  **Mini-plan.** Use a bounded list of candidates, actual approaches, and transfer receipts. Keep surplus when all candidates refuse it.

  **Done when.** FarmingTests. Put a full or unreachable chest nearer than an empty accessible chest. Verify harvest reaches the usable chest and seed reserve remains intact.

- [x] **881. Credit End city loot from verified on-site withdrawals.**

  **Priority.** Major. Follow-up audit B14 at `f2e591708`.

  **Problem and observable result.** Existing stock can be credited as fresh loot. Nearby unrelated storage can be treated as the source of the expedition result.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/acquisition/minecraft/task/ExploreEndCityTask.java:144`. The container run permits partial withdrawal and searches near the body. The parent credits total carried item count rather than the actual withdrawal and does not limit container selection to the verified city site.

  **Mini-plan.** Restrict source candidates to the verified structure site and use measured, attributed withdrawal receipts for progress and reporting.

  **Done when.** StructureTests. Begin with one carried item, put one in the city and more in a neighboring outside container. A request for two must report one acquired and must leave the outside storage untouched.

- [x] **882. Clean up dragon cage scaffolds after crystal destruction or cancellation.**

  **Priority.** Major. Follow-up audit B15 at `f2e591708`.

  **Problem and observable result.** Temporary blocks can remain after a cage crystal is destroyed or the fight is stopped.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/combat/minecraft/task/FightDragonTask.java:217`. The target chooser discards a destroyed crystal before the later method can enter its only cleanup-start branch. Stop clears the cleanup queue without offering a cancellation cleanup task.

  **Mini-plan.** Schedule ledger-backed cleanup when transitioning off the old crystal and give the existing coordinator a safe cancel-cleanup task.

  **Done when.** Dragon combat GameTest. Create a cage requiring scaffold, destroy its crystal and verify cleanup. Stop a second run mid-cage and preserve an externally replaced block.

- [x] **883. Keep a pet bond until release of ownership is verified.**

  **Priority.** Major. Follow-up audit B16 at `f2e591708`.

  **Problem and observable result.** An absent pet or a pet attached to another sibling can remain owned by a companion while its management record is gone.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/animals/minecraft/task/PetOrderTask.java:61`. Forget removes the owner bond before checking whether the actual animal was reassigned. The lookup sees only the acting body's level and the transfer checks only that body, while `PetBondService.java:87` can resolve the recorded dimension.

  **Mini-plan.** Resolve the actual bonded pet and verify its ownership transition before removing the bond. Leave an unavailable pet retryable.

  **Done when.** AnimalTests. Try forget across dimensions or via another owned sibling, then retry after loading. Verify one ownership transition and accurate bond state.

- [x] **884. Require a safe landing before completing a passenger boat trip.**

  **Priority.** Major. Follow-up audit B20 at `f2e591708`.

  **Problem and observable result.** A passenger trip can advance the queue without a safe arrival, including when the owner steps out halfway.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/navigation/minecraft/task/RideVehicleTask.java:358`. Owner exit before the goal returns success. The destination branch also reports success even when `leavePassengerSafely` leaves the companion seated. Boarding lacks a same-level guard for the server-wide owner lookup. The ownership and drop-attribution issue is item 869.

  **Mini-plan.** Require same-level boarding, report interrupted travel, and verify safe exit as part of arrival.

  **Done when.** BoatTests. Owner exits halfway or switches boats. A destination without safe landing stays pending or settles as blocked, and an eligible landing completes.

- [x] **885. Report a fishing shortfall when a rod breaks before the requested count.**

  **Priority.** Minor. Follow-up audit B17 at `f2e591708`.

  **Problem and observable result.** A multi-catch fishing order can be marked complete after one catch, with another rod available or with a real shortfall.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/animals/minecraft/task/FishTask.java:230`. A broken rod ends the order after one verified catch. `finish` returns success if any catch exists, even when the requested number has not been reached. Item 867 covers the integrity of the individual rod. This item covers the requested total after an actual break.

  **Mini-plan.** Use an eligible spare rod or return a typed partial result with the confirmed catches.

  **Done when.** AnimalTests. Request two catches with a nearly broken rod. Cover a spare rod and no-spare case, and check the measured result.

- [x] **886. Continue mixed storage transfers when later stacks still fit.**

  **Priority.** Minor. Follow-up audit B18 at `f2e591708`.

  **Problem and observable result.** An order can stop at an incompatible first item even though other requested items still fit.

  **Evidence and entry points.** `src/main/java/dev/friendai/task/interact/ContainerTransfer.java:47`. The take loop stops after the first stack that leaves a remainder. A wildcard take request can still fit later items into matching partial stacks. `MoveItemsTask.java:326` applies the same first-refusal strategy when depositing mixed receipts.

  **Mini-plan.** Continue bounded per-slot checks for heterogeneous items. Preserve exact receipts and return unaccepted items to their source slots.

  **Done when.** StorageTests. Use a full bag with room only in a compatible stack after a non-fitting source slot. Verify eligible items move and every remainder stays accounted for.

- [x] **887. Detect stationary mounts within the stall deadline.**

  **Priority.** Minor. Follow-up audit B21 at `f2e591708`.

  **Problem and observable result.** A fully immobilized mount can wait for the full trip timeout instead of the short stall response and safe dismount.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/animals/minecraft/task/RideMountTask.java:146`. Stall counting requires `moving()` to be true. That helper returns false when position is unchanged. The counter resets each tick for a stationary mount.

  **Mini-plan.** Count bounded lack of progress while a real movement intent is active and reset on verified progress.

  **Done when.** AnimalTests. Use a stationary mount under movement demand and a normal moving mount. Verify the short stall limit and successful control.

- [x] **888. Verify the owner's floor before ending mounted follow.**

  **Priority.** Minor. Follow-up audit B22 at `f2e591708`.

  **Problem and observable result.** A rider can dismount and report arrival directly underneath the owner on a separate platform.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/animals/minecraft/task/MountedFollowTask.java:139`. The arrival check measures X/Z only and immediately dismounts when that distance is small. Item 853 concerns on-foot long-distance arrival. This item covers horse following.

  **Mini-plan.** Check valid vertical proximity and hand off to a safe ordinary approach when the horse cannot reach the correct floor.

  **Done when.** AnimalTests. Place the owner above the horse at the same X/Z with and without a reachable connection. A lower-floor dismount cannot report arrival.

- [x] **889. Walk to ordinary menu stations without digging.**

  **Priority.** Minor. Follow-up audit B23 at `f2e591708`.

  **Problem and observable result.** A sealed station can cost route blocks before the companion learns it lacks items or XP.

  **Evidence and entry points.** `src/main/java/dev/friendai/task/interact/MenuBlockTask.java:56`. Anvil, enchanting and grindstone tasks use the default Approach, which can include terrain breaking before opening the menu or validating its inputs. Ordinary trader approach already has a no-actions option. Item 846 covers construction protection during incidental mining. This item covers ordinary interactions with menu stations.

  **Mini-plan.** Use the existing walk-without-digging approach for ordinary menu interactions. Keep deliberate terrain work on its explicit task.

  **Done when.** AnvilSkillTests. Behind a closed wall the route leaves every block untouched. An accessible route through an appropriate entrance still opens the station.

- [x] **890. Apply a requested banner pattern at a loom.**

  **Problem and observable result.** A companion can wash a banner in a cauldron, but it cannot take a carried banner to a loom and add a requested pattern in a chosen dye color. The finished banner should retain its existing layers and show the new layer.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/interaction/minecraft/task/CauldronTask.java:23` supports washing. `src/main/java/dev/friendai/features/crafting/minecraft/task/CraftTask.java:532-535` leaves loom operations unsupported. Start from the station handling in `src/main/java/dev/friendai/features/crafting/minecraft/Stations.java` and the task registration in `src/main/java/dev/friendai/features/crafting/minecraft/tool/CraftingTools.java`.

  **Mini-plan.** Resolve the banner, dye and pattern, including a required pattern item where applicable. Approach a reachable permitted loom, perform the vanilla operation and verify the resulting layer before reporting success. Preserve carried inputs if the operation is refused or canceled before the result is taken.

  **Done when.** `CraftingTests` sends the registered action to a companion with an already patterned banner, verifies the ordered layers and vanilla ingredient costs, and checks that a missing pattern item or inaccessible loom leaves the banner and dye intact.

- [x] **891. Copy, expand or lock a filled map at a cartography table.**

  **Problem and observable result.** A companion can read a carried filled map. Give it three explicit operations on a selected map so it can return a copy, expand its coverage or lock it against further updates.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/navigation/minecraft/task/ReadNavigationItemTask.java:89-115` reads map data. `src/main/java/dev/friendai/features/crafting/minecraft/task/CraftTask.java:532-535` leaves cartography table operations unsupported. Reuse station discovery in `src/main/java/dev/friendai/features/crafting/minecraft/Stations.java`.

  **Mini-plan.** Resolve the exact carried map and the operation's second input. Approach a reachable permitted cartography table and use the vanilla operation. Check the actual map data and inventory result before claiming success.

  **Done when.** `CraftingTests` exercises all three operations through the registered action. Verify matching map identity for a copy, increased scale after expansion, and locked map data after locking. An invalid operation, such as expanding a max-scale map, preserves the inputs.

- [x] **892. Write and edit signs at the owner's request.**

  **Problem and observable result.** A companion can place blocks, and construction boards have automatically generated text. An owner should also be able to ask it to put specified text on a chosen side of a reachable sign.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/construction/minecraft/tool/BuildingTools.java:28` registers block placement. `src/main/java/dev/friendai/server/construction/BuildSiteBoardService.java:431-460` writes text for managed build boards. `src/main/java/dev/friendai/features/interaction/minecraft/tool/InteractionTools.java:170` registers general block use.

  **Mini-plan.** Add a bounded sign-edit action with a target position, side and lines. Reuse the normal block approach and enforce the game's edit, wax and protection rules. Verify the selected side after saving and preserve the opposite side and the sign's appearance.

  **Done when.** `ToolTests` submits an edit through the registry and checks the chosen side and preserved opposite side. Waxed, unreachable and protected signs reject the edit and retain their original text.

- [x] **893. Write and sign books at the owner's request.**

  **Problem and observable result.** The owner should be able to give the companion text to put in a carried book and separately ask it to sign the draft with a title. The resulting book should be a readable vanilla item the companion can return using the existing handover action.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/tools/FriendaiTools.java:123-154` registers the gameplay actions and has no book-writing contributor. Start from `src/main/java/dev/friendai/features/inventory/minecraft/tool/InventoryTools.java` for carried-item actions and the existing handover.

  **Mini-plan.** Add bounded draft edits and a separate explicit signing action. Resolve the specific carried book, apply vanilla page and title limits, and use the game's book content and author rules. Verify the contents of the resulting item before reporting success.

  **Done when.** `ToolTests` submits an edit and a separate sign order through the registry, verifies that the draft stays editable until signing and that the signed book has the expected pages and title. Invalid input, a missing draft or an already signed book preserves the carried items.

- [x] **894. Build and verify a single-item redstone sorting module.**

  **Problem and observable result.** The companion can place blocks, configure some redstone components and build simple preset mechanisms. Let the owner request a sorter for one eligible stackable item, select a permitted site and get a working module that sends matching items to one chest and passes other items to an overflow chest.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/interaction/minecraft/tool/ChoreTools.java:154` registers `redstone_mechanism`. `engine/src/main/java/dev/friendai/features/construction/RedstoneMechanism.java:10-20` lists piston, dispenser and hopper presets. `src/main/java/dev/friendai/features/interaction/minecraft/tool/InteractionTools.java:170-199` supports block use and repeater and comparator settings.

  **Mini-plan.** Extend the existing mechanism flow with a bounded sorter layout. Validate the selected item, material stock, footprint and permissions before building. Use ordinary block placement, component configuration and inventory transfers. Test the circuit with both matching and nonmatching items and verify their destinations before reporting success.

  **Done when.** `ToolTests` issues a sorter request and observes real items reach the correct two chests. Missing materials and a protected or occupied footprint refuse without modifying the site. A failed sorting check cannot report a working sorter.

- [x] **895. Preserve owner stops and autonomy limits in shared objectives.**
  **Priority.** P0.
  **Problem and observable result.** A free-time objective dispatches team jobs as owner orders. A stopped sibling can start working again, and a dependent branch can ignore updated travel or building limits.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:3623,3988,4017,4077` and `src/main/java/dev/friendai/server/execution/ExecutionCoordinator.java:1162,1203,1549,2262`.
  **Mini-plan.** Carry autonomous origin through shared-objective admission, execution and restoration. Reuse the free-time eligibility and live policy checks, including explicit stop and approved places.
  **Done when.** `TeamDelegationTests` starts a milestone with a stopped sibling, rejects a route outside the approved radius, and disables building while a prerequisite runs. The sibling stays stopped, the route stays inside its limits, and the dependent build makes no world changes. An eligible owner-directed job still follows its normal path.

- [x] **896. Respect protected food stock during routine free-time acquisition.**
  **Priority.** P0. Follow-up to 833.
  **Problem and observable result.** Ordinary `get_food` can remove the last protected food from a known chest. Stock-up should take only permitted surplus and try another eligible source when necessary.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/survival/minecraft/task/GetFoodTask.java:296,452,472` and `src/main/java/dev/friendai/task/interact/ContainerTakeRun.java:189`.
  **Mini-plan.** Apply the shared surplus rule when choosing a source and immediately before the withdrawal. Keep the existing rules for explicit orders and emergency self-care.
  **Done when.** `FreeTimeTests` runs routine food acquisition with a chest at its floor and a second chest with surplus. Remove the surplus during approach in a second case. Both floors remain intact, another eligible source is tried, and verified receipts match the actual withdrawal.

- [x] **897. Bound autonomous crafting preflight and honor repeat stop conditions.**
  **Priority.** P0. Follow-up to 858.
  **Problem and observable result.** Nested repeats can multiply synchronous admission work because the simulator increments its remaining budget. Simulating every iteration also demands imaginary ingredients when the repeat's stop condition is satisfied earlier.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/FreeTimePlanGate.java:407,482,508` and `engine/src/main/java/dev/friendai/execution/queue/PlanInterpreter.java:149,197`.
  **Mini-plan.** Share a decreasing work allowance across all branches and visits. Evaluate guards that can be proven from simulated state before entry and after each iteration. Treat unresolved guards and exhausted budgets as uncertainty under the existing admission policy.
  **Done when.** `FreeTimePlanGateFallbackTest` verifies an exact work ceiling for nested repeats, zero iterations when the guard already holds, acceptance when one craft satisfies the guard, and refusal when a proven path requires unavailable ingredients.

- [x] **898. Settle shared-objective receipts while another crew order runs.**
  **Priority.** P1.
  **Problem and observable result.** A regular team order can prevent a shared objective from receiving a completed branch's receipt. Dependent work should start as soon as its actual prerequisite is verified.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:2928,2937,3649` and `src/main/java/dev/friendai/server/agent/CompanionSessions.java:2438`.
  **Mini-plan.** Route results by the existing worker and job identity. Let only the run owning the job settle its receipt.
  **Done when.** `TeamDelegationTests` overlaps a regular crew order with a shared objective for one owner. Both runs credit their own receipts exactly once, including a duplicate callback case, and the objective releases its dependent branch.

- [x] **899. Retry only outstanding shared-objective work and release stranded reservations.**
  **Priority.** P1. Depends on 898 for overlapping runs.
  **Problem and observable result.** Partial settlement can remove the job mapping while leaving the branch admitted. Dependent work then waits and material reservations continue renewing.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:3889,3943,4091,4115` and `engine/src/main/java/dev/friendai/agent/coordination/TeamObjective.java:81,152,185`.
  **Mini-plan.** Keep measured progress, return eligible remaining work to dispatch under a bounded retry policy, and settle unrecoverable branches with a visible blocker and reservation release.
  **Done when.** `TeamDelegationTests` credits 2 of 5 items, dispatches exactly 3 more, then releases the dependency once. A separate terminal refusal or cancellation releases reservations and settles dependent branches without blocking independent eligible work.

- [x] **900. Verify real supplies and placement for shared development milestones.**
  **Priority.** P1. Depends on 895, 899 and 901. Follow-up to 834.
  **Problem and observable result.** Generated development work requests a material quantity but supplies only a block ID to the placement branch. The chosen builder can lack the item and can place it beside itself. Admission can suppress later attempts even if the facility is missing.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/FreeTimeDriver.java:1384-1417`, `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:4036`, and `src/main/java/dev/friendai/features/construction/minecraft/task/PlaceBlockTask.java:99,204`.
  **Mini-plan.** Bind the objective to an approved site, quantity and physical completion rule. Assign the carrier or depend on a verified normal handover. Record progress from the resulting facility and retry the remaining deficit under a bound.
  **Done when.** `TeamDelegationTests` uses real materials with distinct supplier and builder, observes throw and pickup before placement, verifies every required block at the approved site, and repeats with a recoverable first-attempt failure. Admission or the wrong placement cannot close the milestone.

- [x] **901. Derive development milestones from live base facilities.**
  **Priority.** P1.
  **Problem and observable result.** Both bed halves count separately, and remembered shelter and storage can satisfy development after removal. The milestone should reflect the loaded world and recognize uncertainty at unloaded sites.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/DevelopmentFactsBuilder.java:49,73,114`, `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:4252`, and `engine/src/main/java/dev/friendai/agent/autonomy/DevelopmentPlan.java:304`.
  **Mini-plan.** Share facility observations for solo and team decisions. Count each bed once, verify usable shelter, measure eligible storage capacity, and retain an explicit unknown result for unloaded sites.
  **Done when.** `FreeTimeTests` verifies that two siblings still need one bed after finding a single two-block bed. Removing the known chest or shelter exposes the deficit. An unloaded site stays unknown without loading its chunk or triggering duplicate construction.

- [x] **902. Credit free-time shifts from verified effects after plan completion.**
  **Priority.** P1.
  **Problem and observable result.** A structured plan can finish after skipping its only productive action. The autonomous shift and teaching record can still report success without a verified gain.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/execution/QueueDriver.java:477,515,574` and `src/main/java/dev/friendai/server/agent/FreeTimeDriver.java:731,759,777,813`.
  **Mini-plan.** Carry verified task effects into shift settlement and evaluate the shift objective separately from the plan cursor. Preserve archives and omission reasons.
  **Done when.** `ConditionalPlansTests` preserves success when an optional step fails but the required effect holds. `FreeTimeTests` skips the only productive action and verifies that the shift and teaching record report no successful gain. Measured partial work is retained.

- [x] **903. Rearm emergency food searches when usable stock disappears.**
  **Priority.** P1.
  **Problem and observable result.** Briefly receiving food can cancel emergency acquisition until hunger changes stage. Eating and the hunger watcher also disagree about food reserved by quantity.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/survival/minecraft/HungerWatcher.java:88-133` and `src/main/java/dev/friendai/features/survival/minecraft/selfcare/AutoMealReflex.java:118-127`.
  **Mini-plan.** Use quantity-aware edible surplus in both consumers. Rearm on entry into the combined starving and out-of-usable-food state, using the existing delay, cooldown and stop checks.
  **Done when.** `HungerTests` gives and removes food before it is eaten at unchanged critical hunger, then sees exactly one delayed search. With one reserved loaf and multiple carried loaves, the companion eats a surplus loaf and preserves the reservation.

- [x] **904. Retry transient task blockers from typed causes.**
  **Priority.** P1.
  **Problem and observable result.** The retry policy derives its cause from display text. A temporarily occupied build cell can be treated as permanently unreachable even when the obstacle moves.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/execution/QueueDriver.java:68`, `engine/src/main/java/dev/friendai/agent/recover/RecoveryAdvisor.java:47,78`, and `engine/src/main/java/dev/friendai/execution/queue/JobQueue.java:58`.
  **Mini-plan.** Carry a typed cause through task completion and queue recovery, starting with temporary occupancy, unavailable chunks and policy refusals. Keep the existing text-based fallback for outcomes without a typed cause.
  **Done when.** `ConditionalPlansTests` shows a temporary obstruction clearing and the same step succeeding within its retry budget. A protected target skips retries. A unit case verifies that changing summary wording leaves the typed decision intact.

- [x] **905. Advance scheduled routines after a missed game-time window.**
  **Priority.** P1. Follow-up to 841.
  **Problem and observable result.** A phase routine returns early when its window is closed and never reaches the missed check. One missed phase can strand all later occurrences.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/RoutineDriver.java:263,425` and `engine/src/main/java/dev/friendai/agent/routine/RoutineSchedule.java:73,81`.
  **Mini-plan.** Settle missed phase windows before checking whether the routine can start. Advance to the next eligible occurrence and record the actual reason when available.
  **Done when.** `RoutineTests` covers an occupied worker and a time jump across dusk. The missed run settles once and the next eligible phase dispatches exactly once. Existing interval routines still pass.

- [x] **906. Validate a teammate's request before interrupting the donor.**
  **Priority.** P1. Follow-up to 811.
  **Problem and observable result.** An impossible item request can cancel the donor's current free-time shift before the stock, receiver capacity or permissions are checked.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:319,341,963`.
  **Mini-plan.** Perform read-only validation before interrupting work, classify conflicts that the interruption can actually resolve, and recheck mutable stock and capacity before admission.
  **Done when.** `TeamDelegationTests` verifies that malformed input, insufficient stock and a full receiver leave the donor's plan and progress intact. A valid request still preempts eligible free time and completes a physical handover.

- [x] **907. Enforce shared material reservations at allocation and transfer.**
  **Priority.** P1. Depends on 899 for terminal release.
  **Problem and observable result.** Objective reservations are summarized for the model. Separate transfer checks can allocate the same stock twice, and branches sharing a source and item can overwrite each other's quantities.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:3538,3563,3863,3893`, `engine/src/main/java/dev/friendai/agent/coordination/CrewReservations.java:55`, and `src/main/java/dev/friendai/features/coordination/minecraft/tool/HandoffValidation.java:161`.
  **Mini-plan.** Connect the existing reservations to admission and transfer checks. Attribute claims to the owning work and observed source, then consume, move or release them along with measured progress.
  **Done when.** `CrewReservationsTest` verifies additive claims of 3 and 4 for one item and allocations across multiple carriers. `TeamDelegationTests` verifies that competing work can use only surplus, a branch can spend its own claim, and cancellation frees exactly the remainder.

- [x] **908. Restore shared-objective dependencies and progress after restart.**
  **Priority.** P1. Depends on 898, 899 and 907.
  **Problem and observable result.** Local queues save team-tagged jobs, while the shared objective's dependency state is held in memory. A restart can leave the next branch, reservation and reason for waiting unavailable.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:1089,3335,3702,3816` and `src/main/java/dev/friendai/server/execution/persistence/SavedExecution.java:9`.
  **Mini-plan.** Persist bounded objective state through the existing persistence mechanism and reconcile it with restored work and verified receipts. Render that same state in Team Plan, including active branches and blockers.
  **Done when.** A `TeamDelegationTests` save-and-restore fixture restarts between verified collection and placement. The remaining branch resumes once with its stock and worker attribution intact, with no duplicate transfer or placement. The Team Plan view shows the restored dependency and reason for waiting.

- [x] **909. Add a repeatable, provider-free autonomy and teamwork scenario.**
  **Priority.** P1. Establish the baseline early. Use 900 and 908 for the completed build and restart assertions.
  **Problem and observable result.** The current autonomous assignment fixture uses wait jobs, so it can confirm ordering without noticing missing materials or misplaced construction.
  **Evidence and entry points.** `src/gametest/java/dev/friendai/test/TeamDelegationTests.java:2812`, `src/gametest/java/dev/friendai/test/TeamBenchmarkTests.java:115`, and `ARCHITECTURE.md:3124,3169`.
  **Mini-plan.** Extend the existing GameTest and measurement paths with a fixed base, two companions, a physical build, an interruption and a next milestone. Track verified work, repeated attempts without new evidence, owner interventions and session-stage tick cost.
  **Done when.** The scenario runs without a provider and produces comparable counters under fixed inputs. It fails on missing material, a wrong build site or duplicate work, and proves physical completion, restart recovery and progression to the next eligible milestone.

- [x] **910. Select an eligible background goal while the primary goal waits.**
  **Priority.** P2.
  **Problem and observable result.** The board stores background goals but the idle driver advances only the primary one. Eligible work can stay idle while the primary goal is blocked.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/goal/GoalBoard.java:223` and `src/main/java/dev/friendai/server/agent/AgentIdleTick.java:128,174`.
  **Mini-plan.** Add a bounded selection policy on the existing board that considers owner priority, deadline, prerequisite evidence and risk. Respect explicit orders and the body that owns any active plan.
  **Done when.** `GoalTickTests` covers a blocked or completed primary goal and one eligible background goal. Exactly one body starts it, an ineligible goal stays parked, and a new explicit owner order takes precedence.

- [x] **911. Park blocked milestones and reconsider them when prerequisites change.**
  **Priority.** P2. Depends on 901 and 904 for live facility evidence and typed failure inputs.
  **Problem and observable result.** The development policy can accept unavailable prerequisites, but the live caller always passes an empty set. Broad cooldowns leave the board unable to explain one blocked milestone or choose another reliably.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/FreeTimeDriver.java:784,1356` and `engine/src/main/java/dev/friendai/agent/autonomy/DevelopmentPlan.java:105`.
  **Mini-plan.** Feed verified blockers into the existing resolution, park only the affected milestone, and reconsider it when relevant stock, route or site evidence changes.
  **Done when.** `DevelopmentPlanTest` covers blocker-specific fallback and wakeup. `FreeTimeTests` supplies a blocked workshop and an eligible alternative, verifies that the alternative finishes without repeated workshop attempts, then provides the missing prerequisite and verifies one resumed attempt.

- [x] **912. Extend observed base maintenance to farms, storage and furnace fuel.**
  **Priority.** P2. Depends on 901. Follow-up to 835.
  **Problem and observable result.** Maintenance recognizes dark spots, but a full harvest chest, missing seeds or low station fuel can leave an established base idle.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/autonomy/MaintenanceFacts.java:11` and `src/main/java/dev/friendai/server/agent/AutonomyFactsBuilder.java:292-348`.
  **Mini-plan.** Observe bounded needs at approved, loaded sites and use existing task templates to restore access, seeds or fuel from verified eligible sources. Respect storage floors and site ownership.
  **Done when.** `FreeTimeTests` covers a full harvest chest with a permitted alternative, a known crop with a seed deficit and a working furnace low on fuel. Each need settles from world evidence, healthy sites cause no duplicate jobs, and inaccessible or foreign sites remain untouched.

- [x] **913. Prepare autonomous expedition kits before leaving base.**
  **Priority.** P2.
  **Problem and observable result.** A resource-search activation can be the first point that reports missing light, tool durability or other supplies. The plan should secure feasible prerequisites and preserve return stock before departure.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/acquisition/minecraft/task/SearchResourceTask.java:249` and `src/main/java/dev/friendai/server/agent/FreeTimePlanGate.java:221`.
  **Mini-plan.** Reuse the expedition kit policy during plan preparation and before departure. Include only feasible supply actions in the existing plan and keep required return supplies available.
  **Done when.** `FreeTimeTests` scripts a dusk departure with missing torches or insufficient tool durability. The companion replenishes eligible supplies before leaving or reports the blocker and stays put. An already-equipped companion departs without a redundant supply job and preserves the return allocation.

- [x] **914. Measure and bound repeated base observations across siblings.**
  **Priority.** P2. Use 909's comparison setup.
  **Problem and observable result.** Body-local caches can make siblings repeat the same facility scans around one home. The current tick impact is unmeasured.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/AutonomyFactsBuilder.java:65,225,369` and `src/main/java/dev/friendai/world/block/BlockSearch.java:97`.
  **Mini-plan.** Measure matching baseline scenarios with one, four and eight siblings. If duplicate scans are material, share loaded-site observations and bound the combined inspection budget while keeping inventories and conditions body-specific.
  **Done when.** `TeamBenchmarkTests` or its measurement fixture records block visits and session-stage p95/p99 using the same world, settings and sample counts before and after. If changed, scans scale with distinct sites under the chosen budget, and a world mutation invalidates shared observations without mixing body facts. Record measured evidence if the baseline already meets the goal.

- [x] **915. Preserve order details across clarifications and corrections.**
  **Priority.** P1.
  **Problem and observable result.** The current clarification mechanism binds answers to an intent and named options. Extend order corrections so a short change to one parameter keeps the original target, location, restrictions and remaining work.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/turn/PendingClarifications.java:51,63,169`, `engine/src/main/java/dev/friendai/agent/route/TurnRouter.java:18,82`, and `engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:2691,3348`.
  **Mini-plan.** Carry the accepted order fields through the existing intent and clarification flow. Apply an unambiguous correction to the matching pending or active order, revalidate its changed plan, and ask about the missing field when multiple targets fit.
  **Done when.** `PendingClarificationsTest` and `CompanionBrainPlannerTest` script a chest-by-the-furnace order followed by “make it double.” Only size changes. With two qualifying furnaces, one targeted question is asked and no placement is queued before the answer. An unrelated answer or a replaced order cannot approve the original action.

- [x] **916. Verify the world facts that determine the next plan choice.**
  **Priority.** P1.
  **Problem and observable result.** The planner already receives perception and remembered evidence. A choice between routes or resources should probe the specific uncertain fact that could change the decision.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/CompanionPerception.java:34,64`, `engine/src/main/java/dev/friendai/agent/plan/PlannerInput.java:311`, and `engine/src/main/java/dev/friendai/agent/verify/VerifiedEvidence.java:16,34`.
  **Mini-plan.** Distinguish current observation, memory and unknown state in existing planner inputs. Reuse an authorized, bounded inspection before committing to a method when the answer can change the plan. Ask one focused question when the owner alone can resolve it.
  **Done when.** `PerceptionTests` and a scripted planner scenario use the same remembered chest with coal present, removed and inaccessible. With access, the plan uses the observed stock or changes source after finding the chest empty. Inaccessible stock remains unknown and cannot authorize withdrawal. Record inspections and questions, and require no extra probe when the stock was already verified.

- [x] **917. Compare acquisition methods by trip time, readiness and risk.**
  **Priority.** P1. Use 916's evidence distinction for remembered sources.
  **Problem and observable result.** Acquisition already ranks candidates by cost. A useful comparison must account for the complete trip, actual tool durability, expected yield and exposure before choosing between available alternatives.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/acquisition/ObtainPlanner.java:321,482,742,1370,1430` and `engine/src/main/java/dev/friendai/features/acquisition/WorldFacts.java`.
  **Mini-plan.** Extend the existing bounded ranking with comparable outbound and return costs, readiness, uncertainty and danger. Filter unavailable and disallowed options first and retain stable ordering when scores tie.
  **Done when.** `ObtainPlannerLocalComparisonTest` supplies carried coal, local charcoal ingredients and a remembered vein for a torch order. Vary only stock, dusk or pickaxe durability and assert the corresponding feasible choice. `ObtainTests` compares active ticks, travel and verified production against the current ranking with the same arena and inputs.

- [x] **918. Repair only the remaining work affected by changed facts.**
  **Priority.** P1. Use 916 for revalidation and 904 for typed blockers.
  **Problem and observable result.** A lost station or route can invalidate some remaining steps after useful work has already finished. Keep the completed effect and recover the affected dependency chain.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/execution/queue/PlanPatchPolicy.java:42,98,118`, `engine/src/main/java/dev/friendai/agent/plan/PlannerStaleCheck.java`, and `engine/src/main/java/dev/friendai/agent/plan/ReplanBudget.java:21,36`.
  **Mini-plan.** Reuse the plan patch and replan budget. Identify which pending actions depend on the invalidated fact, verify stock and committed progress again, and patch the eligible remainder. Preserve independent jobs and enforce the original order limits.
  **Done when.** `PlanPatchPolicyTest` and `PlannerTests` remove a selected workbench after material collection. The companion switches to an eligible alternative, never recollects the verified stock, and completes the requested result. If no station is available, the plan reaches a concrete blocker within its budget while unrelated work stays eligible.

- [x] **919. Combine compatible errands into one trip.**
  **Priority.** P1. Use 917's route estimate and respect 907's reservations.
  **Problem and observable result.** Compatible nearby jobs can require separate trips. Combining their travel should reduce movement while preserving each order's timing, authority and verified outcome.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/execution/queue/QueueOptimizer.java`, `engine/src/main/java/dev/friendai/execution/queue/JobQueue.java:1059`, and `src/main/java/dev/friendai/server/execution/QueueDriver.java:380`.
  **Mini-plan.** Compare a bounded set of ready errands by route overlap, deadline, capacity and reservations in the existing queue. Share travel while retaining separate physical interactions, job IDs and receipts. Break the grouping when a higher-priority order or live change requires it.
  **Done when.** `QueueTests` runs seed pickup and food drop-off at nearby sites with identical starting positions. The combined run travels fewer blocks than the separate baseline and verifies both outcomes independently. A full destination, urgent order or insufficient carrying capacity still leaves eligible independent work runnable.

- [x] **920. Learn recovery lessons from verified interventions.**
  **Priority.** P2. Depends on 904 for typed causes.
  **Problem and observable result.** The incident book already tracks attempted remedies. Durable advice should describe the action that actually cleared an obstacle and the conditions where that advice applies.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/recover/RecoveryIncidentBook.java:36,88,354` and `engine/src/main/java/dev/friendai/agent/verify/OutcomeChecker.java`.
  **Mini-plan.** Extend the existing incident-to-learning path with the failed condition, scoped evidence, attempted remedy and verified outcome. Update or retire advice when a new observation contradicts it.
  **Done when.** `RecoveryIncidentBookTest` and `CompanionBrainRecoveryIncidentTest` distinguish an unrelated success from an actual workaround. In a scripted repeat of an obstructed route, the verified workaround avoids the earlier failure; opening the original route removes the stale preference for the detour.

- [x] **921. Retrieve relevant memories across paraphrases and changed preferences.**
  **Priority.** P2.
  **Problem and observable result.** Memory ranking requires token overlap even when a remembered place or preference is referred to in different words. A stale preference can also compete with its owner's correction.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/memory/retrieval/MemoryRetriever.java:56,151,186` and `engine/src/main/java/dev/friendai/features/memory/MemoryBook.java`.
  **Mini-plan.** Use existing entity and place references, bounded synonym matching and current conversation context alongside text scores. Rank explicit, applicable corrections ahead of older conflicting facts. Keep audience and owner permissions during retrieval.
  **Done when.** `MemoryRetrievalTest` retrieves the same food chest through a paraphrase and a query in a second supported language. After the owner changes the storage place, the old location loses priority. Unrelated or inaccessible memories stay out of the selected context.

- [x] **922. Assign teammates by expected completion time and handover cost.**
  **Priority.** P2. Depends on 895 and 907 for branch eligibility and stock claims.
  **Problem and observable result.** The crew already records verified work experience. Assignments should also consider each body's location, equipment, current commitments and the cost of handing off the result.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/coordination/WorkExperience.java:29,145` and `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:4036,4077`.
  **Mini-plan.** Rank the bounded set of eligible workers in existing dispatch, using readiness, travel, tool condition, availability and transfer effort. Preserve authority and stable tie-breaking. Rerank only uncommitted work when conditions change.
  **Done when.** `TeamDelegationTests` assigns a mine leg to an equipped worker near the mine and a station leg to a worker near base. After varying only the miner's availability or tool condition, the assignment changes to a feasible worker or names the blocker. Verify actual delivered items and elapsed ticks against the same roster-order baseline.

- [x] **923. Share scoped, expiring world observations across teammates.**
  **Priority.** P2. Depends on 916 for evidence freshness and verification.
  **Problem and observable result.** A useful observation such as a blocked farm entrance should inform the next worker, with enough context to avoid treating stale reports as permanent world state.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/CompanionPerception.java:64,135`, `engine/src/main/java/dev/friendai/features/acquisition/WorldFacts.java`, and `engine/src/main/java/dev/friendai/features/knowledge/ResourceSite.java`.
  **Mini-plan.** Extend existing crew perception or resource-site evidence with source, site, dimension, observed tick and verification scope. Share only relevant authorized observations and refresh or invalidate the observation when contradicted.
  **Done when.** `TeamDelegationTests` has one sibling observe a blocked farm entrance and another choose a verified alternate route without repeating the failed approach. Opening the entrance supersedes the older report. The same coordinates in another dimension and another owner's private observations do not affect the route.

- [x] **924. Apply standing owner agreements with explicit scope and exceptions.**
  **Priority.** P2. Use 915 for order scope and 921 for contextual recall.
  **Problem and observable result.** A preference, a one-project exception and a mandatory stock rule should each affect the decisions the owner intended, including after reload.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/memory/MemoryActions.java`, `engine/src/main/java/dev/friendai/features/memory/MemoryBook.java`, and `engine/src/main/java/dev/friendai/agent/autonomy/AutonomySettings.java`.
  **Mini-plan.** Resolve duration, scope and authority in the existing memory and settings flows. Use actual autonomy and spending policy for mandatory restrictions, memory for preferences, and the active order for a scoped exception. Support changes and revocation without applying preferences to unrelated owners or projects.
  **Done when.** `MemoryActionsTest` and `FreeTimeTests` establish spruce as a default, apply oak to one shed, and verify spruce remains the next suggestion. After the owner protects spruce stock in the selected chest and reloads, a routine cannot spend protected stock. Explicitly changing the agreement affects subsequent decisions within its scope.

- [x] **925. Keep crew conversation topics answerable by the addressed teammate.**

  **Problem and observable result.** Friendai 0.453.0 handed Fen an owner-facing question as the topic of a teammate opener. Fen asked Rune to ask the owner what to do next, and Rune used the crew channel to decline without ever putting the question to the owner. Crew openers should yield a short line or a question the addressed teammate can answer from their own knowledge. Owner-facing questions should use the existing owner conversation path when eligible.

  **Evidence and entry points.** In `Test Mod` session `session-231314-5ba0a5.jsonl`, seq 29 (cause 27) assigns the owner-facing topic, seq 36/42 sends it to Rune, seq 39 (cause 37) receives it, and seq 60/67 sends the refusal back to Fen. Both teammate messages were delivered. `SocialDirector.java:398,411,463,475,885-922` admits owner-facing fallback topics for both crew-opening paths. `TopicBank.java:33` defines the observed topic. `CompanionBrain.java:1080-1091,3130-3149` restricts the exchange to the addressed teammate and permitted reads.

  **Mini-plan.** Make the existing topic selection respect its audience in both crew-opening paths. Keep verified crew topics and use only teammate-answerable fallbacks. If no eligible topic exists, skip the crew opening. Preserve the shared cadence and existing owner-facing dialogue. Tell the model to address the chosen teammate directly and avoid requests to relay a question to the owner.

  **Done when.** Extend `SocialOpeningTests` with three idle companions and no verified shared results. Assert that the selected crew opener never receives an owner-bank question and that an eligible owner-facing turn can still ask it directly. Keep the existing crew cadence and verified-topic coverage green. In a live repeat, verify that the Fen/Rune ask-and-refuse exchange no longer appears.

- [x] **926. Keep automatic following from spending carried materials on path supports.**

  **Problem and observable result.** After a delegated collection job finishes, the default follower can use the newly carried material to pillar or bridge toward its owner. The owner reported this after Lemon collected oak logs and followed them up a tree. Automatic following should use an existing walkable route or wait at a safe reachable position, preserving the haul for later work.

  **Evidence and entry points.** In `Test Mod` session `session-231314-5ba0a5.jsonl`, seq 389 (cause 233) records 9 oak logs carried against a target of 6, seq 390 verifies the collection, and seq 392 starts automatic `follow` on the same body. Thirteen sampled routes report zero planned placements. A later inventory read at seq 1340 shows 3 oak logs after intervening tasks and crafting (seq 1306, 1328 include oak planks). This does not isolate follow placement. `ExecutionCoordinator.java:1571-1621,2834-2859` starts the quiet follower and builds its reserve from unfinished local work. `FollowTask.java:135` uses the placement-enabled constructor at `MoveHelper.java:63-72`. `Navigator.java:176-177,735-736` budgets available carried material. `PathExecutor.java:493-524` spends one eligible block per successful transient placement. The long-distance outbound `ResourceJourney.java:93` already disables route placement.

  **Mini-plan.** Use the existing placement permission to make quiet default following movement-only. Retain normal pathing around obstacles and bound waits and retries at a safe reachable stance. Keep explicit movement orders and emergency reflexes on their current policies.

  **Done when.** Add a `PathingTests` regression that completes oak collection, resumes quiet follow with the logs carried and places the owner on a raised platform with no walkable route. Assert that no support is placed and the inventory count stays intact. Make a walkable route available and verify the companion resumes following on foot.

- [x] **927. Require a trapdoor to start crawling into a dry passage.**

  **Problem and observable result.** Item 779 added one-block passages and correctly gives a crawling body a low hitbox. The navigator can also start crawling from an upright stance simply because the next cell has a low ceiling. The owner observed a companion going through a dry one-block opening without using a trapdoor. An upright companion may start crawling into a dry passage only by using a correctly positioned trapdoor that closes over it. If there is no usable trapdoor, it should take another legal route or wait. After entering through the trapdoor, it can cross the passage and stand back up.

  **Evidence and entry points.** The report concerns Friendai 0.453.0 boot `5ba0a5`; the owner session and game log do not identify the exact movement step. `Standable.java:24-36` checks supported clear feet and a blocked head. `MoveGenerator.java:177-187` admits an entry based on that geometry and an upright exit. `PathExecutor.java:583-590` then sets crawling directly, and `CompanionBody.java:238-249` applies the low `SWIMMING` pose. The dry all-stone fixture in `NavigatorStateTests.java:396-423` explicitly expects this behavior. Follow-up to 779 and to the vanilla gameplay rule in AGENTS.md.

  **Mini-plan.** Separate crawl entry from continuation in the existing navigation and live step checks. Require a reachable trapdoor positioned to lower the body when closed. Use the existing vanilla interaction path to close it and verify that the interaction put the companion into the low pose before advancing. Respect reach and protection. Keep a safe exit for a body already in a low passage, restore the standing pose once clear, and preserve swimming behavior.

  **Done when.** Update `NavigatorStateTests` with a plain dry opening, a usable trapdoor, and a trapdoor that cannot lower the body because it is misplaced or the interaction is denied. Assert that only the usable trapdoor closes over the companion and lets it enter, reach the far side and stand back up. In the other cases, the companion stays upright and takes a legal detour or waits.

- [x] **928. Gather wheat seeds from nearby grass before searching for crops.**

  **Problem and observable result.** Rune's order to gather 8 wheat seeds chose a search for the wheat crop block, walked search viewpoints and returned without gathering any seeds. It retried the same source after a timeout; the later short-grass cut job waited behind the restarted acquisition. Where reachable, observed grass can supply seeds, work should begin there and count actual pickups. A failed wheat sweep should not be restarted immediately when a different local source is available.

  **Evidence and entry points.** Friendai 0.453.0, `session-231314-5ba0a5.jsonl`. Seq 1180/1235 records the order and the obtain-and-deliver plan. Seq 1254 (child span 1253, cause 1251) targets `minecraft:wheat`; seq 1552 ends a surface sweep after four viewpoints and 143 blocks of travel, then seq 1553-1557 widens the same search. Seq 2123 times out at 3978 active ticks, still 0/8. Seq 2167-2170 starts the same target after replanning. Seq 2241-2243 queues short-grass cutting behind the retry; seq 2398-2404 shows another failed local sweep and immediate repetition. The parent says “explore down” but the child explicitly records a surface strategy and zero excavation. Exact local grass facts were not logged. `DropIndex.java:294-313,354-419` indexes observed loot, `WorldScan.java:95-108` builds nearby provider counts, and `ObtainPlanner.java:603-640,1343-1379` admits and ranks individual candidates. `MinecraftObtainSubtaskFactory.java:95-106` resolves that selected block via automatic resource search. `ResourceSearchTests.java:43-63` already verifies that the item-level seed resolver includes short grass and fern under the surface strategy, but does not exercise `obtain_item`.

  **Mini-plan.** Reproduce the normal acquire path with the real drop index and confirmed reachable grass. Check local evidence, stochastic yield and source ranking before choosing the narrowest fix. Use the existing surface-plant sources and measured pickup path. When no nearby source is viable, try a bounded search for an eligible seed-source family and retain failed-source evidence across an immediate retry. Make the acquisition phase text match the strategy actually used.

  **Done when.** Add an `ObtainTests` or `ResourceSearchTests` regression using the normal `obtain_item` entry, a reachable patch of grass and no wheat crops. Assert that grass is selected and broken before any expedition and success is credited only to actual seed pickups. A fixture with no reachable source settles within the search budget without immediately starting the same crop sweep, and the reported strategy matches execution.

- [x] **929. Set each companion's follow target and regroup with the leader after delegated work.**

  **Problem and observable result.** Item 818 already lets the owner issue chat or voice orders to follow the owner, the leader role, or a named companion, and lets the leader order nearby teammates to follow it. Those commands start a follow task. The owner's menu exposes a follow toggle, and default following still starts toward the owner. Give the owner a per-companion follow target in the companion menu: owner, current leader, named same-owner companion, or stay. Keep that choice across ordinary work and reload. When the main companion delegates a job, a worker without an explicit owner choice should automatically regroup with the assigning leader after completing the assignment and follow that leader while idle.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/chat/FollowOrders.java:150-165`, `src/main/java/dev/friendai/server/agent/chat/TeamOrdersHandler.java:309-425` and `src/main/java/dev/friendai/features/navigation/minecraft/task/FollowTask.java:135-181` already resolve explicit named and leader-role targets. `src/client/java/dev/friendai/client/ui/SettingsTab.java:96-103,135-139` sends the boolean `SetFollowMode`, and `src/main/java/dev/friendai/entity/CompanionLifeData.java:198` holds that choice at owner scope. `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:1823,2928-2994` admits and settles delegated jobs; `src/main/java/dev/friendai/server/execution/ExecutionCoordinator.java:2834-2859` starts the owner-targeted default. In `session-231314-5ba0a5.jsonl`, seq 390 confirmed Lemon's assignment from Fen and seq 392 immediately started default follow. Existing explicit follow scenarios are in `CompanionSiblingTests.java:1831,1896,1957`. The new behavior has not been run in game.

  **Mini-plan.** Reuse the existing follow target resolution, server-owned companion state, synced menu data and navigation. Store the owner's per-companion selection compatibly with existing saves and make the menu show the selected target. Keep the existing chat and voice commands as shortcuts. Carry the assigning leader's identity through existing delegation settlement and make verified completion set an idle regroup target once the worker's remaining work permits it. Respect the owner's explicit selection, stop, hold and newer orders. A leader-role selection tracks promotions, a named assignment keeps the same name, and automatic regroup follows the assigning companion only while it is still the leader. Wait safely if that body is temporarily unavailable, and clear stale or invalid targets. Refuse self-targets and follow cycles. Keep navigation physical and apply the idle material-spending restriction from item 926.

  **Done when.** `CompanionSiblingTests` sets distinct targets for two followers through the menu request, verifies their actual movement toward distinct companions and checks reload, promotion, stay and cycle refusal. `TeamDelegationTests` puts the owner and leader in different directions, completes verified work and confirms the idle worker follows its assigning leader without a second order. The worker finishes other queued work first, keeps an explicit owner choice, and does not auto-regroup after failure, cancellation or an owner stop. A manual menu check shows the selected target and confirms changing it affects only the selected companion.

- [x] **930. Let idle companions ask their leader or owner for work.**

  **Problem and observable result.** Companions can offer chores or casually ask the owner what to do next, and a leader can already delegate concrete queueable work. An idle companion needs a direct request for an assignment when it has no runnable work or active free-time goal. A worker should ask its own leader if they can hear each other, otherwise ask the owner directly if reachable by the normal dialogue rules. The leader should ask the owner when it has nothing to do. A reply such as “collect some oak” should reach the companion who asked and use the normal order path. An authorized leader can hand the requester a feasible task from existing work. With no suitable assignment or reply the companion remains idle and can ask again only after a cooldown.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/social/TopicBank.java:33-37` already has casual owner help topics, and `src/main/java/dev/friendai/server/agent/social/SocialDirector.java:381-422,436-480,505-570` selects owner and teammate openings and offers. `engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:1070-1096,3129-3136` bounds regular teammate conversation to talk and reads, so a normal crew question does not become an assignment turn. `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:1823-1897` validates the leader, worker and readiness for delegation. `src/main/java/dev/friendai/server/agent/chat/ConversationRouter.java:144-189` already routes eligible pending answers. This extends item 817's dialogue, uses item 925's audience boundary, and complements item 929's regrouping after completion.

  **Mini-plan.** Add a work-request intent to the existing social cadence. Let the server select one eligible idle speaker and the correct addressee, share the existing crew-wide cooldown, and bind an owner reply through the existing pending-question flow. Let a leader answer through bounded, authorized delegation using existing objectives and worker readiness. Asking grants no new authority and does not invent a job. Honor quiet settings, owner stop or hold, and current safety and work checks. Clear stale requests after a reply, expiry, an assignment or a newer order. Avoid duplicate requests and chains in which companions ask each other to ask the owner.

  **Done when.** `SocialOpeningTests` verifies that an idle worker asks an eligible leader once, falls back to asking the owner directly when the leader is unavailable, and that an idle leader asks the owner. A short owner reply in chat or voice reaches the asker. `TeamDelegationTests` verifies that a feasible leader response queues exactly one authorized assignment for the requester. Verify that working, quiet, held or unsafe companions do not ask, and that no-work replies, silence and multiple idle companions respect the shared cooldown without duplicating requests.

- [x] **931. Craft basic tools automatically when they speed up gathering.**

  **Problem and observable result.** A companion equips a suitable tool it already carries, and acquisition can craft a tool required for the drop. When the resource can be gathered by hand, ordinary work can continue without preparing the tool that would make it much faster. For example, an empty-handed companion should collect the few starter logs it needs, craft and equip an affordable axe, and then use it to complete a substantial wood order without a separate instruction. Reuse an adequate carried tool. For a small job or when preparation is infeasible, hand gathering remains available wherever it can produce the requested drop.

  **Evidence and entry points.** `src/main/java/dev/friendai/world/block/BreakAction.java:97` calls `ToolSelector.equipBest` from carried items. `src/main/java/dev/friendai/features/acquisition/minecraft/search/DropIndex.java:354-367` classifies hand-breakable sources as `ToolNeed.HAND`, and `engine/src/main/java/dev/friendai/features/acquisition/ObtainPlanner.java:777-781,818-845,1357-1381` prepares tools for the source's required tier. `src/main/java/dev/friendai/features/mining/minecraft/task/FellTreeTask.java:755-763` executes felling through the same breaker. Local collection efficiency is separate from expedition readiness in item 913.

  **Mini-plan.** Compare expected gathering time at the requested scale against the cost of making and reaching the station for an affordable tool. Start with axe, pickaxe and shovel where they help. Reuse the acquisition and vanilla crafting paths, including a bounded hand-gathering bootstrap when it pays off. Account for tool durability, available materials and permitted sources. Put preparation inside the same gathering work so direct orders and delegated jobs benefit without another model turn, a second queue or a recurring churn of tools.

  **Done when.** `ObtainTests` and `TreeFellingTests` start a substantial wood order with no axe, provide reachable starter materials, and verify real recipe costs, axe equip and use, and delivery of the requested wood. Compare elapsed active ticks with the same hand-only fixture. Separate cases verify that a short collection skips unnecessary crafting and a carried adequate axe is reused. A blocked station or unavailable material settles through the ordinary fallback or a concrete blocker without repeated crafting attempts.

- [x] **932. Prepare and recover cheap scaffold blocks for tall trees and similar jobs.**

  **Problem and observable result.** Tall-tree felling already plans a climb, counts dirt and cobblestone surplus, and takes down its own scaffold. A viable climb can still be rejected because the companion arrived without enough supports, even with reachable dirt nearby. Before climbing, estimate the actual shortfall, obtain an appropriate small supply of cheap blocks, and complete the job with those blocks. Reuse carried dirt or comparable cheap supports, recover actual drops from temporary scaffolds when safe, and preserve the wood harvest and reserved project stock.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/mining/minecraft/task/FellTreeTask.java:245-281,499-538,667-683,967-1000` filters climbs against carried stock, checks the climb again and tears down the scaffold. `src/main/java/dev/friendai/world/block/Scaffold.java:128-132,625-646` counts and chooses dirt or cobblestone beyond existing reserves. `src/main/java/dev/friendai/world/movement/Navigator.java:390-428,553-571` and `MaterialGatherer.java:103-126` already do bounded local acquisition for navigation supports. `TreeFellingTests.java:522-554` supplies dirt up front and checks that the scaffold is removed. Item 926 covers passive following and item 913 covers expedition kits.

  **Mini-plan.** Estimate support demand from the reachable climb before rejecting it for missing stock. Reuse the existing cost and reservation rules plus bounded material gathering to collect only the deficit and safe reusable surplus from permitted nearby sources. Prefer safe access from the ground where sufficient, then low-cost stable blocks such as dirt or cobblestone. Avoid protected ground, route supports and reserved supplies. Use the existing placement ledger and actual pickup to recover temporary supports where safe. If no eligible supply exists, settle with the quantity shortfall or a valid ground-level alternative.

  **Done when.** `TreeFellingTests` gives a companion no supports, a tall tree and permitted reachable dirt. Assert that it actually gathers dirt before climbing, cuts and collects the high logs, removes its temporary scaffold and recovers any safely reachable support drops. Repeat with sufficient carried dirt, with protected nearby dirt, and with reserved or absent supplies. Verify that sufficient stock skips gathering, protected and reserved blocks stay intact, and no eligible supply produces a bounded fallback or blocker. Check that ordinary following does not spend the work stock.

- [x] **933. Match the owner's careful pace while following.**

  **Problem and observable result.** Automatic following regulates sprinting by distance and movement mode. A player sneaking along a ledge or moving carefully through a crowded spot can still be followed by a companion trying to catch up at full speed. In automatic pace, a grounded companion following a sneaking owner nearby should slow down and avoid starting a running jump. When the owner stands up, ordinary pace should resume.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/navigation/minecraft/task/FollowTask.java:192-218,253-254` passes the follow distance to `src/main/java/dev/friendai/world/movement/MoveHelper.java:119-122`. `src/main/java/dev/friendai/world/movement/Pace.java:30-55` considers the companion's crouch and route run-up request, while `engine/src/main/java/dev/friendai/foundation/movement/PacePolicy.java:14-29` uses distance and mode. Neither follow input carries the owner's sneak state.

  **Mini-plan.** Feed a bounded nearby-owner sneak signal into the existing pace and follow-route rules. Use a slow walk or wait if the current step needs a running start. Clear the override on target change, stand-up or follow stop. Keep explicit pace choices and independent work outside this behavior.

  **Done when.** `PathingTests` follows a grounded owner who begins sneaking while the companion is catching up. Verify that automatic following slows, does not initiate a running jump, and resumes ordinary pace after the owner stands. Check that a separate direct movement task is unaffected.

- [x] **934. Acknowledge a received gift with a small nod.**

  **Problem and observable result.** Taking an owner gift can earn a pleased expression through the bond ledger when it awards a point. Existing idle nods are random. After a confirmed gift pickup, the receiving companion should briefly look at the nearby giver and nod when it has a free moment. A refused, unreachable or full-inventory pickup should never trigger the gesture.

  **Evidence and entry points.** `src/main/java/dev/friendai/server/companion/CompanionPickup.java:60-71` knows how many items entered the bag. `src/main/java/dev/friendai/entity/CompanionEntity.java:1578-1583` records bond and mood. `src/main/java/dev/friendai/entity/CompanionBody.java:184-229` already owns safe idle gestures and gaze.

  **Mini-plan.** Set one short-lived nod request from a positive receipt and consume it through the existing gesture path when the giver is nearby and the companion is free to look. Respect the idle gesture setting. Rate-limit repeated small drops and expire the request if work, combat or departure makes the cue stale.

  **Done when.** Extend the owner-gift fixture in `HungerTests` or `SocialBondTests` to verify one nod request after real pickup and none when the bag is full, the drop never reaches the bag, or gestures are off. Manually check that the receiving body acknowledges the nearby giver without a chat line or a movement interruption.

- [x] **935. Avoid wasting food when a small snack would do.**

  **Problem and observable result.** The ordinary eat action already chooses the smallest safe food if every option would overfill the hunger bar. Automatic meals have a separate ranking that can choose the most filling food in that same case. When the companion chooses a meal automatically, it should make the same economical choice among eligible items and keep the larger meal for later.

  **Evidence and entry points.** `src/main/java/dev/friendai/world/food/Food.java:61-104` ranks meals by fit, nutrition and saturation. `src/main/java/dev/friendai/features/survival/minecraft/selfcare/AutoMealReflex.java:119-137` filters reserved and unsafe food, but its positive nutrition score also favors bigger meals when none fits. Item 903 covers emergency acquisition and quantity-based reservations separately.

  **Mini-plan.** Reuse the same ranking for automatic and explicit best-food selection while keeping each caller's eligibility rules. Keep the existing golden-apple emergency path and honor an explicitly named food.

  **Done when.** `HungerTests` provides two eligible foods larger than the missing hunger and verifies that the automatic meal consumes the smaller one. With two meals that fit, it takes the more filling one. A reserved snack and a named-food order retain their respective behavior.

- [x] **936. Find a firm landing instead of jumping onto planted rows.**

  **Problem and observable result.** Normal pathing already prefers to walk around farmland. Jump landings still share the same finite farm cost as ordinary footfalls, and that cost is waived on a goal cell. A companion following through a farm or approaching a target on a row should choose a safe landing off tilled soil and approach on foot, or wait when every landing would risk trampling the plot.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/foundation/spatial/MoveGenerator.java:235-264,842-860` offers jump landings and applies the generic farm preference at edge emission. `src/main/java/dev/friendai/world/movement/LevelCellView.java:212-224` already marks sensitive soil and crops. `engine/src/test/java/dev/friendai/foundation/spatial/FarmlandAvoidanceTest.java:57-69` covers an ordinary walking detour.

  **Mini-plan.** Use the existing sensitive-cell facts to exclude risky jump or drop landings on tilled soil during ordinary travel. Keep gentle walking access to plots and allow a safe alternate stance within interaction reach. Recheck the live landing before starting the jump if the world changed.

  **Done when.** `FarmlandAvoidanceTest` verifies that the shortest jump onto tilled soil loses to a firm landing plus a walking approach. A `PathingTests` fixture checks that the companion reaches a nearby farm target and the farmland and crops stay physically intact. If only a risky landing remains, the normal route waits or fails within its existing budget.

- [x] **937. Keep a normal walking pace on short, unobstructed approaches.**

  **Problem and observable result.** The owner reports that the companion creeps toward a nearby target. The last ground path step always uses the same fixed braking curve as a fast arrival. It starts braking 2.3 blocks from the node center and requests 61% speed at 1 block, 46% at half a block, and 40% at 0.3 blocks or closer. A short approach can therefore be slow from its first step. Near a clear target, walk at a natural pace and brake only when required to stop inside the actual arrival allowance.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/foundation/movement/PathSteering.java:28-33,65-91` computes the multiplier. `src/main/java/dev/friendai/world/movement/PathExecutor.java:641-661` feeds it into ground movement. `src/main/java/dev/friendai/world/movement/MoveHelper.java:144-166,183-222` separately aligns the real body after node arrival. Existing `PathSteeringTest.java:86-120` and `PathingTests.java:2544-2580` pin braking at corners, but not the speed of a nearby arrival.

  **Mini-plan.** Separate terminal braking from corner braking within the existing steering and arrival policies. Use measured horizontal motion, the remaining distance to a valid stopping position and route clearance to keep short walks responsive. Preserve deliberate sneak, tight turning, obstacle and landing checks.

  **Done when.** `PathSteeringTest` verifies that a walking body is not immediately clamped to terminal speed on a clear short leg. `PathingTests` compares ticks to arrive and peak overshoot before and after from 0.5, 1, 2 and 4 blocks on flat ground for point and interaction targets. Keep the existing fast corner fixture green and verify clean stops beside an edge and a wall.

- [x] **938. Route to a position that can actually reach the moving interaction target.**

  **Problem and observable result.** An entity can be close in distance while a fence, a corner or a height difference blocks contact. The shared approach finds a point near the entity, then switches to direct horizontal steering. If it reaches the distance allowance without contact, it can give up even when a short walk around the obstruction would work. If the entity moves to another floor during alignment, the direct steering can keep following its X/Z coordinates instead of finding stairs.

  **Evidence and entry points.** `src/main/java/dev/friendai/world/movement/EntityApproach.java:23-81` routes to the target position and switches to direct `MoveHelper.align`. `MoveHelper.java:200-222` holds the body's current Y. `EntityApproach.java:85-99` already guards contact. Item 848 protects the interaction itself; the gap is finding a better stance automatically.

  **Mini-plan.** Search for a nearby reachable stance satisfying interaction distance and clear contact. Reuse the block approach's reach goal concepts and the existing navigator. Replan within the current budget if the target changes floors or the final stance loses contact. Keep the live interaction check.

  **Done when.** `EntityApproachTest` and a focused `PathingTests` or `BoatTests` fixture cover an entity beside a fence opening and one that walks up a step during the approach. Verify actual arrival on the reachable side, no interaction through the barrier, and bounded failure when no stance exists.

- [x] **939. Stop terrain edits on an obsolete route while a moving target is replanned.**

  **Problem and observable result.** Keeping an old walking route briefly while a new one is computed avoids stuttering. The old executor can also continue a planned break or placement during that overlap, even though its destination has moved. When the target changes direction, the companion should preserve safe walking momentum where useful and stop stale world edits until the new route justifies them.

  **Evidence and entry points.** `src/main/java/dev/friendai/world/movement/Navigator.java:264-295,333-347` keeps the previous executor active during a replacement search. `src/main/java/dev/friendai/world/movement/PathExecutor.java:292-315,412-526` lets that executor break and place blocks. `NavigatorStateTests.java:48-80` covers an immediately satisfied replacement goal, not a pending search overlapping a terrain action.

  **Mini-plan.** Distinguish ordinary movement from uncommitted block actions when the navigator retargets. Safely withdraw obsolete break and placement work through the existing stop or pause cleanup. Keep already committed physical effects and agreed cleanup ownership accurate.

  **Done when.** `NavigatorStateTests` holds a replacement search open while the old route is ready to dig or build, and proves no new old-route block change occurs. A second fixture verifies that safe compatible walking can continue and existing door, pillar and cancellation cleanup remains correct.

- [x] **940. Honor walking pace and sneaking when planning running jumps.**

  **Problem and observable result.** The movement tool describes Walk as never sprinting and the body command promises that crouching prevents sprinting. Running jumps can still enter the path search whenever the body has enough food, and the route run-up can explicitly switch sprinting on. A companion set to walk, or already crouching, should use a walking detour or stop when only a sprint jump is possible.

  **Evidence and entry points.** `src/main/java/dev/friendai/features/navigation/minecraft/tool/MovementTools.java:166` describes Walk. `src/main/java/dev/friendai/world/movement/Navigator.java:413,735-744` uses `canSprint` for jump search; `src/main/java/dev/friendai/entity/CompanionEntity.java:1382-1384` checks physical eligibility. `PathExecutor.java:605-614` requests the run-up and `Pace.java:50-55` enables it directly. Item 933 concerns following an owner who is sneaking; this item covers the companion's own pace and stance.

  **Mini-plan.** Use one existing pace policy for both route admission and the live run-up. Invalidate an incompatible future jump when the pace or stance changes, before takeoff. Preserve short walking jumps and authorized running routes.

  **Done when.** `PacePolicyTest` and `PathingTests` verify a walking detour in Walk and crouched modes where Auto or Run can take a sprint-only gap. Changing to Walk during approach must stop the run-up and avoid the leap. The normal running-jump tests still pass.

- [x] **941. Retarget creative flight without chasing an outdated endpoint.**

  **Problem and observable result.** Creative flight protects a running search from constantly moving targets, but waits until the current route is spent before adopting a new point. It also checks arrival against the old point before requiring proximity to the live point. A flying follower can finish a visibly obsolete leg or declare arrival at a position the owner already left.

  **Evidence and entry points.** `src/main/java/dev/friendai/world/movement/FlightNavigator.java:23-28,62-78,108-137,233-235` uses the saved point and only retargets a settled route. `src/gametest/java/dev/friendai/test/CreativeFlightTests.java:203-244` confirms a moving target cannot starve the search, but only asserts movement away from the start.

  **Mini-plan.** Keep the current collision-checked prefix and allow a bounded suffix retarget when the live goal has materially moved. Validate arrival against the current target. Avoid restarting every frame and keep the existing loaded-space and collision limits.

  **Done when.** `CreativeFlightTests` turns a moving target behind a wall and measures separation and time to start closing on the updated point. The companion must not arrive at the old endpoint, cross the wall or starve an incremental search. Keep stationary and long chained flight coverage.

- [x] **942. Keep farmland detours when smoothing the walking route.**

  **Problem and observable result.** The walking search already prefers detours around farmland and crops. Smoothing a successful route can replace that detour with a geometrically clear shortcut across a sensitive cell because the shortcut check does not apply the search's farm cost. Flat clear shortcuts should still be used, while shortcuts across a plot the search chose to avoid should retain the detour.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/foundation/spatial/MoveGenerator.java:842-860` adds a goal-dependent farm cost. `src/main/java/dev/friendai/world/movement/Navigator.java:584` smooths the adopted route. `engine/src/main/java/dev/friendai/foundation/spatial/StraightWalk.java:62-84` checks clearance, support and generic penalties but not the farm marker. This concerns walking shortcuts; item 936 covers jump landings.

  **Mini-plan.** Carry the current goal's farmland preference into the existing smoothing clearance check. Check the floor and body footprint across a proposed segment and leave legal farming access in place.

  **Done when.** `PathSmootherTest` builds a detour around a same-height sensitive strip and verifies that the adopted shortcut stays clear in ordinary travel. A farming goal may still cross deliberately, and a clear diagonal still smooths. A focused `PathingTests` fixture checks the resulting movement around a live plot.

- [x] **943. Measure climbing, short approaches and wasted route movement in navigation diagnostics.**

  **Problem and observable result.** Existing route telemetry measures horizontal distance only. A ladder climb can look stationary in the movement record, and a repeated loop increments the same travelled counter as a useful route. Record enough evidence to distinguish vertical progress, motion toward the goal, repeated movement without progress, and a short grounded route that is spending its time braking.

  **Evidence and entry points.** `engine/src/main/java/dev/friendai/foundation/spatial/RouteMetrics.java:65-75,112-148` records X/Z distance and a distance-based first-progress tick. `src/main/java/dev/friendai/world/movement/Navigator.java:321-322,506-517` feeds and logs those facts. The existing movement debug view is assembled in `src/main/java/dev/friendai/server/net/MovementDebugStream.java:147-255`.

  **Mini-plan.** Extend the bounded existing metrics with vertical travel and an independent net progress measurement. Sample braking state only in opted-in navigation diagnostics or the existing trace. Keep the current distance field stable and avoid extra per-tick records or world queries.

  **Done when.** `RouteMetricsTest` distinguishes a ladder route, a repeated square, and a short walk. A `NavigatorStateTests` trace shows which is moving productively and explains a slow final approach, with comparable active ticks before and after item 937. No diagnostics appear in chat.

- [x] **944. Preserve the planner output ceiling through transport retries.**

  **Problem and observable result.** A planner consultation asks for at most 3200 output tokens, but the generic empty or truncated response path can double that limit and resend the same prompt. The planner still rejects the resulting oversized reply. Keep the planner cap and deadline through every physical send, then choose a genuinely smaller stage or fail once with a usable reason.

  **Evidence and entry points.** In `session-231314-5ba0a5.jsonl`, seq 1019, 1142 and 1495 show three truncated replies at 6400 output tokens in 70.0, 67.6 and 61.1 seconds. Seq 3012 rejected 5436 tokens after 63.4 seconds, then seq 3014 accepted a 225-token repair in 2.0 seconds. `engine/src/main/java/dev/friendai/agent/plan/LlmPlanner.java:230-257,303-316` sets and checks the cap. `src/main/java/dev/friendai/llm/LlmClient.java:137-147,586-609` honors it on first send but the generic retry applies `ReasoningPolicy.java:120-132` to grow the limit. The durable planner wrapper does not capture physical send-level counts in this session.

  **Mini-plan.** Carry a strict planner ceiling and shared deadline down the existing gateway retry path. Let the planner own an optional single compact-stage repair after truncation when time remains. Preserve generic conversation retries and provider-error cancellation behavior.

  **Done when.** `LlmClientTest` verifies every serialized planner send stays within the ceiling. `LlmPlannerTest` verifies truncation, compact repair, exhausted time and cancellation. Compare oversized replies, physical sends and time to validated plan in the same recorded workload and profile.

- [x] **945. Stop repeating the same failed lookahead and reuse useful in-flight preparation.**

  **Problem and observable result.** A failed speculative plan for an unchanged goal is eligible again as soon as its request leaves the in-flight map. It can occupy the provider repeatedly while current work or a repair proceeds. Conversely, when the current stage ends just before a valid speculative answer is ready, the boundary only consumes an already prepared plan. Reuse an equivalent, still-valid request across that boundary where possible and cool down an unchanged failed request.

  **Evidence and entry points.** `session-231314-5ba0a5.jsonl` seq 951, 1024 and 1144 ask for the same body and active goal. Seq 1019, 1142 and 1495 are truncated after 198.756 seconds of consultation time in total. The next requests started about 4.4 and 0.4 seconds after the preceding failures. Seq 1161 starts a different recovery consultation while seq 1144 remains open. `src/main/java/dev/friendai/server/agent/LookaheadDriver.java:195-223,486-508,579-597` admits preparation, removes failed requests, and consumes only prepared results at the boundary.

  **Mini-plan.** Keep bounded failure backoff keyed by the existing subject and relevant evidence fingerprint. Let material goal, stage or queue changes wake the request. Hand off a matching in-flight stage to the foreground boundary only after the existing freshness, authority and cancellation checks. Prioritize direct owner work over speculation and cancel obsolete work rather than duplicating it.

  **Done when.** `PlannerTests` verifies a stable failing stage does not relaunch on the next idle check and a meaningful revision can retry. In a delayed-provider fixture a valid equivalent preparation is used once across completion, while a changed goal or owner stop drops the answer. Measure duplicate consultations and idle ticks between stages.

- [x] **946. Generate repair prompts from the exact shape and guard schema they accept.**

  **Problem and observable result.** A started-plan repair accepts flat actions, but its prompt still teaches conditionals and repeats and appends the restriction later. Another reply names a supported guard with unusable arguments. Both cases spend a second provider call on avoidable validation errors.

  **Evidence and entry points.** `session-231314-5ba0a5.jsonl` seq 1698 rejects a non-flat replacement after 46.9 seconds, then seq 1700 takes another 18.4 seconds. Seq 2911 rejects a nested `block_within` guard after 10.6 seconds and seq 2928 takes another 7.9 seconds. `engine/src/main/java/dev/friendai/agent/plan/PlannerPrompt.java:10-42,46-68` appends the narrow shape to general tree instructions and prints field names without parser-level constraints. `PlanShape.java:12-39` and `engine/src/main/java/dev/friendai/execution/queue/Guard.java:163,248` own acceptance. The exact malformed guard arguments are not present in the audit evidence.

  **Mini-plan.** Render one internally consistent grammar per shape, with compact schema-derived examples for fields and nesting the parser accepts. Use the same shape for corrective requests. Keep the live checks and do not infer missing authority or world data.

  **Done when.** `PlannerPromptTest` checks that an ACTIONS repair contains no instructions to use forbidden tree nodes. `PlannerParserTest` parses representative guard examples and preserves rejection coverage. Replay the two audited failure forms and compare first-attempt acceptance and repair count on the same profile.

- [x] **947. Filter impossible free-time choices before starting a planner call.**

  **Problem and observable result.** A model can return a structurally valid shift that the server immediately refuses because a pre-existing permission or world condition rules out the work. Use those known constraints before the provider call and choose an eligible existing local option or wait when no useful path remains.

  **Evidence and entry points.** `session-231314-5ba0a5.jsonl` seq 1519/1520 spends about 6.0 seconds before a `needs-hunt` refusal. Seq 2889-2929 spends 18.5 seconds, including a repair, then refuses `night-unsheltered`. `src/main/java/dev/friendai/server/agent/ShiftPlanRequester.java:268,336-358` calls the planner before reviewing the proposal. `src/main/java/dev/friendai/server/agent/FreeTimePlanGate.java:221-223,289-291,931` has the corresponding rules. Live state at submission versus admission was not captured for these two rules.

  **Mini-plan.** Project stable policy and current eligibility into the existing free-time selection and planner scopes. When there is no eligible work in the selected family, admit an existing valid template or wait. Keep all live admission checks for conditions that change during the consultation. This applies the existing free-time gates before the send; item 913 covers arranging a feasible supply kit.

  **Done when.** `FreeTimeTests` shows no remote send for a shift ruled out at both submission and admission. If night falls while a valid search proposal is in flight, it is still refused on return. Compare avoidable planner sends and time to useful work in the same guarded scenarios.

- [x] **948. Send a concise planner context for the current stage.**

  **Problem and observable result.** The current planner prompt limits output and the tool digest, but many consultations still carry a broad tool list and substantial world, memory and queue context. Simple stages should send the facts and tool families that can change the next decision. Keep enough evidence to resolve the owner's references and use an explicit broader pass only when needed.

  **Evidence and entry points.** Initial planner rows in `session-231314-5ba0a5.jsonl` ranged from 22,778 to 25,820 prompt characters; examples seq 2879 and 2892. Initial completed attempt input usage ranged from 5,885 to 6,754 tokens. `engine/src/main/java/dev/friendai/agent/plan/PlannerScope.java:77-104` uses the full set outside repair and preserves recovery tool families. `src/main/java/dev/friendai/server/agent/planner/PlannerInputFactory.java:267-348` builds tools, world, queue, places and dialogue. `PlannerToolDigest.java:18,39-55` already caps the digest. The session does not isolate how much latency came from input size.

  **Mini-plan.** Use structured goal and failure evidence to shortlist the existing tool families conservatively. Bound queue and place context around the current work. Prioritize recent relevant evidence and omit redundant context while preserving diagnostic details needed for valid repair. Record the input breakdown to measure any savings.

  **Done when.** `PlannerScopeTest`, `PlannerPromptTest` and planner goldens prove that compact subjects retain required tools, constraints and referents, and uncertain cases retain a usable wider path. Replay the same subjects and profile and compare input tokens, first valid decisions, cost and wall time.

- [x] **949. Shorten silent recovery turns after a replacement plan is admitted.**

  **Problem and observable result.** A background recovery can continue making broad conversational calls after the repair is admitted, even when it ultimately has no owner-facing line. Necessary follow-up checks must remain available, but a completed silent recovery should free the companion's turn promptly.

  **Evidence and entry points.** In `session-231314-5ba0a5.jsonl`, seq 1701 delivered a repair in 65.3 seconds. Seq 1703-1750 then made four serial model calls using 83 tools and about 50.5k schema characters per request, including two queue reads, before seq 1751 suppressed the reply and seq 1752 closed at 76.1 seconds. Seq 3015-3085 shows a second silent recovery with three follow-up calls and about 8.3 extra seconds. The latter included a queue edit, so the complete tail cannot be assumed redundant. `engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:1971-1984,2043-2117` currently proceeds from the applied outcome to re-entry into the turn.

  **Mini-plan.** Distinguish a fully settled silent background outcome from one with unresolved actions, changed facts or a requested owner reply. End the former locally using existing result evidence, or give it a small bounded recovery catalogue if a check is still needed. Keep normal model dialogue around explicit owner requests.

  **Done when.** `CompanionBrainPlannerTest` covers an already applied silent repair, a repair that still needs a queue action and an explicit owner acknowledgement. Compare post-admission call count, schema characters and time to release the turn. Preserve queue state and stale-result handling.

- [x] **950. Show a real pending planning request even when the companion is idle.**

  **Problem and observable result.** The companion can stand idle for a long time while a background planner or a detached consultation runs. The menu exposes the single running turn's phase and a ready approval card, so a pending background request may look like an ordinary idle body. Show the real planning status in the companion menu and clear it promptly when the request settles.

  **Evidence and entry points.** `session-231314-5ba0a5.jsonl` logged seven long-wait warnings at roughly 30 seconds; seq 2353/2417/2426 records a free-time plan pending for 31.7 seconds. `src/main/java/dev/friendai/server/net/SnapshotBuilder.java:145-146,197-200` exposes the brain turn phase and ready proposal. `engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:782-783,1986-2005` reports idle after detaching. `src/main/java/dev/friendai/server/agent/FreeTimeDriver.java:1266-1275` and `LookaheadDriver.java:107-108,461-480` already track their requests.

  **Mini-plan.** Project the real per-body states through the existing synced menu snapshot, including waiting, a bounded retry and completion or cancellation. Preserve active task status when planning overlaps work and keep ready previews distinct from running requests. Reuse the existing acknowledgement for explicit owner plans and avoid new unsolicited chat messages or fake progress.

  **Done when.** A delayed provider fixture and a client menu check show planning through a detached owner consultation and a free-time consultation, retain the displayed current task when present, and clear the planning signal on success, failure, stop and late cancellation. No extra provider call is needed to show the state.

- [x] **951. Start clear resource requests through existing deterministic task templates.**

  **Problem and observable result.** Direct gathering can still take several serial conversation turns before a task is admitted. A short owner request with a uniquely resolved resource, quantity and recipient should compile into the existing obtain or obtain-and-deliver template where safe. Ambiguous requests and larger decisions still use the ordinary model planner.

  **Evidence and entry points.** In `session-231314-5ba0a5.jsonl`, the seed order at seq 1180 reached `queue_add` at seq 1235 and task start at seq 1251 after five conversation requests, one stale due to a new outcome. Seq 1247 records 13.2 seconds for the turn. That specific request omitted a seed type and quantity, so it remains a clarification case unless the owner's intent can be grounded. `src/main/java/dev/friendai/server/agent/chat/LocalOrderExecutor.java:17-52` already offers an opt-in fast path for narrow control intents. `src/main/java/dev/friendai/features/acquisition/minecraft/tool/ObtainTools.java` and the normal queue own actual acquisition.

  **Mini-plan.** Add only exact structured gathering cases to the existing deterministic route, with the same authority, order admission and confirmation rules as equivalent model calls. Use existing acquisition templates. For several safe independent workers, dispatch a single admitted shared objective with existing prerequisite-linked branches, and use existing lookahead to prepare later stages only when useful. Keep one authority for shared stock and commit.

  **Done when.** A chat and voice fixture admits a clear counted resource order without a provider call, routes vague, quoted, conditional and negative requests normally, and verifies that the complete result still depends on real acquisition and handover. Compare provider calls and milliseconds to first accepted task on the same exact order. For an independent crew branch fixture, check elapsed time to first useful work and distinct verified receipts while the dependent step waits.

- [x] **952. Start owner-ordered work within five to ten seconds or return an actionable response.**

  **Problem and observable result.** The owner wants the companion to act in about five seconds with at most ten seconds of silent foreground waiting. Measure from the server receiving the addressed chat line or recognized utterance to actual task activation or a useful reply. For a clear, feasible order and an eligible idle body, target real work within five seconds and require it within ten in the covering cases. For complex, ambiguous, queued or blocked work, by ten seconds give one truthful acknowledgement, ask the missing question, or name the concrete blocker. If a valid first step can start independently of the rest, start it. The complete plan may take longer in the background.

  **Evidence and entry points.** In `session-231314-5ba0a5.jsonl`, nine admitted plans took 5.566 to 65.451 seconds, median 21.393 seconds. The seed order (seq 1180 to 1251) made five conversation requests before the first task activated, and seq 1247 records a 13.234-second turn. `engine/src/main/java/dev/friendai/infrastructure/config/ServerConfig.java:167,593` supplies a 400-second default consultation timeout. `engine/src/main/java/dev/friendai/agent/plan/LlmPlanner.java:186-193` budgets one consultation, while `engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:1902-2005` can await the planner and then make another model call for the next turn step. The existing detached acknowledgement covers only some plan requests. Items 944–951 cover the underlying cuts to retries, prompt size, speculation, follow-up calls and deterministic admission.

  **Mini-plan.** Add a shared foreground responsiveness budget to the existing owner turn lifecycle so tool selection, validation and retries cannot each consume a fresh ten seconds. Admit exact deterministic orders through the existing route. For longer plans, admit only a safe, validated independent first stage or use the existing detached proposal and acknowledgement path with one grounded local fallback when provider prose is late. Carry the original authority, stop and supersession checks through background work. Leave ready previews and explicit approval requirements intact. Record time to first useful work separately from time to reply and time to complete a plan, with voice recognition delay reported separately.

  **Done when.** A scripted `PlannerTests` and `CompanionBrainPlannerTest` replay exact gathering, a complex staged order, an ambiguous order, and a slow or stalled provider. For the eligible exact order, assert first real task activation within ten seconds and measure the five-second target. For a late or blocked plan, assert one truthful foreground outcome by ten seconds even if the provider is still waiting or times out. Verify that acknowledgement does not count as activation, unapproved or stale work cannot start, and no retry extends the foreground budget. Report the two latency distributions separately on the same fixtures.

- [x] **953. Start admitted owner work without waiting for a model acknowledgement.**

  **Problem and observable result.** The server can finish validating and admitting a direct order, yet hold its first job until the companion's announcement is ready. A model reply that contains only the successful queue call can trigger another words-only request. Once a clear direct owner order is admitted and the worker is eligible, activate it through the ordinary scheduler at the next opportunity. Use the actual receipt for a short acknowledgement if model prose is unavailable. Keep advance notices for cases that require them, including the existing worker delegation announcement.

  **Evidence and entry points.** In `session-231314-5ba0a5.jsonl`, seq 1235-1239 admits Rune's gathering plan and issues a follow-up model request; seq 1246 delivers the acknowledgement and seq 1251 starts the task. `engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:467-487,2927-2934,3083-3114,3165-3172` manages the hold and words-only follow-up. `src/main/java/dev/friendai/server/execution/ExecutionCoordinator.java:181-190,1754-1805` bounds and cancels held work. This targets the post-admission delay within the end-to-end budget of item 952.

  **Mini-plan.** Separate direct owner admissions from the paths that need an announcement before activation. Release eligible direct work using the server-side result and existing scheduler, with a localized acknowledgement based on the verified receipt when needed. Distinguish queued from running using actual state. Preserve approval requirements, explicit stops, corrections and delegation safety, and prevent a late model reply from starting a duplicate job or announcing stale work.

  **Done when.** `CompanionBrainPlannerTest` and a focused server GameTest admit an ordinary gather order with a deliberately delayed or silent reply and show the eligible job activating on the next scheduler opportunity without a second model call solely for acknowledgement. Verify that queued work reports queued, an approval-only plan stays pending, an owner stop or correction wins, and the existing delegation announcement-before-activation test remains green.

- [x] **954. Accept a worker's correction after its assigned job has already ended.**

  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** `tell_teammate` refuses every reply while a pending assignment reply exists and the job is no longer active, and never consumes that pending entry. The error tells the worker to send a one-line factual correction with `expects_reply=false`, but that next call hits the same refusal, so the leader never gets the report and the turn ends silent.
  **Evidence and entry points.** `Test Mod` save `Новый мир`, `session-025556-36b8a3.jsonl` (0.479.0): seq 1292/1297 assign Faye `obtain_item cooked_beef`; job 3 fails seq 1307; Faye's `tell_teammate` seq 1345→1346 is refused, her factual correction seq 1367→1368 is refused again, turn 9 ends silent seq 1369. Code: `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:1520-1536, 2028-2037`; the pending entry is consumed only on the ACTIVE path at line 1549.
  **Mini-plan.** On a non-ACTIVE reply status, accept and consume the one factual `expects_reply=false` correction instead of refusing it again (or clear the pending entry before returning the guidance). Do not treat it as an acceptance and keep stale-promise refusal for non-active jobs.
  **Done when.** A coordination unit/GameTest with failed, completed and cancelled assignments shows the first `expects_reply=false` correction reaching the leader and clearing the pending entry, while an acceptance/promise for a non-active job stays refused; replay seq 1345-1369 without a repeated error loop.

- [x] **955. Stop resending the cut planner reply after a TRUNCATED consultation.**

  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** Planner first replies often hit the 3200-token cap; the repair resends the same prompt plus the cut assistant text under the same cap, so almost every repair truncates again. Eight of 18 consultations in the session truncated on the first reply; one of eight repairs validated; five consultations ended `TRUNCATED` after 50.7-55.0 s each. The `plan.fallback` record also labels all such failures `parse` instead of the actual code.
  **Evidence and entry points.** `Test Mod` save `Новый мир`, `session-025556-36b8a3.jsonl`, boot 36b8a3: requests 1000003 (seq 677-821), 1000005 (850-960), 1000008 (956-1039), 1000009 (1080-1286), 1000010 (1205-1469) ended `given up TRUNCATED`; 1000001 (331-428) ended `STEPS_INVALID` after repair; 1000018 (2730-2789) truncated then cancelled; only 1000002 (554→557) validated after repair at 454 tokens. Fallback mislabels at seq 962, 1288, 1471. Code: `engine/src/main/java/dev/friendai/agent/plan/LlmPlanner.java:307-309, 333-347, 353-385, 388-421` (comment at 353-356 says truncation is not a repair, but `repairable()` includes `TRUNCATED` and `repair()` appends the cut text); `PlannerParser.java:21`; `engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:3209-3218`.
  **Mini-plan.** On `TRUNCATED`, do not append the cut assistant reply; send one compact single-stage retry (minimal shape/stage, narrowed tools or context) or fail once with the typed reason. Report the real fallback code (`truncated`, `limit`, `parse`, ...) instead of collapsing all non-transport codes to `parse`.
  **Done when.** `LlmPlannerTest` covers truncated first reply, compact repair, exhausted time and cancellation; replay the same goals/profile and compare truncated-repair rate (baseline 8/8 truncating, 1/8 validated), elapsed milliseconds and total output tokens to validated plan; fallback records show the actual code.

- [x] **956. Choose a food fallback the local biome can actually supply.**

  **Priority:** P1. **Depends on:** none.
  **Problem and observable result.** In the snowy taiga `get_food` has no local source, so `FreeTimePlanGate.rewriteGetFoodToSearch` rewrites it to `obtain_item minecraft:apple` with an oak-leaves explore because apple is early in `FOOD_FALLBACKS` and `acceptableFoodPlan` accepts any Explore step whose block yields the candidate. Both free-time FOOD shifts then spend minutes looking for oak leaves and fail.
  **Evidence and entry points.** `Test Mod` save `Новый мир`, `session-025556-36b8a3.jsonl`: seq 1349→1351→1354-1360 (Cobalt free-time shift #2 rewrites `get_food` to apple/oak), seq 1532-1536 cancels after 715 active ticks because there are no oak leaves in the snowy taiga; seq 2256-2258→2270-2273 (free-time shift #5, furnace + `get_food`) becomes apple again, seq 2381 fails `stuck at explore for minecraft:oak_leaves: it is night and there is no shelter`, seq 2384 shift failed. Code: `src/main/java/dev/friendai/server/agent/FreeTimePlanGate.java:90-112, 313-335, 679-706`; `src/main/java/dev/friendai/features/survival/minecraft/task/GetFoodTask.java:78, 281-288`; contrast `fallBackToFood` at `FreeTimePlanGate.java:856-885`, which rejects search plans.
  **Mini-plan.** Prefer food whose source blocks are present in the 24-block scan; admit an Explore fallback only for a locally plausible source or when no present candidate exists (include taiga foods such as `minecraft:sweet_berries`); otherwise refuse with `no-food-source`.
  **Done when.** A `FreeTimePlanGate` unit test with snowy-taiga facts selects a present source or refuses; a scripted `FreeTimeTests` FOOD scenario gets food or a typed refusal without an oak search; compare active ticks and failed shifts with the baseline (715 active ticks, 2 failed shifts).

- [x] **957. Report structured-plan cancellation as an applied typed outcome and diagnose the cancelled shift.**

  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** Cancelling one job of a structured plan succeeds and cancels the whole plan, but `queue_edit` returns a tool error for an applied action, the tool description does not warn that a step cancel kills the plan, and the free-time shift records `diagnosisKind=UNKNOWN`, detail `unclear cause`.
  **Evidence and entry points.** `Test Mod` save `Новый мир`, `session-025556-36b8a3.jsonl`: seq 1532 `queue_edit {"action":"cancel","job":7,...}`; seq 1533 task cancelled; seq 1535 `plan #2 finished: CANCELLED`; seq 1536 `shift ended: failed: action cancelled` with UNKNOWN/unclear; seq 1537 `queue_edit: ERROR job #7 was a step of structured plan #2, so the whole plan was cancelled`. Code: `src/main/java/dev/friendai/server/execution/tools/QueueTools.java:151, 1081-1104, 1262-1264`; `src/main/java/dev/friendai/server/agent/FreeTimeDriver.java:632, 641-668`; `src/main/java/dev/friendai/server/agent/ShiftReporter.java:48-62`.
  **Mini-plan.** Return a typed applied outcome naming the whole-plan cancellation (or explicitly refuse a step-only cancel), document the effect in the `queue_edit` description, and pass a typed cancellation diagnosis to `finishShift`.
  **Done when.** A `QueueTools`/`FreeTimeTests` case cancelling a structured-plan step yields the agreed non-misleading outcome and a typed shift diagnosis instead of UNKNOWN/unclear; existing cancel tests stay green.

- [x] **958. Preflight model-written structured craft plans and state `obtain_item` count as a total.**

  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** A direct `queue_add` plan with `craft_item wooden_axe` then `craft_item stone_pickaxe` is admitted without checking carried materials, so the stone pickaxe craft fails missing two stone. The recovery planner then asks for `obtain_item cobblestone` reading "missing 2" as additional, while `obtain_item` treats count as the total to carry; it gets total 2 and the next craft fails missing one.
  **Evidence and entry points.** `Test Mod` save `Новый мир`, `session-025556-36b8a3.jsonl`: seq 2038 queue_add plan #4 (no obtain step); seq 2178/2180 craft fails `missing: 2 × #minecraft:stone_tool_materials`; seq 2283 recovery plan; seq 2292 progress `have=1/2`; seq 2338 obtain_item succeeds `carried=2/2`; seq 2364/2366 craft fails `missing: 1 × #minecraft:stone_tool_materials`; seq 2414 second repair, its job 18 still running at seq 2783. Code: `src/main/java/dev/friendai/server/execution/tools/QueueTools.java:316-326`; `src/main/java/dev/friendai/server/agent/FreeTimePlanGate.java:388-420` (preflight is free-time only); `src/main/java/dev/friendai/features/acquisition/minecraft/tool/ObtainTools.java:67, 100` ("How many to get"); `src/main/java/dev/friendai/features/acquisition/minecraft/task/ObtainTask.java:356, 1555` (`count - have`); `engine/src/main/java/dev/friendai/agent/plan/PlannerPrompt.java:26`.
  **Mini-plan.** Run the bounded craft/material simulation on model-authored structured plans before admission (or repair/refuse with an actionable error), and state in the `obtain_item` schema/prompt that `count` is the total to hold, not the shortfall; repair plans should request `recipe need - carried`.
  **Done when.** A queue/planner test admits, repairs or refuses a craft chain with insufficient materials; replay plan 4 shows no first craft failure and a repair that asks for the total needed; compare craft failures (baseline 2) and extra planner calls.

- [x] **959. Keep the crafting table lifecycle consistent between `craft_item`, `place_block` and `collect_station`.**

  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** `craft_item` auto-places a crafting table and keeps it in the world ("left it there for now"), consuming the carried one. A following `place_block` step for the same table then fails with `I don't have minecraft:crafting_table`, failing the plan and shift. Later `collect_station` breaks that table but the drop does not reach the bag.
  **Evidence and entry points.** `Test Mod` save `Новый мир`, `session-025556-36b8a3.jsonl`: seq 1323 craft success summary places and keeps a table at 8 63 4; seq 1328 `place_block: failed` "I don't have minecraft:crafting_table"; seq 1330 plan #2 FAILED; seq 1331 shift failed; seq 2187 `collect_station` starts for that table; seq 2227 fails `broke the crafting table at 8 63 4 but the drop did not reach the bag`. Code: `src/main/java/dev/friendai/features/crafting/minecraft/task/CraftTask.java:696-705`; `src/main/java/dev/friendai/features/construction/minecraft/task/PlaceBlockTask.java:101-104, 170`; `src/main/java/dev/friendai/features/cooking/minecraft/task/CollectStationTask.java:24, 44-63, 84-89`; `src/main/java/dev/friendai/task/inventory/DropSettle.java:15-20, 31-50`.
  **Mini-plan.** Let the kept auto-placed station satisfy a following `place_block` of the same station (or stop keeping it when the plan asks to place one); in `CollectStationTask`, use `DropCollector` or record and walk to the drop position, logging the cell on failure.
  **Done when.** A crafting test runs `craft_item wooden_pickaxe` then `place_block crafting_table` without the missing-item failure; a collect-station test with a drop away from the feet either recovers it or reports its cell; existing `CraftingTests` station-lease tests stay green.

- [x] **960. Bound walk-failed mining retries instead of burning the full 6000-tick budget in place.**

  **Priority:** P1. **Depends on:** none (follow-up to item 805).
  **Problem and observable result.** A `prepare_foundation` mine span spends the full 6000-tick (305 s) budget on repeated `walk-failed` targets while the companion stands in place and gathers almost nothing. Excluding a target decrements `noProgressPlans`, so retries continue until the session cap rather than failing when progress stops.
  **Evidence and entry points.** `Test Mod` save `Новый мир`, `session-025556-36b8a3.jsonl`, boot 36b8a3: seq 1377 task start (06:02:55); seq 1435 mine span start; seq 1461-1466 four `walk-failed` exclusions; progress holds `have=13/25` dirt then reaches only 17/25 (seq 1976-2663); seq 2675/2687 `mining_failed` `search_limit`, diagnostic `walk-failed`, target `9 61 2`, candidates 5, excluded 5, broken 3/128, ticks 6001/6000; seq 2689 span failed; boot seq 2686 warning, `latest.log:325`. Owner asks why it stands still at seq 1738, 2606, 2657; seq 1817 gives a false mining claim; model cancels at seq 2711. Code: `src/main/java/dev/friendai/features/mining/minecraft/mining/MiningSession.java:282-284, 780-812, 793-796, 1451-1492`; `src/main/java/dev/friendai/features/mining/minecraft/task/MineBlocksTask.java:1047`.
  **Mini-plan.** Count walk-failed attempts/exclusions as bounded attempts with a short no-progress window or full-pass limit; stop with the typed reason once no candidate makes progress instead of relying on the 6000-tick session cap; log per-attempt target and ticks. Keep item 805's multi-candidate retry.
  **Done when.** A mining unit/GameTest with several walk-failed candidates and one reachable picks the reachable quickly; an all-unreachable set fails typed well before `maxTicks`; compare ticks to failure, blocks broken and excluded targets with the baseline (6001 ticks, 3 blocks).

- [x] **961. Let a retry of a failed structured-plan step name its job without a `queue_show` loop.**

  **Priority:** P3. **Depends on:** none.
  **Problem and observable result.** `queue_edit action=retry` accepts only a job id, so a natural `plan=4` retry is refused; the companion then calls `queue_show` three times with changing limits and hits the step limit without retrying. The plan tree shows steps by tool without job ids and the tool description does not say retry/skip/replace need `job`.
  **Evidence and entry points.** `Test Mod` save `Новый мир`, `session-025556-36b8a3.jsonl`: seq 2506 `queue_edit {"action":"retry","plan":4}`; seq 2507 error naming the job requirement; seq 2516, 2525, 2536 `queue_show` (`limit` 20, `include_done` 15, `include_done` 6); seq 2538/2539 `reply suppressed: step_limit` / `turn 17: step_limit` without a retry. Code: `src/main/java/dev/friendai/server/execution/tools/QueueTools.java:151-178, 1081-1104`; `engine/src/main/java/dev/friendai/execution/queue/QueueText.java:125-168, 299-304`.
  **Mini-plan.** Accept `plan=<id>` for retrying the unique failed/stopped step of a structured plan, or name that job id in the refusal and show job ids in the plan tree; state job requirements in the tool description.
  **Done when.** A queue/`CompanionBrain` fixture with a failed structured-plan step retries in at most two tool calls (baseline 4 calls, no retry, step_limit), or the first error names the failed job id and the second call succeeds.

- [x] **962. Make `read_log` return only the calling companion's activity, or label it as shared.**

  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** `read_log` is described as "your own recent activity", but it reads the owner-wide debug ring, which contains siblings' entries. A companion read Faye's entries and told the owner it had mined cobblestone and was crafting a pickaxe while its own foundation task was stuck on dirt.
  **Evidence and entry points.** `Test Mod` save `Новый мир`, `session-025556-36b8a3.jsonl`: seq 1738 owner asks Cedarmarch why it is standing still; seq 1753-1754 `queue_show` shows only `#8 running direct prepare_foundation`; seq 1781-1782 `read_log` returns newest entries from trace `my2efrnq` (Faye); seq 1803-1804 reads again; seq 1816-1818 replies that it mined cobblestone and is crafting a pickaxe, while its progress is `have=13/25` dirt (seq 1606-1831). Code: `src/main/java/dev/friendai/features/memory/minecraft/tool/SelfTools.java:51, 419-436` passes `self.log(owner)`; `engine/src/main/java/dev/friendai/agent/turn/LogActions.java:17, 41` queries without a companion filter.
  **Mini-plan.** Filter `read_log` entries to the caller's companion trace/session when the entry carries one, or label the result as owner-wide with companion names and include the caller's own live task state.
  **Done when.** A unit test with two companions in one owner ring shows companion A's `read_log` returning only A's entries (or explicitly labeling B's); replay seq 1738 shows own task progress and no sibling claim; existing `LogActions` tests stay green.

- [x] **963. Recognize building interiors and furnish the intended room and floor.**

  **Priority:** P2. **Depends on:** none.
  **Problem and observable result.** Companions can detect the owner's immediate room for the shelter behavior and place a block at explicit coordinates or in a nearby free spot. An order such as "Put a bed, chests and a crafting table in the house" needs a verified house and floor from either side of the entrance, a reachable route, and a layout that keeps the room usable. The companion should know whether it is inside, outside, or lacks enough evidence, and resolve "upstairs", "in this room" and named places against the observed building. An unresolved order asks for a specific house, room or floor when the owner's answer can disambiguate it, or reports the blocker, with no exterior placement.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/interaction/minecraft/RoomGuard.java:84-103,227-307` tracks one bounded room seeded from the owner and requires a wooden door. `src/main/java/dev/friendai/features/interaction/minecraft/task/EnterRoomTask.java:59-93,129-150` uses that evidence for entry and shelter behavior. `src/main/java/dev/friendai/server/agent/perception/PerceptionBuilder.java:215` builds the planner-facing snapshot without a room or floor view. `src/main/java/dev/friendai/features/construction/minecraft/tool/BuildingTools.java:28-47` starts `place_block`; `src/main/java/dev/friendai/features/construction/minecraft/task/PlaceBlockTask.java:117-147` selects an explicit or nearby spot without an interior constraint. Related work: #853 verifies arrival at the intended Y level, and #901 verifies shelter and base facilities.
  **Mini-plan.**
  1. Extend the existing bounded room observation with reusable interior geometry. Use loaded-world evidence to identify walkable room cells, entrances and connections between levels, including basements, stairs, open interior doorways and split levels. Separate exterior, verified interior and unknown at openings, unloaded chunks or scan limits. Keep floor labels tied to observed entrances and connections; leave ambiguous numbering unknown. Reuse existing named places as anchors, preserve the shelter behavior, and keep scanning incremental under explicit per-tick and total budgets.
  2. Add a compact building, room and floor view to existing perception and an on-demand inspection path for the planner. Include relevant entrances, reachable rooms, existing furniture and usable placement areas, with scope and freshness. Carry the resolved interior constraint through direct and queued work. Use the existing navigator and verify arrival in the intended room and floor before interacting.
  3. Choose a deterministic layout from the requested furniture and usable interior cells. Check full footprints and orientation, including both bed halves, chest opening clearance, workstation access and paths through doors and stairs. Reuse existing placement tasks, material accounting, protection checks and vanilla hands. Revalidate each placement and its approach against live geometry before acting, including after a retry or resume. If the building changes, use a legal alternative in the same scope or report the blocker and any verified partial progress.
  **Done when.** Focused geometry and layout tests cover rooms above one another, a basement, open doors and stairs, a covered exterior spot, incomplete boundaries and bounded scans across unloaded chunks. A provider-free scripted `PerceptionTests` and `PlaceBlockTests` scenario starts the companion outside a two-storey house beside a second building and issues "Put a bed, chests and a crafting table upstairs in this house" through the owner order path. Verify the companion reports the correct room and floor after navigating inside, all requested items occupy usable positions upstairs, the chest opens, the bed and workstation remain accessible, and passages stay open. Ambiguous targets, a protected interior, a blocked stairway and a wall or doorway changed after planning must produce clarification, a safe replan in scope or a truthful blocker, with zero placements outside the resolved room and floor. Keep the existing shelter and unconstrained placement tests passing.

- [x] **964. Plan functional buildings and develop a coherent base site.**

  **Priority:** P2. **Depends on:** #963 for verified indoor navigation and furnishings.
  **Problem and observable result.** Companions can generate and preview an individual house, remember places and assess which base facilities are missing. An order to establish a survival base should produce a coherent site plan with a usable home, storage and crafting space, a farm, a safe mine entrance and room for later buildings. Plan the house around its uses, including beds, chest access, workstations, lighting, entrances and circulation. Use a consistent style with suitable materials, roof and facade details, and interior decoration that preserves usable space. Choose sites by walking distance, terrain, safety and purpose; reserve buildable routes between entrances so roads can be added later. Reuse suitable structures already on site and respect the owner's material, style, budget and scope.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/construction/blueprint/Generators.java:83-218` generates a house shell with a roof, doors, windows and optional wall torches. `src/main/java/dev/friendai/features/construction/minecraft/tool/BuildTools.java:112-145` exposes blueprint help, preview and execution; `src/main/java/dev/friendai/features/construction/minecraft/build/SiteFinder.java:43-62` picks a site for one footprint. `engine/src/main/java/dev/friendai/foundation/places/Place.java:14-31` describes a named area around an anchor; `src/main/java/dev/friendai/features/places/minecraft/tool/PlaceTools.java:49-76` remembers, finds and navigates to places. `src/main/java/dev/friendai/server/agent/DevelopmentFactsBuilder.java:87-127` probes facilities around the remembered base, and `engine/src/main/java/dev/friendai/agent/autonomy/BaseAgenda.java:22-68` ranks missing facilities. Related work: #832 bounds autonomous work areas, and #901 verifies facilities from the loaded world.
  **Mini-plan.**
  1. Define an owner-scoped base with a stable identity, dimension and explicit boundary. Reuse the places model and existing versioned owner persistence to associate named facilities, planned and verified footprints, entrance anchors, reserved corridors and expansion space. Support marking or adopting an existing base, inspecting its layout and revising unbuilt parts. Keep the plan and observed state distinct so an unloaded, blocked or removed facility cannot count as complete. Make development milestones reference the same base and verifiable facility requirements.
  2. Add reusable building programs and generator options for room purpose, occupancy, storage capacity, work areas, lighting, materials and style. Generate a footprint around the required usable spaces, openings and furniture, then apply bounded details such as roof overhangs, window trim, porches and interior accents when the budget permits. Reuse #963 for interior layout and verification, the existing generator and palette machinery for structure and decor, and the same part ordering and vanilla placement paths used by ordinary builds.
  3. Extend site search with a bounded layout pass over observed terrain. Compare candidates by usable walking routes, slopes, foundation and path costs, proximity to water and other requirements of the planned facilities. Account for existing builds, protected areas, unfinished sibling claims and space for future growth. Reserve connected corridors with feasible slopes, widths and approaches to entrances. Support previewing and building an authorized corridor in stages with an appropriate surface, stairs or lighting where needed.
  4. Extend the existing tool families and planner instructions to inspect a base, propose or revise a typed layout, preview footprints, routes, style, materials and work stages, and execute or resume approved parts. Give the LLM a compact site summary and let deterministic validators check geometry, access, stock and permissions before admission. Revalidate affected parts when terrain, access or stock changes. Reuse build previews, excavation and placement checks, work claims and checkpointed execution; order work by dependencies and keep explicit shelter and single-build orders on their existing paths.
  **Done when.** Focused layout and planner tests reject overlapping footprints, blocked entrances, disconnected or unbuildable corridors and required rooms that cannot fit their furnishings. A provider-free scripted `BuildTests` and `FreeTimeTests` scenario orders a survival base on uneven terrain with water, a protected plot and a pre-existing usable facility. Verify the preview proposes a furnished, lit and visibly detailed home, a farm, a reachable mine entrance and connected road corridors within the agreed territory; it reuses the existing facility where suitable and states the materials and phases. Execute the approved plan, build a reserved road segment on a later order, and verify both physical access and world effects. Reload between stages, confirm the same layout and progress are restored, and change a footprint or block a corridor before its next stage to verify a targeted revision or an actionable blocker. No protected build is changed, no sibling takes the same reserved work, and incomplete or unloaded facilities do not satisfy the milestone. Record candidate and route probes, per-tick scan budgets and planner requests in the fixture; increasing the observed area or crew size must stay within the configured planning limits.

  - [x] **964.1. Compare viable base layouts when the choice affects the owner's priorities.**

    **Problem and observable result.** A base preview should show a meaningful second option when it trades a shorter daily walk for more excavation, materials or road work. For a farm near the house versus one next to water, show walking distance from the entrance or storage, extra terrain and path work, material estimates and which priority each option serves. When only one layout is viable, show that one and explain the limiting constraint.
    **Evidence and entry points.** `src/main/java/dev/friendai/features/construction/minecraft/build/SiteFinder.java:76-112` returns the first acceptable site for a footprint; `src/main/java/dev/friendai/features/construction/minecraft/tool/BuildTools.java:316-379` previews one resolved intent.
    **Mini-plan.** Within #964's existing search budget, retain the leading validated layout and at most one materially different viable candidate. Compare both using the same measurements, and bind the owner's selection to the existing preview and live revalidation path.
    **Done when.** A `BuildTests` fixture with a near uphill site and a farther site beside water exposes the cost and walking trade-off, builds the selected layout and excludes a protected or unreachable candidate. A single viable layout produces one option.

  - [x] **964.2. Finish usable base stages within the available budget.**

    **Problem and observable result.** When stock covers an initial stage, the owner can pause there and keep using what has been built. For an ordinary survival base, the first useful home stage delivers accessible shelter, a bed, lighting, storage and a crafting table. Later stages add requested facilities, roads or decoration in the owner's priority order.
    **Evidence and entry points.** `src/main/java/dev/friendai/features/construction/minecraft/tool/BuildTools.java:90-102` already previews and resumes structural parts. `engine/src/main/java/dev/friendai/agent/autonomy/BaseAgenda.java:42-68` ranks missing facilities. #964 provides the shared layout and verification.
    **Mini-plan.** Group existing build and furnishing actions by verified usable outcome. Preflight each group's remaining materials, route and dependencies, keep optional work within the owner's budget, and report which facilities work and what the next stage needs. Resume from verified world progress and existing checkpoints.
    **Done when.** A scripted `BuildTests` and `FreeTimeTests` fixture gives the crew enough materials for the first stage only. After pause and reload, the owner can reach and use the bed, chest and crafting table in the lit shelter, and optional work has consumed no stock. Adding the missing materials resumes the next stage without rebuilding the verified first stage.

- [x] **965. Renovate occupied buildings while preserving access and belongings.**

  **Priority:** P2. **Depends on:** #963 for verified room access and #964 for tracking base facilities and renovations.
  **Problem and observable result.** An order such as "expand the workshop and move the storage wall" should preserve the owner's belongings and leave the occupied base usable while work proceeds. Show what will be added or removed, which furniture or containers must move, where their contents will go, and which route stays usable. Permanent removals and storage moves must stay within the owner's authorization for the renovation.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/construction/minecraft/build/ClearScan.java:24-30` excludes block entities from clearing. `src/main/java/dev/friendai/features/construction/minecraft/tool/BuildTools.java:90-102,316-379` previews and resumes construction. `src/main/java/dev/friendai/task/interact/ContainerAccess.java:34` and `src/main/java/dev/friendai/task/interact/ContainerTransfer.java:16-36` provide existing physical container access and transfer.
  **Mini-plan.** Preview the difference between the observed building and the proposed layout with a scoped list of removals, staged replacement access and any required moves. Prepare the replacement space, route and sufficient eligible storage before dismantling active facilities. Move approved contents through ordinary container interactions, recording verified source, carried and destination counts through existing task progress. Recheck permissions, capacity, inventory and the live structure before each dependent action and after resuming. Keep the existing clearing protections; refuse unsupported or unverified moves before damaging their source.
  **Done when.** A scripted `BuildTests` and `StorageTests` renovation expands an occupied workshop with a filled double chest and one active entrance. Verify the preview identifies removals, the owner retains a usable route, and every item reaches the approved replacement with no loss or duplication after interruption and reload. A full destination, protected source, denied removal or changed source contents pauses for a safe recheck or refuses with an actionable blocker; the source is only removed after its transfer is verified.

- [x] **966. Verify that base facilities serve their intended purpose.**

  **Priority:** P2. **Depends on:** none for the existing milestone regressions; use #963 and #964 for full room and site verification.
  **Problem and observable result.** A remembered shelter can pass the live probe when its area contains any solid block, and one counted station can satisfy both the crafting-table and furnace facts. The owner and planner should know which facilities work, which are missing or blocked, and which remain unknown.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/DevelopmentFactsBuilder.java:80-81,113,130-141,156-164` shares a station count across kinds and accepts the first solid collision as shelter. `engine/src/main/java/dev/friendai/agent/autonomy/BaseAgenda.java:22-68` consumes those facts. Coordinate with #900, #901 and #964.2 on milestone evidence.
  **Mini-plan.** Share facility-specific facts between planning and stage settlement. Verify a roofed accessible shelter, the exact workstation and its usable stance, and reachable storage that can be opened. For #964 site acceptance, cover a plant-and-harvest cycle under a controlled fixture and a walkable route into and back out of the mine. Keep probes bounded and distinguish blocked from unknown.
  **Done when.** `FreeTimeTests` proves that one solid block does not qualify as shelter and a lone furnace or crafting table never satisfies both requirements. A furnished loaded home qualifies after its required uses are verified. Blocked storage, an unusable farm and a mine without a return route do not qualify. Unloading a facility yields unknown without forcing chunk loads.

- [x] **967. Preview complete base layouts in the world before approval.**

  **Priority:** P2. **Depends on:** #964 and #964.1.
  **Problem and observable result.** Extend the single-build ghost so the owner can inspect house, farm and mine footprints, entrances, proposed roads and expansion space directly on the terrain. When a viable second layout exists, switch variants before changing any blocks.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/construction/BuildCatalogueService.java:44-57,155,271` owns existing preview and confirmation. `src/client/java/dev/friendai/client/render/GhostPlacementRenderer.java:21-25` renders the server-synced ghost.
  **Mini-plan.** Extend the existing preview path with bounded server-synced outlines. Visually distinguish sites and route corridors, bind approval to the selected revision, and revalidate terrain and permissions before execution.
  **Done when.** A focused confirmation test selects the second proposal and starts only its matching revision. A stale proposal requests refresh before work starts. A client scenario verifies that the owner can locate the sites and trace routes on uneven ground, switch variants, and cancel with zero world changes.

- [x] **968. Carry each base's architectural style across later builds.**

  **Priority:** P2. **Depends on:** #964 for base identity and #924 for scoped standing preferences.
  **Problem and observable result.** A workshop ordered in a later session should use the base's approved palette, roof and trim preferences. A one-off instruction for a shed applies to that shed; a lasting style change applies to later plans within that base.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/construction/blueprint/Generators.java:65-73,93-142` resolves materials and roof form for one generator. `src/main/java/dev/friendai/features/construction/minecraft/build/LocalPalette.java:24` supplies world-derived defaults. #924 covers lasting preferences and exceptions.
  **Mini-plan.** Reuse the owner preference and persistence paths with base identity as scope. Resolve the current order override, base preferences and local defaults through existing generator inputs. Show any material substitution and its cost in preview, and keep the approved design with the build through resume.
  **Done when.** A focused planner and generator fixture carries a spruce-and-stone palette, roof form and trim across reload into a new workshop. An oak shed override leaves the next plan on the base defaults; a second base retains its own style. A material shortage appears in preview and an approved build resumes with the same design.

- [x] **969. Check base planning and corrections through a live owner dialogue.**

  **Priority:** P2. **Depends on:** #964 and #915 for scoped corrections; exercise #967 when its world preview is available.
  **Problem and observable result.** Scripted GameTests cover execution. A real-provider scenario should verify that the companion understands an ordinary request for a base, explains its proposal and preserves agreed choices when the owner changes one part.
  **Evidence and entry points.** `MANUAL_CHECKLIST.md:61` has an existing real-provider owner-order scenario. #964 provides scripted base construction coverage and #915 covers scoped changes to an order.
  **Mini-plan.** Add a repeatable manual scenario in a fixed riverside world: ask for a cozy two-person base, inspect the proposal, then ask to move the farm while keeping the agreed house. Record the provider and model, the instruction, the proposal and its revision. Keep a provider-free regression for the revision logic.
  **Done when.** The live proposal covers two beds, usable storage and crafting space, a farm, a mine approach and connecting paths. Moving the farm revises its site and approach while preserving the approved house, scope and style. The preview updates and the companion waits for approval before applying the revision. Report which live and scripted checks actually ran.

- [x] **970. Manage named base territories, shared site markers, and authorized work.**

  **Priority:** P2. **Depends on:** #964 for the shared base record and site plan; complements #967 for visual preview and #912 and #923 for maintenance and shared observations.
  **Problem and observable result.** The owner can remember named places and approve separate areas for autonomous work. A base needs a usable territory that the owner can mark in the world, name, revisit, expand and share with all of their companions. The owner can create several bases in one dimension or across dimensions, reserve a warehouse site by standing at it, and request upkeep or tree clearing by base name. Companions should resolve the same boundaries and markers, distinguish proposals from approved work, and avoid duplicate jobs.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/foundation/places/Place.java:14-34,123-127,166` models an anchored place with a radius capped at 64 and a vertical band. `src/main/java/dev/friendai/features/places/minecraft/PlaceService.java:27-75` uses the owner's existing place book; `src/main/java/dev/friendai/features/places/minecraft/tool/PlaceTools.java:49-95` remembers, finds, navigates to, renames and forgets places. `engine/src/main/java/dev/friendai/agent/autonomy/AutonomyBounds.java:13-38` and `src/main/java/dev/friendai/task/autonomy/PlaceGuard.java:28-84` enforce approved work areas. `src/main/java/dev/friendai/features/construction/minecraft/tool/BuildingTools.java:65-84` offers small bounded clearing jobs; `src/main/java/dev/friendai/features/mining/minecraft/tool/GatheringTools.java:158-166` registers resumable tree felling.
  **Mini-plan.**
  1. Add typed boundary editing to the #964 base record and existing place tools. Accept two opposite corners captured from the owner's position or indicated blocks, a center with radius (for example 100 blocks), or a center with width and length (for example 100 by 200). Normalize inclusive horizontal bounds, document radius shape and rectangle axes, and show area, dimension and any applicable height limits before confirmation. Scope unfinished corner selections to the owner, dimension and draft base; prevent a delayed or ambiguous second utterance from completing another draft. Offer chat and voice phrasing plus explicit command or tool parameters.
  2. Persist named bases by stable owner-scoped identity and dimension in the existing versioned owner state. Provide list, inspect, select, navigate, rename, preview, expand by amount or edge, and archive controls. Support querying whether a point is inside, showing available plots and listing existing or reserved facilities. Distinguish active selection from physical position; prompt for a name or dimension when needed. For an expansion request such as "expand the base by 100 blocks", preview exactly which edges move and detect collisions with other territories, protected sites and world limits. Propose expansion when a planned building cannot fit; apply changes only under owner authorization. Keep existing markers and work links valid across renames and expansion.
  3. Let the owner add, move, rename, reserve and remove site markers by position or looked-at block, with type and optional footprint, such as a future warehouse, farm, pen, mine entrance or road junction. Record planned and verified facilities separately. Use the existing owner-wide place state and work claims so siblings see the same updates, can claim one job per site and purpose, and handle simultaneous edits without losing markers or building duplicates.
  4. Feed the selected base and approved activity scope into the existing free-time and base agenda paths. Let companions suggest buildings, stage supplies for accepted work, and tend verified farms and animals inside their authorized scope. Resolve any off-base resource gathering through separately approved areas and travel limits. Recheck the base revision, dimension, exact action position, permissions and live facility status on admission, before each interaction and after resume; membership in a base alone grants no permission to alter the world.
  5. Add a scoped "clear trees in this base" operation with a preview of the affected area and exclusions, an explicit world-changing confirmation and progress by bounded batch. Reuse existing tree observation, felling, protection, inventory and checkpoint paths. Fell eligible trees inside the confirmed territory using normal movement and tools; preserve other vegetation, protected trees, crop plots and builds unless separately authorized. Skip or report boundary-crossing trees whose felling would change blocks outside the territory. Respect harvest/drop handling, never force-load chunks, and stop or revalidate after a resize. Report cleared, skipped, pending and unobserved areas; completion requires evidence for the entire requested eligible area.
  **Done when.** Focused geometry and place tests cover reversed corners, exact edges, radius 100, a 100-by-200 rectangle, expansion, ambiguous names, overlapping claims, and two dimensions at the same coordinates. A provider-free `PlaceTests`, `FreeTimeTests` and `TreeFellingTests` scenario exercises owner position and look-target marking, saved bases and markers across reload, and two siblings seeing one warehouse reservation. Verify both contribute eligible work without duplicate construction, upkeep works at an approved plot or pen, and out-of-scope work is refused. Clear a confirmed base containing eligible and protected trees, one boundary-crossing tree and one unloaded area. After pause, reload or resize, verify exact in-bounds effects and truthful progress; no protected or outside block changes, no chunks force-load, and a proposal or canceled preview changes no world blocks.

- [x] **971. Let companions form temporary teams and offer useful help on their own.**

  **Problem and observable result.** Companions already split explicit crew orders, request carried items, and ask named teammates concrete questions. Extend this to ordinary work: companions with a shared objective can form a temporary team, divide independent steps to finish sooner, and ask for or offer a bounded action, item, or relevant information without a fresh owner order for each exchange. For example, when a teammate is gathering wood without an axe, a nearby companion with spare cobblestone and wood can offer a stone axe, craft one after acceptance if the recipe and station are available, and toss it within reach. The recipient picks it up and uses it to continue gathering. Other useful cases include offering spare supplies, taking a distinct scouting or gathering step, or answering a question about a verified resource site.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/coordination/minecraft/tool/CoordinationTools.java:42,76,132,191,212,237` exposes cross-owner help and handoff offers, teammate dialogue, leader-started shared objectives, owner-directed sharing, and requests for carried teammate stock. `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:289-334` checks live same-owner participants, surplus, and receiving room. `src/main/java/dev/friendai/features/crafting/minecraft/tool/CraftingTools.java:46-83` provides the crafting task. `src/gametest/java/dev/friendai/test/CompanionCoordinationTests.java:502,1231` covers physical receipts and distinct tree targets. The automatic sequence from a live need to an accepted offer, verified craft, and receipt still needs in-game coverage. Use #909 for repeatable teamwork measurements and #923 for shared world observations with freshness and scope.
  **Mini-plan.**
  1. Extend existing crew dispatch and shared objectives to coordinate eligible same-owner companions around active authorized work. Use live task needs, verified observations, surplus and reservations, available equipment and travel cost to pick a useful action. Split independent steps with existing work claims and dispatch policy. Form the team for the objective and release its claims on completion or cancellation.
  2. Route concrete questions, requests and unsolicited offers through existing teammate conversations and coordination, with a named recipient and a bounded scope. Allow acceptance, decline and expiry. Deduplicate offers for the same live need and recheck availability, permissions, reservations and the need before acting. Protect current owner orders and autonomy limits. Keep cross-owner interactions subject to existing consent and visibility rules.
  3. Use the existing queue and shared-objective evidence to run accepted work, including crafting with real materials and the required station. Reuse the physical handoff so the giver approaches and tosses the actual item and the receiver collects it through normal pickup. Count only verified work or pickup and release reservations after failure, stop or expiry.
  **Done when.** A provider-free `CompanionCoordinationTests` or `TeamDelegationTests` scenario gives one companion an active wood job and no axe, and another enough spare wood and cobblestone plus access to a crafting table. Without a separate owner instruction, verify one offer, acceptance, recipe costs, a real dropped axe, exact pickup and continued gathering with the axe. Verify that a decline, expired need, reserved stock, full bag or owner stop prevents unauthorized work or false receipts. Exercise a concrete information request and a two-worker objective with distinct targets. Compare ticks to the same verified quantity against a solo run in the same fixture.

- [x] **972. Assign companions to manage named bases and sustain their development.**

  **Priority:** P2. **Depends on:** #964 and #970 for persistent bases and authorized work scopes, and #966 for verified facility progress. Reuse #830, #834 and #835 for durable milestones, crew work and maintenance.
  **Problem and observable result.** Companions already retain individual development milestones, and the crew can share work on a base objective. Let the owner say "Make Mira the manager of Riverside" and assign another companion to a different base. An assigned manager should independently inspect its base, form and revise a long-term development plan, carry out permitted work or delegate it to eligible siblings, and maintain established facilities between milestones. The owner should be able to ask who manages a base, what is planned, what is usable now and what is blocked, and pause, replace or remove a manager through existing owner controls or chat and voice orders.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/autonomy/DevelopmentPlan.java:65-105,203-219` resolves individual milestones and `engine/src/main/java/dev/friendai/agent/autonomy/FreeTimeSave.java:69-78,163-176` persists them by companion id. `src/main/java/dev/friendai/server/agent/FreeTimeDriver.java:169-177,1065-1078` tracks autonomous objectives and per-body progress. `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:1622-1625,4573-4609` checks the existing primary role for shared development dispatch and summarizes the owner-wide base agenda. Reuse existing work claims and coordination admission, including #900 and #907 for verified work and reservations.
  **Mini-plan.**
  1. Store one accountable manager per base by stable base and companion ids in existing owner persistence. Allow different managers for different bases. Scope the manager's authority to explicitly assigned bases and approved work; a constructor or stock keeper elsewhere keeps their existing responsibilities. Preserve assignment across rename, reload and respawn. A missing, dismissed or held manager cannot start new work; record the blocker and support explicit reassignment without resetting base progress.
  2. Extend the existing development and maintenance policies with a shared, base-scoped plan of ordered, verifiable milestones, dependencies, material budgets and blockers. Use observed needs, owner priorities and authorized stock to plan across shifts, for example secure shelter and food, expand storage and the workshop, then improve access and capacity. Maintain crops, animals, storage, lighting and routes using ordinary approved tasks when a measured need arises. Keep completed evidence and approved intent when conditions change; replan the affected remaining work, and retry blocked milestones only when relevant evidence changes or their bounded retry is due.
  3. Run manager and delegated work through existing free-time admission, queues and shared objectives. Check the manager assignment, base scope, live permissions and stock at admission and execution; claim sites and materials once per objective. A manager can act independently within the owner's standing permissions and budget; request approval for territory changes, destructive work or spending beyond that scope. Owner orders and safety take precedence. On pause, removal or replacement, stop new dispatches from the old assignment, settle affected jobs through existing task controls, and let the next manager reuse verified progress without duplicate work.
  **Done when.** A provider-free `FreeTimeTests` and `TeamDelegationTests` scenario assigns two companions to two named bases with different needs. Without a fresh owner order for each action, each manager forms a plan, completes a verified milestone in its own scope, and responds to a maintenance need. Reload mid-plan and replace one manager while a job is pending; verify the new manager resumes the remaining work, duplicate jobs and material withdrawals do not occur, and the other base's plan stays independent. Test unavailable or held managers, direct owner overrides, changed permissions, exhausted budget and a damaged facility; inspectable status reports the next eligible step or concrete blocker. Existing crew leader and unassigned-companion flows remain covered.

- [x] **973. Give base zones their own permitted work and land-use rules.**

  **Priority:** P2. **Depends on:** #970 for base boundaries and markers.
  **Problem and observable result.** The owner can say "preserve this grove", "harvest and replant here", or "clear this warehouse plot and keep it open". A single clear-trees order respects those local rules. A protected grove remains intact, a renewable grove gets matching saplings after permitted harvesting, and an approved construction plot stays clear.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/autonomy/AutonomyBounds.java:13-38` supports named approvals by work kind; `src/main/java/dev/friendai/task/autonomy/PlaceGuard.java:28-84` checks live work permissions. `src/main/java/dev/friendai/features/mining/minecraft/task/FellTreeTask.java:415-418` already attempts to replant after felling. #970 adds marked plots and territory clearing.
  **Mini-plan.** Store named zone types, bounds, and work permissions on existing base markers and reuse the base's owner edit and preview paths. Support marking, resizing, inspecting and removing a zone. Apply the more restrictive applicable rule to conflicting zones and existing protection, and expose the effective rule and its source when inspecting a point. Feed the live zone decision into construction, clearing, harvesting, replanting and autonomous assignment; recheck every affected block on execution and after resume.
  **Done when.** `PlaceTests` and `TreeFellingTests` cover a protected grove overlapping a work zone, a renewable grove and a future warehouse plot in the same base. Harvesting and replanting occur only where authorized, clearing leaves the approved warehouse plot unplanted, and resizing a preserve zone during a queued job prevents subsequent cuts in the newly protected area.

- [x] **974. Route supplies to base warehouses and committed projects.**

  **Priority:** P2. **Depends on:** #970 for named facilities, #907 for shared reservations, and #833 for protected stock floors.
  **Problem and observable result.** The owner can say "store the harvest in the barn, deliver stone to the workshop project, and keep 32 oak logs in reserve". Companions should match verified stock to destinations by item category, project and priority, and see an active delivery before collecting the same deficit. A full or unreachable warehouse triggers an approved fallback or a concrete blocker.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/inventory/minecraft/tool/StorageTools.java:54,89,170` exposes store, take and inspect operations. `src/main/java/dev/friendai/task/interact/ContainerTransfer.java:16-36` reports measured transfers, and `engine/src/main/java/dev/friendai/agent/autonomy/SpendingFloors.java:10` owns stock floors. Use existing build-site storage and #912 maintenance needs.
  **Mini-plan.** Bind named warehouses, item categories, project destinations, priority and fallback rules to base facilities. Reuse verified container observations, stock-floor calculations and shared claims to cover only current deficits. Use normal pickup, transport and deposit tasks, reserve stock against one active delivery, verify actual receipts, and release or reconcile outstanding quantities after cancellation, partial delivery or reload. Keep unknown inventories out of verified counts.
  **Done when.** `StorageTests` and `TeamDelegationTests` script two workers supplying one project from verified stock. Assert one claim per needed amount, correct category routing, intact protected stock, and actual receipts with no duplicates after interruption and reload. A full primary warehouse uses the authorized alternative; if neither destination can take the items, progress remains truthful and unsent items are accounted for.

- [x] **975. Remember and use authorized routes between bases and outposts.**

  **Priority:** P2. **Depends on:** #970 for base and facility identity; reuse #964 for physical road segments.
  **Problem and observable result.** The owner can mark "this is the road from Riverside to the quarry" or "use this portal to reach the Nether outpost". Companions can inspect the route, travel or carry supplies along its verified legs, and report which segment is blocked. The owner can update or pause one route and authorize repairs on a specified segment.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/places/minecraft/tool/PlaceTools.java:67-76,264` navigates to a remembered place. `src/main/java/dev/friendai/features/navigation/minecraft/tool/MovementTools.java:107-122` registers the existing portal journey task, and #964 reserves road corridors within a site plan.
  **Mini-plan.** Store owner-scoped links between base or outpost entrances with ordered, bounded waypoints and verified portal entrance and exit references. Reuse movement, portal tasks and delivery claims for each physical leg, revalidate the destination dimension and arrival, and distinguish known blocked legs from unobserved ones. Resume from a verified waypoint, use an approved alternative only within its travel policy, and route authorized repairs through existing construction tasks.
  **Done when.** A scripted `ResourceJourneyTests` or portal/navigation GameTest follows an ordinary route to an outpost and a route to another dimension through the recorded portal. Verify arrival at the named destination, correct delivery receipt, resume between legs, and safe handling of a blocked road, wrong portal exit and unknown leg. An explicit repair affects only the approved segment.

- [x] **976. Control autonomous work by base and activity.**

  **Priority:** P2. **Depends on:** #970 for named bases and #972 for manager assignment and status.
  **Problem and observable result.** The owner can say "pause construction at North Base but keep tending the farm", inspect what workers are doing and what they need, and resume only the intended activity. Rules can cover construction, resource gathering, mining, farming, animal care, deliveries and maintenance, with a base budget and optional limits on worker count or travel.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/autonomy/AutonomyBounds.java:13-38` supplies approved places and travel limits. `src/main/java/dev/friendai/server/agent/FreeTimeDriver.java:428-429,1065-1078` persists owner priority and per-body milestone progress. `src/main/java/dev/friendai/task/autonomy/PlaceGuard.java:28-84` enforces live work bounds. Coordinate with #832, #970 and #972.
  **Mini-plan.** Add owner-editable activity settings to the existing base policy and expose status through existing free-time and base views. Resolve these rules under existing protection, zone rules, owner approvals and standing spending limits. Apply changes to future and active work at existing safe stop or hold points, revalidate immediately before world changes, and use existing reservations and checkpoints so pause releases or retains claims consistently. Resume eligible work from verified progress; keep explicit owner orders and safety behavior under their existing authority.
  **Done when.** `FreeTimeTests` and `TeamDelegationTests` give two bases independent limits. Pausing construction blocks new and pending building actions at one base while its farm and construction at the other base continue. Status names the worker, activity, pause or blocker. Reload retains the policy, resume continues verified work once, and budget exhaustion or a revoked zone permission prevents the next unauthorized action.

- [x] **977. Let ready structured plans run while another plan waits for world evidence.**

  **Priority:** P1.
  **Problem and observable result.** A higher-priority structured plan with an unknown condition can win every queue poll without producing a job. Another structured plan that could produce ready work never gets a turn. A cursor waiting before its first job can also miss the blocked-plan diagnostic and wait indefinitely by default.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/execution/QueueDriver.java:402-410,440-456,469-474,520-527,657-685` selects one tree, retains an undecided cursor and reports blockers from materialized jobs. `src/main/java/dev/friendai/server/execution/tools/QueueTools.java:555` defaults to no plan deadline.
  **Mini-plan.** Keep unknown facts undecided. Within a bounded dispatch, allow other eligible trees to advance when a selected tree cannot emit work, preserving priority among executable work. Surface the missing fact from the cursor and use existing bounded inspection or recovery for generated plans. Keep explicit waits and holds valid.
  **Done when.** `ConditionalPlansTests` puts a high-priority tree behind an unloaded `block_at` condition and a runnable tree behind it. The runnable tree starts, the first plan exposes its missing fact and skips neither branch, and it resumes correctly when the fact becomes known. Cover an explicit hold and a generated plan whose fact stays unavailable.

- [x] **978. Repair missing-item guards using the total stock the job requires.**

  **Priority:** P1. Follow-up to #958 for automatic queue repair.
  **Problem and observable result.** When a job needs 10 items and the companion carries 6, its repair schedules `obtain_item count=4`. The tool sees 6 already carried and finishes immediately. The original job stays blocked and the same repair is deduplicated.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/execution/queue/IdleRepairPolicy.java:77-87` computes the shortage. `src/main/java/dev/friendai/server/execution/ExecutionCoordinator.java:2662-2664,2702-2706` deduplicates the remedy and sends the shortage as `count`. `src/main/java/dev/friendai/features/acquisition/minecraft/task/ObtainTask.java:565-568` uses `count` as the required total.
  **Mini-plan.** Carry the required total in the typed remedy, retain the shortage for diagnosis and pass the total to the existing tool. Use live stock to determine whether the original guard is satisfied and preserve the bounded retry policy when stock is still short.
  **Done when.** `IdleRepairPolicyTest` proves the remedy preserves both the shortage and target. A `QueueTests` scenario starts at 6/10, acquires exactly the remaining four and activates the original job once. A failed remedy leaves a concrete blocker and cannot start its dependent job.

- [x] **979. Admit a verified first stage of a fresh owner order and keep the remaining obligation.**

  **Priority:** P1. Supports #952 and #964.2.
  **Problem and observable result.** The planner is asked for the smallest next stage, but admission discards the stage for a fresh owner order and checks the whole order. Gathering construction materials can therefore be rejected after the consultation even when it is a useful independent stage. Active goals accept a stage's `has_item` fact without checking whether the item contributes to the order.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/plan/PlannerPrompt.java:13,23-25` requests one stage. `src/main/java/dev/friendai/server/agent/PlannerFacade.java:668-707` preserves the stage only for an active goal. `src/main/java/dev/friendai/server/execution/tools/QueueTools.java:370-387` otherwise checks the whole order. `engine/src/main/java/dev/friendai/agent/goal/GoalCoverage.java:126-143` accepts companion stock as a stage fact.
  **Mini-plan.** Reuse the existing order intent, goal stage and evidence checks for a fresh staged order. Admit a bounded first stage only when it contributes to the grounded order, retain the remaining work and verify the effect before advancing. Preserve preview, approval and permission checks and the whole-order path for unstaged plans.
  **Done when.** `PlannerTests` and `GoalCoverageTest` cover a fresh build order that starts its valid supplies stage, verifies the stock and keeps the construction outstanding. Reject an unrelated stocked-item stage and preserve the original order when a preview awaits approval.

- [x] **980. Scope detached planner invalidation to the order it answers.**

  **Priority:** P1. Complements #915 and #952.
  **Problem and observable result.** After the companion acknowledges a detached planner consultation, an unrelated execution failure on the same companion can silently discard the proposal. The owner hears the acknowledgement and the order never starts.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:611-625,1828-1839,2039-2050` has a per-brain failure counter for detached proposals and a more specific relevance check for running turns.
  **Mini-plan.** Carry the consultation's relevant order, plan and goal scope through detachment. Revalidate relevant changed facts before admission and return an actionable outcome when they invalidate the proposal. Preserve stop, correction, replacement and live access checks.
  **Done when.** `CompanionBrainPlannerTest` holds a proposal in flight, fails an unrelated job and verifies that the accepted order still queues once. Repeat with a relevant failure, a correction and a stop. Stale work never starts, and a relevant blocker reaches the owner once when the order still stands.

- [x] **981. Keep dependent plans waiting when the prerequisite plan did no work.**

  **Priority:** P1. Follow-up to #902 for `plan_done` dependencies.
  **Problem and observable result.** A structured plan can skip every action, report `nothing_done` and still be archived as successful. A dependent plan can then run even though the required effect never happened.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/execution/QueueDriver.java:530-535,629-654` advances past skipped work and archives the successful terminal disposition. `src/main/java/dev/friendai/task/queue/CompanionGuardFacts.java:456-467` reads archive success for `plan_done`.
  **Mini-plan.** Preserve the distinction between cursor completion, omitted work and verified completion at the existing archive and dependency boundary. Retain safe optional skips after required work, and count an already-satisfied result only when live evidence establishes it.
  **Done when.** `ConditionalPlansTests` makes every productive action skip after admission and verifies that a dependent plan cannot start from the archived result, including after reload. Optional omissions still allow a dependent plan after the required work is verified.

- [x] **982. Keep limited reserve searches out of active acquisition decisions.**

  **Priority:** P1.
  **Problem and observable result.** A low-budget reservation query can cache an incomplete search. The active batch can reuse it after budget renewal and report that a required station cannot be made even when a complete search would find a feasible recipe.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/acquisition/minecraft/task/BatchObtainTask.java:389,437-440,618-631,745-765,850-857` shares the cache by item and count across queries. `engine/src/main/java/dev/friendai/features/crafting/StationFallback.java:40-71` consumes the feasibility answer.
  **Mini-plan.** Cache settled answers and keep budget exhaustion distinct from an unavailable station. Reuse completed evidence on the live pass and defer or resume a cut decision through the existing work allowance.
  **Done when.** `AcquisitionPlanningBudgetTests` runs a limited reservation query first and a full active pass over the same world and inventory. The feasible station is found, a genuinely unavailable station still yields its blocker, and completed searches remain reusable.

- [x] **983. Validate construction coverage separately for each requested building and site.**

  **Priority:** P1. Follow-up to #814 and supports #969.
  **Problem and observable result.** A plan for a house and barn can satisfy coverage with one generic build action. A proposal can also supply different coordinates for a site already grounded by the order.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/goal/GoalCoverage.java:263-332` shares one build flag and parts set across all structures. `src/main/java/dev/friendai/server/agent/PlannerFacade.java:729-748` passes proposal sites into `engine/src/main/java/dev/friendai/agent/goal/OrderIntent.java:158-180`, which can replace an existing site.
  **Mini-plan.** Retain independently grounded sites when filling missing site fields. On each executable path, match declared build actions to the requested structures, sites and parts. Use existing clarification when matching is ambiguous.
  **Done when.** `GoalCoverageTest` and `PlannerTests` reject a one-building response to a house-and-barn order and a proposal that moves an agreed site. A complete two-site plan passes, including conditional paths that cover both buildings.

- [x] **984. Apply normal live admission checks to repairs that replace an unstarted tree.**

  **Priority:** P1. Complements #918 and #958.
  **Problem and observable result.** A planner repair can install a whole replacement tree with an invalid guard or an immediately idle path that normal plan admission would refuse. The installed repair can then stall or do no work.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/PlannerFacade.java:577-613` checks tool access and patches the tree directly. `src/main/java/dev/friendai/server/execution/tools/QueueTools.java:547-582` checks live guards, craft prerequisites and immediately idle trees on ordinary admission.
  **Mini-plan.** Reuse the applicable live plan checks on replacement nodes before mutating the queue. Retain the target fingerprint, principal binding and current authorization, and return a concrete rejection reason.
  **Done when.** `PlannerTests` rejects a whole-tree repair containing an invalid registry reference or a branch that skips all productive work immediately, keeps the original queue intact on refusal, and installs an authorized valid repair once.

- [x] **985. Measure and bound aggregate acquisition planning work per server tick.**

  **Priority:** P2. Related to #828 and #917.
  **Problem and observable result.** A completed acquisition subtask can trigger a fresh world scan and solve even when it only adds a planned inventory item. Active companions each get a full planning allowance even after the tick's shared allocation is spent. The resulting tick-time impact under concurrent work is unmeasured.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/acquisition/minecraft/task/ObtainTask.java:606,694-723,756-792` refreshes evidence, reuses only matching snapshots and takes the first planned step. `src/main/java/dev/friendai/task/TaskContext.java:187-198` grants a floor per active decision. `ObtainTask.java:846-863` already reports planning time and work.
  **Mini-plan.** Measure per-tick planning cost with one and several concurrent acquisitions. Reuse the verified remainder while its dependencies still hold. If concurrent decisions exceed the tick target, defer or resume through the existing budget without turning deferral into a failed order.
  **Done when.** A repeatable `AcquisitionPlanningBudgetTests` scenario reports scan count, solve work, tick cost and time to the same verified result before and after under identical inputs. Multiple workers make progress and a changed source or inventory invalidates the affected remainder.

- [x] **986. Answer short self/status questions locally from live state and record the exchange.**

  **Priority:** P2. **Depends on:** none. Extends the opt-in local control allowlist added in commit cbb6585ac.
  **Problem and observable result.** The opt-in local layer (`chat.localControlIntents`) matches only stop, follow, stay, come, sleep and where (`engine/src/main/java/dev/friendai/agent/chat/LocalControlIntents.java:15-23,50-108`). Short owner questions such as "what can you do?", "what are you doing?" or "where are you going?" still spend a full model request and fail without a provider, although the answer is bounded by the enabled tools/settings and the live task or queue. `LocalOrderExecutor` sends a translated line and calls `logDirectDelivery` only (`src/main/java/dev/friendai/server/agent/chat/LocalOrderExecutor.java:36-96`, `src/main/java/dev/friendai/server/agent/CompanionSessions.java:478-506`), which emits a diagnostic record and never posts a conversation turn, so the next model request does not see what the owner was told. AI-Companion answers capability/status questions locally from its registry and records the exchange for the next request (`src/main/java/dev/aicompanion/client/CompanionLocalAnswers.java`, `CompanionAbilities.java`).
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/chat/LocalControlIntents.java:15-23,50-108`; `engine/src/test/java/dev/friendai/agent/chat/LocalControlIntentsTest.java`; `src/gametest/java/dev/friendai/test/LocalOrderTests.java`; `src/main/java/dev/friendai/server/agent/chat/LocalOrderExecutor.java:36-96,138-173`; `src/main/java/dev/friendai/server/agent/chat/ChatRouter.java:77-87`; `src/main/java/dev/friendai/server/net/VoiceTranscriptHandler.java:170-172`; `src/main/java/dev/friendai/server/agent/CompanionSessions.java:478-506`; `src/main/java/dev/friendai/server/agent/tools/FriendaiTools.java:80-116`; live work facts in `src/main/java/dev/friendai/server/execution/ExecutionCoordinator.java:699-760`. `ARCHITECTURE.md:2175` is stale: it says there is no phrase shortcut, while `LocalOrderExecutor` and `LocalControlIntents` exist; align the guide in the same change that touches the local layer.
  **Mini-plan.** Extend the closed `LocalControlIntents` enum/allowlist with a few exact owner phrases for capabilities, current work and travel status. Build answers from live sources only: the caller-visible tool catalogue and enabled settings, and the companion's active job/task or queue summary; never expose internal names, logs, diagnostics or raw coordinates beyond the existing where reply. Keep the existing single-phrase, owner-only, addressed, length, negation and clause guards; guests, other subjects, open questions and anything ambiguous stay on the model path. Reuse the normal conversation/transcript delivery path so the owner line and local reply are recorded once for the next model turn (extend the same recording to existing local orders if that reuses the same path). Add translation keys to every `src/main/resources/assets/friendai/lang` file.
  **Done when.** `LocalControlIntentsTest` covers each new phrase and rejects unaddressed, negated, multi-clause, quoted and open lines; `LocalOrderTests` proves the answers use zero provider requests (`requests==0`), reflect a disabled tool and a changed active task, keep guests and ambiguous lines on the model path, and the next model request includes the recorded local exchange. Existing `LocalOrderTests` stay green and `LangFilesTest` passes for every locale.

- [x] **987. Let the owner steer an interactive boat cruise with short local commands.**

  **Priority:** P3. **Depends on:** none. Complements #843, #869 and #884 for boat travel.
  **Problem and observable result.** `ride_to`/`RideVehicleTask` only rows a boat to one destination and docks (`src/main/java/dev/friendai/features/navigation/minecraft/tool/MovementTools.java:124-146`, `RideVehicleTask.java:40-44,161-190`). An owner who wants to cruise together cannot start a helm session, ask for a relative course change, follow a coast with a chosen offset, pause/continue, seek a river/village side or dock on request without a fresh model-planned destination. The companion should take the helm of a free two-seat boat or launch its carried boat, wait for the owner to board, and stay on the water while short commands adjust heading/course, hold an offset from a coast, pause/resume or dock. Steering commands must be handled locally while that ride is active; a model round trip per "left 15 degrees" is unusable.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/navigation/minecraft/tool/MovementTools.java:124-146`; `src/main/java/dev/friendai/features/navigation/minecraft/task/RideVehicleTask.java:40-44,161-190,242-304,834` (launch/boarding/input steering/dock and retrieve); `engine/src/main/java/dev/friendai/features/navigation/WaterRoute.java:11-110`; route handoff in `GoToTask` and checkpoint `NavigationCheckpoints.rideTo`; `src/gametest/java/dev/friendai/test/BoatTests.java:56-120,119-160,222-306`; local layer `engine/src/main/java/dev/friendai/agent/chat/LocalControlIntents.java:15-23,50-108` and `src/main/java/dev/friendai/server/agent/chat/LocalOrderExecutor.java:36-96`. AI-Companion reference: `src/main/java/dev/aicompanion/entity/CompanionBoatHeadingRoute.java`, `CompanionBoatChannelRoute.java`, `CompanionBoatCrossing.java`.
  **Mini-plan.** Reuse the existing launch, boarding, vanilla input steering, docking/retrieve and navigation checkpoint as a bounded cruise mode of the existing navigation task/tool (an optional course/mode on `ride_to`, or a new tool registered in `MovementTools`), without a second queue or vehicle system. Keep one active ride identity for owner and boat; state is heading or course goal, coast offset/goal, paused flag and deadline, and a minimal checkpoint for resume. Resolve short owner commands ("left/right/hard left/hard right", "follow this coast at offset N", "stop/continue", "dock") through the existing opt-in local layer only when that ride is active and the speaker is its owner; ambiguous, unaddressed, guest or multi-clause lines still go to the model. Use `WaterRoute`/surface probes for landing and obstacle checks, never steer or break an unrelated boat, never force-load chunks, and preserve the existing owned-boat accounting.
  **Done when.** `BoatTests` starts a cruise in the water arena, observes launch/boarding and real input-driven turns for left/right commands, coast following with a configured offset, pause/resume and docking with owned-boat retrieve; an unrelated boat, landlocked target and obstructed route are refused honestly; stop/cancel releases controls and leaves at most the owned boat. `LocalOrderTests` proves the short commands run with zero provider requests for the owner in that ride while guest and ambiguous lines reach the model. Add the interactive owner-in-boat scenario to `MANUAL_CHECKLIST.md` and localize every new message.

- [x] **988. Fall back once to a JSON reply protocol when a provider rejects tool calling.**

  **Priority:** P3. **Depends on:** maintainer approval of an extra response protocol (architecture-level decision; ask before coding).
  **Problem and observable result.** Every profile is expected to support native tool calling: `OpenAiChatProtocol.toWire` sends `tools` whenever specs exist and `LlmProtocol.supportsTools` is informational (`engine/src/main/java/dev/friendai/agent/llm/protocol/LlmProtocol.java:10-18`, `OpenAiChatProtocol.java:155-177`), and `README.md:174,182` tells users to pick a tool-capable model. A local or OpenAI-compatible server that rejects `tools` fails the request even when it can answer a bounded JSON plan; AI-Companion detects a typed tool rejection and retries once in a JSON `{reply, steps}` mode (`src/main/java/dev/aicompanion/client/OpenRouterClient.java:404,849-862,1214`). Friendai should spend one bounded retry only after a typed tool-unsupported refusal and otherwise behave exactly as today.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/llm/protocol/LlmProtocol.java:10-18`; `engine/src/main/java/dev/friendai/agent/llm/protocol/OpenAiChatProtocol.java:155-177`; bounded retry and typed-error pattern in `src/main/java/dev/friendai/llm/LlmClient.java:560-635` and `engine/src/main/java/dev/friendai/agent/llm/ReasoningPolicy.java:14-20,61-93`; existing JSON planner prompt and strict parser `engine/src/main/java/dev/friendai/agent/plan/PlannerPrompt.java:10-21`, `PlannerParser.java:24-105`; argument/tool validation `engine/src/main/java/dev/friendai/execution/tool/ToolRegistry.java` and `CompanionBrain.onResponse` (`engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:2916+`); in-JVM provider tests `src/test/java/dev/friendai/llm/LlmClientTest.java` and `src/test/java/dev/friendai/agent/llm/protocol/OpenAiChatProtocolTest.java`.
  **Mini-plan.** Recognize only a typed 400/404/422 refusal naming tools/functions (not auth, rate-limit, timeout or transient faults) in `LlmClient`'s bounded attempt policy, and only when the request carried tools. Retry once with the same system/messages, no `tools` field and a compact JSON instruction in the system prompt; request a JSON object response where the protocol supports it. Reuse the existing JSON plan shape and strict `PlannerParser` rather than adding a third parser; map the reply and ordered steps to `ToolCall`s so unknown/unoffered tools and malformed arguments become ordered error results through the normal `ToolRegistry` path, never exceptions. Keep `offeredTools`/access, generation cancellation, output/character bounds and the two-attempt ceiling; never retry a tool-less request or loop after a second failure, and disable fallback on streaming unless it settles within the same deadline. Record a redacted telemetry event for the fallback.
  **Done when.** `LlmClientTest` (local in-JVM HTTP server) shows a 400 tool-unsupported refusal triggers exactly one tools-less JSON request, its text and steps become ordered `ToolCall`s and execute once; a normal profile sends zero fallback requests and a second failure ends with the existing typed provider error. `OpenAiChatProtocolTest` verifies the fallback wire body omits `tools`; malformed JSON, an unoffered tool and malformed arguments each produce the normal ordered refusal/error result with no exception, and cancellation drops a late fallback. `./gradlew test --tests '*LlmClientTest' --tests '*OpenAiChatProtocolTest'` passes.

- [x] **989. Add opt-in OpenRouter upstream-provider preferences to LLM profiles.**

  **Priority:** P3. **Depends on:** none.
  **Problem and observable result.** OpenRouter routes one model across upstream providers with different tool-call fidelity and latency, but a Friendai profile chooses only preset, model, base URL and protocol routing; the chat body never carries OpenRouter's `provider` routing field (`engine/src/main/java/dev/friendai/agent/llm/protocol/OpenAiChatProtocol.java:155-177`; `src/main/java/dev/friendai/llm/LlmClient.java:658-661` handles only the OpenRouter reasoning shape). AI-Companion sends `provider: {require_parameters, allow_fallbacks, ignore:[...]}` and excludes specific upstreams for DeepSeek where tool-call step counts were corrupted (`src/main/java/dev/aicompanion/client/OpenRouterClient.java:862,874-887`). In Friendai the owner should be able to configure optional OpenRouter upstream preferences per profile, sent only for the OpenRouter provider; absent configuration keeps the current behavior.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/llm/provider/LlmProfile.java:15-25`; `engine/src/main/java/dev/friendai/infrastructure/config/ServerConfig.java:92-108,430-460,825-843` (`ProfileConfig`, validation, `toLlmProfile`); `engine/src/main/java/dev/friendai/agent/llm/model/LlmRequest.java:10-33`; provider-aware body hook `ProtocolSupport.applyReasoning`/`ReasoningPolicy.fields` (`engine/src/main/java/dev/friendai/agent/llm/protocol/ProtocolSupport.java:51-68`) and `OpenAiChatProtocol.toWire`; `LlmClient.reasoningProtocol` (`src/main/java/dev/friendai/llm/LlmClient.java:658-661`); tests `src/test/java/dev/friendai/llm/LlmClientTest.java:210-243` and `engine/src/test/java/dev/friendai/infrastructure/config/ConfigStoresTest.java`.
  **Mini-plan.** Add an optional bounded provider-preference object to `ProfileConfig` and carry it through `LlmProfile`/`LlmRequest` to the OpenRouter wire body only (`requireParameters`, `allowFallbacks`, bounded `only`/`ignore` provider lists). Validate provider slugs, list sizes and booleans in `ServerConfig.validate`, document that the setting applies only to the `openrouter` preset, and keep an absent field emitting no `provider` object at all. Do not hard-code another mod's model-specific exclusions; ship them only as documented example values. Bump `ServerConfig.VERSION` and add the tested `ConfigStores.server` transition; update `README.md` where the profile settings are documented.
  **Done when.** `LlmClientTest` proves an OpenRouter profile sends the exact `provider` object while a non-OpenRouter profile never sends it and an unset preference leaves the body unchanged; `ServerConfig` validation rejects invalid slugs, oversized lists and non-boolean fields. `ConfigStoresTest` loads a config from the previous version with the new default and no data loss. `README.md` documents the new keys if they are player-visible, and the affected unit test groups pass.

- [x] **990. Make the per-companion follow-target control reach the server and preserve sibling choices.**

  **Priority.** P1. **Depends on:** #929. Follow-up from the 2026-12-26 changed-since audit.
  **Problem and observable result.** The new `SetFollowTarget` request encodes and decodes as control operation 33, but `ProtocolFamily.CONTROL` allows only operations 1..32, so frame encoding/decoding rejects the client request and the new menu control cannot reach the server at all. Separately, `CompanionLifeData.setFollowMode` clears the whole `companionFollowTargets` map whenever it is non-empty, so any legacy follow toggle on one companion erases every sibling's saved target.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/protocol/ProtocolFamily.java:12-14`; `engine/src/main/java/dev/friendai/protocol/ClientRequestCodec.java:529,607`; `engine/src/main/java/dev/friendai/protocol/ProtocolFrameCodec.java:17,63`; `src/client/java/dev/friendai/client/ui/SettingsTab.java:109`; `src/main/java/dev/friendai/server/net/CompanionRequestHandler.java:237`; `src/main/java/dev/friendai/entity/CompanionLifeData.java:207-223`; callers `src/main/java/dev/friendai/features/navigation/minecraft/tool/MovementTools.java:69-73`, `src/main/java/dev/friendai/server/agent/tools/FreeTimeTools.java:96`, `src/main/java/dev/friendai/server/execution/tools/ControlTools.java:70-71`, `CompanionRequestHandler.java:235`.
  **Mini-plan.** Add operation 33 to the CONTROL client-to-server operations. Keep `companionFollowTargets` when `setFollowMode` updates the legacy flag; scope any legacy follow change to the selected companion in the handler/tool callers instead of clearing all siblings. Add codec/`ProtocolFamily` assertions and a `CompanionLifeData` sibling-retention test covering each legacy call path.
  **Done when.** A `SetFollowTarget` frame encodes, passes the family gate, decodes and reaches the server; toggling legacy follow on one companion leaves every sibling's `NAMED`/`LEADER`/`STAY` choice stored; focused protocol and persistence tests pass alongside `FollowTargetSettingTest`.

- [x] **991. Correct follow-target resolution after leader promotion, target dismissal and role-follow grouping.**

  **Priority.** P1. **Depends on:** #929 and #990.
  **Problem and observable result.** A companion promoted to leader keeps a stored `LEADER` choice; `FollowTargets.createsCycle` resolves that stored choice back to the same companion and reports a false cycle, so followers cannot choose the new leader and auto-regroup is refused. A retired `NAMED` target is cleared by `defaultFollowTarget` but a running quiet default `FollowTask` toward it is not refreshed, so the follower waits forever while the menu shows the fallback. Leader-role followers built by the tool path store the leader id as `targetCompanion` while default/menu followers store null, so `followsSameTarget` never groups them into one formation.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/navigation/minecraft/FollowTargets.java:30-45`; `src/main/java/dev/friendai/entity/CompanionEntity.java:555-570`; `src/main/java/dev/friendai/server/execution/ExecutionCoordinator.java:1495-1500,2847-2856`; `src/main/java/dev/friendai/features/navigation/minecraft/task/FollowTask.java:172-180,631-637`; `src/main/java/dev/friendai/entity/CompanionManager.java:1026-1050`; `src/main/java/dev/friendai/server/net/CompanionRequestHandler.java:496-498`; `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:3116-3119`; `src/main/java/dev/friendai/features/navigation/minecraft/tool/MovementTools.java:77`.
  **Mini-plan.** Treat a `LEADER` choice that resolves to the node itself as terminal STAY in cycle detection, or clear/normalize a self-leader choice on promotion. Refresh or clear the active default follow task whenever an invalid stored target is cleared. Normalize leader-role construction or compare resolved leader ids in `followsSameTarget`. Add tests for promotion followed by leader selection/auto-regroup, dismissal during quiet follow, and two role followers sharing a formation, plus the missing follow-target GameTest coverage beyond `FollowTargetSettingTest`.
  **Done when.** A promoted leader's followers can select leader/named leader and auto-regroup; dismissing a named target makes its follower switch to the fallback target on a following tick; two leader-role followers built through different paths group and apply lag handling together; `TeamDelegationTests`/`CompanionSiblingTests` cover these scenarios.

- [x] **992. Extract the redstone sorter's test feed from the companion's carried stock.**

  **Priority.** P1.
  **Problem and observable result.** `sorterPreflight` requires the companion to carry `sorterTargetCount + 2` sorted items and 1 other item; `sorterLoadFilter` extracts only target+filler, while `sorterFeedTest` inserts brand-new stacks of both test items into the input chest without extracting them. A successful sorter order therefore creates 2 sorted items and 1 other item in survival while the companion keeps its stock.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/construction/minecraft/task/RedstoneMechanismTask.java:411-415,631-646,667-675`; `src/gametest/java/dev/friendai/test/ToolTests.java:1754-1789`.
  **Mini-plan.** Pass the companion into `sorterFeedTest`, extract the exact 2 matching and 1 overflow test items before insertion, and fail safely without touching the input chest on shortage. Update the sorter test to assert the companion's matching and other item counts drop.
  **Done when.** `ToolTests.sorterToolRoutesMatchingAndOverflowItems` proves the companion carries target+filler before the task and only the unused stock after it, with no net item creation; a shortage case refuses before feeding.

- [x] **993. Keep local voice control exchanges in the private audience.**

  **Priority.** P1.
  **Problem and observable result.** `LocalOrderExecutor.record` has no audience parameter and `CompanionSessions.recordLocalExchange` hardcodes `Audience.PUBLIC` for both transcript rows and `brain.recordLocalExchange`. Push-to-talk calls the local executor before its private delivery path, so a private local line such as "Ada, stop" or "Ada, what are you doing?" becomes a public transcript entry, can appear in public queries and is missing from the private history used by the next private turn.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/chat/LocalOrderExecutor.java:47-97,223-233`; `src/main/java/dev/friendai/server/agent/CompanionSessions.java:510-557`; `src/main/java/dev/friendai/server/net/VoiceTranscriptHandler.java:170-175,194`; `src/main/java/dev/friendai/server/agent/chat/ChatRouter.java:77-87`.
  **Mini-plan.** Thread the source/audience from both callers through `tryRun`, `record` and `recordLocalExchange`; use `Audience.PRIVATE` for private voice and preserve the existing public behavior for public chat; record both transcript rows and the brain exchange with that same audience.
  **Done when.** `LocalOrderTests` (and unit coverage of the recorder) shows a private voice local exchange is visible only to private queries/history, a public chat local exchange remains public, and no private line leaks into public transcript or history.

- [x] **994. Admit explicit-coordinate builds under the bound plan dimension.**

  **Priority.** P1.
  **Problem and observable result.** `GoalCoverage.matchesBuild` rejects a placed build step when the target site binds a dimension and the action site does not, but `OrderIntent.siteOf` reads the action dimension only from `args.get("dimension")`, an argument `build_structure` does not accept. `sitesInWorld` binds every plan site to the companion's dimension, so an ordinary explicit-coordinate `build_structure` plan fails coverage and is refused at admission as "no build step plans it".
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/goal/GoalCoverage.java:380-397,640-651`; `engine/src/main/java/dev/friendai/agent/goal/OrderIntent.java:202-223`; `src/main/java/dev/friendai/server/agent/PlannerFacade.java:788-793`; `src/main/java/dev/friendai/features/construction/minecraft/tool/BuildTools.java:220-274`.
  **Mini-plan.** Compare dimensions only when the action site itself binds one, or fill an unbound action site with the plan's companion dimension; keep a real cross-dimension mismatch refused. Add `GoalCoverageTest` and `PlannerTests` cases that build an order with `withBuildSites(sitesInWorld(planWithCoords, "minecraft:overworld"))` and verify admission.
  **Done when.** Explicit-coordinate build plans pass `checkPlan` and queue admission; a plan naming a different bound dimension is still refused; existing construction coverage tests stay green.

- [x] **995. Link a fresh staged owner order to its first queued plan.**

  **Priority.** P1. Supports #979.
  **Problem and observable result.** For a fresh staged `OwnerOrder`, `PlannerFacade.apply` creates a primary goal with `board.set` but calls `QueueTools.addPlan` with `linkGoal=activeGoal=false`, no `goal_id` and no goal link; `onQueued` records the stage on the created goal, whose `planId` stays 0. Plan settlement therefore cannot find the owning goal, the stage never advances at the task boundary, and the next ActiveGoal prompt keeps the stale stage and its tool scope.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/PlannerFacade.java:684-740`; `src/main/java/dev/friendai/server/execution/tools/QueueTools.java:530-538,603,660`; `src/main/java/dev/friendai/server/agent/SessionEvents.java:218-247`; `src/gametest/java/dev/friendai/test/PlannerTests.java:1913-1976`.
  **Mini-plan.** Pass the created goal through the existing link path and attach it to the queued plan before the stage is recorded; keep the existing active-goal link path unchanged. Extend the staged `PlannerTests` case to assert the goal's `planId` equals the queued plan id and that the next stage can be admitted after the first completes.
  **Done when.** The created goal links to the first plan, a completed first plan advances the stage on verified live facts, and the next ActiveGoal turn can plan the build stage instead of repeating the stale stage.

- [x] **996. Defer batch acquisition only when the shared allowance cut the pass at its floor.**

  **Priority.** P1. Follow-up to #985.
  **Problem and observable result.** `BatchObtainTask.planCandidates` sets `planningWorkLimited` for every `plan.limited()`, including the planner's default 20,000-evaluation and copy caps; both `Blocked` and empty-leg handling then return `RUNNING` every tick. A complex batch plan that hits the default cap repeats the expensive solve until the 24,000-tick timeout and loses the limited-plan failure message.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/acquisition/minecraft/task/BatchObtainTask.java:625-660,845-858`; `src/main/java/dev/friendai/features/acquisition/minecraft/task/ObtainTask.java:725-733`; `engine/src/main/java/dev/friendai/features/acquisition/WorkAllowance.java:22-28`; `engine/src/main/java/dev/friendai/features/acquisition/ObtainPlanner.java:401-423`.
  **Mini-plan.** Use the same floor-cut condition as `ObtainTask` (`spentEvaluations() > 0` and plan evaluations at or below `MINIMUM_EVALUATIONS`) before deferring; report a default-cap plan as terminal limited failure with the existing summary. Add a capped-planner failure test and a floor-cut defer/resume test.
  **Done when.** `AcquisitionPlanningBudgetTests` proves a default-capped batch reports its limited failure once without looping and a pass cut at the shared minimum allowance resumes on the next tick to the same verified result.

- [x] **997. Honor autonomous spending floors for maintenance furnace fuel and per-item container keeps.**

  **Priority.** P1.
  **Problem and observable result.** `UseBlockTask.tickFuel` takes the first matching carried fuel and removes `placed` without checking `c.autonomous()` or `SpendingFloors`, so free-time `MAINTAIN_FUEL` can spend fuel below the owner's floor. `ContainerTakeRun` enforces keep floors with one aggregate `above` surplus over all matching item types, so mixed matching stacks (for example 40 spruce under keep 32 plus 10 oak with a tag matcher) allow `ContainerTransfer.take` to withdraw 18 spruce and leave 22.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/interaction/minecraft/task/UseBlockTask.java:190-245`; `engine/src/main/java/dev/friendai/agent/autonomy/ReflexPlans.java:110-124`; `src/main/java/dev/friendai/features/cooking/minecraft/task/SmeltTask.java:749`; `src/main/java/dev/friendai/task/interact/ContainerTakeRun.java:189-226`; `src/main/java/dev/friendai/task/interact/ContainerTransfer.java:51-64`; `engine/src/main/java/dev/friendai/features/memory/OwnerAgreements.java:185-193`.
  **Mini-plan.** In `tickFuel`, when autonomous, select/cap fuel through `FuelPolicy` and `SpendingFloors` (or refuse with a floor summary). In container withdrawal, pass per-item remaining keep allowances into slot selection instead of one aggregate total. Add a `FreeTimeTests`/`UseBlockTests` coal-floor case, a `StorageTests` or GameTest mixed-tag case, and keep non-autonomous fuel loading unchanged.
  **Done when.** Autonomous maintenance leaves protected fuel above the floor, mixed tag withdrawals stop at each item's floor, and direct owner fuel/withdrawal commands still work.

- [x] **998. Scope cached maintenance facts to the companion that requested them.**

  **Priority.** P1.
  **Problem and observable result.** The maintenance cache key in `AutonomyFactsBuilder` includes only dimension, anchor, radius and autonomy settings, while `maintenanceNow` depends on companion-specific storage read permission, carried seeds and carried fuel. One `AutonomyFactsBuilder` is shared by the single `FreeTimeDriver` for all companions, and the site cache is cleared only when the game tick changes, so a second sibling in the same tick receives the first sibling's farm deficits, fuel choice and storage sites.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/AutonomyFactsBuilder.java:304-319,394-405,477,495-520,539-579,614-640`; `src/main/java/dev/friendai/server/agent/FreeTimeDriver.java:162,327`; `src/main/java/dev/friendai/server/agent/AgentIdleTick.java:116`.
  **Mini-plan.** Include the companion identity or a relevant inventory/permission fingerprint in the maintenance cache key, or cache only world-derived facts and compute body-specific eligibility after the cache lookup. Add a two-sibling test or GameTest with different carried seeds/fuel and storage permissions in the same tick.
  **Done when.** Two siblings in one tick receive their own maintenance needs and neither uses the other's carried fuel, seeds or permissions.

- [x] **999. Cancel shared-objective handoffs on stop and dispatch restored objectives when the owner joins.**

  **Priority.** P1.
  **Problem and observable result.** `dispatchObjectiveHandoff` starts `HandoffThrowTask`/`HandoffReceiveTask` directly through `startHandoff` and records them only in `run.handoffs`; `stopSharedObjective` clears the run and cancels only `run.jobs`, leaving in-flight handoff tasks walking, throwing and picking up after a terminal stop. Also, when a saved non-autonomous objective is restored before its owner logs in, `ensureObjectiveLoaded` calls `dispatchObjective`, which returns without a sender; `retryAutonomousObjectives` retries only autonomous or worker-unavailable runs, so the restored objective stays pending forever after the owner joins.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:948-961,2440-2454,3976-3990,4145-4148,4263-4340,5141-5175`; `src/main/java/dev/friendai/server/agent/CompanionSessions.java:1316-1321`.
  **Mini-plan.** In `stopSharedObjective`, abandon every `run.handoffs` entry and cancel its active handoff tasks before clearing the run. Re-dispatch restored non-autonomous objectives once the owner is online (track pending restore or check on owner join). Add a stop-mid-handoff GameTest asserting unchanged bags and a restore-with-owner-absent-then-present GameTest.
  **Done when.** A stopped objective changes no inventory; a restored owner-ordered objective dispatches its pending branches exactly once after the owner joins; the existing restored-objective test remains green.

- [x] **1000. Normalize owner agreement parsing for negation, stock coordinates and dimensions.**

  **Priority.** P2.
  **Problem and observable result.** `STOP_SCOPE` consumes `use` as its verb and cannot match "Don't use birch for the shed", after which `SCOPED_USE` matches the positive substring and stores a birch rule. `STOCK_KEEP` uses unanchored `find()` with an optional coordinate suffix, so "Keep 32 spruce logs in the chest at 4, 64, 5" stores an unscoped rule matching every chest. Spoken dimensions (`nether`, `overworld`) are stored raw while rules compare against namespaced ids (`minecraft:the_nether`, `minecraft:overworld`), so dimension-scoped rules never apply.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/memory/OwnerAgreements.java:26-30,51-58,96-116,141-181`; `src/main/java/dev/friendai/task/interact/ContainerTakeRun.java:198-207`.
  **Mini-plan.** Accept an optional `use` verb after a negation and ensure negated statements never reach the positive scoped path. Require a stated `at ...` clause to parse fully or reject the statement. Normalize spoken dimension aliases to namespaced ids. Extend `MemoryActionsTest` with "Don't use...", comma/parenthesized coordinates, malformed coordinate rejection and nether/overworld statements.
  **Done when.** Negative scoped statements remove the rule, malformed coordinates create no rule, natural dimension names match in their dimension, and existing agreement tests remain green.

- [x] **1001. Remap repair step dependencies when pruning satisfied acquisition steps.**

  **Priority.** P2.
  **Problem and observable result.** `PlanPatchPolicy.withoutSatisfiedStock` removes satisfied `obtain_item`/`obtain_items` steps, but `copyStep` preserves the original 1-based `afterSteps` indices. `JobQueue.replace` then rejects a previously valid dependent step (`after may only name an earlier step`) or binds it to the wrong job.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/execution/queue/PlanPatchPolicy.java:143-187`; `src/main/java/dev/friendai/server/execution/tools/QueueTools.java:1459-1474`; `engine/src/main/java/dev/friendai/execution/queue/JobQueue.java:1084-1086`.
  **Mini-plan.** Build an old-index-to-new-index map while pruning, remap surviving `afterSteps`, and drop or refuse dependencies that named a pruned step. Add a `PlanPatchPolicyTest` and a `QueueTests` repair case where a later step names a satisfied acquisition step.
  **Done when.** A repair that prunes a satisfied acquisition step validates and keeps the dependent step ordered correctly; an unresolvable dangling dependency is refused with a clear reason; existing queue repair tests stay green.

- [x] **1002. Keep errand trips from reordering ahead of same-priority non-errand work.**

  **Priority.** P2.
  **Problem and observable result.** `errandTripHead` only rejects when the queue head is a same-priority non-errand; if the head is an errand, `ErrandTripPolicy.plan` may choose a later errand as the trip's first job. With E1 (order 1), a non-errand N (order 2) and E2 (order 3) at the same priority, E2 can be dispatched ahead of N despite the stated invariant that errands never displace a non-errand of the same priority.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/execution/QueueDriver.java:453-495`; `engine/src/main/java/dev/friendai/execution/queue/ErrandTripPolicy.java:60-110`; `engine/src/main/java/dev/friendai/execution/queue/QueuePolicy.java:14-15`.
  **Mini-plan.** Limit reordering so no chosen errand precedes the earliest ready same-priority non-errand, or only permute errands whose order is earlier than that non-errand. Add a `QueueTests` mixed errand/non-errand scenario.
  **Done when.** The same-priority non-errand N starts before E2 while compatible errands behind N can still be combined among themselves; existing `ErrandTripPolicyTest` and `QueueTests` remain green.

- [x] **1003. Take objective restore off the per-tick path and save objectives only on change.**

  **Priority.** P2.
  **Problem and observable result.** `tickTeams` calls `restoreObjectivesForLoadedCompanions` every server tick, which allocates `CompanionManager.all()` (stream + list) before the already-loaded owner guard, violating the cheap per-tick rule. Separately, `dispatchObjective` saves the objective unconditionally at its end, and `retryAutonomousObjectives` calls it once a second while nothing changed, bumping the revision and triggering repeated owner-file writes.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/coordination/ServerCoordination.java:2791-2793,2440-2454,4251,5141-5147`; `src/main/java/dev/friendai/entity/CompanionManager.java:190-192`; `src/main/java/dev/friendai/server/runtime/ServerTickPipeline.java:79`.
  **Mini-plan.** Drive objective restore from companion load/owner join events or a bounded cadence, and check unresolved owners before allocating a list. Save only when the objective board, handoff or retry state changed. Add assertions in the existing restore/save tests that an unchanged retry performs no save/revision bump.
  **Done when.** An idle tick allocates no objective-restore companion list and an autonomous retry with no change performs no objective save, while restore and state-change saves still work and existing objective tests pass.

- [x] **1004. Reduce avoidable per-tick observation and preview costs in shared knowledge, sorter checks and storage maintenance.**

  **Priority.** P3.
  **Problem and observable result.** `ResourceKnowledge.blockedAt` linearly scans every shared observation on each candidate; `RedstoneMechanismTask.sorterObserveTest` re-acquires five containers and scans every slot each tick for up to 240 ticks; `AutonomyFactsBuilder.observeStorage` selects a target container using only free-slot count and read permission and can propose moves the target refuses.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/knowledge/ResourceKnowledge.java:218-230`; `src/main/java/dev/friendai/features/construction/minecraft/task/RedstoneMechanismTask.java:678-745`; `src/main/java/dev/friendai/server/agent/AutonomyFactsBuilder.java:394-455`.
  **Mini-plan.** Index shared observations by dimension and position with expiry checks. Cache container references or poll sorter observation on hopper-transfer intervals. Include writable/compatible target checks when choosing storage maintenance destinations.
  **Done when.** `SharedObservationTest` proves the indexed lookup matches the scan semantics including expiry; the sorter GameTest observes the same routing without per-tick container reacquisition; a `BaseMaintenanceTest`/`FreeTimeTests` case avoids selecting an unmodifiable or incompatible destination.

- [x] **1005. Pass the project name into palette preview advice so scoped wood agreements appear.**

  **Priority.** P3.
  **Problem and observable result.** `LocalPalette.advice` always builds an empty `specForAdvice`, so `agreedWood` sees no project name and falls back to the default wood agreement; a scoped exception such as "use birch for the shed" never appears in the preview suggestion even though the actual build honors it.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/construction/minecraft/build/LocalPalette.java:102-145`; `src/main/java/dev/friendai/features/construction/minecraft/tool/BuildTools.java:396`.
  **Mini-plan.** Pass the blueprint or project name from the preview caller into `advice` and reuse the same agreed-wood selection as `choose`; keep the existing default fallback when no name is available.
  **Done when.** A focused palette test shows a scoped wood agreement changing the preview suggestion for its project while an unrelated project keeps the default wood and an unnamed blueprint keeps current behavior.

- [x] **1006. Clear an area of trees in one bounded job instead of one fell_tree stage at a time.**

  **Priority.** P2. **Depends on:** none for the general path; coordinate with #970.5, which adds the owner-confirmed base clearing UI after #970, so both use one area-clearing path.
  **Problem and observable result.** An owner order such as "fell all trees on the base" runs for a long time in visible pieces. `fell_tree` picks and fells only one nearest tree (`GatheringTools.java:130-156`, radius 4-64, default `treeSearchRadius` 32; `ToolCatalog.java:561-575`); `find_trees` is read-only and lists at most 10 trees (`BlockInfoTools.java:82-100`); `mine_blocks` is capped at 64 blocks and points trees to `fell_tree` (`ToolCatalog.java:568-575`). The only area tool, `clear_area`, does clear logs and leaves as vegetation (`NaturalBlocks.java:43-53`) but is capped at radius 16, height 16, depth 8, 256 cells and a 6000-tick budget per call and tells the caller to run it again for the rest (`BuildingTools.java:108-129`; `ClearAreaTask.java:27-34,54-58`). The planner prompt requires the smallest next stage (normally 1-4 actions, at most 8, never a later stage) and plans later stages only after this one is verified (`PlannerPrompt.java:13,23,30-31`); the only area-like `done_when` guard is `block_within`, which is centred on the companion with radius <=32 and count <=256 (`Guard.java:573-578`), so "no trees left in the base" cannot be expressed for a 64-radius base. Queue and turn caps then chunk the order further: 32 worst-case actions per plan with `repeat` expanded worst-case (`QueueLimits.java:11`; `JobQueue.java:371,399-413`), 8 tool steps per turn (`ServerConfig.java:203`) and only one continuation at the step ceiling (`CompanionBrain.java:3733-3749`). One active task per companion runs trees strictly sequentially (`ExecutionCoordinator.java:591,1109`). Each tree adds search wait (300 ticks, up to 1200 while another job is pending: `FellTreeSearchTask.java:33-39,105-107`), up to 1200 walk ticks (`FellTreeTask.java:73`), a climb of up to 32 scaffold blocks placed every `placeIntervalTicks` 4 (`FellTreeTask.java:65`; `ServerConfig.java:214`), vanilla break time per log, and up to four drop sweeps and eight drop rescues (`FellTreeTask.java:75-93`). Observable result: a 20-tree area order becomes many planner calls, stage pauses and partially cleared chunks, and can stop between chunks with trees left.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/mining/minecraft/tool/GatheringTools.java:130-156`; `src/main/java/dev/friendai/features/mining/minecraft/tool/BlockInfoTools.java:82-100`; `src/main/java/dev/friendai/features/construction/minecraft/tool/BuildingTools.java:108-129`; `src/main/java/dev/friendai/features/construction/minecraft/task/ClearAreaTask.java:27-34,54-58`; `src/main/java/dev/friendai/features/construction/minecraft/build/NaturalBlocks.java:43-53`; `src/main/java/dev/friendai/features/mining/minecraft/task/FellTreeSearchTask.java:33-39,105-107`; `src/main/java/dev/friendai/features/mining/minecraft/task/FellTreeTask.java:65-93,420`; `engine/src/main/java/dev/friendai/agent/plan/PlannerPrompt.java:13,23,30-31`; `engine/src/main/java/dev/friendai/execution/queue/Guard.java:573-578`; `engine/src/main/java/dev/friendai/execution/queue/QueueLimits.java:11`; `engine/src/main/java/dev/friendai/execution/queue/JobQueue.java:371,399-413`; `src/main/java/dev/friendai/server/execution/ExecutionCoordinator.java:591,1109`; `src/main/java/dev/friendai/infrastructure/config/ServerConfig.java:203,214,219-224`. Verify anchors by symbol before editing; line numbers drift.
  **Mini-plan.**
  1. Add one queueable area-felling task/tool (for example `fell_trees`) over an anchored box or radius from explicit corners, center plus radius, or a remembered place, reusing `BasePlan` anchor/radius/below/above when a base plan exists. Scan only loaded chunks for eligible trees and fell them through the existing `FellTreeTask`/`BlockBreaker` path, movement, `PlaceGuard`, claims and drop handling; no second felling engine or queue.
  2. Make it bounded and resumable like `ClearAreaTask`: a persisted cursor plus remaining-work checkpoint, per-tick scan/break budget, truthful cleared/skipped/unobserved/pending counts, and typed blockers for unloaded, protected or refused areas. Stop cleanly on owner stop, reload, bounds resize or permission change without losing verified progress or double-felling.
  3. Let a goal stage prove the whole area in one step: add a region-bounded live guard (or extend `block_within` with explicit bounds) so `done_when` can express "no eligible logs or leaves remain inside these bounds" without being centred on the companion or limited to radius 32; evaluate it from loaded chunks and keep unknown distinct from absent.
  4. Route area orders to this step in tool metadata and the planner prompt (`fell_tree` stays for one tree, `clear_area` for a small plot) so one plan and one stage cover the order instead of N `fell_tree` stages. Keep the existing single-tree and small-plot behaviors unchanged.
  **Done when.** A focused `TreeFellingTests` (or `ClearAreaTests`) GameTest in a fixed two-chunk fixture with at least 8 trees, one chest or house, and one out-of-bounds tree clears the whole approved area from one queued job and one stage: every eligible log is gone, protected blocks and the out-of-bounds tree stay intact, drops are collected once, and one pause plus reload mid-region resumes without duplicate felling or lost counts. Record the same fixture against the current N-`fell_tree` path: the area order must use one planner stage boundary and fewer active ticks (report planner calls, stage boundaries and active ticks before and after). Unit tests cover bounds normalization, loaded-chunk limits, the region `done_when` unknown/absent distinction, and checkpoint resume; existing `fell_tree` and `clear_area` tests stay green.

- [x] **1007. Fill, replace and light bounded areas with one generic placement job.**

  **Priority.** P1. **Depends on:** none; treat #1006 as the tree-clearing sibling and share one area-bounds selector and guarded placement path.
  **Problem and observable result.** `place_block` places one carried block per call (`BuildingTools.java:25-49`), so a 9x9 floor or a 20-block wall costs dozens of steps against the 32-action plan cap and the 8-step turn cap. `build_structure` generators cover only house, tower, wall, fence, platform, bridge, farm and mine entrance (`Generators.java:44-51`); `prepare_foundation` accepts only dirt or cobblestone, sides 2-35 and grade depth 1-4 (`FoundationTools.java:21-41`); `light_area` accepts only `minecraft:torch`, places at most 16 torches, has radius 1-16, no target coordinates or place and scans only y -2..+2 around the companion (`BuildingTools.java:96-107`; `LightAreaTask.java:25-32,89-90,174-191`). An order such as "lay a stone-brick floor and light the yard" therefore fragments into many `place_block`/`light_area` calls and can stop part-way.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/construction/minecraft/tool/BuildingTools.java:25-49,96-107`; `src/main/java/dev/friendai/features/construction/minecraft/tool/FoundationTools.java:21-41`; `engine/src/main/java/dev/friendai/features/construction/blueprint/Generators.java:44-51`; `src/main/java/dev/friendai/features/construction/minecraft/task/LightAreaTask.java:25-32,89-90,174-191`; `src/main/java/dev/friendai/features/construction/minecraft/task/PlaceBlockTask.java`; `src/main/java/dev/friendai/task/interact/PlaceSpot.java`.
  **Mini-plan.**
  1. Add one queueable `fill_blocks` task/tool with bounds (explicit corners, center plus radius, or `place:<name>`), a block id or tag source from carried stock, up to 4096 cells per job, modes fill/hollow/outline/replace/exclude and optional preview; reuse `PlaceBlockTask`/`Placement`/`PlaceSpot`, placement reach, `PlaceGuard`, claims, material reservation and a persisted cursor checkpoint. No second placement path or queue.
  2. Extend `light_area` to accept target bounds and a carried light-item selector (torch, soul torch, lantern and other placeable light blocks), raise the per-job cap above 16 with a bounded per-tick scan and place budget, and keep dark-only placement as the default with an explicit force option.
  3. Route area filling and lighting orders to the new or extended tools in `ToolCatalog` hints and the planner prompt; keep `place_block` for one deliberate block and `prepare_foundation` for grading.
  **Done when.** A `BuildTests` and `LightAreaTests` GameTest fixture fills a 5x5 stone-brick floor and a 9x5 hollow stone-brick wall and lights a 15x15 dark yard, each from one queued job and one stage. A plan order uses one tool step per area instead of N `place_block`/`light_area` steps; missing material, protected cells, an already lit cell and a full bag refuse or report honestly; pause plus reload mid-fill resumes with no duplicates. Record active ticks, planner calls and step counts against the current per-block baseline on the same fixture; existing `place_block`, `prepare_foundation`, `build_structure` and `light_area` tests stay green.

- [x] **1008. Filter area mining by block or tag and raise the per-call batch limits.**

  **Priority.** P1. **Depends on:** none; reuse the area-bounds selector from #1006 or #1007 and the existing `MiningSession`/`BlockBreaker` path.
  **Problem and observable result.** `excavate` has box/tunnel/stair/shaft/strip shapes but no block or tag filter, so it breaks every solid cell in the volume; it is capped at 4096 cells, run length 128 and cross-section 5x5 (`ExcavationTools.java:154-207`; `ExcavationGeometry.java:28-32,52-53,114-124`). `mine_blocks` caps `count` at 64, `radius` at 64 and `exclude` at 8 (`GatheringTools.java:170-231`), and `all_nearby` still caps at 64 and stops looking after the first hit (`ToolCatalog.java:565-575`). Orders such as "dig only the stone in this 20x20 patch and keep the dirt" or "gather all the sand here" cannot be one job and cannot use `excavate` without destroying the rest.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/mining/minecraft/tool/ExcavationTools.java:154-207`; `engine/src/main/java/dev/friendai/features/mining/excavation/ExcavationGeometry.java:28-32,52-53,114-124`; `src/main/java/dev/friendai/features/mining/minecraft/tool/GatheringTools.java:170-231`; `engine/src/main/java/dev/friendai/agent/tools/ToolCatalog.java:565-575`; `src/main/java/dev/friendai/features/mining/minecraft/task/MineBlocksTask.java`; `src/main/java/dev/friendai/features/mining/minecraft/mining/MiningSession.java`.
  **Mini-plan.**
  1. Extend `excavate` with a `block` or tag selector, `exclude` and an "only matching cells, preserve the rest" mode applied in geometry and spec before cells reach mining; keep the all-solid default, protection, tool-tier and checkpoint rules.
  2. Let `mine_blocks` accept the shared area bounds (`box`, `place:<name>`, center plus radius) and a `count` up to at least 1024 under the existing per-tick and budget limits, or return an actionable hint to use `excavate` for volumes over its cap; keep `all_nearby` semantics explicit.
  3. Reuse `MiningSession`, `BlockBreaker`, drop collection and claims; no second mining engine.
  **Done when.** An `ExcavationTests` and `MineBlocksTests` GameTest fixture mines only matching ore in a mixed stone/dirt/ore box with dirt and protected blocks intact, clears a tagged area larger than 64 blocks in one job, and resumes after pause plus reload without double counting; missing or unsuitable tools produce the existing typed refusal. Record active ticks and step counts against the current N-call baseline.

- [x] **1009. Give search and survey tools a shared area selector, multi-block filters and honest limits.**

  **Priority.** P2. **Depends on:** none; adopt the shared target convention from #1013 when it lands.
  **Problem and observable result.** `find_blocks` has no `near`, `place` or coordinate arguments, searches only around the companion and returns at most 10 rows (`BlockInfoTools.java:106-118,181-195`); `find_trees` accepts a target but also caps at 10 trees and radius 64 (`BlockInfoTools.java:82-100,135-142`); `survey_area` is a 2D eye-level map around the companion with radius 3-16 (`PerceptionTools.java:75-84`); `survey_underground` scans only radius 4-10 visible blocks (`PerceptionTools.java:92-100`); `known_resources` advertises `limit` 1-20 but caps model results at three (`ResourceTools.java:159`). A planner cannot query a remembered place or box, ask for several block kinds at once, or page past ten entries.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/mining/minecraft/tool/BlockInfoTools.java:82-100,106-118,135-142,181-195`; `src/main/java/dev/friendai/server/agent/tools/PerceptionTools.java:75-84,92-100`; `src/main/java/dev/friendai/features/acquisition/minecraft/tool/ResourceTools.java:159`; `src/main/java/dev/friendai/perception/resource/ResourceCandidates.java`; `src/main/java/dev/friendai/server/agent/perception/AreaMapBuilder.java`; `src/main/java/dev/friendai/server/agent/perception/UndergroundSurveyBuilder.java`.
  **Mini-plan.**
  1. Add the shared target and area selector (`self`, `me`, `place:<name>`, xyz, `box`) to `find_blocks`, `survey_area`, `survey_underground` and other query tools that currently only read around the companion; preserve default self behavior.
  2. Accept a list of block ids or tags (`blocks[]`) or one id/tag in `find_blocks` and `find_trees`, and add pagination (`offset` or cursor) or a documented `limit` up to 64 with evidence age per row.
  3. Make `known_resources` honour its declared limit (or lower the schema to three) and accept a place or bounds filter; let `survey_area` and `survey_underground` take a center and vertical range where bounded scanning is safe.
  4. Update `ToolCatalog` and planner hints; reuse `ResourceCandidates`, `FocusedLook`, `AreaMapBuilder` and `UndergroundSurveyBuilder`; no new store or scan engine.
  **Done when.** A `PerceptionTests` and `ExploreTests` GameTest fixture or focused unit test checks `find_blocks` and `find_trees` around a named place and inside a box, returns more than 10 deterministic entries across pages, and combines two block tags; `known_resources` returns the requested count up to its limit; `survey_area` works centred away from the companion; existing single-block and self behavior and evidence freshness rules stay green.

- [x] **1010. Unify container transfers with item sets, keep counts and multi-container targets.**

  **Priority.** P2. **Depends on:** coordinate with #974 so base-warehouse routing reuses this general transfer path instead of adding another.
  **Problem and observable result.** `store_items` (`StorageTools.java:54-85`), `take_items` (`StorageTools.java:89-117`) and `move_items` (`StorageTools.java:221-255`) handle one item kind and one container per call; `take_items` offers only one item or `take_all` everything; there is no keep floor ("leave 16"), no list or tag selector, no `place:<name>` or nearest-container destination for transfers, and no preview. Container radii disagree: `loot_containers` 2-16 (`StorageTools.java:156`), `check_containers` 4-16 (`StorageTools.java:197`), `sweep_structure_containers` 4-64 (`StorageTools.java:137`), with at most 16 containers per tour (`ContainerTour.java:29-34`). `check_container` accepts only coordinates, an entity UUID or the ender chest, not a remembered place or nearest container.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/inventory/minecraft/tool/StorageTools.java:54-85,89-117,128-166,170-219,221-255`; `src/main/java/dev/friendai/task/interact/ContainerTour.java:29-34`; `src/main/java/dev/friendai/features/inventory/minecraft/task/StoreItemsTask.java`; `src/main/java/dev/friendai/features/inventory/minecraft/task/TakeItemsTask.java`; `src/main/java/dev/friendai/features/inventory/minecraft/task/MoveItemsTask.java`; `src/main/java/dev/friendai/task/interact/ContainerTransfer.java`.
  **Mini-plan.**
  1. Generalize `move_items` or add one `transfer_items` with source and destination selectors: coordinates, `place:<name>`, nearest matching container in a radius, `placed`, ender chest or the companion bag; item selector id, tag or list with `count`, `all` or `keep`; validate once and run through the existing physical container path.
  2. Support multi-container destinations by iterating existing `ContainerTour` targets nearest-first with an explicit cap and a truthful partial result; never force-load chunks; preserve per-container verification and reservations.
  3. Add optional `preview` output (what would move and blockers) and let `check_container` accept `place:<name>` or nearest-container selectors; align default radii and caps across the container tools where safe.
  4. Reuse `StoreItemsTask`, `TakeItemsTask`, `MoveItemsTask`, `ContainerTransfer` and claims; no second storage path.
  **Done when.** A `StorageTests` fixture moves a tag and an explicit item with a keep floor between two containers, moves into two chests until full with honest leftovers, and previews counts without changing the world; nearest-container and `place:<name>` selection, inventory-full and blocked-container paths are covered; existing transfer tests stay green.

- [x] **1011. Accept tags, alternatives and larger quantities in obtain_item(s) and craft_item.**

  **Priority.** P2. **Depends on:** none; align limits with #1010 storage quantities.
  **Problem and observable result.** `obtain_item` takes one item id and `count` 1-64 and explicitly rejects tags (`ObtainTools.java:61-71`); `obtain_items` takes at most 8 targets of at most 64 each (`ObtainTools.java:112`; `CraftPlanner.java:25`); `craft_item` takes one item, `count` 1-64 and no tags (`CraftingTools.java:46-61`). A request like "bring 256 planks of any wood" or "craft 256 torches" cannot be one step while `store_items` already handles 2304 (`StorageTools.java:54-85`), so long orders fragment across planner stages and hit the 32-action plan cap.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/acquisition/minecraft/tool/ObtainTools.java:61-71,112`; `engine/src/main/java/dev/friendai/features/crafting/CraftPlanner.java:25`; `src/main/java/dev/friendai/features/crafting/minecraft/tool/CraftingTools.java:46-61`; `src/main/java/dev/friendai/features/inventory/minecraft/tool/StorageTools.java:54-85`; `engine/src/main/java/dev/friendai/features/acquisition/ObtainPlanner.java`; `src/main/java/dev/friendai/task/inventory/ItemMatcher.java`.
  **Mini-plan.**
  1. Add a shared item selector (id, `#tag`, or alternatives list) to `obtain_item`, `obtain_items` and `craft_item`; the planner picks one concrete member from carried stock, reachable sources and available recipes and reports the chosen item; keep `plan_obtain` consistent.
  2. Raise per-call `count` for obtain and craft to at least 256 where the budget and reservations allow (up to 1024 for simple stock), and raise the batch target cap to a bounded 16 or document splitting with a typed hint.
  3. Keep existing semantics (`obtain_item` count is the total to hold after the step; `craft_item` count excludes carried items) and preserve tool-tier, recipe-cost and reservation behavior.
  4. Reuse `ObtainPlanner`, `CraftPlanner` and `ItemMatcher`; no second planning path.
  **Done when.** `ObtainTests` and `CraftingTests` tests obtain `#minecraft:planks` x256 and craft 256 torches from gathered materials as one step each, report the chosen item and exact counts, and keep reservations and partial-failure behavior; an `obtain_items` request with 12 targets validates; existing untagged calls and toolchain checks stay green.

- [x] **1012. Batch farm work and small chores over an area with multiple crops.**

  **Priority.** P3. **Depends on:** none; reuse the area selector from #1009 or #1013 when it exists.
  **Problem and observable result.** `farm`, `establish_farm` and `tend_farm` take one `crop` and radius 1-16 (`FarmingTools.java:59-113,167-181`); `use_bonemeal` is radius 1-8 with count 1-64 (`FarmingTools.java:185-200`); `replant_sapling` plants one sapling at explicit coordinates (`ChoreTools.java:34-47`), `feed_composter` caps at 32 items (`ChoreTools.java:49-59`) and `collect_eggs` only searches radius 1-16 (`ChoreTools.java:187-192`). Several plots, several crops or a row of saplings become one call per block or small radius and burn plan steps.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/farming/minecraft/tool/FarmingTools.java:59-113,167-200`; `src/main/java/dev/friendai/features/interaction/minecraft/tool/ChoreTools.java:34-59,187-192`; `src/main/java/dev/friendai/features/farming/minecraft/task/FarmTask.java`; `src/main/java/dev/friendai/features/farming/minecraft/task/EstablishFarmTask.java`; `src/main/java/dev/friendai/features/interaction/minecraft/task/ReplantSaplingTask.java`; `src/main/java/dev/friendai/features/interaction/minecraft/task/ComposterTask.java`; `src/main/java/dev/friendai/features/interaction/minecraft/task/CollectEggsTask.java`.
  **Mini-plan.**
  1. Accept a crop list (`crops[]`, ordered or rotating) in `farm` and `establish_farm` with a per-crop budget; keep single `crop` compatibility.
  2. Raise the area radius with a bounded per-tick scan and work budget and support the shared `place` or box center; keep per-crop verification.
  3. Add area options for matching-sapling replanting with a count, composter feeding beyond 32 and egg collection over a chosen radius, reusing `ReplantSaplingTask`, `ComposterTask`, `CollectEggsTask` and checkpoints.
  **Done when.** `FarmingTests` and `InteractTests` GameTests farm a two-crop plot in one pass, replant several matching saplings and collect eggs and compost across an area with one job each; protected spots and missing supplies refuse or skip honestly; pause plus reload resumes without double harvest; current single-crop and single-point tests stay green.

- [x] **1013. Normalize the target, item-selector and count contract across tools.**

  **Priority.** P2 (enabler for #1007-#1012). **Depends on:** none.
  **Problem and observable result.** Tools describe the same concepts differently. Point or area targeting is `near` (`self`, `me`, `place:<name>`) in `mine_blocks`, `fell_tree` and `excavate.start` (`GatheringTools.java:130-156,170-224`; `ExcavationTools.java:154-207`), `place` in `farm` and `deposit_items` (`FarmingTools.java:69-80`; `StorageTools.java:207-219`), coordinates or the companion in `clear_area` and `build_structure` (`BuildingTools.java:108-129`; `BuildTools.java:250-286`), and absent in `find_blocks` (`BlockInfoTools.java:106-118`). `count` means total held for `obtain_item`, pieces to hand over for `give_items`, and pieces to act on for `mine_blocks` and `store_items`, with limits 64, 256, 2304 and 4096; field names vary (`block`, `item`, `resource`, `type`) and tag acceptance is inconsistent (`ObtainTools.java:61-71`; `CraftingTools.java:46-61`; `StorageTools.java:54-85`; `InventoryTools.java:59-66,117-137`). This causes avoidable refusals and extra model and planner turns on long orders.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/mining/minecraft/tool/GatheringTools.java:130-156,170-224`; `src/main/java/dev/friendai/features/mining/minecraft/tool/ExcavationTools.java:154-207`; `src/main/java/dev/friendai/features/farming/minecraft/tool/FarmingTools.java:69-80`; `src/main/java/dev/friendai/features/inventory/minecraft/tool/StorageTools.java:54-85,207-219`; `src/main/java/dev/friendai/features/construction/minecraft/tool/BuildingTools.java:108-129`; `src/main/java/dev/friendai/features/construction/minecraft/tool/BuildTools.java:250-286`; `src/main/java/dev/friendai/features/mining/minecraft/tool/BlockInfoTools.java:106-118`; `src/main/java/dev/friendai/features/acquisition/minecraft/tool/ObtainTools.java:61-71`; `src/main/java/dev/friendai/features/crafting/minecraft/tool/CraftingTools.java:46-61`; `src/main/java/dev/friendai/features/inventory/minecraft/tool/InventoryTools.java:59-66,117-137`; `src/main/java/dev/friendai/world/targeting/NearResolver.java`; `engine/src/main/java/dev/friendai/execution/tool/SchemaBuilder.java`.
  **Mini-plan.**
  1. Define one reusable JSON convention and helper for `Target` (`self`, `me`, `place:<name>`, x/y/z, `box`), one `ItemSelector` (id, `#tag`, list with any/all policy) and one documented `count` meaning table beside `NearResolver` and `SchemaBuilder`; do not rewrite every tool at once.
  2. Migrate tool groups in order (area gathering and building, storage, farming, search), keeping old accepted forms working as aliases while updating `ToolCatalog` hints and `PlannerPrompt` examples to the canonical forms.
  3. Add schema and normalizer tests over the migrated tools that reject malformed or mixed selectors with a clear message and accept the canonical forms; add a check that prevents new tools from introducing another convention.
  **Done when.** A `ToolContractTest` and focused normalizer tests verify canonical target, selector and count parsing on the migrated tools, including place and box targets and tag or list selectors with clear errors for mixed forms; existing tool and queue-plan validation tests stay green; the planner can use one target syntax across area gathering, storage, farming and search without per-tool special cases.

- [x] **1026. Mark a verified remembered resource site before the next ObtainTask scan.**

  **Priority.** P1.
  **Problem and observable result.** After a remembered-site visit verifies that a block is present, `startNext` adds the site to `verifiedPresentSites` only after `WorldScan.scan` has captured the old set, while the cached `reusable` plan still matches `samePlanEvidence`. The old plan is reused with another `VisitResource` for the same site, and the guard at ObtainTask.java:779 fails the whole `obtain_item` task with "the site was already verified present". Log `owners/9db0f4ba-2324-490f-b07c-626887de763b/2026-12-26/session-050047-146372.jsonl` seq 1218-1263: white-bed acquisition visits site 177 (occluded, seq 1250), visits site 747 (present, seq 1261), records the outcome as verified (seq 1262), then fails at seq 1263 despite the visit succeeding.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/acquisition/minecraft/task/ObtainTask.java:615-621,637-665,707-712,779-787`.
  **Mini-plan.** Move the verified-site update before the scan, or invalidate the cached plan and rescan after a verified visit, so the next plan cannot offer a verified site. Add a focused test where a remembered site verifies present and the following step gathers the block or explores another source.
  **Done when.** A remembered site visited once as present is never planned for another visit; the next plan gathers from it or explores elsewhere, and existing acquisition planning tests stay green.

- [x] **1027. Stop autonomous exploration from planning digs inside a protected place and reporting them as walk-failed.**

  **Priority.** P1.
  **Problem and observable result.** While inside the protected base place (radius 64, seq 830-831), autonomous `obtain_item` plans an underground explore for stone. `ExcavationGuard.planningView` and `allowBreak` only screen build refusals, so `ExplorationPlanner` plans breaks that `BreakAction.tick` then refuses through `MiningRefusal.check` and `PlaceGuard.protecting`; `PathExecutor` fails on the first block, `MiningSession` records `walk-failed`, retries three times, and the task fails with `friendai.mining.unreachable`. Log seq 1514-1548, 1637-1641, 1814-1818 and 1878-1881 (four obtain_item failures across two companions); `server/2026-12-26/boot-146372.jsonl` warn records seq 1528, 1540, 1606, 1632, 1794, 1809, 1860 and 1873 all say `Mining stopped ... diagnostic=walk-failed target=explore y=85 candidates=0 broken=0/24`.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/mining/minecraft/mining/ExcavationGuard.java:49-70,166-190`; `src/main/java/dev/friendai/world/block/BreakAction.java:73`; `src/main/java/dev/friendai/world/block/MiningRefusal.java:100-110`; `src/main/java/dev/friendai/world/movement/PathExecutor.java:429-448`; `src/main/java/dev/friendai/features/mining/minecraft/mining/MiningSession.java:776-818`.
  **Mini-plan.** Make the planning view and `allowBreak` treat a cell refused by `MiningRefusal.check` (including `PlaceGuard`) as unbreakable or refused, and surface a typed place-protection blocker once instead of the `walk-failed` retry loop when the local explore bounds are covered by a protected place. Keep explicit demolition and non-autonomous mining unchanged.
  **Done when.** A focused GameTest/test of an autonomous search inside a protected place records one place-protection refusal and zero `walk-failed` retries; the same search outside the place and owner-ordered mining keep their current behavior.

- [x] **1028. Keep free-time storage and workshop goals from targeting a protected home place.**

  **Priority.** P1.
  **Problem and observable result.** With home inside the protected base place, `NeedsAssessor` still emits the STORAGE goal "craft a chest, place it at <home> and remember it as storage", and `DevelopmentPlan` emits the STORAGE/WORKSHOP milestones "place a chest at home" and "place it near home". `PlaceGuard.protects` refuses every autonomous placement inside a known place, so each attempt spends a planner call, crafts a chest and fails at `place_block` because the spot is inside the protected house place (r=64). Three shifts failed this way (log seq 1555-1590, 1725-1762 and 2397-2444; `shift.report place_protected` at seq 1591, 1763 and 2445).
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/autonomy/NeedsAssessor.java:204-210`; `engine/src/main/java/dev/friendai/agent/autonomy/DevelopmentPlan.java:274-296`; `src/main/java/dev/friendai/task/autonomy/PlaceGuard.java:65-89`; `engine/src/main/java/dev/friendai/foundation/places/PlaceProtection.java:40-62`; `src/main/java/dev/friendai/features/construction/minecraft/task/PlaceBlockTask.java:141`.
  **Mini-plan.** Let free-time goal and milestone generation, and the planner input, know which places protect home; target a legal spot outside protected places or defer the need with a typed blocker instead of queueing an impossible `place_block`. Owner orders stay unaffected.
  **Done when.** A free-time test with a protected home place queues no `place_block` inside it: either it places outside or in an approved workplace, or records one non-retrying blocker. Unprotected home storage and owner-order placement stay unchanged.

- [x] **1029. Clear or bypass the free-time choice gate when owner work starts so recovery can repair the plan.**

  **Priority.** P1.
  **Problem and observable result.** `askDirector` sets `awaitingChoice` just before the active-goal planner delivers a blocked plan (seq 2654-2704). `choose_activity` then refuses with "the owner's work comes first" (seq 2719-2720), but the pending choice stays set, so `refusalDuringChoice` refuses every queue repair and `fell_tree` call in the recovery turn while `choose_activity` is not offered there (seq 2801-2802). Turn 44 spends four `queue_edit` refusals and one `fell_tree` refusal (seq 2778, 2826, 2843, 2852, 2919) and ends with `step_limit` (seq 2921); plan #6 stays blocked.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/FreeTimeDriver.java:1314-1324,1340-1351,1822-1831,1870-1890`; `engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:1666,2495-2500`.
  **Mini-plan.** Clear the pending choice when owner work activates or when `choose_activity` is refused because the owner's work comes first, and/or exempt repair of a troubled owner plan from `refusalDuringChoice`; keep offered tools consistent with the runtime gate. Add a focused test/GameTest with a pending choice plus a blocked owner plan.
  **Done when.** In that state the companion can repair the plan or choose later without both refusal loops; no turn ends on repeated `queue_edit`/`fell_tree` refusals and `step_limit`, and `choose_activity` is offered only when it can run.

- [x] **1030. Keep a failed acquisition step before dependent steps when a repair inserts a prerequisite.**

  **Priority.** P1.
  **Problem and observable result.** Plan #10 queued `[obtain_item raw_iron, give_items raw_iron]` (log seq 3795-3797). `obtain_item` failed because the deep-mining pickaxe lacked durability (seq 3821-3823). The recovery planner answered with a spare-pickaxe prerequisite (seq 3856), but `PlannerFacade.apply` replaced the failed job 24 with only `craft_item` job 25 and left pending `give_items` job 26 (seq 3885). The queue then activated `give_items` immediately, which failed with "I don't have minecraft:raw_iron" (seq 3875-3878).
  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/PlannerFacade.java:621-635`; `engine/src/main/java/dev/friendai/execution/queue/PlanPatchPolicy.java:126-136`; `src/main/java/dev/friendai/server/execution/tools/QueueTools.java:1412-1478`.
  **Mini-plan.** When a repair replaces a failed step that still supplies the plan's objective, keep that failed step after the inserted prerequisite steps (or require the proposal to include it), and prevent dependent later steps from running before it succeeds. Add a queue repair test.
  **Done when.** Repairing `[obtain_item X, give_items X]` after a failure with `[craft_item tool]` produces `craft_item -> obtain_item -> give_items` (or stops before `give_items`); `give_items` never activates with missing stock; existing repair tests stay green.

- [x] **1031. Evaluate time_elapsed against the prospective plan start frame in queue admission.**

  **Priority.** P2.
  **Problem and observable result.** `PlanInterpreter.finishesIdle` dry-runs a new plan from `PlanCursor.start(0, 0)`, while a real plan starts at the queue clock (`JobQueue` stores `PlanCursor.start(clock, 0)`). `Guard.TimeElapsed` compares `now - startTick >= ticks`, so at admission any `time_elapsed(ticks)` below the current queue clock is treated as already satisfied. A valid `queue_add` repeat with `until {"type":"time_elapsed","ticks":2400}` and `max_iterations: 24` was rejected with "with the companion's current state every condition skips its steps" (log seq 3866-3867). The existing `aTimeElapsedConditionUsesTheQueueClockFrameNotZero` test asserts the contradicted admission expectation.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/execution/queue/PlanInterpreter.java:97-101`; `src/main/java/dev/friendai/server/execution/tools/QueueTools.java:577-582,757-761`; `engine/src/main/java/dev/friendai/execution/queue/JobQueue.java:394`; `src/main/java/dev/friendai/server/execution/QueueDriver.java:290`; `src/test/java/dev/friendai/server/execution/tools/QueueToolIdleFrameTest.java:77-89`.
  **Mini-plan.** Pass the prospective cursor baseline (current queue clock and odometer) into the idle dry run, and update the existing test to assert that a fresh plan with `time_elapsed(100)` at clock 150 is not idle while an already-elapsed plan is. Verify runtime repeat/conditional behavior is unchanged.
  **Done when.** `queue_add` accepts a bounded repeat or conditional with a future `time_elapsed` at a large queue clock, rejects only trees that truly finish immediately, and tests cover both the admission frame and the runtime elapsed guard.

- [x] **1032. Expose the parser's closed plan shapes and condition fields in queue_add, queue_edit and plan_help.**

  **Priority.** P2.
  **Problem and observable result.** The session logged 10 `queue_add` and 8 `queue_edit` validation errors. Examples: mixing action keys with `repeat` (seq 3292-3293, 3837-3838), omitting required `until` twice (seq 3302-3303, 3359-3360, with the ambiguous wording "requires only steps, until, and max_iterations fields"), guessing `time_elapsed.seconds` (seq 3847-3848), updating a failed job instead of retrying or replacing it (seq 751, 1621), and planner steps for `fell_tree` blocked on `tree`/`item` instead of the accepted `type` (seq 1431, 2704). `stepSchema` types `repeat.steps` and `repeat.until` as generic objects without required fields or node exclusivity, and `plan_help` names condition types without their fields, unlike `PlannerPrompt.conditions()`.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/execution/tools/QueueTools.java:206-291,1007-1017`; `engine/src/main/java/dev/friendai/execution/tool/QueueParser.java:177-184,379-385`; `engine/src/main/java/dev/friendai/agent/plan/PlannerPrompt.java:47-62`; `src/main/java/dev/friendai/features/mining/minecraft/tool/GatheringTools.java:126-151`.
  **Mini-plan.** Generate the queue step/condition schema and `plan_help` from `Guard.fieldVocabulary()` (closed `type` enum, exact field names and JSON types, required `steps`/`until`/`max_iterations`, mutually exclusive action/conditional/repeat descriptions) and clarify the parser error wording. Name the exact `fell_tree` argument `type` in the planner rule. Add a schema/parser agreement test.
  **Done when.** The serialized schema carries the closed condition enum and required repeat fields; a scripted queue/planner scenario queues a `repeat` with `time_elapsed` without a validation retry, and the parser/error wording matches the schema; existing queue parser tests stay green.

- [x] **1033. Give manage_skill's turnKinds a closed enum derived from InstructionSkill.Kind.**

  **Priority.** P2.
  **Problem and observable result.** `manage_skill` was rejected three times with "turnKinds contains an unknown kind; allowed: [CHAT, EVENT, PLANNING, FREE_TIME, BUILDING, COMBAT]" (log seq 1299, 2473, 3039). The schema accepts any string for `turnKinds` items; the validator in `SkillTransfer.kinds` accepts only `InstructionSkill.Kind` values, and the allowed list appears only in `skill_help`.
  **Evidence and entry points.** `src/main/java/dev/friendai/features/instructions/minecraft/tool/SkillTools.java:93-99`; `engine/src/main/java/dev/friendai/features/instructions/SkillTransfer.java:86-108`; `engine/src/main/java/dev/friendai/features/instructions/SkillHelp.java:29-36`; `engine/src/main/java/dev/friendai/features/instructions/InstructionSkill.java:48-61`.
  **Mini-plan.** Build the `turnKinds` array item schema from `InstructionSkill.Kind` as a lowercase enum (or enum list), state it in the description, and keep `SkillTransfer` validation aligned.
  **Done when.** The `manage_skill` schema lists exactly `chat`, `event`, `planning`, `free_time`, `building`, `combat`; an invalid kind is refused and a valid update with `turnKinds` succeeds without retries; schema and transfer tests cover both.

- [x] **1034. Reduce planner truncation and 30-second fallbacks when a one-stage plan exceeds the compact reply bound.**

  **Priority.** P2.
  **Problem and observable result.** Of 23 planner consultations in the session, 5 (22%) ended `TRUNCATED` after 31.8-35.7 s at exactly 3,200 output tokens (seq 467, 1291, 1690, 2241, 2371), 9 emitted `timeout-warning` at 30 s (seq 420, 488, 1193, 1217, 1625, 1630, 2235, 2366), and only 13 validated (average 17.2 s); `free_time_shift #13` fell back to a template after truncation (seq 2371-2378). `LlmPlanner` sends `PlannerParser.MAX_REPLY_TOKENS` (3,200) and marks `TRUNCATED` non-repairable, so a cut reply is always rejected even when a smaller reply could finish the consultation.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/plan/LlmPlanner.java:66-70,235-236,303-310,370-380`; `engine/src/main/java/dev/friendai/agent/plan/PlannerParser.java:20-23`; `engine/src/main/java/dev/friendai/agent/plan/PlannerPrompt.java:10-21`.
  **Mini-plan.** Measure the planner prompt/reply split, then either make the compact bound and prompt consistent or add one bounded corrective compact-reply attempt for `TRUNCATED` that spends only the remaining consultation deadline; keep the parser limit and prompt text in agreement. Add a planner test for the chosen path.
  **Done when.** Under the same active-goal/free-time scenario and provider, the truncation count falls below the 5-of-23 baseline with no increase in timeouts or template fallbacks (report validated/truncated/timeout counts and total planner wall time before and after), and a truncated reply takes the tested retry/rejection path.

- [x] **1035. Trim offered tool schemas on ordinary and recovery turns to cut input tokens.**

  **Priority.** P2.
  **Problem and observable result.** The 180 conversation requests averaged system 22,318 chars, `schemaChars` 30,248 and 58.2 tools (history 5,374 chars); the 21 recovery requests averaged `schemaChars` 57,642 and 98.9 tools; the session spent 4,576,224 input tokens / 43,336 output tokens / 656,256 cache-read tokens. Tool schemas are about 58% of the system+schema conversation prompt. `CompanionBrain.requestStep` sends every group the router returns, and `RequestBudget.fit` removes tools only after the context budget is exceeded. Baseline records: `llm.request` seq 12, 36, 1525 and the session-wide aggregate.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/agent/turn/CompanionBrain.java:2484-2512`; `engine/src/main/java/dev/friendai/agent/tools/ToolCatalog.java:217-231`; `engine/src/main/java/dev/friendai/agent/turn/RequestBudget.java:96-122`.
  **Mini-plan.** Measure schema characters and input tokens per purpose; narrow the default and recovery tool sets or shorten the largest schemas, keeping `request_tools` lazy loading to cover the rest. Compare the same scenario before/after.
  **Done when.** Same scenario/provider shows lower average `schemaChars` and input tokens for conversation and recovery requests with no increase in refused/unoffered tool calls; a unit test pins the default and recovery tool-set shape and a schema-size ceiling.

- [x] **1036. Break up the once-per-second idle pass that causes 30-62 ms server tick spikes.**

  **Priority.** P1.
  **Problem and observable result.** Across 41 400-tick windows in `server/2026-12-26/boot-146372.jsonl`, `sessions` was the worst stage in 35 windows and `sessions.idle` carried the spikes: `stage.sessions.idle.maxMs` reached 62 ms and was at least 30 ms in 16 of 41 windows, while `sessions.scheduled` never exceeded 9 ms (seq 368, 1903, 2688, 2817, 2956, 3077, 3215, 3286, 3446, 3527, 3638, 3682, 3724, 3831, 3949; worst tick 63 ms at seq 3077). `AgentIdleTick.tick` runs once per second on the server thread and loops all companions through `freeTime.tick`, goal boards and fresh `CompanionGuardFacts` in one tick.
  **Evidence and entry points.** `src/main/java/dev/friendai/server/agent/CompanionSessions.java:1691-1701`; `src/main/java/dev/friendai/server/agent/AgentIdleTick.java:88-180`; `src/main/java/dev/friendai/server/agent/FreeTimeDriver.java:1822-1831`.
  **Mini-plan.** Profile the idle pass per companion and either spread its independent work across ticks or share one goal/guard/fact build per owner per tick, preserving free-time decisions. Compare repeated 400-tick windows in the same 3-companion/free-time scenario.
  **Done when.** Same scenario shows the `sessions.idle.maxMs` baseline (62 ms max, 16 of 41 windows >=30 ms) eliminated as a periodic spike and the worst tick no longer lands in `sessions.idle`; free-time unit/GameTest decisions are unchanged.

- [x] **1037. Stop acknowledging a requested place radius larger than the stored 64-block cap.**

  **Priority.** P2.
  **Problem and observable result.** The owner declared a 200-block base (`session-050047-146372.jsonl` seq 812); the companion called `remember_place` with radius 64 (seq 830) because `Place.RADIUS_MAX` is 64 (seq 831 stores place #2), then told the owner it considered 200 blocks around it its yard (seq 848). Later goals and plans still refer to a 200-block base (e.g. seq 3795) while the stored place covers 64 blocks, so protection and place-based checks operate on a different area than the owner was told.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/foundation/places/Place.java:34`; `src/main/java/dev/friendai/features/places/minecraft/tool/PlaceTools.java:103-107`; log seq 812, 830-831, 848, 3795.
  **Mini-plan.** Either raise `Place.RADIUS_MAX` (if 200-block places are a supported product limit; check storage, UI and query assumptions) or make `remember_place` report the stored radius, teach the tool description/prompt the 64-block maximum, and require the companion to state the actual radius when the owner asks for more. Add a dialogue or place-tool test.
  **Done when.** Asking for a 200-block base either stores a 200-block place or the reply explicitly names the 64-block maximum, and no later memory or goal claims a larger stored radius; existing place save/load tests stay green.

- [x] **1038. Give companions a sense of beauty: preserve a planned base's landscape and fell trees whole.**

  **Priority.** P1.
  **Problem and observable result.** After the owner initializes a base (`plan_base`), autonomous companions still dig dirt, sand and stone inside the base surface, start exploratory shafts at random points inside the base, fell trees on the base, and surface gathering has no preference for ground outside. A log count order (`mine_blocks ... oak_log N` or the fallback in `FellLogsTask`) stops mid-trunk, and `fell_tree limit=N` leaves the upper trunk with its leaves standing. A companion should preserve the base's terrain and buildings, dig underground resources at the base's one mine entrance, gather sand, dirt and gravel outside the base, and always finish the tree it starts.
  **Evidence and entry points.** `engine/src/main/java/dev/friendai/features/construction/base/BasePlan.java` (`activityRefusal`, facilities, zones); `src/main/java/dev/friendai/task/autonomy/PlaceGuard.java` (`baseRefusal` — the existing choke point reached by `MiningRefusal.check`, `BreakAction`, `ExcavationGuard`, `FellTreeTask`); `src/main/java/dev/friendai/features/acquisition/minecraft/task/ResourceSearchDriver.java` (`start`, `advance`, `MINE` branch); `src/main/java/dev/friendai/features/mining/minecraft/task/MineBlocksTask.java` (`search` count stop, `treeCandidates`); `src/main/java/dev/friendai/features/mining/minecraft/task/FellTreeTask.java`, `FellTreeSearchTask.java`, `FellTreesTask.java`, `FellPlanner.java`, `GatheringTools.java` (limit truncation); `engine/src/main/java/dev/friendai/agent/tools/ToolCatalog.java` (limit description).
  **Mini-plan.** (1) In `BasePlan.activityRefusal`, refuse `mining`/`gathering` inside the base by default unless a covering zone allows it or mining is at the MINE facility work site (footprint plus margin). (2) In `ResourceSearchDriver`'s MINE branch, when autonomous and inside a base with a mine facility, walk to the mine entrance approach first, then start the existing mining search there. (3) Make tree felling always whole: `FellPlanner`/`FellTree*` ignore any limit, `MineBlocksTask` finishes the connected log trunk before honouring `mined >= count`, keep the tool's `limit` argument accepted for saved plans. (4) Focused engine, root and GameTest coverage (base refusal/mine site, autonomous surface gather refused in base and allowed outside, count miner whole trunk, whole-tree felling despite limit), docs and changelog.
  **Done when.** `BaseManagementTest` proves default extraction refusal, zone and mine-site exemptions; a GameTest shows autonomous mining inside a base digs at its mine entrance and a sand/dirt candidate inside the base is refused; `MineBlocksTests` and `TreeFellingTests` prove a count order and a `limit` call leave no trunk logs; focused `./gradlew test`, GameTests and `./gradlew assemble verifyModArtifact` pass.
