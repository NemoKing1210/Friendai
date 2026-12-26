package dev.friendai.server.agent;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import dev.friendai.agent.goal.GoalService;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.plan.PlanProposal;
import dev.friendai.agent.plan.PlannerInput;
import dev.friendai.agent.turn.PlannerPort;
import dev.friendai.debug.DebugService;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolRegistry;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.foundation.concurrent.CancelLink;
import dev.friendai.foundation.diagnostics.LogKind;
import dev.friendai.infrastructure.config.ServerConfig;
import dev.friendai.infrastructure.persistence.places.PlaceStore;
import dev.friendai.server.agent.perception.PerceptionContext;
import dev.friendai.server.agent.planner.PlannerInputFactory;
import dev.friendai.server.execution.tools.QueueToolAccess;
import dev.friendai.server.execution.tools.TaskToolDefinition;
import dev.friendai.server.instructions.SkillService;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.server.MinecraftServer;

/**
 * Planner consultation for one server: builds the input for an occasion, asks the owner's planner (or its test
 * override) and gives the brain the port it queues a proposal through. All calls are made on the server thread
 * except the model request itself, which completes on the gateway's thread.
 */
final class PlannerFacade {
    private final MinecraftServer server;
    private final Supplier<ServerConfig> config;
    private final SkillService skills;
    private final PlannerAdapter planners;
    private final DebugService debug;
    private final Supplier<PerceptionContext> perceptionContext;
    private final Map<String, TaskToolDefinition> taskTools;
    private final Map<String, TaskToolDefinition> planTools;
    private final PlaceStore places;
    private final GoalService goals;
    private final dev.friendai.agent.autonomy.FreeTimeService freeTimeService;
    private final ToolRegistry<CompanionEntity> tools;
    private final Function<UUID, CompanionSession> sessionFor;
    private final Function<CompanionEntity, CompanionSession> companionSession;
    private final BiFunction<CompanionEntity, UUID, Caller> callerFor;
    private final QueueToolAccess queueAccess;

    PlannerFacade(
            MinecraftServer server,
            Supplier<ServerConfig> config,
            SkillService skills,
            PlannerAdapter planners,
            DebugService debug,
            Supplier<PerceptionContext> perceptionContext,
            Map<String, TaskToolDefinition> taskTools,
            Map<String, TaskToolDefinition> planTools,
            PlaceStore places,
            GoalService goals,
            dev.friendai.agent.autonomy.FreeTimeService freeTimeService,
            ToolRegistry<CompanionEntity> tools,
            Function<UUID, CompanionSession> sessionFor,
            Function<CompanionEntity, CompanionSession> companionSession,
            BiFunction<CompanionEntity, UUID, Caller> callerFor,
            QueueToolAccess queueAccess) {
        this.server = server;
        this.config = config;
        this.skills = skills;
        this.planners = planners;
        this.debug = debug;
        this.perceptionContext = perceptionContext;
        this.taskTools = taskTools;
        this.planTools = planTools;
        this.places = places;
        this.goals = goals;
        this.freeTimeService = freeTimeService;
        this.tools = tools;
        this.sessionFor = sessionFor;
        this.companionSession = companionSession;
        this.callerFor = callerFor;
        this.queueAccess = queueAccess;
    }

    /**
     * Normalizes acquisition steps in a plan repair or tree replacement so a planner-written {@code explore:false}
     * does not make the repaired order fail on its first tick. New orders and free-time plans keep their own paths.
     */
    static PlanProposal normalizeRepairExplore(PlanProposal proposal, ServerConfig config) {
        if (proposal.targetPlanId() <= 0) return proposal;
        JsonArray normalized = FreeTimePlanGate.normalizedExplore(proposal.stepsJson(), config);
        if (normalized.equals(proposal.stepsJson())) return proposal;
        dev.friendai.execution.queue.PlanDefinition plan;
        try {
            plan = dev.friendai.execution.queue.PlanCodec.fromJson(normalized);
        } catch (IllegalArgumentException refused) {
            return proposal;
        }
        return new PlanProposal(
                plan,
                normalized,
                proposal.rationale(),
                proposal.expectedOutcome(),
                proposal.targetPlanId(),
                proposal.targetFingerprint(),
                proposal.targetGoal(),
                proposal.stage());
    }

    /** The session of the named body, or the owner's primary session when no body is named. */
    private CompanionSession sessionOf(UUID owner, CompanionEntity companion) {
        return companion == null ? sessionFor.apply(owner) : companionSession.apply(companion);
    }

