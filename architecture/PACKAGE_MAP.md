# Package map

A one-line index of every Java package in the repository: where it lives, what it owns and which classes to open
first. `ARCHITECTURE.md` holds the full contracts, runtime flows, persistence and protocol detail — this file is the
lookup table you consult **before** grepping. After a row names the package you need, grep a class name from its
"Entry classes" column to get the exact file and line.

The map is checked: `scripts/check-docs.sh` fails when a package directory with Java sources has no row here, and
when a table row is malformed. When you add, move or delete a package, update its row in the same commit.

## How to use it

1. Pick the layer from the question:
   - **Pure policy or logic that needs no world** → `engine/src/main/java/dev/friendai/` (paths in "Engine packages").
   - **Server/common Minecraft adapter** → `src/main/java/dev/friendai/` ("Server and common packages").
   - **Client-only rendering, screens, input, audio** → `src/client/java/dev/friendai/client/` ("Client packages").
2. Look the feature up in the table below — do not guess a package name. Several features have a **root adapter package
   whose name differs from the pure package that holds their policy** (for example `features/cooking/minecraft` has
   no engine `features/cooking`: its crafting/furnace policies reuse `engine features/crafting`, and `features/animals`
   keeps its `Animals` adapter and pure data in the root tree). The "Owns" column names the pure package to open.
3. Grep one class or method name from "Entry classes" with `Grep`; read the matching `ARCHITECTURE.md` section for the
   invariant or flow behind it.
4. For behavior questions, follow the call path from the adapter into the engine package that implements the policy.

## File-name conventions

The suffix of a class usually tells you its layer and role, so a `Glob` can be aimed directly.

| Suffix | Lives in | What it is |
|---|---|---|
| `*Policy`, `*Rules`, `*Model`, `*Plan`, `*Decision` | `engine/.../features/<area>` or `engine/.../foundation` | Pure decision logic, no Minecraft imports. |
| `*Planner`, `*Parser`, `*Geometry`, `*Budget`, `*Index` | `engine/...` | Pure planning, parsing, measurement or query code. |
| `*Save`, `*File`, `*Codec`, `*Book` | `engine/.../features/<area>` or `features/<area>/*/view` | Versioned data shape and its decode/validate rules; file I/O stays in `infrastructure/persistence`. |
| `*Store`, `*Repository` | `engine/.../infrastructure/persistence/<area>` | Owner/world file store over `OwnerFileStore`/`StoreCodec`. |
| `*View`, `*PromptSummary`, `*Text`, `*Report` | `engine/.../features/<area>` or `presentation` | Prompt text or menu view model; UI stays in `client/ui`. |
| `*Tools` | `src/main/java/dev/friendai/features/<area>/minecraft/tool` or `server/agent/tools` | `FeatureToolContributor`: registers `TaskToolDefinition`s; called once from `FriendaiTools.build`. |
| `*Task`, `*TaskFactory` | `src/main/java/dev/friendai/features/<area>/minecraft/task` (shared ones in `task/`) | Minecraft task that does the work over ticks. |
| `*Checkpoints` | Beside its task | Bounded checkpoint decoder/encoder for a restorable task (`withCheckpoint`). |
| `*Driver`, `*Watcher`, `*Reflex`, `*Controller`, `*Director`, `*Service` | `src/main/java/dev/friendai/server/...` or `features/<area>/minecraft` | Per-tick or per-session server adapter. |
| `*Payload`, `*Codec` (in `protocol`) | `engine/.../protocol` and `src/main/java/dev/friendai/transport` | Network wire values and Fabric wrappers. |
| `*Screen`, `*Tab`, `*Renderer`, `*Hud`, `*Keybind`, `*Strip` | `src/client/java/dev/friendai/client` | Client-only UI and input. |
| `*Tests` | `src/gametest/java/dev/friendai/test` | Fabric GameTest class; registered in `src/gametest/resources/fabric.mod.json` and one shard of `.github/gametest-shards.json`. |
| `*Test` | `engine/src/test` or `src/test` | JUnit 5 unit test mirroring the class it pins. |

## Engine packages

Paths are relative to `engine/src/main/java/dev/friendai/`.

