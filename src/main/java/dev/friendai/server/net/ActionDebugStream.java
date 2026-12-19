package dev.friendai.server.net;

import dev.friendai.FriendaiMod;
import dev.friendai.agent.goal.Goal;
import dev.friendai.debug.DebugService;
import dev.friendai.debug.DebugTarget;
import dev.friendai.debug.MovementDebug;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.foundation.spatial.Path;
import dev.friendai.protocol.ProtocolFamily;
import dev.friendai.protocol.debug.ActionDebugProtocolViewCodec;
import dev.friendai.protocol.debug.ActionDebugView;
import dev.friendai.server.runtime.ServerRuntime;
import dev.friendai.task.Task;
import dev.friendai.world.movement.Navigator;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import net.minecraft.server.level.ServerPlayer;

/** Feeds the action overlay to operators: what each companion is doing, why it waits and what it is thinking. */
public final class ActionDebugStream {
    private static final int INTERVAL_TICKS = 4;
    /** A failing view is retried every interval; one line per ten seconds is enough to see it without flooding. */
    private static final int FAILURE_LOG_INTERVAL_TICKS = 200;

    private final Map<UUID, Long> lastFailureLog = new HashMap<>();
    private int counter;

    public ActionDebugStream() {}

    public void tick(ServerRuntime runtime) {
        var server = runtime.server();
        if (++counter % INTERVAL_TICKS != 0) {
            return;
        }
        DebugService debug = runtime.sessions().debug();
        if (!debug.hasActionViewers()) return;
        for (UUID owner : debug.actionViewers()) {
            ServerPlayer player = server.getPlayerList().getPlayer(owner);
            if (player == null) {
                drop(debug, owner);
                continue;
            }
            boolean allowed = Operators.isOperator(player);
            if (!allowed) {
                drop(debug, owner);
            }
            try {
                // A viewer that lost permission still gets the clear marker, so the client switch does not stay on.
                send(runtime, player, allowed, 0);
            } catch (RuntimeException failure) {
                report(owner, failure, server.getTickCount());
            }
        }
    }

    /** Switches the overlay for the player; switching off sends an empty view so the client clears it. */
    public void set(ServerRuntime runtime, ServerPlayer player, boolean on) {
        set(runtime, player, on, 0);
    }

    public void set(ServerRuntime runtime, ServerPlayer player, boolean on, long requestId) {
        runtime.sessions().debug().setActionDebug(player.getUUID(), on);
        try {
            send(runtime, player, on, requestId);
        } catch (RuntimeException failure) {
            report(player.getUUID(), failure, runtime.server().getTickCount());
        }
    }

    public void onDisconnect(ServerRuntime runtime, ServerPlayer player) {
        runtime.sessions().debug().setActionDebug(player.getUUID(), false);
        lastFailureLog.remove(player.getUUID());
    }

    private void drop(DebugService debug, UUID owner) {
        debug.setActionDebug(owner, false);
        lastFailureLog.remove(owner);
    }

    private void send(ServerRuntime runtime, ServerPlayer player, boolean on, long requestId) {
        ActionDebugView view = ActionDebugView.empty();
        if (on) {
            List<ActionDebugView.CompanionActivity> companions = new ArrayList<>();
            for (CompanionEntity companion : runtime.companions().loadedForOwner(player.getUUID())) {
                if (companions.size() >= ActionDebugView.MAX_COMPANIONS) {
                    break;
                }
                companions.add(buildSafely(runtime, player, companion));
            }
            view = new ActionDebugView(companions);
        }
        byte[] frame;
        try {
            frame = ActionDebugProtocolViewCodec.encode(view, requestId);
        } catch (RuntimeException encodingFailure) {
            // A frame the codec rejects must not take the tick down: report it in-band with an empty view.
            report(player.getUUID(), encodingFailure, runtime.server().getTickCount());
            frame = ActionDebugProtocolViewCodec.encode(ActionDebugView.empty(), requestId);
        }
        if (!runtime.protocolConnections().sendView(player, ProtocolFamily.DEBUG, frame)) {
            // The handshake may still be in flight; keep the viewer and retry on the next interval.
            report(
                    player.getUUID(),
                    new IllegalStateException("action debug view was not sent"),
                    runtime.server().getTickCount());
        }
    }

    private ActionDebugView.CompanionActivity buildSafely(
            ServerRuntime runtime, ServerPlayer player, CompanionEntity companion) {
        try {
            return build(runtime, companion);
        } catch (RuntimeException failure) {
            report(player.getUUID(), failure, runtime.server().getTickCount());
            return unavailable(companion.getId(), failure.getClass().getSimpleName());
        }
    }

