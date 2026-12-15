package com.yuier.yuni.runtime.module;

import java.util.Objects;

/**
 * 模块实例能够看到的宿主作用域。它不暴露 Spring 容器或宿主内部状态。
 */
public final class ModuleContext {

    private final ModuleGenerationId generationId;
    private final ModuleDescriptor descriptor;
    private final ResourceScope resources;
    private final WorkTracker work;

    ModuleContext(ModuleGenerationId generationId, ModuleDescriptor descriptor) {
        this.generationId = Objects.requireNonNull(generationId, "generationId");
        this.descriptor = Objects.requireNonNull(descriptor, "descriptor");
        this.resources = new ResourceScope();
        this.work = new WorkTracker();
    }

    public ModuleGenerationId generationId() {
        return generationId;
    }

    public ModuleDescriptor descriptor() {
        return descriptor;
    }

    public ResourceScope resources() {
        return resources;
    }

    public WorkTracker work() {
        return work;
    }
}
