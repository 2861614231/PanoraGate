package com.panora.gate.web.fortress.desktop;

import com.panora.gate.fortress.protocol.rdp.RdpProperties;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class WebSocketDesktopClientChannelTest {
    @Test
    void rdpSplitsFullHdRecordIntoCompleteMessagesWithoutChangingItsBytes() throws Exception {
        byte[] payload = new byte[8_294_480];
        for (int i = 0; i < payload.length; i++) payload[i] = (byte) (i * 31);

        for (int limit : new int[]{64 * 1024, 128 * 1024, 8 * 1024 * 1024, 64 * 1024 * 1024}) {
            Fixture fixture = new Fixture();
            fixture.rdpChannel(limit).sendBinary(payload);

            ByteArrayOutputStream restored = new ByteArrayOutputStream(payload.length);
            assertEquals((payload.length + limit - 1) / limit, fixture.messages.size(), "Chunk size " + limit);
            for (WebSocketMessage<?> message : fixture.messages) {
                assertInstanceOf(BinaryMessage.class, message);
                assertTrue(message.isLast(), "Every chunk is an independent complete message");
                assertTrue(message.getPayloadLength() > 0 && message.getPayloadLength() <= limit);
                restored.write(bytes((BinaryMessage) message));
            }
            assertArrayEquals(payload, restored.toByteArray(), "Chunk size " + limit);
        }
    }

    @Test
    void existingVncConstructorKeepsOneBinaryMessagePerRecord() throws Exception {
        Fixture fixture = new Fixture();
        byte[] payload = new byte[128 * 1024];
        WebSocketDesktopClientChannel channel = new WebSocketDesktopClientChannel(fixture.session, 10_000, 16 * 1024 * 1024);

        channel.sendBinary(payload);

        assertEquals(1, fixture.messages.size());
        assertArrayEquals(payload, bytes((BinaryMessage) fixture.messages.getFirst()));
    }

    @Test
    void binaryRecordCannotBeInterleavedWithConcurrentControlOrAnotherRecord() throws Exception {
        Fixture fixture = new Fixture();
        fixture.firstSendEntered = new CountDownLatch(1);
        fixture.releaseFirstSend = new CountDownLatch(1);
        WebSocketDesktopClientChannel channel = fixture.rdpChannel();
        byte[] first = new byte[RdpProperties.DEFAULT_WEBSOCKET_BINARY_CHUNK_BYTES * 2 + 17];
        byte[] second = new byte[RdpProperties.DEFAULT_WEBSOCKET_BINARY_CHUNK_BYTES + 7];
        java.util.Arrays.fill(first, (byte) 1);
        java.util.Arrays.fill(second, (byte) 2);
        CountDownLatch othersAttempted = new CountDownLatch(2);
        CountDownLatch othersReturned = new CountDownLatch(2);
        var executor = Executors.newFixedThreadPool(3);
        try {
            var firstSend = executor.submit(() -> { channel.sendBinary(first); return null; });
            assertTrue(fixture.firstSendEntered.await(5, TimeUnit.SECONDS));
            var textSend = executor.submit(() -> {
                othersAttempted.countDown();
                channel.sendText("control");
                othersReturned.countDown();
                return null;
            });
            var secondSend = executor.submit(() -> {
                othersAttempted.countDown();
                channel.sendBinary(second);
                othersReturned.countDown();
                return null;
            });
            assertTrue(othersAttempted.await(5, TimeUnit.SECONDS));
            assertFalse(othersReturned.await(100, TimeUnit.MILLISECONDS), "Other sends wait for the complete record");
            fixture.releaseFirstSend.countDown();
            firstSend.get(5, TimeUnit.SECONDS);
            textSend.get(5, TimeUnit.SECONDS);
            secondSend.get(5, TimeUnit.SECONDS);

            assertEquals(6, fixture.messages.size());
            for (int i = 0; i < 3; i++) {
                assertInstanceOf(BinaryMessage.class, fixture.messages.get(i));
                for (byte value : bytes((BinaryMessage) fixture.messages.get(i))) assertEquals(1, value);
            }
            int secondStart = fixture.messages.get(3) instanceof TextMessage ? 4 : 3;
            assertInstanceOf(TextMessage.class, fixture.messages.get(secondStart == 4 ? 3 : 5));
            for (int i = secondStart; i < secondStart + 2; i++) {
                assertInstanceOf(BinaryMessage.class, fixture.messages.get(i));
                for (byte value : bytes((BinaryMessage) fixture.messages.get(i))) assertEquals(2, value);
            }
        } finally {
            fixture.releaseFirstSend.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void sendFailureStopsTheRecordAndPropagatesToTheDurableStream() {
        Fixture fixture = new Fixture();
        fixture.failSend = 2;
        byte[] payload = new byte[RdpProperties.DEFAULT_WEBSOCKET_BINARY_CHUNK_BYTES * 3];

        IOException failure = assertThrows(IOException.class, () -> fixture.rdpChannel().sendBinary(payload));

        assertEquals("transport failure", failure.getMessage());
        assertEquals(2, fixture.sendCount.get());
        assertEquals(1, fixture.messages.size(), "No later chunks are sent after transport failure");
    }

    @Test
    void closingApplicationSessionStopsRemainingChunksEvenWhenSocketStaysOpen() {
        Fixture fixture = new Fixture();
        var channel = new WebSocketDesktopClientChannel(fixture.session, 1024,
                () -> fixture.sendCount.get() == 0, () -> {});
        assertThrows(IOException.class, () -> channel.sendBinary(new byte[4096]));
        assertEquals(1, fixture.messages.size());
        assertThrows(IOException.class, () -> channel.sendText("late control"));
        assertEquals(1, fixture.messages.size());
    }

    private static byte[] bytes(BinaryMessage message) {
        ByteBuffer buffer = message.getPayload().duplicate();
        byte[] value = new byte[buffer.remaining()];
        buffer.get(value);
        return value;
    }

    private static final class Fixture {
        final List<WebSocketMessage<?>> messages = new ArrayList<>();
        final AtomicInteger sendCount = new AtomicInteger();
        int failSend;
        CountDownLatch firstSendEntered;
        CountDownLatch releaseFirstSend;
        final WebSocketSession session = (WebSocketSession) Proxy.newProxyInstance(
                WebSocketSession.class.getClassLoader(), new Class<?>[]{WebSocketSession.class}, (proxy, method, args) -> {
                    return switch (method.getName()) {
                        case "isOpen" -> true;
                        case "getId" -> "fixture";
                        case "sendMessage" -> {
                            int count = sendCount.incrementAndGet();
                            if (count == failSend) throw new IOException("transport failure");
                            if (count == 1 && firstSendEntered != null) {
                                firstSendEntered.countDown();
                                if (!releaseFirstSend.await(5, TimeUnit.SECONDS)) throw new IOException("Test send timed out");
                            }
                            WebSocketMessage<?> message = (WebSocketMessage<?>) args[0];
                            if (message instanceof BinaryMessage binary)
                                messages.add(new BinaryMessage(bytes(binary), binary.isLast()));
                            else messages.add(message);
                            yield null;
                        }
                        case "toString" -> "fixture";
                        default -> null;
                    };
                });

        WebSocketDesktopClientChannel rdpChannel() {
            return rdpChannel(RdpProperties.DEFAULT_WEBSOCKET_BINARY_CHUNK_BYTES);
        }

        WebSocketDesktopClientChannel rdpChannel(int binaryChunkBytes) {
            return new WebSocketDesktopClientChannel(session, 10_000, 16 * 1024 * 1024,
                    binaryChunkBytes);
        }
    }
}