| Package | Owns | Entry classes |
|---|---|---|
| `agent/autonomy` | Free time: needs assessment, shift policy/budget, reflex and wish plans, progression ladder, durable development milestone | `FreeTime`, `FreeTimeSettings`, `AutonomyFacts`, `NeedsAssessor`, `ShiftPolicy`, `ShiftBudget`, `ReflexPlans`, `WishPlans`, `ProgressionLadder`, `DevelopmentPlan`, `FreeTimePriority`, `AutonomyBounds`, `SpendingFloors`, `MaintenanceFacts` |
| `agent/chat` | Local, team and follow order vocabulary and workload hints | `LocalOrders`, `TeamOrders`, `FollowOrders`, `TeamWorkload`, `LocalControlIntents` |
| `agent/coordination` | Team assignment, handoffs, bundles, swaps, relays, help requests, claims, crew formation and shared-objective save shape | `TeamAssignment`, `TeamAdmission`, `TeamObjective`, `ObjectiveSave`, `HandoffBook`, `HandoffRequest`, `HandoffBundle`, `HandoffRun`, `HandoffSwap`, `HandoffRelay`, `HelpRequestBook`, `CompanionClaim` |
| `agent/goal` | Goal board, criteria, goal service and save shape | `GoalBoard`, `Goal`, `Criterion`, `GoalService`, `GoalSave`, `GoalView` |
| `agent/llm` | HTTP transport ports, request telemetry and bounded fallback policies | `JsonHttpTransport`, `StreamingHttpTransport`, `RequestAttempt`, `RequestTelemetry`, `ReasoningPolicy`, `ToolFallbackPolicy` |
| `agent/llm/model` | Provider-neutral messages, tool calls, requests/responses, usage, system prompts | `Message`, `ToolCall`, `LlmRequest`, `LlmResponse`, `SystemPrompt`, `Usage` |
| `agent/llm/protocol` | One codec per wire format (OpenAI chat/responses, Anthropic, Gemini, Ollama) | `OpenAiChatProtocol`, `AnthropicMessagesProtocol`, `GeminiProtocol`, `OllamaProtocol`, `ProtocolSupport` |
| `agent/llm/provider` | Provider presets, routing rules, context windows and registry | `ProviderRegistry`, `ProviderPreset`, `RoutingRule`, `Route`, `ContextWindows` |
| `agent/llm/stream` | Incremental streaming decoders and response assembly | `StreamingLlmGateway`, `StreamDecoder`, `StreamAccumulator`, `AnthropicStreamDecoder`, `SseFrames` |
| `agent/perception` | Pure perception prompt views (self, owner, area, biome, time, hunger, crew) | `PerceptionSnapshot`, `SelfStatus`, `OwnerFocus`, `AreaMap`, `BiomeTraits`, `DayTime`, `HungerStatus`, `TeammateView`, `UndergroundSurvey` |
| `agent/plan` | Model-backed planner, plan shape, parser, authority, failures | `LlmPlanner`, `PlannerParser`, `PlanShape`, `PlannerObjective`, `PlanAuthority`, `PlanFailure`, `PlanPreview`, `PendingPlanView` |
| `agent/prompt` | Prompt sections and the budgeted assembler | `PromptAssembler`, `PromptSection`, `DefaultSections`, `MissionText` |
| `agent/recover` | Failure classification, recovery advice, repeated-blocker book | `FailureHandler`, `RecoveryAdvisor`, `RecoveryIncidentBook`, `RepeatedBlockerDetector` |
| `agent/route` | Deterministic turn routing and plan-need policy | `TurnRouter`, `TurnMode`, `PlanningPolicy`, `PlanSubject`, `RouteSignals` |
| `agent/routine` | Owner-defined recurring timetable | `Routine`, `RoutineSchedule`, `RoutineSave`, `RoutineRepository`, `RoutineText` |
| `agent/tick` | Idle-goal nudging policy | `GoalTickPolicy`, `NudgeBackoff`, `TickFacts` |
| `agent/tools` | Tool groups, catalogue and "when to use" metadata | `ToolCatalog`, `ToolGroup`, `ToolMeta` |
| `agent/turn` | Brain loop, conversation memory, prompt building, speech policy, request budget, guards, ports | `CompanionBrain`, `PromptBuilder`, `ConversationMemory`, `RequestBudget`, `StreamSpeechPolicy`, `CompanionSpeechPolicy`, `ReplyGuard`, `RepeatedCallGuard`, `AccessResolver`, `GoalSource`, `PlannerPort` |
| `agent/verify` | Before/after outcome checks and loop metrics | `OutcomeChecker`, `WorldSnapshot`, `Fact`, `LoopMetrics` |
| `execution` | Shared task disposition and work-result types | `TaskDisposition`, `TaskWorkResult` |
| `execution/history` | Bounded task history records | `TaskHistory`, `TaskRecord` |
| `execution/log` | Correlated task log events, spans and timing | `TaskLogEvent`, `TaskLogCorrelation`, `ExecutionTiming`, `TaskDiagnosticEpisode` |
| `execution/queue` | Plan/job queue, guards, hold keys, plan trees, snapshots, block survey, optimizer, errand trips | `JobQueue`, `Job`, `Guard`, `GuardFacts`, `HoldKey`, `PlanDefinition`, `PlanInterpreter`, `QueueSave`, `BlockSurvey`, `QueueOptimizer`, `ErrandTripPolicy` |
| `execution/settings` | Immutable task and resource-search runtime settings | `TaskRuntimeSettings`, `ResourceSearchSettings` |
| `execution/tool` | Tool contract, registry, argument validation/coercion, caller access, plan parsing | `Tool`, `ToolRegistry`, `ToolExecutor`, `ArgValidator`, `ArgCoercion`, `SchemaBuilder`, `AccessLevel`, `Caller`, `QueueParser` |
| `features/acquisition` | Acquisition planning: obtain steps, recipe chains, candidates, work budgets | `ObtainPlanner`, `ObtainStep`, `RecipeChain`, `SourceBook`, `WorldFacts`, `CandidateWindow`, `SearchScope`, `NeedAllocation` |
| `features/appearance` | Skin image, hash and upload model | `SkinImage`, `SkinHash`, `FetchedSkin`, `SkinUploadSession` |
| `features/brewing` | Potion recipes and brewing plans | `BrewRecipes`, `BrewPlanner`, `BrewRecipe`, `BrewStep` |
| `features/cartography` | Terrain grid, roads, sites, selection and repository contract | `TerrainGrid`, `TerrainRepository`, `TerrainSampler`, `TerrainSelection`, `WalkRoadAccumulator` |
| `features/cartography/view` | Menu terrain-map view model | `TerrainMapView` |
| `features/combat` | Combat policy, threat table, weapon/shield/potion/retreat decisions | `CombatPolicy`, `CombatSettings`, `ThreatTable`, `WeaponPolicy`, `ShieldPolicy`, `PotionPolicy`, `ProtectionPolicy` |
| `features/companion` | Bounded rotation helper for roster views | `BoundedRotation` |
| `features/companion/view` | Roster and team-plan menu views | `RosterPageView`, `TeamPlanView` |
| `features/construction` | Placement pacing and generator payload validation | `PlacementPace`, `CobbleGenPlan`, `GeneratorArg` |
| `features/construction/base` | Base plan model, terrain-aware layout, validation, stages, facility specs, world outlines and renovation scope | `BasePlan`, `BasePlanner`, `BaseStages`, `BaseBlueprints`, `BasePreview`, `RenovationPlan` |
| `features/construction/blueprint` | Blueprint model, parser, build order, generators, palette, site search, clear plan | `Blueprint`, `BlueprintParser`, `BuildOrder`, `Generators`, `ConstructionPalette`, `SiteSearch`, `ClearPlan`, `PlacementRefusal` |
| `features/construction/clear` | Clear skip reasons and outcome counts | `ClearSkip`, `ClearOutcome` |
| `features/construction/foundation` | Bounded foundation spec, probes, plan and typed refusals | `FoundationSpec`, `FoundationPlan`, `FoundationRefusal` |
| `features/construction/board` | Build site board pause/resume/cancel-confirm state machine | `BuildSiteBoardState` |
| `features/construction/catalogue` | Build catalogue rows and pure ghost placement/confirm policy | `CatalogueEntry`, `BuildCatalogue`, `GhostPlacement`, `GhostPreview` |
| `features/construction/special` | Special structure registry and planner | `StructureBook`, `StructurePlanner`, `SpecialStructure`, `StructureSnapshot` |
| `features/conversation` | Address detection, companion picker, conversation focus and precedence, reply splitting, audience policy | `AddressDetector`, `CompanionPicker`, `ConversationFocus`, `ConversationPolicy`, `AudiencePolicy`, `AudienceOrigin`, `ConfirmationMatcher`, `ActivityOfferPolicy` |
| `features/conversation/music` | Pure campfire music library and mood/next selection | `MusicLibrary` |
| `features/crafting` | Recipes, stations, crafting plans, station fallback and craftable gear upgrades | `RecipeBook`, `CraftPlanner`, `StationPolicy`, `StationLease`, `StationFallback`, `CraftText`, `GearAdvice` |
| `features/creative` | Creative ruleset, permissions and command allowlist | `CreativePolicy`, `CreativePermissions`, `CreativeCommandPolicy`, `CreativeMode` |
| `features/farming` | Crop book, farm planning, steps and reports | `FarmPlanner`, `FarmGoal`, `FarmPlan`, `CropBook`, `FarmSnapshot`, `FarmReport` |
| `features/fire` | Fire extinguish planning | `FirePlanner`, `FireFacts`, `FireTarget`, `ExtinguishPlan` |
| `features/instructions` | Instruction skill models, validation, selector and prompt session | `SkillBook`, `SkillFile`, `SkillSelector`, `SkillPromptSession`, `BuiltinSkills` |
| `features/inventory` | Delivered hand-over ledger and owner-gift retry policy | `DeliveredLedger`, `DeliveredLedgerSave`, `OwnerGiftRetries`, `HeldItemOrder`, `OwnerItemRequest` |
| `features/knowledge` | Resource knowledge, observations, containers, withdrawals, landmarks | `ResourceKnowledge`, `ResourceObservation`, `ContainerWithdrawals`, `Landmark`, `KnowledgeFile`, `TerrainReading` |
| `features/knowledge/search` | Resumable search session, ledger, target kinds and expedition policies | `SearchSession`, `SearchLedger`, `SearchPlanner`, `TargetKind`, `EscortPolicy`, `ExpeditionKitPolicy` |
| `features/knowledge/travel` | Trail graph and bounded cave descent/stair policy | `TrailGraph`, `CaveTrail` |
| `features/memory` | Memory book, facts, profiles, compaction, views and prompt rendering | `MemoryBook`, `Fact`, `MemoryCompactor`, `MemoryAudit`, `CompanionProfileRepository`, `MemoryPromptRenderer`, `MemoryView` |
| `features/memory/retrieval` | Opt-in lexical retrieval index and cache | `MemoryRetrieval`, `RetrievalIndex`, `LexicalEmbedder`, `RetrievalCache` |
| `features/memory/transcript` | Per-owner transcript format, policy, actions and observer | `TranscriptBook`, `TranscriptFile`, `TranscriptPolicy`, `TranscriptActions` |
| `features/mining` | Digging safety, goals, entry, path policy, depth-guided exploration and reports | `MiningGoal`, `MiningSafety`, `MiningEntry`, `ExplorationPlanner`, `ReturnAssessment`, `MineReport` |
| `features/mining/excavation` | Region shapes, specs, goals, geometry and reports | `ExcavationShape`, `ExcavationSpec`, `ExcavationGeometry`, `ExcavationReport` |
| `features/mining/tree` | Felling order, trunk expansion, canopy rescue, candidate ranking | `FellPlanner`, `FellPlan`, `TrunkExpansion`, `CanopyRescue`, `TreeCandidateRanker` |
| `features/placements` | Placement ledger and query model | `PlacedBook`, `PlacedFile`, `PlacedQuery`, `PlacedBlock` |
| `features/places` | Place registry, settings, query, auto-registration and menu view | `PlaceRegistry`, `PlaceSettings`, `PlaceQuery`, `PlaceFile`, `PlaceAutoRegistration`, `PlaceView` |
| `features/settings` | Pure settings-screen model (catalogue, search, reset, validation) | `SettingsModel`, `SettingsTransferPolicy` |
| `features/social` | Mood, bond, topics, cadence, casual owner conversation policy and social memory | `MoodModel`, `BondLedger`, `BondRules`, `ConversationCadence`, `OwnerConversation`, `OwnerSmallTalk`, `TopicCandidates`, `SocialMemoryRepository`, `JokeBank` |
| `features/speech` | Shared audio/PCM codecs, voice presets, readiness and submission outbox | `VoicePreset`, `VoiceReadiness`, `VoiceOutbox`, `PcmConverter`, `PcmResampler`, `WavCodec`, `PreparedRequest` |
| `features/speech/stt` | Recognition protocols, presets and the local model catalogue | `SttProtocol`, `OpenAiSttProtocol`, `YandexSttProtocol`, `GoogleSttProtocol`, `SttPresets`, `LocalSttCatalog` |
| `features/speech/tts` | TTS protocols, queue/gates, voice catalog and voice-chat pacing | `SpeechQueue`, `SpeechContinuity`, `SpeechGate`, `SpeechText`, `TtsProtocol`, `TtsPresets`, `VoiceModels`, `VoiceFrames`, `FramePacer` |
| `features/speech/wake` | Wake-word state machine, capture session and model catalogue | `WakeWordPolicy`, `WakeCaptureSession`, `WakeModelCatalog` |
| `features/survival/selfcare` | Self-care decisions, stock, effects and item marks | `SelfCarePlanner`, `SelfCareFacts`, `SelfCareStock`, `SelfCareEffect`, `SelfCareItem`, `AutoMealPolicy` |
| `features/storage` | Storage query index, targets, keys and text | `StorageIndex`, `StorageTargets`, `StorageKey`, `ContainerRecord`, `StorageText`, `ChestSortGroups` |
| `features/survival` | Death record, experience, self-care decisions and stock | `ExperienceModel`, `DeathRecord`, `SelfCarePlanner`, `SelfCareFacts`, `SelfCareStock`, `SleepTogetherPolicy` |
| `features/trading` | Trade/barter models, planning, authority, persistence shape and views | `TradePlanner`, `TradeBook`, `TradeAuthority`, `TradeFile`, `BarterOrder`, `TradingRuntimeSettings` |
| `foundation/body` | Vanilla-like hunger and difficulty state | `HungerModel`, `Difficulty` |
| `foundation/companion` | Companion identity, naming, roster and creation policy | `CompanionId`, `CompanionRoster`, `CompanionCreationPolicy`, `CompanionNamePool`, `TurnPhase` |
| `foundation/concurrent` | Cancellation link between asynchronous stages | `CancelLink` |
| `foundation/conversation` | Audience levels shared by chat and speech | `Audience` |
| `foundation/diagnostics` | Durable JSONL logs, debug ring, redaction, incidents and bundles | `LogPipeline`, `LogRecord`, `LogEvents`, `DebugLog`, `SecretRedactor`, `IncidentTimeline`, `DiagnosticBundleWriter` |
| `foundation/item` | Shared item tier and ore-depth data | `Tier`, `OreDepths` |
| `foundation/limits` | Rate limiting and the shared request gate | `RateLimiter`, `RequestGate` |
| `foundation/mining` | Drop-risk and fluid-seal rules shared by mining paths | `DropRisk`, `FluidSeal` |
| `foundation/movement` | Facing, arrival, pace, flight search and steering policies | `BodyFacing`, `ArrivalPolicy`, `PacePolicy`, `PathSteering`, `FlightSearch` |
| `foundation/persistence` | Codec and store contracts, latest-write queue | `StoreCodec`, `LatestWriteQueue`, `StoreFailureKind`, `UnsupportedStoreVersionException` |
| `foundation/places` | Place values, names, limits, protection and portal routes | `Place`, `PlaceProtection`, `PortalRoutePolicy`, `NearRequest` |
| `foundation/session` | Client session identity | `ClientSessionId` |
| `foundation/social` | Away book, bond state, happenings journal and traits | `AwayBook`, `HappeningJournal`, `BondState`, `Traits` |
| `foundation/spatial` | Block-grid A*, cell views, move generation, budgets, paths, smoothing | `PathSearch`, `MoveGenerator`, `CellView`, `PathSmoother`, `StraightWalk`, `TickSearchBudget`, `GoalReach` |
| `foundation/targeting` | Threat class and targeting rules | `ThreatClass`, `ThreatRules` |
| `foundation/teaching` | Dependency-free teaching outcome capability | `TeachingContext` |
| `foundation/text` | User-facing message contract, language detection/memory, text budget | `UserMessage`, `UserFacingException`, `LanguageDetector`, `LanguageMemory`, `TextBudget` |
| `infrastructure/appearance` | Skin HTTP fetch | `SkinFetcher` |
| `infrastructure/config` | Versioned config stores, migrations, server/client config, voice config, secrets | `ConfigStores`, `ConfigStore`, `ConfigMigration`, `ServerConfig`, `ClientConfig`, `VoiceConfig`, `VoiceDraft`, `VoiceConfigChanges`, `SecretResolver` |
| `infrastructure/llm` | HTTP streaming transport | `HttpStreamingTransport` |
| `infrastructure/persistence` | Owner file store, writer, codecs | `OwnerFileStore`, `OwnerStoreWriter`, `OwnerFilePolicy`, `OwnerFileOperations` |
| `infrastructure/persistence/appearance` | Skin file store | `SkinStore` |
| `infrastructure/persistence/autonomy` | Free-time file store | `FreeTimeStore` |
| `infrastructure/persistence/cartography` | Terrain map file store | `TerrainStore` |
| `infrastructure/persistence/coordination` | Shared-objective file store | `ObjectiveStore` |
| `infrastructure/persistence/goals` | Goal file store | `GoalStore` |
| `infrastructure/persistence/instructions` | Instruction skill file store | `SkillStore` |
| `infrastructure/persistence/knowledge` | Resource knowledge file store | `KnowledgeStore` |
| `infrastructure/persistence/memory` | Memory book and companion profile stores | `MemoryStore`, `CompanionProfileStore` |
| `infrastructure/persistence/placements` | Placement ledger file store | `PlacedStore` |
| `infrastructure/persistence/places` | Place book file store | `PlaceStore` |
| `infrastructure/persistence/routines` | Routine file store | `RoutineStore` |
| `infrastructure/persistence/social` | Social memory file store | `SocialMemoryStore` |
| `infrastructure/persistence/trading` | Trade book file store | `TradeStore` |
| `infrastructure/persistence/transcript` | Transcript file store | `TranscriptStore` |
| `infrastructure/speech` | Cloud STT/TTS HTTP clients and bounded HTTP | `VoiceHttp`, `SttClient`, `TtsClient`, `CloudTtsEngine` |
| `presentation` | UI contrast measurement | `UiContrast` |
| `presentation/companion` | Menu snapshot/view state, log buffer, tab models | `CompanionViewState`, `CompanionSnapshot`, `QueueRows`, `MemoryTabModel`, `PlacesTabModel`, `TaskRecordText` |
| `presentation/layout` | Menu layout geometry and theme | `CompanionInventoryLayout`, `MenuStripLayout`, `SideNavLayout`, `MenuTheme` |
| `protocol` | Version-1 frame bootstrap codecs, handshake, request sequencing, view codec | `ProtocolFrameCodec`, `ProtocolBootstrapCodec`, `ProtocolServerSession`, `ProtocolClientSession`, `ClientRequest`, `ProtocolViewCodec` |
| `protocol/build` | Build catalogue and ghost-placement request/view codecs | `BuildRequest`, `BuildCatalogueView`, `BuildGhostView`, `BuildProtocolViewCodec` |
| `protocol/control` | Control-family requests and view codecs | `ControlRequest`, `CompanionSnapshotView`, `RosterPageProtocolCodec`, `TeamPlanProtocolCodec`, `TerrainMapProtocolCodec` |
| `protocol/debug` | Debug views and codecs | `DebugRequest`, `ActionDebugView`, `MovementDebugView`, `PromptProtocolViewCodec` |
| `protocol/instructions` | Instruction skill request and view codec | `InstructionRequest`, `InstructionActions`, `SkillProtocolViewCodec` |
| `protocol/memory` | Memory request and view codec | `MemoryRequest`, `MemoryProtocolViewCodec` |
| `protocol/places` | Place request and view codec | `PlaceRequest`, `PlaceProtocolViewCodec` |
| `protocol/speech` | Speech view and acknowledgement codecs | `SpeechRequest`, `CompanionSpeechView`, `CompanionSpeechStreamView`, `CompanionTextSpeechView`, `SpeechAcknowledgement` |
| `protocol/trading` | Trade request and view codec | `TradeRequest`, `TradeProtocolViewCodec` |
| `task` | Task lifecycle contracts and progress throttling | `TaskPhase`, `TaskProgress`, `TaskProgressThrottle`, `ProgressWatch` |

