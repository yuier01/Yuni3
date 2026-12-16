package com.yuier.yuni.plugin.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuier.yuni.core.bot.JsonCodec;
import com.yuier.yuni.core.bot.YuniBot;
import com.yuier.yuni.core.bot.BotAvailabilityListener;
import com.yuier.yuni.core.bot.BotCapabilityRegistry;
import com.yuier.yuni.core.model.bot.Bot;
import com.yuier.yuni.core.model.bot.BotApp;
import com.yuier.yuni.core.task.DynamicTaskManager;
import com.yuier.yuni.permission.service.GroupUserPluginPermissionService;
import com.yuier.yuni.plugin.api.PluginAdmin;
import com.yuier.yuni.plugin.api.service.YuniCache;
import com.yuier.yuni.plugin.api.service.YuniHttp;
import com.yuier.yuni.plugin.api.service.PermissionService;
import com.yuier.yuni.plugin.api.session.admin.SessionAdmin;
import com.yuier.yuni.plugin.data.PluginDataService;
import com.yuier.yuni.plugin.runtime.config.PluginBootstrap;
import com.yuier.yuni.plugin.runtime.load.PluginArtifactLoader;
import com.yuier.yuni.plugin.runtime.service.DefaultPermissionService;
import com.yuier.yuni.plugin.runtime.service.MybatisUserScopeStore;
import com.yuier.yuni.plugin.runtime.service.RedisYuniCache;
import com.yuier.yuni.plugin.runtime.service.RestTemplateYuniHttp;
import com.yuier.yuni.plugin.runtime.session.SessionSettings;
import com.yuier.yuni.plugin.service.GroupPluginAbilityService;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

/**
 * 插件系统——<b>唯一的装配者与持有者</b>。
 *
 * <h2>为什么把所有组件收进一个 Bean</h2>
 * <p>之前是「一组 {@code @Bean} + 两个协调类 + 一条『运行时会被注册成
 * {@code pluginRuntime} 单例』的口头约定」。消费者要靠记忆去知道：
 * 运行时什么时候存在、该用 {@code ObjectProvider} 还是直接注入、
 * 注册的名字是什么。这些约定散落在多个文件里，容易漂移。</p>
 *
 * <p>现在改成：本类显式持有全部组件——</p>
 * <ul>
 *   <li><b>基础设施</b>：任务管理器、JSON 编解码器、缓存、HTTP、权限、作用域存储；</li>
 *   <li><b>核心组件</b>：{@link PluginRuntime}、{@link PluginArtifactLoader}、
 *       {@link PluginBootstrap}——在 {@link #initialize} 里创建并持有；</li>
 *   <li><b>生命周期</b>：{@link #isReady()} / {@link #getRuntime()} /
 *       {@link #getAdmin()}。</li>
 * </ul>
 *
 * <p>消费者只依赖本类一个对象，不需要知道内部有几个组件、谁先创建、
 * 谁注册成什么名字。</p>
 *
 * <h2>为什么它自己是 Spring Bean，而内部组件不是</h2>
 * <p>本类在 refresh 期就能构造（依赖的只有基础设施），因此可以正常注入；
 * 而核心组件的创建时机必须晚于 {@code BotManager.startBot()}，所以它们
 * 不是 Bean，只由本类在 {@link #initialize} 里创建。这样「何时创建」
 * 是代码里的一行，而不是容器的隐式顺序。</p>
 */
@Slf4j
@Component
public final class PluginSystem implements BotAvailabilityListener {

    // ==================== 基础设施（构造注入） ====================

    /** 定时任务管理器（提供调度能力）。 */
    private final DynamicTaskManager taskManager;

    /** JSON 编解码器（配置 / 缓存 / HTTP 能力）。 */
    private final JsonCodec jsonCodec;

    /** jar 描述解析用的映射器。 */
    private final ObjectMapper objectMapper;
    private final BotCapabilityRegistry botCapabilityRegistry;

    /** 机器人业务配置（提供命令前缀）。 */
    private final BotApp botApp;

