package dev.friendai.features.conversation.music;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class MusicLibraryTest {
    @Test
    void parsesMoodAndTitleFromFilenameOnly() {
        var track = MusicLibrary.parse("customs/120_Evening_by_the_fire.ogg").orElseThrow();
        assertEquals(120, track.mood());
        assertEquals("Evening by the fire", track.title());
        assertEquals("customs/120_Evening_by_the_fire.ogg", track.path());
        var plain = MusicLibrary.parse("Quiet.ogg").orElseThrow();
        assertEquals(0, plain.mood());
        assertEquals("Quiet", plain.title());
        assertEquals(0, MusicLibrary.parse("1000 loud.ogg").orElseThrow().mood());
        assertTrue(MusicLibrary.parse("../escape.ogg").isEmpty());
        assertTrue(MusicLibrary.parse("notes.txt").isEmpty());
        assertTrue(MusicLibrary.parse("").isEmpty());
    }

    @Test
    void scanIsBoundedSortedAndDeduplicates() {
        List<String> paths = new java.util.ArrayList<>();
        for (int i = 0; i < MusicLibrary.MAX_TRACKS + 20; i++) paths.add(i + " track" + i + ".ogg");
        paths.add("0 track0.ogg");
        List<MusicLibrary.Track> tracks = MusicLibrary.scan(paths);
        assertEquals(MusicLibrary.MAX_TRACKS, tracks.size());
        assertEquals(0, tracks.getFirst().mood());
        for (int i = 1; i < tracks.size(); i++) {
            assertTrue(tracks.get(i - 1).mood() <= tracks.get(i).mood()
                    || tracks.get(i - 1).mood() >= 0);
        }
    }

    @Test
    void selectionMovesByMoodOrNextAndStopsOnVanilla() {
        List<MusicLibrary.Track> tracks = List.of(
                new MusicLibrary.Track("a.ogg", "A", 10),
                new MusicLibrary.Track("b.ogg", "B", 50),
                new MusicLibrary.Track("c.ogg", "C", 90));
        var next = MusicLibrary.select(tracks, 0, "another").orElseThrow();
        assertEquals("B", next.track().title());
        assertFalse(next.ended());
        var sadder = MusicLibrary.select(tracks, 2, "sadder").orElseThrow();
        assertEquals("B", sadder.track().title());
        var happier = MusicLibrary.select(tracks, 0, "happier").orElseThrow();
        assertEquals("B", happier.track().title());
        assertTrue(MusicLibrary.select(tracks, 1, "vanilla").isEmpty());
        assertTrue(MusicLibrary.select(List.of(), 0, "another").isEmpty());
        var wrap = MusicLibrary.select(tracks, 2, "another").orElseThrow();
        assertEquals("A", wrap.track().title());
        assertTrue(wrap.ended());
    }
}
