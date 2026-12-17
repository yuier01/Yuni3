package com.yuier.yuni.engine.adapter.artifact;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yuier.yuni.core.bot.AdapterProvider;
import com.yuier.yuni.core.bot.AdapterExtension;
import com.yuier.yuni.core.bot.AdapterHostServices;
import com.yuier.yuni.engine.adapter.AdapterOperationException;
import com.yuier.yuni.engine.adapter.DefaultAdapterContext;
import com.yuier.yuni.runtime.artifact.ArtifactStore;
import com.yuier.yuni.runtime.artifact.ModuleClassLoader;
import com.yuier.yuni.runtime.artifact.ModuleClassLoaderFactory;
import com.yuier.yuni.runtime.artifact.StoredArtifact;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Modifier;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;

/**
 * 适配器实现制品仓库与当前协议的提供者选择。
 *
 * <p>制品是不可变 jar，每个版本拥有独立模块类加载器。安装不会修改已有实例；
 * 激活某个版本只影响之后创建的新代际，回滚同样通过激活旧版本完成。当前激活的
 * 版本，以及仍被某个运行中实例使用的版本不能卸载；仅保留在仓库中的旧版本可以
 * 直接卸载，不需要停止同协议下正在使用另一个版本的实例。</p>
 */
public final class AdapterArtifactRegistry implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(AdapterArtifactRegistry.class);
    public static final String MANIFEST_ENTRY = "META-INF/yuni-adapter-provider.json";
    private static final List<String> SHARED_FRAMEWORK = List.of("com.yuier.yuni");

    private final ArtifactStore store;
    private final Path pointerFile;
    private final ObjectMapper objectMapper;
    private final Map<String, AdapterProvider> builtins = new LinkedHashMap<>();
    private final AdapterHostServices hostServices;
    private final Map<String, Installed> byDigest = new LinkedHashMap<>();
    private final Map<String, String> activeDigests = new LinkedHashMap<>();

    public AdapterArtifactRegistry(Path directory, ObjectMapper objectMapper, List<AdapterProvider> builtins)
            throws IOException {
        this(directory, objectMapper, builtins, null);
    }

    public AdapterArtifactRegistry(Path directory, ObjectMapper objectMapper, List<AdapterProvider> builtins,
                                   AdapterHostServices hostServices) throws IOException {
        Objects.requireNonNull(directory, "directory");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
        this.hostServices = hostServices;
        Path root = directory.toAbsolutePath().normalize();
        Files.createDirectories(root);
        this.store = new ArtifactStore(root.resolve("store"));
        this.pointerFile = root.resolve("active-providers.json");
        for (AdapterProvider provider : builtins) {
            this.builtins.put(provider.protocolType().toLowerCase(Locale.ROOT), provider);
            if (hostServices != null) {
                provider.attach(hostServices);
            }
        }
        loadInstalled();
        loadPointers();
    }

    public synchronized AdapterArtifactInfo install(Path jarFile) {
        Objects.requireNonNull(jarFile, "jarFile");
        StoredArtifact stored;
        try {
            stored = store.store(jarFile);
        } catch (IOException e) {
            throw new AdapterOperationException("保存适配器制品失败: " + e.getMessage(), e);
        }
        Installed existing = byDigest.get(stored.digest());
        if (existing != null) {
            return info(existing);
        }
        AdapterArtifactManifest manifest;
        ModuleClassLoader loader = null;
        try {
            manifest = readManifest(stored.path(), objectMapper);
            for (Installed installed : byDigest.values()) {
                if (installed.manifest.id().equals(manifest.id())
                        && installed.manifest.version().equals(manifest.version())) {
                    throw new IllegalArgumentException("适配器制品版本已安装且内容不同: "
                            + manifest.id() + "@" + manifest.version());
                }
            }
            loader = ModuleClassLoaderFactory.create(stored.path(), SHARED_FRAMEWORK);
            LoadedEntry entry = instantiate(loader, manifest);
            Installed installed = new Installed(manifest, stored, loader, entry.providers(), entry.context());
            byDigest.put(stored.digest(), installed);
            loader = null;
            boolean pointerChanged = false;
            for (String protocol : entry.providers().keySet()) {
                if (!activeDigests.containsKey(protocol) && !builtins.containsKey(protocol)) {
                    activeDigests.put(protocol, stored.digest());
                    pointerChanged = true;
                }
            }
            if (pointerChanged) {
                persistPointers();
            }
            log.info("适配器制品已安装: {}@{} protocol={} digest={}",
                    manifest.id(), manifest.version(), manifest.protocolType(), stored.digest());
            return info(installed);
        } catch (RuntimeException e) {
            if (loader != null) {
                closeQuietly(loader);
            }
            // 安装在校验清单/版本冲突阶段失败时还没有 byDigest 记录，
            // 必须同时删除已写入 store 的内容文件，避免下次恢复出重复制品。
            if (!byDigest.containsKey(stored.digest())) {
                try {
                    Files.deleteIfExists(stored.path());
                } catch (IOException ignored) {
                }
            }
            throw new AdapterOperationException("安装适配器制品失败: " + e.getMessage(), e);
        }
    }

    /**
     * 扫描部署目录顶层的 jar 制品并安装。目录不存在视为没有待安装制品；
     * 单个损坏或不兼容的 jar 只记录日志，不影响其他适配器和系统启动。
     * 激活优先级仍由已有激活指针决定，不会因为重复扫描改变当前版本。
     */
    public void scanDirectory(Path directory) {
        if (directory == null || !Files.isDirectory(directory)) {
            return;
        }
        List<Path> jars;
        try (Stream<Path> files = Files.list(directory)) {
            jars = files.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".jar"))
                    .sorted()
                    .toList();
        } catch (IOException e) {
            log.warn("扫描适配器目录失败 {}: {}", directory, e.getMessage());
            return;
        }
        for (Path jar : jars) {
            try {
                AdapterArtifactInfo info = install(jar);
                log.info("启动扫描已登记适配器制品: {}@{} digest={} active={}",
                        info.id(), info.version(), info.digest(), info.active());
            } catch (RuntimeException e) {
                log.warn("跳过不可用的适配器制品 {}: {}", jar, e.getMessage());
            }
        }
    }

    /**
     * 激活一个已安装版本，后续创建的新代际使用该提供者；现有实例不变。
     */
    public synchronized AdapterArtifactInfo activate(String digest) {
        Installed installed = byDigest.get(digest);
        if (installed == null) {
            throw new AdapterOperationException("适配器制品不存在: " + digest);
        }
        activeDigests.put(installed.manifest.protocolType(), digest);
        persistPointers();
        return info(installed);
    }

    /**
     * 取消外部激活并回落到内置提供者。
     */
    public synchronized void useBuiltin(String protocolType) {
        String protocol = normalize(protocolType);
        if (!builtins.containsKey(protocol)) {
            throw new AdapterOperationException("没有该协议的内置适配器提供者: " + protocol);
        }
        if (activeDigests.remove(protocol) != null) {
            persistPointers();
        }
    }

    public synchronized List<AdapterArtifactInfo> list() {
        List<AdapterArtifactInfo> list = new ArrayList<>();
        for (Installed installed : byDigest.values()) {
            list.add(info(installed));
        }
        return List.copyOf(list);
    }

    /**
     * 卸载必须先处于非激活状态，且协议下没有活动实例（由调用方判断）。
     */
    public synchronized void uninstall(String digest, Predicate<String> digestHasLiveInstances) {
        Installed installed = byDigest.get(digest);
        if (installed == null) {
            throw new AdapterOperationException("适配器制品不存在: " + digest);
        }
        String protocol = installed.manifest.protocolType();
        if (digest.equals(activeDigests.get(protocol))) {
            throw new AdapterOperationException("当前激活版本不能卸载，请先激活其他版本后再卸载");
        }
        if (digestHasLiveInstances.test(digest)) {
            throw new AdapterOperationException("该适配器制品仍被运行中的实例使用，请先停止或更新相关实例");
        }
        byDigest.remove(digest);
        closeProviders(installed);
        closeQuietly(installed.loader);
        try {
            Files.deleteIfExists(installed.stored.path());
        } catch (IOException e) {
            log.warn("适配器制品文件未能删除: {}", installed.stored.path(), e);
        }
        log.info("适配器制品已卸载: {}@{} digest={}",
                installed.manifest.id(), installed.manifest.version(), digest);
    }

    /**
     * 返回协议当前应使用的提供者：激活的外部版本优先，否则使用内置实现。
     */
    public synchronized AdapterProvider resolve(String protocolType) {
        return resolveActive(protocolType).provider();
    }

    /**
     * 一次性返回协议当前使用的提供者及其外部制品 digest。内置提供者的 digest 为 null。
     */
    public synchronized ResolvedProvider resolveActive(String protocolType) {
        String protocol = normalize(protocolType);
        String digest = activeDigests.get(protocol);
        if (digest != null) {
            Installed installed = byDigest.get(digest);
            if (installed != null) {
                AdapterProvider provider = installed.providers().get(protocol);
                if (provider != null) {
                    return new ResolvedProvider(provider, digest);
                }
            }
        }
        AdapterProvider builtin = builtins.get(protocol);
        if (builtin == null) {
            throw new AdapterOperationException("没有可用的适配器提供者: " + protocol);
        }
        return new ResolvedProvider(builtin, null);
    }

    public synchronized boolean supports(String protocolType) {
        String protocol = normalize(protocolType);
        String digest = activeDigests.get(protocol);
        Installed installed = digest == null ? null : byDigest.get(digest);
        return (installed != null && installed.providers().containsKey(protocol)) || builtins.containsKey(protocol);
    }

    public synchronized Path root() {
        return store.root().getParent();
    }

    public AdapterHostServices hostServices() {
        return hostServices;
    }

    private void loadInstalled() throws IOException {
        try (Stream<Path> files = Files.list(store.root())) {
            for (Path file : files.filter(path -> path.getFileName().toString().endsWith(".jar")).toList()) {
                String name = file.getFileName().toString();
                String digest = name.substring(0, name.length() - 4);
                try {
                    StoredArtifact stored = store.find(digest).orElseThrow();
                    AdapterArtifactManifest manifest = readManifest(file, objectMapper);
                    ModuleClassLoader loader = ModuleClassLoaderFactory.create(file, SHARED_FRAMEWORK);
                    try {
                        LoadedEntry entry = instantiate(loader, manifest);
                        byDigest.put(digest, new Installed(manifest, stored, loader, entry.providers(), entry.context()));
                    } catch (RuntimeException e) {
                        closeQuietly(loader);
                        throw e;
                    }
                } catch (RuntimeException e) {
                    log.warn("忽略无法恢复的适配器制品 {}: {}", file, e.getMessage());
                }
            }
        }
    }

    private void loadPointers() {
        if (!Files.isRegularFile(pointerFile)) {
            return;
        }
        try {
            Map<String, String> loaded = objectMapper.readValue(Files.readAllBytes(pointerFile),
                    new TypeReference<LinkedHashMap<String, String>>() {
                    });
            for (Map.Entry<String, String> entry : loaded.entrySet()) {
                Installed installed = byDigest.get(entry.getValue());
                if (installed != null && installed.manifest.protocolType().equals(normalize(entry.getKey()))) {
                    activeDigests.put(installed.manifest.protocolType(), entry.getValue());
                }
            }
        } catch (IOException | RuntimeException e) {
            log.warn("读取适配器激活指针失败，将回退到内置实现: {}", e.getMessage());
            activeDigests.clear();
        }
    }

    private void persistPointers() {
        try {
            byte[] content = objectMapper.writeValueAsBytes(activeDigests);
            Path temp = pointerFile.resolveSibling(pointerFile.getFileName() + ".tmp");
            Files.write(temp, content);
            try {
                Files.move(temp, pointerFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, pointerFile, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            throw new AdapterOperationException("保存适配器激活指针失败", e);
        }
    }

    private static AdapterArtifactManifest readManifest(Path jar, ObjectMapper mapper) {
        try (JarFile archive = new JarFile(jar.toFile())) {
            JarEntry entry = archive.getJarEntry(MANIFEST_ENTRY);
            if (entry == null) {
                throw new IllegalArgumentException("适配器制品缺少 " + MANIFEST_ENTRY);
            }
            try (InputStream in = archive.getInputStream(entry)) {
                return mapper.readValue(in, AdapterArtifactManifest.class);
            }
        } catch (IOException e) {
            throw new IllegalArgumentException("读取适配器制品清单失败: " + e.getMessage(), e);
        }
    }

    private LoadedEntry instantiate(ModuleClassLoader loader, AdapterArtifactManifest manifest) {
        try {
            Class<?> type = Class.forName(manifest.providerClass(), true, loader);
            if (type.isInterface() || Modifier.isAbstract(type.getModifiers())) {
                throw new IllegalArgumentException("适配器入口不能是接口或抽象类: " + manifest.providerClass());
            }
            Object entry = type.getConstructor().newInstance();
            Map<String, AdapterProvider> registered = new LinkedHashMap<>();
            DefaultAdapterContext context = null;
            if (entry instanceof AdapterExtension extension) {
                context = new DefaultAdapterContext(hostServices);
                extension.apply(context);
                for (Map.Entry<String, AdapterProvider> item : context.protocols().entrySet()) {
                    AdapterProvider provider = item.getValue();
                    if (!provider.protocolType().equalsIgnoreCase(item.getKey())) {
                        throw new IllegalArgumentException("提供者 protocolType 与注册协议不一致: "
                                + provider.protocolType() + " != " + item.getKey());
                    }
                    registered.put(item.getKey(), provider);
                }
            } else if (entry instanceof AdapterProvider provider) {
                registered.put(provider.protocolType().toLowerCase(Locale.ROOT), provider);
            } else {
                throw new IllegalArgumentException("适配器入口必须实现 AdapterExtension 或 AdapterProvider: "
                        + manifest.providerClass());
            }
            if (!registered.containsKey(manifest.protocolType())) {
                throw new IllegalArgumentException("适配器入口未注册清单协议: " + manifest.protocolType());
            }
            for (AdapterProvider provider : registered.values()) {
                if (hostServices != null) {
                    provider.attach(hostServices);
                }
            }
            return new LoadedEntry(Map.copyOf(registered), context);
        } catch (ReflectiveOperationException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            throw new IllegalArgumentException("实例化适配器提供者失败: " + cause, cause);
        } catch (Exception e) {
            throw new IllegalArgumentException("执行适配器扩展失败: " + e.getMessage(), e);
        }
    }

    private AdapterArtifactInfo info(Installed installed) {
        AdapterArtifactManifest m = installed.manifest;
        return new AdapterArtifactInfo(m.id(), m.version(), m.protocolType(), m.providerClass(),
                installed.stored.digest(), installed.stored.size(),
                installed.stored.digest().equals(activeDigests.get(m.protocolType())));
    }

    private static String normalize(String protocol) {
        if (protocol == null || protocol.isBlank()) {
            throw new AdapterOperationException("协议类型不能为空");
        }
        return protocol.trim().toLowerCase(Locale.ROOT);
    }

    private static void closeQuietly(ModuleClassLoader loader) {
        try {
            loader.close();
        } catch (IOException ignored) {
        }
    }

    @Override
    public synchronized void close() {
        for (Installed installed : byDigest.values()) {
            closeProviders(installed);
            closeQuietly(installed.loader);
        }
        byDigest.clear();
        activeDigests.clear();
    }

    private record LoadedEntry(Map<String, AdapterProvider> providers, DefaultAdapterContext context) {
    }

    private void closeProviders(Installed installed) {
        if (installed.context() != null) {
            installed.context().close();
            return;
        }
        for (AdapterProvider provider : installed.providers().values()) {
            try {
                provider.close();
            } catch (RuntimeException e) {
                log.warn("关闭适配器提供者失败: {}", installed.manifest.id(), e);
            }
        }
    }

    private record Installed(AdapterArtifactManifest manifest,
                             StoredArtifact stored,
                             ModuleClassLoader loader,
                             Map<String, AdapterProvider> providers,
                             DefaultAdapterContext context) {
    }

    public record ResolvedProvider(AdapterProvider provider, String digest) {
    }
}
