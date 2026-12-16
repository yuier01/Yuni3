package com.yuier.yuni.core.bot;

import com.yuier.yuni.core.model.message.MessageChain;

/**
 * 向指定机器人发送消息的细粒度能力；不绑定全局机器人单例。
 */
public interface MessageSendCapability {
    MessageSentResult sendMessage(MessageTarget target, MessageChain message);
}
