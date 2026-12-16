package com.yuier.yuni.adapter.onebot.transport.http;

import com.yuier.yuni.core.bot.BotKey;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * 受管 OneBot HTTP 接入实例到入站处理对象的注册表。
 * 每个机器人键只能有一个活动传输实例。
 */
@Component
public final class OneBotHttpEndpointRegistry {

    private final ConcurrentMap<BotKey, OneBotHttpTransport> transports = new ConcurrentHashMap<>();

    public void register(BotKey key, OneBotHttpTransport transport) {
        OneBotHttpTransport previous = transports.putIfAbsent(key, transport);
        if (previous != null && previous != transport) {
            throw new IllegalStateException("OneBot HTTP 入站端点已存在: " + key);
        }
    }

    public void unregister(BotKey key, OneBotHttpTransport transport) {
        transports.remove(key, transport);
    }

    public Optional<OneBotHttpTransport> find(BotKey key) {
        return Optional.ofNullable(transports.get(key));
    }
}
