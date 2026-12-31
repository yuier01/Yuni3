package com.yuier.yuni.adapter.onebot.transport.http;

import com.yuier.yuni.adapter.config.OneBotProperties;
import com.yuier.yuni.adapter.onebot.transport.OneBotTransport;
import com.yuier.yuni.core.bot.BotKey;
import com.yuier.yuni.core.bot.AdapterHttpGateway;
import com.yuier.yuni.core.bot.JsonCodec;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestTemplate;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * @Title: OneBotHttpTransport
 * @Author yuier
 * @Package com.yuier.yuni.adapter.onebot.transport.http
 * @Date 2026/06/09
 * @description: OneBot HTTP 传输层实现。
 *               通过 HTTP POST 接收事件推送，
 *               通过 HTTP POST 向 OneBot API 发送请求。
 */

@Slf4j
public class OneBotHttpTransport implements OneBotTransport {

    private final OneBotProperties properties;
    private final RestTemplate restTemplate;
    private final BotKey managedBotKey;
    private final OneBotHttpEndpointRegistry endpointRegistry;
    private final AdapterHttpGateway hostGateway;
    private volatile AutoCloseable hostRoute;

    /** 事件回调（由 OneBotBot 注入） */
    private Consumer<String> httpMessageConsumer;

    public OneBotHttpTransport(OneBotProperties properties) {
        this(properties, null, null);
    }

    public OneBotHttpTransport(OneBotProperties properties,
                               BotKey managedBotKey,
                               OneBotHttpEndpointRegistry endpointRegistry) {
        this(properties, managedBotKey, endpointRegistry, null);
    }

    public OneBotHttpTransport(OneBotProperties properties,
                               BotKey managedBotKey,
                               OneBotHttpEndpointRegistry endpointRegistry,
                               AdapterHttpGateway hostGateway) {
        this.properties = properties;
        this.managedBotKey = managedBotKey;
        this.endpointRegistry = endpointRegistry;
        this.hostGateway = hostGateway;
        this.restTemplate = new RestTemplate();
    }

    @Override
    public CompletableFuture<Void> connect() {
        if (managedBotKey != null && hostGateway != null) {
            try {
                hostRoute = hostGateway.register(managedBotKey.platform(), managedBotKey.botId(),
                        (body, authorization) -> {
                            if (!acceptsBearerToken(authorization)) {
                                return AdapterHttpGateway.Response.unauthorized();
                            }
                            receiveEvent(body);
                            return AdapterHttpGateway.Response.noContent();
                        });
            } catch (RuntimeException error) {
                return CompletableFuture.failedFuture(error);
            }
        }
        if (managedBotKey != null && endpointRegistry != null) {
            endpointRegistry.register(managedBotKey, this);
        }
        log.info("[OneBotHttpTransport] HTTP 传输层就绪，等待 OneBot 事件推送");
        return CompletableFuture.completedFuture(null);
    }

    @Override
    public CompletableFuture<Void> disconnect() {
        AutoCloseable route = hostRoute;
        hostRoute = null;
        if (route != null) {
            try {
                route.close();
            } catch (Exception e) {
                log.warn("[OneBotHttpTransport] 注销宿主 HTTP 路由失败", e);
            }
        }
        if (managedBotKey != null && endpointRegistry != null) {
            endpointRegistry.unregister(managedBotKey, this);
        }
        log.info("[OneBotHttpTransport] HTTP 传输层已断开");
        return CompletableFuture.completedFuture(null);
    }

    @Override
    public String sendApiRequest(String action, Map<String, Object> params) {
        String url = properties.getHttpUrl() + "/" + action;
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (properties.getToken() != null && !properties.getToken().isBlank()) {
            headers.setBearerAuth(properties.getToken());
        }

        HttpEntity<Map<String, Object>> request = new HttpEntity<>(
                params != null ? params : new HashMap<>(), headers);

        log.debug("[OneBotHttpTransport] POST {} params={}", url, params);
        ResponseEntity<String> response = restTemplate.postForEntity(url, request, String.class);
        // 返回完整的 OneBot 响应 JSON，由 OneBotBot 统一解析
        return response.getBody();
    }

    @Override
    public void setMessageConsumer(Consumer<String> messageConsumer) {
        this.httpMessageConsumer = messageConsumer;
    }

    @Override
    public boolean isConnected() {
        if (hostGateway != null) {
            return hostRoute != null;
        }
        if (managedBotKey == null || endpointRegistry == null) {
            return true; // 旧 HTTP 路径无连接概念
        }
        return endpointRegistry.find(managedBotKey).map(transport -> transport == this).orElse(false);
    }

    /**
     * 校验受管 HTTP 端点收到的 Bearer 令牌；未配置令牌时保持旧行为允许访问。
     */
    public boolean acceptsBearerToken(String authorization) {
        String expected = properties.getToken();
        if (expected == null || expected.isBlank()) {
            return true;
        }
        if (authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return false;
        }
        String supplied = authorization.substring(7).trim();
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                supplied.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 接收 OneBot HTTP POST 推送的事件 JSON
     * （由 Controller 调用）
     */
    public void receiveEvent(String rawJson) {
        if (httpMessageConsumer != null) {
            httpMessageConsumer.accept(rawJson);
        } else {
            log.warn("[OneBotHttpTransport] 收到事件推送但未注册回调，丢弃");
        }
    }
}
