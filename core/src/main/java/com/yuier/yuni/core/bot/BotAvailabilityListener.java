package com.yuier.yuni.core.bot;

/**
 * 适配器代际上线/下线时通知宿主扩展层，用于动态发布和撤销机器人能力。
 */
public interface BotAvailabilityListener {

    default void botAvailable(YuniBot bot) {
    }

    default void botUnavailable(YuniBot bot) {
    }
}
