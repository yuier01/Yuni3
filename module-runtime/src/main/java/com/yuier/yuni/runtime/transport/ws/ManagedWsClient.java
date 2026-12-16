package com.yuier.yuni.runtime.transport.ws;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * WsClient 的单连接实现。
 *
 * <p>所有 OkHttp 回调先经过当前连接会话过滤，旧连接迟到的关闭或失败不会影响已经建立的新连接。
 * 连接状态由本对象单独同步，客户端关闭之后不再产生新的重连。</p>
 */
final class ManagedWsClient implements WsClient {

    private static final Logger log = LoggerFactory.getLogger(ManagedWsClient.class);

    private final WsClientFactory factory;
    private final OkHttpClient httpClient;
    private final WsClientSettings settings;
    private final WsClientListener listener;
    private final Object lock = new Object();
    private final CompletableFuture<Void> firstOpen = new CompletableFuture<>();
    private final CompletableFuture<Void> closed = new CompletableFuture<>();

    private volatile WsConnectionState state = WsConnectionState.NEW;
    private SocketSession current;
    private boolean started;
    private boolean shutdown;
    private long nextSessionId;
    private int retryIndex;
    private ScheduledFuture<?> startupTask;
    private ScheduledFuture<?> reconnectTask;
    private ScheduledFuture<?> closeTask;

    ManagedWsClient(WsClientFactory factory,
                    OkHttpClient httpClient,
                    WsClientSettings settings,
                    WsClientListener listener) {
        this.factory = factory;
        this.httpClient = httpClient;
        this.settings = settings;
        this.listener = listener;
    }

    @Override
    public CompletableFuture<Void> connect() {
        boolean scheduleAttempt = false;
        boolean rejected = false;
        synchronized (lock) {
            if (shutdown || closed.isDone()) {
                return CompletableFuture.failedFuture(new WsClientException("WebSocket 客户端已关闭"));
            }
            if (started) {
                return firstOpen.copy();
            }
            started = true;
            state = WsConnectionState.CONNECTING;
            startupTask = factory.schedule(this::onStartupTimeout, settings.startupTimeout());
            if (startupTask == null) {
                rejected = true;
                shutdown = true;
                state = WsConnectionState.CLOSED;
                WsClientException error = new WsClientException("WebSocket 宿主调度器已关闭");
                firstOpen.completeExceptionally(error);
                closed.complete(null);
            } else {
                scheduleAttempt = true;
            }
        }
        if (scheduleAttempt) {
            scheduleReconnect(Duration.ZERO);
        }
        return firstOpen.copy();
    }

    @Override
    public CompletableFuture<Void> send(String text) {
        Objects.requireNonNull(text, "text");
        WebSocket socket;
        synchronized (lock) {
            if (shutdown || state != WsConnectionState.OPEN || current == null || current.socket == null) {
                return CompletableFuture.failedFuture(new WsClientException("WebSocket 当前未连接"));
            }
            socket = current.socket;
        }
        try {
            if (socket.send(text)) {
                return CompletableFuture.completedFuture(null);
            }
            return CompletableFuture.failedFuture(new WsClientException("WebSocket 已拒绝发送文本帧"));
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(new WsClientException("WebSocket 发送失败", e));
        }
    }

    @Override
    public boolean isOpen() {
        return state == WsConnectionState.OPEN;
    }

    @Override
    public WsConnectionState state() {
        return state;
    }

    @Override
    public CompletableFuture<Void> close() {
        SocketSession toClose;
        boolean finishNow = false;
        synchronized (lock) {
            if (closed.isDone()) {
                return closed.copy();
            }
            if (shutdown) {
                return closed.copy();
            }
            shutdown = true;
            cancelTimer(startupTask);
            startupTask = null;
            cancelTimer(reconnectTask);
            reconnectTask = null;
            state = WsConnectionState.CLOSING;
            if (!firstOpen.isDone()) {
                firstOpen.completeExceptionally(new WsClientException("WebSocket 客户端在就绪前被关闭"));
            }
            toClose = current;
            if (toClose == null) {
                finishNow = true;
            } else {
                closeTask = factory.schedule(this::onCloseTimeout, settings.closeTimeout());
                if (closeTask == null) {
                    finishNow = true;
                }
            }
        }

        if (toClose != null) {
            try {
                boolean closeHandshakeStarted = toClose.opened && toClose.socket.close(1000, "client closing");
                if (!closeHandshakeStarted) {
                    toClose.socket.cancel();
                }
            } catch (RuntimeException e) {
                log.debug("关闭 WebSocket 连接时发生错误: {}", e.getMessage());
                toClose.socket.cancel();
            }
        }
        if (finishNow) {
            finishClosed();
        }
        return closed.copy();
    }

