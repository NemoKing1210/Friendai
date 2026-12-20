package dev.friendai.client.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class KeybindTransferTest {
    private static final class FakeControl implements KeybindTransfer.Control {
        final String name;
        String key;
        boolean rejectSet;

        FakeControl(String name, String key) {
            this.name = name;
            this.key = key;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public String key() {
            return key;
        }

        @Override
        public boolean accepts(String candidate) {
            return candidate != null && candidate.startsWith("key.keyboard.");
        }

        @Override
        public void setKey(String key) {
            if (rejectSet) throw new IllegalStateException("refused");
            this.key = key;
        }
    }

    private static List<KeybindTransfer.Control> controls() {
        return new ArrayList<>(List.of(
                new FakeControl("key.friendai.push_to_talk", "key.keyboard.v"),
                new FakeControl("key.friendai.stop_speaking", "key.keyboard.unknown")));
    }

    @Test
    void exportUsesThePolicyVersionAndNeverExportsSecretLikeValues() {
        List<KeybindTransfer.Control> controls = controls();
        controls.add(new FakeControl("key.friendai.secret", "sk-secret-value"));
        Map<String, Object> exported = KeybindTransfer.export(controls);

        assertEquals(2, exported.get("version"));
        Map<?, ?> binds = (Map<?, ?>) exported.get("keybinds");
        assertTrue(binds.containsKey("key.friendai.push_to_talk"));
        assertFalse(binds.containsKey("key.friendai.secret"));
        assertFalse(exported.toString().contains("sk-secret"));
    }

    @Test
    void importRoundTripsSkipsUnknownAndLeavesControlsUntouchedOnFailure() {
        List<KeybindTransfer.Control> controls = controls();
        Map<String, Object> exported = KeybindTransfer.export(controls);
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("keybinds", exported.get("keybinds"));
        Map<String, Object> changed = new LinkedHashMap<>();
        changed.put("key.friendai.stop_speaking", Map.of("key", "key.keyboard.b", "modifiers", List.of()));
        map.put("keybinds", changed);

        KeybindTransfer.Result applied = KeybindTransfer.importInto(map, controls);

        assertTrue(applied.applied());
        assertEquals("key.keyboard.b", ((FakeControl) controls.get(1)).key);
        assertEquals("key.keyboard.v", ((FakeControl) controls.get(0)).key, "an absent control keeps its binding");

        Map<String, Object> withUnknown = new LinkedHashMap<>();
        withUnknown.put(
                "keybinds",
                Map.of(
                        "unknown.control", Map.of("key", "key.keyboard.k"),
                        "key.friendai.stop_speaking", Map.of("key", "key.keyboard.c")));
        KeybindTransfer.Result skipped = KeybindTransfer.importInto(withUnknown, controls);
        assertTrue(skipped.applied());
        assertEquals(List.of("unknown.control"), skipped.skipped());
        assertEquals("key.keyboard.c", ((FakeControl) controls.get(1)).key);

        Map<String, Object> malformed = new LinkedHashMap<>();
        malformed.put("keybinds", Map.of("key.friendai.stop_speaking", Map.of("key", 42)));
        KeybindTransfer.Result bad = KeybindTransfer.importInto(malformed, controls);
        assertFalse(bad.applied());
        assertFalse(bad.error().isBlank());
        assertEquals("key.keyboard.c", ((FakeControl) controls.get(1)).key, "a malformed import changes nothing");
    }

    @Test
    void anInvalidKeyTokenOrSetterFailureRollsBackEveryControl() {
        List<KeybindTransfer.Control> controls = controls();
        Map<String, Object> invalidToken = new LinkedHashMap<>();
        invalidToken.put(
                "keybinds",
                Map.of(
                        "key.friendai.push_to_talk", Map.of("key", "key.keyboard.x"),
                        "key.friendai.stop_speaking", Map.of("key", "not-a-key-token")));

        KeybindTransfer.Result rejected = KeybindTransfer.importInto(invalidToken, controls);

        assertFalse(rejected.applied());
        assertEquals(
                "key.keyboard.v",
                ((FakeControl) controls.get(0)).key,
                "the valid entry is rolled back with the invalid one");
        assertEquals("key.keyboard.unknown", ((FakeControl) controls.get(1)).key);

        List<KeybindTransfer.Control> failing = controls();
        ((FakeControl) failing.get(1)).rejectSet = true;
        Map<String, Object> setFails = new LinkedHashMap<>();
        setFails.put(
                "keybinds",
                Map.of(
                        "key.friendai.push_to_talk", Map.of("key", "key.keyboard.x"),
                        "key.friendai.stop_speaking", Map.of("key", "key.keyboard.y")));
        KeybindTransfer.Result failed = KeybindTransfer.importInto(setFails, failing);
        assertFalse(failed.applied());
        assertEquals("key.keyboard.v", ((FakeControl) failing.get(0)).key, "the earlier control is restored");
        assertEquals("key.keyboard.unknown", ((FakeControl) failing.get(1)).key);
    }

    @Test
    void aMissingKeybindsMemberIsANoOpAndSecretLikeImportsAreRefused() {
        List<KeybindTransfer.Control> controls = controls();

        KeybindTransfer.Result missing = KeybindTransfer.importInto(new LinkedHashMap<>(), controls);
        assertTrue(missing.applied());
        assertEquals("key.keyboard.v", ((FakeControl) controls.get(0)).key);

        Map<String, Object> secret = new LinkedHashMap<>();
        secret.put("keybinds", Map.of("key.friendai.push_to_talk", Map.of("key", "sk-secret123")));
        KeybindTransfer.Result refused = KeybindTransfer.importInto(secret, controls);
        assertFalse(refused.applied());
        assertEquals("key.keyboard.v", ((FakeControl) controls.get(0)).key);
    }
}
