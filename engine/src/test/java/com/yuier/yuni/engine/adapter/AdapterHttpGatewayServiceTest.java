package com.yuier.yuni.engine.adapter;

import com.yuier.yuni.core.bot.AdapterHttpGateway;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AdapterHttpGatewayServiceTest {

    @Test
    void registersCaseInsensitiveRouteAndReleasesItOnClose() throws Exception {
        AdapterHttpGatewayService gateway = new AdapterHttpGatewayService();
        AtomicReference<String> received = new AtomicReference<>();
        AdapterHttpGateway.Handler handler = (body, auth) -> {
            received.set(body + ":" + auth);
            return AdapterHttpGateway.Response.noContent();
        };
        AutoCloseable route = gateway.register("OneBot", "10001", handler);
        assertSame(handler, gateway.find("onebot", "10001").orElseThrow());
        assertTrue(gateway.find("onebot", "unknown").isEmpty());
        assertThrows(IllegalStateException.class, () -> gateway.register("onebot", "10001", handler));
        AdapterHttpGateway.Response response = gateway.find("onebot", "10001")
                .orElseThrow().handle("{}", "Bearer t");
        assertEquals(204, response.status());
        assertEquals("{}:Bearer t", received.get());
        route.close();
        assertFalse(gateway.find("onebot", "10001").isPresent());
    }
}
