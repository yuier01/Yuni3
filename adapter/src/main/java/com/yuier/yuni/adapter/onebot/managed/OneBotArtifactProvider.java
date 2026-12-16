package com.yuier.yuni.adapter.onebot.managed;

import com.yuier.yuni.core.bot.AdapterHostServices;
import com.yuier.yuni.core.bot.AdapterProvider;
import com.yuier.yuni.core.bot.AdapterInstanceContext;
import com.yuier.yuni.core.bot.BotKey;
import com.yuier.yuni.core.bot.YuniBot;
import com.yuier.yuni.core.bot.MessageSendCapability;
import com.yuier.yuni.core.bot.GroupQueryCapability;
import com.yuier.yuni.core.bot.BotStatusCapability;
import com.yuier.yuni.core.bot.GroupMemberQueryCapability;

import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Objects;

/**
 * 独立制品入口：同一个 onebot 协议按配置选择 WS 客户端或宿主管理的 HTTP 入站。
 * 传输方式属于适配器内部实现，不再由宿主预置 separate provider。
 */
public final class OneBotArtifactProvider implements AdapterProvider {

    private final OneBotWsAdapterProvider ws = new OneBotWsAdapterProvider();
    private final OneBotHttpAdapterProvider http = new OneBotHttpAdapterProvider();

    @Override
    public String protocolType() {
        return "onebot";
    }

    @Override
    public void attach(AdapterHostServices host) {
        ws.attach(host);
        http.attach(host);
    }

    @Override
    public YuniBot createBot(BotKey botKey, Map<String, Object> configuration) {
        Objects.requireNonNull(configuration, "configuration");
        Object mode = configuration.get("mode");
        Object url = configuration.get("url");
        boolean useHttp = (mode != null && "http".equalsIgnoreCase(mode.toString()))
                || (mode == null && url != null && url.toString().startsWith("http://"))
                || (mode == null && url != null && url.toString().startsWith("https://"));
        Map<String, Object> transferConfig = new LinkedHashMap<>(configuration);
        transferConfig.remove("mode");
        return useHttp ? http.createBot(botKey, transferConfig) : ws.createBot(botKey, transferConfig);
    }

    @Override
    public YuniBot createBot(BotKey botKey, Map<String, Object> configuration,
                             AdapterInstanceContext instanceContext) {
        Objects.requireNonNull(configuration, "configuration");
        Object mode = configuration.get("mode");
        Object url = configuration.get("url");
        boolean useHttp = (mode != null && "http".equalsIgnoreCase(mode.toString()))
                || (mode == null && url != null && url.toString().startsWith("http://"))
                || (mode == null && url != null && url.toString().startsWith("https://"));
        Map<String, Object> transferConfig = new LinkedHashMap<>(configuration);
        transferConfig.remove("mode");
        YuniBot bot = useHttp
                ? http.createBot(botKey, transferConfig, instanceContext)
                : ws.createBot(botKey, transferConfig, instanceContext);
        // 传输和路由由实例作用域持有；disconnect 幂等，模块关闭和资源释放都可调用。
        instanceContext.onClose(bot::disconnect);
        if (bot instanceof MessageSendCapability capability) {
            instanceContext.registerCapability(MessageSendCapability.class, capability);
        }
        if (bot instanceof GroupQueryCapability capability) {
            instanceContext.registerCapability(GroupQueryCapability.class, capability);
        }
        if (bot instanceof BotStatusCapability capability) {
            instanceContext.registerCapability(BotStatusCapability.class, capability);
        }
        if (bot instanceof GroupMemberQueryCapability capability) {
            instanceContext.registerCapability(GroupMemberQueryCapability.class, capability);
        }
        return bot;
    }

    @Override
    public void close() {
        ws.close();
    }
}
