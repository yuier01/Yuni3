package com.yuier.yuni.engine.adapter;

import com.yuier.yuni.core.bot.AdapterInstanceContext;
import com.yuier.yuni.core.bot.BotKey;
import com.yuier.yuni.core.bot.BotCapabilityLease;
import com.yuier.yuni.core.bot.AdapterHostServices;
import com.yuier.yuni.core.bot.AdapterHttpGateway;
import com.yuier.yuni.engine.bot.DefaultBotCapabilityRegistry;

import java.util.ArrayList;
import java.util.List;

/**
 * 适配器实例代际的资源作用域；关闭幂等、逆序释放，单项失败不阻断其他资源。
 */
public final class DefaultAdapterInstanceContext implements AdapterInstanceContext {
    private final BotKey botKey;
    private final List<AutoCloseable> resources = new ArrayList<>();
    private final List<CapabilitySpec> pendingCapabilities = new ArrayList<>();
    private final List<BotCapabilityLease<?>> capabilityLeases = new ArrayList<>();
    private final DefaultBotCapabilityRegistry capabilityRegistry;
    private final AdapterHostServices hostServices;
    private boolean closed;

    public DefaultAdapterInstanceContext(BotKey botKey) {
        this(botKey, null, null);
    }

    public DefaultAdapterInstanceContext(BotKey botKey, DefaultBotCapabilityRegistry capabilityRegistry) {
        this(botKey, capabilityRegistry, null);
    }

    public DefaultAdapterInstanceContext(BotKey botKey, DefaultBotCapabilityRegistry capabilityRegistry,
                                         AdapterHostServices hostServices) {
        this.botKey = botKey;
        this.capabilityRegistry = capabilityRegistry;
        this.hostServices = hostServices;
    }

    @Override public BotKey botKey() { return botKey; }

    @Override
    public <T> T host(Class<T> type) {
        if (hostServices == null) {
            return null;
        }
        if (type == AdapterHttpGateway.class) {
            AdapterHttpGateway gateway = hostServices.service(AdapterHttpGateway.class);
            if (gateway == null) {
                return null;
            }
            return type.cast((AdapterHttpGateway) (protocol, botId, handler) -> {
                AutoCloseable handle = gateway.register(protocol, botId, handler);
                try {
                    onClose(handle);
                } catch (RuntimeException e) {
                    try {
                        handle.close();
                    } catch (Exception ignored) {
                    }
                    throw e;
                }
                return handle;
            });
        }
        return hostServices.service(type);
    }

    @Override
    public synchronized <T> void registerCapability(Class<T> capabilityType, T capability) {
        if (closed) {
            throw new IllegalStateException("适配器实例上下文已关闭");
        }
        if (capabilityRegistry == null) {
            throw new IllegalStateException("宿主未提供能力目录");
        }
        pendingCapabilities.add(new CapabilitySpec(capabilityType, capability));
    }

    /**
     * 候选实例真正启动成功后发布能力；未激活的候选不能对外可见。
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public synchronized void activate() {
        if (closed) {
            throw new IllegalStateException("适配器实例上下文已关闭");
        }
        if (capabilityRegistry == null) {
            return;
        }
        for (CapabilitySpec spec : pendingCapabilities) {
            capabilityLeases.add(capabilityRegistry.register(botKey, (Class) spec.type(), spec.capability()));
        }
        pendingCapabilities.clear();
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
        for (BotCapabilityLease<?> lease : capabilityLeases) {
            lease.close();
        }
        capabilityLeases.clear();
        pendingCapabilities.clear();
        for (int i = resources.size() - 1; i >= 0; i--) {
            try {
                resources.get(i).close();
            } catch (Exception ignored) {
                // 由适配器连接关闭错误负责上报；资源清理尽力而为
            }
        }
        resources.clear();
    }

    private record CapabilitySpec(Class<?> type, Object capability) {
    }
}
