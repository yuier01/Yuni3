package com.yuier.yuni.engine.adapter;

import com.yuier.yuni.core.bot.BotKey;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DefaultAdapterInstanceContextTest {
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
}
