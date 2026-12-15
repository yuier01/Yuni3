package com.yuier.yuni.engine.adapter;

import com.yuier.yuni.core.bot.AdapterProvider;
import com.yuier.yuni.core.bot.BotKey;
import com.yuier.yuni.core.bot.BotRegistry;
import com.yuier.yuni.core.bot.YuniBot;
import com.yuier.yuni.engine.bot.ManagedBotModule;
import com.yuier.yuni.engine.bot.TrackedYuniBot;
import com.yuier.yuni.runtime.module.ModuleDescriptor;
import com.yuier.yuni.runtime.module.ModuleGeneration;
import com.yuier.yuni.runtime.module.ModuleHost;
import com.yuier.yuni.runtime.module.ModuleState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 适配器实例的编排器。
 *
 * <p>管理操作通过一个串行锁串行化。配置修改先创建并启动候选代际，候选成功后才
 * 把稳定句柄切换到它，再停止旧代际；候选失败不会改变当前绑定。这里只管理
 * 进程内实例的期望配置，不负责持久化和网络数据面。</p>
 */
public final class AdapterSupervisor {

    private static final Logger log = LoggerFactory.getLogger(AdapterSupervisor.class);

    private final ModuleHost moduleHost;
    private final BotRegistry botRegistry;
    private final Map<String, AdapterProvider> providers;
    private final Object eventCallback;
    private final Duration startTimeout;
    private final Duration drainTimeout;
    private final Map<String, ManagedInstance> instances = new LinkedHashMap<>();

    public AdapterSupervisor(ModuleHost moduleHost,
                             BotRegistry botRegistry,
                             List<AdapterProvider> providers,
                             Object eventCallback,
                             Duration startTimeout,
                             Duration drainTimeout) {
        this.moduleHost = Objects.requireNonNull(moduleHost, "moduleHost");
        this.botRegistry = Objects.requireNonNull(botRegistry, "botRegistry");
        this.eventCallback = eventCallback;
        this.startTimeout = positive(startTimeout, "startTimeout");
        this.drainTimeout = Objects.requireNonNull(drainTimeout, "drainTimeout");
        if (drainTimeout.isNegative()) {
            throw new IllegalArgumentException("drainTimeout must not be negative");
        }
        Map<String, AdapterProvider> byProtocol = new LinkedHashMap<>();
        for (AdapterProvider provider : providers) {
            String protocol = provider.protocolType().toLowerCase(java.util.Locale.ROOT);
            AdapterProvider previous = byProtocol.putIfAbsent(protocol, provider);
            if (previous != null) {
                throw new IllegalArgumentException("协议存在重复的适配器提供者: " + protocol);
            }
        }
        this.providers = Map.copyOf(byProtocol);
    }

    /**
     * 创建一个启用的实例。实例期望配置和失败状态会保留，调用方可通过状态查看原因或重试。
     */
    public synchronized AdapterStatus add(AdapterInstanceSpec spec) {
        Objects.requireNonNull(spec, "spec");
        if (instances.containsKey(spec.instanceId())) {
            throw new AdapterOperationException("适配器实例已存在: " + spec.instanceId());
        }
        AdapterProvider provider = providerFor(spec.protocolType());
        if (botRegistry.find(spec.botKey()).isPresent()) {
            throw new AdapterOperationException("机器人标识已经被其他实例占用: " + spec.botKey());
        }
        BotRegistry.Registration registration = botRegistry.register(spec.botKey());
        Candidate candidate;
        try {
            candidate = prepare(provider, spec);
        } catch (RuntimeException error) {
            botRegistry.remove(registration);
            throw wrap("创建适配器实例失败: " + spec.instanceId(), error);
        }
        ManagedInstance managed = new ManagedInstance(spec, registration, candidate.generation);
        instances.put(spec.instanceId(), managed);
        try {
            YuniBot bot = activate(candidate);
            registration.bind(bot);
            managed.bot = bot;
            managed.lastError = null;
        } catch (RuntimeException error) {
            managed.lastError = error.getMessage();
            throw error;
        }
        log.info("适配器实例已启动: {} [{}]", spec.instanceId(), spec.botKey());
        return status(managed);
    }

