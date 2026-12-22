package dev.friendai.features.speech.tts;

import dev.friendai.foundation.companion.CompanionId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The stable, automatic voice variation of one companion. A companion's slot comes from its permanent identity and
 * roster order, never from its body UUID or display name, so rename, respawn, reload and dimension changes keep the
 * same voice. Slots differ by a small, bounded playback rate (pitch and tempo together) and, when the provider offers
 * several compatible named voices, by rotating through those voices first.
 */
public final class VoiceVariation {
    /** Number of distinct variations; enough for a full crew without exaggerated differences. */
    public static final int SLOT_COUNT = 12;

    /** Bounded natural rates: about -12% to +10% speed, which is audible but stays intelligible. */
    private static final double[] RATES = {1.00, 1.06, 0.94, 1.10, 0.90, 1.03, 0.97, 1.08, 0.92, 1.02, 0.98, 1.12};

    private VoiceVariation() {}

    /** One slot's resolved variation; {@code rate} scales playback speed and pitch together. */
    public record Variation(int slot, double rate) {
        public Variation {
            slot = Math.floorMod(slot, SLOT_COUNT);
            rate = Math.max(0.8, Math.min(1.2, rate));
        }
    }

    /** The bounded variation for a slot; out-of-range slots wrap deterministically. */
    public static Variation forSlot(int slot) {
        int index = Math.floorMod(slot, SLOT_COUNT);
        return new Variation(index, RATES[index]);
    }

    /**
     * The stable slot for a companion: its roster creation order when known, otherwise a deterministic fold of the
     * permanent identity. Distinct siblings differ while they fit in {@link #SLOT_COUNT} slots.
     */
    public static int slotFor(CompanionId id, long creationOrder) {
        if (creationOrder >= 0L) {
            return (int) Math.floorMod(creationOrder, SLOT_COUNT);
        }
        if (id == null) {
            return 0;
        }
        long folded =
                id.value().getMostSignificantBits() ^ Long.rotateLeft(id.value().getLeastSignificantBits(), 17);
        return (int) Math.floorMod(folded, SLOT_COUNT);
    }

    /**
     * Rotates through compatible provider voice names from the configured base voice; a provider with one voice (or
     * none listed) keeps the configured voice and relies on the rate variation.
     */
    public static String selectVoice(String baseVoice, List<String> compatible, int slot) {
        if (compatible == null || compatible.isEmpty()) {
            return baseVoice;
        }
        // A configured voice the provider accepts for this language is kept when it is already one of the compatible
        // choices; when it is not (a Google studio voice, a custom OpenAI-compatible id) the list's first entry is
        // used, because the caller built that list from voices this language really has.
        int index = baseVoice == null ? -1 : compatible.indexOf(baseVoice);
        int origin = index < 0 ? 0 : index;
        return compatible.get(Math.floorMod(origin + Math.floorMod(slot, SLOT_COUNT), compatible.size()));
    }

    /**
     * The voices rotation may use for one resolved language. A provider whose listed voice names carry a language
     * tag (Google's "de-DE-Neural2-F") only offers voices for the same language; when none match, the configured
     * base voice is kept instead of rotating into another language. Unlabelled voice lists (OpenAI, ElevenLabs,
     * Yandex) are all compatible and keep rotating.
     */
    public static List<String> compatibleVoices(String baseVoice, List<String> voices, String language) {
        if (voices == null || voices.isEmpty()) {
            return List.of();
        }
        boolean tagged = false;
        for (String voice : voices) {
            if (voiceLanguage(voice) != null) {
                tagged = true;
                break;
            }
        }
        if (!tagged || language == null || language.isBlank()) {
            return voices;
        }
        String wanted = language.strip().replace('_', '-').toLowerCase(Locale.ROOT);
        List<String> matching = new ArrayList<>();
        for (String voice : voices) {
            String tag = voiceLanguage(voice);
            if (tag != null && matchesLanguage(tag, wanted)) {
                matching.add(voice);
            }
        }
        // A configured voice that the provider accepts for this language but the preset list omits (a Google studio
        // voice, a newer catalogue entry) is still the owner's choice: keep it first instead of rotating it away.
        if (baseVoice != null && !baseVoice.isBlank()) {
            String baseTag = voiceLanguage(baseVoice);
            if (baseTag != null && matchesLanguage(baseTag, wanted) && !matching.contains(baseVoice)) {
                List<String> withBase = new ArrayList<>(matching);
                withBase.add(0, baseVoice);
                return List.copyOf(withBase);
            }
        }
        if (matching.isEmpty()) {
            return baseVoice == null || baseVoice.isBlank() ? List.of() : List.of(baseVoice);
        }
        return List.copyOf(matching);
    }

    /** @return the lowercase "ll-cc" prefix of a language-tagged voice name, or null for an unlabelled name */
    private static String voiceLanguage(String voice) {
        if (voice == null) {
            return null;
        }
        int first = voice.indexOf('-');
        if (first < 2 || first > 3) {
            return null;
        }
        String language = voice.substring(0, first);
        if (!letters(language)) {
            return null;
        }
        int regionStart = first + 1;
        int regionEnd = voice.indexOf('-', regionStart);
        if (regionEnd < 0) {
            regionEnd = voice.length();
        }
        String region = voice.substring(regionStart, regionEnd);
        boolean regionValid = (region.length() == 2 && letters(region)) || (region.length() == 3 && digits(region));
        if (!regionValid) {
            return null;
        }
        return (language + "-" + region).toLowerCase(Locale.ROOT);
    }

    private static boolean matchesLanguage(String voiceTag, String wanted) {
        if (wanted.contains("-")) {
            return voiceTag.equals(wanted) || voiceTag.startsWith(wanted + "-");
        }
        return voiceTag.startsWith(wanted + "-");
    }

    private static boolean letters(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (!Character.isLetter(value.charAt(i))) {
                return false;
            }
        }
        return !value.isEmpty();
    }

    private static boolean digits(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (!Character.isDigit(value.charAt(i))) {
                return false;
            }
        }
        return !value.isEmpty();
    }

    /**
     * Applies the variation to a synthesized clip by linear resampling while keeping the clip's sample rate, so both
     * the built-in output and the voice-chat path hear the same variation. A unit rate returns the clip untouched.
     */
    public static TtsClip apply(TtsClip clip, Variation variation) {
        if (clip == null || clip.pcm16le() == null || clip.pcm16le().length < 4) {
            return clip;
        }
        double rate = variation == null ? 1.0 : variation.rate();
        if (Math.abs(rate - 1.0) < 1.0e-6) {
            return clip;
        }
        byte[] pcm = clip.pcm16le();
        int frames = pcm.length / 2;
        int outFrames = Math.max(1, (int) Math.round(frames / rate));
        byte[] out = new byte[outFrames * 2];
        for (int i = 0; i < outFrames; i++) {
            double source = i * rate;
            int left = Math.min(frames - 1, (int) Math.floor(source));
            int right = Math.min(frames - 1, left + 1);
            double fraction = Math.min(1.0, Math.max(0.0, source - left));
            double a = sample(pcm, left);
            double b = sample(pcm, right);
            double value = a + (b - a) * fraction;
            int rounded = (int) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.round(value)));
            out[i * 2] = (byte) (rounded & 0xff);
            out[i * 2 + 1] = (byte) ((rounded >> 8) & 0xff);
        }
        return new TtsClip(out, clip.sampleRate());
    }

    private static short sample(byte[] pcm, int frame) {
        int lo = pcm[frame * 2] & 0xff;
        int hi = pcm[frame * 2 + 1];
        return (short) ((hi << 8) | lo);
    }
}
