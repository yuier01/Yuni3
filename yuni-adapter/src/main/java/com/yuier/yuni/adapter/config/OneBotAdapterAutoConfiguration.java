package com.yuier.yuni.adapter.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuier.yuni.adapter.onebot.OneBotBot;
import com.yuier.yuni.adapter.onebot.OneBotProtocolHandler;
import com.yuier.yuni.adapter.onebot.managed.OneBotWsAdapterProvider;
import com.yuier.yuni.adapter.onebot.managed.OneBotHttpAdapterProvider;
import com.yuier.yuni.adapter.onebot.transport.http.OneBotHttpEndpointRegistry;
import com.yuier.yuni.adapter.onebot.transport.OneBotTransport;
import com.yuier.yuni.adapter.onebot.transport.http.OneBotHttpTransport;
import com.yuier.yuni.adapter.onebot.transport.ws.OneBotWsTransport;
import com.yuier.yuni.core.bot.JsonCodec;
import com.yuier.yuni.core.bot.AdapterProvider;
import com.yuier.yuni.core.bot.YuniBot;
import com.yuier.yuni.core.bot.YuniBotFactory;
import com.yuier.yuni.runtime.transport.ws.WsClientFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * @Title: OneBotAdapterAutoConfiguration
 * @Author yuier
 * @Package com.yuier.yuni.adapter.config
 * @Date 2026/06/09
 * @description: OneBot 适配器自动配置。
 *               仅在 yuni.protocol.type = "onebot" 时激活。
 *               根据 yuni.protocol.onebot.mode 装配 HTTP 或 WS 传输层，
 *               将 YuniBotFactory 注册到 Spring 容器供 BotManager 发现和调用。
 */

@Configuration
@EnableConfigurationProperties(OneBotProperties.class)
@ConditionalOnProperty(name = "yuni.protocol.type", havingValue = "onebot")
public class OneBotAdapterAutoConfiguration {

    @Value("${bot.qq:0}")
    private String botId;

    @Bean
    public OneBotProtocolHandler oneBotProtocolHandler(ObjectMapper objectMapper, JsonCodec jsonCodec) {
        return new OneBotProtocolHandler(objectMapper, jsonCodec);
    }

    @Bean
    @ConditionalOnProperty(name = "yuni.protocol.onebot.mode", havingValue = "http", matchIfMissing = true)
    public OneBotHttpTransport oneBotHttpTransport(OneBotProperties properties) {
        return new OneBotHttpTransport(properties);
    }

    @Bean(destroyMethod = "close")
    public WsClientFactory oneBotWsClientFactory() {
        return new WsClientFactory();
    }

    @Bean
    public AdapterProvider oneBotWsAdapterProvider(ObjectMapper objectMapper,
                                                    OneBotProtocolHandler protocolHandler,
                                                    JsonCodec jsonCodec,
                                                    WsClientFactory wsClientFactory) {
        return new OneBotWsAdapterProvider(objectMapper, protocolHandler, jsonCodec, wsClientFactory);
    }

    @Bean
    public AdapterProvider oneBotHttpAdapterProvider(ObjectMapper objectMapper,
                                                      OneBotProtocolHandler protocolHandler,
                                                      JsonCodec jsonCodec,
                                                      OneBotHttpEndpointRegistry endpoints) {
        return new OneBotHttpAdapterProvider(objectMapper, protocolHandler, jsonCodec, endpoints);
    }

    /**
     * YuniBotFactory — 系统通过此 SPI 创建 YuniBot。
     * BotManager 在启动时收集所有 YuniBotFactory，根据 yuni.protocol.type
     * 选择匹配的工厂，调用 createBot() 获取 bot 实例。
     */
    @Bean
    public YuniBotFactory oneBotYuniBotFactory(OneBotProperties properties,
                                                OneBotProtocolHandler protocolHandler,
                                                ObjectProvider<OneBotTransport> transportProvider,
                                                ObjectProvider<WsClientFactory> wsFactoryProvider,
                                                JsonCodec jsonCodec) {
        return new YuniBotFactory() {
            @Override
            public String getProtocolType() {
                return "onebot";
            }

            @Override
            public YuniBot createBot() {
                OneBotTransport transport = "ws".equalsIgnoreCase(properties.getMode())
                        ? new OneBotWsTransport(properties, jsonCodec, requireWsFactory(wsFactoryProvider))
                        : requireHttpTransport(transportProvider);
                return new OneBotBot(properties, protocolHandler, transport, jsonCodec, botId);
            }

            private WsClientFactory requireWsFactory(ObjectProvider<WsClientFactory> provider) {
                WsClientFactory factory = provider.getIfAvailable();
                if (factory == null) {
                    throw new IllegalStateException("OneBot WS 模式缺少 WsClientFactory");
                }
                return factory;
            }

            private OneBotTransport requireHttpTransport(ObjectProvider<OneBotTransport> provider) {
                OneBotTransport transport = provider.getIfAvailable();
                if (transport == null) {
                    throw new IllegalStateException("OneBot HTTP 模式缺少传输实现");
                }
                return transport;
            }
        };
    }
}
