package com.yuier.yuni.runtime.transport.ws;

import java.util.concurrent.CompletableFuture;

/**
 * 宿主管理的一条 WebSocket 客户端连接。
 *
 * <p>它管理连接、心跳、重连、关闭以及连接期间的状态隔离，不解释业务帧。
 * 应用层协议（例如请求 echo 的匹配）属于适配器。</p>
 */
public interface WsClient {

    /**
     * 启动客户端并返回首次成功打开连接的完成信号。
     *
     * <p>首次失败会在启动期限内重试；超时后返回失败并关闭客户端。
     * 首次打开之后的断线重连由客户端负责，不会改变已经完成的返回值。</p>
     */
    CompletableFuture<Void> connect();

    /**
     * 将文本帧交给当前连接。完成只表示 OkHttp 已接受发送请求，不表示服务端已收到或处理。
     */
    CompletableFuture<Void> send(String text);

    boolean isOpen();

    WsConnectionState state();

    /**
     * 停止重连并关闭连接。可重复调用。
     */
    CompletableFuture<Void> close();
}
