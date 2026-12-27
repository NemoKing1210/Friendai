package dev.friendai.server.agent.tools;

import com.google.gson.JsonObject;
import dev.friendai.agent.tools.Cost;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.agent.tools.ToolMeta;
import dev.friendai.entity.CompanionEntity;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.SchemaBuilder;
import dev.friendai.execution.tool.Tool;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.inventory.minecraft.tool.ToolContract;
import dev.friendai.perception.resource.ResourceCandidates;
import dev.friendai.server.agent.perception.AreaMapBuilder;
import dev.friendai.server.agent.perception.OwnerFocusBuilder;
import dev.friendai.server.agent.perception.PerceptionBuilder;
import dev.friendai.server.agent.perception.PerceptionContext;
import dev.friendai.server.agent.perception.UndergroundSurveyBuilder;
import dev.friendai.server.execution.tools.FeatureToolContributor;
import dev.friendai.server.execution.tools.FeatureToolRegistry;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/** Registers the agent's perception tools, with runtime services supplied by server composition. */
public final class PerceptionTools implements FeatureToolContributor {
    private static final String LOOK_AROUND = "look_around";
    private static final String PLAYER_VIEW = "player_view";
    private static final String SURVEY_AREA = "survey_area";
    private static final String SURVEY_UNDERGROUND = "survey_underground";

    private final Function<CompanionEntity, PerceptionContext> perceptionContext;
    private final Function<CompanionEntity, ResourceCandidates> resourceCandidates;
    private final Function<CompanionEntity, String> searchHintLine;

    public PerceptionTools(
            Function<CompanionEntity, PerceptionContext> perceptionContext,
            Function<CompanionEntity, ResourceCandidates> resourceCandidates,
            Function<CompanionEntity, String> searchHintLine) {
        this.perceptionContext = Objects.requireNonNull(perceptionContext);
        this.resourceCandidates = Objects.requireNonNull(resourceCandidates);
        this.searchHintLine = Objects.requireNonNull(searchHintLine);
    }

    public PerceptionTools(
            java.util.function.Supplier<PerceptionContext> perceptionContext,
            java.util.function.Supplier<ResourceCandidates> resourceCandidates,
            Function<CompanionEntity, String> searchHintLine) {
        this(ignored -> perceptionContext.get(), ignored -> resourceCandidates.get(), searchHintLine);
    }

    @Override
    public void register(FeatureToolRegistry registry) {
        registry.registerTool(
                simpleTool(
                        LOOK_AROUND,
                        "Describe the surroundings in detail.",
                        SchemaBuilder.object().build(),
                        AccessLevel.GUEST,
                        (companion, args) -> lookAround(companion)),
                metadata(LOOK_AROUND));
        registry.registerTool(
                callerTool(
                        PLAYER_VIEW,
                        "Where the player who is talking to you stands, what both hands hold, which armor they "
                                + "wear and what they are looking at or standing on, right now. Use it when they say "
                                + "'this block', 'the one I'm looking at', 'where I stand' or ask what they are "
                                + "carrying, especially after they may have moved. It is the live refresh: the "
                                + "speaker's line in your context already says what they pointed at when they spoke.",
                        SchemaBuilder.object().build(),
                        AccessLevel.TRUSTED,
                        (companion, caller, args) -> ToolResult.ok(
                                OwnerFocusBuilder.of(companion, caller.uuid()).toPromptText())),
                metadata(PLAYER_VIEW));
        registry.registerTool(
                callerTool(
                        SURVEY_AREA,
                        "Draw a top-down map of what you can see at eye level, with the center coordinates. "
                                + "Legend: @ you, O the speaker, Z a hostile you can see, # solid, . air, ~ water, "
                                + "^ lava or fire, ? unseen or unloaded. It never shows a hidden block. Use it to "
                                + "find a way around walls or to see where a threat stands.",
                        ToolContract.targetSchema(SchemaBuilder.object())
                                .integer("radius", "Map radius in blocks", 3, 16)
                                .build(),
                        AccessLevel.TRUSTED,
                        (companion, caller, args) -> {
                            args = ToolContract.normalizeTarget(args);
                            int radius = args.has("radius") ? args.get("radius").getAsInt() : 8;
                            java.util.Optional<net.minecraft.core.BlockPos> center = explicit(args);
                            return ToolResult.ok((center.isPresent()
                                            ? AreaMapBuilder.of(companion, caller.uuid(), radius, center.get())
                                            : AreaMapBuilder.of(companion, caller.uuid(), radius))
                                    + hintLine(companion));
                        }),
                metadata(SURVEY_AREA));
        registry.registerTool(
                callerTool(
                        SURVEY_UNDERGROUND,
                        "Report a compact view of your surroundings: depth and facing, light, health and hunger, and the "
                                + "nearest visible ores, lava and water with their direction and distance. It only reports "
                                + "what a sight ray reaches, never a hidden block. Use it when underground or before "
                                + "choosing which way to dig.",
                        SchemaBuilder.object()
                                .integer("radius", "How far around yourself to scan in blocks", 4, 10)
                                .build(),
                        AccessLevel.TRUSTED,
                        (companion, caller, args) -> {
                            int radius = args.has("radius")
                                    ? args.get("radius").getAsInt()
                                    : UndergroundSurveyBuilder.DEFAULT_RADIUS;
                            return ToolResult.ok(UndergroundSurveyBuilder.text(companion, radius));
                        }),
                metadata(SURVEY_UNDERGROUND));
    }

