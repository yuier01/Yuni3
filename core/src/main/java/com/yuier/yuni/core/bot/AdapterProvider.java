package com.yuier.yuni.core.bot;

import java.util.Map;

/**
 * 适配器编排器创建某个协议 Bot 实例的入口。
 *
 * <p>提供者按实例配置创建独立对象，不把自己或 Bot 注册到全局静态表。
 * 配置由提供者解释和校验；宿主只保存不透明配置并固定到代际。</p>
 */
public interface AdapterProvider extends AutoCloseable {

    /**
     * 支持的协议标识，例如 onebot。
     */
    String protocolType();

    /**
     * 宿主在实例化提供者后注入稳定服务。默认不需要宿主服务的提供者可忽略。
     */
    default void attach(AdapterHostServices host) {
    }

    /**
     * 创建尚未连接的 Bot 实例。连接和断开的生命周期由编排器通过模块宿主驱动。
     */
    YuniBot createBot(BotKey botKey, Map<String, Object> configuration);

    /**
     * 新式实例创建入口：提供者可在创建期间登记实例级资源。
     * 默认委托旧方法，兼容尚未迁移的提供者。
     */
    default YuniBot createBot(BotKey botKey, Map<String, Object> configuration,
                              AdapterInstanceContext instanceContext) {
        return createBot(botKey, configuration);
    }

    /**
     * 卸载该实现版本时释放提供者自身持有的资源；默认无资源。
     */
    @Override
    default void close() {
    }
}
