package dev.friendai.client.tts;

import dev.friendai.features.speech.PcmConverter;
import dev.friendai.features.speech.SpatialAudio;
import dev.friendai.features.speech.tts.PlaybackGate;
import dev.friendai.features.speech.tts.TtsClip;
import dev.friendai.foundation.text.UserFacingException;
import dev.friendai.foundation.text.UserMessage;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.SourceDataLine;

/**
 * The built-in speech backend: plays 16-bit PCM at the clip's own sample rate, mono or stereo. The volume and,
 * for a spatial reply, the left/right mix and distance are applied here, so no engine has to know about them.
 * The line stays open between consecutive compatible clips so sentences of one reply follow each other without a
 * device open/close cycle; {@link #finish()} drains and closes it once the queue runs out and {@link #stop()} cuts it
 * off at once.
 */
public final class SpeechPlayback implements SpeechBackend {
    /** Audio per block: 20 ms, so a pan follows a head turn without audible steps. */
    private static final int BLOCKS_PER_SECOND = 50;
    /** Blocks the device buffers: a small buffer is what keeps the pan from being heard late. */
    private static final int BUFFER_BLOCKS = 5;

    /** Opens the device line; tests provide a fake line through this seam. */
    @FunctionalInterface
    interface LineOpener {
        SourceDataLine open(AudioFormat format, String deviceName, int bufferSize) throws LineUnavailableException;
    }

    /** What an open line can keep playing: a changed rate, mode or device needs a fresh line. */
    private record LineKey(int sampleRate, boolean spatial, String device) {}

    private final Object lock = new Object();
    private final PlaybackGate gate;
    private final LineOpener opener;
    private SourceDataLine line;
    private LineKey lineKey;
    private boolean monoFallback;
    /** Last spatial gains written to the open line, so the next clip ramps from them without a click. */
    private double lastLeft;

    private double lastRight;
    private double lastLevel = 1.0;

    public SpeechPlayback() {
        this(new PlaybackGate());
    }

    /** Plays under a gate shared with other backends, so one {@link #stop()} reaches all of them. */
    public SpeechPlayback(PlaybackGate gate) {
        this(gate, SpeechPlayback::openDevice);
    }

    SpeechPlayback(PlaybackGate gate, LineOpener opener) {
        this.gate = gate;
        this.opener = opener;
    }

    /** The built-in line needs nothing but an audio device, which is only known once it is opened. */
    @Override
    public boolean ready() {
        return true;
    }

    @Override
    public Outcome play(TtsClip clip, Request request, PlaybackGate.Permit permit) {
        return play(clip, request.volume(), request.device(), request.spatial(), permit);
    }

    /** Names of the audio outputs that can play what we synthesize. */
    public static List<String> devices() {
        List<String> names = new ArrayList<>();
        DataLine.Info info = new DataLine.Info(SourceDataLine.class, null);
        for (Mixer.Info mixerInfo : AudioSystem.getMixerInfo()) {
            if (AudioSystem.getMixer(mixerInfo).isLineSupported(info)) {
                names.add(mixerInfo.getName());
            }
        }
        return names;
    }

    /** An admission permit taken before synthesis; pass it to {@link #play} to reject a stopped clip. */
    public PlaybackGate.Permit permit() {
        return gate.permit();
    }

    /** Blocks until the clip has played or {@link #stop()} closed the line under it. */
    public void play(TtsClip clip, double volume, String deviceName) {
        play(clip, volume, deviceName, null, permit());
    }

    /**
     * Blocks until the clip has played or {@link #stop()} closed the line under it. With a spatial
     * source the clip is mixed to stereo one short block at a time, ramping each channel from the
     * previous block's gains to the current ones so the pan follows the player smoothly, and the line
     * is opened with a small buffer so the change is heard without the device's default delay. A device
     * that cannot open stereo still gets the distance attenuation through a mono fallback.
     */
    public void play(TtsClip clip, double volume, String deviceName, Supplier<SpatialAudio.Mix> spatial) {
        play(clip, volume, deviceName, spatial, permit());
    }

