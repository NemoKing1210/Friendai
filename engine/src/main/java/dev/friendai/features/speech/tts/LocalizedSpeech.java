package dev.friendai.features.speech.tts;

import dev.friendai.foundation.text.UserMessage;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Function;

/**
 * Resolves one translatable speech line through a template lookup (key to the client-language format string). A
 * missing key, a blank template or a formatting error produces no line instead of reading the key or its placeholders
 * aloud.
 */
public final class LocalizedSpeech {
    private LocalizedSpeech() {}

    public static Optional<String> resolve(UserMessage message, Function<String, String> templates) {
        if (message == null || message.key() == null || message.key().isBlank() || templates == null) {
            return Optional.empty();
        }
        String key = message.key();
        String template;
        try {
            template = templates.apply(key);
        } catch (RuntimeException missing) {
            return Optional.empty();
        }
        if (template == null || template.isBlank() || template.equals(key)) {
            return Optional.empty();
        }
        String rendered;
        try {
            rendered = message.args().isEmpty()
                    ? template
                    : String.format(Locale.ROOT, template, message.args().toArray());
        } catch (RuntimeException invalid) {
            return Optional.empty();
        }
        if (rendered == null || rendered.isBlank() || rendered.equals(key)) {
            return Optional.empty();
        }
        return Optional.of(rendered);
    }
}
