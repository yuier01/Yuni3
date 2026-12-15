package com.yuier.yuni.core.bot;

/**
 * 机器人标识已经注册，但当前没有可接收调用的接入代际。
 */
public class BotUnavailableException extends RuntimeException {

    public BotUnavailableException(String message) {
        super(message);
    }
}
