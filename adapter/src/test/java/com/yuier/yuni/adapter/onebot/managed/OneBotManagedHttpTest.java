package com.yuier.yuni.adapter.onebot.managed;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuier.yuni.adapter.config.OneBotProperties;
import com.yuier.yuni.adapter.onebot.OneBotProtocolHandler;
import com.yuier.yuni.adapter.onebot.transport.http.ManagedOneBotHttpEventController;
import com.yuier.yuni.adapter.onebot.transport.http.OneBotHttpEndpointRegistry;
import com.yuier.yuni.adapter.onebot.transport.http.OneBotHttpTransport;
import com.yuier.yuni.core.bot.BotKey;
import com.yuier.yuni.core.bot.JsonCodec;
import com.yuier.yuni.core.bot.YuniBot;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OneBotManagedHttpTest {

    @Test
    void managedHttpEndpointRegistersAuthenticatesDispatchesAndUnregisters() throws Exception {
        OneBotHttpEndpointRegistry registry = new OneBotHttpEndpointRegistry();
        OneBotProperties properties = new OneBotProperties();
        properties.setMode("http");
        properties.setToken("http-secret");
        BotKey key = BotKey.of("onebot", "10001");
        OneBotHttpTransport transport = new OneBotHttpTransport(properties, key, registry);
        BlockingQueue<String> events = new LinkedBlockingQueue<>();
        transport.setMessageConsumer(events::add);
        assertTrue(registry.find(key).isEmpty());
        transport.connect().get(1, TimeUnit.SECONDS);
        assertTrue(registry.find(key).isPresent());
        assertTrue(transport.isConnected());

        ManagedOneBotHttpEventController controller = new ManagedOneBotHttpEventController(registry);
        assertEquals(401, controller.receive("onebot", "10001", "Bearer wrong", "{}").getStatusCode().value());
        assertNull(events.poll(50, TimeUnit.MILLISECONDS));
        assertEquals(204, controller.receive("onebot", "10001", "Bearer http-secret", "{\"post_type\":\"meta_event\"}")
                .getStatusCode().value());
        assertEquals("{\"post_type\":\"meta_event\"}", events.poll(1, TimeUnit.SECONDS));
        assertEquals(404, controller.receive("onebot", "99999", "Bearer http-secret", "{}").getStatusCode().value());

        transport.disconnect().get(1, TimeUnit.SECONDS);
        assertTrue(registry.find(key).isEmpty());
        assertEquals(404, controller.receive("onebot", "10001", "Bearer http-secret", "{}").getStatusCode().value());
    }

    @Test
    void httpProviderBuildsIndependentBotAndResolvesSecretReference() {
        OneBotHttpEndpointRegistry registry = new OneBotHttpEndpointRegistry();
        ObjectMapper mapper = new ObjectMapper();
        JsonCodec codec = new JsonCodec(mapper);
        OneBotHttpAdapterProvider provider = new OneBotHttpAdapterProvider(
                mapper, new OneBotProtocolHandler(mapper, codec), codec, registry,
                name -> "HTTP_TOKEN_ENV".equals(name) ? "resolved-http-token" : null);
        YuniBot first = provider.createBot(BotKey.of("onebot", "10001"),
                Map.of("url", "http://127.0.0.1:1", "token_ref", "env:HTTP_TOKEN_ENV"));
        YuniBot second = provider.createBot(BotKey.of("onebot", "10001"),
                Map.of("url", "http://127.0.0.1:1"));
        assertEquals("onebot-http", provider.protocolType());
        assertNotNull(first);
        assertNotNull(second);
        OneBotProperties bound = (OneBotProperties) ReflectionTestUtils.getField(first, "properties");
        assertEquals("resolved-http-token", bound.getToken());
        assertEquals("http", bound.getMode());
        assertEquals("http://127.0.0.1:1", bound.getHttpUrl());
    }
}
