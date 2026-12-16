package com.yuier.yuni.plugin.runtime;

import com.yuier.yuni.runtime.module.ModuleInstance;

import java.util.List;
import java.nio.file.Path;

/**
 * 把一个已激活插件的卸载动作交给统一 ModuleHost 代际管理。
 * 插件效果的登记、回滚与调度语义仍由 PluginFiber / EffectRegistry 负责。
 */
final class PluginFiberModule implements ModuleInstance {

    private final PluginFiber fiber;
    private final PluginRuntime runtime;
    private final Path dataDir;
    private volatile List<String> failures = List.of();
    private volatile boolean failedDuringStart;

    PluginFiberModule(PluginRuntime runtime, PluginFiber fiber, Path dataDir) {
        this.runtime = runtime;
        this.fiber = fiber;
        this.dataDir = dataDir;
    }

    @Override
    public void start() {
        boolean active;
        try {
            active = runtime.applyManaged(fiber, dataDir);
        } catch (RuntimeException error) {
            failedDuringStart = true;
            throw error;
        }
        if (!active) {
            failedDuringStart = true;
            Throwable cause = fiber.getFailureCause().orElse(null);
            throw new IllegalStateException("插件 apply 未进入活动状态", cause);
        }
    }

    @Override
    public void close() {
        try {
            if (failedDuringStart) {
                // apply 失败时 PluginRuntime 已执行效果回滚，保留 FAILED 诊断状态。
                return;
            }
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
