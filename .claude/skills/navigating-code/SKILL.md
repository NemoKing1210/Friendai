---
name: navigating-code
description: Use when finding where code lives or which file owns a behavior in the Friendai checkout, before a wide search, when adding a feature, tool or test, or when unsure whether logic belongs in engine, root or client.
---

# Navigating the codebase

Do not read `ARCHITECTURE.md` or grep the whole tree blind. Look up the package, grep a class name, then read only the matching contract or flow.

## Order of lookup

1. `architecture/PACKAGE_MAP.md` — one row per package: its path, what it owns and the entry classes to open first. Start every "where/how is X" search here, including before grepping for a feature name: a root `features/<name>/minecraft` package does not always have an engine package of the same name (for example `cooking`, `animals`, `navigation`, `interaction`, `exploration`, `enchanting`, `coordination`); the "Owns" column names the pure package to open.
2. `ARCHITECTURE.md` — package contracts, runtime flows, persistence, protocol and permissions. Grep its headings first (`^#{2,3} `) and read only the section a task needs: the `###` headings split the engine, Minecraft-layer and client package lists, and the contents line at the top links every section.
3. `GLOSSARY.md` — domain terms (companion, owner/trusted/guest, brain, turn, goal, shift, task, checkpoint, plan, place, …).
4. Grep a class name from the map's "Entry classes" column to get the exact file and line. Open files you already know; do not dump directories.

If the map and the code disagree, the code wins — fix the stale row or doc line in the same commit.

## Which layer owns a change

| Change | Location |
|---|---|
| Game-independent policy, model, planner, parser, codec, prompt text | `engine/src/main/java/dev/friendai/` (`features/<area>`, `agent`, `execution`, `foundation`, `protocol`) |
| Server/common Minecraft adapter, task, tool contributor, entity behaviour | `src/main/java/dev/friendai/` |
| Client rendering, screen, tab, HUD, keybind, voice capture, speech playback | `src/client/java/dev/friendai/client/` |
| Optional YACL / Mod Menu integration | Only `src/client/java/dev/friendai/client/config/` |
| Persistence adapter and store | `engine/.../infrastructure/persistence/<area>` (`*Store` over `OwnerFileStore`/`StoreCodec`) |
| Fabric wire wrapper | `src/main/java/dev/friendai/transport/payload/`; server dispatch `server/net/`; client receiver `client/net/` |
| Unit test | `engine/src/test` (pure, mirrors engine package) or `src/test` (adapter, mirrors root package) |
| Fabric GameTest | `src/gametest/java/dev/friendai/test/` (register the class in the `fabric-gametest` entrypoints and one `.github/gametest-shards.json` shard) |

A pure engine class never imports `net.minecraft.*`, `net.fabricmc.*`, YACL, Mod Menu or native audio; before adding a cross-feature import, check `architecture/RULES.md` and `PackageDependencyRules` (feature packages must stay acyclic).

## File-name conventions

The class suffix usually names its role, so a `Glob` can be aimed directly. The full table is in
[`architecture/PACKAGE_MAP.md`](../../../architecture/PACKAGE_MAP.md#file-name-conventions); the short version:

- Pure: `*Policy`, `*Rules`, `*Model`, `*Plan`, `*Decision`, `*Planner`, `*Parser`, `*Budget`, `*Index`, `*View`, `*Text`, `*Save`, `*File`, `*Codec`, `*Book`.
- Persistence: `*Store` / `*Repository` in `infrastructure/persistence/<area>`.
- Root tasks and tools: `*Task` and `*Checkpoints` in `features/<area>/minecraft/task/`; `*Tools` (a `FeatureToolContributor`) in `features/<area>/minecraft/tool/` or `server/agent/tools/`.
- Per-tick or per-session adapters: `*Driver`, `*Watcher`, `*Reflex`, `*Controller`, `*Director`, `*Service` in `server/` or `features/<area>/minecraft/`.
- Client: `*Screen`, `*Tab`, `*Renderer`, `*Hud`, `*Keybind`, `*Strip` in `client/`.

## Common searches

Replace `<name>` with the player-facing tool id, class or key you are tracing.

| Looking for | Start with |
|---|---|
| Where a model-facing tool is defined | `Grep "<tool_id>" src/main/java/dev/friendai/features src/main/java/dev/friendai/server/agent/tools` → its `*Tools` class calls `TaskToolDefinition`; the implementation is the sibling `*Task` (and `*Checkpoints` if restorable) |
| Which tool queues a task or what a tool's description says | `Grep "TaskToolDefinition" src/main/java/dev/friendai/features/<area>/minecraft/tool` and the tool's `*Tools` class |
| Why a task behaves a certain way per tick | `server/execution/ExecutionCoordinator` and `QueueDriver`; pure queue logic in `engine/.../execution/queue`; task contract in `src/main/java/dev/friendai/task/Task` |
| Where a translation string comes from | key in `src/main/resources/assets/friendai/lang/en_us.json`, then `Grep "<key>" src/` (pure layers build `UserMessage`, the Minecraft layer renders it through `Components.of`) |
| Where a config setting is defined, validated and shown | `engine/.../infrastructure/config/ServerConfig` or `ClientConfig`; screen in `client/config/FriendaiConfigScreen` + `features/settings/SettingsModel`; voice drafts in `features/speech` and `client/voice` |
| Where a network frame is encoded, sent and handled | pure codec in `engine/.../protocol/<family>`, Fabric wrapper in `transport/payload` or adapter in `transport/protocol`, server in `server/net/`, client in `client/net/` |
| Where the system prompt is built | `engine/.../agent/prompt` (`PromptAssembler`, `DefaultSections`) and `PromptBuilder` in `agent/turn`; update `engine/src/test/resources/prompt-golden/` with `./gradlew updatePromptGolden` when prompt text changes |
| Where a companion menu tab gets its data | pure view in `engine/.../presentation/companion` or the feature's `view` package, protocol codec in `protocol/control` (or another family), screen in `client/ui/*Tab` |
| Where a log event, debug label or diagnostic value is recorded | `engine/.../foundation/diagnostics` (`LogEvents`, `LogPipeline`, `DebugLog`), root `debug/`, `server/execution/` |
| Which test pins a class | mirror path under `engine/src/test/java/dev/friendai/` or `src/test/java/dev/friendai/`; GameTests by area in `architecture/PACKAGE_MAP.md`, "Tests and where to find them" |
| Why a feature already does or does not do something | follow the entry point from the tool/command/menu/screen into its pure policy; check `TODO.md` for related work before proposing a change |

## Doc map

| Question | File (read only the relevant heading) |
|---|---|
| Where is package X / which class do I open first? | `architecture/PACKAGE_MAP.md` |
| What is the contract or invariant of a package, what is persisted where, what crosses the network? | `ARCHITECTURE.md` |
| What are the rules, commands, tests, formatting and git workflow? | `AGENTS.md` |
| What does a domain term mean? | `GLOSSARY.md` |
| What dependency directions are enforced? | `architecture/RULES.md` |
| What is planned or finished? | `TODO.md`, `CHANGELOG.md` |
