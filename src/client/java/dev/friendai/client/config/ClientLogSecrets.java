package dev.friendai.client.config;

import dev.friendai.features.speech.stt.SttPresets;
import dev.friendai.features.speech.tts.TtsPresets;
import dev.friendai.foundation.diagnostics.SecretRotation;
import dev.friendai.infrastructure.config.ClientConfig;
import dev.friendai.infrastructure.config.SecretResolver;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.LongSupplier;

/**
 * The client log redactor's bounded working set of speech credentials. A configuration change resolves the current
 * stored keys through the environment and keeps a replaced key for a short grace period, so records about requests
 * still in flight with the old credential stay masked too. Expired keys are dropped on the next read.
 */
public final class ClientLogSecrets {
    /** Long enough to cover in-flight speech requests after a settings change; old keys then expire. */
    static final long GRACE_MILLIS = SecretRotation.DEFAULT_GRACE_MILLIS;

    private final Function<String, String> env;
    private final SecretRotation rotation;

    public ClientLogSecrets(Function<String, String> env, LongSupplier clock) {
        this.env = Objects.requireNonNull(env, "env");
        this.rotation = new SecretRotation(Objects.requireNonNull(clock, "clock"), GRACE_MILLIS);
    }

    public void refresh(ClientConfig config) {
        rotation.refresh(configuredKeys(config));
    }

    /** Rebuilds the current key set at {@code now}; keys no longer current become pending until the grace expires. */
    public void refresh(ClientConfig config, long now) {
        rotation.refresh(configuredKeys(config), now);
    }

    /** Current and not-yet-expired replaced secrets, read on every redaction so the writer never caches them. */
    public List<String> secrets() {
        return rotation.secrets();
    }

    private LinkedHashSet<String> configuredKeys(ClientConfig config) {
        LinkedHashSet<String> keys = new LinkedHashSet<>();
        if (config == null || config.voice == null) return keys;
        if (config.voice.stt != null && config.voice.stt.cloud != null) {
            config.voice.stt.cloud.values().forEach(cloud -> addResolved(keys, cloud == null ? null : cloud.apiKey));
        }
        if (config.voice.tts != null && config.voice.tts.cloud != null) {
            config.voice.tts.cloud.values().forEach(cloud -> addResolved(keys, cloud == null ? null : cloud.apiKey));
        }
        SttPresets.all().forEach(preset -> addResolved(keys, preset.defaultApiKey()));
        TtsPresets.all().forEach(preset -> addResolved(keys, preset.defaultApiKey()));
        return keys;
    }

    private void addResolved(LinkedHashSet<String> keys, String raw) {
        if (raw == null || raw.isBlank()) return;
        String resolved = SecretResolver.resolve(raw, env);
        if (resolved != null && !resolved.isBlank()) keys.add(resolved);
    }
}
