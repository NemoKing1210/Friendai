package dev.friendai.features.settings;

import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Pure settings-transfer and first-run policy: Quick Start steps reference only verified provider links/state, keybind
 * transfer validates optional non-secret control entries atomically with rollback and skips unknown controls, provider
 * API keys are never exported, and changing a base URL while a non-blank key exists requires confirmation naming the
 * new host without printing the key.
 */
public final class SettingsTransferPolicy {
    public static final int TRANSFER_VERSION = 2;
    public static final String QUICK_START_KEY = "friendai.settings.quick_start";

    public record Keybind(String control, String key, List<String> modifiers) {
        public Keybind {
            control = control == null ? "" : control.strip();
            key = key == null ? "" : key.strip();
            modifiers = modifiers == null ? List.of() : List.copyOf(modifiers);
        }
    }

    public record TransferResult(boolean applied, List<Keybind> appliedBinds, List<String> skipped, String error) {}

    public record QuickStartStep(String titleKey, String bodyKey, String link, boolean optional) {}

    public record HostChangeConfirmation(String newHost, boolean requiresConfirmation, String message) {}

    private SettingsTransferPolicy() {}

    /** Compact first-run steps; links are the stable provider/local docs pages, and voice is optional. */
    public static List<QuickStartStep> quickStart(boolean keyPresent, String activeProvider) {
        List<QuickStartStep> steps = new ArrayList<>();
        steps.add(new QuickStartStep(
                "friendai.settings.quick_start.provider",
                keyPresent
                        ? "friendai.settings.quick_start.provider.ready"
                        : "friendai.settings.quick_start.provider.need",
                "https://platform.openai.com/api-keys",
                false));
        steps.add(new QuickStartStep(
                "friendai.settings.quick_start.openrouter",
                "friendai.settings.quick_start.openrouter.body",
                "https://openrouter.ai/keys",
                true));
        steps.add(new QuickStartStep(
                "friendai.settings.quick_start.local",
                "friendai.settings.quick_start.local.body",
                "https://ollama.com/download",
                true));
        steps.add(new QuickStartStep(
                "friendai.settings.quick_start.voice", "friendai.settings.quick_start.voice.body", "", true));
        return List.copyOf(steps);
    }

    /** Exports only optional validated keybind entries alongside non-secret settings; keys are never accepted here. */
    public static Map<String, Object> exportBinds(List<Keybind> registered, List<Keybind> current) {
        Map<String, Object> byControl = new LinkedHashMap<>();
        Set<String> known = new HashSet<>();
        if (registered != null) {
            for (Keybind bind : registered) known.add(bind.control().toLowerCase(Locale.ROOT));
        }
        for (Keybind bind : current == null ? List.<Keybind>of() : current) {
            // Secret values (API keys/tokens) never enter the keybind export.
            if (bind.key().length() > 64 || bind.key().toLowerCase(Locale.ROOT).contains("sk-")) continue;
            if (registered != null && !known.contains(bind.control().toLowerCase(Locale.ROOT))) continue;
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("key", bind.key());
            fields.put("modifiers", bind.modifiers());
            byControl.put(bind.control(), fields);
        }
        Map<String, Object> object = new LinkedHashMap<>();
        object.put("version", TRANSFER_VERSION);
        object.put("keybinds", Map.copyOf(byControl));
        return object;
    }

    /**
     * Applies imported keybinds atomically: every entry must match a registered control, have a valid key token and
     * unique control; unknown controls are skipped, a malformed entry aborts the whole import and restores the old
     * bindings. A missing {@code keybinds} entry is treated as an empty valid import; a non-object value is refused.
     */
    public static TransferResult importBinds(
            List<Keybind> registered, List<Keybind> current, Map<String, Object> imported) {
        List<Keybind> before = current == null ? List.of() : List.copyOf(current);
        Set<String> known = new HashSet<>();
        for (Keybind bind : registered == null ? List.<Keybind>of() : registered) {
            known.add(bind.control().toLowerCase(Locale.ROOT));
        }
        if (imported == null || !imported.containsKey("keybinds")) {
            return new TransferResult(true, before, List.of(), "");
        }
        Object raw = imported.get("keybinds");
        if (!(raw instanceof Map<?, ?> map)) {
            return new TransferResult(false, before, List.of(), "keybinds must be an object");
        }
        Map<String, Keybind> next = new LinkedHashMap<>();
        for (Keybind bind : before) next.put(bind.control(), bind);
        List<String> skipped = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            String control = String.valueOf(entry.getKey()).strip();
            String lower = control.toLowerCase(Locale.ROOT);
            if (!known.contains(lower)) {
                skipped.add(control);
                continue;
            }
            if (!seen.add(lower)) {
                return new TransferResult(false, before, List.of(), "duplicate keybind: " + control);
            }
            if (!(entry.getValue() instanceof Map<?, ?> fields)) {
                return new TransferResult(false, before, List.of(), "malformed keybind: " + control);
            }
            Object keyValue = fields.get("key");
            Object modifiersValue = fields.get("modifiers");
            if (!(keyValue instanceof String key) || !validKey(key) || !validModifiers(modifiersValue)) {
                return new TransferResult(false, before, List.of(), "malformed keybind: " + control);
            }
            List<String> modifiers = modifiersValue instanceof List<?> list
                    ? list.stream().map(String::valueOf).toList()
                    : List.of();
            next.put(control, new Keybind(control, key, modifiers));
        }
        List<Keybind> applied = new ArrayList<>(next.values());
        return new TransferResult(true, List.copyOf(applied), List.copyOf(skipped), "");
    }

    private static boolean validKey(String key) {
        if (key == null || key.isBlank() || key.length() > 64) return false;
        return !key.toLowerCase(Locale.ROOT).contains("sk-");
    }

    private static boolean validModifiers(Object raw) {
        if (raw == null) return true;
        if (!(raw instanceof List<?> list) || list.size() > 4) return false;
        Set<String> allowed = Set.of("shift", "control", "alt", "super");
        for (Object item : list) {
            if (!(item instanceof String text) || !allowed.contains(text.toLowerCase(Locale.ROOT))) return false;
        }
        return true;
    }

    /** Compares base URLs for a profile with a stored key; a host change asks for confirmation naming the new host. */
    public static HybridConfirmation baseUrlChange(String oldUrl, String newUrl, boolean hasStoredKey) {
        if (!hasStoredKey) return HybridConfirmation.none();
        String oldHost = host(oldUrl);
        String newHost = host(newUrl);
        if (oldHost.equals(newHost)) return HybridConfirmation.none();
        String safeNewHost = newHost.isEmpty() ? "(empty)" : newHost;
        return new HybridConfirmation(
                true,
                safeNewHost,
                "The stored API key will be sent to the new host " + safeNewHost + " when this profile is used.");
    }

    public record HybridConfirmation(boolean requiresConfirmation, String newHost, String message) {
        static HybridConfirmation none() {
            return new HybridConfirmation(false, "", "");
        }
    }

    private static String host(String url) {
        if (url == null || url.isBlank()) return "";
        try {
            String host = URI.create(url.strip()).getHost();
            return host == null ? "" : host.toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException invalid) {
            return "";
        }
    }

    /** Base-URL confirmation helper available by name used by settings screen tests. */
    public static HostChangeConfirmation confirmBaseUrlChange(String oldUrl, String newUrl, boolean hasStoredKey) {
        HybridConfirmation change = baseUrlChange(oldUrl, newUrl, hasStoredKey);
        return new HostChangeConfirmation(change.newHost(), change.requiresConfirmation(), change.message());
    }
}
