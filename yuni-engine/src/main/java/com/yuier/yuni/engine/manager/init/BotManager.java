package com.yuier.yuni.engine.manager.init;

import com.yuier.yuni.core.bot.BotStatus;
import com.yuier.yuni.core.bot.BotHandle;
import com.yuier.yuni.core.bot.BotKey;
import com.yuier.yuni.core.bot.BotRegistry;
import com.yuier.yuni.core.bot.YuniBot;
import com.yuier.yuni.core.bot.YuniBotFactory;
import com.yuier.yuni.engine.event.EventBridge;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.support.DefaultSingletonBeanRegistry;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * @Title: BotManager
 * @Author yuier
 * @Package com.yuier.yuni.engine.manager.init
 * @Date 2026/06/09
 * @description: Bot 管理器。
 *               在启动时根据 yuni.protocol.type 从所有 YuniBotFactory 中选择匹配的工厂、
 *               创建适配器实例、为它注册稳定机器人句柄、绑定业务回调并建立连接。
 *               适配器模块只需提供 YuniBotFactory 实现即可被自动发现。
 */

@Slf4j
@Component
public class BotManager {

    @Value("${yuni.protocol.type:}")
    private String protocolType;

    @Autowired
    private List<YuniBotFactory> botFactories;
    @Autowired
    private EventBridge eventBridge;
    @Autowired
    private ConfigurableApplicationContext applicationContext;
    @Autowired
    private BotRegistry botRegistry;

    @Getter
    private BotHandle bot;

    private BotRegistry.Registration registration;

    /**
     * 初始化 bot 连接：
     * 1. 根据配置发现匹配的 YuniBotFactory
     * 2. 调用工厂创建 YuniBot 实例
     * 3. 为创建的 bot 注册稳定句柄，并把句柄暴露给容器
     * 4. 注册业务层事件回调
     * 5. 建立与聊天前端的连接
     */
    public void startBot() {
        if (bot != null) {
            log.warn("机器人已经启动，忽略重复初始化");
            return;
        }
        if (protocolType == null || protocolType.isBlank()) {
            log.warn("未配置 yuni.protocol.type，跳过 bot 连接初始化");
            return;
        }

        YuniBotFactory factory = botFactories.stream()
                .filter(f -> protocolType.equals(f.getProtocolType()))
                .findFirst()
                .orElse(null);

        if (factory == null) {
            log.error("未找到匹配的 YuniBotFactory: protocolType={}, 可用工厂: {}",
                    protocolType, botFactories.stream().map(YuniBotFactory::getProtocolType).toList());
            return;
        }

        log.info("使用 {} 工厂创建 bot...", factory.getProtocolType());
        YuniBot created = factory.createBot();
        BotKey botKey = BotKey.of(created.getPlatform(), created.getBotId());
        registration = botRegistry.register(botKey);
        registration.bind(created);
        bot = registration.handle();

        // 容器和业务只拿到稳定句柄，不持有可被替换的适配器代际对象
        DefaultSingletonBeanRegistry registry =
                (DefaultSingletonBeanRegistry) applicationContext.getBeanFactory();
        registry.registerSingleton("yuniBot", bot);

        log.info("注册业务事件回调...");
        created.setEventCallback(eventBridge);

        log.info("建立与聊天前端的连接: {}", botKey);
        created.connect().thenRun(() -> {
            if (created.getStatus() == BotStatus.ONLINE) {
                log.info("Bot [{}] 已成功连接", bot.getBotId());
            } else {
                log.warn("Bot [{}] 连接状态: {}", bot.getBotId(), bot.getStatus());
            }
        }).exceptionally(e -> {
            log.error("Bot 连接失败: {}", e.getMessage());
            return null;
        });
    }

    /** 获取稳定机器人句柄；它会在调用时解析到当前接入代际。 */
    public BotHandle getBot() {
        if (bot == null) {
            throw new IllegalStateException("Bot 尚未初始化，请检查 yuni.protocol.type 配置");
        }
        return bot;
    }
}
