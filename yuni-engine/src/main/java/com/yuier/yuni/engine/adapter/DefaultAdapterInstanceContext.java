package com.yuier.yuni.engine.adapter;

import com.yuier.yuni.core.bot.AdapterInstanceContext;
import com.yuier.yuni.core.bot.BotKey;

import java.util.ArrayList;
import java.util.List;

/**
 * 适配器实例代际的资源作用域；关闭幂等、逆序释放，单项失败不阻断其他资源。
 */
public final class DefaultAdapterInstanceContext implements AdapterInstanceContext {
    private final BotKey botKey;
    private final List<AutoCloseable> resources = new ArrayList<>();
    private boolean closed;

    public DefaultAdapterInstanceContext(BotKey botKey) {
        this.botKey = botKey;
    }

    @Override public BotKey botKey() { return botKey; }

    @Override
    public synchronized void onClose(AutoCloseable resource) {
        if (closed) {
            throw new IllegalStateException("适配器实例上下文已关闭");
        }
        resources.add(resource);
    }

    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        for (int i = resources.size() - 1; i >= 0; i--) {
            try {
                resources.get(i).close();
            } catch (Exception ignored) {
                // 由适配器连接关闭错误负责上报；资源清理尽力而为
            }
        }
        resources.clear();
    }
}
