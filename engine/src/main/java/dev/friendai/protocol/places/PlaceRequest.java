package dev.friendai.protocol.places;

import dev.friendai.protocol.ClientRequest;
import dev.friendai.protocol.ProtocolFamily;

public sealed interface PlaceRequest extends ClientRequest
        permits PlaceRequest.Open,
                PlaceRequest.Close,
                PlaceRequest.Rename,
                PlaceRequest.Forget,
                PlaceRequest.RecoveryOpen,
                PlaceRequest.RecoveryClose,
                PlaceRequest.RecoveryForget {
    @Override
    default ProtocolFamily family() {
        return ProtocolFamily.PLACES;
    }

    record Open() implements PlaceRequest {
        @Override
        public int operationId() {
            return 1;
        }
    }

    record Close() implements PlaceRequest {
        @Override
        public int operationId() {
            return 2;
        }
    }

    record Rename(String oldName, String newName) implements PlaceRequest {
        @Override
        public int operationId() {
            return 3;
        }
    }

    record Forget(String name) implements PlaceRequest {
        @Override
        public int operationId() {
            return 4;
        }
    }

    /** Opens the owner-only recovery view of recent death places. */
    record RecoveryOpen() implements PlaceRequest {
        @Override
        public int operationId() {
            return 5;
        }
    }

    /** Closes the recovery view subscription. */
    record RecoveryClose() implements PlaceRequest {
        @Override
        public int operationId() {
            return 6;
        }
    }

    /** Forgets one recent death place; the index is newest-first starting at 1. */
    record RecoveryForget(int newestIndex) implements PlaceRequest {
        public RecoveryForget {
            if (newestIndex < 1) throw new IllegalArgumentException("newestIndex starts at 1");
        }

        @Override
        public int operationId() {
            return 7;
        }
    }
}
