package dev.friendai.server.net;

import com.google.gson.JsonObject;
import dev.friendai.agent.chat.FollowTargetSetting;
import dev.friendai.common.Components;
import dev.friendai.debug.DebugAccess;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.entity.CompanionManager;
import dev.friendai.entity.CompanionRenamer;
import dev.friendai.execution.queue.HoldKey;
import dev.friendai.execution.queue.QueueHold;
import dev.friendai.execution.queue.QueueTradeScope;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.features.memory.MemoryMenuActions;
import dev.friendai.features.memory.MenuStatus;
import dev.friendai.features.memory.PendingFact;
import dev.friendai.features.memory.PlayerRef;
import dev.friendai.features.memory.transcript.TranscriptMenuActions;
import dev.friendai.features.places.PlaceRegistry;
import dev.friendai.foundation.companion.CompanionId;
import dev.friendai.foundation.places.Place;
import dev.friendai.foundation.places.PlaceLimits;
import dev.friendai.foundation.places.PlaceNames;
import dev.friendai.foundation.text.UserMessage;
import dev.friendai.presentation.companion.TaskArgs;
import dev.friendai.protocol.ClientRequest;
import dev.friendai.protocol.ProtocolFamily;
import dev.friendai.protocol.control.ControlRequest;
import dev.friendai.protocol.control.MenuNoticeView;
import dev.friendai.protocol.debug.DebugRequest;
import dev.friendai.protocol.debug.PromptProtocolViewCodec;
import dev.friendai.protocol.memory.MemoryRequest;
import dev.friendai.protocol.places.PlaceRequest;
import dev.friendai.server.agent.CompanionSessions;
import dev.friendai.server.creative.CreativeModeService;
import dev.friendai.server.execution.ExecutionCoordinator;
import dev.friendai.server.execution.tools.QueueTools;
import dev.friendai.server.runtime.ServerRuntime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/** Runs typed menu, memory, places, and debug operations on the server thread. */
public final class CompanionRequestHandler {
    private CompanionRequestHandler() {}

