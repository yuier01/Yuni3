package com.yuier.yuni.engine.adapter;

import com.yuier.yuni.core.bot.AdapterHostServices;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 宿主对适配器制品公开服务的显式注册表。
 */
public final class SimpleAdapterHostServices implements AdapterHostServices {

    private final Map<Class<?>, Object> services = new LinkedHashMap<>();

    public SimpleAdapterHostServices register(Class<?> type, Object implementation) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(implementation, "implementation");
        if (!type.isInstance(implementation)) {
            throw new IllegalArgumentException(implementation.getClass().getName() + " 不是 " + type.getName());
        }
        if (services.putIfAbsent(type, implementation) != null) {
            throw new IllegalStateException("适配器宿主服务重复注册: " + type.getName());
        }
        return this;
    }

    @Override
    public <T> T service(Class<T> type) {
        Object service = services.get(type);
        return service == null ? null : type.cast(service);
    }
}
