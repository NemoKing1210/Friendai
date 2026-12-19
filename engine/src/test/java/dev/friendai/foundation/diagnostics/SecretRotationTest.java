package dev.friendai.foundation.diagnostics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class SecretRotationTest {
    @Test
    void aReplacedSecretStaysDuringTheGraceWindowAndThenExpires() {
        AtomicLong clock = new AtomicLong(1_000L);
        SecretRotation rotation = new SecretRotation(clock::get);
        rotation.refresh(List.of("old-key", " "), 1_000L);
        assertEquals(List.of("old-key"), rotation.secrets());

        rotation.refresh(List.of("new-key"), 2_000L);
        List<String> both = rotation.secrets();
        assertTrue(both.contains("old-key"), "queued records may still mention the replaced key");
        assertTrue(both.contains("new-key"));
        assertFalse(both.contains(" "));

        clock.set(2_000L + SecretRotation.DEFAULT_GRACE_MILLIS + 1);
        assertEquals(List.of("new-key"), rotation.secrets());
    }

    @Test
    void aSecretThatComesBackDuringTheGraceBecomesActiveAgain() {
        SecretRotation rotation = new SecretRotation(() -> 1_000L);
        rotation.refresh(List.of("old-key"), 1_000L);
        rotation.refresh(List.of("new-key"), 1_500L);
        rotation.refresh(List.of("old-key"), 2_000L);
        assertEquals(List.of("old-key", "new-key"), rotation.secrets());
        assertEquals(2, rotation.secrets().size(), "the reactivated key is current, not pending");
    }
}
