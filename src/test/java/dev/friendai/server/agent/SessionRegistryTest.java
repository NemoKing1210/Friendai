package dev.friendai.server.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.StopReason;
import dev.friendai.agent.llm.model.Usage;
import dev.friendai.agent.plan.Planner;
import dev.friendai.agent.turn.LlmGateway;
import dev.friendai.agent.turn.Speaker;
import dev.friendai.features.memory.MemoryBook;
import dev.friendai.foundation.companion.CompanionId;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

/**
 * A body's settings reach the session its identity will use, whichever of the two provisional/real rows collected
 * them: the compatibility adapter may prepare the provisional row before the body exists, while a later owner-keyed
 * hook already resolves the real identity.
 */
class SessionRegistryTest {

    private static final LlmGateway GATEWAY = (system, messages, tools) ->
            CompletableFuture.completedFuture(new LlmResponse("", List.of(), StopReason.END, new Usage(0, 0)));

    private static CompanionSession newSession(CompanionId id, UUID owner) {
        return new CompanionSession(id, owner, new MemoryBook());
    }

    @Test
    void settingsSplitAcrossTheProvisionalAndRealRowsReachTheRealOne() {
        SessionRegistry registry = new SessionRegistry();
        UUID owner = UUID.randomUUID();
        CompanionId provisional = CompanionId.legacy(owner);
        CompanionId actual = CompanionId.create();
        Planner planner = input -> CompletableFuture.failedFuture(new IllegalStateException("planner is down"));
        registry.getOrCreate(provisional, id -> newSession(id, owner)).plannerOverride(planner);
        CompanionSession real = registry.getOrCreate(actual, id -> newSession(id, owner));
        UnaryOperator<Speaker> wrapper = inner -> new dev.friendai.testutil.RecordingSpeaker();
        real.gatewayOverride(GATEWAY);
        real.speakerWrapper(wrapper);

        registry.adopt(provisional, actual);

        CompanionSession adopted = registry.get(actual).orElseThrow();
        assertSame(real, adopted, "the real identity's session is the one the body attaches to");
        assertSame(planner, adopted.plannerOverride(), "a planner queued under the provisional identity is kept");
        assertSame(GATEWAY, adopted.gatewayOverride(), "a gateway set under the real identity is kept");
        assertSame(wrapper, adopted.speakerWrapper(), "a speaker wrapper set under the real identity is kept");
        assertTrue(registry.get(provisional).isEmpty(), "the provisional row is gone");
    }

    @Test
    void aLoneProvisionalRowMovesToTheRealIdentity() {
        SessionRegistry registry = new SessionRegistry();
        UUID owner = UUID.randomUUID();
        CompanionId provisional = CompanionId.legacy(owner);
        CompanionId actual = CompanionId.create();
        CompanionSession prepared = registry.getOrCreate(provisional, id -> newSession(id, owner));
        prepared.gatewayOverride(GATEWAY);

        registry.adopt(provisional, actual);

        assertSame(prepared, registry.get(actual).orElseThrow());
        assertEquals(actual, prepared.id(), "the session answers to the identity its body carries");
        assertSame(GATEWAY, prepared.gatewayOverride());
        assertTrue(registry.get(provisional).isEmpty());
    }

    @Test
    void anExistingSettingIsNotOverwrittenByASecondOne() {
        SessionRegistry registry = new SessionRegistry();
        UUID owner = UUID.randomUUID();
        CompanionId provisional = CompanionId.legacy(owner);
        CompanionId actual = CompanionId.create();
        LlmGateway provisionalGateway = GATEWAY;
        LlmGateway realGateway = (system, messages, tools) ->
                CompletableFuture.completedFuture(new LlmResponse("real", List.of(), StopReason.END, new Usage(0, 0)));
        registry.getOrCreate(provisional, id -> newSession(id, owner)).gatewayOverride(provisionalGateway);
        CompanionSession real = registry.getOrCreate(actual, id -> newSession(id, owner));
        real.gatewayOverride(realGateway);

        registry.adopt(provisional, actual);

        assertSame(realGateway, registry.get(actual).orElseThrow().gatewayOverride());
    }
}
