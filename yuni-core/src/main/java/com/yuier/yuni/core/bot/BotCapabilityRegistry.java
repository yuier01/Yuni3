package com.yuier.yuni.core.bot;

import java.util.List;
import java.util.Optional;

/**
 * 按机器人标识查询当前代际提供的细粒度能力。能力不属于全局单例。
 */
public interface BotCapabilityRegistry {

    <T> Optional<T> find(BotKey botKey, Class<T> capabilityType);

    <T> List<BotKey> keys(Class<T> capabilityType);
}
