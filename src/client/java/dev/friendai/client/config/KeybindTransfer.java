package dev.friendai.client.config;

import dev.friendai.features.settings.SettingsTransferPolicy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Adapts the pure keybind transfer policy to whatever registered controls the screen exposes. Validation and the
 * atomic rollback decision stay in {@link SettingsTransferPolicy}; this adapter adds key-token validation through the
 * control itself, applies the whole result or nothing, and never exports secret-like values.
 */
final class KeybindTransfer {
    /** One registered control, decoupled from Minecraft so the adapter can be unit-tested. */
    interface Control {
        String name();

        String key();

        boolean accepts(String key);

        void setKey(String key);
    }

    record Result(boolean applied, List<String> skipped, String error) {}

    private KeybindTransfer() {}

    static Map<String, Object> export(List<Control> controls) {
        List<SettingsTransferPolicy.Keybind> current = current(controls);
        return SettingsTransferPolicy.exportBinds(current, current);
    }

    /** The optional {@code keybinds} member of the export envelope. */
    static Map<String, Object> exportKeybinds(List<Control> controls) {
        Object keybinds = export(controls).get("keybinds");
        if (keybinds instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((key, value) -> copy.put(String.valueOf(key), value));
            return copy;
        }
        return Map.of();
    }

    /**
     * Applies the optional {@code keybinds} member of an imported transfer atomically. A missing member is a no-op;
     * unknown controls are skipped, malformed entries or invalid key tokens leave every control unchanged.
     */
    static Result importInto(Map<String, Object> transfer, List<Control> controls) {
        if (transfer == null || !transfer.containsKey("keybinds")) {
            return new Result(true, List.of(), "");
        }
        List<SettingsTransferPolicy.Keybind> current = current(controls);
        SettingsTransferPolicy.TransferResult result = SettingsTransferPolicy.importBinds(current, current, transfer);
        if (!result.applied()) {
            return new Result(false, List.of(), result.error());
        }
        Map<String, Control> byControl = new LinkedHashMap<>();
        for (Control control : controls) {
            byControl.put(control.name().toLowerCase(Locale.ROOT), control);
        }
        Map<String, SettingsTransferPolicy.Keybind> assignments = new LinkedHashMap<>();
        for (SettingsTransferPolicy.Keybind bind : result.appliedBinds()) {
            Control control = byControl.get(bind.control().toLowerCase(Locale.ROOT));
            if (control == null) continue;
            if (!control.accepts(bind.key())) {
                return new Result(false, List.of(), "invalid key for " + bind.control());
            }
            assignments.put(control.name(), bind);
        }
        Map<Control, String> before = new LinkedHashMap<>();
        for (Control control : controls) before.put(control, control.key());
        try {
            for (Map.Entry<String, SettingsTransferPolicy.Keybind> entry : assignments.entrySet()) {
                byControl
                        .get(entry.getKey().toLowerCase(Locale.ROOT))
                        .setKey(entry.getValue().key());
            }
        } catch (RuntimeException failure) {
            for (Map.Entry<Control, String> previous : before.entrySet()) {
                try {
                    previous.getKey().setKey(previous.getValue());
                } catch (RuntimeException ignored) {
                    // Best effort: restore every control that still accepts its old key.
                }
            }
            return new Result(false, List.of(), "keybind could not be applied");
        }
        return new Result(true, result.skipped(), "");
    }

    private static List<SettingsTransferPolicy.Keybind> current(List<Control> controls) {
        List<SettingsTransferPolicy.Keybind> binds = new ArrayList<>();
        if (controls == null) return binds;
        for (Control control : controls) {
            if (control == null) continue;
            binds.add(new SettingsTransferPolicy.Keybind(control.name(), control.key(), List.of()));
        }
        return List.copyOf(binds);
    }
}
