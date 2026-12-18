package dev.friendai.execution.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.List;
import org.junit.jupiter.api.Test;

class ArgValidatorTest {
    private static final JsonObject SCHEMA = SchemaBuilder.object()
            .string("block", "Block id")
            .integer("count", "How many", 1, 64)
            .enumeration("target", "Where", "owner")
            .required("block")
            .build();

    private static final JsonObject PLAN = SchemaBuilder.object()
            .array(
                    "steps",
                    "The actions to run, in order",
                    SchemaBuilder.object()
                            .enumeration("tool", "Tool to run", "go_to", "drop_items")
                            .string("args", "JSON object with the tool's arguments")
                            .required("tool")
                            .build(),
                    1,
                    3)
            .build();

    private static final JsonObject UUIDS = SchemaBuilder.object()
            .array("ids", "UUID strings", stringSchema(), 1, 3)
            .build();

    private static JsonObject stringSchema() {
        JsonObject schema = new JsonObject();
        schema.addProperty("type", "string");
        return schema;
    }

    private static JsonObject args(String json) {
        return JsonParser.parseString(json).getAsJsonObject();
    }

    @Test
    void nestedObjectsValidateRequiredFieldsAndRejectOnlyDeclaredExtras() {
        JsonObject contract = args("""
                {"type":"object","properties":{"target":{"type":"object","additionalProperties":false,
                "properties":{"x":{"type":"integer"}},"required":["x"]}}}
                """);
        assertEquals(
                List.of("missing required argument 'target.x'", "unknown argument 'target.xx'"),
                ArgValidator.validate(contract, args("{\"target\":{\"xx\":1},\"legacy\":true}")));
        assertEquals(List.of("'target' must be an object"), ArgValidator.validate(contract, args("{\"target\":5}")));
        assertTrue(
                ArgValidator.validate(contract, args("{\"target\":{\"x\":1}}")).isEmpty());
    }

    @Test
    void oneOfRequiresExactlyOneShapeAndSupportsExplicitNull() {
        JsonObject contract = args("""
                {"type":"object","properties":{"value":{"oneOf":[{"type":"integer"},{"type":"number"}]},
                 "note":{"oneOf":[{"type":"string"},{"type":"null"}]}},"required":["note"]}
                """);
        assertEquals(
                List.of("'value' matches more than one supported shape"),
                ArgValidator.validate(contract, args("{\"value\":1,\"note\":null}")));
        JsonObject union = args("{\"type\":\"object\",\"properties\":{\"args\":{\"oneOf\":"
                + "[{\"type\":\"object\"},{\"type\":\"string\"}]}}}");
        assertTrue(ArgValidator.validate(union, args("{\"args\":{\"x\":1}}")).isEmpty());
        assertTrue(ArgValidator.validate(union, args("{\"args\":\"{}\"}")).isEmpty());
        assertEquals(
                List.of("'args' must be an object or a string"), ArgValidator.validate(union, args("{\"args\":5}")));
        assertTrue(ArgValidator.validate(contract, args("{\"value\":1.5,\"note\":null}"))
                .isEmpty());
        assertTrue(ArgValidator.validate(contract, args("{\"value\":1.5,\"note\":1}"))
                        .size()
                == 1);
    }

    @Test
    void numericArgumentsCannotOverflowToInfinityOrRoundAwayTheirFraction() {
        JsonObject contract = SchemaBuilder.object()
                .number("distance", "")
                .integer("count", "")
                .build();
        assertEquals(
                List.of("'distance' must be a finite number", "'count' must be an integer"),
                ArgValidator.validate(contract, args("{\"distance\":1e9999,\"count\":9007199254740992.5}")));
    }

