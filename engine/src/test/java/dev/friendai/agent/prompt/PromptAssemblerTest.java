package dev.friendai.agent.prompt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.route.TurnMode;
import dev.friendai.agent.turn.Persona;
import dev.friendai.agent.turn.TurnKind;
import dev.friendai.execution.tool.AccessLevel;
import dev.friendai.execution.tool.Caller;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PromptAssemblerTest {
    private static final TurnContext CTX = new TurnContext(
            new Persona("F", "d", "auto"),
            "p",
            new Caller(UUID.randomUUID(), "S", AccessLevel.OWNER),
            "",
            TurnKind.PLAYER,
            "",
            List.of(),
            "");

    private static PromptSection section(String id, int priority, String text) {
        return new PromptSection() {
            @Override
            public String id() {
                return id;
            }

            @Override
            public int priority() {
                return priority;
            }

            @Override
            public Optional<String> render(TurnContext ctx) {
                return text == null ? Optional.empty() : Optional.of(text);
            }
        };
    }

    @Test
    void assemblesInListOrder() {
        PromptAssembler a = new PromptAssembler(List.of(section("a", 1, "first"), section("b", 1, "second")), 0);
        assertEquals("first\nsecond", a.assemble(CTX));
    }

    @Test
    void skipsSectionsThatRenderEmpty() {
        PromptAssembler a = new PromptAssembler(
                List.of(section("a", 1, "first"), section("b", 1, null), section("c", 1, "third")), 0);
        assertEquals("first\nthird", a.assemble(CTX));
    }

    @Test
    void cutsLowestPriorityFirstWhenOverBudget() {
        PromptAssembler a = new PromptAssembler(
                List.of(
                        section("keep", 90, "important text"),
                        section("low", 10, "droppable filler"),
                        section("mid", 50, "medium text")),
                30);
        String out = a.assemble(CTX);
        assertFalse(out.contains("droppable"), out);
        assertTrue(out.contains("important text"), out);
    }

    @Test
    void neverCutSectionsSurviveAnyBudget() {
        PromptAssembler a = new PromptAssembler(
                List.of(section("core", PromptSection.NEVER_CUT, "core"), section("extra", 5, "extra")), 1);
        assertEquals("core", a.assemble(CTX));
    }

    @Test
    void aFullMemoryBlockIsCutBeforeRulesAndSpeaker() {
        UUID owner = UUID.randomUUID();
        Caller caller = new Caller(owner, "S", AccessLevel.OWNER);
        Persona persona = new Persona("F", "d", "auto");
        String base = PromptAssembler.forMode(TurnMode.CHAT, 0)
                .assemble(new TurnContext(persona, "state", caller, "", TurnKind.PLAYER, "", List.of(), ""));
        TurnContext withMemory = new TurnContext(
                persona,
                "state",
                caller,
                "Memory (ids in brackets):\n" + "- [1] NOTE: fact\n".repeat(400),
                TurnKind.PLAYER,
                "",
                List.of(),
                "");

        PromptAssembler.Assembly assembly =
                PromptAssembler.forMode(TurnMode.CHAT, base.length() + 50).assembleDetailed(withMemory);

        assertTrue(
                assembly.keptSectionIds().contains("rules"),
                assembly.keptSectionIds().toString());
        assertTrue(
                assembly.keptSectionIds().contains("speaker"),
                assembly.keptSectionIds().toString());
        assertFalse(
                assembly.keptSectionIds().contains("memory"),
                assembly.keptSectionIds().toString());
        assertTrue(assembly.text().length() <= base.length() + 50, "the budget holds");
    }

    @Test
    void unlimitedBudgetKeepsEverything() {
        PromptAssembler a = new PromptAssembler(List.of(section("a", 1, "x".repeat(5000)), section("b", 2, "y")), 0);
        assertEquals(5002, a.assemble(CTX).length());
    }

    private static PromptSection stableSection(String id, int priority, String text) {
        return new PromptSection() {
            @Override
            public String id() {
                return id;
            }

            @Override
            public int priority() {
                return priority;
            }

            @Override
            public boolean stable() {
                return true;
            }

            @Override
            public Optional<String> render(TurnContext ctx) {
                return text == null ? Optional.empty() : Optional.of(text);
            }
        };
    }

    @Test
    void stableSectionsComeFirstWhateverTheirPlaceInTheList() {
        PromptAssembler a = new PromptAssembler(
                List.of(
                        section("v1", 1, "volatile one"),
                        stableSection("s1", 1, "stable one"),
                        section("v2", 1, "volatile two"),
                        stableSection("s2", 1, "stable two")),
                0);
        PromptAssembler.Assembly assembly = a.assembleDetailed(CTX);
        assertEquals("stable one\nstable two", assembly.system().stable());
        assertEquals("volatile one\nvolatile two", assembly.system().volatileText());
        assertEquals("stable one\nstable two\nvolatile one\nvolatile two", assembly.text());
    }

    @Test
    void theCacheablePrefixSurvivesATurnThatChangesOnlyVolatileText() {
        PromptAssembler a =
                new PromptAssembler(List.of(stableSection("rules", 1, "rules"), section("state", 1, "state A")), 0);
        PromptAssembler other =
                new PromptAssembler(List.of(stableSection("rules", 1, "rules"), section("state", 1, "state B")), 0);
        assertEquals(
                a.assembleDetailed(CTX).system().stable(),
                other.assembleDetailed(CTX).system().stable());
        assertTrue(a.assembleDetailed(CTX).system().hasStablePart());
    }

    @Test
    void aSectionThatEndsInANewlineDoesNotOpenABlankLine() {
        PromptAssembler a =
                new PromptAssembler(List.of(stableSection("a", 1, "first\n"), section("b", 1, "second\n\n")), 0);
        assertEquals("first\nsecond", a.assembleDetailed(CTX).text());
    }

    @Test
    void aTurnWithNoStableSectionHasNoCacheablePrefix() {
        PromptAssembler a = new PromptAssembler(List.of(section("state", 1, "state")), 0);
        assertFalse(a.assembleDetailed(CTX).system().hasStablePart());
    }
}
