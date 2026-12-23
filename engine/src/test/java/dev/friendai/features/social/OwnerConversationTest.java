package dev.friendai.features.social;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.social.ConversationCadence.Scene;
import org.junit.jupiter.api.Test;

class OwnerConversationTest {
    private static OwnerConversation.Context context(
            Scene scene,
            boolean activeJob,
            boolean freeTime,
            boolean freshWorkReport,
            boolean hasPendingWork,
            boolean ambientSpeech,
            boolean routineSpeech,
            boolean engaged,
            InteractionStyle style) {
        return new OwnerConversation.Context(
                scene,
                true,
                true,
                activeJob,
                freeTime,
                freshWorkReport,
                hasPendingWork,
                ambientSpeech,
                routineSpeech,
                engaged,
                style);
    }

    private static OwnerConversation.Context working() {
        return context(Scene.BUSY, true, false, false, false, true, true, false, InteractionStyle.BALANCED);
    }

    private static OwnerConversation.Context freeTime() {
        return context(Scene.FREE, false, true, false, false, true, true, false, InteractionStyle.BALANCED);
    }

    @Test
    void anOwnerFacingLineIsAllowedDuringAJobAndDuringFreeTime() {
        OwnerConversation policy = new OwnerConversation();
        assertTrue(policy.allowed(working()), "a long job may be punctuated by one casual line");
        assertTrue(policy.allowed(freeTime()), "a free-time shift may be punctuated by one casual line");
        assertTrue(policy.allowed(context(Scene.FREE, false, false, false, false, true, true, false, null)));
    }

    @Test
    void speechSwitchesCombatAbsenceAndQuietWindowsSuppressIt() {
        OwnerConversation policy = new OwnerConversation();
        assertFalse(policy.allowed(context(Scene.BUSY, true, false, false, false, false, true, false, null)));
        assertFalse(policy.allowed(context(Scene.BUSY, true, false, false, false, true, false, false, null)));
        assertFalse(policy.allowed(context(Scene.COMBAT, true, false, false, false, true, true, false, null)));
        assertFalse(policy.allowed(context(Scene.AWAY, true, false, false, false, true, true, false, null)));
        assertFalse(policy.allowed(context(Scene.BUSY, true, false, true, false, true, true, false, null)));
        assertFalse(policy.allowed(context(Scene.BUSY, true, false, false, true, true, true, false, null)));
        assertFalse(policy.allowed(context(Scene.BUSY, true, false, false, false, true, true, true, null)));
        OwnerConversation.Context noOwner = new OwnerConversation.Context(
                Scene.FREE, false, true, false, false, false, false, true, true, false, InteractionStyle.BALANCED);
        assertFalse(policy.allowed(noOwner), "an owner who is not present cannot hear a casual line");
        OwnerConversation.Context notFree = new OwnerConversation.Context(
                Scene.FREE, true, false, false, false, false, false, true, true, false, InteractionStyle.BALANCED);
        assertFalse(policy.allowed(notFree), "a hurt owner or open menu keeps the line back");
    }

    @Test
    void theStyleChoosesKindsAndTheirOrder() {
        assertTrue(OwnerConversation.styleAllows(InteractionStyle.CONCISE, OwnerConversation.Kind.SMALL_OBSERVATION));
        assertTrue(OwnerConversation.styleAllows(InteractionStyle.CONCISE, OwnerConversation.Kind.QUESTION));
        assertFalse(OwnerConversation.styleAllows(InteractionStyle.CONCISE, OwnerConversation.Kind.USEFUL_TIP));
        assertFalse(
                OwnerConversation.styleAllows(InteractionStyle.CONCISE, OwnerConversation.Kind.LIGHT_JOKE_OR_STORY));
        assertTrue(OwnerConversation.styleAllows(InteractionStyle.BALANCED, OwnerConversation.Kind.USEFUL_TIP));
        assertTrue(
                OwnerConversation.styleAllows(InteractionStyle.EXPRESSIVE, OwnerConversation.Kind.LIGHT_JOKE_OR_STORY));

        assertEquals(
                java.util.List.of(
                        OwnerConversation.Kind.QUESTION,
                        OwnerConversation.Kind.SMALL_OBSERVATION,
                        OwnerConversation.Kind.CASUAL_REMARK),
                OwnerConversation.preferredOrder(InteractionStyle.CONCISE, true));
        assertFalse(OwnerConversation.preferredOrder(InteractionStyle.CONCISE, false)
                .contains(OwnerConversation.Kind.QUESTION));
        assertEquals(
                OwnerConversation.Kind.CASUAL_REMARK,
                OwnerConversation.preferredOrder(InteractionStyle.EXPRESSIVE, true)
                        .getFirst());
        assertEquals(
                OwnerConversation.Kind.SMALL_OBSERVATION,
                OwnerConversation.preferredOrder(InteractionStyle.BALANCED, true)
                        .getFirst());
        assertFalse(OwnerConversation.preferredOrder(InteractionStyle.BALANCED, false)
                .contains(OwnerConversation.Kind.QUESTION));
    }