    public static void handle(AuthenticatedRequestContext context, ClientRequest request) {
        ServerPlayer player = context.player();
        ServerRuntime runtime = context.runtime();
        long requestId = context.requestId();
        DebugAccess.Action action = accessAction(request);
        if (action == null) return;
        if (!DebugAccess.allowed(action, Operators.isOperator(player))) {
            player.sendSystemMessage(Component.translatable("friendai.menu.denied"));
            return;
        }

        var server = player.level().getServer();
        UUID owner = player.getUUID();
        if (request instanceof ControlRequest.Subscribe) {
            runtime.debugStream().openMenu(runtime, player, requestId, mayOpen(runtime, owner, "menu", server));
            return;
        }
        if (request instanceof ControlRequest.Unsubscribe) {
            runtime.debugStream().closeMenu(runtime, owner);
            return;
        }
        if (request instanceof DebugRequest.MovementStreamSet movement) {
            // A toggle is cheap and user-driven: it must not be dropped by the snapshot throughput gate.
            runtime.movementDebugStream().set(runtime, player, movement.enabled(), requestId);
            return;
        }
        if (request instanceof DebugRequest.ActionStreamSet actionToggle) {
            runtime.actionDebugStream().set(runtime, player, actionToggle.enabled(), requestId);
            return;
        }
        if (request instanceof MemoryRequest.Open) {
            if (!mayOpen(runtime, owner, "memory", server)) return;
            runtime.memoryViewStream().open(runtime, player, requestId);
            return;
        }
        if (request instanceof MemoryRequest.Close) {
            runtime.memoryViewStream().close(runtime, player);
            return;
        }
        if (request instanceof PlaceRequest.Open) {
            if (!mayOpen(runtime, owner, "places", server)) return;
            runtime.placeViewStream().open(runtime, player, requestId);
            return;
        }
        if (request instanceof PlaceRequest.Close) {
            runtime.placeViewStream().close(runtime, player);
            return;
        }
        if (request instanceof PlaceRequest.RecoveryOpen) {
            if (!mayOpen(runtime, owner, "recovery", server)) return;
            runtime.recoveryViewStream().open(runtime, player, requestId);
            return;
        }
        if (request instanceof PlaceRequest.RecoveryClose) {
            runtime.recoveryViewStream().close(runtime, player);
            return;
        }
        if (!runtime.protocolConnections().supports(player, "friendai:control.roster") && isRosterOperation(request)) {
            // A client that did not negotiate the roster family keeps the legacy handlers and is never served these.
            return;
        }
        if (request instanceof ControlRequest.Promote
                && !runtime.protocolConnections().supports(player, dev.friendai.protocol.ProtocolCapabilities.LEADER)) {
            // Leadership arrived after the roster page; a peer that only knows the page never sends this operation.
            return;
        }
        if (request instanceof ControlRequest.PlanDecision
                && !runtime.protocolConnections()
                        .supports(player, dev.friendai.protocol.ProtocolCapabilities.PROPOSAL)) {
            return;
        }
        if (request instanceof ControlRequest.QueueJobEdit
                && !runtime.protocolConnections()
                        .supports(player, dev.friendai.protocol.ProtocolCapabilities.JOB_HOLDS)) {
            return;
        }
        if (request instanceof ControlRequest.SelectCompanion select) {
            // Same validation the named actions use: a foreign or retired identity is never selected, and a target
            // that stops resolving later falls back to the primary on the next snapshot.
            if (CompanionRosterRequests.resolve(runtime.companions(), owner, select.target())
                    .isEmpty()) return;
            // The selection is remembered even when the snapshot throttle refuses this click: the strip already
            // shows the new tab, and dropping the selection would leave the panel describing the previous body.
            runtime.debugStream().selectCompanion(runtime, owner, select.target(), requestId);
            if (!runtime.protocolConnections().controlLimiter().tryAcquire(owner)) return;
            runtime.debugStream().sendNow(runtime, player, requestId);
            return;
        }
        if (request instanceof ControlRequest.Roster roster) {
            // A page is read-only: it skips the general menu gate and has its own, generous limit.
            if (!runtime.protocolConnections().allowRosterRequest(owner)) return;
            CompanionRosterControlHandler.page(context, roster);
            return;
        }
        if (request instanceof ControlRequest.Create create) {
            // Creation spawns a body, so it is the one control with its own slower limit.
            if (!runtime.protocolConnections().allowCreateRequest(owner)) return;
            CompanionRosterControlHandler.create(context, create);
            return;
        }
        if (request instanceof ControlRequest.Team || request instanceof ControlRequest.StopTeam) {
            if (!runtime.protocolConnections().supports(player, dev.friendai.protocol.ProtocolCapabilities.CREW))
                return;
            if (!runtime.protocolConnections().controlLimiter().tryAcquire(owner)) return;
            if (request instanceof ControlRequest.StopTeam) {
                // The request acts only on the caller's own plan; another owner's crew order is never named here.
                runtime.coordination().stopTeamAssignments(owner);
            }
            dev.friendai.features.companion.view.TeamPlanView view =
                    runtime.coordination().teamPlan(owner);
            try {
                runtime.protocolConnections()
                        .sendView(
                                player,
                                ProtocolFamily.CONTROL,
                                dev.friendai.protocol.control.TeamPlanProtocolCodec.encode(view, requestId));
            } catch (dev.friendai.protocol.ProtocolDataException unencodable) {
                runtime.protocolConnections()
                        .sendView(
                                player,
                                ProtocolFamily.CONTROL,
                                dev.friendai.protocol.control.TeamPlanProtocolCodec.encode(
                                        dev.friendai.features.companion.view.TeamPlanView.EMPTY, requestId));
            }
            return;
        }
        if (!runtime.protocolConnections().controlLimiter().tryAcquire(owner)) return;

        CompanionSessions brains = runtime.sessions();
        CompanionManager companions = runtime.companions();
        MenuStatus memoryStatus = null;
        MenuStatus placeStatus = null;
        // Selected-target mutations never fall back to a sibling if that selection has just disappeared.
        CompanionId target = runtime.debugStream().viewedCompanion(owner).orElse(null);
        Optional<CompanionEntity> shown = CompanionRosterRequests.menuActionBody(companions, owner, target);

        if (request instanceof ControlRequest.Summon) {
            if (target == null) companions.summon(player);
            else CompanionRosterActions.call(runtime, player, new ControlRequest.Call(target));
        } else if (request instanceof ControlRequest.Teleport) {
            if (target != null) {
                CompanionRosterActions.teleport(runtime, player, new ControlRequest.TeleportNamed(target));
            } else {
                shown.ifPresent(c -> c.executionCoordinator().stopWithoutCleanup("teleported to the owner"));
                brains.cancel(owner);
                brains.freeTime().invalidatePlanning(owner);
                if (companions.teleportToOwner(player)) brains.onEntityReplaced(owner);
            }
        } else if (request instanceof ControlRequest.Dismiss) {
            if (target != null) {
                CompanionRosterActions.dismiss(runtime, player, new ControlRequest.DismissNamed(target));
            } else {
                brains.freeTime().stop(owner, "dismissed");
                companions.dismiss(player);
            }
        } else if (request instanceof ControlRequest.Rename rename) {
            shown.ifPresentOrElse(
                    c -> {
                        if (CompanionRenamer.rename(runtime.profiles(), c, rename.name())
                                        .outcome()
                                != CompanionRenamer.Outcome.RENAMED) {
                            player.sendSystemMessage(Component.translatable("friendai.menu.rename.invalid"));
                        }
                    },
                    () -> player.sendSystemMessage(Component.translatable("friendai.menu.no_companion")));
        } else if (request instanceof ControlRequest.SetAutoRespawn toggle) {
            if (shown.isEmpty() || (server.isHardcore() && toggle.enabled())) return;
            runtime.companionLife().setAutoRespawn(owner, toggle.enabled());
        } else if (request instanceof ControlRequest.SetCreativeMode toggle) {
            if (shown.isEmpty()) {
                player.sendSystemMessage(Component.translatable("friendai.menu.no_companion"));
                return;
            }
            CreativeModeService.Result result =
                    CreativeModeService.requestMode(runtime, shown.get(), player, toggle.enabled());
            if (result == CreativeModeService.Result.DENIED) {
                player.sendSystemMessage(Component.translatable("friendai.menu.creative.denied"));
                runtime.debugStream().sendNow(runtime, player, requestId);
                return;
            }
        } else if (request instanceof ControlRequest.SetFollowMode toggle) {
            if (target == null ? companions.loadedForOwner(owner).isEmpty() : shown.isEmpty()) return;
            runtime.companionLife().setFollowMode(owner, toggle.enabled());
            shown.ifPresent(body -> {
                body.setFollowTarget(
                        toggle.enabled()
                                ? dev.friendai.agent.chat.FollowTargetSetting.OWNER_SETTING
                                : dev.friendai.agent.chat.FollowTargetSetting.STAY_SETTING);
                body.clearAutoRegroup();
            });
        } else if (request instanceof ControlRequest.SetFollowTarget followTarget) {
            if (shown.isEmpty()) {
                player.sendSystemMessage(Component.translatable("friendai.menu.no_companion"));
                return;
            }
            if (!applyFollowTarget(runtime, owner, shown.get(), followTarget.target())) {
                player.sendSystemMessage(Component.translatable("friendai.menu.settings.follow_target.invalid"));
            }
        } else if (request instanceof ControlRequest.ToggleOutline) {
            // The switch is owner-level: flip the stored preference and mirror it to every loaded body of the owner,
            // including siblings the menu is not currently on.
            boolean on = !runtime.companionLife().outline(owner);
            runtime.companionLife().setOutline(owner, on);
            for (CompanionEntity body : companions.loadedForOwner(owner)) {
                body.syncOutlinePreference();
            }
            player.sendSystemMessage(Component.translatable(on ? "friendai.outline.on" : "friendai.outline.off"), true);
        } else if (request instanceof ControlRequest.FreeTimeToggle) {
            if (shown.isEmpty() || brains.freeTime().disabled()) return;
            // The toggle is about the selected companion, not the owner's newest shift: another companion's running
            // free time must neither turn this one's toggle "on" nor be ended by toggling this one off.
            var shownId = shown.get().companionId().orElse(null);
            var state = brains.freeTime().state(owner);
            boolean selectedHasShift = shownId != null && state.shiftFor(shownId) != null;
            if (selectedHasShift) {
                brains.freeTime()
                        .stop(
                                owner,
                                shownId,
                                "owner ended free time",
                                dev.friendai.agent.autonomy.ShiftStopWhen.OWNER_SPOKE);
            } else {
                brains.freeTime().start(shown.get(), dev.friendai.agent.autonomy.FreeTime.Origin.COMMAND, "");
            }
        } else if (request instanceof ControlRequest.SetPaused paused) {
            shown.ifPresent(c -> c.executionCoordinator().setManualPause(paused.paused()));
        } else if (request instanceof ControlRequest.UpdateGoal edit) {
            // The owner owns their goals, and the same mutation the model's tools use persists the edit: a refused
            // one leaves the board and the file untouched and is named back to the panel's owner.
            var goals = runtime.goals();
            var result = edit.text().isBlank()
                    ? dev.friendai.agent.goal.GoalResult.<dev.friendai.agent.goal.Goal>fail("blank text")
                    : goals.update(
                            owner,
                            edit.goalId(),
                            java.util.Optional.of(edit.text()),
                            java.util.Optional.empty(),
                            java.util.Optional.empty(),
                            java.util.Optional.empty());
            if (!result.ok()) {
                player.sendSystemMessage(Component.translatable("friendai.menu.goal.refused"));
            }
        } else if (request instanceof ControlRequest.QueueEdit edit) {
            shown.ifPresent(c -> {
                var q = c.executionCoordinator().queue();
                long id = edit.planId() > 0 ? edit.planId() : edit.jobId();
                boolean plan = edit.planId() > 0;
                if (plan ? q.plan(id).isEmpty() : q.job(id).isEmpty()) return;
                HoldKey key = plan ? HoldKey.plan(id) : HoldKey.job(id);
                String by = "owner";
                switch (edit.action()) {
                    case "resume" -> q.release(key);
                    case "pause" -> q.setHold(key, QueueHold.pause(by));
                    case "defer" -> q.setHold(key, QueueHold.defer(by, q.clock() + Math.max(1, edit.delay()), null));
                    default -> {
                        return;
                    }
                }
                c.executionCoordinator().wakeQueue();
            });
        } else if (request instanceof ControlRequest.QueueJobEdit edit) {
            UserMessage message;
            boolean ok = false;
            CompanionEntity body = shown.orElse(null);
            CompanionId bodyId = body == null ? null : body.companionId().orElse(null);
            if (body == null || !edit.companion().equals(bodyId)) {
                message = UserMessage.of("friendai.menu.job.stale", edit.jobId());
            } else {
                var coordinator = body.executionCoordinator();
                var row = coordinator.queueRows().stream()
                        .filter(candidate -> candidate.id() == edit.jobId())
                        .filter(candidate -> candidate.tool().equals(edit.expectedTool()))
                        .filter(candidate -> candidate.state().equals(edit.expectedState()))
                        .findFirst()
                        .orElse(null);
                boolean live = row != null
                        && (row.state().equals("ready")
                                || row.state().equals("blocked")
                                || row.state().equals("running"));
                if (!live) {
                    message = UserMessage.of("friendai.menu.job.stale", edit.jobId());
                } else {
                    var q = coordinator.queue();
                    HoldKey key = HoldKey.job(edit.jobId());
                    switch (edit.action()) {
                        case "resume" -> q.release(key);
                        case "pause" -> q.setHold(key, QueueHold.pause("owner"));
                        case "defer" ->
                            q.setHold(key, QueueHold.defer("owner", q.clock() + Math.max(1, edit.delay()), null));
                        default -> {}
                    }
                    coordinator.wakeQueue();
                    ok = true;
                    String noticeKey = switch (edit.action()) {
                        case "pause" -> "friendai.menu.job.paused";
                        case "resume" -> "friendai.menu.job.resumed";
                        default -> "friendai.menu.job.deferred";
                    };
                    message = UserMessage.of(noticeKey, edit.jobId());
                }
            }
            answer(runtime, player, new MenuNoticeView(edit.jobId(), ok, message));
        } else if (request instanceof ControlRequest.PlanDecision decision) {
            dev.friendai.agent.turn.CompanionBrain holder = shown.flatMap(entity -> entity.companionId())
                    .flatMap(brains::brainOf)
                    .orElse(null);
            UserMessage message;
            boolean ok = false;
            if (holder == null) {
                message = UserMessage.of("friendai.plan.not_pending", decision.proposalId());
            } else {
                var caller = new Caller(player.getUUID(), player.getName().getString(), AccessLevel.OWNER);
                if (decision.approve()) {
                    var outcome = holder.approvePendingPlanOutcome(caller, decision.proposalId());
                    ok = outcome.started();
                    message = ok
                            ? UserMessage.of("friendai.plan.approved", decision.proposalId())
                            : outcome.note().contains("expired")
                                    ? UserMessage.of("friendai.plan.expired", decision.proposalId())
                                    : UserMessage.of("friendai.plan.unavailable", decision.proposalId());
                } else {
                    var outcome = holder.rejectPendingPlanOutcome(caller, decision.proposalId());
                    ok = outcome.rejected();
                    message = ok
                            ? UserMessage.of("friendai.plan.rejected", decision.proposalId())
                            : outcome.note().contains("expired")
                                    ? UserMessage.of("friendai.plan.expired", decision.proposalId())
                                    : UserMessage.of("friendai.plan.not_pending", decision.proposalId());
                }
            }
            answer(runtime, player, new MenuNoticeView(decision.proposalId(), ok, message));
        } else if (request instanceof ControlRequest.RetryLast) {
            shown.ifPresent(c -> retry(runtime, c, player, 0, ""));
        } else if (request instanceof ControlRequest.RetryJob retry) {
            shown.ifPresent(c -> retry(runtime, c, player, retry.jobId(), retry.expectedStatus()));
        } else if (request instanceof ControlRequest.Stop) {
            shown.ifPresent(c -> brains.stopOne(c, "stopped from menu"));
        } else if (request instanceof ControlRequest.Call call) {
            CompanionRosterActions.call(runtime, player, call);
        } else if (request instanceof ControlRequest.DismissNamed dismiss) {
            CompanionRosterActions.dismiss(runtime, player, dismiss);
        } else if (request instanceof ControlRequest.RenameNamed rename) {
            CompanionRosterActions.rename(runtime, player, rename);
        } else if (request instanceof ControlRequest.StopNamed stop) {
            CompanionRosterActions.stop(runtime, player, stop);
        } else if (request instanceof ControlRequest.TeleportNamed teleport) {
            CompanionRosterActions.teleport(runtime, player, teleport);
        } else if (request instanceof ControlRequest.Promote promote) {
            CompanionRosterActions.promote(runtime, player, promote);
        } else if (request instanceof DebugRequest.PromptGet) {
            if (shown.isEmpty()) return;
            brains.currentPrompt(owner, target).ifPresent(prompt -> {
                String clipped = clampPrompt(prompt, PromptProtocolViewCodec.MAX_PROMPT_BYTES);
                try {
                    runtime.protocolConnections()
                            .sendView(player, ProtocolFamily.DEBUG, PromptProtocolViewCodec.encode(clipped, requestId));
                } catch (dev.friendai.protocol.ProtocolDataException malformed) {
                    runtime.protocolConnections()
                            .sendView(player, ProtocolFamily.DEBUG, PromptProtocolViewCodec.encode("", requestId));
                }
            });
        } else if (request instanceof ControlRequest.SendChat chat) {
            String text = chat.text().strip();
            if (!text.isEmpty() && shown.isPresent())
                brains.sendMessage(owner, target, player.getName().getString(), text);
        } else if (request instanceof ControlRequest.InvokeTool tool) {
            shown.ifPresent(companion -> brains.runTool(
                    companion, tool.name().strip(), tool.argumentsJson().isBlank() ? "{}" : tool.argumentsJson()));
        } else if (request instanceof MemoryRequest memory) {
            memoryStatus = applyMemoryRequest(player, runtime, server, memory);
        } else if (request instanceof PlaceRequest.Rename rename) {
            placeStatus = renamePlace(
                    runtime.placeService(),
                    runtime.places().book(owner),
                    rename.oldName(),
                    rename.newName(),
                    player.level().getGameTime());
        } else if (request instanceof PlaceRequest.Forget forget) {
            placeStatus = forgetPlace(runtime.placeService(), runtime.places().book(owner), forget.name());
        } else if (request instanceof PlaceRequest.RecoveryForget forget) {
            dev.friendai.server.agent.social.OwnerDeathStore.get(server).forget(owner, forget.newestIndex());
            runtime.recoveryViewStream().sendNow(runtime, player, requestId);
        }

        if (memoryStatus != null) {
            runtime.memoryViewStream().sendNow(runtime, player, Optional.of(memoryStatus), requestId);
        }
        if (placeStatus != null) {
            runtime.placeViewStream().sendNow(runtime, player, Optional.of(placeStatus), requestId);
        }
        runtime.debugStream().sendNow(runtime, player, requestId);
    }

