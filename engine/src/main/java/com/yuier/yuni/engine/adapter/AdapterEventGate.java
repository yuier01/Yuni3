package com.yuier.yuni.engine.adapter;

import com.yuier.yuni.core.event.BotEventCallback;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 一个机器人键的入站事件代际闸门。
 *
 * <p>适配器可以在候选启动时建立连接，但只有当前活动代际登记的回调才能把事件
 * 交给该实例的 Channel。切换时一次引用替换就使旧代际迟到的事件失效，避免同一账号
 * 的新旧连接在重叠窗口重复投递；事件去重和排队由下游 Channel 负责。</p>
 */
final class AdapterEventGate {

    private final BotEventCallback target;
    private final AtomicReference<Route> active = new AtomicReference<>();

    AdapterEventGate(BotEventCallback target) {
        this.target = Objects.requireNonNull(target, "target");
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

        private final BotEventCallback callback;

        private Route() {
            this.callback = event -> {
                if (active.get() == this) {
                    target.onEvent(event);
                }
            };
        }

        BotEventCallback callback() {
            return callback;
        }
    }
}
