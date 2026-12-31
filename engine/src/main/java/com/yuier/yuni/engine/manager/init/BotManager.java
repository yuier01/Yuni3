package com.yuier.yuni.engine.manager.init;

import com.yuier.yuni.core.bot.BotHandle;
import com.yuier.yuni.core.bot.BotKey;
import com.yuier.yuni.core.bot.BotRegistry;
import com.yuier.yuni.core.bot.YuniBot;
import com.yuier.yuni.core.bot.YuniBotFactory;
import com.yuier.yuni.engine.bot.ManagedBotModule;
import com.yuier.yuni.engine.adapter.AdapterOperationException;
import com.yuier.yuni.engine.adapter.AdapterStatus;
import com.yuier.yuni.engine.adapter.AdapterSupervisor;
import com.yuier.yuni.engine.event.EventBridge;
import com.yuier.yuni.runtime.module.ModuleDescriptor;
import com.yuier.yuni.runtime.module.ModuleGeneration;
import com.yuier.yuni.runtime.module.ModuleHost;
import com.yuier.yuni.runtime.module.ModuleLifecycleException;
import com.yuier.yuni.runtime.module.StopOutcome;
import com.yuier.yuni.runtime.module.StopResult;
import jakarta.annotation.PreDestroy;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.support.DefaultSingletonBeanRegistry;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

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
    @Value("${bot.qq:0}")
    private String botId;

    @Autowired(required = false)
    private List<YuniBotFactory> botFactories;
    @Autowired
    private EventBridge eventBridge;
    @Autowired
    private ConfigurableApplicationContext applicationContext;
    @Autowired
    private BotRegistry botRegistry;
    @Autowired
    private ModuleHost moduleHost;
    @Autowired
    private AdapterSupervisor adapterSupervisor;
    @Getter
    private BotHandle bot;

    private BotRegistry.Registration registration;
    private ModuleGeneration generation;

    private static final Duration START_TIMEOUT = Duration.ofSeconds(15);
    private static final Duration STOP_DRAIN_TIMEOUT = Duration.ofSeconds(2);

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
        if (adapterSupervisor != null) {
            Optional<List<AdapterStatus>> restored;
            try {
                restored = adapterSupervisor.restoreDesired();
            } catch (AdapterOperationException e) {
                throw new IllegalStateException("恢复适配器期望状态失败: " + e.getMessage(), e);
            }
            if (restored.isPresent()) {
                List<AdapterStatus> statuses = restored.get();
                if (statuses.isEmpty()) {
                    log.info("当前没有已配置的适配器实例，系统以无入站模式运行");
                    return;
                }
                AdapterStatus preferred = statuses.stream()
                        .filter(status -> botId.equals(status.botKey().botId()))
                        .findFirst()
                        .orElse(statuses.get(0));
                exposeDefaultBot(preferred.botKey());
                log.info("已恢复 {} 个适配器实例，默认句柄 {}", statuses.size(), preferred.botKey());
                return;
            }
        }
        if (protocolType == null || protocolType.isBlank()) {
            log.info("未配置启动时适配器工厂，系统以无入站模式运行");
            return;
        }

        List<YuniBotFactory> availableFactories = botFactories == null ? List.of() : botFactories;
        YuniBotFactory factory = availableFactories.stream()
                .filter(f -> protocolType.equals(f.getProtocolType()))
                .findFirst()
                .orElse(null);

        if (factory == null) {
            log.info("没有启动时适配器工厂 (protocolType={})，适配器实例需由制品创建",
                    protocolType);
            return;
        }

        log.info("使用 {} 工厂创建 bot...", factory.getProtocolType());
        YuniBot created = factory.createBot();
        BotKey botKey = BotKey.of(created.getPlatform(), created.getBotId());
        registration = botRegistry.register(botKey);
        bot = registration.handle();

        log.info("建立与聊天前端的连接: {}", botKey);
        // 兼容 YuniBotFactory 的直接启动路径：没有 AdapterSupervisor 时，不经过入站队列，
        // 把方法引用作为明确的 BotEventCallback 交给适配器。托管实例走 AdapterSupervisor 的 Channel。
        ManagedBotModule module = new ManagedBotModule(created, eventBridge::publish, START_TIMEOUT);
        generation = moduleHost.create(
                new ModuleDescriptor("adapter:" + factory.getProtocolType(), "configured"), ignored -> module);
        try {
            generation.start();
            generation.activate();
            registration.bind(created);
            log.info("Bot [{}] 已成功连接，适配器代际 {}", bot.getBotId(), generation.id());
        } catch (ModuleLifecycleException e) {
            log.error("Bot [{}] 启动失败: {}", bot.getBotId(), e.getMessage(), e);
        }

        // 容器和业务只拿到稳定句柄，不持有可被替换的适配器代际对象
        DefaultSingletonBeanRegistry registry =
                (DefaultSingletonBeanRegistry) applicationContext.getBeanFactory();
        registry.registerSingleton("yuniBot", bot);
    }

    private void exposeDefaultBot(BotKey key) {
        bot = botRegistry.get(key);
        DefaultSingletonBeanRegistry registry =
                (DefaultSingletonBeanRegistry) applicationContext.getBeanFactory();
        registry.registerSingleton("yuniBot", bot);
    }

    @PreDestroy
    public void shutdown() {
        if (generation != null) {
            try {
                StopResult result = generation.stop(STOP_DRAIN_TIMEOUT);
                if (result.outcome() == StopOutcome.DRAIN_TIMED_OUT) {
                    log.warn("关闭 Bot [{}] 时仍有 {} 项在途工作",
                            bot != null ? bot.getBotId() : "unknown", result.remainingWork());
                }
            } catch (ModuleLifecycleException e) {
                log.error("停止 Bot 适配器代际失败: {}", e.getMessage(), e);
            }
        }
        if (registration != null) {
            botRegistry.remove(registration);
        }
    }

    /** 获取稳定机器人句柄；它会在调用时解析到当前接入代际。 */
    public BotHandle getBot() {
        if (bot == null) {
            throw new IllegalStateException("Bot 尚未初始化，请检查 yuni.protocol.type 配置");
        }
        return bot;
    }
}
