package dev.friendai.features.social;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.foundation.companion.CompanionId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ConversationCadenceTest {
    /** The first tick at which the scene may speak, found by binary search over a monotone answer. */
    private static int firstAllowedTick(ConversationCadence cadence, ConversationCadence.Scene scene) {
        int low = 0;
        int high = 100_000;
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (cadence.maySpeak(scene, mid)) {
                high = mid;
            } else {
                low = mid + 1;
            }
        }
        return low;
    }

    /** The silence a scene imposes after a statement spoken at {@code tick}. */
    private static int gapAt(ConversationCadence.Scene scene, int tick) {
        ConversationCadence cadence = new ConversationCadence();
        cadence.recordLine(scene, tick, false, false);
        return firstAllowedTick(cadence, scene) - tick;
    }

    @Test
    void smallTalkWaitsUntilAWorkReportHasHadItsTurn() {
        ConversationCadence cadence = new ConversationCadence();
        cadence.workReported(1_000);
        assertFalse(cadence.mayOpenTopic(1_000), "not beside the report itself");
        assertFalse(cadence.mayOpenTopic(1_150));
        assertTrue(cadence.mayOpenTopic(1_200));
        assertTrue(cadence.maySpeak(ConversationCadence.Scene.FREE, 1_000), "news is not held back by work");
    }

    @Test
    void ordinarySmallTalkWaitsForALullAfterEitherSpeaker() {
        ConversationCadence cadence = new ConversationCadence();
        cadence.ownerSpoke(100);
        assertFalse(cadence.mayOpenTopic(250));
        cadence.companionSpoke(310);
        assertTrue(cadence.maySpeak(ConversationCadence.Scene.FREE, 450), "important news can still speak");
        assertFalse(cadence.mayOpenTopic(450));
        assertTrue(cadence.mayOpenTopic(510));
    }

    @Test
    void aSceneGapAndTheOwnersQuietWindowSilenceTheCompanion() {
        ConversationCadence cadence = new ConversationCadence();
        cadence.ownerSpoke(100);
        assertFalse(cadence.maySpeak(ConversationCadence.Scene.FREE, 150));
        assertTrue(cadence.maySpeak(ConversationCadence.Scene.FREE, 1_000));
        cadence.recordLine(ConversationCadence.Scene.FREE, 1_000, false, false);
        assertFalse(cadence.maySpeak(ConversationCadence.Scene.FREE, 2_000));
        assertTrue(cadence.maySpeak(ConversationCadence.Scene.FREE, 4_000));
    }

    @Test
    void aCompanionLineStartsQuietWindowWithoutCountingAsAnOwnerAnswer() {
        ConversationCadence cadence = new ConversationCadence();
        cadence.recordLine(ConversationCadence.Scene.FREE, 0, true, false);

        cadence.companionSpoke(10_000);

        assertFalse(cadence.maySpeak(ConversationCadence.Scene.FREE, 10_050));
        assertTrue(cadence.maySpeak(ConversationCadence.Scene.FREE, 10_101));
        assertTrue(cadence.awaitingAnswer());
    }

    @Test
    void anUnansweredQuestionBlocksAnotherAndBacksOff() {
        ConversationCadence cadence = new ConversationCadence();
        cadence.recordLine(ConversationCadence.Scene.REST, 0, true, false);
        assertTrue(cadence.awaitingAnswer());
        assertFalse(cadence.mayAskQuestion());
        assertTrue(cadence.backoff() > 0);
        cadence.ownerSpoke(10);
        assertTrue(cadence.mayAskQuestion());
    }

    @Test
    void anAnsweredLineClearsTheBackoff() {
        ConversationCadence cadence = new ConversationCadence();
        cadence.recordLine(ConversationCadence.Scene.FREE, 0, true, true);
        assertFalse(cadence.awaitingAnswer());
        assertTrue(cadence.backoff() == 0);
    }

    @Test
    void anOwnerAnswerToAWaitingQuestionClearsTheBackoffItRaised() {
        ConversationCadence cadence = new ConversationCadence();
        cadence.recordTopic(ConversationCadence.Scene.FREE, 0, true, false);
        assertTrue(cadence.awaitingAnswer());
        assertTrue(cadence.backoff() > 0);
        cadence.ownerSpoke(100);
        assertFalse(cadence.awaitingAnswer());
        assertEquals(0, cadence.backoff(), "an answered question must not leave its backoff behind");
        cadence.recordTopic(ConversationCadence.Scene.FREE, 100_000, true, false);
        assertEquals(1, cadence.backoff(), "the next unanswered question starts from the first backoff step");
    }

    @Test
    void theOwnersQuietWindowHasAnExactEnd() {
        ConversationCadence cadence = new ConversationCadence();
        cadence.ownerSpoke(100);
        assertFalse(cadence.maySpeak(ConversationCadence.Scene.FREE, 199), "the window is still open one tick early");
        assertTrue(cadence.maySpeak(ConversationCadence.Scene.FREE, 200), "the window does not end late");
    }

    @Test
    void everySceneHasItsOwnGapAndTheGapIsJittered() {
        int combat = gapAt(ConversationCadence.Scene.COMBAT, 0);
        int free = gapAt(ConversationCadence.Scene.FREE, 0);
        int busy = gapAt(ConversationCadence.Scene.BUSY, 0);
        int rest = gapAt(ConversationCadence.Scene.REST, 0);
        int away = gapAt(ConversationCadence.Scene.AWAY, 0);
        assertTrue(
                away > rest && rest > busy && busy > free && free > combat,
                "gaps: away=" + away + " rest=" + rest + " busy=" + busy + " free=" + free + " combat=" + combat);

        Set<Integer> jittered = new HashSet<>();
        for (int tick = 0; tick < 6; tick++) {
            jittered.add(gapAt(ConversationCadence.Scene.FREE, tick));
        }
        assertTrue(jittered.size() > 1, "the same scene always waits the same time: " + jittered);
    }

    @Test
    void combatStaysSilentWhileAQuestionIsUnanswered() {
        ConversationCadence cadence = new ConversationCadence();
        cadence.recordLine(ConversationCadence.Scene.REST, 0, true, false);
        assertTrue(cadence.maySpeak(ConversationCadence.Scene.FREE, 10_000), "a calm scene may speak again");
        assertFalse(
                cadence.maySpeak(ConversationCadence.Scene.COMBAT, 10_000),
                "combat refuses an ordinary line while an earlier question waits");
    }

    @Test
    void everyIgnoredQuestionBacksOffFurtherUntilTheCap() {
        ConversationCadence cadence = new ConversationCadence();
        cadence.recordLine(ConversationCadence.Scene.REST, 0, true, false);
        int firstGap = firstAllowedTick(cadence, ConversationCadence.Scene.REST);
        assertEquals(1, cadence.backoff());

        cadence.recordLine(ConversationCadence.Scene.REST, firstGap, true, false);
        int secondGap = firstAllowedTick(cadence, ConversationCadence.Scene.REST) - firstGap;
        assertTrue(secondGap > firstGap, "the silence did not grow: " + firstGap + " -> " + secondGap);
        assertTrue(cadence.backoff() > 1, "an ignored question did not raise the backoff");

        List<Integer> backoffs = new ArrayList<>();
        int tick = firstGap + secondGap;
        for (int i = 0; i < 10; i++) {
            cadence.recordLine(ConversationCadence.Scene.REST, tick, true, false);
            backoffs.add(cadence.backoff());
            tick += 100_000;
        }
        int plateau = backoffs.getLast();
        assertEquals(plateau, backoffs.get(backoffs.size() - 2), "the backoff stops growing: " + backoffs);
        assertTrue(plateau > 1);
    }

    @Test
    void partnersRotateUntilEveryEligibleMemberHasParticipated() {
        ConversationCadence cadence = new ConversationCadence();
        CompanionId a = CompanionId.create();
        CompanionId b = CompanionId.create();
        CompanionId c = CompanionId.create();
        List<ConversationCadence.Partner> all = List.of(
                new ConversationCadence.Partner(a, 4.0),
                new ConversationCadence.Partner(b, 2.0),
                new ConversationCadence.Partner(c, 3.0));
        assertEquals(b, cadence.choosePartner(all, 0).orElseThrow(), "the first partner is the closest");
        cadence.partnerSpoke(b, 0);
        assertEquals(b, cadence.choosePartner(all, 100).orElseThrow(), "a short exchange keeps its pair");
        assertEquals(b, cadence.activePartner(100).orElseThrow());
        assertEquals(
                c,
                cadence.choosePartner(all, 700).orElseThrow(),
                "after the exchange the next unaddressed partner is nearest");
        cadence.partnerSpoke(c, 700);
        assertEquals(a, cadence.choosePartner(all, 1_400).orElseThrow(), "the last never-addressed partner is next");
        cadence.partnerSpoke(a, 1_400);
        assertEquals(
                b,
                cadence.choosePartner(
                                List.of(
                                        new ConversationCadence.Partner(b, 1.0),
                                        new ConversationCadence.Partner(c, 9.0)),
                                2_000)
                        .orElseThrow(),
                "a busy or absent member is skipped");
    }

    @Test
    void anOwnerLineReleasesTheReservedPairAndSpeakersRotateFairly() {
        ConversationCadence cadence = new ConversationCadence();
        CompanionId a = CompanionId.create();
        CompanionId b = CompanionId.create();
        cadence.partnerSpoke(a, 0);
        cadence.ownerSpoke(10);
        assertTrue(cadence.activePartner(10).isEmpty(), "the owner interrupted the exchange");
        cadence.speakerOpened(a);
        assertEquals(1, cadence.speakerTurns(a));
        assertTrue(cadence.speakerTurns(a) > cadence.speakerTurns(b), "a quieter sibling comes first");
    }

    @Test
    void anOrdinaryLineAfterAnIgnoredQuestionClearsTheBackoff() {
        ConversationCadence cadence = new ConversationCadence();
        cadence.recordLine(ConversationCadence.Scene.REST, 0, true, false);
        assertTrue(cadence.backoff() > 0);
        cadence.recordLine(ConversationCadence.Scene.REST, 100_000, false, false);
        assertEquals(0, cadence.backoff(), "a statement nobody had to answer clears the backoff");
    }
}