    /** One planner input builder for this owner's live companion; both the brain and free time ask it. */
    PlannerInputFactory inputs(UUID owner, CompanionEntity companion) {
        CompanionSession session = sessionOf(owner, companion);
        return new PlannerInputFactory(
                companion,
                perceptionContext,
                planTools,
                () -> places.book(owner).all(),
                () -> goals.board(owner),
                config,
                session::verifiedFacts,
                () -> freeTimeService,
                (caller, text) -> session.dialogueFor(caller, text));
    }

    /** Asks the owner's planner (or its test override) for a plan; may complete on any thread. */
    CompletableFuture<PlanProposal> propose(UUID owner, PlannerInput input) {
        return propose(owner, input, false, () -> false);
    }

    CompletableFuture<PlanProposal> propose(UUID owner, PlannerInput input, boolean autonomous) {
        return propose(owner, input, autonomous, () -> false);
    }

    CompletableFuture<PlanProposal> propose(UUID owner, PlannerInput input, BooleanSupplier cancelled) {
        return propose(owner, input, false, cancelled);
    }

    CompletableFuture<PlanProposal> propose(
            UUID owner, PlannerInput input, boolean autonomous, BooleanSupplier cancelled) {
        return propose(owner, input, autonomous, cancelled, null);
    }

    /**
     * The same consultation under an explicit identity: the instructions, profile and description are assembled as
     * the request's or repaired plan's own principal, while the provider settings stay scoped to the companion owner.
     * A null identity is the owner's own consultation (a free-time shift or a direct drive).
     *
     * <p>This path is outside a chat turn (a free-time shift or a direct drive), and each caller already carries its
     * own retry budget and cancellation; a request slot for the <em>turn</em> loop is taken by the brain when a turn
     * starts, so this call does not take one. A shift is at most one request per owner at a time.
     */
    CompletableFuture<PlanProposal> propose(
            UUID owner, PlannerInput input, boolean autonomous, BooleanSupplier cancelled, Caller consultAs) {
        return propose(
                owner,
                input,
                autonomous,
                cancelled,
                consultAs,
                CompanionManager.get(server).find(owner).orElse(null));
    }

    /**
     * The same consultation for one explicitly named companion: its own session (log trace, companion identity and
     * skill book) is used instead of the owner's primary body.
     */
    CompletableFuture<PlanProposal> propose(
            UUID owner, CompanionEntity companion, PlannerInput input, boolean autonomous, BooleanSupplier cancelled) {
        return propose(owner, input, autonomous, cancelled, null, companion);
    }

    /** The same named-companion consultation under an explicit principal. */
    CompletableFuture<PlanProposal> propose(
            UUID owner,
            CompanionEntity companion,
            PlannerInput input,
            boolean autonomous,
            BooleanSupplier cancelled,
            Caller consultAs) {
        return propose(owner, input, autonomous, cancelled, consultAs, companion);
    }

    /**
     * Admits a proposal prepared in the background at its plan boundary through the same game planner port the
     * brain uses. Returns empty when the goal revision, live plan link or the principal's access changed since the
     * request; otherwise the port's admission result, which re-checks the goal's unmet criteria and the queue.
     */
    java.util.Optional<ToolResult> admitPrepared(
            UUID owner,
            CompanionEntity companion,
            Caller actor,
            dev.friendai.agent.plan.PlanSubject.ActiveGoal subject,
            dev.friendai.agent.goal.Goal preparedFor,
            PlanProposal proposal) {
        if (actor == null || preparedFor == null || proposal == null || companion == null) {
            return java.util.Optional.empty();
        }
        var board = goals.board(owner);
        var live = board.find(subject.goalId()).orElse(null);
        if (live == null
                || live.status() != dev.friendai.agent.goal.GoalStatus.ACTIVE
                || live.planId() != 0
                || !dev.friendai.agent.goal.GoalRevision.same(live, preparedFor)) {
            return java.util.Optional.empty();
        }
        Caller liveActor = callerFor.apply(companion, actor.uuid());
        if (liveActor == null
                || liveActor.access() == null
                || liveActor.access().ordinal() < actor.access().ordinal()) {
            return java.util.Optional.empty();
        }
        PlanProposal fresh = new PlanProposal(
                proposal.plan(),
                proposal.stepsJson(),
                proposal.rationale(),
                proposal.expectedOutcome(),
                proposal.targetPlanId(),
                proposal.targetFingerprint(),
                live,
                proposal.stage());
        CompanionSession session = sessionOf(owner, companion);
        return java.util.Optional.of(new GamePlannerPort(owner, companion, session).apply(liveActor, subject, fresh));
    }

