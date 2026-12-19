package dev.friendai.test;

import com.google.gson.JsonObject;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.ToolRegistry;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.memory.minecraft.tool.MemoryAccess;
import dev.friendai.server.agent.CompanionSessions;
import dev.friendai.server.agent.coordination.CoordinationToolAccess;
import dev.friendai.server.agent.perception.PerceptionContext;
import dev.friendai.server.agent.tools.FriendaiTools;
import dev.friendai.server.agent.tools.ToolDependencies;
import dev.friendai.server.execution.tools.QueueTools;
import dev.friendai.server.execution.tools.TaskToolDefinition;
import dev.friendai.server.runtime.ServerRuntime;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.IntSupplier;

/** Builds a test registry with capabilities from the GameTest's active server. */
final class GameTestToolRegistry {
    private GameTestToolRegistry() {}

    static ToolRegistry<CompanionEntity> create(CompanionEntity companion, IntSupplier radius) {
        return create(companion, radius, MemoryAccess.DISABLED);
    }

    static ToolRegistry<CompanionEntity> create(CompanionEntity companion, IntSupplier radius, MemoryAccess memory) {
        ServerRuntime state = GameTestSupport.runtime(companion.level().getServer());
        CompanionSessions sessions = state.sessions();
        ToolDependencies dependencies = new ToolDependencies(
                memory,
                state.profiles(),
                ignored -> new PerceptionContext(
                        state.resourceCandidates(),
                        state.settings(),
                        state.freeTime(),
                        dev.friendai.server.agent.perception.PlayerRelation.of(state.trustAccess())),
                ignored -> state.resourceCandidates(),
                state.tradingAccess(),
                sessions,
                sessions,
                ignored -> sessions,
                ignored -> state.trustAccess(),
                ignored -> sessions.freeTime(),
                candidate -> searchHintLine(state, candidate),
                state.placeService(),
                state.placedService(),
                dev.friendai.features.memory.minecraft.tool.SelfAccess.DISABLED,
                state.storage(),
                candidate -> sessions.routines(),
                new CoordinationToolAccess(companion.level().getServer()),
                sessions::currentOrderText);
        return FriendaiTools.build(
                        radius,
                        radius,
                        dependencies,
                        () -> state.settings().tasks().mineCollectDrops(),
                        () -> state.settings().tasks().fellCollectDrops())
                .registry();
    }

    static String forPrimaryGoal(CompanionEntity companion, String plan) {
        var goal = GameTestSupport.runtime(companion.level().getServer())
                .goals()
                .board(companion.ownerUuid())
                .primary()
                .orElseThrow();
        var args = com.google.gson.JsonParser.parseString(plan).getAsJsonObject();
        args.addProperty("goal_id", goal.id());
        args.addProperty("goal", goal.text());
        return args.toString();
    }

    static ToolResult addPlan(
            CompanionEntity companion,
            Caller caller,
            JsonObject args,
            Map<String, TaskToolDefinition> definitions,
            boolean linkGoal,
            Set<String> denied) {
        var access = GameTestSupport.runtime(companion.level().getServer()).sessions();
        return QueueTools.addPlan(access, companion, caller, args, definitions, linkGoal, denied);
    }

    private static String searchHintLine(ServerRuntime state, CompanionEntity companion) {
        UUID owner = companion.ownerUuid();
        if (owner == null || companion.level().getServer() == null) return "";
        long now = companion.level().getServer().overworld().getGameTime();
        return state.searchHints()
                .get(owner, now)
                .map(hint -> "\nsearch hint: " + hint.describe(now))
                .orElse("\nsearch hint: none");
    }
}
