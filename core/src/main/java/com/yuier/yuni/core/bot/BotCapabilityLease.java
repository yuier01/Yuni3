package com.yuier.yuni.core.bot;

/**
 * 一项机器人能力的租约。代际下线、替换或租约关闭后自动失效，避免长期持有旧代际对象。
 */
public interface BotCapabilityLease<T> extends AutoCloseable {

    BotKey botKey();

    Class<T> capabilityType();

    T capability();

    boolean isValid();

    @Override
    void close();
}
