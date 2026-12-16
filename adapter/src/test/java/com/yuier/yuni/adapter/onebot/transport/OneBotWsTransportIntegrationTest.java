package com.yuier.yuni.adapter.onebot.transport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuier.yuni.adapter.config.OneBotProperties;
import com.yuier.yuni.adapter.onebot.transport.ws.OneBotWsTransport;
import com.yuier.yuni.core.bot.JsonCodec;
import com.yuier.yuni.runtime.transport.ws.WsClientFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 对实际 OneBot 服务的最小契约验证。URL 和 Token 仅从环境变量读取。
 */
@EnabledIfEnvironmentVariable(named = "YUNI_ONEBOT_WS_URL", matches = ".+")
class OneBotWsTransportIntegrationTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void connectsWithConfiguredTokenAndCallsLoginInfo() throws Exception {
        String baseUrl = System.getenv("YUNI_ONEBOT_WS_URL").replaceAll("/+$", "");
        String token = System.getenv().getOrDefault("YUNI_ONEBOT_WS_TOKEN", "");

        OneBotProperties properties = new OneBotProperties();
        properties.getWs().setUrl(baseUrl);
        properties.getWs().setHeartbeatInterval(30000);
        properties.getWs().setTimeout(3000);
        properties.getWs().setReconnectWaitSeconds(5);
        properties.setToken(token);

        try (WsClientFactory factory = new WsClientFactory()) {
            OneBotWsTransport transport = new OneBotWsTransport(
                    properties, new JsonCodec(objectMapper), factory);
            try {
                transport.connect().get(10, TimeUnit.SECONDS);
                assertTrue(transport.isConnected());

                String response = transport.sendApiRequest("get_login_info", Map.of());
                JsonNode parsed = objectMapper.readTree(response);
                assertEquals(0, parsed.path("retcode").asInt());
                assertTrue(parsed.path("data").path("user_id").isNumber());
                assertFalse(parsed.path("data").path("nickname").asText().isBlank());
            } finally {
                transport.disconnect().get(5, TimeUnit.SECONDS);
            }
        }
    }
}
