package com.yuier.yuni.engine.adapter;

import com.yuier.yuni.core.bot.AdapterProvider;
import com.yuier.yuni.core.bot.BotKey;
import com.yuier.yuni.core.bot.BotRegistry;
import com.yuier.yuni.core.bot.BotAvailabilityListener;
import com.yuier.yuni.core.bot.YuniBot;
import com.yuier.yuni.engine.bot.ManagedBotModule;
import com.yuier.yuni.engine.bot.TrackedYuniBot;
import com.yuier.yuni.engine.event.BotEventIngress;
import com.yuier.yuni.engine.adapter.artifact.AdapterArtifactRegistry;
import com.yuier.yuni.runtime.module.ModuleDescriptor;
import com.yuier.yuni.runtime.module.ModuleGeneration;
import com.yuier.yuni.runtime.module.ModuleHost;
import com.yuier.yuni.runtime.module.ModuleState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.HashSet;

/**
 * 适配器实例的编排器。
 *
 * <p>管理操作通过一个串行锁串行化。配置修改先创建并启动候选代际，候选成功后才
 * 把稳定句柄切换到它，再停止旧代际；候选失败不会改变当前绑定。注入期望状态
 * 存储后，增删改启停会同步保存期望配置，启动时可据此恢复；网络数据面仍由其他
 * 基础设施负责。</p>
 */
public final class AdapterSupervisor {

    private static final Logger log = LoggerFactory.getLogger(AdapterSupervisor.class);

    private final ModuleHost moduleHost;
    private final BotRegistry botRegistry;
    private final Map<String, AdapterProvider> providers;
    private final AdapterArtifactRegistry artifactRegistry;
    private final Object eventCallback;
    private final Duration startTimeout;
    private final Duration drainTimeout;
    private final AdapterDesiredStateStore stateStore;
    private final BotEventIngress eventIngress;
    private final Map<String, ManagedInstance> instances = new LinkedHashMap<>();
    private final List<BotAvailabilityListener> availabilityListeners;

    public AdapterSupervisor(ModuleHost moduleHost,
                             BotRegistry botRegistry,
                             List<AdapterProvider> providers,
                             Object eventCallback,
                             Duration startTimeout,
                             Duration drainTimeout) {
        this(moduleHost, botRegistry, providers, eventCallback, startTimeout, drainTimeout, null);
    }

    public AdapterSupervisor(ModuleHost moduleHost,
                             BotRegistry botRegistry,
                             List<AdapterProvider> providers,
                             Object eventCallback,
                             Duration startTimeout,
                             Duration drainTimeout,
                             AdapterDesiredStateStore stateStore) {
        this(moduleHost, botRegistry, providers, null, eventCallback, startTimeout, drainTimeout, stateStore, List.of());
    }

    public AdapterSupervisor(ModuleHost moduleHost,
                             BotRegistry botRegistry,
                             AdapterArtifactRegistry artifactRegistry,
                             Object eventCallback,
                             Duration startTimeout,
                             Duration drainTimeout,
                             AdapterDesiredStateStore stateStore) {
        this(moduleHost, botRegistry, List.of(), artifactRegistry, eventCallback, startTimeout, drainTimeout,
                stateStore, List.of());
    }

    public AdapterSupervisor(ModuleHost moduleHost,
                             BotRegistry botRegistry,
                             AdapterArtifactRegistry artifactRegistry,
                             Object eventCallback,
                             Duration startTimeout,
                             Duration drainTimeout,
                             AdapterDesiredStateStore stateStore,
                             List<BotAvailabilityListener> availabilityListeners) {
        this(moduleHost, botRegistry, List.of(), artifactRegistry, eventCallback, startTimeout, drainTimeout,
                stateStore, availabilityListeners);
    }

