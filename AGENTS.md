# AGENTS.md

Guidance for AI coding agents (and humans) working on **Friendai**: a Fabric mod for Minecraft **26.3** that adds an AI companion you talk to by chat or voice. Mod id `friendai`, root package `dev.friendai`, MIT licensed.

The mod is **not client-only**: the server owns the companion entity, the brain, tasks and memory; the client adds rendering, the companion menu, voice input, speech output and the settings screen. Both sides must run the mod (the integrated server in singleplayer counts).

**How to read this file.** A **bold** sentence states a rule or a hard-won fact; the plain text around it explains how to meet it. `MUST`/`SHOULD`/`MAY` keep their usual meaning. Where this file and the code disagree, the code wins and the file is fixed in the same change.

**Which file says what.** `AGENTS.md` is the canonical rulebook for agents; `CONTRIBUTING.md` is a short human-facing summary that must not add rules — when the two disagree, `AGENTS.md` wins and `CONTRIBUTING.md` is fixed; `ARCHITECTURE.md` is the reference half (package map, runtime flows, data, protocol) and `GLOSSARY.md` defines the terms. Conditional procedures live in `.agents/skills/`: they are read only when the task calls for them.

**Keep this file a rulebook.** Rules live here; reference detail that a rule points at (package maps, runtime flows, inventories) belongs in `ARCHITECTURE.md`, in one copy. Before adding a rule or section, check that it is not already stated elsewhere, and link instead of repeating.

**Changing this guide is its own docs commit.** A rule change needs the maintainer's agreement, a `docs:` commit that says why, and no code riding along; never edit a rule to match a shortcut you just took.

**The guide is checked.** `scripts/check-docs.sh` fails on a relative link to a missing path, on a `#anchor` that no heading in that file produces, on a table row whose cell count differs from its header's, on a Java package directory with no row in `architecture/PACKAGE_MAP.md`, and on a skill that differs between `.agents/skills/` and `.claude/skills/`; CI's `Docs links` job runs it and `CI gate` requires that job. Run it after you rename a heading, move a file, add a link or edit a table.

**Orientation for a new agent:**

1. Read "Commands" and "Project map" to find your way around.
2. Look up the package you are about to touch in `architecture/PACKAGE_MAP.md` (one row per package: path, what it owns, entry classes); the [`navigating-code`](.agents/skills/navigating-code/SKILL.md) skill has lookup recipes and file-name conventions.
3. Read "Rules that keep it working" here before changing code. Grep the `^#{2,3} ` headings of `ARCHITECTURE.md` and read only the section a task needs; look a term up in `GLOSSARY.md`. Find the entry point in "Where to start" or a package row's entry classes.
4. Follow "Testing" and "Definition of done"; in a shared checkout read "Parallel sessions" first, and check "Working with subagents" before splitting the task.

**Verify existing behavior before proposing a change.** Before suggesting a feature or improvement in conversation or adding it to `TODO.md`, trace the current code from the relevant player-facing or runtime entry point and check what it already does using relevant tests, a focused run when needed, or other concrete evidence. Check the backlog for related work. If the requested behavior already works, point to it and avoid a duplicate proposal. If it works in part, label the proposal as an improvement to existing behavior, cite what already works, and describe the remaining gap and the observable result. State any part of the current behavior that you could not verify.

**Share improvement opportunities you notice.** While working, reading code or investigating an issue, if you spot a place that could be improved, optimized, sped up, fixed, simplified or made safer, tell the maintainer about it — initiative in finding and proposing such changes is encouraged. Report it with the file or path:line and the concrete gain; do not silently implement unrelated changes, and when the work needs follow-up, file or propose a `TODO.md` item as described below.

**Taking a task from `TODO.md`?** Read "Working from TODO.md" and the [`executing-todo-items`](.agents/skills/executing-todo-items/SKILL.md) skill: most items need a spec and a plan before any code.