    /**
     * An open is read-only and builds at most one snapshot of its kind per owner and tick; it does not share the
     * control-mutation limiter, so a quick tab switch is never silently left blank.
     */
    private static boolean mayOpen(ServerRuntime runtime, UUID owner, String kind, MinecraftServer server) {
        return runtime.protocolConnections().menuOpenCoalescer().mayBuild(kind, owner, server.getTickCount());
    }

    /** Applies an explicit follow target or cycles to the next eligible choice, refusing stale or cyclic ones. */
    private static boolean applyFollowTarget(
            ServerRuntime runtime, UUID owner, CompanionEntity body, String requested) {
        CompanionId self = body.companionId().orElse(null);
        if (self == null) return false;
        var roster = runtime.companions().roster().roster();
        FollowTargetSetting desired;
        if (requested.equalsIgnoreCase("next")) {
            desired = nextFollowTarget(runtime, owner, self, roster, body);
        } else {
            desired = FollowTargetSetting.parse(requested).orElse(null);
        }
        if (desired == null || !validFollowTarget(runtime, owner, self, roster, desired)) return false;
        body.setFollowTarget(desired);
        return true;
    }

    private static FollowTargetSetting nextFollowTarget(
            ServerRuntime runtime,
            UUID owner,
            CompanionId self,
            dev.friendai.foundation.companion.CompanionRoster roster,
            CompanionEntity body) {
        List<FollowTargetSetting> options = new java.util.ArrayList<>();
        options.add(FollowTargetSetting.OWNER_SETTING);
        if (roster.primaryId(owner).filter(id -> !id.equals(self)).isPresent()) {
            options.add(FollowTargetSetting.LEADER_SETTING);
        }
        options.add(FollowTargetSetting.STAY_SETTING);
        for (var entry : roster.page(owner, Optional.empty(), 256).entries()) {
            if (entry.state() == dev.friendai.foundation.companion.CompanionRoster.State.RETIRED
                    || entry.id().equals(self)) continue;
            options.add(FollowTargetSetting.named(entry.id()));
        }
        List<FollowTargetSetting> valid = options.stream()
                .filter(option -> validFollowTarget(runtime, owner, self, roster, option))
                .toList();
        if (valid.isEmpty()) return null;
        FollowTargetSetting current = runtime.companionLife()
                .followTargetChoice(owner, self)
                .orElse(body.followMode() ? FollowTargetSetting.OWNER_SETTING : FollowTargetSetting.STAY_SETTING);
        int at = valid.indexOf(current);
        return valid.get((at + 1 + valid.size()) % valid.size());
    }

