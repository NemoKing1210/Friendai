package dev.friendai.foundation.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DiagnosticFingerprintTest {
    @Test
    void sameConditionsProduceTheSameDigestRegardlessOfInsertionOrder() {
        Map<String, String> first = new LinkedHashMap<>();
        first.put("mod", "0.305.0");
        first.put("limit", "60");
        Map<String, String> second = new LinkedHashMap<>();
        second.put("limit", "60");
        second.put("mod", "0.305.0");

        String a = DiagnosticFingerprint.compute(first);
        String b = DiagnosticFingerprint.compute(second);
        assertTrue(a.startsWith("sha256:"), a);
        assertEquals(a, b);
        assertEquals(DiagnosticFingerprint.canonical(first), DiagnosticFingerprint.canonical(second));
    }

    @Test
    void changedEffectiveSettingsChangeTheDigest() {
        assertNotEquals(
                DiagnosticFingerprint.compute(Map.of("limit", "60", "mod", "0.305.0")),
                DiagnosticFingerprint.compute(Map.of("limit", "120", "mod", "0.305.0")));
    }
}
