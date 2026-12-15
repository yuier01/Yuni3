package com.yuier.yuni.engine.adapter;

import com.yuier.yuni.core.bot.BotKey;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * 一个适配器接入实例的不可变期望配置。
 */
public record AdapterInstanceSpec(String instanceId,
                                  String protocolType,
                                  BotKey botKey,
                                  Map<String, Object> configuration) {

    public AdapterInstanceSpec {
        instanceId = requireText(instanceId, "instanceId");
        protocolType = requireText(protocolType, "protocolType").toLowerCase(Locale.ROOT);
        Objects.requireNonNull(botKey, "botKey");
        Objects.requireNonNull(configuration, "configuration");
        configuration = Collections.unmodifiableMap(new LinkedHashMap<>(configuration));
    }

    public AdapterInstanceSpec withConfiguration(Map<String, Object> newConfiguration) {
        return new AdapterInstanceSpec(instanceId, protocolType, botKey, newConfiguration);
    }

    private static String requireText(String value, String field) {
        Objects.requireNonNull(value, field);
        if (value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value.trim();
    }
}