    /**
     * 从已保存的期望配置创建一个新代际并替换停止或失败的旧代际。
     */
    public synchronized AdapterStatus start(String instanceId) {
        ManagedInstance managed = require(instanceId);
        ModuleState state = managed.generation.state();
        if (state == ModuleState.ACTIVE || state == ModuleState.READY) {
            return status(managed);
        }
        if (state != ModuleState.STOPPED && state != ModuleState.FAILED) {
            throw new AdapterOperationException("实例当前状态不能启动: " + state);
        }
        AdapterProvider provider = providerFor(managed.spec.protocolType());
        Candidate candidate = prepare(provider, managed.spec);
        managed.generation = candidate.generation;
        managed.bot = null;
        try {
            YuniBot bot = activate(candidate);
            managed.registration.bind(bot);
            managed.bot = bot;
            managed.lastError = null;
        } catch (RuntimeException error) {
            managed.lastError = error.getMessage();
            throw error;
        }
        return status(managed);
    }

    /**
     * 修改配置。运行中的实例先准备新代际，成功切换后才停止旧代际。
     */
    public synchronized AdapterStatus updateConfiguration(String instanceId, Map<String, Object> configuration) {
        Objects.requireNonNull(configuration, "configuration");
        ManagedInstance managed = require(instanceId);
        AdapterInstanceSpec newSpec = managed.spec.withConfiguration(configuration);
        ModuleState currentState = managed.generation.state();
        if (currentState == ModuleState.STOPPED || currentState == ModuleState.FAILED) {
            managed.spec = newSpec;
            managed.revision++;
            return start(instanceId);
        }
        if (currentState != ModuleState.ACTIVE) {
            throw new AdapterOperationException("只有 ACTIVE、STOPPED 或 FAILED 实例可以修改配置，当前: " + currentState);
        }

        AdapterProvider provider = providerFor(managed.spec.protocolType());
        Candidate candidate = prepare(provider, newSpec);
        YuniBot candidateBot;
        try {
            candidateBot = activate(candidate);
        } catch (RuntimeException error) {
            throw error;
        }

        ModuleGeneration oldGeneration = managed.generation;
        managed.registration.bind(candidateBot);
        managed.bot = candidateBot;
        managed.generation = candidate.generation;
        managed.spec = newSpec;
        managed.revision++;
        managed.lastError = null;

        try {
            oldGeneration.stop(drainTimeout);
        } catch (RuntimeException error) {
            log.error("实例 {} 已切换到新代际，但旧代际停止失败", instanceId, error);
            managed.lastError = "新代际已激活，旧代际清理失败: " + error.getMessage();
            throw new AdapterOperationException(managed.lastError, error);
        }
        log.info("适配器实例配置已切换: {}，当前代际 {}", instanceId, candidate.generation.id());
        return status(managed);
    }

    /**
     * 停止接收新调用并排空当前代际；实例的期望配置保留，可再次启动。
     */
    public synchronized AdapterStatus stop(String instanceId) {
        ManagedInstance managed = require(instanceId);
        ModuleState state = managed.generation.state();
        if (state == ModuleState.STOPPED || state == ModuleState.FAILED) {
            managed.bot = null;
            return status(managed);
        }
        if (managed.bot != null) {
            managed.registration.unbind(managed.bot);
        }
        try {
            managed.generation.stop(drainTimeout);
            managed.bot = null;
            managed.lastError = null;
        } catch (RuntimeException error) {
            managed.bot = null;
            managed.lastError = error.getMessage();
            throw wrap("停止适配器实例失败: " + instanceId, error);
        }
        return status(managed);
    }

    /**
     * 移除实例和机器人注册。已有调用仍持有已选中的对象并允许自然完成。
     */
    public synchronized void delete(String instanceId) {
        ManagedInstance managed = require(instanceId);
        instances.remove(instanceId);
        if (managed.bot != null) {
            managed.registration.unbind(managed.bot);
        }
        RuntimeException failure = null;
        try {
            managed.generation.stop(drainTimeout);
        } catch (RuntimeException error) {
            failure = error;
        } finally {
            botRegistry.remove(managed.registration);
        }
        log.info("适配器实例已删除: {}", instanceId);
        if (failure != null) {
            throw wrap("删除适配器实例时旧代际清理失败: " + instanceId, failure);
        }
    }

    public synchronized AdapterStatus statusOf(String instanceId) {
        return status(require(instanceId));
    }

    public boolean supports(String protocolType) {
        return protocolType != null
                && providers.containsKey(protocolType.trim().toLowerCase(java.util.Locale.ROOT));
    }

