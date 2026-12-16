package com.yuier.yuni.core.bot;

import java.util.Map;
import java.util.Set;

/**
 * 适配器扩展的动态注册上下文，对标插件的 YuniContext.apply。
 * 扩展在其中注册协议提供者、网络能力和资源清理，而不是让宿主内置具体协议。
 */
public interface AdapterContext {

    <T> T host(Class<T> type);

    /**
     * 动态注册一个协议类型的提供者；重复协议或关闭后注册均失败。
     */
    void registerProtocol(String protocolType, AdapterProvider provider);

    Map<String, AdapterProvider> protocols();

    /**
     * 注册随该扩展卸载而逆序撤销的资源。
     */
    void onClose(AutoCloseable action);

    Set<String> registeredCapabilities();
}