## Server and common packages

Paths are relative to `src/main/java/dev/friendai/`.

| Package | Owns | Entry classes |
|---|---|---|
| `(root)` | Mod entry point | `FriendaiMod` |
| `build` | Server build request handler and client ghost-placement state/controller | `BuildRequestHandler`, `BuildGhostState`, `BuildGhostController` |
| `command` | `/friendai` command tree and subcommands | `FriendaiCommands`, `PlaceCommand`, `CoordinationCommand`, `SkillCommands`, `CompanionCommandExecutor` |
| `common` | Minecraft components from `UserMessage` | `Components` |
| `debug` | World log writers, diagnostic service and access, battle-debug work sets | `LogWriterService`, `LogPaths`, `DiagnosticService`, `DiagnosticCollector`, `DebugService`, `WorkSet` |
| `entity` | Companion entity, body/facing, roster/carry data, chunk loading, placement, equipment text | `CompanionEntity`, `CompanionManager`, `CompanionBody`, `CompanionFacing`, `CompanionRosterData`, `CompanionCarryData`, `CompanionChunkLoader`, `EquipmentText` |
| `features/acquisition/minecraft` | Adapters between root tasks and pure acquisition | `ObtainSubtaskFactory`, `ResourceSearchTaskFactory` |
| `features/acquisition/minecraft/kit` | Live-body expedition kit adapter | `ExpeditionKit` |
| `features/acquisition/minecraft/search` | Acquisition evidence and radius, drop index, resource resolver, search targets | `WorldScan`, `DropIndex`, `ResourceResolver`, `SearchTargets` |
| `features/acquisition/minecraft/task` | Obtain, batch, search and visit tasks with checkpoints | `ObtainTask`, `BatchObtainTask`, `SearchResourceTask`, `VisitResourceTask`, `ResourceSearchDriver`, `ObtainCheckpoints` |
| `features/acquisition/minecraft/tool` | Obtain and resource tool contributors | `ObtainTools`, `ResourceTools` |
| `features/animals` | Pure pet/horse bond models, stray detection, bait/saddle accounting and pet/ride commands | `PetBonds`, `HorseBond` |
| `features/animals/minecraft` | Animal data helpers | `Animals` |
| `features/animals/minecraft/task` | Animal and fishing tasks | `BreedTask`, `FishTask`, `HoneyTask`, `LeadTask`, `MilkTask`, `ShearTask`, `TameTask`, `FishCheckpoints` |
| `features/animals/minecraft/tool` | Animal tool contributor | `AnimalTools` |
| `features/brewing/minecraft/task` | Brewing task and checkpoint | `BrewTask`, `BrewCheckpoints` |
| `features/brewing/minecraft/tool` | Brewing tool contributor | `BrewTools` |
| `features/cartography/minecraft` | Terrain source adapter | `MinecraftTerrainSource` |
| `features/combat/minecraft` | Reflex combat, pursuit, melee timing and hand swap | `CombatController`, `HandSwap` |
| `features/combat/minecraft/task` | Combat tasks and checkpoints | `AttackPlayerTask`, `DefendVillageTask`, `FightDragonTask`, `HuntTask`, `HuntCheckpoints` |
| `features/combat/minecraft/tool` | Combat tool contributor | `CombatTools` |
| `features/construction/minecraft/base` | Server-thread base planning and stage build adapter | `BaseService` |
| `features/construction/minecraft/build` | Blueprint resolution, placement, preview, site search, local palette, reach, materials | `BlueprintResolver`, `PreviewIntent`, `Placement`, `SiteFinder`, `LocalPalette`, `NaturalBlocks`, `Materials`, `ClearScan`, `BuildSiteBoard`, `BuildSiteChest` |
| `features/construction/minecraft/task` | Build, clearing, lighting, placement and special structure tasks | `BuildTask`, `BuildCheckpoints`, `AbandonBuildTask`, `ClearAreaTask`, `LightAreaTask`, `PlaceBlockTask`, `SpecialStructureTask`, `FoundationTask`, `FoundationCheckpoints`, `BaseBuildTask` |
| `features/construction/minecraft/tool` | Construction tool contributors | `ConstructionTools`, `BuildTools`, `FoundationTools`, `StructureTools`, `BaseTools` |
| `features/cooking/minecraft` | Furnace jobs, fuel policy and cooking wait helpers | `FurnaceJobs`, `FurnaceJob`, `FuelPolicy`, `CookingWait`, `FurnaceSlots` |
| `features/cooking/minecraft/task` | Smelting, cooking and station collection tasks | `SmeltTask`, `CookFoodTask`, `CollectSmeltedTask`, `CollectStationTask`, `CookingCheckpoints` |
| `features/cooking/minecraft/tool` | Cooking tool contributor | `CookingTools` |
| `features/coordination/minecraft` | Handoff text adapter | `HandoffText` |
| `features/coordination/minecraft/task` | Handoff throw, receive, leftover collection and owner delivery tasks | `HandoffThrowTask`, `HandoffReceiveTask`, `HandoffCollectTask`, `HandoffGiveOwnerTask` |
| `features/coordination/minecraft/tool` | Coordination tool contributor, access and handover validation | `CoordinationTools`, `CoordinationAccess`, `HandoffValidation`, `HandoffEntries` |
| `features/crafting/minecraft` | Recipe index and station finding | `RecipeIndex`, `Stations` |
| `features/crafting/minecraft/task` | Craft tasks | `CraftTask` |
| `features/crafting/minecraft/tool` | Crafting tool contributor | `CraftingTools` |
| `features/creative/minecraft` | Creative item capability | `CreativeItemCapability` |
| `features/creative/minecraft/task` | Creative item creation task | `CreateItemsTask` |
| `features/creative/minecraft/tool` | Creative tool contributor | `CreativeTools` |
| `features/enchanting/minecraft/task` | Anvil, enchanting-table and grindstone tasks | `AnvilItemTask`, `EnchantItemTask`, `GrindstoneItemTask` |
| `features/enchanting/minecraft/tool` | Enchanting tool contributor | `EnchantTools` |
| `features/exploration/minecraft/task` | Exploration task | `ExploreTask` |
| `features/farming/minecraft` | Crop index, farm pass and snapshot adapters | `CropIndex`, `FarmPass`, `FarmSnapshotBuilder`, `Crops` |
| `features/farming/minecraft/task` | Farm tending, establishment and bonemeal tasks | `FarmTask`, `TendFarmTask`, `EstablishFarmTask`, `BonemealTask`, `FarmCheckpoints` |
| `features/farming/minecraft/tool` | Farming tool contributor | `FarmingTools` |
| `features/fire/minecraft` | Fire scan, hands, reflex and water recovery | `FireScan`, `FireHands`, `FireReflex`, `RecoverWaterTask` |
| `features/fire/minecraft/task` | Extinguish task | `ExtinguishFireTask` |
| `features/fire/minecraft/tool` | Fire tool contributor | `FireTools` |
| `features/instructions/minecraft/tool` | Instruction skill tool contributor and access | `SkillTools`, `SkillToolAccess` |
| `features/interaction` | Pure small-chore, room-entry and building-interior rules: sapling replant, composter, buckets, eggs, own-log strip, doors/threats, interior floors/rooms and furniture layout | `ChoreRules`, `RoomPolicy`, `DoorClosePolicy`, `BuildingInterior`, `InteriorFurnishing` |
| `features/interaction/minecraft` | Door/room runtime controllers, interior scanner, chore tools and player seat service | `DoorCloseController`, `RoomGuard`, `BuildingInteriorScanner`, `PlayerSeatService`, `ChoreTools` |
| `features/interaction/minecraft/task` | Interaction, body, bucket and command tasks | `ApproachTask`, `ReachEntityTask`, `UseBlockTask`, `InteractEntityTask`, `ExecuteCommandTask`, `EmoteTask`, `OpenVaultTask` |
| `features/interaction/minecraft/tool` | Body, interaction and command tool contributors | `BodyTools`, `InteractionTools`, `CommandTools` |
| `features/inventory/minecraft/storage` | Server-thread storage access and query service | `StorageAccess`, `StorageIndexService` |
| `features/inventory/minecraft/task` | Container, item movement, equipment and pickup tasks | `CheckContainerTask`, `DepositTask`, `MoveItemsTask`, `StoreItemsTask`, `TakeItemsTask`, `EquipTask`, `GiveItemsTask`, `MoveItemsCheckpoints` |
| `features/inventory/minecraft/tool` | Inventory and storage tool contributors | `InventoryTools`, `StorageTools` |
| `features/knowledge/minecraft` | Landmark scanner adapter | `LandmarkScanner` |
| `features/memory/minecraft/tool` | Memory, trust and self-knowledge tool contributors and access | `MemoryTools`, `TrustTools`, `SelfTools`, `MemoryAccess`, `TrustAccess`, `SelfAccess` |
| `features/mining/minecraft/mining` | Mining session, guards, catch platform, tree finder | `MiningSession`, `BlockFilter`, `CatchPlatform`, `DropGuard`, `DropRoom`, `TreeFinder`, `ExcavationGuard` |
| `features/mining/minecraft/task` | Mining, felling and excavation tasks with checkpoints | `MineBlockAtTask`, `MineBlocksTask`, `MineBlocksCheckpoints`, `FellTreeTask`, `FellLogsTask`, `ExcavateTask`, `ExcavationCheckpoints`, `TreeCheckpoints` |
| `features/mining/minecraft/tool` | Gathering, block info and excavation tool contributors | `GatheringTools`, `BlockInfoTools`, `ExcavationTools` |
| `features/navigation` | Pure bounded water-surface boat route, boat accounting and narrow lava/fire bridge policy | `WaterRoute`, `LavaBridgePolicy` |
| `features/navigation/minecraft` | Runtime lake/fire bridge helper | `LavaBridgeRuntime` |
| `features/navigation/minecraft/nav` | Resource journey adapter | `ResourceJourney` |
| `features/navigation/minecraft/task` | Movement, travel and approach tasks | `GoToTask`, `FollowTask` (owner or same-owner teammate target), `FlyToTask`, `CircleTask`, `ApproachEntityTask`, `TravelThroughPortalTask`, `StayTask`, `NavigationCheckpoints` |
| `features/navigation/minecraft/tool` | Movement, relative movement and flight tool contributors | `MovementTools`, `RelativeMovementTools`, `FlightTools` |
| `features/placements/minecraft` | Placement ledger service | `PlacedService` |
| `features/placements/minecraft/tool` | Placed-block tool contributor | `PlacedTools` |
| `features/places/minecraft` | Place service (server-thread entry point) | `PlaceService` |
| `features/places/minecraft/task` | Visit-a-place task | `GoToPlaceTask` |
| `features/places/minecraft/tool` | Place tool contributor | `PlaceTools` |
| `features/survival/minecraft` | Hunger watcher, recovery reflex and food subtask factory | `HungerWatcher`, `RecoveryReflex`, `FoodSubtaskFactory` |
| `features/survival/minecraft/selfcare` | Self-care reflex, hands, items and use | `SelfCareReflex`, `SelfCareHands`, `SelfCareFactsBuilder`, `SelfCareItems`, `SelfCareUse` |
| `features/survival/minecraft/task` | Eat, get-food, sleep and recover-drops tasks | `EatTask`, `GetFoodTask`, `SleepTask`, `RecoverDropsTask` |
| `features/survival/minecraft/tool` | Survival tool contributor | `SurvivalTools` |
| `features/trading/minecraft/task` | Trade, barter, inspect, level, refresh and restock tasks | `TradeTask`, `BarterTask`, `InspectTraderTask`, `LevelTraderTask`, `RefreshTradesTask`, `WaitForRestockTask` |
| `features/trading/minecraft/trading` | Merchant sessions, piglin barter and trade guards | `MerchantSession`, `PiglinBarterAdapter`, `MerchantLeases`, `TraderAdapters`, `TradeSessionGuard`, `TraderObserver` |
| `features/trading/minecraft/tool` | Trading tool contributor and access | `TradingTools`, `TradingToolAccess` |
| `integration/voicechat` | Optional Simple Voice Chat plugin | `FriendaiVoicechatPlugin` |
| `llm` | Route resolution and LLM client | `LlmClient` |
| `llm/http` | HTTP transport with retries and key redaction | `HttpTransport` |
| `menu` | Companion inventory menu | `FriendaiMenus`, `CompanionInventoryMenu`, `CompanionEquipmentContainer` |
| `mixin` | Fabric mixins (authoritative list in `friendai.mixins.json`) | `NearestAttackableTargetGoalMixin`, `PlayerAdvancementsMixin`, `EnderDragonFightMixin`, `ItemEntityPickupMixin`, `ItemEntityTargetAccessor`, `BehaviorUtilsBarterOutputMixin`, `PiglinAiInvoker`, `TargetGoalAccessor`, `EnderDragonFightAccessor`, `FishingHookAccessor` |
| `perception/resource` | Resource observation scheduling, sight rays and recent entity sightings | `ObservationScheduler`, `ResourceObserver`, `VisionCone`, `ResourceCandidates`, `ResourceSight`, `FocusedLook`, `CaveEntranceDetector` |
| `server/agent` | Per-server brain wiring: sessions, gateway, planner and free-time drivers, events | `CompanionSessions`, `CompanionSession`, `AgentGatewayFactory`, `PlannerAdapter`, `FreeTimeDriver`, `AutonomyFactsBuilder`, `DevelopmentFactsBuilder`, `RoutineDriver`, `SessionEvents`, `ServerBrainScheduler`, `GoalOutcomeRecorder`, `ConversationExtractionCoordinator` |
| `server/agent/chat` | Chat and voice addressing, live conversation focus, sequential group replies, speaking and order handling | `ChatRouter`, `CompanionRouting`, `ConversationRouter`, `ConversationFocusService`, `ConversationFeedback`, `CompanionSpeaker`, `LocalOrderExecutor`, `TeamOrdersHandler` |
| `server/agent/coordination` | Server-side team coordination and dispatch | `ServerCoordination`, `TeamDispatch`, `SiblingWorkClaims`, `CoordinationToolAccess` |
| `server/agent/perception` | World-backed perception builders | `PerceptionBuilder`, `PerceptionContext`, `AreaMapBuilder`, `UndergroundSurveyBuilder`, `TeammateSource`, `OwnerFocusBuilder` |
| `server/agent/planner` | Planner input assembly | `PlannerInputFactory` |
| `server/agent/social` | Happenings feed and social director | `HappeningFeed`, `SocialDirector` |
| `server/agent/tools` | Tool bootstrap and server-agent tool contributors | `FriendaiTools`, `GoalTools`, `RoutineTools`, `PerceptionTools`, `RoutingTools`, `FreeTimeTools`, `ToolDependencies` |
| `server/cartography` | Terrain sampling service | `TerrainSamplerService` |
| `server/companion/persistence` | Companion body and carry persistence codecs | `CompanionBodyCodec`, `CompanionCarryCodec` |
| `server/construction` | Build site board, site chest, build catalogue/ghost and complete base preview server services | `BuildSiteBoardService`, `BuildCatalogueService`, `BasePreviewService` |
| `server/companion` | Companion execution order, names, pickups and persistence codecs | `CompanionExecution`, `CompanionNames`, `CompanionPickup`, `OwnerPickupReceipts`, `CompanionBodyCodec`, `CompanionCarryCodec` |
| `server/configuration` | Immutable server settings snapshot and resolution | `ServerConfiguration`, `ServerSettings`, `ServerSettingsResolver` |
| `server/creative` | Creative mode service | `CreativeModeService` |
| `server/execution` | Active task lifecycle, coordinator, queue driver, holds, events | `ActiveTaskController`, `ExecutionCoordinator`, `QueueDriver`, `QueueMutationService`, `HoldRegistry`, `TaskEventDispatcher` |
| `server/execution/persistence` | Saved execution state, restore registry and checkpoints | `TaskPersistenceCoordinator`, `SavedExecution`, `SavedExecutionCodec`, `TaskRestoreRegistry`, `RestoreReport` |
| `server/execution/tools` | Feature contributor registry, task tool definitions, queue/control tools, checkpoint restorer | `FeatureToolContributor`, `FeatureToolRegistry`, `TaskToolDefinition`, `QueueTools`, `ControlTools`, `CheckpointRestorer` |
| `server/instructions` | Instruction skill service | `SkillService` |
| `server/memory` | Owner trust confirmations | `TrustConfirmations` |
| `server/net` | Server protocol registration, admission, dispatch and view streams | `FriendaiNetworking`, `ProtocolRequestDispatcher`, `ServerProtocolConnections`, `ServerRequestDispatcher`, `SnapshotBuilder`, `MemoryViewStream`, `TradeViewStream`, `SkinHandler`, `VoiceTranscriptHandler` |
| `server/runtime` | Server lifecycle, service graph, tick pipeline, owner record flush | `ServerRuntime`, `ServerRuntimeFactory`, `ServerServiceGraph`, `ServerTickPipeline`, `OwnerRecordFlush`, `RuntimeResources` |
| `server/trading` | Idle trader refresh service | `TraderRefreshService` |
| `task` | Task contract, context, state and ports | `Task`, `TaskContext`, `TaskState`, `TaskStatus`, `TaskExecutionPort`, `BlockSearchTaskFactory`, `PlaceLookup`, `EndPresence`, `PortalTrips` |
| `task/autonomy` | Place guard and protection text | `PlaceGuard`, `ProtectionText` |
| `task/interact` | Fake-player hands and melee hooks, container sessions/transfers, menu-block and placement helpers | `CompanionHands`, `ContainerSession`, `ContainerTransfer`, `ContainerAccess`, `ContainerTour`, `MenuBlockTask`, `PlaceSpot`, `MakeRoomTask`, `RenovationTask` |
| `task/inventory` | Inventory operations, drop collection, item matching | `InventoryOps`, `ItemMatcher`, `DropCollector`, `DropSettle`, `KeepPolicy`, `CreativeItemLease` |
| `task/plan` | Sequential plans and step factories | `SequenceTask`, `PlanSave`, `PlanEntry`, `StepFactory`, `PlanStepFactory` |
| `task/queue` | Queue guard facts from the world | `CompanionGuardFacts` |
| `task/structure` | Structure site, snapshot and builder adapters | `StructureSite`, `StructureSnapshotBuilder`, `StructureIndex`, `StructureBuilder` |
| `transport/payload` | Fabric payload wrappers for protocol frames | `ProtocolViewS2CPayload`, `ProtocolRequestC2SPayload`, `ProtocolHelloS2CPayload`, `ProtocolAcceptC2SPayload`, `SkinRequestC2SPayload` |
| `transport/protocol` | View/protocol adapters | `CompanionSnapshotProtocolAdapter`, `MovementDebugProtocolAdapter` |
| `world/biome` | Biome lookup adapter | `BiomeLookup` |
| `world/block` | Block breaking, matching, search, scaffolding, tool selection, fluid sealing, open-water search | `BlockBreaker`, `BlockMatcher`, `BlockSearch`, `ToolSelector`, `Scaffold`, `FluidSealer`, `MiningRefusal`, `OpenWater` |
| `world/equipment` | Combat loadout selection | `Equipment` |
| `world/food` | Food item facts and the eating loop | `Food`, `EatingController`, `BodyUse` |
| `world/item` | Fuel burn timings | `FuelTimings` |
| `world/movement` | Navigator, path executor, cell view, material gathering, movement helpers | `Navigator`, `PathExecutor`, `LevelCellView`, `MaterialGatherer`, `MaterialPicker`, `FlightNavigator`, `Approach` |
| `world/placement` | Placement ledger recording | `PlacementLedger` |
| `world/targeting` | Near resolver and world threats | `NearResolver`, `Threats` |

