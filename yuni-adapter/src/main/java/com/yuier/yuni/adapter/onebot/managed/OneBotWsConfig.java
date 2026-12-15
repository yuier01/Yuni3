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
                             Integer heartbeatInterval,
                             Integer timeout,
                             Integer reconnectWaitSeconds) {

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
    }

    private static int positive(Integer value, String field) {
        if (value <= 0) {
            throw new IllegalArgumentException(field + " must be positive");
        }
        return value;
    }
}
