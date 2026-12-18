package dev.friendai.server.execution.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.agent.llm.model.ToolCall;
import dev.friendai.agent.tools.Cost;
import dev.friendai.agent.tools.ToolGroup;
import dev.friendai.agent.tools.ToolMeta;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.ArgValidator;
import dev.friendai.execution.tool.Caller;
import dev.friendai.execution.tool.SchemaBuilder;
import dev.friendai.execution.tool.Tool;
import dev.friendai.execution.tool.ToolRegistry;
import dev.friendai.execution.tool.ToolResult;
import dev.friendai.features.mining.minecraft.tool.ExcavationTools;
import dev.friendai.features.places.minecraft.PlaceService;
import java.util.List;
import org.junit.jupiter.api.Test;

class QueueToolValidationTest {
    @Test
    void reportsNestedErrorsForConditionalPlans() {
        JsonObject args = JsonParser.parseString("""
                {"steps":[{"when":{"type":"fluid_ahead"},"then":[{"tool":"missing_tool"}]}]}
                """).getAsJsonObject();

        var result = QueueTools.validatePlan(
                args.getAsJsonArray("steps"), new Caller(null, "tester", AccessLevel.TRUSTED), taskDefinitions(), 64);

        assertTrue(result.error());
        assertTrue(result.content().contains("step 1 → then #1"), result.content());
    }

    @Test
    void replacementStepArgsAcceptObjectOrStringAndNameTheZeroBasedStep() {
        ToolRegistry<dev.friendai.entity.CompanionEntity> tools = registry();
        JsonObject schema = tools.specs(AccessLevel.TRUSTED).stream()
                .filter(spec -> spec.name().equals("queue_edit"))
                .findFirst()
                .orElseThrow()
                .parametersSchema();

        JsonObject objectArgs = JsonParser.parseString(
                        "{\"action\":\"replace\",\"job\":1,\"steps\":[{\"tool\":\"go_to\",\"args\":{}}]}")
                .getAsJsonObject();
        JsonObject stringArgs = JsonParser.parseString(
                        "{\"action\":\"replace\",\"job\":1,\"steps\":[{\"tool\":\"go_to\",\"args\":\"{}\"}]}")
                .getAsJsonObject();
        JsonObject malformed = JsonParser.parseString(
                        "{\"action\":\"replace\",\"job\":1,\"steps\":[{\"tool\":\"go_to\",\"args\":5}]}")
                .getAsJsonObject();

        assertTrue(ArgValidator.validate(schema, objectArgs).isEmpty(), "an object args value is accepted");
        assertTrue(ArgValidator.validate(schema, stringArgs).isEmpty(), "a JSON string args value is accepted");
        assertEquals(
                List.of("'steps[0].args' must be an object or a string"),
                ArgValidator.validate(schema, malformed),
                "malformed args give one message naming the step by its zero-based array index");
    }

    @Test
    void planRejectsAnExcavateWithoutRunAndNamesTheMissingField() {
        var result = QueueTools.validatePlan(
                steps("[{\"tool\":\"excavate\",\"args\":{\"shape\":\"stair\"}}]"),
                new Caller(null, "tester", AccessLevel.TRUSTED),
                excavationDefinitions(),
                64);

        assertTrue(result.error());
        assertTrue(result.content().contains("run"), result.content());
        assertTrue(result.content().contains("stair"), result.content());
    }

    @Test
    void planRejectsAVerticalStairDirectionAsNonHorizontal() {
        var result = QueueTools.validatePlan(
                steps(
                        "[{\"tool\":\"excavate\",\"args\":{\"shape\":\"stair\",\"run\":{\"direction\":\"down\",\"length\":4}}}]"),
                new Caller(null, "tester", AccessLevel.TRUSTED),
                excavationDefinitions(),
                64);

        assertTrue(result.error());
        assertTrue(result.content().contains("horizontal"), result.content());
    }

    @Test
    void planAcceptsValidStairAndShaftTasks() {
        var definitions = excavationDefinitions();
        var caller = new Caller(null, "tester", AccessLevel.TRUSTED);

        assertTrue(!QueueTools.validatePlan(
                        steps(
                                "[{\"tool\":\"excavate\",\"args\":{\"shape\":\"stair\",\"run\":{\"direction\":\"east\",\"length\":4}}}]"),
                        caller,
                        definitions,
                        64)
                .error());
        assertTrue(!QueueTools.validatePlan(
                        steps(
                                "[{\"tool\":\"excavate\",\"args\":{\"shape\":\"shaft\",\"run\":{\"direction\":\"up\",\"length\":3}}}]"),
                        caller,
                        definitions,
                        64)
                .error());
    }

    private static JsonArray steps(String json) {
        return JsonParser.parseString(json).getAsJsonArray();
    }

    private static java.util.Map<String, TaskToolDefinition> excavationDefinitions() {
        ToolRegistry<dev.friendai.entity.CompanionEntity> tools = new ToolRegistry<>();
        FeatureToolRegistry contributions = new FeatureToolRegistry(tools, QueueToolValidationTest::excavationTool);
        new ExcavationTools(() -> true, PlaceService.unavailable()).register(contributions);
        return contributions.taskDefinitions();
    }

    private static Tool<dev.friendai.entity.CompanionEntity> excavationTool(TaskToolDefinition definition) {
        return new Tool<>() {
            @Override
            public String name() {
                return definition.name();
            }

            @Override
            public String description() {
                return definition.description();
            }

            @Override
            public JsonObject schema() {
                return definition.schema();
            }

            @Override
            public AccessLevel minAccess() {
                return definition.minAccess();
            }

            @Override
            public ToolResult execute(dev.friendai.entity.CompanionEntity companion, JsonObject args) {
                return ToolResult.ok(definition.name());
            }
        };
    }

    @Test
    void planHelpDocumentsBoundedConditionalGrammar() {
        var result = registry()
                .bind(null)
                .execute(
                        new ToolCall("help", "plan_help", new JsonObject(), "{}", null),
                        new Caller(null, "tester", AccessLevel.TRUSTED));
        assertTrue(result.content().contains("max_iterations"));
        assertTrue(result.content().contains("all_of/any_of"));
    }

    private static ToolRegistry<dev.friendai.entity.CompanionEntity> registry() {
        ToolRegistry<dev.friendai.entity.CompanionEntity> tools = new ToolRegistry<>();
        QueueToolAccess access = new QueueToolAccess() {
            @Override
            public Caller currentCaller(dev.friendai.entity.CompanionEntity companion, java.util.UUID principal) {
                return new Caller(principal, "", AccessLevel.GUEST);
            }
        };
        FeatureToolRegistry contributions =
                new FeatureToolRegistry(tools, definition -> TaskToolRuntime.tool(definition, access));
        contributions.registerTask(new TaskToolDefinition(
                "go_to",
                "Move to a destination.",
                SchemaBuilder.object().build(),
                (companion, args) -> null,
                true,
                new ToolMeta("go_to", ToolGroup.MOVEMENT, false, "", List.of(), Cost.MEDIUM)));
        new QueueTools(access).register(contributions);
        return tools;
    }

    private static java.util.Map<String, TaskToolDefinition> taskDefinitions() {
        return java.util.Map.of(
                "go_to",
                new TaskToolDefinition(
                        "go_to",
                        "Move to a destination.",
                        SchemaBuilder.object().build(),
                        (companion, args) -> null,
                        true,
                        new ToolMeta("go_to", ToolGroup.MOVEMENT, false, "", List.of(), Cost.MEDIUM)));
    }
}
