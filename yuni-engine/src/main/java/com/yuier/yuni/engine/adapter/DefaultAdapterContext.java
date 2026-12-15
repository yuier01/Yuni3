package com.yuier.yuni.engine.adapter;

import com.yuier.yuni.core.bot.AdapterContext;
import com.yuier.yuni.core.bot.AdapterHostServices;
import com.yuier.yuni.core.bot.AdapterProvider;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 单次适配器扩展应用的注册上下文。关闭时逆序执行效果并关闭已注册提供者。
 */
public final class DefaultAdapterContext implements AdapterContext {

    private final AdapterHostServices host;
    private final Map<String, AdapterProvider> protocols = new LinkedHashMap<>();
    private final List<AutoCloseable> effects = new ArrayList<>();
    private final Set<String> registeredCapabilities = new LinkedHashSet<>();
    private boolean closed;

    public DefaultAdapterContext(AdapterHostServices host) {
        this.host = host;
    }

    @Override
    public <T> T host(Class<T> type) {
        return host == null ? null : host.service(type);
    }

    @Override
    public synchronized void registerProtocol(String protocolType, AdapterProvider provider) {
        ensureOpen();
        String normalized = protocolType.toLowerCase(Locale.ROOT);
        AdapterProvider previous = protocols.putIfAbsent(normalized, provider);
        if (previous != null) {
            throw new IllegalStateException("协议已被注册: " + normalized);
        }
        registeredCapabilities.add("protocol:" + normalized);
    }

    @Override
    public synchronized Map<String, AdapterProvider> protocols() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(protocols));
    }

    @Override
    public synchronized void onClose(AutoCloseable action) {
        ensureOpen();
        effects.add(action);
    }

    @Override
    public synchronized Set<String> registeredCapabilities() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(registeredCapabilities));
    }

    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        for (int i = effects.size() - 1; i >= 0; i--) {
            try {
                effects.get(i).close();
            } catch (Exception ignored) {
                // 单个清理失败不阻断其余资源释放
            }
        }
        for (AdapterProvider provider : protocols.values()) {
            try {
                provider.close();
            } catch (RuntimeException ignored) {
                // 提供者关闭失败不阻断其余资源释放
            }
        }
        effects.clear();
        protocols.clear();
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("适配器上下文已关闭");
        }
    }
}