    /**
     * 机器人实例提供者。
     *
     * <p>机器人由 engine 的 {@code BotManager} 在启动编排里动态注册，
     * 本系统不持有它、也不需要调用方把它传进来——需要时现取。</p>
     */
    private final ObjectProvider<YuniBot> botProvider;

    /** 机器人配置实体（Bot 服务）。 */
    private final ObjectProvider<Bot> botConfigProvider;

    /** 插件数据服务（PluginDataService 服务）。 */
    private final ObjectProvider<PluginDataService> dataServiceProvider;

    /** 插件目录。 */
    private final String pluginDirectory;

    // ==================== 长会话配置（Spring 属性注入） ====================

    @Value("${bot.session.enabled:true}")
    private boolean sessionEnabled;

    @Value("${bot.session.sweep-interval:5s}")
    private Duration sessionSweepInterval;

    @Value("${bot.session.max-sessions:10000}")
    private int sessionMaxSessions;

    @Value("${bot.session.max-sessions-per-plugin:1000}")
    private int sessionMaxSessionsPerPlugin;

    @Value("${bot.session.close-wait-timeout:2s}")
    private Duration sessionCloseWaitTimeout;

    @Value("${bot.session.default-idle-timeout:5m}")
    private Duration sessionDefaultIdleTimeout;

    @Value("${bot.session.default-max-duration:30m}")
    private Duration sessionDefaultMaxDuration;

    @Value("${bot.session.max-duration-limit:24h}")
    private Duration sessionMaxDurationLimit;

    @Value("${bot.session.max-idle-timeout-limit:2h}")
    private Duration sessionMaxIdleTimeoutLimit;

    @Value("${bot.session.default-max-participants:200}")
    private int sessionDefaultMaxParticipants;

    // ==================== 框架内置服务（构造时创建并持有） ====================

    /** 缓存门面。 */
    private final YuniCache yuniCache;

    /** HTTP 门面。 */
    private final YuniHttp yuniHttp;

    /** 权限服务。 */
    private final PermissionService permissionService;

    /** 作用域持久化端口。 */
    private final UserScopeStore userScopeStore;

    // ==================== 核心组件（initialize 后持有） ====================

    /** 插件运行时；{@link #initialize} 之前为 {@code null}。 */
    private volatile PluginRuntime runtime;
    private final java.util.Set<YuniBot> availableBots =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    private volatile YuniBot publishedBot;

    /** 加载单元加载器；{@link #initialize} 之前为 {@code null}。 */
    private volatile PluginArtifactLoader artifactLoader;

    /** 插件启动器；{@link #initialize} 之前为 {@code null}。 */
    private volatile PluginBootstrap bootstrap;

    /**
     * 构造插件系统。
     *
     * <p>此时只组装基础设施；核心组件要等机器人就绪后由
     * {@link #initialize} 创建。{@code YuniBot} 用 {@link ObjectProvider}
     * 注入，因为它在启动编排里才被 {@code BotManager} 动态注册。</p>
     *
     * @param taskManager     定时任务管理器
     * @param jsonCodec       JSON 编解码器
     * @param objectMapper    jar 描述解析
     * @param botProvider     机器人实例提供者（延迟解析）
     * @param botConfig       机器人配置（权限服务的 masterId）
     * @param dataServiceProvider 插件数据服务
     * @param botApp          机器人业务配置
     * @param permissionStore 权限例外数据访问
     * @param abilityService  群插件启停表数据访问
     * @param pluginDirectory 插件目录
     */
    public PluginSystem(DynamicTaskManager taskManager,
                        JsonCodec jsonCodec,
                        ObjectMapper objectMapper,
                        ObjectProvider<YuniBot> botProvider,
                        ObjectProvider<Bot> botConfig,
                        ObjectProvider<PluginDataService> dataServiceProvider,
                        BotApp botApp,
                        GroupUserPluginPermissionService permissionStore,
                        GroupPluginAbilityService abilityService,
                        BotCapabilityRegistry botCapabilityRegistry,
                        @Value("${bot.app.plugin.directory:plugins}") String pluginDirectory) {
        this.taskManager = taskManager;
        this.jsonCodec = jsonCodec;
        this.objectMapper = objectMapper;
        this.botCapabilityRegistry = botCapabilityRegistry;
        this.botProvider = botProvider;
        this.botConfigProvider = botConfig;
        this.dataServiceProvider = dataServiceProvider;
        this.botApp = botApp;
        this.pluginDirectory = pluginDirectory;

        this.yuniCache = new RedisYuniCache(jsonCodec);
        this.yuniHttp = new RestTemplateYuniHttp(jsonCodec);
        // bot 在 refresh 期尚不存在，因此传供应函数而不是实例
        this.permissionService = new DefaultPermissionService(
                permissionStore,
                botConfig.getIfAvailable(),
                botProvider::getIfAvailable);
        this.userScopeStore = new MybatisUserScopeStore(abilityService);
    }

