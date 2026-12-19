package dev.friendai.infrastructure.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.friendai.agent.llm.stream.SseFrames;
import dev.friendai.testutil.MockHttpServer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class HttpStreamingTransportTest {
    @Test
    void chunksArriveInOrderAndDecodeToText() throws Exception {
        try (MockHttpServer server = new MockHttpServer()) {
            server.enqueueStream(
                    200,
                    List.of(
                            "data: {\"choices\":[{\"delta\":{\"content\":\"Hel\"}}]}\n\n",
                            "data: {\"choices\":[{\"delta\":{\"content\":\"lo\"}}]}\n\ndata: [DONE]\n\n"));
            HttpStreamingTransport transport = new HttpStreamingTransport();
            List<byte[]> chunks = new CopyOnWriteArrayList<>();
            transport
                    .postStream(
                            server.baseUri().resolve("/v1/chat"),
                            Map.of("Authorization", "Bearer sk-secret"),
                            "{\"model\":\"m\"}",
                            chunks::add)
                    .get(5, TimeUnit.SECONDS);

            SseFrames sse = new SseFrames();
            List<String> payloads = new ArrayList<>();
            for (byte[] chunk : chunks) {
                for (SseFrames.Frame frame : sse.feed(chunk)) {
                    payloads.add(frame.data());
                }
            }
            for (SseFrames.Frame frame : sse.finish()) {
                payloads.add(frame.data());
            }

            assertEquals(3, payloads.size(), payloads.toString());
            assertTrue(payloads.get(0).contains("\"Hel\""), payloads.toString());
            assertTrue(payloads.get(1).contains("\"lo\""), payloads.toString());
            assertEquals("[DONE]", payloads.get(2));

            var request = server.requests().getFirst();
            assertEquals("Bearer sk-secret", request.header("authorization"));
            assertEquals("{\"model\":\"m\"}", request.body());
            assertFalse(request.body().contains("sk-secret"), "credentials never enter the body");
        }
    }

    @Test
    void aNon2xxStatusFailsTheFuture() {
        try (MockHttpServer server = new MockHttpServer()) {
            server.enqueue(401, "{}");
            HttpStreamingTransport transport = new HttpStreamingTransport();
            ExecutionException error = assertThrows(
                    ExecutionException.class,
                    () -> transport
                            .postStream(
                                    server.baseUri().resolve("/v1/chat"),
                                    Map.of("x-api-key", "secret"),
                                    "{}",
                                    chunk -> {})
                            .get(5, TimeUnit.SECONDS));
            assertTrue(error.getCause().getMessage().contains("401"));
        }
    }

    @Test
    void cancellationAbortsTheSubscription() {
        try (MockHttpServer server = new MockHttpServer()) {
            server.enqueueStreamDelayed(200, List.of("data: a\n\n", "data: b\n\n"), 200);
            HttpStreamingTransport transport = new HttpStreamingTransport();
            var future = transport.postStream(server.baseUri().resolve("/v1/chat"), Map.of(), "{}", chunk -> {});
            assertTrue(future.cancel(true));
            assertTrue(future.isCancelled());
        }
    }

    @Test
    void aConsumerFailureFailsTheFuture() {
        try (MockHttpServer server = new MockHttpServer()) {
            server.enqueueStream(200, List.of("data: x\n\n"));
            HttpStreamingTransport transport = new HttpStreamingTransport();
            ExecutionException error = assertThrows(
                    ExecutionException.class,
                    () -> transport
                            .postStream(server.baseUri().resolve("/v1/chat"), Map.of(), "{}", chunk -> {
                                throw new IllegalStateException("stop");
                            })
                            .get(5, TimeUnit.SECONDS));
            assertEquals("stop", error.getCause().getMessage());
        }
    }
}