**Contents:** [Working from TODO.md](#working-from-todomd) · [Commands](#commands) · [Project map](#project-map) · [Rules that keep it working](#rules-that-keep-it-working) · [When to stop and ask](#when-to-stop-and-ask) · [Mixins](#mixins) · [Language and localization](#language-and-localization) · [Formatting](#formatting) · [Testing](#testing) · [Minecraft API notes](#minecraft-api-notes-263) · [Common recipes](#common-recipes) · [Debugging with logs](#debugging-with-logs) · [Working with subagents](#working-with-subagents) · [Parallel sessions](#parallel-sessions) · [Git and repository hygiene](#git-and-repository-hygiene) · [Branches and pull requests](#branches-and-pull-requests) · [Versioning](#versioning) · [Changelog](#changelog) · [Definition of done](#definition-of-done)

## Working from TODO.md

`TODO.md` is the one list of work: open items and, until the list is cleared, finished ones ticked `[x]`. Clearing is an explicit request handled by the [`clearing-todo-list`](.agents/skills/clearing-todo-list/SKILL.md) skill; ordinary work never removes an item. The full order of operations for one item — claim, premise gate, regression watch, when to ask, plan, verify, close-out — is the [`executing-todo-items`](.agents/skills/executing-todo-items/SKILL.md) skill; the contract below is what any session must honour.

**Write each new item so a fresh session can pick it up from `TODO.md` alone:** the problem and observable result; where to work (repository-relative files, methods and `path:line` evidence, marking guesses provisional); a short mini-plan of the smallest coherent steps; and done-when criteria naming the focused test, GameTest fixture or manual scenario (for a performance task, what to measure before and after under the same conditions).

1. **Write a specification and then a plan before writing code**, unless the whole change fits two sentences and the direction is settled. Both go to `docs/superpowers/{specs,plans}/` (git-ignored) and name the item.
2. **Check the premise before claiming.** Re-read the named files: anchors move, another session may have shipped it, and the assumption may be wrong. Ask what the change does to the product, not only whether it is implementable.
3. **Pick a whole item, never a slice.** When asked to choose, offer two or three candidates (number, result, size, risk, recommendation) and wait for the answer; take the item directly when it was named, "anything" was said, or only one unclaimed item is left. A sub-item is taken alone only when the maintainer names it.
4. **Claim it as the first edit:** `- [ ]` → `- [~]`, no session name or timestamp, after checking `grep -nE '^\s*- \[~\]' TODO.md`, `git status` and `git log`. The marker is never its own commit; it lands with the finished task, together with `[x]`.
5. **Never renumber or reuse an item number**, finished or open: the maintainer refers to work by number; a cleared range stays retired.
6. **If the item would leave the mod worse, do not implement it.** Restore `[ ]`, add one line under it — `**Skipped:** <what is wrong> (<evidence: path:line, commit, failing test>)` — keep `TODO.md` uncommitted and report the number and reason.
7. **Tick `[x]` in the commit that carries the change**; a skipped or abandoned item goes back to `[ ]` with its one-line note.
8. **Plan against the architecture, then extend an established mechanism instead of adding a parallel one.** Read the matching runtime flow in `ARCHITECTURE.md` before the first line of code and name the existing types that own each part. A skill is a `Task` plus a tool through `FeatureToolContributor`; a restorable task carries a checkpoint decoder; a provider is a preset entry; persistence uses `OwnerFileStore`/`StoreCodec`; configuration uses `ConfigStores` and an adjacent migration. If the item seems to need a second queue, store, event log, tool registry or turn loop, the plan is wrong.
9. **Leave the result flexible, reliable and extensible:** decisions in pure policy or data, bounded per-tick work, timeouts in ticks, resumable state, typed failures, versioned and protected persistence.
10. **Better ideas are welcome, within bounds.** Improve the item when it lowers risk or deletes code and say what changed; a new dependency, package restructure, schema redesign, cross-cutting refactor or rewrite is the maintainer's decision — propose it, do not smuggle it in. Never "fix" modules the item does not touch.

To review what closed items shipped, or explain a session from its logs, use the [`auditing-codebase`](.agents/skills/auditing-codebase/SKILL.md) and [`analyzing-logs`](.agents/skills/analyzing-logs/SKILL.md) skills; neither changes code, configuration or an existing item without the maintainer's approval.

## Commands

Java **25** is required (Gradle and Loom refuse older JVMs); prefix commands with `JAVA_HOME="<jdk-25 path>"` when `java -version` is older.

| Command | What it does |
|---|---|
| `./gradlew build` | Compile, unit tests, Fabric GameTests, then package. |
| `./gradlew check --continue` | Unit tests, GameTests and `spotlessCheck` without packaging; full local verification before pushing broad changes. |
| `./gradlew test` | Root and engine unit tests (root `test` aggregates `:engine:test`). |
| `./gradlew :engine:test --tests 'dev.friendai.<package>.*'` / `./gradlew test --tests '*SomeTest'` | One pure engine package / one root unit test class (a filtered root `test` run skips `:engine:test`; use `:engine:test --tests` for engine classes). |
| `./gradlew compileGametestJava` | Compiles GameTest sources without booting Minecraft. |
| `./gradlew runGameTest -Dfabric-api.gametest.filter='friendai-gametest:<class>_tests_*'` | One GameTest class in under a minute; the filter is a single glob (no negation or list). Without the filter: the whole suite (several minutes). |
| `./gradlew runClientGameTest` | Isolated YACL settings and client checks; needs a display; no paid providers. |
| `./gradlew assemble verifyModArtifact` | Compiles main and client sources, packages, verifies the jar and refreshes the test jar. Does not compile test sources, run tests or run `spotlessCheck`. |
| `./gradlew spotlessApply -PspotlessFiles=<paths>` | Formats only the named root-relative files (engine paths prefixed with `engine/`). A bare run is forbidden in a shared checkout. |
| `./gradlew exportTestJar` / `deployTestJar` | Refresh `test-builds/friendai-<version>.jar` / copy it to the game's `mods/` folder (`TEST_BUILD_PATH`; skips when unset). |
| `./gradlew updatePromptGolden` | Rewrites `engine/src/test/resources/prompt-golden/`; review the diff as a prompt diff. |
| `./gradlew verifyGametestShards` | Checks `.github/gametest-shards.json` against the `fabric-gametest` entrypoints. |
| `./gradlew runClient` / `runServer` | Dev client / server (`run/` is git-ignored; the server needs `run/eula.txt`). |
| `./gradlew genSources` | Decompiled Minecraft sources for API lookup. |

**A jar the maintainer will load must land in the game's `mods/` folder, and only `deployTestJar` puts it there.** `exportTestJar` writes `test-builds/` and stops; run `deployTestJar` (or `assemble`, whose finalizers run both) whenever the maintainer is going to start the game, and quote its `Deployed …` line. Read test results as [`testing-workflow`](.agents/skills/testing-workflow/SKILL.md) describes.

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
- To add a string, follow the [`common-recipes`](.agents/skills/common-recipes/SKILL.md) skill and run `./gradlew test --tests '*LangFilesTest'`.

## Formatting

Java layout is fixed: `build.gradle` wires [Spotless](https://github.com/diffplug/spotless) to [palantir-java-format](https://github.com/palantir/palantir-java-format) over `src/*/java/**/*.java` (versions in `gradle.properties`; 4-space indent, 120 columns).

- **Format after your last edit and before the covering test run, never after it:** `./gradlew spotlessApply -PspotlessFiles=<root-relative paths>` over your changed and new files, and again before the commit if you edit them. Paths are root-relative, engine paths prefixed with `engine/`. CI runs `spotlessCheck`.
- **Never run a bare `./gradlew spotlessApply` in a shared checkout** — it rewrites the whole tree, including another session's files. Pass your own files, or check with `spotlessCheck -PspotlessFiles=…`.
- The tool owns the layout; never hand-format or reflow around it. Keep a layout-sensitive block in `// spotless:off`/`// spotless:on` with a reason. A new source set joins the `target` line in `build.gradle`; a formatter bump goes into `gradle.properties` together with its `style:` commit.

## Testing

The detailed GameTest mechanics — arenas, chunk loading, `TaskTrace`, shard isolation — are in the [`writing-gametests`](.agents/skills/writing-gametests/SKILL.md) skill; the batch-the-loop workflow, test-honesty rules and CI triage are in [`testing-workflow`](.agents/skills/testing-workflow/SKILL.md). The rules below always apply.

### Test scope: fast feedback, full verification

- **During edits, start with the fastest check that can reproduce the problem:** the area's root unit tests, its engine equivalent, or one filtered GameTest class when the game layer changed. Always run `LangFilesTest` after touching a language file.
- **Before pushing broad game impact or fixes for recurring failures across classes, batch the fixes and run `./gradlew check --continue` locally**; after later edits, rerun only what they affect. Reproduce a red shard in CI's isolation with `scripts/run-gametest-shard.sh --class <class_id>`.
- **At merge to `main`, CI runs everything:** all unit tests and GameTests on every pull request, merge-queue entry and push, plus `spotlessCheck`, packaging, `verifyGametestShards` and `Docs links`. The required `CI gate` and `Commit lint gate` must pass.
- **Report which groups or suite ran and their actual results.** Triage failures with evidence before widening the change.
- **A world change is exercised once before the commit** — a filtered GameTest class or a real `runClient`/`runServer` session; a client UI change via `runClientGameTest` or a `MANUAL_CHECKLIST.md` scenario. Say what was run and what could not be verified (GUI). Compiling is not running.

### GameTest rules

- **GameTests share one world and run in parallel.** No global state; give each test its own block type and filter counts by type. Use `GameTestSupport` helpers, load the chunks a moving entity needs, and drive an `ExecutionCoordinator` yourself in `h.succeedWhen(...)`.
- **Scope server-wide changes to a dedicated test environment** under `src/gametest/resources/data/friendai-gametest/test_environment/`; assert on the test's own entity, owner or chunk ticket.
- **Drive hanging tasks through `TaskTrace`**, not bare `succeedWhen`; never add `System.out.println` probes to product code.
- **Register a new GameTest class** in the `fabric-gametest` entrypoints and exactly one shard of `.github/gametest-shards.json` (`verifyGametestShards` fails a miss). `CompanionSessions.setGatewayOverride`/`setSpeakerWrapper` script the LLM without the network; never tick a `MANUAL_CHECKLIST.md` item you did not perform.

## Minecraft API notes (26.3)

26.x is unobfuscated and uses **Mojang names**. Before writing Minecraft or Fabric calls, read [`architecture/MINECRAFT_API.md`](architecture/MINECRAFT_API.md) for the decompiled-source lookup, moved 26.x names, data-component rules and the optional YACL/Mod Menu boundary; look a name up instead of guessing.

## Common recipes

The invariants for adding a skill, config option, LLM provider or protocol, command, translation key, client payload or persistence change, and for upgrading Minecraft, Fabric or Java, are in the [`common-recipes`](.agents/skills/common-recipes/SKILL.md) skill; `CONTRIBUTING.md` has the step-by-step versions.

## Debugging with logs

Every world owns `<world>/friendai/logs/` (per-owner and server JSONL; follow `cause` back to the failing turn or task); client records stay in `<gameDir>/logs/friendai/`. `/friendai logs path` prints the world folder; `logs level …`, `logs prune` and `logs export` apply live. For a structured pass, follow [`analyzing-logs`](.agents/skills/analyzing-logs/SKILL.md); the path table, retention bounds, event table and `jq`/PowerShell recipes are in `README.md`, "Logs".

- `normal` (dedicated-server default) records metadata only; `detailed` adds prompt/reply/tool bodies after redaction. Do not raise the level on a server carrying other people's chat without their knowledge.
- **Never paste a bundle or a `detailed` file into an issue unread** — it can contain coordinates, inventory facts and prompt/reply text.

## Working with subagents

**Delegating is the default for work that splits into independent parts.** Split by ownership before the first child starts (no two children write the same file), fix the shared interface yourself, launch independent children in one batch, read their diffs and run the covering build/test once in the main session. A child does not see this conversation.

- **You are the orchestrator:** write self-contained briefs, integrate, verify and own the final report. Read-only work (searches, call-path tracing, log reading, independent reviews) may overlap with writers.
- **Do not delegate dependent steps, tiny tasks or design decisions.** Children run on a cheap model, never an expensive one; if a piece seems to need one, split it smaller or do it yourself. Say which model a child ran on when cost matters.
- **Subagent reports are claims, not proof:** read the diff yourself and run `./gradlew assemble verifyModArtifact` plus the covering test group. Only one agent runs Gradle per checkout — give writers their own worktree or run the build after integrating.

The full brief template, isolation rules and adapter notes are in the [`delegating-work`](.agents/skills/delegating-work/SKILL.md) skill.

## Parallel sessions

The maintainer often runs several agent sessions in this checkout; files can change under you and a dirty `git status` is normal.

- **Assume other changes are someone else's work.** Never revert, delete, stash, reformat or "clean up" uncommitted modifications or untracked files you did not create. **Never run `git checkout -- <path>`, `git restore`, `git reset --hard`, `git stash` or `git clean`** to get a tidy tree; work around a blocking file or report it.
- **Re-read before you edit**, make small targeted edits, and stay in your lane: touch only the files your task needs and mention problems elsewhere in the final message.
- **Commit only your own files**, named explicitly (`git add <path>...`); never `git add -A` or `git commit -a`. A file that mixes your edits with someone else's stays uncommitted and is named in the report.
- **Failures outside your change may not be yours:** check `git status`/`git diff` before patching; if it is not yours, report it and re-run later.
- **One Gradle run at a time per checkout.** Wait and retry on a lock; never delete locks or kill Java processes.
- **Claim your `TODO.md` item first** with `[~]`, uncommitted; it lands with the task.
- **Prefer a worktree** for wide edits or long builds; the recipe and isolation rules are in [`delegating-work`](.agents/skills/delegating-work/SKILL.md).

## Git and repository hygiene

- **Commit every finished task before you report it as done.** Stage only your own paths (`git add <path>...`), make one coherent conventional commit and say where it landed; never `git add -A`, and leave a file uncommitted when it mixes your edits with someone else's. The two exceptions are a dictated `TODO.md` item that waits for its batch and a claim marker that waits for the task it marks.
- **Large tasks commit in batches** — after each finished subtask or plan step; bump the version once per task (see "Versioning").
- Commit messages: conventional style (`feat:`, `fix:`, `chore:`, `docs:`, optional scope), imperative, English. **No `Co-Authored-By` or other AI attribution lines.** Header ≤ 100 characters, no trailing full stop; the `commit-msg` hook and `commitlint.config.mjs` enforce this.
- `docs/` (design specs and plans) is **git-ignored on purpose** — never commit it. Never commit generated or local files: `run/`, `logs/`, `build/`, `.gradle/`, game configs, worlds, downloaded models. `.gitignore` entries stay anchored (`/config/`, not `config/`) so they cannot swallow source packages such as `src/**/config/`.
- Do not rewrite history, force-push or delete branches without being asked. Runtime config files: `config/friendai-server.json`, `config/friendai-client.json`; whisper models in `<gameDir>/friendai/models/`.

**Self-review before you commit:** read `git diff` and `git diff --cached` file by file as if reviewing someone else's change; remove debug prints, commented-out code, stray `TODO`/`FIXME`, unused imports and fields; re-check the "Rules that keep it working" your change touches (server-thread access, layer imports, key handling, synced client data, per-tick cost, diagnostics); read every new user-facing string in every language and every new log line for secrets; confirm the index holds only your files.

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

The CI release flow, maintainer checks and the local artifact check (`scripts/check-release.sh vX.Y.Z` after `./gradlew assemble`) are in `CONTRIBUTING.md`, "Releases" (its wording is the reference; rules above win).

## Changelog

`CHANGELOG.md` is the player-facing history of the shipped mod, newest version first, in [Keep a Changelog](https://keepachangelog.com/en/1.1.0/) form.

- **An entry lands with the change** under `## [Unreleased]`, or under the current version heading once its bump has landed. Internal-only changes (`docs`, `ci`, `test`, `style`, pure `chore`/`build`/`refactor`) get no line.
- **Map the commit type to a category:** `feat` → Added; changed behavior/setting/command/tool and `perf`/user-visible improvements → Changed; withdrawn → Removed/Deprecated; `fix` → Fixed; data-safety fix → Security. Add a category only when it has a line.
- **Write for a player:** one line says what the owner can now do or which bug no longer happens; name tools/commands/settings by their player-facing name. No class names, paths, test names, hashes or "refactor"/"cleanup"/"bump".
- **One block per version:** when the bump lands, retitle the `Unreleased` block `## [X.Y.Z] - YYYY-MM-DD` and put a fresh `Unreleased` above it. A tagged version is history — never rewrite, reorder or delete a tagged section; correct a plain factual error only. The file starts at 0.87.0.

## Definition of done

1. **Code must compile before it is committed:** run `./gradlew assemble verifyModArtifact` with JDK 25 and read its result; run `spotlessApply -PspotlessFiles=…` over your own files before it (the command does not run `spotlessCheck`), and `compileGametestJava` when you changed a GameTest. A docs-only change needs neither the build nor the tests. The full suite is left to CI; run the covering group from "Testing" when logic or the world changes, and never claim a test passed without running it.
2. Commit coherent changes after verification at the "Testing" scope; report actual unit-test counts and GameTest results.
3. New behavior has a test that pins it and would fail without the change; bugs get a regression test. Layer boundaries hold (no Minecraft imports in pure layers).
4. `mod_version` is bumped per "Versioning", or the report says why no bump is needed.
5. Anything you could not verify (real provider, microphone, GUI) is stated plainly.
6. **The task is committed** before you report it done; a file that also holds another session's edits stays uncommitted and is named.
7. The test jar is refreshed per "Commands" (`test-builds/friendai-<version>.jar`); when the maintainer will load it, it is deployed with `deployTestJar` and the `Deployed …` line is quoted.
8. Work through "What to update with a change" below for every row that applies.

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
| A tool, skill, turn-flow step, stored data or layer rule | `site/app.js` (tools/skills in `CATS`, turn flow in `FLOW`, stored data in `MEM_CARDS`, layers/rules in `ARCH_CARDS` and `ARCH_FLOW`) and the Russian text in `site/i18n.ru.js` (keys are the exact English strings); open the page once to check the graph renders. If nothing it shows changed, no edit is needed. |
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