    /**
     * Plays a clip admitted by {@code permit}. Consecutive clips with the same sample rate, spatial mode and device
     * reuse the open line; a stop after the permit was taken rejects the clip before the device opens and again
     * before every block, so a slow device opening cannot publish an obsolete clip.
     */
    public Outcome play(
            TtsClip clip,
            double volume,
            String deviceName,
            Supplier<SpatialAudio.Mix> spatial,
            PlaybackGate.Permit permit) {
        if (clip == null || clip.pcm16le().length == 0) {
            return Outcome.NOT_TAKEN;
        }
        if (!gate.stillOpen(permit)) {
            return Outcome.CANCELLED;
        }
        boolean spatialized = spatial != null;
        String device = deviceName == null || deviceName.isBlank() ? null : deviceName;
        LineKey key = new LineKey(clip.sampleRate(), spatialized, device);
        SourceDataLine opened;
        boolean reused;
        boolean fallback = false;
        synchronized (lock) {
            if (line != null && key.equals(lineKey) && gate.stillOpen(permit) && line.isOpen()) {
                opened = line;
                reused = true;
                fallback = monoFallback;
            } else {
                opened = null;
                reused = false;
            }
        }
        int blockSamples = Math.max(1, clip.sampleRate() / BLOCKS_PER_SECOND);
        int blockBytes = blockSamples * 2;
        if (!reused) {
            AudioFormat mono = new AudioFormat(clip.sampleRate(), 16, 1, true, false);
            try {
                opened = opener.open(
                        spatialized ? new AudioFormat(clip.sampleRate(), 16, 2, true, false) : mono,
                        device,
                        blockSamples * (spatialized ? 4 : 2) * BUFFER_BLOCKS);
            } catch (LineUnavailableException | IllegalArgumentException e) {
                if (!spatialized) {
                    throw new UserFacingException(UserMessage.of("friendai.voice.tts.error.playback"));
                }
                try {
                    opened = opener.open(mono, device, blockSamples * 2 * BUFFER_BLOCKS);
                    fallback = true;
                } catch (LineUnavailableException | IllegalArgumentException monoError) {
                    throw new UserFacingException(UserMessage.of("friendai.voice.tts.error.playback"));
                }
            }
            synchronized (lock) {
                // The device can take a moment to open; a stop during that window must not let the clip play.
                if (!gate.stillOpen(permit)) {
                    closeQuietly(opened);
                    return Outcome.CANCELLED;
                }
                stopLocked();
                line = opened;
                lineKey = key;
                monoFallback = fallback;
                lastLeft = 0.0;
                lastRight = 0.0;
                lastLevel = 1.0;
            }
        }
        byte[] pcm = spatial == null ? PcmConverter.withGain(clip.pcm16le(), volume) : clip.pcm16le();
        // The gains of the block written last; the next block ramps from them to the current mix.
        double left = 0.0;
        double right = 0.0;
        double level = 1.0;
        if (spatial != null) {
            SpatialAudio.Mix first = spatial.get();
            if (first == null) {
                first = SpatialAudio.CENTER;
            }
            if (reused) {
                left = lastLeft;
                right = lastRight;
                level = lastLevel;
            } else {
                left = first.left() * volume;
                right = first.right() * volume;
                level = first.level() * volume;
            }
        }
        boolean keepOpen = false;
        try {
            if (!reused) {
                opened.start();
            }
            int offset = 0;
            while (offset < pcm.length) {
                synchronized (lock) {
                    if (line != opened || !gate.stillOpen(permit)) {
                        return Outcome.CANCELLED;
                    }
                }
                int length = Math.min(blockBytes, pcm.length - offset) & ~1;
                if (length == 0) {
                    // A stray trailing byte cannot form a sample.
                    break;
                }
                int written;
                if (spatial == null) {
                    written = writeAll(opened, pcm, offset, length);
                } else {
                    SpatialAudio.Mix mix = spatial.get();
                    if (mix == null) {
                        mix = SpatialAudio.CENTER;
                    }
                    byte[] block;
                    if (fallback) {
                        double next = mix.level() * volume;
                        block = PcmConverter.withGainRamped(pcm, offset, length, level, next);
                        level = next;
                        lastLevel = next;
                    } else {
                        double nextLeft = mix.left() * volume;
                        double nextRight = mix.right() * volume;
                        block = PcmConverter.toStereoRamped(pcm, offset, length, left, right, nextLeft, nextRight);
                        left = nextLeft;
                        right = nextRight;
                        lastLeft = nextLeft;
                        lastRight = nextRight;
                    }
                    written = writeAll(opened, block, 0, block.length);
                }
                offset += length;
                if (written <= 0) {
                    return Outcome.CANCELLED;
                }
            }
            keepOpen = true;
            return Outcome.COMPLETED;
        } catch (IllegalStateException e) {
            // Stopped from another thread: the line was closed under us.
            return Outcome.CANCELLED;
        } finally {
            if (!keepOpen) {
                closeIfCurrent(opened);
            }
        }
    }

