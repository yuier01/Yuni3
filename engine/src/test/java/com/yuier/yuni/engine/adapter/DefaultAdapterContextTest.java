package com.yuier.yuni.engine.adapter;

import com.yuier.yuni.core.bot.AdapterProvider;
import com.yuier.yuni.core.bot.BotKey;
import com.yuier.yuni.core.bot.YuniBot;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class DefaultAdapterContextTest {

    @Test
    void registersProtocolAndClosesResourcesInReverseOrder() throws Exception {
        AdapterProvider provider = new AdapterProvider() {
            @Override public String protocolType() { return "echo"; }
            @Override public YuniBot createBot(BotKey key, Map<String, Object> config) { return null; }
            @Override public void close() { }
        };
        DefaultAdapterContext context = new DefaultAdapterContext(null);
        List<String> closed = new ArrayList<>();
        context.onClose(() -> closed.add("first"));
        context.onClose(() -> closed.add("second"));
        context.registerProtocol("echo", provider);
        assertEquals(provider, context.protocols().get("echo"));
        assertThrows(IllegalStateException.class, () -> context.registerProtocol("echo", provider));
        context.close();
        assertEquals(List.of("second", "first"), closed);
        assertThrows(IllegalStateException.class, () -> context.registerProtocol("other", provider));
    }
}
