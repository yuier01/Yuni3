package com.yuier.yuni.core.bot;

/**
 * 查询机器人身份与当前连接状态的能力，不暴露完整机器人操作面。
 */
public interface BotStatusCapability {
    BotStatus getStatus();
    String getBotId();
    String getPlatform();
}
