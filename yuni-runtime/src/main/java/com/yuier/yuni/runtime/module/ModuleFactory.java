package com.yuier.yuni.runtime.module;

/**
 * 创建一个尚未启动的模块实例。具体角色编排器决定使用哪个制品和配置。
 */
@FunctionalInterface
public interface ModuleFactory {

    ModuleInstance create(ModuleContext context) throws Exception;
}
