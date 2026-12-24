package dev.friendai.agent.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.chat.FollowOrders.ResultKind;
import dev.friendai.agent.chat.FollowOrders.TargetKind;
import org.junit.jupiter.api.Test;

class FollowOrdersTest {
    private static FollowOrders.Parsed order(FollowOrders.Parsed parsed, TargetKind target, String name) {
        assertTrue(parsed.isOrder(), "expected an order, got " + parsed);
        assertEquals(target, parsed.target());
        assertEquals(name, parsed.name());
        return parsed;
    }

    @Test
    void recognizesEnglishCrewAndSingleOrders() {
        order(FollowOrders.parse("follow me"), TargetKind.OWNER, "");
        order(FollowOrders.parse("Follow the leader."), TargetKind.LEADER, "");
        order(FollowOrders.parse("please follow Ada"), TargetKind.NAMED, "Ada");
        order(FollowOrders.parse("follow the camp captain, please"), TargetKind.NAMED, "the camp captain");
        order(FollowOrders.parse("all of you follow the leader"), TargetKind.LEADER, "");
        order(FollowOrders.parse("come with me"), TargetKind.OWNER, "");
    }

    @Test
    void recognizesRussianOrders() {
        order(FollowOrders.parse("следуй за мной"), TargetKind.OWNER, "");
        order(FollowOrders.parse("идите за лидером"), TargetKind.LEADER, "");
        order(FollowOrders.parse("пожалуйста, следуй за Адой"), TargetKind.NAMED, "Адой");
        order(FollowOrders.parse("держитесь рядом со мной"), TargetKind.OWNER, "");
    }

    @Test
    void questionsQuotedNamesAndMissingTargetsClarify() {
        assertEquals(ResultKind.CLARIFY, FollowOrders.parse("follow me?").kind());
        assertEquals(ResultKind.CLARIFY, FollowOrders.parse("follow \"Ada\"").kind());
        assertEquals(ResultKind.CLARIFY, FollowOrders.parse("follow @Ada").kind());
        assertEquals(ResultKind.CLARIFY, FollowOrders.parse("follow").kind());
        assertEquals(
                ResultKind.CLARIFY, FollowOrders.parse("follow Ada, then mine").kind());
        assertTrue(FollowOrders.parse("follow Ada;").isOrder(), "a trailing semicolon is punctuation");
    }

    @Test
    void otherLinesAreNotFollowOrders() {
        assertEquals(ResultKind.NONE, FollowOrders.parse("mine ten oak logs").kind());
        assertEquals(ResultKind.NONE, FollowOrders.parse("can you follow me?").kind());
        assertEquals(ResultKind.NONE, FollowOrders.parse("иди сюда").kind());
        assertEquals(ResultKind.NONE, FollowOrders.parse("").kind());
        assertEquals(ResultKind.NONE, FollowOrders.parse(null).kind());
        assertFalse(FollowOrders.parse("hello team").isOrder());
    }
}
