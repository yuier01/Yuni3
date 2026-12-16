package com.yuier.yuni.core.bot;

/**
 * 宿主提供给适配器制品的稳定服务入口。适配器不直接接触 Spring 容器，
 * 只能获取宿主明确公开的能力（例如入站路由注册、JSON 映射等）。
 */
public interface AdapterHostServices {

    /**
     * 获取宿主服务；不存在或尚未提供时返回 null。
     */
    <T> T service(Class<T> type);
}
