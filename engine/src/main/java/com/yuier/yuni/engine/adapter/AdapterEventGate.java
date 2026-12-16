package com.yuier.yuni.engine.adapter;

import com.yuier.yuni.core.event.BotEventCallback;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 一个机器人键的入站事件代际闸门。
 *
 * <p>适配器可以在候选启动时建立连接，但只有当前活动代际登记的回调才能把事件
 * 交给业务。切换时一次引用替换就使旧代际迟到的事件失效，避免同一账号的新旧
 * 连接在重叠窗口重复投递。事件去重和持久队列仍属于后续核心 Ingress。</p>
 */
final class AdapterEventGate {

    private final Object target;
    private final AtomicReference<Route> active = new AtomicReference<>();

    AdapterEventGate(Object target) {
        this.target = target;
    }

    Route newRoute() {
        return new Route();
    }

    void activate(Route route) {
        Objects.requireNonNull(route, "route");
        active.set(route);
    }

    void deactivate(Route route) {
        active.compareAndSet(route, null);
    }

    final class Route {

        private final Object callback;

        private Route() {
            if (target instanceof BotEventCallback delegate) {
                BotEventCallback guarded = event -> {
                    if (active.get() == this) {
                        delegate.onEvent(event);
                    }
                };
                this.callback = guarded;
            } else {
                // 非标准回调保留原行为，供遗留测试桩和过渡实现使用。
                this.callback = target;
            }
        }

        Object callback() {
            return callback;
        }
    }
}
