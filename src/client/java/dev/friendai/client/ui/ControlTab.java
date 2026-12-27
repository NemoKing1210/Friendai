package dev.friendai.client.ui;

import dev.friendai.agent.goal.GoalBoard;
import dev.friendai.agent.plan.PendingPlanView;
import dev.friendai.client.debug.DebugLabelKeys;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.history.TaskRecord;
import dev.friendai.execution.queue.RetryPolicy;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.companion.TurnPhase;
import dev.friendai.presentation.companion.CompanionSnapshot;
import dev.friendai.presentation.companion.CompanionVitals;
import dev.friendai.presentation.companion.QueueRow;
import dev.friendai.presentation.companion.TaskArgs;
import dev.friendai.protocol.control.ControlRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * The companion at a glance (identity, state, vitals, current work) and its actions. Each action addresses the
 * companion the strip selected when the connection negotiates the roster, and the owner's primary otherwise, so the
 * buttons always act on the body the panel describes. Per-companion switches live on {@link TogglesTab}.
 */
final class ControlTab extends StatefulMenuTab {
    private static final int GAP = 6;
    private static final int BUTTON_HEIGHT = 20;
    private static final int HEADER_HEIGHT = 62;
    private static final int VITALS_HEIGHT = 64;
    private static final int PAD = 8;
    private static final int GOAL_HEIGHT = 20;
    private static final int GOAL_BUTTON = 64;
    /** Room a button keeps beside its label. */
    private static final int BUTTON_TEXT_PAD = 6;
    /** Every label these buttons can show; the widest one decides how many fit side by side. */
    private static final String[] BUTTON_KEYS = {
        "friendai.menu.summon",
        "friendai.menu.teleport",
        "friendai.menu.companion_view",
        "friendai.menu.make_leader",
        "friendai.menu.dismiss",
        "friendai.menu.stop",
        "friendai.menu.pause",
        "friendai.menu.resume",
        "friendai.menu.retry",
        "friendai.menu.plan_pause",
        "friendai.menu.plan_resume",
        "friendai.menu.pending_plan.approve",
        "friendai.menu.pending_plan.reject"
    };

    // The unsent edit belongs to this companion's Overview page.
    private String goalDraft = "";
    private String goalSource = "";
    private long goalDraftId = Long.MIN_VALUE;

    private FlatButton summon;
    private FlatButton teleport;
    private FlatButton companionView;
    private FlatButton leader;
    private FlatButton dismiss;
    private FlatButton stop;
    private FlatButton pause;
    private FlatButton retry;
    private FlatButton planPause;
    private FlatButton planResume;
    private FlatButton planDefer;
    private FlatButton planApprove;
    private FlatButton planReject;
    private EditBox goalBox;
    private FlatButton goalSave;
    private int buttonsTop;

