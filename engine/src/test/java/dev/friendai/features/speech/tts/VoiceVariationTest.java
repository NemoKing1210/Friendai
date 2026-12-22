package dev.friendai.features.speech.tts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.companion.CompanionId;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class VoiceVariationTest {
    @Test
    void siblingsWithDistinctCreationOrderGetDistinctStableSlots() {
        Set<Integer> slots = new HashSet<>();
        for (long order = 0; order < 3; order++) {
            int slot = VoiceVariation.slotFor(CompanionId.create(), order);
            slots.add(slot);
            assertEquals(slot, VoiceVariation.slotFor(CompanionId.create(), order), "order alone is stable");
            assertEquals(slot, VoiceVariation.slotFor(CompanionId.create(), order), "rename and respawn keep order");
        }
        assertEquals(3, slots.size(), "three newly created siblings hear three different variations");
    }

    @Test
    void anIdentityWithoutARosterOrderStillHasAStableBoundedSlot() {
        CompanionId id = CompanionId.create();
        int slot = VoiceVariation.slotFor(id, -1L);
        assertTrue(slot >= 0 && slot < VoiceVariation.SLOT_COUNT);
        assertEquals(slot, VoiceVariation.slotFor(id, -1L));
    }

    @Test
    void everySlotHasADistinctNaturalRateAndWrapsSafely() {
        Set<Double> rates = new HashSet<>();
        for (int slot = 0; slot < VoiceVariation.SLOT_COUNT; slot++) {
            var variation = VoiceVariation.forSlot(slot);
            assertEquals(slot, variation.slot());
            assertTrue(variation.rate() >= 0.88 && variation.rate() <= 1.13, "natural rate: " + variation.rate());
            rates.add(variation.rate());
        }
        assertEquals(VoiceVariation.SLOT_COUNT, rates.size(), "every slot is distinguishable");
        assertEquals(0, VoiceVariation.forSlot(VoiceVariation.SLOT_COUNT).slot());
        assertEquals(VoiceVariation.SLOT_COUNT - 1, VoiceVariation.forSlot(-1).slot());
    }

    @Test
    void namedVoicesRotateAcrossSiblingsAndStayPutForOneModel() {
        List<String> three = List.of("alloy", "ash", "coral");
        assertEquals("alloy", VoiceVariation.selectVoice("alloy", three, 0));
        assertEquals("ash", VoiceVariation.selectVoice("alloy", three, 1));
        assertEquals("coral", VoiceVariation.selectVoice("alloy", three, 2));
        assertEquals("alloy", VoiceVariation.selectVoice("alloy", List.of("alloy"), 7));
        assertEquals("alloy", VoiceVariation.selectVoice("alloy", List.of(), 3));
    }

    @Test
    void aConfiguredVoiceOutsideThePresetListIsNeverReplaced() {
        // The preset lists a comparable German voice; the configured studio voice is still valid for German and must
        // lead the rotation instead of being replaced by the listed one.
        List<String> listed = List.of("en-US-Neural2-F", "de-DE-Neural2-F", "de-DE-Neural2-M");
        List<String> compatible = VoiceVariation.compatibleVoices("de-DE-Studio-O", listed, "de-DE");

        assertEquals("de-DE-Studio-O", compatible.getFirst(), "the configured voice leads the rotation");
        for (int slot = 0; slot < VoiceVariation.SLOT_COUNT; slot++) {
            String chosen = VoiceVariation.selectVoice("de-DE-Studio-O", compatible, slot);
            assertTrue(
                    chosen.startsWith("de-DE-"),
                    "rotation stays in the configured language: slot " + slot + " chose " + chosen);
        }
        assertEquals(
                "de-DE-Studio-O",
                VoiceVariation.selectVoice("de-DE-Studio-O", compatible, 0),
                "slot zero keeps the owner's voice");
    }

    @Test
    void googleVoicesRotateOnlyWithinTheResolvedLanguage() {
        List<String> google = List.of(
                "en-US-Neural2-F",
                "en-GB-Neural2-A",
                "de-DE-Neural2-F",
                "fr-FR-Neural2-A",
                "es-ES-Neural2-A",
                "pt-BR-Neural2-A",
                "zh-CN-Neural2-A");
        List<String> german = VoiceVariation.compatibleVoices("en-US-Neural2-F", google, "de-DE");
        assertEquals(List.of("de-DE-Neural2-F"), german);
        for (int slot = 0; slot < VoiceVariation.SLOT_COUNT; slot++) {
            assertEquals(
                    "de-DE-Neural2-F",
                    VoiceVariation.selectVoice("en-US-Neural2-F", german, slot),
                    "every sibling stays in the configured language");
        }
        assertEquals(List.of("en-US-Neural2-F"), VoiceVariation.compatibleVoices("en-US-Neural2-F", google, "en-US"));
        assertEquals(
                List.of("en-US-Neural2-F", "en-GB-Neural2-A"),
                VoiceVariation.compatibleVoices("en-US-Neural2-F", google, "en"));
        assertEquals(
                List.of("en-US-Neural2-F"),
                VoiceVariation.compatibleVoices("en-US-Neural2-F", google, "ru-RU"),
                "an unlisted language keeps the configured voice instead of rotating into another language");
    }

    @Test
    void unlabelledVoicesStayCompatibleWithAnyLanguage() {
        List<String> yandex = List.of("alena", "filipp", "ermil", "jane", "omazh", "zahar", "madirus");
        assertEquals(yandex, VoiceVariation.compatibleVoices("alena", yandex, "ru-RU"));
        assertEquals(yandex, VoiceVariation.compatibleVoices("alena", yandex, "en-US"));
        assertEquals("filipp", VoiceVariation.selectVoice("alena", yandex, 1));
        List<String> openAi = List.of("alloy", "ash", "coral");
        assertEquals(openAi, VoiceVariation.compatibleVoices("alloy", openAi, ""));
        assertEquals(openAi, VoiceVariation.compatibleVoices("alloy", openAi, null));
        assertEquals(List.of(), VoiceVariation.compatibleVoices("alena", List.of(), "ru-RU"));
    }

    @Test
    void playbackVariationChangesTheClipAndKeepsTheSampleRate() {
        byte[] pcm = new byte[200];
        for (int i = 0; i < 100; i++) {
            short value = (short) (Math.sin(i * 0.2) * 10_000);
            pcm[i * 2] = (byte) (value & 0xff);
            pcm[i * 2 + 1] = (byte) ((value >> 8) & 0xff);
        }
        TtsClip original = new TtsClip(pcm, 22_050);
        assertEquals(original, VoiceVariation.apply(original, VoiceVariation.forSlot(0)), "slot zero is unchanged");
        TtsClip faster = VoiceVariation.apply(original, VoiceVariation.forSlot(1));
        assertEquals(22_050, faster.sampleRate(), "variation keeps the playback rate valid");
        assertTrue(faster.pcm16le().length < original.pcm16le().length, "a faster rate shortens the clip");
        TtsClip slower = VoiceVariation.apply(original, VoiceVariation.forSlot(2));
        assertTrue(slower.pcm16le().length > original.pcm16le().length, "a slower rate lengthens the clip");
        assertNotEquals(faster.pcm16le().length, slower.pcm16le().length);
    }
}
