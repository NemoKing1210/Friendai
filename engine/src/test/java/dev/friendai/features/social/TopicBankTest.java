package dev.friendai.features.social;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TopicBankTest {
    @Test
    void everyIntentIsStructuredBoundedAndUnique() {
        List<TopicBank.Intent> intents = TopicBank.intents();
        assertEquals(TopicBank.MAX_OPENERS, intents.size());
        Set<String> ids = new HashSet<>();
        Set<String> prompts = new HashSet<>();
        for (TopicBank.Intent intent : intents) {
            assertTrue(intent.id().startsWith("bank:"), intent.id());
            assertTrue(ids.add(intent.id()), "duplicate id " + intent.id());
            assertTrue(prompts.add(intent.prompt()), "duplicate prompt " + intent.prompt());
            assertFalse(intent.prompt().isBlank());
            assertTrue(intent.prompt().length() <= TopicBank.MAX_LENGTH, intent.prompt());
            assertTrue(intent.prompt().startsWith("ask the owner"), "a bank intent is a question subject: " + intent);
        }
    }

    @Test
    void intentDescriptorsPassTheEnglishBannedFilter() {
        for (TopicBank.Intent intent : TopicBank.intents()) {
            assertFalse(BannedTopics.banned(intent.prompt(), "en"), "banned descriptor: " + intent.prompt());
        }
    }

    @Test
    void askingIsRecognisedInBothQuestionMarksForGroundedText() {
        assertTrue(TopicBank.asks("What did you get up to while I was away?"));
        assertTrue(TopicBank.asks("我不在的时候，你在忙什么？"));
        assertFalse(TopicBank.asks("The light is good today."));
        assertFalse(TopicBank.asks(null));
    }

    /** The shape the owner reported: a past event or an unseen state stated as fact. */
    private static final List<String> INVENTED_MEMORY_SHAPES = List.of(
            "we dug",
            "we built",
            "i remember",
            "i keep thinking about",
            "taller than i",
            "вспоминаю",
            "копали",
            "выше, чем",
            "erinnere",
            "gegraben",
            "als ich dachte",
            "repense",
            "creusé",
            "plus grands que je",
            "sigo pensando",
            "cavamos",
            "más altos de lo",
            "ainda penso",
            "escavamos",
            "maiores do que",
            "згадую",
            "вищі, ніж",
            "想起",
            "挖过",
            "还要高");

    @Test
    void everyIntentStatesNoUnobservedMemory() {
        for (TopicBank.Intent intent : TopicBank.intents()) {
            String lower = intent.prompt().toLowerCase(Locale.ROOT);
            for (String shape : INVENTED_MEMORY_SHAPES) {
                assertFalse(lower.contains(shape), "intent states an unobserved memory: " + intent.prompt());
            }
        }
    }
}
