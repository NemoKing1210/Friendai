package dev.friendai.client.tts;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.speech.SpatialAudio;
import dev.friendai.features.speech.tts.PlaybackGate;
import dev.friendai.features.speech.tts.TtsClip;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.Control;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.Line;
import javax.sound.sampled.LineListener;
import javax.sound.sampled.SourceDataLine;
import org.junit.jupiter.api.Test;

class SpeechPlaybackTest {
    @Test
    void consecutiveClipsReuseOneOpenLineWithoutDrainingBetweenThem() {
        List<FakeLine> opened = new ArrayList<>();
        SpeechPlayback playback = new SpeechPlayback(new PlaybackGate(), (format, device, buffer) -> {
            FakeLine line = new FakeLine();
            line.open(format, buffer);
            opened.add(line);
            return line;
        });
        PlaybackGate.Permit permit = playback.permit();
        byte[] first = samples(8_000, 100, 1_000);
        byte[] second = samples(8_000, 100, 2_000);

        assertEquals(
                SpeechBackend.Outcome.COMPLETED, playback.play(new TtsClip(first, 8_000), 1.0, null, null, permit));
        assertEquals(
                SpeechBackend.Outcome.COMPLETED, playback.play(new TtsClip(second, 8_000), 1.0, null, null, permit));

        assertEquals(1, opened.size(), "the second sentence reuses the open line");
        FakeLine line = opened.getFirst();
        assertTrue(line.isOpen(), "the line stays open between consecutive clips");
        assertEquals(0, line.closeCount, "no device close between sentences");
        assertEquals(0, line.drainCount, "no drain between sentences");
        assertEquals(1, line.startCount, "the reused line is not started again");
        byte[] expected = new byte[first.length + second.length];
        System.arraycopy(first, 0, expected, 0, first.length);
        System.arraycopy(second, 0, expected, first.length, second.length);
        assertArrayEquals(expected, line.bytesWritten(), "both clips played in order on the same line");

        playback.finish();

        assertFalse(line.isOpen(), "finish releases the line");
        assertEquals(1, line.drainCount, "the last clip is drained before closing");
        assertEquals(1, line.closeCount);
    }

    @Test
    void aChangedSampleRateOpensANewLineAndClosesThePreviousOne() {
        List<FakeLine> opened = new ArrayList<>();
        SpeechPlayback playback = new SpeechPlayback(new PlaybackGate(), (format, device, buffer) -> {
            FakeLine line = new FakeLine();
            line.open(format, buffer);
            opened.add(line);
            return line;
        });
        PlaybackGate.Permit permit = playback.permit();

        playback.play(new TtsClip(samples(8_000, 80, 500), 8_000), 1.0, null, null, permit);
        playback.play(new TtsClip(samples(16_000, 80, 500), 16_000), 1.0, null, null, permit);

        assertEquals(2, opened.size());
        assertFalse(opened.get(0).isOpen(), "the incompatible line is closed before the new one plays");
        assertTrue(opened.get(1).isOpen());
        playback.finish();
        assertFalse(opened.get(1).isOpen());
    }

    @Test
    void aSpatialLineStillKeepsOpenAcrossClips() {
        List<FakeLine> opened = new ArrayList<>();
        SpeechPlayback playback = new SpeechPlayback(new PlaybackGate(), (format, device, buffer) -> {
            FakeLine line = new FakeLine();
            line.open(format, buffer);
            opened.add(line);
            return line;
        });
        PlaybackGate.Permit permit = playback.permit();

        playback.play(new TtsClip(samples(8_000, 100, 100), 8_000), 1.0, null, () -> SpatialAudio.CENTER, permit);
        playback.play(new TtsClip(samples(8_000, 100, 200), 8_000), 1.0, null, () -> SpatialAudio.CENTER, permit);

        assertEquals(1, opened.size(), "a spatial reply also keeps its stereo line open between sentences");
        assertEquals(2, opened.getFirst().getFormat().getChannels());
        assertEquals(0, opened.getFirst().drainCount);
        playback.finish();
        assertEquals(1, opened.getFirst().drainCount);
        assertFalse(opened.getFirst().isOpen());
    }

    @Test
    void stopUnblocksABlockedWritePromptlyAndRejectsTheOldPermit() throws Exception {
        List<FakeLine> opened = new ArrayList<>();
        FakeLine blocking = new FakeLine();
        blocking.blockWrites = true;
        SpeechPlayback playback = new SpeechPlayback(new PlaybackGate(), (format, device, buffer) -> {
            FakeLine line = opened.isEmpty() ? blocking : new FakeLine();
            line.open(format, buffer);
            if (line != blocking) {
                line.blockWrites = false;
            }
            opened.add(line);
            return line;
        });
        PlaybackGate.Permit permit = playback.permit();
        AtomicReference<SpeechBackend.Outcome> stoppedOutcome = new AtomicReference<>();
        Thread player = new Thread(
                () -> stoppedOutcome.set(
                        playback.play(new TtsClip(samples(8_000, 4_000, 300), 8_000), 1.0, null, null, permit)),
                "speech-playback-test");
        player.start();
        assertTrue(blocking.writeEntered.await(2, TimeUnit.SECONDS), "the write reached the device");

        long start = System.nanoTime();
        playback.stop();
        player.join(2_000);

        assertFalse(player.isAlive(), "stop releases the blocked device write");
        assertEquals(
                SpeechBackend.Outcome.CANCELLED,
                stoppedOutcome.get(),
                "a clip cut off by stop reports cancelled, never completed");
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 1_000, "stop returns promptly");
        assertFalse(blocking.isOpen(), "stop closes the line");
        assertEquals(1, blocking.closeCount);

