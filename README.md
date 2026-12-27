# Friendai

**English** · [Русский](README.ru.md) · [Українська](README.uk.md) · [Deutsch](README.de.md) · [Français](README.fr.md) · [Español](README.es.md) · [Português (Brasil)](README.pt-BR.md) · [简体中文](README.zh-CN.md)

![Minecraft 26.3](https://img.shields.io/badge/Minecraft-26.3-62B47A)
![Fabric](https://img.shields.io/badge/Fabric-Loader-DBB69C)
![Java 25](https://img.shields.io/badge/Java-25-ED8B00)
![Version](https://img.shields.io/badge/version-0.508.0-blue)
![MIT](https://img.shields.io/badge/License-MIT-blue)

<img src="src/main/resources/assets/friendai/icon.png" alt="Friendai icon" width="128" align="right">

An open-source Fabric mod that adds an AI companion to Minecraft. Talk to it in chat or by voice, and it will follow you, fetch items, walk to places and mine blocks for you.

> "Friendai, mine 10 logs" — the companion answers in chat, walks to the trees, chops them, picks up the drops and reports back.

## Contents

- [What it can do](#what-it-can-do)
- [Requirements](#requirements)
- [Quick start](#quick-start)
- [Setting up a provider](#setting-up-a-provider)
- [Voice](#voice)
- [Goals and planning](#goals-and-planning)
- [Trading](#trading)
- [Resource knowledge and search](#resource-knowledge-and-search)
- [Languages](#languages)
- [Configuration upgrades](#configuration-upgrades)
- [Settings screen](#settings-screen)
- [Creative mode](#creative-mode)
- [Download and releases](#download-and-releases)
- [Building](#building)
- [Contributing](#contributing)

## What it can do

| Area | What the companion does |
|---|---|
| Follow and stay | Follows at a walking distance, stays where told, walks to a point and comes back. |
| Fetch and deliver | Picks up drops, takes items from containers it has checked, and hands items to you. |
| Mine and build | Mines a counted block kind, fells a standing tree, places blueprints and builds stairs. |
| Explore | Looks around, searches a bounded area for a resource, and routes through water and caves. |
| Fight | Guards you, targets hostile mobs, and retreats or eats when hurt. |
| Keep working | Loads the chunks around itself, survives a restart, and resumes its last task. |
| Remember | Keeps owner-scoped memories, places, resource sightings, goals and trading notes. |
| Speak | Answers in chat or by voice, and can speak replies with a local or cloud voice. |

Ask any companion to stop routine reports or casual chatter and the whole crew will remember. You can still ask what they are doing, and they will speak up about important blockers. Ask them to chat again to restore casual conversation.

During a job or a free-time shift a companion may start a short casual line of its own: a small remark or useful tip grounded in what it can actually see and do, a light joke, or a short question. Your answer in chat or voice goes back to the companion that asked rather than a nearer sibling, and a private voice answer stays private.

When a shared facility milestone needs a real item and its placement, free siblings may take complementary branches of one bounded objective: one obtains the item, the other waits for that verified receipt before placing it; an unavailable sibling defers its branch without stopping the independent one and is retried when free. During free time an unambiguous routine step can start immediately from verified facts without asking the model: crafting a missing item when every ingredient is carried, or smelting a bounded raw-ore batch at a nearby furnace with usable fuel. Missing inputs, an invalid station, an ambiguous choice or an explicit wish still use the normal planning path. During free time a companion also maintains the established base from measured facts: it replenishes a real food shortage, collects a finished furnace batch, and restores one known dark spot inside an approved, loaded home with a carried torch, then moves on once the effect is real. During free time a companion keeps one development milestone — a safe shelter, beds, food, lighting, shared storage, a workshop or its personal gear — across short shifts and reloads. It checks the real base and inventory after each result, names the next concrete step and any blocker, and siblings do not claim the same shared facility twice. You can also set, inspect, change or clear a lasting free-time preference — food and farming, or base and workshop — with `/friendai freetime priority`; it only ranks eligible non-urgent work, so self-care, danger, your orders and your wish still come first. In the server config, `autonomy.approvedBuildPlaces`, `approvedGatherPlaces` and `approvedMinePlaces` limit autonomous construction, wood gathering or mining to named places, and `freeTimeTravelLimitBlocks` bounds autonomous travel from your remembered base (0 keeps the old unrestricted behavior); your own orders ignore these limits. `autonomy.spendFloors` maps item ids to minimum stock such as `{"minecraft:coal":16}` that autonomous crafting, smelting and container withdrawals must leave untouched; owner orders, handovers and emergency self-care are not limited by these floors.

Tell the crew or one companion to follow another companion or the leader ("everyone follow the leader", "follow Ada"), and the leader can order nearby teammates to follow it; "follow me" returns everyone to following you. Keep teammates within speaking distance to hear them coordinate. They can ask each other about current work or carried supplies and occasionally chat during a lull. Ask one to share a specific item or a small mixed kit with a named teammate and watch the giver drop the whole bundle once for the receiver to pick up; two companions of yours can swap items in one trip, a request can relay what it receives to you or another teammate, and a blocked or partial pickup records the exact leftovers for a follow-up collection order.

The companion can now copy, expand or lock a selected carried filled map at a reachable cartography table with map_operation, verifying the resulting map identity, scale or lock state and leaving inputs untouched on invalid operations. The companion can now take a carried banner and dye to a reachable loom with apply_banner_pattern and add a requested pattern in a chosen colour, keeping the banner's existing layers and returning inputs untouched if the pattern item or loom is unavailable. The companion can now write specified text on the front or back of a reachable, editable, unprotected sign with edit_sign, preserving the opposite side and the sign's appearance; waxed, unreachable or protected signs are refused without changing their text. The companion can now write text pages into a carried writable book with write_book and later sign that draft with a title using a separate sign_book order, producing a readable vanilla written book with the expected pages and author; invalid input, a missing draft or an already signed book leaves carried items untouched. Model replies are now bounded during streaming and ordinary transport: an oversized stream or body is cancelled once with a clear failure instead of growing memory without limit, while normal chunked replies still decode unchanged. Automatic owner-record snapshots now share one per-tick capture allowance across all rotating stores, so several due stores on the same tick cannot compound server-thread snapshot work while every healthy store still saves eventually. When the server shuts down, any owner record whose final revision could not be saved (permanent write failure or timeout) is now reported in one redacted diagnostic naming the store and revision, while the last good file on disk stays readable. Autonomous plan preflight now checks crafting supplies along executable branches and repeated iterations: two mutually exclusive branches no longer double-count the same stock, a repeat that would exceed supplies is refused before starting, and the existing linear check still applies. A handoff leftover record now includes the dimension where the drop lies: a collection attempt from another dimension or with the drop chunk unloaded preserves the record and leaves the real drop recoverable once reachable, until the normal expiry. A cross-dimension acquisition now carries its original dimension through a reload and requires a verified return home: if the return portal is blocked or fails, it reports a typed failure while keeping the collected items instead of claiming success stranded away from home. Death recovery now checks hazards in the dimension where the drops actually lie (including after portal travel), keeps the recovery record on a blocked portal, temporary route failure or unsafe destination for a later retry, and does not clear the record while any attributed drop entity is still alive out of reach. If the world refuses one death drop, that exact stack now stays in the companion's carry and returns with the respawned body exactly once, while accepted drops keep their truthful record. A boat launched from carried stock now binds to the exact newly spawned boat after a successful item use (the boat returns to the bag if launch fails), and recovery only breaks that owned boat and collects the drops it created, leaving other boats and unrelated matching drops alone. A tracked smelting furnace is now bound to the exact station instance: if that block is replaced by an identical furnace holding someone else's fuel or products, the stale job is dropped without touching the replacement or its slots. An End city or ship expedition now only withdraws from containers inside the verified structure site and reports the measured items it actually withdrew, so stock you already carried and nearby outside storage are neither counted nor touched. Fighting the Ender Dragon now cleanly removes temporary cage scaffolds when a crystal is destroyed and when the fight is stopped, while an externally replaced block at a recorded position is preserved. Forgetting a pet now resolves the actual animal in its recorded dimension even when ordered through another companion, verifies ownership is released back to you before dropping the bond, and keeps the bond retryable if the pet is absent or belongs to someone else. Tending a farm now tries other reachable chests when the nearest is full or unreachable, storing the harvest where there is room while keeping the seed reserve and leaving any refused surplus in the bag. Establishing a farm now verifies that the requested crop actually stands in the worked plot before reporting success: harvesting carrots cannot pass as a wheat farm, while a plot with a real wheat crop completes. An anvil order now verifies the actual preview name before collecting the result: a rejected or overlong rename fails before spending experience or repair materials, while an already-correct name with a valid repair still completes. Waiting for a restock now verifies the live merchant offer and its available uses before reporting success, even when a cached quote looked in stock; if someone took the last use meanwhile, it waits for a real restock. An exact trade order now checks the merchant's remaining stock before the first payment: if the live offer cannot supply every required fill it refuses with zero payment and uses, while a partial-mode order still performs and reports one verified fill. A villager leveling order can now complete multiple different allowed offers to reach the next tier after its own first fill refreshes the trader book, while an external offer change still refuses and the shared spending budget remains enforced. Ordinary menu stations such as an anvil, enchanting table or grindstone are now walked to without digging: a sealed station no longer costs route blocks, while an accessible entrance still opens it. A smelting collector waiting for one furnace no longer walks back to a furnace this order already finished and takes a new player batch from it; settled stations are skipped while the remaining batch completes. A ride-along passenger boat trip now fails honestly if the owner leaves or switches boats before the destination, requires the owner in the same dimension to board, and reports arrival only after a real safe dismount rather than leaving the companion seated. Mounted follow now verifies the owner's floor before dismounting: an owner directly above or below on another platform is not reported as reached; the companion dismounts safely and walks to the owner's floor when reachable, or fails honestly. A fully immobilized mount now triggers the short stall response and safe dismount instead of waiting for the full trip timeout, while a normally moving mount resets the stall counter on verified progress. Mixed storage transfers now continue past an item that does not fit when a later stack still fits a compatible slot, keeping exact receipts and returning unaccepted remainders to their source. A multi-catch fishing order now uses an eligible spare rod after one breaks and otherwise reports a clear shortfall (confirmed catches out of the requested count) instead of claiming success. Fishing wear is now bound to the exact rod that was cast: removing or replacing that rod mid-cast aborts safely without duplicating a rod or overwriting the replacement, while normal wear and breakage remain unchanged. A push-to-talk press that cannot capture (speech input disabled, menu open or no recognizer) no longer cuts off the companion's ongoing speech or suspends the wake listener; a valid press still stops playback before the microphone opens. Approaching a creature that is removed while more than 64 blocks away now stops immediately and releases its route chunk ticket instead of continuing toward the old position. Follower and crew ticks now reuse one cached ordered crew membership view per owner (invalidated whenever a companion loads or unloads), avoiding repeated per-follower rebuilds and sorts while live obstruction checks stay current. A speech synthesis or playback failure now affects only that reply: its remaining chunks are dropped with a recorded reason, while already prefetched and other companions' healthy replies keep playing. When a crew order hits its time limit it cancels only the jobs that order created (an unrelated job on the same companion keeps running), keeps the outstanding requested quantities in its terminal report, and ignores late receipts so only one terminal report is written. Relaying items to the owner is now reported from the actual per-item throw and pickup receipts: a courier that had extra copies of the same item and threw the requested amount is no longer marked failed, and drops left on the ground are reported as a partial pickup rather than a full delivery. An owner stop or a newer direct order between handoff, swap or relay legs now prevents the next leg from taking control: the held work settles with its existing receipts instead of releasing the stop or replacing the newer order. A long, steadily progressing handoff approach is no longer abandoned at the 600-tick inactivity deadline: the watchdog now measures inactivity since the last giver progress, while the absolute 2400-tick cap still guards a lost body. A long `go_to` now verifies the intended final floor before reporting success, so a destination on a different floor at the same X/Z is not announced from a lower or upper floor; it walks the last step or fails honestly. A nearby follower no longer gets stuck in repeating regroup waits when a sibling lags: after one bounded wait it continues separated until the crew regroups or the followed target changes, and a suspended long route releases its chunk ticket during the wait. Two companions of the same owner can now travel long routes without revoking each other's chunk ticket: tickets are keyed per companion holder, and a leg to an already loaded waypoint no longer requests a ticket. A saved "follow the leader" order now restores as a leader-role follower: after a reload it walks toward the current leader (and shares role formation) instead of silently following the owner, and a later leader promotion retargets it live. Plan previews stay strictly read-only until approval: a response mixing `request_plan show_only` with normal plan requests or executable tools admits nothing, and the asynchronous follow-up that describes the draft keeps the read-only preview status. Interacting with or mounting an entity now needs an unobstructed line of contact in addition to numeric reach, rechecked at the action itself, and a cancelled Fabric entity-use callback preserves the held item and target state. Autonomous hunts queued by free time now respect marked pens even when the queue runs under the owner principal: penned livestock and protected species are skipped at selection and before the strike (including when prey enters a pen), while an explicit owner hunt keeps its normal permission. Resource-gathering routes now treat recorded player and companion builds as walls: the route plans around them and the committed incidental break rechecks build protection, so a legal ore behind a built wall is reached by an alternate path with the wall intact; explicit demolition authorization still removes it. Autonomous mining and tree gathering respect the approved work places and travel limit even with the older place-protection toggle off: an approved quarry or grove is a work area (not a build to protect), nested `obtain_item` mine/fell steps use the concrete target block's work kind, an unapproved block inside the limit is refused, and owner orders keep normal access. An ordinary `go_to` across a wide river now uses a carried boat as one travel order: the companion walks to shore, launches its own boat, rows, docks, recovers the boat and continues on foot to the destination; an unowned nearby boat is never taken, and a river without a safe landing fails at the shore without spending the boat. In the Tasks tab you can select a live job and pause, resume or defer that single job without touching other eligible work; stale or another companion's rows are refused. You can keep up to eight named recurring routines per owner, such as morning feeding and evening torch replenishment; each has its own due time, replacing or cancelling one leaves the others untouched, and a saved single routine loads as the first of the collection. When a companion shows a plan for your approval, the Overview tab shows a pending plan card with the actual validated steps, expiry and Approve/Reject buttons; the card acts on that exact proposal, disappears when it expires or is replaced, and the `/friendai plan approve <id>` command keeps working.

## Requirements

- Minecraft **26.3**
- [Fabric Loader](https://fabricmc.net/) and [Fabric API](https://modrinth.com/mod/fabric-api)
- Java **25**
- Optional: [Mod Menu](https://modrinth.com/mod/modmenu) and [YACL](https://modrinth.com/mod/yacl) for the in-game settings screen. Without them the mod works and settings are edited in the config files.
- Optional: [Simple Voice Chat](https://modrinth.com/plugin/simple-voice-chat) to play the companion's voice as positional voice-chat audio, and [Sound Physics Remastered](https://modrinth.com/mod/sound-physics-remastered) on top of it for reverb and muffling behind walls. Without them the companion speaks through the built-in output.

The mod must be installed on both the client and the server (the integrated server in singleplayer counts).

## Quick start

1. Install the mod and set up a provider (see below).
2. In a world, run `/friendai summon`. Your companion appears next to you.
3. Talk to it:
   - in chat with a prefix: `@ come here`
   - in chat by name: `Friendai, mine 10 logs` or `Friendai, chop the tree next to me`
   - by voice: hold **V** (push-to-talk, rebindable in Controls) and speak.
4. `/friendai stop` cancels what it is doing, `/friendai dismiss` sends it away, `/friendai status` shows the provider and current task.

The same controls are in the **pause menu (Esc)**: the companion icon next to the report-bug icon opens a screen to summon, dismiss and stop your companion, see its current task and recent tasks, and follow the crew order's assignments, verified results and Stop button in the Tasks tab. Operators also get the brain log (messages, tool calls, errors) and debug tools: what the companion sees, its current prompt, a manual message and a manual tool run.

What it can do: follow you, stay, go to a point, pick up items, give you items, look around, show its inventory, stop, and mine N blocks of a kind.

Select **Watch companion** in the companion menu's **Overview** tab to see through the selected companion's eyes while it works. Your player stays in place. Press Escape or **Return to your view** to exit. The view also closes if the companion leaves your client's tracking range.

The companion keeps the chunks around itself loaded, so it keeps working when you walk away, and it resumes at its last position after a server restart. `companion.chunkLoading.radius` sets how many chunks around it keep ticking (0–4); the default of 1 keeps a 3×3 area ticking inside a 5×5 loaded area, and the dimension itself stays active. Turn this off with `companion.chunkLoading.enabled` in `config/friendai-server.json`.

An owner may register several companions. `companion.maxPerOwner` in `config/friendai-server.json` caps them at 10 by default; `0` means no cap and a negative value falls back to 10. Reserved and published slots both count, including a companion that is unloaded or waiting for a respawn, and lowering the cap never removes a companion that already exists: it only blocks new ones until there is room. `/friendai list` shows the roster, `/friendai summon <name>` calls one by name, and `/friendai dismiss <name>` sends one away. `/friendai create <name>` adds another companion up to the cap, and the **Companions** tab in the companion menu does the same from that companion's screen. Each named, targeted action acts on the one you named and never falls back to a sibling.

One companion leads your crew: the first one you created, unless you choose another. `/friendai leader` names the current leader and `/friendai leader <name>` hands the role over; the **Make leader** button on the selected companion's Overview page does the same, and so does telling a companion "now you are the leader" in chat or by voice. The leader is marked with a star in the companion strip, and the choice is saved with the roster so it survives a reload. Older owner-wide commands and packets that name no companion resolve to the leader.

Which companion answers depends on how you address it. A line that starts with a companion's name reaches only that companion, even when a sibling stands closer, and the name is dropped before the order is read. A line addressed to the whole crew ("everyone", "team", "all of you") reaches your own companions in earshot: with exactly one in range that one takes the order as its own, and with several a divisible order is split across them. Today that means gathering wood or mining a named block type: one companion acknowledges, the trees or the matching blocks around you (stone, cobblestone, dirt, sand, gravel, or coal, iron, copper, gold, diamond, redstone, lapis and emerald ore, optionally with a count) are divided into exact targets, each companion works its own target through its normal queue, and the crew's result goes to the debug log and team status instead of a chat line. An order this build cannot divide is handed to the leader as the owner's line instead of one body quietly doing it alone, while a gathering line with no supported target keeps a typed refusal; "everyone stop" ends only that order's jobs while unrelated work keeps running.

Your companions can also talk to each other and hand work over. Ask the leader to pass a queueable task to a named teammate — for example "Ada, ask Bo to mine the oak" — and the task lands on Bo's ordinary queue and runs there. The request and the teammate's answer appear in chat and are spoken aloud to players nearby, and a crew order that divides work between companions has the leader ask each worker the same way. Ask for a team status and the leader reports the crew, the running assignments and what each one verified. A teammate message is short (200 characters, six per minute) and never grants authority or crosses owners. The team plan's jobs carry a saved token, so after a reload a team status still groups them and a stop still closes them; only the final aggregate report is not replayed. For a new line without a name, aim at the companion you want to speak to. Without one under the crosshair, your current conversation continues while that companion can hear you. Once you leave earshot, a fresh line can start a conversation with a nearby companion. To open an unnamed chat line, use the chat prefix or enable `chat.listenAll`. A confirmation stays with the conversation it answers. A short "hey" or "эй" before the name is ignored, so "hey Friendai, follow me" works like "Friendai, follow me". A companion also knows whether it leads your crew, who does if not, and when you are looking straight at it.

## Configuration upgrades

Supported older configuration files upgrade automatically: server schemas 3–31 to 32, and client schemas 1–10 to 11. Provider profiles, API keys, models, devices and explicit settings are retained; new fields receive validated defaults. Renamed settings are converted explicitly. Unknown extension fields survive upgrades and subsequent saves, including reordered routing rules. If several edited array entries carry extra fields and their identity becomes ambiguous, saving is refused rather than guessing which entry owns those fields; edit that file directly while the game/server is stopped.

Before replacement, the mod validates the result and saves the exact original bytes beside the file as `<filename>.v<old-version>.<unique-id>.bak`. Backups are never overwritten by another upgrade. Writes use atomic replacement; configuration files are limited to 8 MiB. If an upgrade, backup or replacement fails, the original stays intact and read-only while defaults are used in memory. Correct the problem and reopen the server settings screen or restart the game/server to retry.

Unknown, unversioned and future formats are never guessed or downgraded. Use the matching mod version, or keep a backup and deliberately replace the file. To restore an upgrade backup, stop the game/server first and use a mod version that understands that backup's schema. Backups contain the same credentials as the original; protect them as you protect the config. Owner records and world saves use their separate persistence rules.

## Settings screen

With [Mod Menu](https://modrinth.com/mod/modmenu) and [YACL](https://modrinth.com/mod/yacl) installed, **Mod Menu → Friendai** opens the settings screen. Both are optional: without them the mod runs the same, and every setting comes from `config/friendai-server.json` and `config/friendai-client.json`, which you edit by hand and apply with `/friendai reload` or a restart.

The screen is split into tabs: Provider, Companion, Chat, Planning, Tasks, World, Logs, Trading, Resources, Free time, Memory, Mining, Display and Voice, with a **Search and profiles** tab first. A client that may not edit the server settings gets a single Server tab reading "These settings are configured on the server." instead of the server tabs.

The screen is reachable with the keyboard alone: Tab and Shift+Tab walk the search field, the Basic/Advanced switch, the tab rail and every option, and Enter activates the focused control. Layouts are checked in all eight interface languages at the largest GUI scale; if a tooltip is cut on a very small window, the same text is in `architecture/settings-inventory.md`.

Most options carry a tooltip with the default and the accepted range. Reset returns one option to its default; Cancel and Undo discard the whole edit. `architecture/settings-inventory.md` lists every field with its default, clamp, screen key and whether it has a tooltip.

The **Search and profiles** tab holds the search field, the Basic/Advanced switch and the profile and import/export controls, so clearing a filter is always one click away. Search narrows each settings tab to the options whose label, tooltip or key contains every word you typed, in the interface language you are using, ignoring case and accents; Basic hides keys, URLs, budgets, radii and internals, and Advanced shows everything. Three resets exist and each one only changes the draft until you press Save: the reset button on a row returns that one option, **Reset this category** at the top of a tab returns every setting in that tab, and **Reset everything** at the top of the first settings tab returns every setting in the screen.

## Logs

The server writes a durable log of what the companion did: one JSON object per line with a level, a category, a sequence id and a `cause` link to the record that started it, so a failure can be followed back to the turn that caused it. Each world keeps its own tree, `server/<date>/` and `owners/<uuid>/<date>/` under `<world>/friendai/logs/`, so two saves never mix and the companion in one world cannot search another. The client's own records stay in `<gameDir>/logs/friendai/client/`, beside an `index.jsonl` that names the world each game session belonged to. The client tree receives speech diagnostics (`speech.stream`, `speech.play`, `speech.drop`, `speech.error`) with stream and duration metadata only, never spoken text or provider keys. A readable `.md` digest and a `README.md` sit in each tree.

The world's tree is inside the save: `saves/<world>/friendai/logs` under the folder the launcher uses, and `<server directory>/<level-name>/friendai/logs` on a dedicated server. The shared root `<gameDir>/logs/friendai` keeps the client records and the world index. With the official launcher the game directory is `%APPDATA%\.minecraft` on Windows and `~/Library/Application Support/minecraft` on macOS; per-instance launchers keep it inside the instance, for example `%APPDATA%\ModrinthApp\profiles\<profile>` or `%APPDATA%\PrismLauncher\instances\<instance>`. **Open log folder** and `/friendai logs path` print the exact world path, which is the reliable answer when a modpack uses a custom directory.

On Windows, find recent owner-session digests in a Modrinth profile with PowerShell (replace `<profile>` and `<uuid>`; keep the path quoted when the profile name has spaces):

```powershell
$ownerLogs = Join-Path $env:APPDATA 'ModrinthApp\profiles\<profile>\saves\<world>\friendai\logs\owners\<uuid>'
Get-ChildItem $ownerLogs -Recurse -File -Include *.md,*.jsonl |
    Sort-Object LastWriteTime -Descending |
    Select-Object -First 10 FullName, LastWriteTime, Length
Get-Content (Get-ChildItem $ownerLogs -Recurse -File -Filter *.md |
    Sort-Object LastWriteTime -Descending | Select-Object -First 1 -ExpandProperty FullName)
```

The `.md` file is a readable digest; use its matching `.jsonl` for raw records. `/friendai logs path` and **Copy log path** are authoritative when a launcher uses a non-default game directory, and both point at the current world's tree rather than at the shared root.

The **Logs** settings category (or `logging` in `friendai-server.json`) chooses the detail level: `off` writes nothing to disk, `normal` (the default) records metadata, `detailed` adds prompt, reply and tool-result bodies after redaction, and `trace` adds per-step detail. It also controls the categories, per-file and total size caps, retention days and whether digests are written. Configured secrets are replaced with `***` before anything is written.

From the game, **Open log folder** and **Copy log path** sit in the Logs category and in the companion menu's Log tab, together with **Pause** for the live view. In singleplayer the buttons open the current world's folder; in the menu or on a dedicated server they open the client's own tree, because this machine never holds the server's files. `/friendai logs path` prints the world path for the operator, `/friendai logs level <off|normal|detailed|trace>` changes it live, `/friendai logs prune` applies retention now, and `/friendai logs export` writes the `/friendai diagnose` bundle with the log path in its summary. The companion itself can search the durable files with `logs_search` (owner only) after a failure.

## Creative mode

Open the companion screen from the pause menu and turn on **Creative** in the Control tab. It is off by default. A dedicated-server owner must be an operator to enable it; in singleplayer, the world owner may enable it even when cheats are off. The owner can turn it off at any time, and the preference survives dismissal, resummoning and world reloads.

In creative mode the companion ignores ordinary damage and hunger, can fly around collisions, breaks permitted blocks instantly without normal drops, and does not consume building materials. Protection rules still apply. Use the owner-only `create_item` tool to deliver registered items with their default components to the companion or a nearby owner; delivery stops at the destination inventory's capacity and reports any remainder. `fly_to` follows a bounded route through loaded chunks.

The owner-only `execute_command` tool accepts a limited gameplay allowlist: teleport the companion, change or query time/weather, give items to the owner, apply or clear effects on the companion, and enchant the owner's held item. The owner must be online and retain normal command permission when a command runs. Singleplayer activation with cheats off does not grant command permission. The tool rejects `execute`, `function`, `schedule`, other command roots and player targets other than the owner. Turning creative off cancels queued creative work and restores survival movement, hunger and damage rules; items already created remain in inventories.

## Setting up a provider

Open **Mod Menu → Friendai → Provider**, or edit `config/friendai-server.json`. On a dedicated server edit the file and run `/friendai reload`.

| Preset id | Service | Notes |
|---|---|---|
| `openai` | OpenAI | Responses API |
| `anthropic` | Anthropic | |
| `gemini` | Google Gemini | |
| `openrouter` | OpenRouter | one key for many models |
| `deepseek` | DeepSeek | |
| `groq` | Groq | fast hosted models |
| `mistral` | Mistral | |
| `xai` | xAI | |
| `together` | Together AI | |
| `fireworks` | Fireworks AI | |
| `cerebras` | Cerebras | |
| `github_models` | GitHub Models | GitHub token |
| `openai_compat` | Any OpenAI-compatible endpoint (LM Studio, vLLM, …) | `baseUrl` is required |
| `ollama` | Ollama (native API) | no API key |
| `opencode_zen` | OpenCode Zen | routes by model name |
| `opencode_go` | OpenCode Go | routes by model name |
| `command_code` | Command Code | routes by model name |

Keep API keys out of the file by referencing an environment variable:

| If you want… | Choose |
|---|---|
| Free and local, no key | `ollama` |
| One key for many models | `openrouter` |
| Fast hosted replies | `groq` |
| Strong tool calling | `anthropic` or `openai` |
| Speech recognition | `google`, `deepgram`, `openai` or `groq` |
| Speech synthesis | `google`, `elevenlabs` or `openai` |

```json
"apiKey": "env:ANTHROPIC_API_KEY"
```

The key is never written to logs or chat. "Test connection" in the settings screen checks that the provider answers and that the model supports tool calling. If a provider rejects tool calling with a typed 400, 404 or 422 refusal, Friendai retries once with a compact JSON reply protocol and no `tools` field; a second failure reports the provider error.

On the `openrouter` preset, a profile may also set optional upstream-provider routing preferences. They are sent as OpenRouter's `provider` object only for that preset; when absent (or empty) the request body is unchanged, and other presets never send the field:

```json
"providerPreferences": {
  "requireParameters": true,
  "allowFallbacks": false,
  "only": ["anthropic"],
  "ignore": ["deepseek"]
}
```

`requireParameters` and `allowFallbacks` are booleans; `only` and `ignore` are optional lists of up to 32 lowercase provider slugs (letters, digits, `.`, `_`, `-`). No model-specific exclusions are built in; set only the upstreams you want for your own model.

## Voice

Hold **V** to talk. Open **Settings → Voice → Recognition** and choose where speech is turned into text:

- **Local (offline)** — the bundled whisper.cpp and sherpa-onnx runtimes transcribe on your CPU, free of charge. Pick a model in **Settings → Voice → Recognition** and press **Download model**:
  - **Whisper `tiny`, `base`, `small`** — [whisper.cpp](https://github.com/ggerganov/whisper.cpp), multilingual, stored in `<game dir>/friendai/models/`. Existing installations keep working without a new download.
  - **Parakeet V3** — 671 MB, 25 European languages including English, German, French, Spanish, Russian and Ukrainian, offline, CC BY 4.0. The most accurate multilingual entry; about 790 MB of process memory while loaded (measured on Windows 11 x64, JDK 25, two threads).
  - **Nemotron 3.5** — 682 MB, 19 transcription-ready locales, streaming, OpenMDW-1.1. While you hold the key the HUD shows a replaceable partial transcript before release; about 810 MB.
  - **GigaAM v3** — 232 MB, Russian with punctuation from the model, offline, MIT; about 340 MB.

  New bundles live in `<game dir>/friendai/models/stt/<id>/`. Every file is checked against the pinned upstream revision, exact byte size and SHA-256 before the model can be used, and an interrupted download never replaces a working installation. Memory figures are measured whole-process working sets, not a guarantee for every machine. Parakeet and GigaAM detect the language themselves; Nemotron receives the configured language, or detects it when the setting is `auto`. A language a model does not list is refused before recording instead of being silently changed, and one model is never substituted for another.
- **OpenAI (paid)** — an OpenAI-compatible transcription API (`gpt-transcribe` by default). The base URL can point at any OpenAI-compatible server, including a local one, which needs no key.
- **Groq (paid)** — the same API through Groq (`whisper-large-v3` by default).
- **Google Cloud Speech-to-Text (paid)** — a key and a language; the recording is sent as LINEAR16.
- **Deepgram (paid)** — a key, a model and an optional language.
- **Yandex SpeechKit (paid)** — an API key, the cloud folder id and a concrete language tag.

The transcript is sent to the server as a chat message. Local recognition keeps the audio on your machine; a cloud provider uploads the recording, and only while that provider is selected.

**Wake word (off by default).** In **Settings → Voice → Recognition**, enable the wake word and choose one of the bundled phrases. The client then keeps a small local KeywordSpotter armed and shows a listening indicator; only the post-wake utterance follows the configured local or cloud recognition route. The wake detector itself is local and the 5.5 MB model is downloaded once. Pre-wake audio stays in a short volatile ring (default 2 s, at most 5 s) and is never uploaded, written to disk or kept after the utterance. Disarming, opening a screen, disconnect, push-to-talk or the companion speaking stops monitoring; a cancelled or false-positive detection sends no turn.

Both typed chat and push-to-talk only reach a companion in the same dimension within the server's hearing radius (64 blocks by default, `chat.hearingRadius`). If you address a companion outside that radius by name, the server tells you it is too far away.

The reply follows the channel you used. Typed chat is public: the reply's chat line reaches every player, exactly like your own chat, while its spoken form is heard around the companion. Push-to-talk is private: the transcript line, the reply and its speech are sent only to you, so a nearby player hears none of it. A companion that starts a line on its own (a task report or a social opener) is ordinary chat and its voice carries nearby.

### Speech output

The companion can also speak its replies. Synthesis is off by default; turn on **Speak replies** in **Settings → Voice → Synthesis** and choose a provider:

**Speak while the reply is arriving** (on by default) lets the first safe sentence play before the model finishes. Turn it off to hear the whole reply after it completes; the first sentence is also held when the guard cannot decide it safely.

- **Local (free, offline)** — [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) runs a Piper voice on your CPU. Five voices are offered: Irina and Dmitri (Russian), Lessac and LibriTTS-R (English) and Alba (British English). Pick one and press **Download voice**; voices are stored in `<game dir>/friendai/models/tts/` (about 67–82 MB each). Russian systems get Irina, everything else Lessac. Each voice carries its own license, shown under the dropdown: the model files are mostly MIT, the LibriTTS-R voice is CC BY 4.0, and the training-data terms vary.
- **OpenAI (paid)** — the OpenAI speech API with a key, a voice and a speed. The base URL can point at any OpenAI-compatible server, including a local one, which needs no key.
- **Google Cloud Text-to-Speech (paid)** — a key, a voice, a language and a speed; audio comes back as LINEAR16.
- **ElevenLabs (paid)** — the ElevenLabs text-to-speech API; a key, a voice id and a speed.
- **Yandex SpeechKit (paid)** — an API key, the cloud folder id, a voice, a language tag, a speed and 16 kHz PCM output.

Only the reply text leaves your machine, and only for cloud synthesis; local voices never send it anywhere. For cloud recognition only the recording leaves. Keys are client-side for both directions: they live in the client config, may reference an environment variable (`env:OPENAI_API_KEY`), travel only in an HTTP header, and never appear in logs, chat or error messages. Friendai never retries a paid request automatically.

Replies from a provider that supports streaming (today the OpenAI-compatible chat API; every other protocol buffers) are delivered as ordered sentences: the client keeps them in order, drops duplicates and a sentence from an older session, and reports one toast if the stream is cut off before its last sentence. **Stream replies** (Settings → Voice → Synthesis, on by default) can be turned off to buffer the whole reply on the client before speaking.

Volume, the output device, the maximum length of a spoken phrase and speaking replies addressed to other players are on the same screen. **Voice comes from the companion** is on by default: every reply plays from the companion's position, pans left or right as you turn, and fades with distance until it is silent at the hearing radius. Turn it off to hear replies centred at full volume. **Test voice** speaks a sample sentence. Pressing push-to-talk or the **Stop speaking** key (unbound by default; set it in Controls) cuts a reply off.

**Voice output** chooses what plays a reply that comes from the companion. **Off** uses Friendai's built-in output on the device chosen above. **Auto** (the default) hands the voice to the optional [Simple Voice Chat](https://modrinth.com/plugin/simple-voice-chat) mod, which plays it from the companion like another player's voice; with [Sound Physics Remastered](https://modrinth.com/mod/sound-physics-remastered) also installed, the voice then echoes in a cave and is muffled behind a wall. It needs that mod installed, its first-run setup finished and its voice chat connected (in singleplayer it connects on its own unless you turned its local server off), and **Voice comes from the companion** on; the volume slider still applies, while the output device and the voice-chat volume follow Simple Voice Chat's own settings. Whenever it cannot be used — the mod is missing, disconnected or its sound is switched off, or the reply is the settings preview — the built-in output speaks instead. Only your own client hears this voice: nothing is sent through the voice-chat server. In `friendai-client.json` the choice is `voice.tts.playback`: `auto` or `builtin`. With Auto, an armed wake word can also listen to your own outgoing voice-chat audio. If voice chat is disconnected, muted or disabled, the armed wake word uses Friendai's built-in microphone.

## Resource knowledge and search

Companions scan a 90° cone in the direction their head faces, alongside their usual nearby and search sweeps. The
cone reaches 64 blocks by default in loaded terrain. Set `tasks.resources.observationRadius` in the server config
to change the range (up to 128 blocks). An exposed tree can become a destination for an order to gather wood.
Block sightings go into the owner's resource knowledge. Living entities are remembered at their last seen
position for up to 10 seconds, and a search checks that the entity is still there.

The server keeps a separate resource atlas for each owner in `<world>/friendai/knowledge/<owner-uuid>.json`. It records block locations only after the companion has a clear sight ray or confirms its own successful mining break. Counts are historical observations; a remembered site can be covered or depleted, so `known_resources` reports age and uncertainty and never promises the old count is still available. Its model-facing result is capped at three sites. Acquisition ranks those remembered candidates by approach evidence, historical supply, tool readiness and estimated round-trip cost, then rechecks the chosen site on arrival; a route refusal does not erase valid resource evidence. Queries use saved evidence only and do not load chunks.

Container contents are cached only after the companion opens a container during an authorized check or transfer. That bounded record backs `find_stored_item` (where it last saw an item, with age, reporting stock re-read for the question apart from containers only remembered), coordinate-free `take_items`/`store_items` and `move_items` between two containers; `obtain_item` may use a recent same-dimension snapshot within 16 blocks to choose a chest source, then it opens that container and verifies the live contents before taking items. A closed container is never inspected during discovery, and a stale record is always revalidated on arrival.

`search_resource` lets a trusted player request a bounded search. The companion chooses deterministic surface viewpoints and reports a resource only after direct sight. It does not infer a hidden ore vein from terrain. `strategy=mine` can use the existing guarded mining route when a suitable durable pickaxe is available; torches are optional and only light the way as it digs. `strategy=cave` requires a recently observed, unobstructed open-air sight corridor descending through an entrance to a visible interior wall; without that evidence it refuses to depart. Entrance evidence is transient, owner-scoped, expires after five minutes, and does not reveal resources by itself. A repeated request reuses the saved budget only while an interrupted session for the same owner, dimension and goal is recent and started from the same place. A search saved by a world reload resumes from its own checkpoint instead of starting over, while owner logout still interrupts it.

Search policy is under `tasks.resources` in `config/friendai-server.json`: local searches default to 64 blocks and 2,400 ticks. Expeditions are enabled by default and also require companion chunk loading; set `allowExpeditions` to false to forbid them. They hold at most the next-leg chunk ticket; with chunk loading disabled, the companion stops at its current loaded frontier. The atlas, coverage and executed trails are owner-scoped and bounded.

`excavate` mines a bounded shape rather than a resource count: a box between two corners, a tunnel, a descending stair, a shaft or a strip mine with alternating branches. A stair is always a walkable passage at least three blocks high, and the companion carves it from inside its own cross-section. One call covers the whole region; `count` stops early and `until_item`/`until_count` stop once that many items were actually taken. Cell by cell it uses the same protection, support, lava, drop-guard, tool and inventory rules as `mine_blocks`; containers, lava and protected places are never broken by default. A long excavation writes a bounded checkpoint and resumes after a reload without re-mining cells it already took.

In survival, `mine_blocks` and `mine_block_at` plug water or lava above or beside a target with a carried building block before the first break, then mine it; with nothing that can plug the fluid they refuse and name it instead of flooding or burning the opening. `excavate` keeps its strict fluid refusal (liquids only with `allow_liquids`). `survey_underground` reports a compact read of the surroundings for underground work: depth, facing, light, health, hunger and the nearest visible ores, lava and water by relative direction within a bounded scan radius (4–10 blocks, default 8); it never reports a block behind stone.

## Goals and planning

For an objective with several parts ("build a house and bring iron") the companion records a goal with how it will know it is done, and the goal survives plans, failures, death and restarts. It keeps working on it through the task queue, reads the facts of every finished task (items gained and lost, what is still unmet) and, when a step fails, gets a diagnosis and a remedy it has not tried yet. After a few failed repairs it stops and asks you what blocks it.

When work is waiting or stopped, the companion menu's Tasks tab shows each task's measured result, its blocker and the suggested next step; the Overview tab shows why work is held (paused by you, owner away, combat, inventory, self-care or stopped by you). If automatic planning fails, the model gets one chance to answer and, when it cannot, you hear one localized reason naming the timeout, missing input or unavailable planner instead of silence. Non-owners see neither private routes nor logs. A step that needs you within reach (for example a handover) can wait on its own guard while earlier independent steps finish, when offline work is allowed; with offline work disabled the companion pauses all owner work while you are away.

Every player message starts from the same bounded set of tools — looking around, moving, remembering, inventory, crew and the queue controls — whatever language it is written in. The model itself decides whether to answer, ask a question, call a tool, unlock another tool family with `request_tools`, or ask the planner for a draft with `request_plan` (set `show_only` when you want to see the plan before anything starts). A live troubled plan, an idle unmet goal and a free-time shift still get a drafted plan automatically. The planner returns a validated plan that is queued with your access level and can never use a tool you may not use; under `plannerMode: always` it also drafts every owner player message before the model answers. A plan shown for approval is never started by chat words alone: the owner approves it with `/friendai plan approve <id>`, and trade spending is likewise opened only by the typed trading menu. Settings live under `agent` in `config/friendai-server.json`:

| Setting | Default | Meaning |
|---|---|---|
| `toolRouting` | `true` | Send the model only the bounded player catalogue plus the tool families it unlocks with `request_tools` for that turn; `false` sends every tool. |
| `initiative` | `assistive` | `passive` never starts on its own; `assistive` nudges an idle companion toward an unfinished goal and starts its own free-time work after the idle wait; `autonomous` starts that free-time work itself after at most two idle minutes instead of asking what to do next (when free time is off or idle start is disabled it only asks). Free time is configured separately under `freeTime`. |
| `maxReplans` | `3` | Replans per goal before the companion asks for help (0–10). |
| `goalTickSec` | `30` | Seconds between nudges toward an unfinished goal (10–600). |
| `promptBudget` | `24000` | Character budget of the system prompt; `0` means unlimited. |
| `planner` | none | Name of a profile to use for planning; empty uses the active profile. |
| `plannerMode` | `auto` | `auto` plans a troubled plan, an unmet goal and a free-time shift, and lets the model ask for a plan with `request_plan`; `off` never asks the planner, so free time uses its deterministic fallback; `always` also drafts a plan for every owner player message before the model answers, for diagnosis. |
| `plannerRetries` | `2` | Total planner send attempts (1–4). A plan the planner rejects as malformed but repairable gets one bounded corrective send with the exact validation error; a reply that names a real blocker or is truncated is not resent. A transport fault *inside* one send is still retried by the HTTP layer, and the planner re-sends a failed send only while its deadline has time left, so this is a count of sends, not of HTTP requests. |
| `plannerTimeoutSec` | `400` | One deadline for the whole planner consultation, retries included (5–600). The planner keeps its own HTTP budget, so this may be longer than `brain.requestTimeoutSec`. |

## Routines

Ask for a timetable in chat, for example “every morning feed the cows and mine ten logs”. The companion records one routine per owner: a name, a game-time phase (`morning`, `day`, `evening`, `night`) or an interval in game minutes, and one to eight steps made of existing tools. `list_routines` shows the next due time and the last result; `cancel_routine` removes it.

- Due work enters the ordinary queue with your authority. It never goes ahead of an owner order, and a running free-time shift is stopped at its safe boundary — except a safety reflex (survival, shelter, hunger), which is left alone.
- A window missed while the server was off is skipped, never replayed, so a long absence cannot build a backlog. A `/time` jump only moves the next due tick forward. Each occurrence advances the timetable exactly once, so a finished morning leaves tomorrow's morning due — it is never skipped.
- The routine and its last outcome are saved under `<world>/friendai/routines/`. A crash between queueing the plan and saving the routine is repaired on the next start: the plan it queued is found again, its result is recorded once, and the run counts toward the limit. Only a plan that is really gone is reported as `interrupted`, and it is never repeated.
- Setting initiative to passive or disabling free time stops new dispatches; work already queued is allowed to finish. `list_routines` and the menu's **Routine** row show the next due time and the last result.

## Portal travel

`travel_through_portal` walks the companion through a lit nether portal. If no lit portal is within 16 blocks and the destination is the Overworld or the Nether, it first builds and lights a 4×5 obsidian frame from carried materials, then enters it. The trip never teleports the companion: entering the portal block lets vanilla apply its own dimension rules and landing search. Before departure the source portal is saved as the `return portal` place (kind `portal`); a place you named yourself is never overwritten, a removed or renamed anchor is not recreated silently, and the trip falls back to the nearest portal. The End is not buildable through a nether portal and is a typed refusal.

## Trading

The owner can ask the companion to find loaded villagers, wandering traders and adult piglins, inspect exact vanilla offers, query remembered prices and preview explicit spending limits. Market notes are saved per owner under `<world>/friendai/trading/`; quotes and locations expire independently, and every purchase rechecks the live merchant offer. Orders use the companion's own reputation and inventory and never refresh stock or change professions by force.

Merchant orders require per-item caps and reserves. Queue retries share the original owner turn's scope and cannot increase its limits; pending purchases are not replayed after a restart. `obtain_item` considers a merchant only when that same owner turn already supplied an explicit trade budget and payment fingerprint. It only plans component-neutral outputs; exact component trades use `trade_item`.

The `barter` tool uses a real adult piglin and vanilla gold interaction. Its outputs are random, so the companion reports only drops attributed to that attempt and stops rather than paying again if an accepted ingot has no observed result. It defaults to at most eight gold ingots per order. Trading controls are owner-private in the Traders tab. Server defaults live under `tasks.trading` in `config/friendai-server.json`; `enabled` can turn all trading tools and UI actions off.

## Memory retrieval

Memory retrieval is an opt-in, default-off setting under `memory.retrieval` in `config/friendai-server.json`. `lexical` selects the facts that share words with your message, filtered by caller visibility and redacted before scoring, within `retrievalTopK` and `retrievalMaxChars`; it is a word match, not a semantic model, and it runs entirely on the server with no provider or download. A missing or stale derived index is rebuilt from the owner's memory file; forgetting or replacing a fact makes it immediately unretrievable, and the ordinary bounded memory block remains the fallback.

## Conversation memory extraction

An opt-in, default-off `memory.conversationExtraction` setting in `config/friendai-server.json` lets an owner ask the companion to condense recent ordinary conversation into remembered facts. The pass runs through the existing model gateway in bounded batches, keeps at most one request in flight per owner, masks keys before sending, accepts only strict JSON facts without secrets, URLs or coordinates, and stores accepted facts as ordinary owner facts with conversation provenance; turning memory off stops extraction and a failed request leaves the pending lines for a retry. Set `memory.reviewConversationFacts` to hold inferred facts as a bounded pending review list in the Memory tab instead of activating them immediately: approve or reject each proposal by its stable id, approval inserts it through the ordinary memory checks, source links show only retained public conversation line ids, clearing the chat drops pending proposals, and explicit remember commands still take effect at once.

## Languages

The interface is available in English, Russian, German (`de_de`), French (`fr_fr`), Spanish (`es_es`), Brazilian Portuguese (`pt_br`), Simplified Chinese (`zh_cn`) and Ukrainian (`uk_ua`). The companion replies in the language you write in, or in a fixed language if you set one. Local Piper voices exist only for Russian and English; a translated interface does not add a local voice, so cloud synthesis or English/Russian speech is still required for other languages. To add a language, see [CONTRIBUTING.md](CONTRIBUTING.md).

| Language | Code | Interface | Local voice |
|---|---|---|---|
| English | `en_us` | yes | yes |
| Russian | `ru_ru` | yes | yes |
| German | `de_de` | yes | no |
| French | `fr_fr` | yes | no |
| Spanish | `es_es` | yes | no |
| Brazilian Portuguese | `pt_br` | yes | no |
| Simplified Chinese | `zh_cn` | yes | no |
| Ukrainian | `uk_ua` | yes | no |

## Download and releases

Releases are published on the [Releases page](https://github.com/NemoKing1210/Friendai/releases). Each one carries
exactly one mod jar, `friendai-<version>.jar`, and `friendai-<version>.jar.sha256`; download both, check the checksum
(`sha256sum -c friendai-<version>.jar.sha256`, or `shasum -a 256 -c` on macOS), and put the jar in `mods/` on the client
and on the server. The release notes are the `CHANGELOG.md` section for that version.

When `mod_version` changes on `main`, a green `CI gate` triggers the release workflow. It takes the verified jar
from that CI run, tags the tested commit `vX.Y.Z` and publishes the release with notes for that version.
See `CONTRIBUTING.md` for the dry run and local checks.

## Contributing

Read [CONTRIBUTING.md](CONTRIBUTING.md) for the branch, commit, test and translation rules.

## Building

```bash
./gradlew build        # compile, unit tests and in-game tests
./gradlew test         # unit tests only
./gradlew runGameTest  # Fabric GameTests only
./gradlew runClient    # start a development client
```

## License

[MIT](LICENSE)

Chest boats and chest minecarts work as mobile storage endpoints: `store_items`, `take_items`, `check_container` and `move_items` accept their entity UUID; `ender_chest: true` (or `from_ender_chest`/`to_ender_chest` for `move_items`) selects the companion owner's own ender chest, never another player's.
