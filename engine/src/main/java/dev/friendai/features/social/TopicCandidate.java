package dev.friendai.features.social;

/**
 * One subject the companion may raise: the line it would say, and the stable identity used to avoid repeating it.
 *
 * <p>The identity is separate from the text because a grounded subject comes from a record that can be edited or
 * forgotten: {@code fact:7} stays the same record while its wording changes, so the ring never re-raises an edited
 * fact as if it were new. The static bank uses its own text as the identity, which keeps old text-keyed saves valid.
 */
public record TopicCandidate(String id, String text, boolean asks) {
    public TopicCandidate {
        id = id == null ? "" : id.strip();
        text = text == null ? "" : text.strip();
    }

    /** A grounded candidate asks when its text itself carries a question mark. */
    public TopicCandidate(String id, String text) {
        this(id, text, TopicBank.asks(text));
    }

    /** A candidate whose identity and asking behavior are carried by the candidate itself. */
    public static TopicCandidate ofText(String text) {
        return new TopicCandidate(text, text);
    }
}
