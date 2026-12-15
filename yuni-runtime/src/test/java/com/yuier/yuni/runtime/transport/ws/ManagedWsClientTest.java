package com.yuier.yuni.runtime.transport.ws;

import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ManagedWsClientTest {

    private MockWebServer server;
    private WsClientFactory factory;

    @AfterEach
    void tearDown() throws Exception {
        if (factory != null) {
            factory.close();
        }
        if (server != null) {
            server.shutdown();
        }
    }

    @Test
    void opensWithHeadersAndExchangesTextFrames() throws Exception {
        server = new MockWebServer();
        EchoServerListener serverListener = new EchoServerListener();
        server.enqueue(new MockResponse().withWebSocketUpgrade(serverListener));
        server.start();

        factory = new WsClientFactory();
        RecordingListener clientListener = new RecordingListener();
        WsClient client = factory.newClient(settings(server, "/api")
                .header("Authorization", "Bearer test-token")
                .header("X-Client", "yuni-test")
                .build(), clientListener);

        client.connect().get(3, TimeUnit.SECONDS);
        assertTrue(client.isOpen());
        assertEquals(WsConnectionState.OPEN, client.state());
        assertEquals(1, clientListener.openCount.get());
        assertTrue(serverListener.opened.await(1, TimeUnit.SECONDS));

        RecordedRequest handshake = server.takeRequest(1, TimeUnit.SECONDS);
        assertEquals("Bearer test-token", handshake.getHeader("Authorization"));
        assertEquals("yuni-test", handshake.getHeader("X-Client"));
        assertEquals("/api", handshake.getPath());

        client.send("hello").get(1, TimeUnit.SECONDS);
        assertEquals("echo:hello", clientListener.messages.poll(2, TimeUnit.SECONDS));

        client.close().get(3, TimeUnit.SECONDS);
        assertEquals(WsConnectionState.CLOSED, client.state());
        assertFalse(client.isOpen());
    }

    @Test
    void reconnectsAfterServerClosesAnEstablishedConnection() throws Exception {
        server = new MockWebServer();
        EchoServerListener serverListener = new EchoServerListener();
        server.enqueue(new MockResponse().withWebSocketUpgrade(serverListener));
        server.enqueue(new MockResponse().withWebSocketUpgrade(serverListener));
        server.start();

        factory = new WsClientFactory();
        RecordingListener clientListener = new RecordingListener();
        WsClient client = factory.newClient(settings(server, "/event")
                .reconnectInitialDelay(Duration.ofMillis(20))
                .reconnectMaxDelay(Duration.ofMillis(50))
                .reconnectMultiplier(1.0)
                .build(), clientListener);
        client.connect().get(3, TimeUnit.SECONDS);
        assertTrue(serverListener.opened.await(1, TimeUnit.SECONDS));

        serverListener.sockets.get(0).close(1000, "test cycle");

        assertTrue(clientListener.twoOpened.await(3, TimeUnit.SECONDS));
        assertTrue(await(() -> serverListener.sockets.size() == 2));
        assertTrue(await(client::isOpen));
        client.send("after reconnect").get(1, TimeUnit.SECONDS);
        assertEquals("echo:after reconnect", clientListener.messages.poll(2, TimeUnit.SECONDS));
        assertEquals(1, clientListener.closedCount.get());

        client.close().get(3, TimeUnit.SECONDS);
    }

    @Test
    void failsStartupWhenConnectionCannotOpenBeforeDeadline() throws Exception {
        server = new MockWebServer();
        server.setDispatcher(new Dispatcher() {
            @NotNull
            @Override
            public MockResponse dispatch(@NotNull RecordedRequest request) {
                return new MockResponse().setResponseCode(503);
            }
        });
        server.start();

        factory = new WsClientFactory();
        WsClient client = factory.newClient(settings(server, "/api")
                .connectTimeout(Duration.ofMillis(200))
                .startupTimeout(Duration.ofMillis(180))
                .reconnectInitialDelay(Duration.ofMillis(15))
                .reconnectMaxDelay(Duration.ofMillis(30))
                .reconnectMultiplier(1.0)
                .build(), new RecordingListener());

        ExecutionException failure = assertThrows(ExecutionException.class,
                () -> client.connect().get(3, TimeUnit.SECONDS));
        assertInstanceOf(WsClientException.class, failure.getCause());
        assertTrue(await(() -> client.state() == WsConnectionState.CLOSED));
        assertFalse(client.isOpen());
        assertTrue(server.getRequestCount() >= 2, "启动期限内应尝试重连");
        client.close().get(1, TimeUnit.SECONDS);
        assertEquals(WsConnectionState.CLOSED, client.state());
    }

    @Test
    void rejectsSendBeforeConnectionAndAfterClose() {
        factory = new WsClientFactory();
        WsClient client = factory.newClient(
                WsClientSettings.builder("ws://127.0.0.1:1/api").build(),
                new RecordingListener());

        CompletionException beforeConnect = assertThrows(CompletionException.class,
                () -> client.send("too early").join());
        assertInstanceOf(WsClientException.class, beforeConnect.getCause());

        client.close().join();
        assertEquals(WsConnectionState.CLOSED, client.state());
        CompletionException afterClose = assertThrows(CompletionException.class,
                () -> client.send("too late").join());
        assertInstanceOf(WsClientException.class, afterClose.getCause());
    }

    @Test
    void closingAnOpenClientReachesClosedAndDoesNotReconnect() throws Exception {
        server = new MockWebServer();
        EchoServerListener serverListener = new EchoServerListener();
        server.enqueue(new MockResponse().withWebSocketUpgrade(serverListener));
        server.start();

        factory = new WsClientFactory();
        RecordingListener clientListener = new RecordingListener();
        WsClient client = factory.newClient(settings(server, "/event")
                .reconnectInitialDelay(Duration.ofMillis(10))
                .reconnectMaxDelay(Duration.ofMillis(20))
                .build(), clientListener);
        client.connect().get(3, TimeUnit.SECONDS);
        assertTrue(serverListener.opened.await(1, TimeUnit.SECONDS));

        client.close().get(3, TimeUnit.SECONDS);
        assertEquals(WsConnectionState.CLOSED, client.state());
        int requestsAtClose = server.getRequestCount();
        Thread.sleep(120);
        assertEquals(requestsAtClose, server.getRequestCount());
        assertEquals(1, clientListener.openCount.get());
    }

    private static WsClientSettings.Builder settings(MockWebServer server, String path) {
        String httpUrl = server.url(path).toString();
        return WsClientSettings.builder("ws" + httpUrl.substring("http".length()))
                .pingInterval(Duration.ofSeconds(5))
                .connectTimeout(Duration.ofSeconds(2))
                .startupTimeout(Duration.ofSeconds(3))
                .closeTimeout(Duration.ofSeconds(1));
    }

    private static boolean await(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            Thread.sleep(10);
        }
        return condition.getAsBoolean();
    }

    private static final class RecordingListener implements WsClientListener {

        private final java.util.concurrent.atomic.AtomicInteger openCount =
                new java.util.concurrent.atomic.AtomicInteger();
        private final java.util.concurrent.atomic.AtomicInteger closedCount =
                new java.util.concurrent.atomic.AtomicInteger();
        private final CountDownLatch twoOpened = new CountDownLatch(2);
        private final BlockingQueue<String> messages = new LinkedBlockingQueue<>();

        @Override
        public void onOpen(WsClient client) {
            openCount.incrementAndGet();
            twoOpened.countDown();
        }

        @Override
        public void onText(WsClient client, String text) {
            messages.add(text);
        }

        @Override
        public void onClosed(WsClient client, int code, String reason) {
            closedCount.incrementAndGet();
        }

        @Override
        public void onFailure(WsClient client, Throwable cause) {
        }
    }

    private static final class EchoServerListener extends WebSocketListener {

        private final CountDownLatch opened = new CountDownLatch(1);
        private final List<WebSocket> sockets = new CopyOnWriteArrayList<>();

        @Override
        public void onOpen(@NotNull WebSocket webSocket, @NotNull Response response) {
            sockets.add(webSocket);
            opened.countDown();
        }

        @Override
        public void onMessage(@NotNull WebSocket webSocket, @NotNull String text) {
            webSocket.send("echo:" + text);
        }

        @Override
        public void onClosing(@NotNull WebSocket webSocket, int code, @NotNull String reason) {
            webSocket.close(code, reason);
        }

        @Override
        public void onFailure(@NotNull WebSocket webSocket, @NotNull Throwable t, @Nullable Response response) {
        }
    }
}
