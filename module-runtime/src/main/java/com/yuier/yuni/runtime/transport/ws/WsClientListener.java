package com.yuier.yuni.runtime.transport.ws;

/**
 * WebSocket 传输事件。回调运行在客户端的网络线程上，监听器应尽快返回；
 * 需要阻塞处理的业务应把数据交给自己的有界执行队列。
 */
public interface WsClientListener {

    default void onOpen(WsClient client) {
    }

    default void onText(WsClient client, String text) {
    }

    default void onClosed(WsClient client, int code, String reason) {
    }

    default void onFailure(WsClient client, Throwable cause) {
    }
}