    private CompletableFuture<PlanProposal> propose(
            UUID owner,
            PlannerInput input,
            boolean autonomous,
            BooleanSupplier cancelled,
            Caller consultAs,
            CompanionEntity companion) {
        String task = companion == null ? "" : companion.executionCoordinator().currentToolName();
        boolean combat = companion != null
                && companion.combatController().state()
                        != dev.friendai.features.combat.minecraft.CombatController.State.IDLE;
        Caller identity = consultAs == null ? new Caller(owner, "", AccessLevel.OWNER) : consultAs;
        var skillSession = skills.begin(
                owner,
                identity,
                dev.friendai.agent.plan.PlannerInstructionTrigger.text(input),
                dev.friendai.agent.turn.TurnKind.EVENT,
                task,
                autonomous,
                true,
                combat,
                companion == null ? null : companion.companionId().orElse(null));
        java.util.List<dev.friendai.agent.prompt.PromptSection> sections =
                new java.util.ArrayList<>(skillSession.sections());
        if (autonomous) {
            sections.add(new dev.friendai.agent.prompt.SkillPromptSection(
                    "free-time-gather",
                    "Free-time gathering: leave explore enabled (omit it or set it true) on obtain_item and"
                            + " obtain_items steps so the companion may look around and dig for a resource that is not"
                            + " known yet. Set explore=false only when the settings forbid that search or the player"
                            + " forbade leaving the spot.",
                    35));
        }
        if (input.targetPlanId() > 0) {
            sections.add(new dev.friendai.agent.prompt.SkillPromptSection(
                    "repair-gather",
                    "When repairing or replacing a plan, leave explore enabled (omit it or set it true) on obtain_item"
                            + " and obtain_items steps: an owner order that failed on an unseen resource needs the"
                            + " companion to look around and dig for it, not fail again with exploring off.",
                    35));
        }
        return planners.propose(
                sessionOf(owner, companion),
                input.withInstructions(sections, config.get().agent.promptBudget),
                cancelled);
    }

    /** The effective model used for plan drafting, after unknown or unusable profiles fall back. */
    String model() {
        return planners.model();
    }

    /** Adds an operator-only planner lifecycle entry. Call on the server thread. */
    void debugLog(UUID owner, String text) {
        debug.logOf(owner).add(LogKind.PLANNER, text);
    }

    /** The port one brain consults: it owns what the plan is, asks for a proposal and applies the answer. */
    PlannerPort portFor(UUID owner, CompanionEntity companion, CompanionSession session) {
        return new GamePlannerPort(owner, companion, session);
    }

    /** Lets one companion's brain consult the planner and queue what it proposes. */
    private final class GamePlannerPort implements PlannerPort {
        private final UUID owner;
        private final CompanionEntity companion;
        /** The owner's session, whose runtime replan budget planless plans spend. */
        private final CompanionSession session;

        private final PlannerInputFactory factory;
        /**
         * The identity the input being consulted was built for. A consultation is one per turn, so the proposal that
         * follows an input belongs to the principal that input was scoped to — never to the owner by default.
         */
        private Caller consultedAs;

        GamePlannerPort(UUID owner, CompanionEntity companion, CompanionSession session) {
            this.owner = owner;
            this.companion = companion;
            this.session = session;
            this.factory = inputs(owner, companion);
        }

        /**
         * A plan is owned when it is queued for this companion and its principal still holds every step's access.
         * A plan whose owner was revoked is cancelled at activation instead of being replanned.
         */
        @Override
        public boolean ownsPlan(long planId) {
            var queue = companion.executionCoordinator().queue();
            var plan = queue.plan(planId);
            if (plan.isEmpty()) return false;
            List<dev.friendai.execution.queue.Job> jobs = queue.jobsOfPlan(planId);
            if (jobs.isEmpty()) {
                // A structured plan materializes its jobs lazily, so an empty job list is not proof of access. Its
                // authority is the principal stored on its own actions: a tree that names no principal, or names more
                // than one, cannot be attributed to the owner and is not held.
                var definition = plan.get().definition();
                var soleAction = dev.friendai.agent.plan.PlanAuthority.soleActionPrincipal(definition);
                if (soleAction.isEmpty()) return false;
                Caller resolved = callerFor.apply(companion, soleAction.get());
                return definition != null
                        && dev.friendai.agent.plan.PlanAuthority.holdsTree(definition, resolved, this::requiredAccess);
            }
            UUID principal = dev.friendai.agent.plan.PlanAuthority.principal(jobs, owner);
            Caller resolved = callerFor.apply(companion, principal);
            return dev.friendai.agent.plan.PlanAuthority.holds(jobs, resolved, this::requiredAccess);
        }

