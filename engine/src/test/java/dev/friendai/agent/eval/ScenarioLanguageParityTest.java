package dev.friendai.agent.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Equivalent scripted requests in every language must make the same requests and reach the same actions. */
class ScenarioLanguageParityTest {
    private static final List<String> GROUPS = List.of(
            "brief_acknowledgement",
            "correction_mid_task",
            "clarifying_question",
            "negation_request",
            "quoted_request");

    private record Shape(int requests, List<String> toolsCalled, int clarifications, List<String> outcomes) {
        static Shape of(ScenarioRunner.Result result) {
            return new Shape(result.requests(), result.toolsCalled(), result.clarifications(), result.outcomes());
        }
    }

    @Test
    void equivalentMultilingualScenariosHaveTheSameShape() throws IOException {
        Map<String, List<Scenario>> families = new LinkedHashMap<>();
        for (Scenario scenario : ScenarioResources.loadAll()) {
            for (String group : GROUPS) {
                if (scenario.name().equals(group) || scenario.name().startsWith(group + "_")) {
                    families.computeIfAbsent(group, ignored -> new java.util.ArrayList<>())
                            .add(scenario);
                    break;
                }
            }
        }
        for (String group : GROUPS) {
            List<Scenario> scenarios = families.getOrDefault(group, List.of());
            assertTrue(scenarios.size() >= 2, group + " needs comparable language variants");
            Shape expected = null;
            String reference = "";
            for (Scenario scenario : scenarios) {
                ScenarioRunner.Result result = ScenarioRunner.run(scenario);
                assertTrue(result.passed(), scenario.name() + ": " + result.failures());
                Shape shape = Shape.of(result);
                if (expected == null) {
                    expected = shape;
                    reference = scenario.name();
                } else {
                    assertEquals(expected, shape, scenario.name() + " differs from " + reference);
                }
            }
        }
    }
}