    private AdapterSupervisor(ModuleHost moduleHost,
                              BotRegistry botRegistry,
                              List<AdapterProvider> providers,
                              AdapterArtifactRegistry artifactRegistry,
                              Object eventCallback,
                              Duration startTimeout,
                              Duration drainTimeout,
                              AdapterDesiredStateStore stateStore,
                              List<BotAvailabilityListener> availabilityListeners) {
        this.moduleHost = Objects.requireNonNull(moduleHost, "moduleHost");
        this.botRegistry = Objects.requireNonNull(botRegistry, "botRegistry");
        this.artifactRegistry = artifactRegistry;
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
        this.stateStore = stateStore;
        this.availabilityListeners = List.copyOf(availabilityListeners == null ? List.of() : availabilityListeners);
        this.eventIngress = eventCallback instanceof BotEventIngress ingress ? ingress : null;
    }

    /**
     * 创建一个启用的实例。实例期望配置和失败状态会保留，调用方可通过状态查看原因或重试。
     */
    public synchronized AdapterStatus add(AdapterInstanceSpec spec) {
        Objects.requireNonNull(spec, "spec");
        if (instances.containsKey(spec.instanceId())) {
            throw new AdapterOperationException("适配器实例已存在: " + spec.instanceId());
        }
        ProviderSelection provider = providerFor(spec.protocolType());
        if (botRegistry.find(spec.botKey()).isPresent()) {
            throw new AdapterOperationException("机器人标识已经被其他实例占用: " + spec.botKey());
        }
        BotRegistry.Registration registration = botRegistry.register(spec.botKey());
        GateTarget target = openGateTarget(spec.instanceId());
        Candidate candidate;
        try {
            candidate = prepare(provider, spec, target.gate());
        } catch (RuntimeException error) {
            target.retire();
            botRegistry.remove(registration);
            throw wrap("创建适配器实例失败: " + spec.instanceId(), error);
        }
        ManagedInstance managed = new ManagedInstance(spec, registration, candidate.generation,
                candidate.eventRoute, target.gate(), target.channel(), candidate.artifactDigest);
        managed.enabled = true;
        instances.put(spec.instanceId(), managed);
        try {
            persistSnapshot();
        } catch (RuntimeException persistError) {
            instances.remove(spec.instanceId());
            botRegistry.remove(registration);
            target.retire();
            try {
                candidate.generation.stop(Duration.ZERO);
            } catch (RuntimeException cleanupError) {
                persistError.addSuppressed(cleanupError);
            }
            throw persistError;
        }
        try {
            YuniBot bot = activate(candidate);
            managed.gate.activate(candidate.eventRoute);
            registration.bind(bot);
            managed.bot = bot;
            notifyAvailable(bot);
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
            if (!managed.enabled) {
                managed.enabled = true;
                persistOrRollback(managed, false);
            }
            return status(managed);
        }
        if (state != ModuleState.STOPPED && state != ModuleState.FAILED) {
            throw new AdapterOperationException("实例当前状态不能启动: " + state);
        }
        if (!managed.enabled) {
            managed.enabled = true;
            persistOrRollback(managed, false);
        }
        ProviderSelection provider = providerFor(managed.spec.protocolType());
        Candidate candidate = prepare(provider, managed.spec, managed.gate);
        managed.generation = candidate.generation;
        managed.artifactDigest = candidate.artifactDigest;
        managed.bot = null;
        try {
            YuniBot bot = activate(candidate);
            managed.eventRoute = candidate.eventRoute;
            managed.gate.activate(candidate.eventRoute);
            managed.registration.bind(bot);
            managed.bot = bot;
            notifyAvailable(bot);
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
        return updateConfigurationInternal(instanceId, configuration, null);
    }

    /**
     * 带修订号检查的配置修改。期望修订号落后或超前于当前值时拒绝更新，
     * 防止两个管理操作基于同一旧快照互相覆盖。
     */
    public synchronized AdapterStatus updateConfiguration(String instanceId,
                                                           Map<String, Object> configuration,
                                                           long expectedRevision) {
        return updateConfigurationInternal(instanceId, configuration, expectedRevision);
    }

    private AdapterStatus updateConfigurationInternal(String instanceId,
                                                       Map<String, Object> configuration,
                                                       Long expectedRevision) {
        Objects.requireNonNull(configuration, "configuration");
        ManagedInstance managed = require(instanceId);
        if (expectedRevision != null && managed.revision != expectedRevision) {
            throw new AdapterOperationException("配置修订号冲突: 当前为 " + managed.revision
                    + "，请求基于 " + expectedRevision);
        }
        AdapterInstanceSpec newSpec = managed.spec.withConfiguration(configuration);
        ModuleState currentState = managed.generation.state();
        if (currentState == ModuleState.STOPPED || currentState == ModuleState.FAILED) {
            AdapterInstanceSpec previousSpec = managed.spec;
            long previousRevision = managed.revision;
            managed.spec = newSpec;
            managed.revision++;
            try {
                persistSnapshot();
            } catch (RuntimeException persistError) {
                managed.spec = previousSpec;
                managed.revision = previousRevision;
                throw persistError;
            }
            if (managed.enabled) {
                return start(instanceId);
            }
            return status(managed);
        }
        if (currentState != ModuleState.ACTIVE) {
            throw new AdapterOperationException("只有 ACTIVE、STOPPED 或 FAILED 实例可以修改配置，当前: " + currentState);
        }

        ProviderSelection provider = providerFor(managed.spec.protocolType());
        Candidate candidate = prepare(provider, newSpec, managed.gate);
        YuniBot candidateBot;
        try {
            candidateBot = activate(candidate);
        } catch (RuntimeException error) {
            throw error;
        }

        ModuleGeneration oldGeneration = managed.generation;
        long newRevision = managed.revision + 1;
        try {
            persistSnapshotWith(managed, newSpec, true, newRevision);
        } catch (RuntimeException persistError) {
            try {
                candidate.generation.stop(Duration.ZERO);
            } catch (RuntimeException cleanupError) {
                persistError.addSuppressed(cleanupError);
            }
            throw persistError;
        }
        managed.gate.activate(candidate.eventRoute);
        managed.registration.bind(candidateBot);
        managed.bot = candidateBot;
        notifyAvailable(candidateBot);
        managed.generation = candidate.generation;
        managed.artifactDigest = candidate.artifactDigest;
        managed.eventRoute = candidate.eventRoute;
        managed.spec = newSpec;
        managed.revision = newRevision;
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
            managed.gate.deactivate(managed.eventRoute);
            if (managed.enabled) {
                managed.enabled = false;
                persistOrRollback(managed, true);
            }
            return status(managed);
        }
        managed.enabled = false;
        try {
            persistSnapshot();
        } catch (RuntimeException persistError) {
            managed.enabled = true;
            throw persistError;
        }
        if (managed.bot != null) {
            managed.gate.deactivate(managed.eventRoute);
            managed.registration.unbind(managed.bot);
            notifyUnavailable(managed.bot);
        }
        RuntimeException stopFailure = null;
        try {
            managed.generation.stop(drainTimeout);
            managed.bot = null;
            managed.lastError = null;
        } catch (RuntimeException error) {
            managed.bot = null;
            managed.lastError = error.getMessage();
            stopFailure = error;
        }
        if (stopFailure != null) {
            throw wrap("停止适配器实例失败: " + instanceId, stopFailure);
        }
        return status(managed);
    }

