package com.yuier.yuni.runtime.transport.ws;

/**
 * WebSocket 客户端在连接、发送或关闭时发生的错误。
 */
public class WsClientException extends RuntimeException {

    public WsClientException(String message) {
        super(message);
    }

    public WsClientException(String message, Throwable cause) {
        super(message, cause);
    }
}
