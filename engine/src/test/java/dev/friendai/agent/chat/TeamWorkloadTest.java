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
    void miningOrdersNameTheirBlockAndOptionalQuantity() {
        TeamWorkload.Parsed stone = TeamWorkload.parse("mine stone");
        assertEquals(TeamAssignment.Workload.BLOCK_MINING, stone.workload());
        assertEquals("minecraft:stone", stone.target());
        assertEquals(0, stone.quantity());

        TeamWorkload.Parsed iron = TeamWorkload.parse("dig 8 iron ore");
        assertEquals(TeamAssignment.Workload.BLOCK_MINING, iron.workload());
        assertEquals("#minecraft:iron_ores", iron.target());
        assertEquals(8, iron.quantity());

        TeamWorkload.Parsed russian = TeamWorkload.parse("накопай 4 камня");
        assertEquals(TeamAssignment.Workload.BLOCK_MINING, russian.workload());
        assertEquals("minecraft:stone", russian.target());
        assertEquals(4, russian.quantity());

        assertEquals(
                "#minecraft:coal_ores",
                TeamWorkload.parse("добудь каменный уголь").target());
        assertEquals(TeamAssignment.Workload.BLOCK_MINING, classify("quarry dirt"));
        assertEquals(TeamAssignment.Workload.BLOCK_MINING, classify("break 3 sand"));
    }

    @Test
    void anUnrelatedOrQuestionLineIsNotADivisibleWorkload() {
        assertEquals(TeamAssignment.Workload.UNSUPPORTED, classify("come here"));
        assertEquals(TeamAssignment.Workload.UNSUPPORTED, classify("build a wooden house"));
        assertEquals(TeamAssignment.Workload.UNSUPPORTED, classify("build a stone house"));
        assertEquals(TeamAssignment.Workload.UNSUPPORTED, classify("mine"));
        assertEquals(TeamAssignment.Workload.UNSUPPORTED, classify("harvest the carrots"));
        assertEquals(TeamAssignment.Workload.UNSUPPORTED, classify("why mine stone"));
        assertEquals(TeamAssignment.Workload.UNSUPPORTED, classify("how many trees can you chop"));
        assertEquals(TeamAssignment.Workload.UNSUPPORTED, classify("сколько деревьев ты можешь срубить"));
        assertEquals(TeamAssignment.Workload.UNSUPPORTED, classify(""));
        assertEquals(TeamAssignment.Workload.UNSUPPORTED, classify(null));
    }
}