    /**
     * 初始化插件系统：创建核心组件 → 扫描加载插件 → 输出诊断。
     *
     * <p><b>不需要机器人参数</b>：机器人由 {@code BotManager} 注册进容器，
     * 本系统在需要时经 {@link ObjectProvider} 现取。调用方只需保证
     * 「先 {@code startBot()}，再调本方法」——这样插件在 {@code apply}
     * 里用 {@code ctx.getBot()} 才拿得到实例。</p>
     *
     * @throws IllegalStateException 重复初始化
     */
    public synchronized void initialize() {
        if (runtime != null) {
            throw new IllegalStateException("插件系统已初始化，不允许重复调用 initialize");
        }

        PluginRuntime newRuntime = new PluginRuntime(taskManager, jsonCodec);
        // 运行时需要的是「怎么取 bot」而不是 bot 本身：插件处理事件时才解析
        newRuntime.bindBot(botProvider::getIfAvailable, botApp);
        newRuntime.bindSessionSettings(sessionSettings());
        newRuntime.registerService(SessionAdmin.class, newRuntime.getSessionAdmin());

        // 内置服务登记进运行时：插件拿到的都是同一份共享实例
        newRuntime.registerService(YuniCache.class, yuniCache);
        newRuntime.registerService(YuniHttp.class, yuniHttp);
        newRuntime.registerService(PermissionService.class, permissionService);
        newRuntime.registerService(JsonCodec.class, jsonCodec);
        newRuntime.registerService(BotCapabilityRegistry.class, botCapabilityRegistry);

        YuniBot bot = botProvider.getIfAvailable();
        if (bot != null) {
            availableBots.add(bot);
            publishedBot = bot;
            newRuntime.registerService(YuniBot.class, bot);
        }
        Bot botConfig = botConfigProvider.getIfAvailable();
        if (botConfig != null) {
            newRuntime.registerService(Bot.class, botConfig);
        }
        PluginDataService dataService = dataServiceProvider.getIfAvailable();
        if (dataService != null) {
            newRuntime.registerService(PluginDataService.class, dataService);
        }

        PluginArtifactLoader newLoader = new PluginArtifactLoader(objectMapper, newRuntime);
        newRuntime.bindArtifactLoader(newLoader);
        newRuntime.bindUserScopeStore(userScopeStore);

        PluginBootstrap newBootstrap = new PluginBootstrap(newLoader, newRuntime, pluginDirectory);

        // 先持有再加载：加载期间插件通过 ctx 反查运行时
        this.runtime = newRuntime;
        this.artifactLoader = newLoader;
        this.bootstrap = newBootstrap;

        loadArtifacts(newBootstrap);
        report(newRuntime);
    }

    /**
     * 插件系统是否已完成初始化。
     *
     * @return 已初始化返回 {@code true}
     */
    public boolean isReady() {
        return runtime != null;
    }

    /**
     * 取插件运行时；未初始化时抛出明确错误。
     *
     * @return 插件运行时
     * @throws IllegalStateException 尚未初始化
     */
    public PluginRuntime getRuntime() {
        PluginRuntime current = runtime;
        if (current == null) {
            throw new IllegalStateException("插件系统尚未完成初始化，请等待启动流程结束");
        }
        return current;
    }

    @Override
    public synchronized void botAvailable(YuniBot bot) {
        if (bot == null) {
            return;
        }
        availableBots.add(bot);
        PluginRuntime current = runtime;
        if (current == null || publishedBot != null) {
            return;
        }
        publishedBot = bot;
        current.publishService(YuniBot.class, bot);
    }

