package com.yuier.yuni.adapter.onebot.transport.ws;

import com.yuier.yuni.adapter.config.OneBotProperties;
import com.yuier.yuni.adapter.onebot.transport.OneBotTransport;
import com.yuier.yuni.core.bot.JsonCodec;
import com.yuier.yuni.runtime.transport.ws.WsClient;
import com.yuier.yuni.runtime.transport.ws.WsClientFactory;
import com.yuier.yuni.runtime.transport.ws.WsClientListener;
import com.yuier.yuni.runtime.transport.ws.WsClientSettings;
import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/**
 * OneBot v11 的 WebSocket 传输实现。
 *
 * <p>本类只负责 OneBot 的协议语义：连接 {@code /api} 和 {@code /event} 两个端点，
 * 用 echo 匹配请求和响应，以及把事件文本转交给适配器监听器。WebSocket 的建连、
 * 心跳、断线重连和关闭由宿主管理的 {@link WsClient} 完成。</p>
 */
@Slf4j
public class OneBotWsTransport implements OneBotTransport, AutoCloseable {

    private final OneBotProperties properties;
    private final JsonCodec jsonCodec;
    private final WsClientFactory wsClientFactory;
    private final Object lifecycleLock = new Object();
    private final Map<String, PendingRequest> pendingRequests = new ConcurrentHashMap<>();

    private volatile Consumer<String> wsMessageConsumer;
    private volatile WsClient apiClient;
    private volatile WsClient eventClient;
    private volatile CompletableFuture<Void> startup;
    private volatile CompletableFuture<Void> shutdown;
    private volatile boolean started;
    private volatile boolean closed;

    public OneBotWsTransport(OneBotProperties properties,
                             JsonCodec jsonCodec,
                             WsClientFactory wsClientFactory) {
        this.properties = properties;
        this.jsonCodec = jsonCodec;
        this.wsClientFactory = wsClientFactory;
    }

    @Override
    public CompletableFuture<Void> connect() {
        CompletableFuture<Void> newStartup;
        synchronized (lifecycleLock) {
            if (closed) {
                return CompletableFuture.failedFuture(new IllegalStateException("OneBot WS 传输层已关闭"));
            }
            if (started) {
                return startup;
            }
            started = true;

            WsClient api = wsClientFactory.newClient(settings("/api"), new ApiListener());
            WsClient event = wsClientFactory.newClient(settings("/event"), new EventListener());
            apiClient = api;
            eventClient = event;
            newStartup = api.connect().thenCombine(event.connect(), (apiReady, eventReady) -> (Void) null);
            startup = newStartup;
        }

        newStartup.whenComplete((ignored, error) -> {
            if (error != null) {
                log.warn("[OneBotWsTransport] WebSocket 启动失败: {}", rootMessage(error));
                disconnect();
            } else {
                log.info("[OneBotWsTransport] OneBot WS 传输层已就绪");
            }
        });
        return newStartup;
    }

    @Override
    public CompletableFuture<Void> disconnect() {
        WsClient api;
        WsClient event;
        synchronized (lifecycleLock) {
            closed = true;
            if (shutdown != null) {
                return shutdown;
            }
            shutdown = new CompletableFuture<>();
            api = apiClient;
            event = eventClient;
        }
        failAllPending("传输层断开连接");
        if (api == null && event == null) {
            shutdown.complete(null);
            return shutdown;
        }
        CompletableFuture<Void> apiClosed = api != null ? api.close() : CompletableFuture.completedFuture(null);
        CompletableFuture<Void> eventClosed = event != null ? event.close() : CompletableFuture.completedFuture(null);
        apiClosed.thenCombine(eventClosed, (left, right) -> (Void) null)
                .whenComplete((ignored, error) -> {
                    if (error == null) {
                        log.info("[OneBotWsTransport] OneBot WS 传输层已断开");
                        shutdown.complete(null);
                    } else {
                        log.warn("[OneBotWsTransport] 关闭连接时发生错误: {}", rootMessage(error));
                        shutdown.completeExceptionally(error);
                    }
                });
        return shutdown;
    }

    @Override
    public String sendApiRequest(String action, Map<String, Object> params) {
        WsClient api = apiClient;
        if (closed || api == null || !api.isOpen()) {
            throw new IllegalStateException("OneBot WebSocket API 尚未连接: action=" + action);
        }

        Map<String, Object> request = new LinkedHashMap<>();
        request.put("action", action);
        request.put("params", params != null ? params : Map.of());
        String echo = UUID.randomUUID().toString();
        request.put("echo", echo);
        String requestJson = jsonCodec.toJson(request);

        CompletableFuture<String> response = new CompletableFuture<>();
        PendingRequest pending = new PendingRequest(response);
        pendingRequests.put(echo, pending);
        response.whenComplete((ignored, error) -> pendingRequests.remove(echo, pending));

        api.send(requestJson).whenComplete((ignored, error) -> {
            if (error != null) {
                Throwable cause = unwrap(error);
                pendingRequests.remove(echo, pending);
                response.completeExceptionally(new RuntimeException(
                        "发送 OneBot API 请求失败: action=" + action + ", " + cause.getMessage(), cause));
            }
        });

        try {
            // orTimeout 是对响应完成阶段的期限约束，不会在超时后替调用方重发请求。
            return response.orTimeout(Math.max(1, properties.getWsTimeout()), TimeUnit.MILLISECONDS).join();
        } catch (CompletionException e) {
            Throwable cause = unwrap(e);
            if (cause instanceof TimeoutException) {
                throw new RuntimeException("OneBot API 请求超时: action=" + action, cause);
            }
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new RuntimeException("OneBot API 请求失败: action=" + action + ", " + cause.getMessage(), cause);
        }
    }

