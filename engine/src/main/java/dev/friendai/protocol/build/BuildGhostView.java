package dev.friendai.protocol.build;

import dev.friendai.features.construction.base.BasePreview;
import dev.friendai.features.construction.catalogue.GhostPreview;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * One bounded ghost placement view: the active selection (world cells with their rotated block states) or the typed
 * outcome of a confirm, cancel or refusal.
 */
public record BuildGhostView(
        Outcome outcome,
        Optional<UUID> sessionId,
        String entryId,
        String name,
        int originX,
        int originY,
        int originZ,
        int turns,
        int lift,
        String dimension,
        long expiresInMillis,
        List<Block> blocks,
        Optional<GhostPreview.ConfirmResult.Reason> refusal,
        Optional<BasePreview> basePreview) {
    public enum Outcome {
        ACTIVE,
        CONFIRMED,
        CANCELLED,
        REFUSED
    }

    /** One world cell of the ghost in its final rotated and lifted position. */
    public record Block(int x, int y, int z, String state) {
        public Block {
            Objects.requireNonNull(state, "state");
        }
    }

    public BuildGhostView {
        outcome = Objects.requireNonNull(outcome, "outcome");
        sessionId = sessionId == null ? Optional.empty() : sessionId;
        entryId = entryId == null ? "" : entryId;
        name = name == null ? "" : name;
        dimension = dimension == null ? "" : dimension;
        blocks = List.copyOf(Objects.requireNonNull(blocks, "blocks"));
        refusal = refusal == null ? Optional.empty() : refusal;
        basePreview = basePreview == null ? Optional.empty() : basePreview;
        if (expiresInMillis < 0) throw new IllegalArgumentException("expiry must not be negative");
        if (turns < 0 || turns > 3) throw new IllegalArgumentException("turns must be 0-3");
    }

    /** A view without a base layout outline; ordinary single-entry ghosts keep this shape. */
    public BuildGhostView(
            Outcome outcome,
            Optional<UUID> sessionId,
            String entryId,
            String name,
            int originX,
            int originY,
            int originZ,
            int turns,
            int lift,
            String dimension,
            long expiresInMillis,
            List<Block> blocks,
            Optional<GhostPreview.ConfirmResult.Reason> refusal) {
        this(
                outcome,
                sessionId,
                entryId,
                name,
                originX,
                originY,
                originZ,
                turns,
                lift,
                dimension,
                expiresInMillis,
                blocks,
                refusal,
                Optional.empty());
    }
}
