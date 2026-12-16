package com.yuier.yuni.adapter.onebot.transport.http;

import com.yuier.yuni.core.bot.BotKey;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 受管 OneBot HTTP 实例的统一入站端点。
 *
 * <p>上游按机器人键 POST 到 {@code /onebot/http/{platform}/{botId}}。
 * 端点只把事件交给当前注册的传输对象，具体协议解析、核心入站接纳和代际过滤
 * 仍由适配器及运行时完成。</p>
 */
@RestController
@RequestMapping("/onebot/http")
public class ManagedOneBotHttpEventController {

    private final OneBotHttpEndpointRegistry endpoints;

    public ManagedOneBotHttpEventController(OneBotHttpEndpointRegistry endpoints) {
        this.endpoints = endpoints;
    }

    @PostMapping("/{platform}/{botId}")
    public ResponseEntity<Void> receive(@PathVariable String platform,
                                        @PathVariable String botId,
                                        @RequestHeader(value = "Authorization", required = false) String authorization,
                                        @RequestBody String rawJson) {
        BotKey key;
        try {
            key = BotKey.of(platform, botId);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.notFound().build();
        }
        OneBotHttpTransport transport = endpoints.find(key).orElse(null);
        if (transport == null) {
            return ResponseEntity.notFound().build();
        }
        if (!transport.acceptsBearerToken(authorization)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        transport.receiveEvent(rawJson);
        return ResponseEntity.noContent().build();
    }
}
