package dev.friendai.features.speech;

/** 16-bit little-endian mono PCM at a known sample rate. */
public record PcmAudio(byte[] data, int sampleRateHz) {
    /** Below this a "sample rate" is a malformed header, not audio a speech engine produces. */
    public static final int MIN_SAMPLE_RATE_HZ = 4_000;
    /** Rates above this are not speech output and would only inflate resampling work. */
    public static final int MAX_SAMPLE_RATE_HZ = 384_000;
    /** Longest single utterance accepted from a provider before decoding or resampling. */
    public static final int MAX_DURATION_SECONDS = 120;
    /**
     * Hard bound on decoded/resampled samples, independent of the declared rate: at the common 48 kHz it covers the
     * full duration limit, and at an implausibly high rate it still bounds the allocation.
     */
    public static final int MAX_SAMPLES = 48_000 * MAX_DURATION_SECONDS;

    public PcmAudio {
        data = data == null ? new byte[0] : data;
        if (data.length > 0) {
            requireSupportedBytes(data.length, sampleRateHz);
        }
    }

    /** Validates a declared PCM byte length and sample rate before any buffer is allocated for it. */
    public static void requireSupportedBytes(long byteLength, int sampleRateHz) {
        if ((byteLength & 1L) != 0) {
            throw new IllegalArgumentException("PCM byte length must be whole 16-bit samples");
        }
        if (byteLength > 2L * MAX_SAMPLES) {
            throw new IllegalArgumentException("audio clip is too long");
        }
        requireSupportedSamples((int) (byteLength / 2), sampleRateHz);
    }

    /** Validates a sample count and sample rate before decoding, resampling or playback. */
    public static void requireSupportedSamples(int sampleCount, int sampleRateHz) {
        if (sampleRateHz < MIN_SAMPLE_RATE_HZ || sampleRateHz > MAX_SAMPLE_RATE_HZ) {
            throw new IllegalArgumentException("unsupported sample rate: " + sampleRateHz);
        }
        if (sampleCount < 0 || sampleCount > MAX_SAMPLES) {
            throw new IllegalArgumentException("audio clip is too long");
        }
        if ((long) sampleCount > (long) sampleRateHz * MAX_DURATION_SECONDS) {
            throw new IllegalArgumentException("audio clip is too long");
        }
    }

    /** A copy with every sample multiplied by {@code volume} and clamped to the 16-bit range. */
    public PcmAudio scaled(double volume) {
        return new PcmAudio(PcmConverter.withGain(data, volume), sampleRateHz);
    }
}
