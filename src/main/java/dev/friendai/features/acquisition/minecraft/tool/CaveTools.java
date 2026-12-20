package dev.friendai.features.acquisition.minecraft.tool;

import dev.friendai.agent.tools.Cost;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.agent.tools.ToolMeta;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.SchemaBuilder;
import dev.friendai.features.acquisition.minecraft.task.CaveExitTask;
import dev.friendai.server.execution.tools.FeatureToolContributor;
import dev.friendai.server.execution.tools.FeatureToolRegistry;
import dev.friendai.server.execution.tools.TaskToolDefinition;
import java.util.List;

/** The cave-exit order that follows the recorded shared descent and cuts safe stairs only as a last resort. */
public final class CaveTools implements FeatureToolContributor {
    private static final String FIND_EXIT = "find_cave_exit";

    @Override
    public void register(FeatureToolRegistry registry) {
        registry.registerTask(new TaskToolDefinition(
                FIND_EXIT,
                "Lead the owner back out of a cave: follow the recorded shared descent, try a nearby opening, and "
                        + "only cut a dry natural-block staircase with a suitable carried tool when the route is "
                        + "blocked. Refuses player-built blocks, fluids, unsafe drops and missing tools.",
                SchemaBuilder.object().build(),
                (companion, args) -> new CaveExitTask(),
                null,
                true,
                AccessLevel.TRUSTED,
                TaskToolDefinition.QueueTraits.DEFAULT,
                false,
                true,
                new ToolMeta(
                        FIND_EXIT,
                        ToolGroup.SURVIVAL,
                        false,
                        "- Use find_cave_exit when you and the owner are underground and need to get back out: follow the recorded descent trail, check nearby openings, and only cut a dry natural-block staircase when the route is blocked. Refuses player-built blocks, fluids, unsafe drops and missing tools.",
                        List.of(),
                        Cost.MEDIUM)));
    }
}
