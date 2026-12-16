package com.yuier.yuni.engine.adapter;

import com.yuier.yuni.core.bot.AdapterHttpGateway;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 宿主通用 HTTP 入站网关端点；不包含具体平台协议逻辑。
 */
@RestController
@RequestMapping("/adapter/http")
public class AdapterHttpGatewayController {

    private final AdapterHttpGatewayService gateway;

    public AdapterHttpGatewayController(AdapterHttpGatewayService gateway) {
        this.gateway = gateway;
    }

    @PostMapping("/{protocol}/{botId}")
    public ResponseEntity<String> receive(@PathVariable("protocol") String protocol,
                                          @PathVariable("botId") String botId,
                                          @RequestHeader(value = "Authorization", required = false) String authorization,
                                          @RequestBody String body) {
        AdapterHttpGateway.Handler handler = gateway.find(protocol, botId).orElse(null);
        if (handler == null) {
            return ResponseEntity.notFound().build();
        }
        AdapterHttpGateway.Response response = handler.handle(body, authorization);
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(response.status());
        return response.body() == null || response.body().isEmpty()
                ? builder.build() : builder.body(response.body());
    }
}