    private void scheduleReconnect(Duration delay) {
        boolean rejected = false;
        synchronized (lock) {
            if (shutdown) {
                return;
            }
            if (reconnectTask != null && !reconnectTask.isDone()) {
                return;
            }
            reconnectTask = factory.schedule(() -> {
                synchronized (lock) {
                    reconnectTask = null;
                    if (shutdown) {
                        return;
                    }
                }
                beginAttempt();
            }, delay);
            if (reconnectTask == null) {
                shutdown = true;
                state = WsConnectionState.CLOSED;
                WsClientException error = new WsClientException("WebSocket 宿主调度器已关闭");
                if (!firstOpen.isDone()) {
                    firstOpen.completeExceptionally(error);
                }
                closed.complete(null);
                rejected = true;
            }
        }
        if (rejected) {
            log.debug("无法调度 WebSocket 连接，客户端已停止");
        }
    }

    private void beginAttempt() {
        SocketSession session;
        Throwable launchFailure = null;
        synchronized (lock) {
            if (shutdown || !started) {
                return;
            }
            session = new SocketSession(++nextSessionId);
            current = session;
            state = WsConnectionState.CONNECTING;
            try {
                // OkHttp 接受 ws/wss 字符串并在内部转换为对应的 HTTP 握手地址。
                Request.Builder request = new Request.Builder().url(settings.uri().toString());
                settings.headers().forEach(request::header);
                WebSocket socket = httpClient.newWebSocket(request.build(), new ListenerFor(session));
                session.socket = socket;
            } catch (Throwable error) {
                launchFailure = error;
            }
        }
        if (launchFailure != null) {
            onSessionFailure(session, launchFailure, null);
        }
    }

    private void onStartupTimeout() {
        boolean fail = false;
        synchronized (lock) {
            startupTask = null;
            if (shutdown || firstOpen.isDone()) {
                return;
            }
            fail = true;
            firstOpen.completeExceptionally(new WsClientException(
                    "WebSocket 在启动期限 " + settings.startupTimeout().toMillis() + "ms 内未能连接: " + settings.uri()));
        }
        if (fail) {
            close();
        }
    }

    private void onCloseTimeout() {
        SocketSession session;
        synchronized (lock) {
            closeTask = null;
            if (closed.isDone()) {
                return;
            }
            session = current;
            current = null;
        }
        if (session != null && session.socket != null) {
            session.socket.cancel();
        }
        finishClosed();
    }

    private void onSessionOpen(SocketSession session, WebSocket socket, Response response) {
        boolean stale;
        synchronized (lock) {
            stale = session != current || shutdown || firstOpen.isCompletedExceptionally();
            if (!stale) {
                session.opened = true;
                session.socket = socket;
                state = WsConnectionState.OPEN;
                retryIndex = 0;
                cancelTimer(startupTask);
                startupTask = null;
                cancelTimer(reconnectTask);
                reconnectTask = null;
            }
        }
        if (stale) {
            response.close();
            socket.close(1000, "stale connection");
            return;
        }
        notifyOpen();
        firstOpen.complete(null);
    }

    private void onSessionText(SocketSession session, String text) {
        synchronized (lock) {
            if (session != current || shutdown || state != WsConnectionState.OPEN) {
                return;
            }
        }
        try {
            listener.onText(this, text);
        } catch (Throwable error) {
            log.warn("WebSocket 文本监听器抛出异常，当前连接继续运行", error);
        }
    }

    private void onSessionClosed(SocketSession session, int code, String reason) {
        if (!session.terminal.compareAndSet(false, true)) {
            return;
        }
        boolean notify = false;
        boolean scheduleReconnect = false;
        synchronized (lock) {
            if (session != current) {
                return;
            }
            current = null;
            notify = session.opened;
            if (shutdown) {
                cancelTimer(closeTask);
                closeTask = null;
            } else {
                state = WsConnectionState.RECONNECT_WAIT;
                scheduleReconnect = true;
            }
        }
        if (notify) {
            notifyClosed(code, reason);
        }
        if (scheduleReconnect) {
            scheduleReconnect(nextReconnectDelay());
        } else {
            finishClosed();
        }
    }

