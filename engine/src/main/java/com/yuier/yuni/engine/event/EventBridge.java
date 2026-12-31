package com.yuier.yuni.engine.event;

import com.yuier.yuni.core.event.YuniEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * 入站队列下游的 Spring 事件发布器。
 *
 * <p>它不是适配器侧回调：{@code BotEventIngress} 的 worker 出队后，通过
 * {@code Consumer<YuniEvent>} 调用 {@link #publish(YuniEvent)}。这个类只负责将已经
 * 翻译完成的事件发布到 Spring 事件总线。</p>
 */

@Slf4j
@Component
public class EventBridge {

    @Autowired
    ApplicationEventPublisher springPublisher;

    /**
     * 把领域事件发布到 Spring 事件总线。
     *
     * @param event 已完成协议翻译的 Yuni 事件
     */
    public void publish(YuniEvent event) {
        springPublisher.publishEvent(event);
        // 处理广播流程见 YuniEventDispatcher
    }
}