## Client packages

Paths are relative to `src/client/java/dev/friendai/client/`.

| Package | Owns | Entry classes |
|---|---|---|
| `(root)` | Client entry point | `FriendaiClient` |
| `audio` | Local model download/managers, native audio guard, local TTS engine | `LocalSttBundleManager`, `VoiceModelManager`, `LocalTtsEngine`, `NativeAudioGuard` |
| `companion/session` | Client-side session for one connection | `CompanionClientSession` |
| `config` | YACL settings screen, settings lifecycle, client config coordinator, Mod Menu | `ClientConfigurationCoordinator`, `FriendaiConfigScreen`, `ModMenuIntegration`, `SettingsScreenLifecycle`, `SettingsDraftSession`, `ProviderModelControls` |
| `debug` | In-world debug renderers and formatters | `ActionDebugState`, `ActionDebugRenderer`, `MovementDebugState`, `MovementDebugRenderer`, `ActionDebugFormatter` |
| `net` | Payload receivers | `ClientProtocolNetworking` |
| `render` | Companion entity renderer | `CompanionRenderer`, `CompanionModel`, `CompanionRenderState`, `SpeakingIndicator` |
| `runtime` | Client lifecycle | `ClientRuntime`, `ClientLifecycle` |
| `skin` | Client skin cache and sources | `SkinCache`, `SkinSources` |
| `tts` | Client speech synthesis, playback and keybind | `SpeechRuntime`, `SpeechOutput`, `SpeechPlayback`, `SpeechBackend`, `SpeechKeybind` |
| `ui` | Companion menu, first-person view, tabs, HUD, keybinds, toasts | `CompanionControlScreen`, `CompanionViewScreen`, `CompanionStrip`, `CompanionInventoryScreen`, `ClientKeys`, `ClientToasts`, `ControlTab`, `QueuePanel`, `ClientRosterSource` |
| `voice` | Microphone capture, push-to-talk, cloud/local STT, wake word | `VoiceRuntime`, `MicCapture`, `PushToTalkHandler`, `CloudStt`, `WhisperLocalStt`, `SherpaStt`, `WakeWordHandler` |
| `voicechat` | Optional voice-chat capture and playback | `VoiceChatPlayback`, `VoiceChatMicrophone` |