    private static java.util.Optional<net.minecraft.core.BlockPos> explicit(JsonObject args) {
        if (args.has("x") && args.has("y") && args.has("z")) {
            return java.util.Optional.of(new net.minecraft.core.BlockPos(
                    args.get("x").getAsInt(),
                    args.get("y").getAsInt(),
                    args.get("z").getAsInt()));
        }
        if (args.has("near") && args.get("near").getAsString().startsWith("place:")) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.empty();
    }

    private ToolResult lookAround(CompanionEntity companion) {
        PerceptionContext context = perceptionContext.apply(companion);
        if (context == null) {
            return ToolResult.error("Perception is unavailable");
        }
        return ToolResult.ok(PerceptionBuilder.detailed(companion, context).toPromptText() + hintLine(companion));
    }

    private String hintLine(CompanionEntity companion) {
        String line = searchHintLine.apply(companion);
        return line == null ? "" : line;
    }

    private static ToolMeta metadata(String name) {
        return switch (name) {
            case LOOK_AROUND -> new ToolMeta(name, ToolGroup.CORE, true, "", List.of(), Cost.LOW);
            case PLAYER_VIEW, SURVEY_AREA -> new ToolMeta(name, ToolGroup.INFO, false, "", List.of(), Cost.LOW);
            case SURVEY_UNDERGROUND ->
                new ToolMeta(
                        name,
                        ToolGroup.INFO,
                        false,
                        "- Use survey_underground underground, before choosing where to dig or when the way out is "
                                + "unclear: it lists the nearest visible ores, lava and water by relative direction with "
                                + "depth, light and health. It never shows a hidden block; use look_around for the full "
                                + "surroundings and survey_area for a top-down map.",
                        List.of(),
                        Cost.LOW);
            default -> throw new IllegalArgumentException("No metadata declared for perception tool: " + name);
        };
    }

    private static Tool<CompanionEntity> simpleTool(
            String name, String description, JsonObject schema, AccessLevel minAccess, Action action) {
        return new Tool<>() {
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
            public AccessLevel minAccess() {
                return minAccess;
            }

            @Override
            public ToolResult execute(CompanionEntity companion, JsonObject args) {
                return action.run(companion, args);
            }
        };
    }

    private static Tool<CompanionEntity> callerTool(
            String name, String description, JsonObject schema, AccessLevel minAccess, CallerAction action) {
        return new Tool<>() {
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
            public AccessLevel minAccess() {
                return minAccess;
            }

            @Override
            public ToolResult execute(CompanionEntity companion, JsonObject args) {
                return action.run(companion, new Caller(null, "", minAccess), args);
            }

            @Override
            public ToolResult execute(CompanionEntity companion, Caller caller, JsonObject args) {
                return action.run(companion, caller, args);
            }
        };
    }

    @FunctionalInterface
    private interface Action {
        ToolResult run(CompanionEntity companion, JsonObject args);
    }

    @FunctionalInterface
    private interface CallerAction {
        ToolResult run(CompanionEntity companion, Caller caller, JsonObject args);
    }
}
