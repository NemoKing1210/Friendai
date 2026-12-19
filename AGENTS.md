# AGENTS.md

Guidance for AI coding agents (and humans) working on **Friendai**: a Fabric mod for Minecraft **26.3** that adds an AI companion you talk to by chat or voice. Mod id `friendai`, root package `dev.friendai`, MIT licensed.

The mod is **not client-only**: the server owns the companion entity, the brain, tasks and memory; the client adds rendering, the companion menu, voice input, speech output and the settings screen. Both sides must run the mod (the integrated server in singleplayer counts).

**How to read this file.** A **bold** sentence states a rule or a hard-won fact; the plain text around it explains how to meet it. `MUST`/`SHOULD`/`MAY` keep their usual meaning. Where this file and the code disagree, the code wins and the file is fixed in the same change.

**Which file says what.** `AGENTS.md` is the canonical rulebook for agents; `CONTRIBUTING.md` is a short human-facing summary that must not add rules — when the two disagree, `AGENTS.md` wins and `CONTRIBUTING.md` is fixed; `ARCHITECTURE.md` is the reference half (package map, runtime flows, data, protocol) and `GLOSSARY.md` defines the terms. Conditional procedures live in `.agents/skills/`: they are read only when the task calls for them.

**Keep this file a rulebook.** Rules live here; reference detail that a rule points at (package maps, runtime flows, inventories) belongs in `ARCHITECTURE.md`, in one copy. Before adding a rule or section, check that it is not already stated elsewhere, and link instead of repeating.

**Changing this guide is its own docs commit.** A rule change needs the maintainer's agreement, a `docs:` commit that says why, and no code riding along; never edit a rule to match a shortcut you just took.

**The guide is checked.** `scripts/check-docs.sh` fails on a relative link to a missing path, on a `#anchor` that no heading in that file produces, on a table row whose cell count differs from its header's, and on a Java package directory with no row in `architecture/PACKAGE_MAP.md`; CI's `Docs links` job runs it and `CI gate` requires that job. Run it after you rename a heading, move a file, add a link or edit a table.

**Orientation for a new agent:**

1. Read "Commands" and "Project map" to find your way around.
2. Look up the package you are about to touch in `architecture/PACKAGE_MAP.md` (one row per package: path, what it owns and entry classes), and follow the [`navigating-code`](.agents/skills/navigating-code/SKILL.md) skill for lookup recipes and file-name conventions.
3. Read `ARCHITECTURE.md` — the package map, runtime flows, data and the network protocol — and "Rules that keep it working" here, before changing code. Look a term up in `GLOSSARY.md` when it is unfamiliar. Grep its headings (`^#{2,3} `) and read only the section a task needs.
4. Find the exact entry point in `ARCHITECTURE.md`, "Where to start", or the package row's entry classes.
5. Follow "Testing" and "Definition of done".
6. If several sessions work in this checkout, read "Parallel sessions" first.
7. Before starting, check whether the task splits into independent parts — see "Working with subagents".

**Verify existing behavior before proposing a change.** Before suggesting a feature or improvement in conversation or adding it to `TODO.md`, trace the current code from the relevant player-facing or runtime entry point and check what it already does using relevant tests, a focused run when needed, or other concrete evidence. Check the backlog for related work. If the requested behavior already works, point to it and avoid a duplicate proposal. If it works in part, label the proposal as an improvement to existing behavior, cite what already works, and describe the remaining gap and the observable result. State any part of the current behavior that you could not verify.

**Share improvement opportunities you notice.** While working, reading code or investigating an issue, if you spot a place that could be improved, optimized, sped up, fixed, simplified or made safer, tell the maintainer about it — initiative in finding and proposing such changes is encouraged. Report it with the file or path:line and the concrete gain; do not silently implement unrelated changes, and when the work needs follow-up, file or propose a `TODO.md` item as described below.

**Taking a task from `TODO.md`?** Read "Working from TODO.md" and the [`executing-todo-items`](.agents/skills/executing-todo-items/SKILL.md) skill: most items need a spec and a plan before any code.