        @Override
        public boolean freeTimeChoicePending() {
            var state = freeTimeService.state(owner);
            var id = companion.companionId().orElse(null);
            if (!state.on() || !state.awaitingChoiceFor(id)) return false;
            if (companion.executionCoordinator().hasWork()) return false;
            var shift = state.shiftFor(id);
            return shift == null
                    || shift.companion() == null
                    || companion.companionId().filter(shift.companion()::equals).isPresent();
        }

        private dev.friendai.execution.tool.AccessLevel requiredAccess(String tool) {
            var definition = planTools.get(tool);
            if (definition == null) definition = taskTools.get(tool);
            return definition == null ? null : definition.minAccess();
        }

        @Override
        public Optional<PlannerPort.Refusal> preflight(dev.friendai.agent.plan.PlanSubject subject, Caller caller) {
            return preflight(subject, caller, null);
        }

        @Override
        public Optional<PlannerPort.Refusal> preflight(
                dev.friendai.agent.plan.PlanSubject subject,
                Caller caller,
                dev.friendai.agent.turn.UtteranceReferent referent) {
            if (subject instanceof dev.friendai.agent.plan.PlanSubject.OwnerOrder order
                    && unresolvedReference(order, caller, referent)) {
                debugLog(owner, "planner skipped: the order points at something no evidence resolves");
                return Optional.of(new PlannerPort.Refusal(
                        "unresolved-referent",
                        "This order points at something the conversation does not establish (for example \"the "
                                + "second one\" or \"there\"), and that cannot be guessed. Ask the player one short "
                                + "question naming what is missing — which design, which place, which one — and start "
                                + "nothing until they answer."));
            }
            if (subject instanceof dev.friendai.agent.plan.PlanSubject.TroubledPlan trouble) {
                // Preflight the targeted frame with the same rule the patch itself enforces: a proposal that could not
                // be applied must not cost a provider call or a replan attempt. The failure is still reported to the
                // model, which is where the owner's recovery line comes from.
                Optional<String> refusal = dev.friendai.execution.queue.PlanPatchPolicy.rejectPlan(
                        companion.executionCoordinator().queue(), trouble.planId());
                if (refusal.isPresent()) {
                    debugLog(owner, "planner skipped: " + refusal.get());
                    return Optional.of(new PlannerPort.Refusal(
                            "plan-not-patchable",
                            "Automatic replacement was skipped: " + refusal.get()
                                    + ". Keep the completed work. Read queue_show; fix the cause with ordinary tools, "
                                    + "then use queue_edit action=retry or action=update on the stopped step. Do not add "
                                    + "another copy or create another primary goal."));
                }
                // A plan that follows a goal spends the goal's own replan budget; a planless one spends a
                // runtime-only counter, so a plan cannot replan forever without a goal record to stop it.
                if (!hasLinkedGoal(trouble.planId())) {
                    if (session.planReplans().exhausted(trouble.planId(), config.get().agent.maxReplans)) {
                        return Optional.of(new PlannerPort.Refusal(
                                "replan-budget-spent",
                                "No further retries are available for this work. Report the blocker; do not "
                                        + "restart the same work."));
                    }
                }
            }
            return Optional.empty();
        }

        @Override
        public Optional<PlannerInput> inputFor(
                dev.friendai.agent.plan.PlanSubject subject, Caller caller, String failure) {
            return inputFor(subject, caller, failure, null);
        }

        @Override
        public Optional<PlannerInput> inputFor(
                dev.friendai.agent.plan.PlanSubject subject,
                Caller caller,
                String failure,
                dev.friendai.agent.turn.UtteranceReferent referent) {
            Caller consult = consultCaller(subject, caller);
            consultedAs = consult;
            Optional<PlannerInput> input = factory.build(subject, consult, failure, referent);
            if (input.isPresent()
                    && subject instanceof dev.friendai.agent.plan.PlanSubject.TroubledPlan trouble
                    && !hasLinkedGoal(trouble.planId())) {
                session.planReplans().attempt(trouble.planId());
            }
            return input;
        }

