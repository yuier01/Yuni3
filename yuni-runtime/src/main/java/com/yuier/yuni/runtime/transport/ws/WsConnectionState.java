package com.yuier.yuni.runtime.transport.ws;

/**
 * 宿主管理的 WebSocket 客户端状态。
 */
public enum WsConnectionState {
    /** 尚未启动。 */
    NEW,
    /** 正在建立连接，或正在等待一次重连尝试。 */
    CONNECTING,
    /** 当前连接已打开，可以发送文本消息。 */
    OPEN,
    /** 已打开的连接断开，等待下一次重连。 */
    RECONNECT_WAIT,
    /** 已请求关闭，正在等待关闭握手或超时。 */
    CLOSING,
    /** 已停止，不会再有新的连接尝试。 */
    CLOSED
}
