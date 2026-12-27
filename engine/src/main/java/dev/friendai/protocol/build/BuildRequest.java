package dev.friendai.protocol.build;

import dev.friendai.features.construction.catalogue.GhostPlacement;
import dev.friendai.protocol.ClientRequest;
import dev.friendai.protocol.ProtocolFamily;
import java.util.UUID;

/**
 * Typed build-catalogue and ghost-placement requests. Catalogue, start, update, confirm and cancel are bounded so a
 * peer cannot make the server transform or persist an unbounded selection; the server still revalidates owner,
 * dimension, range, world bounds and expiry before touching the world.
 */
public sealed interface BuildRequest extends ClientRequest
        permits BuildRequest.Catalogue,
                BuildRequest.GhostStart,
                BuildRequest.GhostUpdate,
                BuildRequest.GhostConfirm,
                BuildRequest.GhostCancel,
                BuildRequest.BasePreviewStart,
                BuildRequest.BasePreviewVariant,
                BuildRequest.BasePreviewConfirm,
                BuildRequest.BasePreviewCancel {
    @Override
    default ProtocolFamily family() {
        return ProtocolFamily.BUILD;
    }

    /** One bounded catalogue query; an empty query lists every supported entry. */
    record Catalogue(String query) implements BuildRequest {
        public static final int MAX_QUERY_CHARS = 64;

        public Catalogue {
            query = query == null ? "" : query.strip();
            if (query.length() > MAX_QUERY_CHARS) throw new IllegalArgumentException("query is too long");
        }

        @Override
        public int operationId() {
            return 1;
        }
    }

    /** Starts one unconfirmed ghost placement from a catalogue entry at a requested origin and quarter-turn. */
    record GhostStart(String entryId, int x, int y, int z, int turns) implements BuildRequest {
        public static final int MAX_ENTRY_ID_CHARS = 256;

        public GhostStart {
            if (entryId == null) throw new IllegalArgumentException("catalogue entry id is missing or too long");
            entryId = entryId.strip();
            if (entryId.isEmpty() || entryId.length() > MAX_ENTRY_ID_CHARS)
                throw new IllegalArgumentException("catalogue entry id is missing or too long");
            if (Math.abs(x) > GhostPlacement.OriginCheck.MAX_HORIZONTAL
                    || Math.abs(z) > GhostPlacement.OriginCheck.MAX_HORIZONTAL) {
                throw new IllegalArgumentException("origin is outside the supported world range");
            }
            if (Math.abs(y) > 1_000_000) throw new IllegalArgumentException("origin height is out of range");
            if (turns < 0 || turns > 3) throw new IllegalArgumentException("turns must be 0-3");
        }

        @Override
        public int operationId() {
            return 2;
        }
    }

    /** Nudges, raises or turns an existing owned ghost; deltas are bounded per request. */
    record GhostUpdate(UUID sessionId, int dx, int dz, int dy, int turnDelta) implements BuildRequest {
        public static final int MAX_DELTA = 16;

        public GhostUpdate {
            if (sessionId == null) throw new IllegalArgumentException("session id is required");
            if (Math.abs(dx) > MAX_DELTA || Math.abs(dz) > MAX_DELTA || Math.abs(dy) > MAX_DELTA)
                throw new IllegalArgumentException("ghost movement is out of range");
            if (Math.abs(turnDelta) > 3) throw new IllegalArgumentException("ghost turn is out of range");
        }

        @Override
        public int operationId() {
            return 3;
        }
    }

    record GhostConfirm(UUID sessionId) implements BuildRequest {
        public GhostConfirm {
            if (sessionId == null) throw new IllegalArgumentException("session id is required");
        }

        @Override
        public int operationId() {
            return 4;
        }
    }

    /** Starts an unconfirmed world outline of a saved base layout, optionally selecting one variant. */
    record BasePreviewStart(String name, int variant) implements BuildRequest {
        public BasePreviewStart {
            name = name == null ? "" : name.strip();
            if (name.length() > 64) throw new IllegalArgumentException("base name is too long");
            if (variant < 0 || variant > 15) throw new IllegalArgumentException("base variant is out of range");
        }

        @Override
        public int operationId() {
            return 6;
        }
    }

    /** Switches one active base layout preview to another viable variant before approval. */
    record BasePreviewVariant(UUID sessionId, int variant) implements BuildRequest {
        public BasePreviewVariant {
            if (sessionId == null) throw new IllegalArgumentException("session id is required");
            if (variant < 0 || variant > 15) throw new IllegalArgumentException("base variant is out of range");
        }

        @Override
        public int operationId() {
            return 7;
        }
    }

    record BasePreviewConfirm(UUID sessionId) implements BuildRequest {
        public BasePreviewConfirm {
            if (sessionId == null) throw new IllegalArgumentException("session id is required");
        }

        @Override
        public int operationId() {
            return 8;
        }
    }

    record BasePreviewCancel(UUID sessionId) implements BuildRequest {
        public BasePreviewCancel {
            if (sessionId == null) throw new IllegalArgumentException("session id is required");
        }

        @Override
        public int operationId() {
            return 9;
        }
    }

    record GhostCancel(UUID sessionId) implements BuildRequest {
        public GhostCancel {
            if (sessionId == null) throw new IllegalArgumentException("session id is required");
        }

        @Override
        public int operationId() {
            return 5;
        }
    }
}