    private static boolean validFollowTarget(
            ServerRuntime runtime,
            UUID owner,
            CompanionId self,
            dev.friendai.foundation.companion.CompanionRoster roster,
            FollowTargetSetting setting) {
        if (runtime == null || owner == null || self == null || setting == null) return false;
        switch (setting.mode()) {
            case OWNER, STAY -> {
                return true;
            }
            case LEADER -> {
                CompanionId leader = roster.primaryId(owner).orElse(null);
                if (leader == null || leader.equals(self)) return false;
            }
            case NAMED -> {
                CompanionId target = setting.companion();
                if (target == null || target.equals(self)) return false;
                var entry = roster.entry(target).orElse(null);
                if (entry == null
                        || !owner.equals(entry.owner())
                        || entry.state() == dev.friendai.foundation.companion.CompanionRoster.State.RETIRED) {
                    return false;
                }
            }
        }
        return !dev.friendai.features.navigation.minecraft.FollowTargets.createsCycle(runtime, owner, self, setting);
    }

    private static DebugAccess.Action accessAction(ClientRequest request) {
        if (request instanceof ControlRequest.Subscribe || request instanceof ControlRequest.Unsubscribe)
            return DebugAccess.Action.VIEW_STATUS;
        if (request instanceof ControlRequest.Summon) return DebugAccess.Action.SUMMON;
        if (request instanceof ControlRequest.Dismiss) return DebugAccess.Action.DISMISS;
        if (request instanceof ControlRequest.Stop
                || request instanceof ControlRequest.SetPaused
                || request instanceof ControlRequest.RetryLast
                || request instanceof ControlRequest.RetryJob
                || request instanceof ControlRequest.UpdateGoal
                || request instanceof ControlRequest.QueueEdit
                || request instanceof ControlRequest.PlanDecision
                || request instanceof ControlRequest.QueueJobEdit) return DebugAccess.Action.STOP;
        if (request instanceof ControlRequest.Teleport) return DebugAccess.Action.TELEPORT;
        if (request instanceof ControlRequest.Rename) return DebugAccess.Action.RENAME;
        if (request instanceof ControlRequest.SetAutoRespawn) return DebugAccess.Action.SET_AUTO_RESPAWN;
        if (request instanceof ControlRequest.SetCreativeMode) return DebugAccess.Action.SET_CREATIVE_MODE;
        if (request instanceof ControlRequest.SetFollowMode || request instanceof ControlRequest.SetFollowTarget)
            return DebugAccess.Action.SET_FOLLOW_MODE;
        if (request instanceof ControlRequest.ToggleOutline) return DebugAccess.Action.TOGGLE_OUTLINE;
        if (request instanceof ControlRequest.FreeTimeToggle) return DebugAccess.Action.SET_FREE_TIME;
        if (request instanceof ControlRequest.SendChat) return DebugAccess.Action.SEND_MESSAGE;
        if (request instanceof ControlRequest.InvokeTool) return DebugAccess.Action.RUN_TOOL;
        if (request instanceof ControlRequest.Roster
                || request instanceof ControlRequest.SelectCompanion
                || request instanceof ControlRequest.Team) return DebugAccess.Action.VIEW_STATUS;
        if (request instanceof ControlRequest.StopTeam) return DebugAccess.Action.STOP;
        if (request instanceof ControlRequest.Create) return DebugAccess.Action.SUMMON;
        if (request instanceof ControlRequest.Call) return DebugAccess.Action.SUMMON;
        if (request instanceof ControlRequest.DismissNamed) return DebugAccess.Action.DISMISS;
        if (request instanceof ControlRequest.RenameNamed || request instanceof ControlRequest.Promote)
            return DebugAccess.Action.RENAME;
        if (request instanceof ControlRequest.StopNamed || request instanceof ControlRequest.RetryJob)
            return DebugAccess.Action.STOP;
        if (request instanceof ControlRequest.TeleportNamed) return DebugAccess.Action.TELEPORT;
        if (request instanceof MemoryRequest.Open || request instanceof MemoryRequest.Close)
            return DebugAccess.Action.VIEW_MEMORY;
        if (request instanceof MemoryRequest) return DebugAccess.Action.EDIT_MEMORY;
        if (request instanceof PlaceRequest.Open || request instanceof PlaceRequest.Close)
            return DebugAccess.Action.VIEW_PLACES;
        if (request instanceof PlaceRequest.RecoveryOpen || request instanceof PlaceRequest.RecoveryClose)
            return DebugAccess.Action.VIEW_RECOVERY;
        if (request instanceof PlaceRequest.RecoveryForget) return DebugAccess.Action.EDIT_RECOVERY;
        if (request instanceof PlaceRequest) return DebugAccess.Action.EDIT_PLACES;
        if (request instanceof DebugRequest.PromptGet) return DebugAccess.Action.VIEW_PROMPT;
        if (request instanceof DebugRequest.MovementStreamSet) return DebugAccess.Action.VIEW_MOVEMENT;
        if (request instanceof DebugRequest.ActionStreamSet) return DebugAccess.Action.VIEW_ACTION;
        return null;
    }