## Tests and where to find them

- **Engine unit tests** mirror the engine package under `engine/src/test/java/dev/friendai/<path>` (for example
  `agent/turn/RequestBudgetTest`). Shared pure fakes live in `engine/src/testFixtures/java/dev/friendai/testutil` and
  package-specific fixtures (for example `agent/autonomy/Facts`). Prompt goldens are in
  `engine/src/test/resources/prompt-golden/`; rewrite them with `./gradlew updatePromptGolden`.
- **Root unit tests** live in `src/test/java/dev/friendai/`: most newer tests mirror the root package path, while
  older flat packages (`agent`, `brain`, `chat`, `combat`, `crafting`, `debug`, `knowledge`, `memory`, `mining`,
  `movement`, `pathing`, `perception`, `place`, `placed`, `queue`, `skill`, `skin`, `store`, `structure`, `survival`,
  `text`, `tool`, `trading`, `transport`, `tree`, `voice`, `world`) still hold adapter tests by topic. Root-only
  helpers live beside their package under `src/test/java/dev/friendai/`.
- **Fabric GameTests** live in `src/gametest/java/dev/friendai/test/<Area>Tests.java`; the shared harness is
  `GameTestSupport`, `GameTestArenas`, `GameTestToolRegistry`, `OrderGateway` and `TaskTrace`. A new class must be
  registered in `src/gametest/resources/fabric.mod.json` and one shard of `.github/gametest-shards.json`
  (`./gradlew verifyGametestShards`). Run one class with
  `./gradlew runGameTest -Dfabric-api.gametest.filter='friendai-gametest:<class>_tests_*'`; the
  [`writing-gametests`](../.agents/skills/writing-gametests/SKILL.md) skill has the mechanics.

