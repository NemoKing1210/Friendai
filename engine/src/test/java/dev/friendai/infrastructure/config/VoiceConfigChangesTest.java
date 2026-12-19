package dev.friendai.infrastructure.config;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class VoiceConfigChangesTest {
    @Test
    void unrelatedSettingsLeaveEveryVoiceRuntimeAlone() {
        ClientConfig.VoiceSection before = new ClientConfig().voice;
        VoiceConfigChanges.Snapshot snapshot = VoiceConfigChanges.Snapshot.of(before);
        ClientConfig after = new ClientConfig();
        after.logging.level = "detailed";
        after.social.moodMark = false;

        VoiceConfigChanges.Changes changes = VoiceConfigChanges.changes(snapshot, after.voice);

        assertFalse(changes.any());
        assertFalse(changes.recognition());
        assertFalse(changes.speech());
        assertFalse(changes.wake());
    }

    @Test
    void recognitionChangesOnlyInvalidateTheRecognizer() {
        ClientConfig before = new ClientConfig();
        before.validate();
        VoiceConfigChanges.Snapshot snapshot = VoiceConfigChanges.Snapshot.of(before.voice);
        ClientConfig after = new ClientConfig();
        after.validate();
        after.voice.stt.language = "de";

        VoiceConfigChanges.Changes changes = VoiceConfigChanges.changes(snapshot, after.voice);

        assertTrue(changes.recognition());
        assertFalse(changes.speech());
        assertFalse(changes.wake());
    }

    @Test
    void synthesisOrStreamingChangesOnlyInvalidateSpeech() {
        ClientConfig before = new ClientConfig();
        before.validate();
        VoiceConfigChanges.Snapshot snapshot = VoiceConfigChanges.Snapshot.of(before.voice);
        ClientConfig after = new ClientConfig();
        after.validate();
        after.voice.tts.volume = 0.5;

        VoiceConfigChanges.Changes tts = VoiceConfigChanges.changes(snapshot, after.voice);
        assertTrue(tts.speech());
        assertFalse(tts.recognition());
        assertFalse(tts.wake());

        ClientConfig streamed = new ClientConfig();
        streamed.validate();
        streamed.voice.streamReplies = false;
        VoiceConfigChanges.Changes stream = VoiceConfigChanges.changes(snapshot, streamed.voice);
        assertTrue(stream.speech());
        assertFalse(stream.recognition());
        assertFalse(stream.wake());
    }

    @Test
    void wakeChangesOnlyRearmTheListener() {
        ClientConfig before = new ClientConfig();
        before.validate();
        VoiceConfigChanges.Snapshot snapshot = VoiceConfigChanges.Snapshot.of(before.voice);
        ClientConfig after = new ClientConfig();
        after.validate();
        after.voice.wake.enabled = true;
        after.voice.wake.preRollSec = 4;

        VoiceConfigChanges.Changes changes = VoiceConfigChanges.changes(snapshot, after.voice);

        assertTrue(changes.wake());
        assertFalse(changes.recognition());
        assertFalse(changes.speech());
    }

    @Test
    void changedCloudCredentialsCountAsRecognitionAndSynthesisChanges() {
        ClientConfig before = new ClientConfig();
        before.validate();
        VoiceConfigChanges.Snapshot snapshot = VoiceConfigChanges.Snapshot.of(before.voice);
        ClientConfig after = new ClientConfig();
        after.validate();
        after.voice.stt.cloud.computeIfAbsent("test-stt", id -> new ClientConfig.CloudSettings()).apiKey = "secret";
        after.voice.tts.cloud.computeIfAbsent("test-tts", id -> new ClientConfig.CloudSettings()).apiKey = "secret";

        VoiceConfigChanges.Changes changes = VoiceConfigChanges.changes(snapshot, after.voice);

        assertTrue(changes.recognition());
        assertTrue(changes.speech());
        assertFalse(changes.wake());
    }

    @Test
    void aSnapshotIsNotChangedByLaterEditsToItsSource() {
        ClientConfig source = new ClientConfig();
        source.validate();
        source.voice.tts.volume = 0.5;
        VoiceConfigChanges.Snapshot snapshot = VoiceConfigChanges.Snapshot.of(source.voice);
        source.voice.tts.volume = 0.9;
        ClientConfig next = new ClientConfig();
        next.validate();
        next.voice.tts.volume = 0.5;

        assertFalse(VoiceConfigChanges.changes(snapshot, next.voice).speech());
    }
}
