package dev.friendai.client.voice;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import dev.friendai.features.speech.VoiceOutbox;
import dev.friendai.foundation.session.ClientSessionId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class VoiceSubmissionTest {
    @AfterEach
    void cleanUp() {
        VoiceSubmission.reset();
        VoiceState.set(VoiceState.Kind.IDLE, null);
    }

    @Test
    void aFullOutboxShowsTheRefusalEvenWhileRecording() {
        ClientSessionId session = ClientSessionId.create();
        for (int i = 0; i < VoiceOutbox.MAX_PENDING; i++) {
            assertNotNull(VoiceSubmission.reserve(session, VoiceSubmission.Origin.PUSH_TO_TALK));
        }
        VoiceState.set(VoiceState.Kind.RECORDING, null);

        assertNull(VoiceSubmission.reserve(session, VoiceSubmission.Origin.PUSH_TO_TALK));

        assertEquals(VoiceState.Kind.ERROR, VoiceState.current().kind());
        assertNotNull(VoiceState.current().message());
        assertEquals(
                "friendai.voice.error.queue_full",
                VoiceState.current().message().key());
    }
}
