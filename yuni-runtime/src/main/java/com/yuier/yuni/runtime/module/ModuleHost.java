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
        ModuleGeneration generation = new ModuleGeneration(id, descriptor, context, instance, this::release);
        generations.add(generation);
        return generation;
    }

    private void release(ModuleGeneration generation) {
        generations.remove(generation);
    }

    private static void closeAfterCreateFailure(ModuleContext context, Throwable primary) {
        try {
            context.resources().close();
        } catch (Throwable closeError) {
            primary.addSuppressed(closeError);
        }
    }

    /**
     * 返回当前尚未终止的代际，按创建顺序排列。
     *
     * <p>终止或失败的代际会立刻从宿主中移除，不再被宿主强引用；需要诊断时
     * 由调用方持有返回的代际引用或从日志读取。宿主不保留无限增长的历史。</p>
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
