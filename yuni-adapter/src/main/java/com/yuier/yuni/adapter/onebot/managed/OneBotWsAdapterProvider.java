package com.yuier.yuni.adapter.onebot.managed;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.jsontype.NamedType;
import com.yuier.yuni.adapter.config.OneBotProperties;
import com.yuier.yuni.adapter.onebot.OneBotBot;
import com.yuier.yuni.adapter.onebot.OneBotProtocolHandler;
import com.yuier.yuni.adapter.onebot.model.MessageEvent;
import com.yuier.yuni.adapter.onebot.model.MessageSentEvent;
import com.yuier.yuni.adapter.onebot.model.MetaEvent;
import com.yuier.yuni.adapter.onebot.model.NoticeEvent;
import com.yuier.yuni.adapter.onebot.model.OneBotEvent;
import com.yuier.yuni.adapter.onebot.model.RequestEvent;
import com.yuier.yuni.adapter.onebot.transport.ws.OneBotWsTransport;
import com.yuier.yuni.core.bot.AdapterProvider;
import com.yuier.yuni.core.bot.AdapterHostServices;
import com.yuier.yuni.core.bot.SecretRefResolver;
import com.yuier.yuni.core.bot.BotKey;
import com.yuier.yuni.core.bot.JsonCodec;
import com.yuier.yuni.core.bot.YuniBot;
import com.yuier.yuni.runtime.transport.ws.WsClientFactory;
import com.yuier.yuni.core.util.PolymorphicRegistrationProcessor;

import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.function.Function;

/**
 * 按实例配置创建 OneBot WS Bot。每次调用都有独立的属性对象、传输对象和 Bot，
 * 仅共享宿主拥有的 WebSocket 客户端工厂。
 */
public final class OneBotWsAdapterProvider implements AdapterProvider {

    private final ObjectMapper objectMapper;
    private final OneBotProtocolHandler protocolHandler;
    private final JsonCodec jsonCodec;
    private final WsClientFactory wsClientFactory;
    private final Function<String, String> environmentResolver;
    private final boolean ownsWsClientFactory;
    private volatile SecretRefResolver secretResolver;

    @Override
    public void attach(AdapterHostServices host) {
        this.secretResolver = host == null ? null : host.service(SecretRefResolver.class);
    }

    /**
     * 外部制品实例化入口：提供者自行装配独立 ObjectMapper、OneBot 多态类型和
     * WS 客户端工厂，不依赖宿主 Spring 容器。
     */
    public OneBotWsAdapterProvider() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        mapper.setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
        PolymorphicRegistrationProcessor polymorphic = new PolymorphicRegistrationProcessor();
        polymorphic.applyTo(mapper);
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
        this.wsClientFactory = new WsClientFactory();
        this.environmentResolver = System::getenv;
        this.ownsWsClientFactory = true;
    }

    public OneBotWsAdapterProvider(ObjectMapper objectMapper,
                                   OneBotProtocolHandler protocolHandler,
                                   JsonCodec jsonCodec,
                                   WsClientFactory wsClientFactory) {
        this(objectMapper, protocolHandler, jsonCodec, wsClientFactory, System::getenv);
    }

    OneBotWsAdapterProvider(ObjectMapper objectMapper,
                            OneBotProtocolHandler protocolHandler,
                            JsonCodec jsonCodec,
                            WsClientFactory wsClientFactory,
                            Function<String, String> environmentResolver) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
        this.protocolHandler = Objects.requireNonNull(protocolHandler, "protocolHandler");
        this.jsonCodec = Objects.requireNonNull(jsonCodec, "jsonCodec");
        this.wsClientFactory = Objects.requireNonNull(wsClientFactory, "wsClientFactory");
        this.environmentResolver = Objects.requireNonNull(environmentResolver, "environmentResolver");
        this.ownsWsClientFactory = false;
    }

    @Override
    public String protocolType() {
        return "onebot";
    }

    @Override
    public YuniBot createBot(BotKey botKey, Map<String, Object> configuration) {
        Objects.requireNonNull(botKey, "botKey");
        OneBotWsConfig config;
        try {
            config = objectMapper.convertValue(configuration, OneBotWsConfig.class);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("OneBot WS 实例配置无效: " + e.getMessage(), e);
        }
        OneBotProperties properties = new OneBotProperties();
        properties.setMode("ws");
        properties.setToken(resolveToken(config));
        properties.getWs().setUrl(config.url());
        properties.getWs().setHeartbeatInterval(config.heartbeatInterval());
        properties.getWs().setTimeout(config.timeout());
        properties.getWs().setReconnectWaitSeconds(config.reconnectWaitSeconds());
        OneBotWsTransport transport = new OneBotWsTransport(properties, jsonCodec, wsClientFactory);
        return new OneBotBot(properties, protocolHandler, transport, jsonCodec, botKey.botId());
    }

    @Override
    public void close() {
        if (ownsWsClientFactory) {
            wsClientFactory.close();
        }
    }

    private String resolveToken(OneBotWsConfig config) {
        if (config.tokenRef() == null) {
            return config.token();
        }
        SecretRefResolver resolver = this.secretResolver;
        if (resolver != null) {
            return resolver.resolve(config.tokenRef());
        }
        if (!config.tokenRef().startsWith("env:")) {
            throw new IllegalArgumentException("宿主未提供密钥解析器，且引用不是 env: 形式");
        }
        String variable = config.tokenRef().substring(4);
        String value = environmentResolver.apply(variable);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("token_ref 指向的环境变量未设置或为空: " + variable);
        }
        return value;
    }

    /**
     * 把现有启动属性投影为实例配置，供从全局配置引导首个实例的过渡路径使用。
     */
    public static Map<String, Object> configurationFrom(OneBotProperties source) {
        Objects.requireNonNull(source, "source");
        Map<String, Object> configuration = new LinkedHashMap<>();
        configuration.put("url", source.getWsUrl());
        if (source.getToken() != null && !source.getToken().isBlank()) {
            configuration.put("token", source.getToken());
        }
        configuration.put("heartbeat_interval", source.getWsHeartbeatInterval());
        configuration.put("timeout", source.getWsTimeout());
        configuration.put("reconnect_wait_seconds", source.getWsReconnectWaitSeconds());
        return configuration;
    }
}
