package dev.friendai.features.memory.retrieval;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** The fold lets a short plural meet its stem without shortening a word past a usable stem. */
class TokenNormTest {
    @Test
    void aFourLetterPluralFoldsToItsStem() {
        assertEquals("log", TokenNorm.fold("logs"));
        assertEquals("seed", TokenNorm.fold("seeds"));
        assertEquals("log", TokenNorm.fold("log"), "a singular is already its stem");
    }

    @Test
    void aStemIsNeverShortenedPastThreeLetters() {
        assertEquals("gas", TokenNorm.fold("gas"), "a three-letter word is left alone");
        assertEquals("glass", TokenNorm.fold("glass"), "a double-s word is not a plural");
        assertEquals("boss", TokenNorm.fold("boss"));
    }
}