    /**
     * Answers a Retry with one translated line and the same row notice the Tasks tab draws: the queued case is silent
     * in the actionbar because the queue panel already shows the job, and every refusal says why nothing ran instead of
     * leaving an unexplained click. The row notice is what the owner sees while looking at the history, where the
     * actionbar line can be missed.
     */
    private static void retry(
            ServerRuntime runtime,
            dev.friendai.entity.CompanionEntity companion,
            ServerPlayer player,
            long jobId,
            String expectedStatus) {
        var job =
                jobId > 0 ? companion.executionCoordinator().queue().job(jobId).orElse(null) : null;
        if (job != null) {
            // The menu answers with the same safeguards the model's queue edit applies: a lost tool, a committed
            // attempt without a usable checkpoint, a creative grant or a spending scope is refused before the replay.
            Caller owner = runtime.sessions()
                    .currentCaller(companion, player.getUUID())
                    .withTradingScope(QueueTradeScope.read(job.args()));
            String refusal =
                    QueueTools.retryRefusal(companion, job, runtime.sessions().taskTools(), owner);
            if (refusal != null) {
                UserMessage message =
                        UserMessage.of("friendai.menu.retry.refused_detail", TaskArgs.title(job.tool()), refusal);
                answer(runtime, player, new MenuNoticeView(job.id(), false, message));
                player.sendSystemMessage(Components.of(message), true);
                return;
            }
        }
        ExecutionCoordinator.RetryAnswer answer =
                companion.executionCoordinator().retryLast(jobId, expectedStatus);
        UserMessage refusal = refusalMessage(answer);
        if (refusal == null) return;
        // The frame names the row the click concerned; a notice with no row still explains an untargeted request.
        answer(runtime, player, new MenuNoticeView(answer.jobId(), false, refusal));
        player.sendSystemMessage(Components.of(refusal), true);
    }

