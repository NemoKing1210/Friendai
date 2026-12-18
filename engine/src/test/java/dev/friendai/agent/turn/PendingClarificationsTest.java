package dev.friendai.agent.turn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.features.conversation.AudienceOrigin;
import dev.friendai.foundation.conversation.Audience;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PendingClarificationsTest {
    private static final UUID OWNER = UUID.randomUUID();
    private static final UUID OTHER = UUID.randomUUID();
    private static final Audience PUBLIC = AudienceOrigin.of(false);
    private static final Audience PRIVATE = AudienceOrigin.of(true);

    private static BrainEvent.PlayerSaid said(UUID owner, String text) {
        return new BrainEvent.PlayerSaid(owner, "owner", text, BrainEvent.Source.CHAT);
    }

    @Test
    void aShortReplyConsumesOneEarlierQuestion() {
        PendingClarifications pending = new PendingClarifications();
        pending.remember(OWNER, PUBLIC, "Oak or spruce?", 1_000);
        assertEquals(Optional.of("Oak or spruce?"), pending.takeContext(said(OWNER, "spruce"), 2_000));
        assertTrue(pending.takeContext(said(OWNER, "spruce"), 3_000).isEmpty());
    }

    @Test
    void ownerAndAudienceBoundariesKeepQuestionsPrivate() {
        PendingClarifications pending = new PendingClarifications();
        pending.remember(OWNER, PRIVATE, "Which chest?", 1_000);
        assertTrue(pending.takeContext(said(OWNER, "left"), 2_000).isEmpty());
        assertTrue(pending.takeContext(said(OTHER, "left"), 2_000).isEmpty());
        pending.remember(OWNER, PRIVATE, "Which chest?", 3_000);
        var voice = new BrainEvent.PlayerSaid(OWNER, "owner", "left", BrainEvent.Source.VOICE);
        assertEquals(Optional.of("Which chest?"), pending.takeContext(voice, 4_000));
    }

    @Test
    void aLongNewOrderClearsStaleQuestionsAndExpiryDropsThem() {
        PendingClarifications pending = new PendingClarifications(10_000);
        pending.remember(OWNER, PUBLIC, "Which chest?", 1_000);
        assertTrue(pending.takeContext(
                        said(
                                OWNER,
                                "go and build a very long new order that is not an answer to your earlier question at all, please use the left chest"),
                        2_000)
                .isEmpty());
        pending.remember(OWNER, PUBLIC, "Which tree?", 20_000);
        assertTrue(pending.takeContext(said(OWNER, "spruce"), 40_000).isEmpty());
    }

    @Test
    void aSettledReplyClearsQuestionsForThatAudienceOnly() {
        PendingClarifications pending = new PendingClarifications();
        pending.remember(OWNER, PUBLIC, "Oak or spruce?", 1_000);
        pending.remember(OWNER, PUBLIC, "Which chest?", 1_100);
        pending.remember(OWNER, PRIVATE, "Which door?", 1_200);
        pending.clear(OWNER, PUBLIC);
        assertTrue(pending.takeContext(said(OWNER, "spruce"), 2_000).isEmpty());
        assertEquals(
                Optional.of("Which door?"),
                pending.takeContext(new BrainEvent.PlayerSaid(OWNER, "owner", "left", BrainEvent.Source.VOICE), 2_100));
    }

    @Test
    void severalOpenQuestionsArePresentedTogetherInsteadOfGuessing() {
        PendingClarifications pending = new PendingClarifications();
        pending.remember(OWNER, PUBLIC, "Oak or spruce?", 1_000);
        pending.remember(OWNER, PUBLIC, "Which chest?", 2_000);
        String context = pending.takeContext(said(OWNER, "left"), 3_000).orElseThrow();
        assertTrue(context.contains("multiple open questions"));
        assertTrue(context.contains("Oak or spruce?") && context.contains("Which chest?"), context);
        assertTrue(pending.takeContext(said(OWNER, "left"), 4_000).isEmpty());
    }
}
