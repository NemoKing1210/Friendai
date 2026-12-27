package dev.friendai.debug;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.diagnostics.DiagnosticFingerprint;
import org.junit.jupiter.api.Test;

class DiagnosticRuntimeFactsTest {
    @Test
    void effectiveRuntimeSettingsDistinguishChangedLimitsWithoutSecrets() {
        var config = dev.friendai.infrastructure.config.ServerConfig.defaults();
        config.validate();
        var before = DiagnosticRuntimeFacts.effectiveSettings(config);
        config.brain.maxToolStepsPerTurn = 4;
        config.pathing.searchBudgetPerTickMs = 25;
        var after = DiagnosticRuntimeFacts.effectiveSettings(config);

        assertTrue(before.containsKey("maxToolStepsPerTurn"));
        assertTrue(before.containsKey("provider"));
        assertTrue(before.containsKey("logLevel"));
        assertTrue(before.containsKey("initiative"));
        assertFalse(before.containsKey("autonomy"));
        assertFalse(before.keySet().stream().anyMatch(key -> key.toLowerCase().contains("key")));
        assertNotEquals(DiagnosticFingerprint.compute(before), DiagnosticFingerprint.compute(after));
    }
}
