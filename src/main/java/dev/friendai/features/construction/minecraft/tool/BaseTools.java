package dev.friendai.features.construction.minecraft.tool;

import com.google.gson.JsonObject;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.execution.tool.SchemaBuilder;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.construction.minecraft.base.BaseService;
import dev.friendai.features.construction.minecraft.task.BuildTask;
import dev.friendai.features.places.minecraft.PlaceService;
import dev.friendai.server.execution.tools.FeatureToolContributor;
import dev.friendai.server.execution.tools.FeatureToolRegistry;

/** Base planning: propose a coherent site, inspect its stages and build one stage at a time. */
public final class BaseTools implements FeatureToolContributor {
    private final BaseService service;

    public BaseTools(PlaceService places, BuildTask.ObtainFactory obtainFactory) {
        this.service = new BaseService(places, obtainFactory);
    }

    @Override
    public void register(FeatureToolRegistry registry) {
        ConstructionToolSupport.registerTool(
                registry,
                ToolGroup.BLUEPRINT,
                "plan_base",
                "Plan a coherent survival base inside a bounded territory: a furnished lit home, a farm near water, "
                        + "a safe mine entrance and connected road corridors. Reuses suitable existing facilities and "
                        + "refuses overlapping, blocked or protected sites.",
                planSchema(),
                (companion, args) -> {
                    BaseService.Planned planned = service.planWithOptions(companion, args);
                    return ToolResult.ok(service.summary(planned.plan()) + service.optionsText(planned.options()));
                });
        ConstructionToolSupport.registerTool(
                registry,
                ToolGroup.BLUEPRINT,
                "preview_base",
                "Show a planned base's facilities, style, road corridors, material estimate and next stage before "
                        + "building anything.",
                nameSchema(),
                (companion, args) -> ToolResult.ok(
                        service.find(companion, args).map(service::summary).orElse("no base plan found")));
        ConstructionToolSupport.registerTool(
                registry,
                ToolGroup.BLUEPRINT,
                "inspect_base",
                "Inspect the current base plan: planned and verified facilities, corridors, materials and next stage.",
                nameSchema(),
                (companion, args) -> ToolResult.ok(
                        service.find(companion, args).map(service::summary).orElse("no base plan found")));
        ConstructionToolSupport.registerTask(
                registry,
                ToolGroup.BLUEPRINT,
                "build_base",
                "Build one stage of the planned base with the existing build task: stage 1 is the furnished lit home, "
                        + "stage 2 the farm, stage 3 the mine entrance and stage 4 roads and decoration. Resumes from "
                        + "verified world progress and marks the stage verified only after every part succeeds.",
                buildSchema(),
                (companion, args) -> service.build(companion, args),
                true);
    }

    private static JsonObject planSchema() {
        return SchemaBuilder.object()
                .string("name", "Base name; defaults to base")
                .integer("radius", "Territory radius in blocks (4-64)", 4, 64)
                .integer("x", "Territory center x; omit to use your position")
                .integer("y", "Territory center y; omit to use the surface")
                .integer("z", "Territory center z; omit to use your position")
                .integer("below", "How far below the anchor the territory reaches", 0, 64)
                .integer("above", "How far above the anchor the territory reaches", 0, 64)
                .string("wood", "Wood family or block id for the base style")
                .string("roof", "Roof block id for the base style")
                .string("trim", "Frame or trim block id for the base style")
                .bool("farm", "Include a farm near water (default true)")
                .bool("mine", "Include a safe mine entrance (default true)")
                .bool("roads", "Reserve connected road corridors (default true)")
                .integer("variant", "Layout option to select: 0 for the leading option, 1 for the alternative", 0, 1)
                .build();
    }

    private static JsonObject nameSchema() {
        return SchemaBuilder.object()
                .string("name", "Base name; omit for the current base")
                .build();
    }

    private static JsonObject buildSchema() {
        return SchemaBuilder.object()
                .string("name", "Base name; omit for the current base")
                .integer("stage", "Stage to build: 1 home, 2 farm, 3 mine, 4 roads; omit for the next stage", 1, 4)
                .build();
    }
}
