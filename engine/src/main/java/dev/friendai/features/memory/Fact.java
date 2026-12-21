package dev.friendai.features.memory;

import java.util.UUID;

/**
 * One remembered fact. The id is stable and never reused, so the model can refer to it in {@code forget}.
 *
 * <p>A fact records how it was established ({@link Source}): an owner statement or an explicit command is
 * {@link Source#DIRECT}, anything condensed from ordinary conversation or worked out by the companion is
 * {@link Source#INFERRED}. A direct fact is never silently overwritten by an inferred one; when a newer preference
 * contradicts an older one the older is <em>superseded</em>, kept for history but no longer active.
 *
 * <p>{@code supersededBy} is the id of the fact that replaced this one, or 0 while it is still active. A superseded
 * fact stays in the book so "you used to prefer birch, now oak" reads truthfully, but retrieval, prompts and the menu
 * treat only active facts as current.
 */
public record Fact(
        int id,
        Subject subject,
        Category category,
        String text,
        UUID authorUuid,
        String authorName,
        long createdAt,
        Source source,
        int supersededBy) {

    /** How a fact was established, in the order that decides who may supersede whom. */
    public enum Source {
        /** The owner told it, or an explicit remember command wrote it. */
        DIRECT,
        /** Condensed from ordinary conversation, or worked out by the companion. */
        INFERRED
    }

    public Fact {
        if (id < 1) throw new IllegalArgumentException("a fact needs a positive id");
        if (subject == null) throw new IllegalArgumentException("a fact needs a subject");
        if (category == null) throw new IllegalArgumentException("a fact needs a category");
        text = text == null ? "" : text;
        source = source == null ? Source.DIRECT : source;
        supersededBy = Math.max(0, supersededBy);
    }

    /** The pre-provenance shape: a direct, active fact. */
    public Fact(
            int id,
            Subject subject,
            Category category,
            String text,
            UUID authorUuid,
            String authorName,
            long createdAt) {
        this(id, subject, category, text, authorUuid, authorName, createdAt, Source.DIRECT, 0);
    }

    /** Whether this fact is still the current one: not superseded by a newer fact. */
    public boolean active() {
        return supersededBy == 0;
    }

    /** This fact marked superseded by {@code replacementId}. */
    public Fact supersededBy(int replacementId) {
        return replacementId == supersededBy
                ? this
                : new Fact(id, subject, category, text, authorUuid, authorName, createdAt, source, replacementId);
    }

    /** This fact re-sourced, keeping its id. */
    public Fact withSource(Source value) {
        return value == source
                ? this
                : new Fact(id, subject, category, text, authorUuid, authorName, createdAt, value, supersededBy);
    }
}
