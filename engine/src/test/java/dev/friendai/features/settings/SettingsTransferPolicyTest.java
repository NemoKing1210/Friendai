package dev.friendai.features.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SettingsTransferPolicyTest {
    private static final List<SettingsTransferPolicy.Keybind> REGISTERED = List.of(
            new SettingsTransferPolicy.Keybind("voice.push_to_talk", "V", List.of()),
            new SettingsTransferPolicy.Keybind("ui.outline", "O", List.of("shift")));

    @Test
    void quickStartShowsVerifiedStepsAndOptionalVoice() {
        var steps = SettingsTransferPolicy.quickStart(false, "openai");
        assertEquals(4, steps.size());
        assertTrue(steps.stream().anyMatch(s -> s.link().contains("openai.com/api-keys")));
        assertTrue(steps.stream().anyMatch(s -> s.link().contains("openrouter.ai")));
        assertTrue(steps.stream().anyMatch(s -> s.link().contains("ollama.com")));
        assertTrue(steps.stream()
                        .filter(SettingsTransferPolicy.QuickStartStep::optional)
                        .count()
                >= 3);
        assertEquals(
                "friendai.settings.quick_start.provider.need", steps.getFirst().bodyKey());
        assertEquals(
                "friendai.settings.quick_start.provider.ready",
                SettingsTransferPolicy.quickStart(true, "openai").getFirst().bodyKey());
    }

    @Test
    void keybindTransferRoundTripsSkipsUnknownAndRollsBackMalformed() {
        var exported = SettingsTransferPolicy.exportBinds(REGISTERED, REGISTERED);
        assertEquals(SettingsTransferPolicy.TRANSFER_VERSION, exported.get("version"));
        assertTrue(exported.containsKey("keybinds"));
        assertTrue(!exported.toString().contains("apiKey"));
        var roundTrip = SettingsTransferPolicy.importBinds(REGISTERED, List.of(), exported);
        assertTrue(roundTrip.applied());
        assertEquals(2, roundTrip.appliedBinds().size());

        var withUnknown = SettingsTransferPolicy.importBinds(
                REGISTERED,
                List.of(REGISTERED.getFirst()),
                Map.of(
                        "keybinds",
                        Map.of(
                                "unknown.control", Map.of("key", "K"),
                                "ui.outline", Map.of("key", "B", "modifiers", List.of("alt")))));
        assertTrue(withUnknown.applied());
        assertEquals(2, withUnknown.appliedBinds().size());
        assertEquals(List.of("unknown.control"), withUnknown.skipped());

        var secret = SettingsTransferPolicy.exportBinds(
                REGISTERED,
                List.of(new SettingsTransferPolicy.Keybind("voice.push_to_talk", "sk-secret123", List.of())));
        assertTrue(((Map<?, ?>) secret.get("keybinds")).isEmpty(), "secret-like values never export");
        var malformed = SettingsTransferPolicy.importBinds(
                REGISTERED,
                REGISTERED,
                Map.of(
                        "keybinds",
                        Map.of(
                                "voice.push_to_talk", Map.of("key", "V"),
                                "ui.outline", Map.of("key", 42))));
        assertFalse(malformed.applied());
        assertEquals(REGISTERED, malformed.appliedBinds(), "rolls back to old bindings");
        assertFalse(malformed.error().isBlank());
        var badMod = SettingsTransferPolicy.importBinds(
                REGISTERED,
                REGISTERED,
                Map.of("keybinds", Map.of("ui.outline", Map.of("key", "O", "modifiers", List.of("hyper")))));
        assertFalse(badMod.applied());
        assertFalse(SettingsTransferPolicy.importBinds(REGISTERED, REGISTERED, Map.of("keybinds", "bad"))
                .applied());
    }

    @Test
    void baseUrlChangeRequiresConfirmationOnlyWhenHostChangesWithStoredKey() {
        var same = SettingsTransferPolicy.confirmBaseUrlChange(
                "https://api.openai.com/v1", "https://api.openai.com/v2", true);
        assertFalse(same.requiresConfirmation());
        var changed = SettingsTransferPolicy.confirmBaseUrlChange(
                "https://api.openai.com/v1", "https://evil.example.com/v1", true);
        assertTrue(changed.requiresConfirmation());
        assertEquals("evil.example.com", changed.newHost());
        assertTrue(changed.message().contains("evil.example.com"));
        assertFalse(changed.message().contains("secret"));
        assertFalse(SettingsTransferPolicy.confirmBaseUrlChange(
                        "https://api.openai.com/v1", "https://evil.example.com/v1", false)
                .requiresConfirmation());
        var empty = SettingsTransferPolicy.confirmBaseUrlChange("https://api.openai.com/v1", "", true);
        assertTrue(empty.requiresConfirmation());
        assertEquals("(empty)", empty.newHost());
    }
}
