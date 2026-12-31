package com.yuier.yuni.adapter.onebot.transport;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuier.yuni.adapter.config.OneBotProperties;
import com.yuier.yuni.adapter.onebot.transport.ws.OneBotWsTransport;
import com.yuier.yuni.core.bot.JsonCodec;
import com.yuier.yuni.runtime.transport.ws.WsClientFactory;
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
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OneBotWsTransportTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final JsonCodec jsonCodec = new JsonCodec(objectMapper);
    private MockWebServer server;
    private WsClientFactory factory;
    private OneBotWsTransport transport;
    private ExecutorService callers;

    @AfterEach
    void tearDown() throws Exception {
        if (transport != null) {
            transport.close();
        }
        if (factory != null) {
            factory.close();
        }
        if (callers != null) {
            callers.shutdownNow();
        }
        if (server != null) {
            server.shutdown();
        }
    }

    @Test
    void connectsApiAndEventSocketsAndRunsRequestResponse() throws Exception {
        ApiServer api = new ApiServer();
        EventServer events = new EventServer();
        startServer(api, events);

        BlockingQueue<String> receivedEvents = new LinkedBlockingQueue<>();
        transport.setMessageConsumer(receivedEvents::add);
        transport.connect().get(3, TimeUnit.SECONDS);

        assertTrue(transport.isConnected());
        assertTrue(api.opened.await(1, TimeUnit.SECONDS));
        assertTrue(events.opened.await(1, TimeUnit.SECONDS));
        assertTrue(await(() -> recordedPaths().containsAll(List.of("/api", "/event"))));
        assertTrue(api.requestHeaders.stream().allMatch(value -> value.equals("Bearer test-token")));
        assertTrue(events.requestHeaders.stream().allMatch(value -> value.equals("Bearer test-token")));

        events.sockets.get(0).send("{\"post_type\":\"meta_event\"}");
        assertEquals("{\"post_type\":\"meta_event\"}", receivedEvents.poll(2, TimeUnit.SECONDS));

        String response = transport.sendApiRequest("get_login_info", Map.of());
        Map<?, ?> parsed = objectMapper.readValue(response, Map.class);
        assertEquals(0, ((Number) parsed.get("retcode")).intValue());
        assertEquals("test-bot", ((Map<?, ?>) parsed.get("data")).get("nickname"));
        assertEquals(1, api.requestCount("get_login_info"));

        transport.disconnect().get(3, TimeUnit.SECONDS);
        assertFalse(transport.isConnected());
    }

    @Test
    void surfacesOneBotErrorResponse() throws Exception {
        ApiServer api = new ApiServer();
        startServer(api, new EventServer());
        transport.connect().get(3, TimeUnit.SECONDS);

        RuntimeException failure = assertThrows(RuntimeException.class,
                () -> transport.sendApiRequest("fail", Map.of()));
        assertTrue(failure.getMessage().contains("retcode=100"));
        assertEquals(1, api.requestCount("fail"));
    }

    @Test
    void failsPendingRequestWhenConnectionDropsAndDoesNotResendIt() throws Exception {
        ApiServer api = new ApiServer();
        EventServer events = new EventServer();
        startServer(api, events);
        transport.connect().get(3, TimeUnit.SECONDS);
        assertTrue(api.opened.await(1, TimeUnit.SECONDS));

        callers = Executors.newSingleThreadExecutor();
        CompletableFuture<String> blockedCall = CompletableFuture.supplyAsync(
                () -> transport.sendApiRequest("wait_for_me", Map.of()), callers);
        assertTrue(api.waiting.await(2, TimeUnit.SECONDS));

        api.sockets.get(0).close(1000, "server cycle");

        ExecutionException failure = assertThrows(ExecutionException.class,
                () -> blockedCall.get(3, TimeUnit.SECONDS));
        assertTrue(failure.getCause().getMessage().contains("连接已关闭"));
        assertTrue(await(() -> api.sockets.size() >= 2 && transport.isConnected()),
                "API 连接应自动重连且 /event 不应被重启");
        assertEquals(1, events.sockets.size());
        assertEquals(1, api.requestCount("wait_for_me"), "已经交给旧连接的请求不能由传输层自动重发");

        String response = transport.sendApiRequest("get_login_info", Map.of());
        assertEquals(0, objectMapper.readTree(response).path("retcode").asInt());
    }

    @Test
    void timesOutWithoutResendingApiRequest() throws Exception {
        ApiServer api = new ApiServer();
        startServer(api, new EventServer());
        OneBotProperties properties = createProperties();
        properties.getWs().setTimeout(150);
        transport = new OneBotWsTransport(properties, jsonCodec, factory);
        transport.connect().get(3, TimeUnit.SECONDS);

        RuntimeException failure = assertThrows(RuntimeException.class,
                () -> transport.sendApiRequest("wait_for_me", Map.of()));
        assertTrue(failure.getMessage().contains("请求超时"));
        assertEquals(1, api.requestCount("wait_for_me"));
    }

    private void startServer(ApiServer api, EventServer events) throws Exception {
        server = new MockWebServer();
        server.setDispatcher(new Dispatcher() {
            @NotNull
            @Override
            public MockResponse dispatch(@NotNull RecordedRequest request) {
                if ("/api".equals(request.getPath())) {
                    api.requestHeaders.add(String.valueOf(request.getHeader("Authorization")));
                    return new MockResponse().withWebSocketUpgrade(api);
                }
                if ("/event".equals(request.getPath())) {
                    events.requestHeaders.add(String.valueOf(request.getHeader("Authorization")));
                    return new MockResponse().withWebSocketUpgrade(events);
                }
                return new MockResponse().setResponseCode(404);
            }
        });
        server.start();
        factory = new WsClientFactory();
        transport = new OneBotWsTransport(createProperties(), jsonCodec, factory);
    }

    private OneBotProperties createProperties() {
        String httpUrl = server.url("/").toString();
        OneBotProperties properties = new OneBotProperties();
        properties.setToken("test-token");
        properties.getWs().setUrl("ws" + httpUrl.substring("http".length()));
        properties.getWs().setHeartbeatInterval(5000);
        properties.getWs().setTimeout(1000);
        properties.getWs().setReconnectWaitSeconds(3);
        return properties;
    }

    private List<String> recordedPaths() {
        List<String> paths = new CopyOnWriteArrayList<>();
        for (int i = 0; i < server.getRequestCount(); i++) {
            try {
                RecordedRequest request = server.takeRequest(0, TimeUnit.MILLISECONDS);
                if (request != null) {
                    paths.add(request.getPath());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        return paths;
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

    private final class ApiServer extends WebSocketListener {

        private final List<WebSocket> sockets = new CopyOnWriteArrayList<>();
        private final List<String> requestHeaders = new CopyOnWriteArrayList<>();
        private final AtomicInteger loginRequests = new AtomicInteger();
        private final AtomicInteger failRequests = new AtomicInteger();
        private final AtomicInteger waitingRequests = new AtomicInteger();
        private final CountDownLatch opened = new CountDownLatch(1);
        private final CountDownLatch waiting = new CountDownLatch(1);

        @Override
        public void onOpen(@NotNull WebSocket webSocket, @NotNull Response response) {
            sockets.add(webSocket);
            opened.countDown();
        }

        @Override
        public void onMessage(@NotNull WebSocket webSocket, @NotNull String text) {
            try {
                Map<?, ?> request = objectMapper.readValue(text, Map.class);
                String action = String.valueOf(request.get("action"));
                String echo = String.valueOf(request.get("echo"));
                switch (action) {
                    case "get_login_info" -> {
                        loginRequests.incrementAndGet();
                        webSocket.send("{\"status\":\"ok\",\"retcode\":0,\"data\":{\"user_id\":1,\"nickname\":\"test-bot\"},\"echo\":\""
                                + echo + "\"}");
                    }
                    case "fail" -> {
                        failRequests.incrementAndGet();
                        webSocket.send("{\"status\":\"failed\",\"retcode\":100,\"data\":null,\"echo\":\""
                                + echo + "\"}");
                    }
                    case "wait_for_me" -> {
                        waitingRequests.incrementAndGet();
                        waiting.countDown();
                    }
                    default -> webSocket.send("{\"status\":\"failed\",\"retcode\":1404,\"data\":null,\"echo\":\""
                            + echo + "\"}");
                }
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        int requestCount(String action) {
            return switch (action) {
                case "get_login_info" -> loginRequests.get();
                case "fail" -> failRequests.get();
                case "wait_for_me" -> waitingRequests.get();
                default -> throw new IllegalArgumentException(action);
            };
        }

        @Override
        public void onClosing(@NotNull WebSocket webSocket, int code, @NotNull String reason) {
            webSocket.close(1000, null);
        }

        @Override
        public void onFailure(@NotNull WebSocket webSocket, @NotNull Throwable t, @Nullable Response response) {
        }
    }

    private static final class EventServer extends WebSocketListener {

        private final List<WebSocket> sockets = new CopyOnWriteArrayList<>();
        private final List<String> requestHeaders = new CopyOnWriteArrayList<>();
        private final CountDownLatch opened = new CountDownLatch(1);

        @Override
        public void onOpen(@NotNull WebSocket webSocket, @NotNull Response response) {
            sockets.add(webSocket);
            opened.countDown();
        }

        @Override
        public void onClosing(@NotNull WebSocket webSocket, int code, @NotNull String reason) {
            webSocket.close(1000, null);
        }
    }
}
