package com.yuier.yuni.adapter.onebot.managed;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.net.URI;

/**
 * OneBot WS 接入实例的可配置项。缺省值沿用应用现有的 WS 配置。
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record OneBotWsConfig(String url,
                             String token,
                             String tokenRef,
                             Integer heartbeatInterval,
                             Integer timeout,
                             Integer reconnectWaitSeconds) {

    public OneBotWsConfig(String url,
                          String token,
                          Integer heartbeatInterval,
                          Integer timeout,
                          Integer reconnectWaitSeconds) {
        this(url, token, null, heartbeatInterval, timeout, reconnectWaitSeconds);
    }

    public OneBotWsConfig {
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("OneBot WS url 不能为空");
        }
        URI uri = URI.create(url.trim());
        if (!"ws".equalsIgnoreCase(uri.getScheme()) && !"wss".equalsIgnoreCase(uri.getScheme())) {
            throw new IllegalArgumentException("OneBot WS url 必须使用 ws 或 wss: " + url);
        }
        if (uri.getHost() == null) {
            throw new IllegalArgumentException("OneBot WS url 缺少主机: " + url);
        }
        heartbeatInterval = heartbeatInterval == null ? 30000 : positive(heartbeatInterval, "heartbeatInterval");
        timeout = timeout == null ? 3000 : positive(timeout, "timeout");
        reconnectWaitSeconds = reconnectWaitSeconds == null ? 10 : positive(reconnectWaitSeconds, "reconnectWaitSeconds");
        if (token != null && token.isBlank()) {
            token = null;
        }
        if (tokenRef != null && tokenRef.isBlank()) {
            tokenRef = null;
        }
        if (token != null && tokenRef != null) {
            throw new IllegalArgumentException("token 与 token_ref 不能同时配置");
        }
        if (tokenRef != null && (!tokenRef.startsWith("env:") || tokenRef.length() == 4)) {
            throw new IllegalArgumentException("token_ref 目前只支持 env:环境变量名");
        }
    }

    private static int positive(Integer value, String field) {
        if (value <= 0) {
            throw new IllegalArgumentException(field + " must be positive");
        }
        return value;
    }
}
