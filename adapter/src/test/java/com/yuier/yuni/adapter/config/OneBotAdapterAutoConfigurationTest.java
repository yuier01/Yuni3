package com.yuier.yuni.adapter.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuier.yuni.adapter.onebot.OneBotProtocolHandler;
import com.yuier.yuni.adapter.onebot.transport.OneBotTransport;
import com.yuier.yuni.core.bot.JsonCodec;
import com.yuier.yuni.core.bot.YuniBot;
import com.yuier.yuni.core.bot.YuniBotFactory;
import com.yuier.yuni.runtime.transport.ws.WsClientFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

class OneBotAdapterAutoConfigurationTest {

    @Test
    void wsFactoryCreatesIndependentBotsAndTransportsSharingOnlyHostClientPool() {
        OneBotProperties properties = new OneBotProperties();
        properties.setMode("ws");
        properties.getWs().setUrl("ws://127.0.0.1:1");
        ObjectMapper objectMapper = new ObjectMapper();
        JsonCodec jsonCodec = new JsonCodec(objectMapper);
        OneBotProtocolHandler protocolHandler = new OneBotProtocolHandler(objectMapper, jsonCodec);
        WsClientFactory wsFactory = new WsClientFactory();
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
        beans.registerSingleton("wsClientFactory", wsFactory);
        ObjectProvider<OneBotTransport> transports = beans.getBeanProvider(OneBotTransport.class);
        ObjectProvider<WsClientFactory> wsFactories = beans.getBeanProvider(WsClientFactory.class);

        OneBotAdapterAutoConfiguration configuration = new OneBotAdapterAutoConfiguration();
        ReflectionTestUtils.setField(configuration, "botId", "10001");
        try {
            YuniBotFactory factory = configuration.oneBotYuniBotFactory(
                    properties, protocolHandler, transports, wsFactories, jsonCodec);
            YuniBot first = factory.createBot();
            YuniBot second = factory.createBot();

            assertNotSame(first, second);
            assertNotSame(ReflectionTestUtils.getField(first, "transport"),
                    ReflectionTestUtils.getField(second, "transport"));
            assertSame(protocolHandler, ReflectionTestUtils.getField(first, "protocolHandler"));
            assertSame(protocolHandler, ReflectionTestUtils.getField(second, "protocolHandler"));
        } finally {
            wsFactory.close();
        }
    }
}
