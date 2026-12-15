package com.yuier.yuni.core.bot;

import java.util.List;
import java.util.Optional;

/**
 * 按机器人标识查询当前代际提供的细粒度能力。能力不属于全局单例。
 */
public interface BotCapabilityRegistry {

    <T> Optional<T> find(BotKey botKey, Class<T> capabilityType);

    <T> List<BotKey> keys(Class<T> capabilityType);

    default <T> Optional<T> first(Class<T> capabilityType) {
        return keys(capabilityType).stream().findFirst()
                .flatMap(key -> find(key, capabilityType));
    }

    <T> Optional<BotCapabilityLease<T>> lease(BotKey botKey, Class<T> capabilityType);

    default <T> Optional<BotCapabilityLease<T>> firstLease(Class<T> capabilityType) {
        return keys(capabilityType).stream().findFirst()
                .flatMap(key -> lease(key, capabilityType));
    }
}