        assertEquals(
                SpeechBackend.Outcome.CANCELLED,
                playback.play(new TtsClip(samples(8_000, 100, 100), 8_000), 1.0, null, null, permit),
                "a revoked permit reports cancelled");
        assertEquals(1, opened.size(), "the revoked permit does not open a line");

        PlaybackGate.Permit fresh = playback.permit();
        assertEquals(
                SpeechBackend.Outcome.COMPLETED,
                playback.play(new TtsClip(samples(8_000, 100, 100), 8_000), 1.0, null, null, fresh));
        assertEquals(2, opened.size(), "a fresh permit after stop opens a line again");
        assertTrue(opened.get(1).isOpen());
        playback.finish();
        assertFalse(opened.get(1).isOpen());
    }

    private static byte[] samples(int sampleRate, int frames, int base) {
        byte[] pcm = new byte[frames * 2];
        for (int i = 0; i < frames; i++) {
            short value = (short) ((base + i) % Short.MAX_VALUE);
            pcm[i * 2] = (byte) (value & 0xff);
            pcm[i * 2 + 1] = (byte) ((value >> 8) & 0xff);
        }
        return pcm;
    }

    /** A SourceDataLine recording every device call, optionally blocking a write until it is closed. */
    private static final class FakeLine implements SourceDataLine {
        private final Object monitor = new Object();
        private final ByteArrayOutputStream written = new ByteArrayOutputStream();
        final CountDownLatch writeEntered = new CountDownLatch(1);
        volatile boolean blockWrites;
        private boolean open;
        private boolean running;
        private AudioFormat format;
        private int bufferSize;
        int startCount;
        int stopCount;
        int drainCount;
        int flushCount;
        int closeCount;

        @Override
        public void open(AudioFormat format) {
            open(format, 0);
        }

        @Override
        public void open(AudioFormat format, int bufferSize) {
            this.format = format;
            this.bufferSize = bufferSize;
            this.open = true;
        }

        @Override
        public int write(byte[] b, int off, int len) {
            synchronized (monitor) {
                if (blockWrites) {
                    writeEntered.countDown();
                    while (blockWrites && open) {
                        try {
                            monitor.wait(50);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                }
                if (!open) {
                    throw new IllegalStateException("line closed");
                }
                written.write(b, off, len);
                return len;
            }
        }

        byte[] bytesWritten() {
            synchronized (written) {
                return written.toByteArray();
            }
        }

        @Override
        public void drain() {
            if (!isOpen()) {
                throw new IllegalStateException("line closed");
            }
            drainCount++;
        }

        @Override
        public void flush() {
            flushCount++;
        }

        @Override
        public void start() {
            startCount++;
            running = true;
        }

        @Override
        public void stop() {
            stopCount++;
            running = false;
        }

        @Override
        public boolean isRunning() {
            return running;
        }

        @Override
        public boolean isActive() {
            return running && isOpen();
        }

        @Override
        public AudioFormat getFormat() {
            return format;
        }

        @Override
        public int getBufferSize() {
            return bufferSize;
        }

        @Override
        public int available() {
            return 0;
        }

        @Override
        public int getFramePosition() {
            return 0;
        }

        @Override
        public long getLongFramePosition() {
            return 0;
        }

        @Override
        public long getMicrosecondPosition() {
            return 0;
        }

        @Override
        public float getLevel() {
            return 0;
        }

        @Override
        public Line.Info getLineInfo() {
            return new DataLine.Info(SourceDataLine.class, format);
        }

        @Override
        public void open() {}

        @Override
        public void close() {
            synchronized (monitor) {
                if (!open && closeCount > 0) {
                    return;
                }
                open = false;
                closeCount++;
                monitor.notifyAll();
            }
        }

        @Override
        public boolean isOpen() {
            synchronized (monitor) {
                return open;
            }
        }

        @Override
        public Control[] getControls() {
            return new Control[0];
        }

        @Override
        public boolean isControlSupported(Control.Type control) {
            return false;
        }

        @Override
        public Control getControl(Control.Type control) {
            throw new IllegalArgumentException("no controls");
        }

        @Override
        public void addLineListener(LineListener listener) {}

        @Override
        public void removeLineListener(LineListener listener) {}
    }
}