    /** Lets the last clip play out and closes the line kept open for consecutive clips. */
    @Override
    public void finish() {
        SourceDataLine current;
        synchronized (lock) {
            current = line;
            if (current == null) {
                return;
            }
        }
        try {
            current.drain();
        } catch (IllegalStateException ignored) {
            // stop() closed the line while it was draining.
        }
        closeIfCurrent(current);
    }

    /** Cuts the current clip off. Safe to call when nothing is playing. */
    public void stop() {
        synchronized (lock) {
            gate.cancel();
            stopLocked();
        }
    }

    public void close() {
        stop();
    }

    private void closeIfCurrent(SourceDataLine opened) {
        boolean close;
        synchronized (lock) {
            close = line == opened;
            if (close) {
                line = null;
                lineKey = null;
            }
        }
        if (!close) {
            return;
        }
        try {
            opened.stop();
        } catch (IllegalStateException ignored) {
            // already closed by stop()
        }
        closeQuietly(opened);
    }

    private void stopLocked() {
        SourceDataLine current = line;
        line = null;
        lineKey = null;
        if (current == null) {
            return;
        }
        try {
            current.stop();
            current.flush();
        } catch (IllegalStateException ignored) {
            // the writer already closed it
        }
        closeQuietly(current);
    }

    /** Writes the whole range, so a partial device write cannot drop a sample in the middle of it. */
    private static int writeAll(SourceDataLine line, byte[] bytes, int offset, int length) {
        int total = 0;
        while (total < length) {
            int written = line.write(bytes, offset + total, length - total);
            if (written <= 0) {
                return total;
            }
            total += written;
        }
        return total;
    }

    private static void closeQuietly(SourceDataLine line) {
        try {
            line.close();
        } catch (IllegalStateException ignored) {
            // never opened: nothing to release
        }
    }

    private static SourceDataLine openDevice(AudioFormat format, String deviceName, int bufferSize)
            throws LineUnavailableException {
        DataLine.Info info = new DataLine.Info(SourceDataLine.class, format);
        SourceDataLine opened = null;
        if (deviceName != null && !deviceName.isBlank()) {
            for (Mixer.Info mixerInfo : AudioSystem.getMixerInfo()) {
                if (mixerInfo.getName().equals(deviceName)
                        && AudioSystem.getMixer(mixerInfo).isLineSupported(info)) {
                    opened = (SourceDataLine) AudioSystem.getMixer(mixerInfo).getLine(info);
                    break;
                }
            }
        }
        if (opened == null) {
            opened = AudioSystem.getSourceDataLine(format);
        }
        try {
            try {
                opened.open(format, bufferSize);
            } catch (IllegalArgumentException unsupportedBufferSize) {
                // A device that refuses the size still plays, just with its own (longer) delay.
                opened.open(format);
            }
        } catch (LineUnavailableException | RuntimeException failure) {
            try {
                opened.close();
            } catch (RuntimeException ignored) {
                // keep the original open failure
            }
            throw failure;
        }
        return opened;
    }
}
