package dev.friendai.features.speech;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * One recognizer answer: the primary transcript, a bounded list of recognizable alternatives and an optional
 * confidence percentage. Local recognizers and older text-only providers return only the primary text with unknown
 * confidence; a provider that publishes alternatives or a confidence carries them through this value.
 */
public record SpeechRecognition(String text, List<String> alternatives, int confidencePercent) {
    /** No confidence was reported by the recognizer. */
    public static final int UNKNOWN_CONFIDENCE = -1;
    /** Known confidences below this percentage are treated as uncertain rather than acted on locally. */
    public static final int LOW_CONFIDENCE_PERCENT = 60;

    /** At or above this confidence the primary transcript wins over alternative hypotheses. */
    public static final int HIGH_CONFIDENCE_PERCENT = 85;
    /** At most this many alternatives are kept, so one noisy provider answer stays bounded on the wire. */
    public static final int MAX_ALTERNATIVES = 3;

    public SpeechRecognition(String text) {
        this(text, List.of(), UNKNOWN_CONFIDENCE);
    }

    public SpeechRecognition {
        text = VoiceTranscript.normalize(text == null ? "" : text);
        List<String> cleaned = new ArrayList<>();
        if (alternatives != null) {
            for (String alternative : alternatives) {
                String normalized = VoiceTranscript.normalize(alternative == null ? "" : alternative);
                if (normalized.isEmpty() || cleaned.contains(normalized)) continue;
                cleaned.add(normalized);
                if (cleaned.size() >= MAX_ALTERNATIVES) break;
            }
        }
        alternatives = List.copyOf(cleaned);
        if (confidencePercent < 0) confidencePercent = UNKNOWN_CONFIDENCE;
        else confidencePercent = Math.min(100, confidencePercent);
    }

    public static SpeechRecognition textOnly(String text) {
        return new SpeechRecognition(text, List.of(), UNKNOWN_CONFIDENCE);
    }

    /** Converts a provider confidence in [0, 1] to a bounded percentage, or unknown for a missing/invalid value. */
    public static int confidencePercentOf(double confidence) {
        if (Double.isNaN(confidence) || Double.isInfinite(confidence) || confidence < 0) {
            return UNKNOWN_CONFIDENCE;
        }
        return (int) Math.round(Math.max(0.0, Math.min(1.0, confidence)) * 100.0);
    }

    public boolean lowConfidence() {
        return confidencePercent >= 0 && confidencePercent < LOW_CONFIDENCE_PERCENT;
    }

    /** True when the recognizer offered a different normalized line besides the primary transcript. */
    public boolean hasDistinctAlternative() {
        for (String alternative : alternatives) {
            if (!alternative.equalsIgnoreCase(text)) return true;
        }
        return false;
    }

    /** True when a consequential line should be clarified instead of acted on locally. */
    public boolean uncertain() {
        return lowConfidence() || (hasDistinctAlternative() && confidencePercent < HIGH_CONFIDENCE_PERCENT);
    }

    /** A short debug description without the transcript text, for logs. */
    public String uncertaintyLabel() {
        if (!uncertain()) return "";
        StringBuilder label = new StringBuilder();
        if (lowConfidence()) {
            label.append("confidence=").append(confidencePercent).append('%');
        }
        if (hasDistinctAlternative()) {
            if (label.length() > 0) label.append(", ");
            label.append("alternatives=").append(alternatives.size());
        }
        return label.toString();
    }

    /** Lowercased alternatives for logging only; never contains the primary transcript. */
    public String alternativesLabel() {
        return String.join(
                " | ",
                alternatives.stream()
                        .map(value -> value.toLowerCase(Locale.ROOT))
                        .toList());
    }
}