        /**
         * Whether the order depends on a reference nothing grounds. The dialogue and the remembered facts come from
         * the same session blocks the reply prompt uses, so a reference is resolvable only from evidence the model
         * would have had; a known place, or the block the player pointed at, grounds it too. Asking is the only
         * honest answer when none of those exists, and no provider call is spent finding that out.
         */
        private boolean unresolvedReference(
                dev.friendai.agent.plan.PlanSubject.OwnerOrder order,
                Caller caller,
                dev.friendai.agent.turn.UtteranceReferent referent) {
            String dimension = companion.level() instanceof net.minecraft.server.level.ServerLevel level
                    ? level.dimension().identifier().toString()
                    : "";
            // A place in another dimension is not somewhere the order can mean "there" today.
            boolean matchingPlace = config.get().places.enabled
                    && caller.access().allows(AccessLevel.TRUSTED)
                    && places.book(owner).all().stream()
                            .anyMatch(place -> place.dimension().equals(dimension));
            // A look into the sky, or an aim taken in another dimension, is not a target.
            boolean pointedTarget = referent != null
                    && referent.hasTarget()
                    && referent.speaker().equals(caller.uuid())
                    && referent.dimension().equals(dimension);
            CompanionSession.Dialogue evidence = session.dialogueFor(caller, order.text());
            return dev.friendai.agent.plan.PlanReferencePolicy.unresolved(
                    order.text(),
                    String.join("\n", evidence.dialogue()),
                    // Only a retrieval hit proves memory speaks to this line; a block that merely exists (the
                    // learned language, a player's nickname) settles nothing about "the second version".
                    evidence.memoryGrounds(),
                    matchingPlace,
                    pointedTarget);
        }

        /**
         * Who one consultation runs as. A troubled plan runs as its own principal, resolved from its jobs right now, so
         * a guest's failed plan is replanned with that guest's tools and never with the owner's; every other subject
         * runs as the caller the turn already fixed.
         */
        private Caller consultCaller(dev.friendai.agent.plan.PlanSubject subject, Caller turnCaller) {
            List<dev.friendai.execution.queue.Job> jobs =
                    subject instanceof dev.friendai.agent.plan.PlanSubject.TroubledPlan trouble
                            ? companion.executionCoordinator().queue().jobsOfPlan(trouble.planId())
                            : List.of();
            UUID principal = dev.friendai.agent.plan.PlanAuthority.consultAs(subject, jobs, owner, turnCaller.uuid());
            return callerFor.apply(companion, principal);
        }

        private boolean hasLinkedGoal(long planId) {
            return goals.board(owner).all().stream()
                    .anyMatch(goal -> CompanionSessions.goalMatchesPlan(owner, goal, planId, companion));
        }

        @Override
        public CompletableFuture<PlanProposal> propose(PlannerInput input) {
            return propose(input, () -> false);
        }

        @Override
        public CompletableFuture<PlanProposal> propose(PlannerInput input, BooleanSupplier cancelled) {
            var goalSnapshot = goals.board(owner).find(input.goal().id()).orElse(null);
            // Instructions, profile and description are assembled as the requester this input was built for; the
            // provider settings still come from the companion owner through the planner adapter.
            var request = PlannerFacade.this.propose(owner, input, false, cancelled, consultedAs, companion);
            var tagged = request.thenApply(proposal -> new PlanProposal(
                    proposal.plan(),
                    proposal.stepsJson(),
                    proposal.rationale(),
                    proposal.expectedOutcome(),
                    input.targetPlanId(),
                    input.targetFingerprint(),
                    goalSnapshot,
                    proposal.stage()));
            CancelLink.link(tagged, request);
            return tagged;
        }

        /**
         * Checks a plan the owner asked to see without queueing it. The shipped {@code plan_validate} tool is the
         * same parser and allowlist {@code queue_add} uses, so a presented plan is the plan that would be queued; a
         * repair is checked against its own queue frame when the owner approves it.
         */
        @Override
        public ToolResult validate(Caller caller, dev.friendai.agent.plan.PlanSubject subject, PlanProposal proposal) {
            if (!(subject instanceof dev.friendai.agent.plan.PlanSubject.OwnerOrder)) {
                return ToolResult.ok("");
            }
            JsonObject args = new JsonObject();
            args.add("steps", proposal.stepsJson());
            ToolResult result = tools.bind(companion)
                    .execute(
                            new ToolCall("planner", "plan_validate", args, args.toString(), null),
                            consultCaller(subject, caller));
            if (result.error()) {
                debugLog(owner, "planner disposition=proposal refused");
                return result;
            }
            // The same measurable-order rule approval applies, applied while the owner is looking at the proposal: an
            // incomplete plan is refused here instead of being offered as ready and then refused when they approve it.
            var order = orderOf(subject, goals.board(owner), proposal).orElse(null);
            ToolResult admitted = dev.friendai.server.execution.tools.QueueTools.admitOrder(
                    order, java.util.List.of(), proposal.plan());
            debugLog(owner, admitted.error() ? "planner disposition=proposal refused" : "planner disposition=proposed");
            return admitted.error() ? admitted : result;
        }

