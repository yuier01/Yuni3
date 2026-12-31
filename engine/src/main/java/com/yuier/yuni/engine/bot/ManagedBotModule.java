package com.yuier.yuni.engine.bot;

import com.yuier.yuni.core.bot.BotStatus;
import com.yuier.yuni.core.bot.YuniBot;
import com.yuier.yuni.core.event.BotEventCallback;
import com.yuier.yuni.runtime.module.ModuleInstance;
import com.yuier.yuni.engine.adapter.DefaultAdapterInstanceContext;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 把一个适配器 Bot 实例包装成宿主可管理的模块代际。
 *
 * <p>本类只负责适配器对象的启停边界；路由切换由上层编排器更新
 * {@link com.yuier.yuni.core.bot.BotRegistry} 的绑定完成。关闭时调用
 * {@link YuniBot#disconnect()} 释放连接和传输资源。</p>
 */
public final class ManagedBotModule implements ModuleInstance {

    private static final Duration CLOSE_TIMEOUT = Duration.ofSeconds(5);

    private final YuniBot bot;
    private final BotEventCallback eventCallback;
    private final Duration startTimeout;
    private final DefaultAdapterInstanceContext instanceContext;

    public ManagedBotModule(YuniBot bot, BotEventCallback eventCallback, Duration startTimeout) {
        this(bot, eventCallback, startTimeout, null);
    }

    public ManagedBotModule(YuniBot bot, BotEventCallback eventCallback, Duration startTimeout,
                            DefaultAdapterInstanceContext instanceContext) {
        this.bot = Objects.requireNonNull(bot, "bot");
        this.eventCallback = Objects.requireNonNull(eventCallback, "eventCallback");
        this.startTimeout = Objects.requireNonNull(startTimeout, "startTimeout");
        this.instanceContext = instanceContext;
        if (startTimeout.isZero() || startTimeout.isNegative()) {
            throw new IllegalArgumentException("startTimeout must be positive");
        }
    }

    @Override
    public void start() throws Exception {
        bot.setEventCallback(eventCallback);
        CompletableFuture<Void> connecting = Objects.requireNonNull(bot.connect(), "connect returned null");
        try {
            connecting.get(startTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            connecting.cancel(true);
            throw new IllegalStateException("适配器在 " + startTimeout.toMillis() + "ms 内未完成启动", e);
        } catch (ExecutionException e) {
            rethrow(e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待适配器启动时被中断", e);
        }
        if (bot.getStatus() != BotStatus.ONLINE) {
            throw new IllegalStateException("适配器启动完成但连接状态不是 ONLINE，而是 " + bot.getStatus());
        }
    }

    /**
     * 已建立连接保留到关闭时统一断开；后续新调用是否还能到达本代际由机器人路由决定。
     */
    @Override
    public void beginDrain() {
    }

    @Override
    public void close() throws Exception {
        CompletableFuture<Void> stopping = bot.disconnect();
        try {
            if (stopping == null) {
                return;
            }
            stopping.get(CLOSE_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            stopping.cancel(true);
            throw new IllegalStateException("适配器在 " + CLOSE_TIMEOUT.toMillis() + "ms 内未能完成断开", e);
        } catch (ExecutionException e) {
            rethrow(e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待适配器断开时被中断", e);
        } finally {
            if (instanceContext != null) {
                instanceContext.close();
            }
        }
    }

    private static void rethrow(Throwable cause) throws Exception {
        if (cause instanceof Exception exception) {
            throw exception;
        }
        if (cause instanceof Error error) {
            throw error;
        }
        throw new IllegalStateException("适配器生命周期失败", cause);
    }
}