**Contents:** [Working from TODO.md](#working-from-todomd) · [Commands](#commands) · [Project map](#project-map) · [Rules that keep it working](#rules-that-keep-it-working) · [When to stop and ask](#when-to-stop-and-ask) · [Mixins](#mixins) · [Language and localization](#language-and-localization) · [Formatting](#formatting) · [Testing](#testing) · [Minecraft API notes](#minecraft-api-notes-263) · [Common recipes](#common-recipes) · [Debugging with logs](#debugging-with-logs) · [Working with subagents](#working-with-subagents) · [Parallel sessions](#parallel-sessions) · [Git and repository hygiene](#git-and-repository-hygiene) · [Branches and pull requests](#branches-and-pull-requests) · [Versioning](#versioning) · [Changelog](#changelog) · [Definition of done](#definition-of-done)

## Working from TODO.md

`TODO.md` is the one list of work: open items and, until the list is cleared, finished ones ticked `[x]`. Clearing is an explicit request handled by the [`clearing-todo-list`](.agents/skills/clearing-todo-list/SKILL.md) skill; ordinary work never removes an item. The full order of operations — gates for a stale premise, regression watch, when to ask, plan, verify, close-out — is in the [`executing-todo-items`](.agents/skills/executing-todo-items/SKILL.md) skill; the contract below is what any session must honour.

**Write each new item so a fresh session can pick it up from `TODO.md`.** Keep the context in the item itself. A straightforward edit can be a short paragraph. For work across several files or stages, include these details:

- **Problem and result.** Say what happens now, how to reproduce or observe it, and what the player or maintainer should get. Keep the relevant constraints, decisions already made, and questions that still need confirmation.
- **Where to work.** Name the key repository-relative files and the classes or methods that own the behavior. Say what to inspect, change or update in each, including tests, docs, localization or the capability map when applicable. Use `path:line` for evidence when useful and keep the symbol name so the next session can find it after lines move. Mark suspected causes or affected files as provisional.
- **Mini-plan.** Put the smallest coherent steps in order, from confirming the premise and reproducing the issue through extending the existing mechanism and updating its callers or supporting files. Note dependencies or sequencing that matter. Keep it short enough to revise when the code changes.
- **Done when.** Give observable acceptance criteria and name the focused test, GameTest fixture or manual scenario that will prove them. For a performance task, say what to measure before and after under the same conditions.

Recheck the named files and the premise when picking up the item. Use the mini-plan as the starting point for the specification and implementation plan required below.

1. **Write a specification and then a plan before writing code**, unless the item is trivial. The spec goes to `docs/superpowers/specs/`, the plan to `docs/superpowers/plans/` (both git-ignored); name the `TODO.md` item they belong to. Skip the paperwork only when the whole change fits two sentences and the direction is settled.
2. **Check the premise before claiming.** Read the code the item names: the cited `path:line` may have moved, another session may already have delivered the behavior, and the item's assumption may be wrong. Ask what the change does to the product, not only whether it is implementable.
3. **Pick a whole item, never a slice.** When asked to choose work, offer two or three candidates (number, what the owner gets, size, risk, recommendation) and start when the maintainer answers; take the item directly when it was named, when "anything" was said, or when only one unclaimed item is left. A sub-item is taken alone only when the maintainer names it.
4. **Claim it as the first edit:** change `- [ ]` to `- [~]`, with no session name, timestamp or `**In progress**` line. Check `grep -nE '^\s*- \[~\]' TODO.md`, `git status` and `git log` first. The marker is never a commit of its own; it lands with the finished task, together with `[x]`.
5. **Never renumber an item and never reuse a number**, finished or open: the maintainer refers to work by number. A cleared range stays retired in the header, and a surviving open or claimed item keeps its number.
6. **If the item as written would leave the mod worse, do not implement it.** Restore `[ ]`, write one line under it — `**Skipped:** <what is wrong> (<evidence: path:line, commit, failing test>)` — keep `TODO.md` uncommitted for it, and report the number and reason.
7. **Tick `[x]` in the commit that carries the change** and leave the item where it is until the list is cleared. A skipped or abandoned item goes back to `[ ]` with its one-line note.
8. **Plan against the architecture, then extend an established mechanism instead of adding a parallel one.** Read the matching runtime flow in `ARCHITECTURE.md` before the first line of code and name the existing types that own each part. A skill is a `Task` plus a tool through `FeatureToolContributor`; a restorable task carries a checkpoint decoder; a provider is a preset entry; persistence uses `OwnerFileStore`/`StoreCodec`; configuration uses `ConfigStores` and an adjacent migration. If the item seems to need a second queue, store, event log, tool registry or turn loop, the plan is wrong.
9. **Leave the result flexible, reliable and extensible.** Decisions live in pure policy or data, not in branches scattered through adapters. Work per tick is bounded, timeouts are in ticks, state can be held and resumed, failures are typed results, and persistence versions and protects what it writes.
10. **Better ideas are welcome, within bounds.** Improve the item you are doing when it lowers risk or deletes code, and say what changed and why. A new dependency, package restructure, schema redesign, cross-cutting refactor or rewrite is the maintainer's decision — propose it, do not smuggle it in. Never "fix" modules the item does not touch.

To review what closed items actually shipped across the whole codebase, or to explain a session from its logs, use the [`auditing-codebase`](.agents/skills/auditing-codebase/SKILL.md) and [`analyzing-logs`](.agents/skills/analyzing-logs/SKILL.md) skills. The audit skill reports and proposes; the log skill reports and files each finding that needs work as a new `TODO.md` item. Neither changes code, configuration or an existing item without the maintainer's approval.

## Commands

Java **25** is required (Gradle and Loom refuse to run on older JVMs). If your default `java` is older, point Gradle at a JDK 25 for the command:

```bash
JAVA_HOME="/path/to/jdk-25" ./gradlew build
```

| Command | What it does |
|---|---|
| `./gradlew build` | Compile, unit tests, Fabric GameTests, then package. Use `check --continue` for full local verification when packaging is already covered. |
| `./gradlew test` | Root and engine unit tests (JUnit 5, no Minecraft); root `test` aggregates `:engine:test`. |
| `./gradlew :engine:test --tests 'dev.friendai.<package>.*'` | Tests only the selected pure engine package. |
| `./gradlew test --tests '*SomeTest'` | One unit test class; root `test` also aggregates `:engine:test`. |
| `./gradlew compileGametestJava` | Compiles GameTest sources without booting Minecraft. |
| `./gradlew runClientGameTest` | Isolated client: YACL settings fields, transitions, save/cancel/reset, local HTTP previews, then layout in all eight shipped languages. Needs a display; no paid providers. |
| `./gradlew runGameTest` | Boots a server and runs the whole GameTest suite (several minutes). |
| `./gradlew runGameTest -Dfabric-api.gametest.filter='friendai-gametest:<class>_tests_*'` | One GameTest class (or one test id) in under a minute. The filter is a single glob; no negation, no list. |
| `./gradlew updatePromptGolden` | Rewrites `engine/src/test/resources/prompt-golden/`; review the diff as a prompt diff and commit the goldens. |
| `./gradlew check` | Unit tests + GameTests + `spotlessCheck`, without packaging. |
| `./gradlew spotlessApply -PspotlessFiles=<paths>` | Formats only the named root-relative files (prefix engine paths with `engine/`). A bare `spotlessApply` is forbidden in a shared checkout. |
| `./gradlew assemble verifyModArtifact` | Compiles every source set, packages, verifies nested engine classes/resources and fixture exclusion. Does not run tests. |
| `./gradlew exportTestJar` | Refreshes `test-builds/friendai-<version>.jar`; it does **not** reach a launcher profile's `mods/` folder. Runs after `assemble`. |
| `./gradlew deployTestJar` | The only task that copies the jar into the game's `mods/` folder (`TEST_BUILD_PATH` from the environment or a git-ignored root `.env`; skips silently when unset). Quote its `Deployed …` line. |
| `./gradlew verifyGametestShards` | Fails when `.github/gametest-shards.json` and the `fabric-gametest` entrypoints disagree. `CI gate` runs it. |
| `./gradlew runClient` / `runServer` | Dev client / server; `run/` is git-ignored and the server needs `run/eula.txt`. |
| `./gradlew genSources` | Decompiled Minecraft sources, for looking up API names. |

The first build downloads Minecraft and takes minutes; later builds take seconds. Details:

- Unit results: `build/test-results/test/*.xml` and `engine/build/test-results/test/*.xml` (one XML per class; sum `tests`/`failures`).
- GameTest results: console output — `========= N GAME TESTS COMPLETE` and `N required tests failed` (or `All N required tests passed`).
- Gradle may run `runGameTest` before `test`; if a GameTest fails, run `./gradlew test` separately for the unit count.
- Only one Gradle run per checkout at a time: parallel builds fight over the lock and the shared `run/` directory.
- **A jar the maintainer will load must land in the game's `mods/` folder, and only `deployTestJar` puts it there.** `exportTestJar` writes `test-builds/` and stops; run `deployTestJar` (or `assemble`, whose finalizers run both) whenever the maintainer is going to start the game.

## Project map

| Path | What it is |
|---|---|
| `engine/src/main/java/dev/friendai/` | Game-independent library: `foundation/`, `execution/`, `agent/`, `features/`, `infrastructure/`. No Minecraft, Fabric, optional UI or native audio imports. |
| `engine/src/test/`, `engine/src/testFixtures/`, `src/test/`, `src/gametest/` | Pure engine tests and reusable fakes, root adapter tests, and Fabric GameTests (mod id `friendai-gametest`). Source sets are detailed in `ARCHITECTURE.md`. |
| `src/main/java/dev/friendai/`, `src/client/java/dev/friendai/client/` | Common/server and client-only Minecraft adapters. `src/main/resources/` holds `fabric.mod.json`, `assets/friendai/lang/` and GUI sprites. |
| `build.gradle`, `engine/build.gradle`, `gradle.properties` | Loom + engine setup, dependencies and all versions including `mod_version`. |
| `scripts/`, `.github/workflows/`, `.githooks/` | Docs/release/gametest scripts, CI, and the local `commit-msg` hook (enable with `git config core.hooksPath .githooks`). |
| `docs/superpowers/{specs,plans}/` | Local design specs and plans. **Git-ignored**; read for context, never commit. |
| `architecture/` | The package map `PACKAGE_MAP.md` (one row per package with entry classes, checked by `scripts/check-docs.sh`), `MINECRAFT_API.md` (26.3 API notes), enforced dependency rules, coupling baseline, settings inventory and migration inventories. |
| `test-builds/`, `run/`, `build/`, `logs/`, `.gradle/`, `config/` | Local artifacts; git-ignored. |
| `index.html`, `site/` | The capability map: `site/app.js` holds the data, `site/style.css` the look, `site/i18n.ru.js` the Russian text. Keep it current (see Definition of done). |
| `AGENTS.md`, `ARCHITECTURE.md`, `CONTRIBUTING.md`, `GLOSSARY.md`, `README.md` | Rules, reference, the human summary, the term list and the player-facing guide. |
| `TODO.md`, `CHANGELOG.md`, `MANUAL_CHECKLIST.md` | The work list, the player-facing history and the checks automation cannot cover. |

**The rest of the map and every runtime flow live in `ARCHITECTURE.md`:** source sets, the **Where to start** table, the dependency rule, every package, one chat turn, the task lifecycle, the menu, configuration, speech in and out, persistence, the network protocol and access rules. `architecture/PACKAGE_MAP.md` is the compact per-package index over it. Read the matching section before changing a package you have not touched. Add or move a package either guide names, and update its `PACKAGE_MAP.md` row and `ARCHITECTURE.md` entry in the same commit.

## Rules that keep it working

1. **Threads.** The world is touched only on the server thread. Server-side HTTP (the brain) runs on its own thread and hops back with `server.execute(...)` through `ServerBrainScheduler.execute`. Client speech stays on the client: recognition and synthesis run on worker threads and hop back with `Minecraft.getInstance().execute(...)`. A `CompletableFuture` callback never touches entities directly.
2. **A world skill = a `Tool` + usually a `Task`.** Tools describe the skill to the LLM and validate arguments; tasks do the work over time. Add a skill by writing the task, registering the tool in the matching `*Tools` group called from `FriendaiTools.build`, and adding a GameTest. The core does not change.
3. **Several tool calls in one response** must run in order, and Anthropic/Gemini must receive all the results in **one** user message (otherwise HTTP 400). Covered by tests; keep them green.
4. **History trimming** must never leave a tool result or a call without results at the head, and must never drop the turn in progress.
5. **A late LLM response** after `stop`/dismiss/owner logout must be dropped silently (generation counter in engine `agent/turn/CompanionBrain`).
6. **Malformed tool arguments** from the model must become an error `tool_result`, never an exception.
7. **API keys** never appear in logs, chat, exception messages or `toString()`. Keys go in headers, never URLs.
8. **Layer boundary.** Pure classes import neither `net.minecraft.*` nor `net.fabricmc.*` (see `ARCHITECTURE.md`, "Overview"). If you need a world fact, add it to a pure data type and fill it in a Minecraft adapter.
9. **Companion actions in normal gameplay must work as they would for a player.** Make the companion feel like another player in the world. Have it approach the target, get within interaction reach, use the relevant item or block, and let the game apply the normal effects. Use vanilla interaction paths through the fake player (`CompanionHands`) for placement, right-clicking and protection checks. Reuse vanilla block and item logic and preserve reach, collision, timing, item costs and protection. A routine, tool or queued plan follows the same rules as a direct order. Use `Items`/`Blocks`/registry lookups, never hard-coded item ids.
   - **A handover between characters is a world drop followed by normal pickup.** The giver tosses the item toward the recipient. The recipient gets within pickup reach and collects the actual drop when eligible. Respect pickup delay, barriers and inventory capacity. A delivery uses carried stock. Any required ground pickup is a separate physical action, and a gift from the owner follows the same pickup rules. Report a throw and a confirmed receipt as distinct outcomes. Acceptance of an offer grants permission for the handover and does not move items by itself.
   - **Explicit management and debug controls may bypass normal gameplay where their purpose calls for it.** The owner's **Teleport** button in the companion menu is such a control. Keep these shortcuts out of ordinary companion actions and verify gameplay in the world, including the visible action and its actual effects.
10. **Optional integrations stay optional.** YACL and Mod Menu are `compileOnly`; only `client/config` may touch them, and only when the mod is present.
11. **The client reads synced data only.** A screen, HUD or renderer may use what the server publishes through `SynchedEntityData` (`syncedFood()`, `syncedXpLevel()`, `creativeMode()` …) and never server-only state. A new client-side fact is a new `EntityDataAccessor` in `defineSynchedData`, not a field read through the entity.
12. **Per-tick code stays cheap.** `Task.tick`, `ExecutionCoordinator` and the combat controller run every server tick: no allocations, registry lookups or pathfinding in the common path, bounded work per tick (as `PathSearch` does with its time budget), timeouts in ticks rather than wall-clock, and state that stays resumable so `hold()` can stop the task anywhere.
13. **Diagnostic text belongs in the companion menu and the logs, never in chat or on the HUD.** Immersion comes first: automatic status lines, aggregate reports with counters, task or reflex failure reasons and other machine-style notices must not be shown in chat, over the hotbar or elsewhere on screen, and must not be spoken in voice chat. Write them to the game log and the structured debug log shown in the companion menu's Log tab. Chat and speech are reserved for the companion's own dialogue and its direct reply or acknowledgement to an explicit owner order or click. When adding an error or report path, log it instead of sending a `sendSystemMessage` notice.

## When to stop and ask

Most of this guide exists so that an agent can act without interrupting the maintainer. These are the cases where acting first is the mistake. Ask in one short message: the decision, the realistic options, your recommendation, and what you will do if nobody answers (usually: stop and leave the tree unchanged).

| Situation | Why it cannot be decided alone |
|---|---|
| Rewriting history, force-pushing, deleting a branch or a worktree | Irreversible for every other session sharing this checkout. |
| Adding a runtime dependency or a build plugin, or bumping Minecraft, Fabric, Java or Loom beyond a patch | Changes every checkout and the shipped jar. |
| Changing a persisted schema or an owner/world record format so that existing saves stop loading | Players lose data; a migration is a product decision. |
| Renaming or removing a shipped tool, command, config key, translation key or network operation | Breaks saved plans, user configs or older clients. |
| Editing a file that holds another session's uncommitted work, or undoing anything you did not write | The other session cannot see that its work was taken. |
| Skipping a `TODO.md` item as harmful, or implementing a reduced version of it | The skip note and the report are the ask; nobody approved a different scope. |
| Merging a pull request, manually tagging or publishing a release, enabling auto-merge | Outward-facing and hard to undo. |
| Adding a second queue, store, registry, event log or turn loop beside the existing one | An architecture decision belongs to the maintainer. |
| Anything the permission layer, a sandbox or a hook blocked | A refusal is the answer. Never retry it another way. |

Everything else — a naming choice, a file layout inside your own package, which test to add — is yours to decide: choose, say what you chose in the report, and keep moving.

## Mixins

**A mixin is the last resort.** The mod ships one mixin set — `friendai.mixins.json`, package `dev.friendai.mixin`, `defaultRequire: 1` — and its naming, injection, verification and authoritative-list rules are in the [`mixins`](.agents/skills/mixins/SKILL.md) skill. A mixin change is verified by loading the game (GameTest boot or `runClient`), never by compilation alone.

## Language and localization

- **Everything in the repository is English**: code, comments, identifiers, logs, Markdown, commit messages, config defaults, the system prompt, tool descriptions and results, task summaries.
- **Player-facing text is always a translation key** rendered with `Component.translatable`. `src/main/resources/assets/friendai/lang/en_us.json` is the source of truth; every other file in that directory (`de_de`, `es_es`, `fr_fr`, `pt_br`, `ru_ru`, `uk_ua`, `zh_cn` today) must have exactly the same keys and the same `%s`/`%d` placeholders in the same order. `LangFilesTest` compares every file it finds there and fails on a key referenced in code that does not exist. Do not build keys by concatenating a literal that ends in `.`.
- Pure-Java layers return `UserMessage`; the Minecraft layer converts it with `Components.of(...)`.
- Not translated: LLM replies, anything addressed to the LLM, logs, command literals.
- To add a string, follow "Add a translation key" under Common recipes and run `./gradlew test --tests '*LangFilesTest'`.

## Formatting

Java layout is not a matter of taste: `build.gradle` wires [Spotless](https://github.com/diffplug/spotless) to [palantir-java-format](https://github.com/palantir/palantir-java-format) over `src/*/java/**/*.java`, both versions pinned in `gradle.properties`. Palantir is the formatter that matches this repository — 4-space indent and 120-column lines.

- **Format after your last edit and before the covering test run, never after it.** Run `./gradlew spotlessApply -PspotlessFiles=<comma-separated root-relative paths>` over the files you changed plus the files you created. If you edit them again, format again before the commit.
- **Paths are root-relative; prefix engine paths with `engine/`.** The root task delegates to both projects and each formats only its own selection. It rewrites files, sorts and prunes imports, trims trailing whitespace and ends each file with a newline. CI runs `spotlessCheck` and fails on any file that differs.
- **Never run a bare `./gradlew spotlessApply` in a shared checkout.** It rewrites the whole tree, including another session's uncommitted files. Pass your own files, or use `spotlessCheck -PspotlessFiles=…` to check without writing.
- The tool owns the layout: never hand-format around it, and do not reflow a file yourself to "fix" its diff. Wrap a block that must keep its own layout in `// spotless:off`/`// spotless:on` with a reason.
- A new source set is added to the `target` line in `build.gradle`. A formatter bump goes into `gradle.properties` together with the `style:` commit that applies it.

## Testing

The detailed GameTest mechanics — arenas, chunk loading, `TaskTrace`, shard isolation — are in the [`writing-gametests`](.agents/skills/writing-gametests/SKILL.md) skill; the batch-the-loop workflow, test-honesty rules and CI triage steps are in the [`testing-workflow`](.agents/skills/testing-workflow/SKILL.md) skill. The rules below always apply.

### Test scope: fast feedback, full verification

- **During edits, start with the fastest check that can reproduce the problem or verify the change:** the area's root unit tests (`./gradlew test --tests 'dev.friendai.<package>.*'`), its engine equivalent (`./gradlew :engine:test --tests '…'`), or one filtered GameTest class when the game layer changed. Always run `LangFilesTest` when you touched a language file.
- **Before pushing broad game impact or fixes for recurring failures across classes, batch the fixes and run `./gradlew check --continue` locally.** Group tasks in one Gradle invocation; after later edits, rerun only what those edits affect.
- **Use CI's isolation when diagnosing a shard failure:** `scripts/run-gametest-shard.sh --class <class_id>`. An unfiltered local run shares a server across classes and can reveal different failures.
- **At merge to `main`** CI (`.github/workflows/ci.yml`) runs all unit tests and GameTests on every pull request, merge-queue entry and push. The required `CI gate` must pass; `Commit lint gate` checks commits and the PR title.
- **Report which groups or full suite ran, their actual results, and the status of CI.** Triage failures with evidence before widening the change.
- **A world change is exercised once before the commit.** Unit tests prove logic, not that a task runs: a change to a `Task`, `ExecutionCoordinator`, the entity, a builder or a menu is run once — a filtered GameTest class, or a real `runClient`/`runServer` session — and the report says what was run. Compiling is not running.
- **A client-side UI change is checked with `runClientGameTest` or a scenario in `MANUAL_CHECKLIST.md`.** A settings screen, companion menu, HUD or renderer change states what was run and what could not be verified (GUI) in the report.

### GameTest rules

- **GameTests share one world and run in parallel.** Never rely on global state; give each test its own block type and filter counts by type. Use `GameTestSupport.platform(...)`/`mockPlayerAt(...)`/`enclose(...)`, load the chunks a moving entity needs, and drive an `ExecutionCoordinator` yourself in `h.succeedWhen(() -> { coordinator.tick(); ... })`.
- **Scope server-wide changes to a dedicated test environment** under `src/gametest/resources/data/friendai-gametest/test_environment/`; assert on the test's own entity, owner or chunk ticket.
- **Drive hanging tasks through `TaskTrace`**, not bare `succeedWhen`, and never add `System.out.println` probes to product code.
- **Register a new GameTest class** in the `fabric-gametest` entrypoints and in exactly one shard of `.github/gametest-shards.json`; `verifyGametestShards` fails a miss. Batch boots and filter flaky tests.
- `CompanionSessions.setGatewayOverride`/`setSpeakerWrapper` script the LLM without the network. `MANUAL_CHECKLIST.md` lists what automation cannot cover; do not tick an item you did not perform.

## Minecraft API notes (26.3)

26.x is unobfuscated and uses **Mojang names**. Before writing Minecraft or Fabric calls, read [`architecture/MINECRAFT_API.md`](architecture/MINECRAFT_API.md) for the decompiled-source lookup, moved 26.x names, data-component rules and the optional YACL/Mod Menu boundary; look a name up instead of guessing.

## Common recipes

The invariants for adding a skill, config option, LLM provider or protocol, command, translation key, client payload or persistence change, and for upgrading Minecraft, Fabric or Java, are in the [`common-recipes`](.agents/skills/common-recipes/SKILL.md) skill; `CONTRIBUTING.md` has the step-by-step versions.

## Debugging with logs

Every world owns `<world>/friendai/logs/` with `server/<date>/boot-<boot>.jsonl` and `owners/<uuid>/<date>/session-*.jsonl`; the client tree and world index stay in `<gameDir>/logs/friendai/`. Records are JSONL; follow `cause` back to the turn or task that started a failure. `/friendai logs path` prints the exact world folder; `logs level …`, `logs prune` and `logs export` apply live. For a structured pass over these files and the launcher logs, follow the [`analyzing-logs`](.agents/skills/analyzing-logs/SKILL.md) skill; the full path table, retention bounds, event table and `jq`/PowerShell recipes are in `README.md`, "Logs".

- `normal` records metadata only and is the dedicated-server default; `detailed` adds prompt/reply/tool bodies after redaction. Do not raise the level on a server carrying other people's chat without their knowledge.
- **Never paste a bundle or a `detailed` file into an issue unread** — it can contain coordinates, inventory facts and prompt/reply text.

## Working with subagents

**Delegating is the default for work that splits into independent parts.** Split by ownership before the first child starts: each child owns a file set, module or review dimension, and two children never write the same file. Fix the shared interface yourself, launch all independent children in one batch, read their diffs, resolve conflicts and run the covering build/test once in the main session. The full brief template, isolation rules and adapter notes are in the [`delegating-work`](.agents/skills/delegating-work/SKILL.md) skill.

- **You are the orchestrator.** Split the work, write self-contained briefs, fix the shared contracts, integrate and own final verification. A child does not see this conversation.
- **Read-only work runs beside everything.** Searches, call-path tracing, log reading and independent review passes change nothing and may overlap with writers.
- **Do not delegate dependent steps, tiny tasks or design decisions.** If describing the piece takes longer than doing it, do it yourself.
- **Children run on a cheap model.** Never hand a child an expensive model; if a piece seems to need one, split it smaller or do it yourself. Say which model a child ran on when cost matters.
- **Subagent reports are claims, not proof.** Read the diff yourself and run `./gradlew assemble verifyModArtifact` plus the covering test group.
- **Only one agent runs Gradle in a checkout at a time.** Give writers their own worktree, or run the build yourself after integrating.

## Parallel sessions

The maintainer often runs several agent sessions on this repository at once, usually in the same checkout. Files can change under you at any time, and a dirty `git status` is normal.

- **Assume other changes are someone else's work.** Do not revert, delete, stash, reformat or "clean up" uncommitted modifications, untracked files or directories you did not create.
- **Never run `git checkout -- <path>`, `git restore`, `git reset --hard`, `git stash` or `git clean`** to get a tidy tree. Work around a blocking file or report it.
- **Re-read before you edit.** Make small, targeted edits instead of rewriting whole files, and re-check the file after a failed edit.
- **Stay in your lane.** Touch only the files your task needs; mention problems elsewhere in the final message.
- **Commit only your own files**, naming them explicitly (`git add <path>...`). Never `git add -A` or `git commit -a`. A file that mixes your edits with someone else's stays uncommitted and is named in the report.
- **Failures outside your change may not be yours.** Check `git status`/`git diff` before patching; if it is not yours, report it and re-run later.
- **One Gradle run at a time per checkout.** Wait and retry on a lock; never delete locks or kill Java processes.
- **Claim your `TODO.md` item first** with `[~]`, uncommitted; it lands with the task.
- **Prefer a worktree** for work that edits many files or runs long builds. A worktree has its own lock and `run/` directory.

**Worktree recipe for a parallel writer:**

```bash
git worktree add ../Friendai-<task> -b <type>/<slug> main
cd ../Friendai-<task>
JAVA_HOME="<jdk-25>" ./gradlew test --tests 'dev.friendai.<package>.*'
```

Commit and push from the worktree, then `git worktree remove ../Friendai-<task>` after it merges. `git worktree list` shows which worktree owns which branch; never remove or rewrite another session's worktree.

## Git and repository hygiene

- **Commit every finished task before you report it as done.** Do not leave a completed task uncommitted waiting for a later request, and do not say the work is done while its files sit in the working tree: stage only your own paths (`git add <path>...`), make one coherent conventional commit, and say where it landed. Never `git add -A`, and leave a file uncommitted when it mixes your edits with someone else's. The two exceptions are a dictated `TODO.md` item that waits for its batch and a claim marker that waits for the task it marks.
- **Large tasks commit in batches.** Commit after each finished subtask or plan step instead of one huge commit; bump the version once per task (see "Versioning").
- Commit messages: conventional style (`feat:`, `fix:`, `chore:`, `docs:`, optional scope), imperative, English. **No `Co-Authored-By` or other AI attribution lines.** Header ≤ 100 characters, no trailing full stop; the `commit-msg` hook and `commitlint.config.mjs` enforce this.
- `docs/` (design specs and plans) is **git-ignored on purpose** — never commit it.
- Never commit generated or local files: `run/`, `logs/`, `build/`, `.gradle/`, game configs, worlds, downloaded models. `.gitignore` entries stay anchored (`/config/`, not `config/`) so they cannot swallow source packages such as `src/**/config/`.
- Do not rewrite history, force-push or delete branches without being asked.
- Config files at runtime: `config/friendai-server.json`, `config/friendai-client.json`; whisper models in `<gameDir>/friendai/models/`.

### Self-review before you commit

- Read your own diff (`git diff` and `git diff --cached`) file by file, as if reviewing someone else's change.
- Remove debug prints, commented-out code, stray `TODO`/`FIXME`, unused imports and fields.
- Re-check the rules in "Rules that keep it working" where the change touches them: server-thread access, layer imports, key handling, synced client data, per-tick cost and diagnostics.
- Read every new user-facing string in every language and every new log line for secrets.
- Confirm the index holds only your files (`git status`); never stage another session's work.

## Branches and pull requests

- **One branch per task, cut from an up-to-date `main`.** Name it `<type>/<slug>`, using the conventional commit type and, for a `TODO.md` item, its number: `feat/37-retry-last`. Do not mix unrelated work.
- **Unless the maintainer asks for direct commits to `main`, code and resource changes land through a pull request.** Push the branch and open a PR with a conventional title. Its body states what changed, why, the tests you ran with their real result, the version and the test-jar path, and what you could not verify.
- **A red check is triaged, not bypassed.** Fix it or report it as unrelated with evidence; never merge on a red or pending `CI gate`, and never enable auto-merge on your own.
- **Do not merge a pull request unless the maintainer asked for that specific merge.** Do not force-push a branch with an open PR; add commits instead.
- **A docs-only or one-line chore may go straight to `main` when the maintainer asks.** Anything that changes the shipped jar takes the branch path.
- Delete a merged branch only when asked; never delete another session's branch.

## Versioning

The single source of truth is `mod_version` in `gradle.properties` ([Semantic Versioning](https://semver.org/)). The jar name, `fabric.mod.json` and release tags derive from it; a release tag `vX.Y.Z` must equal it.

| Change | Bump | Examples |
|---|---|---|
| Bug fix, small tweak, translation fix, dependency patch | **PATCH** (`0.1.0` → `0.1.1`) | `fix:` commits, `perf:` with no API change |
| New feature or skill, new setting, new provider preset, user-visible improvement | **MINOR** (`0.1.1` → `0.2.0`), PATCH resets to 0 | `feat:` commits |
| Breaking change: config format change that needs a migration, removed or renamed command/tool/setting, save-data incompatibility, Minecraft or Java version bump | **MINOR** while `0.x`; **MAJOR** after 1.0 | `feat!:` / `BREAKING CHANGE:` commits |
| No effect on the shipped jar | **no bump** | `docs`, `ci`, `test`, `style`, pure `chore`/`build`/`refactor` |

- While the major version is `0`, breaking changes bump MINOR instead of MAJOR. Moving to `1.0.0` is the maintainer's decision.
- One bump per task/PR, sized by the largest change in it. Put it in the same commit as the change, or in a final `chore: bump version to X.Y.Z` commit.
- **Bump the README version badge with `mod_version`.** `README.md` and every localized `README.*.md` show the same version in their header badges.
- Changing a persisted schema: bump its format version and the mod version, add the tested `ConfigStores` transition and a backup. Unsupported config versions and older owner/world record formats stay untouched.
- A version bump merged to `main` authorizes the CI release for that version. Agents need separate maintainer authorization for manual tags or releases.
- When unsure between two sizes, pick the larger one and say why.

**Release checklist (maintainer).** Merge the `mod_version` bump and a nonempty `CHANGELOG.md` section for that version into `main` together. After `CI gate` passes, `.github/workflows/release.yml` verifies the jar against `mod_version`, pins `vX.Y.Z` to the tested commit, and publishes the jar, its SHA-256 sidecar and the version's notes. A conflicting tag stops the run. Retry a transient failure from its original CI run. For a local artifact check, run `scripts/check-release.sh vX.Y.Z` after `./gradlew assemble`.

## Changelog

`CHANGELOG.md` is the player-facing history of the shipped mod, newest version first, in [Keep a Changelog](https://keepachangelog.com/en/1.1.0/) form.

- **An entry lands with the change** under `## [Unreleased]`, or under the current version heading once its bump has landed. Internal-only changes (`docs`, `ci`, `test`, `style`, pure `chore`/`build`/`refactor`) get no line.
- **Map the commit type to a category:** `feat` → Added; changed behavior/setting/command/tool → Changed; withdrawn → Removed/Deprecated; `fix` → Fixed; `perf` and user-visible improvements → Changed; data-safety fix → Security. Add a category only when it has a line.
- **Write for a player.** One line says what the owner can now do or which bug no longer happens; name tools/commands/settings by their player-facing name. No class names, paths, test names, hashes or "refactor"/"cleanup"/"bump".
- **One block per version.** When the bump lands, retitle the `Unreleased` block `## [X.Y.Z] - YYYY-MM-DD` and put a fresh `Unreleased` above it.
- **A tagged version is history.** Never rewrite, reorder or delete a tagged section; correct a plain factual error only. Do not invent history: the file starts at 0.87.0.

## Definition of done

1. **Code must compile before it is committed.** Run `./gradlew assemble verifyModArtifact` with `JAVA_HOME` on JDK 25 and read its result. A docs-only change needs neither the build nor the tests. Formatting is part of this gate. The full suite is left to CI; run the covering group from "Testing" when logic or the world changes, and never claim a test passed without having run it.
2. Commit coherent changes after verification at the scope in "Testing"; report actual unit-test counts and GameTest results.
3. New behavior has a test that pins it and would fail without the change; bugs get a regression test. Layer boundaries are respected (no Minecraft imports in the pure layers).
4. `mod_version` is bumped according to "Versioning", or the report states why no bump is needed.
5. Anything you could not verify (real provider, real microphone, GUI) is stated plainly.
6. **The task is committed.** Your changed files are in git before you report the work as done. A file that also holds another session's edits stays uncommitted, and you say so. For a multi-step task, the commits follow the batches you finished.
7. `test-builds/friendai-<version>.jar` is refreshed with `exportTestJar`/`assemble`; give its path and version. When the maintainer will load the build, deploy it with `deployTestJar`/`assemble` and quote the deployed path.
8. Work through "What to update with a change" below for every row that applies: `ARCHITECTURE.md`, the capability map, language files, `CHANGELOG.md`, `README.md`, GameTest registration and `MANUAL_CHECKLIST.md`.

**The task report.** Close every task with this report, in this order, each line carrying only what a reviewer needs:

```text
Changed: <files, with path:line where it helps>
Tests: <command> — <N passed / N failed>; GameTest <class glob> — <"N GAME TESTS COMPLETE" line>
        Full local suite: <result or scope reason>; CI gate: <status>
Version: <old> -> <new>, <why>; test jar: test-builds/friendai-<version>.jar
Not verified: <real provider, microphone, GUI, LAN — or "nothing">
Foreign changes noticed: <files another session left uncommitted — or "none">
```

A docs-only or `ci:` change says so instead of inventing a version and a jar line.

### What to update with a change

| Change | Update in the same commit |
|---|---|
| A package, class, flow or persistence record | `ARCHITECTURE.md` — its package map, runtime flow or persistence table — and the package's row in `architecture/PACKAGE_MAP.md` |
| A tool, skill, turn-flow step, stored data or layer rule | `site/app.js`, matching the surrounding entries: tools/skills in `CATS` (`name`/`description`), the turn flow in `FLOW`, stored data in `MEM_CARDS`, layers/packages/rules in `ARCH_CARDS` and `ARCH_FLOW`; add the Russian text to `site/i18n.ru.js` (keys are the exact English strings) and open the page once to check the affected graph renders without overlaps. If nothing it shows changed, no edit is needed. |
| Player-facing text | `en_us.json`, and every file in `assets/friendai/lang/` mirrors it |
| Shipped behavior, feature or fix | `CHANGELOG.md` under `Unreleased` |
| A provider, config key, command or player-visible limit | `README.md` when user-visible |
| A new GameTest class | `src/gametest/resources/fabric.mod.json` and one shard in `.github/gametest-shards.json` |
| A config schema or owner/world format | its version, a `ConfigStores` transition or codec change, tests, and the persistence table in `ARCHITECTURE.md` |
| Behavior automation cannot check | a line in `MANUAL_CHECKLIST.md` saying what to try and what to expect |
| Any change to the shipped jar | refresh `test-builds/friendai-<version>.jar`, and `deployTestJar` when the maintainer will launch the game |
| A `mod_version` bump | the `version` badge in `README.md` and every localized `README.*.md`, matching `gradle.properties` |
| A rule or workflow in `AGENTS.md` | `CONTRIBUTING.md` only where it repeats the old rule — it must not gain a rule the canonical file does not have |

If a row does not apply, nothing is needed; do not add a line that only says the code changed.

## Glossary

The terms — companion, owner/trusted/guest, brain, turn, goal, shift, skill, instruction skill, description, tool, task, reflex, hold, checkpoint/restore, plan, blueprint, station, perception, snapshot, owner store, provider/preset/route/protocol — are defined in [`GLOSSARY.md`](GLOSSARY.md).
