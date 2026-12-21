package dev.friendai.presentation.companion;

import java.util.List;

/**
 * One player-facing note on a queue row, as a translation key plus its arguments and an English fallback. The client
 * renders {@code key} through {@code Component.translatable} and uses {@code fallback} only when the running client has
 * no translation for it (an older client, or a locale that missed the key). The fallback is also what the model reads:
 * the same English sentence the queue text has always shown.
 *
 * <p>Arguments are plain strings so they cross the wire as a bounded array and never carry formatting or a nested
 * message. A note with a blank key or a blank fallback is not a note; {@link #EMPTY} is the "nothing to say" value.
 */
public record QueueNote(String key, List<String> args, String fallback) {
    public static final QueueNote EMPTY = new QueueNote("", List.of(), "");

    public QueueNote {
        key = key == null ? "" : key;
        args = args == null ? List.of() : List.copyOf(args);
        fallback = fallback == null ? "" : fallback;
    }

    public static QueueNote of(String key, String fallback, String... args) {
        return new QueueNote(key, List.of(args), fallback);
    }

    /** Whether this note renders anything: a key or a fallback must be present. */
    public boolean present() {
        return !key.isBlank() || !fallback.isBlank();
    }

    /** The English text for the model, the log and a client without the key. */
    public String text() {
        return fallback.isBlank() ? key : fallback;
    }
}