    @Override
    public void setMessageConsumer(Consumer<String> wsMessageConsumer) {
        this.wsMessageConsumer = wsMessageConsumer;
    }

    @Override
    public boolean isConnected() {
        WsClient api = apiClient;
        WsClient event = eventClient;
        return !closed && api != null && event != null && api.isOpen() && event.isOpen();
    }

    @Override
    public void close() {
        try {
            disconnect().get(5, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            log.warn("[OneBotWsTransport] 等待关闭超时");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.warn("[OneBotWsTransport] 关闭失败: {}", e.getMessage());
        }
    }

    private WsClientSettings settings(String path) {
        WsClientSettings.Builder builder = WsClientSettings.builder(properties.getWsUrl() + path)
                .pingInterval(Duration.ofMillis(Math.max(1, properties.getWsHeartbeatInterval())))
                .startupTimeout(Duration.ofSeconds(Math.max(1, properties.getWsReconnectWaitSeconds())))
                .reconnectInitialDelay(Duration.ofMillis(Math.min(500,
                        Math.max(1, properties.getWsReconnectWaitSeconds() * 1000L))))
                .reconnectMaxDelay(Duration.ofSeconds(Math.max(1, properties.getWsReconnectWaitSeconds())));
        String token = properties.getToken();
        if (token != null && !token.isBlank()) {
            builder.header("Authorization", "Bearer " + token);
        }
        return builder.build();
    }

    private void failAllPending(String reason) {
        pendingRequests.forEach((echo, pending) -> {
            if (pendingRequests.remove(echo, pending)) {
                pending.response.completeExceptionally(new RuntimeException(reason + ", echo=" + echo));
            }
        });
    }

    private static Throwable unwrap(Throwable error) {
        Throwable current = error;
        while ((current instanceof CompletionException || current instanceof java.util.concurrent.ExecutionException)
                && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    private static String rootMessage(Throwable error) {
        Throwable cause = unwrap(error);
        return cause.getMessage() != null ? cause.getMessage() : cause.getClass().getSimpleName();
    }

    private final class ApiListener implements WsClientListener {

        @Override
        public void onOpen(WsClient client) {
            log.info("[OneBotWsTransport] /api 连接已打开");
        }

        @Override
        public void onText(WsClient client, String text) {
            try {
                Map<?, ?> response = jsonCodec.fromJson(text, Map.class);
                Object echoValue = response.get("echo");
                if (echoValue == null) {
                    log.debug("[OneBotWsTransport] /api 收到无 echo 的文本，已忽略");
                    return;
                }
                PendingRequest pending = pendingRequests.remove(String.valueOf(echoValue));
                if (pending == null) {
                    log.debug("[OneBotWsTransport] 收到没有等待者的 API 响应: echo={}", echoValue);
                    return;
                }
                int retcode = response.get("retcode") instanceof Number number ? number.intValue() : -1;
                if (retcode == 0) {
                    pending.response.complete(text);
                } else {
                    pending.response.completeExceptionally(new RuntimeException(
                            "OneBot API 返回错误: status=" + response.get("status") + ", retcode=" + retcode));
                }
            } catch (Exception e) {
                log.warn("[OneBotWsTransport] /api 响应解析失败: {}", e.getMessage());
            }
        }

        @Override
        public void onClosed(WsClient client, int code, String reason) {
            log.info("[OneBotWsTransport] /api 连接已关闭: code={}, reason={}", code, reason);
            failAllPending("OneBot API 连接已关闭: code=" + code);
        }

        @Override
        public void onFailure(WsClient client, Throwable cause) {
            log.warn("[OneBotWsTransport] /api 连接失败: {}", rootMessage(cause));
            failAllPending("OneBot API 连接失败: " + rootMessage(cause));
        }
    }

    private final class EventListener implements WsClientListener {

        @Override
        public void onOpen(WsClient client) {
            log.info("[OneBotWsTransport] /event 连接已打开");
        }

        @Override
        public void onText(WsClient client, String text) {
            Consumer<String> callback = wsMessageConsumer;
            if (callback == null) {
                log.debug("[OneBotWsTransport] 尚未注册事件回调，已丢弃一条事件文本");
                return;
            }
            try {
                callback.accept(text);
            } catch (Exception e) {
                log.error("[OneBotWsTransport] 事件回调异常", e);
            }
        }

        @Override
        public void onClosed(WsClient client, int code, String reason) {
            log.info("[OneBotWsTransport] /event 连接已关闭: code={}, reason={}", code, reason);
        }

        @Override
        public void onFailure(WsClient client, Throwable cause) {
            log.warn("[OneBotWsTransport] /event 连接失败: {}", rootMessage(cause));
        }
    }

    private static final class PendingRequest {

        private final CompletableFuture<String> response;

        private PendingRequest(CompletableFuture<String> response) {
            this.response = response;
        }
    }
}