    public synchronized List<AdapterStatus> list() {
        List<AdapterStatus> statuses = new ArrayList<>();
        for (ManagedInstance managed : instances.values()) {
            statuses.add(status(managed));
        }
        statuses.sort(Comparator.comparing(AdapterStatus::instanceId));
        return List.copyOf(statuses);
    }

    /**
     * 应用关闭时停止全部实例。某个实例失败不会阻止其余实例清理。
     */
    public synchronized void shutdown() {
        AdapterOperationException failure = null;
        for (String instanceId : List.copyOf(instances.keySet())) {
            try {
                delete(instanceId);
            } catch (RuntimeException error) {
                if (failure == null) {
                    failure = new AdapterOperationException("关闭适配器编排器时发生错误");
                }
                failure.addSuppressed(error);
            }
        }
        if (failure != null) {
            log.error("关闭适配器编排器时存在失败实例", failure);
        }
    }

    private Candidate prepare(AdapterProvider provider, AdapterInstanceSpec spec) {
        YuniBot bot;
        try {
            bot = provider.createBot(spec.botKey(), spec.configuration());
        } catch (RuntimeException error) {
            throw wrap("创建适配器 Bot 失败: " + spec.instanceId(), error);
        }
        if (bot == null) {
            throw new AdapterOperationException("适配器提供者返回了 null: " + spec.instanceId());
        }
        ModuleGeneration generation;
        try {
            ManagedBotModule module = new ManagedBotModule(bot, eventCallback, startTimeout);
            generation = moduleHost.create(
                    new ModuleDescriptor("adapter:" + spec.protocolType(), "configured"), ignored -> module);
        } catch (RuntimeException error) {
            throw wrap("创建适配器代际失败: " + spec.instanceId(), error);
        }
        return new Candidate(new TrackedYuniBot(bot, generation.context().work()), generation);
    }

    private YuniBot activate(Candidate candidate) {
        try {
            candidate.generation.start();
            candidate.generation.activate();
            return candidate.trackedBot;
        } catch (RuntimeException error) {
            throw wrap("适配器候选启动失败: " + candidate.generation.id(), error);
        }
    }

    private AdapterProvider providerFor(String protocolType) {
        AdapterProvider provider = providers.get(protocolType);
        if (provider == null) {
            throw new AdapterOperationException("不支持的适配器协议: " + protocolType);
        }
        return provider;
    }

    private ManagedInstance require(String instanceId) {
        if (instanceId == null || instanceId.isBlank()) {
            throw new AdapterOperationException("实例标识不能为空");
        }
        ManagedInstance managed = instances.get(instanceId);
        if (managed == null) {
            throw new AdapterOperationException("适配器实例不存在: " + instanceId);
        }
        return managed;
    }

    private static AdapterStatus status(ManagedInstance managed) {
        String error = managed.lastError;
        if (error == null) {
            error = managed.generation.failure().map(Throwable::getMessage).orElse(null);
        }
        return new AdapterStatus(managed.spec.instanceId(), managed.spec.protocolType(), managed.spec.botKey(),
                managed.generation.id(), managed.generation.state(), managed.revision, error);
    }

    private static AdapterOperationException wrap(String message, RuntimeException error) {
        if (error instanceof AdapterOperationException operation) {
            return new AdapterOperationException(message + ": " + operation.getMessage(), error);
        }
        return new AdapterOperationException(message + ": " + error.getMessage(), error);
    }

    private static Duration positive(Duration duration, String name) {
        Objects.requireNonNull(duration, name);
        if (duration.isZero() || duration.isNegative()) {
            throw new IllegalArgumentException(name + " must be positive");
        }
        return duration;
    }

    private static final class ManagedInstance {

        private AdapterInstanceSpec spec;
        private final BotRegistry.Registration registration;
        private ModuleGeneration generation;
        private YuniBot bot;
        private long revision = 1;
        private String lastError;

        private ManagedInstance(AdapterInstanceSpec spec,
                                BotRegistry.Registration registration,
                                ModuleGeneration generation) {
            this.spec = spec;
            this.registration = registration;
            this.generation = generation;
        }
    }

    private static final class Candidate {

        private final YuniBot trackedBot;
        private final ModuleGeneration generation;

        private Candidate(YuniBot trackedBot, ModuleGeneration generation) {
            this.trackedBot = trackedBot;
            this.generation = generation;
        }
    }
}