        @Override
        public void blocked(Caller caller, dev.friendai.agent.plan.PlanSubject subject, String reason) {
            if (!(subject instanceof dev.friendai.agent.plan.PlanSubject.ActiveGoal goal)) return;
            var board = goals.board(owner);
            if (board.block(goal.goalId(), reason)) {
                goals.save(owner);
                debugLog(owner, "planner blocked goal #" + goal.goalId() + ": " + reason);
            }
        }

        @Override
        public ToolResult apply(Caller caller, dev.friendai.agent.plan.PlanSubject subject, PlanProposal proposal) {
            proposal = normalizeRepairExplore(proposal);
            // The proposal is applied as the same principal it was planned for, resolved from live owner and trust
            // data now: a grant revoked while the provider was answering cannot queue or patch with the access the
            // turn started with. A repair keeps running as its plan's own principal, whose steps are rechecked below.
            Caller actor = consultCaller(subject, caller);
            if (proposal.targetPlanId() > 0 && !proposal.targetFingerprint().isBlank()) {
                String current = dev.friendai.execution.queue.PlanFingerprint.of(
                        companion.executionCoordinator().queue(), proposal.targetPlanId());
                if (dev.friendai.agent.plan.PlannerStaleCheck.stale(proposal.targetFingerprint(), current)) {
                    return ToolResult.error("the plan changed since the proposal; re-plan it");
                }
            }
            if (proposal.targetPlanId() > 0) {
                long planId = proposal.targetPlanId();
                var plan = companion.executionCoordinator().queue().plan(planId).orElse(null);
                if (plan == null) return ToolResult.error("plan #" + planId + " is no longer queued");
                // Access or the tool set can change between propose and apply; re-check the whole plan now, so a
                // proposal whose steps the principal can no longer run is refused instead of half-applied.
                if (!ownsPlan(planId)) {
                    return ToolResult.error("access was revoked after the proposal");
                }
                if (plan.definition() != null
                        && companion
                                .executionCoordinator()
                                .queue()
                                .jobsOfPlan(planId)
                                .isEmpty()) {
                    // The replacement tree is admitted exactly as a new plan would be: every step's principal must hold
                    // its tool's access and any unknown/denied tool is refused before the tree is installed, so a
                    // proposal drafted before a revocation cannot sneak an unauthorized tree in.
                    String denied = proposal.plan().executableActions().stream()
                            .map(dev.friendai.execution.queue.QueuedStep::tool)
                            .filter(tool -> !planTools.containsKey(tool) && !taskTools.containsKey(tool))
                            .findFirst()
                            .orElse(null);
                    if (denied != null) return ToolResult.error("plan step names an unavailable tool: " + denied);
                    if (!dev.friendai.agent.plan.PlanAuthority.holdsTree(
                            proposal.plan(), actor, this::requiredAccess)) {
                        return ToolResult.error("access was revoked after the proposal");
                    }
                    // The parser leaves every action unbound; the repaired tree goes through the same binding a new
                    // plan gets, so its steps carry the consulting principal instead of a null that later reads as
                    // the owner.
                    java.util.Map<String, TaskToolDefinition> known = new java.util.HashMap<>(planTools);
                    known.putAll(taskTools);
                    var bound = dev.friendai.server.execution.tools.QueueTools.bindPlan(proposal.plan(), known, actor);
                    String admissionProblem =
                            dev.friendai.server.execution.tools.QueueTools.admissionProblem(companion, actor, bound);
                    if (admissionProblem != null) {
                        debugLog(owner, "planner disposition=tree repair refused");
                        return ToolResult.error(admissionProblem);
                    }
                    var patch = dev.friendai.execution.queue.PlanPatch.apply(
                            companion.executionCoordinator().queue(),
                            planId,
                            proposal.targetFingerprint(),
                            List.of(),
                            0,
                            plan.definition().nodes().size(),
                            bound.nodes());
                    debugLog(
                            owner,
                            patch.ok() ? "planner disposition=tree patched" : "planner disposition=tree patch refused");
                    return patch.ok() ? ToolResult.ok(patch.text()) : ToolResult.error(patch.text());
                }
                // The failed step is what blocked the plan, so it is what a repair replaces; only a plan with no
                // failed step patches its first pending one. The preflight above uses the same selection.
                var target = dev.friendai.execution.queue.PlanPatchPolicy.repairTarget(
                                companion.executionCoordinator().queue(), planId)
                        .orElse(null);
                if (target == null) return ToolResult.error("plan #" + planId + " has no step to repair");
                JsonObject edit = new JsonObject();
                edit.addProperty("action", "replace");
                edit.addProperty("job", target.id());
                edit.addProperty("expected", proposal.targetFingerprint());
                edit.add("steps", proposal.stepsJson());
                ToolResult result = tools.bind(companion)
                        .execute(new ToolCall("planner", "queue_edit", edit, edit.toString(), null), actor);
                debugLog(owner, result.error() ? "planner disposition=patch refused" : "planner disposition=patched");
                return result;
            }
            // An active-goal proposal can attach only to the revision supplied to the planner.
            var board = goals.board(owner);
            boolean activeGoal = subject instanceof dev.friendai.agent.plan.PlanSubject.ActiveGoal;
            if (activeGoal) {
                var expected = proposal.targetGoal();
                var requested = (dev.friendai.agent.plan.PlanSubject.ActiveGoal) subject;
                if (expected == null
                        || expected.id() != requested.goalId()
                        || !board.find(requested.goalId())
                                .filter(expected::equals)
                                .isPresent()) {
                    return ToolResult.error("the goal changed since the proposal; re-plan it");
                }
                // The world moves while the provider answers: the owner may finish part or all of the work the
                // planner was told about. Queueing steps drafted for a state that is gone would repeat it, so the
                // unmet criteria are re-evaluated from fresh facts and a changed set goes back for a new proposal.
                var facts = new dev.friendai.task.queue.CompanionGuardFacts(companion);
                facts.scopeCommittedTo(requested.goalId());
                facts.refresh();
                List<String> unmetNow = board.unmet(requested.goalId(), facts).stream()
                        .map(dev.friendai.agent.goal.Criterion::text)
                        .toList();
                if (!unmetNow.equals(requested.unmet())) {
                    return unmetNow.isEmpty()
                            ? ToolResult.error("the goal's criteria are already met; nothing to queue")
                            : ToolResult.error("the goal's unmet work changed since the proposal; re-plan it");
                }
            }
            String goalText = objectiveText(subject, board);
            if (goalText == null) {
                return ToolResult.error("this planner subject cannot be queued");
            }
            // The order this proposal answers, resolved from the subject rather than from the goal text it carries:
            // a planner's own wording must not decide whether the plan is measured at all.
            dev.friendai.agent.goal.OrderIntent order =
                    orderOf(subject, board, proposal).orElse(null);
            // A plan for a live goal the owner has not just ordered is automatic recovery: it must not release the
            // owner's stop. Only a fresh order, or an owner-turn proposal, is new owner work.
            boolean ownerOrderPlan = subject instanceof dev.friendai.agent.plan.PlanSubject.OwnerOrder;
            // The stage is recorded inside the enqueue's own prepare step, after the goal link and before the plan's
            // first job can start, so a synchronous first-step failure still belongs to the stage that asked for it.
            dev.friendai.agent.goal.GoalStage proposalStage = proposal.stage();
            long stageGoalId = activeGoal ? ((dev.friendai.agent.plan.PlanSubject.ActiveGoal) subject).goalId() : 0L;
            if (!activeGoal
                    && proposalStage != null
                    && subject instanceof dev.friendai.agent.plan.PlanSubject.OwnerOrder) {
                // A fresh staged owner order keeps its remaining obligation on an active goal so later stages know
                // the original order after the first bounded stage verifies. An existing goal with the same order
                // wins; a preview or plan without a goal link never replaces an unrelated goal.
                var existing = board.primary().orElse(null);
                if (existing == null) {
                    String originalOrder = ((dev.friendai.agent.plan.PlanSubject.OwnerOrder) subject).text();
                    var created = board.set(
                            goalText,
                            java.util.List.of(),
                            false,
                            companion.level().getGameTime(),
                            0L,
                            originalOrder.isBlank() ? goalText : originalOrder);
                    if (created.ok()) {
                        stageGoalId = created.value().id();
                        goals.save(owner);
                    }
                } else if (existing.order().strip().equalsIgnoreCase(goalText.strip())
                        || existing.text().strip().equalsIgnoreCase(goalText.strip())) {
                    stageGoalId = existing.id();
                }
            }
            JsonObject add = new JsonObject();
            add.addProperty("goal", goalText);
            boolean linkGoal = activeGoal;
            if (activeGoal) {
                add.addProperty("goal_id", proposal.targetGoal().id());
            } else if (proposalStage != null
                    && stageGoalId > 0
                    && board.find(stageGoalId)
                            .filter(goal -> goal.status() == dev.friendai.agent.goal.GoalStatus.ACTIVE)
                            .filter(goal -> goal.text().strip().equalsIgnoreCase(goalText.strip()))
                            .isPresent()) {
                // The fresh staged order created its goal above; link the first plan to it so plan settlement finds
                // the owning goal and the stage advances at the task boundary.
                add.addProperty("goal_id", stageGoalId);
                linkGoal = true;
            }
            // Preserve the normalized tree; queue_add and plan_validate share the same parser and tool allowlist.
            add.add("steps", proposal.stepsJson());
            final long recordedGoalId = stageGoalId;
            java.util.function.LongConsumer onQueued = proposalStage == null
                    ? null
                    : planId -> {
                        var current = board.find(recordedGoalId).orElse(null);
                        if (current == null) return;
                        var live = new dev.friendai.task.queue.CompanionGuardFacts(companion);
                        live.scopeCommittedTo(recordedGoalId);
                        live.refresh();
                        boolean firstStage = current.stage() == null;
                        boolean previousProven = !firstStage && board.advanceStage(recordedGoalId, live);
                        // An unproven stage is kept: a new proposal never replaces a stage the world has not confirmed.
                        if (firstStage || previousProven) {
                            board.setStage(recordedGoalId, proposalStage);
                            goals.save(owner);
                        }
                    };
            ToolResult result = dev.friendai.server.execution.tools.QueueTools.addPlan(
                    queueAccess,
                    companion,
                    actor,
                    add,
                    planTools,
                    linkGoal,
                    java.util.Set.of(),
                    null,
                    order,
                    onQueued,
                    ownerOrderPlan,
                    proposalStage);
            debugLog(owner, result.error() ? "planner disposition=queued refused" : "planner disposition=queued");
            return result;
        }