    @Override
    public void init(Host host, int left, int top, int width, int height) {
        // Every button, laid out by how many fit side by side; each must hold its own translated label.
        int buttons = 12;
        int perButton = widestLabel(host) + BUTTON_TEXT_PAD;
        int columns = columnsFor(width, buttons, perButton);
        int rows = (buttons + columns - 1) / columns;
        int buttonWidth = (width - (columns - 1) * GAP) / columns;
        buttonsTop = top + height - rows * BUTTON_HEIGHT - (rows - 1) * GAP;
        // The active goal sits above everything else: the owner edits it here instead of by chatting.
        goalBox = host.add(new EditBox(
                host.font(),
                left,
                top,
                width - GOAL_BUTTON - GAP,
                GOAL_HEIGHT,
                Component.translatable("friendai.menu.goal.hint")));
        goalBox.setMaxLength(GoalBoard.MAX_TEXT);
        goalBox.setHint(Component.translatable("friendai.menu.goal.hint"));
        goalBox.setValue(goalDraft);
        goalBox.setResponder(text -> goalDraft = text);
        goalSave = host.add(new FlatButton(
                left + width - GOAL_BUTTON,
                top,
                GOAL_BUTTON,
                GOAL_HEIGHT,
                Component.translatable("friendai.menu.goal.update"),
                Ui.GOOD,
                this::saveGoal));
        int index = 0;
        summon = place(host, columns, buttonWidth, "friendai.menu.summon", Ui.GOOD, left, index++, this::summon);
        teleport =
                place(host, columns, buttonWidth, "friendai.menu.teleport", Ui.ACCENT, left, index++, this::teleport);
        companionView = place(
                host, columns, buttonWidth, "friendai.menu.companion_view", Ui.ACCENT, left, index++, this::watch);
        leader = place(
                host, columns, buttonWidth, "friendai.menu.make_leader", Ui.ACCENT, left, index++, this::makeLeader);
        dismiss = place(host, columns, buttonWidth, "friendai.menu.dismiss", Ui.WARN, left, index++, this::dismiss);
        stop = place(host, columns, buttonWidth, "friendai.menu.stop", Ui.BAD, left, index++, this::stop);
        int pauseIndex = index++;
        pause = host.add(new FlatButton(
                x(left, buttonWidth, columns, pauseIndex),
                y(pauseIndex, columns),
                buttonWidth,
                BUTTON_HEIGHT,
                workLabel(),
                Ui.ACCENT,
                () -> CompanionRequests.send(new ControlRequest.SetPaused(!pausedNow()))));
        int retryIndex = index++;
        retry = host.add(new FlatButton(
                x(left, buttonWidth, columns, retryIndex),
                y(retryIndex, columns),
                buttonWidth,
                BUTTON_HEIGHT,
                Component.translatable("friendai.menu.retry"),
                Ui.ACCENT,
                this::retry));
        planPause = host.add(new FlatButton(
                x(left, buttonWidth, columns, index),
                y(index, columns),
                buttonWidth,
                BUTTON_HEIGHT,
                Component.translatable("friendai.menu.plan_pause"),
                Ui.WARN,
                () -> planId().ifPresent(
                                id -> CompanionRequests.send(new ControlRequest.QueueEdit("pause", id, 0, 0, "")))));
        index++;
        planResume = host.add(new FlatButton(
                x(left, buttonWidth, columns, index),
                y(index, columns),
                buttonWidth,
                BUTTON_HEIGHT,
                Component.translatable("friendai.menu.plan_resume"),
                Ui.ACCENT,
                () -> planId().ifPresent(
                                id -> CompanionRequests.send(new ControlRequest.QueueEdit("resume", id, 0, 0, "")))));
        index++;
        planApprove = host.add(new FlatButton(
                x(left, buttonWidth, columns, index),
                y(index, columns),
                buttonWidth,
                BUTTON_HEIGHT,
                Component.translatable("friendai.menu.pending_plan.approve"),
                Ui.GOOD,
                () -> pendingPlan().ifPresent(plan -> CompanionRequests.send(pendingPlanDecision(plan, true)))));
        index++;
        planReject = host.add(new FlatButton(
                x(left, buttonWidth, columns, index),
                y(index, columns),
                buttonWidth,
                BUTTON_HEIGHT,
                Component.translatable("friendai.menu.pending_plan.reject"),
                Ui.BAD,
                () -> pendingPlan().ifPresent(plan -> CompanionRequests.send(pendingPlanDecision(plan, false)))));
        tick();
    }

    private FlatButton place(
            Host host, int columns, int buttonWidth, String key, int color, int left, int index, Runnable action) {
        return host.add(new FlatButton(
                x(left, buttonWidth, columns, index),
                y(index, columns),
                buttonWidth,
                BUTTON_HEIGHT,
                Component.translatable(key),
                color,
                action));
    }

    /** The widest button label this locale can show, so a language with long words gets fewer, wider buttons. */
    private static int widestLabel(Host host) {
        int widest = 0;
        for (String key : BUTTON_KEYS) {
            widest = Math.max(widest, host.font().width(Component.translatable(key)));
        }
        return widest;
    }

    /** How many buttons fit side by side when each needs {@code perButton} pixels, never fewer than two. */
    private static int columnsFor(int width, int buttons, int perButton) {
        for (int columns = buttons; columns > 2; columns--) {
            if (columns * perButton + (columns - 1) * GAP <= width) {
                return columns;
            }
        }
        return 2;
    }

