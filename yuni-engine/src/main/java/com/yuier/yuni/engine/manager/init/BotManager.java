package com.yuier.yuni.engine.manager.init;

import com.yuier.yuni.adapter.config.OneBotProperties;
import com.yuier.yuni.adapter.onebot.managed.OneBotWsAdapterProvider;
import com.yuier.yuni.adapter.onebot.managed.OneBotHttpAdapterProvider;
import com.yuier.yuni.core.bot.BotHandle;
import com.yuier.yuni.core.bot.BotKey;
import com.yuier.yuni.core.bot.BotRegistry;
import com.yuier.yuni.core.bot.YuniBot;
import com.yuier.yuni.core.bot.YuniBotFactory;
import com.yuier.yuni.engine.bot.ManagedBotModule;
import com.yuier.yuni.engine.adapter.AdapterInstanceSpec;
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
import org.springframework.beans.factory.ObjectProvider;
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

    @Autowired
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
    @Autowired
    private ObjectProvider<OneBotProperties> oneBotPropertiesProvider;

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
        if (protocolType == null || protocolType.isBlank()) {
            log.warn("未配置 yuni.protocol.type，跳过 bot 连接初始化");
            return;
        }
        OneBotProperties oneBotProperties = oneBotPropertiesProvider != null
                ? oneBotPropertiesProvider.getIfAvailable() : null;
        String managedProtocol = oneBotProperties == null ? null
                : "ws".equalsIgnoreCase(oneBotProperties.getMode()) ? "onebot"
                : "http".equalsIgnoreCase(oneBotProperties.getMode()) ? "onebot-http" : null;
        if (managedProtocol != null && adapterSupervisor != null && adapterSupervisor.supports(managedProtocol)) {
            startManagedOneBot(oneBotProperties, managedProtocol);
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
        bot = registration.handle();

        log.info("建立与聊天前端的连接: {}", botKey);
        ManagedBotModule module = new ManagedBotModule(created, eventBridge, START_TIMEOUT);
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

    /**
     * WS 模式下首个实例也走适配器编排器，之后的管理操作可以看到并修改同一个实例。
     */
    private void startManagedOneBot(OneBotProperties properties, String protocolType) {
        Optional<List<AdapterStatus>> restored;
        try {
            restored = adapterSupervisor.restoreDesired();
        } catch (AdapterOperationException e) {
            throw new IllegalStateException("恢复适配器期望状态失败: " + e.getMessage(), e);
        }
        if (restored.isPresent()) {
            List<AdapterStatus> statuses = restored.get();
            if (statuses.isEmpty()) {
                log.warn("持久化的适配器期望状态为空，不自动创建默认 Bot");
                return;
            }
            AdapterStatus preferred = statuses.stream()
                    .filter(status -> "onebot".equals(status.protocolType()) && botId.equals(status.botKey().botId()))
                    .findFirst()
                    .orElse(statuses.get(0));
            exposeDefaultBot(preferred.botKey());
            log.info("已从持久化配置恢复 {} 个适配器实例，默认句柄 {}", statuses.size(), preferred.botKey());
            return;
        }

        AdapterInstanceSpec spec = new AdapterInstanceSpec(
                "onebot-default", protocolType, BotKey.of("onebot", botId),
                "onebot-http".equals(protocolType)
                        ? OneBotHttpAdapterProvider.configurationFrom(properties)
                        : OneBotWsAdapterProvider.configurationFrom(properties));
        try {
            AdapterStatus status = adapterSupervisor.add(spec);
            log.info("Bot [{}] 已由适配器编排器启动，代际 {}", spec.botKey().botId(), status.generationId());
        } catch (AdapterOperationException e) {
            log.error("Bot [{}] 启动失败: {}", spec.botKey().botId(), e.getMessage(), e);
        }
        exposeDefaultBot(spec.botKey());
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
