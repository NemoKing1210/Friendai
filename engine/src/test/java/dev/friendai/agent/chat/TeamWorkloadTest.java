package dev.friendai.agent.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.friendai.agent.coordination.TeamAssignment;
import org.junit.jupiter.api.Test;

class TeamWorkloadTest {
    private static TeamAssignment.Workload classify(String order) {
        return TeamWorkload.classify(order);
    }

    @Test
    void treeFellingOrdersAreRecognizedInBothLanguages() {
        assertEquals(TeamAssignment.Workload.TREE_FELLING, classify("gather wood"));
        assertEquals(TeamAssignment.Workload.TREE_FELLING, classify("chop some trees"));
        assertEquals(TeamAssignment.Workload.TREE_FELLING, classify("collect 8 logs"));
        assertEquals(TeamAssignment.Workload.TREE_FELLING, classify("get timber"));
        assertEquals(TeamAssignment.Workload.TREE_FELLING, classify("собери дерево"));
        assertEquals(TeamAssignment.Workload.TREE_FELLING, classify("наруби дров"));
        assertEquals(TeamAssignment.Workload.TREE_FELLING, classify("сруби деревья"));
        assertEquals(TeamAssignment.Workload.TREE_FELLING, classify("заготовь брёвна"));
    }

    @Test
    void anUnrelatedOrQuestionLineIsNotADivisibleWorkload() {
        assertEquals(TeamAssignment.Workload.UNSUPPORTED, classify("come here"));
        assertEquals(TeamAssignment.Workload.UNSUPPORTED, classify("build a wooden house"));
        assertEquals(TeamAssignment.Workload.UNSUPPORTED, classify("how many trees can you chop"));
        assertEquals(TeamAssignment.Workload.UNSUPPORTED, classify("сколько деревьев ты можешь срубить"));
        assertEquals(TeamAssignment.Workload.UNSUPPORTED, classify(""));
        assertEquals(TeamAssignment.Workload.UNSUPPORTED, classify(null));
    }
}
