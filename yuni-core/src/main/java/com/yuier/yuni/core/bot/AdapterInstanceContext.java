package com.yuier.yuni.core.bot;

/**
 * 单次适配器实例代际的上下文。适配器在创建/启动期间登记的实例级资源
 * 归该代际所有，在断开后按逆序释放；不得把资源挂到全局单例。
 */
public interface AdapterInstanceContext {
    BotKey botKey();

    /**
     * 为该实例代际登记一项细粒度能力，代际关闭时自动撤销。
     */
    <T> void registerCapability(Class<T> capabilityType, T capability);

    /**
     * 登记随实例代际关闭而释放的资源。
     */
    void onClose(AutoCloseable resource);
}