    /**
     * The companion the strip has selected, when the connection carries the roster. Null means the owner's primary,
     * which is what every action addressed by name replaced.
     */
    private CompanionId selectedTarget() {
        return CompanionRequests.rosterSupported() ? state.rosterTabModel().selectedId() : null;
    }

    /** Summon: the selected companion comes on foot; the primary keeps the legacy summon, which also restores it. */
    private void summon() {
        CompanionId target = selectedTarget();
        CompanionRequests.send(target == null ? new ControlRequest.Summon() : new ControlRequest.Call(target));
    }

    /** Teleport the selected companion to the owner, or the primary through the legacy operation. */
    private void teleport() {
        CompanionId target = selectedTarget();
        CompanionRequests.send(
                target == null ? new ControlRequest.Teleport() : new ControlRequest.TeleportNamed(target));
    }

    /**
     * Dismiss the selected companion after the owner confirms; the question names the one it removes and returns to
     * the menu either way. The primary keeps the legacy dismissal, whose question belongs to the server.
     */
    private void dismiss() {
        CompanionId target = selectedTarget();
        if (target == null) {
            CompanionRequests.send(new ControlRequest.Dismiss());
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        Screen menu = minecraft.gui.screen();
        minecraft.setScreenAndShow(new ConfirmScreen(
                yes -> {
                    if (yes) {
                        CompanionRequests.send(new ControlRequest.DismissNamed(target));
                        // The dismissed tab leaves the strip at once instead of staying until the next page request.
                        host().rosterChanged();
                    }
                    minecraft.setScreenAndShow(menu);
                },
                Component.translatable("friendai.roster.dismiss"),
                Component.translatable("friendai.roster.dismiss_confirm", Component.literal(selectedName())),
                Component.translatable("friendai.roster.confirm"),
                Component.translatable("friendai.roster.cancel")));
    }

    /** Hands the crew's leadership to the selected companion; the strip's star follows on the refreshed page. */
    private void makeLeader() {
        CompanionId target = selectedTarget();
        if (target == null) {
            return;
        }
        CompanionRequests.send(new ControlRequest.Promote(target));
        host().rosterChanged();
    }

    /** Whether the selected companion already leads the crew, from the last roster page. */
    private boolean selectedIsLeader() {
        return state.rosterTabModel().selected().map(entry -> entry.leader()).orElse(false);
    }

    /** Stop the selected companion's work, or the primary through the legacy operation. */
    private void stop() {
        CompanionId target = selectedTarget();
        CompanionRequests.send(target == null ? new ControlRequest.Stop() : new ControlRequest.StopNamed(target));
    }

    /** The selected companion's name as the strip shows it, for the dismissal question. */
    private String selectedName() {
        return state.rosterTabModel()
                .selected()
                .map(entry -> entry.name().isBlank() ? entry.id().value().toString() : entry.name())
                .orElse("");
    }

    private int x(int left, int buttonWidth, int columns, int index) {
        return left + (index % columns) * (buttonWidth + GAP);
    }

    private int y(int index, int columns) {
        return buttonsTop + (index / columns) * (BUTTON_HEIGHT + GAP);
    }

    /** The validated pending plan this menu shows, or empty when none is waiting. */
    private Optional<PendingPlanView> pendingPlan() {
        return state.snapshot().map(CompanionSnapshot::pendingPlan).filter(plan -> plan != null && plan.present());
    }

    static ControlRequest pendingPlanDecision(PendingPlanView plan, boolean approve) {
        return new ControlRequest.PlanDecision(plan.id(), approve);
    }

    /** The bounded structured lines the pending card shows: request, numbered validated steps and outcome. */
    static List<String> pendingPlanLines(PendingPlanView plan) {
        if (plan == null || !plan.present()) return List.of();
        List<String> lines = new ArrayList<>();
        if (!plan.goal().isBlank()) lines.add("request:" + plan.goal());
        for (int i = 0; i < plan.steps().size(); i++) {
            lines.add((i + 1) + ". " + plan.steps().get(i));
        }
        if (!plan.rationale().isBlank()) lines.add("why:" + plan.rationale());
        if (!plan.expectedOutcome().isBlank()) lines.add("expected:" + plan.expectedOutcome());
        return List.copyOf(lines);
    }

    /** The newest history row a retry may name: one that ended failed, timed out or cancelled. */
    private Optional<TaskRecord> retryTarget() {
        return state.snapshot()
                .flatMap(snapshot -> snapshot.history().stream()
                        .filter(record -> RetryPolicy.retryableOutcome(record.status()))
                        .findFirst());
    }

    /**
     * Retries that row by id, so a click cannot replay whatever started last; an older server without the targeted
     * operation keeps the old untargeted request, which the server resolves against the companion this menu shows.
     */
    private void retry() {
        if (!CompanionRequests.targetedRetrySupported()) {
            CompanionRequests.send(new ControlRequest.RetryLast());
            return;
        }
        retryTarget()
                .ifPresent(record -> CompanionRequests.send(new ControlRequest.RetryJob(record.id(), record.status())));
    }

    /**
     * The plan the pause/resume control acts on. The running plan comes first, then one waiting for the owner, then
     * the first active plan in the rows' own order; picking simply the lowest id made the control act on an idle plan
     * the owner was not looking at.
     */
    private OptionalLong planId() {
        return state.snapshot()
                .map(snapshot -> chosenPlanId(snapshot.queue()))
                .filter(id -> id > 0)
                .map(OptionalLong::of)
                .orElse(OptionalLong.empty());
    }

    /**
     * The plan the pause/resume control acts on: the running plan first, then one waiting for the owner, then the
     * first active plan in the rows' own order. Picking simply the lowest id made the control act on an idle plan the
     * owner was not looking at. Zero means the menu has no plan to act on.
     */
    static long chosenPlanId(java.util.List<QueueRow> rows) {
        if (rows == null) return 0L;
        var plans = rows.stream().filter(row -> row.planId() > 0).toList();
        long running = plans.stream()
                .filter(row -> row.state().equals("running"))
                .mapToLong(QueueRow::planId)
                .findFirst()
                .orElse(0L);
        if (running > 0) return running;
        long decision = plans.stream()
                .filter(row -> row.planStatus().equals("needs_decision"))
                .mapToLong(QueueRow::planId)
                .findFirst()
                .orElse(0L);
        if (decision > 0) return decision;
        return plans.stream()
                .filter(row -> row.planStatus().equals("active"))
                .mapToLong(QueueRow::planId)
                .findFirst()
                .orElse(0L);
    }

    private boolean pausedNow() {
        return state.snapshot().map(CompanionSnapshot::workPaused).orElse(false);
    }

    private Component workLabel() {
        return Component.translatable(pausedNow() ? "friendai.menu.resume" : "friendai.menu.pause");
    }

    private CompanionEntity watchedBody(Minecraft client) {
        CompanionId target =
                CompanionRequests.rosterSupported() ? state.rosterTabModel().selectedId() : null;
        return CompanionRequests.trackedBody(client, target);
    }

    private void watch() {
        Minecraft client = Minecraft.getInstance();
        CompanionEntity target = watchedBody(client);
        if (target != null) CompanionViewScreen.open(client, target);
    }

    private static FlatButton button(
            Host host, String key, ControlRequest request, int color, int x, int y, int width) {
        return host.add(new FlatButton(
                x, y, width, BUTTON_HEIGHT, Component.translatable(key), color, () -> CompanionRequests.send(request)));
    }

    @Override
    public void tick() {
        var snapshot = state.snapshot();
        boolean present = snapshot.map(CompanionSnapshot::present).orElse(false);
        boolean connected = CompanionRequests.serverSupported() && !state.isStale();
        summon.active = connected && !present;
        teleport.active = connected && present;
        companionView.active = connected && present && watchedBody(Minecraft.getInstance()) != null;
        leader.visible = CompanionRequests.rosterSupported();
        leader.active =
                leader.visible && connected && present && CompanionRequests.leaderSupported() && !selectedIsLeader();
        dismiss.active = connected && present;
        stop.active = connected && present;
        pause.active = connected && present;
        boolean targeted = CompanionRequests.targetedRetrySupported();
        Optional<TaskRecord> target = targeted ? retryTarget() : Optional.empty();
        retry.active = connected && present && (!targeted || target.isPresent());
        retry.setMessage(target.map(record ->
                        Component.translatable("friendai.menu.retry_target", TaskArgs.title(record.toolName())))
                .orElseGet(() -> Component.translatable("friendai.menu.retry")));
        if (planPause != null) planPause.active = connected && present && planId().isPresent();
        if (planResume != null) planResume.active = connected && present && planId().isPresent();
        if (planDefer != null) planDefer.active = connected && present && planId().isPresent();
        boolean pendingAvailable = connected
                && present
                && CompanionRequests.planProposalSupported()
                && pendingPlan().isPresent();
        if (planApprove != null) {
            planApprove.visible = pendingAvailable;
            planApprove.active = pendingAvailable;
        }
        if (planReject != null) {
            planReject.visible = pendingAvailable;
            planReject.active = pendingAvailable;
        }
        pause.setMessage(workLabel());
        syncGoal();
    }

    /** Shows the goal row only while there is a goal, and keeps its draft equal to the server's text until edited. */
    private void syncGoal() {
        var snapshot = state.snapshot();
        boolean shown =
                snapshot.map(s -> !s.goalText().isBlank() && s.goalId() > 0).orElse(false);
        goalBox.visible = shown;
        goalSave.visible = shown;
        if (!shown) {
            return;
        }
        CompanionSnapshot s = snapshot.get();
        String text = s.goalText();
        boolean changed = !text.equals(goalSource);
        if (s.goalId() != goalDraftId || (changed && goalDraft.equals(goalSource))) {
            goalDraftId = s.goalId();
            goalDraft = text;
            goalBox.setValue(goalDraft);
        }
        goalSource = text;
        boolean connected = CompanionRequests.serverSupported() && !state.isStale();
        goalSave.active = connected && s.present() && !goalDraft.isBlank() && !goalDraft.equals(text);
    }

    /** Asks the companion to change the primary goal's sentence; the owner path needs no operator rights. */
    private void saveGoal() {
        state.snapshot()
                .ifPresent(snapshot ->
                        CompanionRequests.send(new ControlRequest.UpdateGoal(snapshot.goalId(), goalBox.getValue())));
    }

    @Override
    public void render(
            GuiGraphicsExtractor g, Font font, int left, int top, int width, int height, int mouseX, int mouseY) {
        var snapshot = state.snapshot();
        if (snapshot.isEmpty()) {
            return;
        }
        CompanionSnapshot s = snapshot.get();
        int contentTop = top + (goalBox.visible ? GOAL_HEIGHT + GAP : 0);
        drawHeader(g, font, s, left, contentTop, width);
        int y = contentTop + HEADER_HEIGHT + GAP;
        int limit = buttonsTop - GAP;
        PendingPlanView pending =
                s.pendingPlan() != null && s.pendingPlan().present() && CompanionRequests.planProposalSupported()
                        ? s.pendingPlan()
                        : PendingPlanView.NONE;
        if (pending.present() && limit - y >= 44) {
            int cardHeight = pendingCardHeight(pending);
            drawPendingPlan(g, font, pending, left, y, width, cardHeight);
            y += cardHeight + GAP;
        }
        if (s.present() && limit - y >= VITALS_HEIGHT + GAP + 40) {
            drawVitals(g, font, s.vitals(), left, y, width);
            y += VITALS_HEIGHT + GAP;
        }
        drawActivity(g, font, s, left, y, width, limit - y);
    }

    private void drawHeader(GuiGraphicsExtractor g, Font font, CompanionSnapshot s, int left, int top, int width) {
        Ui.card(g, left, top, width, HEADER_HEIGHT);
        int stateColor = !s.present() ? Ui.DIM : s.thinking() ? Ui.WARN : Ui.GOOD;
        int ax = left + PAD;
        int ay = top + PAD;
        g.fill(ax, ay, ax + 36, ay + 36, Ui.alpha(stateColor, 0x30));
        Ui.border(g, ax, ay, 36, 36, Ui.alpha(stateColor, 0xC0));
        String initial = s.present() && !s.companionName().isEmpty()
                ? s.companionName().substring(0, 1).toUpperCase(java.util.Locale.ROOT)
                : "?";
        g.pose().pushMatrix();
        g.pose().translate(ax + 18, ay + 18 - font.lineHeight);
        g.pose().scale(2f, 2f);
        Ui.text(g, font, initial, -font.width(initial) / 2, 0, stateColor);
        g.pose().popMatrix();

        int textX = ax + 36 + PAD;
        int textWidth = left + width - PAD - textX;
        Component stateLabel = Component.translatable(
                !s.present()
                        ? "friendai.menu.state.offline"
                        : s.thinking() ? "friendai.menu.state.thinking" : "friendai.menu.state.idle");
        int badgeWidth = Ui.badgeWidth(font, stateLabel.getString());
        String name = s.present()
                ? s.companionName()
                : Component.translatable("friendai.menu.no_companion").getString();
        Ui.text(g, font, Ui.clip(font, name, Math.max(20, textWidth - badgeWidth - 6)), textX, top + PAD + 1, Ui.TEXT);
        Ui.badge(g, font, stateLabel.getString(), left + width - PAD - badgeWidth, top + PAD - 1, stateColor);
        String model = Component.translatable("friendai.menu.model", s.model(), s.provider())
                .getString();
        Ui.text(g, font, Ui.clip(font, model, textWidth), textX, top + PAD + 13, Ui.DIM);
        if (s.present()) {
            int x = textX;
            CompanionVitals v = s.vitals();
            x += Ui.badge(
                            g,
                            font,
                            Component.translatable("friendai.menu.mode.combat", combatName(v.protection(), v.style()))
                                    .getString(),
                            x,
                            top + PAD + 25,
                            Ui.PURPLE)
                    + 4;
            Ui.badge(
                    g,
                    font,
                    Component.translatable("friendai.menu.mode.pace", paceName(v.paceMode()))
                            .getString(),
                    x,
                    top + PAD + 25,
                    Ui.ACCENT);
            Component creative = Component.translatable(
                    s.creativeMode() ? "friendai.menu.mode.creative" : "friendai.menu.mode.survival");
            Ui.text(
                    g,
                    font,
                    Component.translatable("friendai.menu.mode.current", creative),
                    textX,
                    top + PAD + 39,
                    s.creativeMode() ? Ui.PURPLE : Ui.DIM);
        }
    }

    private void drawVitals(GuiGraphicsExtractor g, Font font, CompanionVitals v, int left, int top, int width) {
        Ui.card(g, left, top, width, VITALS_HEIGHT);
        int labelWidth = Math.min(
                80,
                Math.max(
                        font.width(Component.translatable("friendai.menu.vital.health")),
                        Math.max(
                                font.width(Component.translatable("friendai.menu.vital.hunger")),
                                font.width(Component.translatable("friendai.menu.vital.inventory")))));
        int valueWidth = font.width("00.0 / 00.0");
        int barX = left + PAD + labelWidth + 6;
        int barWidth = Math.max(20, left + width - PAD - valueWidth - 6 - barX);
        row(
                g,
                font,
                "friendai.menu.vital.health",
                v.health() / Math.max(1f, v.maxHealth()),
                Ui.BAD,
                trim(v.health()) + " / " + trim(v.maxHealth()),
                left,
                top + 7,
                barX,
                barWidth,
                width);
        row(
                g,
                font,
                "friendai.menu.vital.hunger",
                v.food() / 20f,
                Ui.WARN,
                v.food() + " / 20",
                left,
                top + 21,
                barX,
                barWidth,
                width);
        row(
                g,
                font,
                "friendai.menu.vital.inventory",
                v.inventoryUsed() / (float) Math.max(1, v.inventorySlots()),
                Ui.ACCENT,
                v.inventoryUsed() + " / " + v.inventorySlots(),
                left,
                top + 35,
                barX,
                barWidth,
                width);
        row(
                g,
                font,
                "friendai.menu.vital.experience",
                v.xpProgress(),
                Ui.GOOD,
                Component.translatable("friendai.menu.vital.level", v.xpLevel()).getString(),
                left,
                top + 49,
                barX,
                barWidth,
                width);
    }

    private static void row(
            GuiGraphicsExtractor g,
            Font font,
            String labelKey,
            float fraction,
            int color,
            String value,
            int left,
            int y,
            int barX,
            int barWidth,
            int width) {
        Ui.text(g, font, Component.translatable(labelKey), left + PAD, y, Ui.DIM);
        Ui.bar(g, barX, y + 1, barWidth, 7, fraction, color);
        Ui.text(g, font, value, left + width - PAD - font.width(value), y, Ui.TEXT);
    }

    private static String trim(float value) {
        return value == Math.floor(value)
                ? String.valueOf((int) value)
                : String.format(java.util.Locale.ROOT, "%.1f", value);
    }

    private static int pendingCardHeight(PendingPlanView pending) {
        List<String> lines = pendingPlanLines(pending);
        int shown = Math.min(lines.size(), 7);
        return 22 + shown * 10 + 6;
    }

    private void drawPendingPlan(
            GuiGraphicsExtractor g, Font font, PendingPlanView pending, int left, int top, int width, int height) {
        Ui.card(g, left, top, width, height);
        Ui.heading(
                g,
                font,
                Component.translatable("friendai.menu.pending_plan", pending.id(), pending.expiresInSeconds()),
                left + PAD,
                top + 4,
                width - 2 * PAD);
        g.enableScissor(left + 1, top + 16, left + width - 1, top + height - 1);
        int rowY = top + 18;
        List<String> lines = pendingPlanLines(pending);
        int shown = Math.min(lines.size(), 7);
        for (int i = 0; i < shown; i++) {
            Ui.text(g, font, Ui.clip(font, lines.get(i), width - 2 * PAD), left + PAD, rowY, Ui.TEXT);
            rowY += 10;
        }
        if (lines.size() > shown) {
            Ui.text(g, font, "…", left + PAD, rowY, Ui.DIM);
        }
        g.disableScissor();
    }

    private void drawActivity(
            GuiGraphicsExtractor g, Font font, CompanionSnapshot s, int left, int top, int width, int height) {
        if (height < 24) {
            return;
        }
        Ui.card(g, left, top, width, height);
        Ui.heading(g, font, Component.translatable("friendai.menu.activity"), left + PAD, top + 6, width - 2 * PAD);
        g.enableScissor(left + 1, top + 18, left + width - 1, top + height - 1);
        int innerWidth = width - 2 * PAD;
        List<Row> rows = new ArrayList<>();
        CompanionVitals v = s.vitals();
        if (s.present() && v.action() != null && !v.action().isEmpty() && !"none".equals(v.action())) {
            rows.add(new Row(
                    "friendai.menu.activity.doing",
                    Ui.BAD,
                    Component.translatable(
                                    "friendai.menu.combat.active", actionName(v.action()), reasonName(v.reason()))
                            .getString()));
        }
        String phaseKey = turnPhaseKey(s.turnPhase());
        if (phaseKey != null) {
            rows.add(new Row(
                    "friendai.menu.turn_phase",
                    Ui.ACCENT,
                    Component.translatable(phaseKey).getString()));
        }
        if (s.freeTimeOn()) {
            addFreeTime(rows, s);
        }
        if (s.present() && !s.holdReason().isBlank()) {
            rows.add(new Row("friendai.menu.hold", Ui.WARN, holdName(s.holdReason())));
        }
        if (!s.routine().isBlank()) {
            rows.add(new Row("friendai.menu.activity.routine", Ui.ACCENT, s.routine()));
        }
        int labelWidth = 54;
        for (Row row : rows) {
            labelWidth = Math.max(labelWidth, font.width(Component.translatable(row.key())) + 8);
        }
        int y = top + 20;
        for (Row row : rows) {
            y += QueuePanel.row(
                    g,
                    font,
                    Component.translatable(row.key()),
                    row.color(),
                    labelWidth,
                    row.text(),
                    left + PAD,
                    y,
                    innerWidth);
        }
        if (!rows.isEmpty()) {
            g.fill(left + PAD, y, left + width - PAD, y + 1, Ui.BORDER);
            y += 5;
        }
        QueuePanel.draw(g, font, currentTaskText(s), left + PAD, y, innerWidth);
        g.disableScissor();
    }

    /**
     * The current work text with the running task's phase appended. A queue summary keeps its running line first, so
     * the panel still parses it into counters and rows; a single task simply gains the word.
     */
    private static String currentTaskText(CompanionSnapshot s) {
        String text = s.present() ? s.currentTask() : "";
        String phase = s.currentPhase();
        if (text.isBlank() || phase.isBlank()) return text;
        int running = text.indexOf("Running: ");
        if (running < 0) return text + " (" + phase + ")";
        int end = text.indexOf('\n', running);
        String suffix = " (" + phase + ")";
        return end < 0 ? text + suffix : text.substring(0, end) + suffix + text.substring(end);
    }

    private record Row(String key, int color, String text) {}

    /**
     * The translation key for a long wait, or null when the turn has nothing to say about it. Only the two provider
     * waits earn a line: local work already shows as "Thinking…" in the header, and an idle companion has no turn.
     */
    static String turnPhaseKey(TurnPhase phase) {
        return switch (phase) {
            case PLANNING -> "friendai.menu.turn_phase.planning";
            case WAITING_REPLY -> "friendai.menu.turn_phase.waiting_reply";
            case IDLE, WORKING -> null;
        };
    }

    private static void addFreeTime(List<Row> rows, CompanionSnapshot s) {
        String status = s.freeTimeActivity().isBlank()
                ? Component.translatable(
                                s.freeTimeWaiting()
                                        ? "friendai.menu.activity.free_waiting"
                                        : "friendai.menu.activity.free_on")
                        .getString()
                : s.freeTimeActivity();
        rows.add(new Row("friendai.menu.activity.free_time", Ui.PURPLE, status));
        if (!s.freeTimeNext().isBlank()) {
            String next = dev.friendai.agent.autonomy.FreeTimeText.decisionTranslationKey(s.freeTimeNext())
                    .map(key -> Component.translatable(key).getString())
                    .orElse(s.freeTimeNext());
            rows.add(new Row("friendai.menu.activity.next", Ui.ACCENT, next));
        }
        if (!s.freeTimeBudget().isBlank()) {
            rows.add(new Row("friendai.menu.activity.budget", Ui.DIM, s.freeTimeBudget()));
        }
        if (!s.freeTimeLast().isBlank()) {
            rows.add(new Row("friendai.menu.activity.last", Ui.GOOD, s.freeTimeLast()));
        }
        if (!s.freeTimePlannerModel().isBlank()) {
            rows.add(new Row("friendai.menu.activity.model", Ui.DIM, s.freeTimePlannerModel()));
        }
    }

    static Component combatName(String protection, String style) {
        String protectionName = Component.translatable(
                        switch (protection) {
                            case "self_only" -> "friendai.menu.protection.self_only";
                            case "guard" -> "friendai.menu.protection.guard";
                            case "avoid_combat" -> "friendai.menu.protection.avoid_combat";
                            default -> "friendai.menu.protection.bodyguard";
                        })
                .getString();
        String styleName = Component.translatable(
                        switch (style) {
                            case "cautious" -> "friendai.menu.style.cautious";
                            case "melee" -> "friendai.menu.style.melee";
                            case "ranged" -> "friendai.menu.style.ranged";
                            default -> "friendai.menu.style.balanced";
                        })
                .getString();
        return Component.literal(protectionName + " / " + styleName);
    }

    private static String actionName(String action) {
        return Component.translatable(DebugLabelKeys.actionKey(action)).getString();
    }

    /** The reason the companion is not working, translated from the server's stable token. */
    private static String holdName(String reason) {
        return Component.translatable(DebugLabelKeys.holdKey(reason)).getString();
    }

    private static String reasonName(String reason) {
        return Component.translatable(DebugLabelKeys.reasonKey(reason)).getString();
    }

    static Component paceName(String mode) {
        return Component.translatable(
                switch (mode) {
                    case "walk" -> "friendai.menu.pace.walk";
                    case "run" -> "friendai.menu.pace.run";
                    default -> "friendai.menu.pace.auto";
                });
    }
}
