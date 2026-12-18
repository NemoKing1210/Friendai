package dev.friendai.features.speech.tts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.friendai.foundation.text.UserMessage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class LocalizedSpeechTest {
    private static JsonObject lang(String locale) throws IOException {
        Path file = Path.of("src/main/resources/assets/friendai/lang", locale + ".json");
        return JsonParser.parseString(Files.readString(file)).getAsJsonObject();
    }

    @Test
    void resolvesTheCrewAssignmentLineInEnglishAndRussian() throws IOException {
        String key = "friendai.team.assignment_request";
        JsonObject english = lang("en_us");
        JsonObject russian = lang("ru_ru");
        UserMessage line = UserMessage.of(key, "Second");

        assertEquals(
                Optional.of(String.format(english.get(key).getAsString(), "Second")),
                LocalizedSpeech.resolve(
                        line, k -> english.has(k) ? english.get(k).getAsString() : null));
        assertEquals(
                Optional.of(String.format(russian.get(key).getAsString(), "Second")),
                LocalizedSpeech.resolve(
                        line, k -> russian.has(k) ? russian.get(k).getAsString() : null));
        assertTrue(LocalizedSpeech.resolve(line, k -> english.get(key).getAsString())
                .orElseThrow()
                .contains("Second"));
    }

    @Test
    void resolvesTheAssignmentAcknowledgementWithTheLeaderName() throws IOException {
        String key = "friendai.team.assignment_accepted";
        JsonObject english = lang("en_us");
        JsonObject russian = lang("ru_ru");
        UserMessage line = UserMessage.of(key, "Kite");

        assertEquals(
                Optional.of(String.format(english.get(key).getAsString(), "Kite")),
                LocalizedSpeech.resolve(
                        line, k -> english.has(k) ? english.get(k).getAsString() : null));
        assertEquals(
                Optional.of(String.format(russian.get(key).getAsString(), "Kite")),
                LocalizedSpeech.resolve(
                        line, k -> russian.has(k) ? russian.get(k).getAsString() : null));
        assertTrue(LocalizedSpeech.resolve(line, k -> english.get(key).getAsString())
                .orElseThrow()
                .contains("Kite"));
    }

    @Test
    void anUnknownBlankOrMalformedKeyProducesNoSpeech() throws IOException {
        JsonObject english = lang("en_us");
        UserMessage unknown = UserMessage.of("friendai.team.does_not_exist", "x");

        assertTrue(
                LocalizedSpeech.resolve(
                                unknown, k -> english.has(k) ? english.get(k).getAsString() : null)
                        .isEmpty(),
                "a missing translation is skipped instead of reading its key");
        assertTrue(LocalizedSpeech.resolve(UserMessage.of("friendai.team.assignment_request", "x"), k -> "")
                .isEmpty());
        assertTrue(LocalizedSpeech.resolve(UserMessage.of("friendai.team.assignment_request", "x"), k -> k)
                .isEmpty());
        assertTrue(
                LocalizedSpeech.resolve(UserMessage.of("friendai.team.assignment_request", "x"), k -> "%d only")
                        .isEmpty(),
                "a format error is skipped instead of throwing");
    }
}
