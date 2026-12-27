# Changelog

All notable, player-visible changes to Friendai. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and versions follow [Semantic Versioning](https://semver.org/); the version in each heading is the `mod_version` in `gradle.properties`.

The file starts at 0.87.0. Earlier versions predate it, so their history stays in `git log`. Every shipped change adds a line here; see `AGENTS.md`, "Changelog", for the categories and the wording.

## [Unreleased]

### Added
- Companions now prepare better gear on their own: substantial gathering compares every affordable higher tool tier and crafts the faster one when it wins on total time, armor arriving in the bag is worn within a second, and the planner is shown which tool or armor upgrades it can craft from usable carried stock so it can prepare before long or dangerous work; small jobs and protected stock stay untouched.
- An autonomous companion now starts its own free-time work after at most two minutes idle instead of asking you what to do next, and its free-time planning receives a bounded development roadmap of the next several milestones so it chooses work that advances the chain rather than one isolated task; when free time is disabled or idle start is off it still only asks.
- Base supply routing now plans category-matched deliveries across a primary warehouse and fallback while keeping protected stock floors, and teammate help matching chooses a spare or affordable crafted tool without promising reserved stock or repeating an offer.
- Named bases now support larger territories up to 512 blocks, renamed and expanded bases with overlap checks, an assigned manager, bounded land-use zones, outpost routes, and pause/resume activity controls with travel limits; autonomous work enforces the base zones and pauses.
- `fell_trees` clears every eligible tree inside a box or radius in one queued job while preserving protected and out-of-area trees and reporting unloaded areas.
- `fill_blocks` fills, hollows, outlines or replaces an inclusive box with one carried block in one job, and `light_area` accepts target coordinates and any carried light block up to 64 lights.
- `transfer_items` moves tags or item lists between containers with an optional keep floor and a preview mode; `farm` accepts a `crops` list, and composter/egg chores accept wider bounded counts and radii.
- `find_blocks` and `find_trees` can search a named place or box, page beyond ten results, and `find_blocks` takes several block ids or tags; `known_resources` honours its limit up to 20 and accepts a point or box, and `survey_area` can be centred on coordinates.
- Tools now share one documented target (`self`, `me`, `place:<name>`, `x y z`), item selector and count convention through a common contract helper.
- `obtain_item`, `obtain_items`, `plan_obtain` and `craft_item` accept item `#tag`s and an `alternatives` list, choosing carried stock first and reporting the concrete item, with counts up to 1024 and up to 16 batch targets.
- `excavate` accepts a `block` or `#tag` filter with up to eight `exclude` entries, so a mixed area can be mined while the other blocks stay intact; `mine_blocks` now mines up to 1024 blocks in one job and points larger regions to `excavate`.

### Changed
- Your leader companion now keeps idle teammates working with it: the crew tools are always available on a clear work order, `assign_task` reaches any idle teammate of yours in the same dimension even far away, free time starts idle siblings on their own separate base-development milestones while the leader works, and shared building chains prefer free helpers instead of busy ones.
- The companion's settings now use two clearly separate names: **Initiative** decides how much it starts between your orders, and **Free time** holds the controls for its own shifts; `config/friendai-server.json` renames `agent.autonomy` to `agent.initiative`, the `autonomy` section to `freeTime`, and `freeTimeTravelLimitBlocks` to `travelLimitBlocks`, while existing files upgrade automatically and keep every chosen value.
- Ordinary and recovery turns now send a smaller tool schema payload: queue edit, validation and patch tools reuse one compact node shape, and recovery starts without place-book, resource and storage schemas until request_tools loads them.
- Companions now keep a planned base's landscape intact: while working on their own they no longer dig dirt, sand, stone or trees inside the base or leave holes there, take underground resources at the base's mine entrance instead of starting new pits, gather sand, dirt and rock outside the base, and always fell a tree completely so no upper trunk with leaves is left standing even when an older plan asked for a limit.

### Fixed
- A planner reply cut off at the output token limit now gets one bounded smaller compact-reply retry within the same deadline instead of always failing to the template, and the parser's 12,000-character bound matches the planner prompt.
- remember_place now says the stored radius and the 64-block maximum in its description and result, so a base asked to be larger than 64 blocks is remembered and reported as 64 blocks rather than a larger area.
- manage_skill now lists the exact allowed turn kinds in its schema and error message, so a procedure update with turnKinds is accepted without retries.
- Queue plans now document the exact closed condition fields and required repeat shape in their schema and plan_help, and name the fell_tree type argument, so model-written repeats and conditions are accepted on the first try.
- A newly queued repeat or condition that waits on time_elapsed now starts its clock when queued instead of treating earlier queue time as already elapsed, so valid future waits are admitted.
- The once-per-second idle companion pass is now split into small slices across server ticks and shares one base-facility probe per owner, removing a periodic server tick spike.
- Repairing a failed gather or craft step now keeps that step after its new prerequisites when later steps still need what it supplies, so a delivery cannot run before the item exists.
- When the owner's work starts while free time is waiting for an activity choice, the stale choice is withdrawn so the recovery turn can repair the owner's plan, and choose_activity is not offered while that work is queued.
- Free time no longer plans a storage chest or workshop station inside a protected home place: the goal waits with a concrete blocker unless the home is an approved build place, and free-time placement inside a protected place is refused before queueing.
- An autonomous search inside a protected place now stops once with a place-protection reason instead of planning digs it cannot make and retrying them as unreachable.
- A companion that confirmed a remembered resource site now gathers from it instead of revisiting the same site and aborting the order.
- Followers can now select a promoted leader without a false cycle refusal, a dismissed named target no longer leaves a companion waiting in place, and leader-role followers built through different paths regroup together.
- Stopping a shared objective now cancels its in-flight handovers without moving any items, and a restored owner-ordered objective dispatches once its owner joins.
- Owner agreements now understand negated project wood choices, comma or parenthesized chest coordinates, and spoken dimensions such as the Nether.
- Repairing a plan now remaps step dependencies after already-satisfied acquisition steps are pruned, and refuses a dangling dependency with a clear reason.
- Errand trips no longer reorder a later errand ahead of a same-priority non-errand order.
- Shared objectives now restore from companion load and owner join events instead of every server tick, and unchanged autonomous retries no longer rewrite the objective record.
- Building previews now use a project-scoped wood agreement, so a shed can suggest its own wood while other projects keep the default.
- Siblings now evaluate base upkeep needs from their own carried seeds, fuel and storage access instead of reusing another sibling's same-tick facts.
- Autonomous upkeep now keeps the owner's spending floors when loading furnace fuel and when taking a tagged item from a chest, so mixed wood or fuel types each keep their protected stock.
- A large acquisition order that hits the planning work cap now stops and reports the limit instead of retrying the expensive solve until it times out; a search merely cut by the shared per-tick allowance still resumes on the next tick.
- A fresh staged order now links its first plan to the remaining goal, so the stage advances on verified work and the next stage plans the real remainder instead of repeating the first stage.
- A build order with explicit x/y/z coordinates is now accepted when the plan is approved in the companion's own world instead of being refused as if it named another dimension.
- Short local voice commands and replies are now recorded in the private conversation only, so a private local exchange no longer appears in public chat history and the next private turn remembers it.
- Building an item sorter now takes its two matching test items and one overflow test item from the companion's carried stock instead of creating them, failing before feeding when the stock is short.
- Choosing a per-companion follow target in the companion menu now reaches the server and takes effect, and changing the follow switch on one companion no longer clears the follow targets of its siblings.
- Ending free time with "come back" now returns the companion to following its owner even when it had a different follow target.
- A companion brought back by auto-respawn or a later summon now returns with full health and hunger instead of the food it died at.

### Added
- An occupied base workshop or storage room can now be renovated: the preview lists cells to remove, containers that must move and their eligible replacement storage, and the route that stays usable; contents move through ordinary container interactions before only verified empty sources are removed.
- A saved base plan can now be previewed directly in the world from the companion menu: facility footprints, entrances, road corridors, territory boundary and expansion corners render in distinct colours, R switches viable layouts before approval, Y confirms the shown variant and starts its matching build, and N cancels without changing the world.
- A provider that rejects native tool calling with a typed 400/404/422 error now gets one bounded retry using a JSON reply protocol without a tools field, and a second failure still reports the provider error.
- Later buildings in a base now carry that base's approved wood, roof and trim style across reloads, while a one-off override such as an oak shed stays local and a second base keeps its own style.
- Base previews now compare a water-access layout with a shorter-walk layout when both are viable, and a base builds only the stage whose materials are available before resuming later stages.
- Companions can now plan a coherent survival base inside a bounded territory: a furnished, lit home with a bed, chest and crafting table, a farm near water, a safe mine entrance and connected road corridors, then build it stage by stage while reusing suitable existing facilities.
- Companions can now take the helm for an interactive boat cruise: they launch or board a two-seat boat, wait for you to board and follow short local commands such as left, right, follow this coast at offset N, pause, continue and dock without spending a model request.
- Companions can now recognize a remembered house's enclosed rooms, floors and stairways and furnish the intended room with carried beds, chests and crafting tables, asking when the house or room is ambiguous and refusing protected, blocked or changed spaces without placing anything outside the room and floor.
- Companions now automatically pick up ground items they touch like a player: the vanilla pickup delay and targeted-drop rules apply, partial stacks leave the remainder on the ground, and the companion's own thrown drops still stay for you.

### Changed
- Shared observations, sorter verification and storage upkeep now avoid repeated per-tick scans, and storage upkeep skips destinations that cannot accept the moved item.

## [0.508.0] - 2026-12-27

### Added
- Watch an in-range companion in first person from its Overview page. Press Escape or use the return button to go back to your view.

### Fixed
- When digging stairs, the companion brakes before an uncut tread so it can finish digging from the previous step.

## [0.507.0] - 2026-12-27

### Added
- Before digging for deep ore, the companion makes a stone sword if it lacks a usable weapon and prepares torches when it can get the ingredients nearby.

### Fixed
- The companion prepares enough pickaxe durability and chooses routes that make progress downhill. It mines confirmed ore before looking for the rest of the order, and searches for ordinary and deepslate variants together.
- Mining searches start their return route on solid footing, can reconnect after an interruption, and have time to walk home when the search budget runs out. If a mining step fails, the log identifies the failed transition and its reason.
- When approaching known ore, the companion can follow a reversible route through shallow water while it has enough air.
- If an approach to ore is refused, the next route avoids the failed transition even when it targets a different block.
- When setting down a workbench or furnace, the companion can use ground below a canopy, place through replaceable grass or snow, and clear leaves or deeper snow from the placement cell.
- A companion cornered by a swelling creeper can retreat around a nearby turn when the way straight back is blocked.
- Counted wood gathering checks nearby trees before walking to a distant trunk and records the choice in the log.

## [0.494.0] - 2026-12-26

### Added
- The companion menu now lets you choose a per-companion follow target: you, the crew leader, a named teammate, or stay. The choice survives ordinary work and reloads, tracks leader promotions, refuses self-targets and follow cycles, and a worker without an explicit choice regroups with the leader that delegated its completed job.

## [0.493.0] - 2026-12-26

### Added
- Companions now combine compatible nearby pickup and drop-off errands into one shorter walking trip while keeping each errand's own job and verified outcome; full destinations, urgent orders and a full bag leave the independent work runnable.

## [0.492.1] - 2026-12-26

### Fixed
- A team handover that carries supplies produced by another branch of the same shared objective is no longer refused as reserved by that same objective.

## [0.492.0] - 2026-12-26

### Fixed
- Active shared objectives now survive a world restart: verified branches, worker attribution, waiting reasons, reservations and the remaining dependent work resume once without repeating a transfer or placement, and the crew plan shows the restored state.

## [0.491.0] - 2026-12-26

### Fixed
- Shared development milestones now use a named supplier and builder, hand over the real materials physically before placing them at an approved site near the base, verify the resulting blocks and retry only the remaining deficit.

## [0.490.0] - 2026-12-26

### Added
- Companions can now build and self-test a single-item redstone sorting module that sends the named item to one chest and other items to an overflow chest.

## [0.489.0] - 2026-12-25

### Added
- Fresh owner orders can now start a verified bounded first stage (such as gathering materials for a build) while the original order stays outstanding on an active goal; staged stock facts must contribute to the requested order.

## [0.488.40] - 2026-12-25

### Fixed
- Base milestones now count only verified facilities: a roofed shelter instead of any solid block, exact crafting-table and furnace stations with usable stances, openable storage, a farm with tilled soil, water and a crop, and a mine entrance with a way out.

## [0.488.39] - 2026-12-25

### Changed
- Concurrent acquisition tasks now share the server tick's planning target and defer to the next tick instead of each taking a full solve or failing an order when the target is already spent.

## [0.488.38] - 2026-12-25

### Fixed
- Orders for several buildings now require a matching planned build for every requested structure and site; a proposal can no longer satisfy a house-and-barn order with one generic build or move a site already grounded by the order.

## [0.488.37] - 2026-12-25

### Fixed
- A runnable conditional plan no longer waits forever behind a higher-priority plan whose condition is still missing world evidence; the waiting plan keeps its place, publishes its missing fact, and resumes once the evidence is known.

## [0.488.36] - 2026-12-25

### Added
- OpenRouter profiles can optionally set upstream-provider routing preferences (`requireParameters`, `allowFallbacks`, and bounded `only`/`ignore` provider lists); they are validated in the server config and sent only for the OpenRouter preset, while absent preferences leave requests unchanged.

## [0.488.35] - 2026-12-25

### Added
- With `chat.localControlIntents` enabled, the owner can ask short capability, current-activity and travel-destination questions ("what can you do?", "what are you doing?", "where are you going?") and get an answer from live enabled tools and active work without spending a model request. Local orders and answers are recorded for the next model turn.

## [0.488.34] - 2026-12-25

### Fixed
- A detached planner proposal is no longer discarded by an unrelated background job failure on the same companion; only failures tied to the consulted order, goal or plan invalidate it, and a relevant blocker now reaches the model once with its concrete detail.

## [0.488.33] - 2026-12-25

### Fixed
- Whole-tree planner repairs now pass the same live admission checks as new plans: unknown item or block references and a conditional tree that would skip every productive step immediately are refused before the replacement is installed, leaving the original queue intact.

## [0.488.32] - 2026-12-25

### Fixed
- Acquisition planning no longer caches a station search cut short by a low reserve allowance, and a work-limited station decision now retries on the next tick instead of reporting a feasible station as unavailable.

## [0.488.31] - 2026-12-25

### Fixed
- A conditional plan whose productive steps were all skipped is no longer archived as successful, so a dependent plan waiting for its completion does not start without verified work; optional omissions after verified required work still count as success.

## [0.488.30] - 2026-12-25

### Fixed
- Automatic repair of a missing-item guard now asks `obtain_item` for the total stock the job requires while keeping the missing shortfall as the diagnosis, so a 6-of-10 guard acquires the remaining four items and activates the original job instead of queuing a no-op remedy.

## [0.488.29] - 2026-12-25

### Changed
- Idle companions without queued work or a free-time goal can now ask an in-earshot leader for a concrete task, or ask the owner directly when no leader is available; the leader can queue one authorized assignment for the requester, and a shared cooldown prevents duplicate requests.

## [0.488.28] - 2026-12-25

### Changed
- Automatic planner consultations now have an 8-second foreground budget: when a provider is still held, the owner gets one short truthful acknowledgement while the plan continues in the background, and a late valid proposal still applies through the ordinary detached follow-up without bypassing stop or correction checks.

## [0.488.27] - 2026-12-25

### Changed
- Standing owner agreements now apply a default building wood with project-scoped exceptions and protect an exact amount of stock in a selected storage container from autonomous withdrawals; later statements and explicit removals change the decision within their scope, while owner orders keep normal access.

## [0.488.26] - 2026-12-25

### Changed
- Free-time maintenance now observes full storage with a free approved alternative, farms with a crop seed deficit and working furnaces low on fuel, turning each into a bounded move, seed-and-farm or furnace-refuel action; healthy sites stop producing needs, and unapproved or unloaded places stay untouched.

## [0.488.25] - 2026-12-25

### Changed
- Companions can share bounded, expiring route observations with same-owner siblings; a live blocked entrance hides that remembered site while the sibling chooses an eligible alternative, an opening observation supersedes the old report, and expiry, dimension and owner-book scope stay isolated.

## [0.488.24] - 2026-12-25

### Changed
- A repaired failed step no longer recollects items the companion already carries when the planner repeats an acquisition, while guarded steps, unsupplied batch rows, unrelated tools, independent following work and the original plan limits stay intact.

## [0.488.23] - 2026-12-25

### Changed
- Short order corrections such as "make it double" now keep the original target, location, restrictions and remaining work for the planner; a correction no longer answers or clears an open clarification, and planning waits for the owner's missing choice before the preserved order and answer are sent together.

## [0.488.22] - 2026-12-25

### Changed
- Shared objectives now split their material reservations across the companions and storage that actually hold the stock, and handoff, sharing, swap, relay and team-resource checks subtract those crew claims from a donor's free surplus; consumption advances the remaining claim and stopping a branch releases it.

## [0.488.21] - 2026-12-25

### Changed
- Recovery now remembers a tool that actually cleared a blocked condition after it was tried as a remedy and reports that verified workaround on a repeat recovery; an unrelated success teaches nothing, a newer verified remedy replaces the old one, and a changed observation such as an opened route retires the stale advice.

## [0.488.20] - 2026-12-25

### Changed
- Acquisition now prices complete outbound-and-return trips, worn or missing tools, expected yield and exposed night travel, so a torch order can prefer carried coal, local charcoal or a remembered coal vein according to stock, dusk and pickaxe condition; ties still keep the stable local order.

## [0.488.19] - 2026-12-25

### Changed
- Free-time resource searches now prepare missing food, a replacement pickaxe when the carried one is too worn for the trip, and torches at dusk before leaving when those supplies can be obtained locally; a missing supply that cannot be prepared is reported before the search is queued.

## [0.488.18] - 2026-12-25

### Changed
- Perception now reports remembered nearby storage with live observed contents when the container is loaded and permitted, marks an empty observed chest as empty, and keeps an inaccessible container's contents explicitly unknown instead of offering a stale count as stock.

## [0.488.17] - 2026-12-25

### Changed
- The planner request now sends a bounded queue block, the most recent dialogue lines and a bounded memory block, with per-section size breakdown available for measurement; a declared active-goal stage shortlists the tool families its wording needs while uncertain or mixed stages keep the full tool list.

## [0.488.16] - 2026-12-25

### Changed
- Substantial gathering of hand-breakable wood or soft ground now plans an affordable axe or shovel first when the estimated trip is cheaper than bare-hand work, bootstrapping starter logs and reusing any carried tool; a small job still gathers by hand without crafting one.

## [0.488.15] - 2026-12-25

### Changed
- Entering a dry one-block passage now requires closing a correctly positioned top-half trapdoor over the companion through the normal interaction path; a missing, misplaced, protected or unreachable hatch leaves the companion upright so it detours or waits, while water swimming and an already crawling body keep working.

## [0.488.14] - 2026-12-25

### Changed
- A failed development shift now parks only the affected milestone with the evidence relevant to it; free time chooses an eligible alternative instead of retrying the same blocked milestone, and wakes the parked milestone again when its station, stock, permission or gear evidence changes.

## [0.488.13] - 2026-12-25

### Fixed
- A shared objective that receives a partial result now reissues only the outstanding remaining quantity under a bounded retry limit, releases the completed branch's stock claim, and settles dependent branches with a visible blocker when a branch fails or is cancelled while independent branches still complete; a branch parked for a busy worker resumes once that worker frees up.

## [0.488.12] - 2026-12-25

### Fixed
- A shared objective can now settle its branch receipts while another crew order is active for the same owner: results are routed to the run that owns the worker and job pair, so both orders credit their own work once and a dependent branch still starts on verified progress.

## [0.488.11] - 2026-12-25

### Added
- A companion felling a tall tree with too few scaffold blocks now gathers just the reachable dirt or cobblestone shortfall first, leaves protected ground and reserved stock alone, and collects the temporary scaffold's drops for reuse once the column is taken down.

## [0.488.10] - 2026-12-25

### Fixed
- A free-time shift now settles on the verified effects its steps reported rather than only on the plan cursor: a structured plan that finished after skipping its only productive action is recorded as a failed shift with no verified gain (and charges the director backoff), while measured partial work stays in the shift record and a plan whose required effect holds still succeeds.

## [0.488.9] - 2026-12-25

### Fixed
- `read_log` now filters the owner's shared log ring to the calling companion's own entries (unattributed owner-wide entries stay visible and the result labels that scope), so a companion no longer reads and reports a sibling's activity as its own.

## [0.488.8] - 2026-12-25

### Changed
- `queue_edit` now accepts `plan=<id>` to retry the single failed step of a structured plan, names the job id in its result or refusal when there is more than one choice, and the queue plan tree shows the live job id beside each step; the tool description states which actions need `job=<id>`.

## [0.488.7] - 2026-12-25

### Fixed
- Mining no longer spends its full session tick budget retrying routes that keep failing to walk: each walk failure counts as a bounded attempt, the session stops with the typed unreachable failure once the remaining candidates are exhausted or the attempt cap is reached, and each attempt records its target and tick.

## [0.488.6] - 2026-12-25

### Fixed
- A crafting table that `craft_item` placed and kept for reuse now satisfies a following `place_block` for the same table instead of failing as a missing item, and `collect_station` walks to and picks up the broken station's drop instead of failing when it lands away from the companion's feet.

## [0.488.5] - 2026-12-25

### Fixed
- A multi-step craft plan is now checked against the companion's carried materials before it is queued: when a craft in the chain would run short, the plan is refused with an actionable request to add an `obtain_item` step for the missing materials. `obtain_item` and `obtain_items` now state that their count is the total amount to hold, not the shortfall.

## [0.488.4] - 2026-12-25

### Fixed
- Cancelling one step of a structured plan now reports the applied whole-plan cancellation as a successful edit instead of an error, and the `queue_edit` description warns about that effect; the ended free-time shift is recorded with a typed `CANCELLED` diagnosis instead of an unclear unknown cause.

## [0.488.3] - 2026-12-25

### Fixed
- Free-time food planning now prefers a food whose source is actually present in the nearby scan, admits a search only where the biome plausibly grows it (sweet berries in taiga instead of oak leaves), and refuses with `no-food-source` when nothing local fits instead of sending the companion on a long failed search.

## [0.488.2] - 2026-12-25

### Fixed
- A planner reply cut off at the output token limit is now rejected once with its own reason instead of being sent back with the cut text and cut off again; planner fallback records also name the real failure (`truncated`, `too_large`, `limit`, `parse`, `blocked` and so on) instead of calling every non-transport failure `parse`.

## [0.488.1] - 2026-12-25

### Fixed
- A teammate no longer stays silent when its assigned job ends before its reply: the stale acceptance is refused once with guidance, and the worker's next factual one-line correction reaches the leader and closes the pending reply.

## [0.488.0] - 2026-12-24

### Changed
- A failed speculative lookahead plan for an unchanged goal and evidence revision now cools down for a bounded interval instead of relaunching on the next idle check; a changed goal text, criteria, lessons, stage, queue epoch or deadline wakes a fresh request.

## [0.487.0] - 2026-12-24

### Changed
- Shared-objective branch dispatch now chooses among eligible workers by expected completion and handover cost — distance to the branch target, carried tool condition, demonstrated work experience and stable roster order — instead of taking the first loaded sibling, so a nearer equipped or experienced worker gets the leg and unavailable or worn workers no longer block a feasible alternative.

## [0.486.0] - 2026-12-24

### Performance
- Base-facility observations shared across siblings now reuse one per-tick site scan for block presence, storage capacity, ready furnaces and home maintenance while inventories and body conditions stay separate; invalidating the owner's facts clears the shared site cache.

## [0.485.0] - 2026-12-24

### Changed
- A silent background recovery whose replacement plan was already applied now ends its turn locally without further model calls or spoken narration, while repairs that still need a queue action and explicit owner acknowledgements keep their normal path.

## [0.484.0] - 2026-12-24

### Fixed
- The drop index now samples low-probability block loot (such as short-grass wheat seeds) with enough bounded rolls that a reachable grass source is reliably indexed and preferred over an unrelated crop expedition for seed orders.

## [0.483.0] - 2026-12-24

### Added
- Exact counted gathering orders ("gather 8 oak logs", "bring me 8 wheat seeds") can now use the opt-in local order path without a provider call, resolving a uniquely named carried item and starting the existing obtain (and, for delivery orders, handover) tools; vague, quoted, conditional, negated or multi-clause requests still go to the model.

## [0.482.0] - 2026-12-24

### Changed
- The companion menu's planning status now reflects real pending background planning even while the body is idle: detached owner consultations, lookahead requests and free-time planner requests show the existing planning phase and clear as soon as the request settles, while ready previews stay distinct and active task status is preserved.

## [0.481.0] - 2026-12-24

### Changed
- A direct owner order admitted through `queue_add` without spoken reply no longer waits for a second words-only model turn: the server acknowledges locally with the existing ready line and releases the admitted work for the next scheduler opportunity, while approval previews, delegation announcements, failures and owner stops/corrections keep their existing paths.

## [0.480.0] - 2026-12-24

### Fixed
- Crew conversation openers now choose only verified shared crew topics or bounded teammate-answerable fallbacks instead of owner-bank questions, skip the opener when no eligible subject remains, and instruct the speaker to address the named teammate directly without asking them to relay questions or jobs to the owner.

## [0.479.0] - 2026-12-24

### Improved
- Memory retrieval now recognizes bounded cross-language and paraphrase concept groups (food, containers, places, home, wood, light, seeds) alongside folded words, and slightly prioritizes newer explicit owner corrections when lexical evidence ties an older conflicting fact, while keeping visibility filtering, redaction and unrelated-fact exclusion unchanged.

## [0.478.0] - 2026-12-24

### Changed
- Free-time planning now runs the existing admission rules over the deterministic shift template before sending a provider request: a shift whose work is ruled out by stable local policy (night without shelter, impossible hunt, bounds or craft stock) ends the shift or falls back without an avoidable model consultation, while live admission still rechecks every answer on return.

## [0.477.0] - 2026-12-24

### Fixed
- Retargeting a walking route now suspends the old executor's uncommitted breaks and placements while the replacement search runs, preserving safe walking momentum and already committed effects without making stale terrain edits.

## [0.476.0] - 2026-12-24

### Fixed
- Entity approaches now search a bounded set of nearby standable stances with clear interaction contact when the direct destination is blocked, and replan when the target changes floors during alignment, keeping the live contact check and bounded failure.

## [0.475.0] - 2026-12-24

### Fixed
- Creative flight now retargets a materially moved destination from the current collision-checked position with bounded cooldown instead of flying out an outdated leg, and validates arrival against the live target point.

## [0.474.0] - 2026-12-24

### Changed
- Navigation diagnostics now record vertical travel, net displacement, wasted loop movement and final-approach braking ticks alongside the existing horizontal distance, so ladder climbs, repeated squares and slow short approaches can be told apart in the movement trace and debug view without extra world queries.

## [0.473.0] - 2026-12-24

### Added
- After a confirmed owner gift enters the bag, the receiving companion now briefly looks at the nearby giver and nods when it has a free moment; refused or failed pickups never trigger it, repeated drops are rate-limited, and the idle-gesture setting is respected.

## [0.472.0] - 2026-12-24

### Fixed
- Automatic following now slows to a careful pace and declines running jumps while a nearby owner is sneaking, resuming ordinary pace when the owner stands up, without changing direct movement orders or independent work.

## [0.471.0] - 2026-12-24

### Fixed
- Ordinary routes no longer choose jump or drop landings on farmland or planted crops, preferring a firm landing and a walking approach or waiting when none exists, and a live landing is rechecked before takeoff so a changed plot is never trampled.

## [0.470.0] - 2026-12-24

### Fixed
- Walking pace or crouching now prevents running-jump route admission and live run-ups: a sprint-only gap gets a walking detour or a bounded wait, and changing to Walk or crouching during an approach stops the run-up before takeoff while short walking jumps and authorized running routes remain.

## [0.469.0] - 2026-12-24

### Fixed
- Started-plan repair prompts now use one flat action-only grammar without tree-node instructions, and condition vocabulary lists every accepted field with its JSON type and required flag instead of bare field names.

## [0.468.0] - 2026-12-24

### Fixed
- Planner replies now keep their strict output ceiling through transport retries instead of doubling the token budget on truncation, and a truncated planner reply gets one explicit bounded compact-stage repair within the same deadline.

## [0.467.0] - 2026-12-24

### Fixed
- Route smoothing now preserves a farmland-avoiding search's detour across tilled soil and crops instead of cutting a clear shortcut through the plot, while farming goals and ordinary clear shortcuts keep their behavior.

## [0.466.0] - 2026-12-24

### Fixed
- Short clear approaches now walk at a natural pace and brake only within the final stopping distance instead of using the corner braking curve from the first step; corner braking and clean stops remain unchanged.

## [0.465.0] - 2026-12-24

### Fixed
- Automatic meals now use the same economical food ranking as the explicit eat action: the best meal that fits the missing hunger is chosen, and when every eligible meal would overfill the bar, the smaller snack is eaten and the larger meal is kept.

## [0.464.0] - 2026-12-24

### Fixed
- Quiet automatic following now moves only over existing walkable routes and waits at a safe reachable stance when no route exists, preserving carried building materials; explicit follow orders and emergency movement keep their current placement policy.

## [0.463.0] - 2026-12-24

### Fixed
- Autonomous shared objectives no longer select or restart a sibling under an owner stop, recheck the live building switch before dispatching a building branch, and reject branch targets outside the owner's approved travel limits.

## [0.462.0] - 2026-12-24

### Fixed
- Base development facilities now come from one live loaded-world probe shared by solo and team planning: each bed is counted once, remembered shelter and storage count only while the loaded structure and real containers exist, and an unloaded site stays an explicit unknown instead of being treated as missing or triggering duplicate construction.

## [0.461.0] - 2026-12-24

### Fixed
- Queue recovery now prefers a task's typed failure kind and typed reason code before falling back to display-text classification, so a temporarily occupied cell or unavailable chunk retries when it clears while protected targets still skip retries.

## [0.460.0] - 2026-12-24

### Added
- While the primary goal is absent or blocked, the primary companion can select one eligible background goal by owner-order priority, nearest deadline, fewer failed lessons and age, leaving already-met or blocked background goals parked and still yielding to explicit owner work.

## [0.459.0] - 2026-12-24

### Fixed
- A teammate item request now completes read-only validation of the item, donor stock, receiver capacity and permissions before interrupting the donor's autonomous work, and rechecks mutable stock and capacity after a resolvable preemption.

## [0.458.0] - 2026-12-24

### Fixed
- Emergency food acquisition now rearms when usable food disappears while hunger is still critical, without waiting for a stage change, and both hunger watching and automatic eating now treat reserved food by quantity so a surplus loaf can be eaten while the reserved one stays protected.

## [0.457.0] - 2026-12-24

### Fixed
- Missed phase routine windows now settle before the due check, so a time jump or an occupied worker advances to the next eligible occurrence instead of stranding all later runs.

## [0.456.0] - 2026-12-24

### Added
- The companion can copy, expand or lock a selected carried filled map at a cartography table with `map_operation`, verified against the resulting map data while invalid operations preserve the inputs.

## [0.455.0] - 2026-12-24

### Added
- The companion can apply a requested banner pattern in a chosen dye colour at a loom with `apply_banner_pattern`, retaining existing layers and vanilla ingredient costs while leaving the banner and dye intact when the pattern item or loom is unavailable.

## [0.454.0] - 2026-12-24

### Fixed
- Routine food acquisition now takes only food above the owner's protected spending floor, chooses another eligible chest when the first has no surplus, rechecks the floor immediately before withdrawing, and keeps explicit orders and emergency self-care unchanged.

## [0.453.0] - 2026-12-24

### Fixed
- Autonomous crafting preflight now uses a strictly decreasing work allowance for nested branches and repeats, stops a repeat without running its body when its provable stop condition already holds, and stops after the iteration that satisfies the guard.

## [0.452.0] - 2026-12-24

### Added
- The companion can write specified text on a chosen side of a reachable sign with `edit_sign`, preserving the opposite side and the sign's appearance while refusing waxed, unreachable or protected signs.

## [0.451.0] - 2026-12-24

### Added
- The companion can write pages into a carried writable book with `write_book` and sign that draft with a title through a separate `sign_book` order, producing a readable vanilla written book while leaving carried items untouched on invalid or refused input.

## [0.450.0] - 2026-12-24

### Fixed
- Model response ingestion now has hard bounds on streamed bytes, ordinary response bodies, partial SSE events and assembled text/tool arguments, so an oversized reply is cancelled and reported once with a clear failure instead of consuming memory or CPU without limit.

## [0.449.0] - 2026-12-24

### Changed
- Automatic owner-record snapshots now share a bounded per-tick capture allowance across all rotating stores, keeping server-thread persistence work even when several stores are due on the same tick while every healthy store still saves.

## [0.448.0] - 2026-12-24

### Fixed
- Server shutdown now reports one redacted diagnostic identifying any owner store whose final revision remained unsaved after a write failure or timeout, while keeping the previous good file readable.

## [0.447.0] - 2026-12-24

### Fixed
- Autonomous plan preflight now simulates executable conditional branches and repeat iterations instead of concatenating them: mutually exclusive branches no longer falsely consume each other's stock, while a repeat exceeding the carried supplies is refused before starting.

## [0.446.0] - 2026-12-24

### Fixed
- Handoff leftover recovery now records each drop's dimension and keeps drops in another dimension or an unloaded chunk in the recovery record until normal expiry, so an inaccessible collection attempt no longer erases them and the real drop stays collectible when reachable.

## [0.445.0] - 2026-12-24

### Fixed
- A cross-dimension acquisition now carries its original dimension and return progress through a checkpoint and requires a verified arrival home: if the return portal or route fails, it reports a typed failure while keeping the collected items instead of claiming success stranded in the foreign dimension.

## [0.444.0] - 2026-12-24

### Fixed
- Death recovery now checks hazards in the dimension where the drops actually are (including after portal travel), preserves the record on blocked portal, temporary route failure or unsafe destination, and keeps the record while any attributed drop entity is still alive out of reach.

## [0.443.0] - 2026-12-24

### Fixed
- A death drop refused by the world now stays in the death carry and returns with the respawned companion exactly once, while accepted drops are cleared and recorded by their real entity ids without duplicating any stack.

## [0.442.0] - 2026-12-24

### Fixed
- A boat launched from carried stock now binds only to the exact boat spawned by a successful item use (returning stock if launch fails), and recovery breaks only that owned boat and collects only the drops it created, never an unrelated boat or matching drop.

## [0.441.0] - 2026-12-24

### Fixed
- A tracked furnace job is now bound to the exact station instance: replacing that furnace with an identical block no longer lets collection take its fuel, claim its output or dismantle it, and the stale claim is dropped cleanly.

## [0.440.0] - 2026-12-24

### Fixed
- An End city or ship expedition now withdraws only from containers inside the verified structure site and reports the measured items actually acquired, so pre-carried stock and nearby outside storage are no longer counted or touched.

## [0.439.0] - 2026-12-24

### Fixed
- A dragon fight now removes temporary cage scaffolds when a crystal is destroyed and hands a safe ledger-backed cleanup task to the coordinator when stopped or cancelled, preserving any block externally replaced at a recorded position.

## [0.438.0] - 2026-12-24

### Fixed
- Forgetting a pet now resolves the actual bonded animal in its recorded dimension even from another companion, verifies ownership is released to the owner before removing the bond, and keeps an unavailable or foreign pet's bond retryable.

## [0.437.0] - 2026-12-24

### Fixed
- A tended farm now tries other reachable chests when the nearest is full, blocked or refuses the surplus, storing the harvest in the next usable chest while keeping the seed reserve and any unaccepted surplus in the bag.

## [0.436.0] - 2026-12-24

### Fixed
- Establishing a farm now verifies that the requested crop actually stands in the worked plot before reporting success, so harvesting another crop or tilling alone is no longer reported as establishing the requested farm.

## [0.435.0] - 2026-12-24

### Fixed
- An anvil order now verifies the actual preview name matches the requested rename before collecting the result, so a rejected or overlong name fails without spending experience or repair materials while an already-correct name with a valid repair still completes.

## [0.434.0] - 2026-12-24

### Fixed
- Waiting for a restock now requires a live inspection of the exact offer and its available uses before reporting success, even if a cached quote looked in stock; a quote exhausted meanwhile becomes the new wait baseline.

## [0.433.0] - 2026-12-24

### Fixed
- An exact trade order now preflights the merchant's remaining stock and refuses before any payment when the required fills exceed the live offer's uses; a partial-mode order still performs one verified fill and reports the shortfall.

## [0.432.0] - 2026-12-24

### Fixed
- A villager leveling order now continues through multiple different allowed offers after its first fill refreshes the trader book, while an external offer revision change is still refused and the shared spending cap remains enforced.

## [0.431.0] - 2026-12-24

### Fixed
- Ordinary menu stations (anvil, enchanting table, grindstone, brewing stand) are now approached without digging, so a closed wall seals the route without spending blocks while an accessible entrance still opens the station.

## [0.430.0] - 2026-12-24

### Fixed
- A smelting collector waiting for another furnace no longer revisits a furnace this order already settled and takes a new player batch from it; settled stations are skipped while remaining batches finish.

## [0.429.0] - 2026-12-24

### Fixed
- A passenger boat trip now reports interrupted travel when the owner leaves or switches boats halfway, requires the owner in the same dimension to board, and completes only after a verified safe landing instead of leaving the companion seated.

## [0.428.0] - 2026-12-24

### Fixed
- Mounted follow no longer reports arrival directly underneath or above the owner on another platform: it verifies the owner's floor, dismounts safely and walks there when reachable, or fails honestly when no path exists.

## [0.427.0] - 2026-12-24

### Fixed
- A fully immobilized mount now dismounts safely at the short stall deadline instead of waiting for the full trip timeout, while a normally moving mount resets progress on real position or velocity.

## [0.426.0] - 2026-12-24

### Fixed
- Mixed storage transfers no longer stop at the first item that does not fit: later stacks still move into compatible partial slots or empty room, and every unaccepted remainder is returned to its source slot with exact receipts.

## [0.425.0] - 2026-12-24

### Fixed
- A multi-catch fishing order now switches to an eligible spare rod when one breaks, and without a spare reports a typed shortfall with the confirmed catches out of the requested count instead of claiming success.

## [0.424.0] - 2026-12-24

### Fixed
- Fishing rod wear is now bound to the exact rod stack that was cast: removing or replacing it during the cast aborts safely instead of creating a duplicate rod or overwriting the replacement, while normal wear and breakage still work.

## [0.423.0] - 2026-12-24

### Fixed
- An ineligible push-to-talk press (speech input disabled, menu open, no session or recognizer) no longer stops the companion's ongoing speech or suspends wake listening; a valid press still stops playback before opening the microphone.

## [0.422.0] - 2026-12-24

### Fixed
- Approaching an entity that is removed while more than 64 blocks away now stops promptly and releases its chunk ticket instead of walking toward the old position; a live target keeps the normal approach.

## [0.421.0] - 2026-12-24

### Changed
- Follower and crew ticks reuse one cached ordered live crew membership per owner (invalidated when a companion registers or unloads) instead of rebuilding and sorting it for every follower, keeping live obstruction checks and leader promotion intact.

## [0.420.0] - 2026-12-24

### Fixed
- A speech synthesis or playback failure now drops only that reply group with a recorded `reply_failed` reason, preserves an already prefetched healthy reply, and lets queued replies from another companion keep playing instead of clearing the whole speech queue.

## [0.419.0] - 2026-12-24

### Fixed
- A crew order that reaches its time limit now cancels only the worker jobs it created (an unrelated job on the same companion keeps running), retains the requested and verified outstanding quantities in its blocked outcomes, and guards its terminal report so a late job receipt cannot create a second one.

## [0.418.0] - 2026-12-24

### Fixed
- Owner relays now settle from the actual per-item throw and drop receipts: a courier that keeps its own extra copies after throwing the requested amount is no longer reported failed, a partial throw is named exactly, and drops left on the ground are reported as partial pickup instead of a full delivery.

## [0.417.0] - 2026-12-24

### Fixed
- An owner stop, pause or newer direct order issued between handoff, swap or relay legs now refuses the next leg instead of releasing the stop or replacing the newer work, and the partial transfer keeps its exact receipts.

## [0.416.0] - 2026-12-24

### Fixed
- A long-distance handoff whose giver keeps making progress is no longer abandoned at the 600-tick inactivity deadline: the watchdog now measures inactivity since last progress while the absolute 2400-tick cap still settles a lost body cleanly.

## [0.415.0] - 2026-12-24

### Fixed
- A long `go_to` no longer reports arrival from the wrong loaded floor at the same X/Z: after the long journey it runs the ordinary final destination check, walks the last step, and fails honestly when the intended floor is unreachable.

## [0.414.0] - 2026-12-24

### Fixed
- A nearby crew follower no longer repeats its bounded regroup wait forever when a sibling lags: after one wait it continues separated until the crew regroups or the followed target changes, and a suspended long route releases its journey and chunk ticket while waiting.

## [0.413.0] - 2026-12-24

### Fixed
- Two companions of one owner can now travel long routes without revoking each other's chunk ticket: expedition tickets are keyed per companion holder, and a leg whose waypoint is already loaded no longer requests or replaces a ticket.

## [0.412.0] - 2026-12-24

### Fixed
- A saved "follow the leader" order now restores as a leader-role follower instead of falling back to the owner: it walks toward the current leader, shares formation with other role followers and retargets after a leader promotion.

## [0.411.0] - 2026-12-24

### Fixed
- A plan preview requested with `show_only` can no longer be bypassed by mixing a normal `request_plan` or an executable tool into the same response (in either order), and the asynchronous follow-up that describes the draft keeps the read-only preview status so no work starts before the owner approves the plan.

## [0.410.0] - 2026-12-24

### Fixed
- Interacting with or mounting an animal, boat or other entity now requires an unobstructed line of contact from the companion's eyes to the target, rechecked when the action runs, so a target behind a solid wall cannot be used or mounted; entity use routes through Fabric's `UseEntityCallback` and a cancelled callback leaves the held item and target state untouched.

## [0.409.0] - 2026-12-24

### Fixed
- A free-time queued `attack` no longer treats the owner principal as an explicit owner order: it skips livestock in marked pens and protected species when choosing a target and before striking, including when the prey crosses into a pen, while an explicit owner hunt keeps its intended permission checks.

## [0.408.0] - 2026-12-24

### Fixed
- Resource-gathering routes no longer dismantle a recorded player or companion build while approaching legal ore: path planning treats those blocks as unbreakable, the committed incidental break rechecks the same build refusal, and the companion takes an available alternate route so the wall stays intact and the ore is still mined. Explicit demolition authorization still removes the wall.

## [0.407.0] - 2026-12-24

### Fixed
- Autonomous mining and tree gathering now enforce the owner's approved work places and travel limit even when the older place-protection toggle is off: an approved quarry or grove is treated as a work area instead of a build to protect, nested `obtain_item` mine/fell steps apply the concrete block's work kind both when choosing candidates and when breaking, and an unapproved block inside the travel limit is refused with a clear reason while explicit owner orders keep normal access.

## [0.406.0] - 2026-12-24

### Added
- An opt-in `memory.reviewConversationFacts` setting holds inferred conversation facts as a bounded pending review list in the Memory tab instead of activating them immediately. The owner can approve or reject each proposal by its stable id (approval runs the ordinary fact checks), unreviewed or rejected proposals never affect replies, source labels show only still-retained public conversation line ids, clearing the transcript drops pending proposals, and explicit remember commands still write at once.

## [0.405.0] - 2026-12-24

### Added
- A single ordinary `go_to` can now cross a wide river with the companion's carried boat as one travel order: the companion walks to shore, launches its own boat (never a nearby unowned one), rows, docks physically, recovers the boat and continues on foot to the destination. A river without a safe landing fails honestly at the shore without spending the boat, and cancelling mid-river releases control and leaves exactly one recoverable boat.

## [0.404.0] - 2026-12-24

### Added
- The Tasks tab now lets you select one live job and pause, resume or defer exactly that job. Other eligible work continues while the deferred job waits, Resume releases it before the delay ends, and a stale row, a changed tool or a row belonging to another companion can no longer act on a different job.

## [0.403.0] - 2026-12-24

### Added
- Owners can keep up to eight named recurring routines at once, such as morning feeding and evening torch replenishment, each with its own schedule. Setting a name replaces only that routine, cancelling one leaves the rest untouched, simultaneous due routines wait for a busy companion in stable order without duplicate plans, reload preserves every due time, and an older single-routine save loads as one entry.

## [0.402.0] - 2026-12-24

### Added
- A plan shown for owner approval now appears as a card in the companion menu with the actual validated steps, request, outcome and expiry, plus Approve and Reject buttons for that exact proposal. Expired, replaced, unauthorized or another companion's cards cannot start work, rejection changes nothing, and the existing `/friendai plan approve` command keeps working.

## [0.401.0] - 2026-12-24

### Added
- Free time can now start an unambiguous routine step from verified facts without asking the model: crafting the active development milestone's missing item when every ingredient is carried, or smelting a bounded raw-ore batch at a nearby furnace with usable fuel. Missing inputs, invalid stations, ambiguous choices and explicit wishes keep the normal planner/director path, and the verified work still goes through the normal shift and queue admission.

## [0.400.0] - 2026-12-24

### Added
- Free time now maintains an established base from measured facts: it replenishes a real food shortage, collects a finished furnace batch, and restores one known dark spot inside an approved loaded home with a carried torch. Each issue starts one bounded action, the companion moves on after the real effect is verified, and full stock, intact facilities or unapproved/unobserved areas cause no repeated work.

## [0.399.0] - 2026-12-24

### Added
- Free time can give two siblings complementary branches of one development milestone: one obtains the real item shortfall and the other places it only after that receipt is verified. Unavailable siblings defer their branch with a concrete blocker while independent branches still run and are retried once free; retries, stopping or freeing a worker create no duplicate branch, job or stock claim, and stopping free time cancels the autonomous objective through the existing stop path.

## [0.398.0] - 2026-12-24

### Added
- Owners can set minimum stock to keep with `autonomy.spendFloors`, such as keeping 16 coal for later work: autonomous crafting, smelting input and fuel, shared-storage withdrawals and deposits only spend the surplus above each floor, two siblings share that same surplus, and the usable stock is exposed to free-time planning. Owner orders, item handovers and urgent self-care keep their normal access, and an empty map preserves the previous behavior.

## [0.397.0] - 2026-12-24

### Added
- Owners can bound autonomous free time to named places approved for construction, wood gathering and mining, and set how far a companion may travel from its remembered base, through `autonomy.approvedBuildPlaces`, `approvedGatherPlaces`, `approvedMinePlaces` and `freeTimeTravelLimitBlocks`. The bounds are checked against drafted plan targets and every real autonomous interaction, including a settings change while work is queued or active; owner orders keep their normal access and empty lists with a zero limit keep the existing behavior.

## [0.396.0] - 2026-12-24

### Added
- Owners can set, inspect, change or clear a lasting free-time preference for food and farming or for the base and workshop with `start_free_time` or `/friendai freetime priority`, and see it in the free-time status with the reason when other work temporarily runs first. The preference persists across shifts and reloads, ranks eligible non-urgent needs and development milestones without overriding urgent self-care, owner orders, wishes or disabled construction, and old saves keep their current behavior.

## [0.395.0] - 2026-12-24

### Added
- Free time now keeps one durable development milestone per companion — a safe shelter, beds, food, lighting, shared storage, a workshop or personal gear — across short shifts and reloads. It chooses the milestone from real base facilities and inventory, names the next concrete step and any blocker in the free-time status, advances only after the world confirms the result, lets siblings claim different shared facilities, and respects disabled construction; the milestone is also recorded in the structured log.

## [0.394.0] - 2026-12-24

### Added
- Companions can hand over a mixed kit of up to six items in one approach, with item tags resolved to the concrete carried stacks and per-item receipts only after real pickup. Two of your companions can swap items in one trip only when both directions validate, a request can relay what it received to you or another teammate as one order, and handoffs between owners now meet at the receiver's live position instead of typed coordinates while keeping both owners' consent. Leftover drops from a blocked or partial pickup are reported with their exact items and locations and can be collected with a follow-up order.

## [0.393.13] - 2026-12-24

### Added
- Owners can mark a livestock pen place: autonomous hunting and food searches leave animals inside it alone, an attack stops if its target runs into the pen, and breeding or collecting milk and other animal products inside remains allowed.

## [0.393.12] - 2026-12-24

### Fixed
- A task history row now opens the owner request that actually admitted the work, even after a later unrelated message or a reload, while autonomous work stays unlinked from unrelated owner lines.

## [0.393.11] - 2026-12-24

### Fixed
- Each companion now keeps its own respawn checkpoint from the bed or respawn anchor it used, so siblings return to their own beds after death or reload; an older shared checkpoint still works as a fallback and removing one bed does not disturb a sibling.

## [0.393.10] - 2026-12-24

### Fixed
- The logs now record one companion-selection decision for each accepted or refused chat or voice line, naming the channel, the selection kind (name, focus, pending question, crosshair, proximity, crew), the logical recipient or refusal reason and the focus state, without storing the spoken text or positions.

## [0.393.9] - 2026-12-24

### Fixed
- Server tick timing now attributes the session stage to its scheduled brain work and its once-per-second idle pass, and both substage worst/p95 values survive the bounded log payload instead of being dropped as overflow.

## [0.393.8] - 2026-12-24

### Fixed
- A spoken reply that has already started playing keeps its remaining sentences together during a busy exchange within a bounded playback budget, while replies that never started still expire and a stopped, replaced or disconnected reply loses its continuation.

## [0.393.7] - 2026-12-24

### Fixed
- A free-time shift that fails because the planner reply was cut off or another typed planner failure now records that specific cause in its shift-end diagnosis instead of an unknown cause, without starting any task.

## [0.393.6] - 2026-12-24

### Fixed
- Prepared lookahead plans that are discarded now record why they became stale (goal, gate, queue, authority or admission change) and how long the provider answered versus how long the plan was held, instead of one undifferentiated stale reason.

## [0.393.5] - 2026-12-24

### Fixed
- Planner log records from overlapping consultations now carry distinct request identifiers, so each request can be followed from its start through retries and its terminal record.

## [0.393.4] - 2026-12-24

### Fixed
- A task whose declared wait expires past its deadline is now recorded as a timeout and counted in the timed-out task totals, while an ordinary stalled task still fails as a stall.

## [0.393.3] - 2026-12-24

### Fixed
- A build gathering missing materials now reports the active supply step, material and declared wait deadline instead of a placement status, while a stalled child with no declared wait still fails normally.

## [0.393.2] - 2026-12-24

### Fixed
- A material order no longer explores for blocks that have no search strategy, such as a wall torch; supported ores and valid recipes still plan normally.

## [0.393.1] - 2026-12-24

### Fixed
- A build plan with a malformed or non-object generator is now refused when the plan is proposed or queued, with a clear repair message, instead of stopping later as a blocked build job.

## [0.393.0] - 2026-12-24

### Added
- You can tell companions to follow a teammate or the crew leader: "everyone follow the leader", "follow Ada" or "follow me" starts the follow without a model request, the leader can order nearby teammates to follow it, and the follow survives a reload while a promoted leader stops following itself.

## [0.392.0] - 2026-12-24

### Added
- Companions can now start a short casual line with you while they work or during free time: a small remark or useful tip grounded in what they actually see and do, a light joke, or a short question. A reply in chat or voice goes back to the companion that asked instead of a nearer one, and a private voice answer stays private.

## [0.391.15] - 2026-12-24

### Added
- Companions now keep the conversation you started: after you name one or look at it, follow-ups in chat or voice can continue with the same companion, and you can switch at any time by naming another. A pending confirmation stays tied to the conversation it answers.
- Group greetings and plural questions such as "Hello everyone" or "How are you all doing?" reach your own nearby crew as conversation without starting work, and asking each companion's opinion invites their answers one at a time. Private voice conversations stay separate from public chat.

### Fixed
- You can start a fresh chat or voice exchange by aiming at another companion or by approaching one after leaving the first out of earshot. Names with spaces work, and confirmations and delayed group replies stay with their intended conversation.
- A material search that reports success without uncovering a usable source now stops once with a clear reason instead of repeating the same search until the step budget runs out, and visible stone is mined directly instead of searched for again.
- A cave search now refuses to start when the carried pickaxe cannot cover its mining fallback, naming the missing durability up front instead of spending a search budget and failing after one viewpoint.
- Apples and other leaf drops are now gathered by hand instead of being planned behind a pickaxe and iron-ore chain, and a free-time food search refuses a candidate whose plan would craft tools or search unrelated blocks.
- When a walk to a mining target fails, the companion now excludes that target and tries the remaining candidates instead of stopping early with available blocks still listed.
- A ground pickup that collects nothing now fails that step and the material order replans to mining or crafting instead of repeating an empty pickup.
- Free-time plans are now checked against the carried materials before their shift starts, so a plan that asks to craft sticks, tools or other items the companion cannot make is refused instead of failing on its first step.
- A new free-time activity is now skipped quietly when the queue already holds the companion's free-time work, saving a planner request and a failed shift.
- A queued order linked to a goal now explains exactly why it was refused when the goal is missing, inactive, already has a live plan or its objective text differs, including the stored objective and the plan number.
- Starting a shared team objective now accepts branch arguments as an object or a JSON string, explains concretely why a request was refused, and reports the requested quantity from the branch arguments instead of showing `1/0 verified`.
- Teammate item requests and leader assignments now preempt a teammate's autonomous free-time plan, while owner-ordered work stays protected and refusals name the blocking task or plan and suggest retrying.
- Planner requests now ask the provider for a compact reply room, reject replies over 3,200 output tokens or 12,000 characters with one bounded repair, and instruct the planner to return only the smallest next stage.
- Build plans that split required parts across alternative branches, leave the build only on one branch or hide it in a repeat are now refused before queueing instead of passing admission.
- A material request for one item now conflicts with a running batch that already includes that item, and the reverse, so free time no longer queues duplicate gathering across the single and batch tools.
- Generic resource gathering now leaves player and companion builds intact: a house wall or log structure is protected during observation, target selection and breaking, and the companion gathers from natural ground or a real tree instead, or reports honestly when no valid source exists.

## [0.390.1] - 2026-12-23

### Fixed
- Companions use the sword's full reach, turn toward the target before swinging, and path around cover or disengage when they cannot land a hit.

## [0.390.0] - 2026-12-23

### Added
- Companions scan the distance in the direction they face, remember exposed resources and recent creature sightings, and can walk to a visible tree to gather wood when none grows close by.

## [0.389.0] - 2026-12-22

### Added
- Potions can now be brewed into splash and lingering forms with gunpowder and dragon's breath, and a working companion drinks carried strength, swiftness, leaping, night-vision and invisibility potions under explicit rules.
- Special dyeing, tipped-arrow imbuing and transmuting crafting recipes now work through the normal crafting grid, and cauldron interactions remain available.
- Farming now recognises ripe cocoa, top kelp, dead chorus flowers and giant mushroom caps as harvestable.
- Tamed wolves can wear carried wolf armor, horses wear carried horse armor, and tamed donkeys, mules and llamas can receive a chest whose storage the companion can use; saddled pigs, striders, camels and other rideable animals can be ridden to coordinates.
- The companion can start a real raid at a village center by spending a carried ominous bottle when vanilla eligibility and protection allow it.
- Elytra flight now supports waypoint routes and a bounded number of firework boosts.
- The companion can crawl through one-block-high passages and stand back up at the exit.
- Simple redstone mechanisms can be built and operated: lever-driven pistons and dispensers, and hoppers that move items into a chest below.
- Containers in a bounded structure footprint can be swept and looted in one order, and exploration and free time can loot nearby containers encountered on the way, stopping when the backpack is full.
- Monster rooms can now be found by their spawner clues, and the companion can light around a spawner or disable it.
- The companion can find a nearby monster spawner, disable it with a pickaxe, or light the floor around it while saying that light alone does not stop it.
- The companion can fill an empty glass bottle from a water source or a water cauldron.
- The companion can mine and collect a submerged block without a dry stance or carried sealing blocks.
- An underwater companion no longer has to carry sealing blocks to mine a block beside water.
- A drowning companion can now place a carried block against a sturdy face as an air pocket when no dry bank or diggable pocket is near.
- An active conduit now gives the companion conduit power when it is in water within range.
- Before a dive the companion now wears a carried turtle shell or Respiration helmet when it has one.
- Melee blows now follow vanilla player attack rules, including critical hits and sweeping attacks.
- The companion can empty a decorated pot by breaking it through the normal path and collecting the pot and its stored item.
- The companion can brush suspicious sand or gravel with a carried brush and collect what it uncovers.
- Combat can now throw harmful lingering potions, not only splash potions.
- During a fight the companion now moves a carried Totem of Undying into a free offhand slot.
- Bow shots now use a carried harmful tipped arrow first, then a spectral arrow, before plain arrows.
- Before an ocean monument dive the companion now drinks a carried water-breathing potion instead of waiting for its air to run low.
- Mining can now plan from a submerged stance when the companion can breathe water or still has enough air, instead of refusing every wet stance.
- The companion can now cure a zombie villager with a splash potion of weakness and a golden apple.
- The companion can now tame donkeys, mules and llamas as well as horses, wolves, cats and parrots.
- Farming now recognises cactus and bamboo as harvestable plants that can be replanted on their own ground.
- The companion now benefits from a lit beacon's chosen effects and an active conduit when it stands in their real range, instead of only players receiving them.
- The companion can place a carried End crystal on obsidian or bedrock, so four crystals on the End exit portal can let the dragon respawn.
- The companion can charge a respawn anchor with glowstone and use it as its respawn checkpoint in the Nether.
- The companion can read a carried compass, clock, spyglass or filled map and report what it actually shows, including that a compass spins outside the overworld.
- The companion can use a cauldron through the normal block interaction: fill it with a bucket, bottle water, wash banners or leather, or apply dye.
- The companion can now brew leaping, slow-falling, turtle-master, weakness, invisibility, harming and slowness potions using their real vanilla recipes.
- Configuring a beacon on a four-level pyramid can now also set a secondary effect alongside the primary one.

### Changed
- Planner replies are asked to be compact and stay under a small token target, so planning requests return sooner and fail less often at the output limit.

### Fixed
- The follower's status now reports that it is idle or in range instead of claiming there is no route while standing beside the owner, and the planner's logged deadline is now a real millisecond timestamp.
- Speech now plays an owner-directed reply ahead of guest lines, drops a companion's older waiting chunks when a newer reply from it arrives, and discards a line that waited over ten seconds with a logged drop instead of speaking it late.
- When looking for wood, the companion now skips surface viewpoints in treeless biomes such as deserts and ends the local search quickly or heads for a nearby biome edge with trees, instead of spending its whole search budget wandering.
- Free-time plans no longer start or retry a search when the companion is unsheltered at night; it shelters or waits for daylight first.
- Failed free-time shifts now report the real blocker for nightfall without shelter, drops left on the ground by a pickup round, a blocking entity at a placement cell, a step that ran past its time limit and a missing local food source instead of an unclear cause or a failed search.
- Pickup tasks now keep walking for drops across a wider search area, keep their time budget through brief pauses caused by nearby hostile mobs and no longer restart their route when drops shift slightly, so items on the ground are collected instead of being left behind.

## [0.387.0] - 2026-12-22

### Fixed
- Cancelling a build from its site board now also cancels a queued build order for the same site instead of letting it start later.
- A drowning companion now swims toward the nearest dry bank within reach instead of giving up when no adjacent pocket can be dug.
- A resource search now steers its sight rays along the horizon and treeline toward the kind of resource it is looking for, so distant trees and canopy edges are noticed sooner within the shared observation budget.
- Frontier travel estimates follow recorded trail routes when a path already exists, so a search ranks and budgets its legs by the real walked distance.
- Underwater swimming routes now follow the companion's actual breath supply and water breathing effect instead of stopping every long dive at eight blocks.
- Self-rescue no longer interrupts an intentional underwater dive while air is still comfortable or water breathing is active; it surfaces only as the air bar gets low.
- Orders for materials that exist only in another dimension now travel there first even when local exploration steps were planned.
- After gathering an item that only exists in another dimension, the companion now travels back through a portal to the dimension where you gave the order instead of staying there.
- Farm storage now walks to a chest you can actually open before putting the harvest away, and autonomous clearing, placing and building refuse cells inside protected places.
- Wake-word listening now tells you when speech recognition is not ready instead of recording silently, a refused crew order is no longer shown as sent, and a spatial reply keeps the position of its own companion while another reply is queued.
- Ending free time or stopping one companion now leaves siblings and the owner's other planning alone, clearing the conversation no longer lets a stale prepared plan come back, and a failed memory extraction waits its backoff instead of retrying in a tight loop.
- Cancelling an imported settings file no longer changes your key bindings (they apply only when you save), and a late microphone-open failure from an earlier wake-word attempt no longer stops the new one.
- A look-ahead plan that has not started yet is now continued only when its own planned steps belong to a caller who still has access, instead of silently running as you.
- A multi-step acquisition now checks each step against what that step really produces (a pickup, a harvest, a shear or a trade), keeps trade payment items out of any chest used to free space, and counts an item or tool held only in the off hand.
- Facts the companion inferred from conversation now read as inferred and are the ones cleared by automatic memory compaction, while facts you stated directly stay; the memory overview no longer counts or lists retired facts.
- Two companions with different arm shapes now each draw with their own model and matching armor, and backing out of a skill export returns to the editor with its unsaved edits still there.
- A ranged fight now gives back the sword the companion was holding, a harmless splash potion no longer stops it reaching for a harmful one behind it, and stopping the fight during a meal keeps it stopped.
- A finished shared crew objective no longer blocks the next one, recent chat now keeps the newest lines when the reply is shortened, and an explicit refusal such as "don't want to talk about it" or "no thanks" no longer teaches the companion a taste.
- A farm harvest now reports only the crops and berries that really landed in the companion's bag, and it no longer picks berries from a plant that was replaced while it walked over; a fire task waits for rain to finish instead of giving up while the target still burns.
- Cancelling a dig, mine order or tree felling now takes down the plank, stone and andesite bridges and pillars it placed and reports only the blocks it really removed; cancelling a strip-log order leaves a protected or replaced block alone and drops the log at the companion's feet when its bag is full.
- Sorting nearby chests now keeps each kind in its own chest while spare chests remain, a boat trip brings back only the boat it broke, and going to a remembered place counts only when the companion is actually inside it.
- Cancelling a brewing order now brings back the potion that finished while the companion was not looking, and a fish counts only once the companion has actually picked it up, so reloading during the pickup no longer counts a fish it never got.
- The companion no longer claims a trial chamber was completed from a trial key it already carried, nor a Wither from a Nether Star it already carried or one killed by someone else.
- A stopped or failed piglin barter order no longer keeps that piglin marked busy for a new barter order for ten minutes.
- With two companions, the Feeling tab shows the selected one's own mood, each Memory sidebar group opens its own group, a Slim choice made before picking an image sticks, and clearing a companion's skin no longer brings back the old owner skin.
- When you pause the companion or leave the server, its automatic bed rest, station pick-up, hunger errand, trader visit and look-ahead planning now stay stopped instead of starting work the runner then refuses to tick.
- A corrupted goal or free-time row now drops only itself instead of clearing the whole saved board; a board that holds only finished goals still saves them, and a changed replan limit applies without a restart.
- A companion sealing a creeper off with carried blocks no longer loses a block to a refused placement, cleans up even a partial wall, leaves a block a player put in the same spot untouched, and picks its own blocks back up.
- Extended thinking on Anthropic no longer sends a request the provider rejects (a fixed temperature and an output budget at or below the thinking budget), and a provider refusal or a filtered reply is reported as a failed request instead of an empty answer.
- A nearly worn tool no longer makes the companion craft a full set of replacements: only the blocks still short of tool life are covered.
- Sorting no longer loses one of two identical stacks moved to the same chest, a mine plan no longer carves the same cell twice, and a golem or portal build waits for its pumpkin or lighter instead of starting without it.
- Quartz and purpur roofs now use the right full block at the ridge, and malformed generator or blueprint data is refused with a reason instead of throwing.
- Approving a plan proposal that the queue then refuses now says it could not start instead of claiming it started; a rejected message to a teammate gets exactly one corrective retry; and a recovery reply about a paused companion is spoken again.
- A giving companion that keeps walking toward the meeting point no longer gives up mid-approach after a fixed time, and the receiving companion waits with it instead of failing on the same tick; a body that is truly stuck still stops promptly.
- On a server with many players, a live conversation is no longer detached from its saved transcript when the owner-book cache fills: new lines keep reaching the file and the menu instead of disappearing.
- An order to fell a tree at exact coordinates now works when the tree is really there even if the companion has not seen it yet; it still answers at once when the named tree is genuinely gone.
- In a long conversation the companion keeps earlier decisions, commitments and open questions even after those lines scroll out of the recent window, and silent or automatic turns no longer return as things you said.
- When a long conversation no longer fits the model's context, the earlier-conversation summary now stays while the oldest live exchanges are dropped, instead of being discarded first.
- The companion no longer plans to kill or harvest more animals and crops than it can see, switches to a different species or crop after one failed, and treats an item it already carries as supply instead of a gap.
- A planning pass stopped by the server's work budget is reported as a budget stop again, not as a missing material.
- The companion now comes inside when the threat it must deal with is in the house, instead of waiting outside; its lava bridge uses exactly the blocks the gap needs; and it no longer walks to your thrown gift when its bag has no room.
- It no longer offers bone meal to a dog or cooked fish to a cat, and it finds a carried sapling for a replant order that did not name the wood.
- Remembered facts match "logs" with "log" again, and one odd learned topic weight no longer wipes the whole social memory.
- A market summary is no longer lost when an offer line contains unusual characters.
- When the companion needs cobblestone, it searches for stone instead of hunting for a placed cobblestone block, so it no longer repeats the same fruitless search and doubles its work.
- After the companion walks to a remembered resource site and confirms it is still there, it now mines that resource or searches elsewhere instead of walking to the same remembered place again and failing.
- A companion in a two-block pit now climbs out only through an exit with room above its head, instead of repeatedly trying a blocked exit it can never pass.
- On a server with several players, a crew order that timed out or was stopped no longer keeps its place in the shared turn queue and blocks everyone else's crew orders.
- A goal, free-time or placement file written by a newer version of the mod no longer crashes the server tick: the file is left untouched and the companion simply sees no saved goals, free time or placements.
- When the companion cannot walk to a block it is mining, the stop is reported as an unreachable target instead of claiming the passage is unsafe to excavate.
- The companion no longer stops at the rim of a two-block hole believing it can reach a drop that lies two blocks down; it steps down and picks it up.
- Tool-call markup is no longer read aloud or shown in chat when a provider spells it with doubled fullwidth bars, and the companion's ordinary sentence beside it still comes through.
- Free-time work no longer stops for good when the first attempt fails: the companion retries after its normal pause instead of staying silent until you speak.
- Settings import now keeps your logging choices, a profile action clears the name field, a missing social section no longer breaks the screen, a refused skill change says so instead of "sent", an unreadable skin file is named as a file rather than a network error, and a late microphone failure no longer stops a newer listening session.
- Trader rows and the local voice model row follow the selected language, and an unsaved voice model choice updates its readiness line.
- A resource search now understands ordinary blocks and plank tags: cobblestone searches for stone, sand, gravel, dirt and clay get a surface or shallow-mine search, and `#minecraft:planks` and sticks become a wood search instead of "no search strategy".
- A resumed build no longer asks for another door because the placed one stands open, a fence that connected or a bed that joined its partner; it no longer digs a foundation under a correctly placed base block, and one chest holding a second material is no longer skipped for good when the first material was missing there.
- A crafting or cooking station is reported as taken back only once its drop is actually in the bag, and the companion no longer breaks a furnace or stonecutter without the right tool (which would destroy it). A pickup round that leaves eligible drops on the ground now says how many were left instead of reporting full success.
- One corrupted saved plan, job or history row no longer clears the whole queue after a reload: only the bad plan is set aside with a notice, and every other queued task loads. An edited or replaced plan is now checked against its full worst-case step budget before it is accepted.
- A malformed planner reply no longer earns an extra provider request beyond the configured attempts, a retried correction keeps its correction, free-time work sees the owner's currently running goal instead of a stale flag, a guarded step whose prerequisite already ran once can be repaired again, and a goal that closes itself no longer asks the model to finish it.
- Measured planner failure facts (the limit that was hit, its value and the allowed one) survive into the reported failure instead of being dropped.
- A goal that needs both a delivery and a retained stack can no longer be marked complete by an either/or criterion whose two arms prove one half each; a build from an inline blueprint binds its real site, so a block elsewhere cannot prove it; and a committed event only satisfies the goal that produced it.
- A structured plan keeps its progress header while its steps run, and the bar counts only the path it will actually take instead of every conditional arm and repeated body; a guard inside a step now keeps the plan or goal it names alive and is checked for self-reference.

### Changed
- A busy companion no longer scans its queue every tick for a notice it could not post, a stale conversation transcript is swept once a second instead of every tick, and terrain mapping stays inside its per-tick cell budget even where chunks are unloaded.
- The Tasks tab, a distant build ghost and the companion outline do their per-frame work only when the snapshot, the view or the player position actually changes, so a busy menu and a far preview cost far less each frame.

### Fixed
- A generator left on its auto palette now takes the wood, floor and windows from the biome and the ground around the site instead of always building in oak.
- A wither build now checks for the third skull that wakes it, not just the two in its body, so the order no longer starts and fails after placing the body.
- A tossed gift whose stack changes no longer starts an errand while the bag is full, and a plan's progress bar counts time-gated steps from the plan's own start and hides its fraction when a condition cannot be settled.


### Fixed
- Dismissing a companion in the middle of a build or climb now takes its temporary scaffold blocks down before the body disappears, instead of leaving them in the world.


### Fixed
- A profile, companion-description or skill file written by a newer version of the mod no longer crashes the server tick; a truncated file is backed up and read as empty, and a maximum-size goal, social or skill record is saved in a form that loads back.


### Fixed
- A resource site the companion only remembers in outline form is no longer offered as a place to walk to and wait at, and a large remembered site is checked from a bounded sample of its blocks instead of every one.


### Fixed
- A system voice or a downloaded local voice now synthesizes on its own thread, so the next sentence is prepared while the current one plays instead of stalling between sentences; and a voice you configured that the provider accepts for your language is no longer replaced by the first voice in its list.


### Fixed
- Walking out of a cave now follows the recorded descent back towards the entrance instead of taking a step deeper first, and one family's or dimension's searches no longer fill another's sector limit.
- A resource search stops after the number of sightings it was asked for, and a cave inspection no longer ends a search as failed at the start before trying to dig for the resource.


### Fixed
- Searching for a stronghold no longer spends an eye of ender on an order that is refused or resumed, and a cave search now continues after a reload instead of stopping because its entrance was no longer in sight.
- A search that has failed or been stopped no longer leaves a saved checkpoint behind for the next start.


### Changed
- The companion menu's recovery tab now has its own title and empty/forget labels in every language, instead of reusing combat and places wording.


### Fixed
- A companion that hears only automatic events now keeps its conversation history bounded instead of growing without limit until a request no longer fits, and after loading a world it no longer quotes outcomes it verified on a previous session as if they were fresh.


### Fixed
- A conversation cut short by a disconnect no longer loses what it never got to remember: the unprocessed lines are kept and condensed after the next login.


### Fixed
- A task interrupted by an urgent order or replaced by a new one now still cleans up after itself, so a poured water source or leftover scaffold blocks are removed once the new work is done.


### Fixed
- A task restored after a restart now counts the time it already spent before it stalls or times out, and a declared wait that runs past its deadline is reported as that wait instead of as unexplained silence.


### Fixed
- A spoken name that could be two companions' names is now clarified instead of being sent to whoever happens to be nearest.


### Fixed
- A hungry companion no longer goes without a meal because the one food it picked was set aside for queued work: it eats another safe food it carries, and a companion in danger can still use a golden apple while ordinary food is in its bag.


### Fixed
- A queued task's row now shows its translated wait reason together with the English follow-up the row already had, so a missed attempt or a plan's progress is no longer hidden, and a paused plan keeps its "plan" wording.


### Fixed
- Cooking at several stations now walks to each one before loading or collecting, so food left by a far campfire is picked up instead of being missed, a full furnace result slot is no longer chosen, and a waiting campfire batch continues after a restart.


### Fixed
- Picking a skin and cancelling the file dialog no longer leaves the appearance tab stuck on "working", and a picker that never answers now times out instead of holding the background thread.


### Fixed
- A trader the companion has just inspected is no longer treated as out of date after it only sees the villager again, so a trade asked for straight after a look still uses the prices it verified.


### Fixed
- A deposit only fills a real, unlocked storage block it is in reach of, and a melee blow is checked against normal player reach on the tick it lands, so a target that stepped back is not hit from too far.


### Fixed
- One damaged hold or saved task no longer throws away the rest of a saved queue, and an item carried in the off hand now satisfies a "have item" condition like any other stock.


### Fixed
- Bone meal is never spent on a planted crop the companion may not touch, an animal it cannot reach is skipped instead of being retried every tick, and a brewing stand that still holds powder brews instead of refusing.


### Fixed
- A local speech model no longer freezes the game while it loads, and the optional dialogue-key speech fallback now refuses lookalike "localhost" addresses instead of sending audio and the key to a remote host.


### Fixed
- Recovering dropped items no longer declares success while some of them are still on the ground: the death record stays so a later attempt can finish.


### Fixed
- Cancelling a task's fight while the companion is healing now really ends it, the emergency drink only counts healing potions, and a broken armour piece is replaced from the spares it carries.


### Fixed
- A ride with no particular vehicle now continues after a restart, and the companion can no longer pick a handed-over item back up as it lands.


### Fixed
- A recurring routine assigned to one companion now keeps that companion after a failed run instead of moving to the primary.


### Fixed
- Asking a companion to read back the chat now returns only that companion's own conversation, not a sibling's.


### Fixed
- A kill the companion lands in melee or with a bow is now credited to it, so a hunt advances instead of reporting that the target died to someone else, and a wide mob is still hit across the reach the fight chose.


### Fixed
- A hunt no longer loses its target when the companion stops to heal mid-fight; it waits, then finishes the job.


### Fixed
- Collecting honey skips a hive that is not ready and uses a full, smoked one in sight instead of giving up.


### Changed
- Planning a farm reads the ground once instead of re-checking the water around every cell, so a large field no longer costs a burst of world reads on the tick it plans.


### Fixed
- Walking through a door or gate no longer opens one the companion is not allowed to touch, and a wide mob is still hit across the range the fight itself chose.


### Fixed
- A saved blueprint is checked against the build limits before it is loaded, and a shelter the companion raises on its own now takes its wood from the biome it stands in.


### Fixed
- A plan the companion repairs now runs under the authority that asked for it, so a guest's repair is not silently carried out with the owner's access.


### Fixed
- Reaching another dimension on an order now counts as progress instead of a failed step, and an order the companion may not take (a guest's trip, a disabled expedition) stops with that reason instead of a crash.


### Fixed
- Gathering something the companion already carries in its off hand no longer sends it out to make another, and a lucky-drop step such as gravel for flint is retried instead of failing the order.


### Fixed
- A menu teleport that names somebody else's companion is refused before it touches that companion, so it can no longer stop or cancel work the caller does not own.


### Fixed
- Saying a preference you had changed your mind about makes it the current one again, editing a memory keeps whether it was inferred or said outright, and forgetting a subject also drops its retired notes.


### Fixed
- A fact the companion inferred from a conversation can no longer retire something the owner said outright.


### Changed
- Looting an End city no longer re-scans the whole structure for its markers on every tick while collecting.


### Fixed
- Saying "yes" to a small chore the companion offers now works by voice as well as in chat.


### Fixed
- Times in the memory tab's conversation list keep moving while the tab is open instead of freezing at the moment it was first drawn.


### Fixed
- A block that becomes protected while the companion is walking to it is no longer used.


### Fixed
- A finished build reports the scaffold it actually used and the blocks it could not take down, instead of counting blocks that were already removed.


### Changed
- A teammate's reply to the companion's own question is now marked as an answer in its context, so it can be told apart from an unprompted remark.


### Fixed
- A refused free-time plan for one companion no longer ends a sibling's free time or switches free time off for the whole owner.


### Fixed
- Pressing push-to-talk again while the previous line is still being recognised no longer throws that first utterance away.


### Fixed
- A spoken number that could have been heard as a neighbouring number is now clarified before an order spends it.


### Fixed
- A structured plan with no job queued yet now runs only as the player whose actions it stores, instead of falling back to the owner.


### Fixed
- The companion no longer pours powder snow into a protected spot while putting out its own fire.


### Fixed
- Repairing a fence, pane, wall or stair now runs the same neighbour update a player's placement does, so the connected shapes around it stay correct.


### Fixed
- Switching to the skills tab no longer asks the server for the same list twice, and the memory tab no longer touches the skills stream it does not use.


### Fixed
- Turning trading off in the world settings now also stops an inspection or a trade the companion was about to start.


### Fixed
- Resetting a companion's skin now says so only when the request actually left the client.


### Fixed
- Sorting chests now lays them out from the first group (stone and earth) instead of from the miscellaneous pile.


### Fixed
- A finished build now keeps its foundation fill in the final check, so a foundation block broken late is caught instead of reported as a complete build.


### Fixed
- A preference you correct many times keeps only its latest retired versions, so the memory file stops growing without bound.


### Fixed
- Parallel test runs no longer inherit a rate limiter another test opened, which made some checks depend on run order.

## [0.386.0] - 2026-12-22

### Fixed
- A resource search now samples 12 directions around each ring, treats searched ground as fresh for a while instead of closed forever (so an earlier unrelated search cannot block a tree search), and sees a trunk or ore exposed behind leaves instead of counting the foliage as a wall.
- A spoken order whose item name is a near-miss shared by two items is no longer acted on as the wrong one: the companion notices the ambiguity and picks it up in conversation to clarify, while clear spoken controls stay instant.
- After a reload, stopping the companion now settles any saved job that was still waiting to resume, so the queue no longer shows phantom active work and a later reload cannot silently start work you stopped.
- When your own search order would be quietly narrowed because you are standing close, the companion now tells you it can only cover a short distance and asks whether to widen it, instead of silently searching a small area and reporting nothing found.
- A long tool result (an inventory or queue dump) is now shortened on whole lines instead of cutting a crucial row in half, so the companion no longer loses part of a list it was reading.
- A resource search that had to stay close to you now says how much ground it actually covered and how to search further, instead of a bare "not found"; a wood search that saw leaves but no trunk now says the tree is near.
- The companion's sight range can be widened up to 128 blocks in the server config (the default stays 64), so a search no longer silently cuts its view short.
- A resource search now samples eight directions around each ring instead of four, so a tree or vein a player could plainly see on a diagonal is no longer skipped between the searched points.
- The Tasks tab now shows why a queued step waits in your own language instead of English sentences, while the companion and the logs keep the same English text.
- A companion walking, following or going about its own errands now steps around your planted fields and farmland instead of trampling crops and turning soil to dirt; it still walks onto the plot when the work itself is there.
- The planner prompt now names the tools it had to leave out for length (with a reminder not to invent their arguments) instead of only counting them, so the planner can still target a tool whose full signature did not fit.
- A failed step that cannot succeed on a second try — a protected place, an unreachable target, a missing tool — is no longer retried on a timer; a temporary failure backs off longer between attempts instead of repeating every few seconds.
- The companion's per-tick work no longer rebuilds its task context and rescans the whole queue for repairs it cannot have, so a busy queue runs with less overhead.
- The companion menu now shows the selected companion's own free-time activity, not a sibling's, and a structured plan's Tasks row shows its real step progress (3 of 5) instead of an empty bar.
- A plan preview of a conditional or a loop now says so — "if … then … else …" and "repeat until … (max N)" — instead of reading as a straight list of guaranteed actions.
- The plan tool now accepts every condition the game already understands — time of day, weather, owner online, a station, a finished plan or goal, and handovers — so a plan the companion could run is no longer refused for naming one; the planner's own instructions list the same full set.
- Validating a plan before queueing now applies the same checks as queueing it, and its prerequisite report follows the branch that will actually run instead of an untaken one.
- Editing an already-advanced or oversized structured plan is now refused with a reason instead of leaving the queue to fail on the next step, and a plan patch must present the plan's fingerprint.
- Asking the queue to change a cancelled step no longer tells the model to retry it, and the plan help shows the real step limit instead of a fixed 32.
- An owner who already has two replies in flight no longer makes everyone else wait for a free model slot: idle capacity goes to the next eligible owner, and a real order or recovery report is served ahead of optional free-time work.
- A shared crew objective now advances a step only from what the worker really produced: a crafting or gathering branch that reports nothing, reports zero or produces a different item blocks instead of passing its quantity on, so a dependent job never starts on an unproven amount. Crafting now reports its real produced count.
- The companion menu's Log tab and the durable log now show when a plan request actually starts and a warning when a slow planner is still waiting well before its deadline, instead of only recording it when an answer finally arrives.

### Added
- `take_items` with `take_all` empties a chest or other container into the companion's bag in one order.
- The companion now tells a changed preference from a current one: when you correct a preference it keeps the old one in history but stops treating it as current, and a statement condensed from chat can never overwrite something you said directly.
- An explicit order for a material that only exists in another dimension (nether quartz, for example) now plans the portal trip first, gathers there and brings the result back; a trip you did not authorize is refused before the companion leaves.
- A separate, cheaper model profile can now answer plain conversation (`agent.chatProfile`), while careful work and planning keep the active profile; without it, everything uses the active profile as before.
- A companion can now ask a nearby teammate what it sees or remembers and use the answer: the teammate grounds its reply in its own observations, and the asker gets the named place as verified-before-use context on its next turn.
- The leader can now commission one shared crew objective with several linked parts from a single order; each part runs on a teammate's normal queue, shared stock is reserved up front, and a dependent part waits for its prerequisite to be verified.
- A companion caught by a lit creeper in a tunnel, stairwell or small room with nowhere to run now seals the passage with two of its carried blocks, waits the blast out behind them, and later breaks and collects its own blocks when the area is calm.

- A clear mining, crafting or building order now already carries the tools it names, so the companion stops spending an extra exchange unlocking a family it could infer; questions, advice, negated and complex orders keep the plain catalogue, and the request never grows past the usual size.
- A long conversation keeps its decisions, promises and open questions through trimming and a restart, so a later "the second one" still points at the right earlier choice.
- A work order you give while the companion's small talk is waiting no longer counts as you liking that topic, and telling it to drop a subject is now recorded as a real refusal.
- Remembered facts are now easier to recall when you ask in a different form — "where are my emeralds?" finds a note about one emerald, and a Russian question in another case still finds the fact.
- A goal the world already proves complete — every checkable criterion holds — now closes on its own when the work finishes, without waiting for the companion to say so, and a partially met or free-form goal stays open.
- Looking at a block now reports its visible mechanism state — a crop's ripeness and age, a door or gate being open, a lever, button, repeater, comparator or lamp being powered, a repeater's delay, a comparator's lock, a hopper's enabled flag and a piston's extension — so the companion can diagnose a farm or redstone contraption instead of guessing.
- A question the companion asks is now tied to what it is waiting for, and a short answer such as "birch" resolves "oak or birch?" while a status update or a bare "yes" leaves it open instead of approving unrelated work.

### Fixed
- With two companions under one owner, the Appearance tab now edits the companion you selected instead of failing to find it, so slim/shape changes on an existing skin apply to the right one.
- After a reload, a restored job that may already have changed the world but whose saved progress cannot be read now asks you to decide instead of blindly running again, so a furnace load or expedition effect cannot be applied twice.
- Stopping an interruptible task that had left water or scaffold blocks now schedules its cleanup instead of dropping it, so those blocks are removed after an owner stop.
- Asking a companion to fell a specific tree that a sibling has already cut now fails at once with a clear "that tree is gone" reason instead of waiting and then giving up.
- A companion no longer asks the planner to plan a goal whose plan is already live on a sibling, so an expensive planner call is no longer spent on a proposal that is then rejected.
- A companion no longer gives up on an item it can already see or remember: a search that confirms a nearby known resource now counts as progress, so the next step gathers it instead of repeating the search.
- A plan step that names an item or block the game does not have (for example a mob name where an item belongs) is now refused when the plan is added instead of queueing and blocking later.
- Approving a plan a sibling companion showed you with "/friendai plan approve" now reaches that companion instead of only the primary, and an expired or unstartable proposal reports its own reason.
- A next-stage plan prepared while the previous stage ran is now accepted when the border just advanced the goal's stage, instead of being discarded as stale and wasting the planner call.
- A planner repair that replaces an unstarted plan is now re-checked against current access and tools, so a proposal drafted before a revoked permission or a removed tool can no longer be installed.
- Clicking Retry on a failed direct task in the Tasks tab no longer risks requeueing an unrelated queued job that happens to share its number.
- Two simultaneous crew orders can no longer be promised the same stock: a full reservation book now refuses a new claim instead of erasing live ones, re-planning a branch no longer doubles its claim, and a long-running shared order keeps its claim alive.
- A job whose plan is due sooner now really runs before an older same-priority job, and queue fairness no longer treats an unknown-tick legacy row as the most urgent.
- When a timed plan expires, every parked step of that plan is now stopped and cleaned up, not only the most recent one, so a body cannot stay stuck holding blocks for a plan that is already over.
- Editing a queued spending step (a trade or purchase) now keeps its recorded owner scope instead of losing it and being refused when it runs, and a forged scope supplied by the model is rejected.
- Dismissing the companion that owns an active goal's plan now releases the goal so it can take a new plan, instead of waiting forever on a companion that is gone.
- With several companions, a companion now recovers its own death drops and only its own, never a sibling's.
- Dismissing a companion mid-build or mid-climb now removes its temporary scaffold, supports and water before it leaves, instead of leaving those blocks behind.
- A build site board whose companion is away no longer pauses or reads materials from a different, loaded sibling.
- Ordering one companion to stop or follow, toggling free time for it, or dismissing it by name now affects only that companion's free time; a sibling's activity keeps running.
- A restored task whose deadline already passed now times out before running another world-changing tick instead of repeating one effect first.
- A broken optional task status hook no longer aborts the companion's whole tick; the task keeps running with a safe placeholder.
- With two companions under one owner and an older goal link that names no companion, only the companion actually holding the goal's plan drives it; before, both could act on the same goal at once.
- A companion no longer hands a teammate, or shares away, an item its own current task or queued plan has set aside, so a gift cannot break the donor's work.
- Cancelling a build from its site board now stops only that build and runs its cleanup, leaving other queued orders untouched and removing the build even when it has not started yet.
- Dismissing or teleporting one companion no longer cancels a sibling's free-time activity or in-flight turn; only the named companion is affected.
- Starting a build while an away companion is selected no longer creates the ghost on a different, loaded sibling; the request is refused instead.
- A companion paused from the menu, or suspended because you logged out, no longer starts a reflex, an automatic errand (fire-fighting, room entry, drop recovery) or an automatic food quest that the runner would then refuse to tick.
- An irreversible action recorded for one goal no longer satisfies another goal's stage at the same place, so a background goal cannot be closed by a sibling's portal or dragon work.
- A resource search now approves its outermost ring even when the ground there is higher or lower than the start, instead of failing at zero viewpoints after the inner ring is covered.
- Pausing a search for the owner and resuming it continues the search instead of failing with "no frontier inside the search radius".
- A target spotted while the companion is already walking home now counts as found instead of ending the search as exhausted.
- The owner-escort radius is applied before the first search leg starts, so a nearby owner is not left with an out-of-range cave or mining leg.
- A companion in a spruce or birch forest no longer plans an oak-only search for planks it needs: gathering any nearby log is now accepted, so stone-tool orders stop failing where oaks do not grow.
- A save that contains one corrupt goal or build site no longer drops every active goal on reload; only the damaged entry is skipped.
- A build ordered at the world origin is now treated as a real place, so its completion is proved there like any other site.
- A companion no longer tries to sleep or place a bed in the End, where a bed explodes.
- Enabling a skill that its own server definition keeps disabled no longer silently records a permanent local disable.
- A plan patch or planner repair computed before a plan's priority changed is now rejected as stale instead of overwriting the newer ordering.
- A saved multi-step plan that used a non-draftable step (such as waiting in place) now resumes after a reload instead of being dropped.
- One damaged saved retry record no longer discards a whole queue on reload; only that record is skipped while the rest loads.
- Cooking raw food now survives a reload: a waiting batch resumes where it left off instead of asking you to decide or losing the batch.
- A shared crew objective with a malformed or unknown branch dependency is refused cleanly instead of creating a branch that waits forever.
- The companion menu's Pause/Resume for a plan now targets the plan that is actually running (or waiting on you) instead of the lowest-numbered idle one, and the "Open request" button no longer disappears after resizing the window.
- Cancelling a routine whose companion is currently unloaded no longer leaves its queued plan to run after a reload; the plan is cancelled as soon as that companion returns.
- Cancelling a queued step now says whether the id was real, already finished, or a step of a larger plan that was cancelled with it, instead of reporting "queue updated" for anything.
- When an urgent action cannot even start, the companion now tells the model it failed instead of claiming the work is under way.
- A more urgent safety need now interrupts an ongoing eat or shelter activity, and a stage whose proof is a composite condition now verifies and closes a goal as it should.
- A stage proved by an irreversible event now advances on the task that committed it instead of staying stuck until the plan ends.
- With two companions under one owner, a failure of one companion's plan is now charged to that companion's own goal, and its planner gets its own goal and its own free-time activity instead of a sibling's.
- Queueing a conditional plan is now judged against the queue's own clock and distance, so a "time elapsed" or "distance travelled" branch is no longer refused or accepted for the wrong reason.
- A hungry companion whose free-time meal was ordered as a batch is now offered the documented food fallback instead of being refused outright.
- A malformed saved plan now loads without its broken plan while the rest of the queue resumes, instead of one bad cursor replayed-throwing every tick or discarding the whole queue.
- A corrected planner reply is no longer sent back with a secret the model repeated, and a slow corrective send is now visible in the log before the deadline.
- Stopping or dismissing one companion now ends only its own free-time activity; a sibling's keeps running instead of silently ending with it.
- A known free-time failure (full storage, no food, a needed block, a protected place) is now delivered to you on your return instead of only being written to the log.

- A blocked step that is nine items short of ten now asks the companion to gather one, not ten, so a repeated automatic repair no longer gathers far more than the step needs.
- A free-time job deferred until a goal is met keeps that goal's record available, so the wait no longer gets stuck once old goals are trimmed.
- A blocked plan's remaining-step count now shows the pending work for an ordinary plan instead of counting steps it already finished.
- A long away report keeps its translated line instead of storing a cut-off fragment that could show raw markup to the owner.
- A companion carrying only beetroot seeds no longer starts a wheat farm it cannot sow: the farm pass asks for the seed actually in its bag.
- A companion no longer starts a shelter it cannot finish from a mixed bag of plank types: only a single plank family reaching the full amount counts, and the gather step covers what that family is short.
- A companion that carries a water bucket but cannot use it on the ground below now drinks a slow-falling potion instead of taking the full fall damage.
- A composter that has no room in the bag for the bone meal is no longer fed the seventh item for nothing; the companion stops and says why.
- A crafting batch now counts the containers a recipe hands back — the buckets from a cake — so it no longer gathers an extra set of buckets for the next craft.
- An ice-based cobblestone generator now counts its buckets correctly instead of pretending a water bucket was poured.
- A companion now escapes lava, drowning or a pit by the nearest safe cell rather than the first direction that has one, so it takes the shorter way out.
- One freshly crafted pickaxe now covers several mining steps of a single job, so an ore-and-coal order no longer tries to craft a second pickaxe or reports missing materials it has.
- A farm plan no longer splits a harvest from its replant at the step limit, and its seed shortage now counts only the cells it will really work.
- An oversized or malformed structure blueprint now fails immediately with a clear reason instead of filling memory or crashing the build; wrong field types such as a non-boolean "hollow" or a fractional coordinate are reported as errors.
- A plan's replan budget is no longer wiped for every plan when many planless jobs run at once, so a job that exhausted its retries cannot silently regain them.
- A farm scan no longer looks for an empty chest space on every pass, a fact nothing used.
- A standing request from you ("never spend diamonds on tools") is now in the companion's prompt for every later order, even one about something else, until you withdraw it with forget.
- Automatic conversation memory no longer turns one companion's remark or a guest's line into a fact about you, and two companions talking to you at once keep separate memories.
- A companion now escapes lava, drowning or a collapsing air supply from any direction, not just the east, and even while it is fighting, eating or working; riding a mount or your own pause still stops it.
- A companion no longer launches a doomed hunt on an animal it is not allowed to kill (a villager, your own pet, a named mob): those animals are no longer counted as a place to get meat or leather.
- When the planner returns a plan that fails validation, the companion now retries once with the exact error instead of discarding the request outright; a truncated answer or a plan that names a real blocker is still not retried.
- A companion gathering a resource now prefers a confirmed, reachable site a little farther away over several stale nearest ones instead of ignoring it by distance alone.
- Opening the companion menu no longer uses up the "what changed since last look" summary, so the next conversation with the companion still reports the change.
- A companion working toward a goal now always sees the goal's own items in its inventory line, including a rare one that ten bulk stacks would otherwise push out and a missing one shown as zero.
- A companion now picks up a reachable pile of the item it needs from the ground before cutting, mining or crafting a fresh one, and stops planning for it if the pile is gone or taken.
- Automatic memory now survives a short session across a reconnect instead of losing the conversation, retries a failed extraction a bounded number of times, and never recreates material you deleted from the transcript.
- A companion now judges how long getting an item will really take — the walk there and back, how fast its current tool breaks the block, whether that tool is nearly worn out, and whether it needs fuel or a crafting table — so it stops choosing a distant or expensive source when a nearer or softer one is faster.
- Stopping, correcting or logging out during a plan request now records its cancellation right away, so the log no longer shows a request that appears to be waiting forever.
- A companion no longer refuses a corrected order because a different or unchanged request failed earlier: a look, an inventory check or another read-only answer no longer reopens a failed action, while a real change still lets it try again.
- When a companion's first fix fails, it now tries the other fix it was given instead of treating its first suggestion as already attempted, and a changed problem lets an earlier remedy be tried again.

## [0.361.0] - 2026-12-20

### Added

- The operating-system voice path is now a selectable offline speech provider on Windows and macOS, with language-matched system voices, a one-time hint when none matches, and fallback to an installed same-language Piper voice.
- Settings now offer a first-run Quick Start group with verified links, validated keybind export/import with rollback and no secrets, and a base-URL change confirmation that names only the new host.
- Each dialogue profile can set a reasoning effort (off, low, medium, high) that maps only to known provider fields, falls back once when a provider rejects the field, and retries an empty or truncated reply once with a bounded larger budget.
- An opt-in local control-intent mode runs short addressed stop, follow, stay, come, sleep and where orders without a model request while leaving negated, multi-clause, guest and open lines to the model.
- Companions can browse a build catalogue, place a bounded ghost preview, confirm it to start a real build, and use an in-world site board and material chest that pause, resume or cancel the build and keep only relevant materials.
- Boats can be launched from carried stock or nearby, rowed along water routes with vanilla controls, used as a passenger with the owner at the helm, retrieved after docking, and resumed after a reload.
- A cobblestone generator order builds the compact channel, walls, water and lava layout with real buckets or ice, collects real cobblestone, returns empty buckets and reconstructs interrupted work without duplicates.
- Companions eat safe carried food on their own when hungry or injured, rescue themselves from lava, water, pits, columns and ledges, and may join the owner's night sleep using an existing, carried or crafted bed and clean up the bed they placed.
- Room entry closes only doors the companion opened, keeps threats inside separate from outside, and exits on owner leave or new orders; small chores cover sapling replanting, composters, buckets, eggs and own-log stripping; a narrow lava or fire gap can be bridged with carried solid blocks before stepping.
- Companions can sort nearby chests into seven item groups with partial-stack merging, bring more of the item in the owner's hand, and request a missing item from the owner through a real handover.
- Companions can bond with one pet per cat, dog and parrot and with one horse, using real bait and saddles, remembering location and state, accepting pet orders, and following the owner on horseback with safe dismount fallbacks.
- Owner death places are recorded and can be listed, forgotten or guided to through a recovery view; shared cave descents can be followed back to the surface; local terrain readings answer biome, water, cave and slope questions, and remembered cave or ore sightings can be guided to with clear outcomes.
- Campfire evenings now offer `/sit` and a bounded music library with positional playback; a user-editable joke bank supplies quiet-moment stories; consent-gated chore offers ask before starting work; and companion traits and own conversation topics adapt from conversation and persist.
- Conversation memory extraction updates bounded traits and safe own topics, and the opt-in OpenRouter microphone option reuses the active dialogue profile key and discloses its destination.

## [0.360.2] - 2026-12-20

### Fixed

- Choosing the opt-in OpenRouter microphone option now reuses the active dialogue profile's key, shows where the audio is sent, and refuses an incompatible dialogue profile before recording.
- Foundation orders now clear natural cover above the target surface too, and a large site is surveyed across ticks instead of freezing the server tick.
- Minecarts now coast on vanilla rails after a push instead of having their motion overwritten every tick, and arrival also checks the vertical position.

## [0.360.1] - 2026-12-20

### Fixed

- Companion facts and bonds saved for an online owner are no longer lost when many other owners' memory books were loaded.
- The new cloud speech providers now work in voice settings instead of failing with a generic error, and paid providers no longer show as local.
- Clearing the transcript while a reply is running no longer sends the cleared exchange to the model or erases the next turn.
- After a reload the companion restores the right companion's session, retries the row you picked, and stops restored work when you teleport or cancel a build site.
- Boating docks at the bank cell and dismounts on stop; foundation orders clear grass, flowers and snow on the site, check water above a matching surface, and resume after a reload.
- Chest sorting no longer hangs on a full chest, open-water routes without a bank are refused, and cobblestone generator and replanting rules no longer name blocks that do not exist.
- Transcript, memory, place and placement saves now respect their per-flush size bound and long player names no longer push a transcript past its file limit.
- The Russian capability map loads again, and all READMEs show the current configuration schema versions.

### Changed
- A resource order whose first local sweep finds nothing now widens the rest of the search to an expedition on its own when you asked for it and the server allows it, instead of giving up on ground it never covered.
- The companion now starts speaking ordinary small talk while its answer is still arriving, instead of waiting for the whole reply; work orders and questions still wait so nothing is spoken before it is confirmed.

- Idle servers no longer copy debug viewer lists, scan siblings for block claims, or parse the build site file every tick when no menu or board is active.
- Debug logs and task histories are released when an owner leaves, and an idle own debug view is no longer kept forever.
- Log summaries count cancelled and unknown task endings separately from failed tasks.

## [0.360.0] - 2026-12-20

### Added

- Speech now has ElevenLabs speech-to-text, Inworld STT and TTS presets and an opt-in microphone fallback that reuses the configured OpenRouter-compatible dialogue key only when explicitly enabled, with header-only keys, a clear audio-destination disclosure and no automatic paid retries.
- Boating now follows a bounded water-surface route with launch and dock cells beside land and drives the boat through real forward input and paddle controls instead of moving the hull directly; a landlocked target returns a clear no-water-route refusal.
- An opt-in conversation memory pass can now condense recent ordinary chat into validated long-term facts in the Memory tab, with sensitive keys masked and secrets, URLs and coordinates rejected; turning memory off stops it and failed requests keep the pending lines for a retry.
- Ask the companion to prepare a flat dirt or cobblestone foundation (2-35 blocks per side); it clears natural cover, grades shallow dips, places the top layer over small holes or water, gathers missing material or says what is missing, and refuses steep drops, water above, foreign blocks and protected places.
- Trading menu previews, the piglin barter warning and trading failure notices now appear in your language, and a failed trading action no longer exposes technical error text in chat.
- An idle Skills tab no longer rebuilds and resends its view when nothing changed, received menu views copy their payload less on the way to the client, and installing a local speech model no longer ties up shared background workers.
- A deeply nested malformed protocol view is now rejected as an invalid field instead of crashing the client, and refusing a companion dismissal leaves the owner's free time running.
- Opening the Memory or Places tab right after another menu click no longer leaves it blank, and a refused menu snapshot no longer hides log lines that were never delivered.
- A stopped companion reply is now logged as cancelled instead of completed, a stalled local voice download now fails after a timeout and can be retried, and saving unrelated settings no longer cuts off speech, drops a queued voice line or cancels a synthesis in progress.
- Releasing the push-to-talk key no longer stalls the game while a recording is converted and prepared for speech recognition, and the settings test recording now reports an unavailable or silent microphone cleanly instead of sending an empty clip.
- Push-to-talk keeps working after a disconnect with a release pending, a failing wake-word detector waits before retrying instead of reopening the microphone every tick, a full voice queue shows its refusal visibly, and wake-word utterances no longer repeat their first sound.
- The server tick now does less work for idle queues and queue edits by avoiding job and plan copies and repeated argument serialization, and a task restored after a reload reports its progress ticks consistently in diagnostics.
- A queued plan whose task factory is missing now stays visibly waiting for your decision instead of letting the idle follow start over it, and a multi-step plan reports its active step's progress and timeout so a stalled step is noticed.
- A task that was paused while another task ran is no longer falsely flagged as stalled when it resumes, and when more than eight tasks try to wait their turn the oldest is properly stopped and queued again instead of staying running forever.
- A block-count check interrupted by an unloaded chunk no longer counts the same block once per survey pass, so a guard that needs two matching blocks is no longer satisfied by one block seen twice.
- Streamed companion replies now coalesce incoming text fragments into one server update per sentence and reuse compiled tool-name patterns, reducing server load during long replies.
- A stream that fails before its first word now gives its fallback request the same remaining time budget instead of starting a fresh timeout, rate-limit responses asking for a Retry-After longer than the remaining budget stop immediately instead of retrying, and the planner's built-in timeout default now matches the server setting.
- Malformed JSON arguments for request_tools or request_plan and non-string streamed tool arguments now become error tool results instead of running empty or default calls, blank streamed call ids are refused the same way as non-streamed ones, and a Gemini safety or prompt block now fails as a provider error instead of ending the turn silently.
- A completed streamed reply whose tail the reply guard rewrote is now logged as a guard outcome rather than a stream interruption, so no cut-off notice appears after a reply that arrived in full, while a real transport abort still reports its stream error.
- A complete streamed reply that ends in a number or coordinates is now spoken once instead of staying silent, and multi-line or multi-space replies no longer repeat sentences that were already spoken.
- Searching the durable logs now returns the newest matching records even when a file holds more matches than one page and walks older pages correctly; at the normal log level prompt, player and tool-result text no longer reaches the companion menu log; log digests read within a bounded tail, and failed diagnostic bundles remove their temporary folder while stale ones are pruned.
- A long-running server now keeps only a bounded set of recently used saved books in memory and reloads idle clean ones on demand, while saved owner files and their backups are flushed to disk before replacement so a crash is less likely to leave a half-written record.
- Compacting memory now merges facts that differ only in punctuation or spacing, and expired observations or inferred preferences are safely dropped when a book nears its limit, while promises and facts the owner gave are kept unless the owner explicitly asks for compaction.
- Conversation transcripts and the other saved owner books are now written as compact JSON sized against the worst-case escaped text, so a transcript at the configured maximum no longer hits the file-size limit and stops saving, and a file pruned of expired lines on load is rewritten on the next save without waiting for a new message.
- A long tool-using turn that receives a mid-turn failure update keeps your original order and its earlier tool history instead of losing them while the turn is still running.
- A full memory book in the prompt is now trimmed row by row within its character limit and ranks below the working rules and speaker line, while automatic goal reminders and free-time turns retrieve relevant facts from their goal and event text instead of reporting that nothing is relevant.
- A trusted player's prompt now shows only the world facts and their own facts, matching what retrieval and the memory overview already allowed, and older remembered facts are masked consistently in the continuation hint and the memory menu tab.
- A companion now keeps a compact running summary of earlier exchanges and sizes both its live history and the restored conversation from the model's context window, so long-context models keep more of the conversation while a reload or death no longer cuts it to a few lines; a public reply after a private whisper still restores the public exchange.
- Requests now size their token budget from the provider's real model family even for vendor-namespaced model ids, accept a per-profile context-window override in the server settings, count message framing and JSON punctuation conservatively, and the too-large refusal states the real token total against the limit.
- Rotating or changing a model API key in a live server config now keeps the replaced key masked for a short grace period, so records queued before the save never write the old key into the server logs.
- Clearing the transcript now forgets the live conversation and any pending clarification question of every companion belonging to the owner, not only the first one, so a companion no longer quotes deleted messages or treats a short reply as an answer to a cleared question.
- Clearing the transcript while a reply or tool call is still running no longer wipes the turn in progress: the live conversation resets once that turn settles, so the next request keeps a valid history.
- Owner knowledge, place and memory files written by a newer or older build now load as empty read-only records instead of crashing a server tick or owner join; the original file stays untouched, and a place file missing its version is backed up as corrupt.
- A companion no longer stands idle at the end of a goal plan or free-time shift while the planner thinks: the next plan or deterministic reflex is prepared in the background and starts on the boundary tick, while a changed order, goal, trust, pause, stop or queue drops it silently.
- The leader now hands out one teammate's part per step, and visible queued work starts only after the companion's chat and voice line announcing it, so crews no longer scatter before their orders are heard.
- The companion now replies to your order before a long plan draft finishes, and reports the started plan once it is ready instead of holding your reply behind the planner.
- Your message now takes priority over a companion's running automatic event turn such as a goal reminder: the companion answers you right away instead of finishing the background turn first, while a failure it was about to handle is still kept for its next reply.
- When a goal stays open because a teammate's task is blocked, the periodic goal reminder now names the teammate and item and gives the companion the team and inventory tools it needs to check in a single call.
- Bracketed pseudo tool calls a companion typed such as `[call team_status]` or `[tool team_status]` are now stripped from its replies instead of appearing in chat or speech, while ordinary bracketed text stays.
- Companion acknowledgements, blockers, error explanations, free-time and routine reports, team notices and social lines are now written live by the model from grounded facts; when no model answer is possible the companion stays silent and the details stay in the logs and companion menu instead of posting fixed lines.
- Companion reactions to greetings and thanks now match whole words only, so "hi!" counts as a greeting while "they", "studied", "завтрак" and "долго" no longer trigger the wrong reaction; remembered disliked manners show their real age, and the seventh recent happening is announced instead of being skipped.
- Accidental owner hits during a mob fight or within 30 seconds now leave the companion's bond alone, repeated owner hits respect the daily limit, and bonds and teammate trust now decay one point per idle game day even when no new deed happens.
- Google Cloud Text-to-Speech now speaks in the configured language, or the game language when left on auto, instead of always using English, and companion voices no longer rotate into other languages; reply sentences are prepared ahead and played back-to-back without a pause between them.
- Large save files are encoded in the background instead of on the server tick, and the tick-cost log names the slowest stage with its max, median and p95 timings.
- In the companion menu's Log tab and exported logs, each companion's free-time planning attempt now appears under that companion's own session instead of the leader's, so its planner records stay together with its shift.
- Goal plans that work in bounded stages are now admitted when a goal includes building: an earlier crafting or delivery stage no longer has to include the final building step, while a stage or unstaged plan that claims the building still requires it; refusal messages now name the missing building step instead of a blank item and a delivery hint.
- The free-time home-building fallback now queues its building material in schema-valid steps and finishes gathering what is still missing, so a companion with no home no longer starts and immediately fails a shelter shift; when the plan queue refuses a free-time plan, the shift record now shows the queue's refusal reason.
- Idle companions do less repeated background work: nearby experience is still collected and a bed is still found at night, while perception refreshes and nightly bed searches reuse bounded results instead of rescanning every time.
- The companion microphone badge now moves to the companion whose reply is actually playing instead of staying lit on the earlier speaker, and a centred reply keeps playing when the companion dies, unloads or leaves tracking range; the READMEs and manual checklist now state the 64-block default hearing radius.
- Companion replies hide coordinates again unless you asked where something is, keep a changed item or count from being silenced as a repeat, remember a quoted Chinese question for your short follow-up, and no longer record replies you could not hear while away as delivered.
- Turning memory off no longer drops your chosen companion tone, its bond and mood, or your recent shared history from its replies, and a companion asked to stop routine chatter no longer repeats the stuck-goal message.
- Several companions can now build one structure together: giving teammates the same structure and site with different parts makes them share the work cell by cell, wait for the parts that provide their faces and stay out of each other's claims.
- When you throw an item to your companion, it no longer keeps retrying an unreachable drop or walking back to a full bag, and a failed pickup no longer makes it look displeased; the drop waits for a short pause and is tried again once there is room or the stack changes.
- Building now chooses a nearby clear site when the spot in front of the owner is blocked, keeps the same site and options across retries and reloads, and can drop an unfinished build with `abandon=true`.
- Houses and fences pick their wood from the biome and nearby trees (`"wood":"auto"` or omitted walls), so a snowy build uses spruce instead of oak; previews report the chosen palette and the materials actually carried, and free-time shelters use any carried planks family.
- Build sites now clear snow, ice, plants and terrain inside the room, wait out players or mobs passing through instead of failing, never take apart an older building, and leave a site claimed by another companion to it.
- Idle gestures now actually play small nods and head shakes when enabled, and a companion following you idles with a calm face instead of looking focused.
- Companions now fight like a skilled player: they move and strafe between swings, back out when outnumbered, kite with a bow and while healing, raise a shield for draws and creeper blasts, eat a golden apple or drink a healing potion while out of reach, choose Smite against the undead or an axe against a shielded target, and keep ordinary combat scans off the per-tick path.
- The server tick-cost log now reports the real slowest tick duration instead of the system uptime.
- Voice commands no longer pass recognizer special tokens such as `<unk>` to the companion or its chat echo; the spoken line is cleaned before it is shown or sent.
- Replies that leaked DeepSeek DSML or fullwidth-pipe tool-call markup are now filtered out instead of being shown or spoken to the owner, and the raw markup no longer stays in the companion's conversation history.
- Routine successful navigation routes are no longer written to the normal-level log, so a mostly idle session keeps a much smaller durable log; failed, partial and replanned routes still record their decision, and route decisions keep their reason.
- Companions now judge their worn armor by the material of each piece instead of total armor points, so a gold, chainmail or mixed set no longer counts as an iron or diamond set when planning armor upgrades.
- The leader now sees which teammates are idle nearby and, when you give it a multi-item order to obtain and hand to you, divides the owner shares between those companions while keeping its own and retained share; the work appears in the normal team plan and delivered items count for your order.
- The companion's perception now lists nearby dropped items by name and total count with the nearest distance, relative direction and whether pickup delay is still active instead of showing only a generic item count.
- Free time keeps working across a crew: a companion's own stop no longer turns it off for everyone, each companion has its own hourly director budget and quiet spell, and an active goal only holds the companion running its plan. Fallback work now gathers dirt to climb a tree before felling it, and gathers missing building or chest materials before building or placing them.
- The companion's equipment line now shows remaining durability as a percent and points for damaged tools and armor and names their enchantments, while plain gear stays as short as before.
- The companion's perception now shows food saturation and whether it can regenerate health (regenerating, saturated, can regenerate, needs food, or natural regeneration off), so it can tell when eating has built up a reserve.
- The companion's perception now names biomes by their full id and adds simple climate and terrain traits such as temperate, rainy and forest, matching the ids guards and searches already use.
- The companion's perception now says the time of day - morning, noon, afternoon, dusk, night, midnight or dawn - and how many minutes remain until the next sunset or sunrise, and dimensions without a day cycle are named instead of reading as permanent night.
- The companion's perception now states which compass direction it is facing, so it can relate what it sees to the way it is looking.
- Companions now clear the cell under a pillar before jumping: another companion is asked to step aside, an animal or other mob is gently pushed clear, and when a body cannot be moved the route is planned around that column instead of trying the same jump forever.
- Failed task finishes are now recorded as errors with their outcome, so session summaries and incident reports count real failures instead of showing none.
- Team outcome records name the measured item, so a multi-item assignment is distinguishable instead of reading as four duplicate records.
- Session headers carry the configured logging level name, respawned bodies group under one companion in digests, and repeated outcome checks are compacted in incident reports.
- A mining job that waits for a specific drop keeps mining past the first block and reports a shortfall only when the search is exhausted; one nearby block no longer ends the job or makes all-nearby report success.
- Mining stops retrying a block that supports the companion or failed the walk after a couple of attempts and moves to the remaining candidates, so a stuck refusal no longer loops for the full timeout or fills the log with repeated notes.
- A remembered resource site that a visit confirms is present is no longer visited over and over until the 40-step limit; the companion either turns it into a real gathering step or stops with a concrete blocker.
- Searching for wheat seeds now resolves its grass, fern and crop sources as a surface plant search, and surface plants are recognised as surface sources when obtaining materials.
- A build that is still gathering missing materials is no longer stopped as stalled, and if gathering changes the ground under the site the companion refuses the changed site once and says to choose another place instead of trying to place blocks in the gap.
- Companions now step aside or back out of a passage for a sibling that needs to pass, route around a standing sibling when a detour is cheaper, and wait briefly for a companion standing in the next cell instead of stalling and re-planning in a loop.
- In survival, companions now plug water or lava above or beside a block they are about to mine with a carried building block, then take the block safely; when they carry nothing that can seal it, they refuse and name the fluid instead of flooding or burning the opening. `excavate` keeps its strict fluid refusal unless liquids are allowed.
- The new `survey_underground` tool gives the companion a compact read of its surroundings: depth, facing, light, health, hunger and the nearest visible ores, lava and water by relative direction, never a hidden block.
- Long mining approaches that tunnel before reaching the ore now count as progress, so the companion is not stopped as stalled while it digs the way in.
- Companions now reserve the tree, block or farm cell they are working on, so a crew spreads across separate targets instead of swinging at the same tree or block; when every nearby target is claimed, a companion waits briefly instead of taking a sibling's target.
- Diagnostics now group repeated blockers into one bounded incident, capture failure and stall bundles automatically through a per-runtime gate, record per-companion effectiveness windows with partial flushes, attribute model requests by purpose/provider/model and tokens, and fingerprint effective runtime settings.
- The Log tab now filters by companion, severity, event and text, shows each row's event, body, plan, task and parent, jumps to an available parent or marks it missing, and copies the filtered metadata; older clients still decode the same rows.
- Session comparison now produces a deterministic report with confounders, unknown values and normalized rates, and the capability-map guide lists the new farm, End city and scouting tools.
- The companion can establish a new food farm from unprepared ground by obtaining seeds and a hoe, tilling a viable irrigated plot and planting real crops, with a concrete blocker when no source or plot exists.
- The companion can explore a verified End city or ship, use a nearby End gateway to reach the outer islands, retrieve requested loot from real containers and return safely.
- A player turn that spends its tool budget on part of a multi-part order now keeps one bounded continuation of the unissued branches instead of silently dropping them.
- Team orders now forward non-divisible authenticated owner requests to the coordinator, trace each objective, assignment, handoff and outcome as bounded typed records, keep their plan view across reload, and refuse blind replay of persistent site blockers during recovery.
- A retreat keeps its hold until the companion reaches a genuinely supported, threat-free refuge; a blocked route or depleted state stays visibly blocked instead of restarting the same dangerous stage.
- Cold drop-index construction is now primed in bounded server-tick slices, and routine verified terminal and learning turns carry only the tools they can use.
- Crews can now request an exact carried item from a named teammate through the normal drop-and-pickup handoff, share one prerequisite-linked objective across complementary workers, report the next unmet base milestone from real facilities, and spread scouting tasks over distinct sectors.
- Legacy `/friendai summon` no longer creates an empty duplicate while your living companion is only unloaded; it says the companion is not loaded and keeps the original body, its items and its identity for when it returns.
- Navigation now reports structured route telemetry: attempt count, replan count, search outcome, measured horizontal distance travelled, remaining route distance, nodes, cost and partial flag, both in task decisions and the movement debug overlay.
- Friendai now records bounded synchronous stage timings for its server pipeline every reporting window, with count, total, maximum and p95 per subsystem and explicit separation from asynchronous waits and world pauses.
- Shared route and planning budgets now expose saturation, minimum-grant, exhaustion and actual-use counters with real search-time reporting, and client speech logs carry measured queue wait, engine load, synthesis and playback timing by backend and companion.
- Free time now records each companion body’s waiting intervals with the concrete reason, elapsed duration and release cause, including bounded samples during long waits, without speaking or flooding chat.
- Session digests now open with a compact overview of participating companions, verified successes, failed terminals, repeated blockers and unfinished activations, and diagnostic bundles carry a stable redacted fingerprint of the effective versions, profile and settings.
- Owner pickup evidence now follows the actual delivered drop: picking up unrelated matching stock or a bystander grabbing the item no longer proves receipt, and a confirmed partial pickup credits exactly the quantity the owner took.
- The log now records plan admission, plan step, plan finish, queue add and queue activation events, and nested acquisition spans carry the child task’s measured result and the parent’s verified-or-unchanged verdict instead of a generic success marker.
- Durable logs now carry boot and source identity through searches, digests and incident reports, so equal sequence numbers from different game restarts cannot be mixed; diagnostic exports include every roster member with unloaded bodies labeled and the shared team plan, keep the newest records within the excerpt budget, and report scanned versus written counts.
- Site clearance now treats natural grass, podzol, mycelium and mud as natural ground, so an ordinary house can be built on a grassy plot; explicit `clear_site=false` and player structures are still respected.
- Builder, harvesting, fishing and other nested tasks now pass real measured progress and waits up to their parent, following crews keep a stable formation spot through small owner turns, and emailed-style transliterated teammate openings are normalized once instead of repeating the name.
- Worker assignment acknowledgements now reflect the real job state: a task that already failed, finished or was stopped no longer gets an unconditional "I'll take it" line, and client log records receive unique increasing sequence numbers.
- Teammate message length limits are published in tool schemas and count Unicode characters consistently, while crop names such as "wheat" resolve to the matching seed item.
- The Appearance tab now keeps a custom skin when you switch it between wide and slim arms: change the shape even after reopening the menu, and the server confirms the model on your selected companion while the same image stays in place.
- A healthy companion now steps in when a hostile mob attacks a wounded same-owner teammate nearby, while the hurt companion retreats to safety instead of everyone rushing the same enemy; peaceful or self-only combat settings start no team fight.
- A travelling crew now keeps distinct formation slots instead of piling onto the same spot: followers fan out with spacing on open ground, line up single-file in narrow passages and stairs, step around unsupported or occupied spots, and wait briefly for a lagging teammate before continuing and reporting separation.
- Companions now build flexible specializations from real verified work: productive mining, felling, building, farming, crafting, hauling, combat or scouting gradually earns a bounded preference for that kind of assignment, failures and empty successes earn nothing, equipment and health always come first, and the experience persists per companion across rename and reload.
- Teammates now see bounded, fresh work context about each other: the public team job and hold blocker of a nearby sibling and their own role and remaining work in an active crew plan, while stale observations and private orders or dialogue stay out of the prompt.
- When a leader hands work to a teammate, the teammate now checks its own readiness first: a paused, stopped, busy or under-equipped companion declines with the concrete reason before anything is queued, so the leader can pick or prepare a suitable sibling and an accepted job still lands exactly once.
- A crew order that asks for more work than fits the first split no longer drops the rest: when a worker becomes free the next outstanding share is handed out automatically, and any target nobody can take stays visibly counted as remaining instead of disappearing from the report.
- Team orders now match work to the most suitable available companion: a worker carrying the right pickaxe or axe, healthy and well fed, with the lightest load, is chosen first, injured or overloaded bodies are deprioritized, and each companion's readiness comes from its own inventory and condition.
- When a teammate's delegated task fails or finishes only part of its share, the crew now gives the unfinished remainder one bounded second chance on an eligible free sibling (or the same worker when nobody else can take it), adds verified progress without counting work twice, and otherwise keeps the exact blocker visible in the team status.
- Free time now runs on every released companion independently: starting it on one sibling no longer leaves the others idle, each companion keeps its own shift, activity choice, planner request and plan ownership, siblings refuse duplicate work, and stop, resume and reload preserve each body's own shift.
- Teammates can now hold a short natural back-and-forth conversation with bounded continuity: a reply may ask one clarification question and see the earlier lines of that exchange, a runaway conversation stops at its turn limit, and an owner line or stop interrupts it safely.
- Newly generated companions now start with distinct, subtle temperaments and develop them individually from their own interactions, in both normal and crew conversation; siblings no longer share one drift, and the manner survives rename, respawn and old saves without setup.
- Companions now build individual working relationships with each teammate from real shared deeds such as a confirmed handoff or a verified team task, so their tone becomes a little more familiar with that teammate over time without affecting permissions, safety or work; each event counts once and survives a rename or reload.
- Teammate conversations now draw on work the crew really finished together and goals the world confirmed, so companions can mention a completed shared job or discovery without inventing an unfinished plan or repeating the same story.
- Two idle companions can now have a short local conversation while a third keeps working, during a free-time lull, or while you are away when offline autonomy is allowed; hungry, hurt, busy or threatened companions stay out of it and the social switches still bound it.
- Companions now take turns starting unprompted conversations and rotate between nearby available teammates, so one close pair no longer dominates and a third idle companion also gets a chance to join within the same owner-wide pace.
- A companion that a teammate speaks to now briefly turns toward the speaker when idle, so the owner can see who is listening, while a working or threatened companion keeps its task and bystanders do not react.
- Each companion now gets its own stable automatic voice variation, so several companions talking nearby sound like different speakers after creation, rename, respawn and reload. It keeps the language, provider and credentials you configured and works even with a single local voice model.
- An owner can now approve an End expedition from outside the End: the companion fights and defeats the real Ender Dragon with no player present in the End and returns through the opened exit portal; stopping the task, dying, an owner logout or a world shutdown revokes its temporary fight presence.
- Companion descriptions now hold up to 2,048 characters, and the six character presets are full personalities that give companions distinct voices, habits and reactions in play.
- A newly created companion starts with a random character preset, preferring one no other companion of yours uses yet.
- Each companion now keeps its own description, so siblings under the same owner can have different personalities.
- The companion can now fight the live Ender Dragon in the End: it destroys the healing crystals first, breaks cage bars in its way, uses a real bow and melee attacks, and reports victory only after the fight settles and the exit portal opens.
- The leader of your companion crew now has a star before its name above its head, so you can tell at a glance which companion leads.
- A plan shown for approval now carries a short preview generated from the validated proposal: the chosen build site, parts included or excluded, the source chest and item counts, so the owner can review or correct one detail before work starts.
- The companion can explore a found ocean monument: it reaches the remembered place, dives with water breathing, brings back a requested item from its containers and returns to a safe exit, retreating when air, health or the way back runs out.
- The companion can travel through an active End portal to the End and return through the exit portal; it remembers both portal sides, reports the exact place it arrived at and refuses plainly when no active portal or exit exists.
- Operators can turn on an **Action overlay** in the companion menu: above each companion it shows what it is doing, why it is waiting and what it is thinking, so a long pause has a visible reason.
- The companion menu now says what a long wait is waiting for: preparing a plan, or waiting for the model's reply. Local work still shows as thinking, and a companion with nothing to do shows no wait at all.
- Long orders are now planned in bounded stages: the planner works on one stage at a time, names the world condition that proves it done, and moves on to the next stage only after that condition is true. If something it needs is missing, it says so and stops instead of guessing; a stopped order also stops the next stage from being planned.

### Changed

- The companion's skill menu now answers a burst of rejected actions with a small notice instead of rebuilding the whole catalogue each time, so rapid clicks stay responsive.
- A retired companion's personal traits and work experience are released with the roster slot, while its identity protection and all live sibling data remain intact.
- Custom skin loading is now bounded for large groups: textures, pending requests and broken images rotate fairly and retry with growing delays instead of piling up requests.
- Free-time choices, cooldowns, owner return and movement transitions are tracked per companion body, so one sibling no longer clears or blocks another's state.
- Routines now stay bound to the body and plan that started them, replan requests and world notices go to the owning companion, and goal evidence remains while any sibling still references it.
- Trade menu actions now stay bound to the selected companion and its open query, so switching tabs or selection cannot act on a different body.
- Memory retrieval also searches relevant newer facts after the small vector index is full, without dropping older matches.
- Pushing to talk now processes releases in order even when recognition finishes later, and ignores stale captures after a disconnect or settings change.
- Closed piglin barter, dismissed companions, dropped or thrown items, fishing, hunting, gliding and milking now use checked physical outcomes and restore what the world refused.
- Configuration files from a newer mod version are kept read-only in the settings screen, and client log masking updates when speech credentials change.
- The Memory tab's Description page now picks a character preset from one dropdown instead of six buttons, keeping the page compact; the list works with the mouse, wheel, arrow keys, Enter and Escape.
- The companion can now make player-style melee attacks through its fake-player hands, so vanilla Player-only damage rules such as the dragon hurt filter are satisfied when the companion fights such a target.
- Order admission now falls back to the typed item, site and dimension criteria the model recorded when the owner line is outside the English word lists, so translated and paraphrased orders receive the same quantity, material and location checks.
- Owner-level settings now apply to every loaded companion of the owner: toggling Companion outline or creative mode updates all siblings, and creative mode can be changed while any sibling is selected.
- Coordinates in companion replies are no longer filtered by English or Russian question phrases: the model decides when a reply needs them, so translated and paraphrased location questions work the same way.
- The companion can now recover dropped items across dimensions: it travels through a real portal back to the death site, resumes the recovery after the body replacement, and reports a specific blocker and stops retrying when no usable portal route exists.
- Instruction guidance is now selected only from declared turn context or an explicit skill choice, never from trigger words in a message; a free-form wish with no planner answer now ends with an honest refusal instead of guessing a template from its wording.
- When the owner revises a partly delivered request or switches the material, the companion now credits only what was actually handed over for that exact item and keeps the outstanding count rather than repeating accepted deliveries.
- An objective whose completion is a one-time expedition result, such as an activated portal or a defeated dragon, is now kept as durable typed evidence and recognized again after a reload without repeating the effect.
- Showing or approving a plan and opening a trading budget now need an explicit owner action: chat or voice words can no longer approve a plan or authorise spending. The owner approves a shown plan with `/friendai plan approve <id>` and confirms trades through the typed trading menu.
- Your companion no longer relies on English or Russian keywords to decide what a message asks for: every message starts with the same small set of tools and the model itself chooses whether to answer, ask a question, call a tool, load more tool families, or ask the planner for a draft plan. The plan-first request goes through that same choice instead of fixed phrases.
- A task in the Tasks tab can now be retried from its own row: open the row, press **Retry**, and that exact task runs again — a failed transfer carries on from the batch it already took, and an older row is never swapped for the newest job. A row that cannot run says why right under it.

### Fixed

- Creating a companion now works on ground covered by snow, tall grass, flowers and other non-solid plants; liquid and hazardous blocks are still refused.
- The construction generator example now includes the required house walls and floor, so a model can copy it without a validation retry.
- A dismissed companion drops its tool, shield, armor and bag exactly once; if the world refuses a drop, dismissal stops and keeps the companion and the rejected stack intact.
- Piglin barter now consumes exactly one ingot and never duplicates payment when the piglin refuses or an interaction fails.
- Dropping or throwing items now counts only stacks the world accepted, returning refused stacks and reporting a partial result instead of claiming delivery.
- Fishing now casts into live water, waits for a real bite, reels the vanilla catch and resumes the remaining count after a reload.
- Free time now keeps each sibling's pending choice, need cooldown and owner-return transition independent, and a due routine only yields its own worker's conflicting shift.
- Skill menu mutations that exceed the request limit no longer trigger a full catalogue rebuild, and retired companions no longer accumulate personal memory or active-slot scans.
- The complete voice pipeline now enforces a bounded response-body deadline, releases stalled workers and validates decoded audio duration and rates before allocation.
- Build site traversal and owner file-store flushes now use bounded per-tick work, and anchor/terrain rotations no longer re-sort all owners on unchanged ticks.
- Windows, wide-arm buttons and other appearance changes now apply to an existing custom skin from synced server state instead of a temporary local image.
- Mining no longer treats a visible block it is not allowed to use as a local source: the companion skips protected or otherwise refused stone, explores for an accessible one, or stops with the exact refusal and the full outstanding receipt instead of repeating the search.
- Speaking to one companion no longer cancels another sibling's pending free-time decision; a late decision after a real interruption now settles quietly without an extra model request.
- Free-time wood gathering now fells whole trees for a measured stock instead of repeating one-log climbs, gives the loop enough bounded attempts, and reports an exhausted repeat with the remaining-work remedy.
- A free-time scouting plan is no longer refused because an item it might want later is not nearby: the bounded search runs first, and dependent gathering is judged against the world it actually found.
- Free time no longer starts a food activity with nothing to eat nearby only to fail a tick later: it turns the order into a bounded search for a safe food or refuses it up front with a cooldown, while a real nearby source still runs normally.
- Task log cause chains now stay with the companion that ran each task, so several companions working at once no longer link their records to another companion's task.
- Tree felling now records real progress as logs are cut and confirmed in the bag instead of counting the whole task as stalled, and its pickup diagnostics report delayed, left-behind and collected items separately.
- When several companions talk nearby, every direct line to a teammate now begins with the teammate's name in both chat and voice, so the owner can tell who is speaking to whom.
- A tree search that runs out of eligible trees now records how many candidates were observed, already tried or rejected, and a failed fallback says why tree search stopped before count mining began, so the menu log and session record keep the real blocker.
- Advancement happenings now store the canonical English title and the advancement id instead of text in the client locale, so durable owner memory and prompts no longer mix languages; the player-facing title can be localized again from the id when shown.
- A full resource-knowledge book now evicts the oldest unpinned detailed site directly instead of compacting it into a summary that was immediately dropped, so retained history matches the configured bound.
- The companion's log now records one world pause under each task it interrupted instead of repeating it for idle companions, labels task-less records as world events, no longer shows the silent marker as assistant speech, and names a delivered line's translation key explicitly.
- Temporary scaffolding and route-building blocks no longer appear in **find_placed** or the placed-block prompt, and removing a scaffold clears any older ledger entry for its cells, so only permanent placements stay listed.
- Planner failures now keep their redacted error detail and a bounded excerpt of the model reply in the world's session log, so a long failed plan can be diagnosed after the world closes.
- A companion now answers a task assignment even after the crew's owner-wide message window is full, while unsolicited teammate chatter stays limited to six messages per window.
- A deep-mining refusal now says how much pickaxe durability is carried against what the trip needs and how many more stone pickaxes to bring, so the companion asks for the right count instead of repeating a one-pickaxe order it already has.
- Mining that stops at its time or block limit now records the target or exploration depth, the budget cause, the remaining candidates, the broken/max block count and the elapsed ticks in both its decision record and log warning instead of only “none”.
- A cave search that scans a passage and finds nothing now records the inspected viewpoint, says the cave scan ended without evidence, and continues with a mining leg when your pickaxe and budget allow instead of stopping early with a misleading “0 viewpoints” exhaustion.
- Excavation plans are checked when queued: a missing run or a straight-down stair is refused at once with an error naming the missing field or the direction a stair or shaft needs.
- Searching for a craftable block now accepts the source block it actually finds: an exploration step planned for cobblestone is credited when its search reveals stone.
- Portal trips now remember the portal on the far side, find it again after walking away or reloading and refuse an encased exit instead of arriving trapped.
- A hunt order no longer gives up after two unlucky kills that dropped nothing: the companion keeps hunting within its normal limits and still takes the real drops.
- Companions now say their crew assignments in chat and aloud: when the leader hands work to a teammate, or a crew order splits work across several companions, the request and the answer are visible and spoken in your language, and nearby players see the line too.
- Companions no longer abort a stone or iron tool order on a cobblestone count: they mine stone for it and keep going.
- A search that finds nothing stops after a bounded number of tries instead of repeating the same cave or shaft for minutes.
- A stuck companion now names the real problem and tries the local fix before asking you; common mining and search failures no longer show as “unclear cause”.
- A dig that stops short says which cell was refused and why, instead of the generic “cannot be reached safely”.
- Crafting uses a table it carries when the remembered table cannot be reached, instead of failing the craft.
- Leaving a world and joining another one right away now cleanly releases the old connection, so a pending voice recording or menu session from the previous world cannot linger in the new one.
- A free-time search no longer spends a model turn on its routine “searching on its own” status, and a late activity choice says plainly that the shift already started instead of failing as an unoffered tool.
- A started plan can now replace its failed step in place, by hand or through the planner, without losing the steps after it; step arguments are accepted as a JSON object or string.
- Making charcoal now uses the logs the companion already carries instead of setting off to find a particular log species, and it crafts a missing furnace and fuel before the search.
- Free-time activities that would fail on their first tick are now caught before they start: autonomous gathering keeps exploring on, a food activity falls back to ready food that is already available, and a refused activity names what was missing — a furnace, a hunt, exploration switched off, or no source nearby.
- An oversized answer to a teammate's question gets one chance to be shortened instead of ending the exchange silently; a reply that stays invalid ends quietly within the bounded retry.
- Companions can read the instruction-skill authoring checklist and list their skills again; a refused skill change now names the field or limit that failed instead of one generic error.
- Companions no longer mention planners, plans, queues, jobs, replans or repairs in what they tell you: routine automatic repairs stay quiet, internal notes are never quoted, and a reply that slips into that wording keeps only its plain sentences.
- The crew leader now keeps the last team result in mind (workers, verified counts and anything still blocked), so asking how the team work went is answered from the real receipts without an extra lookup.
- A crew order now gets its one acknowledgement as the leader's own styled line, and it is spoken aloud in your language for clients that support localized speech.
- Crew orders can now split mining work as well as tree felling: "everyone mine stone" or "everyone mine 8 iron" divides the named blocks around you between your companions, each mines its own exact blocks, and the result is logged with verified counts.
- The companion menu's Tasks tab now shows your crew order: each worker and assignment state, verified receipts with counts, and a **Stop crew** button that cancels only that order's work.
- A teammate now answers a task assignment in its own short words, in chat and aloud; when no provider is available it still gives the one localized acknowledgement.
- Farm passes now pick ripe glow berries from cave vines the same way they pick sweet berries, using the plant without breaking it and leaving unripe vines alone.
- Planning a blocked stage now receives the matching recovery guidance even when only the failure names the problem, and staged plans are told to recheck the world, keep verified partial work and report a missing capability as a blocker.
- The companion can now tame a wild horse for you and equip one carried saddle, leaving occupied or other-owned horses alone.
- Crafting now supports plain firework rockets with flight duration 1 and smithing armor trims that keep the base piece's enchantment and wear.
- An unengaged companion can now warn you once about a hostile mob standing very close, without repeating the same warning while it stays there.
- Pointing at a block now accepts the expected block id and refuses a target that was replaced or removed instead of pointing at empty space; for a target outside your view the companion is guided to offer a direction or an escort.
- If plan drafting fails and the companion model gives no reply, the owner now hears one localized reason instead of silence.
- A plan can now keep independent work moving while you are away when offline work is allowed, holding only the step that needs you within reach until you return.
- Tree felling now includes same-type branch logs that touch the trunk diagonally or sit across a short run of leaves, so the whole tree can come down instead of leaving canopy logs behind.
- Storage actions now support mobile chest boats and chest minecarts by entity UUID, and store/take/move/check can explicitly use the companion owner's ender chest while keeping exact item accounting.
- Natural blackstone and magma no longer count as a bastion, stronghold search now requires the real End portal frame, and an eye of ender is kept when no heading can be derived.
- Exploration effort is now shared between resource searches: a new resource order does not re-walk a sector already thoroughly checked under the same dimension, strategy and depth.
- Ordinary chat and voice phrases no longer start or stop tasks before the model interprets them; explicit stop remains available from the companion menu and `/friendai stop` without a provider.
- Exploration now records each inspected sector and skips already checked sectors shared with other search orders instead of restarting the same spiral over visited ground.
- Resource searches now prefer biomes that suit the resource, such as birch forests for birch logs and desert for cactus, while ores keep their neutral terrain scoring.
- Exploration that runs out of new ground now reports that every sector in range was already inspected instead of claiming nothing exists nearby.
- Resource search results now name the chosen search strategy, and exploration remembers covered sectors across orders so repeated searches do not re-walk checked ground.
- Short answers such as "spruce" now bind to the companion's earlier unanswered question for the same owner and chat/voice channel, even after another turn intervenes.
- Companions now avoid targets already named by a loaded sibling's active mining or tree-felling task when another target is available.
- A following companion now steps aside when a working sibling occupies the same passage and resumes following afterwards.
- Two following companions now clear a shared passage instead of both waiting on the same cell.
- A companion yielding in a one-cell passage can now back out along its approach when there is no room to step aside.
- Companions can now board an empty boat or minecart with `ride_to`, travel to a destination across water or rails, and dismount safely; occupied seats are refused and interruption releases control.
- Task history records now keep a bounded reference to the owner request transcript line that started the work.
- Task history rows now offer an "Open request" action that jumps to the original owner message in the memory transcript, or says when that line is no longer available.
- Standing owner agreements (remembered as PROMISE facts) stay active across reloads until withdrawn, while a NOTE naming one job applies only to that job; withdrawn agreements are not revived from older conversation.
- Companions can now activate a real End portal ring with `activate_end_portal`, filling only the missing frame eyes through vanilla interactions and resuming safely after interruption.
- Companions can now equip a durable elytra and use `glide_to` to glide to a loaded Survival destination with one real carried firework rocket, landing safely or refusing an unsafe launch.
- Companions can now open an active trial-chamber vault with `open_vault` using the matching carried trial key and a normal block interaction.
- `build_special` now supports the `wither` soul-sand-and-skulls structure to summon the boss at an approved site.
- Companions can now configure a built beacon with `configure_beacon`, choosing a primary effect through the real beacon menu and paying one carried payment item.
- Companions can hunt a nearby Wither with `defeat_wither` and collect the real Nether Star it drops.
- The Wither expedition task now walks into reach before handing the fight to the combat controller.
- An owner-approved Wither expedition can now summon the boss from the soul-sand structure, defeat it with `defeat_wither` to collect a tracked Nether Star, and configure a built beacon with `configure_beacon`.
- Companions can now complete a real trial-spawner encounter with `complete_trial_chamber`, collect its ejected trial key and open the matching vault with `open_vault`.
- Opening a vault now uses the key item configured on the vault, so ominous vaults with ominous trial keys open correctly.
- End cities are now in the structure catalog with corroborating purple/end-stone-brick markers and End-dimension search policy.
- End ships are now searchable as a distinct End structure with dragon-head and purpur markers.
- End gateways are now catalogued as an End-only route marker for outer-island travel.
- Companions can now bind to a live village raid with `defend_village`, fight its raiders and report only a real raid victory.
- A village defence now credits victory only when the same raid was observed and the companion actually joined the fight.
- Village defence retries a temporarily unreachable raid attacker instead of abandoning the defence immediately.

## [0.254.0] - 2026-12-18

### Added

- Companions talk face to face, acknowledge delegated work and answer each other's questions about what they are doing or carrying. You can ask them to share supplies, and they pass the actual dropped items in the world.
- Ask a companion to stop routine reports or casual chatter and the whole crew will remember. They still answer when spoken to and speak up about important events or blockers.

### Changed

- Teammates can talk through an assignment with each other. Routine success stays out of the owner’s chat. Ask for the crew's progress to hear what each one actually gathered or delivered.

### Fixed

- A companion no longer calls out internal gear stages or promises to resume work when it ran out of time to answer.
- Teammates no longer mark successful gathering as blocked or end another companion's ongoing free-time activity.

## [0.251.2] - 2026-12-15

### Changed

- Finished crew and team work is no longer posted to chat as a line of counts; the result goes to the debug log and the game log instead.

## [0.251.1] - 2026-12-15

### Changed

- Planning a hard order no longer gives up after a minute: the planner's deadline defaults to 400 seconds (adjustable up to 600) and covers the whole attempt, retries included. Your companion only falls back to planning the steps itself after that deadline passes.
- Mining failures, a full inventory and fire alarms no longer flash text above your hotbar; they go to the debug panel and the game log instead.

## [0.251.0] - 2026-12-15

### Added

- Your companions can talk to each other now. The leader can send a short message to a named teammate, and it can hand one queued task to that teammate through its normal queue. Ask for a team status and the leader reports the crew, the running assignments and what each one verified. Messages are bounded and never cross owners, and the team plan's jobs carry a saved token, so a reload still groups them and a leader or crew stop cancels only that plan's work.

## [0.250.1] - 2026-12-15

### Fixed

- A deep mining trip now counts every pickaxe your companion carries, not just one: two stone pickaxes add their remaining durability together, so the companion can go after iron ore with the tools a player would actually bring instead of being refused for not owning a single better pickaxe.
- A pickaxe in the left hand is used now: the companion moves it into the main hand before mining instead of refusing the trip.
- Food in the bag counts when a trip is judged, and a hungry companion eats it during a search instead of giving up.
- A carried bow with no arrows no longer cancels a trip: the companion simply puts it away.
- An automatic ore search takes a known cave when the carried pickaxe cannot finish a deep mine, instead of repeating the same refused departure.
- Unloading at storage no longer leaves spare tools behind: every carried tool stays in the bag, so the next trip still has its second pickaxe.
- Night no longer cancels a trip you ordered; the shelter rule stays for the companion's own free-time searches.
- A nearly broken weapon is still used for its last hits instead of being ignored.

## [0.250.0] - 2026-12-15

### Added

- A crew order now divides real work. Say "everyone gather wood" with several companions nearby and the trees around you are split between them: one companion acknowledges, each fells its own reserved tree through its normal queue, and you get one report of what the crew collected. "Everyone stop" ends only that order's jobs, so an unrelated order on the same companion keeps running.

## [0.249.0] - 2026-12-15

### Changed

- Deep mining no longer needs torches. Your companion goes after ore with a suitable pickaxe whether or not it carries torches; when it does carry them, it still lights the way as it digs. A missing torch no longer stops a mining search from starting.

## [0.248.0] - 2026-12-15

### Added

- Your companions now have a leader: the first one you created, or whichever one you choose with `/friendai leader <name>`, the **Make leader** button on its Overview page, or by telling it "now you are the leader". The leader is marked with a star in the companion strip, and the choice is saved with the roster, so it survives a reload.
- A companion now knows when you are talking to it: a line without a name reaches the companion under your crosshair, a short "hey" before the name is accepted, and its prompt tells it whether it leads your crew, who does, and when you are looking straight at it.

## [0.247.3] - 2026-12-15

### Fixed

- Two companions no longer duplicate the same goal: when one has already queued a plan for it, the other sees that plan as running on its companion instead of starting a second copy, and one companion's finished plan no longer frees the other's link to the goal.
- Your companion now sees the number of the goal it is working on, so when it updates or finishes a goal it names the right one instead of an older goal.
- A companion no longer stands still through the same impossible exploration again and again: when the way to a resource is blocked the same way twice, it stops and tells you what is blocking it instead of spending its whole step budget.

## [0.247.2] - 2026-12-15

### Changed

- The microphone above a speaking companion is now a small pixel-art icon that matches the game's own look, instead of a large badge with a glowing halo. It stays still and still fades in and out with the reply.

### Fixed

- Your companion talks like a friend now: it no longer mentions plans, queues or steps, and when it is stuck it asks you for help in plain words instead of reading out a status report. A stuck report is also no longer repeated right after the companion has just spoken.

## [0.247.1] - 2026-12-15

### Fixed

- Stopping a reply — by holding push-to-talk, pressing **Stop speaking**, or saving the voice settings — no longer leaves your companion silent for the rest of the session. The reply you cut off stays cut off, and the next answer is spoken again.

## [0.247.0] - 2026-12-15

### Added

- Your companion can now fill an empty bucket from a water source and pour it into a prepared field cell to irrigate crops. It walks to the source, checks that the water cannot flood the field, and reports exactly which item it gained or spent.

## [0.246.0] - 2026-12-14

### Changed

- Handoffs between companions happen in the world now. Accepting an offer no longer teleports items from one bag to another: the giving companion walks over, faces the other one and puts the exact quantity on the ground, and the receiving companion walks to those drops and picks them up with the normal pickup delay, reach and room. You are told separately that the items were thrown and that they were received, and a drop another player takes or that you leave behind is not reported as received.

## [0.245.0] - 2026-12-14

### Fixed

- Throwing an item to your companion now makes it walk over and pick the item up properly: the item stays on the ground until the companion reaches it and the normal pickup delay has passed, instead of being snapped into its bag from a few blocks away. An item thrown where your companion cannot get to stays where it is.
- Handing items over no longer picks up matching items from the ground around your companion. A delivery spends what the companion carries, so a drop beside it — a neighbour's or a tool it set down — stays where it is; ask it to pick something up first if that is what you want.
- The companion menu's Overview buttons stay wide enough for their labels in every language, so the French plan controls are no longer cut off.

## [0.244.2] - 2026-12-15

### Fixed

- A companion no longer tries to step diagonally up into an opening that a ring of blocks closes at head height, where it could only hit its head; it finds another route or reports the place as unreachable.

## [0.244.1] - 2026-12-15

### Changed

- The companion no longer writes mining progress messages like "Descending safely" above your hotbar while it gathers resources.

## [0.244.0] - 2026-12-14

### Added

- Your companion can now set a repeater's delay and switch a comparator between compare and subtract mode, and its result reports the live output signal, so it can finish redstone work it built itself.

## [0.243.1] - 2026-12-14

### Fixed

- Companions can speak at the same time without cutting each other off: each reply keeps its own speech stream, so one companion's voice no longer disappears while another is still talking.
- With several companions, a finished task or an idle goal check now goes to the companion it belongs to instead of the first companion, so one companion no longer reacts to another's work or sends the wrong body to do a goal.
- Queuing a plan for a goal that is already complete is now refused with a clear message instead of adding work that has nothing left to do.
- A companion that cannot find a route to a material now gives up after repeated attempts instead of trying forever, and failed gathering steps count toward the step limit so a stuck gather job ends instead of looping.
- A queue action given as a JSON object or as its JSON text now works either way instead of rejecting the object.
- When a proposed plan is rejected, the turn record now keeps the reason the model was told, so the logs explain why nothing ran.
- Client logs now record speech streaming, playback, dropped sentences and speech errors for diagnosing voice problems; the logged text never includes what was spoken or any provider key.

### Changed

- When a batch gathering job stops without all its items, its message lists the missing items instead of only a count.

## [0.243.0] - 2026-12-14

### Changed

- Switch between companions from the tab bar across the top of the menu. Each companion remembers its last open page while the menu stays open. Use `+` to create another companion.

## [0.242.2] - 2026-12-14

### Fixed

- The `+` in the companion strip now creates a companion even when you do not type a name first: it draws one for you instead of doing nothing.
- Addressing your whole crew with "everyone", "you all", or the Russian for "all" and "all together" now hands the rest of the sentence over as the order, instead of leaving part of the address in front of it.
- A companion whose respawn was refused the first time now comes back under its own name and settings instead of taking the first companion's identity.
- A companion you created under its own name no longer leaves an empty area loaded after a restart.
- A companion that is loaded twice side by side is still listed and can still be dismissed, instead of quietly dropping out of the roster. If it tries to take the name of a companion you already have, it gets a name of its own, so your spoken orders keep reaching the companion you named.
- Teleporting a companion to you across dimensions now rebinds it to its new body, so it stops acting through the body the game removed.
- The menu's Tasks tab now shows the history of the companion whose tab you are on; when that companion no longer exists, it shows your first companion's history instead of a removed companion's.
- With several companions, a companion keeps its configured speech and answer settings instead of falling back to the defaults.

## [0.242.1] - 2026-12-14

### Fixed

- Paging through a long strip of companion tabs with the square at its end now stops on the page you picked instead of jumping back to the selected companion's tab on the next frame, and the last page always ends on your last companion.
- Creating or dismissing a companion now adds or removes its tab immediately, instead of leaving the strip on its old membership until the next page turn.
- With several companions, the menu's tabs now describe the companion whose tab you selected: its own task history, its own goal and control buttons, and its own name in the appearance tab. A skin you upload applies to the selected companion instead of always the first one.
- Stopping one companion by name no longer ends what your other companions are doing: the named companion stops, its siblings keep working and keep the reply they were waiting for.
- Creating a companion with a name that contains formatting codes, line breaks or more than 32 characters is now refused with a clear message instead of being accepted and then failing to answer to its name.
- Dismissing a companion no longer leaves its area loaded after a world restart: the game stops keeping chunks for a companion that no longer exists.
- `/friendai list` now shows every companion, however many you have, instead of stopping at the first 32.
- Talking to a companion by the default name no longer goes unanswered when someone else on the server has a companion with the same name: each player's line reaches their own nearby companion, and never another player's.

## [0.242.0] - 2026-12-14

### Added

- Each new companion gets one of seven outfit colors at random. All seven share the same face, and the companion keeps its color after a reload or respawn.

- Your companion menu now opens with a strip of tabs across the top — one tab per companion — like the tab bar of a browser. Clicking a tab switches the whole panel to that companion (status, vitals, current task, queue, goal, memory, skills, places), the tab shows whether that companion is in the world right now and what it is doing in its tooltip, and an away companion's tab shows its own empty panel instead of another companion's. The `+` at the end of the strip creates a new companion; it is disabled once you reach the server's limit, and a strip with more companions than fit pages through them with the square at its end.
- You can now create more companions from the menu and from `/friendai create <name>`. The menu shows how many of your allowance you are using and its create button is disabled once the limit is reached; each new companion is admitted by the server before a body appears, so a full roster or an unsafe spot is refused with a clear message instead of a half-created companion.

- Your companion now has a stable identity of its own, separate from its body. You can ask for it by name and keep talking to the same companion after it dies, is replaced or reappears, instead of a fresh one appearing under the old name. A world keeps a list of your companions, and `/friendai list` shows it with who is present and what each one is doing; `/friendai summon <name>`, `/friendai stop <name>` and `/friendai dismiss <name>` act on the one you named and never on a sibling. Dismissing drops what that companion carried, exactly once.
- The server can cap how many companions one owner may register. `companion.maxPerOwner` in `config/friendai-server.json` is 10 by default, `0` means no cap, and a negative value falls back to 10. A companion that is unloaded or waiting for a respawn still counts, and lowering the cap never removes a companion that already exists — it only blocks new ones until there is room.
- Your companion now chooses its own name from a large pool of readable names when you do not give one, and two companions of yours can never share a name.
- A microphone badge now floats above a companion while its voice is playing, so you can tell at a glance which one is speaking. It fades in and out with the reply, breathes gently, and never overlaps the thought bubble or the mood mark.
- A companion that is not busy with a job now turns toward the player or companion it is answering while it speaks, so a reply is aimed at the person it is meant for. A companion at work keeps its eyes on the job, and one that is walking turns as soon as it stops.
- Your companion now knows who its teammates are: while several of your companions are loaded nearby, each one's prompt lists the others in the same world, nearest first and at most eight, with name, distance and whether each is idle, working, paused or down. A teammate's own order and conversation are never shown to another companion, and another player's companion is never listed.

### Changed

- A typed or spoken line addressed to the whole crew ("everyone", "team", "all of you", "ребята") now reaches your companions as one order instead of being read as chatter. If exactly one companion can hear it, that companion takes it as its own. If several can hear it, you are told in one line that team work is not available yet and nothing is started, rather than one companion quietly doing whatever it picked. A name inside the line still takes priority.
- Asking where something is stored now separates what your companion re-read for that question from containers it only remembers, so the two totals are never added together. Remembered stock is described as a lead rather than a promise, and looking inside the container updates the answer.
- Renaming a companion now goes through the same name list chat and commands use, so a name another of your companions already has is refused with a clear message instead of silently creating a second one under the same address. The name tag and the saved name always follow the same value.
- Talking to one of several companions now stays with that one. A typed or spoken line that opens with a companion's name reaches only that companion, even when a sibling stands nearer, and the name is stripped before the order is read. A name two of your companions share, or one that cannot hear you, gets a message instead of falling through to whoever happens to be closest, and each companion keeps its own conversation: a private line to one never shows up in another's history.
- A felling now reports the wood it actually brought in: only the logs that felling itself put in the bag, so stock your companion already carried, a lost drop or a neighbour's drop never counts as the tree's yield. A felling given a reserved tree fells exactly that tree and fails if it is gone instead of cutting the next one.

### Fixed

- Saving the server settings no longer renames your companions: a companion whose name you never changed now keeps the name the game gave it instead of every companion of one owner taking the default name, which made each of them answer to a name nobody could tell apart.
- After your companion dies and comes back, it now finds its own dropped items again and clears the recovery record once the trip ends. A recovery the owner refused stays refused, and the last death still reaches the prompt.
- A companion brought back by a summon, a respawn or a return from another dimension keeps the name, inventory and follow behaviour of the companion that left, instead of appearing as a stranger with a saved bag.

- Your companion now checks what a trip actually needs before it leaves, and says what is missing in one sentence instead of starting under-equipped: food and free room, a pickaxe with enough life left that is carried or held (a pickaxe left in the offhand is named as such), torches for a deep mine, arrows for a bow it carries, and fire resistance or water breathing for the Nether and the ocean. Armor that is better for the trip is put on from the bag before the check, and armor you deliberately enchanted for the trip (fire protection, respiration and the like) is no longer swapped out for plain gear just because it has more armor points. An item an expedition needs is kept while the trip is planned, and a routine job or an unload no longer spends it. A short search nearby asks for less food than a long expedition.
- Your companion now checks a build and a live goal only where it really is: the place a structure was meant to stand is remembered together with its dimension, and a goal's block check is bound to the world it was set in. The same coordinates in the Nether or the End no longer prove a build or a finished stage in the Overworld, and a plan's conditional step that names a position in another dimension simply waits instead of choosing a branch.
- An order that points at something ("the second version", "over there") is now questioned instead of planned unless the conversation already offered the alternatives, a remembered place in the current dimension matches, or you are actually aiming at something. Unrelated chatter, a place in another dimension and a look at empty sky no longer count as proof of what you meant.

### Fixed

- A job interrupted by a crash or a world reload no longer risks repeating an effect the world already saw: every tool that can spend, break, place or spawn something now states at registration whether it may simply start over, and the ones that cannot ask you instead of running twice. Trading, enchanting, eating, breeding, brewing, crafting, storing and using a block now stop for your decision after interrupted work, while walking, searching, mining a tree, building, farming, fighting and picking things up still resume safely. A new tool that forgets to say which it is fails at registration rather than replaying a paid trade.
- Your companion no longer goes back to work on its own after you stop it: a stop holds an unfinished goal, free time, routines and other automatic work across a world reload or a respawn, and the Control tab shows "Stopped by you" until your next order releases it.
- Walking to an open spot at an angle other than straight along an axis or a diagonal is now one smooth line instead of a stop-and-aim at every block, and your companion goes around a wall beside that line instead of clipping it. Route legs keep the same floor height and head clearance the search checked.
- Your companion no longer jumps into a ceiling: a step up, a recovery hop or a pillar jump checks for room above its real position, centres itself under the opening when the way is offset, and replans instead of bumping the same block again. A gap leap is cancelled if the block it was going to land on is gone before it leaves the ground.
- A mining descent no longer pauses to plan at every landing: a run of verified step-downs is walked as one route, while the return-route and safety checks still apply to the whole run.
- Loading a world made by a newer version of the mod in an older version no longer erases the newer version's queued work: the saved queue is kept untouched and reported as unavailable instead of being overwritten by the older version's autosave.
- A companion that has been tending a farm or another open-ended job for many hours no longer fails to save. Its queued work and the job's progress are kept, and the companion comes back to that job after a reload or a respawn instead of losing the whole queue.
- When one order both asks for things to be brought to you and asks for other things to be gathered, each item keeps its own share. A resource you only asked your companion to mine is no longer demanded as a hand-over, so a correct plan is no longer refused for not giving you what you never asked to receive.
- A plan you asked to see before it starts is now checked against your order before it is shown to you. When the plan leaves something out, your companion says what is missing and offers no ready-to-approve plan, instead of presenting an incomplete plan that would be refused the moment you approved it.
- A queued job that waits for both a delay and an earlier plan to finish now wakes after the delay even when a lot of newer plans have completed in the meantime. Its record of the finished prerequisite was being pushed out of history, so the job could wait forever.
- A planned order that asks you to keep some of the items is now checked against what the plan actually leaves with your companion at the end, including surplus it gathers and does not hand over. A plan whose alternative branch would leave too few items is refused before it starts instead of promising stock that a successful run may never leave.
- A build goal now remembers where its structure was meant to be placed after the plan that built it has ended or been replaced. Finishing the goal still checks that exact place, so a wall or floor that already existed somewhere else can no longer be mistaken for the finished build after a reload or a failed plan.
- When your companion has already delivered part of an order and still owes the rest, it can now finish the remaining part. A recovery plan for the missing item is accepted instead of being refused for not repeating the delivery you already received, and a plan that falls short of what is still owed is still refused. An item that was requested but not yet verified as handed over is never counted as done.
- A mining order that was interrupted by a world reload now continues from where it stopped instead of starting over: it mines only the blocks you still asked for, and if the world cannot say what it already broke, it waits for your decision rather than breaking the same blocks again.
- Commands you give by typing and by voice now keep the order you gave them. Previously a follow-up typed message could be handled before an earlier spoken line, so a correction could run ahead of the command it corrected; each line now gets its own turn in the order you said it.
- A provider reply that the model cut off at its output limit is no longer treated as a finished answer: the companion runs none of the cut-off actions, does not repeat half a sentence, tells you the reply was cut, and is ready for your next message. A provider that reports a failure inside a successful response is now reported as a provider error instead of ending the turn in silence.
- A provider reply that numbers two tool calls the same way can no longer run one of them twice or leave the conversation in a state the next request rejects; a call the provider sent without an identifier is refused instead of running unrecognized.
- A delivery your companion made for an order it is still working on is now remembered across a world reload, and stays provable even after many later hand-overs. An older delivery from before the order still proves nothing, and the record is dropped once the order that needed it is finished.
- Asking for iron no longer turns into a walk around the meadow: a resource whose known depth is far below your companion is now dug for, and a search step that says "down" starts a shaft instead of a surface sweep.
- A search no longer puts its target in the sky or inside a hill. Every candidate is brought down to the ground of its own column before anything is measured, so the search looks at the terrain your companion can actually stand on.
- A stair your companion digs now keeps the direction it started and never cuts out the floor beneath a step it has already left. The tunnel comes out straight, and the way back stays walkable.
- A mining search now counts the blocks it has already broken while it is still walking to the next target, so a run that dug through rock no longer reports nothing broken and gives up for lack of progress.
- A step down that the planner offered but your companion could not climb back out of no longer ends a mining leg in retries: a descent onto a ladder or into a shaft with no walkable return is refused before the first block is broken.

## [0.237.24] - 2026-12-03

### Fixed

- An exact stop order from the owner in chat or voice now ends free time, stops the current task and cancels the pending reply, just like Stop in the menu or `/friendai stop`.
- Stopping your companion now also stops an unfinished planning request and its pending retries. If planning times out, it cancels that request before trying again.
- After exploring a large area, your companion's saved map now keeps all its recorded terrain across a world reload.
- When the only visible trees have already been tried or cannot be felled safely, your companion stops searching and tries to gather reachable logs instead.
- Work your companion had already accepted no longer disappears when you reload after lowering the queue limit in the settings, and a plan that is waiting on several finished plans keeps those results across a reload instead of the whole queue being dropped.
- If somebody else takes over, replaces or locks the furnace or campfire your companion is cooking at, it now stops and says so instead of collecting whatever is in there: it no longer reports another player's items as the result of your order, and it never takes the fuel back from a station it may no longer use.
- Making charcoal no longer loses the logs it is about to cook: the companion used to take one log from the bag as fuel for the same batch, so the furnace could show a log in the input slot and its fuel at once. Firewood the batch does not need can still be burned, and an item the furnace or campfire accepts afterwards is never counted twice.

## [0.237.20] - 2026-11-30

### Changed

- Several companions planning how to fetch an item on the same server tick now share one planning allowance instead of each spending a full one, so a crowded server stays responsive while they work things out; a companion on its own plans exactly as before.

### Fixed

- When your companion set two jobs aside because you had paused them, or because something urgent interrupted them, then did something else and only then reloaded the world, each of those jobs now comes back with the progress and time it had already spent instead of one of them being forgotten; both finish once, in order.
- A plan that waits for an earlier goal to be met no longer stays stuck forever after the companion has finished a few other goals: the settled goal a waiting plan still names is kept until that plan no longer needs it, instead of being forgotten as old history.
- A plan you or your companion queued but that has not started yet can now be repaired by the planner with the same kind of step that queued it, instead of only with unrelated general steps; a build held before its first block is placed is still repaired as a build.
- A free-time shift that ends while the companion is still drafting its plan — because its time ran out, you came back, or you paused it — now drops that draft instead of keeping the planner busy with it, so the next stretch of free time starts without waiting for a reply that can no longer be used.
- A companion no longer walks off to a remembered spot or goes exploring for the first ingredient a recipe names when another ingredient it accepts is growing right where the companion stands; it now weighs up to six interchangeable ingredients before deciding where to go.
- Making room in its own bag no longer spends the ingredients a companion still has to gather for an order it is working on; while none of a recipe's ingredients can be fetched yet, the order keeps reserving the one it would ask for.
- Two companions sharing a base no longer block each other's work because both call their own home "home", and two companions that give one worksite different names no longer work it twice.
- Asking your companion to do something of its own ("go chop some wood") while the planner is off no longer sends it off on unrelated work such as cooking because it happened to be hungry; it either does exactly what you asked, or says in one line that it could not plan it.
- A companion's free time no longer places, builds or clears anything while "Allow building" is off in the settings, including a plan it already queued or one restored after a reload; the same steps asked for by you still run.
- Free time a companion started on its own no longer stops on its first step with an unexplained failure when that step is an ordinary wait, rest or move the companion chose from a template rather than from a drafted plan, and a plan like that now survives a reload.
- A companion no longer counts a meal it ate, a gift it received or any other unrelated item in its bag as proof that a gathering step worked, so it stops repeating a route that is actually blocked; a genuinely new source of the same block still counts even when it replaces one.
- A finished building is now checked once more before the companion calls it done: a block a player, a flow of water or a falling block removed while the last walls went up is put back instead of being reported as a finished build, and a cell that keeps coming back is named in the answer rather than counted as a success.
- Starting, failing or finishing a building no longer makes the game pause while the companion writes down where it had got to; a slow or busy disk is handled in the background, and the notes survive a reload exactly as before.

## [0.237.7] - 2026-11-30

### Fixed

- A long plan the companion corrected after it failed is now sent again instead of being refused as a repeat of the failed one.

## [0.237.6] - 2026-11-30

### Changed

- Several companions searching for a route on the same server tick now share one time allowance instead of each taking a full one, so a busy server no longer freezes when many of them are trying to find their way at once. A lone companion searches exactly as before, and the new "Shared path search per server tick" setting bounds the total.

## [0.237.5] - 2026-11-30

### Fixed

- A spoken reply the companion had to reword for you — because it held a raw identifier or a coordinate — is now still read aloud, instead of being shown in chat and left silent.

## [0.237.4] - 2026-11-30

### Fixed

- After a tool the companion asked for fails, the answer it had prepared but not yet spoken no longer comes back later as something it already told you.

## [0.237.3] - 2026-11-30

### Fixed

- A free-time activity whose very first step cannot start now ends with that concrete failure instead of sending you a report that its plan has disappeared.

## [0.237.2] - 2026-11-30

### Fixed

- A companion reloaded while it was gathering something for a paused step no longer keeps that gathering paused forever after you release the step, and a reload after you cancelled the step drops its gathering instead of starting it for nobody.

## [0.237.1] - 2026-11-30

### Fixed

- A companion whose queue is already full no longer stops the server tick when it tries to gather a missing item for a waiting step: it leaves the step waiting, and the gathering starts by itself once the queue has room.

## [0.237.0] - 2026-11-30

### Fixed

- A line you spoke privately can no longer shape an answer spoken out loud to everyone: the companion now keeps private and public conversations apart, and the conversation it restores after a reload or re-summon contains only the lines of the same kind as the answer it is about to give.

## [0.236.9] - 2026-11-30

### Fixed

- A companion repairing a plan it had already started is now asked for the flat steps that repair accepts, so a repair no longer fails because the plan came back in a shape only a new plan can use.

## [0.236.8] - 2026-11-30

### Fixed

- A free-time activity no longer repeats work the companion is already doing when that work sits inside a plan's condition or repeat, such as walking to a place chosen by a branch.

## [0.236.7] - 2026-11-30

### Fixed

- A free-time activity whose plan arrives after autonomy was switched off, or after you left with offline work disabled, no longer starts: the companion drops the plan, ends the activity with the reason and stays where it is.

## [0.236.6] - 2026-11-30

### Fixed

- A routine that was running when the game closed now picks up the plan it had queued instead of reporting it as interrupted, records its real result once, and keeps tomorrow's occurrence due.

## [0.236.5] - 2026-11-30

### Fixed

- A daily routine no longer skips a day after it finishes, and a routine created during the world's first day now runs that day instead of waiting for the next one.

## [0.236.4] - 2026-11-30

### Fixed

- Stopping the companion now really stops its model request: the request no longer keeps running in the background, no retry or fallback request is sent after the stop, and one time limit covers the whole request instead of each attempt getting a fresh one.

## [0.236.3] - 2026-11-30

### Fixed

- A house you asked the companion to build is now proved where it was actually built: a plan that places no structure is refused, and a wall that already stood somewhere else can no longer mark the build as done.

## [0.236.2] - 2026-11-30

### Fixed

- A plan is now judged by what each of its branches actually delivers: two alternative steps that each hand over one item no longer pass for an order of two, and two hand-overs that each promise to keep some items no longer add their promises together.

## [0.236.1] - 2026-11-30

### Fixed

- A companion whose free-time shift starts a reflex no longer crashes the server: the shift's own plan queue recursed into itself until the stack ran out.

## [0.236.0] - 2026-11-30

### Added

- Automatic planning and `queue_add` now apply one rule: a plan that leaves out an item or quantity you asked for is refused before the companion starts it, instead of a job starting that could never deliver the whole order.

## [0.235.13] - 2026-11-30

### Fixed

- Asking the companion to retry a failed item transfer or furnace batch now finishes the batch it had already taken instead of taking a second one; a step that may already have changed the world without recording what it did stays in the queue and is refused with an explanation until you check it.

## [0.235.12] - 2026-11-29

### Fixed

- A malformed tool call from a provider (arguments sent as text instead of an object) is now refused as an error instead of being run with empty arguments, so a garbled "stop" can no longer cancel the companion's running work.

## [0.235.11] - 2026-11-29

### Fixed

- A provider reply whose tool call has no name no longer freezes the companion: the call is refused with an explanation, the valid calls of the same reply still run, and the next message is answered normally.

## [0.235.10] - 2026-11-29

### Fixed

- The companion's log now gives each routine record its real cause: a follow that makes way for work says why, a free-time shift is recorded before its plan starts, a "no food here" failure lists what it searched, and the companion's own errands are no longer logged as commands.

## [0.235.9] - 2026-11-25

### Fixed

- The companion's log now says when a finished step had nothing to check and names the goal criteria a plan was judged against, instead of reporting both as an unknown outcome.

## [0.235.8] - 2026-11-25

### Fixed

- The companion's log now records every line it says, including the acknowledgement after a queued plan and the note when a turn reaches its step limit, and names why a generated reply was not said.

## [0.235.7] - 2026-11-25

### Fixed

- The companion can now fell a tree that stands on higher ground than it does, instead of giving up because the climb side it chose was buried in the slope.

## [0.235.6] - 2026-11-25

### Fixed

- A routine note about the companion cancelling its own plan is logged as info instead of a warning; guest, authority and backlog refusals still warn.

## [0.235.5] - 2026-11-25

### Fixed

- The companion's log now says which limit a rejected plan broke, and by how much, instead of recording every too-large plan as the same failure.

## [0.235.4] - 2026-11-25

### Fixed

- A stall in the companion log now names a pause menu (`paused`) instead of `unknown`; a slow tick, a wall-clock jump and a genuine freeze keep their own reasons.

## [0.235.3] - 2026-11-25

### Fixed

- When the companion cannot change a queued step, the refusal now names what does work — retry the step, patch a plan that has not started, or cancel the rest — instead of only saying the step is already finished.

## [0.235.2] - 2026-11-25

### Fixed

- A turn that uses up its steps before finishing now tells you so instead of going quiet, and every turn records exactly one outcome in the companion log.

## [0.235.1] - 2026-11-25

### Fixed

- A goal is no longer stuck on the plan that failed it: once a plan ends, the companion can give the same goal a new plan, and the goal keeps its criteria and its remaining replan attempts.

## [0.235.0] - 2026-11-25

### Changed

- A greeting, a question or a task update now carries only the tools the companion can use instead of its whole catalogue, so those replies start faster and cost fewer tokens; when an order needs a family of tools that was not loaded, the companion asks for it in one step and the refusal names it.
- The queue and goal controls arrive when the companion is about to start work rather than riding on every message, and a failed plan still gets the whole repair kit.
- A chat reply now carries a shorter instruction set: the queue, plan and handover rules only appear on the turns that can act on them, while the companion's voice, its facts and its honesty rules stay the same.
- The instructions that repeat from turn to turn are now sent as a cacheable prefix, so providers that support prompt caching charge the full price for them once per conversation instead of on every message; the companion log's usage line now also reports the tokens served from and written to that cache.
- A very long tool answer, such as a full queue or inventory listing, is shortened before it is re-sent with the next step of the same reply: the companion keeps the beginning and the end, sees how much was left out, and asks again for the rest when it needs it.

## [0.234.2] - 2026-11-25

### Changed

- A long order no longer searches the same evidence twice: when nothing around the companion has changed since its last planning step, the earlier plan is reused, and a batch hands its chosen plan to the gathering it starts. The task's log line now also reports what each planning pass cost, so a slow pass can be told from a stalled one.

## [0.234.1] - 2026-11-25

### Fixed

- A stall in the companion log now says whether an expensive task tick or a paused game caused it: the record names `slow-tick` only when the measured work covers the pause and otherwise reports `unknown` with the times it did measure.

## [0.234.0] - 2026-11-25

### Changed

- The companion log now says what a long order is actually doing — the tree attempts that gave nothing, the switch to mining the reachable logs, the items collected so far and what refuses the route — instead of repeating "progress"; a stuck order can now be stopped for making no verified progress at all.

## [0.233.23] - 2026-11-25

### Fixed

- A task's progress line now appears once in the companion log instead of twice, while the owner log file keeps its single record.

## [0.233.22] - 2026-11-25

### Fixed

- An order that keeps being blocked the same way now stops and says what refuses it instead of alternating between equivalent sources until its step budget runs out; one blocked route on its own still lets another source supply the item.

## [0.233.21] - 2026-11-25

### Fixed

- A wood order whose nearby trees cannot be felled now switches to mining the logs it can reach after two such trees instead of walking to as many as eight; the log also says why each attempt gave nothing.

## [0.233.20] - 2026-11-25

### Fixed

- An acquisition step counts as done only when it actually changed something: a block whose drops never reach the bag no longer gets counted as progress, and the companion tries another source instead of walking the same unchanged route until it runs out of time.

## [0.233.19] - 2026-11-25

### Fixed

- An acquisition stopped by its time limit now still finishes what its running step had proven: a trip that found a remembered deposit gone forgets it instead of walking back to the same empty spot next time.

## [0.233.18] - 2026-11-24

### Fixed

- A mining search now finds an ore through whichever variant it meets underground, such as deepslate iron ore, instead of digging past it while looking for the other variant.

## [0.233.17] - 2026-11-24

### Fixed

- A wool order now shears the sheep that can supply it: a request for white wool skips a nearer black or already shorn sheep, and the companion makes or asks for shears instead of walking to the flock empty-handed.

## [0.233.16] - 2026-11-24

### Fixed

- An order for a few carrots no longer strips the whole field: the companion harvests only the crop it was asked for and only as many as it needs, leaving other crops, empty soil and tilling alone.

## [0.233.15] - 2026-11-24

### Fixed

- A new search order no longer continues the previous trip's budget or its walk home: a search started from a different place, or for a different set of blocks, begins on its own, while an interrupted trip from the same place still keeps what it already spent.

## [0.233.14] - 2026-11-24

### Fixed

- The companion no longer walks off on a search leg its remaining time or range cannot pay for and then turns around halfway: a destination the search refuses is not dispatched, so the trip either picks a nearer spot or heads home and says why.

## [0.233.13] - 2026-11-24

### Fixed

- A baking order that needs several cakes now reuses the same buckets: the companion refills the buckets the previous cake handed back instead of collecting a separate set for every cake, and the buckets end up in its bag when the order is done.

## [0.233.12] - 2026-11-24

### Fixed

- A goal you rename in the companion panel now survives a restart even if nothing else happens before you quit; an edit that is refused because the goal changed or the text was empty is reported and leaves the stored goal as it was.

## [0.233.11] - 2026-11-24

### Fixed

- A plan the companion is still drafting for an active goal no longer queues work you already finished: when you gather part or all of what the goal asked for before the draft arrives, the companion rechecks the goal and either carries on with a fresh plan or reports that nothing is left to do, instead of repeating the work.

## [0.233.10] - 2026-11-24

### Fixed

- A cooking order no longer spends its ingredients on the wrong dish when the selected furnace, smoker or campfire would turn them into something other than what was asked for: the companion leaves the ingredients in the bag and reports what that station would have made instead.

## [0.233.9] - 2026-11-24

### Fixed

- The companion now brings enough fuel for a cooking order, counting what each fuel actually burns instead of one item per eight: a batch is no longer started with a quarter of the fuel it needs, a campfire cooks without carried fuel, and a fuel added by a data pack is used when it is at hand.

## [0.233.8] - 2026-11-24

### Fixed

- When hunger interrupts an order, the companion no longer eats the raw food or wheat that order still needs: it finds another meal while one exists, and when none does it feeds itself and says that it used stock set aside for the queued work.

## [0.233.7] - 2026-11-24

### Fixed

- A queued plan edited after a reload, or by someone other than whoever queued it, still runs every action the edit leaves in it instead of stopping the whole plan at its first step.

## [0.233.6] - 2026-11-24

### Fixed

- A repair the companion was still preparing no longer applies after you reorder or reprioritise the queued work, or after an edit changes who has to do it: the stale repair is dropped and the companion plans again against what is queued now.

## [0.233.5] - 2026-11-24

### Fixed

- A long task interrupted by a save no longer gets a fresh time limit after the world loads: it resumes with the working time it had left, so a task that was nearly out of time finishes or reports the timeout instead of running on for another full period.
- Suspended or offline time still does not count against that budget, and the saved task keeps the limit it started under even if the server's timeout setting changed while the world was closed.

## [0.233.4] - 2026-11-24

### Fixed

- An acquisition interrupted by a restart continues as the same order: gathering or crafting at a station picks up from what the companion now carries and keeps the steps queued after it, instead of reporting one finished step as a finished order.
- Leaving out the `explore` option and writing `explore: true` now behave the same after a load, so the companion searches exactly as far as you asked.
- A resource search that was running when the world was saved is stopped with the reason instead of being restarted with a fresh budget, and a batch order that was gathering its material is rebuilt the same way as a single-item order.

## [0.233.3] - 2026-11-24

### Fixed

- Changing the arguments of a step a plan is waiting on no longer risks the whole queue after a reload: the edited step and the plan's own saved progress now stay in step, so the edit runs once, the plan's finished steps stay finished and unrelated queued work comes back.
- A world saved by an older version with that inconsistency now loads instead of losing its queue, and if one plan's saved step cannot be matched to its job at all, only that plan is stopped with a visible reason while the rest of the queue keeps working.

## [0.233.2] - 2026-11-24

### Fixed

- Forgetting the companion's learned language in the memory menu now really forgets it: the next message you write in that language is learned again immediately instead of being ignored for the rest of the session.
- A language changed outside the conversation, such as by clearing the companion's memory or editing the saved record, is honoured from your next message on, and a real language switch still needs three messages in a row.

## [0.233.1] - 2026-11-24

### Fixed

- Conversation lines older than the configured retention period now disappear everywhere at once: from the companion's `recent_chat` answers, from an open memory panel and from a new diagnostic export, and the next save rewrites the transcript file without them, even when nobody has spoken since the window passed.
- A transcript loaded after a long break, or after you shortened the retention setting, no longer shows exchanges that already expired; the lines that remain keep their numbering.

## [0.233.0] - 2026-11-24

### Added

- Mining orders now plan against the remaining durability of the tools the companion carries: a nearly worn pickaxe with a compatible spare completes the whole order, and without a spare the companion prepares a replacement before setting out instead of stopping after a few blocks.
- A mining trip for a material keeps a little tool life in reserve for the walk there, and a block whose drop needs a tool the companion does not carry is no longer broken at all.

## [0.232.7] - 2026-11-24

### Fixed

- When you edit or delete a remembered fact, the companion's search data for it is dropped at that moment instead of lingering until each speaker's next message, so one player's views never keep words from a fact that no longer exists while another speaker asks something.
- A fact cleared in bulk, or replaced while the companion was still preparing a search, is never listed back from memory.

## [0.232.6] - 2026-11-24

### Fixed

- A visit to a remembered deposit no longer erases it when the companion cannot see it: only a block a fresh, complete look proved gone or replaced is forgotten, while a block hidden behind a wall, in an unloaded chunk or still being checked stays known.
- A spot the companion already failed to see the deposit from is not checked again right away, and opening the sightline lets the same place be used again.

## [0.232.5] - 2026-11-24

### Fixed

- When the companion plans follow-up work, it now only counts what the same goal or the same job actually proved, so a delivery made for one request no longer reads as stock another request can rely on.
- A count of items the companion was merely carrying is checked against what it really has now: gone items are not quoted, and a partly used stack is reported with what remains.
- A trusted helper's plan may cite that work, while a guest's never does.

## [0.232.4] - 2026-11-24

### Fixed

- Asking where a resource comes from now says when its recipe chain was too deep to finish: the answer keeps the sources it did verify and warns that others may exist, instead of reading as if nothing else could provide it.
- A resource search that ends without a find now mentions that its source list was incomplete, so "can't get it here" no longer stands in for "I stopped looking".

## [0.232.3] - 2026-11-24

### Fixed

- Asking the companion to show how it would get something now names the search it may run and refuses an expedition the asker is not allowed to order, so a plan shown to a trusted player no longer promises a trip the companion would never make.
- A preview now marks a search it could not verify yet instead of presenting it as an ordinary step.
- When the companion works out whether something can be made where it stands, it no longer counts a tool or a workbench that would itself need a search trip.

## [0.232.2] - 2026-11-24

### Fixed

- A message that has nothing to do with anything the companion remembers no longer drags old facts into its memory block, so it stops answering from memories the current line never touched.
- When a job fails, the companion now looks for the goal and the problem in what it remembers, so a saved note like where the pickaxe is kept can actually be recalled for the order that needs it.

## [0.232.1] - 2026-11-24

### Fixed

- When one message both corrects and restates how you want to be called, or what you like, the companion now keeps what you said last instead of whichever phrase its reader happened to check first.
- A short refusal such as "I don't." no longer hides the name you give in the very next sentence.

## [0.232.0] - 2026-11-24

### Changed

- A batch that needs a material several recipes accept, such as the stone for a tool set, now gathers it from the best sources it can reach and spreads the amount across several sources when one cannot cover it. Stone in a chest nearby is used before a trip that would have to search for more, and a source that holds only part of the amount is no longer skipped.

## [0.231.2] - 2026-11-24

### Fixed

- Getting an item out of a very large recipe book no longer ends with "can't get … here" when the search simply ran out of planning work. The companion now says it stopped at its planning limit, reports what it spent, and keeps looking at other ways to make the item instead of writing it off as unavailable.

## [0.231.1] - 2026-11-24

### Fixed

- A trusted player's failed plan is now repaired under that player's own instructions: the planner no longer receives the owner's private address or companion description, and the repaired steps still run as the player who asked for them.
- If a player's trust is withdrawn while the planner is still answering, the repair is dropped instead of being queued for someone who may no longer run it.

## [0.231.0] - 2026-11-24

### Added

- A follow-up like "build the second one over there" now reaches the planner with the conversation you had and what the companion remembers, plus the block you were looking at, so it builds the variant you discussed in the place you meant instead of guessing.
- When nothing in the conversation, the companion's memory or what you are looking at settles what a follow-up refers to, the companion asks you one short question and queues nothing, rather than starting work on a target it invented.


## [0.230.5] - 2026-11-24

### Fixed

- A paused order no longer makes the companion fetch things on the side: while the plan or the step is held, no
  gathering is started for it, and fetching already under way pauses with it and resumes from the same place.
- A player whose trust was withdrawn no longer gets gathering or container access started for their order; the step
  simply waits, and an order the owner can still run is served normally.
- Cancelling a step now also stops the fetching started for it instead of letting it finish in the background.

## [0.230.4] - 2026-11-24

### Fixed

- An order whose optional step could not be done now carries on with the rest instead of stopping to ask: a step you
  skip, one whose condition turned out not to apply, and one that failed because the order allowed it are each
  reported as left out, with the reason, next to what the other steps actually did. A later step that needs the thing
  the left-out step was supposed to produce still waits and says what it is waiting for.

## [0.230.3] - 2026-11-24

### Fixed

- A plan that pauses because the companion has to fetch something first now carries on by itself once that is fetched:
  the original step starts, in its original place, without asking for the same thing twice. If fetching fails, the plan
  says which step it is waiting for instead of forgetting why it stopped.

## [0.230.2] - 2026-11-24

### Fixed

- Merging queued steps no longer folds work that has to stay separate: a step waiting between two others keeps its
  own turn, two orders from different owners are never combined, and brewing steps merge only up to the three bottles
  a stand operation can take, so a merged order is never rejected when it starts.

## [0.230.1] - 2026-11-24

### Fixed

- A transfer or a furnace batch that fails partway no longer takes its items twice: its retry continues from what the
  failed attempt already withdrew or loaded. An attempt that crashed before it could record anything waits for your
  decision instead of repeating an action that may already have changed the world, and the same progress survives a
  reload.

## [0.230.0] - 2026-11-24

### Added

- The Tasks tab now opens a long history row in place: a stopped task leads with the blocker and the next step it
  would take, followed by the rest of its report, so you can see why the bread never arrived without reading the
  whole sentence. A task that ran out of time has its own "Timed out" label instead of a plain failure.

## [0.229.0] - 2026-11-24

### Added

- You can ask to see a plan before any work starts ("make a plan for a house, do nothing yet"): the companion shows
  the steps it would take, starts nothing, and waits. Say go ahead and that plan is queued as it was shown; say
  anything else and it is dropped. A plan shown this way cannot be replaced by the model talking itself into work.
- Spoken commands now tell you what happened to them: a green "Sent to your companion" confirmation when the line
  reaches it, and a specific notice when it does not — the command was too long, the companion could not take it that
  fast, you have no companion nearby, it is too far away, or there is no connection to the server. A spoken command
  that is too long is never shortened into a different order.
- A reloaded batch that is already cooking, or a transfer that already took its items, now carries on from where it
  stopped instead of starting over, so nothing is loaded into a furnace or withdrawn from a chest twice.

### Fixed

- An order that was queued but never started now says why: if the step is refused when it is finally due — its tool
  is gone, your permission was revoked, or the request no longer fits the world — the Tasks list gets a failed row
  naming the step and the reason, the companion hears about it on its next turn, and the next queued order still runs.
  Nothing is built, moved or spent by the refused attempt.
- A planned order that stops halfway now says what it really did: a delivery that handed over three of eight wheat and
  then lost you reports the failed step and the counts, both in the plan notice and in the Tasks tab, so the next try
  asks only for the five that are left instead of starting over.
- The companion no longer treats talk about trading as permission to spend. A quoted line, a refusal ("don't sell my
  wheat"), a hypothetical, advice or a question ("should I buy a map?"), and a plan it has only shown you, all leave
  your items alone; a trade goes through only after you plainly tell it to buy, sell or barter.
- Two voice commands spoken one after another are both delivered, in the order you said them, even when the second
  one finishes recognizing first; a recording still being recognized is no longer thrown away when you start the next
  one, a settings change still drops it, and at most three can wait, with a clear notice for the fourth.
- A chest that is full of one item but has a stack with room left in it now takes more of that item, and a chest whose
  contents were recorded before the mod counted its slots is no longer treated as empty: the companion opens it, sees
  how much room it really has, and moves on to another chest instead of leaving your items in the wrong place.
- When a full inventory needs room for a gathering or crafting order, the companion now walks to a chest and opens
  it like a player instead of putting items into a container from a distance: a locked, blocked or unreachable chest is
  left untouched, a second one is tried, and the container that received the extra stack is remembered so you can find it.
- Moving items between two containers now delivers exactly the stacks it took out: a tag such as `#minecraft:planks`
  moves the source's birch while the companion's own oak stays in its bag, a target that can hold only part of the
  move returns the rest to the source and reports how much arrived, and after a reload the withdrawn items — not
  whatever the bag happens to match — are the ones deposited.
- A condition about elapsed time or walked distance now measures that plan's or that step's own progress:
  an order given in a long-played world no longer counts the world's age, two queued plans keep separate
  clocks, walking through a portal is not counted as travel, and after a reload a partly walked route needs only
  the distance that is left.
- A condition about nearby blocks now answers about the place the companion actually stands in: walking away, changing
  dimension, breaking the last matching block or placing a new one changes the answer at once instead of reusing a
  stale one for a few seconds. A large search that cannot cover the whole area in one tick waits and says it cannot
  tell yet rather than claiming nothing is there.
- A step that waits for another plan or goal to finish now runs when that plan or goal completes, even after it has
  left the active list and after a reload, instead of waiting forever at exactly the moment its prerequisite was met.
  A plan that waits on itself is refused with a clear error.
- The companion no longer acts on a condition it cannot check yet. If a plan asks "is this block there?" about a
  place that is not loaded, it waits and says so in the task panel instead of taking the opposite branch, skipping the
  step or repeating work; once you load the area it picks the right branch, once.
- An urgent conditional order such as "if I have diamonds, make a pickaxe, otherwise keep tidying" now starts as
  soon as it is the most important work at hand, instead of waiting behind every queued chore that can already run.
  While its condition cannot be met yet, those chores still go ahead.
- Pausing a plan or a single step now stops the action that is already under way at the next tick, so the companion
  no longer says it paused and then places another block or moves another stack. Other ready work can go ahead while
  the paused action keeps its place, and it continues from where it stopped when you resume it. A deferred conditional
  step is now neither done nor skipped until its delay and condition have passed.
- Pausing or resuming one piece of work no longer takes hold of another that happens to carry the same number. A plan
  and an unrelated single job can now be paused, deferred, resumed and finished independently, and that stays true after
  a reload, where an older save that could mean either one keeps both held and says which numbers it could not tell
  apart.
- Correcting the companion no longer has to wait for an answer you have already replaced: "no, build it out of
  stone" drops the reply still being written and starts again from the correction, instead of the old plan being
  carried out or the correction being answered with facts that no longer apply.
- A job failing in the background no longer costs you the answer to an unrelated question. The failure is reported
  the next time the companion speaks, rather than replacing a reply about something else with a second model call.
- When a reload leaves the companion unable to tell what it already did, it now stops that one job and says so,
  instead of quietly repeating the request and moving your items a second time.
- Withdrawing a player's trust now stops the work they already gave: the companion puts down a task that player
  started, so nothing more happens in their name after you untrust them.

## [0.226.7] - 2026-11-24

### Fixed

- "Mine this block" now means the block you were pointing at when you said it, even if the answer arrives late and
  you have already looked elsewhere. The companion acts on that block and leaves the one you later looked at
  untouched; if the block was replaced in the meantime, or the companion ended up in another world, it says so and
  mines nothing rather than digging up whatever is there now.

## [0.226.6] - 2026-11-23

### Fixed

- "This block", "where I stand" and "save this spot" now always mean the player who said them. When that player has
  left or is out of reach, the companion says so or asks for coordinates instead of quietly using your aim or its own
  feet, so a guest's order can no longer describe or save something in your place.

## [0.226.5] - 2026-11-23

### Fixed

- "Come to me" no longer sends the companion walking toward your coordinates in the wrong world. If you cross a
  portal while the order is waiting, it says it cannot cross dimensions and stays put instead of digging or building
  toward numbers that mean something else here; an ordinary walk in the same world works as before.

## [0.226.4] - 2026-11-23

### Fixed

- The companion can no longer start work it was not offered for that request. A tool call that arrived from earlier
  conversation or from another turn is refused with an explanation and nothing happens, instead of a walk, a
  build, a trade or a saved skill starting out of context; when the tool exists but its group was hidden, the reply
  says which group to ask for first.

## [0.226.3] - 2026-11-23

### Fixed

- The Tasks tab now says what went wrong when a queued step is waiting for another attempt: beside the countdown the
  row keeps the reason the last attempt failed, and that reason stays visible once the retry is ready to run again.

## [0.226.2] - 2026-11-23

### Fixed

- Saying a short order out loud now works the way typing it does. "Stop", "follow me", "stay" or their Russian
  equivalents spoken through push-to-talk or the wake word take effect at once, without a model request, so they no
  longer wait for the provider or fail while it is offline. Anything else you say still goes to the model as before.

## [0.226.1] - 2026-11-23

### Fixed

- A companion interrupted in the middle of a walk, jump or swim now stops where it is. When an urgent order replaces
  queued work, when a fight, a meal or a self-care moment takes over, or when you open its inventory, it no longer
  finishes the step it had already started and does not slide on afterwards; a fall or a float at the surface still
  finishes.
- The interrupted work resumes from the place the companion actually stands, so a walk, a climb or a swim picks up
  where it was left rather than where it would have been.

## [0.226.0] - 2026-11-23

### Fixed

- A companion you paused stays paused after the world is reloaded and after you log back in, instead of quietly
  going back to work the moment the game starts.
- Logging out now stops the companion where it stands. It no longer finishes the walk, leap or swim it had already
  started while you are away, and it picks that work up when you return.
- Stopping or clearing work also cancels a task the world was still waiting to resume, so the companion cannot start
  it later on its own.

### Changed

- The companion menu now says why no work is running — paused by you, owner away, a temporary hold such as combat or
  self-care — instead of leaving the idle state unexplained.

## [0.225.0] - 2026-11-23

### Changed

- Asking for a half-built structure again now carries the new instructions instead of ignoring them. Options given on
  the resumed build — clearing the site, gathering missing materials, the parts to build — apply to the rest of the
  work, while an option left out keeps the saved value, so repeating the call simply continues. A different `facing`
  is refused once the build has already placed something, and says how to start a new one instead of turning it.
- Building the last preview of an interrupted structure now follows the previewed options rather than the ones the
  interrupted run started with.

## [0.224.0] - 2026-11-23

### Added

- A structure preview now describes exactly the build it is asking the owner to approve. `preview_structure` takes
  the same clearing, gathering and parts options as `build_structure`, bills only the blocks that are still missing,
  and shows the outline of the selected parts. The new `build_structure` option `use_preview=true` builds that previewed
  site and those options, even if the companion has walked elsewhere in between.

## [0.223.2] - 2026-11-23

### Fixed

- A full bag no longer turns a finished furnace into a drop on the ground: the companion keeps what fits, leaves the
  rest in the furnace, and says how many items are still there. Collecting and waiting out a smelt both report a
  blocked result instead of claiming an output that never reached the bag.
- A campfire now counts only the food it cooked. An unrelated item lying next to the companion is no longer picked up
  and counted as smelting progress.

## [0.223.1] - 2026-11-23

### Fixed

- Two furnaces at the same coordinates in different dimensions no longer overwrite or clear each other's job.
  Collecting waits for, and reads, only the furnaces in the companion's current world; a job in another world is
  named as a blocker instead of being read through an unrelated block at the same spot. A station that was replaced
  or now holds a different item is reported and left untouched rather than collected as the job's result.

## [0.223.0] - 2026-11-23

### Added

- A reply now reaches the players the conversation is meant for: typed chat is public, push-to-talk and its
  reply stay private to the speaker, and anything the companion starts is heard nearby. The recording HUD says
  that push-to-talk is private.

### Changed

- A circle around a point or a mob now reports the waypoints it really reached. A blocked arc gets one wider and one
  narrower safe bypass and, when those fail, the result says how much of the requested orbit was covered instead of
  claiming a complete lap.
- Smelting a large batch no longer lets the plan move on with nothing collected: when the next step needs the
  result, the companion stays at the furnace until the finished items are in its bag. Asking it to collect waits for
  the furnaces it loaded instead of coming back empty, and names a furnace that was removed, ran out of fuel, cannot
  be reached or is still cooking at the deadline.
- A batch the stations cannot all take no longer counts as loaded: the answer says exactly how many items never
  started and why, and a load-and-leave request still starts everything it was asked to start.

### Fixed

- Fetching an item from storage now tries the nearby containers in turn instead of stopping at the first empty,
  locked or protected one, and takes an amount split across several containers in one trip.
- A bed or door that the game placed half-orientated is now repaired and checked as one pair before the companion
  counts it; a blocked or protected neighbour makes the build report it instead of leaving a stray bed half behind.

## [0.222.0] - 2026-11-23

### Changed

- A goal now keeps the order that created it and must account for every requested item, quantity, recipient and
  requested build part before it can be finished; a free-form criterion no longer counts as proof on its own.
- Delivering an item is proven by the companion's own hand-over rather than by stock the owner already had, and a
  partial owner pickup is reported separately from the share the companion keeps.

## [0.221.10] - 2026-11-23

### Changed

- A world with many companions no longer stutters at startup: saved companions are restored a few at a time per tick instead of all at once, and stale test worlds can no longer make a test run look reproducible.
- Exploring more companions no longer grows the terrain-sampling work each window: at most four companions are sampled per pass in a stable rotation, and each still keeps its own eight-column budget.

## [0.221.8] - 2026-11-22

### Added

- Incoming help and handoff requests show their conditions and accept or decline actions. Use `/friendai coordination` to see live requests again.
- Release verification exercises real client connections, appearance and voice reconnect with scripted audio, plus a launch with optional menu integrations disabled.

### Fixed

- Handoffs check both inventories and the meeting point before moving the full offered quantity.
- Leading animals reports blocked routes and animals that cannot catch up. Cancelled work returns only leads still attached by that task, and fence ties respect protection.
- Extinguishing a moving mob follows its identity and verifies that its fire is out.
- Reopening the companion menu during throttling keeps the subscription active. Losing operator access clears cached diagnostic text.

## [0.221.7] - 2026-11-22

### Fixed

- Plans attach only to the matching goal requested by the owner. A delayed planner response cannot attach to a changed or replaced goal.

## [0.221.5] - 2026-11-18

### Fixed

- Tool calls and queued plans validate nested arguments and reject non-finite numbers. Fire and honey tasks reject incomplete coordinates before selecting a target.
- When asked to turn off a powered button, the companion waits for vanilla release. Lever tasks still verify the state after a single use.
- Abandoning a goal with an explanation now records why it ended in goal memory and the teaching outcome.
- Custom skin updates save the image and model type together. Upload validation, saved skin recovery and viewer disk reads run off the server thread.
- Brewing reports how many potions reached the companion's inventory, what remained in the stand and what each batch used. Station tools report required and spent levels separately, and the inventory tool shows XP and equipped items.

## [0.221.4] - 2026-11-18

### Fixed

- Delivery diagnostics identify missing or reserved stock, an unavailable owner, a blocked route and a failed handover.

## [0.221.3] - 2026-11-18

### Fixed

- The companion rests beside its owner when no useful work is ready. Free-time status shows rest, waits and blocked needs. The watchdog no longer repeats idle messages or bypasses the director's retry limits.

## [0.221.2] - 2026-11-18

### Fixed

- Task history distinguishes cancellations and timeouts from other failures. Cancelling work no longer triggers failure recovery, and inventory changes count as task progress only when the task records the work.
- Item acquisition forgets a remembered resource site after directly confirming it is empty. Unreachable, obscured or unloaded sites remain in memory.

## [0.221.1] - 2026-11-18

### Fixed

- A stalled model reply ends at the configured request timeout, even if the reply has already started streaming. An invalid provider completion reports an error so the companion can answer the next message.

## [0.221.0] - 2026-11-16

### Added

- **Simple Voice Chat** in Settings → Voice → Synthesis (`voice.tts.playback`, Auto by default): with the optional Simple Voice Chat mod installed and connected, the companion's spoken replies play through it from the companion's position, so Sound Physics Remastered adds reverb and muffles the voice behind walls, and the wake word listens to what you say in voice chat instead of opening the microphone a second time. Remove the mod, or disconnect, mute or switch off voice chat, and the built-in output and microphone take over on their own; Off never uses the mod.

## [0.220.2] - 2026-11-15

### Fixed

- The companion waits to land before plotting a walking route, turns toward its first step before walking and keeps moving through vertical descents.
- The companion centres itself over the supporting block before jumping to place scaffolding, so it can start the climb from the edge of a ledge.
- If a scaffold block is protected or unreachable, the companion still removes the other scaffold blocks it can reach and reports any that remain.
- In Creative mode, the companion can fly upward inside a one-block shaft to place a block below itself.
- At night, the companion only starts a shelter reflex when it has a known home to head to, torches and a dark interior to light, or enough blocks to build and enter a shelter nearby. Missing torches no longer prevent it from eating when its health is low.

## [0.220.1] - 2026-11-15

### Changed

- The planner gets 40 seconds per call instead of 20, so a slower planning model can finish instead of leaving the companion to its fallback.

### Fixed

- A planner call that runs past its timeout is retried like any other transient provider fault instead of ending the shift on the first timeout, and the companion says the planner did not answer in time instead of telling you to check the API key.

## [0.220.0] - 2026-11-14

### Added

- Asked for an item it does not carry, the companion first looks through the chests and barrels within sixteen blocks that it has not opened in the last five minutes, and takes the item from the one that holds it, before deciding it must craft, mine or hunt it. The new `check_containers` order does the same on request.
- For five minutes after the companion opens a container it still sees what you put in or take out; after that it remembers the contents as possibly out of date and says so, until it looks again.
- A generated house takes `"windows": "none"` for solid walls and `"door": "none"` for an open doorway, so "build a small plank house" no longer stops for a missing door and glass panes.

### Fixed

- The companion waits to land before jumping onto scaffolding, so a tower build can continue after approaching the pillar over a step. If a scaffold occupies a planned cell directly under its feet, it checks the landing before taking the scaffold down.

- The companion now notices dead bushes, flowers, saplings and other thin plants its eyes pass over, so "take the bushes we are standing on" finds them instead of answering that there are none nearby. A plant behind a wall stays unseen.
- An idle companion near a villager or wandering trader it cannot reach no longer walks to it every ten seconds and no longer interrupts the conversation to report it; it checks each trader's offers at most once every five minutes, quietly.
- The companion breaks a cactus from a safe distance. It used to look for a place to stand for minutes and give up, because the cells right beside a cactus hurt.
- A companion respawning at the world spawn no longer suffocates when that spawn lies inside sand or stone, as it often does in a desert; it appears on the nearest free surface instead.
- Flowers, grass, crops and other thin plants are noticed whenever the companion's line of sight passes over them, and "pick the flowers" or "find a cactus" can now search the surroundings instead of failing with "no search strategy".
- Asked about a block "near us" that stands a little farther than the model looked, the companion is told where the nearest one is instead of answering that there is none.
- The lighting skill now says plainly that it placed no torch on ground that is already lit and points to placing the torch directly, so "put a couple of torches here" in daylight is not answered with a promise and nothing placed.
- The obtain skill tells the model that plain "stone" means cobblestone and iron ore means raw iron, so these orders no longer fail looking for the smelted block or for ore only Silk Touch can keep.
- "Chop some wood" right after the companion was summoned looks around for up to fifteen seconds before saying there is no tree, instead of giving up after five beside an oak in plain view.
- An order is no longer swallowed by a plan whose conditions skip every step ("if you have a pickaxe, mine stone" for a companion without one): such a plan is refused when it is queued, so the companion plans the work again instead of reporting success with nothing done.
- "Get some stone" no longer fails with "exploring is off" right after a summon: the obtain skill tells the model to keep exploring on unless the player forbids leaving the spot.
- One-step orders such as "get some stone" or "get iron ore" are no longer sent to the planner as if they were several jobs: a single word now counts as one kind of work, even when two vocabulary entries match it.
- "Make some planks" or "plant carrots" are no longer taken for a request to draw up a plan; "plan", "then" and the other ordering words count only as whole words.
- "Bring me eight planks" now ends with the planks handed over: the companion sees its giving tools for "bring" and "fetch" orders, and the obtain skill tells it to queue the hand-over after getting the item.
- "Plant wheat" with a hoe and seeds beside water now hoes the grass and sows it: naming a crop for a farm pass tills soil next to water unless told not to, where it used to answer "nothing to do".
- Taking an item from storage during an obtain order goes to the chest the item was seen in, not to whichever chest is nearest.
- The companion no longer stops remembering the chests it opens once it has looked at a lot of the world: the oldest memories make room instead.
- A farm pass that finds nothing in its radius, and its preview, now say where the nearest ripe crop, empty farmland or soil beside water is, so a too-small guess around the companion is corrected instead of ending the order.
- Asked about a block it has not seen yet, the companion takes a bounded deliberate look and records only what its eyes reach; if the look cannot finish, it says so.
- A mining order takes a bounded deliberate look for unseen targets within its requested radius before searching farther away.
- "Plant wheat" with nothing to plant right around the companion now walks to the nearest grass by the water within sixteen blocks and plants there, instead of asking whether it should.
- "Pick the flowers" or "clear this sand away" no longer stop after one block: an order with no number takes every matching block in view (the new `all_nearby` mode of mining), and a job that was asked for fewer says how many are still in view.
- Right after finishing a job the companion reports on it and can carry the order on, instead of opening small talk in the same breath and asking whether to continue; its own subjects now wait ten seconds after a job's report.
- A farm pass without a specified centre can walk to the nearest soil; explicit coordinates and remembered places keep the pass within their requested area.
- "Harvest the wheat" takes the whole field when the plot lies on the edge of an unbounded pass: the pass follows the field for up to three more passes instead of taking two ears and saying nothing ripe is left.
- The companion wins a fair melee fight: its sword now recharges on every tick of the fight, as a player's does, instead of only while the enemy is in reach, so a husk that kept knocking it back no longer out-hit an iron sword and killed it.
- The companion no longer destroys an ore it cannot harvest: told to mine a diamond (or any valuable block) while carrying only a wooden pickaxe, it now refuses, leaves the ore whole and says it needs a better pickaxe first, where it used to break the ore and lose the diamond.
- "Dig a 3x3 pit, 2 deep" digs two layers of earth: a shaft down started from where someone stands begins with the ground under their feet, where it used to spend its first layer on air.
- A second resource search in the same order no longer fails on its first step: resuming a search that had already started skipped straight to "nothing left to search", so getting a stone tool set from buried stone sometimes stopped halfway.
- "Find something to eat", "I'm hungry" and their Russian forms now show the food tools, so the companion hunts the cows beside it instead of asking for cooked meat it cannot make and giving up.
- "Stop, that's enough" in the middle of a long job now sticks: an unfinished goal no longer wakes the companion a minute later to start the same work again. The goal waits until you give new work, and `/friendai stop` does the same.
- The companion now mines a block that stands on or beside sand, red sand or gravel — a dead bush in the desert, an ore next to gravel — and sand or gravel itself. Such a block used to be reported as unreachable after a long wait. Only a falling block directly over the companion's own head is still left alone.
- A number or an on/off value the model wrote in quotes (`"count": "2"`) is accepted in a tool call, a plan step and a queue edit instead of failing the order.
- When the model calls a tool that was hidden for the current message, the companion loads that tool's group for the rest of the turn, so a refused call can be repeated correctly instead of failing again and again.
- Russian orders with "take", "pick up", "chop", "mine" and "collect" verb forms, and English "take", "grab", "cut" and "break", now keep the gathering tools available; "eat" and "sleep" orders show the eating and sleeping tools.

## [0.219.0] - 2026-11-14

### Changed

- Gathering now measures what the next step really needs before deciding that space is short: it counts the room left in a stack it is already carrying, the slot an ingredient frees when the recipe consumes it, and the expected drop of a mined block.

### Fixed

- The companion no longer reports a full inventory while a carried stack still has room for the item it is about to gather, so a 63-item stack takes the 64th without opening a chest.
- Crafting no longer stops in a full bag when the recipe consumes the very stack its result will occupy.
- When a step genuinely needs a free slot, the companion moves only the unrelated stacks it must into a nearby container instead of unloading the rest of the bag.

## [0.218.0] - 2026-11-14

### Added

- The companion now remembers the last few lines of your conversation after a restart, a death or a re-summon: a follow-up like "and the other one?" can refer to the exchange just before it. Only lines you actually heard are restored, at most four exchanges, and clearing the conversation in the memory tab removes them for good.

## [0.217.0] - 2026-11-14

### Changed

- A request can no longer overflow the model: the system prompt, the recent conversation and the tool descriptions now share one conservative budget, the oldest finished exchanges and optional tool groups give way first, and a request that still cannot fit is answered with one clear line instead of a failed network call.
- A plan the companion queues without saying anything is acknowledged once and starts immediately, without an extra round trip to the model.

## [0.216.1] - 2026-11-14

### Fixed

- The companion no longer says that work started before the tool call that starts it is accepted: a reply that arrives with tool calls is spoken only after every call succeeds, so a refused order is answered by what really happened.
- Streamed speech no longer announces a start before the call is accepted; only ordinary conversation streams its first sentence ahead of the complete answer.
- A successful step inside a plan is no longer narrated separately: the plan's final result is the one line the owner hears, while direct tasks, failures and blockers keep speaking.

## [0.216.0] - 2026-11-14

### Changed

- Repeating the same failing tool call in one answer no longer repeats the work: an identical call is retried once, then reports the earlier failure and asks for different arguments or a changed world.
- `excavate` now says when a requested count was larger than the region and what number it actually mined to.
- Tool guidance now explains when to use `find_blocks`, `known_resources` and `search_resource` instead of one another, and that handing items to the owner is a delivery, not storage.

## [0.215.0] - 2026-11-14

### Changed

- `find_blocks` now says what it actually knows about each listed block: whether it is observed now or only remembered, how old the sighting is, whether its chunk is loaded, and whether a stance could start it today.
- A failed mining or excavation job now names the exact cause in its result — an obstructed way back, missing support blocks, a stance that cannot see the block, or a target that cannot be taken — instead of only "unreachable".

## [0.214.4] - 2026-11-14

### Fixed

- A blocked job can no longer spawn a chain of unrelated jobs. After three failed attempts without a new fact the companion stops starting work for it, says in one line what blocks it and asks the owner for a decision; a changed world fact, an applied repair or the owner's own answer lets it try again.

## [0.214.3] - 2026-11-14

### Fixed

- A dig that cannot be safely exited now says why: the companion names the exact step of the way back it refused — a stale or unloaded route, a blockade in the tunnel or missing support material — instead of reporting one vague "return route blocked or unknown".
- A companion that failed to reach one kind of stone now tries another valid stone or a different site instead of digging the same unreachable hole again, while still retrying a source that is the only way to get the item.

## [0.214.2] - 2026-11-14

### Fixed

- A companion that is pressed against a wall, pushed sideways or shuffling in place no longer looks like it is walking: it notices the missing forward progress within half a second, tries a jump, and then finds another route instead of waiting out the step.

## [0.214.1] - 2026-11-14

### Fixed

- The companion no longer confuses worlds: a "welcome back" line is said only in the world the owner actually left, and a dismissed or reloaded companion stops holding on to the surroundings it saw last session.

## [0.214.0] - 2026-11-14

### Changed

- A resource search now survives a restart: the companion continues the same trip with the budget it already spent instead of starting over or giving up, reacquires only the chunks its next leg needs, and walks home with a find it had already made. A save written before this change still retries the search without resetting its spend.

## [0.213.2] - 2026-11-14

### Changed

- Several things that used to run in one server tick now share it: a second open companion menu no longer rebuilds every snapshot at once, a large owner-record save is spread over several ticks, and the companion menu and the perception tool reuse one detailed look per tick, so a busy world stays smooth while the menus and saves stay current.

## [0.213.1] - 2026-11-14

### Changed

- Stopping the companion's speech now takes effect at once: the reply that was being synthesized is cancelled instead of being left to finish and delay the next one.
- A voice service answer is read in bounded pieces and refused as soon as it grows past the limit, so an oversized answer can no longer stall the game while it is buffered.

### Fixed

- Holding push-to-talk no longer has its recording cut short while the wake word is armed.
- Starting, stopping and closing the microphone no longer runs on the game thread, so a slow audio device cannot freeze a frame, and a read that was already under way cannot leak into the next recording.
- A microphone that cannot be opened is reported once and retried later instead of failing again on every tick.

## [0.213.0] - 2026-11-14

### Added

- `set_routine` accepts `report: true` when the owner wants to be told after every successful run; a routine is quiet on success by default.

### Changed

- A scheduled routine now runs when its time comes even if a queued order is only waiting on the world, a retry or your decision, which used to postpone it indefinitely; work that can start right now still goes first, and the companion's pause still stops everything.
- A routine that fails tells you once with the reason instead of repeating the same line every time it runs, and the next success clears it.

## [0.212.4] - 2026-11-14

### Changed

- A large build no longer freezes the game while the companion checks the site: it reads the footprint a small slice at a time and reports whether it is checking the site, gathering materials or placing blocks.

### Fixed

- The companion saves its build progress in the background, so a big scaffold no longer stalls the game to write the resume file, and a save that fails no longer stops the build.

## [0.212.3] - 2026-11-14

### Fixed

- A companion that stops following its owner, because the owner logged out, changed dimension, or can no longer be found, releases the chunk its long-distance route was keeping loaded instead of holding it until the lease expires.

## [0.212.2] - 2026-11-14

### Changed

- The activity log distinguishes an ordinary progress sample from an intentional wait or a stalled task, and records how long a turn took, how long the provider took to answer, how long work ran before progress, and how long work ran before it was cancelled.

### Fixed

- A companion waiting quietly within its follow distance is no longer reported as making no progress.

## [0.212.1] - 2026-11-13

### Fixed

- Underground acquisition immediately recognizes loaded blocks face-adjacent to the companion's successful excavation, even when the geometric sight queue is full.

## [0.212.0] - 2026-11-13

### Changed

- The companion can gather a complete tool set in one shared batch, prefer useful reachable resource sites, return safely from below ground, and deliver the owner's share while keeping its own.

## [0.211.3] - 2026-11-12

### Fixed

- The companion centers itself before pillaring up, so a neighboring overhang no longer blocks a jump from a clear shaft.
- Underground searches can try another safe descent after a blocked step. Excavation reports unfinished cells and keeps fallback digging within the depth of the work.
- A carried crafting station can use a valid adjacent spot beneath a canopy.
- Greetings and recovery events send fewer tools to the model. A newly failed task updates the reply before the companion reports or acts on stale information.
- Plan recovery explains why an automatic replacement was skipped and guides the companion through repairing the existing queue. Planning instructions cover each requested delivery and distinguish blocks from their drops.
- Task logs retain final summaries and link nested work to its execution. The server stream and its file header share a boot ID and use the actual world folder name.

## [0.211.2] - 2026-11-08

### Changed

- Task logs now explain progress, waits, mining refusals and uncollected drops. Server clock gaps name the interrupted task; periodic state records use progress events, with snapshots reserved for stalls.

### Fixed

- A staircase dug with `excavate` is now a walkable passage: it is always at least three blocks high and the companion carves it from inside its own cross-section instead of opening a side tunnel for every step.

## [0.211.0] - 2026-11-07

### Added

- `agent.plannerMode` chooses when the companion drafts a plan before acting: `auto` by default, `off` for no planning at all — owner orders, goals, troubled plans and free time then use the model or the deterministic fallback — or `always` to plan every actionable order, for diagnosis.
- `mine_blocks` searches once for a target it has not seen, and `obtain_items` accepts the `item` and `count` arguments described in its documentation.

### Changed

- The companion drafts a plan at most once per turn, before it answers, and never again after it has queued one.
- A goal the companion sets for itself no longer makes it stop to draft another plan before acting, so a simple order starts moving sooner.
- The planner's default timeout is 20 seconds (adjustable 5–120), and `agent.plannerRetries` now means the total planner send attempts; a plan the planner rejects is never sent again, while a transport fault inside one send is still retried by the HTTP layer.
- The companion mines an item it can mine instead of crafting it from a rarer ingredient, and a batch that cannot make a needed station tries the next recipe route instead of failing.

### Fixed

- A partly felled tree is reported as a success that names the logs left standing, instead of as a failure that hides the work done.
- An excavation that cannot reach its next cell digs down one safe cell, at most three times, before it gives up with a clear reason.
- A task that crashes now names its exception class and a redacted message instead of a generic error.
- Tool arguments written in their documented alias form are accepted in plans and queue edits, not only in a direct call.
- A long search for a block, or an excavation waiting on a stalled approach, no longer trips the progress watchdog as if it had stopped working; the ordinary task timeout still applies.

## [0.210.0] - 2026-11-07

### Added

- Plan repair understands the tools it plans with: the planner is told which plan it repairs, which step comes next, and each tool's exact argument format.

### Changed

- A streamed reply that stops before the provider finishes is treated as incomplete instead of being spoken or acted on, and stopping a reply now stops the provider request and any fallback it had started.
- The companion no longer asks the planner for a repair that could not be applied; it reports why the plan cannot be patched instead.
- A failed plan's repair now replaces the step that failed, so the plan can continue instead of staying stuck on the same failure.
- Retrieved memories name whose fact each one is, and the selected block stays within its text budget.

### Fixed

- A free-time plan drafted for a companion that died or was dismissed is no longer queued on the replacement body.
- Changed transcript limits apply to already open conversations instead of waiting for a restart.
- Every persistent store now reports a failed write or read-only protection in the companion log and in `/friendai diagnose`.

## [0.209.6] - 2026-11-07

### Fixed

- Resource searches can find a visible block even when an older remembered location is empty or hidden.
- A batch of crafts no longer repeatedly gathers the same missing crafting station.
- Routine recovery and achievement chatter no longer interrupt an active order unnecessarily.

## [0.209.5] - 2026-11-07

### Fixed

- Short trees that need a small climb are cut from the base instead of switching to the crown.

## [0.209.4] - 2026-11-07

### Fixed

- Small trees are cut from the base, and a tree log under the companion can be cut when the fall is safe.
- Streamed voice replies no longer repeatedly read growing fragments of the same sentence.

## [0.209.2] - 2026-11-06

### Fixed

- A companion can mine the last block of a column even when that block is the one it stands on, instead of stopping one block short.
- A companion that walks through a portal into another dimension no longer loses its place in the owner's index, and the trip reports the landing it actually got.
- A companion that respawns on its death spot now collects the drops there instead of reporting that it cannot get back to them.
- Water at the companion's own feet is put out instead of being reported as unreachable.
- A companion that cannot see a block it was asked to mine now says the block is covered instead of calling it unreachable.
- A companion told to reach a moving creature no longer stalls one step away from it.
- A companion following you no longer stops several blocks short when you stand over a hole or a drop; it walks to your side on your own level instead.

## [0.209.1] - 2026-11-06

### Fixed

- A task queued by a tool call without a player identity is no longer cancelled before it starts.

## [0.209.0] - 2026-11-04

### Changed

- Ordinary orders with enough context can be answered and queued in one model request. Complex orders may still use the preliminary planner; missing context, clarification and repair can require follow-ups.

### Fixed

- A speech failure no longer leaves the companion stuck thinking until you stop it manually.
- A plan the companion has already queued is no longer planned again.

## [0.208.5] - 2026-11-04

### Fixed

- The companion's replies are voiced again: a streamed reply now passes the owner-presence wrapper and carries a valid, fresh stream identity, so the speech client no longer drops it as stale or duplicated.

## [0.208.4] - 2026-11-04

### Fixed

- The companion no longer promises to put out a fire on you when it has no water to do it with; it says it cannot help instead of starting a task that fails at once.

## [0.208.3] - 2026-11-04

### Fixed

- After you die and respawn, the companion menu, voice input and companion settings keep working instead of going silent for the rest of the session.

## [0.208.2] - 2026-11-04

### Fixed

- Wood gathering now fells one whole tree before moving on, clears the leaves between it and a log, and leaves no half-cut trunk behind.
- A pointed log is taken down with its whole trunk, and a tree with long side branches is climbed from a column that reaches every branch.

## [0.208.1] - 2026-11-04

### Added

- The movement overlay shows excavation work: the cells still to dig, the current cell and the catch platform under a drop.

### Fixed

- The operator movement overlay no longer blanks intermittently: a brief server stall, a dropped request or one failed drawing call no longer hides the route and the block highlights for the rest of the session.
- Looking away from the work no longer hides its cells, and a task that reports both action targets and a work set now shows both instead of one replacing the other.
- A task whose debug information fails no longer breaks the overlay or the server tick, and switching the overlay on when the server cannot accept it says so instead of showing a switch that does nothing.

## [0.208.0] - 2026-11-04

### Changed

- **Show my companion through walls** now belongs to the world: each save remembers its own switch, it starts off in every world, and turning it on in one save no longer turns it on in another. Change it with the **Outline** switch in the companion menu or the **Companion outline** key; the **Display** settings no longer offer a second, client-wide copy.

## [0.207.0] - 2026-11-04

### Added

- The companion plans a multi-step order before it starts working, and keeps repairing a plan whose step failed instead of asking you after one attempt.
- An order to a companion whose last plan failed is now replanned even when you had set no goal, and a plan the planner cannot deliver falls back to the companion acting on its own.
- Route and planner decisions are recorded in the world log, so "why did it do that?" has an answer without reproducing the turn.

## [0.206.0] - 2026-11-04

### Changed

- `clear_area` walks to a water source instead of only taking the sources within arm's reach.
- One `clear_area` call is limited to five minutes of work and says how many cells are left for the next pass.
- `clear_area` picks up what it breaks instead of leaving the drops on the ground.
- The companion no longer claims that one `clear_area` call clears an area larger than it does.

### Fixed

- `clear_area` no longer stops clearing snow and stray blocks because some leaves were out of reach.
- Clearing an area that holds only lava, flowing water or water you asked to leave no longer reports the job as failed.
- `clear_area` no longer generates terrain to read an area that is not loaded; it reports the unloaded part.
- `place_block` at a target in unloaded terrain reports it instead of generating the chunks to look at it.
- `light_area` counts a torch you are holding and cannot be asked for an unbounded radius.
- `light_area` no longer spends torches on open, sunlit ground and no longer misses a dark spot behind a wall.
- Clearing a bare patch of ground no longer reports the job as failed because the block under the companion's feet was left alone.

## [0.205.1] - 2026-11-04

### Changed

- The companion no longer plans a leap from under a ceiling and no longer digs a step it cannot climb: a heading, a dug route and a rising swim are measured against what the body can really clear, and blocks a dig brings down are cleared top-down so none drops into the space just opened.
- A closed door on the route is opened and walked through instead of being treated as a wall and planned around.
- The companion flies to a destination farther than 60 blocks by chaining bounded legs, and keeps following you in flight when you move: it adopts the new point once its current route has been flown instead of restarting the search every tick.

### Fixed

- The companion is no longer "reached" through a wall or a level above it: a chest, button or block behind a wall is out of reach, a `go_to` point counts as reached within one block instead of three, and reaching an entity compensates for its height, so it walks up to a target on a slab or above the foot of a pillar.
- Pausing stops the body where it stands: a step, leap or swim already under way no longer carries it a block further.
- A portal trip that never changes dimension now fails with a clear reason instead of hanging until the task watchdog gives up.

## [0.205.0] - 2026-11-04

### Added

- Ask for a set of items at once and the companion gathers every raw material for the whole set once, then crafts them all, instead of mining the same resource again for each item: a tool set now costs one trip for cobblestone.

### Fixed

- The companion knows what its own finished plan did: the summary it reads afterwards names each step's result, so it no longer hands over a second tool set because the first delivery looked like it never happened, and `queue_show` can re-read a finished plan.

## [0.204.2] - 2026-11-04

### Fixed

- The companion no longer jumps at a block two blocks high when it stands on a carpet, a slab, a snow layer or a path: a climb is planned by the real height of the surface under its feet, so it takes the step or the walkway instead of hopping against a wall it cannot reach.

## [0.204.1] - 2026-11-04

### Fixed

- The companion hands over what you asked it to make: it walks over and drops the items at your feet instead of asking whether it should, and a tool it swapped out mid-job is picked up rather than reported missing.
- Stone it mined for your tools no longer disappears into a pillar: a climb, a bridge or a catch platform leaves the material your plan still needs in the bag and says what it is short of, and a deposit keeps it too.

## [0.204.0] - 2026-11-04

### Added

- The companion now knows what you carry and wear: its view of you names the item in your off hand and every armor piece on your head, chest, legs and feet, so it can answer what is in your other hand or tell that you have no chestplate on. Your main-hand stack is reported with its count, and out of sight it still knows nothing about your gear.

## [0.203.0] - 2026-11-04

### Changed

- Logs now live with the world they describe: each save keeps its own tree under `<world>/friendai/logs/`, so the companion in one world can no longer search another world's records, and heavy play in one world no longer prunes another world's history.
- `/friendai logs path`, **Open log folder** and `/friendai diagnose` follow the current world, every log file names its world, and a new `index.jsonl` in `logs/friendai` records one line per world load and close.
- **Stream replies** now has an effect: a provider using the OpenAI-compatible chat API sends its reply as it is generated, so the companion starts speaking before the whole answer exists. A provider or profile that cannot stream is buffered exactly as before, and tool calls are still assembled and executed only from the complete response.

## [0.202.2] - 2026-11-04

### Fixed

- The companion no longer shows or speaks a tool call it typed out instead of performing: such a reply now counts as silence, and a message that also contained a real answer keeps only the answer.
- A social line batched with a failed task, a blocked plan or a goal nudge now reaches the model with its tools, so it can repair the work instead of answering in text.
- A queued action no longer runs after the player who asked for it lost trust: the job is refused with the reason instead of breaking blocks or opening storage.
- A tool or weapon the companion swaps out for a fight or a bite now waits in its inventory, so it is no longer lost when the companion dies, saves or reloads mid-swap; eating also holds the work queue, so a running task cannot empty the hand and be credited food that was never eaten.
- The companion no longer empties a chest whose lid is blocked or that its owner locked: storage is opened through vanilla's own menu check, and a double chest is still read as one container.
- Next and Previous in the trader list now move to the page they ask for instead of sending the first page again; changing the filter or the direction still starts at the first page.
- A free-time plan that arrives after the companion was teleported, dismissed or stopped is dropped instead of queueing work at the new position.
- A skin picked in the appearance tab is no longer uploaded to a different server after a reconnect; the client says the connection changed instead.
- A microphone preview that finishes late can no longer stop a recording that started after it.
- A task that was frozen for another action no longer fails as stalled the moment it resumes.
- Walking a route in short steps now records it on the companion's map; the map compares against the last recorded route end instead of the previous sample.
- A furnace that is only out of view keeps its job: the companion waits until the chunk is loaded again instead of deciding the furnace is gone.
- The local Whisper model is verified and loaded on its own worker, so the first recording no longer stalls the game while a large model starts, and a modified model file is refused before native code sees it.
- Log retention now counts every file on disk, including the ones it has open, and removes each generated digest together with its log; a fileset that cannot fit the configured cap is reported once.
- Opening the companion menu, memory or places repeatedly no longer rebuilds the same snapshot several times in one tick, and those opens now pass the same rate limit as other menu requests.
- Going back for the things a companion dropped walks to the death site first and then picks them up, and a partial pickup keeps the record so a later trip can finish it instead of forgetting the rest.
- Morning and evening routines now follow the day clock: sleeping through the night no longer makes one skip its morning or run at the wrong phase, and `/time set` cannot make the same occurrence fire twice.
- A failing or read-only owner record is no longer silent: the game logs one line per change and `/friendai diagnose` names the store, revision and reason without paths or values.

## [0.202.1] - 2026-11-04

### Fixed

- Recording with a local model that only decodes a finished clip (Parakeet V3, GigaAM v3) no longer closes the game; the clip is transcribed instead of opening a streaming session the model cannot serve, and a streaming-only model is no longer opened as an offline one.

## [0.202.0] - 2026-11-04

### Added

- `/friendai diagnose` now writes one incident bundle with `manifest.json`, `events.jsonl` and `incident.md` beside the existing facts. The manifest states the boot, scope, writer health and exactly what is partial; the report separates executions, failures, last observed progress and goal verdicts, and marks a missing terminal instead of guessing.
- A task's durable records carry a trace and execution identity, so a queued task that starts before its tool result and finishes in a later turn can still be followed, including after a freeze or a restart.
- Provider calls record request size and each HTTP attempt (status, duration and retry backoff) without bodies, headers or URLs; a late reply after a stop is recorded as discarded rather than as a provider failure.
- Mining, pickup, giving and crafting record bounded item-flow evidence, and goal checks publish their verdict separately from the task's own summary.
- `logs_search` filters by trace, execution and request, and the live Log tab shows the same identity prefix in front of each row.

### Fixed

- A flush request now reports a real failure instead of handing back a path: a busy, failed, closed or disabled writer is visible, and shutdown never closes open files from a second thread.
- `/friendai diagnose` no longer crashes the server tick when a diagnostic parent is missing.
## [0.201.0] - 2026-11-04

### Added

- `travel_through_portal` can build and light a nether portal from carried obsidian and flint, walks in, verifies a safe landing, and records a durable `return portal` place so a later return uses the same anchor. A user-named place is never overwritten.
- Hands-free voice: an opt-in wake word with a local detector, a listening indicator, a bounded pre-roll and all eight interface languages. It is off by default; pre-wake audio is never uploaded or persisted.
- Opt-in memory retrieval (`memory.retrieval=lexical`): caller-visible facts selected by a local word match within a bounded budget, with a versioned derived index and immediate invalidation on forget or redaction.

### Changed

- The defaults review records the current values as reviewed and unchanged: the fixed fixtures keep request payloads flat, so no preset is shipped that would imply a tuning the evidence does not support.
- Configuration documentation now names the current server schema 22 and client schema 9.

## [0.200.0] - 2026-11-03

### Added

- Owner routines: one saved timetable per owner with a game-time phase or interval and up to eight existing tool steps. `set_routine`, `list_routines` and `cancel_routine` manage it, and the menu shows the next due time and last result.
- A due routine enters the normal queue, waits behind an owner order, survives a restart, and skips a window missed while the server was off instead of replaying it.

### Changed

- Disabling autonomy stops new routine dispatches; a plan already running is allowed to finish and one status line explains the pause.

## [0.199.0] - 2026-11-03

### Added

- Local speech recognition can use Parakeet V3, Nemotron 3.5 or GigaAM v3 beside the Whisper models. Each download is pinned to an upstream revision and checked by size and SHA-256 before it can be selected.
- Nemotron 3.5 shows a partial transcript in the HUD while you hold the push-to-talk key; only the final transcript is sent to the companion.

### Changed

- The speech model list shows each model's download size, languages, streaming or offline mode and licence, and refuses a language the selected model does not support instead of changing models silently.
- An interrupted download now leaves an installed model usable, and a corrupt or tampered model file is rejected before it is loaded.

## [0.198.0] - 2026-11-03

### Added

- The companion remembers what it saw inside containers, tells you where an item is, and can move items between containers in one call.

## [0.197.1] - 2026-11-03

### Changed

- `survey_area` now shows what the companion can actually see, with coordinates; a hidden block stays unseen.
- A search strategy that does not apply to a resource is refused before a task starts, and the refusal names the allowed strategies.
- A build request now receives planning guidance for shared materials and handing the owner their share.

### Fixed

- A stone search now reports the reason it stopped, keeps its search budget while a plan waits, and lets a failed step in a plan be replaced instead of clearing the whole plan.
- The companion can give an item it is holding, and its mining hints point to a search tool that can find a buried resource.

## [0.197.0] - 2026-11-03

### Added

- `excavate` mines a bounded box, tunnel, descending stair, shaft or strip mine in one call, with the same protection, support, drop, tool and inventory rules as ordinary mining.
- `mine_blocks` accepts `radius`, `exclude`, `until_item`/`until_count` and `require_tool`; `mine_block_at` accepts `vein`, `vein_limit` and `collect`; `fell_tree` accepts `structures`.

### Changed

- A tree search reuses its observation snapshot for a few ticks instead of rebuilding the cache every tick, and a long mining job no longer widens its evidence fetch with every refused block.

### Fixed

- A vein neighbour above lava or with a full inventory is now refused with its reason instead of losing its drop.
- A mining search centred on a point no longer gives up when the nearest match is protected, and a stale refusal no longer appears in a later summary.
- A felling no longer counts a log as cut when it was unloaded or replaced before it was reached, and it no longer takes or rescues an item the owner dropped at the tree.
- `find_trees` applies its radius to trunk evidence and lists the requested number of trees even when log structures are nearby.
- Mining tools name the arguments they accept instead of silently ignoring an unknown one.

## [0.196.0] - 2026-11-03

### Added

- Free time tells you what stopped an activity — a missing support block, one of its own places, or a tree it could not climb — and repeats the same blocker only once.
- Free time works inside the dig sites it registered itself; a remembered mine now covers the box it dug instead of the radius it searched.
- Every free-time shift and every direct line now appears in the durable log (`shift.start`, `shift.end`, `shift.report`, `assistant.direct`).

### Changed

- A build placed without coordinates stands on the ground instead of on a tree canopy.
- A tree whose sides cannot be climbed is cut as far as the ground reaches instead of being left standing.

### Fixed

- The generic "I couldn't finish my free-time activity" no longer hides the cause behind a repeated line.


## [0.195.1] - 2026-11-03

### Fixed

- A new destination the companion already stands in now ends navigation at once instead of walking the previous route to its end first, and a stopped route stays stopped.
- Walking to coordinates that are not finite numbers or lie outside the world height now fails immediately, instead of searching, gathering material and giving up.
- A portal trip fails fast when the companion cannot walk into the portal, checks its destination before it sets off, and walks into the frame instead of teleporting into it.
- A portal is looked for only in loaded chunks, so asking for a portal trip no longer generates the surrounding chunks on the server thread.
- A quiet walk, an explicit "follow me" and a wait keep their flags and remaining time across a restart, and an interrupted jump or portal trip is restored with its plan.

### Changed

- `stay` and `jump` now work for a trusted player in creative mode; `go_to`, `follow_player` and `travel_through_portal` stay owner-gated because they can dig, build or cross a dimension.

## [0.195.0] - 2026-11-03

### Changed

- A remembered resource site that a visit proves empty is forgotten, so the companion stops walking back to places it has already cleared instead of touring them site by site.

## [0.194.1] - 2026-11-03

### Fixed

- The game no longer crashes when a menu snapshot cannot be encoded: the companion menu closes with a warning in the log and the server keeps running.
- The settings screen opens and searches in every mode; a search that keeps only a category's buttons no longer fails to rebuild the screen.
- The companion says it is stuck and needs a decision when a goal is unfinished and its queue is idle, instead of standing still in silence.
- A crafting step that fails for a reason other than missing materials names the step, instead of reporting ingredients the companion already carries.
- A cancelled turn is written to the log once, not twice.

## [0.194.0] - 2026-11-03

### Changed

- A request for a crafted item is now planned from the finished item, so the acquisition planner works out the logs, planks, sticks and stone itself instead of the companion hand-counting an ingredient chain.
- A failed queue step now points at retrying it or replacing that step while keeping the rest of the plan, instead of cancelling the whole plan and starting over.
- A turn that recovers from a failed plan now receives the planning and repair guidance, and the standing working method tells the companion to prefer nearby wood and never to name a species the player did not ask for.

### Fixed

- The companion no longer starts a social line before it has heard the owner speak: it waits for the first owner message, learns the language from it, and delivers anything it noticed in the meantime only after that.
- A happening noticed while the owner is quiet, away or in danger is no longer marked as told before its line is actually spoken, so it is delivered once when the companion can speak instead of being replaced by a neutral question.
- The companion no longer fails a crafting step because it counted the ingredients for the finished tools by hand; the acquisition planner computes the chain from the live inventory after every step.

## [0.193.1] - 2026-11-03

### Fixed

- The game no longer crashes when the companion menu is open while the companion's log holds provider request or reply entries: the menu snapshot now carries those entries instead of failing to encode.

## [0.193.0] - 2026-11-03

### Added

- Structured logging: the server writes JSONL records with levels, categories, sequence ids and cause links under `logs/friendai/`, beside a readable Markdown digest, and the companion can search them with `logs_search` (owner only).
- A **Logs** settings category controls the detail level, categories, file sizes, retention and digests, and opens the folder from the screen; the Log tab has open-folder, copy-path and pause buttons.
- `/friendai logs path|level|prune|export` prints the folder, changes the level live, prunes old files and writes a diagnostic bundle.

### Changed

- `normal` writes metadata only; `detailed` adds prompt, reply and tool-result bodies after redaction, and `off` writes no files.

## [0.192.0] - 2026-11-03

### Changed

- The companion highlight now traces the body instead of drawing a box around it, and it starts switched off: turn it on with the new **Outline** switch in the companion menu's Settings tab, the **Display** settings, or the unbound **Companion outline** key.

## [0.191.0] - 2026-11-02

### Fixed

- Free-time planning keeps recent failure evidence, respects the need cooldown, and gives concise translated reports for newly encountered blockers without repeating the same recent failure or plan-blocker question within five minutes.
- Independent targetless actions are no longer treated as duplicate work across companions.
- Learning-only skill outcome turns can still use their permitted tools without narrating routine results; task cancellations remain in diagnostics without an unnecessary model turn.
- Language metadata is no longer offered as an ambient small-talk topic, and away summaries preserve translation keys and arguments until the owner returns.
- Planner guidance now shows the queue parser's condition shape and valid remembered-place semantics, reducing retries that discard intended guards.
- Nighttime autonomy now starts a shelter reflex when no local home is known; it builds when stocked, otherwise it lights the area and waits safely. Planner schemas no longer advertise a duplicate `local` search scope, and crafting docs clarify that `station` means a keep-or-take policy.

## [0.190.0] - 2026-11-02

### Added

- Streaming replies can speak their first guard-accepted sentence before the provider finishes; the complete reply remains authoritative and tool calls still wait for the whole response.
- A Voice setting can turn early streamed speech off and wait for the full reply. The first sentence is also withheld when safety cannot be decided.
- Early streamed speech now uses the full reply guard: coordinates, internal names, code fences, line breaks and unfinished numbers are held or reported incomplete instead of being spoken; a delivered prefix that the full reply later rejects shows one cut-off notice.

## [0.189.0] - 2026-11-02

### Added

- `travel_through_portal` walks into an existing lit nether portal and lets vanilla move the companion; a missing portal is a typed failure, never a direct dimension teleport.

## [0.188.0] - 2026-11-02

### Fixed

- An unknown local speech model id no longer silently loads Whisper `base`; recognition reports not-ready until a supported model is selected.

## [0.187.0] - 2026-11-02

### Changed

- Approaching a distant entity now uses the resource-journey legs and chunk leases, recreating the journey when the target moves, before the final local approach.

## [0.186.0] - 2026-11-02

### Changed

- Following an owner more than 64 blocks away now uses the resource-journey legs and chunk leases, recreating the journey when the owner moves beyond the leg corridor.

## [0.185.0] - 2026-11-02

### Changed

- A `go_to` target farther than 64 blocks uses the existing resource-journey legs and chunk leases instead of one local search, so a long walk crosses the loaded edge in bounded steps.

## [0.184.0] - 2026-11-02

### Changed

- A route is now trimmed by projecting the companion onto nearby legs, not only by an exact node match, so a walked leg is dropped without stepping back when the body is between grid nodes.

## [0.183.0] - 2026-11-02

### Added

- A replan for a structured plan tells the planner the pending action path, so a branch-aware proposal is prepared against the node it must repair.

## [0.182.0] - 2026-11-02

### Added

- `plan_patch` accepts a pending action path (`step 1 → then #1`) and converts it to a bounded plan route, so a branch or repeat body can be patched without hand-computing indices.

## [0.181.0] - 2026-11-02

### Added

- A plan blocked on a `tool_at_least` block now gets the smallest vanilla pickaxe from an explicit block-to-tool table, inserted once as an `obtain_item` prerequisite.

## [0.180.0] - 2026-11-02

### Added

- A replan proposal for an unstarted structured plan replaces its tree atomically through the plan patch path, and a proposal applied after the caller lost access is refused.

## [0.179.0] - 2026-11-02

### Added

- `plan_patch` applies a fingerprinted node-range patch to an unstarted structured plan, keeping its id and cursor; a started plan or a mismatched fingerprint is refused.

## [0.178.0] - 2026-11-02

### Added

- Plan fingerprints now cover the plan tree and cursor, and an unstarted structured plan can receive a bounded node-range patch behind its fingerprint; a started structured plan is refused.

## [0.177.0] - 2026-11-02

### Added

- `replan_plan` asks the planner to repair one stalled queued plan; the planner sees that plan, keeps its completed work, and patches its first pending flat step behind the fingerprint check.

## [0.176.0] - 2026-11-02

### Added

- A stalled plan can ask the planner for a repair through the new `Replan` event: the planner sees that plan instead of the primary goal, and the patch replaces its first pending step with the fingerprint check. Structured active frames remain refused.

## [0.175.0] - 2026-11-02

### Fixed

- `queue_edit replace` refuses to rewrite a step inside an active structured plan frame, so the interpreter cursor, branch choice and repeat counters cannot drift from the edited tree.

## [0.174.0] - 2026-11-02

### Added

- The companion menu has plan controls: pause, resume or defer the first queued plan; the server checks the target and the owner, and the global pause stays separate.

## [0.173.0] - 2026-11-02

### Changed

- The model is told that a missing guarded item is repaired once by the queue itself, so it states the requirement with `has_item` and does not duplicate the gathering work; `plan_help` explains the repair and its consent.

## [0.172.0] - 2026-11-02

### Added

- A planner proposal now carries the plan fingerprint it was prepared against; if that plan changed before the proposal is applied, the proposal is refused instead of replacing newer work.

## [0.171.0] - 2026-11-02

### Added

- A plan blocked on a missing guarded item gets one bounded `obtain_item` prerequisite inserted before the blocked step; the plan resumes when it finishes, and a repeated poll never enqueues the same remedy again.

## [0.170.0] - 2026-11-02

### Added

- `queue_show plan <id>` prints a short plan fingerprint and `queue_edit` accepts it as `expected`: an edit computed against older work is refused with a request to re-read the plan.

## [0.169.0] - 2026-11-02

### Added

- `plan_validate` now reports the declared prerequisites of the actions it would run (`smelt_items`, `brew_potion`, `place_block`), the evidence for each, and bounded proposed remedies, without changing the queue.

## [0.168.0] - 2026-11-02

### Added

- A stronghold search with an eye of ender spends one eye into a bounded compass hint; the eye guides the search but never reports the stronghold position as a find.

## [0.167.0] - 2026-11-02

### Added

- Two owners can agree on a bounded item handoff at a meeting point: both companions must be there, the source inventory is re-read, and the exact quantity moves once; a declined, interrupted or replayed offer moves nothing again.

## [0.166.0] - 2026-11-02

### Added

- A structure found by its marker blocks is remembered once as a landmark place, so a later structure search can travel to the verified instance instead of searching again.

## [0.165.0] - 2026-11-02

### Added

- `find_structure` and `search_structure` search for a village, pillager outpost, stronghold, nether fortress, bastion, ancient city or trial chamber through visible marker evidence; an unseen structure is never reported as found.

## [0.164.0] - 2026-11-02

### Added

- The companion menu has a **Map** tab: explored cells of the current dimension, remembered sites and walked roads, drawn from a bounded view rather than the full terrain record.

## [0.163.0] - 2026-11-02

### Added

- Owners can ask another owner's companion for one bounded, expiring piece of help, accept or decline it; an acceptance authorizes only the named help.

## [0.162.0] - 2026-11-02

### Added

- A streaming provider can deliver a reply as ordered sentences: the client plays them in order, never repeats one, and reports a cut-off answer once. **Stream replies** can be turned off in Voice settings to buffer the whole reply before speaking.

## [0.161.0] - 2026-11-02

### Added

- The companion can brew potions: `brew_potion` walks to a brewing stand, uses your water bottles, the recipe ingredient and blaze powder, keeps a half-finished stand resumable and reports the potion count and what it spent. `plan_brew` shows the same steps, operations and fuel without doing anything, and a missing bottle, ingredient, fuel or stand is one clear refusal.

## [0.160.0] - 2026-11-02

### Changed

- A multi-item request is now clearly one action: the companion's own tool descriptions say that mining, smelting, farming, storing, milking, picking up drops and clearing an area each cover the whole batch in one call, and a small floor points at the blueprint builder instead of one block at a time.

## [0.159.1] - 2026-11-02

### Fixed

- The companion no longer invents shared memories when it starts a conversation: its small talk is now a neutral question about your plans, preferences or work, and a fact you told it is repeated with the source named instead of being presented as something you did together.

## [0.159.0] - 2026-11-02

### Fixed

- Text the companion screens drew too close to its own background is readable again: the inventory's XP level, the `Y` in a task's coordinates and the grey "off" dot on a button now clear the WCAG contrast minimum, and a new test measures every colour pair the menu draws, including the surfaces a wash or a vanilla sprite puts behind it.

## [0.158.0] - 2026-11-02

### Added

- A goal can carry a deadline: set it in minutes with `set_goal` or `update_goal`, and the companion sees "due in N minutes" or "overdue by N minutes" before it plans. Old saved goals load unchanged with no deadline.

 - 2026-11-02

### Changed

- The subjects the companion has already raised, and what it learned about what you like talking about, now survive a server restart per owner instead of starting over.

 - 2026-11-02

### Added

- A remembered place or note now says how it was established — verified by a task, told by you, or inferred — and marks itself stale after a month, so the companion stops treating old guesses as current facts.
- A goal now carries a risk class worked out from the tools its work needs: the companion sees `risk: careful`, and `risk: destructive; ask owner first` before it plans anything that fights, clears an area or runs commands.

 - 2026-11-02

### Fixed

- A free-time shift the owner asked for no longer says the same thing twice when its plan fails: they get the specific reason once, not the reason plus a generic end report.

 - 2026-11-02

### Added

- A goal can now ask for outcomes the world can actually check beyond "have it in the bag": that the owner **received** the items, or that a named block stands at a position. Both are refused honestly when the world says no.
- Remembered places and notes now say how old they are in plain words (today, 3 days ago, over a month ago), so a stale memory reads as history instead of a promise.

 - 2026-11-02

### Changed

- Free time survives a restart: a shift keeps its purpose, budget and remaining time, and says one line when it ends — what it was for, what it got done and why it stopped. A shift whose plan did not come back ends as a work conflict instead of vanishing.
- After a failed attempt the companion no longer re-offers the remedy it already tried: the repeated-remedy check now matches the remedy wording it would actually use, so it moves to a different approach or names the blocker.

 - 2026-11-02

### Added

- The menu's activity line now shows what the running task is doing in one word (working, waiting).
- When a goal ends, the companion remembers one line about it that says whether the world confirmed it and the shortest fact a task actually verified — so an unproven "done" is remembered as unproven.

 - 2026-11-02

### Added

- The companion can now mention its shared history on its own — a recent achievement, the project you are on, a place it knows, the last thing a task verified, a remembered preference — at most three short items, only from facts it actually has, and only when they fit.

 - 2026-11-02

### Changed

- Free time now states what a shift is for, what it may spend and why it ended (owner back, owner spoke, budget spent, work conflict, done), and it refuses to start work that duplicates a queued job or an owner order.

 - 2026-11-02

### Added

- An **Interaction style** setting (Concise, Balanced, Expressive) that changes how much the companion says and narrates — never its permissions, facts, tools or safety rules. Default is Balanced.

 - 2026-11-02

### Added

- The companion menu now shows the active goal with its criteria and lets you **edit its wording** in place, so a goal set by chat can be corrected without starting over. Editing is owner-only and does not need operator rights.

 - 2026-11-02

### Fixed

- The companion can no longer report a goal as done when a criterion the world can check does not hold: such a claim is refused, the goal stays open, and the refusal names exactly what is still missing.

 - 2026-11-01

### Fixed

- The menu's **Retry** button no longer paints over **Pause** in the companion control tab; each button has its own slot again.
- The settings tab in the menu scrolls instead of drawing its lower switches over the Done button, settings switches announce which setting they belong to, and tab surfaces no longer cover their own widgets.

 - 2026-11-01

### Changed

- The settings screen now says exactly why voice will not start — a cloud voice without an API key, a local model that is not downloaded — using the same message the runtime prints instead of a generic "not configured", and it points at the model row when the chosen model cannot call tools.

## [0.146.0] - 2026-11-01

### Changed

- 46 more settings now explain themselves: each has a plain-language tooltip with its default, range and unit, whether it costs money, whether it touches the world or protection, and whether it applies when you press Save.

## [0.145.0] - 2026-11-01

### Security

- Text the companion remembers about what happened to you (a death, an advancement, a return) now goes through the same secret masking as the rest of the prompt, so a key that slipped into a name cannot reach the model through the journal.

## [0.144.0] - 2026-11-01

### Added

- A **Reset everything** button at the top of the first settings tab, next to the per-category buttons: it returns every setting of the screen to its defaults in one click, still without saving until you press Save. A single row keeps YACL's own per-option reset.

## [0.143.0] - 2026-11-01

### Changed

- The companion's face now answers the work itself: a finished job shows a short pleased expression and a failed one a displeased one, and both fade back on their own. Stopping a task on purpose changes nothing — danger and combat still win over both.

### Fixed

- CI's GameTest shard check listed eight registered test classes with no shard, so the gate failed before any test ran; every registered class is back in exactly one shard.

## [0.142.0] - 2026-11-01

### Added

- A **Reset this category** button at the top of every settings category: it puts that one category back to its defaults and leaves every other change alone. Nothing is saved until you press Save.

## [0.141.0] - 2026-11-01

### Added

- A **Retry** button in the companion menu: after a task failed or was stopped, one click queues the same job again, unchanged. It does nothing while the job is still running or queued.

## [0.140.0] - 2026-11-01

### Changed

- When the companion runs out of replans it now names the exact blocker — for example "target not reachable (can't reach 1 2 3)" — instead of reporting a generic failure, and it records no further lessons for that goal until you unblock it.

## [0.139.0] - 2026-11-01

### Changed

- When it plans new work, the companion is now told what its earlier tasks already proved (what it gathered, what changed), so a second plan stops re-doing steps it has already completed.

## [0.138.0] - 2026-11-01

### Changed

- After a task the companion now also reports how its health and hunger changed, so it notices when work cost it something and can say so or eat before the next job.

## [0.137.0] - 2026-11-01

### Added

- The companion can now drop a manner you dislike — teasing, humour, warmth, curiosity or energy — or reset the whole manner to neutral when you say how it talks is wrong. A dropped manner never drifts back on its own.

## [0.136.1] - 2026-11-01

### Fixed

- Memory compaction no longer fails when the companion is not present in the world; the merge still applies and the manner only drifts while the companion exists.

## [0.136.0] - 2026-11-01

### Changed

- Every settings category now says what it affects — `Client`, `Server` — so it is clear before you open it whether a change touches the world for everyone or only your screen.


<!-- Add entries here while you work; the version bump moves them into that version's section. -->

## [0.135.0] - 2026-11-01

### Changed

- The companion's own lines are calmer: about one every two minutes when you are free, never closer than a minute and a half, and longer pauses while it works, rests or you are away.

## [0.134.0] - 2026-11-01

### Changed

- The subjects the companion raises now follow what you answer: a subject you reply to twice comes up more often, one that drew silence less often and never twice in a row.
- Subjects about grief, money, health or contact details are never raised, in every interface language.

## [0.133.0] - 2026-11-01

### Added

- The companion's manner can drift a little with shared history: an applied memory compaction moves one of its five traits one small step, and the drift shows in how it says things, never in what it knows, what it may do or a safety rule. It is kept in the memory book and survives death and restarts.

## [0.132.0] - 2026-11-01

### Added

- An announced advancement and a return after half an hour now join the journal the companion may speak from; a quick reconnect is not treated as an absence. The advancement rides a one-line mixin because Fabric has no advancement event.

## [0.131.0] - 2026-11-01

### Added

- When a config file was damaged and the mod is running from the last good backup, the settings screen says so instead of leaving the situation invisible.

## [0.130.0] - 2026-11-01

### Added

- A **Pause / Resume** button in the companion menu's Control tab, the same switch as `/friendai pause`: the label follows the real state, so a held companion reads "Resume" even after a rejoin.

### Changed

- The Control tab lays its five buttons out by the width available instead of assuming four, so they still fit on the smallest menu.

## [0.129.0] - 2026-11-01

### Added

- `/friendai pause` holds the companion's work and `/friendai resume` lets it continue the same job from where it stopped. The hold survives a rejoin and a respawn until you release it, and a paused companion never reports work as finished.

## [0.128.0] - 2026-11-01

### Changed

- A finished task now tells the companion which plan and which goal it belonged to, so its next reply connects the result to the work it was meant to prove instead of reading as an unrelated event.

## [0.127.0] - 2026-11-01

### Added

- When nothing has happened worth a line, the companion may now open a topic of its own in the language you write in. It never repeats a topic it already raised, and a real happening always comes first.

## [0.126.0] - 2026-11-01

### Added

- The companion remembers what happened to you: a death, a respawn, a change of dimension and a return are kept in a small per-owner journal and the newest one may be said once, when you are near and free. An older memory file loads with an empty journal instead of being refused.

## [0.125.0] - 2026-11-01

### Added

- A **Feeling** tab in the companion menu shows the mood, the bond the owner has earned and its last reasons, plus the current goal with each criterion marked met or not proven. Only the owner sees it; guests and other players never receive it.

## [0.124.1] - 2026-11-01

### Changed

- The pace of the companion's own lines now follows the shipped conversation cadence: a per-situation gap with a little variation, a quiet window right after you speak, and a backoff when a line drew no reaction.

## [0.124.0] - 2026-11-01

### Added

- The settings screen has a **search** field that filters categories and options by name or synonym, and a **Basic / Advanced** switch so keys, budgets, radii and blacklists stay out of the way until you ask for them.
- Profiles can be created, duplicated, renamed and deleted from the screen, with the last profile and the one in use protected.
- Settings can be **exported** to a file with keys masked and **imported** back, refusing a file this build does not understand and never letting a masked key overwrite a real one.

## [0.123.0] - 2026-11-01

### Changed

- A finished job is now checked against the goal it was started for: criteria the world cannot show are reported back as **not proven yet**, so the companion stops calling unfinished work done.

## [0.122.0] - 2026-11-01

### Added

- The companion can speak first: when you are near, not fighting and not busy, it may say one line about something that happened — today, the death it remembers. That line is words only: no tools, no work started, no coordinates, and it is never repeated.
- **Chat → Let the companion speak first** switches it off (it then answers only), and `/friendai speak status` reports the state.

## [0.121.0] - 2026-11-01

### Added

- Gifts and rescues now count toward the bond: handing something over pays once per kind while the amount keeps growing, and killing the mob that just hurt you is remembered as a rescue. The daily cap still applies.

## [0.120.0] - 2026-11-01

### Added

- **Show my companion through walls**: a box appears around your own companion when it is more than 12 blocks away or hidden, with an unbound **Companion outline** key and a switch in a new **Display** tab. Another player's companion is never outlined.
- The companion now shows a mood that lasts: it turns worried only after a moment of real danger, stays worried a little longer, and reacts to a hit, to finished work and to what you explicitly say.
- A **bond built from deeds** — shared finished work, gifts, rescues, and the odd hit — kept in the memory book, surviving death and restarts, with `/friendai social status` to see the tier, the mood and the last reasons. The bond only changes tone; it never changes a permission.

## [0.119.0] - 2026-11-01

### Added

- The companion now drops everything it carries where it dies — bag, armour and both hands, once each — and goes back for it: an idle or following companion fetches drops within 24 blocks on its own, and with free time allowed it walks farther. A hazard (lava, fire, the void), a spot it cannot reach or a full bag is reported instead of retried forever.
- Two new owner tools: `recover_drops` sends it back for the last death's things, `dropped_items` reports what is still there. Saying "leave it" is remembered until the next death.

### Changed

- After a death the new body starts with an empty bag; hunger, experience, settings and queued work still carry over.

## [0.118.0] - 2026-11-01

### Added

- Consequential switches now explain themselves: digging and bridging on the way, hearing unaddressed chat, letting guests talk, building in free time and protecting valuable drops each carry a tooltip, as do the memory and skill limits.

### Changed

- `architecture/settings-inventory.md` records every server setting, its default, clamp, screen key and tooltip, so a new option has a checklist to fit into.

## [0.117.0] - 2026-11-01

### Added

- The settings screen now reaches the remaining server options: tree sight, blocked-queue notices and the free-time watchdog under **Tasks**; mine and place merging, prompt limits and planner limits under **World**; the path-search node budget; and the instruction-skill caps under **Companion**. Every one carries a tooltip with its default, range and unit.

## [0.116.0] - 2026-11-01

### Added

- The **Memory** tab controls how conversation lines are kept: how many, how long each may be, how many days they survive and when the companion is warned memory is nearly full, plus a switch for model-driven compaction.
- The **Free time** tab now covers working while you are offline, the offline shift rate and how quickly a paused shift resumes when you return.

## [0.115.0] - 2026-11-01

### Added

- The **Chat** tab now exposes the longest reply and the guest cooldown in seconds, and explains the hearing radius in a tooltip.
- The **Planning** tab now exposes the per-turn tool budget, how much chat history is sent, the model request timeout and the pause between replies.

## [0.114.0] - 2026-11-01

### Added

- **Trading** and **Resources** settings tabs expose villager trading radii, price and location freshness, wait limits and barter amounts, plus resource search and expedition radii and the escort distances used when the owner walks away — each with a plain-language tooltip.
- The **Companion** tab now shows chunk loading and its radius.

## [0.113.0] - 2026-11-01

### Added

- An **Autonomy** settings tab controls the companion's free time: whether it acts while you are idle or away, shift length, how many shifts it may take per hour, the cooldown after a failed shift, and whether it may touch saved places or build.

## [0.112.0] - 2026-11-01

### Added

- A **World** settings tab edits path-finding permissions and budgets, saved places and the nearby-mob guard for structures, with plain-language tooltips.

## [0.111.0] - 2026-11-01

### Added

- A **Tasks** settings tab edits follow-by-default, mining and tree search radii, task timeout, queue caps and drop collection, with plain-language tooltips.

## [0.110.0] - 2026-11-01

### Added

- A **Planning** settings tab edits tool routing, autonomy, replan limit, goal nudge interval, system-prompt budget and planner timeout, with plain-language tooltips.

## [0.109.1] - 2026-11-01

### Fixed

- Long translated labels in the companion menu no longer clip at the smallest GUI scale; the menu is now checked in all eight languages.

## [0.109.0] - 2026-11-01

### Changed

- The provider screen loads the model list automatically when it opens with a usable key, instead of waiting for **Refresh models**.

## [0.108.0] - 2026-11-01

### Changed

- The provider screen hides the custom base URL behind a collapsed **Advanced** group, so the common setup stays short.

## [0.107.1] - 2026-11-01

### Changed

- The provider model list now survives a restart, so a provider outage no longer empties the model picker after relaunching the game.

## [0.107.0] - 2026-11-01

### Added

- The provider screen now shows whether the selected service is ready, still needs an API key, still needs a model, or is a local endpoint.

## [0.106.0] - 2026-11-01

### Added

- Deepgram as a paid speech-recognition provider, with a key, a model and a language.

## [0.105.0] - 2026-11-01

### Added

- Google Cloud Speech-to-Text as a paid recognition provider, with a key and a language.

## [0.104.0] - 2026-11-01

### Added

- Google Cloud Text-to-Speech as a paid speech-synthesis provider, with a key, voice, language, speed and LINEAR16 playback.

## [0.103.1] - 2026-11-01

### Fixed

- The German and Spanish **Reset** buttons no longer clip at the smallest GUI scale.

## [0.103.0] - 2026-11-01

### Added

- `/friendai settings` prints the effective provider, model, autonomy, chunk loading, hearing radius, memory and instruction-skill settings for a dedicated server without opening the client screen.

## [0.102.0] - 2026-11-01

### Added

- The provider screen now has a **Get an API key** button that opens the selected service's key page.

## [0.101.0] - 2026-11-01

### Added

- German, French, Spanish, Brazilian Portuguese, Simplified Chinese and Ukrainian interface translations, with placeholder parity enforced for every language.
- Portuguese is now recognised by the language detector, so an owner writing Portuguese gets Portuguese replies.
- The README is now a landing page with a feature table, contents, badges and language switcher, and is translated into Russian, Ukrainian, German, French, Spanish, Brazilian Portuguese and Simplified Chinese.

## [0.100.0] - 2026-11-01

### Changed

- Provider model lists are cached for a day and keep the last successful list when a provider is offline, so opening the provider screen no longer discards models on a failed refresh.

## [0.99.0] - 2026-11-01

### Added

- The companion's body language now shows above its head: focus while it works, worry when hurt or in danger, pleasure after a finished job, displeasure after a failed one, and alarm in combat.

## [0.98.0] - 2026-11-01

### Added

- Named LLM presets for OpenRouter, DeepSeek, Groq, Mistral, xAI, Together AI, Fireworks AI, Cerebras and GitHub Models, all using the existing OpenAI-compatible protocol; `openai_compat` remains the escape hatch.

## [0.97.0] - 2026-11-01

### Added

- The operator Log tab now has request and reply entries for each model step: the system/message previews and offered tools on the way out, and the reply text, tool calls, finish reason and usage on the way back.

## [0.96.4] - 2026-11-01

### Fixed

- The planner is now told that a standing tree is one `fell_tree` step, not a `mine_blocks` count, so “collect 32 jungle logs” no longer starts a per-log mining plan.

## [0.96.3] - 2026-11-01

### Fixed

- A companion can now climb a water column taller than eight blocks: a rising stroke no longer counts as a submerged lateral swim and exhausts the breath budget.

## [0.96.2] - 2026-11-01

### Fixed

- A companion no longer breaks a block that has lava directly below it: the break is refused with the cell and a remedy, so neither the drop nor the companion falls into the lava.

## [0.96.1] - 2026-11-01

### Fixed

- A task that is alive but stops making progress now stops with “no progress for N s: …” instead of burning the whole five-minute timeout, and a short soak checks that a long runner session finishes or cancels without a duplicate terminal event.

## [0.96.0] - 2026-11-01

### Added

- The companion now understands the exact orders “follow me”, “stay”, “come here”, “stop”, “status” and “inventory” in English and Russian even when the language model is unavailable, and runs them through the same tools and access checks as before; `/friendai status` says when only these local orders work.

## [0.95.12] - 2026-11-01

### Fixed

- A guarding companion no longer starts fights with neutral mobs or the warden: endermen, piglins and zombified piglins are attacked only when provoked, a piglin group is avoided unless ordered, and the warden and dragon are treated as dangers rather than targets.

## [0.95.11] - 2026-11-01

### Added

- `/friendai diagnose` writes a bounded, redacted diagnostic bundle for the owner (or an operator for a named owner), with an optional `chat` history and never an API key.

## [0.95.10] - 2026-11-01

### Fixed

- A house asked for with a planks, slab or full-block roof now gets the matching stairs instead of failing with an unknown block state, and a roof with no stairs variant is refused before the first block with a message that names the field and the fix.

## [0.95.9] - 2026-11-01

### Fixed

- A companion that broke the block it was standing on no longer calls the thing it was sent for unreachable. Standing on the rim of the hole it has just dug, with nothing under its own feet, it now steps back onto solid ground and carries on instead of refusing every step it could take.

## [0.95.8] - 2026-11-01

### Fixed

- A companion that drops into the hole it has just dug keeps working instead of giving up: while it is falling there is nothing under its feet to stand and reach from, and it used to call the block it was sent for unreachable. It now waits until it lands and mines on from there.

## [0.95.7] - 2026-11-01

### Fixed

- A companion on a busy server looks at what is around it right now instead of standing blind: the view sweep no longer queues a fresh pass behind the one still running, so the sights it acts on stay current and a block its own digging exposes is noticed at once instead of being lost behind minutes-old checks.

## [0.95.6] - 2026-11-01

### Fixed

- A companion digging for a buried resource on a busy server now sees the faces its own digging opens. With several companions around, a dig's sighting could be dropped behind a full queue of view checks, so the search gave up with "no minecraft:stone observed or remembered nearby" while standing in the stone it had just mined.
- A companion asked for leather no longer answers that cows have none. It learns what creatures drop from sixteen samples instead of five, so one unlucky run of empty loot rolls can no longer hide a real source.

## [0.95.5] - 2026-10-31

### Fixed

- A companion that mined a few blocks down now places its crafting table or furnace on the rim of the hole it dug instead of giving up with "no free spot nearby", so it can craft what it went down for.

## [0.95.4] - 2026-10-31

### Fixed

- The companion notices the stone its own digging uncovers: restarting the view sweep from a new spot no longer throws away the block changes the dig had just queued, so a buried resource it exposes becomes known instead of being searched for again.

## [0.95.3] - 2026-10-31

### Fixed

- The companion reaches a mob or a player it was sent to instead of standing a step short and giving up: the last stretch of the walk is finished by hand when the route ends just outside the reach.
- The companion notices a block its own digging exposes: a sighting queued before it moved is re-aimed from where it stands instead of being dropped.

## [0.95.2] - 2026-10-31

### Fixed

- The companion finishes a tall build instead of giving up partway: when it has scaffolded itself above a block it still has to place, it takes its own column back down and places the block instead of failing the whole build.

## [0.95.1] - 2026-10-31

### Fixed

- A tall tree is felled completely and every log is picked up: the companion finishes its climb standing on the scaffold, not in mid-jump, so the top logs are no longer left behind, and it walks the last step onto a drop its route stopped just short of.
- A campfire that has gone out no longer counts as a cooking station: the companion checks the live block instead of the memory of it.

## [0.95.0] - 2026-10-30

### Changed

- The Tasks tab shows each task's arguments as readable chips instead of raw JSON: the block or item with its icon and name, the coordinates as X Y Z, and the count. Item ids in task results and history are shown by their game names, and tool names read as plain words.
- The Overview tab's Activity card is laid out as labelled rows (free time, next step, budget, last result, planner model) with item icons and game names instead of one block of text.
- The Toggles tab is now Settings and sits at the bottom of the menu list, below Debug. Each switch is a card with a title, a short description, the reason when it cannot be changed, and a clear On/Off switch.
- Opening the companion menu no longer pauses the companion: it keeps working while you look at its tabs.

### Fixed

- The movement overlay no longer switches itself on when the settings page opens: it is off at the start of every connection and is no longer stored in the client config.

## [0.94.0] - 2026-10-30

### Added

- The companion can now look back at itself: `read_log` shows its own recent activity (owner only), `recent_chat` returns the last messages of a conversation including its own replies, `memory_overview` lists every fact with its id and how full each memory book is, and `compress_memory` merges duplicate or superseded facts, as a dry run first and applied only when the owner agrees. Promises are never merged and no fact is dropped without a replacement.
- Conversations are kept per owner in a transcript that survives restarts and death. A trusted player can read only their own conversation and a guest none; secrets are masked when it is written and when it is read.
- The Memory tab has a "Recent chat" entry that shows the last lines and a "Clear chat" button with a confirming second click.
- `memory.transcriptMaxEntries`, `memory.transcriptMaxTextChars`, `memory.transcriptRetentionDays`, `memory.compactAtPercent` and `memory.compactionEnabled` in the server config (schema 19; an older file is upgraded with a backup).

### Changed

- `recall` can be narrowed by a text fragment and a category, and says what it searched when nothing matches instead of claiming nothing is remembered.
- The memory block of the prompt shows how full each facts book is, and a short "your own records" note tells the model when to read its log, conversations and memory.

### Fixed

- The Memory tab refreshes only when what it shows has changed, including for a player with a custom description.

## [0.93.1] - 2026-10-30

### Fixed

- A companion no longer spends its last building block on a single rise it cannot climb: when a stair or bridge needs more blocks than it carries, it gathers them first or gives the job up instead of leaving a stump in the way.
- A companion boxed in with no way out now reports that the target is unreachable instead of crashing the walk while it looks for building material.

## [0.93.0] - 2026-10-30

### Added

- Mining a valuable block whose drop would fall into lava, fire, a hole or the void now builds a catch block under it first, takes the drop, and then removes the block again. Ore next to a lava pool no longer burns and ore over a ravine no longer strands.
- `mining.protectDrops`, `mining.valuableBlocks` and `mining.catchBlocks` in the server config and a Mining category in the settings screen.

### Changed

- An ore whose drop has nowhere safe to land and no catch block can be built there is left in place with an answer that names where the drop would go and what is missing, instead of being mined and lost.
- The debug overlay marks the catch cells before the block is broken, and the mining summary says how many catch blocks were placed and removed.

### Fixed

- Stopping a mining job no longer leaves its catch blocks or route pillars standing in the world; they are taken down like a cancelled build's scaffold.

## [0.92.0] - 2026-10-30

### Added

- The companion can read its own instruction catalogue: `list_skills` shows the id, title, source, version, on/off state and a one-line description of every skill it knows, one page at a time.
- `skill_help` returns the skill-authoring checklist with the real limits, so the rules are available even on a turn where the Writing skills procedure was not selected.
- A new built-in skill, Writing skills, teaches the companion to turn a finished goal or a failed shift into one reusable procedure instead of losing the lesson.
- Nine more built-in skills now advise on planning after a failure, routes and terrain, mining and the drops, self-care, exploration, combat, storage and crafting, trust and privacy, and repairing mistakes. Trust and privacy is public, so a guest also receives it.
- Built-in skill titles follow one naming rule, so adding a catalogue entry is a data file plus two titles.

## [0.91.1] - 2026-10-30

### Fixed

- A running companion no longer skids past the planned route: it slows down before a corner and before the end of the route, so it stays on the path instead of swinging wide and doubling back.
- A companion that arrives at the edge of a gap off the line of the jump keeps lining up first, so it no longer takes off sideways and falls into the pit.

## [0.91.0] - 2026-10-30

### Added

- Pointing at an ore or a log now mines the whole connected vein (up to 32 blocks) instead of stopping at the one block. Every block is checked for tools and protection as before, and the answer says how many were mined.

### Fixed

- A pointed mine reports what it actually picked up. When the drop is still on the ground the answer gives its place and suggests picking it up, instead of claiming the block dropped nothing.
- A drop that fell into the hole the mine just dug is picked up from the rim of the hole instead of being left behind as unreachable.
- A pointed mine with a full inventory refuses before breaking the block, so the drop is not left lying on the ground.
- Answers like "no coal nearby" now say that nothing was seen or remembered within the radius and name the tools that look around, instead of reading like a fact about the whole world.

## [0.90.1] - 2026-10-30

### Fixed

- A tree, block or place search starts around the companion itself. Asking for wood no longer sends it to the tree nearest to you, and the job still starts while you are far away or offline.

## [0.90.0] - 2026-10-30

### Changed

- The companion jumps like a player: it leaps up onto a ledge one block higher across a gap of up to two blocks, and down onto lower ground across a gap of up to four blocks, a longer crossing the further it falls.
- A companion too hungry to sprint now hops a one-block gap with a walking jump instead of walking around it; wider gaps still need a running start.

### Fixed

- The companion holds its speed through a leap, so it no longer drops short of a wide gap or the edge of a ledge.

## [0.89.2] - 2026-10-30

### Fixed

- A companion carried past the middle of a block by its own momentum on a climb or a diagonal step now counts the step as done instead of turning back to the middle, so it no longer steps back a block before going on.

## [0.89.1] - 2026-10-30

### Changed

- Route planning is lighter: the path search and the terrain cache it reads no longer box every block position, so long routes cost less per tick, and the companion sorts out what you ask of it a little faster.

## [0.89.0] - 2026-10-30

### Added

- The companion spends its own survival items: it pours a water bucket to break a fall and takes the source back, drinks milk to clear a poison or a slow that costs the job, eats a golden apple or drinks a healing potion when it is critical outside a fight, drinks fire resistance in lava and water breathing under water, and throws a splash potion at a wounded owner standing next to it.

### Fixed

- Clearing an area no longer stands still on leaves the companion cannot reach: it works from the nearest cells outward, which opens up the inside of a thick canopy, and it stops with a report after three unreachable cells in a row instead of searching for a route to each of them.
- A tree felled from a log high on the trunk now loses every log down to its foot: the companion follows the trunk from what it saw instead of stopping at the part it could see.
- A log cut above the leaves is no longer lost: the companion breaks the leaf the drop rests on so it falls where it can be picked up.

## [0.88.0] - 2026-10-30

### Added

- The companion leaps a whole ravine: a running jump now clears a gap of one, two or three empty blocks instead of a single missing block.

### Fixed

- The companion runs up to a gap and leaps it instead of walking off the edge and falling in; without the food to sprint it walks around the gap or bridges it.

## [0.87.0] - 2026-10-30

### Added

- Survival building places blocks at a player's pace: `tasks.placeIntervalTicks` (default 4 ticks, range 1–40, server config schema 17) instead of one per server tick; creative mode keeps one block per tick.
- The companion holds the block it is placing and swings once per placement instead of working with an empty hand.
