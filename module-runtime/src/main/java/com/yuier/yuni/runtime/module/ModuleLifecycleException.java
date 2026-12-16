package com.yuier.yuni.runtime.module;

/**
 * 模块生命周期回调或清理失败。
 */
public class ModuleLifecycleException extends RuntimeException {

    public ModuleLifecycleException(String message) {
        super(message);
    }

    public ModuleLifecycleException(String message, Throwable cause) {
        super(message, cause);
    }
}