Common GameTest groups (grep the class name when you need a covering test):

| Area | Test classes |
|---|---|
| Movement and interaction | `PathingTests`, `PaceTests`, `NavigatorStateTests`, `MovementHandoffTests`, `ResourceJourneyTests`, `InteractTests`, `UseBlockTests`, `BucketTests`, `BodyLanguageTests` |
| Mining, building and territory | `MiningTests`, `MineBlocksTests`, `ExcavationTests`, `TreeFellingTests`, `BuildTests`, `ClearTests`, `PlaceBlockTests`, `LightAreaTests`, `StructureTests`, `PlacedBlockTests`, `PlaceTests`, `ProtectionTests` |
| Items and storage | `ItemTaskTests`, `InventoryWindowTests`, `StorageTests`, `DropPickupTests`, `DeliveryEvidenceTests`, `MenuHandsTests` |
| Survival, farming and crafting | `FarmingTests`, `CookingTests`, `CraftingTests`, `BrewingTests`, `HungerTests`, `ExperienceTests`, `SelfCareTests`, `RecoveryTests`, `CompanionDeathTests`, `FireTests` |
| Combat and animals | `CombatTests`, `CombatMechanicsTests`, `CombatTacticsTests`, `CombatRangedTests`, `CombatPotionTests`, `CombatDefenseTests`, `CombatCoordinationTests`, `ThreatClassificationTests`, `AnimalTests`, `EndFightTests` |
| Trading and creative | `TradingAuthorityTests`, `TradingToolsTests`, `TradingTaskTests`, `TradingTransactionTests`, `TradingBarterTaskTests`, `TradingBarterAttributionTests`, `TradingConsentTests`, `TradingMenuTests`, `TradingRefreshTests`, `Creative*Tests`, `AnvilSkillTests`, `EnchantSkillTests`, `GrindstoneSkillTests` |
| Brain, queue and autonomy | `BrainServiceTests`, `GoalTests`, `GoalTickTests`, `PlanTests`, `PlannerTests`, `ConditionalPlansTests`, `QueueTests`, `TaskTests`, `TaskFaceTests`, `ActiveTaskLifecycleTests`, `PauseWorkTests`, `RoutineTests`, `FreeTimeTests`, `TeamDelegationTests`, `TeamBenchmarkTests`, `CompanionSiblingTests`, `CompanionCoordinationTests`, `ToolCatalogTests`, `ToolChoiceTests`, `ToolTests` |
| Social, memory and perception | `AudienceTests`, `SocialBondTests`, `SocialOpeningTests`, `MemoryTests`, `MemoryMenuTests`, `SelfKnowledgeTests`, `PerceptionTests`, `LiveCompanionTests`, `LiveUnderstandingTests`, `LocalOrderTests`, `TrustTests`, `GuestTests`, `SkillsTests` |
| Client, menu, protocol and diagnostics | `SpeechTests`, `VoiceTests`, `CompanionControlTests`, `CompanionRosterTests`, `CompanionRosterActionTests`, `SettingsCommandTests`, `ConfigurationApplyTests`, `ProtocolAccessTests`, `OwnerViewTests`, `TerrainMapTests`, `SkinRenameTests`, `LoggingTests`, `MetricsSoakTests`, `SoakTests`, `TickBudgetTests`, `SessionLifecycleTests` |

