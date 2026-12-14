package dev.friendai.agent.turn;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class BrainObserversTest {
    /** Records the two callbacks that exist only as owner-facing diagnostics. */
    private static final class Recorder implements BrainObserver {
        final List<String> lines = new ArrayList<>();

        @Override
        public void onDirectLine(String translationKey) {
            lines.add("direct:" + translationKey);
        }

        @Override
        public void onReplySuppressed(String reason) {
            lines.add("suppressed:" + reason);
        }
    }

    @Test
    void directLinesAndSuppressedRepliesReachEveryObserver() {
        Recorder first = new Recorder();
        Recorder second = new Recorder();
        BrainObserver all = BrainObservers.of(first, second);

        all.onDirectLine("friendai.companion.goal_blocked");
        all.onReplySuppressed("repeat");

        List<String> expected = List.of("direct:friendai.companion.goal_blocked", "suppressed:repeat");
        assertEquals(expected, first.lines, "the direct line and the suppression reason reach the first observer");
        assertEquals(expected, second.lines, "every observer sees the same two records");
    }

    @Test
    void aThrowingObserverDoesNotHideTheEventFromTheRest() {
        BrainObserver failing = new BrainObserver() {
            @Override
            public void onReplySuppressed(String reason) {
                throw new IllegalStateException("boom");
            }
        };
        Recorder recorder = new Recorder();

        BrainObservers.of(failing, recorder).onReplySuppressed("sentinel");

        assertEquals(List.of("suppressed:sentinel"), recorder.lines);
    }
}
