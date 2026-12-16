package com.yuier.yuni.runtime.transport.ws;

import okhttp3.OkHttpClient;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 一个数据面资源组中的 WebSocket 客户端工厂。
 *
 * <p>工厂持有一个共享的 OkHttp 连接池、调度器和统计线程，不持有 Spring 容器。
 * 由宿主创建并在退出时关闭；具体客户端只持有连接策略和协议监听器。</p>
 */
public final class WsClientFactory implements AutoCloseable {

    private final OkHttpClient baseClient;
    private final ScheduledThreadPoolExecutor scheduler;
    private final AtomicBoolean closed = new AtomicBoolean(false);

    public WsClientFactory() {
        this(new OkHttpClient.Builder().build());
    }

    WsClientFactory(OkHttpClient baseClient) {
        this.baseClient = Objects.requireNonNull(baseClient, "baseClient");
        AtomicInteger threadNumber = new AtomicInteger();
        ThreadFactory threadFactory = runnable -> {
            Thread thread = new Thread(runnable, "yuni-ws-timer-" + threadNumber.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
        this.scheduler = new ScheduledThreadPoolExecutor(1, threadFactory);
        this.scheduler.setRemoveOnCancelPolicy(true);
        this.scheduler.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    }

    public WsClient newClient(WsClientSettings settings, WsClientListener listener) {
        Objects.requireNonNull(settings, "settings");
        Objects.requireNonNull(listener, "listener");
        if (closed.get()) {
            throw new WsClientException("WebSocket 工厂已关闭");
        }
        // newBuilder 共享 baseClient 的连接池和 dispatcher；ping 与连接超时按客户端策略覆盖。
        OkHttpClient client = baseClient.newBuilder()
                .pingInterval(millis(settings.pingInterval()), TimeUnit.MILLISECONDS)
                .connectTimeout(millis(settings.connectTimeout()), TimeUnit.MILLISECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .build();
        return new ManagedWsClient(this, client, settings, listener);
    }

    ScheduledFuture<?> schedule(Runnable task, Duration delay) {
        if (closed.get()) {
            return null;
        }
        try {
            return scheduler.schedule(task, millis(delay), TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            return null;
        }
    }

    private static long millis(Duration duration) {
        return Math.max(0, duration.toMillis());
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        scheduler.shutdownNow();
        baseClient.dispatcher().cancelAll();
        baseClient.connectionPool().evictAll();
        baseClient.dispatcher().executorService().shutdown();
    }
}
