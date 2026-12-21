package dev.friendai.agent.route;

import dev.friendai.agent.tools.ToolCatalog;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.agent.turn.TurnKind;
import java.util.Set;

/**
 * Routes a turn from typed signals and settings. A work order starts with the bounded acting catalogue and the model
 * chooses what to do: answer, ask a question, call a tool, unlock a family with {@code request_tools} or ask the
 * planner with {@code request_plan}. Typed events keep their own routes: a failed or blocked plan is
 * {@link TurnMode#RECOVERY} with the repair kit, and an event turn is {@link TurnMode#EVENT}.
 *
 * <p>A whole message that is only a plain conversational marker (a greeting or thanks, in English or Russian) routes
 * to {@link TurnMode#CHAT}: the lighter reply-only prompt, the read-only catalogue and early streamed speech. Any
 * extra words make it an order again.
 *
 * <p>The remaining word-based questions — correcting an in-flight order, approving a shown plan and giving an
 * affirmative trade instruction — stay here until items 284 and 285 migrate their callers.
 */
public final class TurnRouter {
    /** Longest player text kept for planning and the model; the rest is ignored. */
    public static final int MAX_TEXT = 2_000;

    private final IntentVocabulary vocabulary;
    private final PlanningPolicy planningPolicy;
    /** The catalog sizes a shortlist so it never exceeds the plain action turn's tool ceiling; null keeps the floor. */
    private final ToolCatalog catalog;

    public TurnRouter(IntentVocabulary vocabulary) {
        this(vocabulary, new PlanningPolicy(), null);
    }

    public TurnRouter(IntentVocabulary vocabulary, PlanningPolicy planningPolicy) {
        this(vocabulary, planningPolicy, null);
    }

    /** A router that also shortlists the families a clear order names, bounded by the catalog's own tool count. */
    public TurnRouter(IntentVocabulary vocabulary, ToolCatalog catalog) {
        this(vocabulary, new PlanningPolicy(), catalog);
    }

    public TurnRouter(IntentVocabulary vocabulary, PlanningPolicy planningPolicy, ToolCatalog catalog) {
        this.vocabulary = vocabulary;
        this.planningPolicy = planningPolicy;
        this.catalog = catalog;
    }

    /** The extra families a clear work order names, as the shortlist adds them; empty for uncertain dialogue. */
    public Set<ToolGroup> shortlist(String playerText) {
        return vocabulary.shortlistGroups(playerText);
    }

    /** True when the line opens by restating the order it answers, so a pending answer no longer applies. */
    public boolean marksCorrection(String playerText) {
        return vocabulary.marksCorrection(playerText);
    }

    /** True for a line that cannot launch any tool, so a reply to it may be spoken as it streams. */
    public boolean isSafelyConversational(String playerText) {
        return vocabulary.isSafelyConversational(playerText);
    }

    /** True when the line is an unambiguous approval of the plan the owner was just shown. */
    public boolean isPlanApproval(String playerText) {
        return vocabulary.isPlanApproval(playerText);
    }

    /**
     * True only when the owner gives a trade as an instruction: a trading verb in the imperative, outside quotes,
     * not negated, and not part of a question, advice request or conditional. Routing never decides this on its own —
     * a blocked plan, a fallback route or a request to see a plan must not read as consent to spend.
     */
    public boolean explicitlyRequestsTrading(String playerText) {
        return vocabulary.isAffirmativeTradeInstruction(playerText);
    }

    public RouteDecision route(RouteSignals s) {
        return route(s, PlannerMode.AUTO);
    }

    /** Routes the turn and applies the configured planner eagerness to its planning decision. */
    public RouteDecision route(RouteSignals s, PlannerMode plannerMode) {
        PlannerMode mode = plannerMode == null ? PlannerMode.AUTO : plannerMode;
        String text = s.playerText().length() > MAX_TEXT ? s.playerText().substring(0, MAX_TEXT) : s.playerText();
        if (s.planBlockedOrFailed()) {
            return new RouteDecision(
                    TurnMode.RECOVERY,
                    ToolCatalog.recoveryTurnGroups(),
                    plan(mode, TurnMode.RECOVERY, s, text),
                    "a plan failed or needs a decision");
        }
        if (s.turn() == TurnKind.EVENT) {
            return new RouteDecision(
                    TurnMode.EVENT, ToolCatalog.eventGroups(), plan(mode, TurnMode.EVENT, s, ""), "no player message");
        }
        if (vocabulary.isConversation(text)) {
            return new RouteDecision(
                    TurnMode.CHAT,
                    ToolCatalog.readOnlyGroups(),
                    plan(mode, TurnMode.CHAT, s, text),
                    "a plain conversational message");
        }
        return new RouteDecision(
                TurnMode.ACTION,
                actionGroups(text),
                plan(mode, TurnMode.ACTION, s, text),
                text.isBlank() ? "empty player message" : "the model chooses how to handle the player message");
    }

    /**
     * The first catalogue of an action turn: the bounded player floor, plus the families a clear work order names, so a
     * mining or crafting directive does not spend an exchange unlocking known tools. The shortlist only adds groups; the
     * model may still answer, ask, or unlock anything else with {@code request_tools}, and a question, advice request,
     * negated line or complex order keeps the plain floor.
     */
    private Set<ToolGroup> actionGroups(String text) {
        Set<ToolGroup> named = vocabulary.shortlistGroups(text);
        if (named.isEmpty() || catalog == null) return ToolCatalog.playerGroups();
        return catalog.shortlisted(named);
    }

    private PlanningDecision plan(PlannerMode plannerMode, TurnMode mode, RouteSignals s, String text) {
        return planningPolicy.beforeTurn(
                new PlanSignals(
                        mode,
                        text,
                        s.goalHasNoQueuedWork(),
                        s.goalUnmet(),
                        s.troubledPlanQueued(),
                        s.freeTimeShift(),
                        s.ownerCaller(),
                        s.budgetSpent(),
                        s.troubledPlanId(),
                        s.failure(),
                        s.goalId(),
                        s.unmet(),
                        s.shiftId()),
                plannerMode);
    }
}
