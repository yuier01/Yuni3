package com.yuier.yuni.runtime.artifact;

import java.net.MalformedURLException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 为固定的制品文件创建一代隔离类加载器。
 *
 * <p>调用方必须声明双方共享的契约包。JDK 类始终由父加载器优先提供；
 * 其余类中，只有模块私有类采用子优先查找。</p>
 */
public final class ModuleClassLoaderFactory {

    private static final List<String> SYSTEM_PACKAGES = List.of(
            "java.", "javax.", "jdk.", "sun.", "com.sun.");

    private ModuleClassLoaderFactory() {
    }

    /**
     * @param jarFile       已安装的制品文件
     * @param sharedPackages 需要由宿主优先提供、保持类型身份的包前缀，例如接口和核心模型所在的包
     */
    public static ModuleClassLoader create(Path jarFile, Collection<String> sharedPackages) {
        Objects.requireNonNull(jarFile, "jarFile");
        Objects.requireNonNull(sharedPackages, "sharedPackages");
        if (!Files.isRegularFile(jarFile)) {
            throw new IllegalArgumentException("模块制品不存在或不是普通文件: " + jarFile);
        }

        Set<String> parentFirst = new LinkedHashSet<>(SYSTEM_PACKAGES);
        for (String packageName : sharedPackages) {
            parentFirst.add(normalizePackage(packageName));
        }

        URL url;
        try {
            url = jarFile.toAbsolutePath().normalize().toUri().toURL();
        } catch (MalformedURLException e) {
            throw new IllegalArgumentException("模块制品路径非法: " + jarFile, e);
        }
        // 必须使用本工厂自身的加载器：fat jar 中它能看到框架类，TCCL 不一定可以。
        return new ModuleClassLoader(new URL[]{url}, ModuleClassLoaderFactory.class.getClassLoader(),
                parentFirst);
    }

    private static String normalizePackage(String packageName) {
        Objects.requireNonNull(packageName, "shared package");
        String normalized = packageName.trim();
        if (normalized.endsWith(".*")) {
            normalized = normalized.substring(0, normalized.length() - 2);
        }
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("共享包名不能为空");
        }
        while (normalized.endsWith(".")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        if (normalized.isEmpty() || normalized.startsWith(".") || normalized.contains("..")) {
            throw new IllegalArgumentException("共享包名非法: " + packageName);
        }
        return normalized + ".";
    }
}