    @Test
    void perKindCooldownsKeepJokesAndTipsApartWithoutBlockingOtherKinds() {
        OwnerConversation policy = new OwnerConversation();
        OwnerConversation.Context context = working();
        assertTrue(policy.mayOpen(OwnerConversation.Kind.LIGHT_JOKE_OR_STORY, context, 1_000));
        policy.record(OwnerConversation.Kind.LIGHT_JOKE_OR_STORY, 1_000);
        assertFalse(policy.mayOpen(
                OwnerConversation.Kind.LIGHT_JOKE_OR_STORY,
                context,
                1_000 + OwnerConversation.JOKE_OR_STORY_GAP_TICKS - 1));
        assertTrue(policy.mayOpen(
                OwnerConversation.Kind.LIGHT_JOKE_OR_STORY,
                context,
                1_000 + OwnerConversation.JOKE_OR_STORY_GAP_TICKS));
        assertTrue(
                policy.mayOpen(OwnerConversation.Kind.SMALL_OBSERVATION, context, 1_010),
                "an observation is not held back by a joke");

        policy.record(OwnerConversation.Kind.USEFUL_TIP, 2_000);
        assertFalse(policy.mayOpen(
                OwnerConversation.Kind.USEFUL_TIP, context, 2_000 + OwnerConversation.TIP_GAP_TICKS - 1));
        assertTrue(policy.mayOpen(OwnerConversation.Kind.USEFUL_TIP, context, 2_000 + OwnerConversation.TIP_GAP_TICKS));

        policy.record(OwnerConversation.Kind.QUESTION, 5_000);
        assertFalse(policy.mayOpen(
                OwnerConversation.Kind.QUESTION, context, 5_000 + OwnerConversation.QUESTION_GAP_TICKS - 1));
        assertTrue(
                policy.mayOpen(OwnerConversation.Kind.QUESTION, context, 5_000 + OwnerConversation.QUESTION_GAP_TICKS));
    }

    @Test
    void conciseSpeechNeverSelectsTheKindsItsStyleExcludes() {
        OwnerConversation policy = new OwnerConversation();
        OwnerConversation.Context concise =
                context(Scene.BUSY, true, false, false, false, true, true, false, InteractionStyle.CONCISE);
        assertFalse(policy.mayOpen(OwnerConversation.Kind.LIGHT_JOKE_OR_STORY, concise, 10_000));
        assertFalse(policy.mayOpen(OwnerConversation.Kind.USEFUL_TIP, concise, 10_000));
        assertTrue(policy.mayOpen(OwnerConversation.Kind.SMALL_OBSERVATION, concise, 10_000));
    }

    @Test
    void recordingANewerTickOnlyMovesTheCooldownForward() {
        OwnerConversation policy = new OwnerConversation();
        policy.record(OwnerConversation.Kind.CASUAL_REMARK, 5_000);
        policy.record(OwnerConversation.Kind.CASUAL_REMARK, 4_000);
        assertEquals(5_000, policy.lastOpenedAt(OwnerConversation.Kind.CASUAL_REMARK));
    }
}
