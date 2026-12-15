package com.yuier.yuni.plugin.runtime;

import com.yuier.yuni.runtime.module.ModuleInstance;

import java.util.List;

/**
 * 把一个已激活插件的卸载动作交给统一 ModuleHost 代际管理。
 * 插件效果的登记、回滚与调度语义仍由 PluginFiber / EffectRegistry 负责。
 */
final class PluginFiberModule implements ModuleInstance {

    private final PluginFiber fiber;
    private volatile List<String> failures = List.of();

    PluginFiberModule(PluginFiber fiber) {
        this.fiber = fiber;
    }

    @Override
    public void start() {
        // apply 已由 PluginRuntime 在激活前完成，这里只接管已激活插件的关闭权。
    }

    @Override
    public void close() {
        try {
            failures = List.copyOf(fiber.dispose());
            if (!failures.isEmpty()) {
                throw new IllegalStateException("插件效果清理失败: " + failures);
            }
        } finally {
            fiber.bindWorkTracker(null);
        }
    }

    List<String> failures() {
        return failures;
    }
}
