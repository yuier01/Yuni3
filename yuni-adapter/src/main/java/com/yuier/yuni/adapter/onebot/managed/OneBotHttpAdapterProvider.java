package com.yuier.yuni.adapter.onebot.managed;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuier.yuni.adapter.config.OneBotProperties;
import com.yuier.yuni.adapter.onebot.OneBotBot;
import com.yuier.yuni.adapter.onebot.OneBotProtocolHandler;
import com.yuier.yuni.adapter.onebot.transport.http.OneBotHttpEndpointRegistry;
import com.yuier.yuni.adapter.onebot.transport.http.OneBotHttpTransport;
import com.yuier.yuni.core.bot.AdapterProvider;
import com.yuier.yuni.core.bot.BotKey;
import com.yuier.yuni.core.bot.JsonCodec;
import com.yuier.yuni.core.bot.YuniBot;

import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.function.Function;

/**
 * 按实例配置创建 OneBot HTTP 接入。事件进入统一端点后交给对应 Bot 翻译。
 */
public final class OneBotHttpAdapterProvider implements AdapterProvider {

    private final ObjectMapper objectMapper;
    private final OneBotProtocolHandler protocolHandler;
    private final JsonCodec jsonCodec;
    private final OneBotHttpEndpointRegistry endpoints;
    private final Function<String, String> environmentResolver;

    public OneBotHttpAdapterProvider(ObjectMapper objectMapper,
                                     OneBotProtocolHandler protocolHandler,
                                     JsonCodec jsonCodec,
                                     OneBotHttpEndpointRegistry endpoints) {
        this(objectMapper, protocolHandler, jsonCodec, endpoints, System::getenv);
    }

    OneBotHttpAdapterProvider(ObjectMapper objectMapper,
                              OneBotProtocolHandler protocolHandler,
                              JsonCodec jsonCodec,
                              OneBotHttpEndpointRegistry endpoints,
                              Function<String, String> environmentResolver) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
        this.protocolHandler = Objects.requireNonNull(protocolHandler, "protocolHandler");
        this.jsonCodec = Objects.requireNonNull(jsonCodec, "jsonCodec");
        this.endpoints = Objects.requireNonNull(endpoints, "endpoints");
        this.environmentResolver = Objects.requireNonNull(environmentResolver, "environmentResolver");
    }

    @Override
    public String protocolType() {
        return "onebot-http";
    }

    @Override
    public YuniBot createBot(BotKey botKey, Map<String, Object> configuration) {
        OneBotHttpConfig config;
        try {
            config = objectMapper.convertValue(configuration, OneBotHttpConfig.class);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("OneBot HTTP 实例配置无效: " + e.getMessage(), e);
        }
        String token = config.token();
        if (config.tokenRef() != null) {
            String variable = config.tokenRef().substring(4);
            token = environmentResolver.apply(variable);
            if (token == null || token.isBlank()) {
                throw new IllegalArgumentException("token_ref 指向的环境变量未设置或为空: " + variable);
            }
        }
        OneBotProperties properties = new OneBotProperties();
        properties.setMode("http");
        properties.setToken(token);
        properties.getHttp().setUrl(config.url());
        OneBotHttpTransport transport = new OneBotHttpTransport(properties, botKey, endpoints);
        return new OneBotBot(properties, protocolHandler, transport, jsonCodec, botKey.botId());
    }

    public static Map<String, Object> configurationFrom(OneBotProperties source) {
        Objects.requireNonNull(source, "source");
        Map<String, Object> configuration = new LinkedHashMap<>();
        configuration.put("url", source.getHttpUrl());
        if (source.getToken() != null && !source.getToken().isBlank()) {
            configuration.put("token", source.getToken());
        }
        return configuration;
    }
}
