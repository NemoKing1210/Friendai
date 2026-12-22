---
name: mixins
description: Use when adding, changing, debugging or reviewing a mixin in the Friendai mod (`friendai.mixins.json`, package `dev.friendai.mixin`), or when vanilla offers no Fabric event seam and a mixin is being considered.
---

# Mixins

The mod ships one mixin set — `friendai.mixins.json`, package `dev.friendai.mixin`, `defaultRequire: 1` — so failures here are easy to cause and expensive to find:

- **A mixin is the last resort.** Prefer a Fabric event, a `Mob` goal, entity data or another vanilla hook. When vanilla offers no seam, as with hostile goals that ask for `Player`, the class javadoc says why, next to the code it patches.
- One file per target class, named `<Target>Mixin`; prefix every injected member with `friendai$`; never `@Overwrite` — inject or redirect and leave the vanilla path intact.
- `defaultRequire: 1` turns a renamed or removed vanilla method into a boot failure, not a compile error. A mixin change is verified by loading the game (GameTest boot or `runClient`), never by compilation alone, and the behavior it enables needs a GameTest.
- The authoritative list is `src/main/resources/friendai.mixins.json`; the sources live in `dev.friendai.mixin`. They cover five seams: mob targeting (`PiglinAiInvoker`, `NearestAttackableTargetGoalMixin`, `TargetGoalAccessor`), barter (`BehaviorUtilsBarterOutputMixin`, exact vanilla drop UUIDs), advancements (`PlayerAdvancementsMixin`, feeding the happenings journal because Fabric has no advancement event), the End dragon fight (`EnderDragonFightMixin`, `EnderDragonFightAccessor`: keep an approved expedition's bounded synthetic participant in vanilla's boss event while its task holds an `EndPresence` lease, and read the live boss event and exit portal) and item pickup (`ItemEntityPickupMixin`, the owner-attributed pickup credit; `FishingHookAccessor` exposes a vanilla hook the fishing skill reads).
- **Accessors and invokers are named for what they expose, not `<Target>Mixin`**: `PiglinAiInvoker`, `TargetGoalAccessor`, `EnderDragonFightAccessor` and `FishingHookAccessor` follow the mixin-style rule, and every one of them is a pure `@Invoker`/`@Accessor` with no injected behavior. A behavior change still goes in a `<Target>Mixin` class.

This file is the working procedure. `AGENTS.md` "Mixins" keeps the one-line rule; the API notes for looking up vanilla names live in [`architecture/MINECRAFT_API.md`](../../../architecture/MINECRAFT_API.md).
