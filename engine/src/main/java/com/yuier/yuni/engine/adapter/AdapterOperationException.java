package com.yuier.yuni.engine.adapter;

/**
 * 对适配器实例执行管理操作失败。
 */
public class AdapterOperationException extends RuntimeException {

    public AdapterOperationException(String message) {
        super(message);
    }

    public AdapterOperationException(String message, Throwable cause) {
        super(message, cause);
    }
}