The client-only YACL settings GameTests run through `test/client/FriendaiClientGameTests`
(`./gradlew runClientGameTest`).

## Other repository areas

| Path | What lives there |
|---|---|
| `AGENTS.md`, `CLAUDE.md`, `CONTRIBUTING.md` | Rules, harness specifics and the human summary. |
| `ARCHITECTURE.md` | Package contracts, runtime flows, persistence, protocol and permissions; grep its headings first. |
| `architecture/` | This map, `MINECRAFT_API.md` (26.3 API notes and lookup commands), enforced dependency rules (`RULES.md`), coupling baseline and settings inventory. |
| `GLOSSARY.md` | Definition of domain terms. |
| `.agents/skills/` | Conditional procedures shared by all agents (`navigating-code`, `mixins`, `common-recipes`, `testing-workflow`, `writing-gametests`, `executing-todo-items`, …); `.claude/skills/` mirrors them for Claude Code. |
| `.claude/agents/`, `.codex/agents/`, `.opencode/agents/` | Per-harness read-only explorer, implementer and reviewer agents. |
| `src/main/resources/assets/friendai/lang/` | Player-facing translations; `en_us.json` is the source of truth and every locale mirrors its keys. |
| `src/main/resources/assets/friendai/skills/` | Builtin instruction skill bodies and index (`BuiltinSkills`). |
| `src/gametest/resources/data/friendai-gametest/` | GameTest test-environment data and world setup. |
| `site/app.js`, `site/i18n.ru.js` | Capability map data and Russian text (keep current with features). |
| `scripts/` | Docs check, GamTest shard runner, release and capability-count checks. |
| `build.gradle`, `engine/build.gradle`, `gradle.properties` | Build, engine setup and every version including `mod_version`. |