    /**
     * One task's broken debug hook must not hide the rest of the view: each read is guarded and its failure becomes one
     * bounded issue line the operator can see.
     */
    static ActionDebugView.CompanionActivity build(ServerRuntime runtime, CompanionEntity c) {
        List<String> failures = new ArrayList<>();
        Task task = c.executionCoordinator().current().orElse(null);
        String taskName = task == null ? "" : guarded(failures, "task description", task::describe, "");
        String taskStatus = task == null ? "" : guarded(failures, "task status", task::debugStatus, "");
        int waitingTicks = task == null ? -1 : guarded(failures, "waiting time", task::waitingTicks, -1);
        int waitingLimitTicks = task == null ? 0 : guarded(failures, "waiting limit", task::waitingLimitTicks, 0);
        String holdReason = guarded(failures, "hold reason", c.executionCoordinator()::holdReason, "");
        String intent = guarded(
                failures,
                "queue intent",
                () -> c.executionCoordinator().currentQueueIntent().orElse(""),
                "");
        var brain = c.companionId().flatMap(runtime.sessions()::brainOf);
        boolean thinking = brain.map(b -> guarded(failures, "thinking", b::isThinking, false))
                .orElse(false);
        String turnPhase = brain.map(
                        b -> guarded(failures, "turn phase", () -> b.turnPhase().token(), ""))
                .orElse("");
        String playerText = brain.map(b -> guarded(failures, "turn request", b::currentPlayerText, ""))
                .orElse("");
        Navigator nav = c.activeNavigator();
        String navState = nav == null ? "idle" : nav.state().name().toLowerCase(Locale.ROOT);
        int failedPlans = nav == null ? 0 : guarded(failures, "failed plans", nav::failedPlans, 0);
        String navGoal = nav == null ? "" : guarded(failures, "route goal", nav::goalText, "");
        String navDetail = nav == null ? "" : guarded(failures, "route detail", nav::lastSearch, "");
        int routeStep = 0;
        int routeTotal = 0;
        if (nav != null) {
            Path plan = guarded(failures, "route", nav::plan, null);
            if (plan != null) {
                routeTotal = plan.steps().size();
                routeStep = Math.max(0, guarded(failures, "route step", nav::stepIndex, 0));
            }
        }
        DebugTarget target = task == null
                ? null
                : guarded(
                        failures,
                        "targets",
                        () -> task.debugTargets().stream()
                                .filter(Objects::nonNull)
                                .findFirst()
                                .orElse(null),
                        null);
        String targetAction = target == null ? "" : target.action().name().toLowerCase(Locale.ROOT);
        String targetDetail = target == null ? "" : target.detail();
        List<String> upcoming = guarded(
                failures,
                "queue",
                () -> MovementDebug.upcomingSteps(
                        c.executionCoordinator().queue().jobs()),
                List.of());
        String freeTimeState = "";
        String freeTimeText = "";
        UUID ownerId = c.ownerUuid();
        if (ownerId != null) {
            try {
                var freeTime = runtime.freeTime().state(ownerId);
                if (freeTime.shift() != null && !freeTime.shift().goal().isBlank()) {
                    freeTimeState = "shift";
                    freeTimeText = freeTime.shift().goal();
                } else if (freeTime.awaitingChoice()) {
                    freeTimeState = "choosing";
                } else if (freeTime.on() && !freeTime.wish().isBlank()) {
                    freeTimeState = "wish";
                    freeTimeText = freeTime.wish();
                }
            } catch (RuntimeException failure) {
                failures.add(
                        "debug: free time unavailable (" + failure.getClass().getSimpleName() + ")");
            }
        }
        String goal = ownerId == null
                ? ""
                : guarded(
                        failures,
                        "goal",
                        () -> runtime.goals()
                                .board(ownerId)
                                .primary()
                                .map(Goal::text)
                                .orElse(""),
                        "");
        String combatAction = guarded(failures, "combat action", c.combatController()::activeAction, "");
        String combatReason = guarded(failures, "combat reason", c.combatController()::activeReason, "");
        return new ActionDebugView.CompanionActivity(
                c.getId(),
                thinking,
                oneLine(turnPhase),
                oneLine(playerText),
                oneLine(taskName),
                oneLine(taskStatus),
                waitingTicks,
                waitingLimitTicks,
                oneLine(holdReason),
                oneLine(intent),
                oneLine(navState),
                failedPlans,
                oneLine(navGoal),
                oneLine(navDetail),
                routeStep,
                routeTotal,
                upcoming.stream().map(ActionDebugStream::oneLine).toList(),
                oneLine(freeTimeState),
                oneLine(freeTimeText),
                oneLine(goal),
                oneLine(combatAction),
                oneLine(combatReason),
                oneLine(targetAction),
                oneLine(targetDetail),
                oneLine(String.join("; ", failures)));
    }

    private static ActionDebugView.CompanionActivity unavailable(int companionId, String reason) {
        return new ActionDebugView.CompanionActivity(
                companionId,
                false,
                "",
                "",
                "",
                "",
                -1,
                0,
                "",
                "",
                "idle",
                0,
                "",
                "",
                0,
                0,
                List.of(),
                "",
                "",
                "",
                "",
                "",
                "",
                "",
                "view unavailable (" + reason + ")");
    }

    private static <T> T guarded(List<String> failures, String part, Supplier<T> read, T fallback) {
        if (read == null) {
            return fallback;
        }
        try {
            T value = read.get();
            return value == null ? fallback : value;
        } catch (RuntimeException failure) {
            failures.add(
                    "debug: " + part + " unavailable (" + failure.getClass().getSimpleName() + ")");
            return fallback;
        }
    }

    private static String oneLine(String value) {
        if (value == null) {
            return "";
        }
        String singleLine = value.replace('\n', ' ').replace('\r', ' ');
        if (singleLine.length() <= ActionDebugView.MAX_TEXT_CHARS) {
            return singleLine;
        }
        int end = ActionDebugView.MAX_TEXT_CHARS;
        if (Character.isHighSurrogate(singleLine.charAt(end - 1))) {
            end--;
        }
        return singleLine.substring(0, end);
    }

    private void report(UUID owner, RuntimeException failure, long tick) {
        Long last = lastFailureLog.get(owner);
        if (last != null && tick - last < FAILURE_LOG_INTERVAL_TICKS) {
            return;
        }
        lastFailureLog.put(owner, tick);
        FriendaiMod.LOGGER.warn("Action debug update failed for {}", owner, failure);
    }
}
