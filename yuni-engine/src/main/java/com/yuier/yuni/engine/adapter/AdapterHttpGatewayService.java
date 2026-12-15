package com.yuier.yuni.engine.adapter;

import com.yuier.yuni.core.bot.AdapterHttpGateway;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 宿主通用 HTTP 入站网关的运行时路由表。
 */
public final class AdapterHttpGatewayService implements AdapterHttpGateway {

    private final Map<Key, Handler> routes = new ConcurrentHashMap<>();

    @Override
    public AutoCloseable register(String protocolType, String botId, Handler handler) {
        if (protocolType == null || protocolType.isBlank() || botId == null || botId.isBlank()) {
            throw new IllegalArgumentException("协议类型和机器人账号不能为空");
        }
        Key key = new Key(protocolType.trim().toLowerCase(Locale.ROOT), botId.trim());
        Handler previous = routes.putIfAbsent(key, handler);
        if (previous != null) {
            throw new IllegalStateException("HTTP 入站路由已注册: " + key);
        }
        return () -> routes.remove(key, handler);
    }

    public Optional<Handler> find(String protocolType, String botId) {
        return Optional.ofNullable(routes.get(new Key(
                protocolType.trim().toLowerCase(Locale.ROOT), botId.trim())));
    }

    private record Key(String protocol, String botId) {
    }
}
