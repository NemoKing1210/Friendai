package dev.friendai.server.agent.tools;

import dev.friendai.agent.tools.Cost;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.agent.tools.ToolMeta;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.SchemaBuilder;
import dev.friendai.execution.tool.Tool;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.server.execution.tools.FeatureToolContributor;
import dev.friendai.server.execution.tools.FeatureToolRegistry;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Registers the core tools the brain answers itself during a turn: {@code request_tools} unlocks another tool family
 * and {@code request_plan} asks the planner to draft a plan for the player's request.
 */
public final class RoutingTools implements FeatureToolContributor {
    private static final String REQUEST_TOOLS = "request_tools";
    private static final String REQUEST_PLAN = "request_plan";

    @Override
    public void register(FeatureToolRegistry registry) {
        String[] groups = Arrays.stream(ToolGroup.values())
                .filter(group -> group != ToolGroup.CORE)
                .map(group -> group.name().toLowerCase(Locale.ROOT))
                .toArray(String[]::new);
        registry.registerTool(
                new RequestTools(groups), new ToolMeta(REQUEST_TOOLS, ToolGroup.CORE, true, "", List.of(), Cost.LOW));
        registry.registerTool(
                new RequestPlan(), new ToolMeta(REQUEST_PLAN, ToolGroup.CORE, true, "", List.of(), Cost.LOW));
    }

    private static final class RequestTools implements Tool<CompanionEntity> {
        private final String[] groups;

        private RequestTools(String[] groups) {
            this.groups = groups;
        }

        @Override
        public String name() {
            return REQUEST_TOOLS;
        }

        @Override
        public String description() {
            return "Unlock another family of tools for the rest of this turn when the ones you can see do not cover "
                    + "the request. Name the group, for example gathering, crafting, farming or blueprint.";
        }

        @Override
        public com.google.gson.JsonObject schema() {
            return SchemaBuilder.object()
                    .enumeration("group", "The tool family to unlock", groups)
                    .required("group")
                    .build();
        }

        @Override
        public ToolResult execute(CompanionEntity companion, com.google.gson.JsonObject args) {
            return ToolResult.ok("tools are unlocked by the brain during a turn");
        }
    }

    private static final class RequestPlan implements Tool<CompanionEntity> {
        @Override
        public String name() {
            return REQUEST_PLAN;
        }

        @Override
        public String description() {
            return "Ask the planner to draft a plan for the player's request when the order is complex or long and "
                    + "writing every step by hand would be brittle. It uses the configured planner and the same "
                    + "admission rules as queue_add. Set show_only true to present the plan for approval instead of "
                    + "starting it. The result arrives before your next request; wait for it before claiming or "
                    + "queuing anything.";
        }

        @Override
        public com.google.gson.JsonObject schema() {
            return SchemaBuilder.object()
                    .string("objective", "The request to plan; defaults to the player's message this turn")
                    .bool("show_only", "Present the plan for approval without starting any work")
                    .build();
        }

        @Override
        public ToolResult execute(CompanionEntity companion, com.google.gson.JsonObject args) {
            return ToolResult.ok("plan requests are handled by the brain during a turn");
        }
    }
}
