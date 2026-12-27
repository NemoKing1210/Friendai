package dev.friendai.agent.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import dev.friendai.agent.goal.Criterion;
import dev.friendai.agent.goal.Goal;
import dev.friendai.agent.goal.GoalStatus;
import dev.friendai.execution.tool.QueueParser;
import dev.friendai.execution.tool.SchemaBuilder;
import dev.friendai.foundation.diagnostics.SecretRedactor;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PlannerPromptTest {
    private static Goal goal() {
        return new Goal(
                1,
                "iron armor",
                List.of(new Criterion("full set worn", Optional.empty())),
                GoalStatus.ACTIVE,
                0,
                0,
                List.of(),
                0,
                false);
    }

    @Test
    void promptContainsGoalLessonsFailureAndToolDigest() {
        PlannerInput in = PlannerInput.promptOnly(
                goal(),
                "Position: 1 2 3",
                "- jump {}",
                "iron near the river",
                Optional.of("job #1 jump"),
                List.of("no axe"),
                "missing 3 minecraft:iron_ingot");
        String user = PlannerPrompt.user(in, text -> text);
        for (String part : List.of(
                "Goal: iron armor",
                "full set worn",
                "Position: 1 2 3",
                "iron near the river",
                "job #1 jump",
                "no axe",
                "missing 3 minecraft:iron_ingot",
                "Tools:\n- jump {}")) {
            assertTrue(user.contains(part), "missing: " + part + "\n" + user);
        }
    }

    @Test
    void emptyOptionalSectionsAreLeftOut() {
        PlannerInput in = PlannerInput.promptOnly(goal(), "w", "t", "", Optional.empty(), List.of(), "");
        String user = PlannerPrompt.user(in, text -> text);
        assertFalse(user.contains("Lessons so far"));
        assertFalse(user.contains("What just failed"));
        assertFalse(user.contains("Current queue"));
        assertFalse(user.contains("Known places"));
    }

    @Test
    void secretsAreRedactedFromEverythingTheModelSees() {
        PlannerInput in =
                PlannerInput.promptOnly(goal(), "key sk-test-123 leaked", "t", "", Optional.empty(), List.of(), "");
        String user = PlannerPrompt.user(in, SecretRedactor.of(() -> List.of("sk-test-123")));
        assertFalse(user.contains("sk-test-123"), user);
        assertTrue(user.contains("***"));
    }

    @Test
    void systemPromptDemandsJsonAndForbidsRepeatingFailures() {
        String system = PlannerPrompt.system();
        assertTrue(system.contains("one JSON object"));
        assertTrue(system.contains("do not repeat an approach that failed"));
        assertTrue(system.contains("\"type\":\"not\",\"condition\":{\"type\":\"has_item\""));
        assertTrue(system.contains("Never use a block or item id for near."));
        assertTrue(system.contains("answer with a short question for the player"), system);
        assertTrue(system.contains("Enum values are closed"));
        assertTrue(system.contains("slot is mainhand, offhand, head, chest, legs or feet"));
        assertTrue(system.contains("local or expedition"));
        assertTrue(system.contains("not a station type"));
    }

    @Test
    void theConditionVocabularyIsGeneratedFromEveryGuardType() {
        String system = PlannerPrompt.system();
        for (var field : dev.friendai.execution.queue.Guard.fieldVocabulary()) {
            if (field.type().equals("all_of")
                    || field.type().equals("any_of")
                    || field.type().equals("not")) {
                continue;
            }
            assertTrue(
                    system.contains(field.type() + " (") || system.contains(field.type() + ":"),
                    "the prompt must name every supported guard type: missing " + field.type() + "\n" + system);
        }
        for (String type : List.of("owner_online", "daytime", "weather", "station_within", "goal_met", "handed_over")) {
            assertTrue(system.contains(type), "previously undocumented guard type must appear: " + type);
        }
        assertTrue(system.length() < 16_000, "the prompt stays bounded: " + system.length());
    }

    @Test
    void systemPromptAsksForACompactJsonReply() {
        String system = PlannerPrompt.system();
        assertTrue(system.contains("Keep the JSON compact"), system);
        assertTrue(system.contains("rationale at most 15 words"), system);
        assertTrue(system.contains("expected_outcome at most 20 words"), system);
        assertTrue(system.contains("stage.objective at most 12 words"), system);
        assertTrue(system.contains("each condition or string argument at most 120 characters"), system);
        assertTrue(system.contains("Omit optional arguments and prose"), system);
        assertTrue(system.contains("Aim for the whole reply under 2000 tokens"), system);
        assertTrue(system.contains("12,000 characters or 3,200 output tokens is rejected"), system);
        assertTrue(system.contains("normally 1 to 4 actions, at most 8"), system);
    }

    @Test
    void systemPromptGuidesSelfProvisioningFromCraftableGear() {
        String system = PlannerPrompt.system();
        assertTrue(system.contains("Gear upgrades craftable from usable carried stock now"), system);
        assertTrue(system.contains("never spend protected stock or the owner's floors"), system);
    }

    @Test
    void systemPromptAsksForOneBoundedStageWithATypedResult() {
        String system = PlannerPrompt.system();
        assertTrue(system.contains("Plan one bounded stage of the objective at a time"), system);
        assertFalse(system.contains("Cover the whole objective in one plan"), "whole-objective plans are gone");
        assertTrue(system.contains("\"stage\": {\"objective\""), system);
        assertTrue(system.contains("\"done_when\""), system);
        assertTrue(system.contains("{\"blocker\": \"what is missing\"}"), system);
        assertTrue(system.contains("use a composite tool once"), system);
        assertTrue(system.contains("Do not split one materials run across steps."), system);
        assertFalse(system.contains("Keep the plan short and concrete"), "the short-plan advice is gone");
    }

    @Test
    void theCurrentStageIsShownToThePlannerWhenTheGoalHasOne() {
        dev.friendai.agent.goal.GoalStage stage = new dev.friendai.agent.goal.GoalStage(
                "carry 3 iron ingots", new dev.friendai.execution.queue.Guard.HasItem("minecraft:iron_ingot", 3));
        PlannerInput in = PlannerInput.promptOnly(
                goal().withStage(stage), "Position: 1 2 3", "- jump {}", "", Optional.empty(), List.of(), "");
        String user = PlannerPrompt.user(in, text -> text);
        assertTrue(user.contains("Current stage: carry 3 iron ingots (done when: 3 minecraft:iron_ingot)"), user);

        String noStage = PlannerPrompt.user(
                PlannerInput.promptOnly(goal(), "Position: 1 2 3", "- jump {}", "", Optional.empty(), List.of(), ""),
                text -> text);
        assertFalse(noStage.contains("Current stage:"), noStage);
    }

    @Test
    void systemPromptBatchesAcquisitionAndSpecifiesStrictOwnerShares() {
        String system = PlannerPrompt.system();

        assertTrue(system.contains("one obtain_items action"), system);
        assertTrue(system.contains("owner share plus the number the companion must retain"), system);
        assertTrue(system.contains("one give_items action per exact item"), system);
        assertTrue(system.contains("count, retain and strict=true"), system);
        assertTrue(system.contains("authenticated owner"), system);
        assertTrue(system.contains("each requested item, quantity, recipient and retained count"), system);
    }

    @Test
    void theAdvertisedNotConditionMatchesTheQueueParserContract() {
        String guarded = "[{\"when\":{\"type\":\"not\",\"condition\":"
                + "{\"type\":\"has_item\",\"item\":\"minecraft:oak_log\",\"count\":16}},"
                + "\"then\":[{\"tool\":\"go_to\",\"args\":\"{}\"}]}]";
        var parsed = QueueParser.parsePlan(
                JsonParser.parseString(guarded).getAsJsonArray(),
                Map.of("go_to", SchemaBuilder.object().build()),
                Set.of("go_to"),
                1,
                8192,
                49152);

        assertTrue(parsed.ok(), parsed.errors().toString());

        var invalid = QueueParser.parsePlan(
                JsonParser.parseString("[{\"when\":{\"not\":{\"has_item\":{\"item\":\"minecraft:oak_log\","
                                + "\"count\":16}}},\"then\":[{\"tool\":\"go_to\",\"args\":\"{}\"}]}]")
                        .getAsJsonArray(),
                Map.of("go_to", SchemaBuilder.object().build()),
                Set.of("go_to"),
                1,
                8192,
                49152);
        assertFalse(invalid.ok());
        assertTrue(
                invalid.errors().stream().anyMatch(error -> error.contains("condition type")),
                invalid.errors().toString());
    }

    @Test
    void factsEarlierTasksVerifiedAreShownButBounded() {
        List<String> verified = new java.util.ArrayList<>();
        for (int i = 1; i <= 12; i++) {
            verified.add("+1 minecraft:item" + i);
        }
        PlannerInput in = new PlannerInput(
                goal(),
                "Position: 1 2 3",
                "- jump {}",
                "",
                Optional.empty(),
                List.of(),
                "",
                java.util.Map.of(),
                java.util.Set.of(),
                verified);
        String user = PlannerPrompt.user(in, text -> text);
        assertTrue(user.contains("Already verified by earlier tasks:"), user);
        assertTrue(user.contains("- +1 minecraft:item1"), user);
        assertTrue(user.contains("- +1 minecraft:item8"), user);
        assertFalse(user.contains("minecraft:item9"), "the list stays bounded: " + user);
    }

    @Test
    void thePendingActionSurvivesInstructionAttachment() {
        PlannerInput in = new PlannerInput(
                goal(),
                "Position: 1 2 3",
                "- jump {}",
                "",
                Optional.empty(),
                List.of(),
                "",
                Map.of(),
                Set.of("jump"),
                List.of(),
                List.of(),
                0,
                9L,
                "fingerprint-9",
                "2/3");

        PlannerInput attached = in.withInstructions(
                List.of(new dev.friendai.agent.prompt.SkillPromptSection("extra", "extra text", 1)), 4096);
        String user = PlannerPrompt.user(attached, text -> text);

        assertTrue(user.contains("Pending action: 2/3"), user);
    }

    @Test
    void aPromptWithoutVerifiedFactsDoesNotClaimAny() {
        String user = PlannerPrompt.user(
                PlannerInput.promptOnly(goal(), "Position: 1 2 3", "- jump {}", "", Optional.empty(), List.of(), ""),
                text -> text);
        assertFalse(user.contains("Already verified"), user);
    }

    @Test
    void dialogueAndRememberedFactsAreShownInOrderWhenTheyExist() {
        PlannerInput in = PlannerInput.promptOnly(
                        goal(), "Position: 1 2 3", "- jump {}", "", Optional.empty(), List.of(), "")
                .withEvidence(List.of("Owner: build a tower of oak", "Companion: the first is done"), "material: oak");

        String user = PlannerPrompt.user(in, text -> text);

        assertTrue(user.contains("Dialogue so far, oldest first:"), user);
        int first = user.indexOf("- Owner: build a tower of oak");
        int second = user.indexOf("- Companion: the first is done");
        assertTrue(first >= 0 && second > first, user);
        assertTrue(user.contains("What you remember about the owner and this world:\nmaterial: oak"), user);
    }

    @Test
    void anEmptyEvidenceSetAddsNoEmptySections() {
        String user = PlannerPrompt.user(
                PlannerInput.promptOnly(goal(), "Position: 1 2 3", "- jump {}", "", Optional.empty(), List.of(), "")
                        .withEvidence(List.of(), "  "),
                text -> text);
        assertFalse(user.contains("Dialogue so far"), user);
        assertFalse(user.contains("What you remember"), user);
    }

    @Test
    void thePromptBreakdownAccountsForEverySectionAndTotal() {
        PlannerInput in = PlannerInput.promptOnly(
                goal(),
                "Position: 1 2 3",
                "- jump {}",
                "iron near the river",
                Optional.of("job #1 jump"),
                List.of("no axe"),
                "missing 3 minecraft:iron_ingot");
        var breakdown = PlannerPrompt.breakdown(in, text -> text);
        String user = PlannerPrompt.user(in, text -> text);

        assertTrue(breakdown.containsKey("goal"), breakdown.toString());
        assertTrue(breakdown.containsKey("world"), breakdown.toString());
        assertTrue(breakdown.containsKey("knowledge"), breakdown.toString());
        assertTrue(breakdown.containsKey("queue"), breakdown.toString());
        assertTrue(breakdown.containsKey("lessons"), breakdown.toString());
        assertTrue(breakdown.containsKey("failure"), breakdown.toString());
        assertTrue(breakdown.containsKey("tools"), breakdown.toString());
        assertEquals(
                user.length(),
                breakdown.values().stream().mapToInt(Integer::intValue).sum());
    }
}