        /** A repair or replacement never fails on its first tick over a planner-written {@code explore:false}. */
        private PlanProposal normalizeRepairExplore(PlanProposal proposal) {
            return PlannerFacade.normalizeRepairExplore(proposal, config.get());
        }

        /**
         * The measurable order a proposal answers: an owner's spoken order or an active goal's own order. A shift or
         * a repair is not a new order, so it is not measured as one.
         */
        private java.util.Optional<dev.friendai.agent.goal.OrderIntent> orderOf(
                dev.friendai.agent.plan.PlanSubject subject,
                dev.friendai.agent.goal.GoalBoard board,
                dev.friendai.agent.plan.PlanProposal proposal) {
            if (subject instanceof dev.friendai.agent.plan.PlanSubject.OwnerOrder order) {
                // The proposal's own steps name the place it will build, so the order it answers is measured there.
                // A translated or paraphrased order is measured from the typed criteria the model recorded for it.
                var parsed = dev.friendai.agent.goal.OrderIntent.parse(order.text());
                if (!parsed.recognised()) {
                    for (var recorded : board.all()) {
                        if (!recorded.order()
                                .strip()
                                .equalsIgnoreCase(order.text().strip())) continue;
                        var typed = recorded.intent();
                        if (typed.recognised()) {
                            parsed = typed;
                            break;
                        }
                    }
                }
                return java.util.Optional.of(parsed.withBuildSites(sitesOf(proposal.plan())));
            }
            if (subject instanceof dev.friendai.agent.plan.PlanSubject.ActiveGoal goal) {
                // The whole stored order is passed as the contract; queue admission shrinks it by the goal's own met
                // criteria, so the shrink happens exactly once and a partially proved order is not counted twice.
                return board.find(goal.goalId())
                        .map(dev.friendai.agent.goal.Goal::intent)
                        .map(intent -> intent.withBuildSites(sitesOf(proposal.plan())));
            }
            return java.util.Optional.empty();
        }