    private void onSessionFailure(SocketSession session, Throwable cause, @Nullable Response response) {
        if (!session.terminal.compareAndSet(false, true)) {
            return;
        }
        boolean notify = false;
        boolean scheduleReconnect = false;
        synchronized (lock) {
            if (session != current) {
                return;
            }
            current = null;
            if (!shutdown) {
                state = WsConnectionState.RECONNECT_WAIT;
                notify = true;
                scheduleReconnect = true;
            }
        }
        if (notify) {
            notifyFailure(describeFailure(cause, response));
        }
        if (scheduleReconnect) {
            scheduleReconnect(nextReconnectDelay());
        } else {
            finishClosed();
        }
    }

    private Duration nextReconnectDelay() {
        synchronized (lock) {
            double initial = settings.reconnectInitialDelay().toMillis();
            double max = settings.reconnectMaxDelay().toMillis();
            double delay = initial * Math.pow(settings.reconnectMultiplier(), retryIndex);
            if (!Double.isFinite(delay) || delay >= max) {
                delay = max;
            }
            retryIndex++;
            return Duration.ofMillis(Math.max(0, Math.round(delay)));
        }
    }

    private WsClientException describeFailure(Throwable cause, @Nullable Response response) {
        String detail = cause.getClass().getSimpleName();
        if (cause.getMessage() != null && !cause.getMessage().isBlank()) {
            detail += ": " + cause.getMessage();
        }
        if (response != null) {
            detail += " (HTTP " + response.code() + ")";
        }
        return new WsClientException("WebSocket 连接失败: " + detail, cause);
    }

    private void notifyOpen() {
        try {
            listener.onOpen(this);
        } catch (Throwable error) {
            log.warn("WebSocket 打开监听器抛出异常，当前连接继续运行", error);
        }
    }

    private void notifyClosed(int code, String reason) {
        try {
            listener.onClosed(this, code, reason);
        } catch (Throwable error) {
            log.warn("WebSocket 关闭监听器抛出异常", error);
        }
    }

    private void notifyFailure(Throwable error) {
        try {
            listener.onFailure(this, error);
        } catch (Throwable listenerError) {
            log.warn("WebSocket 失败监听器抛出异常", listenerError);
        }
    }

    private void finishClosed() {
        synchronized (lock) {
            cancelTimer(startupTask);
            startupTask = null;
            cancelTimer(reconnectTask);
            reconnectTask = null;
            cancelTimer(closeTask);
            closeTask = null;
            current = null;
            state = WsConnectionState.CLOSED;
            if (!firstOpen.isDone()) {
                firstOpen.completeExceptionally(new WsClientException("WebSocket 客户端已关闭"));
            }
            closed.complete(null);
        }
    }

    private static void cancelTimer(@Nullable ScheduledFuture<?> task) {
        if (task != null) {
            task.cancel(false);
        }
    }

    private final class ListenerFor extends WebSocketListener {

        private final SocketSession session;

        private ListenerFor(SocketSession session) {
            this.session = session;
        }

        @Override
        public void onOpen(@NotNull WebSocket webSocket, @NotNull Response response) {
            onSessionOpen(session, webSocket, response);
        }

        @Override
        public void onMessage(@NotNull WebSocket webSocket, @NotNull String text) {
            onSessionText(session, text);
        }

        @Override
        public void onMessage(@NotNull WebSocket webSocket, @NotNull ByteString bytes) {
            log.debug("忽略不受支持的 WebSocket 二进制帧，长度={} 字节", bytes.size());
        }

        @Override
        public void onClosing(@NotNull WebSocket webSocket, int code, @NotNull String reason) {
            // 收到对端关闭帧后回送关闭帧，完成握手；终态在 onClosed 中处理。
            webSocket.close(1000, null);
        }

        @Override
        public void onClosed(@NotNull WebSocket webSocket, int code, @NotNull String reason) {
            onSessionClosed(session, code, reason);
        }

        @Override
        public void onFailure(@NotNull WebSocket webSocket, @NotNull Throwable t, @Nullable Response response) {
            onSessionFailure(session, t, response);
        }
    }

    private final class SocketSession {

        private final long id;
        private final AtomicBoolean terminal = new AtomicBoolean(false);
        private volatile boolean opened;
        private volatile WebSocket socket;

        private SocketSession(long id) {
            this.id = id;
        }

        @Override
        public String toString() {
            return "SocketSession{" + id + '}';
        }
    }
}