    @Test
    void stringMaxLengthCountsUnicodeCodePoints() {
        JsonObject contract = SchemaBuilder.object().string("message", "M", 3).build();
        assertTrue(ArgValidator.validate(contract, args("{\"message\":\"\ud83d\ude00\ud83d\ude00\ud83d\ude00\"}"))
                .isEmpty());
        assertEquals(
                List.of("'message' is longer than 3 characters"),
                ArgValidator.validate(
                        contract, args("{\"message\":\"\ud83d\ude00\ud83d\ude00\ud83d\ude00\ud83d\ude00\"}")));
    }

    @Test
    void requiredMissing() {
        assertEquals(1, ArgValidator.validate(SCHEMA, args("{}")).size());
        assertTrue(ArgValidator.validate(SCHEMA, args("{}")).get(0).contains("block"));
    }

    @Test
    void wrongType() {
        assertEquals(1, ArgValidator.validate(SCHEMA, args("{\"block\":5}")).size());
        assertEquals(
                1,
                ArgValidator.validate(SCHEMA, args("{\"block\":\"x\",\"count\":1.5}"))
                        .size());
    }

    @Test
    void enumViolation() {
        assertEquals(
                1,
                ArgValidator.validate(SCHEMA, args("{\"block\":\"x\",\"target\":\"moon\"}"))
                        .size());
        assertTrue(ArgValidator.validate(SCHEMA, args("{\"block\":\"x\",\"target\":\"owner\"}"))
                .isEmpty());
    }

    @Test
    void minMax() {
        assertEquals(
                1,
                ArgValidator.validate(SCHEMA, args("{\"block\":\"x\",\"count\":0}"))
                        .size());
        assertEquals(
                1,
                ArgValidator.validate(SCHEMA, args("{\"block\":\"x\",\"count\":65}"))
                        .size());
        assertTrue(ArgValidator.validate(SCHEMA, args("{\"block\":\"x\",\"count\":64}"))
                .isEmpty());
    }

    @Test
    void extraFieldsAreAllowed() {
        assertTrue(ArgValidator.validate(SCHEMA, args("{\"block\":\"x\",\"unknown\":true}"))
                .isEmpty());
    }

    @Test
    void arrayMustBeArray() {
        assertEquals(List.of("'steps' must be an array"), ArgValidator.validate(PLAN, args("{\"steps\":\"x\"}")));
    }

    @Test
    void arraySizeLimits() {
        assertEquals(
                List.of("'steps' must have at least 1 items"), ArgValidator.validate(PLAN, args("{\"steps\":[]}")));
        assertEquals(
                List.of("'steps' must have at most 3 items"),
                ArgValidator.validate(
                        PLAN,
                        args(
                                "{\"steps\":[{\"tool\":\"go_to\"},{\"tool\":\"go_to\"},{\"tool\":\"go_to\"},{\"tool\":\"go_to\"}]}")));
    }

    @Test
    void nestedItemErrorsCarryPath() {
        List<String> errors = ArgValidator.validate(
                PLAN, args("{\"steps\":[{\"tool\":\"go_to\"},{\"tool\":\"fly\"},{\"args\":\"{}\"}]}"));
        assertEquals(
                List.of(
                        "'steps[1].tool' must be one of [go_to, drop_items]",
                        "missing required argument 'steps[2].tool'"),
                errors);
    }

    @Test
    void nonObjectItemRejected() {
        assertEquals(List.of("'steps[0]' must be an object"), ArgValidator.validate(PLAN, args("{\"steps\":[5]}")));
    }

    @Test
    void primitiveArrayItemsAreValidatedByTheirDeclaredSchema() {
        assertTrue(ArgValidator.validate(UUIDS, args("{\"ids\":[\"one\",\"two\"]}"))
                .isEmpty());
        assertEquals(List.of("'ids[1]' must be a string"), ArgValidator.validate(UUIDS, args("{\"ids\":[\"one\",2]}")));
    }

    @Test
    void validPlanPasses() {
        assertTrue(ArgValidator.validate(PLAN, args("{\"steps\":[{\"tool\":\"drop_items\",\"args\":\"{}\"}]}"))
                .isEmpty());
    }
}
