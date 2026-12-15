package com.yuier.yuni.adapter.onebot.managed;

import com.yuier.yuni.core.bot.AdapterContext;
import com.yuier.yuni.core.bot.AdapterExtension;

/**
 * OneBot 独立制品通过上下文注册协议能力；WS/HTTP 是该协议内部两种传输方式。
 */
public final class OneBotAdapterExtension implements AdapterExtension {

    @Override
    public void apply(AdapterContext context) {
        context.registerProtocol("onebot", new OneBotArtifactProvider());
    }
}
