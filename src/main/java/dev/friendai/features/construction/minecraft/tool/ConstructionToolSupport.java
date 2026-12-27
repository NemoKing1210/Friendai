package dev.friendai.features.construction.minecraft.tool;

import com.google.gson.JsonObject;
import dev.friendai.agent.tools.Cost;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.agent.tools.ToolMeta;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.Tool;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.server.execution.tools.FeatureToolRegistry;
import dev.friendai.server.execution.tools.TaskToolDefinition;
import java.util.List;

/** Construction-owned factories for task and instant tool definitions. */
final class ConstructionToolSupport {
    private ConstructionToolSupport() {}

    static void registerTask(
            FeatureToolRegistry registry,
            ToolGroup group,
            String name,
            String description,
            JsonObject schema,
            TaskToolDefinition.Factory factory,
            boolean plannable) {
        registerTask(registry, group, name, description, schema, factory, plannable, null, null);
    }

    static void registerTask(
            FeatureToolRegistry registry,
            ToolGroup group,
            String name,
            String description,
            JsonObject schema,
            TaskToolDefinition.Factory factory,
            boolean plannable,
            String checkpointType,
            dev.friendai.server.execution.tools.CheckpointRestorer restorer) {
        TaskToolDefinition definition = new TaskToolDefinition(
                        name,
                        description,
                        schema,
                        factory,
                        plannable,
                        TaskToolDefinition.QueueTraits.DEFAULT,
                        metadata(group, name))
                // Building places and clears cells: a repeat re-reads every affected cell, so it is safe to start
                // over from the request rather than guessing what an interrupted attempt already placed.
                .withRestartPolicy(TaskToolDefinition.RestartPolicy.REPEATABLE);
        if ("build_structure".equals(name)) {
            definition = definition.withNormalizer(dev.friendai.features.construction.GeneratorArg::normalize);
        }
        registry.registerTask(restorer == null ? definition : definition.withCheckpoint(checkpointType, restorer));
    }

    static void registerTool(
            FeatureToolRegistry registry,
            ToolGroup group,
            String name,
            String description,
            JsonObject schema,
            Action action) {
        registerTool(registry, group, name, description, schema, action, args -> args);
    }

    static void registerTool(
            FeatureToolRegistry registry,
            ToolGroup group,
            String name,
            String description,
            JsonObject schema,
            Action action,
            java.util.function.UnaryOperator<JsonObject> normalizer) {
        registry.registerTool(
                new Tool<>() {
                    @Override
                    public String name() {
                        return name;
                    }

                    @Override
                    public String description() {
                        return description;
                    }

                    @Override
                    public JsonObject schema() {
                        return schema;
                    }

                    @Override
                    public JsonObject normalizeArguments(JsonObject args) {
                        return normalizer.apply(args);
                    }

                    @Override
                    public ToolResult execute(CompanionEntity companion, JsonObject args) {
                        return action.execute(companion, args);
                    }
                },
                metadata(group, name));
    }

    private static ToolMeta metadata(ToolGroup group, String name) {
        Cost cost = group == ToolGroup.BUILDING ? Cost.MEDIUM : Cost.HIGH;
        String hint = switch (name) {
            case "build_structure" ->
                "- For buildings, prefer a generator for standard shapes, call blueprint_help for the format, and preview_structure before build_structure. Pass \"wood\":\"auto\" (or omit walls/floor) so the walls, door and stairs use the wood that grows in the current biome and nearby (spruce in snowy/taiga, birch in birch forest, and so on), not oak by habit. preview_structure reports the palette, materials, site problems and the parts (floor, walls, roof, entrance, window, interior); pass parts to build only some of them. A failed build stays half built at its origin: call build_structure again without coordinates to resume it there instead of choosing a new place; pass abandon=true to drop an unfinished record you no longer want. For a crew build, teammates can be given the same generator and origin with different parts (floor, walls, roof, entrance, window); a companion already building that site joins it with its own cells.";
            case "clear_area" ->
                "- Use clear_area to empty a plot before building: it clears vegetation and snow by default, takes water sources when it carries an empty bucket, and breaks solid blocks only with blocks=true. Chests, lava and protected places are never touched.";
            case "fill_blocks" -> "- Use fill_blocks to lay a floor, wall or shell in one job from carried blocks.";
            case "prepare_foundation" ->
                "- Use prepare_foundation for an uneven building site: request a bounded dirt or cobblestone rectangle and the companion clears cover, grades shallow dips and places the top layer; steep drops, water above, foreign blocks and protected places are refused with a typed reason.";
            case "build_cobblestone_generator" ->
                "- Use build_cobblestone_generator when the owner asks for a cobblestone generator: it needs a carried lava bucket, a water bucket or ice, four solid blocks and a pickaxe, builds on flat natural ground, returns empty buckets and collects real cobblestone; the Nether, slopes, water, protected or foreign blocks and missing materials are refused.";
            default -> "";
        };
        return new ToolMeta(name, group, false, hint, List.of(), cost);
    }

    @FunctionalInterface
    interface Action {
        ToolResult execute(CompanionEntity companion, JsonObject args);
    }
}
