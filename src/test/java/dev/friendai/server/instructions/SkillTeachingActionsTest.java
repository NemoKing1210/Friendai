package dev.friendai.server.instructions;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.execution.tool.*;
import dev.friendai.features.instructions.*;
import dev.friendai.features.memory.CompanionProfile;
import dev.friendai.features.memory.CompanionProfileRepository;
import dev.friendai.features.memory.OwnerProfile;
import dev.friendai.foundation.teaching.TeachingContext;
import dev.friendai.infrastructure.config.ServerConfig;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SkillTeachingActionsTest {
    @TempDir
    Path dir;

    @Test
    void ownerProfileLanguageStillAppliesWhenInstructionSkillsAreDisabled() {
        UUID owner = UUID.randomUUID();
        var config = ServerConfig.defaults();
        config.skills.enabled = false;
        var profiles = new TestProfiles();
        profiles.save(owner, new CompanionProfile(null, null, new OwnerProfile("ru", "Alex")));
        try (var service = new SkillService(dir.resolve("skills"), () -> config, profiles, null)) {
            var ownerTurn = service.begin(
                    owner,
                    new Caller(owner, "Owner", AccessLevel.OWNER),
                    "hello",
                    dev.friendai.agent.turn.TurnKind.PLAYER,
                    "",
                    false,
                    false);
            assertEquals(
                    "ru",
                    ownerTurn
                            .persona(new dev.friendai.agent.turn.Persona("F", "Guide", "AUTO"))
                            .language());
            assertTrue(ownerTurn.sections().isEmpty());
            var guestTurn = service.begin(
                    owner,
                    new Caller(UUID.randomUUID(), "Guest", AccessLevel.GUEST),
                    "hello",
                    dev.friendai.agent.turn.TurnKind.PLAYER,
                    "",
                    false,
                    false);
            assertEquals(
                    "auto",
                    guestTurn
                            .persona(new dev.friendai.agent.turn.Persona("F", "Guide", "auto"))
                            .language());
        }
    }

    @Test
    void currentSecretsCannotBeExportedAfterConfigChangesAndLiveCapsApply() {
        UUID owner = UUID.randomUUID();
        var config = ServerConfig.defaults();
        config.skills.ownerCount = 1;
        try (var service = new SkillService(dir.resolve("skills"), () -> config, new TestProfiles(), null)) {
            var actor = new SkillActor(owner, new Caller(owner, "Owner", AccessLevel.OWNER), false);
            var created = service.actions()
                    .apply(actor, SkillAction.create(SkillDraft.simple("One", "future-private-value")));
            assertTrue(created.status().ok());
            assertFalse(service.actions()
                    .apply(actor, SkillAction.create(SkillDraft.simple("Two", "Inspect facts.")))
                    .status()
                    .ok());
            var skill = created.skill().orElseThrow();
            config.profiles.get("main").apiKey = "future-private-value";
            var export = service.actions()
                    .apply(actor, new SkillAction(SkillAction.Operation.EXPORT, skill.id(), 1, null, false, ""));
            assertFalse(export.status().ok());
            assertFalse(export.text().contains("future-private-value"));
            assertTrue(service.listed(owner).stream().noneMatch(s -> s.id().equals(skill.id())));
        }
    }

    @Test
    void teachingRequiresAnOutcomeAndCreatesPendingModelData() {
        UUID owner = UUID.randomUUID();
        var caller = new Caller(owner, "Owner", AccessLevel.OWNER);
        var config = ServerConfig.defaults();
        try (var service = new SkillService(dir.resolve("skills"), () -> config, new TestProfiles(), null)) {
            var args = JsonParser.parseString(
                            "{\"action\":\"create\",\"name\":\"Material check\",\"body\":\"Inspect materials before planning.\"}")
                    .getAsJsonObject();
            assertTrue(service.teach(owner, caller, args).error());
            service.setTeachingContextSource(
                    id -> new TeachingContext(owner, "goal:1", 1, TeachingContext.OutcomeKind.GOAL_SUCCESS));
            assertFalse(service.teach(owner, caller, args).error());
            var skill = service.store().book(owner).snapshot().getFirst();
            assertEquals(InstructionSkill.Source.MODEL, skill.source());
            assertEquals(InstructionSkill.Activation.PENDING, skill.activation());
            args.addProperty("action", "update");
            args.addProperty("id", skill.id());
            args.addProperty("expectedVersion", 1);
            assertFalse(service.teach(owner, caller, args).error());
            assertEquals(
                    InstructionSkill.Activation.PENDING,
                    service.store().book(owner).find(skill.id()).orElseThrow().activation());
            assertTrue(
                    service.teach(owner, caller, args).error(), "two successful writes consume the outcome allowance");
            service.setTeachingContextSource(id -> null);
            assertTrue(service.teach(owner, caller, args).error());
        }
    }

    @Test
    void malformedManageSkillNamesTheFieldAndLimit() {
        UUID owner = UUID.randomUUID();
        var caller = new Caller(owner, "Owner", AccessLevel.OWNER);
        var config = ServerConfig.defaults();
        try (var service = new SkillService(dir.resolve("skills"), () -> config, new TestProfiles(), null)) {
            service.setTeachingContextSource(
                    id -> new TeachingContext(owner, "goal:1", 1, TeachingContext.OutcomeKind.GOAL_SUCCESS));

            ToolResult missingAction =
                    service.teach(owner, caller, JsonParser.parseString("{}").getAsJsonObject());
            assertTrue(missingAction.error());
            assertTrue(missingAction.content().contains("action"), missingAction.content());

            ToolResult missingName = service.teach(
                    owner,
                    caller,
                    JsonParser.parseString("{\"action\":\"create\",\"body\":\"Inspect.\"}")
                            .getAsJsonObject());
            assertTrue(missingName.content().contains("name"), missingName.content());

            String hugeBody = "a".repeat(4001);
            JsonObject longBody = JsonParser.parseString(
                            "{\"action\":\"create\",\"name\":\"Check\",\"body\":\"" + hugeBody + "\"}")
                    .getAsJsonObject();
            ToolResult body = service.teach(owner, caller, longBody);
            assertTrue(body.content().contains("body"), body.content());
            assertTrue(body.content().contains("4000"), body.content());
            assertFalse(body.content().contains(hugeBody), "the refused body must not be echoed");

            ToolResult kinds = service.teach(
                    owner,
                    caller,
                    JsonParser.parseString("{\"action\":\"create\",\"name\":\"Check\",\"body\":\"Inspect.\","
                                    + "\"turnKinds\":[\"bogus\"]}")
                            .getAsJsonObject());
            assertTrue(kinds.content().contains("turnKinds"), kinds.content());

            StringBuilder triggers =
                    new StringBuilder("{\"action\":\"create\",\"name\":\"Check\",\"body\":\"Inspect.\",\"triggers\":[");
            for (int i = 0; i < 13; i++) {
                if (i > 0) triggers.append(',');
                triggers.append("\"t").append(i).append("\"");
            }
            triggers.append("]}");
            ToolResult tooMany = service.teach(
                    owner, caller, JsonParser.parseString(triggers.toString()).getAsJsonObject());
            assertTrue(tooMany.content().contains("triggers"), tooMany.content());
            assertTrue(tooMany.content().contains("12"), tooMany.content());

            ToolResult missingId = service.teach(
                    owner,
                    caller,
                    JsonParser.parseString("{\"action\":\"update\",\"name\":\"Check\",\"body\":\"Inspect.\"}")
                            .getAsJsonObject());
            assertTrue(missingId.content().contains("id"), missingId.content());

            ToolResult unknownId = service.teach(
                    owner,
                    caller,
                    JsonParser.parseString("{\"action\":\"update\",\"id\":\"model:none\",\"expectedVersion\":1,"
                                    + "\"name\":\"Check\",\"body\":\"Inspect.\"}")
                            .getAsJsonObject());
            assertTrue(unknownId.content().contains("no instruction skill"), unknownId.content());

            JsonObject create = JsonParser.parseString(
                            "{\"action\":\"create\",\"name\":\"Check\",\"body\":\"Inspect materials.\"}")
                    .getAsJsonObject();
            ToolResult created = service.teach(owner, caller, create);
            assertFalse(created.error(), created.content());
            String skillId = service.store().book(owner).snapshot().getFirst().id();
            ToolResult missingVersion = service.teach(
                    owner,
                    caller,
                    JsonParser.parseString("{\"action\":\"update\",\"id\":\"" + skillId
                                    + "\",\"name\":\"Check\",\"body\":\"Inspect again.\"}")
                            .getAsJsonObject());
            assertTrue(missingVersion.content().contains("expectedVersion"), missingVersion.content());
        }
    }

    private static final class TestProfiles implements CompanionProfileRepository {
        private final Map<UUID, CompanionProfile> profiles = new HashMap<>();
        private final Map<UUID, Long> revisions = new HashMap<>();

        @Override
        public CompanionProfile profile(UUID owner) {
            return profiles.getOrDefault(owner, CompanionProfile.EMPTY);
        }

        @Override
        public void save(UUID owner, CompanionProfile profile) {
            profiles.put(owner, profile);
            revisions.merge(owner, 1L, Long::sum);
        }

        @Override
        public long revision(UUID owner) {
            return revisions.getOrDefault(owner, 0L);
        }
    }
}