    /**
     * 移除实例和机器人注册。已有调用仍持有已选中的对象并允许自然完成。
     */
    public synchronized void delete(String instanceId) {
        ManagedInstance managed = require(instanceId);
        instances.remove(instanceId);
        try {
            persistSnapshot();
        } catch (RuntimeException persistError) {
            instances.put(instanceId, managed);
            throw persistError;
        }
        managed.gate.deactivate(managed.eventRoute);
        managed.retireChannel();
        if (managed.bot != null) {
            managed.registration.unbind(managed.bot);
            notifyUnavailable(managed.bot);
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

    /**
     * 从存储恢复上次保存的期望状态。返回 empty 表示从未初始化过状态存储；
     * 返回包含空列表的 Optional 表示用户已经明确删除了全部实例。
     *
     * <p>保存为启用的实例恢复时尝试启动；失败保留在列表中供状态查询和重试。
     * 保存为停用的实例只重建空的资源作用域并保持 STOPPED，不建立上游连接。</p>
     */
    public synchronized Optional<List<AdapterStatus>> restoreDesired() {
        if (stateStore == null) {
            return Optional.empty();
        }
        Optional<List<AdapterDesiredState>> loaded;
        try {
            loaded = stateStore.load();
        } catch (IOException | RuntimeException error) {
            throw new AdapterOperationException("读取适配器期望状态失败", error);
        }
        if (loaded.isEmpty()) {
            return Optional.empty();
        }
        List<AdapterDesiredState> desiredStates = loaded.get();
        Set<String> ids = new HashSet<>();
        Set<BotKey> botKeys = new HashSet<>();
        for (AdapterDesiredState desired : desiredStates) {
            AdapterInstanceSpec spec = desired.spec();
            if (!ids.add(spec.instanceId())) {
                throw new AdapterOperationException("期望状态包含重复实例: " + spec.instanceId());
            }
            if (!botKeys.add(spec.botKey())) {
                throw new AdapterOperationException("期望状态包含重复机器人键: " + spec.botKey());
            }
            providerFor(spec.protocolType());
            if (instances.containsKey(spec.instanceId())) {
                throw new AdapterOperationException("恢复时期望实例已经存在: " + spec.instanceId());
            }
            if (botRegistry.find(spec.botKey()).isPresent()) {
                throw new AdapterOperationException("恢复时机器人键已经注册: " + spec.botKey());
            }
        }

        List<String> restoredIds = new ArrayList<>();
        for (AdapterDesiredState desired : desiredStates) {
            AdapterInstanceSpec spec = desired.spec();
            ProviderSelection provider = providerFor(spec.protocolType());
            BotRegistry.Registration registration = botRegistry.register(spec.botKey());
            GateTarget target = openGateTarget(spec.instanceId());
            Candidate candidate;
            try {
                candidate = prepare(provider, spec, target.gate());
            } catch (RuntimeException error) {
                target.retire();
                botRegistry.remove(registration);
                log.error("恢复适配器实例 {} 创建代际失败", spec.instanceId(), error);
                continue;
            }
            ManagedInstance managed = new ManagedInstance(spec, registration, candidate.generation,
                    candidate.eventRoute, target.gate(), target.channel(), candidate.artifactDigest);
            managed.enabled = desired.enabled();
            managed.revision = desired.revision();
            instances.put(spec.instanceId(), managed);
            restoredIds.add(spec.instanceId());
            if (!desired.enabled()) {
                try {
                    candidate.generation.stop(Duration.ZERO);
                } catch (RuntimeException error) {
                    managed.lastError = error.getMessage();
                    log.error("恢复停用实例 {} 时清理空代际失败", spec.instanceId(), error);
                }
                continue;
            }
            try {
                YuniBot bot = activate(candidate);
                managed.gate.activate(candidate.eventRoute);
                registration.bind(bot);
                managed.bot = bot;
                notifyAvailable(bot);
            } catch (RuntimeException error) {
                managed.lastError = error.getMessage();
                log.error("恢复启用实例 {} 启动失败，保留为 FAILED 供重试", spec.instanceId(), error);
            }
        }
        List<AdapterStatus> statuses = new ArrayList<>();
        for (String instanceId : restoredIds) {
            statuses.add(status(instances.get(instanceId)));
        }
        return Optional.of(List.copyOf(statuses));
    }

    public boolean supports(String protocolType) {
        if (protocolType == null) {
            return false;
        }
        return artifactRegistry != null
                ? artifactRegistry.supports(protocolType)
                : providers.containsKey(protocolType.trim().toLowerCase(java.util.Locale.ROOT));
    }

    /**
     * 制品卸载前的占用检查：协议下存在未停止实例时视为仍在使用。
     */
    public synchronized boolean hasLiveInstances(String protocolType) {
        return instances.values().stream().anyMatch(managed ->
                managed.spec.protocolType().equalsIgnoreCase(protocolType)
                        && isLive(managed));
    }

    /**
     * 指定外部制品是否仍被某个运行中的实例使用。激活指针可以切换，但旧代际在
     * 更新或重启前仍使用创建它时的制品，因此卸载必须按 digest 而不是按协议判断。
     */
    public synchronized boolean isArtifactInUse(String digest) {
        if (digest == null || digest.isBlank()) {
            return false;
        }
        return instances.values().stream().anyMatch(managed ->
                digest.equals(managed.artifactDigest) && isLive(managed));
    }

    private static boolean isLive(ManagedInstance managed) {
        ModuleState state = managed.generation.state();
        return state != ModuleState.STOPPED && state != ModuleState.FAILED;
    }

    private void persistOrRollback(ManagedInstance managed, boolean previousEnabled) {
        try {
            persistSnapshot();
        } catch (RuntimeException persistError) {
            managed.enabled = previousEnabled;
            throw persistError;
        }
    }

    private void persistSnapshot() {
        persistSnapshotWith(null, null, false, 0);
    }

    private void persistSnapshotWith(ManagedInstance target,
                                     AdapterInstanceSpec targetSpec,
                                     boolean targetEnabled,
                                     long targetRevision) {
        if (stateStore == null) {
            return;
        }
        List<AdapterDesiredState> states = new ArrayList<>();
        for (ManagedInstance managed : instances.values()) {
            if (managed == target) {
                states.add(new AdapterDesiredState(targetSpec, targetEnabled, targetRevision));
            } else {
                states.add(new AdapterDesiredState(managed.spec, managed.enabled, managed.revision));
            }
        }
        try {
            stateStore.save(List.copyOf(states));
        } catch (IOException | RuntimeException error) {
            throw new AdapterOperationException("保存适配器期望状态失败", error);
        }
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
        for (ManagedInstance managed : instances.values()) {
            try {
                managed.gate.deactivate(managed.eventRoute);
                managed.retireChannel();
                if (managed.bot != null) {
                    managed.registration.unbind(managed.bot);
                    notifyUnavailable(managed.bot);
                }
                managed.generation.stop(drainTimeout);
            } catch (RuntimeException error) {
                if (failure == null) {
                    failure = new AdapterOperationException("关闭适配器编排器时发生错误");
                }
                failure.addSuppressed(error);
            } finally {
                managed.bot = null;
                botRegistry.remove(managed.registration);
            }
        }
        instances.clear();
        if (failure != null) {
            log.error("关闭适配器编排器时存在失败实例", failure);
        }
    }

    private Candidate prepare(ProviderSelection provider, AdapterInstanceSpec spec, AdapterEventGate gate) {
        YuniBot bot;
        DefaultAdapterInstanceContext instanceContext =
                new DefaultAdapterInstanceContext(spec.botKey(), capabilityRegistry(),
                        artifactRegistry == null ? null : artifactRegistry.hostServices());
        try {
            bot = provider.provider().createBot(spec.botKey(), spec.configuration(), instanceContext);
        } catch (RuntimeException error) {
            instanceContext.close();
            throw wrap("创建适配器 Bot 失败: " + spec.instanceId(), error);
        }
        if (bot == null) {
            instanceContext.close();
            throw new AdapterOperationException("适配器提供者返回了 null: " + spec.instanceId());
        }
        ModuleGeneration generation;
        AdapterEventGate.Route eventRoute = gate.newRoute();
        try {
            ManagedBotModule module = new ManagedBotModule(bot, eventRoute.callback(), startTimeout, instanceContext);
            generation = moduleHost.create(
                    new ModuleDescriptor("adapter:" + spec.protocolType(), "configured"), ignored -> module);
        } catch (RuntimeException error) {
            instanceContext.close();
            throw wrap("创建适配器代际失败: " + spec.instanceId(), error);
        }
        return new Candidate(new TrackedYuniBot(bot, generation.context().work()), generation, eventRoute,
                instanceContext, provider.artifactDigest());
    }

    private GateTarget openGateTarget(String instanceId) {
        if (eventIngress == null) {
            return new GateTarget(new AdapterEventGate(eventCallback), null);
        }
        BotEventIngress.Channel channel = eventIngress.openChannel(instanceId);
        return new GateTarget(new AdapterEventGate(channel), channel);
    }

    private YuniBot activate(Candidate candidate) {
        try {
            candidate.generation.start();
            candidate.generation.activate();
            candidate.instanceContext.activate();
            return candidate.trackedBot;
        } catch (RuntimeException error) {
            throw wrap("适配器候选启动失败: " + candidate.generation.id(), error);
        }
    }

    private com.yuier.yuni.engine.bot.DefaultBotCapabilityRegistry capabilityRegistry() {
        for (BotAvailabilityListener listener : availabilityListeners) {
            if (listener instanceof com.yuier.yuni.engine.bot.DefaultBotCapabilityRegistry registry) {
                return registry;
            }
        }
        return null;
    }

    private ProviderSelection providerFor(String protocolType) {
        if (artifactRegistry != null) {
            if (!artifactRegistry.supports(protocolType)) {
                throw new AdapterOperationException("不支持的适配器协议: " + protocolType);
            }
            AdapterArtifactRegistry.ResolvedProvider resolved = artifactRegistry.resolveActive(protocolType);
            return new ProviderSelection(resolved.provider(), resolved.digest());
        }
        AdapterProvider provider = providers.get(protocolType);
        if (provider == null) {
            throw new AdapterOperationException("不支持的适配器协议: " + protocolType);
        }
        return new ProviderSelection(provider, null);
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
        int pendingEvents = 0;
        long rejectedEvents = 0;
        long duplicateEvents = 0;
        if (managed.channel != null) {
            BotEventIngress.ChannelStats stats = managed.channel.stats();
            pendingEvents = stats.pending();
            rejectedEvents = stats.rejected();
            duplicateEvents = stats.duplicates();
        }
        return new AdapterStatus(managed.spec.instanceId(), managed.spec.protocolType(), managed.spec.botKey(),
                managed.generation.id(), managed.generation.state(), managed.enabled, managed.revision,
                pendingEvents, rejectedEvents, duplicateEvents, error);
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

    private void notifyAvailable(YuniBot bot) {
        for (BotAvailabilityListener listener : availabilityListeners) {
            try {
                listener.botAvailable(bot);
            } catch (RuntimeException error) {
                log.warn("适配器能力上线通知失败: {}", bot.getClass().getName(), error);
            }
        }
    }

    private void notifyUnavailable(YuniBot bot) {
        for (BotAvailabilityListener listener : availabilityListeners) {
            try {
                listener.botUnavailable(bot);
            } catch (RuntimeException error) {
                log.warn("适配器能力下线通知失败: {}", bot.getClass().getName(), error);
            }
        }
    }

    private static final class ManagedInstance {

        private AdapterInstanceSpec spec;
        private final BotRegistry.Registration registration;
        private ModuleGeneration generation;
        private AdapterEventGate.Route eventRoute;
        private final AdapterEventGate gate;
        private final BotEventIngress.Channel channel;
        private YuniBot bot;
        private boolean enabled;
        private long revision = 1;
        private String lastError;
        private String artifactDigest;

        private ManagedInstance(AdapterInstanceSpec spec,
                                BotRegistry.Registration registration,
                                ModuleGeneration generation,
                                AdapterEventGate.Route eventRoute,
                                AdapterEventGate gate,
                                BotEventIngress.Channel channel,
                                String artifactDigest) {
            this.spec = spec;
            this.registration = registration;
            this.generation = generation;
            this.eventRoute = eventRoute;
            this.gate = gate;
            this.channel = channel;
            this.artifactDigest = artifactDigest;
        }

        private void retireChannel() {
            if (channel != null) {
                channel.retire();
            }
        }
    }

    private record GateTarget(AdapterEventGate gate, BotEventIngress.Channel channel) {

        private void retire() {
            if (channel != null) {
                channel.retire();
            }
        }
    }

    private static final class Candidate {

        private final YuniBot trackedBot;
        private final ModuleGeneration generation;
        private final AdapterEventGate.Route eventRoute;
        private final DefaultAdapterInstanceContext instanceContext;
        private final String artifactDigest;

        private Candidate(YuniBot trackedBot, ModuleGeneration generation, AdapterEventGate.Route eventRoute,
                          DefaultAdapterInstanceContext instanceContext, String artifactDigest) {
            this.trackedBot = trackedBot;
            this.generation = generation;
            this.eventRoute = eventRoute;
            this.instanceContext = instanceContext;
            this.artifactDigest = artifactDigest;
        }
    }

    private record ProviderSelection(AdapterProvider provider, String artifactDigest) {
    }
}
