package com.yuier.yuni.adapter.onebot.managed;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.jsontype.NamedType;
import com.yuier.yuni.adapter.config.OneBotProperties;
import com.yuier.yuni.adapter.onebot.OneBotBot;
import com.yuier.yuni.adapter.onebot.OneBotProtocolHandler;
import com.yuier.yuni.adapter.onebot.transport.http.OneBotHttpEndpointRegistry;
import com.yuier.yuni.adapter.onebot.transport.http.OneBotHttpTransport;
import com.yuier.yuni.core.bot.AdapterProvider;
import com.yuier.yuni.core.bot.AdapterHostServices;
import com.yuier.yuni.core.bot.AdapterInstanceContext;
import com.yuier.yuni.core.bot.AdapterHttpGateway;
import com.yuier.yuni.core.bot.SecretRefResolver;
import com.yuier.yuni.core.util.PolymorphicRegistrationProcessor;
import com.yuier.yuni.adapter.onebot.model.*;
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
    private volatile AdapterHttpGateway hostGateway;
    private volatile SecretRefResolver secretResolver;

    /**
     * 外部制品无 Spring 实例化入口。HTTP 入站路由在 attach 时从宿主取得。
     */
    public OneBotHttpAdapterProvider() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        mapper.setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
        new PolymorphicRegistrationProcessor().applyTo(mapper);
        mapper.registerSubtypes(
                new NamedType(MessageEvent.class, "message"),
                new NamedType(MessageSentEvent.class, "message_sent"),
                new NamedType(MetaEvent.class, "meta_event"),
                new NamedType(NoticeEvent.class, "notice"),
                new NamedType(RequestEvent.class, "request"));
        JsonCodec codec = new JsonCodec(mapper);
        this.objectMapper = mapper;
        this.protocolHandler = new OneBotProtocolHandler(mapper, codec);
        this.jsonCodec = codec;
        this.endpoints = null;
        this.environmentResolver = System::getenv;
    }

    @Override
    public void attach(AdapterHostServices host) {
        this.hostGateway = host.service(AdapterHttpGateway.class);
        this.secretResolver = host.service(SecretRefResolver.class);
    }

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
        return createBotWithGateway(botKey, configuration, hostGateway);
    }

    @Override
    public YuniBot createBot(BotKey botKey, Map<String, Object> configuration,
                             AdapterInstanceContext instanceContext) {
        return createBotWithGateway(botKey, configuration,
                instanceContext.host(AdapterHttpGateway.class));
    }

    private YuniBot createBotWithGateway(BotKey botKey, Map<String, Object> configuration,
                                         AdapterHttpGateway gateway) {
        OneBotHttpConfig config;
        try {
            config = objectMapper.convertValue(configuration, OneBotHttpConfig.class);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("OneBot HTTP 实例配置无效: " + e.getMessage(), e);
        }
        String token = config.token();
        if (config.tokenRef() != null) {
            SecretRefResolver resolver = this.secretResolver;
            if (resolver != null) {
                token = resolver.resolve(config.tokenRef());
            } else if (config.tokenRef().startsWith("env:")) {
                String variable = config.tokenRef().substring(4);
                token = environmentResolver.apply(variable);
                if (token == null || token.isBlank()) {
                    throw new IllegalArgumentException("token_ref 指向的环境变量未设置或为空: " + variable);
                }
            } else {
                throw new IllegalArgumentException("宿主未提供密钥解析器，且引用不是 env: 形式");
            }
        }
        OneBotProperties properties = new OneBotProperties();
        properties.setMode("http");
        properties.setToken(token);
        properties.getHttp().setUrl(config.url());
        OneBotHttpTransport transport = new OneBotHttpTransport(properties, botKey, endpoints, gateway);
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
