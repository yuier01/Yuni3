package com.yuier.yuni.core.bot;

/**
 * 适配器制品的上下文式入口。实现只声明能力，网络监听和资源生命周期由上下文承接。
 */
@FunctionalInterface
public interface AdapterExtension {
    void apply(AdapterContext context) throws Exception;
}
