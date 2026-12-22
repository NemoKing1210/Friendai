package dev.friendai.protocol;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.friendai.protocol.debug.DebugRequest;
import dev.friendai.protocol.speech.SpeechRequest;
import org.junit.jupiter.api.Test;

final class DebugSpeechRequestCodecTest {
    @Test
    void encodesDebugToggleAsCanonicalBooleanAndExplicitOperation() {
        byte[] encoded = ClientRequestCodec.encode(4, new DebugRequest.MovementStreamSet(false));

        assertArrayEquals(new byte[] {1, 6, 2, 0, 0, 0, 0, 0, 0, 0, 4, 0, 0, 0, 1, 0}, encoded);
        assertEquals(
                new DebugRequest.MovementStreamSet(false),
                ((DecodedClientRequest) ((DecodeResult.Valid<?>) ClientRequestCodec.decode(encoded)).value())
                        .request());
    }

    @Test
    void encodesActionToggleAsCanonicalBooleanAndDistinctOperation() {
        byte[] encoded = ClientRequestCodec.encode(5, new DebugRequest.ActionStreamSet(true));

        assertArrayEquals(new byte[] {1, 6, 3, 0, 0, 0, 0, 0, 0, 0, 5, 0, 0, 0, 1, 1}, encoded);
        assertEquals(
                new DebugRequest.ActionStreamSet(true),
                ((DecodedClientRequest) ((DecodeResult.Valid<?>) ClientRequestCodec.decode(encoded)).value())
                        .request());
    }

    @Test
    void boundsTranscriptByUtf8BytesAndRejectsNoncanonicalDebugBoolean() {
        SpeechRequest.Transcript max = new SpeechRequest.Transcript("é".repeat(250));
        byte[] encoded = ClientRequestCodec.encode(1, max);

        assertEquals(
                max,
                ((DecodedClientRequest) ((DecodeResult.Valid<?>) ClientRequestCodec.decode(encoded)).value())
                        .request());
        assertThrows(
                IllegalArgumentException.class,
                () -> ClientRequestCodec.encode(2, new SpeechRequest.Transcript("é".repeat(250) + "a")));

        byte[] badBoolean = {1, 6, 2, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 1, 2};
        assertInstanceOf(DecodeResult.Malformed.class, ClientRequestCodec.decode(badBoolean));
    }

    @Test
    void transcriptAlternativesAndConfidenceRoundTripAndTextOnlyStaysShort() {
        SpeechRequest.Transcript rich =
                new SpeechRequest.Transcript("bring me an irn ingot", java.util.List.of("bring me an iron ingot"), 42);
        byte[] encoded = ClientRequestCodec.encode(1, rich);
        assertEquals(
                rich,
                ((DecodedClientRequest) ((DecodeResult.Valid<?>) ClientRequestCodec.decode(encoded)).value())
                        .request());

        SpeechRequest.Transcript plain = new SpeechRequest.Transcript("hello");
        byte[] plainBytes = ClientRequestCodec.encode(1, plain);
        int richBody = encoded.length - 15;
        int plainBody = plainBytes.length - 15;
        assertEquals(
                2 + "hello".length(),
                plainBody,
                "a text-only transcript keeps exactly its string length prefix and primary text");
        assertEquals(
                2 + "bring me an irn ingot".length() + 1 + 2 + "bring me an iron ingot".length() + 1,
                richBody,
                "the extended body appends count, one string and confidence after the unchanged primary text");
        assertEquals(
                plain,
                ((DecodedClientRequest) ((DecodeResult.Valid<?>) ClientRequestCodec.decode(plainBytes)).value())
                        .request());
    }
}
