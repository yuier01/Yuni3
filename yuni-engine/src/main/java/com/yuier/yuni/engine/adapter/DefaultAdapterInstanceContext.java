package com.yuier.yuni.engine.adapter;

import com.yuier.yuni.core.bot.AdapterInstanceContext;
import com.yuier.yuni.core.bot.BotKey;
import com.yuier.yuni.core.bot.BotCapabilityLease;
import com.yuier.yuni.engine.bot.DefaultBotCapabilityRegistry;

import java.util.ArrayList;
import java.util.List;

/**
 * 适配器实例代际的资源作用域；关闭幂等、逆序释放，单项失败不阻断其他资源。
 */
public final class DefaultAdapterInstanceContext implements AdapterInstanceContext {
    private final BotKey botKey;
    private final List<AutoCloseable> resources = new ArrayList<>();
    private final DefaultBotCapabilityRegistry capabilityRegistry;
    private boolean closed;

    public DefaultAdapterInstanceContext(BotKey botKey) {
        this(botKey, null);
    }

    public DefaultAdapterInstanceContext(BotKey botKey, DefaultBotCapabilityRegistry capabilityRegistry) {
        this.botKey = botKey;
        this.capabilityRegistry = capabilityRegistry;
    }

    @Override public BotKey botKey() { return botKey; }

    @Override
    public synchronized <T> void registerCapability(Class<T> capabilityType, T capability) {
        if (closed) {
            throw new IllegalStateException("适配器实例上下文已关闭");
        }
        if (capabilityRegistry == null) {
            throw new IllegalStateException("宿主未提供能力目录");
        }
        BotCapabilityLease<T> lease = capabilityRegistry.register(botKey, capabilityType, capability);
        resources.add(lease::close);
    }

    @Override
    public synchronized void onClose(AutoCloseable resource) {
        if (closed) {
            throw new IllegalStateException("适配器实例上下文已关闭");
        }
        resources.add(resource);
    }

    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        for (int i = resources.size() - 1; i >= 0; i--) {
            try {
                resources.get(i).close();
            } catch (Exception ignored) {
                // 由适配器连接关闭错误负责上报；资源清理尽力而为
            }
        }
        resources.clear();
    }
}
