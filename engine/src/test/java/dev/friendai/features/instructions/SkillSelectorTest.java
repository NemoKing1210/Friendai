package dev.friendai.features.instructions;

import static org.junit.jupiter.api.Assertions.*;

import dev.friendai.agent.prompt.SkillPromptSection;
import dev.friendai.execution.tool.*;
import dev.friendai.features.memory.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class SkillSelectorTest {
    @Test
    void learnedLanguageSurvivesProfileAssemblyAndExplicitPreferenceWins() {
        var context = context(AccessLevel.OWNER, "hello");
        var session = new SkillPromptSession(List.of(), context, 24000, 2400);
        var base = new dev.friendai.agent.turn.Persona("F", "Guide", "auto", "Russian");
        assertEquals("Russian", session.persona(base).ownerLanguage());
        var explicit = new SkillContext(
                context.caller(),
                "hello",
                "",
                context.kinds(),
                false,
                CompanionDescription.EMPTY,
                new OwnerProfile("en", ""));
        var overridden = new SkillPromptSession(List.of(), explicit, 24000, 2400).persona(base);
        assertEquals("en", overridden.language());
        assertEquals("Russian", overridden.ownerLanguage());
        String guest = dev.friendai.agent.turn.PromptBuilder.system(
                base, "", context(AccessLevel.GUEST, "").caller());
        assertFalse(guest.contains("The owner usually writes in Russian"));
    }

    final UUID owner = UUID.randomUUID();

    SkillContext context(AccessLevel access, String message) {
        return new SkillContext(
                new Caller(owner, "Owner", access),
                message,
                "",
                Set.of(InstructionSkill.Kind.CHAT),
                false,
                CompanionDescription.EMPTY,
                OwnerProfile.EMPTY);
    }

    InstructionSkill skill(String id, boolean enabled, boolean always, String body) {
        return new InstructionSkill(
                id,
                id,
                "",
                body,
                enabled,
                InstructionSkill.Scope.COMPANION,
                InstructionSkill.Source.OWNER,
                owner,
                1,
                1,
                1,
                InstructionSkill.Activation.ACTIVE,
                always,
                Set.of(InstructionSkill.Kind.CHAT),
                List.of("stone"),
                List.of(),
                false);
    }

    @Test
    void disabledAndPrivateEntriesNeverReachGuestsOrExplicitRequests() {
        var s = skill("owner:one", false, true, "Do this.");
        assertTrue(SkillSelector.select(List.of(s), context(AccessLevel.OWNER, "stone"), Set.of(s.id()), 24000, 2400)
                .skills()
                .isEmpty());
        assertTrue(SkillSelector.select(
                        List.of(skill("owner:two", true, true, "Private.")),
                        context(AccessLevel.GUEST, "stone"),
                        Set.of(),
                        24000,
                        2400)
                .skills()
                .isEmpty());
    }

    @Test
    void aRussianBuildRequestSelectsSmartPlanning() {
        var builtins = BuiltinSkills.load(getClass().getClassLoader());
        var context = context(AccessLevel.OWNER, "Сделай мне и себе каменные инструменты");
        // The shipped budgets: agent.promptBudget 24,000 and skills.promptBudget 4,096.
        var selected = SkillSelector.select(builtins, context, Set.of("builtin:smart-planning"), 24000, 4096);
        assertTrue(
                selected.skills().stream().anyMatch(s -> s.id().equals("builtin:smart-planning")),
                selected.skills().stream().map(InstructionSkill::id).toList().toString());
        assertTrue(
                selected.skills().stream().anyMatch(s -> s.id().equals("builtin:social-and-privacy")),
                "planning must not evict the privacy skill: "
                        + selected.skills().stream().map(InstructionSkill::id).toList());
    }

    @Test
    void smartPlanningTeachesBatchedMaterialsAndStrictOwnerDeliveryInsideTheSkillSlice() {
        var builtins = BuiltinSkills.load(getClass().getClassLoader());
        var selected = SkillSelector.select(
                builtins,
                context(AccessLevel.OWNER, "Сделай мне каменный набор инструментов"),
                Set.of("builtin:smart-planning"),
                24000,
                4096);
        var planning = selected.skills().stream()
                .filter(s -> s.id().equals("builtin:smart-planning"))
                .findFirst()
                .orElseThrow();

        assertTrue(planning.body().contains("one obtain_items batch"), planning.body());
        assertTrue(planning.body().contains("strict=true"), planning.body());
        assertTrue(planning.body().contains("the authenticated owner"), planning.body());
        assertTrue(selected.renderedChars() <= 4096, "skill slice is " + selected.renderedChars());
    }

    @Test
    void rankingAndSmallBudgetAreDeterministic() {
        var a = skill("owner:a", true, false, "A".repeat(500));
        var z = skill("owner:z", true, true, "Small instruction.");
        var selected = SkillSelector.select(List.of(a, z), context(AccessLevel.OWNER, "ｓｔｏｎｅ"), Set.of(), 2000, 2400);
        assertEquals(
                List.of("owner:z"),
                selected.skills().stream().map(InstructionSkill::id).toList());
        assertTrue(selected.renderedChars() <= 400);
        assertEquals(
                selected,
                SkillSelector.select(List.of(z, a), context(AccessLevel.OWNER, "stone"), Set.of(), 2000, 2400));
        var explicit =
                SkillSelector.select(List.of(z, a), context(AccessLevel.OWNER, "stone"), Set.of(a.id()), 0, 2400);
        assertEquals("owner:a", explicit.skills().getFirst().id());
    }

    @Test
    void explicitToolDoesNotDuplicateBodyAcrossSteps() {
        var s = skill("owner:one", true, true, "Unique instruction.");
        var session = new SkillPromptSession(List.of(s), context(AccessLevel.OWNER, "hello"), 24000, 2400);
        session.recordAssembly(session.sections().stream()
                .map(dev.friendai.agent.prompt.PromptSection::id)
                .toList());
        assertFalse(session.request(s.id()).error());
        assertFalse(session.request(s.id()).content().contains("Unique instruction."));
        assertEquals(1, session.sections().size());
    }

    @Test
    void explicitSkillDisplacesAutomaticSelectionAndCutSkillIsNotCalledActive() {
        var automatic = skill("owner:a", true, true, "A".repeat(100));
        var explicit = new InstructionSkill(
                "owner:z",
                "Other",
                "",
                "EXPLICIT_SENTINEL",
                true,
                automatic.scope(),
                automatic.source(),
                owner,
                1,
                1,
                1,
                automatic.activation(),
                false,
                Set.of(InstructionSkill.Kind.COMBAT),
                List.of(),
                List.of(),
                false);
        var session = new SkillPromptSession(List.of(automatic, explicit), context(AccessLevel.OWNER, "hello"), 0, 250);
        session.recordAssembly(session.sections().stream()
                .map(dev.friendai.agent.prompt.PromptSection::id)
                .toList());
        var result = session.request(explicit.id());
        assertFalse(result.error());
        assertTrue(result.content().contains("EXPLICIT_SENTINEL"));
        assertTrue(
                session.sections().isEmpty(), "the explicit result consumes the slice and evicts the automatic entry");
        var cut = new SkillPromptSession(List.of(automatic), context(AccessLevel.OWNER, "hello"), 0, 250);
        cut.recordAssembly(List.of());
        assertTrue(
                cut.request(automatic.id()).content().contains("A".repeat(100)),
                "a preselected but cut entry must still be deliverable");
    }

    @Test
    void mandatorySectionsWinAndReportFinalCuts() {
        var mandatory = new SkillPromptSection("mandatory", "M".repeat(300), Integer.MAX_VALUE);
        var instruction = new SkillPromptSection("skill:one", "Advice", 30);
        var ctx = new dev.friendai.agent.prompt.TurnContext(
                new dev.friendai.agent.turn.Persona("A", "B", "auto"),
                "",
                context(AccessLevel.OWNER, "").caller(),
                "",
                dev.friendai.agent.turn.TurnKind.PLAYER,
                "",
                List.of(),
                "",
                "",
                "",
                List.of(instruction));
        var fits = new dev.friendai.agent.prompt.PromptAssembler(List.of(mandatory), 302).assembleDetailed(ctx);
        assertEquals(List.of("mandatory"), fits.keptSectionIds());
        assertFalse(fits.mandatoryOverrun());
        var over = new dev.friendai.agent.prompt.PromptAssembler(List.of(mandatory), 200).assembleDetailed(ctx);
        assertTrue(over.mandatoryOverrun());
        assertEquals("M".repeat(300), over.text());
    }

    SkillContext context(AccessLevel access, String message, Set<InstructionSkill.Kind> kinds) {
        return new SkillContext(
                new Caller(owner, "Owner", access),
                message,
                "",
                kinds,
                false,
                CompanionDescription.EMPTY,
                OwnerProfile.EMPTY);
    }

    @Test
    void wordsNeverSelectAProcedureButAnExplicitIdOrDeclaredKindDoes() {
        var all = BuiltinSkills.load(getClass().getClassLoader());
        var phrase = SkillSelector.select(
                all,
                context(AccessLevel.OWNER, "that failed again, mine_block on that ore and keep this privacy", Set.of()),
                Set.of(),
                24000,
                4096);
        assertTrue(
                phrase.skills().stream()
                        .noneMatch(s -> s.source() == InstructionSkill.Source.BUILTIN
                                && !s.id().equals("builtin:verification")),
                "trigger words must not select guidance: " + ids(phrase));
        var explicit = SkillSelector.select(
                all, context(AccessLevel.OWNER, "hello", Set.of()), Set.of("builtin:mining-and-drops"), 24000, 4096);
        assertTrue(
                ids(explicit).contains("builtin:mining-and-drops"),
                ids(explicit).toString());
        var combat = SkillSelector.select(
                all, context(AccessLevel.OWNER, "hello", Set.of(InstructionSkill.Kind.COMBAT)), Set.of(), 24000, 4096);
        assertTrue(ids(combat).contains("builtin:combat-tactics"), ids(combat).toString());
    }

    @Test
    void aGuestSeesOnlyThePublicProcedures() {
        var all = BuiltinSkills.load(getClass().getClassLoader());
        var selected = SkillSelector.select(
                all,
                context(AccessLevel.GUEST, "keep my privacy", Set.of(InstructionSkill.Kind.CHAT)),
                Set.of(),
                24000,
                4096);
        assertEquals(
                Set.of("builtin:verification", "builtin:social-and-privacy"),
                new HashSet<>(ids(selected)),
                "a guest gets the public set only");
    }

    @Test
    void theWholeCatalogueFitsEveryTurnKindInsideTheShippedSlice() {
        var all = BuiltinSkills.load(getClass().getClassLoader());
        record Case(
                String name,
                Set<InstructionSkill.Kind> kinds,
                String message,
                Set<String> explicit,
                Set<String> expected) {}
        var cases = List.of(
                new Case(
                        "planning",
                        Set.of(InstructionSkill.Kind.PLANNING),
                        "",
                        Set.of(),
                        Set.of("builtin:smart-planning")),
                new Case(
                        "free time",
                        Set.of(InstructionSkill.Kind.FREE_TIME, InstructionSkill.Kind.PLANNING),
                        "",
                        Set.of(),
                        Set.of("builtin:free-time")),
                new Case("chat", Set.of(InstructionSkill.Kind.CHAT), "", Set.of(), Set.of("builtin:memory-discipline")),
                new Case(
                        "combat",
                        Set.of(InstructionSkill.Kind.COMBAT),
                        "",
                        Set.of(),
                        Set.of("builtin:survival", "builtin:combat-tactics")),
                new Case(
                        "outcome",
                        Set.of(InstructionSkill.Kind.EVENT),
                        "completed work outcome: SHIFT_FAILURE: no plan. If a reusable procedure was learned,"
                                + " manage_skill may save it.",
                        Set.of("builtin:skill-authoring"),
                        Set.of("builtin:skill-authoring", "builtin:memory-discipline")));
        for (var turn : cases) {
            var selected = SkillSelector.select(
                    all, context(AccessLevel.OWNER, turn.message(), turn.kinds()), turn.explicit(), 24000, 4096);
            var selectedIds = ids(selected);
            assertTrue(
                    selectedIds.contains("builtin:verification"), turn.name() + " lost verification: " + selectedIds);
            assertTrue(
                    selectedIds.containsAll(turn.expected()),
                    turn.name() + " misses " + turn.expected() + " in " + selectedIds);
            assertTrue(selected.renderedChars() <= 4096, turn.name() + " chars " + selected.renderedChars());
            var tight = SkillSelector.select(
                    all, context(AccessLevel.OWNER, turn.message(), turn.kinds()), turn.explicit(), 24000, 2400);
            assertTrue(tight.renderedChars() <= 2400, turn.name() + " tight chars " + tight.renderedChars());
            assertTrue(
                    tight.skills().stream().anyMatch(s -> s.id().equals("builtin:verification")),
                    turn.name() + " cut verification under the smaller slice");
        }
        var explicit = SkillSelector.select(
                all, context(AccessLevel.OWNER, "", Set.of()), Set.of("builtin:exploration"), 24000, 4096);
        assertTrue(explicit.skills().stream().anyMatch(s -> s.id().equals("builtin:exploration")));
    }

    @Test
    void aRecoveryFailureLineSelectsItsProcedureAndOrdinaryChatDoesNot() {
        var all = BuiltinSkills.load(getClass().getClassLoader());
        var recovery = SkillSelector.select(
                all,
                context(
                        AccessLevel.OWNER,
                        "[event] plan #2 needs a decision at job #2 (obtain_item): stuck at mine 1 spruce_log",
                        Set.of(InstructionSkill.Kind.EVENT)),
                Set.of("builtin:planning-recovery"),
                24000,
                2400);
        var recoveryIds = ids(recovery);
        assertTrue(
                recoveryIds.contains("builtin:planning-recovery"),
                "a recovery turn misses its procedure: " + recoveryIds);
        assertTrue(recoveryIds.contains("builtin:verification"), "a recovery turn lost verification: " + recoveryIds);
        assertTrue(recovery.renderedChars() <= 2400, "recovery slice " + recovery.renderedChars());

        var chat = SkillSelector.select(
                all, context(AccessLevel.OWNER, "hello", Set.of(InstructionSkill.Kind.CHAT)), Set.of(), 24000, 2400);
        assertFalse(
                ids(chat).contains("builtin:planning-recovery"),
                "an ordinary chat turn took the recovery advice: " + ids(chat));
    }

    @Test
    void aBlockedPlanningStageWithOnlyFailureWordsStillSelectsRecoveryAndStatesTheStageRule() {
        var builtins = BuiltinSkills.load(getClass().getClassLoader());
        var selected = SkillSelector.select(
                builtins,
                context(
                        AccessLevel.OWNER,
                        "reach the portal\nstage: light the portal\nproblem: failed: the flint and steel is missing",
                        Set.of(InstructionSkill.Kind.PLANNING)),
                Set.of("builtin:planning-recovery"),
                24000,
                4096);
        var planningIds = ids(selected);
        assertTrue(
                planningIds.contains("builtin:planning-recovery"),
                "a failure word only in the failure line must still select recovery: " + planningIds);
        var smart = selected.skills().stream()
                .filter(skill -> skill.id().equals("builtin:smart-planning"))
                .findFirst()
                .orElseThrow();
        assertTrue(smart.body().contains("recheck the world"), smart.body());
        assertTrue(smart.body().contains("inventing a result"), smart.body());
    }

    @Test
    void anOwnerProcedureOutranksABuiltinInTheSameTier() {
        var snapshot = new ArrayList<>(BuiltinSkills.load(getClass().getClassLoader()));
        snapshot.add(new InstructionSkill(
                "owner:mine",
                "Mine",
                "",
                "OWNER_SENTINEL",
                true,
                InstructionSkill.Scope.COMPANION,
                InstructionSkill.Source.OWNER,
                owner,
                1,
                1,
                1,
                InstructionSkill.Activation.ACTIVE,
                false,
                Set.of(InstructionSkill.Kind.CHAT),
                List.of(),
                List.of(),
                false));
        var selected = SkillSelector.select(
                snapshot,
                context(AccessLevel.OWNER, "hello", Set.of(InstructionSkill.Kind.CHAT)),
                Set.of(),
                24000,
                2400);
        assertTrue(
                ids(selected).contains("owner:mine"),
                "a grown catalogue must not starve an owner procedure: " + ids(selected));
        assertTrue(selected.renderedChars() <= 2400);
    }

    private static List<String> ids(SkillSelection selection) {
        return selection.skills().stream().map(InstructionSkill::id).toList();
    }
}
