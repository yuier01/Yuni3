package com.yuier.yuni.runtime.module;

import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 扩展模块的宿主内核：分配代际、创建模块对象并保存生命周期状态。
 *
 * <p>它不加载具体制品、不解释角色配置，也不知道如何切换机器人路由。
 * 这些由 ModuleHost 之外的适配器/插件编排器完成。</p>
 */
public final class ModuleHost {

    private final AtomicLong nextGeneration = new AtomicLong();
    private final Set<ModuleGeneration> generations = ConcurrentHashMap.newKeySet();

    /**
     * 创建一代模块对象。工厂抛出异常或返回 null 时，宿主关闭其已经登记的资源并拒绝创建代际。
     */
    public ModuleGeneration create(ModuleDescriptor descriptor, ModuleFactory factory) {
        Objects.requireNonNull(descriptor, "descriptor");
        Objects.requireNonNull(factory, "factory");
        ModuleGenerationId id = new ModuleGenerationId(nextGeneration.incrementAndGet());
        ModuleContext context = new ModuleContext(id, descriptor);
        ModuleInstance instance;
        try {
            instance = factory.create(context);
        } catch (Throwable createError) {
            closeAfterCreateFailure(context, createError);
            throw new ModuleLifecycleException("创建模块实例失败: " + descriptor, createError);
        }
        if (instance == null) {
            ModuleLifecycleException failure = new ModuleLifecycleException("模块工厂返回了 null: " + descriptor);
            closeAfterCreateFailure(context, failure);
            throw failure;
        }
        ModuleGeneration generation = new ModuleGeneration(id, descriptor, context, instance);
        generations.add(generation);
        return generation;
    }

    private static void closeAfterCreateFailure(ModuleContext context, Throwable primary) {
        try {
            context.resources().close();
        } catch (Throwable closeError) {
            primary.addSuppressed(closeError);
        }
    }

    /**
     * 返回所有代际，包括已经停止或失败的历史记录，按创建顺序排列。
     */
    public List<ModuleGeneration> generations() {
        return generations.stream()
                .sorted(Comparator.comparingLong(generation -> generation.id().value()))
                .toList();
    }

    /**
     * 逐个停止全部代际；一个失败不会阻止继续清理其他代际。
     */
    public void stopAll(Duration drainTimeout) {
        Objects.requireNonNull(drainTimeout, "drainTimeout");
        ModuleLifecycleException failure = null;
        for (ModuleGeneration generation : generations()) {
            try {
                generation.stop(drainTimeout);
            } catch (Throwable error) {
                if (failure == null) {
                    failure = new ModuleLifecycleException("停止模块代际时发生错误");
                }
                failure.addSuppressed(error);
            }
        }
        if (failure != null) {
            throw failure;
        }
    }
}
