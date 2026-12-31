package com.yuier.yuni.core.event;

/**
 * 适配器侧的事件回调边界。
 *
 * <p>适配器完成协议翻译后，通过此接口把 {@link YuniEvent} 交给宿主。接口只描述
 * “把事件交给下一跳”这个动作：适配器不需要知道队列、代际闸门或 Spring 事件总线。
 * 生产链路中有两类实现/包装：</p>
 * <ul>
 *   <li>{@code AdapterEventGate.Route} 生成的代际守卫：只放行当前活动代际的事件；</li>
 *   <li>{@code BotEventIngress.Channel}：把事件接纳进所属适配器实例的有界队列。</li>
 * </ul>
 *
 * <p>注意：发布 Spring 事件的 {@code EventBridge} 不实现本接口。它是队列 worker
 * 下游的发布器，由 {@code BotEventIngress} 通过独立的 {@code Consumer<YuniEvent>}
 * 调用，不参与适配器侧的回调链。</p>
 */

@FunctionalInterface
public interface BotEventCallback {
    void onEvent(YuniEvent event);
}