    @Override
    public synchronized void botUnavailable(YuniBot bot) {
        if (bot == null) {
            return;
        }
        availableBots.remove(bot);
        PluginRuntime current = runtime;
        if (current == null || publishedBot != bot) {
            return;
        }
        current.withdrawService(YuniBot.class, bot);
        publishedBot = availableBots.isEmpty() ? null : availableBots.iterator().next();
        if (publishedBot != null) {
            current.publishService(YuniBot.class, publishedBot);
        } else {
            int suspended = current.suspendDependentsOf(YuniBot.class);
            if (suspended > 0) {
                log.info("机器人能力已撤销，已降级 {} 个依赖插件加载单元", suspended);
            }
        }
    }

    /**
     * 取插件运行时；未初始化时返回空。
     *
     * <p>供事件分发使用——启动早期还没有插件在监听，跳过即可。</p>
     *
     * @return 运行时，未初始化时为空
     */
    public Optional<PluginRuntime> runtimeIfReady() {
        return Optional.ofNullable(runtime);
    }

    /**
     * 取插件管理端接口。
     *
     * @return 管理端接口
     * @throws IllegalStateException 尚未初始化
     */
    public PluginAdmin getAdmin() {
        return getRuntime().getAdmin();
    }

    // ==================== 内部 ====================

    /**
     * 扫描并加载插件目录下的全部 jar。
     *
     * <p>失败时不让启动流程崩掉：插件是可选组件，一个 jar 坏掉不应该让 bot
     * 完全起不来。逐个 jar 的异常已由 {@link PluginBootstrap} 内部捕获，
     * 这里只兜住「插件目录本身不可读」这类更外层的问题。</p>
     *
     * @param pluginBootstrap 启动器
     */
    private void loadArtifacts(PluginBootstrap pluginBootstrap) {
        try {
            List<PluginFiber> loaded = pluginBootstrap.initialize();
            log.info("插件加载完成，共 {} 个插件实例", loaded.size());
        } catch (Throwable t) {
            // 必须捕获 Throwable：类加载失败抛的是 Error（2026-08 P0 事故的教训）
            log.error("插件系统初始化失败，bot 将以无插件状态继续运行", t);
        }
    }

    /**
     * 输出插件健康度诊断。
     *
     * <p>此时全部 jar 已加载、依赖推进已跑到不动点，因此「还有谁停在 PENDING」
     * 与「谁失败了」是确定的答案。用 warn 而非 error：单个插件失败不应让整个
     * 启动流程看起来失败，但它需要被人看到。</p>
     *
     * @param pluginRuntime 插件运行时
     */
    private void report(PluginRuntime pluginRuntime) {
        List<String> pending = pluginRuntime.reportPendingPlugins();
        if (!pending.isEmpty()) {
            log.warn("有 {} 个插件因依赖未满足而未加载（可能是循环依赖或配置缺失）：", pending.size());
            pending.forEach(item -> log.warn("  - {}", item));
        }
        List<String> failed = pluginRuntime.reportFailedPlugins();
        if (!failed.isEmpty()) {
            log.warn("有 {} 个插件加载失败：", failed.size());
            failed.forEach(item -> log.warn("  - {}", item));
        }
        log.info("插件系统就绪：{}", pluginRuntime.describe());
    }

    /**
     * 从 Spring 属性构造会话配置。
     *
     * @return 配置
     */
    private SessionSettings sessionSettings() {
        return new SessionSettings(
                sessionEnabled,
                sessionSweepInterval,
                sessionMaxSessions,
                sessionMaxSessionsPerPlugin,
                sessionCloseWaitTimeout,
                sessionDefaultIdleTimeout,
                sessionDefaultMaxDuration,
                sessionMaxDurationLimit,
                sessionMaxIdleTimeoutLimit,
                sessionDefaultMaxParticipants);
    }

    /**
     * 应用停止时关闭会话执行器与 sweeper。
     */
    @PreDestroy
    public void destroy() {
        PluginRuntime current = runtime;
        if (current != null) {
            current.shutdown();
        }
    }
}
