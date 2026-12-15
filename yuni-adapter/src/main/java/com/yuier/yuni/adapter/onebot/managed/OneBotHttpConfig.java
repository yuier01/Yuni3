package com.yuier.yuni.adapter.onebot.managed;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.net.URI;

/**
 * OneBot HTTP 接入实例的配置。token_ref 只支持 env:环境变量名。
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record OneBotHttpConfig(String url, String token, String tokenRef) {

    public OneBotHttpConfig {
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("OneBot HTTP url 不能为空");
        }
        URI uri = URI.create(url.trim());
        if (!"http".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(uri.getScheme())) {
            throw new IllegalArgumentException("OneBot HTTP url 必须使用 http 或 https: " + url);
        }
        if (uri.getHost() == null) {
            throw new IllegalArgumentException("OneBot HTTP url 缺少主机: " + url);
        }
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
}
