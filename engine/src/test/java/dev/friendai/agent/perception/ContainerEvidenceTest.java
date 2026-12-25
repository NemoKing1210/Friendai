package dev.friendai.agent.perception;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ContainerEvidenceTest {
    @Test
    void observedStockInvitesAWithdrawalWhileInaccessibleStockStaysUnknown() {
        String line = ContainerEvidence.promptLine(List.of(
                new ContainerEvidence.Known(
                        ContainerEvidence.State.OBSERVED, "chest", 5, 64, 5, Map.of("minecraft:coal", 4), 2.0),
                new ContainerEvidence.Known(
                        ContainerEvidence.State.UNKNOWN, "barrel", 8, 64, 8, Map.of("minecraft:coal", 9), 4.0)));

        assertTrue(line.contains("chest at 5 64 5: observed now: minecraft:coal×4"), line);
        assertTrue(line.contains("barrel at 8 64 8: unknown, cannot inspect now"), line);
        assertFalse(
                line.contains("barrel at 8 64 8: observed now") || line.contains("barrel at 8 64 8: remembered"), line);
        assertFalse(line.contains("minecraft:coal×9"), "an inaccessible remembered count is not offered: " + line);
    }

    @Test
    void anObservedEmptyContainerSaysEmptyAndRememberedIsMarkedUnverified() {
        String line = ContainerEvidence.promptLine(List.of(
                new ContainerEvidence.Known(ContainerEvidence.State.OBSERVED, "chest", 1, 2, 3, Map.of()),
                new ContainerEvidence.Known(
                        ContainerEvidence.State.REMEMBERED, "barrel", 2, 2, 3, Map.of("minecraft:bread", 2))));
        assertTrue(line.contains("chest at 1 2 3: observed now: empty"), line);
        assertTrue(line.contains("barrel at 2 2 3: remembered, unverified: minecraft:bread×2"), line);
    }
}