    /** Sends the same answer the actionbar shows, for the Tasks tab to draw under the row it concerns. */
    private static void answer(ServerRuntime runtime, ServerPlayer player, MenuNoticeView notice) {
        runtime.debugStream().notice(runtime, player, notice);
    }

    /** The localized answer a refused retry carries, or null when the job was queued again. */
    private static dev.friendai.foundation.text.UserMessage refusalMessage(ExecutionCoordinator.RetryAnswer answer) {
        String tool = TaskArgs.title(answer.tool());
        return switch (answer.outcome()) {
            case QUEUED -> null;
            case NOTHING -> UserMessage.of("friendai.menu.retry.nothing");
            case STALE -> UserMessage.of("friendai.menu.retry.stale");
            case BUSY -> UserMessage.of("friendai.menu.retry.busy");
            case LIVE -> UserMessage.of("friendai.menu.retry.live");
            case SUCCEEDED -> UserMessage.of("friendai.menu.retry.succeeded", tool);
            case PARTIAL -> UserMessage.of("friendai.menu.retry.partial", tool);
            case REFUSED -> UserMessage.of("friendai.menu.retry.refused", tool);
            case UNRECORDED -> UserMessage.of("friendai.menu.retry.unrecorded", tool);
            case PLAN_NEEDS_DECISION -> UserMessage.of("friendai.menu.retry.plan_decision", tool);
        };
    }

