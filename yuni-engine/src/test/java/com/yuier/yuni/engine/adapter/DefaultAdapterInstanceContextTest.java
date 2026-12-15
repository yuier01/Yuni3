package com.yuier.yuni.engine.adapter;

import com.yuier.yuni.core.bot.BotKey;
import com.yuier.yuni.engine.bot.DefaultBotCapabilityRegistry;
import com.yuier.yuni.core.bot.AdapterHttpGateway;
import com.yuier.yuni.engine.adapter.AdapterHttpGatewayService;
import com.yuier.yuni.engine.adapter.SimpleAdapterHostServices;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DefaultAdapterInstanceContextTest {
    private interface SampleCapability {
        String value();
    }
    @Test
    void scopesResourcesToInstanceInReverseOrder() {
        DefaultAdapterInstanceContext context = new DefaultAdapterInstanceContext(BotKey.of("onebot", "1"));
        List<String> order = new ArrayList<>();
        context.onClose(() -> order.add("first"));
        context.onClose(() -> order.add("second"));
        context.close();
        context.close();
        assertEquals(List.of("second", "first"), order, "关闭幂等且逆序释放");
        assertThrows(IllegalStateException.class, () -> context.onClose(() -> { }));
    }

    @Test
    void publishesCapabilityForKeyAndRevokesOnGenerationClose() {
        DefaultBotCapabilityRegistry registry = new DefaultBotCapabilityRegistry();
        BotKey key = BotKey.of("custom", "42");
        DefaultAdapterInstanceContext context = new DefaultAdapterInstanceContext(key, registry);
        SampleCapability capability = () -> "ok";
        context.registerCapability(SampleCapability.class, capability);
        assertTrue(registry.find(key, SampleCapability.class).isEmpty(), "未激活候选不能暴露能力");
        context.activate();
        var lease = registry.lease(key, SampleCapability.class).orElseThrow();
        assertTrue(lease.isValid());
        assertEquals("ok", lease.capability().value());
        context.close();
        assertTrue(registry.find(key, SampleCapability.class).isEmpty());
    }

    @Test
    void hostGatewayRoutesAreOwnedByInstanceContext() {
        AdapterHttpGatewayService gateway = new AdapterHttpGatewayService();
        AdapterHostServicesHolder holder = new AdapterHostServicesHolder(gateway);
        DefaultAdapterInstanceContext context = new DefaultAdapterInstanceContext(
                BotKey.of("onebot", "1"), null, holder.services);
        AdapterHttpGateway scoped = context.host(AdapterHttpGateway.class);
        scoped.register("onebot", "1", (body, auth) -> AdapterHttpGateway.Response.noContent());
        assertTrue(gateway.find("onebot", "1").isPresent());
        context.close();
        assertTrue(gateway.find("onebot", "1").isEmpty(), "实例关闭后路由必须自动注销");
    }

    private static final class AdapterHostServicesHolder {
        private final SimpleAdapterHostServices services = new SimpleAdapterHostServices();
        private AdapterHostServicesHolder(AdapterHttpGatewayService gateway) {
            services.register(AdapterHttpGateway.class, gateway);
        }
    }
}
