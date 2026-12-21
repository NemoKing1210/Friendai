package dev.friendai.agent.turn;

import static org.junit.jupiter.api.Assertions.assertSame;

import dev.friendai.agent.llm.model.LlmResponse;
import dev.friendai.agent.llm.model.Message;
import dev.friendai.agent.llm.model.ToolSpec;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

class GatewayPortTest {
    private static LlmGateway named(String tag) {
        return new LlmGateway() {
            @Override
            public CompletableFuture<LlmResponse> complete(
                    String system, List<Message> messages, List<ToolSpec> tools) {
                return CompletableFuture.completedFuture(null);
            }

            @Override
            public String providerName() {
                return tag;
            }
        };
    }

    @Test
    void aPlainSupplierAnswersEveryPurposeWithTheSameGateway() {
        LlmGateway one = named("one");
        GatewayPort port = GatewayPort.of(() -> one);
        assertSame(one, port.forPurpose(GatewayPort.Purpose.WORK));
        assertSame(one, port.forPurpose(GatewayPort.Purpose.CHAT));
        assertSame(one, port.forPurpose(GatewayPort.Purpose.RECOVERY));
        assertSame(one, port.get(), "the supplier shape answers the work gateway");
    }

    @Test
    void aPortMayAnswerADifferentGatewayPerPurpose() {
        LlmGateway work = named("work");
        LlmGateway chat = named("chat");
        GatewayPort port = purpose -> purpose == GatewayPort.Purpose.CHAT ? chat : work;
        assertSame(chat, port.forPurpose(GatewayPort.Purpose.CHAT));
        assertSame(work, port.forPurpose(GatewayPort.Purpose.WORK));
        assertSame(work, port.forPurpose(GatewayPort.Purpose.RECOVERY));
        assertSame(work, port.get());
    }

    @Test
    void ofReturnsAnExistingPortUnchanged() {
        LlmGateway work = named("work");
        LlmGateway chat = named("chat");
        GatewayPort original = purpose -> purpose == GatewayPort.Purpose.CHAT ? chat : work;

        GatewayPort same = GatewayPort.of(original);

        assertSame(original, same, "an existing port is not wrapped");
        assertSame(chat, same.forPurpose(GatewayPort.Purpose.CHAT), "the port keeps its purpose routing");
    }
}