    private static MenuStatus applyMemoryRequest(
            ServerPlayer player, ServerRuntime runtime, MinecraftServer server, MemoryRequest request) {
        UUID owner = player.getUUID();
        var cfg = runtime.config();
        MemoryMenuActions actions = new MemoryMenuActions(
                runtime.memory().book(owner),
                runtime.profiles(),
                owner,
                player.getName().getString(),
                cfg.memory.enabled,
                cfg.memory.limits(),
                System.currentTimeMillis(),
                uuid -> onlineRef(server, uuid));
        if (request instanceof MemoryRequest.FactAdd add)
            return actions.add(add.groupKey(), memoryDraft(add.categoryId(), add.text()));
        if (request instanceof MemoryRequest.FactEdit edit)
            return actions.edit(Integer.toString(edit.factId()), memoryDraft(edit.categoryId(), edit.text()));
        if (request instanceof MemoryRequest.FactForget forget)
            return actions.forget(Integer.toString(forget.factId()));
        if (request instanceof MemoryRequest.FactClear clear) return actions.clear(clear.groupKey());
        if (request instanceof MemoryRequest.TrustSet trust) {
            MenuStatus status = actions.trust(trust.target().toString(), Boolean.toString(trust.trusted()));
            // The panel is the third way to change trust, so it settles admitted work like the command and the
            // confirmation do: a revoked player's queued order stops before its next tick acts.
            if (status != null && status.ok()) runtime.sessions().authorityChanged(owner);
            return status;
        }
        if (request instanceof MemoryRequest.PersonaSet persona) {
            CompanionId target =
                    SnapshotBuilder.selectedCompanion(runtime, owner).orElse(null);
            return actions.persona(target, persona.text());
        }
        if (request instanceof MemoryRequest.TranscriptClear) {
            MenuStatus status =
                    TranscriptMenuActions.clear(runtime.transcripts().book(owner));
            // The cleared transcript was the only storage the live conversation could have been restored from, so
            // every companion's live context and pending clarification is dropped too; otherwise the model would
            // keep quoting what the owner deleted.
            runtime.sessions().clearConversationHistory(owner);
            return status;
        }
        if (request instanceof MemoryRequest.PendingApprove approve) {
            PendingFact pending = runtime.memory()
                    .book(owner)
                    .pendingFact(approve.pendingId())
                    .orElse(null);
            if (pending != null && !pendingSourcesAvailable(runtime, owner, pending)) {
                return MenuStatus.error("friendai.menu.memory.error.pending_stale", approve.pendingId());
            }
            return actions.approvePending(Integer.toString(approve.pendingId()));
        }
        if (request instanceof MemoryRequest.PendingReject reject) {
            return actions.rejectPending(Integer.toString(reject.pendingId()));
        }
        return null;
    }

    /** Source links must still name retained public lines of the owner's own transcript. */
    private static boolean pendingSourcesAvailable(ServerRuntime runtime, UUID owner, PendingFact pending) {
        if (pending.sourceEntryIds().isEmpty()) return true;
        long now = System.currentTimeMillis();
        var entries = runtime.transcripts()
                .book(owner)
                .query(owner, runtime.transcripts().book(owner).retentionCutoff(now), 0, 1_000, false, null);
        java.util.Set<Long> available = new java.util.HashSet<>();
        for (var entry : entries) {
            if (entry.speaker() == dev.friendai.features.memory.transcript.Speaker.PLAYER
                    && entry.audience().broadcast()) {
                available.add(entry.id());
            }
        }
        for (Long link : pending.sourceEntryIds()) {
            if (!available.contains(link)) return false;
        }
        return true;
    }

