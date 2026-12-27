# ARCHITECTURE.md

The reference half of the project guide: what each source set and package is for, how one chat turn and one task run,
what is persisted where, what crosses the network, and who may do what. Read it before changing a package you have not
worked in.

`AGENTS.md` is the other half and the one every session loads: commands, workflow, testing, git hygiene, versioning.
When a file here disagrees with the code, the code wins — fix the stale file in the same commit.

## Source sets

The root Gradle project remains the Loom mod and uses `loom.splitEnvironmentSourceSets()`; one mod (`friendai`) spans
`main` + `client`. The included `:engine` Java library is compiled separately and embedded once in the distributed mod
jar. Engine owns foundation text/diagnostics/limits/persistence contracts, execution queue/tool contracts, agent
turn/planning/prompt/routing and LLM model/protocol/provider logic, game-independent feature policies including
speech, and JVM configuration, speech HTTP/model-download, appearance HTTP and persistence adapters. Native speech
engines and client audio remain in root/client.

| Source set | Path | Contains | Notes |
|---|---|---|---|
| `engine main` | `engine/src/main/java` | Foundation and persistence contracts, execution, agent and feature policies, JVM config and persistence adapters | No Minecraft, Fabric, optional UI or native audio compile dependency. |
| `engine test` | `engine/src/test/java` | Pure unit tests | Root `test` aggregates `:engine:test`. |
| `engine testFixtures` | `engine/src/testFixtures/java` | Reusable pure fakes | Never included in the shipped mod jar. |
| `main` | `src/main/java` | Pure layers, Minecraft-layer server/common code, resources | The shipped jar's common half. |
| `client` | `src/client/java` | Renderer, screens, HUD, keybinds, voice capture, speech output | Loaded only on the client. |
| `test` | `src/test/java` | JUnit tests and reusable fakes | No Minecraft at runtime. |
| `gametest` | `src/gametest/java` | Fabric GameTest classes plus `GameTestSupport` | Separate mod `friendai-gametest`; entrypoints listed in `src/gametest/resources/fabric.mod.json`. CI's shard map is `.github/gametest-shards.json` and `scripts/run-gametest-shard.sh` boots one class per server. |

## Where to start

| Concern | Start here |
|---|---|
| Pure text contracts | `engine/src/main/java/dev/friendai/foundation/text` (`UserMessage`, `UserFacingException`, `LanguageDetector`, `LanguageMemory`). |
| Self-knowledge (log, transcript, memory compaction) | `features/memory/minecraft/tool/SelfTools`, `features/memory/transcript/`, `features/memory/MemoryAudit`/`MemoryCompactor`, `agent/turn/LogActions`, `infrastructure/persistence/transcript/TranscriptStore`, `client/ui/MemoryTab`. |
| Pure feature policies | `engine/src/main/java/dev/friendai/features/` (`navigation`, `mining`, `construction`, `farming`, `fire`, `combat`, `survival`, `creative`, `crafting`, `acquisition`, `knowledge`, `cartography`, `places`, `placements`, `trading`, `memory`, `instructions`, `appearance`, `conversation`). |
| Mod init (common) | `FriendaiMod` — registers entity, sounds/commands, server lifecycle. |
| Client init | `client/FriendaiClient` — renderer, HUD, keybind and payload receiver registration; `client/runtime/ClientRuntime` owns connection and application lifecycles; `client/config/ClientConfigurationCoordinator` owns config I/O and effects. |
| Optional Mod Menu / YACL | `client/config/ModMenuIntegration`, `client/config/FriendaiConfigScreen`. |
| Brain loop | `engine/src/main/java/dev/friendai/agent/turn` (`CompanionBrain`, `PromptBuilder`, `ConversationMemory`). |
| Server lifecycle | `server/runtime/ServerRuntime`, `ServerRuntimeFactory`, `ServerRuntimeRegistry`, `ServerTickPipeline`. |
| Brain wiring per server | `server/agent/CompanionSessions`, `CompanionSession`, `AgentGatewayFactory`, `PlannerAdapter`, `server/agent/planner/PlannerInputFactory`, `TradingTurnAuthority`; `ServerRuntime` owns startup, tick and shutdown. Package-private `ServerServiceGraph` assembles the runtime services. |
| Tool registry and skills | `server/agent/tools/FriendaiTools` is the ordered bootstrap for feature-owned contributors and server-agent tools. `server/execution/tools` owns contribution, task-runtime and queue contracts; gameplay tools live with their feature under `features/*/minecraft/tool`. |
| Tasks | `task/Task`, `server/execution/ExecutionCoordinator`, `server/execution/persistence/`, and feature-owned `features/*/minecraft/task/`. |
| LLM access | Engine `agent/llm` models, protocols and provider routing; root adapters `llm/LlmClient` and `llm/http/HttpTransport`. |
| The companion | `entity/CompanionEntity`, `entity/CompanionManager`. |
| Places | `features/places/minecraft/PlaceService` (server-thread entry point with injected owner-book/settings providers, and the `task/PlaceLookup` implementation), `engine/.../features/places/PlaceRegistry` (the book), `engine/.../foundation/places/PlaceProtection` (which place refuses an autonomous job), `client/ui/PlacesTab`. |
| Search | `engine/.../features/knowledge/search/` (targets, ranking, hint, escort, budget, the resumable `SearchSession`/`SearchLedger`, and the pure `ExpeditionKitPolicy` departure check), `features/acquisition/minecraft/kit/ExpeditionKit` (the live-body adapter for it), `features/acquisition/minecraft/task/ResourceSearchDriver` and `SearchResourceTask` (with its restart checkpoint), `features/acquisition/minecraft/tool/ResourceTools`. |
| Storage | `engine/.../features/storage/` (bounded `StorageIndex`, `StorageTargets`, `StorageText`), `features/inventory/minecraft/storage/StorageIndexService` (query view over the knowledge store's container observations), `StorageTools` (`find_stored_item` reports verified and remembered stock apart, `move_items`, `check_containers`, coordinate-free take/store), `task/interact/ContainerTour`, `task/interact/ContainerTakeRun` (the bounded candidate walk both coordinate-free take paths use), and `ContainerAccess.refreshLive` (the five-minute live view). |
| Commands | `command/FriendaiCommands`, `command/PlaceCommand`. |
| Networking | `server/net/` owns server registration, session admission, dispatch and streams; `transport/payload/` contains Fabric wrappers; `client/net/ClientProtocolNetworking` owns client receivers. |
| Configuration | `engine/.../infrastructure/config/ConfigStores` wires production schemas, `ConfigMigration` defines adjacent steps, `ConfigStore` owns protected I/O; `ServerConfig`, `ClientConfig`, `VoiceDraft`, `VoiceConfig`, `SecretResolver` hold settings. The tests over the migration chain are the source of truth for which older versions still upgrade; unknown/future versions remain untouched. `engine/.../features/settings/SettingsModel` is the screen's pure model: the tab and Basic/Advanced catalogue, query matching over key, label and tooltip, reset scope and the first validation line; the YACL screen only adapts widgets to it. |
| Server settings | `server/configuration/ServerConfiguration`, `ServerSettings`, `ServerSettingsResolver`; each server publishes an immutable snapshot, and active tasks keep the snapshot captured at start. `engine/.../features/trading/TradingRuntimeSettings` is the immutable policy shared with the trading adapter. |
| Task settings contract | `engine/src/main/java/dev/friendai/execution/settings/TaskRuntimeSettings` — immutable execution settings with no Minecraft dependency; `ResourceSearchSettings` beside it carries the search radii, budgets, expedition and escort policy that `TaskContext` derives from the server config. |
| Tests | `engine/src/testFixtures/...` (reusable pure fakes and scenario fixtures), `src/test/java/dev/friendai/` (root adapter tests and their package-local helpers), `src/gametest/.../GameTestSupport` (world helpers). |
| Speech input | `features/speech/stt/` (protocols, presets and the `LocalSttCatalog`), `features/speech/wake/` (`WakeWordPolicy`, capture session and the pinned `WakeModelCatalog`), `features/speech/` (PCM, readiness, `VoiceTranscript` wire-limit readiness, transcript capping and language policy, `VoiceUncertainty` resolving a spoken item near-miss against the registry, and the ordered submission queue `VoiceOutbox`), `infrastructure/speech/` (HTTP), `client/audio/` (`LocalSttBundleManager`), `client/voice/` (`CloudStt`, `WhisperLocalStt`, `SherpaStt`, `VoiceRuntime`, `VoiceSubmission`, `SherpaKeywordDetector`, `WakeWordHandler`), `protocol/speech/SpeechAcknowledgement` (operation 130, the server's answer to one admitted transcript), `protocol/speech/CompanionTextSpeechView` (operation 131, a translatable speech line resolved on the client). |
| Speech output | `features/speech/tts/` (protocols, queue, gates and voice catalog), `infrastructure/speech/` (cloud clients), `client/audio/` (local model management and `LocalTtsEngine`, sherpa native binding), `client/tts/` (`SpeechRuntime`, `SpeechOutput`, `SpeechPlayback`, `SpeechKeybind`), `client/voicechat/VoiceChatPlayback` with `integration/voicechat/FriendaiVoicechatPlugin` (the optional Simple Voice Chat backend over the pure `VoiceFrames`, `FramePacer` and `PlaybackBackends`); replies leave `server/agent/chat/CompanionSpeaker` as typed speech views inside `ProtocolViewS2CPayload`. |

## Overview

Bottom-up. The dependency rule is per class/module, not per package: **engine classes must not import
`net.minecraft.*`, `net.fabricmc.*`, optional UI libraries or native audio bindings**. `server/agent/chat/`,
`server/agent/perception/`, `server/net/` and `perception/resource/` are Minecraft-facing adapters;
`agent/perception/` holds pure perception views. `transport/` adapts typed engine protocol values to Fabric payloads.
JVM adapters live in `infrastructure/`; feature packages depend on ports and foundation contracts, never on
infrastructure implementations.

```
root Fabric mod  (server/entity, client source set, bootstrap and adapters)
   |  depends on the game-independent module and embeds it in the mod jar
engine  (foundation, execution contracts, agent, pure feature policies, presentation, JVM infrastructure and LLM protocols)
```

Cross-feature dependencies are explicit and directed, and `PackageDependencyRules` enforces every dependency with
positive and negative fixture coverage: social reads an owner's own durable statements out of memory, and the reverse
`memory` → `social` edge is the bond. `foundation/` and `world/` are the shared kernel: a pure policy two features
need lives in `foundation`, a Minecraft helper two features need lives in `world`, and neither kernel layer may name a
feature, an adapter or a runtime package. Navigation drives live digging and bridge-material gathering through the
kernel's block-breaking and `MaterialGatherer`; mining uses the kernel's `PathSearch` and `PathExecutor`. Acquisition
may call creative capability operations, but it cannot construct creative task implementations. Interaction consumes
the creative command policy, combat threat checks, and the kernel's public entity-movement and target APIs; navigation
does not construct interaction tasks. Inventory reuses acquisition's tool-requirement data, kernel target/movement
APIs, remembered-place queries, and the pure hunger model; container opening and item transfer mechanics are shared
through `task/interact/ContainerSession` and `ContainerTransfer`. Animals uses combat threat facts, the kernel block
matcher and navigation approaches; combat uses the kernel equipment helpers, navigation and the pure hunger model;
construction uses fire hands for safe clearing; survival composes combat threats, cooking, farming, knowledge
observations, mining and navigation support; fire uses crafting, mining and navigation adapters. Feature Minecraft
tool adapters may depend on exactly `server/execution/tools/FeatureToolContributor`, `FeatureToolRegistry`,
`TaskToolDefinition`, and the nested `TaskToolDefinition.Factory`, `TaskToolDefinition.CallerFactory`, and
`TaskToolDefinition.QueueTraits` helpers to register contributions; server runtime services remain outside the feature
boundary.

The feature graph is acyclic with no baseline file: a cycle between two feature packages is fixed by moving the shared
part into the kernel or turning one side into a port, not by recording an exception. `FeatureGraph` computes strongly
connected components over class-level edges and fails the build on any component larger than one package.

## Pure Java modules

### Model protocols, wire contract and configuration

- `engine/.../agent/llm/model/` — `Message`, `ToolCall`, `LlmRequest`/`LlmResponse`, `LlmException`, `SystemPrompt`
(the stable prefix and the per-turn remainder, so a provider can cache the former), `Usage` (input, output and cache
read/write tokens). Invariant: a malformed tool-argument value — arguments JSON that is not an object, or an
`input`/`args`/`arguments` field holding a non-object — leaves `ToolCall.arguments == null` while `rawArguments` keeps
the text, so `ToolRegistry` refuses it; only an absent or null field means a genuine empty call. Gemini's opaque
`signature` must be echoed back.
- `engine/.../agent/llm/protocol/` — one class per wire format: `OpenAiChatProtocol`, `OpenAiResponsesProtocol`,
`AnthropicMessagesProtocol`, `GeminiProtocol`, `OllamaProtocol`; each has `toWire`/`fromWire` and calls the
`JsonHttpTransport` port. Anthropic and Gemini must receive consecutive USER/TOOL messages as **one** user message;
malformed arguments serialize as `{}`. A prompt with a stable prefix is sent so the provider can cache it: Anthropic
puts the system text in blocks and its one `cache_control` breakpoint at the end of the stable block (which also
covers the tool schemas before it) and keeps the plain string form when there is no stable part, Gemini sends the two
parts in order, and the OpenAI and Ollama formats send the joined text. Cache token counters are read back into
`Usage`.
- `engine/.../agent/llm/provider/` — presets, routing and `ContextWindows` (conservative per-model context sizes with
an unknown-model fallback) as **data**: `ProviderPreset`, `RoutingRule`, `Route`, `LlmProfile`. First glob match wins;
base URL precedence is profile → rule → preset. Protocols and presets are registered in
`ProviderRegistry.withBuiltins`.
- `engine/.../protocol/` — the pure version-1 companion wire contract: explicit family/operation IDs, bounded frame
and bootstrap codecs, request sequencing, capability negotiation, pure handshake session state, typed C2S requests and
framed control/memory/places/instructions/trading/debug/speech views. It contains no Fabric or Minecraft classes. Root
adapters are in `transport/`, `server/net/` and `client/net/`.
- Root `llm/http/HttpTransport` implements the engine JSON transport port and retains retries only for retryable error
kinds, HTTP-status mapping and key redaction; root `llm/LlmClient.complete` resolves the route and delegates. The
exchange future is the caller's: cancelling it cancels the attempt in flight, the backoff that follows it and every
later attempt, so a stopped turn spends nothing more, and one budget covers the whole exchange — each attempt gets
what is left of it, a retry that would outlive it is not scheduled, and the streaming path's fallback starts only
while that budget still has room. Protocols decode on that same future through `ProtocolSupport.decode` rather than a
dependent `thenApply` stage, so a cancel reaches the exchange underneath instead of detaching the answer.
- `infrastructure/config/` — `ConfigStores` composes production stores with `ConfigMigration` adjacent steps and
  validators.
  - `ConfigStore` limits reads/writes to 8 MiB, validates upgrades before I/O, preserves unknown fields through later
    saves, makes unique byte-exact `.v<source>.<unique-id>.bak` backups and requires atomic replacement.
  - `ConfigFileOperations` is the package-local disk seam; `ConfigJson` preserves extension fields in objects and
    arrays, matches reordered entries, and refuses ambiguous edits with unmatched extension data.
  - Failed upgrades/read/backup/replacement leave originals read-only and use defaults in memory; reload retries.
  - Unknown, missing and future schema versions remain unsupported and untouched.
  - Corruption recovery retains a separate `.bak` and never logs parser contents.
  - `ServerConfig` and `ClientConfig` hold defaults and validation, and the chain's tests are the source of truth for
    which older versions still upgrade; `VoiceDraft`, `VoiceConfig`, `SecretResolver` (`env:NAME`) support editing.
  - A key typed into a config is stored there in plaintext, so `env:NAME` is preferred; keys are never logged, put in
    a URL, or included in toasts and error messages, and the settings screen masks them until **Show key** is pressed.
- `engine/.../foundation/text/` — `UserMessage(key, args)` and `UserFacingException`: the only player-facing protocol
flowing out of pure layers; `LanguageDetector` (script counts plus a few stopwords, quoted spans and `/commands`
ignored) and `LanguageMemory` (commits the first confident sample, switches only after three in a row, and re-adopts
the stored value before each sample so a language forgotten in the menu is learned again from the next message) learn
the owner's language. `foundation/session/ClientSessionId` names one client connection, so a callback queued by an
older connection can be rejected.

### Tool execution and the agent layer

- `engine/.../execution/tool/` — `Tool`, `ToolRegistry`, `ArgValidator`, `SchemaBuilder`, `AccessLevel`/`Caller`,
`PlanParser`, `InventoryAccess`, `StopScope`. `ToolRegistry.run` never throws: unknown/disabled tool, wrong access,
bad JSON or schema violation become `ToolResult.error`. A documented argument alias is applied everywhere a call is
parsed — a direct tool call, a plan step and a `queue_edit` — so the same call means the same thing on every path.
`ArgCoercion` unquotes top-level numeric and boolean strings before validation on all three paths. Access is ordinal
`GUEST < TRUSTED < OWNER`; the default minimum is `TRUSTED`. Gameplay contributors live with their feature; the
ordered server bootstrap is `server/agent/tools/FriendaiTools`.
- `engine/.../agent/turn/` — `CompanionBrain` (the agent loop, one principal per turn), `PromptBuilder`,
  `ConversationMemory`, `AccessResolver`, `BrainEvent`, `AgentSettings`, and the ports the agent layer plugs into the
  loop: `GoalSource` (the goal shown in the prompt) and `PlannerPort` (consult the planner, queue its plan).
  - `SkillTurnSession` is the boundary to the root instructions adapter.
  - Invariants: at most one LLM request in flight per turn; a generation counter silently drops late responses,
    including a planner proposal that arrives after a stop; only a failure the running turn is about (its plan or
    goal, or a stand-alone job answering the owner's own order) replaces an in-flight answer, and an owner line that
    opens by restating the order aborts that answer so the correction opens the next turn, while an unrelated
    background failure waits for its own turn; trimming drops whole leading USER turns so history never starts with a
    tool result, and a tool result longer than `ToolResultText.MAX_CHARS` is cut in the middle as it enters the
    history — beginning, end and a count of what was left out — while the observers and `RepeatedCallGuard` still see
    it whole.
  - Trimming keeps the conversation's durable threads: `ConversationThreads` extracts a decision, a commitment, an
    open question or a referent ("the second one") by an explicit marker, and `ConversationSummary.merge` renders
    those ahead of its newest-lines recency digest inside the same 1,200-character bound, so the line a later "build
    the second one" refers to survives even when newer small talk would have pushed it out.
  - A successful `queue_add` with no failed calls or other queue mutation ends the turn when a reply survives
    ReplyGuard, or silently when an event-only recovery queued a replacement; a batch containing a player message
    still needs an answer.
  - The batch is cut where the owner's ordered stream changes audience: the first older line of the other kind (typed
    chat next to push-to-talk) waits with everything after it for its own turn, so a newer correction never runs
    before the command it corrects.
  - A reply that arrives beside tool calls is held until the whole batch settles: every call admitted means the text
    describes work that really started, and one refused call drops that text so the next response, which has the real
    tool result, answers instead — a start claim is never spoken ahead of admission, and early streamed sentences are
    released only on a `CHAT` route or an `ACTION` turn whose input cannot launch any tool (no action verb, world topic
    or question; `TurnRouter.isSafelyConversational`), so ordinary small talk speaks as it streams while a work order
    or a lookup question waits for the whole reply.
  - A final answer that delivered nothing early is spoken from the guarded text the owner reads rather than from the
    raw stream (`StreamSpeechPolicy.finish` with that text), so a reply the guard had to rewrite — a namespace or a
    coordinate it strips — still reaches speech once inside the same stream and cannot be silenced by a raw prefix the
    guard refuses.
  - A held line that a failed call withholds is rewritten to the `[silent]` sentinel in the stored assistant message
    (`ConversationMemory.amendText`), so the next request keeps the call envelope and its ordered results without
    carrying prose the owner never heard as if it had been delivered.
  - `CompanionSpeechPolicy` treats a successful `TaskFinished` inside a plan as an intermediate step: the plan's
    terminal event speaks once, while direct work, failures, blockers and player lines keep their voice.
  - Every request is fitted into one budget before it leaves: `RequestBudget` estimates tokens conservatively and
    shares the model's context between the system prompt, the history and the tool schemas, dropping optional schemas
    first (core tools and `request_tools` stay), then whole completed exchanges, never the current one or a
    call/result pair; a request that still cannot fit is refused with one translated
    `friendai.agent.request_too_large` line and no HTTP call.
  - The context size comes from `ContextWindows` through the gateway, with a documented conservative fallback for an
    unknown model.
  - Sibling brains share one `RequestGate` (`foundation/limits`): at most eight requests are in flight across the
    server and two per owner, a turn that is refused keeps its queued events and retries with one timer instead of
    failing, an owner turned away keeps its place in the waiting line, and an out-of-turn planner consultation is
    bounded separately by its own per-owner `PendingRequests.begin`, which replaces and cancels the previous one.
    Admission is work-conserving: a waiting owner that already holds its own two requests cannot hold the server's
    idle capacity, because the next waiter that fits is served in its place while the saturated owner keeps its
    more-desirable position. Player orders, crew lines and recovery reports wait as `INTERACTIVE` and free-time shifts
    as `BACKGROUND`, so a real order is served before optional work whenever both fit, and an upgraded wait keeps its
    arrival order.
  - A principal's conversation starts from `RecentConversationSource`: when a brain first answers a principal it
    restores at most eight delivered messages (four exchanges, oldest first, starting at a player line) from the
    transcript, so a follow-up after a reload or a re-summon can refer to the exchange before it; only player text and
    spoken companion text are restored, a guest's conversation is never restored, the source is consulted once per
    principal, and it restores only the audience class of the turn being started (a private turn restores private
    lines, a public turn restores only broadcast ones, and a line whose audience was never recorded counts as
    private), and pending player lines are batched by principal and class, so a private line and a public line from
    the same speaker never share a turn, a turn's audience is the narrowest line it contains, and the history is kept
    per principal and class so a public turn cannot see a private prompt or tool result.
  - `TranscriptClear` calls `CompanionBrain.clearConversationHistory()` so cleared text cannot come back (a running
    turn is cleared when it ends).
  - A successful `queue_add` with no surviving reply text on a player-only order gets one words-only follow-up request
    carrying the queue receipt so the model can acknowledge it naturally; if that reply is silent too, the turn ends
    silently.
  - A call the provider left nameless is carried under `ToolCall.UNNAMED`: every adapter names it at the wire
    boundary, the brain normalizes it before the assistant message is remembered, and its one ordered result is a
    typed refusal, so a malformed envelope can neither throw inside the offered-name check nor echo a null name into a
    later request.
  - Correlation is settled in the same pass (`CompanionBrain.correlationSettled`): a repeated provider id keeps its
    call and gains a `#n` suffix no other call in the response uses, so two calls with distinct ids and equal
    arguments still run independently and the transcript stays unambiguous, while a call with no id (or a blank one)
    is refused before it can touch the world and keeps its ordered place under a `missing-id-` placeholder, because
    the provider could not match a result to it; a response callback that still throws outside every handler ends the
    turn like any failure and drops the unanswered tail of the history.
  - `RepeatedCallGuard` keys each call by tool name and the whole canonical arguments — a short call by its literal
    text, a long one by a SHA-256 digest of the whole text, so a plan corrected past 512 characters is a different
    call and reaches tool validation. Every value keeps its JSON type and exact text and object keys are quoted, so a
    number is never the string of itself and a delimiter inside a string cannot merge two values. An identical call
    that already failed runs once more, any further copy reuses the recorded error as an ordinary ordered tool result,
    and a successful call clears the record because the world changed — except a read-only observation from
    `observesOnly`, whose success leaves the world as it was.
  - The planner is consulted at most once per turn, before the first model request; setting a goal or failing a
    `queue_add` never triggers a second consultation.
  - `BrainObserver` is the passive hook; `onReply` reports the text a player actually heard, `BrainObservers` fans one
    event out to the debug log and the transcript, and `LogActions` serves `read_log`.
- `agent/routine/` — the owner-defined recurring timetable: `Routine` (one routine, phase/interval trigger, 1–8 flat
steps, run cap, durable occurrence state, the owner's `report` opt-in to hear each success, and `lastBlocker`, the
`blockerKey` of the last failure the owner was told about), `RoutineSchedule` (game-tick next-occurrence, due,
missed-window and advance math with no wall clock), `RoutineSave` (bounded payload; `report` and `blocker` are
optional, so an older record reads quiet with no blocker) and `RoutineRepository`. A routine is one ordinary queue
plan; there is no second scheduler.
- `agent/` — the cognitive layer above the task queue, all pure Java.
  - `turn/StreamSpeechPolicy` keeps an early-speech prefix conservative until the full-response guard completes.
  - `coordination/` derives cross-companion claims from live queue jobs (`CompanionClaim`) and keeps bounded, expiring
    help requests (`HelpRequest`/`HelpRequestBook`) that grant only the named help, and bounded handoff offers
    (`HandoffRequest`/`HandoffBook`) naming a concrete bundle (`HandoffEntry`/`HandoffBundle`, at most six exact lines
    after tags resolve to carried stacks). Cross-owner acceptance revalidates both companions, both owners, the
    offered dimension, live approach range, stock, reservations and receiving room without touching either bag, then
    consumes the offer and starts one `HandoffRun`: the giving companion walks to the receiving companion's live
    position within throw reach, faces it and places the whole bundle as ordinary drops in one approach, and the
    receiving companion collects exactly those drop ids per line through the normal pickup path, records per-item
    receipts and exact leftover drops, and never credits unreceived items. Leftovers stay on the bounded in-memory
    run register for `HandoffCollectTask` (`collect_leftovers`), which retries only the recorded drop ids.
  - `HandoffSwap` is the pure all-or-nothing policy for a same-owner two-way swap: both directions, stock,
    reservations, bags and pickup eligibility are validated before either body moves, and the coordinator runs the
    two verified physical directions in a safe order chosen from live bag room. `HandoffRelay` tracks one relay order
    (receive a bundle from a donor, then deliver only the verified received amount to the owner via
    `HandoffGiveOwnerTask` or to another teammate through the same throw/receive pair); the coordinator advances its
    phases from the settled receipt run without a second queue or store.
  - `CrewReservations` bounds and expires claims on crew stock per owner: a shared objective claims each quantitative
    branch's requested items from real stock at admission, the `CrewStock` snapshot subtracts live claims before it
    advertises anything, and the claim is released when every branch settles or the objective is stopped. Two
    simultaneous orders therefore cannot commit the same stack twice; the physical transfer still uses the ordinary
    handover path.
  - A shared objective branch may wait for several predecessors, not just one: `TeamObjective.Branch` carries a
    `prerequisites` join list and admits only when every predecessor verified, so independent gather/scout/craft
    branches can run in parallel and the assembly branch joins them all. `ServerCoordination.ObjectiveBranch` accepts
    the same join list from an ordinary order; the older single-`prerequisite` field keeps working.
  - A shared objective's branch advances only on a receipt that proves it: `BranchEvidence` reads the branch role,
    tool, expected item and work result and credits the measured count (complete, partial or none), never the
    requested amount. A quantity tool with no receipt, a zero measurement or another item blocks the branch instead of
    verifying it, so a dependent job never starts on an unproven quantity; a build or interaction with no countable
    line is confirmed by its disposition. `ServerCoordination` emits one `team.outcome` evidence row per settlement.
  - A throw and a receipt are separate outcomes, and nothing recreates or refunds a committed drop.
  - `TeamAssignment` is the pure policy that divides one explicit team order: eligible workers are present, not
    paused, not busy, holding no live claim and within 64 blocks; capable, healthy, fed and lightly loaded workers are
    preferred, verified durable work experience (`WorkExperience`, one bounded level per productive measured outcome,
    stored per companion identity in `MemoryRecord`) is a soft tie-breaker after those, and predicted completion —
    each worker's straight-line distance to the nearest target, from the body position the server passes — outranks
    owner distance, so a worker beside a target is chosen before one that would only walk to it; owner distance and
    creation order break remaining ties, and each eligible worker takes the group nearest its own position; no tool,
    damage or speed bonus is granted; a target another worker still claims is never handed out again, touching
    footprints are serialized on one worker, and the decision is stable across rechecks so a restart reaches the same
    split.
  - Targets an initial crew allocation could not hand out stay in the run as outstanding work and are offered in
    further bounded waves as workers become free, while the original requested quantity remains the report's
    denominator.
  - It also carries the order's `StopRequest` (the whole order or one assignment), the per-assignment `Outcome` read
    from an existing `TaskWorkResult` receipt, and the aggregate `Report` with requested, verified and remaining
    quantities.
  - Before a delegated job is queued, `AssignmentReadiness` checks the target's typed state (present, owner stop or
    pause, held or busy work, required tool and inventory space) so an unprepared worker declines with a concrete
    blocker and the leader can pick or prepare another sibling without changing any queue or bag.
  - `TeamAssignment.recovery` chooses one bounded recovery wave for a failed partial or blocked assignment (reassign
    to an eligible sibling, retry the failed worker when it is the only eligible body, or keep the measured remainder
    as an explicit blocker), and `TeamAssignment.merged` adds the retry's verified work to the original denominator
    without double counting.
  - `TeamAssignment.targetOf` reads a reserved footprint back from the job's own `target` argument, `nextUnreserved`
    skips a target a live queue already names, `resumeOf` classifies a saved reserved job (`PENDING`, `FINISHED`,
    `REQUEUE`, `BLOCKED`, `STOPPED`) from its row and counted receipts, and `reconcile` adds the world check the queue
    cannot make: a probe filled in by the server tells a reservation whose work landed from a settled row that
    measured nothing and lost its tree (`RECLAIM`) and from a row still active when the tree vanished (`PARK`, kept
    for the owner to decide).
  - `TeamAdmission` performs per-tick fair admission (at most four world assignments per tick, owner rotation, a
    remainder keeps its place), and `TeamDispatch` is its one server-thread facade.
  - Production reaches this policy through `ServerCoordination` for a divisible crew order; the tree targets come from
    `TreeFinder` around the speaker and the block targets from a bounded scan of the named block type or tag around
    the speaker (one exact single-block footprint each), every assignment is an ordinary exact-target `fell_tree` or
    `mine_block_at` (`vein:false`) job on its worker's queue, and the aggregate is derived from the workers' own
    `TaskWorkResult` receipts.
  - `autonomy/` (`ShiftContract` states each free-time shift's purpose, budget and closed `ShiftStopWhen`;
    `WorkConflict` refuses autonomous work that duplicates a live job or an owner order, comparing the block a job
    works on when both owners' place books resolve the target — one owner's "home" is not another's, and one site
    under two names is the same work; `ShiftBlocker` keys a failure by its cause so a repeated blocker is reported
    once; `FreeTimeLogEvents` builds the durable `shift.start`, `shift.end` and `shift.report` records).
  - `goal/` (`GoalBoard`: one primary and up to three background goals with criteria that may carry a queue `Guard`,
    at most five 160-character lessons, a replan budget, and an optional deadline tick shown in the prompt as due or
    overdue; `GoalSave` encodes the target JSON payload; a finished goal a live queue guard still names is kept past
    the history bound and released once nothing asks about it, so a held `goal_met` step never loses its answer;
    `GoalService` uses the independent owner `GoalRepository`, so goals outlive the entity; its `update` is the one
    mutation the model's `update_goal` and the owner's panel both go through, and it requests the write only when the
    board accepted the edit, so a refused edit (a stale id, a blank text) leaves the board and the owner record
    untouched while the panel is told the goal was not saved), `route/` (`TurnRouter` picks chat, action, goal,
    recovery or event from deterministic English and Russian vocabularies in `agent/intents_*.json`, defaulting to an
    action with the fallback set (look, move, remember, handle items), because every other group stays one
    `request_tools` call away; `RouteSignals` and `PlanSignals` feed `PlanningPolicy`, which names a `PlanSubject` —
    owner order, unmet active goal, troubled plan or free-time shift — when the occasion deserves a plan, before the
    first model request, under `PlannerMode` (`auto` by default, `off`, `always`)), `tools/` (`ToolCatalog`: every
    tool belongs to a `ToolGroup` and may carry a "when to use" hint; a small core — stopping, looking around, reading
    the queue, asking for another family, finding a place — is always visible, and `request_tools` unlocks a group for
    the turn; queue and goal changes are the `QUEUE` group, so a greeting or a world notice carries no plan
    vocabulary, and the memory tools are `MEMORY` for the same reason; `conversationGroups`, `questionGroups`,
    `fallbackGroups`, `eventGroups`, `recoveryTurnGroups` and `readOnlyGroups` are the floors each route starts from,
    and `plan_validate` belongs to the `PLANNING` group, so no ordinary turn advertises it; a tool missing from the
    catalog is always visible, and a GameTest fails the build until every registered tool has an entry), `prompt/`
    (`PromptSection`, `PromptAssembler` with a character budget that cuts tool hints first, then rules, memory,
    mission and state, and never identity, speech, working method or role; a section that repeats between turns
    declares `stable()`, and the assembler puts every stable section ahead of the volatile ones and returns the
    boundary as a `SystemPrompt`, so the persona, speech and rule text a turn repeats can be cached by the provider
    while the perception, memory, mission, tool notes and speaker line that follow are read fresh;
    `PromptAssembler.forMode` gives a `CHAT` turn `DefaultSections.chat()` — the same identity, speech, facts and
    honesty rules without the queue, plan and handover guidance its tools cannot act on — while every other mode keeps
    the full set; `MissionText` renders the primary goal id, so `update_goal` and `finish_goal` can name it),
    `verify/` (`OutcomeChecker` turns before/after `WorldSnapshot`s into at most eight facts), `recover/`
    (`RecoveryAdvisor` classifies a failure text and suggests remedies not yet tried; `TriedRemedies` separates a
    remedy it only advised from one that was actually tried, so advice is never spent until a matching failure proves
    it ran, and a changed tool or cause can make the same remedy useful again; `FailureHandler` appends facts
    and diagnosis to events and spends the goal's replan budget, and adds a `tried:` lesson only once a repeat proves
    the remedy was executed; `RecoveryIncidentBook` keys one blocked plan job,
    charges every stand-alone failure while it is open, resets only on a fact it has not seen, and pauses the turn
    that carries the third failed attempt so it offers no tools and names one blocker instead of starting a chain of
    unrelated jobs), `plan/` (`Planner`, `PlannerObjective` (what one subject asks for, as prompt data),
    `PlannerInput`/`PlannerPrompt`, `PlanSubject` (the sealed set of planning occasions), `PlannerScope` (which tool
    names one occasion may plan with: the whole plannable set, except that a repair keeps only the groups its plan's
    steps belong to — the jobs' tools, and for a plan replaced before its first job exists the tools its own tree
    declares, so a held build is repaired with the build tool that queued it), `LlmPlanner` drafts one plan in one
    provider call, optionally in native JSON mode, with one deadline for the whole consultation
    (`agent.plannerTimeoutSec`, default 400 s) and at most `agent.plannerRetries` total send attempts (1–4, default
    2), where a transport fault inside one attempt is still retried by the HTTP layer and a failed attempt is sent
    again only while that deadline has time left; the planner keeps its own HTTP exchange budget, so a long deadline
    is not cut short by `brain.requestTimeoutSec`; a malformed reply gets one bounded repair — the same system prompt,
    the failed answer and the validator's exact error — before a second rejection is final and returned to the model's
    tool loop, while a truncation, a named blocker or a cancellation is never repaired, and a cancelled turn sends
    nothing further; `PlanAuthority` decides whether the failed
    or next-pending job's principal still holds every step's access, and `ReplanBudget` bounds goal-less repairs;
    `GoalCompletion` is the one reusable rule for whether a goal the world already proves is done — every criterion
    checkable and holding and the order covered — shared by `finish_goal`'s validation and the automatic close
    `SessionEvents` runs at a successful task or plan boundary: a fully proven goal closes with no provider call, its
    lookahead is retired through `onGoalClosed`, and a free-form or unmet criterion leaves it open.
    `PlanFailure` carries a code, bounded diagnostic, attempt and measured facts, `PlannerException` transports it and
    `PlanFailure.ownerMessage` supplies localized actionable guidance for UI and compatibility while `PlanFailure.ownerFact`
    gives a safe English fact for the model prompt; `PlanShape` says what one consultation can
    commit — the full grammar for a new plan or a whole unstarted tree, flat actions only for a repair a started plan
    commits through `queue_edit replace` — and the prompt, the parser and the input carry the same answer, so a tree
    is refused where it is parsed instead of after a provider round trip; `PlannerParser` distinguishes empty,
    non-JSON, broken JSON, truncation, invalid steps, a queue-cap overrun (`LIMIT_EXCEEDED`, with the limit kind, its
    observed and allowed value) from an over-long reply (`TOO_LARGE`), and request failures, and validates through
    `QueueParser`, so a plan can only use tools the requester may use; `QueueParser` reports a typed `LimitViolation`
    beside each cap error, so no consumer matches English wording; `PlanPatchPolicy.reject`/`rejectPlan` name what an
    edit may touch — a flat pending or failed step, or a structured tree that never started — and are the one rule
    both the preflight and the patch apply), `tick/` (`GoalTickPolicy` decides when an idle companion with an
    unfinished goal is nudged; only `autonomous` would ask what to do next, and that question is suppressed whenever
    free time can own the idle spell and start the companion's own agenda), `LookaheadPolicy` and `GoalRevision`
    decide without Minecraft whether an active goal in its plan tail, a free-time shift in its tail or near idle-spell
    expiry with a deterministic template, or a team run with an outstanding wave may have its next work prepared;
    one subject at a time (goal before shift before team) under the same owner, pause, stop, combat, budget and quiet
    gates, while `QueueEpoch` in `execution/queue` is a deterministic token over queue contents outside one target
    plan so that plan's own progress and archive leave it stable), `autonomy/` (free time: `FreeTime`
    state per owner saved through the independent `FreeTimeRepository`; `AutonomyFacts` in, including a nested
    `SelfFacts` with own hunger, XP, gear wear, bed/table/anvil at home and portal materials, and `TradeRef` trade
    places; `NeedsAssessor` agenda out (at most six needs, reflex or director) covering self-care, base, ladder, farm,
    trade, enchanting and nether needs; `ProgressionLadder` (wood → stone → iron → diamond as data, with the missing
    gear item ids a fallback asks for; the stage is chosen by gear alone, so an iron-equipped companion with no logs
    stays on its own stage and reports only that stage's stock, and `actionableStock` asks only for a mission's real
    shortfall plus the reached stage's own reserve, never an earlier stage's fixed list); `ShiftPolicy` (once a second: reflex, director, fallback template or wait; an
    expired shift closes; `FALLBACK_ORDER` builds the base and storage before ladder stock; owner work on that
    body, an active owner goal plan it carries and the quiet spell after a line addressed to it come first),
    `ShiftBudget` (director shifts per hour online and offline per companion, doubling backoff), `IdleStartPolicy`
    (free time starts after `idleMinutes` of owner quiet; an `autonomous` ceiling caps that wait at two minutes so it
    starts its own work instead of asking), `DefaultActivityPolicy` (the idle fallback follows the owner
    only when the follow mode is on and free time is not the companion's own business), `IdleWatchdog`, `ReflexPlans`
    (hunger, sleep, unload, shelter, farm creation, collect and the spent-budget fallbacks; the BUILD fallback caps
    its queued `obtain_item` target at 64 and marks the `build_structure` step `gather:true` so the build gathers the
    remaining stock), `WishPlans` (how an owner wish is read: the same intent vocabulary `TurnRouter` uses names the
    tool groups the words themselves describe, and the class renders the one honest refusal line a shift ends with
    when no model-drafted plan exists for those words — it plans nothing deterministically, so a guessed template can
    never turn a paraphrase into work the owner never asked for, and the shift's need, which is the general agenda's,
    cannot become the owner's work), `ShiftOutcome` (record, lesson, cooldown, new stage),
    `AwaySummary`, `DevelopmentPlan` (one durable milestone per companion from `BaseAgenda` facilities and
    `ProgressionLadder` gear, with measurable completion, bounded material target and next step; sibling claims skip
    shared facilities, construction permissions filter building steps, and unavailable prerequisites keep a concrete
    blocker; `roadmap`/`roadmapLine` show the next few permitted milestones so the free-time director can plan several
    steps ahead; `FreeTimePriority` is the owner's lasting free-time preference (none, food and farming, or base and
    workshop) that only ranks eligible non-urgent needs and milestones, while safety reflexes, owner orders, wishes
    and permissions stay first; `FreeTimeSave` stores the optional `development` map and `priority` with backward
    loading), `FreeTimeStatus`/`FreeTimeText` (owner and model lines, including the milestone, next step, blocker,
    preference and any reason for temporary other work); `AutonomyBounds` holds the owner's optional approved
    construction, gathering and mining places plus the travel limit from the remembered base, checked at plan
    admission (`FreeTimePlanGate`) and at every autonomous interaction/current position (`PlaceGuard`,
    `ExecutionCoordinator`), while owner orders keep their normal access; autonomous free time may also commission a
    bounded shared objective (`ServerCoordination.startAutonomousObjective`) for a facility milestone: the named
    supplier obtains the real material quantity, a verified physical handover (`share_items` branch backed by the
    existing `HandoffRun`) delivers it to a distinct named builder, and one explicit-coordinate `place_block` branch
    per approved site cell runs after the receipt verifies; a placement counts only when the live block is present at
    an allowed site, `TeamObjective.admitExternal` tracks the handover branch, and only the remaining deficit is
    retried under a bounded attempt count; available siblings are picked once per branch, unavailable workers defer
    with a concrete blocker and are retried on a bounded tick, and `stopAutonomousObjective` cancels only that
    autonomous board and its jobs; the supplier and builder are chosen from free eligible bodies in the same
    dimension first, so a shared facility chain does not wait on a busy leader; while the owner's leader has an active
    non-safety free-time shift on a development milestone, `FreeTimeDriver.coordinateCrewDevelopment` gives every idle
    loaded same-dimension sibling its own unclaimed milestone shift and planner request at once (skipping paused,
    stopped, busy, cooling, owner-work and already-shifting bodies), so the crew advances separate base parts in
    parallel instead of the leader acting alone; CompanionPickup requests one short-lived nod from CompanionBody only after a confirmed owner-gift transfer; the
    body plays it through the existing gesture path when free and near the giver, honouring idleGestures and a cooldown.
    Navigator pauses PathExecutor terrain edits when a new goal starts a replacement search, keeping safe walking momentum
    while stopping obsolete uncommitted breaks and placements. EntityApproach tries a bounded ring of reachable contact stances when the direct entity position is blocked and
    replans on a floor change during alignment. FlightNavigator retargets a materially moved destination from the current checked position with a bounded cooldown
    and validates arrival against the live requested point, keeping the walked prefix and collision-safe search limits.
    RouteMetrics records vertical travel, net displacement, wasted loop travel and opt-in braking ticks beside the
    existing horizontal distance, fed from Navigator's per-tick observation. FollowTask passes the followed body's crouch to MoveHelper and Pace: automatic following near a sneaking owner
    uses a slower walk and suppresses running jumps until the owner stands, while explicit work stays independent.
    PacePolicy.canRunUp is shared by route admission, run-up requests and PathExecutor takeoff checks so Walk or
    crouching never plans or performs a sprint-only jump. PlannerPrompt renders one internally consistent grammar per PlanShape (flat action-only for started-plan repairs)
    and derives guard fields from Guard metadata with JSON types and required flags. LlmClient treats the planner's completeJson token ceiling as strict: generic empty/truncation retries never
    raise a planner send above it, while LlmPlanner owns at most one explicit compact-stage repair for truncation
    inside the shared deadline. MoveGenerator skips sensitive farmland/crop jump landings for ordinary routes and PathExecutor rechecks the live
    landing before a jump, keeping gentle walking access to plots. PathSmoother and StraightWalk honour the search goal's farmland avoidance so a smoothed shortcut cannot cut
    across a sensitive plot the route detoured around, while farming goals opt out. PathSteering separates terminal braking from corner braking: a clear final approach keeps a natural pace and ramps
    down only inside its final stopping distance. LookaheadDriver cools down an unchanged failed speculative goal request by goal and evidence fingerprint, waking
    on material goal, stage, queue-epoch or deadline changes.
    ServerCoordination bestObjectiveWorker ranks eligible objective workers by distance to the branch target, carried
    tool condition, work experience and roster-order tie-break before dispatch.
    AutonomyFactsBuilder shares per-tick loaded-site observations (block presence, storage, ready furnaces, home
    maintenance) across siblings with a bounded cache cleared on tick change or owner invalidation, keeping each
    body's inventory and conditions separate. DropIndex uses a larger bounded loot sample count so low-probability surface-plant drops are indexed reliably
    and local reachable grass competes ahead of unrelated crop exploration.
    CompanionBrain ends a silent recovery turn locally when its replacement plan was already applied, without extra
    model calls, while failed repairs and owner-facing acknowledgements keep the follow-up path.
    LocalOrderExecutor accepts exact counted gathering phrases through LocalResourceOrders, resolving one unique item id
    and starting the existing obtain/handover tools without a provider call while ambiguous lines stay with the model.
    The same local layer answers short owner capabilities, status and travel questions from the live enabled tool
    catalogue and active task without a provider call, and records every local owner line and reply in the transcript
    and live brain history for the next model turn.
    CompanionBrain.turnPhase and CompanionSessions.planningInFlight project detached, lookahead and free-time planning
    into the existing menu TurnPhase.PLANNING even while idle, separate from pendingPlanView and active task status.
    CompanionBrain acknowledges a textless direct owner `queue_add` locally with `friendai.agent.plan_queued` and
    releases announced work immediately instead of spending a second model request, preserving approval, delegation
    and stop/correction paths. SocialDirector restricts teammate openers to verified crew topics and bounded teammate-answerable fallbacks,
    skipping the opener when none is eligible and directing the speaker to address the teammate directly.
    MemoryRetriever and LexicalEmbedder add bounded cross-language concept tokens for retrieval, and
    MemoryRetrieval applies a small recency/direct-source boost so newer corrections outrank older conflicting facts.
    ShiftPlanRequester runs the FreeTimePlanGate over a shift's deterministic template before spending a provider
    consultation, ending or falling back early on stable local refusals while keeping live admission on return.
    FollowTask disables route placement for quiet default following (MoveHelper mayPlace=false), preserving carried
    materials while explicit follow orders and emergency reflexes keep their placement policy.
    Autonomous shared objectives exclude stopped siblings, recheck allowBuilding and approved travel limits before dispatching
    each branch, while owner-directed objectives keep their normal path. DevelopmentFactsBuilder.probeFacilities is the shared live base probe for solo and team decisions: it counts
    connected bed blocks once, verifies remembered shelter and container storage only in loaded chunks, and returns
    null for unloaded sites so DevelopmentPlan reports an explicit unknown without duplicate building. QueueDriver failure recovery consumes Task.failureKind and TaskWorkResult typed reason codes before the
    RecoveryAdvisor text fallback; temporary occupancy and unavailable chunks are typed transient, policy/protected
    refusals stay permanent. AgentIdleTick selects at most one eligible background goal through GoalBoard.selectBackground while the primary
    goal is absent or waiting, gated by the same idle, owner-online, combat, turn and interval checks and posted only
    by the primary body. ServerCoordination validates a teammate resource request's entries, stock, receiver capacity and permissions before
    preempting the donor's autonomous work, only preempts unpaused unstoppable owner-state-free work, and rechecks
    stock and capacity before admission. AutoMealReflex shares the explicit eat action's economical meal ranking (best fit, or smallest overfill)
    while keeping its reservation and golden-emergency eligibility rules. HungerWatcher and AutoMealReflex share quantity-aware edible-surplus accounting: reserved food is protected by
    count rather than whole stacks, and losing usable food while still starving rearms the delayed emergency search
    with existing cooldown and stop checks. RoutineDriver settles a missed phase window before checking due(), so a day jump advances the stored occurrence
    exactly once instead of stranding every later phase. MapOperationTask powers map_operation: it takes a selected carried filled map to a reachable permitted
    cartography table, performs the vanilla copy, expand or lock operation through CartographyTableMenu, checks the
    resulting map identity, scale or locked data, and returns inputs unchanged when the operation is refused.
    LoomPatternTask powers apply_banner_pattern: it approaches a reachable permitted loom through MenuBlockTask,
    resolves the carried banner, dye colour, requested pattern and required pattern item, applies the vanilla
    LoomMenu operation, verifies existing layers plus the new ordered layer and ingredient costs, and returns inputs
    unchanged on any refusal. EditSignTask powers edit_sign: it approaches a reachable sign without digging, refuses waxed or protected signs,
    writes bounded lines to the chosen side via SignText while preserving the opposite side, colours and glow, and
    verifies the persisted side before reporting success. BookTask powers write_book and sign_book: bounded page edits on a carried writable book stay editable until a
    separate explicit signing order produces a verified written book with vanilla page/title limits and author.
    Model response ingestion is bounded end to end: HttpStreamingTransport cancels and fails a stream over 8 MiB,
    HttpTransport reads an ordinary body through the same limit, SseFrames caps partial lines and event data at 1 MiB,
    and StreamAssembly caps accumulated text and tool arguments at 2 MiB; oversized replies settle once as a typed PARSE
    failure without fallback. OwnerFileStore shares a per-tick automatic snapshot allowance (64 captures / 2 MiB total, fair per-call slices)
    across the pipeline's persistence rotations via beginCaptureTick; writer ownership, explicit flushes and shutdown
    drainage keep their full behavior. ServerRuntime publishes one redacted final owner-store health diagnostic after resources close, naming every store
    and owner whose final revision remained unsaved by write failure or shutdown timeout; atomic replacement keeps the
    previous good file intact. GetFoodTask applies the shared spending-floor surplus rule to routine autonomous chest food selection and again
    immediately before withdrawal, skipping protected food and trying another eligible container while explicit and
    emergency paths keep their existing behavior. FreeTimePlanGate craftPreflight and queue_add's carried-material craft-chain check share the pure engine `CraftPreflight`, which uses a decreasing shared work allowance and evaluates provable repeat stop guards
    before entry and after each iteration, treating unresolved guards or exhausted budgets as uncertainty; simulates bounded executable paths through conditionals (each branch from the same
    incoming stock) and repeats up to their declared iteration bound, instead of concatenating branch bodies and one
    copy of a loop; the simulation is bounded and any plan beyond the budget is left to live execution checks.
    HandoffRun leftovers record their originating dimension; HandoffCollectTask collects only observable same-dimension
    loaded chunks and preserves any unobservable leftover in the recovery record until normal expiry, so a dimension
    change or unloaded drop chunk never erases recoverable items. ObtainTask carries its mission origin dimension and return-attempt state through the checkpoint, requires a
    verified arrival in the origin dimension for cross-dimension acquisition, and returns a typed failure retaining the
    collected items instead of claiming success stranded in a foreign dimension. RecoverDropsTask checks hazards only in the recorded destination dimension (including after portal travel),
    preserves the small death record on temporary portal/route refusal or an unsafe destination, and completes only
    when no attributed drop entity remains alive, treating navigation-excluded live drops as a one-attempt blocker.
    Death drops share the dismissal's checked world-insertion path: only stacks accepted by the level leave the body
    and enter the death record, while refused stacks stay in the body and survive through the existing death carry
    exactly once. RideVehicleTask binds a stock launch to the exact newly spawned boat entity only after a consuming item use,
    restores the carried boat on an unverified launch, and recovers only drop entities created by breaking that exact
    own boat, ignoring unrelated boats and matching drops. FurnaceJob binds its live furnace block-entity identity alongside position and dimension; the watcher and collector
    drop an unverifiable or replaced station claim without mutating its slots, fuel or block. ExploreEndCityTask restricts container candidates to the verified structure site's own bounds and credits progress
    from ContainerTakeRun's measured withdrawal receipts, so pre-carried stock and nearby outside storage are neither
    counted nor touched. FightDragonTask schedules ledger-backed scaffold cleanup as soon as its cage crystal is destroyed and returns a
    safe ScaffoldCleanupTask from cleanupAfterCancel, which only removes blocks still matching the recorded placement.
    Forgetting a pet resolves the actual bonded animal in its recorded dimension even from another sibling, verifies a
    real ownership transition back to the owner (or an already-released animal) before deleting the bond, and leaves
    an unavailable or foreign pet's bond intact and retryable. TendFarmTask keeps a bounded list of reachable storage candidates for each harvest, trying the next when a chest
    is unreachable or cannot accept the surplus while preserving seed reserve and keeping refused surplus in the bag.
    EstablishFarmTask verifies a live block of the requested crop in the worked plot after the planting pass before
    reporting a farm established; harvesting an unrelated crop or tilling alone fails. AnvilItemTask verifies the actual anvil preview name matches the requested rename before taking the output; a
    filtered/overlong name fails before XP or materials are spent, while an already-correct name with a valid repair
    still succeeds. WaitForRestockTask treats any cached offer quote only as a comparison baseline and requires a fresh live
    inspection proving the exact offer has available uses (or a real use drop) before reporting success; a quote
    exhausted in the meantime becomes the new wait baseline. TradePolicy preflights known merchant stock for exact (non-partial) orders: the required fills must fit the live
    offer's remaining uses before any payment or use is committed, while partial mode still permits one verified fill. A villager leveling order carries the trader revision verified by its preceding completed fill into the next
    authorized child in the same owner scope, while an external revision change still refuses; the shared spending cap
    stays enforced by the scope ledger. MenuBlockTask approaches anvils, enchanting tables, grindstones and other ordinary menu stations with the
    existing walk-without-digging approach, leaving closed walls and terrain untouched while an accessible entrance
    still opens the station. CollectSmeltedTask skips already-settled furnace targets in every wait sweep and before taking, so a new player
    batch at a station this order finished is left untouched while another furnace finishes. A passenger boat trip requires same-level boarding, reports an owner exit or boat switch as interrupted travel,
    and completes only after a verified safe exit; an unsafe landing settles blocked instead of success. MountedFollowTask requires vertical proximity to the owner before reporting mounted arrival; an owner on another
    floor at the same X/Z hands off to a safe ordinary walk (or an honest failure) instead of a lower-floor success.
    RideMountTask counts bounded lack of progress while a real movement demand is active (position change or real
    velocity resets it), so an immobilized mount dismounts safely at the short stall deadline. ContainerTransfer and MoveItemsTask check every bounded slot and receipt after one mixed item leaves a remainder,
    so later eligible stacks still move and every unaccepted portion stays accounted for back in its source. After a rod breaks FishTask switches to an eligible spare rod when one exists and otherwise returns a typed shortfall
    failure naming confirmed catches out of the requested total; FishTask records the exact original bag rod and slot at cast, verifies the same components and count before the
    irreversible reel, and applies the vanilla remainder only to that exact stack; a removed or replaced rod aborts
    safely and leaves the replacement untouched. Push-to-talk checks session, screen, player, STT enabled and recognizer readiness before stopping speech or
    suspending the wake listener; a valid capture still stops speech before the microphone opens. ApproachEntityTask validates that its target is alive, unremoved and in the same dimension before opening or
    maintaining a long ResourceJourney leg, so a removed distant entity releases its chunk ticket immediately. CompanionManager caches one ordered live crew membership view per owner and invalidates it on registration or
    removal, so follower formation, regroup and occupancy ticks reuse membership instead of rebuilding and sorting it
    per follower while live obstruction checks stay per tick. Client speech lookahead isolates a synthesis or playback failure to its one reply group: the failed group's waiting
    chunks are dropped with a `reply_failed` reason, an already prefetched following job is preserved, and healthy
    replies from another companion keep playing. A team run timeout cancels only its tracked jobs through each worker's targeted cancel, records outstanding outcomes
    with the requested target quantities and a blocked reason, and guards finish with a terminal flag so a late job
    receipt cannot produce a second terminal report. Owner relay outcomes settle from the activation's actual committed throw counts and drop receipts, reporting the
    exact per-item throw separately from confirmed pickup (remaining drops yield a partial result instead of failed
    inventory-absence inference). Swap and relay second legs recheck continuation eligibility on the original bodies before admission: an owner stop,
    pause, hold or newer direct work between legs refuses the continuation and settles the partial progress instead of
    releasing the stop or replacing the newer order. HandoffReceiveTask publishes ticks since the last giver progress to the activation watchdog, keeping the absolute
    2400-tick ceiling inside its own tick, so a progressing long-distance approach survives the 600-tick inactivity
    deadline while actual inactivity still expires. A long ResourceJourney arrival is followed by the ordinary final destination check (horizontal 1.5, vertical 1)
    before GoToTask reports success; a journey ending on another loaded floor at the same X/Z walks or fails honestly
    instead of announcing arrival. A crew follower's regroup wait is latched for one bounded period: after it expires the follower continues separated
    until the crew regroups or the followed target changes, and the suspended long route releases its journey and chunk
    ticket while the follower waits. Expedition chunk tickets are keyed by owner and holding companion, so siblings of one owner keep independent route
    leases; a journey requests a ticket only for an unloaded waypoint and reuses the same-chunk lease, while disabled
    and loaded legs hold none. Restored leader-role follow orders resolve the current leader before the owner path even when they carry no fixed
    target id, so a saved role follower keeps following the leader (and shares role formation) instead of falling back
    to the owner. A show-only preview is read-only across the whole response and its asynchronous isolated follow-up: a mixed batch
    may contain only show-only `request_plan` calls (a normal `request_plan` or any other tool is refused in place),
    and `PlanFollowUp` carries the read-only flag so the follow-up turn keeps proposal tool gating and cannot start work
    before approval. A validated show-only plan lives on its companion's `CompanionBrain` (`PendingPlanView`, bounded steps from
    `PlanPreview.lines`) and is projected into the selected companion's control snapshot for the menu card. The owner
    approves or rejects that exact identity through `ControlRequest.PlanDecision` (gated by the
    `friendai:control.proposal` capability) or the existing `/friendai plan approve` command; both reuse the same
    expiry and admission checks, reject clears the proposal without starting work, and a replaced, expired, foreign or
    sibling card cannot act. Before asking the director, `FreeTimeDriver.verifiedTemplate` may start one unambiguous routine step from
    verified facts through the existing template admission: crafting the active development milestone's missing item
    when every ingredient is carried (craft plan verified with floors/reservations and the plan gate), or smelting a
    bounded carried raw-ore batch at a nearby furnace with usable fuel; missing inputs, invalid stations, ambiguous
    choices or an explicit owner wish still take the normal director/planner path. `GoToTask` keeps one ordinary travel order across land and water: it detects a wide water barrier on the straight
    course, requires the companion's own carried boat and a far-side landing beside solid ground, then hands the water
    leg to a carried-only `RideVehicleTask` (launch, row, vanilla dock, retrieve the launched boat) and returns control
    to the original land destination; no landing or an aborted leg settles honestly at the shore, cancellation releases
    boat controls and leaves one recoverable boat, and an in-progress boat checkpoint rides inside the walk checkpoint.
    The Tasks tab selects a live job node by its row identity and offers Pause, Resume and Defer buttons. The typed
    `ControlRequest.QueueJobEdit` (operation 32, gated by `friendai:control.job_holds`) names the shown companion, job id,
    tool and visible row state; the handler rechecks the selected companion, identity, live state and terminal status
    before applying the existing `QueueHold` pause/defer or release operation on that job, so a stale click or a tab
    switch cannot touch a different job or sibling. Entity approaches require an unobstructed line of contact from the companion's eyes to the target's body before
    reporting `REACHED`, and interaction/mount actions recheck the same contact before consuming the held item or
    starting to ride; generic entity use now routes through the Fabric `UseEntityCallback` event and returns the held
    remainder to the companion when a callback refuses it. Hunt owner intent is decided from the live activation origin rather than the caller alone: an autonomous free-time
    `attack` queued under the owner principal is not an explicit owner order, so it skips animals in marked pens and
    protected species both at target selection and immediately before the strike, while an explicit owner hunt keeps
    its permission checks. Mining routes apply the same build-protection refusal to planned excavation and committed incidental breaks:
    `ExcavationGuard` marks recorded builds unbreakable in its planning view and rejects their cells/live steps when
    resource gathering is on, `MiningSession` passes that protection into `PathExecutor`, and the executor's
    `BreakAction` rechecks it at the committed break; explicit demolition authorization keeps ordinary protection.
    Autonomous approved-place bounds apply on mining and gathering candidates and at the final interaction through the
    same concrete work-kind check: an approved quarry/grove/build site is a work area rather than a protected build,
    nested `obtain_item` steps derive their kind from the target block (log gathering vs mining), the bounds apply
    independently of the legacy `freeTime.protectPlaces` toggle, and an unapproved target inside the travel limit is
    refused with a typed outside-bounds cause. A named base's landscape is preserved by default for autonomous work:
    `mining` and `gathering` inside its territory are refused unless a covering zone allows the activity or mining is
    at the base's MINE facility work site (footprint plus `BasePlan.MINE_SITE_MARGIN`, down through the territory),
    while construction, farming, delivery and maintenance keep their policy, so sand, dirt and stone come from
    outside the base or the designated mine. Owner orders keep normal access. Routines are a bounded named collection per owner (`Routine.MAX_ROUTINES`, distinct names): `RoutineSave` loads
    both the current named-list payload and a legacy single routine as one entry, `RoutineDriver` evaluates each due
    routine in stable order while the normal queue and owner work keep precedence, and `set_routine`/`cancel_routine`
    replace or remove one name without touching the others. `MaintenanceFacts` carries bounded known maintenance sites observed at the home estate (known dark spots inside an
    approved, loaded home; unknown or unapproved areas produce none); `NeedsAssessor` adds one bounded light
    maintenance need, `ReflexPlans` places a carried torch at the exact site, and a completed maintenance shift cools
    the light need so the companion moves on after the effect is verified; `SpendingFloors` holds the owner's optional
    minimum carried stock per item (`freeTime.spendFloors`), exposed as usable surplus in autonomy inventory facts and
    enforced for autonomous craft, smelt input and fuel, container withdrawals and deposits, while owner orders,
    handovers and urgent self-care stay on their existing paths; at most two model requests per shift, and a failed
    shift is not replanned).
  - Adapters: `server/agent/CompanionSessions` and its `PlannerAdapter`, its task-listener event adapter,
    `core/OutcomeFacts`, `server/agent/FreeTimeDriver` (free time on the server thread; resolves and persists the
    companion's development milestone each tick from live facilities and sibling claims, emits `shift.development` on a
    change and includes the milestone and bounded development-roadmap lines in the director's `FreeTimeShift` event;
    the leader's active development
    shift enlists idle same-dimension siblings on separate unclaimed milestones), `DevelopmentFactsBuilder` (bounded
    house/bed/light/storage/station/food scan) and `AutonomyFactsBuilder` (world → `AutonomyFacts`, cached 5 s).
  - Goal tools: `set_goal`, `update_goal`, `finish_goal` (OWNER only: a goal is replayed with the owner's authority).

### Plan queue, guards and archives

- `engine/.../execution/queue/` — the plan queue behind `run_plan` and every goal: `Job`/`JobState`/`JobQueue`,
  `Guard`/`GuardAction`/`GuardFacts` (including boolean composition and world facts, and a three-valued `Guard.Truth`
  where a fact that cannot be read — an unloaded position, an absent owner record, an unreadable clock — is `UNKNOWN`
  rather than false: `not(unknown)` stays unknown, a group composes it by Kleene rules, and readiness, guard skipping,
  idle repair and the plan cursor all wait for evidence instead of deciding from its absence; a `block_at` guard may
  name the world it checks (`dimension`, written only when bound), and the same XYZ in another dimension is `UNKNOWN`,
  never a confirmed block or absence, while a guard with no world keeps the older coordinate-only meaning and every
  saved queue and goal reads unchanged), `PlanNode`/`PlanDefinition`/`PlanCodec` (bounded conditional/repeat tree),
  `PlanCursor`/`PlanInterpreter` (deterministic, persisted control flow), `PlanFingerprint` (the stale-read token a
  delayed planner repair is checked against: every job's execution order, priority, requester, tool, arguments,
  attempts, state and dependencies, so reordering work, changing its priority or moving it to another principal
  invalidates an old proposal even when no argument changed), `QueuePolicy` picks the next job through its production two-argument form, which reads the plan deadline and the
queue clock, breaking a same-priority tie by `UrgencyPolicy` — a job whose plan deadline is nearer goes first, cost
where a bounded estimate is known, and queue age as the fairness tie-breaker (an unknown legacy `queued = -1` is
neutral, not most urgent), while an explicit higher priority, a hold, a stop or a blocked job is never displaced;
`UrgencyPolicy.mayPreempt` allows a more urgent resumable job to take a safe checkpoint but never an irreversible
step; every progress guard
  (`time_elapsed`, `distance_travelled`, a deferral hold) is measured in one per-work-item frame: the queue clock for
  a job since it was queued and for a plan since it was added or its cursor started, and the queue odometer saved with
  the queue for travel, so a fresh plan in an old world does not inherit the world's age, two plans keep independent
  baselines, a portal or teleport adds no distance, and a reload restores both instead of resetting them (a baseline
  the queue never stored is `UNKNOWN`, not zero).
  - `QueueOptimizer`/`MergePolicy` collapse neighbouring count steps only when nothing unsettled stands between them,
    they share one requester, neither carries a guard or a job hold, the second depends on nothing but the first, and
    the combined count fits the limit the tool declares beside its mergeable argument (`brew_potion` admits three
    bottles, so two two-bottle steps stay separate); one pass plans a whole run from a single snapshot, and the
    replacement is applied through `JobQueue.merge`, which repoints dependents and drops the removed job's hold,
    `ErrandTripPolicy` is the pure bounded policy for nearby ready `pickup_items` and `store_items` errands: it
    compares at most four sites of one priority and principal by route overlap, walking estimates, deadlines and live
    capacity or reservation eligibility, chooses a shared visiting order only when it saves at least a block, and
    leaves the separate jobs and receipts untouched; `QueueDriver.errandTripHead` applies the chosen next job only
    while no higher-priority or same-priority non-errand ready work wins, so a full destination, busy bag or urgent
    order leaves independent eligible work runnable,
    `FailurePolicy` decides retries, `PlanRecord`/`PlanArchive`/`PlanStatus` (a finished plan leaves
the active list but keeps a bounded archive, and a trim never drops an archive a live job guard or plan definition
still names, so `plan_done` keeps its answer; a plan that waits for its own completion is refused when it is added or
patched), `QueueSave` (bounded queue snapshot JSON without an independent format prefix), `QueueSnapshot`/`QueueText`
(menu rows — where a pending job that already failed keeps its last failure beside the reason it waits now, including
while the retry is backoff-blocked and again once it is ready —, the planner view, `finishedSummary` for a plan's
terminal step results and the archived-plan lines `queue_show` renders), `BlockSurvey` (a bounded, resumable pure scan
of one cube: a match remembers its cells and is re-verified on every
lookup, a completed miss is trusted briefly within the measured area only, and a cube with an unreadable cell or a
spent budget answers `INCOMPLETE` rather than absent, so `block_within` is `UNKNOWN` until the area is observed),
`HoldKey` (a pause, deferral or resume names a plan or a job explicitly, because both counters start at one; every
terminal or removal path drops only its own scope, a hold's `until` guard is a live reference exactly like a job's, so
the archive answering a `plan_done` it waits on survives both the history trim and a reload's bound check, and a queue
reload attributes a legacy id-only hold to the target that owns the number, keeping both held with an owner-visible
notice when the number is ambiguous), one hold disposition shared by readiness, guard skipping, structured-plan cursor
advance and an action that is already running (a held active task is frozen at its tick boundary, its partial state
kept, so an unrelated ready job can use the body and the action resumes where it stopped), `QueuedStep`,
`QueueLimits`, `QueueNotice`, `PlanOptions`, and `PlanMaterials` (what the remaining steps still need, by item id:
obtaining, crafting and smelting name an item, mining names a block and reserves what it yields). Structured plans
emit one leaf job at a time; the server refreshes `GuardFacts` at control boundaries and displays the bounded tree,
selected path and repeat progress. An edit to a waiting step reaches the cursor with it: `JobQueue.updateArgs`
rewrites the linked plan's pending action (arguments, requester, creative flag) when the job is the one the cursor
names, so the admitted step and the saved continuation never disagree — the plan's shape, selected branches and repeat
counters stay, and a later repeat iteration runs the plan as written. `QueueSave.decode` reconciles a save written
before that sync (the admitted job is authoritative for its arguments), and a continuation whose tool no longer
matches its job blocks only that plan, which is archived with a notice while every other queued job loads.
`server/execution/tools/QueueTools` exposes `plan_help` and dry-run `plan_validate`; `ConditionalPlansTests` covers
server-side branch, cap, hold, cancel, access-revocation and unknown-evidence behavior.

### Feature policies: inventory, storage, combat, creative, crafting and acquisition

- `engine/.../features/inventory/` — pure inventory policies that need no world: `DeliveredLedger` (the bounded
newest-32 hand-overs the companion performed itself, each with the drop entity that carries it, the owner's stock at
that moment, and a 600-tick window; `count` keeps the legacy live-drop evidence, while `handedOver` and `pickedUp`
serve the execution-linked delivery and pickup criteria); `OwnerGiftRetries` bounds per-drop retry waits and attempts
for failed owner-gift pickups, skips retries while the bag has no room, and resets when the stack signature changes
or the drop disappears.
- `engine/.../features/storage/` — pure query model over observations the knowledge store already records:
`StorageKey`, `ContainerRecord` (counts, slots, kind, last-seen tick; `slotsTotal == 0` is unknown capacity, so
`freeSlots()` is never a guess and `capacityKnown()` separates a counted record from a hint), bounded `StorageIndex`
(eviction, freshness, kind truncation) and `StorageTargets` (take ordering; `storeOrder` ranks a counted empty slot,
then a counted-full container that already holds a carried item and may take it through a compatible partial stack,
then unknown capacity, and never a counted-full container without one; deposit ordering, distance and freshness), plus
`StorageText`. No world reads: an unopened container is unknown, and "no record" is never "absent".
- `engine/.../features/combat/` — pure combat decisions: `ProtectionPolicy` (self only, bodyguard, guard, avoid
  combat), `FightingStyle`, `RetreatPreference`, immutable `CombatSettings` (persistence format and strict decode),
  `CombatSnapshot`/`CombatDecision`, deterministic `CombatPolicy` (priority, pursuit bound, target scoring, bounded
  lead aim), `ShieldPolicy` (raise on a draw, an arrow or a close creeper blast, lower to swing), `ThreatTable`
  (group score, priority bonuses and stable selection), `ThreatClass`/`ThreatRules` (hostile, provoked-only, avoid,
  ignore; warden/dragon and piglin-group rules), `GroupPressure` (sidestep away from a second threat, group centroid
  and explosive/ranged/healer priority), `WeaponPolicy` (tactical score, target/enchantment-aware melee scoring,
  hysteresis band, bow swap band), `SpacingPolicy` (melee strafe and back-off band), `KitePolicy` (backing away
  while drawing or healing), `HealPolicy` (safe food/golden-apple/potion choice), `CreeperPolicy` (kite, retreat,
  shield or melee), `ProjectileThreat` (bounded segment/box intersection; deflection scoped out),
  `PotionFacts`/`PotionDecision`/`PotionPolicy`.
  - Minecraft adapters: `features/combat/minecraft/CombatController` and `Threats`; task and tool contributors live in
    `features/combat/minecraft/`.
- `engine/.../features/creative/` — the creative ruleset as data: `CreativeMode`, `CreativeAction`,
`CreativeActionContext` (initiator + mode revision), `CreativePermissions`, `CreativePolicy`, `CreativeCommandPolicy`
(the command allowlist), `CreativeItemCount` (bounded arithmetic for item requests). Server adapter:
`server/creative/CreativeModeService`.
- `features/crafting/` — pure recipes, station policy and planning: `Recipe`, `Ingredient`, `Station`, `RecipeBook`,
`CraftPlanner` (depth ≤ 5; `plan` for one target, `materialsFor(targets, …)` for the summed raw need of a whole target
set with each need's candidate ids; selected batch branches share carried materials and one reusable station),
`CraftPlan`, `CraftStep`, `StationLease` (600-tick lease, opaque packed position), `CraftText`, `StationPolicy`,
`StationFallback` (one batch pass decides `Next`, `Blocked` or `Done` when a station is neither nearby, carried nor
craftable from obtainable materials, so the pass tries the next recipe route or names the shortfall), and
`GearAdvice` (the bounded list of tool and armor upgrades the companion can craft right now from usable carried
stock, shown to the planner as one world-fact line; gear already owned at the same or a better tier is skipped).
Minecraft adapters: `features/crafting/minecraft/RecipeIndex`, `Stations`, `task/CraftTask`, and the `CraftingTools`
contributor.
- `features/acquisition/` — acquisition planning: `ObtainPlanner` (inventory → ground drops → containers →
  craft/smelt/mine/hunt/harvest/shear/milk/explore, depth ≤ 8), `ObtainStep` (sealed; 14 kinds, including a `Travel` step that carries an acquisition to another dimension
  through a real portal), `DimensionSources` (the small table of nether- and end-only materials, so an order for an item
  the current dimension cannot yield prepends a `Travel` step and replans from the new dimension's facts; a trip is
  refused before leaving unless the caller is the owner, expeditions are enabled and the destination is one the game
  can deliver), `ObtainCapacity` (the
  empty slots one step needs, from what it produces and consumes, against the live room, stack limits and freed stacks
  the caller measures), `Source`/`SourceBook`, `WorldFacts`, `AcquisitionAttempts` (a bounded 16-entry ledger of
  failed material family, source and short cause; `WorldFacts.attemptedSources` carries its counts into the planner),
  `WorldScan.groundItems` (visible, past-pickup-delay drops) feeds `ObtainStep.Pickup`, so a reachable pile of the
  item is the cheapest source: the pickup walks to the real drop through `PickupItemsTask` and the normal item
  physics, and a pile that is gone or stolen is simply not planned. `RouteCost` turns the flat per-action weights into
  a bounded elapsed-time estimate in ticks — break time at the carried tool's tier, tool wear against remaining
  durability counted in blocks (a spare removes the detour), fuel and cook fire, station placement, and the scan's
  measured distance to the nearest block of each id as a capped ranking term — so a mine, harvest or remembered visit
  is ranked by the time it really takes instead of a fixed action count. `ObtainPlanner` uses it for local mines, the
  explore branch (priced as a search of unknown length), crafting (station setup plus craft time), smelting (cook and
  fuel) and remembered visits (their trip estimate plus break time). The estimates are conservative defaults, not
  measurements of the specific world, and cost no chunk load or pathfind,
  `OreDepths`, `ToolKind`/`ToolNeed`, `SearchEscalation` (widens a failed local search to an expedition for an owner when the server allows it), `SearchScope` (the one rule that resolves a requested scope against the caller
  and the server settings, so the preview and the queued task authorize exactly the same search),
  `StepVerification`/`StepEvidence` (a settled step is judged by its own products and its own block's sites),
  `ObtainOptions` (the one rule that reads an acquisition's effective options: an omitted `use_containers` or
  `explore` means its default, so the tool, the task and the reload classification agree), `ObtainText`.
  - A local-only comparison keeps its policy for every nested decision — ingredient, tool, station and fuel — so an
    exploration-dependent tool chain can never be presented as a verified local route.
  - A mineable target whose block is nearby, or whose exploration is allowed, is mined instead of being crafted, so a
    recipe that would need a station the companion does not have never blocks the obvious mine; a craft whose station
    is already usable here keeps its route.
  - A mining step is sized against the tool life the scan reports (`WorldFacts.toolBlocks`, `ToolCharge`): carried
    tools are spent best-worn-first, a shortfall plans up to `MAX_PLANNED_TOOLS` replacements through the ordinary
    tool chain, and a trip away keeps `APPROACH_RESERVE` blocks of tool life for the approach. A search for
    unknown deep ore plans against the same durability floor as `ExpeditionKitPolicy` checks before departure. Before
    a deep search, optional local planning supplies a stone sword and torches when feasible. Confirmed ore is collected
    before a speculative search for the balance. Variants that supply the same ore item share a discovery target and
    remain exact extraction steps. A search already underground stays underground at the target depth. An admitted
    resource search declares its remaining work budget plus a bounded return window to the enclosing task.
  - For a gathering job of `OPTIONAL_TOOL_MIN_BLOCKS` blocks or more, every higher tool tier whose recipe or carried
    tool is available is priced with its whole craft chain and break/wear cost, and the cheapest total wins; a small
    job keeps the required tier or bare hands.
  - A tool with no measurement is read as unlimited, so a scanner that does not look keeps the old readiness.
  - Extraction never counts what it cannot harvest: the acquisition mine step runs the count miner with `requireTool`,
    so a block whose drop needs a missing tool is not broken, and `ObtainTask.startNext` rescans and replans from the
    live bag and tool map after every step.
  - Planning is bounded by measured work: `ObtainPlanner.Search` counts provider evaluations
    (`MAX_PROVIDER_EVALUATIONS`) and simulated-inventory copies (`MAX_SIMULATION_COPIES`), and a pass that hits either
    records `ObtainPlan.limited` with its `Work`; `ObtainText.failureText` reports that as a planning limit rather
    than a missing material, and `BatchObtainTask` treats such a candidate as unsettled — it tries the next one
    instead of falling back to the first.
  - Every pass is measured: `Work` also counts the candidate providers actually simulated, and `ObtainTask` times the
    bounded snapshot (`WorldScan` reads evidence within 64 blocks, 16 for containers and 24 for mobs) and the search
    separately, publishing `planWork` and `planMs` in the `step_selected` decision and the task's debug status.
    A living entity the hunt would refuse — `Threats.isProtected`, which covers the owner's own pets, named mobs,
    villagers and the species an autonomous order may not touch — is not counted as a mob source at all, so an
    automated plan cannot choose a hunt that can never start; an owner's explicit order widens the rule only where
    the hunt itself would.
  - A pass whose evidence still holds is reused instead of searched again: `WorldFacts.samePlanEvidence` compares
    everything the planner reads but the age of an observation, `ObtainTask` keeps its last pass for the step that
    follows a settled one when the bag and the excluded sites did not change, and `BatchObtainTask` both answers a
    repeated question inside one planning pass from its own plan cache (`plans=<passes>/<reuses>`) and offers the
    chosen plan to the gather child it starts, which accepts it only when its own fresh scan, bag and trading context
    match.
  - Remembered candidates use `ResourceCandidateRanker`: verified approach evidence outranks estimates and unknowns,
    then historical supply, tool readiness and estimated round-trip cost break ties; these are estimates and the
    selected site is checked again on arrival. `ResourceQuery` builds the ranked pool first from the nearest three
    sites plus the two freshest, so a confirmed site a little farther away is not cut by pure distance before the
    ranker sees it; the pool and the final answer stay bounded (`MAX_POOL`, the request limit).
  - A route refusal can move to another eligible site in the bounded attempt without deleting valid resource evidence;
    `known_resources` exposes at most three candidates.
  - Shearing is planned from animals that can actually supply the item: `WorldScan` counts ready, reachable shearables
    by `type|variant` (a sheep's wool colour) into `WorldFacts.shearableNearby`, `Source.Shear.variant` and
    `ObtainStep.Shear.variant` carry the colour, `DropIndex` indexes one shear source per wool colour, and
    `ObtainPlanner` counts only matching sheep while the shears are obtained through the ordinary tool chain (or the
    target is reported missing).
  - `ShearTask(type, count, variant)` keeps colour-blind `shear` for an explicit request.
  - A mining search child receives the resolved family's whole block set (`ExploreTaskFactory.create(Set<String>,
    …)`), not one sorted id, so an ore reached through its deepslate variant is recorded as the find the parent also
    verifies; an explicit request for a single block keeps that block.
  - `Tier` is shared pure data in `engine/.../foundation/item/`.
  - `RecipeChain` is the pure bounded walk from an item to the blocks that can supply it, over a `RecipeBook` and a
    `SourceBook` with an explicit depth and work policy; it reports `COMPLETE`, `PARTIAL` or `UNSUPPORTED` and keeps
    the blocks it found before a cut, so `ResourceResolver` and `known_resources` say `coverage` next to the ids and a
    failed `search_resource` names a partial source list instead of implying the material is absent.
  - Adapters: `features/acquisition/minecraft/search/`, `task/ObtainTask`, `task/BatchObtainTask` (one shared
    raw-material demand for a target set, satisfied through `ObtainTask`, then each target crafted through the
    existing craft task; `NeedAllocation` ranks the whole candidate family of one need — complete plan, then partial
    supply, then nothing, work-limited last, with local supply before a remembered site before exploration — and
    splits the count across the sources that have supply; `CandidateWindow` decides which candidates of a family are
    planned at all, keeping the recipe's first three while one of them can be supplied on the spot and widening,
    within six, until one can, so a fourth interchangeable ingredient growing beside the companion wins over a walk to
    the first three; the batch keeps one `Search` view per task and reuses it between the planning pass and the
    material-reserve refresh while the bag, the scanned `WorldFacts` and the attempted sources still match, so the
    refresh takes no second scan and no second planner pass and a family this tick's `WorkAllowance` cut is deferred
    to the next refresh instead of being ranked from a truncated plan, and a family nothing here can supply yet
    reserves the candidate the planning pass would fall back to, so support work cannot spend the material the order
    is about to gather), `SearchResourceTask`, `VisitResourceTask`, and the `ObtainTools` contributor (`obtain_item`,
    `obtain_items`, `plan_obtain`; the preview resolves the caller's scope through `SearchScope`, refuses an
    unauthorized expedition with the same refusal execution gives, names the scope and budget, and labels every search
    that is not located yet); `ResourceSearchTaskFactory` is its composition port, and `MinecraftObtainSubtaskFactory`
    turns a log `ObtainStep.Mine` into a whole-tree `FellLogsTask` (tree search, feller, a top-up pass, and the count
    miner for loose logs and creative).
  - A visit settles each remembered member on its own completed ray (`ResourceCandidates.verificationReport`): only a
    member a ray proved gone or replaced is forgotten, while a blocked, unloaded or unfinished check keeps it, so a
    partly mined outcrop or a block hidden behind a wall survives the trip (`confirmAbsent`).
  - The stance a member could not be seen from is noted per site (`noteOcclusion`), so the same spot is not
    re-inspected for two minutes or until the companion opens the sightline (`ownBreak`); an all-`ABSENT` report is
    the only one that can empty a site.
  - A source that already failed once costs more in the next plan (`AcquisitionAttempts.PENALTY_PER_FAILURE`), so
    another valid recipe member or a fresh site wins the comparison; it is a cost signal, never a ban, because a
    search that found nothing is not proof the block is absent and one transient route failure must not make the only
    route to the item unplannable.
  - A cause that names a route refusal (`why=return-…`) also feeds a blocker streak: two consecutive failed attempts
    for the same recipe need refused by the same typed blocker stop the acquisition and name it
    (`AcquisitionAttempts.MAX_SAME_BLOCKER`), because a second source ending in the same refusal is the same blocked
    way under another name; a verified step clears the streak, so changed terrain makes the route eligible again.

### Kernel: space, movement and places

- `engine/.../foundation/spatial/` — pure block-grid A* and shared geometry: `PathSearch` (incremental, per-tick time
  budget, resumable; the clock is read before the first expansion and then at a cadence measured from that call's own
  node rate, capped at sixteen nodes and halved against the remaining slice, so a slice smaller than one batch still
  stops on time), `TickSearchBudget` (one server tick's search slice, opened by `TaskContext.searchBudgetNanos`: the
  first search of a tick receives it whole, a later one at most half of what is left, and a search that starts late
  receives at least 250 µs so it still makes progress; a lone companion keeps its own `pathing.searchBudgetMs`
  whenever that is smaller, and `pathing.searchBudgetPerTickMs` bounds the server-wide slice), `TickWorkBudget` (the
  counting neighbour of that budget for planning work: opened per game tick by
  `TaskContext.planningAllowance`/`reserveAllowance`, it serves what the tick still has and is debited with the
  evaluations a pass really spent, so two planning questions on one tick cost the server one allowance instead of one
  each; a spend never pushes a single claim below `MINIMUM_UNITS`, which is what lets an exhausted ledger make the
  next pass report itself work-limited instead of absent), `MoveGenerator` (walk/fall/swim/climb/dig/pillar/bridge, a
  rising water stroke does not spend the lateral under-water budget, plus the jump over a gap, sized by `LeapPhysics`:
  up to three empty cells on the flat, fewer when landing a block higher, up to four when landing lower; a body that
  cannot sprint is only offered the one-cell hop), `Cell`/`CellView`/`Node`/`Pos` (packed keys; a cell carries the
  height of its standable top, so a climb from a slab, a carpet or a snow layer is measured by the real rise and an
  impossible one is never planned; `CellView.penalty` adds an optional soft cost per cell that `MoveGenerator` charges
  and `StraightWalk` refuses to shortcut through), `CostModel`, `GoalPoint`/`GoalReach`/`GoalPickup` (the pickup
  volume: body box inflated by the reach against the item box, so a drop in a pit is a goal from the rim),
  `LineOfSight`, `BlockList`, `MaterialPrices`, `MaterialReserve` (what the planned work still needs, per item,
  consulted before any block is spent), `PathingConfig`, `PathPolicy`, `BreakProgress` (each goal also names itself
  and the cells the overlay draws, so no caller switches on its type), `StraightWalk` (whether the body's whole box
  can cross a straight segment between two same-height ground nodes at any angle: foot and head free, no water, a
  constant support height, checked on the path axis and widened by half a sample so a corner between samples still
  counts), `BodyClearance` (whether the body box fits at an arbitrary position, optionally after a rise, for a jump
  before an overhang), `PathSmoother` (each plain run collapsed into the fewest straight legs the body can walk: the
  run's end is probed first, then up to eight evenly spaced far ends within 24 blocks, and a clear probe becomes one
  leg at any angle the grid cannot draw; an unclear run falls back to the searched steps, then to the collinear merge,
  and a route longer than 1,024 steps is adopted as searched so the check per step stays bounded),
  `RelativeDirection`, and `Path`'s complete-passage rule: `passagePrefix` cuts a partial route at its first
  placement, so a stair or bridge the companion cannot finish is never walked half-built.
  - `PathExecutor` additionally checks the live body with `BodyClearance` before a nudge, an ascent or a pillar jump,
    centres an off-centre body under the planned opening, and refuses a gap leap whose landing cell vanished before
    take-off.
  - Minecraft adapters: `world/movement/LevelCellView`, `Navigator`, `PathExecutor`, `MaterialGatherer`, and movement
    task implementations.
  - Named-place-relative resolution lives in `world/targeting/NearResolver`.
- `engine/.../foundation/movement/` — movement policy and orders: `ArrivalPolicy`, `Emotes`, `BodyFacing`/`Facing`
(the single body-orientation policy: one claim from an action or travel, bounded yaw/pitch turns and settled-aim
hysteresis), `FlightSearch`, `MovementOrders`, `OrbitCoverage` (waypoint coverage with reached, bypassed and blocked
states, where an attempt is never coverage) and `OrbitReport` (the verified or partial orbit sentence), `PathSteering`
(bounded turn and heading held through a climb or descent), `PacePolicy`, `PaceMode` and `StepProgress` (forward
progress projected onto the live step: a window without it asks for one jump and a second fails the step, so sliding
sideways or oscillating in place is never mistaken for walking and the navigator re-plans instead of waiting out the
step timeout). Minecraft body writes remain in entity/task adapters.
- `engine/.../foundation/places/` — the place values and portal policy shared by the place feature and the kernel:
`Place`, `PlaceValues`, `PlaceLimits`, `PlaceNames`, `PortalRoutePolicy` (linked/build-and-light/refuse for a
dimension pair from consent, lease and landing facts), `PlaceProtection` and `PlaceSource`.

### Feature policies: mining and felling

- `engine/.../features/mining/` — digging decisions without the world: `MiningGoal` (block targets reachable from a
stance, optionally through an occluded approach), `MiningPathPolicy`, `ReturnAssessment` (the inverse route checked
edge by edge with the proposed breaks applied: the first refused leg wins and is typed as stale evidence, a dimension
change, an unloaded anchor or leg, an obstruction, a broken chain, an unreached anchor or a support shortfall, and
`MiningSession` writes that cause and both leg endpoints as the `RESOURCE_DECISION` diagnostic and the task debug
status), `MiningSafety` (`canApproach`, support checks, `FloorRisk`: target/stance/behind lava and no support after;
falling blocks are checked against the stance column), `MiningEntry` (the first edge of one target, probed over its
six neighbouring stances with the same `MiningSafety` rule and typed as unloaded, protected, unsafe, unbreakable, no
stance or an unsupported step; `find_blocks` labels every listed block with it, while a task treats it as an estimate,
because approach may open the stance a first cell does not have yet), `MiningBounds`, `ExplorationPlanner`,
`ClusterFill` (the six-connected fill shared by vein and trunk expansion), `DropRisk` (where a block's drop would
land: `SAFE`, `NEEDS_PLATFORM` with the exact catch cells — one cell under the target, widened to the rim when the
platform would be an island — or `IMPOSSIBLE` for the void, a protected cell or a platform over the configured cap);
the fluid-seal policy lives in `foundation/mining/FluidSeal` (the water or lava cells beside or above a mining target
that must be plugged before its first break, typed `WATER`/`LAVA` with an unsealable cell blocking the plan; fluid
directly below stays the floor rule's refusal), shared by the session and the kernel breaker and `MineReport` (the
sentence a pointed mine reports: what it mined, took and left, with cells).
- `engine/.../features/mining/tree/` — the felling order without Minecraft: `TreeCell`, `FellPlan` (ranked climb
  columns and cutting stages), `FellPlanner` (log set + standing cell → the lowest climb that reaches every log,
  with no partial cut: a started tree is always felled whole so no upper trunk is left with its leaves, each
  candidate column standing on the ground its executor reads for it so a tree on higher ground is climbed
  from its own side, preferring the column that leaves the fewest logs unreachable over a nearer one, a stance that
  only descends, trees reachable from one stance cut from the base, and each stage's logs nearest-first),
  `TrunkExpansion` (grows an observed seed into the connected trunk, so a start at the crown still covers the foot)
  and `CanopyRescue` (the leaf a stranded drop rests on).
  - Executors: `features/mining/minecraft/task/FellTreeTask`, which walks to the chosen column, clears and climbs it
    once with `Scaffold`, cuts trees reachable from one stance from the base and taller trees top-down (the legacy
    `limit` argument is accepted and ignored; `limit` never truncates a tree), breaks the leaf under a drop the
    canopy holds so the sweep can take it, and takes the column down, and `FellLogsTask`, which
    repeats the search and felling until a log count is reached; the pure `features/mining/FellAttempts` bounds that
    repetition — two tree attempts in a row that add no log, or the eight-tree budget, hand the rest of the order to
    the existing count miner, and every finished attempt records its outcome and a short reason
    (`resource.decision`/`tree_attempt`) so a fallback explains itself.
  - One or more logs felled with the rest out of reach is `SUCCESS` with the summary `felled N of M ...; left K
    unreachable at <x y z>`, so a shortfall is reported without claiming the whole tree; zero logs felled stays
    `FAILED`, and the world still decides whether a goal criterion holds.
  - The feller's route is travel only and its stance breaker digs leaves and vines alone, so neither tunnels through
    the trunk or the stone around it.
- `features/mining/minecraft/` — world-facing mining and tree tasks, block/vein/tree scanners, `DropRoom` (predicts
  whether the drops fit before a break), `DropGuard` (the one question both mining paths ask before the first hit: is
  this block's drop valuable, and where would it land?), `CatchPlatform` (places the catch cells one per tick through
  `CompanionHands.place` with `MaterialPicker` material, confirms each block, records it in the task's
  `PlacementLedger` and reports `REFUSED` when no material or no face is available), `TemporaryBlockCleanup` (takes
  the platform back, top-down, over an explicit cell list), and the `GatheringTools` and `BlockInfoTools`
  contributors.
  - `describe_block` reports a bounded visible mechanism state beside the block's identity: a crop's age and ripeness,
    a door or gate's open state, a lever/button/repeater/comparator/lamp's powered or lit state, a repeater's delay, a
    comparator's lock, a hopper's enabled flag and a piston's extension, read only from the live block. The pure
    `world/block/MechanismState` renders the fixed property list, so a mature crop, an inactive crop and a
    powered repeater are distinguishable in one answer; a block with no such property says nothing.
  - The shared breaker, block matcher, tool selector and scaffold live in `world/block/`.
  - `MineBlockAtTask` mines the pointed block, continues into its six-connected vein (ores and logs, capped at 32
    cells, every break through the same permission and tool checks) and reports the receipts and leftovers of one
    sweep; the pointed block and the `MineBlocksTask` log and placed-block breakers opt into the kernel's fluid
    sealing, so survival mining plugs water or lava beside the target before the first hit and refuses with
    `MiningRefusal.FluidAhead` when the plug cannot be placed; a valuable block whose drop would fall into lava, fire,
    a ravine or the void gets its catch platform built before the breaker's first tick and taken down after the sweep,
    or a typed `MiningRefusal.DropUnprotected` that names the landing cell.
  - `MineBlocksTask` and the planned `MiningSession` take the same decision for their own target; before a target's
    first break `MiningSession` seals its fluid neighbours with `FluidSealer` after checking the target is not in a
    protected place, the inventory has room, the catch plan allows the break and enough carried blocks exist for every
    fluid cell (a missing, protected or unsealable cell refuses with `MiningRefusal.FluidAhead`, its reason and
    `lava-ahead`/`water-ahead`), while `ExcavateTask` turns sealing off and keeps the strict fluid refusal;
    generic resource gathering (`WorldScan`, `SearchTargets`, `MineBlocksTask` and its `MiningSession`) also passes
    `protectBuilds`, so `PlayerBuilds` refuses companion-recorded placements, constructed blocks, natural blocks next
    to a built shell and leaf-less log structures with `MiningRefusal.BuildProtected`, while explicit demolition
    keeps the older rules and cobblestone generators and real trees remain valid sources;
    `MineBlocksTask.progressStamp()` counts both mined targets and the passage blocks dug to reach them; the count
    miner expands the log it just broke through `TrunkExpansion`, finishes that trunk before searching for another
    tree, and keeps finishing the connected log trunk even when the requested count was already reached (unless the
    job is placed-only), and its `MineBlocksCheckpoints` v1 record carries the whole request with the blocks already broken and the
    items already taken, so a reload mines only the remaining quota (the one bounded search was already spent, so a
    resumed job never starts another).
  - `mine_blocks` accepts `explore` (default true): when no target is observed or remembered it searches once through
    the `task/BlockSearchTaskFactory` port (implemented by `server/execution/tools/MinecraftBlockSearchFactory` with
    the acquisition search task), and a search that finds nothing fails with the existing message.
  - `MineBlocksTests` and `GatheringTools` carry the tool's one-search contract.
  - Counted felling makes one bounded sight check near the body before committing to a distant tree, and logs the
    selected base, distance and selection reason.
  - A descending `MiningSession` walks the whole chain of consecutive edges its `ExplorationPlanner` look-ahead
    already validated, one return-route check for the chain, instead of planning again at every landing; its
    `searchTicks`/`walkTicks`/`settleTicks` split the pass for a failing trace and a benchmark. Above its target Y,
    the planner ranks depth progress ahead of heading, and each outbound look-ahead excludes stances already walked
    on the current leg. The return route starts on a supported stance. A displaced body can rejoin an existing
    breadcrumb or an adjacent verified return step. Target mining uses the same breath check when planning and walking
    a reversible wet approach to an observed resource.
    An executor failure records its observed reason, the attempted transition, and any relevant cell in the mining log.
- `engine/.../features/mining/excavation/` — the region job without Minecraft: `ExcavationShape`,
`ExcavationDirection`, `ExcavationGeometry` (box/tunnel/stair/shaft/strip, deterministic cells, 4096-cell cap),
`ExcavationSpec`, `ExcavationGoal` (block cap and exact taken-item goal), `ExcavationProgress`, `ExcavationReport` and
`ExcavationText` (which names the effective cap and reports a request the region could not honour).
- `features/mining/minecraft/task/ExcavateTask` drives bounded target batches through `MiningSession`, so every cell
keeps the same protection, support, drop-guard, catch-platform, tool and inventory checks; a stall in the approach or
descent phase runs one deterministic descent when `MiningSafety` and `DropGuard` allow it, at most three descents per
task, and only while outstanding target cells extend to that depth, and otherwise fails with a typed refusal instead
of waiting out the timeout (`MiningSession.DescentRules`/`descentAllowed`); `ExcavationCheckpoints` and
`TreeCheckpoints` restore a bounded job through the existing `withCheckpoint` seam. `tool/ExcavationTools` contributes
the `excavate` definition beside `GatheringTools`.

### Feature adapters: placements, places, memory and instructions

- `features/placements/minecraft/tool/` — `PlacedTools` queries the surviving placement ledger and shares mining block
matching to filter placed blocks.
- `features/places/minecraft/` — `PlaceService` is the server-thread adapter; `task/GoToTask`, `FollowTask` and
`ApproachEntityTask` use the resource journey for targets beyond 64 blocks; `task/GoToPlaceTask` visits a remembered
place, and `tool/PlaceTools` contributes named-place search and visit definitions. `world/targeting/NearResolver`
turns a tool's `near` and `x`/`y`/`z` arguments into a search origin and says whether the call named it: the companion
unless the call names a player, a remembered place or a point, and every tool reads its answer instead of deciding a
default of its own.
- `features/memory/minecraft/tool/` — `MemoryTools` and `TrustTools` adapt memory and trust ports to tools while
keeping server-owned state injected. `SelfTools` (with its `SelfAccess` port) contributes `read_log`, `recent_chat`,
`memory_overview` and `compress_memory`: owner-scoped reads of the brain log, the conversation transcript and the
facts book, and a dry-run-first compaction. Results fit `min(6000, max(1200, agent.promptBudget / 4))` characters, are
redacted on read, and carry ids and a continuation when cut. `server/memory/TrustConfirmations` owns the
owner-confirmed trust requests and their chat buttons.
- `features/instructions/minecraft/tool/` — `SkillTools` adapts owner skill requests and teaching to the server-owned
skill session; the server service beside it owns persistence and prompt assembly.

### Feature policies: construction, fire, farming and survival

- `engine/.../features/construction/base/` — `BasePreview` (bounded facility, entrance, route, boundary and expansion
  outline), `RenovationPlan` (occupied-facility removals, approved moves and retained route), `BasePlan` (owner-scoped
  territory, style, facilities and corridors, with the default preservation of mining/gathering and the mine site
  around a MINE facility),
  `BasePlanner` (bounded terrain-aware layout and geometry/access validation), `BaseStages` (usable outcome stages and
  material estimates) and `BaseBlueprints` (facility generator specs).
- `engine/.../features/construction/blueprint/` — `Blueprint` (relative to the min corner; max 32³ / 8192 blocks),
`BlockSpec`, `BlueprintParser` (palette + ops + ASCII layers, collects all errors; resolves the stair `shape` of a
pyramid or gable roof after the layers), `BuildOrder`, `PlacementRefusal` (the sealed pure placement taxonomy),
`StanceOrder`, `Generators`, `RoofStairs` (roof block → stairs mapping), `BlueprintJson`, `StructureParts`/`PartKind`,
`ClearPlan`/`ClearCell`/`ClearKind`.
- `engine/.../features/construction/catalogue/` — `CatalogueEntry`/`BuildCatalogue` (bounded, ordered catalogue rows) and
  `GhostPlacement`/`GhostPreview` (pure rotation/nudge/lift transforms, world bounds, bounded expiry and the owner,
  dimension and range checks a confirm runs before it becomes a preview intent).
- `engine/.../features/construction/board/` — `BuildSiteBoardState`: the pure pause/resume and two-click cancel-confirm
  state machine (an armed cancel expires after a bounded tick window).
- `engine/.../features/construction/foundation/` — `FoundationSpec` (bounded rectangle of dirt or cobblestone, 2–35
  blocks per side and a 1–4 block grade limit), `FoundationProbe`/`FoundationPlan` (pure grading cells: clear, fill and
  top layer plus material count) and `FoundationRefusal` (typed high-slope, water-above, flooding, foreign, placed,
  protected and unloaded causes).
- `engine/.../features/construction/clear/` — `ClearSkip` (the typed reason a cell was not cleared) and `ClearOutcome`
(one run's counts; the task's status is a function of it).
- `engine/.../features/construction/special/` — special structures as data: `SpecialStructure` (a `Blueprint` body, a
`Trigger` (`LastBlock` or `Ignite`), an `Outcome` (`EntitySpawned` or `BlocksPresent`), a `Footprint`, required items,
`allowedInEnd`), `StructureBook` (`withBuiltins()`: `iron_golem`, `snow_golem`, `nether_portal`; a new structure is a
registry entry, ids never repeat), `StructureSnapshot`, `StructurePlanner` (snapshot in, `StructurePlan` out: `Ready`,
`Blocked` or `Done`), plus `StructureStep`, `Offset` and `Footprint`. Adapters: `task/structure/StructureSite`,
`StructureSnapshotBuilder`, `StructureIndex`; executor: `features/construction/minecraft/task/SpecialStructureTask`.
- `engine/.../features/fire/` — putting fires out without Minecraft: `FireTarget`, `BurningCell`, `FireFacts`,
`ExtinguishStep`, `ExtinguishPlan`, `FirePlanner` and `FireText`. Adapters and executor live in
`features/fire/minecraft/`: `FireScan`, `FireHands`, `FireReflex`, `RecoverWaterTask`, `ExtinguishFireTask` and
`FireTools`.
- `engine/.../features/farming/` — farm planning without Minecraft: `CropInfo`/`CropBook`,
`FieldCell`/`CellKind`/`Soil`, `FoodNeed`, `FarmSnapshot`, `FarmGoal`, `FarmPlanner`, `FarmPlan`, `FarmStep`,
`FarmReport`. `FarmGoal` carries an optional harvest order (`harvestCrop` plus `harvestLimit`): such a pass plans only
the ripe cells of that crop, capped in the plan and again over the pass's replans, and leaves sowing, tilling and bone
meal out, which is how acquisition harvests exactly the crop and amount it planned instead of the whole plot.
Adapters: `features/farming/minecraft/CropIndex`, `FarmSnapshotBuilder`, `FarmPass`; tasks and the `FarmingTools`
contributor live in `features/farming/minecraft/`.
- `engine/.../features/survival/` — pure body-state models: `HungerModel` (vanilla-like food, saturation, exhaustion,
regeneration and starvation, tick by tick; returns a `TickResult` the caller applies), `ExperienceModel`, `Difficulty`
and `DeathRecord`. `selfcare/` decides which emergency item the body spends on itself: `SelfCareFacts`,
`SelfCareStock`, `SelfCareEffect`/`SelfCareEffects` (harmful versus carrying-beneficial marks), `SelfCareItem`,
`SelfCareDecision` and the ordered `SelfCarePlanner`. Minecraft adapters live in `features/survival/minecraft/`,
including `HungerWatcher`, and the eating, food-gathering and sleeping tasks; the `Food` item facts and the one eating
loop are kernel code in `world/food/`.

### Memory, instructions and knowledge

- `features/survival/selfcare/AutoMealPolicy` decides routine auto-meals from hunger/health/safe-food facts with a
  cooldown, inventory-open/reserved-item/combat/danger gates, emergency-only golden apples, a 20-point nutrition cap
  and bowl/stew remainder handling through the existing vanilla use path.

- `features/survival/SleepTogetherPolicy` decides whether a nearby free companion may join the owner's night sleep
  once per owner sleep in a bed-allowed dimension without threats, chooses an existing free bed, carried bed or a real
  three-same-color-wool-and-three-planks craft, validates a safe two-cell spot and removes/returns only the bed the
  companion placed itself on wake.

- `features/interaction/DoorClosePolicy` tracks bounded route-opened wooden doors and fence gates, closes only still-open
  unpowered entries after the companion has passed and the doorway is clear within reach, skips foreign/already-open,
  powered, protected and room-hold entries, and forgets blocked retries after a cap.

- `features/interaction/RoomPolicy` picks a nearby wooden door, closes it behind only when the companion opened it and
  the doorway is clear and the gate is not powered, scopes inside-vs-outside threats by room bounds and decides
  enter/close/hold/fight/exit from bounded local facts.

- `features/interaction/BuildingInterior` and `InteriorFurnishing` turn a bounded loaded-world interior scan into
  labelled floors, unions, doorways, stair links and free cells, and choose a deterministic furniture layout that keeps
  full footprints, a clear chest top, reachable bed halves and workstation access with doorways, stairs and passages
  open.

- `features/interaction/ChoreRules` covers the small world chores in pure policy: matching a carried sapling to felled
  wood with a safe dirt/air/protection spot and four-sapling dark-oak rule, one-layer composter feeding and bone-meal
  accounting, bounded bucket actions with reach/cost/protection/surface refusals, real egg counts and own-log
  place/strip/rollback decisions.

- `features/knowledge/TerrainReading` classifies and formats a bounded first-hit local reading (biome, surface,
  water ford, cave opening, underground/slope hint) from already-sampled values without scanning or loading chunks,
  and keeps capped remembered sightings with a vantage point, invalidation when the target is gone, nearest valid
  selection and found/disproved/unreachable escort outcomes.

- `features/storage/ChestSortGroups` classifies items into seven stable sorting groups, plans deterministic moves
  across a bounded set of sortable containers (skipping protected/foreign ones), accounts capacity/overflow and bag
  leftovers returned on stop, and reports convergence so a repeated sort is a no-op.

- `features/inventory/OwnerItemRequest` keeps one bounded pending companion/owner request for a named item and count
  with expiry/cancel states, accepts only real supplies from the owning player for the requested item (partial
  accounting capped at the requested count), and ignores guests, other companions, wrong items and late drops.

- `features/inventory/HeldItemOrder` samples the live owner main-hand item id and showed stack count (bounded by the
  shown stack and 64), refuses an empty/stale hand or offline/out-of-range owner, plans carried/container/ground stock
  in priority order and marks any shortfall as needing confirmation before crafting or obtaining.

- `features/conversation/ActivityOfferPolicy` defines closed consent-gated small-chore offers (fetch water, carry to home
  chest, harvest ripe plot, scout traders, invite to fish), eligibility (idle, safe, owner near, no queued work,
  target in range and valid, 10-minute cooldown, pause after two missed offers), a 60-second expiry and owner-only
  yes/no resolution that rechecks the world before accepted work may start.

- `features/social/JokeBank` parses bounded user joke/anecdote files (line-per-joke or `# format: blocks` blocks with
  `---`, BOM tolerated, 2 MiB/10,000-entry/150-word/1,500-character limits, control/markup rejects, duplicate counts,
  last-good retention on oversized read), and selects quiet-moment stories with theme weighting, a one-hour per-story
  cooldown, no immediate repeat and quiet/danger/work suppression.

- `agent/chat/LocalControlIntents` is the narrow opt-in allowlist for immediate local control and short status phrases
  (stop, follow, stay, come, sleep, where, capabilities, current status, travel destination) after prefix/name
  stripping: negation, other-subject words, multi-clause lines, quoted text and open questions return empty so they
  still reach the model; the allowlist never bypasses permissions or answers guests with coordinates, and local
  exchanges are recorded for the next model turn.

- `features/settings/SettingsTransferPolicy` supplies a compact first-run Quick Start with verified provider/local links
  and optional voice, versioned keybind transfer validation with unknown-control skipping and atomic rollback (never
  exporting secret-like values), and a base-URL change confirmation that names only the new host when a stored key exists.

- `agent/llm/ToolFallbackPolicy` recognizes a typed 400/404/422 tool-unsupported refusal and maps one tools-less JSON
  reply into ordered `ToolCall`s through the existing planner parser and tool validation.
- `agent/llm/ReasoningPolicy` maps per-profile reasoning effort (off/low/medium/high) to known provider fields only
  (OpenRouter/OpenAI chat/Responses, Anthropic thinking, Gemini thinkingBudget; unknown protocols send none), detects a
  typed reasoning-field rejection for one fallback without the field, and retries an empty or truncated response at
  most once with a bounded larger token budget while dropping cancelled generations.

- The speech presets now include `elevenlabs_stt` (ElevenLabs speech-to-text, `xi-api-key` header), `inworld_stt`
  and `inworld_tts` (Inworld Basic auth header, JSON/PCM reply) and the opt-in `openrouter_stt` microphone fallback
  which validates an OpenRouter/OpenAI-compatible HTTPS endpoint, reuses the dialogue key only when explicitly enabled,
  discloses the audio destination/model without the key and never retries a paid request automatically.

- `features/conversation/music/MusicLibrary` parses campfire music tracks from filenames only (leading 0-999 mood
  number, title from the stem), scans at most 128 unique OGG paths, and selects next/another/sadder/happier or vanilla
  without repeating until the list wraps; no track title is invented.

- `features/animals/HorseBond` keeps one stable companion-owned horse bond (entity UUID, owner, dimension, last-seen
  position, saddle state), accounts for a real carried saddle, and decides ride/jump/dismount-and-walk from bounded
  local facts (water, damage, stop, owner distance, obstacle height, rider headroom).

- `features/animals/PetBonds` keeps at most one bounded bond per pet kind (cat, dog, parrot) with stable entity UUID,
  owner, dimension, last-seen position, follow/sit/stay/home state and timestamps, refuses player-owned strays, selects
  and consumes real bait only on an attempt, and answers location/forget/command changes.

- `features/survival/selfcare/RescuePolicy` picks at most one bounded self-rescue action (nearest safe lava bank,
  water surface or ceiling air pocket, walled-pit climb, own-column descent, step down) with cooldown/stall limits and
  typed natural/protected cell probes; the server adapter uses normal movement and block interaction. Every sweep is
  omnidirectional with a fixed equal-distance order, and the air scan is relative to the head rather than an absolute
  altitude, so a west-only exit and a deep or high pocket decide the same way. An imminent hazard (lava, drowning, air
  running out) outranks a concurrent combat, self-care or running task; an owner pause still stops even that, and the
  idle-only conveniences (pit climb, column descent) never interrupt work.

- `features/knowledge/travel/CaveTrail` samples a shared underground descent under a node cap, collapses detours on
  revisiting a junction, routes back along the surviving trail and plans a dry natural-block staircase bounded by 32
  steps with typed refusals for player-built blocks, fluids, missing headroom, unsafe drops and excessive distance.

- `features/survival/OwnerDeathLog` bounds each owner's recent death places (10 newest, dimension/position/cause/time,
  bounded masked drops) with recency selection, forget-by-index and same-dimension/portal/refused guidance; the server
  `OwnerDeathStore` persists the list per owner as a versioned world-save `SavedData` (`owner_deaths`) and
  `HappeningFeed.afterDeath` records the owner's death before vanilla moves them. Only the owner's store is read and
  coordinates never enter routine logs or chat.

- `features/construction/CobbleGenPlan` defines the compact cobblestone-generator channel/hole/wall/water/lava/output
  layout, typed refusals for the Nether, slopes, site water, protected/foreign/busy cells and missing buckets, walls or
  tool, interruption reconstruction from real world state, step advancing without duplicates and bucket/ice accounting.

- `features/navigation/LavaBridgePolicy` permits a one- or two-cell lava/fire gap only with safe landing, side support,
  non-protected cells, no flowing/overhead lava hazard and enough carried full solid non-falling blocks, costs one real
  block per cell and never moves the body onto a cell before the bridge block exists; wider/unsafe cases return typed
  refusals.

- `features/navigation/WaterRoute` is the pure bounded four-neighbour water route search (launch/dock cells beside land,
  expansion budget, typed refusal reasons) and boat stock/retrieve accounting; `RideVehicleTask` resolves one route
  after boarding and drives the vanilla `AbstractBoat` through its input/paddle controls instead of moving the hull
  directly.

- `features/speech/tts/OsVoice` is the zero-download operating-system speech path: fixed `powershell.exe`/SAPI or
  `/usr/bin/say` executables, text on stdin (never in arguments or through a shell), neutralized markup and control
  characters, a 500-character cap, a strict timeout, temp output deleted after reading, platform detection and voice
  selection that matches only the configured/game language and never substitutes a different language.

- `features/social/OwnTopics` bounds companion-authored conversation topics (safe question text, no private keys, URLs
  or coordinate lists, deduped against the ring and banned filter) and feeds them into `SocialDirector.nextTopic`
  beside the fixed `TopicBank`; own topics persist as ordinary `NOTE` facts authored `own-topic`, so the existing
  reset path removes them without touching ordinary facts or traits. Traits already persist in the memory record's
  per-companion `companionTraits` with bounded `Traits.step`/`drop`/`dropAll` transitions and a prompt `toneLine`.

- `features/memory/ConversationExtraction` (with the transient per-owner `ConversationExtractionCoordinator` on the
  server) keeps a bounded pending journal of recent player/companion lines, condenses it through the existing main
  LLM gateway only when `memory.conversationExtraction` is enabled, validates strict JSON fact proposals (rejecting
  secrets, URLs, coordinates and control text), records accepted facts through `MemoryActions` as ordinary owner
  facts with conversation provenance, and leaves the journal pending on a failed/empty/stale response. The journal is
  transient memory, not a second persisted store.
  - Every line is tagged with the companion it belongs to, and one pass reads one companion's exchange only, so two
    bodies' interleaved talk cannot become one owner's fact or one body's trait change.
  - A proposed owner fact must be grounded in the owner's own lines of that exchange (`supportedBy`, lexical and
    deliberately conservative); a fact drawn only from the companion's small talk or a guest remark is dropped and
    counted in the pass's log line, never stored.
  - With `memory.reviewConversationFacts` on, supported inferred facts are staged as a bounded per-owner pending set
    (`MemoryBook.pendingFacts`, persisted in memory format 9 with optional public owner transcript entry ids) instead
    of active facts, so unreviewed proposals never reach retrieval or prompts. The owner approves or rejects one
    stable pending id from the memory menu (`MemoryRequest.PendingApprove`/`PendingReject`), approval inserts through
    the ordinary fact validation path, and the menu shows only source ids that still name retained public lines;
    clearing the transcript clears pending proposals with it. Explicit remember commands still write at once.
  - The pending journal survives an ordinary disconnect: an owner who leaves before the batch was condensed keeps its
    unacknowledged lines, and the next join condenses them. A failed send retries with a bounded doubling backoff (at
    most `MAX_RETRIES`) and then drops the batch with a warning instead of wedging the journal; an empty valid answer
    is acknowledged. A transcript clear bumps the owner's clear watermark and generation, acknowledges the journal and
    drops any in-flight pass, so a late extraction never recreates deleted conversation.

- `features/memory/StandingAgreements` keeps the owner's `PROMISE` facts in the prompt whatever the message is about:
  keyword retrieval would never match an unrelated order, so the block is rendered before any retrieved facts, with
  stable ids for `forget`, newest first, bounded by count and characters. Only a promise on the owner or the world
  applies to every caller; a guest's or trusted player's own promise is never a rule the owner has to follow. The
  block reaches the planner too, because it travels in the same `remembered` evidence the planner reads.

- `features/memory/retrieval/` — opt-in bounded retrieval: `LexicalEmbedder` (hashed bag-of-words, no dependency or
  off-device data), `RetrievalIndex` (versioned derived cache), `RetrievalDigest` (stable key), `MemoryRetrieval`
  (visibility before scoring, redaction, top-k/char caps, epoch-guarded publish) and the existing ranking rule.
  `TokenNorm` folds a word to a comparison form — common English plural/verb endings and common Russian case endings,
  never past a short stem — and both the token gate and the embedder use it, so an inflection or a plural can meet the
  fact it derives from. The fold changes the vector space, so `LexicalEmbedder.ID` is `lexical-bow-v2` and a stored
  `v1` index simply misses and rebuilds.
  - The default is `off`; a fact must share a content word with the message and reach both an absolute score floor and
    a share of the best score, so a greeting or a shared function word selects nothing.
  - `MemoryRetrieval.lookup` reports `OFF`, `UNAVAILABLE`, `NO_MATCH` or `SELECTED`: a disabled, missing or stale
    index falls back to the bounded prompt renderer, while a working index with no match says that nothing is relevant
    instead of ranking the whole book.
  - Forgetting a fact, and every other fact change, invalidates the index at the mutation itself:
    `MemoryBook.onFactsChanged` runs after each add, edit, remove and clear, the persisted index is dropped there, and
    each companion session subscribes its `RetrievalCache.discardStale` to it, so only the cached partitions that
    actually covered a changed fact lose their vectors while the others keep theirs and no principal has to ask again
    first; a recovery turn queries the active goal and its blocker rather than an empty player text.
  - A rendered selection names the subject of every row (`about <player>`, `World`) apart from its author, and the
    character cap applies to the rendered rows with their labels, ids and author suffixes counted.
- `features/memory/` — pure memory models, policy, actions, prompt, and menu views.
  - `MemoryAudit` renders the counts line (also shown in the prompt's memory block) and the model-facing overview;
    `MemoryCompactor` plans and applies deterministic merges (shared duplicate key, superseded and near-duplicate
    notes) and bounded stale clears for expired perishable or inferred preference facts; it never touches a promise,
    never drops a fact without a replacement text and never removes or merges away an owner-authored fact unless the
    owner asked. At `compactAtPercent` a safe stale plan runs automatically before remembering a new fact. The full memory block is budgeted row by row under `memory.retrievalMaxChars`, and
    its prompt section ranks below records, rules and the speaker line, so a full book never crowds them out. An
    automatic event turn with no player text builds its retrieval query from the active goal and event lines; a blank
    query falls back to the bounded full renderer.
  - `features/memory/transcript/` holds the per-owner conversation transcript (`TranscriptBook` bounded by count, text
    length and age, `TranscriptFile` format 4 with each line's audience and companion and bounded per-principal
    rolling summaries (a version-1 line loads as private, so old text cannot re-enter a public request; a line tagged
    with a companion belongs to that companion alone, while an untagged line stays owner-wide history every companion
    reads), `TranscriptPolicy`: owner reads
    all, trusted their own, guest nothing; `TranscriptObserver` writes both sides from the brain observers;
    `TranscriptActions` serves `recent_chat`).
  - `MemoryStore` lives in `infrastructure/persistence/memory/` and owns only facts, player records/trust, learned
    language, food rules and the fact ID counter.
  - Companion identity and communication preferences live in the independent `CompanionProfileRepository`, which also
    stores each companion's own description and falls back to the owner profile's legacy description until one is
    saved; goals and free time use their own repositories.
  - A guest's prompt only shows facts about that guest.
  - Every owner record has its own format version and revision; unsupported formats remain untouched and block writes.
  - `GoalService` and `FreeTimeService` live in the engine agent layer; `FreeTimeDriver` remains a server adapter.
- `features/instructions/` — pure instruction models, validation, actions, selector and prompt session; `SkillFile` is
the feature-specific codec, while `SkillStore` and file I/O live under `infrastructure/persistence/instructions/`.
`BuiltinSkills` loads the indexed classpath text resources from the engine jar using the unchanged
`assets/friendai/skills/` paths. Instructions advise; tool access and world permissions never come from this data.
Server adapter: `server/instructions/SkillService`; `SkillTurnSession` is the turn-loop port.
- `features/knowledge/` — resource knowledge, observations and search/travel policies; `ResourceObservation`
  distinguishes geometric `DIRECT_SIGHT` from `ADJACENT_BREAK`.
  - After a confirmed own break, `ResourceCandidates` reads at most the six loaded face neighbors into the existing
    recent and owner-knowledge stores; it does not traverse blocks, scan a radius or load chunks.
  - Block acquisition may use either evidence source, while APIs and prompt summaries that mean visible perception
    filter to direct sight.
  - `features/knowledge/minecraft/LandmarkScanner` builds world-backed landmark observations.
  - `ResourceKnowledge.ContainerObservation` keeps the bounded container snapshots (items, kind, slots, tick) that
    back both acquisition and the storage query view; `ContainerWithdrawals` is the one bounded withdrawal ranking
    over them (live record first, then nearer, then more believed stock), and it never reads the world.
  - Filesystem `KnowledgeStore` lives under `infrastructure/persistence/knowledge/`; the version-2 `KnowledgeFile` DTO
    and validation remain with the feature, and the new container fields are additive (older files read with empty
    kind and unknown slots).
  - Unsupported versions are left intact and block writes.

  The search trip itself is pure state: `SearchSession` counts spent ticks, travel and excavation, decides the next
  phase, and stores `discovered` and `interruptedFrom` so a walk home and the phase a reload interrupted survive a
  save. `SearchLedger` keys every session by its own id and its `acquire(...)` returns an `Admission` that continues
  an earlier trip only when it is the same owner, dimension and target `identity()`, resumable, started from the same
  origin within the reuse window and already inside the authorized scope; everything else — a new base, a wider
  expedition, a terminal trip — gets a fresh session with a full budget, so a new order never inherits a depleted one.
  `TargetKind.identity()` is the coverage key for most kinds and the family plus its exact block set for a block
  family, so two searches for different blocks never share a session. It offers `interruptActive()` (a reload: the
  phase to resume from is kept) beside a deliberate `interrupt()`; `resume(id, owner, dimension, goal, now)` continues
  exactly that interrupted trip and refuses another goal, owner, or a session stopped on purpose. Coverage is a bounded
  freshness window, not a permanent record: `SearchCoverage.covered`/`coveredAcrossFamilies` suppress a sector only
  while its last visit is within `SearchPlanner.COVERAGE_FRESHNESS_TICKS`, so an earlier unrelated sweep cannot keep a
  later search out of a sector forever and the ground is revisited after the window. `SearchPlanner` ranks observed
  frontiers with `ResourcePlacePolicy` biome affinity and skips a surface wood candidate in a clearly treeless biome
  unless it crosses a biome edge, so a local wood search in a desert does not walk its whole budget with nothing to
  inspect. Sight is honest about foliage: an
  aimed `ResourceSight` ray passes through leaves to an exposed target, while a broad sweep and any solid block still
  occlude it. A running search steers the passive sweep's attention: `ObservationScheduler.scheduleSweep` passes the
  search target to `ResourceObserver`, which adds a bounded fan of horizon rays (and treeline rays for block-family
  targets) charged against the shared scheduler budget, and `ResourceSearchDriver` estimates each frontier's travel
  from `TrailGraph.routeLength` when a recorded route exists instead of a straight-line guess.

### Persistence, places, trading, appearance, conversation and speech

- `infrastructure/persistence/` — `OwnerFileStore` and repository implementations: lazy owner books, debounced writes,
  atomic replace and `.bak` recovery.
  - `OwnerStoreWriter` is the shared bounded writer the runtime owns, and the pure
    `foundation/persistence/LatestWriteQueue` coalesces per-key snapshots onto an `Executor` so only the newest
    pending value is written; `flush` writes on the calling thread after superseding a pending value, `delete` is
    serialized behind an in-flight write, `submitDelete` hands the same delete to the executor, and failures are
    counted with their last cause for a caller's diagnostics.
  - The slot monitor guards only the pending value and the scheduling flags; the disk write runs under a separate
    write lock, so a caller that submits a snapshot or asks `idle` never waits for a slow disk.
  - One flush captures at most 64 records or 2 MiB (inline bytes or a codec's capture size hint) and leaves the rest
    dirty for the next pass, always capturing at least one, so a large owner population cannot capture itself in one
    server tick; deferred encoders run on the writer thread.
  - The small `StoreCodec` and `UnsupportedStoreVersionException` contracts live in `foundation/persistence/`.
- `features/places/` — pure place registry, settings, query, prompt, automatic registration and menu views.
  - `NearRequest` decides what a `near` argument means before any world lookup (absent, blank or `self` = the
    companion; `me` = the speaker; `place:<name>`; coordinates win) so a tool cannot reintroduce a speaker default.
  - The values, names, limits, protection rule and `PortalRoutePolicy` they share with the kernel live in
    `engine/.../foundation/places/`.
  - The version-3 `PlaceFile` adds owner-scoped base plans; version 2 files migrate with no bases, and unsupported
    versions remain intact and block writes.
  - `PlaceStore` is in `infrastructure/persistence/`; `features/places/minecraft/PlaceService` receives owner-book and
    settings providers at runtime composition and implements the `task/PlaceLookup` port, so a kernel task reads
    places without naming this feature.
  - Commands, tools and menu edits use its shared remember/rename/forget operations.
  - Access levels live in tools, and `go_to_place` never crosses dimensions.
- `features/placements/` — pure placement ledger, query and prompt; `PlacedStore` is in
`infrastructure/persistence/placements/`; `features/placements/minecraft/PlacedService` receives the owner-ledger
provider and records/prunes permanent world placements for tools, tasks and prompts.
- `features/trading/` — trade and barter models, policy, planning, authority, views and prompt summaries. `TradeStore`
is in `infrastructure/persistence/trading/`; Minecraft tasks, helpers and the `TradingTools` contributor live in
`features/trading/minecraft/`, while scheduled refresh remains in `server/trading/`.
- `features/enchanting/minecraft/` — menu-backed anvil, enchanting-table and grindstone tasks over the shared
`task/interact/MenuBlockTask` lifecycle; `EnchantTools` owns their definitions.
- `features/appearance/` — pure skin image, hash and data models. `SkinFetcher` is in `infrastructure/appearance/`,
and `SkinStore` is in `infrastructure/persistence/appearance/`; the client keeps its own copy in `client/skin`.
- `features/conversation/` — pure `AddressDetector`, `CompanionPicker`, `ConversationFocus` (bounded transient
conversation focus per speaker and audience with TTL and in-flight window), `ConversationPolicy` (address precedence,
continuity for replies and crosshair/proximity selection for fresh lines), `ReplySplitter`, `ConfirmationMatcher`,
`NameColor`, and the audience policy: shared `foundation/conversation/Audience` (`PUBLIC`, `NEARBY`, `PRIVATE`),
`AudienceOrigin` (which channel an input asks for and how its chat and speech are narrowed), and `AudiencePolicy`
(which candidates a line reaches); `server/agent/chat/` owns router, speaker and routing adapters, while
`server/companion/CompanionNames` renders the shared entity name.
- `features/speech/wake/` — `WakeWordPolicy` arm/capture/cooldown state machine driven by ticks and a detector hit,
  `WakeCaptureSession` (bounded pre-roll), and `WakeModelCatalog` (one revision-pinned GigaSpeech KWS bundle with
  sizes, SHA-256 values and attribution).
  - `features/speech/` — shared speech policies and protocol values: `VoicePreset`/`CloudField`/`VoiceAuth` (provider
    data, visible fields and auth style), `ResolvedStt`/`ResolvedTts`, `VoiceReadiness` (why a configuration cannot
    run), `PreparedRequest` (headers only for credentials), `VoiceLanguages` (configured language or game locale →
    provider language, defaulting Google to the game language or `en-US`),
    `VoiceErrors`, `PcmAudio`, `PcmConverter` (16-bit LE → float, gain, stereo), `PcmResampler` (band-limited
    windowed-sinc sample-rate conversion with one kernel row per output phase), `SpatialAudio` (listener/source
    geometry → equal-power pan and distance level), `WavCodec`, `MultipartBody`, `AudioLevel`, `VoiceOutbox` (the
    order in which completed recordings leave: a place is taken when a recording ends, only the oldest completed place
    is handed out, and a place past its recognition or admission budget leaves with a typed reason instead of being
    retried).
- `features/settings/` — `SettingsModel`, the pure settings-screen model: the catalogue of options per tab, the
Basic/Advanced split, query matching over the key words, synonyms, the visible label and the translated tooltip, the
reset scope (a setting is a reset target, a label or a button never is) and the first validation line the screen
reports. Labels and tooltips arrive as plain strings, so the package imports neither Minecraft nor YACL;
`client/config/FriendaiConfigScreen` is the only adapter.
- `features/speech/stt/` — recognition protocols and presets, plus `LocalSttCatalog`, the one local-model catalog
(legacy whisper.cpp files and pinned sherpa-onnx bundles with explicit transducer roles, verified revisions, sizes,
SHA-256 values, licenses and memory guidance): `SttProtocol` with `OpenAiSttProtocol` (OpenAI and Groq) and
`YandexSttProtocol`, `SttPresets`.
- `features/speech/tts/` — speech output policies: `SpeechText` cleaning and splitting, `TtsClip`, `SpeechQueue` (a bounded queue with owner-directed priority entries, same-companion eviction and returned evictions), `SpeechLookahead` (one-utterance synthesis
  lookahead and back-to-back playback; a failed prefetch surfaces after the current clip and a playback failure
  cancels it), `VoiceVariation` (deterministic voice rotation kept inside one language for language-tagged
  voices; unlabelled voice lists rotate as before and a configured voice stays when no listed voice matches),
  `SpeechGate`/`PlaybackGate`, `TtsProtocol` with `OpenAiTtsProtocol`, `ElevenLabsTtsProtocol` and
  `YandexTtsProtocol`, `TtsPresets`, `VoiceModels` for the five Piper voices, the `SpeechEngine` contract, and the
  voice-chat output policies: `VoiceFrames` (a clip resampled to 48 kHz mono and cut into the 960-sample, 20 ms frames
  a voice-chat channel accepts, the tail padded with silence), `FramePacer` (an absolute send schedule that catches up
  after a short delay and restarts after a long stall) and `PlaybackBackends` (the backend ids and the rule that every
  other backend falls back to the built-in one).
  - `infrastructure/speech/` owns `VoiceHttp` (each response is read as a bounded stream and cancelling a request
    cancels its exchange), cloud clients and engine.
  - `client/audio/` owns `LocalSttBundleManager` (one downloader for every entry: pinned URL, staging, per-file size +
    SHA-256, atomic publish and a verification marker) and `VoiceModelManager` (size + SHA-256, `.part` then atomic
    move).

### Diagnostics, perception and shared limits

- `engine/.../foundation/diagnostics/` — `DebugLog` (bounded; redacted then truncated), `LogEntry`/`LogKind`,
  `SecretRedactor`, `DiagnosticRedaction` (config masks and credential-free URLs), `DiagnosticBundleWriter` (atomic
  bounded bundle directory with retention), `ClockGapPolicy` (which cause a gap's measurements can prove),
  `IntegratedPauseWatch` (pause wall time the client tick records for the server to attribute) and the pure
  user-facing `ConfigException`.
  - Root `debug/` adds `DiagnosticService` (the daemon writer) and `DiagnosticCollector` (one owner's redacted facts)
    behind `/friendai diagnose`.
  - `LogRecord`/`LogLevel`/`LogCategory`/`LogEvents`, `LogPipeline`, `LogSettings`, `LogNames`, `LogRetention`,
    `LogJson`, `LogScan`, `LogDigest`, `LogSearch` the root `LogWriterService` and `LogPaths` write each world's
    durable tree under `<world>/friendai/logs/` (per-owner and server JSONL, generated digests, retention) while
    `FriendaiLogAppender` feeds `warn|error` from `friendai*` loggers into the same stream; `/friendai logs` and the
    Logs settings category control it.
  - Routing and planning are durable records too — `route.decision`, `plan.request`, `plan.delivered`, `plan.failed`,
    `plan.fallback` and `planner.attempt` — carrying the mode, the subject kind and id, the attempt, its duration, the
    queued plan id and, for a failure, its code, diagnostic detail and measured values (limit kind, observed and
    allowed), never the order text or the plan body; `planner.attempt` also carries the bounded redacted reply from
    the model-backed planner while the menu ring receives the same row. One consultation writes a `planner.attempt`
    with `disposition=start` before each send and at most one `disposition=timeout-warning` when half of its deadline
    (bounded to 0.5–30 s) passes unanswered, so a slow provider is visible before the hard timeout; the terminal row
    (`validated`, `transport-retry`, `given up`) carries the same `request` id. A cancelled consultation — a stopped
    turn, an owner correction or a logout — closes with its own `given up`/`CANCELLED` row instead of leaving the
    `plan.request` with no answer, and a late provider reply afterwards emits nothing.
    A free-time shift's `planner.attempt` carries the requesting companion's session, trace, body UUID and stable
    `companionId`, matching that shift's `plan.request`/`plan.failed`/`plan.fallback` records rather than the owner's
    primary body; its planner instructions and skill session begin as that companion.
  - `engine/.../execution/history/` owns `TaskHistory`/`TaskRecord`.
  - `engine/.../presentation/companion/` owns the menu's immutable snapshot/view state, log buffer, queue rows and
    memory/place tab models, plus `TaskRecordText`, which splits a history row's plain sentence from the work receipt
    (`reason`, `blocker`, `next`) so the Tasks tab can lead with what stopped the task. A row's waiting reason is a
    `QueueNote` — a translation key plus plain arguments and the exact English sentence — built by
    `QueuePolicy.notReadyNote` and carried over the wire, so a non-English client renders the note in its own language
    with the English text as the fallback for the model, the log and an older client;
    `engine/.../presentation/layout/` owns shared inventory geometry, pause-row placement, side navigation geometry
    and the pure menu theme, whose colours are measured with `presentation/UiContrast` (WCAG relative luminance and
    contrast, plus the compositing that makes a translucent wash measurable).
  - Protocol view codecs live under `engine/.../protocol/`; `transport/protocol/MovementDebugProtocolAdapter` bridges
    the engine view and root debug model. A decoded `ProtocolFrame` slices the received frame bytes and the view body
    codecs read that slice without copying it (JSON views decode UTF-8 from the slice directly), while `body()` still
    hands out a defensive copy; `ProtocolViewS2CPayload` copies once at construction and gives the client decoder
    that private array instead of cloning again. JSON view decoding turns malformed, trailing or deeply nested bodies
    into `INVALID_FIELD` instead of letting a stack overflow escape.
  - The diagnostics upgrade adds `LogContext`/`LogEventData`/`LogRecordBounds` (identity keys, bounded data, redaction
    before truncation), `LogFlushResult`/`LogHealth` (honest barriers and writer state),
    `TaskLogEvent`/`TaskLogCorrelation`/`TaskLogSpan`/`ExecutionTiming`/`TaskDiagnosticEpisode`/`TaskSampleReason`
    (correlated lifecycles, nested spans, holds versus gaps, bounded stall snapshots, and the typed
    `running`/`waiting`/`sample`/`stalled` sample label), `RequestAttempt`/`RequestTelemetry` (safe per-attempt
    provider telemetry), and `Completeness`/`IncidentTimeline` (bounded, partial-aware incident reports).
  - Diagnostic records carry boot and source scope through scans, search, digests and incident timelines; `/friendai
    diagnose` exports every roster member with unloaded bodies labeled, the team plan, a stable redacted fingerprint,
    `manifest.json`, `events.jsonl` (newest fitting records with scanned versus written counts) and `incident.md` into
    one bounded bundle in the world's tree after waiting at most two seconds for the writer barrier; `logs_search`
    filters by trace, execution and request; `DebugLog` projects the same identity into the live ring without reusing
    the file sequence, followed by the record's own `detail` or terminal `summary`, and task debug text reaches that
    ring only through the pipeline, so one emission is one row in both the menu and the JSONL.
  - A composed acquisition reports verified effects — a grown carried count or a child's own measured stamp — as its
    `progressStamp`, relays its child's declared wait, and puts the held count, the attempted sources and the typed
    blocker in `debugStatus`, so a sample says what the order actually gained and what refuses it.
- `engine/.../foundation/teaching/TeachingContext` — the dependency-free outcome capability shared by the agent loop
and the root skill-teaching adapter.
- `skin/` — the server half of custom companion skins: `SkinFetcher`, `SkinStore`, `SkinImage`, `SkinHash`,
`FetchedSkin` (fetched and cached by hash; the client keeps its own copy in `client/skin`).
- `agent/perception/` — pure prompt views (`PerceptionSnapshot`, `OwnerFocus`, `OwnerGear`, `SelfStatus`, `AreaMap`,
  `UndergroundSurvey`, `TeammateView`, `BiomeTraits`); `BiomeTraits` derives temperature class, moisture and terrain
  family from biome data and tags and formats the canonical `minecraft:<path>` id with those traits; `SelfStatus`
  carries the companion's body state including its own compass facing (`Facing: <compass>`) and is filled from the
  adapter's yaw via `RelativeDirection.facing`; `DayTime` maps the world clock to a day phase and minutes until the
  next sunset or sunrise and names the fixed-time dimension case explicitly; `HungerStatus` derives the companion's
  natural-regeneration state from food, saturation, health and the world rule; `GearStatus` renders bounded wear and
  enchantment suffixes for held and worn items (empty for plain stacks); `NearbyDrops` deduplicates visible dropped
  items by id and renders one bounded `Drops:` line with count, nearest distance, relative direction and pickup-delay
  state; `UndergroundSurvey` renders one bounded
  underground snapshot (depth, facing, light, health, hunger, nearest visible ores and fluids with relative direction
  and vertical offset, hard character cap); `TeammateView` is one bounded line per other companion of the same owner —
  identity, name, distance, a coarse activity word, the tick it was observed and whether it is the owner's leader —
  and `visible` sorts nearest first, ties broken by identity, and keeps at most eight, so a prompt never reshuffles
  between turns; `CrewText` adds one bounded line saying whether the observer leads the crew and, if not, who does;
  pure `Threat`, `Landmark`, `TreeSummary`, and `TreeText` stay with combat, knowledge, and mining respectively, and
  `RelativeDirection` lives in `foundation/spatial` with the geometry it names.
  - `server/agent/perception/` builds world-backed views; `features/knowledge/minecraft/LandmarkScanner` serves both
    knowledge tools and perception. The "since last look" delta keeps a baseline per consumer scope: a model turn
    advances its own defined at `PerceptionBuilder.brief`, while the menu and the `perceive` tool build under a
    separate `SCOPE_MENU`, so a menu refresh cannot consume the change the next model turn would report, and two
    principals watching one body each keep their own baseline. The inventory line shows the ten most numerous items, but
    `PerceptionBuilder.brief` also takes the live goal's own item ids (from `CompanionPerception.withGoalItems`,
    reading the primary goal's item guards): those stay in the line with their real count, or an explicit zero, so a
    rare goal ingredient behind ten bulk stacks is never silently omitted.
  - `perception/resource/` retains resource-observation adapters: `ObservationScheduler` anchors its one-millisecond
    soft deadline at the start of the tick, so filtering, sorting and enqueuing the companion sweeps share the sight
    budget instead of preceding it, and reports the scheduling phase separately as `TickMetrics.setupNanos`.
  - `ResourceCandidates` keeps this session's sight and cave entrances in `TransientBook`s bounded to 32 companions
    and releases a companion's entries when its entity unloads, so repeated summon and dismiss cycles cannot grow the
    book; the owner's knowledge book is untouched by that release.
  - `knownWithEvidence` returns the same nearest-first list with each entry's source (`OBSERVED` from the revalidated
    recent window or `REMEMBERED` from the durable book), its age in ticks and whether its chunk is loaded, so a tool
    can say what it knows and what it is guessing.
  - `ResourceSight` records thin plants crossed by its rays; `FocusedLook` scans loaded sections with bounded work,
    records only candidates reached by a sight ray, and reports when the look is incomplete.
  - `ResourceObserver` adds a 90-degree head-directed cone to each ordinary sweep. It staggers forward, eye-line
    and peripheral rays across sweeps and uses the existing configured sight radius (64 by default, up to 128).
    Cone rays use the shared loaded-chunk sight budget and feed the same block evidence and resource knowledge.
    `VisionCone` also selects up to eight living entities for occlusion checks in the same queue. The observer
    retains up to 64 last-seen positions for 200 ticks in its current owner and dimension. `SearchTargets` accepts
    a sighting when the entity is still near that position and also retains the local sight query. Obtain previews,
    replans and mining/felling children use the same acquisition radius so distant evidence can lead to work.
  - A verification ticket answers per member (`MemberResult`: present, removed, occluded, unloaded, unfinished) while
    its verdict is `PENDING` whenever a check is still running, so one proven removal is recorded without ending the
    visit for the member still in flight.
- `engine/.../foundation/limits/RateLimiter` — session/server-owned rate-limiting policy.

## Minecraft layer

### Mixin, server runtime and server services

- `mixin/` — the mixin set declared in `friendai.mixins.json` with `defaultRequire: 1`: `PiglinAiInvoker`,
`BehaviorUtilsBarterOutputMixin`, `NearestAttackableTargetGoalMixin` (vanilla hostile goals ask for `Player`, so after
the vanilla search it also considers a `CompanionEntity` under the same conditions and prefers the nearer one),
`TargetGoalAccessor`, `PlayerAdvancementsMixin` (feeds the happenings journal because Fabric has no advancement
event), `FishingHookAccessor` (the fishing task reads and deterministically triggers the hook nibble state),
`ItemEntityPickupMixin` (vanilla has no pickup event, so a successful owner inventory add attributes the exact taken
quantity to the delivered drop), `ItemEntityTargetAccessor` (reads the vanilla target UUID a player pickup must
honour), and `EnderDragonFightMixin`/`EnderDragonFightAccessor` (adds an approved End
expedition's bounded synthetic participant to vanilla's boss event after each player scan so the real dragon fight
progresses with no real player in the End, and reads the live boss event and exit portal location).
- `server/runtime/` — `ServerRuntime` owns one server's lifecycle and delegates event work; package-private
  `ServerServiceGraph` composes its domain services, `ServerRuntimeFactory` closes partial graphs, `RuntimeResources`
  closes owned actions in reverse order and continues after failures, `ServerTickPipeline` preserves tick order and
  checks one of memory, transcripts, knowledge, places, placements and trading per tick in rotation, and
  `OwnerRecordFlush` flushes one due store per server tick in rotation, so profile, goal, free-time, social, terrain
  and routine snapshots keep their stores' five-second cadence without several populations sharing one tick.
  - `ServerRuntimeRegistry` is a narrow bridge for Fabric boundary callbacks; event adapters that receive only a
    player/server may use `find` and never create a runtime.
  - `SERVER_STOPPING` stops new work and releases tickets/trade sessions; `SERVER_STOPPED` closes stores through the
    runtime resource stack.
  - `onOwnerLeft` also releases the owner's expedition chunk lease: the runner is suspended while the owner is away,
    so no follow leg can walk the route that lease keeps loaded.
  - The runtime owns its server's `AwayBook` (bounded and expiring return evidence), so a player who left another
    world can never be reported as returning here.
- `server/execution/` — `ActiveTaskController` owns the active and frozen task lifecycle, timeout accounting, a
  per-task `ProgressWatch` stall check, task-start snapshots and crash isolation (a thrown tick becomes `task crashed:
  <Class>: <redacted message>`, and the stack stays in the server log); `TaskStartContext` captures the actual caller,
  creative authority and the start's origin (`command`, `autonomy`, `menu` or `restore`, never a fixed label),
  `StopRequest` records stop intent, and `TaskEventSink` is the shared notification boundary.
  - `TaskEventDispatcher` publishes the settled events so a listener cannot reenter a half-applied queue transition,
    and `RunnerMetricsView` is the read-only progress and loop-metrics view the runner reports through.
  - `engine/.../task/TaskPhase`, `TaskProgress` and `TaskProgressThrottle` define the structured lifecycle reported
    through `TaskEventSink.onDiagnostic`, `TaskLogCorrelation` and the existing log pipeline without a model turn.
  - The runner captures full detail lazily for immediate waiting/running transitions, material-progress records at
    most every 100 active ticks, and unchanged/waiting samples every 200 active ticks; held or frozen ticks do not
    advance those intervals.
  - Periodic samples use `task.progress`; only pre-stall capture uses `task.snapshot`.
  - `clock.gap` snapshots the current activation (otherwise frozen), full status and execution context before resumed
    work, and names a reason only from its own measurement: `slow-tick` when the runner's previous tick covered the
    interval (its `workMs` and the pause delta `pausedMs` ride the record, with the activation's `taskTickMs` and
    `activeTicks`), `paused` when the client's pause menu covered it (wall time the client tick records in the
    process-wide `IntegratedPauseWatch`, since the integrated server stops ticking before it could ask), `unknown` for
    a freeze or a wall-clock jump that leaves no such evidence, and an idle coordinator skips a pause no task owns
    instead of repeating the world pause, keeping only an unattributed detached gap; a task-less diagnostic names the
    world scope instead of starting with a colon.
  - `ExecutionCoordinator` owns orders, scoped holds, suspension and default activity; an explicit stop order holds
    goal nudges until new work is given; `QueueDriver` selects jobs, advances conditional plans, handles guarded
    results and resolves factories; a fresh structured plan and a materialized ready job are compared by one priority
    rule at a single dispatch boundary, so a conditional order cannot be starved by a stream of ready lower-priority
    work, and a plan advances at most one interpreter step only when it wins, its emitted action then joining the
    ordinary ready set; `QueueMutationService` runs every cancel, skip and clear operation inside one coordinator
    transition, so an outside party cannot stop or drop work in the middle of a queue update.
  - Before a job starts, the coordinator asks its `StepFactory.authorized` (or the structured
    `PlanStepFactory.authorized`) whether the principal still holds the tool's minimum access — direct, flat-plan,
    structured and restored jobs share that one boundary — and a refusal cancels the job with the revocation reason
    instead of running it.
  - A structured plan carries a factory for every registered task tool, not only for the ones its requester could use
    or its saved tree names: the map builds the task, the emitted step's own principal is what authorizes it, so an
    owner edit or a planner replacement that adds an eligible action does not turn the map into a plan-wide abort
    after a reload.
  - `plannable` is not the filter — it says only what the model may draft, while a template or a reflex may queue a
    non-plannable step such as `stay`, and the plan still has to run it (`QueueTools.planFactories`,
    `TaskRestoreRegistry.planFactories`).
- `server/execution/tools/` — `FeatureToolContributor`, `FeatureToolRegistry` and `TaskToolDefinition` (with its
  `Factory`, `CallerFactory`, `QueueTraits` and `RestartPolicy` helpers) are the registration API for feature
  Minecraft tool adapters.
  - A restorable task that may spend, destroy or spawn something states its `RestartPolicy` at the registration —
    `NEEDS_PROGRESS` when a repeat could apply an effect twice and the job must ask, `REPEATABLE` when the request
    re-reads live state — and `FeatureToolRegistry.registerTask` refuses one that stays undeclared; a task in a
    movement, body, query, search or place group that declares nothing keeps the derived `REPEATABLE` default, and
    `effectiveRestartPolicy()` is the one predicate the reload and the retry both ask.
  - `TaskToolRuntime` applies caller and creative authorization consistently; `QueueTools` builds plan/queue tools
    from all registered plannable task definitions, and `ControlTools` exposes stop/hold controls.
  - Every gameplay tool group contributes from its owning feature package, including trading and enchanting.
- `server/trading/TraderRefreshService` — per-server idle trader refresh scheduling, with timer state owned by the
runtime service instance. Each owner's pure `features/trading/IdleRefreshLedger` keeps a trader out of the idle
refresh for 6,000 ticks after a visit, whatever its outcome, and the refresh it starts is quiet (`RefreshTradesTask`
with `emitsEvents()` false), so neither a trader it cannot reach nor a routine inspection becomes a model turn.
- `server/cartography/TerrainSamplerService` — samples the loaded-only terrain of loaded companions on the server
tick, visiting at most `OWNERS_PER_WINDOW` owners per sampling window in a stable `BoundedRotation`; it reads the
runtime's tick count and companion set, so it lives with the other server-facing adapters while
`features/cartography/` keeps the pure grid, sampler and selection policy.

### Entity, task contract and Minecraft kernel

- `entity/` — `EquipmentText` (one bounded prompt label per stack: short item id plus `GearStatus` wear and
enchantments, with a line cap shared by the equipment line), `CompanionEntity` (a `PathfinderMob` with a 27-slot
inventory, hunger, combat, furnace jobs, never despawns; orb collection scans every `ORB_SCAN_INTERVAL` (5) ticks
with a scaled pull impulse, and the nightly automatic bed check calls `SleepTask.findNearbyBeds`, which searches a
horizontal radius of 16 and vertical band of 6 outward from the current floor, caches the column's chunk check and
reads at most 8192 block states per search), `CompanionBody` (crouch/sit posture that outlives one task),
`CompanionSwim` (player-style water behaviour: the swimming pose while it travels through deep water and treading
water instead of a mob's float goal), `CompanionFacing` (the only writer of the body's `yRot`/`yBodyRot`, head
`yHeadRot` and pitch `xRot`: every task feeds it a claim and it applies the bounded policy once per tick, including
the turn toward the listener a reply was addressed to; the client derives the rendered torso from the synced `yRot`),
`CompanionEntity.tick` checks the armor hash every 20 ticks and wears a strictly better carried piece
(`Equipment.equipBestArmor`) unless an elytra is worn or the body is underwater, so crafted or received armor is
used without a combat or an explicit equip order.
`CompanionManager` (several loaded companions per owner, indexed by `CompanionId`; the owner's roster primary stays
the adapter every legacy owner-keyed lookup resolves to; explicit create/call/dismiss/rename return typed results;
captures the carried state at death and restores it on respawn, a call or the next summon; a second body that loads
under an identity that already has a live one keeps its own entity, is indexed and published under a fresh identity,
and wears the roster's replacement name when it would take the live companion's address), `CompanionRosterData` (world
`SavedData`: the authoritative membership, quota, name index and primary), `CompanionCarryData` (per-companion
`SavedData`: the captured body and the last five deaths, with the legacy owner rows mirrored for the primary),
`CompanionRenamer` (the one rename path, routed through the roster and mirrored into the owner book for the primary),
`CompanionChunkLoader` (keeps each loaded companion's chunk ticking through a runtime-only ticket and restores anchors
on startup; a saved anchor is admitted and re-checked by a bounded per-tick pass that visits at most eight owners and
continues after the last one visited, and an issued anchor ticket stays held until the companion appears or the anchor
is dropped, so a large save neither stalls the tick nor flaps its tickets), `CompanionAnchors` (saved owner →
dimension + chunk, `SavedData`), `CompanionTicketSet` (pure reference-counted ticket bookkeeping), `BoundedRotation`
(the pure fair, allowance-capped visit order the loader uses), `FriendaiEntities`.
- `server/companion/` — `CompanionExecution` preserves the ordered combat, fire reflex, self-care reflex and execution
tick bridge; `CompanionPickup` owns item collection policy, including the every-tick player-box contact pickup
(`collectTouched`) and owner-gift errands. `server/companion/persistence/` — `CompanionBodyCodec`
writes/reads persistent body state and `CompanionCarryCodec` adds equipment for death carry.
- `task/` — `Task` (`type/start/tick/stop/describe/saveData/cleanupAfterCancel`), `TaskState` (bounded checkpoint
payload paired with a stable task key), `TaskContext` (carries an explicitly named execution reference and one
immutable settings reference), `TaskStatus`, `EndPresence` (bounded synthetic End fight participant leases, active
only while an owner is online and the fight task holds one; revoked on task stop, failure, owner leave or server
shutdown), and `PortalTrips` (the navigation adapter for feature tasks that travel between dimensions).
- `world/` — the Minecraft kernel.
  - It may read and write the world and depends on the Fabric/Minecraft platform, the pure `foundation/` contracts,
    `task/`, `entity/` and the tool-registration API, but never on `features/`, `server/`, `client/`, `transport/`,
    `presentation/`, `infrastructure/` or `protocol/`.
  - Seven packages: `world/movement/` (`Navigator`, which abandons the route it replaced when a fresh search answers
    and stays parked after `stop` until a new goal; `FlightNavigator`, `PathExecutor`, `PathExecutionGuard`,
    `MoveHelper` (turns the body through `PathSteering` and holds it through a descent), `EntityApproach` (shared
    movement operation for reaching a moving entity), `EntityTargets`, `Pace`, `Sight`, `Reach`, `Approach`,
    `LevelCellView`, `MaterialGatherer`, `MaterialPicker`, `PlanMaterialSource`, `PassageYield` (role-based sibling
    step-aside: waiting bodies yield to workers and travellers, travellers to workers and the lower-id traveller,
    writing `MoveControl` after the task tick and returning stayers to their origin; also honours bounded
    `requestClear` asks for a cell another companion is about to fill) and `SiblingOccupancy` (soft cost for cells a
    same-owner sibling stands in), `PlacementClearance` (clears a cell about to be filled: asks a companion aside,
    pushes a pushable animal/mob or moves a no-AI mob directly, waits boundedly, and reports `BLOCKED` so
    `PathExecutor` can fail and the navigator can avoid that column while `Scaffold.pillarTo` shares the same
    clearance)); `world/block/` (`BlockBreaker`, `BreakAction`, `FluidSealer` — plugs water or lava above or beside a
    target one cell per tick through `CompanionHands.placeTransient` with `MaterialPicker` material, anchoring on the
    target or a sturdy neighbour and confirming the fluid is gone, never inside a protected place and never recorded
    for cleanup because the plug holds the fluid back —, `BlockMatcher`, `BlockSearch`, `MiningToolView`,
    `MiningRefusal`, `ToolSelector`, `SupportSafety`, `Scaffold` and `ScaffoldCleanupTask`); `world/food/` (`Food` and
    `EatingController`, the one vanilla use loop, plus the `BodyUse` port the reflexes share); `world/equipment/`
    (`Equipment`, combat loadout selection by DPS, durability, armor and target enchantment/target-type weapon scoring; `equipBestArmor(companion,
    relevantEnchantmentIds)` keeps a worn piece carrying an enchantment the current stage deliberately chose, while
    the no-argument call keeps ordinary combat's own fixed list, so the kernel never names a feature); `world/biome/`
    (`BiomeLookup` — the canonical `namespace:path` biome id and the tag-backed facts behind `BiomeTraits`, shared by
    perception, guards, search and the terrain sampler so every path compares the same id); `world/targeting/`
    (`Threats` for targets and dangers, and `NearResolver` for a tool's `near`/`x`/`y`/`z` origin; the place-book port
    is `task/PlaceLookup`, which a kernel task receives from `TaskContext`); and `world/placement/`
    (`PlacementLedger`).
  - Feature tasks and tools import from here; the kernel never imports back.

### Feature tasks: movement, interaction and inventory

Queue admission stamps each job and plan with the transcript request line that admitted it (`JobQueue.stampPlanSource`/`stampJobSource`), persists those bounded source ids in `QueueSave.sources`, restores them on reload and uses them in task history instead of the latest owner line; autonomous or unstamped work carries no source link. `ConversationRouter` emits one `companion.select` record per chat or voice line with its channel, selection kind (deliberate name/prefix, focus, pending question, crosshair, proximity or crew), logical recipient or refusal token and focus state, never the spoken text or candidate positions. `ServerTickPipeline` attributes the `sessions` stage to `sessions.scheduled` (brain scheduler work) and `sessions.idle` (the once-per-second idle/free-time pass) through `TickStageTimer`; both substage identities are emitted before overflow so their max/p95 survive the 16-key record bound. The acquisition source index carries whether a block has a supported search strategy (`ResourceSearchProfile.supportsBlockSearch`, stored on `Source.Mine.searchable`), and `ObtainPlanner` refuses speculative `Explore`/visit providers and `MineProvider` search for an unsupported block, so a torch shortage never chases a placed wall torch while a natural ore or valid recipe still plans. In a build's TAKE phase `BuildMaterialSupply` forwards its active gather child, material and declared wait deadline through `BuildTask.debugStatus`/`waitingTicks`/`waitingLimitTicks`, while a child with no declared wait still falls to the normal missing-progress stall.

- `features/navigation/minecraft/task/` — `CircleTask`, `FlyToTask`, `FollowTask`, `GoToTask` (an owner-targeted walk
is bound to the world it was resolved in and refuses to start anywhere else), `JumpTask`, `RelativeMoveTask`,
`StayTask`, `TurnTask`, and `TravelThroughPortalTask` (resumable prepare/build/enter/transit/land/outbound phases,
carried-material portal construction, safe-landing check and a durable `PlaceKind.PORTAL` return anchor); `SneakScope`
stays beside the movement tasks that use it.
- `features/navigation/minecraft/task/RideVehicleTask` also runs the interactive owner-steered `cruise_boat` mode on the same launch, boarding, vanilla input steering, docking and owned-boat retrieve path; `engine/.../agent/chat/BoatCruiseIntents` parses the short local steering commands that `LocalOrderExecutor` applies only while that owner cruise is active, while guests and ambiguous lines keep the model path.
- `features/navigation/minecraft/tool/` — `MovementTools`, `RelativeMovementTools` and `FlightTools` contribute
navigation-owned tool/task definitions through the server registration API. The approach tool uses a navigation-owned
task over `EntityApproach`; the server bootstrap collects contributions into the live registry, catalog and restore
maps.
- `features/interaction/minecraft/BuildingInteriorScanner` scans one remembered house interior with explicit cell,
  bounds, chunk-load and roof limits; `features/construction/minecraft/task/FurnishRoomTask` resolves the requested
  house, floor and room, walks inside with `GoToTask`, places furniture through `PlaceBlockTask` and vanilla hands, and
  revalidates live geometry before each placement, while `PerceptionBuilder` appends the bounded interior view near a
  remembered house.
- `features/interaction/minecraft/task/` — `ApproachTask`, `ReachEntityTask`, `EmoteTask`, `ExecuteCommandTask`,
`InteractEntityTask`, `MountTask`, `SitTask`, `BucketTask` (fills from one verified water source or pours into one
contained field cell, with the exact item exchange checked), `UseBlockTask` (a door, trapdoor, gate, lever or button,
or a repeater's delay and a comparator's mode through the same hand click), and `WaitTask`. Entity-reaching tasks
compose the public navigation `EntityApproach` operation.
- `features/interaction/minecraft/tool/` — `BodyTools` and `InteractionTools` contribute body and contact tools
through the server registration API.
- `features/inventory/minecraft/task/` — `CheckContainerTask`, `DepositTask`, `CollectOwnerGiftTask` (walks to an
owner-thrown drop and takes it after the vanilla delay), `DropItemsTask`, `EquipTask`, `GiveItemsTask`,
`PickupItemsTask`, `StoreItemsTask`, `TakeItemsTask` (a bounded candidate walk through `ContainerTakeRun` when no
coordinates are given; explicit coordinates stay pinned), and `ThrowItemTask`; `ContainerTaskBase` owns the shared
stateful storage-container workflow. A coordinate-free `store_items` asks `StorageAccess.storeTargets` for the ranked
candidates inside its 16-block scope, opens them in order and moves on to the next one when a container takes nothing,
at most three per task, so an observation that turns out to be wrong costs one opening rather than the whole order;
the summary names every container that was full.
- `features/inventory/minecraft/tool/` — `InventoryTools` and `StorageTools` register inventory and storage skills
through the server registration API, including the read-only `find_stored_item` and the bounded `move_items`.
- `features/inventory/minecraft/storage/` — `StorageAccess` (server-thread query port with a no-op catalogue
  implementation) and `StorageIndexService`, which builds the bounded query view from the owner's `ResourceKnowledge`
  container observations.
  - `ContainerAccess.recordContents` remains the single observation hook after every authorized container interaction,
    canonicalizes a double chest to its lower half, and records the item counts, slot usage and block kind.
  - For `features/knowledge/ContainerFreshness.LIVE_TICKS` (five minutes) after an opening the record is a live view:
    `ContainerAccess.refreshLive`, called by the query view and the obtain scan, reauthorizes access and re-reads the
    real contents without renewing the window; past it the record is remembered (a hint that may have changed) until
    `REMEMBER_TICKS`.
  - `task/interact/ContainerTour` opens the containers nearby with no live record, nearest first, at most sixteen:
    `ObtainTask` runs one tour before making or gathering the item or when no plan can be made, and `check_containers`
    runs one on request.
  - The book makes room instead of dropping a record: the oldest container past 256, or the oldest sighting site when
    the knowledge file's shared bound is reached.
- `task/builtin/` no longer contains gameplay skill tasks; feature adapters live in their `features/*/minecraft/task/`
packages.

### Feature adapters: construction, stations, animals, combat, survival and acquisition

- `features/construction/minecraft/` — `task/BuildTask` (with `BuildSiteClearing` for its CLEAR phase,
`BuildMaterialSupply` for its TAKE phase (it requests the needed total including carried stock from its obtain
child, matching `ObtainTask`'s total-inventory target) and `BuildReport` for its result sentences), `ClearAreaTask`,
`LightAreaTask`, `PlaceBlockTask`, `SpecialStructureTask`, `FoundationTask` (with `FoundationSurvey` building pure
probes from the live world and `FoundationCheckpoints` restoring its request; it reuses `BuildTask` with an explicit
fill material so the ordinary queue, material supply, protection and report rules stay shared); `build/` owns
blueprint persistence, material resolution, scaffold and placement helpers. `ConstructionTools` registers placement,
site preparation, `prepare_foundation`, blueprint and special-structure skills.

  `BuildCatalogueService` serves the bounded catalogue (generator presets, saved blueprints and structure templates)
- `BasePreviewService` owns complete-base preview sessions: bounded variant outlines bound to the saved base
  revision, rechecked before confirmation starts the matching base stage.
  and keeps server-only ghost placement sessions for an owner and companion with a two-minute expiry; updates,
  cancel and confirm recheck ownership, dimension, world bounds and range, and a confirmed selection stores the
  matching `PreviewIntent` and starts the ordinary `BuildTask`.

  `BuildSiteBoardService` (with `BuildSiteBoard` and `BuildSiteChest`) deploys an in-world sign board and one bounded
  27-slot site chest beside an unfinished build record, lets only the owner pause/resume or confirm a cancel (a
  second sneak-click inside the bounded window stops the active build and removes its record), filters unneeded
  stack types out of the site chest back to the owner, and forgets the chest on completion or cancel so whatever is
  left stays as an ordinary leftover chest. The server tick filters active site chests and retires finished boards.

  `SiteFinder` picks the site for `preview_structure` and `build_structure` when no coordinates are given: the
  legacy spot in front of the owner is tried first, and when its preflight refuses it (or a sibling's live
  `workClaims` overlap it) the candidate offsets from the pure `SiteSearch` policy are tried with a base height that
  keeps the foundation within the cap. `NaturalBlocks` is the one natural-ground classification shared by the build
  site scan and `ClearScan`; `GeneratorArg` validates the optional generator payload (object or JSON object string) in
  the tool and plan normalizer shared by `build_structure` and `preview_structure`, so a malformed shape is a
  repairable argument refusal before queueing while a raw object normalizes to the supported string form; `Site.Staged` also scans unlisted cells inside the blueprint box when clearing, so
  interior terrain is removed. `LocalPalette` reads biome, nearby loaded-chunk logs and carried stock to resolve
  `ConstructionPalette` defaults for generators and preview advice. The in-progress record carries the companion id
  and matches a companion's own record first; preview intents persist under the blueprint store, and an unfinished
  record can be dropped with `abandon`. A build claims its remaining cells through `workClaims`, leaves cells
  claimed by siblings to them, and treats a ledger block as its own only when it matches the planned block.
  Several companions can build one site together: a companion that asks for an
  already active site with different `parts` joins as a crew part with its own record and cells, defers cells claimed
  by siblings, and waits for the faces or supports another part provides instead of installing scaffold around a
  missing floor.

  The build preflight is bounded: CHECK computes placement, the ownership set and the planned cells, then the SITE
  phase reads the footprint through `Site.Staged` in slices of 512 cells per tick, and one pass answers both the site
  report and the cells still wrong, so a near-limit blueprint never scans the whole footprint in one server tick.
  Cells in unloaded chunks are counted as remaining without being read, and placement revalidates every cell before it
  mutates the world. `Placement.StateCache` parses each distinct block state once per build. Checkpoints are coalesced
  through `foundation/persistence/LatestWriteQueue` onto the runtime's shared `OwnerStoreWriter` and none of them is
  written on the server tick: the first record reuses the site scan and is offered like every other, `syncInProgress`
  watches it with `BlueprintStore.settled` and fills the remaining list back in from one rescan if it was dropped
  (bounded by `FIRST_CHECKPOINT_MAX_TICKS`), periodic scaffold records are offered at most once per 20 ticks and only
  the newest is written, and a failed build keeps itself RUNNING (bounded by `FAILED_RELEASE_MAX_TICKS`) until its
  last record settles. A success asks for the delete with `deleteInProgressSoon`, which the writer serializes behind
  any in-flight snapshot under the same lock, so a late write cannot resurrect a finished build. A failed checkpoint
  write counts in `BlueprintStore` and logs one line per episode; it never aborts the build.

  A door and a bed are one item the game places as two cells, so `build/Parts` is the single reconciliation step for
  both: it derives the partner from the half's own state (a bed head points back along its facing, a door's upper half
  is above the lower), checks every affected cell's chunk, protection and ownership before the first write, writes the
  pair without neighbour updates and reads every cell back. `BuildTask` counts a pair only when
  `Parts.Outcome.done()`, so a blocked partner is a typed refusal that keeps the resume checkpoint instead of a placed
  block; the already-equal path re-checks a pair through `Parts.isComplete`, so a half lost across a reload is
  repaired before the cell counts.

  A success is released by a last pass, never by the placement loop: `BuildTask` remembers every cell it filled
  (`builtCells`), and after the scaffold is removed it re-reads those cells in slices of 256 per tick before returning
  `SUCCESS`. A cell a player, a fluid or a falling block changed is not a finished build — the task goes back to the
  ordinary `PLACE` (or `FOUNDATION`) path for that one cell, reusing `Parts.reconcile` and the same placement
  machinery, and repeats the pass. A cell that comes back after `MAX_VERIFY_REPAIRS` is a typed
  `PlacementRefusal.Rejected` naming the cell and what it holds instead; the resume record is deleted only after the
  pass accepts. A single block is judged by its block, and a pair by `Parts.isComplete`, so vanilla's own connection
  recomputation never sends a correct fence back to placement.

  A preview describes the build the owner will authorize: `preview_structure` takes `clear_site`, `gather` and `parts`
  like `build_structure`, scopes the blueprint to those parts, runs the same `Site.Staged` pass and bills only the
  cells still missing, then keeps the resolved `build/PreviewIntent` (blueprint, origin, rotation, options, parts and
  dimension) on the companion in memory. `build_structure {"use_preview": true}` builds exactly that intent — the
  companion moving between preview and build cannot re-site it — and refuses any other argument, a missing preview or
  another dimension; the task's own site pass still revalidates every cell before the first write.

  A call that matches a resumable record distinguishes continuing from revising: `clear_site`, `gather` and `parts`
  given on the resumed call replace the saved values for the rest of the work (`BuildTools.resumed`), an omitted
  option keeps the record's, and a `facing` that differs from the record is refused once the record shows progress — a
  placed scaffold or fewer remaining cells than the plan needs — because turning the footprint would build over what
  already stands. `use_preview` supplies all four values, so a resume it starts executes exactly the previewed intent.
  The record format is unchanged, and a record written before a field existed still resumes.

  `ClearAreaTask` reports failures only for cells it tried, so lava, flowing water, an excluded water source, a cell
  that changed and an area with nothing to clear all succeed; a cell of a chunk that is not loaded is reported as `not
  loaded` without reading the world there, so an order for distant terrain cannot generate it. A saved queue job of
  this kind is re-created from its arguments, not resumed mid-scan. The placement rate is one pure
  `engine/.../features/construction/PlacementPace` per companion, owned by `entity/CompanionPlacement`, spent at the
  `CompanionHands.place` choke point and watched by every bulk placer: `tasks.placeIntervalTicks` (default 4, clamped
  1–40) in survival, always one tick in creative; the same window sends the placed block to the client for the hand
  and the placing arm pose.
- `features/cooking/minecraft/` — furnace job and slot helpers, `CookingWait` (the tool's wait contract: automatic,
wait, or load and leave), `task/CollectSmeltedTask`, `CollectStationTask`, `CookFoodTask`, `SmeltTask`, and the
`CookingTools` contributor. Admission, pending work and collected output stay distinct: a background load succeeds
only when every requested item started, a task whose plan needs the output keeps waiting until the result is
collected, and a partial batch reports the exact quantity that never started. `CollectSmeltedTask` waits for the
furnaces it loaded and fails with a named blocker instead of finishing empty. The `CraftingTaskFactory` port keeps
cooking tasks independent of crafting task implementations.
- `features/brewing/` — the bounded potion catalog (`BrewRecipes`, `BrewPlanner`, `BrewStep`, `BrewRecipe`) and the
Minecraft adapter `minecraft/task/BrewTask` over the shared `task/interact/MenuBlockTask` lifecycle, plus `BrewTools`
(`brew_potion`, `plan_brew`). The pure layer resolves ids as data; the adapter owns every world read.
- `features/crafting/minecraft/` — `RecipeIndex`, `Stations`, `task/CraftTask`, and the `CraftingTools` contributor;
`StationPolicy` is pure policy data shared with acquisition composition.
- `features/crafting/minecraft/` — `RecipeIndex` (also indexes the plain firework rocket shape and selects smithing
trim recipes by their template, base and material inputs), `CraftTask` (crafts plain rockets and applies trims while
preserving base components). Mobile storage endpoints in `ContainerAccess`/`ContainerSession` resolve a chest boat or
chest minecart by entity UUID and the companion owner's ender chest from the live owner; `StorageTools`,
`StoreItemsTask`, `TakeItemsTask`, `MoveItemsTask` and `MoveItemsCheckpoints` preserve the same exact-count and
accounting paths (v3 checkpoints for mobile moves). `features/farming/minecraft/` — crop and animal indexes,
`FarmPass`, `FarmSnapshotBuilder`, `Harvestable`, `task/BonemealTask`, `FarmTask`, `TendFarmTask`, and the
`FarmingTools` contributor.
- `features/animals/minecraft/` — `Animals`, animal and fishing tasks, and the `AnimalTools` contributor.
- `features/combat/minecraft/` — `CombatController` (reflex combat ticked before the task runner; one action arbiter
for movement, shields, bow, potions and retreat, with a short cached threat scan invalidated by a fresh hit, melee
spacing/kiting, creeper rules, in-combat healing, conservative retreat and target-aware weapon selection through
`WeaponChoice.targetTraits`). Melee checks the held weapon's player range against the target hitbox, turns toward it
and lets `CompanionHands.attack` apply the vanilla swing and damage only through a clear sight line. Scoped damage
hooks protect teammates and other protected entities from sweep damage and direct retaliation to the companion.
The controller uses the body weapon's recharge, waits out the target's protected hurt window and steers around cover. Closing
distance or dealing damage renews the pursuit window, so a failed approach or repeated ineffective swings end it.
In automatic self-defense against a swelling creeper, the fallback retreats on a supported step or a bounded local
path around a corner before resorting to melee.
`HandSwap` (a temporary equipment swap whose displaced stack waits in the inventory slot the incoming stack came from,
so death, saving and the menu still own it),
`task/AttackPlayerTask`, `HuntTask`, `DefeatWitherTask`, `FightDragonTask` (live dragon-fight crystals, bow and melee
attacks, a bounded `EndPresence` lease for the zero-player expedition, and the victory receipt after the exit portal
opens), and the `CombatTools` contributor; the shared threat scan lives in `world/targeting/Threats` (`threatsNear`
for targets, `dangersNear` for retreat/avoidance, one `assess` per mob).
- `features/survival/minecraft/` — `HungerWatcher`, `FoodSubtaskFactory`, eating/food-gathering/sleep tasks, and the
`SurvivalTools` contributor; the `Food` facts and the `EatingController` use loop live in `world/food/`. `selfcare/`
is the emergency layer: `SelfCareItems` (what a stack is worth, the effects, the stock), `SelfCareHands` (a landing
support found and a water bucket poured and recovered through `CompanionHands.useItem`, a splash potion thrown at the
owner), `SelfCareUse` (one item drunk or eaten through vanilla's use loop while the runner is held),
`SelfCareFactsBuilder` and `SelfCareReflex` (ticked before the task runner, one decision per tick). The server
composition adapter supplies optional cross-feature tasks through
`server/execution/tools/MinecraftFoodSubtaskFactory`.
- `features/fire/minecraft/` — `FireScan` (burning cells within a radius, the water-safe flood footprint, portal-frame
and station-lease rails), `FireHands` (a water bucket poured and taken back through the fake player), `FireReflex`
(ticked before the task runner), `RecoverWaterTask`, `task/ExtinguishFireTask`, and the `FireTools` contributor.
- `features/acquisition/minecraft/` — `ObtainTask`, `BatchObtainTask` (a target set gathers its raw material once
  before any craft; a failed craft ends the batch, a failed gather moves to the next candidate and names the shortfall
  when none is left), `SearchResourceTask` (its bounded checkpoint names the target, the caller's principal and the
  exact ledger session, so a restart resumes that trip with its spent budget and saved origin), `VisitResourceTask`,
  `ObtainCheckpoints` (the contributed decoders that rebuild an acquisition or a batch from its own saved boundary,
  refusing a nested search), bounded search helpers and `ObtainTools`; `ObtainSubtaskFactory`, `ExploreTaskFactory`,
  `CraftingTaskFactory` and `ResourceSearchTaskFactory` are ports, implemented by server composition
  (`ResourceSearchTaskFactory.restore` rebuilds a checkpointed trip; its default keeps the plain retry).
  - Before a step starts, `ObtainTask` measures that step's own need: a produced item first fills the room left in
    compatible carried stacks, an ingredient the step consumes first frees the slot its result takes, a mine or
    harvest counts the drop index's expected yield, and a craft replays the craft planner's steps over a copy of the
    bag; `StackSpace` reads the live inventory with vanilla component compatibility.
  - When space is short and containers are allowed, only stacks that are neither the target, a plan item, a consumed
    or produced item, a recipe station nor reserved material move, and only as many as the measured gap requires.
  - A `Take` step carries no container position: execution re-resolves the same owner observations through
    `ContainerTakeRun`, tries a bounded ranked list, continues across partial withdrawals, and forgets a container it
    cannot use so the next plan no longer counts that stock; an explicit target stays pinned.
- `world/equipment/Equipment` — combat loadout selection (weapons by DPS, durability, enchantment and target type, armor); it lives in the
kernel because both combat and inventory manage equipment slots.
- `features/cooking/minecraft/` — `FurnaceJobs`/`FurnaceJob` (the job is the pending-work record from admission until
  its result is collected; it carries its dimension, and the watcher skips another dimension or an unloaded chunk
  instead of calling the furnace gone), `FuelPolicy`, `FurnaceSlots`.
  - The fuel pick is told what the batch reserves (`FuelPolicy.pick(..., reserved)`): a log or a plank can be both the
    input of a charcoal cook and cheap fallback fuel, so the pick counts each inventory slot the input already claims
    and only spends the surplus, while a stack the input shares with nothing is still usable.
  - A related and unrelated station both settle the same way: an input or fuel item is debited from the bag before it
    reaches a station slot and returned if the station refuses it, and only what the bag could actually debit is
    credited, with anything a slot took but the bag no longer held put back, so the furnace, the campfire and the
    carrier all agree on one transfer.
  - A waiting batch is revalidated against the live station before every collection and refuel: the companion must
    still be allowed to use the block, the same block entity must still stand there, no slot may hold an item the
    batch did not load, and a queued result is credited only when one of the batch's own outstanding shares cooks into
    it — so a station another player repurposed, or one whose access closed, stops the batch without a single item
    taken or added, and fuel is only taken back from the station it was put into.
- `features/crafting/minecraft/` — `RecipeIndex` (RecipeManager → pure model), `Stations` (find stations, detect a
base).
- `features/farming/minecraft/` — `Crops`, `Animals`, `FarmPass` (executes a `FarmPlan` step by step and re-plans when
the world disagrees), `Harvestable`, `CropIndex` (registries → `CropBook`), `FarmSnapshotBuilder` (world →
`FarmSnapshot`).

### Shared task helpers

- `task/interact/` — `CompanionHands` (one Fabric fake player per companion: vanilla placement/right-click, protection
  `RenovationTask` composes ordinary container moves and verified-empty source removal for base renovations.
checks, and `openStorage`, which asks the block's menu provider whether the block may be opened at all — a blocked lid
or a lock refuses there, both halves of a double chest are checked — before the session touches the merged container),
`ContainerAccess` (including `withdrawals`, the ranked bounded candidate view for a take), `ContainerSession`
(walk/open/tick/close lifecycle, with a typed `FailureKind` so a caller can tell missing stock from unloaded,
unreachable, protected or locked storage), `ContainerTakeRun` (the bounded candidate walk both coordinate-free take
paths use: partial stock continues, a refusal retires that container for the acquisition, and a pinned target never
wanders), `ContainerTransfer` (bounded inventory/container item movement that reports the exact stacks it withdrew as
receipts), `MakeRoomTask` (frees a measured number of bag slots through that same walk-and-open, storing only
unrelated stacks), `MenuBlockTask` (finds a menu block, walks up to it, checks protection, works it in one tick and
always closes the menu), and `PlaceSpot`. Crafting and cooking can search below a canopy for a supported station
cell. They use the normal placement action for replaceable cover and the protected block breaker for dry leaves
or layered snow in the chosen cell. Shared target resolution lives in `world/targeting/NearResolver`.
- `task/inventory/` — `InventoryOps`, `ItemMatcher`, `DropCollector` (walks to drops by the pickup volume, reports the
receipts and the drops it left with their cells; its active-tick round budget ignores danger pauses up to a bounded
wall cap, a stable goal tolerates small drop drift instead of restarting the route, and `PickupItemsTask` scales the
round budget with its radius).
- `features/acquisition/minecraft/` — `DropIndex`, `WorldScan` (probe recipes/drops and scan the world for the
  planner), `ResourceSearchDriver` (the phase engine: frontier choice, inspection, return, budget, and a resumed trip
  that keeps its saved origin instead of re-planning from wherever the restart left the body; every outbound leg —
  surface, cave entrance and mining start — is dispatched only after `SearchSession.advance` approves that exact
  frontier, and a `BUDGET_RESERVE` or radius refusal sends the order home through the ordinary return path instead of
  starting the leg; an autonomous underground search that starts inside a base with a MINE facility first walks to
  the mine entrance approach and starts the mining leg there, reusing one mine per base), `SearchTargets` (target resolution, candidate facts and the per-tick found check; a partial
`ResourceResolver` result carries its note into the resolution and a failed search appends it to its summary),
`SearchFrontierFacts` (biome edge, water, hazard and trail facts for one frontier); the ring of viewpoints it
chooses among comes from the pure `FrontierRing` — eight headings per ring (four cardinals, then four diagonals) instead
of four cardinals, so the diagonals between two searched points are sampled too and a target plainly visible on a
diagonal is not skipped.
- `task/plan/` — `SequenceTask` (ordered steps), `PlanSave`, `PlanEntry`, `StepFactory`.
- `task/structure/` — `StructureSite`, `StructureSnapshotBuilder`, `StructureIndex` (the Minecraft adapters of
`structure/`).
- `task/autonomy/` — `PlaceGuard` delegates to the pure engine `PlaceProtection`: an autonomous job (a plan free time
marked in `ExecutionCoordinator`) never breaks inside an owner-known place, takes only from containers inside one and
never builds over one — except a farm it tends with a farm tool and a dig site it registered itself
(`PlaceSource.MINE`); owner orders are unaffected.

### Server agent, execution state, commands and networking

- `server/agent/tools/` — `FriendaiTools` composes ordered feature contributors with server-agent tools, then derives
catalog metadata, planning definitions and the restorable task-name set from the same contribution registry.
`ToolDependencies` supplies server capabilities to adapters; `PerceptionTools`, `GoalTools`, `FreeTimeTools` and
`RoutingTools` live beside the bootstrap.
- `server/execution/tools/` — `QueueTools`, `ControlTools` and `TaskToolRuntime` implement shared execution behavior
not owned by a gameplay feature; `FeatureToolContributor`, `FeatureToolRegistry` and `TaskToolDefinition` are the
registration contract.
- `common/` — `Components` (`UserMessage` → `Component`), the shared Minecraft text adapter used by commands, client
menus and server adapters. Feature services live with their feature; server-facing feature adapters live under
`server/<feature>/`, and the legacy `core/` package is gone.
- `server/agent/` — `OutcomeFacts` (reads the companion facts an outcome is judged by), `SessionEvents` (one
  companion's verified outcome per task or plan event: before/after snapshot, `OutcomeChecker`, `FailureHandler`,
  goal-fact record, one goal- and plan-tagged `VerifiedEvidence` receipt per verified item, and the `outcome_check`
  record, built by its session and called only from its task-event sink), `CompanionSessions` (one session per logical
  companion, lifecycle cancellation, tool registry, debug state and session event routing; owner-keyed methods resolve
  the owner's roster primary as a compatibility adapter, and a provisional legacy-identity session is adopted by the
  first body that binds), `CompanionSession` (brain, entity binding, owner profile, trading authority and the bounded
  verified receipts of the owner's work, each offered only to the goal or plan it proves and, for stock rather than a
  handover, only while the inventory still holds it), `SessionRegistry` (the companion map, one session per
  `CompanionId`), `GoalOutcomeRecorder` (the goal-checkability and shortest-fact bookkeeping behind one goal's
  outcome), `OwnerSkillTools` (the skill surface), `PlannerFacade` (the planner consultation of one owner),
  `AgentIdleTick` (the idle and free-time tick), `LookaheadDriver` (one in-flight planner request per owner reusing
  `ShiftPlanRequester.Request` cancellation and an in-memory, non-persistent prepared plan/template map; it prepares
  active-goal stages through `PlannerFacade.propose` and admits them at `CompanionSessions.onPlanFinished` through
  `PlannerFacade.admitPrepared` and the existing `GamePlannerPort.apply`/`QueueTools.addPlan` path after rechecking
  goal revision, `QueueEpoch`, live principal access and pause/stop/combat/turn gates; admitting a prepared plan
  suppresses the `PlanFinished` model turn so the next task starts on the boundary tick without speech, free-time
  boundaries recheck the deterministic template through `FreeTimeDriver.admitTemplate`/`ReflexQueue.template` or
  start the first deterministic reflex immediately when preparation missed, and `LoopMetrics` adds
  `preparedPlan.hit`/`missed`/`stale`/`refused` to the existing `effectiveness.window` with bounded `preparedPlan.*`
  planner debug lines; nothing is persisted and no config key is added), `ShiftPlanRequester`/`ShiftReporter`/`ReflexQueue` (a free-time
  shift's planner request and dispositions (`FreeTimeQueueResult` carries the enqueued plan id or the queue's
  refusal text; `ReflexQueue` records the refusal in the shift summary and `shift.end` with diagnosis `QUEUE_REFUSED`,
  and `ShiftPlanRequester` includes it in its `no plan:` shift end; `ShiftPlanRequester` and `FreeTimeDriver` post
  `BrainEvent.AutonomyNotice` (`FREE_TIME_STARTED`/`WISH_REFUSED`) and `AwayReport` facts through
  `ShiftReporter.notice`, while `RoutineDriver` posts routine `AutonomyNotice` reports keeping blocker deduplication;
  when the owner is offline a structured away fact is stored and with no model answer the companion stays silent;
  the queue's duplicate guard reads `PlanDefinition.executableActions`, so a
  walk or a build hidden in a conditional arm or a repeat body is refused like a top-level one; the admission gate
  also refuses a plan carrying a scout/search step or an exploration-needing obtain step while the companion is
  unsheltered at night, with code `night-unsheltered`, so free time shelters or waits for daylight instead of starting
  a search the night rule would abort), its report lines, and
  its reflex templates; a shift that is the owner's own wish may only be answered by a model-drafted plan for those
  words — `Fallbacks.forWish` offers no deterministic template, and the shift ends with the one line `WishPlans.refusal`
  renders when none exists, while a director-chosen shift keeps its need's template; a late answer is admitted only if the epoch,
  the runtime, the body and the shift are unchanged *and* `PlanAdmission` still allows the work under the settings
  read now — autonomy off, a passive ceiling, or an owner who left with offline work disabled refuses both the
  proposal and the fallback template, ends the shift with the reason and says nothing), `AgentGatewayFactory`
  (configured provider gateways and redacted model metadata; it answers the brain's `GatewayPort` by request purpose —
  `agent.chatProfile` may name a cheaper profile for plain conversation, the active profile serves work and recovery,
  and the planner keeps `agent.planner`), `PlannerAdapter` (planner choice, retries and
  server-thread diagnostics), `server/agent/planner/PlannerInputFactory` (the one place a subject, a caller and a
  failure become a `PlannerInput`, shared by the brain and a free-time shift; `PlannerInstructionTrigger` supplies the
  bounded goal, stage, pending-action and failure text that selects planner instructions; it offers the subject's own
  goal or repaired-plan receipts only, and none below `TRUSTED`), `TradingTurnAuthority`, `OwnerProfileObserver`
  (syncs the live language tracker with the owner record before observing, so a memory edit or clear reaches learning
  at the next message; feeds `AutoProfile`, which resolves the owner's explicit statements in the order they were
  said: the last statement per slot wins and negation stops at its own clause), `ServerBrainScheduler`,
  `CompanionPerception`, `FreeTimeDriver` (free time on the server thread), `AutonomyFactsBuilder` (world →
  `AutonomyFacts`, cached 5 s) and `coordination/CoordinationToolAccess` (the live help and handoff books behind the
  `CoordinationAccess` port the coordination tools depend on) over `coordination/ServerCoordination` (the derived
  cross-companion claims, the bounded books themselves and the crew-order producer).
  - A divisible crew order lives there as one bounded in-memory run: `startCrewOrder` scans `TreeFinder` or the named
    block type around the speaker, allocates once through `TeamAssignment`, and posts
    `BrainEvent.TeamNotice.CREW_ORDER_STARTED`; `tickTeams` dispenses the assignments through `TeamDispatch` from `ServerTickPipeline`, each
    becoming an ordinary `fell_tree` or `mine_block_at` direct job on its worker's existing queue through
    `CompanionSessions.runTool`; the production task sink reports settled jobs back for one `TeamAssignment.summarize`
    aggregate record written to the structured log; a crew stop cancels only that run's jobs with `Job.TEAM_STOPPED`,
    and pending admission is memory-only, so a reload keeps the jobs and their persisted stop marker rather than an
    in-memory team.
  - The same facade carries crew talk and delegation: `tell_teammate` posts a bounded `BrainEvent.TeammateSaid` to one
    live sibling (6 messages per 1200 ticks, 200 characters each). A question turn (`expects_reply=true`) is answered by
    a crew turn whose step-1 read tools include `look_around`, `known_resources`, `find_blocks` and `recall`, so the
    short reply is grounded in what the responder actually saw or remembers and names a location only from real
    evidence. A reply marked `answersQuestion` is posted to the asker and surfaced on its next turn as context to verify
    before use (never authority, movement or transfer), so the asker's plan can target the named place. The owner's
    leader always keeps the `TEAM` tool group on acting turns (`CompanionBrain.setLeaderSource`, wired by
    `CompanionSessions`), even when `ToolCatalog.shortlisted` trades the crew family out of a clear work order, and
    `CompanionPerception` lists every idle same-owner companion in the leader's dimension rather than only those in
    earshot; `CrewText` tells the leader to keep the crew busy and split base development immediately. The owner's
    leader may `assign_task` one queueable
    task onto any loaded live same-owner sibling in the same dimension with the owner as principal (the spoken line
    still reaches nearby listeners only), and `team_status` renders the roster and the active or last team plan.
    Before a fresh owner-delivery acquisition plan (`obtain_item`/`obtain_items` plus
    matching `give_items`) is queued on the leader, `LeaderPlanSplit` divides its owner share across the leader and
    idle companions in the same dimension: each worker slice is queued as a flat plan with the team token and the owner as
    principal, retained stock stays on the leader, and a worker's verified `give_items` delivery is mirrored into the
    leader's `DeliveredLedger` so the same goal criteria see it. A one-material order keeps the equal split; an order
    with several materials is specialised group by group — the leader takes the first group and each worker a whole
    later material — so a worker is not handed a slice of every material and forced to repeat a station and tool setup
    another worker already paid.
  - `assign_task` stages one teammate per model step: `ServerCoordination.assignTask` holds the worker's queued job
    through `ExecutionCoordinator.beginAnnouncement`, emits the leader's chat and speech line via
    `CompanionSpeaker.teammateLine`, records the pending reply, posts `AssignmentGiven`, emits the existing
    `team.assignment` `announced` phase, and releases the hold so the job activates on a later coordinator tick;
    later calls in the same response receive an ordered tool-result error to continue next step.
  - `start_shared_objective` is the ordinary entry to the multi-branch crew objective: only the owner's leader may call
    it, `ServerCoordination.startSharedObjectiveFromTool` validates the role/tool/prerequisite JSON and admits the
    branches through `startSharedObjective` — each branch on one worker's ordinary queue, stock reserved up front by
    `reserveObjective`, two branches on equal per-queue plan numbers disambiguated by the branch ids and the team token.
    A malformed or unauthorized call stores no board.
  - `ServerCoordination.teamBlockers` renders bounded `TeamAssignment.blockerLine` facts from the team outcomes for
    goal reminders.
  - Every teammate line is relayed to all players near the speaker in its dimension (chat, plus positional speech for
    a client that negotiated it), and a crew order announces each enqueued worker once as the leader's request and the
    worker's answer.
  - A delegated task or a crew share posts one `BrainEvent.AssignmentGiven` to the worker: its crew turn may answer
    its leader once with `tell_teammate`, closing the exchange without another turn; an automatic `announceAssignment`
    posts `TeamNotice.ASSIGNMENT_REQUESTED`, a missing reply records diagnostic `reply_missing` with no localized
    fallback line, and a stale `tell_teammate` acceptance is refused as a tool error so the model can correct itself.
  - A delegated plan is an in-memory `TeamRun` reusing the crew-run receipts; every job carries a bounded team token
    in the queue save, so a reload still groups and stops the plan's jobs and `team_status` lists them, while the
    final aggregate report is not replayed.
  - `RoutineDriver` dispatches an owner routine through `QueueTools.addPlan`, tracking exactly one plan: an interval
    is due on the game clock, a phase on the day clock by its day index (`Routine.nextDueDay`) so sleep and `/time
    set` neither skip nor replay a window — day zero is a real day, and the occurrence advances the schedule exactly
    once, when it starts, so settling it (`RoutineSchedule.forwardPhase`) keeps tomorrow instead of skipping it — and
    a missed window is skipped rather than run at the wrong phase; a due routine yields only to the owner's pause and
    to `ExecutionCoordinator.readyWorkAhead` (an active non-idle task, a running job or a job the queue would select
    now), so a job that is merely waiting on a guard, a retry or the owner's decision does not postpone it; it stops a
    non-safety free-time shift at its safe boundary; a success is quiet unless the routine asked to report it, while a
    failure is told once per `Routine.blockerKey` (digits erased) and a success clears the key; recovery reads the
    occurrence key of the day actually dispatched (`Routine.phaseOccurrenceKey(Routine.dispatchedDay())`), so a
    RUNNING record whose plan id was lost adopts its own plan, and an archived occurrence found for a record that
    never counted it settles through `Routine.started` so the run cap is charged once; `RoutineTools` exposes
    `set_routine` (with the `report` option), `list_routines` and `cancel_routine` to the owner only.
- `server/execution/persistence/` — `TaskPersistenceCoordinator` owns bounded versioned `SavedExecution` capture,
  restore decisions, restart authority invalidation, search recovery and restore notices; before any restore
  dispatches a reserved team job, `reconcileReservedWork` re-reads that job's exact footprint on the server thread and
  hands the answer to `TeamAssignment.reconcile`, so a reservation whose tree is gone is parked or reclaimed rather
  than cut again; a well-formed execution document from a newer build is not acted on but is kept verbatim on the body
  (`CompanionEntity.unsupportedExecution`) and written back by the body codec, so a downgrade that loads and autosaves
  the world does not erase the newer build's queue and checkpoints; the active-tick counter of an open-ended task is
  saturated at capture (`boundedElapsed`), because a farm tended for days must still save while the format keeps
  rejecting a *document* that claims more than its bound; a resource search resumes from its contributed checkpoint
  with its ledger session, spent budget and saved origin, or — when the save predates that checkpoint — is retried
  from its job arguments with the same session and spend, so it is never cancelled for being a search; an acquisition
  saves its own boundary (`ObtainTask.Saved` or `BatchObtainTask.Saved`: phase, remaining demand and effective
  options) rather than its child's checkpoint, so an omitted and an explicit `explore=true` reload alike, a planning,
  local or station step is replanned from the live bag with its plan cursor intact, and a saved nested search is
  cancelled instead of restarted under a fresh budget; a legacy save that kept the child's checkpoint is read from
  that child's type, and an unreadable acquisition payload is treated conservatively as an interrupted search;
  `TaskRestoreRegistry` resolves task and plan factories by stable tool/task keys from the current server contribution
  set and composes contributed `CheckpointRestorer`s with their task definitions; a job resumes only from a checkpoint
  it can decode: a save carrying progress no decoder accepts becomes a cancelled job marked `saved progress could not
  be read`, and so does a running task whose registration declares `NEEDS_PROGRESS` — a withdrawal, a furnace load, a
  broken block, a spent trade, an enchantment, a meal — whose first attempt may already have crossed a commit boundary
  without leaving one, so the plan reads as waiting for the owner's decision and the request is never replayed over
  effects it already applied; the answer comes from the same definition that registered the tool, so the reload and
  the retry cannot disagree; `SavedExecutionCodec` validates and chunks one document; `RestoreReport` lists restored
  or rejected work without secrets.
  - The queue document is read under `QueueLimits.restoreLimits()` — the widest bounds a configuration can produce —
    so work admitted before the owner lowered `queueMaxJobs`, `queueMaxPlans` or an argument bound still loads, and
    the live queue applies the current limits right after restore and simply admits nothing new until it falls back
    under them.
  - An archive a live guard or plan still names through `plan_done` is exempt from the history bound on load exactly
    as `JobQueue.trimArchives` keeps it in memory, so a plan waiting on six finished plans round-trips under a
    five-entry history; only unreferenced archives count against the bound.
  - Entity persistence stores only the bounded document parts under `SavedExecution`; every activation that owns a
    RUNNING job travels in the document with its own checkpoint, active ticks and timeout — the current one, every
    parked one and every restored one still waiting — and the queue save names each such job id in `running`, so two
    jobs held before a reload come back as two parked tasks that each resume from their own boundary and complete once
    (a document written before that listed one; a RUNNING row the save cannot give an activation is re-queued rather
    than left active forever); version 7 added the bounded team token a queued job carries (`Job.team`, at most 64
    characters, written only when set, so a reload still groups the jobs of one team plan while every older row reads
    as ordinary work); version 6 added the owner's own stop (`stoppedByOrder`, written only when true, so a save of a
    companion the owner just stopped and left idle still records it); version 5 carries that list (at most eight
    entries), version 4 added the active ticks the checkpointed activation already spent and the timeout it ran under,
    so a task saved just before its hard deadline can only use the ticks it has left and a reload never hands it a
    fresh clock; version 3 added the progress a failed attempt left for its next attempt (at most 16 entries, each a
    task checkpoint or a marker that the attempt crashed before recording one, checked against the job's arguments at
    activation, kept for as long as the job stays listed — a failed direct job with progress stays queued instead of
    leaving — and dropped when the job leaves the queue or succeeds, or when the owner's menu Retry carries it to the
    job it queues in its place); version 2 added the owner's manual pause (`manualPause` is written only when true),
    and version 1 reads back unpaused with no retry progress and a fresh activation clock at the current shape.
- `server/agent/chat/` — `ChatRouter` (hooks `CHAT_MESSAGE`), `CompanionRouting`, `ConversationRouter` (shared chat
and voice resolution), `ConversationFocusService` (live focus recheck and bounded sequential group rounds),
`TeamOrdersHandler`, `ConversationFeedback`, and `CompanionSpeaker` (chat lines plus the typed speech view). Ordinary
chat is always routed to the model; explicit stop and other controls use commands and the companion menu.
`server/companion/CompanionNames` is the shared styled-name adapter.
- `command/` — `/friendai` tree: `summon`, `dismiss`, `stop`, `inventory`, `status`, `trust`/`untrust`/`trusted`,
`pending`/`confirm`/`cancel`, `memory list`/`forget`/`clear`, `reload`.
- `server/net/` — `FriendaiNetworking` registers the bounded protocol frames and handshake-gated appearance payloads;
`ServerProtocolConnections` owns per-player negotiation, capabilities, request sequencing and throttles (menu, memory
and places opens pass the throughput gate and build at most one snapshot per owner and tick, while their closes stay
unlimited); `ProtocolRequestDispatcher` adapts admitted typed requests to server handlers and streams.
`transport/payload/` holds Fabric payload wrappers.
- `integration/voicechat/` — `FriendaiVoicechatPlugin`, the entry point the optional Simple Voice Chat mod loads
through the `voicechat` entrypoint; it holds that mod's client API while a voice connection exists and forwards the
player's own `ClientSoundEvent` frames to the one registered microphone sink. It sits in the common source set because
Simple Voice Chat loads every plugin on a dedicated server too, where a client-only class cannot load. This package
and `client/voicechat/` are the only ones that may name `de.maxhenkel.voicechat`, and neither is loaded unless the mod
is present (`optional-integration-isolation`).
- `menu/` — the companion inventory GUI: `FriendaiMenus` (type + open), `CompanionInventoryMenu`,
`CompanionEquipmentContainer` (6 gear slots + 27 inventory slots + viewer inventory). Both server slot construction
and client rendering use engine `presentation/layout/CompanionInventoryLayout`.
- `server/agent/perception/` — `PerceptionBuilder` (brief radius 8, detailed 16, with the detailed view cached per
  companion and runtime context for the current game tick so the menu and the `perceive` tool share one world scan),
  `TeammateSource` (the observer's owner's loaded siblings in the observer's own dimension, read from the companion
  manager instead of a world scan, capped at 16 candidates and cached for 20 ticks; a reserved slot with no body,
  another owner's companion and a body in another dimension never appear; `managers()` returns one shared `Caching`
  source and `PlayerRelation.of(trust)` a value-equal relation, so equal runtime contexts reuse the detailed snapshot
  within a tick and the 20-tick teammate window across contexts), `OwnerFocusBuilder` (the speaker's
  position, look target, both hands and worn armor; a named speaker who is offline is reported as offline rather than
  replaced by the owner, while a caller-less run reads the owner; `capture` stores the aim as an engine
  `UtteranceReferent` when a chat or voice line is accepted, and `of(c, principal, referent)` prints that aim as a
  separate "when they spoke" line beside the live one, which is labelled "looking at now"; `watchedCompanion` returns
  the loaded companion the speaker's crosshair ray reaches with a block occluding it, and the live looking-at line
  says "you" when that ray lands on the observed body), `GroundText`, `AreaMapBuilder`, and `UndergroundSurveyBuilder`
  (one bounded radius scan for exposed ores, lava and water, sight rays for the nearest candidates, serving
  `survey_underground`); they fill engine-owned perception views on the server thread.
  - `features/knowledge/minecraft/LandmarkScanner` supplies observed landmarks.

## Client

Client release verification runs through `test/client/FriendaiClientGameTests`. Its full mode runs
`SettingsScreenTests` for widget behavior, eight locales, keyboard use and integrated-server permissions,
then `ReleaseConnectionTests` over a loopback dedicated server for appearance and voice reconnect.
The second mode starts the negotiated companion menu with YACL and Mod Menu disabled. The CI gate requires both
client jobs under a virtual display. Audio comes from fixture PCM and scripted services.

### Client packages

- `client/` — `FriendaiClient`: entity renderer, container screen, HUD, pause-menu button and push-to-talk
registration. `client/net/ClientProtocolNetworking` registers S2C receivers, accepts the handshake and applies
correlated typed views. `client/runtime/ClientRuntime` owns connection/app resources; `ClientLifecycle` closes them by
scope and rejects stale session work. Client config is `config/friendai-client.json`.
- `client/config/` — YACL `FriendaiConfigScreen` (one tab per group of settings; every rebuild flushes all categories
  into detached session drafts and retains unsaved-change status and the active tab).
  - `SettingsScreenLifecycle` preserves sessions across controller popups, documentation and rebuilds.
  - Save publishes a fresh voice snapshot and starts a new editable session; voice previews resolve the draft without
    publishing it.
  - Model-list refresh is explicit, uses pending credentials and rejects stale screen revisions; modal screens
    postpone refresh until return.
  - `SettingsDraftSession` owns the session, revision and pending widgets, `SettingsWidgets` the shared YACL builders
    and reset/filter wrappers, `ProviderModelControls` the asynchronous model fetch, first fetch and connection test,
    `VoiceSettingsCategory` the Voice tab and `SettingsCategorySections` the server tabs.
  - `ModMenuIntegration` returns `null` when YACL is absent; `ModelCache` retains model lists.
  - Search narrowing, the Basic/Advanced split, reset scope and the reported validation line are decided by the pure
    `features/settings/SettingsModel`; the screen translates a widget into a `SettingsModel.Row` and asks it.
  - UI-independent `ClientConfigurationCoordinator`/`IntegratedServerConfiguration` own validated config persistence
    and integrated-server apply. A saved client voice change is diffed by `VoiceConfigChanges`: recognition changes
    restart `VoiceRuntime` and drop the outbox, synthesis/streaming changes restart `SpeechRuntime`, wake changes
    re-arm `WakeWordHandler`, and logging or social saves leave both runtimes running.
  - `test/client/SettingsScreenTests` exercises the actual widgets through `runClientGameTest`, using loopback HTTP
    and an isolated game directory.
- `client/render/` — `CompanionRenderer` (humanoid/player model with the companion's synced 128x128 bundled skin or a
loaded custom skin, armor layer and the player's arm pose while eating; a thought bubble, a mood mark and, while the
companion's voice plays on this client, a microphone badge that fades in and out). `SpeakingIndicator` holds the
speaking companions by entity UUID on the client clock, so the badge, the mood mark and the thought bubble never
overlap.
- `client/ui/` — `CompanionControlScreen` with its companion strip (`CompanionStrip`: one tab per companion across the
top of the window, with room for paging and a fixed create button) and its tabs (`ControlTab` as Overview,
`SettingsTab` for the per-companion switches, `TasksTab`, `MemoryTab`, `SkillsTab`, `PlacesTab`, `MapTab`,
`AppearanceTab`, `TradersTab`, `LogTab`, `DebugTab`; `SettingsTab` is the last rail entry), plus `SkillEditorScreen`
for skill/description/portable-text editing; `DropdownSelect` (the select control with a painted popup),
`CompanionRequests`, `ClientRosterSource` (the paged roster behind `RosterSource`; the Tasks tab also draws the
owner's crew plan section and its Stop control), `CompanionInventoryScreen`, `PauseMenuButton`, `ClientKeys` (key
category), `ClientToasts`. `CompanionViewScreen` uses the selected companion's synced client entity as the vanilla
camera and keeps the world running. Closing it restores the player's camera and previous perspective. The view
ends when the client loses the entity, and it uses the client's normal chunk and entity tracking.
Pure geometry/theme lives in engine presentation (`SideNavLayout`, `MenuStripLayout`).
- `client/companion/session/` — `CompanionClientSession` owns one connection's `CompanionViewState`; payload receivers
capture its ID before scheduling client-thread updates, and disconnect closes it so queued responses are discarded.
- `client/voice/` — `MicCapture` (16 kHz/16-bit/mono; one session object per capture holds its token, level, pre-roll,
clip buffer and opened/finished futures, device open, close and reader shutdown run on one device executor off the
client thread, and only the current session may publish a level or a pre-roll; an optional bounded chunk listener and
a monitoring mode that keeps only pre-roll while armed), `PushToTalkHandler`, `VoiceRuntime` (provider selection,
configured readiness and the session-bound record/transcribe flow), `CloudStt`, `WhisperLocalStt`, `SherpaStt` and
`WhisperLocalStt` (lazy transducers: verification and native open happen on the recognizer's worker, never on the
client thread), `SherpaStreamingSession` (bounded queue, partials, one final), `SpeechToText` plus the additive
`StreamingSpeechToText`, `SherpaKeywordDetector`/`WakeBundleManager`/`WakeWordHandler` (explicitly armed local wake
word that stops only the capture it started), `VoiceSubmission` (the one exit for a recognized line: it takes a place
in the ordered `VoiceOutbox`, sends the oldest, and reports the server's correlated acknowledgement), `VoiceState`,
`VoiceHud`.
- `client/audio/` — `NativeAudioGuard` gates whisper/sherpa initialization to client environments;
`LocalSttBundleManager` and `VoiceModelManager` and their downloads remain application-scoped across server
disconnects; `LocalSttBundleManager` verifies and streams responses on a small private daemon worker pool bounded by
its install limit, never the common pool.
- `client/tts/` — `SpeechRuntime` (queues replies and drives session-bound synthesis and playback on an application
worker through the one-utterance `SpeechLookahead`; a stopped or superseded reply cancels current and prefetched
synthesis under the same generation and permit so the worker returns to the next one; owner-directed replies are
served before guest lines, a newer reply from the same companion supersedes its older waiting chunks while keeping
the earlier sentences of one streamed reply, a chunk queued over ten seconds is dropped as stale instead of played
late, and every eviction or stale drop is logged as `speech.drop`; the
companion of the clip that starts playing is marked in `client/render/SpeakingIndicator` for the microphone badge,
shifting the mark away from any earlier speaker and fading it out when the queue drains, `PlaybackPresence` decides
each tick that only a spatial reply depends on the companion body), `SpeechBackend` (the playback contract: a blocking `play` under a
`PlaybackGate` permit returning whether the clip completed or a stop cancelled it, with a default `finish()` for a
drained queue), `SpeechOutput` (routes each clip to the backend `PlaybackBackends.choose` names, owns the one gate
both backends play under, forwards `finish()`, and falls back to the built-in line), `SpeechPlayback` (the built-in
backend: writes to a `SourceDataLine` kept open across consecutive compatible clips of the same sample rate, spatial
mode and device, draining and closing it on `finish()` or queue drain while `stop()` still closes it immediately;
applies the volume and the output device), `SpeechKeybind` (the **Stop speaking** key). A stopped clip is logged with
outcome `cancelled`, while `SpeechRuntime` logs `completed` only when the backend reports the whole clip played.
- `client/voicechat/` — `VoiceChatPlayback`, the optional backend: it feeds `VoiceFrames` to a Simple Voice Chat
entity channel at the `FramePacer` schedule; `VoiceChatMicrophone`, the wake word's `Capture` when the mod is
installed: while the setting allows it and voice chat is connected, unmuted and enabled it listens to the player's
voice-chat frames (48 kHz, turned into 16 kHz by the pure stateful `features/speech/StreamDecimator`) and marks the
end of a transmission with a quiet chunk on the next tick, otherwise it opens the client's own microphone, switching
on the next tick when those facts change. Both are constructed only when the `voicechat` mod is loaded.

## Runtime flows

### One chat or voice turn

1. A chat message reaches `ChatRouter.onChat`; voice text arrives in a typed SPEECH-family `ProtocolRequestC2SPayload`
and `ProtocolRequestDispatcher` invokes `VoiceTranscriptHandler` on the server thread. Trust confirmations are handled
before addressing. Accepted chat or voice lines normally go through model interpretation; when
`chat.localControlIntents` is enabled, the narrow `LocalControlIntents` allowlist answers a few exact owner controls
and bounded status/capability questions locally through the existing tools and live state, recording both sides for the
next model turn, while ambiguous or open lines still reach the model. Explicit stop works without a provider through
`CompanionSessions.stopByOwner`, the same control as the menu and `/friendai stop`: it can interrupt a free-time
choice, releases the shift before stopping the current task, and cancels the in-flight model turn. Commands and the
menu use the tool registry with the caller's normal access. A bounded `PendingClarifications` record keeps the
companion's last unanswered questions per owner and `Audience`, so a short reply is interpreted against the right
earlier question even after another turn intervenes. Each question is typed (`CHOICE`, `TARGET`, `APPROVAL`,
`SOCIAL`) and may carry slots with their accepted options and the intent id it belongs to, so a reply resolves the
question whose option it names, an unrelated status line or a bare "yes" leaves a choice open rather than approving
work nobody named, and a plan awaiting approval is bound to that plan's id. Only an untyped question is cleared by the
companion's own next statement; a typed decision survives until it is answered, superseded by id, or expires. The
input channel becomes the turn's `Audience`
(`AudienceOrigin`: typed chat is `PUBLIC`, push-to-talk and the wake word are `PRIVATE`) and rides the existing
`PlayerSaid` event; a guest line never calls `SocialDirector.ownerSpoke`, it counts as a guest message.
2. `ConversationRouter.resolve` gives explicit individual and crew addresses priority. `AddressDetector` matches the
longest leading name, including names with spaces and the speaker's own unloaded roster entries, so an unavailable
explicit recipient cannot fall back to another body. The configured crew name and chat prefix deliberately select a
recipient again. For an unnamed line, an eligible companion under the crosshair can take over a fresh exchange.
Confirmations and matching unexpired `PendingClarifications` answers retain their original recipient or ask the
speaker to clarify. Otherwise a valid conversation focus continues without a new selection, and a fresh line
after a recipient leaves earshot can open with the nearest own or eligible guest body. Ordinary unnamed typed chat
can open only with an own companion and `chat.listenAll`. Aiming at an own companion can also switch an active
conversation. `ConversationFocusService` rechecks loaded recipients, hearing, authorization and dimension.
`agent/chat/TeamOrders` classifies crew greetings, questions and orders. Crew greetings and status questions are
conversation-only `PlayerSaid` events. A per-member question invites at most three responders in order, rechecks who
can hear before each dispatch, and advances when the invited event's turn delivers its reply or times out. Typed
public chat and private push-to-talk never share a focus or conversation history.
3. `CompanionSessions.post` → `CompanionBrain.post`; guest throttling happens in `shouldDrop`.

   A reply streams when the profile's protocol implements `StreamingProtocol` (OpenAI-compatible chat today) and the
   gateway has a `StreamingHttpTransport`: `LlmClient.completeStreaming` sends the ordinary body with the provider's
   stream flag, `SseFrames` decodes the body into frames, the protocol turns each frame into text deltas and tool-call
  fragments, and `StreamAssembly` builds the authoritative `LlmResponse` — text and complete tool calls — that the
  turn
  uses. Deltas are advisory speech only. `brain.requestTimeoutSec` caps the elapsed time from dispatch through headers
   and body completion. Each idle gap uses the remaining time, and a heartbeat or delta never extends the deadline.
   Timeout or cancellation releases the exchange and any open body without sending a fallback request. A profile that
   cannot stream uses ordinary `complete`. An empty or refused stream that settles before the deadline can fall back
   to one ordinary request. Once a delta has been delivered, a body that ends without the provider's terminal frame
   (`finish_reason` or `[DONE]`) fails as incomplete. Request telemetry records the attempt start, the first usable
   provider frame and the terminal HTTP status with elapsed time. A missing gateway completion follows the localized
   error path and lets the next queued turn proceed.
4. `maybeStartTurn` batches the events for one principal, fixes `turnCaller`, appends one USER message and calls
`requestStep`.
4a. The batch is routed (`TurnRouter` → `RouteDecision`) from typed signals and settings, never from the player's
words: a failed or blocked plan with replans left whose principal still holds every step's access (`PlanAuthority`)
routes to `RECOVERY` with the repair kit and a `TroubledPlan` subject, an event turn routes to `EVENT` with the event
groups, and every player message starts in `ACTION` with the bounded player catalogue (`ToolCatalog.playerGroups()`:
looking, moving, remembering, inventory, crew and the queue controls) so a request in any language reaches the same
tool families and the same planning path. `IntentVocabulary.shortlistGroups` reads a clear work order conservatively —
it returns nothing for a question, an advice request, a complex order or a negated clause — and `ToolCatalog.shortlisted`
adds the family the order names, trading the crew controls for it and never exceeding the plain floor's tool count or
estimated size; a family that does not fit, and every shortlist for uncertain dialogue, stays a `request_tools` call
away, and `RequestBudget` drops an optional floor family before a named one on a tight budget. The model chooses how to
handle the message: answer, ask one short
clarifying question, call a tool, unlock another family with `request_tools`, or call the core `request_plan` tool
(`objective` optional, defaults to the player message, capped by `TurnRouter.MAX_TEXT`; `show_only` presents the plan
without starting it). `request_plan` is refused for a guest and under `plannerMode=off`, runs the same planner flow at
the end of the response; when the planner is still pending it delivers the response's short acknowledgement (or one
words-only acknowledgement step if the response carried no prose) and ends the turn, applies or validates the proposal
on the scheduler thread when the planner answers, and posts a `PlanFollowUp` event carrying the internal planner note
as a follow-up owner-facing turn with the owner's audience and player name so the next turn answers from the result;
a synchronous planner and an explicit `[silent]` response keep the in-turn `PLANNING` path, a detached show-only
proposal drops when a newer owner line arrives, and stop, correction, dismissal or logout cancel the pending planner
future and drop the late proposal; a `show_only` request refuses every other call in the
same response, narrows the rest of the turn to `ToolCatalog.readOnlyGroups()` and drops any pending spending scope.
`PlanningPolicy` names a `PlanSubject` only for typed occasions — a troubled plan, an unmet active goal with no queued
work (`ActiveGoal`), a free-time shift — and under `plannerMode=always` for every non-blank owner player message
(`OwnerOrder`); `plannerMode=off` asks about nothing; under `auto` a player order is planned only when the model asks
for it. The reply may name a bounded `stage` or a typed `blocker` as described below. A troubled-plan subject is
preflighted with `PlanPatchPolicy.rejectPlan`, the same rule the patch later enforces: a plan whose interpreter frame
cannot be rewritten, or whose steps are all finished, costs no provider call and no replan attempt. The model receives
the refusal reason and guidance for repairing the existing queue with `queue_edit`. Greetings use the chat route;
known task and block events start with their tool group and the shared recovery groups, an event that opens a
free-time shift also carries `AUTONOMY`, and an event whose text names a tool — a failure's remedy line does — carries
that tool's group, so a diagnosis never leaves the companion without the tool it was told to use;
`ToolPayloadBudgetTest` pins how much each of those routes may send. If an execution failure arrives during a request
for the same principal, the next request includes the new outcome before applying a reply or tool call. The subject
goes through `PlannerInputFactory` (world facts, the tools the caller may use, the failure text, and, for the player's
own line, the delivered dialogue and the retrieval-matched memory that session already builds for the reply prompt,
plus the block they pointed at, and the verified receipts of that goal or repaired plan only — a handover is history,
while a carried count is rechecked against the live inventory and re-rendered with what remains) to
`PlannerPort.propose`; a line whose reference nothing settles — "the second one", "over there" — is refused in
`PlannerPort.preflight` with `unresolved-referent`, so no provider call is spent and nothing is queued, and that turn
asks the player one question; only a matching place in the current dimension, a real aimed target from the speaker, a
retrieval-matched memory or explicit earlier alternatives in the delivered dialogue grounds it, while unrelated
chatter, a place in another dimension and an aim that hit nothing do not, and the line being planned is never counted
as evidence for itself; the answer is queued with the turn caller's access through `PlannerPort.apply` and shown once
in the Mission block; an active-goal proposal is re-checked against fresh `CompanionGuardFacts` at that boundary, so
work the owner finished while the provider was answering is refused (`the goal's criteria are already met` or `the
goal's unmet work changed since the proposal`) instead of being queued for a state that is gone, while a change no
criterion observes leaves the proposal usable. When the model asks with `request_plan show_only=true`, the same
subject is proposed and checked through `PlannerPort.validate` (the shipped `plan_validate` parser and allowlist in
the game port), but it is kept in the brain's one pending proposal per principal instead of being queued, and the rest
of the turn is held to `ToolCatalog.readOnlyGroups()` with the core queue and goal tools dropped by name, so neither
the model nor a fallback reply can start the work the owner asked to see first. The next line that is an exact
approval phrase (`IntentVocabulary.isPlanApproval`, the whole message, never one with added conditions) queues that
proposal through the ordinary `PlannerPort.apply`, where the access, stale and queue checks run again; any other line
drops it unapplied, and `cancel()` forgets it. A failed proposal falls back to the model with a note, and a blocked
structured plan says how much work still stands (`PlanInterpreter.Remaining`; a lower bound when a guard cannot be
decided). The consultation happens once, before the first model request, and never after a step; `PlannerScope`
narrows a repair to the tool groups its plan's steps belong to, while every other subject keeps the whole plannable
set. The planner drafts one bounded stage at a time: its reply may name a `stage` (objective plus a live-checkable
`done_when` guard, recorded on the linked goal before the plan's first job starts) or a typed `blocker` (the goal
becomes `BLOCKED` with the reason and no plan is queued). A stage clears only at a plan-terminal boundary, when fresh
`CompanionGuardFacts` confirm its guard; an unproven stage stays and the next planner call sees it again, so a failed
check never advances it. `agent.plannerMode` decides how eagerly this happens: `auto` uses the typed rules above and
lets the model ask with `request_plan`, `off` never asks the planner about any subject — owner order, unmet goal,
troubled plan or free-time shift, which then takes its deterministic fallback — and `always` also asks for every
non-blank owner player message whatever the words say (for diagnosis).
  - Stopping the turn cancels its proposal through `PlannerFacade` and `LlmPlanner` to the live HTTP exchange or
  waiting retry. Each planner attempt applies its deadline to a copy of the provider future, cancels the original
  before scheduling a retry, and still lets the brain reject obsolete results at the generation check.
5. `requestStep` builds the system prompt with `PromptBuilder.system` (the routed mode picks the chat or the full
section set) and calls `gateway.complete(system, memory.snapshot(), sent)`: `sent` is `tools.specs(caller access)`
minus `manage_skill` outside a teaching turn, filtered by `ToolCatalog` to the visible groups (or every group when
`agent.toolRouting` is off), with `trade_item` hidden on a `CHAT` turn, then narrowed by `RequestBudget`. The schemas
that actually leave — after routing and the budget — are recorded as `offeredTools`, and `turnToolNames` keeps every
caller-visible name so `ReplyGuard` hides any of them from speech.
6. The response callback offers the reply to `ReplyGuard` (which may reduce it to silence) and executes every tool
call in order through the bound `ToolExecutor` (`ToolRegistry.bind(...).execute`); a task tool starts a `Task` or
queues a `QueuedStep`. A call whose name is not in `offeredTools` was written from memory, from history or from
another turn, so it gets one ordered error result with no effect and no entry in the repeated-call ledger; when
routing had hidden its group the result names `request_tools` and that group, so the model can unlock it for the next
request instead of guessing again.
7. Tool results are appended as TOOL messages and `requestStep` loops until there are no calls, `maxToolSteps` is
reached, or the response queued a plan and answered the owner; `endTurn` applies the cooldown. Every started turn
reports exactly one `turn.end` (`delivered`, `silent`, `step_limit`, `truncated`, `error`, `cancelled` or
`superseded`); a turn stopped by the step ceiling or cut at its output limit stays silent while recording
`assistant.suppressed` (`step_limit`, `truncated`), and provider failures are diagnostics only (`provider_error`),
not chat lines — no call from a truncated prefix runs. An owner `PlayerSaid` posted while `turnKind ==
`TurnKind.EVENT` and no crew turn is running supersedes the event turn through the same generation path (`superseded`,
generation increment, cancelled model/planner future); essential recovery events (`Replan`, `PlanBlocked`, failed
`TaskFinished`/`PlanFinished`) are requeued behind the owner line, routine reminders and notices are dropped, and
guest lines never preempt.
8. The owner's own hold (`/friendai pause`) is `ExecutionCoordinator.setManualPause`: it suspends the runner without
   dropping the active task, survives a rejoin or respawn because `resume` keeps `suspended = manualPause`, and
   releases with `resume`. A task under the hold is never reported as finished. The owner's explicit stop (`stop`,
   `/friendai stop`, the menu Stop button, a local "stop" order) is separate: `stoppedByOrder` holds the goal's own
   nudges and automatic work — free time, routines, trader refresh, bed rest, station recovery and a restored
   activation — until the owner gives new work, and it outlives a restart because the execution document carries it.
   New owner work releases it (`enqueue`, `enqueuePlan`, a non-autonomous `start`/`interrupt`, the owner's free-time
   command); automatic work neither clears it nor runs under it. A named stop counts only when it reached the named
   work.
9. When a task finishes, `TaskEventSink` posts `TaskFinished` to the brain with the plan and goal it belonged to
   (`onFinished(id, planId, tool, status, summary)`, the four-argument form still supported for listeners that do not
   care), so the prompt line reads `task #N ... (plan #P) (goal #G)` and the next turn can connect the result to the
   goal it was meant to prove. `Task.workResult()` optionally supplies bounded per-item requested and verified counts,
   evidence kind and remaining quantity; the terminal result is captured before task cleanup and carried with the
   existing finished event, so a drop, a carried item and an owner handover cannot be confused as the same evidence.

### One owner request: who decides, and what each hand-off must keep

The chain below is one request from chat to speech; a change may alter a step's policy but not the contract at its
hand-off.

1. `ChatRouter.onChat` — decides whether a line is a request. Contract: it consumes a trust answer and posts at most
one `BrainEvent.PlayerSaid` per accepted line, carrying the aim `OwnerFocusBuilder.capture` read at that moment as an
`UtteranceReferent`. It must not pick a recipient, post twice, or capture the aim later.
2. `CompanionRouting.route` → `CompanionPicker.pick` — decides who hears it. Contract: a pure pick — an explicit name,
then the companion the sender's crosshair is on when it can hear and is allowed to answer, then the sender's own
companion within `chat.hearingRadius`, then the nearest other companion within it whose owner is online when guests
are enabled. It must not consult perception or answer for a companion that cannot hear the line. A line that opens
with a crew address (`agent/chat/TeamOrders`) is claimed before that pick by `server/agent/chat/TeamOrdersHandler` and
is one team input: it consults `CompanionRouting.ownCrewInHearing` — the sender's own loaded bodies, same dimension,
within `chat.hearingRadius` — and reaches one body only when exactly one is in earshot; a greeting or plural question
instead gets one conversational reply (or a bounded sequential round for each-member questions) with no tools; with
two or more,
`agent/chat/TeamWorkload` parses the order: a divisible tree-felling or named-block-mining order is split once by
`ServerCoordination` over that crew and the matching targets around the speaker, the owner gets one acknowledgement
and no body restarts the work, while an undivisible order keeps the typed localized refusal and starts nothing; with
none it says nobody could hear. A name inside the crew line still wins. Voice takes the same path from
`VoiceTranscriptHandler` after its rate limit.
3. `CompanionSessions.post` → `CompanionBrain.post` — decides acceptance. Contract: `shouldDrop` is the only filter
and it throttles guests alone (cooldown, `MAX_PENDING_PER_GUEST`); every drop is observed, never spoken. It must not
run a turn on the caller's thread or drop an owner event.
4. `CompanionBrain.maybeStartTurn` — decides the turn. Contract: one principal's batch, the turn's `generation`
captured at start, `thinking` set before any request, `turnCaller` fixed for the turn, `visibleGroups` reset from
`RouteDecision`. A spend scope is minted only when the batch carries the owner's own words, the route is not `CHAT`,
the route exposes `TRADING`, the turn is not a plan proposal, and the owner's message is an affirmative trade
instruction. It must not start a turn while one is in flight or reuse another principal's history.
5. `TurnRouter.route` — decides mode and groups from typed signals without reading the player's words: `RECOVERY` for
a failed plan, `EVENT` for an event turn, `ACTION` with `playerGroups()` for every player message (the model stays in
charge of what it does with it). Contract: the refusal for any other tool names the `request_tools` group that unlocks
it, so the bounded catalogue costs one round trip at worst and never capability; the planner is asked by
`PlanningPolicy.beforeTurn(signals, plannerMode)` under `agent.plannerMode` for typed occasions only, plus `always`
for owner text; only an affirmative owner trade instruction mints a spend scope
(`IntentVocabulary.isAffirmativeTradeInstruction`: a trading verb in the imperative, outside quotes, not negated in
its clause, and not a question, advice request or conditional — routing itself never grants it, and a `show_only`
request clears it). It must not derive authority from a topic or a queued result.
6. `CompanionBrain.requestStep` — decides what the model sees. Contract: `PromptBuilder.system` (whose perception
carries the turn's `UtteranceReferent`), `memory.snapshot()`, and catalog-filtered specs (`trade_item` hidden in
`CHAT`) with one request in flight; `offeredTools` is exactly the schema list the request carried. It must not send a
schema the caller cannot use, run a tool before the response, or run a call to a schema this request did not carry.
7. `CompanionBrain.onResponse` — decides what is said and run. Contract: `ReplyGuard` may reduce the text to silence
but never drops a tool call; calls run in order, each appending exactly one TOOL message, errors included, and a call
outside `offeredTools` is refused without effect. It must not act on a stale `generation`.
8. `GoalTools`, `QueueTools`, `TaskToolRuntime.tool` — decide what work exists. Contract: goals are OWNER-only and
saved through `GoalService`; `queue_add` validates against the caller's allowlist and links a plan before it starts
when the owner names a matching goal ID or creates that goal in the same turn; a planner proposal for an active goal
must still match the goal snapshot and cover the order that goal or the owner's live request measures; a task tool
starts a `Task` or enqueues a `QueuedStep` and reports `task #N` / `job #N`. They must not save an `AccessLevel`:
`CompanionSessions.currentCaller` re-resolves it at activation.
9. `ExecutionCoordinator.tick` → `QueueDriver` → `ActiveTaskController` — decides what runs. Contract: priority then
queue order among ready jobs (`SKIP` guards skipped first), one active task, and a direct task freezes a queue job.
The controller reports `TIMED_OUT` for a deadline and `FAILED` for a stall or thrown tick. It must not start work
under a hold.
10. `ExecutionCoordinator.emit` → `TaskEventSink` — decides when it is published. Contract: `emit` defers events to
`pendingEvents` during a transition and flushes after it settles; `CompanionSessions` posts only for the current
session and companion, adding the plan and goal correlation. It must not let a listener reenter a half-settled queue
update.
11. `SessionEvents.extra` → `OutcomeChecker` / `FailureHandler` — decides whether the result is proven. Contract:
`OutcomeChecker.check` compares the before/after `WorldSnapshot` with the goal's criteria and can turn a success into
unmet; `FailureHandler` adds facts, diagnosis, lessons and replans, or `BUDGET_SPENT` plus a blocker. It must not
treat a cancellation as a failure or a summary as proof.
12. `OwnerPresentSpeaker` → `CompanionSpeaker` — decides how it sounds. Contract: silent while the owner is away; one
intended audience per turn, and the adapter resolves its recipients once through the pure `AudiencePolicy` (`PUBLIC`
everyone, `PRIVATE` the addressee alone, `NEARBY` the same dimension within `chat.hearingRadius`). The chat line keeps
`AudienceOrigin.chatFor` (ordinary chat is public, only a private turn narrows it); speech and streamed sentences use
`AudienceOrigin.speechFor` (a public reply is spoken nearby, a private one only to its speaker). The mod-composed plan
acknowledgement follows the same chat rule, while a blocker naming the owner's goal or recovered work stays
owner-only. When `canDeliver()` is false (the owner is away), the brain reports the reply suppressed as `owner_away`, does not remember it as recent speech and does not record it in the transcript. It must not bypass `ReplyGuard`.

| Hand-off | Invariant |
| --- | --- |
| line → brain | one event per accepted line; a throttled guest line is observed, never answered |
| turn → model | one request in flight; a reply from an older `generation` is discarded |
| model → tools | one TOOL message per call, in order; an error is still a result |
| tool → queue | authority is a principal re-resolved at activation, never a saved level |
| task → event | settled once, after the coordinator's transition has flushed |
| event → goal | a success needs world evidence; a cancellation is not a failure |
| brain → speaker | silence when the owner is away (the reply is reported suppressed as `owner_away` and not recorded as delivered); one audience per turn resolves the same recipients for chat and speech; no internal name or unasked coordinate is spoken |

### Task lifecycle

Incoming coordination requests use bounded live books and recipient chat actions. `/friendai coordination`
lists the recipient's pending help and handoffs with their expiry and conditions. Accept and decline actions
resolve the recipient and request UUID on the server thread. A handoff never writes two inventories at once:
acceptance simulates the component-aware addition of every bundle line on a copy of the receiver's bag, then the
giving companion debits only the stacks it places in the world as drops in one approach, and the receiving companion
picks those exact drops up through the ordinary pickup path, reporting per-item receipts and exact leftover
locations. Cross-owner handoffs require both owners' consent, the same offered dimension and live approach range,
then walk to the receiving companion's live position rather than a typed meeting point; leaving range or dimension
abandons the run before the throw. A follow-up collection can pick up the recorded leftover drops by entity identity.
Same-owner swaps validate both directions up front and run the two throw/receive pairs; relays wait for the donor
receipt and deliver only the received amount. The throw and the receipt are reported separately.

Live block work is coordinated without a second store: `Task.workClaims()` names the blocks a running or parked
activation still intends to work on (a tree's surviving logs, a breaker's candidates, a farm step);
`ExecutionCoordinator.workClaims()` aggregates them and `SiblingWorkClaims.claimedBySiblings` (reached through
`TaskContext.claimedBlockPositions`) derives sibling claims in the same dimension from active and parked work plus
live station leases, clearing them when the task stops, unloads or dies. Felling, mining and farming selection skip
claimed targets and wait boundedly when every candidate is claimed.

Animal leading tracks each leash attachment and its original lead. A blocked route or an animal that cannot
catch up ends the task and releases only its own surviving attachments. Tying checks fence protection.
A burning-entity target carries its UUID. Extinguishing checks that same living entity in the original
dimension after pouring and bounds recovery of the exact water source.

Read-only menu opens (menu, memory and places) are coalesced to one build per owner, kind and tick and do not
spend the control-mutation throttle, so a quick tab switch never leaves a tab blank; menu subscription intent is
recorded even when its initial snapshot is coalesced, and the existing snapshot rotation delivers the latest pending
open after checking the current player and authority. A snapshot whose frame is refused by the connection does not
advance the viewer's log cursor, so those lines arrive on the next delivered snapshot. A non-operator snapshot
clears cached client diagnostic text.

Tool arguments pass through feature-owned normalizers and the engine schema validator. Direct calls, plan parsing,
queue edits and restored jobs share the same schema rules. Fire and honey tools require all coordinates together when
a position is supplied. Open schemas retain extra fields, and explicit null counts as omission for optional fields
unless a schema declares a null value.

When a goal ends, its active slot is released immediately. An abandonment reason travels through the existing goal
outcome. The teaching event and the durable memory line share the same redacted, bounded explanation. The memory line
labels the explanation separately from verified world evidence.

Acquisition overflow uses the ordinary container interaction. `ObtainTask.prepareRoom` measures the next step's real
need with item 87's capacity policy, then starts a `MakeRoomTask` for one authorized container at a time: the task
walks there, passes the protection and lock checks, opens the lid, deposits only stacks outside the keep set (the
target, plan items, the material reserve and the station), records the observation and closes again. A refused or full
container retires that candidate and the next one is tried within a bounded number of trips; when none can help, the
acquisition stops with `my inventory is full` and the last trip's own evidence.

A container-to-container transfer is driven by receipts: `ContainerTransfer.take` reports the exact stacks it
withdrew, `move_items` deposits and returns only those stacks (item id and components) rather than anything the
matcher would accept, and it succeeds only when every withdrawn item arrived, naming the withdrawn, delivered,
returned and still-carried counts otherwise. Its checkpoint carries the receipts in version 2; a version 1 checkpoint
has none and restores in the old matcher mode.

Brewing checkpoints bind an owned batch to its stand and dimension. Each vanilla operation must produce the expected
bottles, consume its ingredient and account for a fuel use before the task advances. The result distinguishes bottles
carried from bottles left in the stand. Enchanting and anvil tasks distinguish the level needed to use the offer from
the levels spent, and the inventory tool exposes XP and equipment.

`TaskDisposition` distinguishes successful, failed, timed out and cancelled work in the existing event path and task
history. An activation carries its invocation context and keeps its execution ID through holds and child spans.
Restore starts a fresh activation. Cancellation calls `stop`; natural settlement releases the task through
`onTerminal`. Acquisition tasks apply the same distinction to their children, and a child the acquisition stopped on
its own way down is parked (`ObtainTask.stoppedChild`, `BatchObtainTask.stoppedChild`) and released through
`ObtainTask.safeRelease` when the runner settles the parent, so a plan deadline or a batch deadline still reaches a
nested step's terminal effects without a second `stop`. A resource visit clears remembered members only after direct
checks from the reached viewpoint confirm absence. A step's success is credited by its measured effect, not by the
status its child returned: `StepVerification` judges a step only by its own evidence — the counts of the items its
channel really produces (`StepEvidence` names them from the plan and `DropIndex`'s block and mob drops), the number
and site ids of its one target block in sight, and a visit's verification on the next scan. An unrelated bag change (a
meal eaten, a gift received), an unrelated pickup, or a site of a block the step never looked for cannot credit it,
while a replacement site of the same block at an equal count is a new source and is credited. A nominal success with
none of these is charged as a failed attempt (`ObtainTask`), so an unchanged route cannot be replayed as progress.

`ShiftPolicy` publishes the current free-time agenda disposition through the existing status. Idle free time rests
near an owner when it has only generic exploration to offer. Failed needs wait for their existing cooldown, and new
carried food can reopen a hunger reflex after a failed search. `IdleWatchdog` tracks the director choice's window. The
driver clears an unanswered choice and charges the regular backoff once. All new director decisions go through the
body's own hourly budget and backoff in `ShiftPolicy`.

Every server tick runs the reflexes before the queue: `CombatController` (fight, retreat, eat), `FireReflex` (a
burning body or owner), `SelfCareReflex` (a water drop, a milk bucket, a golden apple, a potion) and `RecoveryReflex`
(going back for the drops of a death, on a cooldown). A consumable takes a `HoldReason.SELF_CARE` hold for the few
ticks vanilla needs — the self-care reflex and `CombatController`'s eating share it — so the running task resumes with
its tool in hand; `CombatController.busy()` and `SelfCareReflex.busy()` keep the two from eating at once.

`QueueDriver` selects queued work and interprets plans; when no job is ready, `ExecutionCoordinator` consults
`IdleRepairPolicy` for one pending `has_item` (or mapped-tool) blocker with plan repair consent and inserts an
`obtain_item` job before it through `JobQueue.insertPrerequisite`, once per blocked job, and skips a step that already
waits on a queued prerequisite. A queue already at its job limit is not a failure: `JobQueue.insertPrerequisite`
reports the refusal as a typed `Result` instead of throwing, the coordinator forgets that attempt and defers the next
poll, and the blocked step keeps its place and its blocked notice, so the remedy is inserted by itself once a job
leaves or the owner raises the limit. The candidate must be one the queue would otherwise dispatch but for that guard:
`QueuePolicy` rules out a plan or job hold, a pending retry delay, an undecided dependency and a plan waiting on the
owner, and only the guard that actually stops the step is repaired. The remedy carries the blocked step's principal
and is built through the registered `obtain_item` definition, so its `TRUSTED` minimum is checked against the
requester's live access when the remedy is admitted and again at activation; a requester who may no longer use the
tool is skipped rather than hiding the next eligible repair. The remedy stays tied to its target: when the owner holds
the blocked step the same hold is mirrored onto the remedy's own job, so a running task freezes at the same boundary
and resumes on release, and when the step is cancelled or replaced the remedy is cancelled with it through the
ordinary job path. That link is derived from the queue itself rather than kept beside it (`AutomaticRepairs`: a
plan-less job is a remedy exactly when one plan step names it as its prerequisite), so it survives a reload through
the dependency rows the save already writes; the restore re-registers the pairs and runs one reconcile before any
poll, which re-infers an inherited hold from the saved holds, releases a remedy whose step the owner unpaused before
the reload and cancels one whose step the queue no longer has. That remedy keeps its own row until the step that named
it settles: a successful remedy leaves the queue and releases its dependent's edge in the same transition, while a
failed or cancelled one stays as the named blocker — `QueuePolicy.notReadyReason` reports `depends on #N, which
failed` — and the row is pruned with the plan that named it, so a reload never sees a dangling dependency; a skipped
step is a decision, not a missing one: whether the owner skipped it, its guard was confirmed unmet or it failed under
`on_failure=skip`, its ordering edge opens for a dependent that asked only for order, while a dependent that still
needs the effect the step never produced keeps its own guard and its actionable reason, the plan is not forced to
`NEEDS_DECISION` behind it, and a structured plan advances past it; `Job.omission` keeps the three apart and the
finished plan's summary names them as `omitted #N tool: <why>` beside the results of the steps that did run, in the
live event and in the archived row a reload restores, so a skipped delivery is never reported as verified work;
`ExecutionCoordinator` owns orders, scoped holds, suspension and default activity; `ActiveTaskController` owns the
current task and every parked one, each with its own checkpoint and remaining budget, captures the caller and settings
snapshot, enforces timeout, and turns a thrown task callback into `FAILED`. Parking freezes the current task at a tick
boundary into an ordered list (bounded at eight) instead of a single slot, so unrelated ready work can use the body
while each held job keeps the activation it had; the same list is what a save carries and what a resume walks, and
each parked task's own job id is how a stop, cancel or trust change finds it. Replacing a task calls `stop` once. A
failed job that the queue will run again keeps the checkpoint its attempt saved: the next activation restores that
task through the same contributed decoders a reload uses, so a transfer continues its withdrawal and a batch its
furnace load instead of repeating them, and the menu's Retry carries the same progress to the job it queues. A retry
names the row the owner pressed: `ExecutionCoordinator.retryLast` resolves that id against the live queue first — a
failed job the queue still lists is retried in place through `JobQueue.retry`, keeping its plan link and its saved
checkpoint — and otherwise against `directRecall`, the bounded (16) record of this session's own direct activations
with each one's ending, never against "whatever started last"; a structured plan's action is refused as a plan repair,
and a row gone from both is `STALE`, so a click on an older history row can never replay a newer job. An attempt that
crashed before recording a checkpoint on a tool declared `NEEDS_PROGRESS` (a transfer, a furnace load, a spent trade)
cancels into the owner's decision instead of repeating an effect it may already have applied, and a tool declared
`REPEATABLE` starts over from its request. If a task starts a replacement during its own tick, the old tick result is
discarded after the replacement is installed. Terminal notifications pass through `TaskEventSink` and flush after the
coordinator settles the transition, so listeners cannot reenter a half-finished queue update. A plan boundary keeps
the settled step's identity: `PlanBlocked` and a terminal `PlanFinished` carry the job's `TaskWorkResult` beside the
summary, so the model's event line and the bounded history row both end with the measured counts and the still-owed
remainder, while the speech policy still posts one turn per boundary rather than one per routine step. An activation
that never produced a task settles through the same sink: a missing factory, a revoked grant or a factory that throws
writes one history row and posts one brain event, so a refusal that arrives after a tool already returned a job id is
not silent; one scheduler step settles at most eight such refusals and defers the rest to the next poll. With nothing
to do the coordinator falls back to `FollowTask`, unless free time makes standing still the default
(`DefaultActivityPolicy`, asked through `CompanionEntity.mayFollowOwner`). Pausing suspends ticking without losing the
task: `CombatController` sets it around a retreat and around a fight it did not order and the companion inventory
window owns an independent token. Any change of driver withdraws the body's locomotion first through the one
`CompanionEntity.withdrawMovement()`: vanilla navigation stopped, the move control's wanted point and the walking
inputs cleared, horizontal momentum zeroed, and the vertical component left alone so a fall or a surface float
continues. A suspension, the first temporary hold of any kind, the inventory window's own hold and an urgent task that
freezes queued work all take that same boundary, so a walk, leap or swim already in flight ends where control changes;
the held or frozen task re-targets from the live position when it resumes. `ExecutionCoordinator.holdReason()` reports
why no work runs as one stable token, in the order the owner's own pause, the owner being away, the owner's own stop,
the server-wide pause, then the enum-ordered temporary hold (`combat`, `self_care`, `inventory`); an empty token means
work may run. Restored work has its own state: a task the save brought back starts immediately when its owner is
online, and otherwise waits in the `pendingRestored` list. That list holds one entry per saved activation beside the
one reinstated directly (the first activation) and parks each on install; its entries start only by a resume that is
not suspended and, for a task with no queue job of its own, not while the owner is away, one at a time and never ahead
of a follow or an idle default; each is dropped by `discardPendingRestored` from stop, stop-all, clear and capability
change (a teleport's `stopWithoutCleanup` deliberately keeps it). Dropping a pending-restored entry now also settles the
queue row it owned — cancelling the RUNNING job and publishing its cancellation — so a stop cannot leave a RUNNING row
with nothing to run it or a reload requeueing work the owner stopped; a pending activation for a merely waiting save
(the owner's pause or logout) is untouched, because that path suspends rather than discards. The owner's manual pause outlives a restart: it is
captured with the save, restored before the pending task is considered, and `setManualPause(false)` — never a
logout-driven `resume` — is what releases it. The owner's stop outlives it the same way: it is captured even when the
queue is empty, restored before any activation is installed, holds the restored activations and the goal's nudges, and
is released only by the owner's next work. The companion menu takes no hold: the world and the companion keep running
while it is open, and it shows the hold reason as one row. `TaskPersistenceCoordinator` decodes the versioned
execution document, attaches event listeners before notices, rebuilds only tasks known to the current registry, and
rejects work whose actor or ephemeral spending authority is no longer valid. A trust change — from the command, the
owner's confirmation or the companion menu — reaches the companion through `CompanionSessions.authorityChanged` →
`ExecutionCoordinator.revalidateAuthority`, which rechecks the running, frozen and waiting (`pendingRestoredTask`)
jobs through their step factory's own `authorized` and cancels a job whose grant is gone with `the grant behind this
work was revoked`; `resumeFrozen` and `startRestoredTask` repeat the same check at their own boundary, so a preempting
task or an owner's return cannot hand back authority the owner withdrew.

Acquisition budgets cooking fuel the way execution burns it: `WorldScan` carries the runtime's per-item burn table
(`world/item/FuelTimings.burnTable`, the `COOKING_FUEL` component, cached per recipe manager) into `WorldFacts`, and
`ObtainPlanner.addFuel` reserves `ceil(crafts × recipe cook ticks / burn ticks)` of the cheapest obtainable fuel — the
legacy one-per-eight estimate only when the table does not know the fuel — while a campfire recipe needs none. A fuel
the runtime knows is a candidate only when it is already carried or in a known container, so a data-pack fuel is
usable without every registered fuel multiplying the bounded search. A cooking step also carries the output the plan
chose: `ObtainStep.Smelt` passes it to `SmeltTask`, which refuses the selected station before loading anything when
that station's live recipe for the input names another item, so a data-pack reload between planning and activation
leaves the input in the bag instead of spending it on the wrong result. A different eligible station is still accepted
when it produces the same output. A recipe's own returns are part of the pure model: `Recipe.remainders` names the
item each slot hands back after one craft (a milk bucket leaves an empty bucket), `RecipeIndex` fills it from the
item's `getCraftingRemainder()` for crafting recipes only and only where the accepted items agree, and `ObtainPlanner`
credits each craft's returns to the simulated bag, so an order for several cakes plans one bucket refilled again
instead of a new bucket per cake. A slot with an unknown or differing return records nothing and keeps the full
quantity.

Material the work still needs is not path material. `ExecutionCoordinator.refreshMaterialReserve` composes one
`MaterialReserve` on a transition and at most once a second: the remaining queue jobs through `PlanMaterials` (block
ids resolved to their drops by `PlanMaterialSource`, so `mine_blocks minecraft:stone` reserves cobblestone) and
through `PlanIngredients` (the carried ingredients a step's output will consume, resolved from the level's recipes
with the first recipe its carried slots can fill, one recipe level), and the running task's own `Task.materialNeeds`
(a mining job its remaining target, an obtain job what is still missing), the larger of the two per item. A parked
activation contributes its `materialNeeds` and `travelMaterialNeeds` to the same composition, so a stage set aside for
an intervening routine job or a world unload keeps what it reserved until its activation ends; a resource search also
reserves the effect supply its departure check counted while the stage runs. Survival respects it: `GetFoodTask` will
not cook a committed raw item or bake committed wheat while another option exists, and when hunger leaves no
alternative it feeds itself from the committed stock and names the override in its result summary.
`MaterialPicker.takeCheapest`/`count`/`cheapestPrice` skip reserved stacks and `Scaffold.surplus` honours the larger
of the blueprint's need and the plan's, so a pillar or a support fails with the reserved item named (the catch
platform names the reserve without the count) instead of eating it; `Navigator` then searches with fewer placeable
blocks and prefers the existing `DIG_ASCEND` route, and the model decides whether to mine more or gather something
else. Before an automatic resource descent, the journey retains the last verified stance and checks that a return is
admissible with live loaded route evidence and supports left after the work reserve; if the exit is unknown or
blocked, the descent is refused and cargo stays with the companion.

A hand-over the companion performed is evidence. `GiveItemsTask` counts the bag and both hands only — a matching stack
on the ground is not delivery stock and must be collected first through `pickup_items` — records each dropped stack in
the companion's `DeliveredLedger` together with the owner's stock at that moment, and `CompanionGuardFacts` answers
three distinct questions: `ownerOwnedItems` reads the owner's inventory alone, `handedOverItems` counts ledger entries
after the goal was set, and `pickedUpItems` counts only the stock the owner gained over their baseline at hand-over
time. The ledger keeps its newest 32 entries as the recent window and, beyond that, an entry while a live goal
criterion still names it — the criterion's item and its `after` tick at or before the hand-over — up to 128 entries in
total; a save-time prune (`CompanionBodyCodec`, through `DeliveredLedger.prune`) drops evidence once its last
reference ends, an entry older than the criterion's cut-off is never credited, and `DeliveredLedgerSave` writes the
bounded, versioned document under `DeliveryEvidence` with the body, so a live goal keeps its proof across a reload.
The legacy `delivered` guard keeps its old meaning — owner inventory or a live drop — so saved goals still evaluate,
while `handed_over` proves a fresh delivery and `possesses` answers an explicit possession question. Its optional
`strict` mode requires the requested owner count in addition to `retain`, rechecks stock immediately before transfer,
and preserves carried items when the owner cannot be reached; calls without `strict` keep legacy partial delivery. A
batch order gathers shared raw materials once, then uses strict per-item handovers so the companion's retained share
is not accidentally spent. `OrderIntent` and `GoalCoverage` keep the owner's measurable order on the goal
(`Goal.order`, parsed by `Goal.intent()`): `set_goal` warns when the criteria leave a requirement uncovered, and one
admission rule covers both `queue_add` and automatic planning — the planner passes the order it is planning for
through `QueueToolAccess.orderForNewPlan` (a linked goal's own order, or the owner's live order with the request as
fallback), so a proposal that omits a requested delivery is refused before a job starts. The linked goal's criteria
that already hold shrink that order once, in the admission step (`GoalCoverage.proven` then `GoalCoverage.residual`):
a recovery plan for the missing item is admitted, while a partially proved count still owes the rest and an unmet
criterion never counts as delivered. Only an order that actually asks for an item counts: a bare noun in a goal label
names a thing, not a requirement, and a companion-only share is proved at completion rather than demanded of every
plan. `PlanPathWalk` reads a plan's delivery along its executable paths rather than over the flattened tree: each path
is walked in plan order, a producer adds its whole count to the stock, a `give_items` step spends its owner count from
that stock and then applies its `retain` floor, and a conditional promises the poorer arm's delivery and end stock
because a successful run may take either arm. Work after a branch belongs to every path through it, and a repeat's
body is never counted because `until` is evaluated before the first iteration. The retained share an order asks for is
compared with that end stock, so surplus gathered and not handed over counts and a floor never stacks into a larger
promise. A build is admitted and proved at the place its plan will build it: a build order needs a `build_structure`
step even when it names no parts, `GoalCoverage.sitesOf` reads the step's `x, y, z` and optional `dimension` into the
order through `OrderIntent.withBuildSites`, and completion needs a `BlockAt` criterion at that same place — a wall
that already stood elsewhere proves nothing. A site is bound to a world: `GoalCoverage.sitesInWorld` fills the
companion's current dimension into every build step that names none, at the three places a site is recorded, so the
same coordinates in another dimension never prove the build, and a site saved before worlds were recorded stays
unbound with the older coordinate-only rule. A criterion a goal sets is likewise bound: `GoalTools` fills the
companion's world into a `block_at` criterion, refuses one that names a different world, and the same world check runs
in `GoalCoverage.checkProof`. The place outlives the plan: `GoalBoard.linkPlan(goalId, planId, sites, owner)` records
the sites on the goal itself (`Goal.sites`, persisted by `GoalSave`, the world written only when bound), a later plan
replaces it, and `releasePlan` keeps it, so a released or reloaded goal still proves completion at the intended place
instead of accepting a block that happened to match. A declared goal stage is admitted against its own `done_when` rather than the whole order: an item-delivery
guard requires that delivery, `block_at`/`block_within` requires a `build_structure` step, `has_item` remains a
completion fact proved at the stage boundary, and a plan without a declared stage keeps the full-order build
requirement. An unnamed build in a `Missing` description is reported as "the building", and the
`QueueTools.admitOrder` refusal hint names `build_structure` for a build gap instead of item delivery or
retained share. The link also records the companion whose own queue holds the
plan id (`Goal.planOwner`, persisted by `GoalSave`): a sibling reads that plan as running on the named body instead of
queueing a second copy under the same number, and only the owning body's plan end frees the goal. An order that was
never linked to a plan keeps the older rule that some block criterion must exist. `finish_goal` refuses `done:true`
until every requirement is covered and every criterion has a check the world can evaluate.

Delivery receipts distinguish missing stock, stock reserved for the companion, owner availability, blocked routes,
reservation failure and failed drop creation. The queue retains the requester's principal and checks access at
activation. The task resolves the recipient from the companion's owner.

Free-time speech uses the pure `CompanionSpeechPolicy` at the existing brain and shift-report boundaries. Outcome-only
turns retain their permitted learning tools but do not narrate; direct player replies remain owed, cancellations stay
in task history without a model request, and a blocker with the same `ShiftBlocker` key in retained shift history is
not reported again, so the same cause on another tree or another tick stays silent. An unchanged plan authority
blocker gets another model turn only after its five-minute cooldown; the queue keeps the pending step visible. A
teleport, a dismissal or an owner stop bumps the owner's plan epoch, so a late planner reply is neither queued nor
allowed to end the shift it was planned for. Closing a shift releases the request still with the provider for it — the
driver invalidates planning on the one path every shift end goes through, whether the deadline ran out, the owner came
back or paused, or the shift was interrupted — so a draft that can no longer apply stops retrying and frees the
planning slot for the next shift instead of holding it until the provider answers. A free-time plan is recognised by
its `free time: ` goal prefix even after the in-memory mark is lost to a restart, and `freeTime.allowBuilding` is
enforced at both boundaries a step can pass: `PlannerInputFactory.denied` and the free-time enqueue keep every
building tool out of what a shift may plan or queue (`stay`-style self-care is not construction and stays), while
`QueueDriver.autonomyAllows` refuses an already-queued or re-emitted building step at emission and
`ExecutionCoordinator.startNextQueued` refuses it at activation, cancelling the plan with the refusal instead of
deferring it; owner work is never withheld. `CompanionBrain` opens a bounded in-memory announcement hold for a
response carrying guarded prose or announcing tools (`queue_add`, `queue_plan`, `assign_task`, `give_items`,
`request_plan`, `share_items`, `request_team_item`, `tell_teammate`), releases it after the reply line is delivered,
and cancels it on correction, preemption or cancel; stop, stopAll, clearQueue, pause and death clear or cancel it.
While held, `ExecutionCoordinator.startNextQueued` and idle default activity wait, admitted work is tracked within
the hold so preemption cancels it through the normal queue, and the hold expires after `ANNOUNCEMENT_HOLD_TICKS = 400`
without persisting anything; active work, combat, self-care and reflexes are never gated. Client speech stays a serial
FIFO, the server line precedes activation, and staged steps space orders with `queueMs` still logged by `SpeechRuntime`. The building tool names come from the catalog groups and a registration's
own `QueueTraits.building()` mark (`PlannerScope.buildingTools`), so a new placement tool is covered without a second
list; `use_block` is excluded because opening a door is not construction, and a farming tool that only sows or stores
into an existing chest is not marked. The autonomy mark and the shift's own plan link are recorded inside the enqueue,
after the plan exists but before its first job can be activated: a first step whose factory refuses synchronously then
settles the shift that owns it with the concrete failure, instead of leaving a plan nobody owns for the owner's
recovery path and a shift that reports its plan vanished. Only a shift still waiting for a plan adopts it there, so a
late answer cannot re-link a shift that already settled or moved on. `FreeTimeDriver` includes recent failure evidence
in planner input and renders fixed reports through translation keys: a missing support, a named protected place and an
unclimbable tree each have their own line, and anything else keeps the generic one. Every shift emits `shift.start`,
`shift.end` (with the diagnosis kind and detail) and, when the owner is told, `shift.report`; a direct owner line is
also written as `assistant.direct`. Away summaries retain those keys and primitive arguments in the existing bounded
string list, so the owner's client locale resolves them on return.

### Mood, bond and the outline

`PlaceProtection.inPen` treats animals inside an owner-marked `PlaceKind.PEN` as off-limits to autonomous hunting and food searches while breeding, milking and shearing inside stay allowed; an explicit owner order is not blocked by the pen rule. `features/social/` is pure and holds the affect model. `InteractionStyle` is the owner's choice of how much the
companion says (CONCISE/BALANCED/EXPRESSIVE, one bounded clause appended to the tone line, never a permission).
`MoodModel` turns observed facts into one of six faces with
hysteresis — ten ticks of danger before it turns `WORRIED` and twenty quiet ticks before it lets go — while `pulse`
and `cue(SpeechCue)` add a bounded eighty-tick reaction to a deed or to something the owner explicitly said. `CompanionEntity.updateMood` counts only a real active task as work: the default `follow` activity is idle, so an idle following companion stays `CALM` while explicit tasks show `FOCUSED`; `ExecutionCoordinator.idleCurrent` shares that allocation-free rule with `CompanionBody` and `CompanionEntity.idle()`. With `idle_gestures` enabled, `CompanionBody.tick` plays a bounded occasional nod or head shake (8-20 s cooldown, `Emotes` through `CompanionFacing.aim`) only while idle, still, grounded and free of work, combat, sleep, riding, held looks or reply turns; movement or work cancels it. The face
is the only synced value: `DATA_MOOD` (`CompanionEntity.syncedMood`) reaches every tracking client, and
`CompanionRenderer` draws one mark above the head and, for the owner's own companion farther than twelve blocks or out
of sight, sets the render state's outline colour so the vanilla glow pass traces every model part; the owner is found
through the synced owner id (`DATA_OWNER`). The outline switch belongs to the world, not to the client: it is stored
per owner in the world's `CompanionLifeData`, synced as `DATA_OUTLINE` (`CompanionEntity.syncedOutline`), starts off
in every world, and is changed only through the typed CONTROL `ToggleOutline` request sent by the companion menu's
Settings tab or the **Companion outline** key. The decision itself is the pure
`presentation/companion/CompanionOutline.shouldDraw(...)`, so the rule is unit-tested without a frame. The roster's
leader selection is mirrored to the client as `DATA_LEADER` (`CompanionEntity.syncedLeader`); `CompanionRenderer`
puts a star before the leader's name tag and `CompanionManager` refreshes the flag when a body registers, is promoted
or leaves the roster.

Every server tick a living companion picks up the drops it touches the way a player does: `CompanionPickup.collectTouched` scans the player pickup box (the body's bounding box inflated by 1.0, 0.5, 1.0), honours the vanilla pickup delay and target UUID, keeps the companion's own throws out, and moves only what the bag accepts, leaving any partial remainder on the item entity. A task whose own drop sweep must stay authoritative declares `Task.ownsDropCollection()` and suppresses contact pickup while any attached runner runs it, so receipt-attributed handoffs and filtered pickups keep their exact counts; an owner's throw taken at contact uses the gift path so gift tracking and the nod still happen.

The owner's gift is a physical errand, not an inventory write: `CompanionPickup.ownerGifts` finds the owner's own
throws that are on the ground, past the vanilla pickup delay and not the companion's own drops; when the companion is
idle and not paused, stopped, held, fighting or sleeping, it starts a quiet `CollectOwnerGiftTask` for the nearest
eligible one. That task walks within `REACH` of the drop, waits out the delay there and calls
`CompanionEntity.takeOwnerGift`, whose server-side helper moves only what the inventory accepts and records the gift
only for the moved share. An unreachable or unaccepted drop is left in the world, and the errand is bounded by
`MAX_TICKS`. Failed attempts are remembered per drop in `OwnerGiftRetries`: an unchanged drop waits
`DEFAULT_COOLDOWN_TICKS` (100 ticks), is skipped while the bag has no room for its stack, and is tried at most
`DEFAULT_MAX_ATTEMPTS` (3) times until the drop's stack signature changes or it disappears.
`CollectOwnerGiftTask` reports `affectsMood() == false`, so its outcomes never pulse displeasure (a successful pickup
still records its bond deed through `noteGift`).

The bond is owner-private and never an accessor. `BondLedger` counts only deeds — shared work, a gift past its
previous peak, a rescue, and an owner hit outside a mob fight and at most once per 30 seconds
(`BondRules.ownerHitCounts`), charged against the daily cap — with one point of decay per elapsed game day;
`CompanionEntity` keeps a transient tick of the last counted owner hit for the cooldown and `bondTier`/`bondReasons`
apply `BondRules.forDay` before reading, saving the decayed ledger when the score or daily counter moved;
`BondRules` holds the windows that decide whether a deed counts, `BondState` is its save shape, and
`BondPrompt.line` renders at most 160 characters of tier, mood and newest reason into the prompt's dedicated
tone/continuity section (`DefaultSections.social`) for the owner only, independently of `memory.enabled`; its
continuity block keeps its own memory guard for remembered preferences. `MemoryBook.bond`/`putBond` persist it inside the memory record (part of format 8), so it survives death,
respawn and a restart, and `/friendai social status` shows the same three reasons to the owner.

### Speaking first

The companion answers by default; it may also start a line, and only about a fact.
`server/agent/social/SocialDirector`
runs once a second from `ServerTickPipeline`. It stays silent until the owner's language has been learned from an
owner message; while language is unknown it leaves happenings unconsumed so they can be delivered afterwards. Once
known, it reads the owner's happenings journal — a death, a respawn, a change of dimension, a return after half an
hour, an announced advancement, each recorded by `HappeningFeed` from the Fabric events the server already receives
(the advancement rides a one-line mixin because Fabric has no such event) — and, when the owner is near enough to hear
it, in the same dimension, not in a fight, not hurt and not holding an open container, posts one
`BrainEvent.SocialOpening` for the newest entry nobody has spoken about yet. An entry is marked spoken only when that
line is actually posted, so a quiet window, a fight or a hold cannot swallow it. A line nobody could hear is held for
6,000 ticks and then dropped once. During an active owner job, advancement and low-priority facts are held and
ordinary
topics wait; urgent facts remain eligible, and passive following does not count as an owner job. An ordinary topic
also waits 200 ticks after a job ran or its result was posted (`ConversationCadence.mayOpenTopic`, fed by
`SocialDirector.workReported` from the session's task-event sink) and while the brain has pending work, so a work
report gets a turn of its own with its tools instead of being batched with an opener. Two lines never come closer than
1,200 ticks; a death already spoken about is never
repeated. When there is no fact to tell it may open a subject of its own: `SocialDirector` first offers facts the
owner stated about themselves — a `PROFILE`, `PREFERENCE` or `PROMISE` whose subject and author are the owner — and
`SocialTopics` renders each one with its source named ("You told me earlier: …"), so a recorded claim is never
presented as something the companion witnessed. `TopicCandidates` picks the first candidate `TopicRing` has not
raised that `BannedTopics` allows and the cadence's question policy permits; the ring stores a stable `fact:<id>` for
a
record and the opener text for the bank. When no grounded candidate passes it falls back to `TopicBank`, whose
structured intent descriptors carry question policy and assert no past event or unseen place; `SocialTopics`/
`CrewTopics` carry structured source descriptors and `CombatCommentary.dangerFact` returns a structured
hostile-group fact so the model phrases the line in the owner's language. An empty result is
silence: no event, no remembered key and no cadence charge. While the owner is near and free, an active owner job or a
free-time shift may also carry one casual owner-facing line, chosen by the pure `OwnerConversation` policy (closed
kinds `SMALL_OBSERVATION`, `USEFUL_TIP`, `LIGHT_JOKE_OR_STORY`, `QUESTION`, `CASUAL_REMARK`; eligibility from scene,
work/free-time state, fresh-work-report and pending-work flags, recent owner engagement, both speech switches and
`InteractionStyle`; per-kind cooldowns for jokes/stories, tips and questions). It is spaced by the same
`ConversationCadence` scene gap and `mayOpenTopic` quiet window. `OwnerSmallTalk` builds bounded English intent
descriptors only from verified facts (biome, day/night, rain, dimension, current tool, carried item, free-time
state); a missing fact produces no candidate, and neutral `TopicBank` questions may fill the question kind. The
descriptor rides the ordinary `BrainEvent.SocialOpening` with its `kind`, still words-only and `[silent]`-refusing.
A work or free-time transition feeds `workReported` once instead of on every look, so a fresh report silences the
next 200 ticks while a long job or shift can still get one remark. The idle path keeps facts, owner-stated subjects,
`OwnTopics`, the bank and the story bank; journaled facts and urgent news remain eligible during activity, and a
deferred routine fact holds the line instead of mixing with casual chatter. Two safe idle companions of the same
owner may still exchange one short local teammate opening under the same cadence; during an active job or free-time
shift the two audiences alternate through the cadence's `prefersTeammate` preference so they never double up: a
working, hungry, hurt, held, sleeping, travelling or threatened body is never chosen, and offline exchange
still requires `freeTime.whileOffline` and routine speech. Speakers and teammate partners rotate by least recent
participation with distance and stable identity breaking ties. A teammate opening is grounded in verified crew
receipts
and `GoalStatus.DONE` goals through `CrewTopics`; active, blocked or abandoned goals and owner-only statements never
become crew topics, and the shared topic ring consumes each grounded story once. The chosen
identity is committed only when the event is actually posted. A taste is learned only from a real reaction: in the
owner-facing question's answer window `SocialRelevance` classifies the owner's line as engaged (an affirmative or a
word shared with the question), rejected (a refusal that refers to it), or unrelated, and only the first two teach
anything — an unrelated work order that arrives while a question waits no longer counts as liking the subject. Both
the ring and the taste learned from answers live in
the owner's versioned `SocialMemorySave` record (`infrastructure/persistence/social/SocialMemoryStore`), which also
carries the bounded pair bonds of verified teammate deeds (`TeammateBonds`), loaded on first
use and saved whenever they change, so a restart neither repeats a subject nor forgets a preference;
`SocialDirector.teammateBondScore`/`teammateBondLine` advance stored pairs to the current game day through
`TeammateBonds.advanceDay` (one point per elapsed day, daily counter reset) before reading and save when decay moved
a pair.

A chatter-only batch carries no tools at all: when a `SocialOpening` is batched with nothing but a world notice, a
taught-run outcome, a stop or a successful report, `CompanionBrain` sends `List.of()` schemas and an empty tool-name
set for the turn, so the model can only answer in words. A batch that also reports a failure, a blocked plan, an idle
goal or a shift keeps its tools: the model is never told to repair a plan with nothing to repair it with. `ReplyGuard`
strips the `[silent]` sentinel, ids, coordinates and repeats, and also drops a tool call the model typed into its
message body instead of returning it as a call (`<tool_calls>`, `<invoke>`, `<parameter>`, the `antml:` spelling, the
`<function=name>` form, bracketed pseudo-calls such as `[call team_status]` or `[tool team_status]` matched only
with an identifier inside so ordinary bracketed prose stays, and chat-template tokens such as `<|im_end|>`); a reply that was only markup becomes silence
and
is remembered as the sentinel. A late reply dies on the generation counter like any other. The
owner switches it off with `chat.ambientSpeech` (off means the companion answers only) and reads the state with
`/friendai speak status`.

A question the companion started on its own is stored by `CompanionBrain` as a
`PendingClarifications.Kind.SOCIAL` entry for both `Audience.PUBLIC` and `Audience.PRIVATE` when the line is
delivered, so a short owner reply in typed chat or private voice routes back to the asker through
`ConversationRouter`'s pending-question precedence instead of the nearest sibling. Answering in one channel closes
both copies, and the continuation keeps the answer's channel, so a private voice answer never becomes a public line.
A new owner line to someone else, an owner stop, dismissal, transcript clear, logout or a dimension change clears
those social questions; TTL expiry remains the backstop, and the existing conversation focus bounds the exchange.

The current owner's conversational request can change crew-wide routine speech through `set_companion_chatter`. The
brain offers the control only on an owner's current turn, and the server applies the preference to the existing owner
social record. The preference gates routine speech at delivery as well as at ambient event selection. Direct replies,
urgent happenings and blockers remain eligible. Ordinary happenings and openers wait for a lull across the crew.
Delegated results retain their per-companion evidence and share a single crew outcome, with a routine success
available through `team_status`. Each brain turn reads at most two diagnostic log pages and uses the returned evidence
in a final words-only response if the model keeps asking for logs.

Crew talk uses the normal addressed turn and speech paths. The two roster bodies must be live and within hearing range
of one another in the same dimension. The nearby owner sees the exchange. A short exchange is tracked per teammate
pair by `TeammateConversations` (at most six addressed lines, a bounded prior-line context, one pending responder, a
1,200-tick span, closed by a final reply, silence, expiry, owner speech or stop). A question may read the recipient’s
current work or inventory and answer with a statement or one clarification question (`expects_reply=true`), which
starts the other body’s turn with the earlier lines quoted as context; the owner’s own line cancels a running crew
turn and clears the exchange, and another teammate never sees its history. An idle pair can start a casual exchange
within the existing social cadence. A leader's accepted assignment has an audible in-world exchange, and a request
from the current owner can use share_items or request_team_item (with `deliver_to` for a relay) to start the existing
physical throw and receive pair for up to six concrete lines, starting with carried stock validated as all-or-nothing.

### Death and respawn

`CompanionEntity.die` drops first and captures second. `dropEverythingAtDeath` empties the 27 inventory
slots and the six equipment slots onto the ground at the death spot and clears them in the same pass, so
neither the replacement body nor vanilla's own loot path can hand out a second copy; the
`dropCustomDeathLoot` override stays empty for exactly that reason. `CompanionEntity.saveCarry` then
writes what is still body state — XP, combat settings, pace and the bounded `SavedExecution`
document parts (the shared body codec also writes the hunger fields, which a revival ignores) — into
an inventory that is now empty. `CompanionManager.deathOf` adds the dimension,
position, cause, killer and game tick, the UUIDs of the item entities the death spawned, a stack list as
a fallback and a `unrecoverable` flag for lava, fire and the void, and `CompanionCarryData` (world
`SavedData` `friendai:companion_carry`) stores that record with a capped death log under the owner UUID.
Furnace jobs and station leases are not saved by the entity; the manager copies them in memory for a
respawn in the same session.

Going back is `RecoveryReflex`, ticked beside the fire and self-care reflexes: an idle or following body
fetches drops within 24 blocks on its own, and only with `freeTime.enabled` once they are farther away.
It interrupts the runner the way a reflex does, and `RecoverDropsTask` re-checks the dimension, hazard and
the 5,400-tick deadline (vanilla `ItemEntity` lifetime is 6,000), walks to the site with the normal navigator and
only then runs one bounded round that collects the recorded entity ids through `DropCollector`; it reports
"recovered N of M stacks" and clears the record only when the site is resolved or the trip is explicitly abandoned,
so a partial round leaves the rest to a later attempt.
`recover_drops`, `dropped_items` and `forget_drops` expose the same state to the model; the last one sets
the per-owner refusal that both paths honour until the owner reverses it or the next death clears it.

`CompanionManager.tick` replaces the dead body after its unload callback, building the new entity
with the owner, the stored name, the skin store and the bed/shared spawn; a shared spawn that is not a free
standing cell (a desert spawn inside sand) moves to the nearest free surface cell within eight blocks
(`CompanionManager.surfaceSpawnSpot`), so the new body does not suffocate at once. It registers the entity,
drops any brain that still points at the dead body (`CompanionSessions.onEntityReplaced`, which bumps
the old generation), applies the saved body (`CompanionEntity.restoreCarry` →
`CompanionCarryCodec.read`/`CompanionBodyCodec.read`, so the queue, plan cursors and eligible task
checkpoints restore through `TaskPersistenceCoordinator`); the revived body comes back at full health
and hunger (`HungerModel.reset`, `setHealth(getMaxHealth())`), not with the food it died at, and the
pending body is cleared. Auto-respawn off and hardcore keep the record instead: the next `summon`
applies it, and
`dismiss` clears it because dismissal already drops the inventory. A restored free-time plan keeps
its id and `free time: ` goal, so `FreeTimeDriver` reopens the shift; the driver ignores a
`isDeadOrDying()` body so a zero-health corpse cannot trigger a reflex that cancels it. Free time keeps one shift and
one
pending choice per permanent companion identity (`FreeTime.companionShifts`, `awaitingCompanions`): every loaded body
of a released owner is driven on its own, with its own planner request, plan link, status, director budget, backoff and quiet spell, a blocked or
unloaded sibling does not strand the others, duplicate work is refused across siblings, and an owner stop closes every shift.

### Bundled companion skins

`CompanionManager.create` chooses a random `BundledCompanionSkin` for each new companion. The seven palettes share the
same face and differ in clothing color. The body codec stores the palette by name in both the entity save and death
carry, with the original green palette as the fallback for older saves. The renderer uses the synced palette while a
custom skin is absent or loading, and clearing a custom skin reveals the companion's assigned palette.

### Companion menu

The companion strip spans the window above the navigation rail and content. Its tabs are focusable widgets with full
names and status in tooltips. The selected companion keeps its own last page and unsaved controls while this screen is
open. Switching companions clears the old snapshot and waits for one confirmed for the new selection before showing
page widgets. The `friendai:control.snapshot_target` capability adds the effective companion identity and selection
request ID to the snapshot. Correlation survives a throttled immediate reply, a later roster request, and rapid
switches
back to the same companion. On a connection without the roster the menu opens directly to the primary. Memory, skills,
places, maps and trading catalogues retain their owner scope.

The client subscribes with a typed CONTROL-family request frame; `ProtocolRequestDispatcher` passes the authenticated
request to `DebugStream.openMenu`, which subscribes the player and sends the first snapshot in a
`ProtocolViewS2CPayload`. `UNSUBSCRIBE` goes through `DebugStream.closeMenu`, the same path a disconnect and the
ten-tick sweep take. The map tab receives its own bounded CONTROL frame (operation 129): `TerrainMapView` carries at
most 128 seeded, spaced cells plus 32 sites and 32 roads of the player's current dimension, never the full grid;
`TerrainMapProtocolCodec` bounds the frame and `MapTab` draws it; the record itself lives in
`features/cartography/view`, the one package presentation may read from a feature. `DebugStream` refreshes at most one
open viewer per server tick in rotation, so each menu keeps its ten-tick cadence while several open menus no longer
rebuild every snapshot in the same tick; each viewer's terrain projection is cached until its grid generation or
dimension changes or it is a hundred ticks old. `A turn in flight also reports what it waits on:
`LookaheadDriver cools down an unchanged failed speculative goal request by goal and evidence fingerprint, waking
    on material goal, stage, queue-epoch or deadline changes.
    ServerCoordination bestObjectiveWorker ranks eligible objective workers by distance to the branch target, carried
    tool condition, work experience and roster-order tie-break before dispatch.
    AutonomyFactsBuilder shares per-tick loaded-site observations (block presence, storage, ready furnaces, home
    maintenance) across siblings with a bounded cache cleared on tick change or owner invalidation, keeping each
    body's inventory and conditions separate. DropIndex uses a larger bounded loot sample count so low-probability surface-plant drops are indexed reliably
    and local reachable grass competes ahead of unrelated crop exploration.
    CompanionBrain ends a silent recovery turn locally when its replacement plan was already applied, without extra
    model calls, while failed repairs and owner-facing acknowledgements keep the follow-up path.
    LocalOrderExecutor accepts exact counted gathering phrases through LocalResourceOrders, resolving one unique item id
    and starting the existing obtain/handover tools without a provider call while ambiguous lines stay with the model.
    CompanionBrain.turnPhase()` answers the `foundation/companion/TurnPhase` the brain set when it handed a request to
the planner (`planning`) or to the model (`waiting_reply`), `working` while it is busy locally, and `idle` once
`endTurn`, `cancel` or a correction ends the turn, so a stop cannot leave a wait behind; `SnapshotBuilder` reads it
from the brain of the body the menu shows, the CONTROL frame carries it as a stable token that the codec refuses past
its own vocabulary, and the Control tab names a provider wait in one activity row (local work keeps the existing
thinking badge). `SnapshotBuilder` builds the snapshot for the companion that viewer selected (operation 27 sets it
per connection in `DebugStream`; a missing, foreign or retired identity falls back to the owner’s primary, while a
live but unloaded one keeps its roster name and an empty panel), and a frame the encoder rejects closes that viewer’s
menu with a warning instead of escaping into the server tick. Everyone sees status and task history, and that history
is the selected body’s own (`DebugService.historyOf(CompanionId)`; every finished task is recorded both owner-wide and
under the body), so one tab never lists a sibling’s work; the brain log, prompt, perception text and tool names are
operator-only (`DebugAccess`, checked on the server). An untargeted legacy control — pause, stop, retry, queue edit,
free-time, rename, outline, creative mode — resolves the selected body through
`CompanionRosterRequests.menuActionBody`. With no explicit selection the controls address the primary. A selected
unavailable or retired identity cannot redirect these mutations to a sibling. The Memory and Places tabs send typed
MEMORY and PLACES requests and receive correlated protocol views; rename and delete use typed place operations. The
companion strip sends typed CONTROL roster requests (operation 20 (`Roster`); create is 21, call, dismiss, rename,
stop and teleport per identity are 22-26, and selecting which companion the menu shows is 27) and receives one bounded
roster page per request as CONTROL operation 130: `RosterPageView` in `features/companion/view` carries at most 32
rows in creation order, the owner's counted slots and quota, and a cursor, and `RosterPageProtocolCodec` caps the
frame at 16 KiB including the header. `RosterTabModel` in `presentation/companion` owns the selection, the correlation
with the request it was sent for and the restart of pagination when a continuation reports a changed membership
revision, so a late page never replaces a newer one or reselects a companion the owner left. The owner's crew plan
uses the same correlated CONTROL-view pattern: `ControlRequest.Team` (operation 29) and `StopTeam` (operation 30) are
gated by `friendai:control.crew`, `ServerCoordination.teamPlan` derives one bounded `TeamPlanView` from the active run
or last receipts, `TeamPlanProtocolCodec` sends it as CONTROL operation 132, and `TeamPlanTabModel` plus the Tasks
tab's Crew section render the worker rows, verified counts and a Stop button; a Stop request acts only on the caller's
own plan and no chat notice is added. Every named action resolves the exact `CompanionId` through
`CompanionRosterRequests` and never falls back to the primary: a missing, foreign or retired identity is a typed
refusal, and a rename needs no live body because the roster holds the address. The server answers a roster page and a
create through their own limiters (a page is read-only; a create spawns a body), and every other named action passes
the shared control limiter.

### Instruction skills and self-teaching

`SkillService` captures the authenticated caller, current message/task, turn kinds, memory description/profile and the
effective builtin/global/owner skill records before provider work starts. `CompanionBrain` captures one
`SkillTurnSession` per turn; `CompanionSessions` enriches normal/free-time planner inputs through `PlannerAdapter`. A
planner consultation assembles its instructions, profile and description as the principal the input was built for —
the request's caller, or the repaired plan's own principal — while provider settings stay scoped to the owner; the
proposal is applied as that same principal resolved from live owner and trust data, so a grant withdrawn while the
provider answers cannot queue or repair work. Selection is explicit request, always-on, turn-kind match, then literal
trigger; within one tier owner/model records precede builtins, then ID order breaks ties. Disabled/pending records
never qualify. A recovery turn — a failed or blocked plan — adds that plan's failure lines to the text the triggers
match, so the repair advice reaches the model on the turn that needs it while ordinary chat keeps the smaller
selection. The instruction slice is at most `min(skills.promptBudget, agent.promptBudget / 5)` (4,096 characters by
default, still capped when the agent budget is unlimited). The packaged catalogue holds up to 64 builtins, including
`skill-authoring`; the index loaded by `BuiltinSkills` is the authoritative list, and every builtin title key is
derived from its id by one convention (`BuiltinSkills.titleKey`). Whole cuttable sections lose to mandatory rules.
Final included IDs/character costs and provider token usage are operator diagnostics.

`use_skill` delivers an eligible explicit instruction once and displaces automatic guidance if needed. `list_skills`
returns one bounded page of the owner's catalogue (id, name, source, activation, version, enabled state and a one-line
description, never a body) and `skill_help` returns the shipped `skill-authoring` procedure plus limits generated from
constants and config; both are owner-only reads available on every turn, while writing stays gated. Accepted terminal
goal transitions and finished shifts post a `SkillOutcome`; only that outcome turn offers `manage_skill`. A guest sees
only the public builtins `verification`, `trade-etiquette` and `social-and-privacy`. The server rechecks
owner/source/outcome/generation, six writes per rolling hour and two per outcome, persists the ledger, and requires
owner approval for new model records by default. Cancel/dismiss/logout invalidate the brain context. Personal facts
still use `remember` and the existing five categories. A skill cannot execute text or alter a tool's AccessLevel.

`SkillsViewStream` sends only the authenticated sender's paged catalogue and requested body. Its periodic view is
rebuilt and sent only when the data revisions, query, selected body or enabled switch changed since the last
delivered view, or on an explicit request, so an idle tab sends nothing; a rate-limited refusal does not mark a view
as sent. The Skills tab and the
Description editor share bounded server actions with `/friendai skills ...` and `/friendai description ...`. Global
writes require the separate operator command branch; they grant no access to other owners' books. Client saves carry
request IDs so cached/unsolicited views cannot acknowledge a newer draft. Editor screens keep the menu subscription.
Known configured secrets are checked again before prompts, views and exports; raw skill tool arguments/results are
omitted from logs.

### Configuration

`ServerRuntimeFactory` builds the service graph for one `MinecraftServer`; the lifecycle registry removes it before
idempotent close. `ServerServiceGraph` loads `config/friendai-server.json` through `ConfigStores.server`. The client
uses `ConfigStores.client` through `ClientConfigurationCoordinator` for `config/friendai-client.json` and the same
server factory for editable integrated-server settings. Supported old schemas traverse the complete adjacent migration
chain on a JSON copy, deserialize and validate, merge defaults while retaining unknown fields, create a unique
versioned backup of the exact source bytes, check that the source has not changed, then replace atomically. Backups
and replacement bytes are flushed before replacement. Server `persona` becomes `description`; client legacy
recognition/provider layouts and voice prefixes become the current voice schema. Explicit resource permissions and
observation radii are retained. Failed upgrades preserve the original and block writes; reloading retries.
Unknown/future versions use server defaults in memory and remain read-only. The screen owns widgets and drafts, while
the coordinator validates/persists and the integrated adapter schedules apply on the server thread.
`ServerConfiguration` resolves the config and publishes one immutable `ServerSettings` snapshot per server before
notifying loaded task runners. Active tasks retain their start snapshot; tasks created after a reload use the new
settings. `ServerConfig.activeProfile` → `toLlmProfile` → `LlmClient`; a reload rebuilds the client and registry-bound
tools. Owner/world record formats are not migrated by this mechanism.

### Speech recognition

The client captures audio only while push-to-talk is held, resolves the selected provider (a `LocalSttCatalog` entry
or a cloud preset), checks readiness, and sends a typed SPEECH-family request frame only if the server negotiated that
capability. A clip-only local model (`WhisperLocalStt` or the sherpa offline transducer) transcribes the finished clip
on a worker; Nemotron uses `StreamingSpeechToText`, so `MicCapture` offers ordered chunks to a bounded queue while the
HUD shows a capped local partial, and exactly one final transcript is produced on release. `LocalSttBundleManager`
downloads every entry from its pinned revision into a staging directory, verifies each file's size and SHA-256,
publishes atomically and writes a marker; the recognizer re-hashes once per process before loading native code. A
changed, cancelled or disconnected press invalidates its partials and final callback, and each capture is one session
object, so only the operation that started it may stop the microphone and a reader that outlives its close cannot
publish into the next capture; a preview that finishes after another recording began cannot cut it short. A device
that cannot open costs no client tick: the failure reaches the capture's `opened` future, push-to-talk reports
`no_mic` once, and an armed wake word retries on its own cooldown instead of failing every tick. Push-to-talk and the
wake word share one device owner, and the wake handler stops only the capture it started. An appearance upload is
bound the same way to the session that started the fetch. The receiver captures the active session and dispatches on
the server thread; stale transcripts from an old connection are dropped. One admitted transcript produces exactly one
outcome and never silence: the client cleans and classifies the text first (`VoiceTranscript`: recognizer special
tokens removed, whitespace collapsed, blank, over the 500-byte wire limit, ready) and refuses an oversized line
without cutting it, because its last words can carry the constraint of the order; a line it cannot send reports
`friendai.voice.error.not_sent` instead of looking accepted. The server answers
every admitted transcript with `SpeechAcknowledgement` (SPEECH operation 130, server-to-client only) correlated by the
request id — accepted, too long, rate limited, no companion or too far — so the rate gate and the routing decision
reach the speaker's HUD instead of vanishing. A finished recording takes its place in `VoiceOutbox` when it ends, not
when recognition reports, so two commands spoken in sequence leave in that order even when the second is recognized
first; only the oldest completed place is sent, the next waits for the server's answer (or 3 s) and for the client's
1.5 s spacing under the server's one-per-second voice gate, at most three places wait and a fourth is refused with a
visible notice, and a place whose connection ended or whose recognizer a settings change invalidated is dropped.
`VoiceSubmission` drops a frame for anything but the in-flight request and leaves an error alone while a newer
recording or transcription owns the indicator; nothing is replayed automatically, since an ambiguous state-changing
order must never run twice. Local audio never leaves the machine; a cloud provider uploads the recording only while it
is selected. New bundles live in `<gameDir>/friendai/models/stt/<id>/`, legacy Whisper files stay in
`<gameDir>/friendai/models/`, and an unknown configured id is reported rather than replaced.

### Speech output

Streamed replies use the same family: `CompanionSpeechStreamView` (operation 129) carries `streamId`, `sessionId`,
`sequence` and `last`. Each brain response gets a process-wide unique `streamId`, so concurrent replies from several
companions never collide; the client feeds every stream to `SpeechStreamBuffer`, which tracks up to 16 streams at
once, orders and de-duplicates sentences per stream, validates each stream's session and drops a stale one, and evicts
completed streams before refusing new ones. `voice.streamReplies` buffers the sentences locally per stream when off;
stopping cancels every open stream — its buffered and late sentences are dropped, the buffer stays open, and the next
reply starts fresh — while a disconnect invalidates the buffer; one incomplete-stream notice is reported when a stream
was cut off. The client writes speech diagnostics (`speech.stream`, `speech.play`, `speech.drop`, `speech.error`) with
IDs and timing only, never spoken text. `CompanionBrain` may release a complete sentence through the existing
`ReplyGuard` before the provider finishes; the full response stays authoritative and tool calls wait for it.

`CompanionSpeaker` sends each reply as a typed SPEECH view inside `ProtocolViewS2CPayload`; the view names the
speaking entity, `chat.hearingRadius` and the companion's stable voice slot (its roster creation order, or the
permanent identity when no roster order exists), so the client applies the same bounded pitch/tempo variation across
rename, respawn and reload. Cloud providers with several compatible listed voices rotate through them by slot; a
single local model keeps the configured voice and uses the playback-rate variation. A composed teammate line
(translation key plus arguments) travels as `CompanionTextSpeechView` on SPEECH operation 131 only when the client
advertised `friendai:speech.localized`, and the client resolves that key in its own language before speaking it, so a
localizable crew line stays voiceless only for older clients. Recipients come from `AudiencePolicy`, so a private
turn's chat line and speech reach only its speaker, a typed-chat reply is public in chat but spoken only to players in
range and in the companion's dimension, and a nearby line never crosses dimensions. Every emitted line also notes its
addressee on the body: an idle companion turns toward that nearby listener — a player or another companion — while it
speaks, waits while it is walking, and lets a running task, a held look or a fight keep the gaze. A direct teammate
line also marks the addressed live listener, which briefly turns toward the speaking teammate when idle; a working,
fighting, sleeping or held body keeps its action, and other nearby companions do not react. The client’s
`SpeechRuntime` cleans and splits the text, then either synthesizes locally with sherpa-onnx
(`client/audio/LocalTtsEngine`, a downloaded Piper voice) or calls a cloud engine
(`infrastructure/speech/CloudTtsEngine`: OpenAI, ElevenLabs or Yandex) through `TtsClient` and `VoiceHttp` on a worker
thread. `SpeechLookahead` prepares the next sentence while the current clip plays, and `SpeechPlayback` plays the clip
through the chosen device, opened with a small buffer and kept open across consecutive compatible clips so a change
is heard without the device’s default delay; when **Voice comes from the companion** is on (`voice.tts.spatial`), it mixes the
clip to stereo in 20 ms blocks and ramps each channel from the previous block’s gains to the `SpatialAudio` gains that
`SpeechRuntime.tick` recomputes every client tick, so the pan and attenuation follow the player without steps or
clicks, and a spatial reply whose companion is not in the client’s level is dropped (`PlaybackPresence` decides each
tick; a centred reply keeps playing without the body). With the setting off the clip plays centred at full volume. Synthesis is off by default; the settings live under `voice.tts` in the client config.
`SpeechGate` drops a frame while recording or when it is addressed to another player and “speak for other players” is
off. Push-to-talk and the **Stop speaking** keybind stop playback. Disconnect invalidates the session token, closes
the microphone and playback, clears connection-scoped views, and makes late recognition/synthesis callbacks stale; the
worker and model downloads remain application-scoped. Native whisper/sherpa initialization is guarded to the client
environment. Only cloud engines send the reply text off the machine, keys travel in headers only, and paid requests
are never retried automatically. Cancelling a synthesis cancels the HTTP exchange and closes its response stream, so
an abandoned reply stops being paid for and cannot hold the next one; the body is read as a bounded stream rather than
buffered before its size is checked.

`voice.tts.playback` says whether the companion may use Simple Voice Chat at all: `auto` (the default; the earlier
spelling `voicechat` reads as auto) or `builtin`, which never does; the same setting lets the wake word listen through
voice chat (`VoiceChatMicrophone`). `SpeechOutput` asks the pure `PlaybackBackends.choose` for every clip. The
built-in backend is `SpeechPlayback`. The voice-chat backend is `VoiceChatPlayback`, used under `auto` only for a
positional reply (**Voice comes from the companion** on and a companion in the client's level) while Simple Voice Chat
is installed, connected and reports its sound enabled (it reports it disabled until its first-run setup is finished);
in every other case, and for the settings preview, the built-in line plays, so a missing mod never silences the
companion. The voice-chat backend resamples the clip to 48 kHz mono, applies the volume, and hands exactly 960-sample
frames to `VoicechatClientApi.createEntityAudioChannel(companionUuid)` one per 20 ms — the mod ignores a frame of any
other length and skips audio once more than 32 frames are queued — then an empty end-of-talk frame. Simple Voice Chat
plays those frames from an OpenAL source at the companion's eyes, limited to the reply's hearing radius, and fires its
`OpenALSoundEvent` for each one, which is the hook Sound Physics Remastered uses for reverb and occlusion. The channel
is local to this client: nothing travels through the voice-chat server, so other players do not hear it. Both backends
check the same `PlaybackGate` permit, the built-in one before every block and the voice-chat one before every frame,
so **Stop speaking**, push-to-talk and a disconnect silence either; audio the mod has already queued (about a tenth of
a second) still plays out. A failure inside the optional mod's API disables that backend for the rest of the run and
the built-in line takes over.

### Measuring whether it feels smarter and quieter

The numbers ride on one chain of existing objects, and they are only worth reading where that chain already leaves
text behind. A turn arrives as a sealed `BrainEvent` — `PlayerSaid`, `TaskFinished`, `TaskCancelled`, `PlanFinished`,
`PlanBlocked`, `GoalTick`, `SocialOpening`, `WorldNotice`, `SkillOutcome`, `FreeTimeShift`, `IdleNudge`,
`AutonomyNotice`, `AwayReport` or `TeamNotice` — whose
`toPromptLine` is what the model reads. `DebugLogObserver` also writes every one of them verbatim to the owner's
`DebugLog` as a TASK line (a `PlayerSaid` as USER), the raw assistant text as ASSISTANT (except a reply that is only
the silent control token, recorded only as
suppressed), each tool call and result, the provider error and token usage, a line delivered from a translation
key as `assistant.direct` labeled as a translation key (shift failure text stays log-only and conversational paths
no longer call `Speaker.say(UserMessage)`), and a reply the turn did not say as `assistant.suppressed`
with its reason. That bounded log, `TaskRecord` history (SUCCESS, FAILED, TIMED_OUT, CANCELLED) and the goal
and free-time files are the measurement surface; the Log tab and the `/friendai diagnose` bundle read the same state.

The evidence `SessionEvents.extra` builds uses a bounded set of start snapshots keyed by execution ID.
`OutcomeChecker.check` compares the matching task snapshots and reads measured item counts from task receipts.
Plan outcomes use current world facts and can verify criteria without attributing inventory changes to a task.
The checker returns at most `MAX_FACTS` (eight) and asks `GoalBoard` whether the criteria of
the goal that owns the plan hold. `Criterion` pairs text with an optional `Guard` (`has_item`, `inventory_space`,
`health_at_least`, `owner_within`, `block_within`, `dimension`, `all_of`/`any_of`/`not`, `biome`, `fluid_ahead`,
`distance_travelled`, `time_elapsed`); a failing guard and a text-only criterion both count as unmet. `FailureHandler`
turns that into the suffix the model reads: `facts:`, `diagnosis:`, `tried:`, `unmet:`, `blocker:` or the
replan-budget
notice, and `all criteria confirmed: call finish_goal` on success. A `finish_goal` call posts the terminal
`SkillOutcome` for `goal:<id>` (`GOAL_SUCCESS` or `GOAL_FAILURE`). `GoalTick` wakes an idle companion with its unmet
list, bounded blocked or unfinished team outcomes (`ServerCoordination.teamBlockers` via
`TeamAssignment.blockerLine`), and whether a `possesses` criterion asks for the owner's inventory; a goal-tick event turn
widens only its own catalogue with `TEAM` and, for a possession criterion, `INVENTORY`
(`CompanionBrain.withEventToolContext`), and an unanswered silent reminder ends silently; `QueueText` renders the prompt and status view
(`Task queue: N running, N pending`, `Blocked: #id ...`,
`plan #id "...": current <path>`) so what the owner sees can be compared line for line with the log.
`GoalBoard.finish`
takes the model's word and does not re-check criteria, which is exactly why false completion has to be observed
rather than trusted. A finished goal leaves the active list but stays in a bounded `GoalBoard.finished()` list (the
newest eight, saved by `GoalSave` and reloaded as finished, with its id never reissued), so a `goal_met` dependency
still learns `DONE` or `ABANDONED` after the goal itself is gone. A goal is released from its plan when that plan
reaches its terminal boundary: `GoalBoard.releasePlan` runs after the event's facts, so a failed attempt still
spends its replan, and the goal — criteria, lessons and budget intact — accepts the next plan, whose terminal event
resolves it again. A link to a plan no longer in the queue (a restart archived it) is treated the same way when the
next plan asks for the goal.

| Metric | How it is counted today | Where to read it |
|---|---|---|
| Verified-goal completion rate | Counter: `LoopMetrics.goalVerified()`/`goalUnverified()` per terminal goal, in the `loop: …` line. Each terminal goal also leaves one TASK line `[event] completed work outcome: GOAL_SUCCESS` or `GOAL_FAILURE`, with its `facts:`/`unmet:` evidence on the lines just above it; count the terminal lines per run. | Operator Log tab (`TASK`), `log.txt` in `/friendai diagnose`. |
| False completion claims (target: zero) | Counted and enforced: `finish_goal done:true` is refused while a world-checkable criterion does not hold, and each refusal increments `LoopMetrics.completionRefused()`. | `TOOL_CALL` and `TASK` lines in the same log; the goal's criteria before it left the board. |
| Repeated failed remedy rate | Counted: `TriedRemedies` marks a remedy spent only when a matching failure proves it ran, and `RecoveryAdvisor` reports how many spent remedies it dropped (including the build wording, which is normalised before the check); `FailureHandler` feeds that into `LoopMetrics.remedyRepeated()`, reported in the `loop: …` line. A remedy offered but never executed is not counted. | The `MANUAL` line `loop: … repeated remedies` and the goal's lessons in `goals/<uuid>.json`; `TASK` lines show a `tried:` text only once a repeat proves it. |
| Owner clarification rate | `not counted yet`. `IdleNudge` and `GoalTick` each post one TASK line, and a question is one ASSISTANT line; nothing pairs either with the turn route. | `TASK` (`IdleNudge`/`GoalTick`) and `ASSISTANT` lines. |
| Unnecessary status messages | `SocialActivity.summary()` counts unprompted lines (ordinary and urgent), held, dropped, owner and guest messages and the events `HappeningFeed` journaled, per owner, written every 24,000 ticks — ambient speech only. Replies that narrate steps are `not counted yet`. | The `MANUAL` line `social activity: ...`; `ASSISTANT` lines for the replies. |
| Time from owner interrupt to stopped work | `not counted yet`. `LogEntry.timeMillis` is recorded but neither the Log tab nor `log.txt` prints it; the stop itself is one `[event] task #N ... cancelled` TASK line and one CANCELLED `TaskRecord`. | Stopwatch from sending the order to the `cancelled` line; Tasks tab history. |
| Autonomous duplicate-work rate | `not counted yet` as a rate. Finished shifts are `ShiftRecord`s in `FreeTime.history` (capped at five: goal, ok/failed, summary) and `/friendai freetime status` prints "Finished shifts remembered: N"; nothing detects a repeat. | `/friendai freetime status`, `free-time/<uuid>.json`, Tasks tab history. |
| Recovery after reload | `not counted yet` as a rate. `TaskPersistenceCoordinator.restore` returns `RestoreReport(restored, rejected)`; every rejection is logged server-side as `Execution restore: ...`, a job whose tool disappeared is also posted to the brain as a `WorldNotice`, and restored jobs reappear in the queue. | Server log; `queue.txt` in the diagnose bundle; Tasks tab. |

**The fixture set.** Run it before and after a change on the same save copy, provider and model, `agent.promptBudget`
and `skills.promptBudget`, language, `goalTickSec`, `chat.ambientSpeech` and `freeTime.enabled`; copy the save rather
than re-summoning, and start each run with an empty owner log. Keep the `/friendai diagnose` bundle
(`summary.txt`, `log.txt`, `tasks.json`, `queue.txt`, plus `chat.txt` when chat is included) with the fixture name and
date, and compare only like with like.

1. Verified quantity goal: stand next to trees and say "Friendai, mine 3 logs". Expect one goal with a `has_item`
   criterion, then `facts: +3 ...`, `all criteria confirmed: call finish_goal`, `finish_goal done:true` and one
   `GOAL_SUCCESS`. Count terminal goals, claims made before the criterion held, and narration lines.
2. Partial completion: ask for a build or a count the nearby world cannot supply in one trip (a 3×3 stone platform
   with no stone in the bag). The gather step runs first, the log shows `unmet:` or `not proven yet:`, and nothing is
   reported as done until the criterion holds.
3. One remedy, then a blocker: ask it to reach something it cannot (a tree across a ravine, an ore behind a wall).
   Expect one `PlanBlocked`, one `diagnosis:`, one `tried:` and one `queue_edit` repair; when the repair fails,
   `blocker:` names the cause instead of repeating the same remedy.
4. Interruption: start "mine 15 logs" in a forest and say "stop" as the first log is cut. Time the stop with a
   stopwatch (entry times are not printed), confirm no later TOOL_CALL, and check the reply is one line.
5. Reload: with a plan mid-step, leave and rejoin or restart the server. Read the `Execution restore:` lines and the
   queue after rejoining; the job resumes and reports once, a missing tool produces the repair notice, and a resource
   search is cancelled as a restart victim by design.
6. Free time: `/friendai freetime on`, stay within hearing, and go quiet for a recorded hour. Read
   `/friendai freetime status`, count shifts, how many repeat a recent activity, and any failed shift.
7. Silence: with `chat.ambientSpeech` on, stay near and silent for twenty minutes. Read the `social activity:` line
  (ordinary, urgent, held, dropped, owner and guest messages), ignore one question and confirm it is not repeated
  inside the
   backoff, then answer the next one.
8. Second language: repeat fixture 1 in Russian, and open the menu in both UI languages. The reply follows the
   owner's language, the log evidence stays English, and the same guard (`has_item`) is what makes the criterion
   checkable in either.
9. Menu agreement: with a goal open and a task running, compare Overview, Tasks and Feeling with the log — the task
   line, the `TaskRecord` history and the criterion (not proven → met) must be the same state, before and after a
   relaunch.

A change counts as an improvement only when verified goals rise while false claims, repeated remedies, clarifications,
narration, stop latency, duplicate shifts and restore rejections do not; more model calls or more chat are not a gain.

**The headless half.** The nine fixtures above also run without a world, against the real `CompanionBrain` and the
policy objects it calls: `engine/src/testFixtures/resources/scenarios/` holds the JSON, `ScenarioRunner` drives it
with
`FakeGateway`, `FakeToolExecutor`, `RecordingSpeaker` and `ManualScheduler`, and `ScenarioBaselineTest` runs every
fixture twice, requires the two results to be equal, and writes `engine/build/eval-baseline.md`. The report records
the
fixture id, the revision system property (`-Deval.revision`, default `working-tree`), request count, executed tools,
spoken lines, clarifications (a spoken line with a question mark), narration (a spoken line containing a
completion marker from `ScenarioRunner.NARRATION_MARKERS`), repeated tool calls, silence, and a virtual-clock
timeline (event → first request, scripted provider delay, event → first tool call, event → first spoken line, and
stop → cancellation for an interruption fixture). The timeline separates provider delay from the fakes' zero-cost
work; in-process durations come from the durable `turn.end`, `llm.response` and `task.cancel` records instead.
`interruption` cancels the brain while its response is pending and fails if any tool or speech survives. Usage is
`FakeGateway`'s synthetic zero, never a provider measurement. Run it with:

```bash
./gradlew :engine:test --tests 'dev.friendai.agent.eval.*'
```

Checks the headless runner cannot make stay with their owners and are listed in the generated report: the actual menu
agreement is `runGameTest -Dfabric-api.gametest.filter='friendai-gametest:companion_control_tests_*'` (plus
`memory_menu_tests_*`), duplicate shifts are `FreeTimeServiceTest`, restore rejection is `QueueSaveTest` and
`active_task_lifecycle_tests_*`, and a real quantity or build is the tool's filtered GameTest.

For paired intelligence evaluation (item 596), `ScenarioBaselineTest` also writes `engine/build/eval-baseline.json`
with a format version, revision, scenario digest, clock provenance and raw numeric samples. Use
`-Deval.revision=<commit> -Deval.samples=20` for a comparable p50/p95 run; the default is two deterministic samples.
Only compare the same scenario digest, execution mode and environment. p95 is reported only for 20 or more observed
samples, and a missing stage stays null. First reply means server-side speech delivery, first action means a successful
fake admission of a declared action or a scripted plan application, and turn end is not a world completion.
Scenario expectations can require exact successful call arguments, prohibit exact executed calls, require a
clarification, bound virtual action latency and check whether the turn settled. A delayed response followed by an
owner correction exercises the actual turn cancellation. `MemoryEvaluationTest` writes
`engine/build/eval-memory-baseline.json` with labeled retrieval precision and recall and a private-fact exclusion check.
`engine/build/eval-clarification-baseline.json` counts explicit positive and negative clarification labels separately
from unlabeled dialogue, with one observation per fixture (repetitions do not inflate accuracy).
Save the baseline from the earlier revision and pass `-Deval.compare=<saved baseline.json>` on the later run to write
`engine/build/eval-comparison.json`. Changed fixtures get no numeric delta and different modes/environments are rejected.

`LiveScenarioRunner` waits for real asynchronous provider completion within the configured request timeout and
writes numeric `build/eval/headless-live-*.json` plus Markdown, with wall-clock timings, fake tools and no prompt or
reply bodies. Opt in using `-Dfriendai.live=true -Dfriendai.live.config=<server config>` and optionally
`-Dfriendai.live.samples=20` for repeated comparable samples. Concurrent correction/stop scenarios are skipped in
this synchronous headless live harness; real-server tests cover cancellation. `TeamBenchmarkTests` records raw runs,
physical standing logs and carried inventory, validates the requested item/evidence/quantity on receipts, and reports
ticks, verified work per simulated minute, failures and scoped coordinator tick cost. Its small baseline runs in
ordinary GameTest CI and writes `team-baseline-small.json`; the larger team benchmark is opt-in. Actual world success
and raw measurements are kept distinct from fake tool admissions and provider timing. The provider-free autonomy and
teamwork scenario in `TeamDelegationTests` runs the fixed-base two-companion torch build through verified supply,
physical handover, a simulated restart, one recoverable blocked placement and next-milestone progression, and writes
comparable counters plus session-stage microsecond distribution to `build/autonomy-scenario.{json,md}`.

**The real-server half.** `LiveCompanionTests` and `LiveUnderstandingTests` drive the production server, router,
planner, tool registry, task runner and configured provider in a disposable world. Opt in with
`FRIENDAI_LIVE_CONFIG=<server config>`; without it every scenario succeeds without calling a provider and prints a
`[SKIP] … needs FRIENDAI_LIVE_CONFIG` line instead of writing a report. Each scenario judges a world fact (carried
items, placed blocks, an entity, owner inventory), not the model's wording. A configured run appends a row to
`build/eval/live-<timestamp>.md` and an object to `build/eval/live-<timestamp>.jsonl` — pass, fail or unverified —
with
the submitted order, elapsed seconds, the evidence, spoken text, tool names, task disposition and provider/model
label. The report never includes the key, base URL or prompt body. `LiveGateway` can hold the first provider call at
the transport boundary; `stopWhileTheProviderIsSilent` sends the production `ControlRequest.Stop`, completes that held
call late with a tool call, and fails if the companion then starts a work task, changes inventory, adds a task-history
row or logs a tool call. A separate idle/planner event may speak after the stop; that is not the held reply and is
reported as such. `unreachableStoneIsRefused` asks for a block twenty blocks up and passes only when the block is
untouched, the reply refuses in words and no completion is claimed. `OutcomeReview` (test fixtures) is the shared pure
judge: a repeat at a different target or after changed evidence is necessary, the same failed call at an unchanged
target is a redundant retry, and a declarative line after a turn with no successful tool result is an unsupported
completion claim. Naturalness still needs a human read of the transcripts.

**The capability inventory.** `ToolInventoryTest` enumerates registrations before feature and caller filters and
writes
`build/tool-inventory.md`. It records each tool's gate, access level, plan and restore eligibility, checkpoint type,
schema counts, validated example when present and separate world test references. `ToolCatalogTests` checks the real
server registry with memory on and off. `ToolPayloadBudgetTest` routes representative turns through the real registry
and
writes `build/tool-payload-report.md`: the tools, model-facing bytes and `Tool notes` bytes each route sends, with the
bounds that fail the build when a route widens back towards the whole registry. `CapabilityMapTest` checks the map's
tools, Russian descriptions and source paths
against the same registrations. The map renders a keyboard accessible list if the optional graph library is
unavailable.
The inventory fails on a duplicate name, a blank description or more than 16 parameters. The first audit batch changed
no
schema: `mine_blocks`, `smelt_items`, `farm`, `store_items`, `milk`, `pickup_items` and `clear_area` now state their
one-call count/radius coverage in the description, so a multi-item request is one bounded call rather than one call
per
item. World outcomes stay with the filtered GameTests named in the measurement fixture list; the audit's tick/drop
figures for those fixtures are a recorded coverage gap, not a fabricated zero.

## Data and persistence

The durable diagnostics tree is not an owner store, and it is not shared between worlds. `debug/LogPaths` is the
single derivation from a world or game directory to a log path: the server writer, `CompanionSessions.logRootFor`
(which feeds `logs_search`), the `/friendai diagnose` bundle and `/friendai logs path` all resolve their root there,
so
a companion can only read the world it lives in. The root `debug/LogWriterService` writes a world's `server/`,
`owners/<uuid>/` and `diagnostics/` JSONL with one daemon thread into `<world>/friendai/logs/`, rotates at
`logging.maxFileBytes`, prunes by `logging.maxTotalBytes`, `retentionDays` and `maxSessionsPerOwner` (per world), and
writes a generated `.md` digest beside each closed file; every header names its world. Retention counts every file on
disk — open ones included — and treats a digest as part of its JSONL: the two are deleted together, an orphan digest
goes on its own, and a set of open files that alone exceeds the cap is reported once instead of growing silently. A
day
rollover closes the previous day's writers, so they stop being protected from pruning. The client writer keeps
`client/` at `<gameDir>/logs/friendai/`, where `debug/LogWorldIndex` appends one line per world load and close so a
deleted world still leaves a trace. Trees written before 0.203.0 at the shared root are never read or pruned.
`LogPipeline` redacts and fans records out; `FriendaiLogAppender` adds `warn`/`error` from `friendai*` loggers.

Owner-file persistence uses the pure `StoreCodec<T>` contract (including bounded `Reader` decoding) and
`StoreWriteStatus` with typed failure/read-only reasons. One runtime view, `debug/StoreHealth`, reads those statuses
through `ServerRuntime.storeStatuses()`: it reports a store, owner, saved revision and reason only when the health
changes (entering a failure or read-only protection, changing it, or recovering), so a full disk is visible as one log
line instead of silent lag, and the same lines appear in `/friendai diagnose`; it never prints a path, a value or an
exception message and never writes anything itself. `ServerServiceGraph.storeStatuses()` is the one store list: it
covers memory, the transcript, companion profiles, per-companion and operator instruction skills (reported apart as
`skills` and `skills-server`), goals, free time, social memory, terrain, routines, knowledge, places, placed blocks
and
trading, and `OwnerRecordFlush` reads that same view instead of keeping a second list. The appearance coordinator
submits one-shot `SkinStore` operations to the bounded runtime writer and reports update failures to the caller.
Blueprints write synchronously and report failures to their caller. These stores carry no revision health status.
A source test checks that every store the graph builds is reported or documented as untracked.
`OwnerFileStore<T>` lazily loads records and captures
an immutable detached snapshot plus its revision on the server thread. Codecs that implement `StoreCodec.capture`
(knowledge, memory, transcripts, places, placements, companion profiles and descriptions, goals, free time, routines,
social memory and terrain) defer JSON encoding to the bounded writer thread, which enforces `maxBytes` and then
writes the UTF-8 bytes through the same atomic replacement path (the temporary file and backup copies are forced
through a `FileChannel` before replacement/use); `TradeStore` keeps its policy-owned inline encode
and protected-record eviction. A store keeps at most 64 resident owner books and evicts the least recently accessed
clean, non-pending, non-read-only, non-failed book when another is loaded; dirty books are never evicted. At most one
snapshot per owner is pending;
a completion records only its own saved revision. A later server-thread flush captures any newer revision,
and final close repeats that capture/wait cycle until settled, failed, or its 30-second bound expires.
Normal `flushAll` and five-second debounce flushes never wait for disk. Queue rejection leaves records dirty
with `QUEUE_FULL`, allowing the next ordinary flush to retry. Status contains no paths, values or exception text.

`ServerServiceGraph` acquires one bounded, single-thread `OwnerStoreWriter` through `RuntimeResources`
before acquiring stores. Memory, profiles, goals, free time, routines, social memory, places, placements, knowledge,
trading,
and both instruction-skill scopes borrow it; reverse-order `ServerRuntime` teardown closes and flushes these stores
before closing the writer once. Standalone test stores may explicitly own a writer. Store close is idempotent
and never closes a borrowed writer.

The skin worker validates bounded image bytes and publishes the PNG, hash and model type as one atomic revision.
It reads older PNG and JSON pairs and keeps at most 64 recently used validated revisions in memory. A revision is
keyed by the companion's own identity (`CompanionId`), so two companions of one owner never share a look; a
companion with no revision of its own falls back to the owner-keyed files a pre-roster world wrote, read-only, so the
owner's primary keeps the look it never replaced. Uploads and clears follow the menu's view target through
`CompanionRosterRequests.menuActionBody`, so a skin lands on the companion whose tab is open and a client that never
selects
keeps acting on the primary. Server-thread callbacks recheck the loaded companion and its level. Viewer replies also
recheck the session, level and the companion's current hash and model type before sending any bytes.

Missing files stay absent until mutated. Corrupt files are backed up and remain read-only even when the backup
succeeds; failed backups and failed reads also preserve the original in read-only mode. Unsupported and oversized
files remain read-only. Atomic replacement falls back to replacement move only when atomic move is
unsupported. Before this non-atomic fallback, the writer preserves a separate recovery copy of an existing
target; failed replacement restores that target, and failed restoration retains the recovery copy. Successful
replacement/restoration removes the temporary recovery copy. Failed writes leave the latest revision dirty. The
package-local `OwnerFileOperations` seam makes backup, read, write and move failures deterministic in tests.
Domain wrappers accept an `OwnerFileStore.Factory` construction boundary, allowing their actual codecs and
owner/server scopes to run the same injected-failure contract without exposing file operations to features.
Trading uses `OwnerFilePolicy<TradeBook>` for bounded snapshot encoding and protected-record-aware eviction,
and a `StoreCodec` reader path that parses under the shared 8 MiB byte bound. Unsupported and oversized trade
files remain read-only until explicit repair, which makes a fresh backup before allowing replacement.

| Data | Location | Notes |
|---|---|---|
| Server config | `config/friendai-server.json` | Schema 31; validated defaults and a unique `.vN.*.bak` before atomic replacement. Schema 25 adds a per-profile `contextTokens` override (0 uses the model-family table); schema 26 adds the opt-in `memory.conversationExtraction` pass (off by default); schema 27 adds per-profile reasoning effort and the opt-in local control-intent layer (both off by default); schema 30 adds the opt-in `memory.reviewConversationFacts` review mode (off by default); schema 31 adds optional per-profile OpenRouter upstream-provider preferences (absent by default; sent only for the openrouter preset). `ConfigMigration` and its tests decide which older versions still upgrade; unknown/future versions and failed upgrades remain read-only; API keys may be `env:NAME`. |
| Client config | `config/friendai-client.json` | Schema 11: recognition (`voice.stt`), synthesis (`voice.tts`), provider maps and UI preferences. Schema 10 dropped the client-wide outline switch, which now lives with the world; schema 11 adds `voice.tts.playback` (`auto` by default, which uses the optional Simple Voice Chat mod whenever it is connected; `builtin` never does). The upgrade chain and its tests live with `ConfigMigration`; unknown/future versions remain untouched. |
| Companion state | World save, `CompanionEntity` additional data | Owner, inventory, combat settings, pace mode, bundled skin, food/saturation/exhaustion, saved task, and the version 7 execution document (queue with each job's bounded team token, every activation checkpoint with the active ticks and timeout it already used, the owner's manual pause, the owner's own stop and retry progress; older documents read back with the fields they had). Equipment is in the superclass entity data. Hands, previews, station leases and furnace jobs are transient. |
| Companion life | World `SavedData` `friendai:companion_life` | Per owner: the auto-respawn switch, the bed respawn point, the creative-mode switch, the follow-mode choice (empty until the owner makes it) the outline switch and per-companion follow-target choices (owner, leader, named companion or stay). Every field is optional in the codec, so a record written before a field existed reads its default; the outline defaults to off. A transient automatic regroup target set after successful delegated work is separate and dies on an owner stop, failure or reload; default follow resolves explicit choices first, tracks promotions live for the leader role, refuses self targets and follow cycles, waits safely for a temporarily unavailable named teammate and keeps the idle material-spending restriction. These are the companion menu's Settings switches, so they follow the world rather than the client. Per-companion respawn checkpoints are stored as a companion-id keyed map on the same owner record, with the shared legacy point as the fallback. |
| Companion roster | World `SavedData` `friendai:companion_roster` | Version 2: one row per registered companion (`CompanionId`, owner, display name, `RESERVED`/`PUBLISHED`/`RETIRED`, dense creation order, last admitted body) plus one leader row per owner. The roster is the single source of membership: an identity absent here does not exist, the oldest published row is the default leader, and the owner may promote any live companion with `/friendai leader`, the **Make leader** button, the `set_leader` tool or a local phrase. Leader rows are derived from the roster at save time, so a promotion, retirement or rename leaves exactly one answer; a version-1 file loads with the first published leader, and an unreadable leader row keeps the store read-only exactly like an unreadable companion row. A reserved or published row counts against `companion.maxPerOwner` (0 is unlimited; a lowered cap never retires an existing slot). Creation reserves and records the intended body before spawning and rolls back on a refused spawn, a published row is re-bound after a respawn or a dimension change, and dismissal retires the row. The load-time `ensurePublished` never takes a name another live companion holds: a body that reconciles under a used address gets a row of its own under a drawn name, so a duplicate or an old world copy cannot steal the live companion's orders. A newer format header or one unreadable row keeps the whole store read-only and writes the raw rows back verbatim. |
| Companion carry | World `SavedData` `friendai:companion_carry` | Version 3, per `CompanionId`: the body captured at death (body state only — the loot was already dropped and the inventory is empty) and the last five deaths (dimension, position, cause, killer, tick, the dropped item-entity UUIDs, a stack fallback, an `unrecoverable` flag and the respawn point), plus the companion's recovery refusal. The pre-roster per-owner rows are still read and written for the owner's primary, resolved through a roster-backed index, so an older build and the owner-keyed prompt keep working; a version 2 file is imported under its deterministic legacy identity and version 1 files read with no recovery facts. Applied on respawn, a call or the next summon; the death log outlives the applied body, feeds one prompt line and is what `RecoverDropsTask` walks to. |
| Companion anchors | World `SavedData` `friendai:companion_anchors` | Version 1: one row per `CompanionId` plus the legacy owner rows. The owner row is still written for the owner's primary (for an older build) and is a mirror only, written by `mirrorOwner`; it must never plant a companion row under the deterministic legacy id, which no companion would claim, because a restart would arm a ticket for it. The chunk ticket itself is runtime-only and never saved. |
| Drifted manner | Memory book file, record format 8 | Per permanent companion identity: five traits (humour, warmth, curiosity, energy, teasing), each 0–3, starting from a stable modest temperament derived from the roster creation order and stepped one at a time by an applied memory compaction; `dropTrait` clears one. Siblings develop independently and the manner survives rename and body replacement. Rendered as one short tone clause in normal and crew prompts; it never changes a fact, a permission or a safety rule. |
| Happenings journal | Memory book file, record format 3 | Per owner: at most 12 entries of one fact each (kind, importance, tick, key, at most 160 characters), newest first, a repeated key replacing the older entry. Fed by `HappeningFeed` from death, respawn, dimension, absence and advancement events; older formats read with an empty journal. |
| Companion bond | Memory book file, record format 8 (the book is one file; bonds, journal and manner share it) | Per owner: points, the last counted day, the day's awarded points, at most three reasons and per-kind gift peaks. Written after every change, read lazily by the body; a format 1 file reads with no bond. |
| Conversation transcript | `<world>/friendai/transcript/<owner-uuid>.json` | Format version 4 (each line stores its audience and companion; a version-1 line loads as private; version 3 added the companion field, version 4 the bounded per-principal rolling summaries), stored as compact JSON under a byte cap derived from worst-case escaped UTF-8 and framing (a load-time prune schedules one rewrite through `StoreCodec.rewriteAfterLoad`), bounded by `memory.transcriptMaxEntries`, text length and `transcriptRetentionDays`; both sides of every conversation with the owner's companion, redacted before it is written and again when read. It also backs `RecentConversation`: a recreated brain restores a bounded summary of older delivered exchanges plus recent rows up to the model's input token budget through the transcript's own visibility policy, filtered to the audience class of the turn it starts inside the query before the row limit (a version-1 line counts as private), and clearing it clears the live context and summaries too. `TranscriptStore` borrows the runtime writer, flushes on the server tick at a 5 s debounce, re-applies reloaded bounds to every loaded book in place (`OwnerFileStore.forEachLoaded` → `TranscriptBook.applyLimits`, keeping ids and object identity, marking the book dirty only when data changed). Age is one rule, `TranscriptLimits.cutoff(now)`: `recent_chat`, the memory panel and diagnostics read through `TranscriptBook.all(limit, now)`, a saved file is pruned at load (`TranscriptFile.decode(json, limits, now)`), and `TranscriptStore.maintain(now)` runs from the server tick just before the debounced flush, so an exchange that ages out during an idle session leaves an open panel, a fresh export and the next file write without a new message; ids stay monotonic, so pagination is unaffected. It leaves unsupported, corrupt and oversized files untouched and read-only (the owner talks to an empty in-memory book). A `.bak` holds the same redacted text. |
| Memory | `<world>/friendai/memory/<owner-uuid>.json` | One memory-only record per owner, format version 9: facts (each with a `source` of `DIRECT`/`INFERRED` and a `supersededBy` id, defaulting to direct and active), player records/trust and learned language, food rules, next fact ID, bonds, the happenings journal, per-companion drifted manners (`companionTraits`), per-companion verified work experience (`companionExperience`), bounded pending inferred review proposals with optional source transcript ids and their next id, and the bounded derived retrieval index (owner/visibility-partition keyed, invalidated by fact or redaction changes). Format 6 added `companionTraits`, format 7 `companionExperience`, format 8 the fact provenance and supersession, and format 9 the pending review proposals; an older file gains empty maps and its facts read as direct and active, while unsupported or newer versions stay read-only. A changed preference is superseded only by the owner's own `remember ... replaces <id>` (or an explicit `MemoryBook.supersede`), keeping the older fact for history; an inferred fact can never downgrade a direct one or supersede it. Independent revision, periodic server-tick flush at a 5 s debounce; `.bak` on corruption, then the original stays read-only. Prior combined memory formats remain read-only. |
| Resource knowledge | `<world>/friendai/knowledge/<owner-uuid>.json` | Format version 2, at most 8 MiB per owner file: member resource observations, resource sites and summaries, aliases, container snapshots (kind, slots, item counts and last-seen tick), search coverage, trail graph, the bounded search ledger and search statistics. Bounded by `KnowledgeLimits` (defaults: 16,384 member observations, 2,048 sites, 4,096 coverage entries, 1,024 trail nodes, 2,048 aliases) plus fixed caps (256 container snapshots, 2,048 search-ledger rows, 16,384 exact observation or item records). Five-second debounced flush through the shared owner writer; a file of another version reads as an empty book and stays untouched and read-only. |
| Companion profile | `<world>/friendai/profiles/<owner-uuid>.json` and `<world>/friendai/profiles/companions/<companion-id>.json` | Format version 1 each: the owner file holds name, language/address preferences and the legacy fallback description; each companion file holds its own summary and details (up to 2,048 summary characters). A missing companion record falls back to the owner profile, while an explicitly cleared one stays blank; another owner's record is refused and ignored. Independent revisions; `OwnerRecordFlush` submits due snapshots on server ticks at a 5 s debounce. |
| Goals | `<world>/friendai/goals/<owner-uuid>.json` | Format version 1: one primary goal and up to three background goals with criteria, the linked queue plan and the companion whose queue holds it, lessons, replan state and the bounded current stage (objective plus a live-checkable `done_when` guard). Independent revision; `OwnerRecordFlush` submits due snapshots on server ticks at a 5 s debounce. |
| Routines | `<world>/friendai/routines/<owner-uuid>.json` | Format version 1: name, phase or interval, ordered flat steps, run cap and count, enabled flag, `nextDueTick`, last started tick, linked plan id, outcome and bounded summary. Independent revision; `OwnerRecordFlush` submits due snapshots at the 5 s debounce. A newer/corrupt file stays read-only and reads as no routine. |
| Free time | `<world>/friendai/free-time/<owner-uuid>.json` | Format version 1: shift state, linked execution-plan ID, optional stable ID of the executing companion, history, lessons, cooldowns and away summaries. Independent revision; `OwnerRecordFlush` submits due snapshots on server ticks at a 5 s debounce. After execution restore, the executing companion reconciles its own shift. Older shifts can adopt a uniquely matching autonomous plan. |
| Shared objective | `<world>/friendai/objectives/<owner-uuid>.json` | Format version 1 (`ObjectiveSave`, at most 32 branches and 8 KiB branch args): objective text, team token, autonomous flag, branch spec (role, description, worker name, tool, args, prerequisite indexes), verified counts, state, blocker, worker and job attribution plus bounded retry counters. `OwnerRecordFlush` submits due snapshots at the 5 s debounce; a finished or stopped objective clears the record. On load `ServerCoordination` rebuilds the `TeamObjective` board, reattaches restored non-terminal jobs once with their worker and team attribution, reissues interrupted branches under the existing retry bound, cancels a memory-only handover with its blocker, recomputes reservations and renders active branches, blockers and waiting prerequisites in `teamPlan`. |
| Terrain map | `<world>/friendai/terrain/<owner-uuid>.json` | Format version 2, at most 8 MiB for the owner file and 6 MiB for the decoded JSON payload: up to 4096 observed columns (dimension + x/z, biome, surface Y, water, landmark, last-seen tick), plus up to 128 sites (dimension + x/z, kind, name, discovered tick), 128 roads (dimension, endpoints, kind, last-seen tick) and the world generation; oldest evicted. `TerrainSamplerService` samples only already-loaded chunks, at most 8 columns per visited owner and at most 4 owners per 20-tick sampling window in a stable rotation, so the shared allowance is fixed regardless of owner count; it accumulates a walked route from the last recorded end (`WalkRoadAccumulator`), so a walk sampled in short steps still becomes roads; `TerrainSelection` picks a seeded, spaced, fresh-first view; `OwnerRecordFlush` submits the 5 s debounced snapshot. A missing, corrupt or newer record reads as empty and is never overwritten. |
| Social memory | `<world>/friendai/social/<owner-uuid>.json` | Format version 1: the last twelve raised subjects (oldest first), the learned taste weights (at most 64 positive weights), the optional owner-wide routine speech preference (defaults to enabled for older saves) and the bounded pair-bond records between permanent teammate identities (score, day, newest reasons and consumed receipt identities). `OwnerRecordFlush` submits due snapshots on server ticks at a 5 s debounce. A missing or corrupt record reads as empty; a newer version is left untouched and blocks writes. |
| Instruction skills | `<world>/friendai/skills/<owner-uuid>.json`, `server.json` | Version 1; records, local builtin/server overrides, revisions and model-write ledger. ISO-8601 record timestamps, 5 s debounce, atomic replace, corruption backup; future versions are never overwritten. Builtin bodies and index are under `assets/friendai/skills/`. |
| Places | `<world>/friendai/places/<owner-uuid>.json` | One book per owner, format version 3: id-keyed places with names, aliases, dimension, anchor, radius and vertical band, visits, author and source, plus owner-scoped base plans with style, facilities, stages and road corridors; version 2 files migrate with no bases; an auto-registered mine covers the box it dug, not the search radius; 5 s debounced flush; `.bak` on corruption. |
| Placed blocks | `<world>/friendai/placed/<owner-uuid>.json` | One ledger per owner, format version 1: dimension, cell, block id, game tick and source for every permanent block the companion placed; temporary navigation and scaffold supports are never recorded, and scaffold cleanup forgets any older entry for its cells; cap 512 (oldest evicted), pruned lazily when a loaded chunk no longer holds the block; 5 s debounced flush; `.bak` on corruption. |
| Trading | `<world>/friendai/trading/<owner-uuid>.json` | Format version 2, at most 8 MiB: observed traders, offers, protected/pinned records, trade progress and barter progress. Bounded streaming decode; unprotected records are evicted under size pressure. Unsupported and oversized originals stay read-only; explicit repair requires a fresh backup. Version 1 is rejected without migration. |
| Blueprints | `<world>/friendai/blueprints/<name>.json` | `size:[w,h,d]`, `blocks:[[x,y,z,state]]`; in-progress builds have their own directory. |
| Local speech models | `<gameDir>/friendai/models/` (legacy Whisper) and `<gameDir>/friendai/models/stt/<id>/` (Parakeet, Nemotron, GigaAM) | Pinned revision, per-file size + SHA-256, atomic publish and a verification marker; an unknown id is never replaced by another model. |
| TTS voices | `<gameDir>/friendai/models/tts/` | The five catalogued Piper voices (sherpa-onnx), size + SHA-256 checked; each carries its own license. |
| Translations | `src/main/resources/assets/friendai/lang/` | `en_us.json` is the source of truth; every other file in the directory (`de_de`, `es_es`, `fr_fr`, `pt_br`, `ru_ru`, `uk_ua`, `zh_cn` today) carries the same keys and the same `%s`/`%d` placeholders in the same order, and `LangFilesTest` compares every file it finds. |

## Network protocol

`server/net/FriendaiNetworking` registers the versioned protocol payloads. The Fabric wrappers live in
`transport/payload/`; body formats and bounds live in the pure engine `protocol/` package.

| Direction | Payload | Purpose |
|---|---|---|
| S2C | `ProtocolHelloS2CPayload` | Bounded version and capability offer sent after join. |
| C2S | `ProtocolAcceptC2SPayload` | Accepts the negotiated version and capability set. Requests remain closed until the server accepts it. |
| C2S | `ProtocolRequestC2SPayload` | One bounded frame containing version, explicit family and operation IDs, a per-connection monotonic request ID, and a typed C2S body. |
| S2C | `ProtocolViewS2CPayload` | One bounded typed view frame with family/operation metadata and request correlation. Carries control, memory, places, instructions, trading, debug and speech views. |
| C2S/S2C | `SkinUploadC2SPayload`, `SkinRequestC2SPayload`, `SkinS2CPayload` | Existing typed appearance data; each direction is accepted or sent only after handshake negotiation includes the `friendai:appearance` capability. |

The server creates a pending session per `ServerPlayer` and sends hello only when both bootstrap directions are
available. The client validates the offer and sends accept. Until that succeeds, all request and appearance handlers
reject work. A pending handshake expires after 100 server ticks. Vanilla replaces the `ServerPlayer` instance on
respawn and on the End-portal return while the connection stays, so `ServerPlayerEvents.AFTER_RESPAWN` rebinds the
admitted session to the replacement with the same session id; the client does not negotiate again. Each admitted
request must match the current player connection, a negotiated family, the next request ID, the frame bounds and the
request codec; the server dispatches it on the server thread. Client receivers hop to the client thread, verify the
captured connection session and negotiated family, then apply only matching correlated views. Skin bodies remain
separately typed but share the handshake and capability gate.

`ProtocolCapabilities.friendai()` defines the advertised feature set. Bootstrap validation caps it at 32 unique
entries, with each UTF-8 capability name at no more than 64 bytes. Unknown versions, malformed frames, unsupported
family/operation pairs, stale sessions and out-of-sequence requests are dropped; a failed bootstrap disconnects the
peer. A capability may also gate one operation newer than its family: `friendai:control.retry` marks control operation
19, the targeted `RetryJob(jobId, expectedStatus)`, while operation 15 `RetryLast` stays on the wire for older
clients, and the menu picks between them from the negotiated set. `friendai:control.notice` marks control operation
131, an unsolicited `MenuNoticeProtocolCodec` frame naming one job and one localized answer (`MenuNoticeView`: row id,
ok flag and a `UserMessage` body through the shared bounded status body); the Tasks tab draws it under the row the
owner just retried, and a peer without the capability simply never receives it.

The MEMORY family also carries the recent-chat rows of the owner's own transcript (newest 20, at most 50 on the wire)
and a `TranscriptClear` operation that empties only the sender's transcript; the server applies it on the sender's own
book.

The companion inventory/equipment window uses a vanilla container menu (`menu/FriendaiMenus`), not a custom payload.

## Access and permissions

- `AccessLevel`: `GUEST < TRUSTED < OWNER`; each `Tool` has a minimum access, and `ToolRegistry.run` filters before
execution.
- Memory rights: `AccessResolver` classifies the caller; `MemoryPolicy` decides read/write/forget per subject; a guest
only sees facts about themself. Trust changes need the owner's confirmation (`TrustConfirmations`).
- Operator-only: brain log, prompt, perception text and debug tools (`server/net/Operators`, `debug/DebugAccess`);
`/friendai reload` requires gamemasters.
- The movement debug stream (`server/net/MovementDebugStream`) combines the active task's on-demand work snapshot with
independent route obstacle cells. Its append-only optional codec section preserves true per-status counts when cells
are capped; the client renders only nearby/in-front work cells. The overlay is a per-connection switch on the Settings
tab: it is off whenever a connection starts and is not stored in `friendai-client.json`.
- The action debug stream (`server/net/ActionDebugStream`) sends one bounded `ActionDebugView` (DEBUG operation 130)
for each loaded companion of the viewing operator: turn phase and request, task, status, hold and waiting counters,
path state, target, queue steps, free time, goal, combat and guarded hook failures. The client
(`client/debug/ActionDebugRenderer`, `ActionDebugFormatter`) draws a short localized stack above each head; it is the
same per-connection, operator-only, unstored Settings switch as the movement overlay.
- Owner-only: instruction skill CRUD, approval, description and owner profile. The sender selects their own book; no
payload selects an owner UUID. Custom instructions/profile details never enter guest/trusted prompts.
- Owner-only: the companion inventory window (owner, same dimension, within 8 blocks, alive).
- World protection: `CompanionHands.canInteract` asks `level.mayInteract` through a fake player; build/break
blacklists come from `ServerConfig` (the owning server's `ServerSettings` snapshot and pathing blacklists).


Planner-only gateway calls use completeJson: the optional request flag emits JSON mode for OpenAI Chat/Responses,
Gemini and Ollama; Anthropic and custom gateways retain prompt-only behavior. Ordinary brain turns keep prose/tool
output. The planner asks for a compact output ceiling (3,200 tokens) and its parser rejects a reply over 12,288
characters or 3,200 reported output tokens as TOO_LARGE, spending the same one bounded repair. Planner attempt events and queue dispositions use the operator-only PLANNER log kind with bounded redacted
replies; a model-backed attempt is also written as a durable `planner.attempt` record with its redacted failure detail
and bounded reply, while owner status and menu diagnostics show the effective planner model. Config schema 15 adds
total planner attempts and validates profile selection; schema 16 adds the free-time watchdog timeout.


Lookahead stale fallback records carry the bounded phase and reason (`goal-changed`, `gate-changed`, `queue-changed`, `authority-changed`, `admission-refused`, request `cancelled`/`body-changed`) and separate `providerMs` from `heldMs` in the existing `planner.attempt` record; the discard behavior stays the same.

Crew travelling uses `CrewFormation`: same-owner followers get distinct open-terrain slots, a single-file line in
constrained passages, and a bounded regroup wait for a lagging sibling. `FollowTask` may follow either the owner or
one same-owner companion by `CompanionId`, with a leader-role mode that resolves the roster primary live so a
promotion switches the followed body and a promoted follower stops following itself. Its checkpoint (`v2|mode|id`,
`v3|mode|leader`) survives reload without turning a named or role target into owner following; a dismissed or
unloaded target ends the task with a typed summary instead of silently redirecting it. `agent/chat/FollowOrders` is
the conservative EN/RU grammar for "follow me", "follow the leader" and "follow <name>"; `TeamOrdersHandler` and the
chat/voice individual path dispatch it without a model hop to every in-earshot follower except the target, naming the
resolution failure and keeping questions, quoted names and mentions as clarifications. A leader can also use the
`lead_follow` coordination tool to tell one named or every in-earshot teammate to follow it; the tool refuses outside
the leader role, names an unknown or out-of-earshot teammate, and keeps the optional spoken line short. Passage sharing uses `PassageYield` with the
pure `SiblingYield.Role` rule (working keeps its spot, waiting yields to workers and travellers, travellers yield to
workers and the lower-id traveller), `SiblingOccupancy` charges a route detour around a sibling's cell, and
`PathExecutor` waits bounded ticks for a companion standing in the next cell instead of stalling into a replan loop.
Placement clearance uses `PlacementClearance`: before a pillar jump or a path placement it finds any building-block
entity touching the target cell, asks a companion to step aside through `PassageYield.requestClear`, nudges a pushable
animal or mob (or direct-moves a no-AI mob whose travel ignores velocity), and waits boundedly; a player or immovable
body that stays makes the step fail with its cell remembered, so the next `Navigator` search penalizes that column and
`Scaffold.pillarTo` reports the obstruction instead of retrying the jump forever.


Combat reflex also helps an endangered same-owner teammate within 16 blocks: a hostile mob attacking a wounded or
recently hurt sibling is a `TEAM` candidate under the owner's BODYGUARD/GUARD protection policy, while a wounded
member retreats instead of rushing in; peaceful and `SELF_ONLY` settings start no team fight.
