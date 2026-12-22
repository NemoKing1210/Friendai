package dev.friendai.protocol.speech;

import dev.friendai.protocol.ClientRequest;
import dev.friendai.protocol.ProtocolFamily;
import java.util.List;

public sealed interface SpeechRequest extends ClientRequest permits SpeechRequest.Transcript {
    @Override
    default ProtocolFamily family() {
        return ProtocolFamily.SPEECH;
    }

    /**
     * One recognized line. The extended fields are optional and appended only when present, so a text-only request
     * keeps the original wire bytes and an older decoder sees the same primary transcript. Alternatives are bounded
     * to three and confidence is a percentage in 0..100, or -1 when the recognizer reported none.
     */
    record Transcript(String text, List<String> alternatives, int confidencePercent) implements SpeechRequest {
        public Transcript(String text) {
            this(text, List.of(), -1);
        }

        public Transcript {
            text = text == null ? "" : text;
            alternatives = alternatives == null ? List.of() : List.copyOf(alternatives);
            if (alternatives.size() > 3) throw new IllegalArgumentException("at most three alternatives are allowed");
            for (String alternative : alternatives) {
                if (alternative == null) throw new IllegalArgumentException("an alternative must not be null");
            }
            if (confidencePercent < -1 || confidencePercent > 100) {
                throw new IllegalArgumentException("confidence must be -1 or 0..100");
            }
        }

        /** Whether the extended wire fields are present after the primary text. */
        public boolean extended() {
            return !alternatives.isEmpty() || confidencePercent != -1;
        }

        @Override
        public int operationId() {
            return 1;
        }
    }
}
