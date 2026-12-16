package com.yuier.yuni.adapter.onebot.managed;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuier.yuni.adapter.config.OneBotProperties;
import com.yuier.yuni.adapter.onebot.OneBotProtocolHandler;
import com.yuier.yuni.core.bot.BotKey;
import com.yuier.yuni.core.bot.JsonCodec;
import com.yuier.yuni.core.bot.YuniBot;
import com.yuier.yuni.runtime.transport.ws.WsClientFactory;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class OneBotWsAdapterProviderTest {

    @Test
    void createsIndependentBotAndTransportForEachInstanceConfiguration() {
        ObjectMapper objectMapper = new ObjectMapper();
        JsonCodec jsonCodec = new JsonCodec(objectMapper);
        WsClientFactory wsFactory = new WsClientFactory();
        try {
            OneBotWsAdapterProvider provider = new OneBotWsAdapterProvider(
                    objectMapper, new OneBotProtocolHandler(objectMapper, jsonCodec), jsonCodec, wsFactory);
            Map<String, Object> config = Map.of(
                    "url", "ws://127.0.0.1:1",
                    "token", "test-token",
                    "heartbeat_interval", 5000,
                    "timeout", 1200,
                    "reconnect_wait_seconds", 3);

            YuniBot first = provider.createBot(BotKey.of("onebot", "10001"), config);
            YuniBot second = provider.createBot(BotKey.of("onebot", "10002"), config);

            assertNotSame(first, second);
            assertEquals("10001", first.getBotId());
            assertEquals("10002", second.getBotId());
            assertNotSame(ReflectionTestUtils.getField(first, "transport"),
                    ReflectionTestUtils.getField(second, "transport"));
        } finally {
            wsFactory.close();
        }
    }

    @Test
    void rejectsInvalidConfigurationBeforeCreatingABot() {
        ObjectMapper objectMapper = new ObjectMapper();
        JsonCodec jsonCodec = new JsonCodec(objectMapper);
        WsClientFactory wsFactory = new WsClientFactory();
        try {
            OneBotWsAdapterProvider provider = new OneBotWsAdapterProvider(
                    objectMapper, new OneBotProtocolHandler(objectMapper, jsonCodec), jsonCodec, wsFactory);
            assertThrows(IllegalArgumentException.class,
                    () -> provider.createBot(BotKey.of("onebot", "10001"),
                            Map.of("url", "http://127.0.0.1:1")));
            assertThrows(IllegalArgumentException.class,
                    () -> provider.createBot(BotKey.of("onebot", "10001"), Map.of()));
            Map<String, Object> badTimeout = new HashMap<>();
            badTimeout.put("url", "ws://127.0.0.1:1");
            badTimeout.put("timeout", 0);
            assertThrows(IllegalArgumentException.class,
                    () -> provider.createBot(BotKey.of("onebot", "10001"), badTimeout));
        } finally {
            wsFactory.close();
        }
    }

    @Test
    void appliesDefaultsForOptionalFields() {
        OneBotWsConfig config = new OneBotWsConfig("ws://127.0.0.1:1", " ", null, null, null);

        assertEquals(30000, config.heartbeatInterval());
        assertEquals(3000, config.timeout());
        assertEquals(10, config.reconnectWaitSeconds());
        assertEquals(null, config.token());
        assertThrows(IllegalArgumentException.class, () -> new OneBotWsConfig("wss://x", null, -1, 1, 1));
    }

    @Test
    void resolvesTokenReferenceWithoutPersistingOrEchoingTheLiteral() {
        ObjectMapper objectMapper = new ObjectMapper();
        JsonCodec jsonCodec = new JsonCodec(objectMapper);
        WsClientFactory wsFactory = new WsClientFactory();
        Function<String, String> environment = name -> "ONEBOT_TEST_TOKEN".equals(name) ? "resolved-token" : null;
        try {
            OneBotWsAdapterProvider provider = new OneBotWsAdapterProvider(
                    objectMapper, new OneBotProtocolHandler(objectMapper, jsonCodec), jsonCodec, wsFactory, environment);
            YuniBot bot = provider.createBot(BotKey.of("onebot", "10001"),
                    Map.of("url", "ws://127.0.0.1:1", "token_ref", "env:ONEBOT_TEST_TOKEN"));
            OneBotProperties bound = (OneBotProperties) ReflectionTestUtils.getField(bot, "properties");
            assertEquals("resolved-token", bound.getToken());

            assertThrows(IllegalArgumentException.class,
                    () -> provider.createBot(BotKey.of("onebot", "10001"),
                            Map.of("url", "ws://127.0.0.1:1", "token_ref", "env:MISSING_TOKEN")));
            assertThrows(IllegalArgumentException.class,
                    () -> new OneBotWsConfig("ws://127.0.0.1:1", "literal", "env:ONEBOT_TEST_TOKEN", null, null, null));
        } finally {
            wsFactory.close();
        }
    }
}
