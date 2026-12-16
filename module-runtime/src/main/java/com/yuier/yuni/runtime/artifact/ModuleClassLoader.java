package com.yuier.yuni.runtime.artifact;

import java.net.URL;
import java.net.URLClassLoader;
import java.util.Set;

/**
 * 一个模块制品版本的类加载器。
 *
 * <p>契约包和 JDK 类由父加载器优先提供，保证宿主、模块和插件看到同一份类型；
 * 模块私有依赖先在自己的 jar 中查找，使不同模块可以携带不同版本的实现库。
 * 父加载器由工厂显式选择，不能使用调用线程的上下文类加载器。</p>
 */
public final class ModuleClassLoader extends URLClassLoader {

    private final Set<String> parentFirstPackages;

    ModuleClassLoader(URL[] urls, ClassLoader parent, Set<String> parentFirstPackages) {
        super(urls, parent);
        this.parentFirstPackages = Set.copyOf(parentFirstPackages);
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (isParentFirst(name)) {
            return super.loadClass(name, resolve);
        }
        synchronized (getClassLoadingLock(name)) {
            Class<?> loaded = findLoadedClass(name);
            if (loaded == null) {
                try {
                    loaded = findClass(name);
                } catch (ClassNotFoundException notInModule) {
                    loaded = super.loadClass(name, false);
                }
            }
            if (resolve) {
                resolveClass(loaded);
            }
            return loaded;
        }
    }

    private boolean isParentFirst(String className) {
        for (String prefix : parentFirstPackages) {
            if (className.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }
}
