---
name: common-recipes
description: Use when adding or changing a Friendai skill/tool, config option, LLM provider or protocol, command, translation key, client payload or persistence format, or when upgrading Minecraft, Fabric or Java; lists the invariants each recipe must keep.
---

# Common recipes

The step-by-step versions are in `CONTRIBUTING.md`; these are the invariants.

- **Add a skill:** task adapter in `src/main/java/dev/friendai/features/<area>/minecraft/task/`, pure policy in `engine/.../features/<area>/`; register the tool in the area's `*Tools` contributor via `TaskToolDefinition`/`FeatureToolRegistry`; if restorable, contribute a checkpoint decoder with `.withCheckpoint(...)`; add language entries and a GameTest; bump `mod_version`.
- **Add a config option:** field and default in engine `ServerConfig`/`ClientConfig` with validation; a persisted-shape change bumps the schema and adds an explicit adjacent `ConfigStores` transition with tests; expose it in `client/config`; add label/tooltip keys to every locale.
- **Add an LLM provider or protocol:** pure wire logic in `engine/.../agent/llm/protocol/`, presets and routing in `agent/llm/provider/`, registered in `ProviderRegistry.withBuiltins`; keep key redaction and endpoint precedence; update the README provider table when user-visible.
- **Add a command:** literal and permissions in `command/FriendaiCommands`; return a `UserMessage`/`Component` key; translate it; add a GameTest when it touches the world or permissions.
- **Add a translation key:** `en_us.json` first, then every shipped locale with identical placeholders; reference it with `Component.translatable` or `Components.of(new UserMessage(...))`; run `LangFilesTest`.
- **Add a client payload:** wire values and codecs in engine `protocol/`, Fabric wrappers in `transport/payload/`, registered in `FriendaiNetworking`; gate work through `ServerProtocolConnections`; hop to the correct thread; check `canSend`; enforce access and redaction on the server.
- **Change persistence:** start from `OwnerFileStore`/`StoreCodec`; bound and version the codec; older and future formats stay untouched; keep atomic replace, backup recovery and protection from overwrite; add round-trip/unsupported/failure tests; update the persistence table in `ARCHITECTURE.md`.
- **Upgrade Minecraft, Fabric or Java:** change versions only in `gradle.properties` and keep `fabric.mod.json` ranges in step; run `genSources` and re-check every moved name; boot the game for every mixin-affected area; run the covering tests; treat it as breaking (a MINOR bump while `0.x`).

Look a package up in [`architecture/PACKAGE_MAP.md`](../../../architecture/PACKAGE_MAP.md) before editing; the rules that always apply live in `AGENTS.md`, and the runtime flows in `ARCHITECTURE.md`.