        /**
         * The places a proposal builds at, with the companion's own world filled in for a build step that names none:
         * the companion builds where it stands, and completion is proved in that world.
         */
        private java.util.List<dev.friendai.agent.goal.OrderIntent.BuildNeed> sitesOf(
                dev.friendai.execution.queue.PlanDefinition plan) {
            return dev.friendai.agent.goal.GoalCoverage.sitesInWorld(
                    plan, companion.level().dimension().identifier().toString());
        }

        /** The bounded goal text of a new plan, or null for a subject only a shift may queue. */
        private String objectiveText(
                dev.friendai.agent.plan.PlanSubject subject, dev.friendai.agent.goal.GoalBoard board) {
            if (subject instanceof dev.friendai.agent.plan.PlanSubject.OwnerOrder order) {
                return dev.friendai.agent.plan.PlannerObjective.forOrder(order.text())
                        .text();
            }
            if (subject instanceof dev.friendai.agent.plan.PlanSubject.ActiveGoal goal) {
                return goalText(board, goal.goalId());
            }
            return null;
        }

        private String goalText(dev.friendai.agent.goal.GoalBoard board, long goalId) {
            var found = board.find(goalId);
            return found.filter(goal -> goal.status() == dev.friendai.agent.goal.GoalStatus.ACTIVE)
                    .map(dev.friendai.agent.goal.Goal::text)
                    .orElse(null);
        }
    }
}
