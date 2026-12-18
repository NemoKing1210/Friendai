package dev.friendai.agent.chat;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class LocalOrdersTest {
    @Test
    void noChatPhraseCreatesADirectToolCallBeforeTheModel() {
        for (String text : new String[] {
            "follow me",
            "Follow me!",
            "please follow me",
            "иди за мной",
            "stay here",
            "жди здесь",
            "come here",
            "подойди ко мне",
            "stop",
            "остановись",
            "status",
            "inventory",
            "you are the leader now",
            "теперь ты главный",
            "why did you follow me?",
            "что ты делаешь?",
            "",
            "bring me diamonds",
            "he said \"stop\"",
            "не надо, стоп"
        }) {
            assertTrue(LocalOrders.parse(text).isEmpty(), text);
        }
    }
}