    private static String categoryName(int categoryId) {
        return switch (categoryId) {
            case 1 -> "PROFILE";
            case 2 -> "PREFERENCE";
            case 3 -> "PLACE";
            case 4 -> "PROMISE";
            case 5 -> "NOTE";
            default -> throw new IllegalArgumentException("unknown memory category");
        };
    }

    private static String memoryDraft(int categoryId, String text) {
        JsonObject draft = new JsonObject();
        draft.addProperty("category", categoryName(categoryId));
        draft.addProperty("text", text);
        return draft.toString();
    }

    /** Renames the sender's place matched by name or alias; an ambiguous name is reported, never guessed. */
    private static MenuStatus renamePlace(
            dev.friendai.features.places.minecraft.PlaceService places,
            PlaceRegistry book,
            String oldName,
            String newName,
            long tick) {
        List<Place> matches = matches(book, oldName);
        if (matches.isEmpty()) return MenuStatus.error("friendai.menu.places.error.not_found", oldName);
        if (matches.size() > 1)
            return MenuStatus.error("friendai.menu.places.error.ambiguous", oldName, describe(matches));
        Place place = matches.get(0);
        String name = newName == null ? "" : newName.strip();
        if (!validName(name)) return MenuStatus.error("friendai.menu.places.error.name_invalid", PlaceLimits.NAME_MAX);
        Optional<Place> taken = book.find(name, place.dimension());
        if (taken.isPresent() && taken.get().id() != place.id())
            return MenuStatus.error("friendai.menu.places.error.name_taken", name);
        try {
            Place renamed = places.rename(book, place.id(), name, tick);
            return MenuStatus.ok("friendai.menu.places.status.renamed", place.name(), renamed.name());
        } catch (IllegalArgumentException rejected) {
            return MenuStatus.error("friendai.menu.places.error.name_invalid", PlaceLimits.NAME_MAX);
        }
    }

    /** Forgets the sender's place matched by name or alias; an ambiguous name is reported, never guessed. */
    private static MenuStatus forgetPlace(
            dev.friendai.features.places.minecraft.PlaceService places, PlaceRegistry book, String name) {
        List<Place> matches = matches(book, name);
        if (matches.isEmpty()) return MenuStatus.error("friendai.menu.places.error.not_found", name);
        if (matches.size() > 1)
            return MenuStatus.error("friendai.menu.places.error.ambiguous", name, describe(matches));
        Place place = matches.get(0);
        places.forget(book, place.id());
        return MenuStatus.ok("friendai.menu.places.status.forgotten", place.name());
    }

    /** Every place the book knows under this name or alias, across dimensions. */
    private static List<Place> matches(PlaceRegistry book, String name) {
        String needle;
        try {
            needle = PlaceNames.normalize(name);
        } catch (IllegalArgumentException notAName) {
            return List.of();
        }
        List<Place> hits = new ArrayList<>();
        for (Place place : book.all()) {
            if (PlaceNames.normalize(place.name()).equals(needle)
                    || place.aliases().stream()
                            .anyMatch(alias -> PlaceNames.normalize(alias).equals(needle))) {
                hits.add(place);
            }
        }
        return hits;
    }

    /** Names with their dimension, so an ambiguity between two worlds reads as two distinct places. */
    private static String describe(List<Place> places) {
        return places.stream()
                .map(place -> place.name() + " (" + place.dimension() + ")")
                .collect(Collectors.joining(", "));
    }

    private static boolean validName(String name) {
        try {
            PlaceNames.normalize(name);
        } catch (IllegalArgumentException notAName) {
            return false;
        }
        return name.strip().length() <= PlaceLimits.NAME_MAX;
    }

    private static Optional<PlayerRef> onlineRef(MinecraftServer server, UUID uuid) {
        ServerPlayer online = server.getPlayerList().getPlayer(uuid);
        return online == null
                ? Optional.empty()
                : Optional.of(new PlayerRef(uuid, online.getName().getString()));
    }

    /** Clips a prompt to a UTF-8 byte budget without splitting a code point. */
    private static String clampPrompt(String text, int maxBytes) {
        if (text == null) return "";
        int bytes = 0;
        int end = 0;
        for (int i = 0; i < text.length(); ) {
            int codePoint = text.codePointAt(i);
            int next = i + Character.charCount(codePoint);
            int width = codePoint <= 0x7f ? 1 : codePoint <= 0x7ff ? 2 : codePoint <= 0xffff ? 3 : 4;
            if (bytes + width > maxBytes) break;
            bytes += width;
            end = next;
            i = next;
        }
        return text.substring(0, end);
    }

    /** The control operations the roster capability introduced; an older client never sends them. */
    private static boolean isRosterOperation(dev.friendai.protocol.ClientRequest request) {
        return request instanceof ControlRequest.Roster
                || request instanceof ControlRequest.SelectCompanion
                || request instanceof ControlRequest.Create
                || request instanceof ControlRequest.Call
                || request instanceof ControlRequest.DismissNamed
                || request instanceof ControlRequest.RenameNamed
                || request instanceof ControlRequest.StopNamed
                || request instanceof ControlRequest.TeleportNamed
                || request instanceof ControlRequest.Promote;
    }
}
