package com.yuier.yuni.core.bot;

/**
 * 业务侧持有的稳定机器人句柄。
 *
 * <p>句柄的身份来自 {@link BotKey}，每次调用由核心解析当前接入代际。
 * 它不会随着适配器实例替换或重新连接而改变，也不要求业务对象知道具体适配器类型。
 * 为兼容现有插件，句柄暂时保留 {@link YuniBot} 的操作面；其中连接和回调注册
 * 属于适配器生命周期，不应由普通业务调用。</p>
 */
public interface BotHandle extends YuniBot {

    BotKey getKey();

    @Override
    default String getPlatform() {
        return getKey().platform();
    }

    @Override
    default String getBotId() {
        return getKey().botId();
    }
}
